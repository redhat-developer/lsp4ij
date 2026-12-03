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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Switches a language server off, or on again, in its settings: in all projects, in the application settings, or in
 * one project, in the user's own settings of that project, which aren't shared with the others who share the project.
 * Unlike a stop, which switches it off until the IDE restarts, the
 * settings keep it off. A language server switched off in either scope doesn't start, also not for a file that it
 * serves, until it is switched on again in its settings or with Enable and Start of the LSP Consoles. The check of its
 * definition, {@link LanguageServerDefinition#isEnabled(Project)}, reads the settings each time.
 */
@ApiStatus.Internal
public final class LanguageServerEnablement {

    /**
     * The scope in which a language server is switched off or on in its settings.
     */
    public enum Scope {
        /**
         * All projects: the application settings, {@link GlobalLanguageServerSettings}.
         */
        ALL_PROJECTS,
        /**
         * One project: the user's own settings of that project, {@link WorkspaceLanguageServerSettings}, which the
         * workspace file of the project keeps, out of version control.
         */
        PROJECT
    }

    private LanguageServerEnablement() {
    }

    /**
     * Returns the scope in which the given language server is switched off in its settings, all projects first, and
     * null if neither switches it off. Two map lookups, as each check of a language server definition reads it.
     *
     * @param languageServerId the language server id.
     * @param project          the project, or null for the application settings only.
     * @return the scope in which the language server is switched off, and null if it isn't.
     */
    public static @Nullable Scope getDisabledScope(@NotNull String languageServerId, @Nullable Project project) {
        if (!isEnabled(languageServerId, findSettings(Scope.ALL_PROJECTS, project))) {
            return Scope.ALL_PROJECTS;
        }
        if (!isEnabled(languageServerId, findSettings(Scope.PROJECT, project))) {
            return Scope.PROJECT;
        }
        return null;
    }

    /**
     * Returns false if the given language server is switched off in the given scope of its settings, and true otherwise.
     *
     * @param languageServerId the language server id.
     * @param scope            the scope.
     * @param project          the project, whose settings the project scope reads.
     * @return false if the language server is switched off in the given scope, and true otherwise.
     */
    public static boolean isEnabled(@NotNull String languageServerId,
                                    @NotNull Scope scope,
                                    @NotNull Project project) {
        return isEnabled(languageServerId, findSettings(scope, project));
    }

    /**
     * Switches the given language server off or on in the given scope of its settings, which keep it so after a restart
     * of the IDE. Switched off, it stops in the projects of the scope, all open projects or the given one, as a stop
     * does, and doesn't start there until it is switched on again: the switch of the IDE session, which a stop
     * changes, stays as it is. Switched on, it starts in the projects of the scope for the open files that it serves,
     * unless something else keeps it off there, as the other scope or a stop. Nothing changes if the settings already
     * say so.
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
        var settings = findSettings(scope, project);
        if (settings == null || !settings.setLanguageServerEnabled(definition.getId(), enabled)) {
            return;
        }
        for (Project p : getProjects(scope, project)) {
            if (enabled) {
                startIfEnabled(definition, p);
            } else {
                LanguageServerManager.getInstance(p).stopAndRefreshEditorFeature(definition);
            }
        }
    }

    /**
     * Switches the given language server on in both scopes of its settings, as Enable and Start of the LSP Consoles
     * does, which then starts it in the given project. In the other open projects, a language server switched on in all
     * projects starts for the open files that it serves, unless something else keeps it off there.
     *
     * @param definition the language server definition.
     * @param project    the project of the LSP Consoles.
     */
    public static void enableInAllScopes(@NotNull LanguageServerDefinition definition,
                                         @NotNull Project project) {
        var projectSettings = findSettings(Scope.PROJECT, project);
        if (projectSettings != null) {
            projectSettings.setLanguageServerEnabled(definition.getId(), true);
        }
        var globalSettings = findSettings(Scope.ALL_PROJECTS, project);
        if (globalSettings != null && globalSettings.setLanguageServerEnabled(definition.getId(), true)) {
            getProjects(Scope.ALL_PROJECTS, project).stream()
                    .filter(p -> p != project)
                    .forEach(p -> startIfEnabled(definition, p));
        }
    }

    private static boolean isEnabled(@NotNull String languageServerId, @Nullable LanguageServerSettings settings) {
        return settings == null || settings.isLanguageServerEnabled(languageServerId);
    }

    /**
     * Returns the settings of the given scope, and null if there are none: without an application, as in a unit test,
     * or for a project which is disposed, whose language servers are disposed too.
     */
    private static @Nullable LanguageServerSettings findSettings(@NotNull Scope scope, @Nullable Project project) {
        return switch (scope) {
            case ALL_PROJECTS -> ApplicationManager.getApplication() != null ? GlobalLanguageServerSettings.getInstance() : null;
            case PROJECT -> project != null && !project.isDisposed() ? WorkspaceLanguageServerSettings.getInstance(project) : null;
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

    /**
     * Starts the given language server in the given project for the open files that it serves, as when it is added,
     * if nothing keeps it off there.
     */
    private static void startIfEnabled(@NotNull LanguageServerDefinition definition, @NotNull Project project) {
        if (definition.isEnabled(project)) {
            LanguageServiceAccessor.getInstance(project).findAndStartLanguageServerIfNeeded(definition, false, project);
        }
    }
}
