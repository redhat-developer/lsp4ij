/*******************************************************************************
 * Copyright (c) 2025 Red Hat Inc. and others.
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

import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;

/**
 * Language server settings for a given Language server definition stored in Project scope, in
 * {@code .idea/LanguageServersSettings.xml}, which a team that commits {@code .idea} shares.
 *
 * <ul>
 *     <li>Configuration of the project, merged over the configuration of all projects</li>
 *     <li>Debug port</li>
 *     <li>Suspend and wait for a debugger</li>
 *     <li>Trace LSP requests/responses/notifications</li>
 * </ul>
 */
@State(
        name = "LanguageServerSettingsState",
        storages = @Storage("LanguageServersSettings.xml")
)
public class ProjectLanguageServerSettings extends LanguageServerSettings {

    private final @NotNull Project project;

    /**
     * Creates the settings of the given project, as IntelliJ does for its service.
     *
     * @param project the project whose path macros, such as {@code $PROJECT_DIR$}, the configuration keeps.
     */
    public ProjectLanguageServerSettings(@NotNull Project project) {
        this.project = project;
    }

    public static ProjectLanguageServerSettings getInstance(@NotNull Project project) {
        return project.getService(ProjectLanguageServerSettings.class);
    }

    @Override
    public void loadState(@NotNull MyState state) {
        // The storage of the project expanded the path macros of the configuration of the project, as its
        // $PROJECT_DIR$, anywhere in its JSON, but only collapses a path which starts a value when it saves it: the
        // configuration shows, and is saved in the shared file, with its macros rather than with the paths of this
        // computer, as the command of a user-defined language server is (#2384)
        var macros = PathMacroManager.getInstance(project);
        state.myState.values().forEach(settings -> {
            String content = settings.getConfigurationContent();
            if (content != null) {
                settings.setConfigurationContent(macros.collapsePath(content, true));
            }
        });
        super.loadState(state);
    }
}
