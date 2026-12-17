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
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DebugAdapterTemplateUpdate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateUpdate;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The updates of the user-defined servers from their templates, which a later LSP4IJ improved (#2589), and their
 * actions: the notification of an outdated server offers them.
 * <ul>
 *     <li><b>Show changes</b> shows each value which the template changed, and which the server doesn't have, in the
 *     merge window, and saves the result once the user accepted each.</li>
 *     <li><b>Apply</b>, for a server with a base only, merges each value three-way, and saves the result at once if
 *     no value has a conflict; it shows the values with a conflict in the merge window otherwise.</li>
 *     <li><b>Ignore this version</b> offers no update until the template changes again.</li>
 * </ul>
 * An update saves the values of the server through the update of its settings, as its settings page does, and the
 * values and the version of the template as its new base.
 */
@ApiStatus.Internal
public final class TemplateUpdates {

    private TemplateUpdates() {
    }

    /**
     * Returns the updates of the user-defined language servers, then debug adapters, which are offered one: those
     * whose template LSP4IJ has, and changed since they took it, unless the user ignored its version.
     *
     * @return the updates of the outdated servers.
     */
    public static @NotNull List<TemplateUpdate> findOutdated() {
        Stream<TemplateUpdate> languageServers = LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .map(definition -> LanguageServerTemplateUpdate.of((UserDefinedLanguageServerDefinition) definition));
        Stream<TemplateUpdate> debugAdapters = DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                .filter(UserDefinedDebugAdapterServerDefinition.class::isInstance)
                .map(definition -> DebugAdapterTemplateUpdate.of((UserDefinedDebugAdapterServerDefinition) definition));
        return Stream.concat(languageServers, debugAdapters)
                .filter(Objects::nonNull)
                .filter(TemplateUpdate::isOutdated)
                .toList();
    }

    /**
     * Creates the notification which says that the template of the given server was updated, with its actions: Show
     * changes, Apply for a server with a base, and Ignore this version. An action expires it once it is done, and
     * keeps it if the user cancels it.
     *
     * @param project the project in which the notification shows, whose actions run in it when they have no other.
     * @param update  the update of an outdated server.
     * @return the notification.
     */
    public static @NotNull Notification createNotification(@NotNull Project project, @NotNull TemplateUpdate update) {
        String release = update.getUpdatedIn();
        // The content of a notification is HTML
        String serverName = StringUtil.escapeXmlEntities(update.getServerName());
        String content = release != null
                ? LanguageServerBundle.message("template.update.notification.content.release", serverName, release)
                : LanguageServerBundle.message("template.update.notification.content", serverName);
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                update.getNotificationTitle(), content, NotificationType.INFORMATION);
        notification.addAction(NotificationAction.create(
                LanguageServerBundle.message("template.update.action.showChanges"),
                (event, n) -> showChanges(getProject(event, project), update, n::expire)));
        if (update.hasBase()) {
            notification.addAction(NotificationAction.create(
                    LanguageServerBundle.message("template.update.action.apply"),
                    (event, n) -> apply(getProject(event, project), update, n::expire)));
        }
        notification.addAction(NotificationAction.createSimpleExpiring(
                LanguageServerBundle.message("template.update.action.ignore"),
                () -> {
                    if (update.isRegistered()) {
                        update.ignore();
                    }
                }));
        return notification;
    }

    private static @NotNull Project getProject(@NotNull AnActionEvent event, @NotNull Project project) {
        Project eventProject = event.getProject();
        return eventProject != null && !eventProject.isDisposed() ? eventProject : project;
    }

    /**
     * Shows the values which the template of the server changed, and which the server doesn't have, in the merge
     * window, and saves the result once the user accepted each value; a server which has them all takes the new base
     * at once.
     *
     * @param project the project.
     * @param update  the update of a server.
     * @param onDone  runs once the update is saved, or the server is no longer registered.
     */
    public static void showChanges(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull Runnable onDone) {
        if (!update.isRegistered()) {
            onDone.run();
            return;
        }
        TemplateMergeWindow.show(project, update, update.getChangedValues(),
                merged -> save(project, update, merged, onDone));
    }

    /**
     * Merges each value of a server with a base three-way, and saves the result at once if no value has a conflict,
     * or shows the values with a conflict in the merge window otherwise, and saves the result once the user accepted
     * each.
     *
     * @param project the project.
     * @param update  the update of a server with a base.
     * @param onDone  runs once the update is saved, or the server is no longer registered.
     */
    public static void apply(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull Runnable onDone) {
        if (!update.isRegistered() || !update.hasBase()) {
            onDone.run();
            return;
        }
        Map<String, String> merged = new LinkedHashMap<>();
        List<TemplateValue> conflicts = new ArrayList<>();
        for (var value : update.getValues()) {
            var result = value.merge();
            if (result.conflict()) {
                conflicts.add(value);
            } else {
                merged.put(value.name(), Objects.requireNonNull(result.value()));
            }
        }
        TemplateMergeWindow.show(project, update, conflicts, resolved -> {
            merged.putAll(resolved);
            save(project, update, merged, onDone);
        });
    }

    private static void save(@NotNull Project project,
                             @NotNull TemplateUpdate update,
                             @NotNull Map<String, String> merged,
                             @NotNull Runnable onDone) {
        if (!update.isRegistered()) {
            onDone.run();
            return;
        }
        // A JSON value which the user left broken in the merge window, as "{", would be saved, and the base moved
        // forward, while reading the value fails later: nothing is saved, and the notification stays. A value which the
        // update doesn't change, as one which the user broke before, keeps the server's text, and isn't saved anyway
        List<String> invalid = update.getValues().stream()
                .filter(TemplateValue::json)
                .filter(value -> {
                    String result = merged.get(value.name());
                    return result != null && !TemplateMerge.isSame(result, value.server(), true)
                            && !TemplateMerge.isValidJson(result);
                })
                .map(TemplateValue::title)
                .toList();
        if (!invalid.isEmpty()) {
            notifyFailed(project, update, LanguageServerBundle.message("template.update.invalidJson",
                    String.join(", ", invalid)));
            return;
        }
        boolean changed;
        try {
            changed = update.update(project, merged);
        } catch (IllegalArgumentException e) {
            // As mappings which the user merged into JSON which isn't that of mappings: the notification stays
            notifyFailed(project, update, Objects.requireNonNullElse(e.getMessage(), e.toString()));
            return;
        }
        String serverName = StringUtil.escapeXmlEntities(update.getServerName());
        String templateName = StringUtil.escapeXmlEntities(update.getTemplate().getName());
        notify(project, NotificationType.INFORMATION, changed
                ? LanguageServerBundle.message("template.update.applied", serverName, templateName)
                : LanguageServerBundle.message("template.update.nothing", serverName, templateName));
        onDone.run();
    }

    /**
     * Tells that nothing of the update of the server was saved, for the given reason.
     */
    private static void notifyFailed(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull String reason) {
        notify(project, NotificationType.ERROR, LanguageServerBundle.message("template.update.failed",
                StringUtil.escapeXmlEntities(update.getServerName()), StringUtil.escapeXmlEntities(reason)));
    }

    private static void notify(@Nullable Project project, @NotNull NotificationType type, @NotNull @Nls String content) {
        new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, content, type).notify(project);
    }
}
