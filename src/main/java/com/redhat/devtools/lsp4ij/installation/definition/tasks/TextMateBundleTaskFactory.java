/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.textmate.InstalledTextMateBundles.Bundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Creates the {@code textMateBundle} task (#3045):
 *
 * <pre>
 * "textMateBundle": {
 *   "name": "Install Expert TextMate grammars",
 *   "bundle": "elixir",
 *   "files": ["*.ex", "*.exs"],
 *   "url": "https://.../extension.vsix",
 *   "sha256": "..."
 * }
 * </pre>
 */
@ApiStatus.Internal
public final class TextMateBundleTaskFactory extends InstallerTaskFactoryBase {

    @Override
    protected @NotNull InstallerTask create(@Nullable String id,
                                            @Nullable String name,
                                            @Nullable InstallerTask onFail,
                                            @Nullable InstallerTask onSuccess,
                                            @NotNull JsonObject json,
                                            @NotNull ServerInstallerDescriptor serverInstallerDescriptor) {
        Bundle bundle = null;
        String error = null;
        try {
            bundle = new Bundle(getRequired(json, "bundle"), getRequired(json, "url"), getRequired(json, "sha256"),
                    getFiles(json));
        } catch (IllegalArgumentException e) {
            error = e.getMessage();
        }
        return new TextMateBundleTask(id, name, onFail, onSuccess, bundle, error, serverInstallerDescriptor);
    }

    private static @NotNull String getRequired(@NotNull JsonObject json, @NotNull String key) {
        String value = JSONUtils.getString(json, key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("the task has no '" + key + "'");
        }
        return value;
    }

    private static @NotNull List<String> getFiles(@NotNull JsonObject json) {
        List<String> files = new ArrayList<>();
        if (json.get("files") instanceof JsonArray array) {
            for (var file : array) {
                if (file.isJsonPrimitive() && file.getAsJsonPrimitive().isString()) {
                    files.add(file.getAsString());
                }
            }
        }
        if (files.isEmpty()) {
            throw new IllegalArgumentException("the task has no 'files'");
        }
        return files;
    }
}
