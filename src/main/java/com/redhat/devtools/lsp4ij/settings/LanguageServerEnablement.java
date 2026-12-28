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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Switches a language server off, or on again, in its settings: in all projects of this IDE, or in one project, in the
 * user's own settings of that project, which aren't shared with the others who share the project. Unlike a stop, which
 * switches it off until the IDE restarts, the settings keep it off. A language server switched off in either scope
 * doesn't start, also not for a file that it serves, until it is switched on again in its settings or with Enable and
 * Start. Its definition and its language servers read the settings on each check, see
 * {@link LanguageServerDefinition#isDisabledInSettings(Project)}.
 */
@ApiStatus.Internal
public final class LanguageServerEnablement {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerEnablement.class);

    // The general notifications of LSP4IJ, see plugin.xml
    private static final String NOTIFICATION_GROUP_ID = "LSP4IJ general notifications";

    // The ids of user-defined language servers are UUIDs, which never start so
    private static final String PROJECT_FOLDER_KEY_PREFIX = "project-folder:";

    /**
     * The scope in which a language server is switched off or on in its settings.
     */
    public enum Scope {
        /**
         * All projects of this IDE: {@link DisabledLanguageServers.InAllProjects}.
         */
        ALL_PROJECTS,
        /**
         * One project: the user's own settings of that project, {@link DisabledLanguageServers.InProject}, which the
         * workspace file of the project keeps, out of version control.
         */
        PROJECT
    }

    private LanguageServerEnablement() {
    }

    /**
     * Returns the key of the given language server in the settings which switch it off: its id, except for a language
     * server which a project shares in its folder (#2588), whose key is its own, so that it is switched off or on apart
     * from the language server of the IDE with its id, which it replaces in its project only, and which comes back
     * there with its own switch once the project server is gone.
     *
     * @param definition the language server definition.
     * @return the key of the language server in the settings which switch it off.
     */
    public static @NotNull String enablementKey(@NotNull LanguageServerDefinition definition) {
        return definition instanceof ProjectUserDefinedLanguageServerDefinition
                ? PROJECT_FOLDER_KEY_PREFIX + definition.getId()
                : definition.getId();
    }

    /**
     * Returns the scope in which the language server of the IDE or of a plugin with the given id is switched off in its
     * settings, all projects first, and null if neither switches it off. Two lookups in immutable sets, as each check
     * of a language server reads it. For a language server which a project shares, whose key isn't its id,
     * {@link #getDisabledScope(LanguageServerDefinition, Project)} answers.
     *
     * @param languageServerId the language server id.
     * @param project          the project, or null for all projects only.
     * @return the scope in which the language server is switched off, and null if it isn't.
     */
    public static @Nullable Scope getDisabledScope(@NotNull String languageServerId, @Nullable Project project) {
        if (isDisabled(languageServerId, findStore(Scope.ALL_PROJECTS, project))) {
            return Scope.ALL_PROJECTS;
        }
        if (isDisabled(languageServerId, findStore(Scope.PROJECT, project))) {
            return Scope.PROJECT;
        }
        return null;
    }

    /**
     * Returns the scope in which the given language server is switched off in its settings, as
     * {@link #getDisabledScope(String, Project)} does, among the scopes which it has, see {@link #hasScope}, and by its
     * key, see {@link #enablementKey}: the settings of all projects don't switch off a language server which a project
     * shares, nor does the switch of the language server of the IDE with its id in the project.
     *
     * @param definition the language server definition.
     * @param project    the project, or null for all projects only.
     * @return the scope in which the language server is switched off, and null if it isn't.
     */
    public static @Nullable Scope getDisabledScope(@NotNull LanguageServerDefinition definition,
                                                   @Nullable Project project) {
        String key = enablementKey(definition);
        if (hasScope(definition, Scope.ALL_PROJECTS)
                && isDisabled(key, findStore(Scope.ALL_PROJECTS, project))) {
            return Scope.ALL_PROJECTS;
        }
        if (isDisabled(key, findStore(Scope.PROJECT, project))) {
            return Scope.PROJECT;
        }
        return null;
    }

    /**
     * Returns true if the given scope of the settings switches the given language server off or on. A language server
     * which a project shares in its folder (#2588) has the scope of its project only, the one project whose files it
     * serves.
     *
     * @param definition the language server definition.
     * @param scope      the scope.
     * @return true if the scope switches the language server off or on.
     */
    public static boolean hasScope(@NotNull LanguageServerDefinition definition, @NotNull Scope scope) {
        return scope == Scope.PROJECT || !(definition instanceof ProjectUserDefinedLanguageServerDefinition);
    }

    /**
     * Returns false if the given language server is switched off in the given scope of its settings, and true otherwise,
     * by its key, see {@link #enablementKey}. This is the flag of that scope only, not whether the language server may
     * run: the other scope, a stop or its plugin can keep it off all the same, see
     * {@link #getDisabledScope(LanguageServerDefinition, Project)} and {@link LanguageServerDefinition#isEnabled(Project)}.
     *
     * @param definition the language server definition.
     * @param scope      the scope.
     * @param project    the project, whose settings the project scope reads.
     * @return false if the language server is switched off in the given scope, and true otherwise.
     */
    public static boolean isEnabled(@NotNull LanguageServerDefinition definition,
                                    @NotNull Scope scope,
                                    @NotNull Project project) {
        return !isDisabled(enablementKey(definition), findStore(scope, project));
    }

    /**
     * Returns false if the language server of the IDE or of a plugin with the given id is switched off in the given
     * scope of its settings, and true otherwise, as {@link #isEnabled(LanguageServerDefinition, Scope, Project)} does
     * for a language server whose key is its id.
     *
     * @param languageServerId the language server id.
     * @param scope            the scope.
     * @param project          the project, whose settings the project scope reads.
     * @return false if the language server is switched off in the given scope, and true otherwise.
     */
    public static boolean isEnabled(@NotNull String languageServerId,
                                    @NotNull Scope scope,
                                    @NotNull Project project) {
        return !isDisabled(languageServerId, findStore(scope, project));
    }

    /**
     * Switches the given language server off or on in the given scope of its settings, which keep it so after a restart
     * of the IDE, and then tells the {@link LanguageServerEnablementListener#TOPIC} listeners. Switched off, it stops in
     * the projects of the scope, all open projects or the given one, as a stop does, and doesn't start there until it
     * is switched on again: the switch of the IDE session, which a stop changes, stays as it is. Switched on, which the
     * user does, it is switched on for the IDE session too, which undoes a stop, as Enable and Start does, and starts in
     * the projects of the scope for the open files that it serves, except where the other scope keeps it off. A failure
     * in one project doesn't keep it from stopping or starting in the others; it is logged and notified once. Nothing
     * changes if the settings already say so, nor in a scope which the language server hasn't, see {@link #hasScope}.
     * The settings keep it by its key, see {@link #enablementKey}, and the listeners are told its id.
     *
     * @param definition the language server definition.
     * @param scope      the scope.
     * @param enabled    false to switch the language server off, true to switch it on.
     * @param project    the project, whose settings the project scope changes.
     */
    public static void setEnabled(@NotNull LanguageServerDefinition definition,
                                  @NotNull Scope scope,
                                  boolean enabled,
                                  @NotNull Project project) {
        var store = hasScope(definition, scope) ? findStore(scope, project) : null;
        if (store == null || !store.setDisabled(enablementKey(definition), !enabled)) {
            return;
        }
        var projects = getProjects(scope, project);
        if (enabled) {
            switchOnAndStart(definition, projects, project);
        } else {
            stop(definition, projects, project);
            // Unless another open project needs it, nothing asks whether to install it anymore (#2924)
            ServerInstallerBase.withdrawUnwantedQuestion(definition.getServerInstaller());
        }
        fireEnablementChanged(definition.getId(), scope == Scope.PROJECT ? project : null, enabled);
    }

    /**
     * Returns true if the settings switch the given language server off in each open project, or, for one which a
     * project shares in its folder (#2588), in its project, the only one whose files it serves.
     *
     * @param definition the language server definition.
     * @return true if the language server is switched off in each open project which it can serve.
     */
    public static boolean isDisabledInOpenProjects(@NotNull LanguageServerDefinition definition) {
        var projects = definition instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                ? new Project[]{projectServer.getProject()}
                : ProjectManager.getInstance().getOpenProjects();
        return projects.length > 0 && Arrays.stream(projects).allMatch(definition::isDisabledInSettings);
    }

    /**
     * Switches the given language server on in both scopes of its settings, those which it has, see {@link #hasScope},
     * as Enable and Start does, which then switches it on for the IDE session and starts it in the given project. In
     * the other open projects, a language server switched on in all projects is switched on for the IDE session too,
     * and starts for the open files that it serves, except where its project scope keeps it off. The settings keep it
     * by its key, see {@link #enablementKey}.
     *
     * @param definition the language server definition.
     * @param project    the project of the Enable and Start.
     */
    public static void enableInAllScopes(@NotNull LanguageServerDefinition definition,
                                         @NotNull Project project) {
        String languageServerId = definition.getId();
        String key = enablementKey(definition);
        var projectStore = findStore(Scope.PROJECT, project);
        boolean inThisProject = projectStore != null && projectStore.setDisabled(key, false);
        var globalStore = hasScope(definition, Scope.ALL_PROJECTS) ? findStore(Scope.ALL_PROJECTS, project) : null;
        boolean inAllProjects = globalStore != null && globalStore.setDisabled(key, false);
        if (inAllProjects) {
            var otherProjects = getProjects(Scope.ALL_PROJECTS, project).stream()
                    .filter(p -> p != project)
                    .toList();
            switchOnAndStart(definition, otherProjects, project);
        }
        if (inThisProject) {
            fireEnablementChanged(languageServerId, project, true);
        }
        if (inAllProjects) {
            fireEnablementChanged(languageServerId, null, true);
        }
    }

    /**
     * Returns true if the user may switch the given language server off in its settings, which stops it: not when its
     * plugin doesn't let the user stop it, see {@link LSPClientFeatures#canStopServerByUser()}, as for Stop. The client
     * features of its language servers in the given project answer, and one which says no is enough. Without one,
     * client features created for the question answer, as the settings page creates them for the workspace folder
     * strategy: the definition creates them without starting anything.
     *
     * @param definition the language server definition.
     * @param project    the project.
     * @return true if the user may switch the language server off.
     */
    public static boolean canUserDisable(@NotNull LanguageServerDefinition definition, @NotNull Project project) {
        if (project.isDisposed()) {
            return false;
        }
        var languageServers = LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                .filter(languageServer -> definition.equals(languageServer.getServerDefinition()))
                .filter(languageServer -> !languageServer.isDisposed())
                .toList();
        if (!languageServers.isEmpty()) {
            return languageServers.stream()
                    .allMatch(languageServer -> languageServer.getClientFeatures().canStopServerByUser());
        }
        LSPClientFeatures clientFeatures = null;
        try {
            clientFeatures = definition.createClientFeatures();
            clientFeatures.setServerDefinition(definition);
            return clientFeatures.canStopServerByUser();
        } catch (RuntimeException e) {
            if (e instanceof ControlFlowException) {
                throw e;
            }
            // An answer which needs a language server: the default one of the client features
            LOGGER.debug("Cannot ask the client features of the language server '{}' whether the user can stop it",
                    definition.getId(), e);
            return true;
        } finally {
            if (clientFeatures != null) {
                clientFeatures.dispose();
            }
        }
    }

    private static boolean isDisabled(@NotNull String key, @Nullable DisabledLanguageServers store) {
        return store != null && store.isDisabled(key);
    }

    /**
     * Returns the store of the given scope, and null if there is none: without an application, as in a unit test, or
     * for a project which is disposed, whose language servers are disposed too.
     */
    private static @Nullable DisabledLanguageServers findStore(@NotNull Scope scope, @Nullable Project project) {
        return switch (scope) {
            case ALL_PROJECTS -> ApplicationManager.getApplication() != null
                    ? DisabledLanguageServers.InAllProjects.getInstance()
                    : null;
            case PROJECT -> project != null && !project.isDisposed()
                    ? DisabledLanguageServers.InProject.getInstance(project)
                    : null;
        };
    }

    /**
     * Returns the projects in which the language servers follow the given scope: the given project and the other open
     * projects for all projects, and the given project for the project scope. The default project has none.
     */
    private static @NotNull Set<Project> getProjects(@NotNull Scope scope, @NotNull Project project) {
        var projects = new LinkedHashSet<Project>();
        projects.add(project);
        if (scope == Scope.ALL_PROJECTS) {
            projects.addAll(List.of(ProjectManager.getInstance().getOpenProjects()));
        }
        projects.removeIf(p -> p.isDisposed() || p.isDefault());
        return projects;
    }

    private static void stop(@NotNull LanguageServerDefinition definition,
                             @NotNull Collection<Project> projects,
                             @NotNull Project origin) {
        forEachProject(definition, projects, origin, false,
                p -> LanguageServerManager.getInstance(p).stopAndRefreshEditorFeature(definition));
    }

    /**
     * Switches the given language server on for the IDE session in each given project where its settings don't keep
     * it off, as Enable and Start does, which undoes a stop, and starts it there for the open files that it serves, as
     * when it is added.
     */
    private static void switchOnAndStart(@NotNull LanguageServerDefinition definition,
                                         @NotNull Collection<Project> projects,
                                         @NotNull Project origin) {
        forEachProject(definition, projects, origin, true, p -> {
            if (!definition.isDisabledInSettings(p)) {
                definition.setEnabled(true, p);
                LanguageServiceAccessor.getInstance(p).findAndStartLanguageServerIfNeeded(definition, false, p);
            }
        });
    }

    /**
     * Runs the given stop or start in each given project, also when it fails in one of them, and then logs and notifies
     * the projects where it failed, once.
     */
    private static void forEachProject(@NotNull LanguageServerDefinition definition,
                                       @NotNull Collection<Project> projects,
                                       @NotNull Project origin,
                                       boolean start,
                                       @NotNull Consumer<Project> action) {
        List<Project> failedProjects = new ArrayList<>();
        RuntimeException failure = null;
        for (Project p : projects) {
            try {
                action.accept(p);
            } catch (RuntimeException e) {
                if (e instanceof ControlFlowException) {
                    // A cancellation, as of a ProcessCanceledException, isn't a failure
                    throw e;
                }
                failedProjects.add(p);
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            notifyFailure(definition, failedProjects, origin, start, failure);
        }
    }

    private static void notifyFailure(@NotNull LanguageServerDefinition definition,
                                      @NotNull List<Project> failedProjects,
                                      @NotNull Project origin,
                                      boolean start,
                                      @NotNull RuntimeException failure) {
        String projectNames = failedProjects.stream()
                .map(Project::getName)
                .collect(Collectors.joining(", "));
        LOGGER.warn("The language server '{}' could not be {} in: {}", definition.getId(), start ? "started" : "stopped",
                projectNames, failure);
        String message = LanguageServerBundle.message(start
                        ? "language.server.enablement.start.failed"
                        : "language.server.enablement.stop.failed",
                StringUtil.escapeXmlEntities(definition.getDisplayName()),
                StringUtil.escapeXmlEntities(projectNames));
        Notifications.Bus.notify(new Notification(NOTIFICATION_GROUP_ID, definition.getDisplayName(), message,
                NotificationType.ERROR), origin.isDisposed() ? null : origin);
    }

    private static void fireEnablementChanged(@NotNull String languageServerId,
                                              @Nullable Project project,
                                              boolean enabled) {
        ApplicationManager.getApplication().getMessageBus()
                .syncPublisher(LanguageServerEnablementListener.TOPIC)
                .enablementChanged(languageServerId, project, enabled);
    }
}
