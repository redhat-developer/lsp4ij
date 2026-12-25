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
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDialog;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.ui.IdeFileChoosers;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.function.Function;

/**
 * The zip of an export of servers, as the export of the language servers and that of the debug adapters (#2858) have
 * it: IntelliJ's save dialog asks for it, in the folder of the project, and it is written through a temporary file of
 * its folder, so that an export which fails leaves a zip which was there as it was.
 */
@ApiStatus.Internal
public final class ServerExportZip {

    private static final Logger LOGGER = LoggerFactory.getLogger(ServerExportZip.class);

    private ServerExportZip() {
    }

    /**
     * The texts of an export.
     *
     * @param saveTitle       the title of the save dialog.
     * @param saveDescription the description of the save dialog.
     * @param fileName        the name of the zip which the save dialog suggests.
     * @param createFailed    the notification that the zip, whose path it is given, can't be created.
     * @param failed          the notification that the export failed for the reason which it is given.
     */
    public record Texts(@NotNull String saveTitle,
                        @NotNull String saveDescription,
                        @NotNull String fileName,
                        @NotNull Function<@NotNull String, @NotNull Notification> createFailed,
                        @NotNull Function<@NotNull String, @NotNull Notification> failed) {
    }

    /**
     * Asks for the zip of an export with IntelliJ's own save dialog, as the Import... of a template has it, rather than
     * the native dialog of macOS and Windows (#2771), and writes it with the given writer.
     *
     * @param project the project, or null, as in the Settings of the Welcome screen.
     * @param texts   the texts of the export.
     * @param writer  writes the export to the zip which it is given, and returns the notification of its result: one
     *                of type {@link NotificationType#ERROR} leaves the zip which the user chose as it was.
     * @return the notification of the result, or null if the user chose no zip.
     */
    public static @Nullable Notification save(@Nullable Project project,
                                              @NotNull Texts texts,
                                              @NotNull Function<@NotNull VirtualFile, @NotNull Notification> writer) {
        FileSaverDescriptor fileSaverDescriptor = IdeFileChoosers.inIdeChooser(
                new FileSaverDescriptor(texts.saveTitle(), texts.saveDescription(), "zip"));
        FileSaverDialog fileSaverDialog = FileChooserFactory.getInstance().createSaveFileDialog(fileSaverDescriptor,
                project);

        // In the folder of the project, rather than where the save dialog of the system was last, as in another
        // project; and where the dialog chooses without a project, as in the Settings of the Welcome screen (#2764)
        VirtualFile projectDir = project != null && !project.isDefault() ? ProjectUtil.guessProjectDir(project) : null;
        VirtualFileWrapper fileWrapper = fileSaverDialog.save(projectDir, texts.fileName());
        if (fileWrapper == null) {
            return null;
        }
        return write(fileWrapper.getFile(), texts, writer);
    }

    /**
     * Writes the zip of an export to the given file with the given writer, through a temporary file of its folder.
     *
     * @param targetFile the zip.
     * @param texts      the texts of the export.
     * @param writer     writes the export to the zip which it is given, and returns the notification of its result:
     *                   one of type {@link NotificationType#ERROR} leaves the given zip as it was.
     * @return the notification of the result.
     */
    public static @NotNull Notification write(@NotNull File targetFile,
                                              @NotNull Texts texts,
                                              @NotNull Function<@NotNull VirtualFile, @NotNull Notification> writer) {
        Path targetPath = targetFile.toPath();
        Path parentDir = targetPath.getParent();
        if (parentDir == null || !Files.isDirectory(parentDir)) {
            return texts.createFailed().apply(targetFile.getAbsolutePath());
        }

        boolean existedBefore = Files.exists(targetPath);
        Path tempPath = null;
        try {
            tempPath = Files.createTempFile(parentDir, ".lsp4ij-export-", ".zip.tmp");
            VirtualFile tempZip = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempPath.toFile());
            if (tempZip == null) {
                LOGGER.warn("Failed to export to '{}': the temporary file '{}' isn't found",
                        targetFile.getAbsolutePath(), tempPath);
                return texts.createFailed().apply(targetFile.getAbsolutePath());
            }
            Notification notification = writer.apply(tempZip);
            if (notification.getType() == NotificationType.ERROR) {
                return notification;
            }
            publishExportFile(tempPath, targetPath, existedBefore);
            refreshExportedVirtualFile(targetFile);
            return notification;
        } catch (IOException ex) {
            LOGGER.warn("Failed to export to '{}'", targetFile.getAbsolutePath(), ex);
            return texts.failed().apply(describe(ex, targetFile));
        } finally {
            if (tempPath != null) {
                deleteTempExportFile(tempPath);
            }
        }
    }

    /**
     * Returns why the export to the given zip failed, with the zip which the user chose, rather than the temporary
     * file which the error of a file system may name alone, without a reason, as {@link AccessDeniedException} does.
     *
     * @param e          the error.
     * @param targetFile the zip.
     * @return the zip and the reason.
     */
    @VisibleForTesting
    static @NotNull String describe(@NotNull IOException e, @NotNull File targetFile) {
        String reason;
        if (e instanceof FileSystemException fileSystemException
                && StringUtils.isNotBlank(fileSystemException.getReason())) {
            reason = fileSystemException.getReason();
        } else if (e instanceof AccessDeniedException) {
            reason = "permission denied";
        } else if (e instanceof FileAlreadyExistsException) {
            reason = "a file of that name was created meanwhile";
        } else if (e instanceof NoSuchFileException) {
            reason = "its folder no longer exists";
        } else if (e instanceof FileSystemException) {
            reason = e.getClass().getSimpleName();
        } else {
            reason = StringUtils.isNotBlank(e.getLocalizedMessage()) ? e.getLocalizedMessage() : e.toString();
        }
        return targetFile.getAbsolutePath() + ": " + reason;
    }

    private static void publishExportFile(@NotNull Path tempPath,
                                          @NotNull Path targetPath,
                                          boolean existedBefore) throws IOException {
        if (existedBefore) {
            try {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(tempPath, targetPath, StandardCopyOption.REPLACE_EXISTING);
            }
        } else {
            // Do not pass REPLACE_EXISTING or ATOMIC_MOVE when destination was initially absent,
            // so a file created concurrently by another process is never overwritten.
            Files.move(tempPath, targetPath);
        }
    }

    private static void refreshExportedVirtualFile(@NotNull File targetFile) {
        LocalFileSystem localFileSystem = LocalFileSystem.getInstance();
        VirtualFile existing = localFileSystem.findFileByIoFile(targetFile);
        if (existing != null) {
            existing.refresh(false, false);
        } else {
            localFileSystem.refreshAndFindFileByIoFile(targetFile);
        }
    }

    private static void deleteTempExportFile(@NotNull Path tempPath) {
        try {
            Files.deleteIfExists(tempPath);
        } catch (IOException ex) {
            LOGGER.warn("Failed to delete temporary export file '{}'", tempPath, ex);
        }
    }
}
