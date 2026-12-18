/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * What the tests of the language servers and of the debug adapters which a project shares (#2588) do alike.
 */
final class ProjectServerTestSupport {

    // How long a test waits for the disk to have what a write gave the VFS
    private static final int DISK_WRITE_TIMEOUT_SECONDS = 10;

    private ProjectServerTestSupport() {
    }

    /**
     * Runs the events which the event dispatch thread has queued so far, and those which they queue in turn, two levels
     * deep, as the write of a command which an installer sets during another write: each level ends with a marker
     * queued after it. A marker runs once the events before it did, also those which a pending write action holds back
     * on 2025.3+, which a single dispatch of the queue doesn't wait for.
     */
    static void dispatchTheEventsQueuedSoFar() {
        var done = new AtomicBoolean();
        queueMarker(3, done);
        PlatformTestUtil.waitWithEventsDispatching("the events queued so far must run", done::get, 30);
    }

    private static void queueMarker(int levels, @NotNull AtomicBoolean done) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (levels > 1) {
                queueMarker(levels - 1, done);
            } else {
                done.set(true);
            }
        });
    }

    /**
     * Records the contents of the error and warning notifications of the given project, until the given lifetime ends:
     * those which tell a failure of a write, unsaved changes included.
     */
    static @NotNull List<String> recordFailureNotifications(@NotNull Project project, @NotNull Disposable lifetime) {
        return recordNotifications(project, lifetime, NotificationType.ERROR, NotificationType.WARNING);
    }

    /**
     * Records the contents of the notifications of the given project of the given types, until the given lifetime
     * ends.
     */
    static @NotNull List<String> recordNotifications(@NotNull Project project,
                                                     @NotNull Disposable lifetime,
                                                     @NotNull NotificationType... types) {
        var recorded = Set.of(types);
        List<String> contents = new CopyOnWriteArrayList<>();
        project.getMessageBus().connect(lifetime).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (recorded.contains(notification.getType())) {
                    contents.add(notification.getContent());
                }
            }
        });
        return contents;
    }

    /**
     * Asserts that the given revision, which a server of a project took from a write of its folder, is the one which
     * the folder has on disk: the next write, which is made against it, would fail otherwise. Since 2026.3, the IDE
     * writes the file of a document which it saves in the background, after the save: the VFS has the new text at
     * once, and the disk shortly after, which this waits for.
     */
    static void assertRevisionOnDisk(@Nullable FolderRevision revision,
                                     @NotNull Path folder,
                                     @NotNull FolderRevision.Format format) {
        var onDisk = new AtomicReference<FolderRevision>();
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the revision which the server took is its folder as the write wrote it: on disk "
                        + onDisk.get() + ", taken " + revision,
                () -> Objects.equals(onDisk.updateAndGet(previous -> readFromDisk(folder, format)), revision),
                DISK_WRITE_TIMEOUT_SECONDS);
    }

    private static @NotNull FolderRevision readFromDisk(@NotNull Path folder, @NotNull FolderRevision.Format format) {
        try {
            return FolderRevision.readFromDisk(folder, format);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Returns the notification of a write of the given folder which changed since it was read.
     */
    static @NotNull String changedSinceRead(@NotNull Path folder) {
        return LanguageServerBundle.message("language.server.project.write.failed.changed", folder);
    }

    /**
     * Returns the message of the error of the given Apply, which must fail.
     */
    static @NotNull String messageOfFailed(@NotNull ThrowableRunnable<ConfigurationException> apply) {
        try {
            apply.run();
        } catch (ConfigurationException e) {
            return e.getMessage();
        }
        throw new AssertionError("the Apply must fail");
    }

    /**
     * Makes the given file read-only on disk, where the VFS doesn't see it, once a write changed it, until the given
     * lifetime ends: a write which fails then can't put it back. The test makes it writable again.
     */
    static void keepFromBeingPutBack(@NotNull Path file, @NotNull Disposable lifetime) {
        ApplicationManager.getApplication().getMessageBus().connect(lifetime)
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileContentChangeEvent
                                && event.getFile() != null && file.equals(event.getFile().toNioPath()))) {
                            if (!file.toFile().setWritable(false)) {
                                throw new AssertionError(file + " must be made read-only");
                            }
                        }
                    }
                });
    }

    /**
     * Waits until the load of {@code .lsp4ij} of the given project is done, which the post-startup activity of LSP4IJ
     * starts in each project which opens, as it would otherwise register the language servers and the debug adapters
     * which a test writes there, maybe before the test does, on a busy machine. If the activity didn't start it yet,
     * it starts it as the activity does: a project without {@code .lsp4ij} loads none at once.
     */
    static void waitForTheLoadOfItsFolder(@NotNull Project project) {
        var loader = ProjectServersLoader.getInstance(project);
        loader.load();
        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load of .lsp4ij of " + project.getName() + " must end",
                loaded::isDone, 30);
    }

    /**
     * Records what the logger of the given class logs, at every level, until the given lifetime ends: LSP4IJ logs
     * through SLF4J, which the platform binds to the logging of the JDK.
     */
    static @NotNull List<LogRecord> recordLogs(@NotNull Class<?> loggerClass, @NotNull Disposable lifetime) {
        Logger logger = Logger.getLogger(loggerClass.getName());
        Level level = logger.getLevel();
        List<LogRecord> records = new CopyOnWriteArrayList<>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        logger.setLevel(Level.ALL);
        logger.addHandler(handler);
        Disposer.register(lifetime, () -> {
            logger.removeHandler(handler);
            logger.setLevel(level);
        });
        return records;
    }
}
