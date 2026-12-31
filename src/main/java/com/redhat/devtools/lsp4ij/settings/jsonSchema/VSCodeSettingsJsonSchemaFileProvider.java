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

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import org.jetbrains.annotations.NotNull;

/**
 * JSON Schema provider for the {@code .vscode/settings.json} of the project, with the settings of its user-defined
 * language servers (#2920). {@link VSCodeSettingsJsonSchemaManager} replaces it when they change.
 */
final class VSCodeSettingsJsonSchemaFileProvider extends AbstractLSPJsonSchemaFileProvider {

    private final @NotNull VSCodeSettingsJsonSchemaManager manager;
    private VirtualFile schemaFile;

    VSCodeSettingsJsonSchemaFileProvider(@NotNull VSCodeSettingsJsonSchemaManager manager) {
        super("LSP4IJ .vscode/settings.json");
        this.manager = manager;
    }

    @Override
    public boolean isAvailable(@NotNull VirtualFile file) {
        Project project = manager.getProject();
        return !project.isDisposed() && VSCodeSettings.getInstance(project).isSettingsFile(file);
    }

    @Override
    public synchronized @NotNull VirtualFile getSchemaFile() {
        if (schemaFile == null) {
            schemaFile = manager.getSchemaFile();
        }
        return schemaFile;
    }
}
