/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Listener used to push the user defined configuration to language server with 'workspaceService/didChangeConfiguration' by tracking :
 *
 * <ul>
 *     <li>when a configuration changes</li>
 * </ul>
 */
public class SettingsLanguageListener implements LanguageServerSettingsListener {

    private final @NotNull LanguageClientImpl client;

    private final @NotNull Project project;

    public SettingsLanguageListener(@NotNull LanguageClientImpl client,
                                    @NotNull Project project) {
        this.client = client;
        this.project = project;
    }

    @Override
    public void handleChanged(@NotNull LanguageServerSettingsChangedEvent event) {
        if (Objects.equals(event.languageServerId(), client.getServerDefinition().getId())) {
            if (event.serverTraceChanged()) {
                // The trace of the language server follows its Trace setting, which the initialize request sends at
                // its start
                client.sendServerTrace();
            }
            if (event.initializationOptionsContentChanged() || event.experimentalContentChanged()) {
                // initializationOption has changed:
                // Try to get the user defined initializationOption and
                // restart all started language servers
                // which matches the server definition.
                restartLanguageServer();
            } else if (event.configurationContentChanged() || event.expandConfigurationChanged()
                    || event.configurationSchemaContentChanged() && isVSCodeSettingsOutdated()) {
                // Case 2: configuration has changed, or whether its dotted keys are expanded:
                // Try to get the user defined configuration and
                // push it with 'workspaceService/didChangeConfiguration' to the all started language servers
                // which matches the server definition.
                var configurationFeature = client.getClientFeatures().getConfigurationFeature();
                switch (configurationFeature.getOnConfigurationChanged()) {
                    case RESTART_LANGUAGE_SERVER -> restartLanguageServer();
                    case CALL_DID_CHANGE_CONFIGURATION -> client.triggerChangeConfiguration();
                    case IGNORE -> {
                        // Do nothing
                    }
                }
            }
        }
    }

    /**
     * Returns true if the JSON Schema, which changed, gives the language server other settings of
     * {@code .vscode/settings.json}, as it has other sections (#2920).
     */
    private boolean isVSCodeSettingsOutdated() {
        return client.getServerDefinition() instanceof UserDefinedLanguageServerDefinition definition
                && !project.isDefault() && !project.isDisposed()
                && VSCodeSettings.getInstance(project).isOutdated(definition);
    }

    private void restartLanguageServer() {
        if (project.isDefault() || project.isDisposed()) {
            return;
        }
        LanguageServiceAccessor.getInstance(project)
                .getStartedServers()
                .forEach(ls -> {
                    // Each language server has this listener, and restarts only itself
                    if (ls == client.getServerWrapper()) {
                        ls.restart();
                    }
                });
    }

}
