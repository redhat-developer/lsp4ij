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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.client.SettingsHelper;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Merges the configurations of a language server in a project into the one which it gets.
 */
@ApiStatus.Internal
public final class LanguageServerConfigurations {

    private LanguageServerConfigurations() {
    }

    /**
     * Merges, from the lowest to the highest: the configuration of all projects, the settings of
     * {@code .vscode/settings.json}, and the configuration of the project. For a language server which the project
     * shares in {@code .lsp4ij/lsp}, whose folder has a configuration written for it in LSP4IJ, the settings of
     * {@code .vscode/settings.json} come below that one (#2920).
     *
     * @param definition     the language server.
     * @param project        the project.
     * @param vsCodeSettings the settings for the language server in {@code .vscode/settings.json}, or null if there are
     *                       none, or if they aren't used.
     * @return a new element, or null if the language server has no configuration.
     */
    public static @Nullable JsonElement merge(@NotNull LanguageServerDefinition definition,
                                              @NotNull Project project,
                                              @Nullable JsonObject vsCodeSettings) {
        String languageServerId = definition.getId();
        var globalSettings = UserDefinedLanguageServerStore.of(definition).getConfigurations();
        var settings = globalSettings.getLanguageServerSettings(languageServerId);
        boolean expandConfiguration = settings == null || settings.isExpandConfiguration();
        JsonElement configuration = globalSettings
                .getLanguageServerConfiguration(languageServerId, project, expandConfiguration);
        // The configuration of this project, read as the configuration of all projects is
        JsonElement projectConfiguration = project.isDisposed()
                ? null
                : ProjectLanguageServerSettings.getInstance(project)
                .getLanguageServerConfiguration(languageServerId, project, expandConfiguration);
        if (vsCodeSettings != null && !(definition instanceof ProjectUserDefinedLanguageServerDefinition)) {
            return VSCodeSettingsJson.merge(configuration, vsCodeSettings, projectConfiguration, expandConfiguration);
        }
        JsonElement merged = projectConfiguration != null
                ? SettingsHelper.mergeSettings(configuration, projectConfiguration)
                : configuration;
        return vsCodeSettings != null
                ? VSCodeSettingsJson.merge(null, vsCodeSettings, merged, expandConfiguration)
                : merged;
    }
}
