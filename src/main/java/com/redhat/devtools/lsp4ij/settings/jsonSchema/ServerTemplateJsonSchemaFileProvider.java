/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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

import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

/**
 * JSON schema file provider for the {@code template.json} of the language servers, or of the debug adapters, which a
 * project shares in {@code .lsp4ij}. Both files have the same name, so the folder tells which schema one gets (#3056).
 */
class ServerTemplateJsonSchemaFileProvider extends AbstractLSPJsonSchemaFileSystemProvider {

    private static final String LANGUAGE_SERVER_SCHEMA_JSON_PATH = "/jsonSchema/languageServerTemplate.schema.json";
    private static final String DEBUG_ADAPTER_SCHEMA_JSON_PATH = "/jsonSchema/debugAdapterTemplate.schema.json";

    private final @NotNull String schemaPath;
    private final @NotNull String serversFolder;

    private ServerTemplateJsonSchemaFileProvider(@NotNull String jsonSchemaPath, @NotNull String serversFolder) {
        super(jsonSchemaPath, TEMPLATE_FILE_NAME);
        this.schemaPath = jsonSchemaPath;
        this.serversFolder = serversFolder;
    }

    /**
     * Returns the provider for {@code .lsp4ij/lsp/<language server>/template.json}.
     */
    static @NotNull ServerTemplateJsonSchemaFileProvider forLanguageServers() {
        return new ServerTemplateJsonSchemaFileProvider(LANGUAGE_SERVER_SCHEMA_JSON_PATH,
                ProjectServersLoader.LANGUAGE_SERVERS_FOLDER);
    }

    /**
     * Returns the provider for {@code .lsp4ij/dap/<debug adapter>/template.json}.
     */
    static @NotNull ServerTemplateJsonSchemaFileProvider forDebugAdapters() {
        return new ServerTemplateJsonSchemaFileProvider(DEBUG_ADAPTER_SCHEMA_JSON_PATH,
                ProjectServersLoader.DEBUG_ADAPTERS_FOLDER);
    }

    /**
     * Returns the path of the schema which the given file gets, and null if it isn't the {@code template.json} of a
     * shared language server or debug adapter.
     */
    static @Nullable String findSchemaPath(@NotNull VirtualFile file) {
        return Stream.of(forLanguageServers(), forDebugAdapters())
                .filter(provider -> provider.isAvailable(file))
                .map(provider -> provider.schemaPath)
                .findFirst()
                .orElse(null);
    }

    @Override
    public boolean isAvailable(@NotNull VirtualFile file) {
        if (!super.isAvailable(file)) {
            return false;
        }
        VirtualFile servers = parent(file.getParent());
        return isNamed(servers, serversFolder) && isNamed(parent(servers), ProjectServersLoader.FOLDER_NAME);
    }

    private static @Nullable VirtualFile parent(@Nullable VirtualFile file) {
        return file != null ? file.getParent() : null;
    }

    private static boolean isNamed(@Nullable VirtualFile file, @NotNull String name) {
        return file != null && name.equals(file.getName());
    }
}
