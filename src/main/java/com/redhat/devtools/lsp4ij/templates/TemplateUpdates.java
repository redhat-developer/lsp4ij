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
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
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
 * values and the version of the template as its new base. A server which a project shares in {@code .lsp4ij} (#2588)
 * has them in the files of its folder, which the update writes, and which the team gets once they are committed: its
 * notification says so. Its project tells of it once after each load of its folders, rather than once per start of the
 * IDE, as a teammate's update, which a pull brings, may have updated it since.
 * <p>
 * Show changes and Apply take the values of the server, and the revision of its folder, as they begin: their save
 * writes nothing if the server was removed since, took another base, as from a teammate's update, or another template,
 * or has other values, as a pull which loaded while a merge window showed may bring, and tells the user why.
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
        return outdated(Stream.concat(languageServers, debugAdapters));
    }

    /**
     * Returns the updates of the user-defined language servers and debug adapters of the IDE, as
     * {@link #findOutdated()} does, then of those which the given project shares in {@code .lsp4ij}, which are offered
     * one.
     *
     * @param project the project.
     * @return the updates of the outdated servers of the IDE and of the project.
     */
    public static @NotNull List<TemplateUpdate> findOutdated(@NotNull Project project) {
        return Stream.of(findOutdated(), findOutdatedLanguageServers(project), findOutdatedDebugAdapters(project))
                .flatMap(List::stream)
                .toList();
    }

    /**
     * Returns the updates of the language servers which the given project shares in {@code .lsp4ij/lsp/}, which are
     * offered one.
     *
     * @param project the project.
     * @return the updates of the outdated language servers of the project.
     */
    public static @NotNull List<TemplateUpdate> findOutdatedLanguageServers(@NotNull Project project) {
        return outdated(ProjectLanguageServers.getSnapshot(project).getServerDefinitions().stream()
                .map(LanguageServerTemplateUpdate::of));
    }

    /**
     * Returns the updates of the debug adapters which the given project shares in {@code .lsp4ij/dap/}, which are
     * offered one.
     *
     * @param project the project.
     * @return the updates of the outdated debug adapters of the project.
     */
    public static @NotNull List<TemplateUpdate> findOutdatedDebugAdapters(@NotNull Project project) {
        return outdated(ProjectDebugAdapters.getSnapshot(project).getDebugAdapterServers().stream()
                .map(DebugAdapterTemplateUpdate::of));
    }

    private static @NotNull List<TemplateUpdate> outdated(@NotNull Stream<? extends TemplateUpdate> updates) {
        return updates
                .filter(Objects::nonNull)
                .filter(TemplateUpdate::isOutdated)
                .map(TemplateUpdate.class::cast)
                .toList();
    }

    /**
     * Creates the notification which says that the template of the given server was updated, with its actions: Show
     * changes, Apply for a server with a base, and Ignore this version. An action expires it once it is done, and
     * keeps it if the user cancels it, or if it can't save, as a folder which a project shares whose files have unsaved
     * changes. The notification of a server which a project shares says where, as its update changes the files there.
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
        String sharedFolder = update.getSharedFolder();
        if (sharedFolder != null) {
            content += "<br>" + LanguageServerBundle.message("language.server.project.template.update.shared",
                    StringUtil.escapeXmlEntities(sharedFolder));
        }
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
        notification.addAction(NotificationAction.create(
                LanguageServerBundle.message("template.update.action.ignore"),
                (event, n) -> ignore(getProject(event, project), update, n::expire)));
        return notification;
    }

    /**
     * Ignores the version of the template of the server, unless the update is no longer one of the server
     * ({@link TemplateUpdate#isCurrent()}): the server was removed, or took another base or another template, as from a
     * pull, whose own update, if it is offered one, the check of the load of the pull tells of. The version of the
     * template of this update would otherwise be written under the other template, whose update of the same release it
     * would ignore.
     *
     * @param project the project.
     * @param update  the update of a server.
     * @param onDone  runs once the version is ignored, or the update is no longer one of the server; not if the folder
     *                of a server which a project shares can't be written, which the user is told.
     */
    public static void ignore(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull Runnable onDone) {
        ignore(project, update, onDone, true);
    }

    private static void ignore(@NotNull Project project,
                               @NotNull TemplateUpdate update,
                               @NotNull Runnable onDone,
                               boolean mayRetry) {
        if (update.isCurrent()) {
            try {
                update.ignore();
            } catch (TemplateUpdate.NotSavedException e) {
                if (mayRetry && e.retryOnceRefreshed(() -> ignore(project, update, onDone, false))) {
                    return;
                }
                // The notification stays, to ignore it once the user saved the file, or loaded the pull
                notify(project, NotificationType.ERROR, LanguageServerBundle.message(
                        "language.server.project.template.ignore.failed",
                        StringUtil.escapeXmlEntities(update.getServerName()),
                        StringUtil.escapeXmlEntities(e.getMessage())));
                return;
            }
        }
        onDone.run();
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
     * @param onDone  runs once the update is saved, or is no longer one of the server, as the user is told.
     */
    public static void showChanges(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull Runnable onDone) {
        if (!isCurrent(project, update, onDone)) {
            return;
        }
        var snapshot = update.snapshot();
        TemplateMergeWindow.show(project, update, snapshot.getChangedValues(),
                merged -> save(project, update, snapshot, merged, onDone));
    }

    /**
     * Merges each value of a server with a base three-way, and saves the result at once if no value has a conflict,
     * or shows the values with a conflict in the merge window otherwise, and saves the result once the user accepted
     * each.
     *
     * @param project the project.
     * @param update  the update of a server with a base.
     * @param onDone  runs once the update is saved, or is no longer one of the server, as the user is told.
     */
    public static void apply(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull Runnable onDone) {
        if (!update.hasBase()) {
            onDone.run();
            return;
        }
        if (!isCurrent(project, update, onDone)) {
            return;
        }
        var snapshot = update.snapshot();
        Map<String, String> merged = new LinkedHashMap<>();
        List<TemplateValue> conflicts = new ArrayList<>();
        for (var value : snapshot.values()) {
            var result = value.merge();
            if (result.conflict()) {
                conflicts.add(value);
            } else {
                merged.put(value.name(), Objects.requireNonNull(result.value()));
            }
        }
        TemplateMergeWindow.show(project, update, conflicts, resolved -> {
            merged.putAll(resolved);
            save(project, update, snapshot, merged, onDone);
        });
    }

    /**
     * Returns true if the given update is still one of its server ({@link TemplateUpdate#isCurrent()}); tells the user
     * otherwise that nothing of it was saved, as the server was removed, or took another template, or another base, as
     * from a teammate's update which a pull brought, and runs the given action, as the update is over.
     */
    private static boolean isCurrent(@NotNull Project project, @NotNull TemplateUpdate update, @NotNull Runnable onDone) {
        if (update.isCurrent()) {
            return true;
        }
        notifyFailed(project, update, LanguageServerBundle.message(!update.isRegistered()
                ? "template.update.removed"
                : !update.hasItsTemplate() ? "template.update.otherTemplate" : "template.update.updatedMeanwhile"));
        onDone.run();
        return false;
    }

    private static void save(@NotNull Project project,
                             @NotNull TemplateUpdate update,
                             @NotNull TemplateUpdate.Snapshot snapshot,
                             @NotNull Map<String, String> merged,
                             @NotNull Runnable onDone) {
        save(project, update, snapshot, merged, onDone, true);
    }

    /**
     * Saves the given values of the update, and once more once the IDE has read the folder of a server which a project
     * shares, if it hadn't read it yet, as after a change made outside of the IDE and undone.
     */
    private static void save(@NotNull Project project,
                             @NotNull TemplateUpdate update,
                             @NotNull TemplateUpdate.Snapshot snapshot,
                             @NotNull Map<String, String> merged,
                             @NotNull Runnable onDone,
                             boolean mayRetry) {
        // As a pull which loaded while a merge window showed: the merged values, or the base of the update, would be
        // written over what it brought
        if (!isCurrent(project, update, onDone)) {
            return;
        }
        if (!snapshot.values().equals(update.getValues())) {
            // The notification stays, whose next action takes the values which the server has now
            String sharedFolder = update.getSharedFolder();
            notifyFailed(project, update, sharedFolder != null
                    ? LanguageServerBundle.message("language.server.project.failure.changed", sharedFolder)
                    : LanguageServerBundle.message("template.update.changedMeanwhile"));
            return;
        }
        // A JSON value which the user left broken in the merge window, as "{", would be saved, and the base moved
        // forward, while reading the value fails later: nothing is saved, and the notification stays. A value which the
        // update doesn't change, as one which the user broke before, keeps the server's text, and isn't saved anyway
        List<String> invalid = snapshot.values().stream()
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
            changed = update.update(project, snapshot, merged);
        } catch (TemplateUpdate.NotSavedException e) {
            if (mayRetry && e.retryOnceRefreshed(() -> save(project, update, snapshot, merged, onDone, false))) {
                return;
            }
            // As a file of the folder of a server which a project shares which has unsaved changes, or a folder which
            // changed since the action began: the notification stays, unless the server is gone
            String sharedFolder = update.getSharedFolder();
            if (e.isPartlyWritten() && sharedFolder != null) {
                notify(project, NotificationType.ERROR, LanguageServerBundle.message(
                        "language.server.project.template.update.partlyWritten",
                        StringUtil.escapeXmlEntities(update.getServerName()), StringUtil.escapeXmlEntities(sharedFolder),
                        StringUtil.escapeXmlEntities(e.getMessage())));
            } else {
                notifyFailed(project, update, e.getMessage());
            }
            if (!update.isRegistered()) {
                onDone.run();
            }
            return;
        } catch (IllegalArgumentException e) {
            // As mappings which the user merged into JSON which isn't that of mappings: the notification stays
            notifyFailed(project, update, Objects.requireNonNullElse(e.getMessage(), e.toString()));
            return;
        }
        // Written: a server which a project shares which was unregistered once its folder was written, as by a
        // listener of the write, left the update in its folder, which the server of its next load takes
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
