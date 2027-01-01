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

import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader.LoadState;
import java.nio.charset.StandardCharsets;
import java.util.Collection;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

/**
 * What the tests of the language servers and of the debug adapters which a project shares (#2588) do alike.
 */
public final class ProjectServerTestSupport {

    // How long a test waits for the disk to have what a write gave the VFS
    private static final int DISK_WRITE_TIMEOUT_SECONDS = 10;

    private ProjectServerTestSupport() {
    }

    // Without it, or with true, a headless IDE trusts every project
    private static final String TRUST_HEADLESS_DISABLED = "idea.trust.headless.disabled";

    /**
     * The trust which {@link #distrust} took from a project, which closing it gives back.
     */
    public interface Distrusted extends AutoCloseable {

        @Override
        void close();
    }

    /**
     * Makes the given project one which the user doesn't trust, until the result is closed, which trusts it again: a
     * headless IDE trusts every project unless {@code idea.trust.headless.disabled} is false, which 2026.3 does even for
     * one whose trust is stored as not trusted.
     */
    public static @NotNull Distrusted distrust(@NotNull Project project) {
        String headless = System.getProperty(TRUST_HEADLESS_DISABLED);
        System.setProperty(TRUST_HEADLESS_DISABLED, "false");
        Path base = Path.of(Objects.requireNonNull(project.getBasePath()));
        TrustedProjects.setProjectTrusted(base, false);
        return () -> {
            TrustedProjects.setProjectTrusted(base, true);
            if (headless == null) {
                System.clearProperty(TRUST_HEADLESS_DISABLED);
            } else {
                System.setProperty(TRUST_HEADLESS_DISABLED, headless);
            }
        };
    }

    /**
     * Makes the given project one which the user doesn't trust, as {@link #distrust} does, and loads its folder
     * {@code .lsp4ij} again, which finds it untrusted, as one which opened untrusted: its servers wait for its trust from
     * LSP4IJ ({@link ProjectServersLoader#isWaitingForTrust()}). Closing the result trusts it again, and loads the
     * servers, as Trust Project... does, which the next test of a shared project finds loaded.
     *
     * @param project a project which has {@code .lsp4ij}.
     * @return what trusts the project again.
     */
    public static @NotNull Distrusted distrustAndLoad(@NotNull Project project) {
        var distrusted = distrust(project);
        var loader = ProjectServersLoader.getInstance(project);
        var load = loader.loadAsOpened();
        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load of .lsp4ij of " + project.getName() + " must end",
                // Also its look at the trust after that, which would load the servers once a test trusts the project
                () -> loaded.isDone() && load.isDone(), 30);
        if (loaded.join() != LoadState.NOT_TRUSTED) {
            distrusted.close();
            throw new AssertionError("the load must find " + project.getName() + " untrusted: " + loaded.join());
        }
        return () -> {
            distrusted.close();
            if (!project.isDisposed() && loader.isWaitingForTrust()) {
                loader.trust();
                var trusted = loader.whenLoaded();
                PlatformTestUtil.waitWithEventsDispatching("the load of .lsp4ij of " + project.getName()
                        + " must end once it is trusted", trusted::isDone, 30);
            }
        };
    }

    /**
     * Runs the events which the event dispatch thread has queued so far, and those which they queue in turn, two levels
     * deep, as the write of a command which an installer sets during another write: each level ends with a marker
     * queued after it. A marker runs once the events before it did, also those which a pending write action holds back
     * on 2025.3+, which a single dispatch of the queue doesn't wait for.
     */
    public static void dispatchTheEventsQueuedSoFar() {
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
    public static @NotNull List<String> recordNotifications(@NotNull Project project,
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
     * Gives the given debug adapter of a project the given revision of its folder, as its registration does.
     */
    public static void setRevision(@NotNull ProjectUserDefinedDebugAdapterServerDefinition debugAdapter,
                                   @NotNull FolderRevision revision) {
        debugAdapter.setRevision(revision);
    }

    /**
     * Asserts that the given revision, which a server of a project took from a write of its folder, is the one which
     * the folder has on disk: the next write, which is made against it, would fail otherwise. Since 2026.3, the IDE
     * writes the file of a document which it saves in the background, after the save: the VFS has the new text at
     * once, and the disk shortly after, which this waits for.
     */
    public static void assertRevisionOnDisk(@Nullable FolderRevision revision,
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
     * Waits until the given file has on disk a text which the given condition accepts, null while it doesn't exist,
     * and returns it: a write of LSP4IJ gives the VFS its files at once, and the disk shortly after, since 2026.3, as
     * {@link #assertRevisionOnDisk} says, so that a read of the disk just after the write may find them as they were.
     *
     * @param what what the disk must have, which the failure tells.
     */
    public static @Nullable String awaitOnDisk(@NotNull Path file,
                                        @NotNull Predicate<@Nullable String> condition,
                                        @NotNull String what) {
        var onDisk = new AtomicReference<String>();
        PlatformTestUtil.waitWithEventsDispatching(() -> what + ": on disk " + onDisk.get(),
                () -> condition.test(onDisk.updateAndGet(previous -> readIfExists(file))), DISK_WRITE_TIMEOUT_SECONDS);
        return onDisk.get();
    }

    private static @Nullable String readIfExists(@NotNull Path file) {
        try {
            return Files.readString(file);
        } catch (NoSuchFileException e) {
            return null;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Waits until the IDE has written to disk the files of the documents which it saved, as those of a folder which a
     * write of LSP4IJ changes while they are open in an editor. Since 2026.3, the IDE writes them in the background,
     * after the save, and the disk has the new text before the write ends, which {@link #assertRevisionOnDisk} doesn't
     * wait for: the write then deletes its backup and sets the time of the file. One which goes on while the tear down
     * of the fixture deletes the folder of the project fails the test with a {@code NoSuchFileException}. A synchronous
     * refresh of the VFS first waits for the writes of the IDE, of any file, which it would otherwise read as they
     * were: this one refreshes the directory which holds the folder of the given project, which the fixture deletes
     * with it, and whose children the tests don't change, so that the VFS sees no change in it.
     *
     * @param project a project of a heavy fixture, whose folder is in a directory of its own.
     */
    public static void waitForTheWritesOfSavedDocuments(@NotNull Project project) {
        Path folder = Path.of(Objects.requireNonNull(project.getBasePath()));
        LocalFileSystem.getInstance().refreshNioFiles(List.of(folder.getParent()));
    }

    /**
     * Returns the notification of a write of the given folder which changed since it was read.
     */
    static @NotNull String changedSinceRead(@NotNull Path folder) {
        return LanguageServerBundle.message("language.server.project.write.failed.changed", folder);
    }

    /**
     * Returns the message of the error of the given Apply, which must fail, once the refreshes which the failure
     * started ended ({@link #waitForTheRefreshesOfLsp4ij}).
     */
    public static @NotNull String messageOfFailed(@NotNull ThrowableRunnable<ConfigurationException> apply) {
        String message = messageOfFailedBeforeItsRefresh(apply);
        waitForTheRefreshesOfLsp4ij();
        return message;
    }

    /**
     * Returns the message of the error of the given Apply, which must fail, at once: before the refresh which the
     * failure may have started ended, as a test of what an Apply says before the IDE has seen a change on disk.
     */
    public static @NotNull String messageOfFailedBeforeItsRefresh(
            @NotNull ThrowableRunnable<ConfigurationException> apply) {
        try {
            apply.run();
        } catch (ConfigurationException e) {
            return e.getLocalizedMessage();
        }
        throw new AssertionError("the Apply must fail");
    }

    /**
     * Waits for the asynchronous refreshes of folders which LSP4IJ started, as the one which a write which failed as
     * its folder changed starts, and for what runs after them: the next write of the test, whose files the IDE writes
     * to disk in the background since 2026.3, mustn't run while one of them reads the folder, which would see the files
     * half written, and tell a change which isn't one of the write, as it failed main once on 2026.3.
     */
    public static void waitForTheRefreshesOfLsp4ij() {
        PlatformTestUtil.waitWithEventsDispatching("the refreshes of the folders which LSP4IJ started must end",
                () -> !ProjectServerFolders.isRefreshing(), 30);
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
    public static void waitForTheLoadOfItsFolder(@NotNull Project project) {
        var loader = ProjectServersLoader.getInstance(project);
        loader.load();
        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load of .lsp4ij of " + project.getName() + " must end",
                loaded::isDone, 30);
    }

    /**
     * Runs the action of the given text of the given notification, as a click on it does.
     */
    static void fire(@NotNull Notification notification, @NotNull String text) {
        var action = notification.getActions().stream()
                .filter(candidate -> text.equals(candidate.getTemplateText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no action " + text + " in " + notification.getActions()));
        // The notification's own context, as a click on it gives: the actions use their own project
        Notification.fire(notification, action, null);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    /**
     * Returns the text of a JSON file which a merge left with its conflict markers.
     */
    static @NotNull String conflict() {
        return """
                {
                <<<<<<< HEAD
                  "a": 1
                =======
                  "a": 2
                >>>>>>> other
                }
                """;
    }

    /**
     * Refreshes the folder {@code .lsp4ij} of the given project in the VFS, as after a pull, which a test makes with the
     * files on disk, or once a test created or deleted it: the VFS tells the watcher of the project what changed, which
     * waits until {@link #loadTheChanges} loads it.
     */
    public static void refreshItsFolder(@NotNull Project project) {
        Path folder = Objects.requireNonNull(ProjectServersLoader.getFolder(project));
        VirtualFile parent = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder.getParent());
        if (parent != null) {
            // .lsp4ij too, which may be new, or gone
            VfsUtil.markDirtyAndRefresh(false, true, true, parent);
        }
    }

    /**
     * Has the VFS see a change of the given file which is undone on disk since, as by a tool outside of the IDE, which
     * the VFS hasn't seen yet: the folder on disk has the revision of its model, and a write waits until the VFS does.
     */
    static void changeInTheVfsAndUndoOnDisk(@NotNull Path path) throws IOException {
        VirtualFile file = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path));
        byte[] written = file.contentsToByteArray();
        String changed = "{\"changed\": true}";
        WriteAction.run(() -> file.setBinaryContent(changed.getBytes(StandardCharsets.UTF_8)));
        // The IDE writes it in the background since 2026.3
        awaitOnDisk(path, changed::equals, "the change");
        Files.write(path, written);
    }

    /**
     * Has the VCS of the given project refuse to check out any file, for the given reason, until the given parent is
     * disposed.
     */
    static void refuseToCheckOut(@NotNull Project project, @NotNull String reason, @NotNull Disposable parent) {
        ServiceContainerUtil.replaceService(project, ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                return new OperationStatus() {
                    @Override
                    public VirtualFile @NotNull [] getReadonlyFiles() {
                        return files.toArray(VirtualFile.EMPTY_ARRAY);
                    }

                    @Override
                    public boolean hasReadonlyFiles() {
                        return true;
                    }

                    @Override
                    public @NotNull String getReadonlyFilesMessage() {
                        return reason;
                    }
                };
            }
        }, parent);
    }

    /**
     * Loads the changes of {@code .lsp4ij} of the given project which wait to be loaded, as their time would, and waits
     * until they are registered.
     *
     * @return what the load did.
     */
    public static @NotNull LoadState loadTheChanges(@NotNull Project project) {
        var loader = ProjectServersLoader.getInstance(project);
        int generation = loader.getLoadGeneration();
        boolean seen = loader.hasPendingChanges();
        if (!loader.flushChanges()) {
            throw new AssertionError(".lsp4ij of " + project.getName() + " must be watched");
        }
        if (!seen && loader.getLoadGeneration() == generation) {
            throw new AssertionError("no change of .lsp4ij of " + project.getName() + " was seen");
        }
        // Also one which waits for a load in progress, which then loads it
        PlatformTestUtil.waitWithEventsDispatching("the changes of .lsp4ij of " + project.getName() + " must load",
                () -> loader.getLoadGeneration() != generation && loader.whenLoaded().isDone(), 30);
        return loader.whenLoaded().join();
    }

    /**
     * Loads the changes of {@code .lsp4ij} of the given project which wait to be loaded, as their time would, and
     * checks that none loaded, as for the writes of LSP4IJ, which it doesn't load again.
     */
    public static void assertNoReload(@NotNull Project project) {
        var loader = ProjectServersLoader.getInstance(project);
        if (!loader.whenLoaded().isDone()) {
            // A change which came meanwhile would wait for it, and load after this check
            throw new AssertionError("the load of .lsp4ij of " + project.getName() + " must be done");
        }
        int generation = loader.getLoadGeneration();
        if (!loader.flushChanges()) {
            throw new AssertionError(".lsp4ij of " + project.getName() + " must be watched");
        }
        dispatchTheEventsQueuedSoFar();
        if (loader.getLoadGeneration() != generation) {
            throw new AssertionError("no change of .lsp4ij of " + project.getName() + " must load: it loaded "
                    + loader.describeTakenChanges());
        }
        if (loader.hasPendingChanges()) {
            throw new AssertionError("no change of .lsp4ij of " + project.getName() + " must wait to be loaded; "
                    + "waiting: " + loader.describePendingChanges() + "; the last load took: "
                    + loader.describeTakenChanges());
        }
    }

    /**
     * Cancels the update of the languages of the language servers once it is armed, until the given lifetime ends: the
     * update matches the patterns of the mappings of the language servers with those of the file types, and each match
     * of the given pattern itself is counted, of which the first one once it is armed cancels the update.
     *
     * @param pattern    the pattern of a mapping of a language server.
     * @param cancelling true while the next match cancels the update, which sets it to false.
     * @param matches    the count of the matches.
     * @param lifetime   the lifetime of the cancellation.
     */
    static void cancelTheUpdateOfTheLanguages(@NotNull String pattern,
                                              @NotNull AtomicBoolean cancelling,
                                              @NotNull AtomicInteger matches,
                                              @NotNull Disposable lifetime) {
        FileNameMatcher cancellingMatcher = new FileNameMatcher() {
            @Override
            public boolean acceptsCharSequence(@NotNull CharSequence fileName) {
                if (pattern.contentEquals(fileName)) {
                    matches.incrementAndGet();
                    if (cancelling.compareAndSet(true, false)) {
                        throw new ProcessCanceledException();
                    }
                }
                return false;
            }

            @Override
            public @NotNull String getPresentableString() {
                return "cancels the update of the languages";
            }
        };
        var fileTypes = FileTypeManager.getInstance();
        WriteAction.run(() -> fileTypes.associate(PlainTextFileType.INSTANCE, cancellingMatcher));
        Disposer.register(lifetime,
                () -> WriteAction.run(() -> fileTypes.removeAssociation(PlainTextFileType.INSTANCE, cancellingMatcher)));
    }

    /**
     * Counts the loads of the changes of {@code .lsp4ij} of the given project, until the given lifetime ends.
     */
    static @NotNull AtomicInteger countReloads(@NotNull Project project, @NotNull Disposable lifetime) {
        var reloads = new AtomicInteger();
        var loader = ProjectServersLoader.getInstance(project);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.RELOAD_STEP.equals(step)) {
                reloads.incrementAndGet();
            }
        });
        Disposer.register(lifetime, () -> loader.setTestHook(null));
        return reloads;
    }

    /**
     * Records the statuses which the language servers of the given project change to until the given lifetime ends, as
     * those of a language server which stops, or starts again.
     */
    static @NotNull List<ServerStatus> recordStatuses(@NotNull Project project, @NotNull Disposable lifetime) {
        List<ServerStatus> statuses = new CopyOnWriteArrayList<>();
        var lifecycle = LanguageServerLifecycleManager.getInstance(project);
        var listener = new LanguageServerLifecycleListener() {
            @Override
            public void handleStatusChanged(@NotNull LanguageServerWrapper languageServer) {
                statuses.add(languageServer.getServerStatus());
            }

            @Override
            public void handleLSPMessage(@NotNull Message message,
                                         @NotNull MessageConsumer messageConsumer,
                                         @NotNull LanguageServerWrapper languageServer) {
            }

            @Override
            public void handleError(@NotNull LanguageServerWrapper languageServer, @NotNull Throwable exception) {
            }

            @Override
            public void dispose() {
            }
        };
        lifecycle.addLanguageServerLifecycleListener(listener);
        Disposer.register(lifetime, () -> lifecycle.removeLanguageServerLifecycleListener(listener));
        return statuses;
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

    /**
     * A program which each machine of the system has outside of the user's home and of the project, and the environment
     * whose {@code PATH} finds it with its name.
     *
     * @param path        its path.
     * @param name        its name, as a command of any system has it.
     * @param environment an environment which has only the {@code PATH} of its directory.
     */
    public record SystemProgram(@NotNull String path, @NotNull String name,
                                @NotNull EnvironmentVariablesData environment) {

        public static @NotNull SystemProgram get() {
            String directory = SystemInfo.isWindows ? System.getenv("SystemRoot") + "\\System32" : "/bin";
            return new SystemProgram(directory + (SystemInfo.isWindows ? "\\cmd.exe" : "/sh"),
                    SystemInfo.isWindows ? "cmd" : "sh",
                    EnvironmentVariablesData.create(Map.of("PATH", directory), false));
        }
    }
}
