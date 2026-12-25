/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Mitja Leino <mitja.leino@hotmail.com> - Initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.console.explorer.actions;

import com.intellij.icons.AllIcons;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.fileChooser.*;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.ui.IdeFileChoosers;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Icon;
import java.io.File;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

import static com.redhat.devtools.lsp4ij.LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID;


/**
 * Export one or more language servers to a zip file.
 */
public class ExportServerAction extends AnAction implements DumbAware {
    private final @NotNull Supplier<? extends @NotNull List<LanguageServerDefinition>> definitionsSupplier;
    private final boolean dynamicPresentation;
    private final @NotNull ActionUpdateThread updateThread;
    private final @Nullable BiConsumer<@NotNull AnActionEvent, @NotNull Notification> feedbackHandler;
    private @Nullable Supplier<@Nullable String> disabledReasonSupplier;

    public ExportServerAction(@NotNull List<LanguageServerDefinition> languageServerDefinitions) {
        this.definitionsSupplier = () -> languageServerDefinitions;
        this.dynamicPresentation = false;
        this.updateThread = ActionUpdateThread.BGT;
        this.feedbackHandler = null;
        updateTextAndDescription(languageServerDefinitions.size() <= 1,
                getTemplatePresentation()::setText,
                getTemplatePresentation()::setDescription);
        getTemplatePresentation().setIcon(AllIcons.ToolbarDecorator.Export);
    }

    @ApiStatus.Internal
    public ExportServerAction(@NotNull Supplier<? extends @NotNull List<LanguageServerDefinition>> definitionsSupplier,
                              @NotNull ActionUpdateThread updateThread,
                              @Nullable BiConsumer<@NotNull AnActionEvent, @NotNull Notification> feedbackHandler) {
        this.definitionsSupplier = definitionsSupplier;
        this.dynamicPresentation = true;
        this.updateThread = updateThread;
        this.feedbackHandler = feedbackHandler;
        updateTextAndDescription(true,
                getTemplatePresentation()::setText,
                getTemplatePresentation()::setDescription);
        getTemplatePresentation().setIcon(AllIcons.ToolbarDecorator.Export);
    }

    @ApiStatus.Internal
    public ExportServerAction(@NotNull Supplier<? extends @NotNull List<LanguageServerDefinition>> definitionsSupplier,
                              @NotNull String text,
                              @NotNull String description,
                              @NotNull Icon icon,
                              @NotNull ActionUpdateThread updateThread,
                              @Nullable BiConsumer<@NotNull AnActionEvent, @NotNull Notification> feedbackHandler) {
        this.definitionsSupplier = definitionsSupplier;
        this.dynamicPresentation = false;
        this.updateThread = updateThread;
        this.feedbackHandler = feedbackHandler;
        getTemplatePresentation().setText(text);
        getTemplatePresentation().setDescription(description);
        getTemplatePresentation().setIcon(icon);
    }

    private static void updateTextAndDescription(boolean single,
                                                 @NotNull java.util.function.Consumer<String> setText,
                                                 @NotNull java.util.function.Consumer<String> setDescription) {
        if (single) {
            setText.accept(LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"));
            setDescription.accept(LanguageServerBundle.message("action.lsp.console.explorer.export.server.description"));
        } else {
            setText.accept(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.text"));
            setDescription.accept(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.description"));
        }
    }

    private @NotNull List<LanguageServerDefinition> getExportableDefinitions() {
        return definitionsSupplier.get().stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .toList();
    }

    @ApiStatus.Internal
    public void setDisabledReasonSupplier(@Nullable Supplier<@Nullable String> disabledReasonSupplier) {
        this.disabledReasonSupplier = disabledReasonSupplier;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project != null && project.isDisposed()) {
            e.getPresentation().setEnabled(false);
            return;
        }
        List<LanguageServerDefinition> exportable = getExportableDefinitions();
        if (dynamicPresentation) {
            updateTextAndDescription(exportable.size() <= 1,
                    e.getPresentation()::setText,
                    e.getPresentation()::setDescription);
        } else {
            e.getPresentation().setDescription(getTemplatePresentation().getDescription());
        }
        String disabledReason = disabledReasonSupplier != null ? disabledReasonSupplier.get() : null;
        if (disabledReason != null) {
            e.getPresentation().setEnabled(false);
            e.getPresentation().setDescription(disabledReason);
            return;
        }
        e.getPresentation().setEnabled(!exportable.isEmpty());
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project != null && project.isDisposed()) {
            return;
        }
        if (disabledReasonSupplier != null && disabledReasonSupplier.get() != null) {
            return;
        }
        List<LanguageServerDefinition> exportable = getExportableDefinitions();
        if (exportable.isEmpty()) {
            return;
        }
        FileChooserFactory fileChooserFactory = FileChooserFactory.getInstance();
        // IntelliJ's own save dialog, as the Import... of a template has it, rather than the native dialog of macOS and
        // Windows (#2771)
        FileSaverDescriptor fileSaverDescriptor = IdeFileChoosers.inIdeChooser(new FileSaverDescriptor(
                LanguageServerBundle.message("action.lsp.console.explorer.export.servers.zip.save.title"),
                LanguageServerBundle.message("action.lsp.console.explorer.export.servers.zip.save.description"), "zip"));
        FileSaverDialog fileSaverDialog = fileChooserFactory.createSaveFileDialog(fileSaverDescriptor, project);

        // In the folder of the project, rather than where the save dialog of the system was last, as in another
        // project; and where the dialog chooses without a project, as in the Settings of the Welcome screen (#2764)
        VirtualFile projectDir = project != null && !project.isDefault() ? ProjectUtil.guessProjectDir(project) : null;
        VirtualFileWrapper fileWrapper = fileSaverDialog.save(projectDir, getSuggestedFileName(LocalDate.now()));
        if (fileWrapper == null) {
            return;
        }
        File targetFile = fileWrapper.getFile();
        Path targetPath = targetFile.toPath();
        Path parentDir = targetPath.getParent();
        if (parentDir == null || !Files.isDirectory(parentDir)) {
            Notification notification = createErrorNotification(
                    LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.create.failed",
                            targetFile.getAbsolutePath()));
            notifyResult(e, project, notification);
            return;
        }

        boolean existedBefore = Files.exists(targetPath);
        Path tempPath = null;
        try {
            tempPath = Files.createTempFile(parentDir, ".lsp4ij-export-", ".zip.tmp");
            VirtualFile tempZip = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(tempPath.toFile());
            if (tempZip == null) {
                Notification notification = createErrorNotification(
                        LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.create.failed",
                                targetFile.getAbsolutePath()));
                notifyResult(e, project, notification);
                return;
            }
            Notification notification = exportToZipWithNotification(tempZip, exportable);
            if (notification.getType() == NotificationType.ERROR) {
                notifyResult(e, project, notification);
                return;
            }
            publishExportFile(tempPath, targetPath, existedBefore);
            refreshExportedVirtualFile(targetFile);
            notifyResult(e, project, notification);
        } catch (IOException ex) {
            LOGGER.warn("Failed to export language servers to '{}'", targetFile.getAbsolutePath(), ex);
            String reason = ex.getLocalizedMessage();
            Notification notification = (reason != null && !reason.isBlank())
                    ? getNotification(0, reason)
                    : createErrorNotification(LanguageServerBundle.message(
                            "action.lsp.console.explorer.export.servers.notification.message.create.failed",
                            targetFile.getAbsolutePath()));
            notifyResult(e, project, notification);
        } finally {
            if (tempPath != null) {
                deleteTempExportFile(tempPath);
            }
        }
    }

    private void notifyResult(@NotNull AnActionEvent e,
                              @Nullable Project project,
                              @NotNull Notification notification) {
        Notifications.Bus.notify(notification, project);
        if (feedbackHandler != null) {
            feedbackHandler.accept(e, notification);
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(ExportServerAction.class);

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

    @TestOnly
    public int exportToZip(@NotNull VirtualFile exportZip) {
        return exportToZip(exportZip, getExportableDefinitions());
    }

    @ApiStatus.Internal
    public static int exportToZip(@NotNull VirtualFile exportZip,
                                  @NotNull List<? extends LanguageServerDefinition> definitions) {
        var result = executeExportToZip(exportZip, definitions);
        Notification notification = getNotification(result.exportedCount(), result.errorMessage());
        Notifications.Bus.notify(notification);
        return result.exportedCount();
    }

    private static @NotNull Notification exportToZipWithNotification(@NotNull VirtualFile exportZip,
                                                                     @NotNull List<? extends LanguageServerDefinition> definitions) {
        var result = executeExportToZip(exportZip, definitions);
        return getNotification(result.exportedCount(), result.errorMessage());
    }

    private static @NotNull LanguageServerTemplateManager.ExportResult executeExportToZip(
            @NotNull VirtualFile exportZip,
            @NotNull List<? extends LanguageServerDefinition> definitions) {
        List<LanguageServerDefinition> exportable = definitions.stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .map(LanguageServerDefinition.class::cast)
                .toList();
        return exportable.isEmpty()
                ? new LanguageServerTemplateManager.ExportResult(0, null)
                : LanguageServerTemplateManager.getInstance().exportLsTemplatesWithResult(exportZip, exportable);
    }

    private static @NotNull Notification createErrorNotification(@NotNull String content) {
        String title = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.title");
        return new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, content, NotificationType.ERROR);
    }

    /**
     * Creates a notification for ls export
     * @param exportedLsCount count of language servers that were exported.
     *                        Zero means that there was an error in the export process.
     * @param errorMessage    optional failure cause when {@code exportedLsCount == 0}.
     * @return notification with the correct type and content
     */
    private static @NotNull Notification getNotification(int exportedLsCount, @Nullable String errorMessage) {
        String title = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.title");
        String content;
        NotificationType type = NotificationType.INFORMATION;
        if (exportedLsCount == 0) {
            content = errorMessage != null && !errorMessage.isBlank()
                    ? LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.error.reason", errorMessage)
                    : LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.error");
            type = NotificationType.ERROR;
        } else if (exportedLsCount == 1) {
            content = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.single");
        } else {
            content = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.multi", exportedLsCount);
        }
        return new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID, title, content, type);
    }

    /**
     * Returns the name of the ZIP which the save dialog suggests, with the given date as ISO 8601 writes it, as the LSP
     * Consoles show dates: {@code lsp4ij-export-2026-12-17.zip} (#2764).
     *
     * @param date the date of the export.
     * @return the name of the ZIP.
     */
    @ApiStatus.Internal
    public static @NotNull String getSuggestedFileName(@NotNull LocalDate date) {
        return "lsp4ij-export-" + date.format(DateTimeFormatter.ISO_LOCAL_DATE) + ".zip";
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return updateThread;
    }
}
