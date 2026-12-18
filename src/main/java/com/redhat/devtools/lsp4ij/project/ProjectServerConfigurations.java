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

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * The configurations of the language servers which a project shares in {@code .lsp4ij/lsp/} (#2588), as
 * {@code GlobalLanguageServerSettings} keeps those of the language servers of the IDE: the configuration of all
 * projects, its JSON Schema, the initialization options and the experimental capabilities of each, by its id, which
 * their files {@code settings.json}, {@code settings.schema.json}, {@code initializationOptions.json} and
 * {@code experimental.json} store. A change tells the listeners, as the language clients of the language servers, which
 * send {@code workspace/didChangeConfiguration} or restart their language server then.
 * <p>
 * The files of the folders are what is stored, so these settings aren't persisted: IntelliJ never loads or saves them,
 * as {@link ProjectLanguageServers} owns them rather than the component store. The debug port, trace and error
 * reporting of a language server are personal choices, which stay in the settings of the IDE and of the project.
 */
@ApiStatus.Internal
public final class ProjectServerConfigurations extends LanguageServerSettings {

    private final @NotNull Project project;

    ProjectServerConfigurations(@NotNull Project project) {
        this.project = project;
    }

    /**
     * Sets the configurations of the given language server to those of its model, without telling the listeners, as
     * when it is registered: it has no language client yet.
     */
    void put(@NotNull ProjectLanguageServerModel model) {
        var state = getState();
        if (state != null) {
            state.myState.put(model.id(), toSettings(model));
        }
    }

    /**
     * Sets the configurations of the given language server to those of its model, and tells the listeners which of
     * them changed, as the language client of the language server.
     */
    void update(@NotNull ProjectLanguageServerModel model) {
        var settings = toSettings(model);
        if (settings.getConfigurationContent() == null) {
            // An update keeps a null configuration, and clears an empty one, as a missing settings.json is none
            settings.setConfigurationContent("");
        }
        updateSettings(model.id(), settings, true);
    }

    /**
     * Forgets the configurations of the given language server, which was unregistered.
     */
    void remove(@NotNull String serverId) {
        var state = getState();
        if (state != null) {
            state.myState.remove(serverId);
        }
    }

    @Override
    protected @NotNull String getScope() {
        return "the language servers of the project '" + project.getName() + "'";
    }

    private static @NotNull LanguageServerDefinitionSettings toSettings(@NotNull ProjectLanguageServerModel model) {
        var settings = new LanguageServerDefinitionSettings();
        settings.setConfigurationContent(model.configuration());
        settings.setExpandConfiguration(model.expandConfiguration());
        settings.setConfigurationSchemaContent(model.configurationSchema());
        settings.setInitializationOptionsContent(model.initializationOptions());
        settings.setExperimentalContent(model.experimental());
        return settings;
    }
}
