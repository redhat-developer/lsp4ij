/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.files;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Waits for the writes to disk that IntelliJ still has to do for files which it has saved.
 * <p>
 * Since 2026.2, IntelliJ writes the content of a saved document in the background, and fires the VFS events of the save
 * before it. The VFS gives the new content meanwhile, but a language server, which is another process, reads the disk:
 * told of the change too early, it reads the old content, and nothing tells it of the new one.
 */
@ApiStatus.Internal
public final class PendingFileWrites {

    private static final Logger LOGGER = LoggerFactory.getLogger(PendingFileWrites.class);

    private static final long TIMEOUT_MILLIS = 10_000;

    // The last wait which took too long, on a disk which doesn't answer
    private static volatile @Nullable Future<?> hanging;

    private PendingFileWrites() {
    }

    /**
     * Waits until the content of the given file, and of the other files that were saved before this call, is on disk,
     * for a limited time, so that a disk which doesn't answer doesn't hold back the language server for good. It must
     * not be called on the EDT. While an earlier wait which took too long still goes on, it doesn't wait: the limits
     * of several files, or of several language servers, would add up.
     *
     * @param file    the file whose content must be on disk.
     * @param project the project to tell of a write which failed.
     */
    public static void await(@NotNull VirtualFile file, @NotNull Project project) {
        await(file, project, TIMEOUT_MILLIS);
    }

    @VisibleForTesting
    static void await(@NotNull VirtualFile file, @NotNull Project project, long timeoutMillis) {
        var earlier = hanging;
        if (!file.isInLocalFileSystem() || earlier != null && !earlier.isDone()) {
            return;
        }
        // On a thread of the application: it can do the writes itself, and the stop of a language server interrupts the
        // thread of its notifications, which would leave a file half written
        var writes = AppExecutorUtil.getAppExecutorService().submit(() -> flush(file, project));
        try {
            writes.get(timeoutMillis, TimeUnit.MILLISECONDS);
            hanging = null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException e) {
            hanging = writes;
            LOGGER.warn("The files saved before the notification of '{}' aren't written to disk yet", file.getUrl(), e);
        } catch (ExecutionException e) {
            LOGGER.warn("Cannot wait until '{}' is written to disk", file.getUrl(), e);
        }
    }

    private static void flush(@NotNull VirtualFile file, @NotNull Project project) {
        try {
            // The local file system does its pending writes before it gives a path, as the path is for a reader of the
            // disk. ManagingFS.flushPendingUpdates(), which says so in its name, is experimental, and new in 2026.2
            file.getFileSystem().getNioPath(file);
        } catch (ProcessCanceledException e) {
            LOGGER.debug("The wait for the writes to disk was cancelled", e);
        } catch (Exception e) {
            // An IOException, which Kotlin doesn't declare. IntelliJ gives the failure of a write only once, so nothing
            // else would tell the user that the file isn't saved
            LOGGER.warn("A file saved before the notification of '{}' cannot be written to disk", file.getUrl(), e);
            if (!project.isDisposed()) {
                new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                        LanguageServerBundle.message("file.write.failed.title"),
                        LanguageServerBundle.message("file.write.failed.content", getReason(e)),
                        NotificationType.ERROR).notify(project);
            }
        }
    }

    /**
     * Returns the messages of the writes which failed: when several did, IntelliJ gives an exception which only counts
     * them, and has theirs as suppressed ones.
     */
    private static @NotNull String getReason(@NotNull Exception failure) {
        var failures = failure.getSuppressed();
        return failures.length == 0 ? String.valueOf(failure.getMessage())
                : Stream.of(failures).map(Throwable::getMessage).filter(Objects::nonNull).distinct()
                .collect(Collectors.joining(", "));
    }
}
