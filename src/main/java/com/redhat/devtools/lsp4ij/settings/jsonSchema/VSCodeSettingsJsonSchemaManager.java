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
package com.redhat.devtools.lsp4ij.settings.jsonSchema;

import com.intellij.json.JsonFileType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightVirtualFile;
import com.jetbrains.jsonSchema.ide.JsonSchemaService;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.ServerSchema;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Map;

/**
 * Has the IDE make the JSON Schema of {@code .vscode/settings.json} again when a user-defined language server is added,
 * removed or gets another JSON Schema (#2920): the IDE keeps the schema of a file until then.
 */
@ApiStatus.Internal
public final class VSCodeSettingsJsonSchemaManager implements Disposable {

    private static final String SCHEMA_FILE_NAME = "vscode.settings.schema.json";

    private final @NotNull Project project;
    // Whether the IDE has asked for the schema
    private volatile boolean asked;
    // The JSON Schemas which the schema file is made of, both null until then
    private volatile Map<ServerSchema, String> schemas;
    private VirtualFile schemaFile;

    private final LanguageServerDefinitionListener definitionListener = new LanguageServerDefinitionListener() {
        @Override
        public void handleAdded(@NotNull LanguageServerAddedEvent event) {
            serversChanged();
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
            serversChanged();
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            // The JSON Schema isn't in the definition: the listener of the settings hears of it
            if (event.clientConfigurationContentChanged) {
                // Which can declare the names of the settings in the file
                serversChanged();
            }
        }
    };

    private final LanguageServerSettingsListener settingsListener = event -> {
        if (event.configurationSchemaContentChanged()) {
            serversChanged();
        }
    };

    public VSCodeSettingsJsonSchemaManager(@NotNull Project project) {
        this.project = project;
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(definitionListener);
        GlobalLanguageServerSettings.getInstance().addSettingsListener(settingsListener);
        var projectServers = ProjectLanguageServers.getInstance(project);
        projectServers.addLanguageServerDefinitionListener(definitionListener);
        projectServers.getStore().getConfigurations().addSettingsListener(settingsListener);
    }

    static @NotNull VSCodeSettingsJsonSchemaManager getInstance(@NotNull Project project) {
        return project.getService(VSCodeSettingsJsonSchemaManager.class);
    }

    public @NotNull Project getProject() {
        return project;
    }

    /**
     * Returns the JSON Schema of the file for the language servers which are there now. It is the same file as long as
     * they have the same JSON Schemas, as the IDE keeps what it has read of each file.
     */
    synchronized @NotNull VirtualFile getSchemaFile() {
        // Before the read: a language server which is added after it makes the IDE ask again
        asked = true;
        Map<ServerSchema, String> current = project.isDisposed() ? Map.of()
                : VSCodeSettings.getInstance(project).getSchemas();
        if (schemaFile == null || !current.equals(schemas)) {
            schemas = current;
            schemaFile = new LightVirtualFile(SCHEMA_FILE_NAME, JsonFileType.INSTANCE,
                    VSCodeSettingsSchema.create(current));
        }
        return schemaFile;
    }

    private void serversChanged() {
        if (!asked) {
            return;
        }
        // Later: a listener can be told before the settings of a new language server are there
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!VSCodeSettings.getInstance(project).getSchemas().equals(schemas)) {
                // The IDE ignores it while it asks for the schemas, which it does in a read action
                WriteAction.run(() -> JsonSchemaService.Impl.get(project).reset());
            }
        }, ModalityState.nonModal(), project.getDisposed());
    }

    @Override
    public void dispose() {
        LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(definitionListener);
        GlobalLanguageServerSettings.getInstance().removeSettingsListener(settingsListener);
        // The listeners of the language servers of the project end with the project
    }
}
