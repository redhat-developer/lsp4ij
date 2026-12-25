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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.PlatformCoreDataKeys;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.templates.ServerExportZip;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Icon;
import java.awt.Component;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import static com.redhat.devtools.lsp4ij.LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID;

/**
 * Exports user-defined debug adapters to a zip, with a folder for each, which {@code Import...} reads as a custom
 * template, as the language servers are exported (#2858). The edits of their pages are applied first, as for a copy or
 * a move between the IDE and the project, as the export would otherwise leave them out.
 */
final class ExportDebugAdapterAction extends DumbAwareAction {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExportDebugAdapterAction.class);

    private final @NotNull Project project;
    private final @NotNull String description;
    private final @NotNull Supplier<@NotNull List<UserDefinedDebugAdapterServerDefinition>> definitions;
    private final @NotNull BooleanSupplier modified;

    /**
     * @param project     the project of the settings.
     * @param text        the text of the action.
     * @param description the description of the action.
     * @param icon        the icon of the action.
     * @param definitions the debug adapters which the action exports.
     * @param modified    true if the page of one of them has edits which aren't applied.
     */
    ExportDebugAdapterAction(@NotNull Project project,
                             @NotNull String text,
                             @NotNull String description,
                             @NotNull Icon icon,
                             @NotNull Supplier<@NotNull List<UserDefinedDebugAdapterServerDefinition>> definitions,
                             @NotNull BooleanSupplier modified) {
        super(text, description, icon);
        this.project = project;
        this.description = description;
        this.definitions = definitions;
        this.modified = modified;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        boolean isModified = !project.isDisposed() && modified.getAsBoolean();
        e.getPresentation().setEnabled(!project.isDisposed() && !isModified && !definitions.get().isEmpty());
        e.getPresentation().setDescription(isModified
                ? LanguageServerBundle.message("language.server.action.apply.changes.first")
                : description);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        if (project.isDisposed() || modified.getAsBoolean()) {
            return;
        }
        var exported = definitions.get();
        if (exported.isEmpty()) {
            return;
        }
        Notification notification = ServerExportZip.save(project, getExportTexts(), zip -> export(zip, exported));
        if (notification == null) {
            return;
        }
        Notifications.Bus.notify(notification, project);
        Component component = e.getData(PlatformCoreDataKeys.CONTEXT_COMPONENT);
        if (notification.getType() == NotificationType.ERROR && component != null && component.isShowing()) {
            // The modal Settings dialog hides the balloon of the frame, as for a failed Import... of a debug adapter
            Messages.showErrorDialog(component, StringUtil.unescapeXmlEntities(notification.getContent()),
                    notification.getTitle());
        }
    }

    /**
     * Writes the given debug adapters to the given zip, and returns the notification of the result.
     *
     * @param zip         the zip.
     * @param definitions the debug adapters.
     * @return the notification of the result, of type {@link NotificationType#ERROR} if the export failed.
     */
    @VisibleForTesting
    static @NotNull Notification export(@NotNull VirtualFile zip,
                                        @NotNull List<UserDefinedDebugAdapterServerDefinition> definitions) {
        try {
            int count = DAPTemplateManager.getInstance().exportDebugAdapters(zip, definitions);
            return notification(count == 1
                    ? DAPBundle.message("debug.adapter.action.export.notification.single")
                    : DAPBundle.message("debug.adapter.action.export.notification.multi", count),
                    NotificationType.INFORMATION);
        } catch (IOException e) {
            // The temporary file of the export, which the chosen zip replaces once it is written
            LOGGER.warn("Failed to write the export of debug adapters to '{}'", zip.getPath(), e);
            return failed(StringUtils.isNotBlank(e.getLocalizedMessage()) ? e.getLocalizedMessage() : e.toString());
        }
    }

    /**
     * Returns the name of the zip which the save dialog suggests, with the given date as ISO 8601 writes it, as for the
     * language servers: {@code lsp4ij-dap-export-2026-12-25.zip}.
     *
     * @param date the date of the export.
     * @return the name of the zip.
     */
    @VisibleForTesting
    static @NotNull String getSuggestedFileName(@NotNull LocalDate date) {
        return "lsp4ij-dap-export-" + date.format(DateTimeFormatter.ISO_LOCAL_DATE) + ".zip";
    }

    private static @NotNull ServerExportZip.Texts getExportTexts() {
        return new ServerExportZip.Texts(
                DAPBundle.message("debug.adapter.action.export.save.title"),
                DAPBundle.message("debug.adapter.action.export.save.description"),
                getSuggestedFileName(LocalDate.now()),
                path -> notification(DAPBundle.message("debug.adapter.action.export.notification.create.failed",
                        StringUtil.escapeXmlEntities(path)), NotificationType.ERROR),
                ExportDebugAdapterAction::failed);
    }

    private static @NotNull Notification failed(@NotNull String reason) {
        // The content of a notification is HTML, and the reason has the name of a debug adapter and paths
        return notification(DAPBundle.message("debug.adapter.action.export.notification.error",
                StringUtil.escapeXmlEntities(reason)), NotificationType.ERROR);
    }

    private static @NotNull Notification notification(@NotNull String content, @NotNull NotificationType type) {
        return new Notification(LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                DAPBundle.message("debug.adapter.action.export.notification.title"), content, type);
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        // It reads the tree of the settings, and the pages of the debug adapters
        return ActionUpdateThread.EDT;
    }
}
