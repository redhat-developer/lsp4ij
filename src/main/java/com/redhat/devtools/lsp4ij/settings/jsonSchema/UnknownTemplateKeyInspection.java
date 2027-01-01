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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ProblemsHolder;
import com.intellij.json.psi.JsonArray;
import com.intellij.json.psi.JsonElementVisitor;
import com.intellij.json.psi.JsonFile;
import com.intellij.json.psi.JsonProperty;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiElementVisitor;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Marks the keys which LSP4IJ doesn't know in the {@code template.json} of the language servers and debug adapters that
 * a project shares in {@code .lsp4ij}, such as a misspelt one (#3064).
 * <p>
 * The schema of the file allows them, as the file may be written for a newer LSP4IJ, and IntelliJ can only mark them as
 * not allowed. The known keys are those of the schema.
 */
@ApiStatus.Internal
public class UnknownTemplateKeyInspection extends LocalInspectionTool {

    /**
     * The key with which other editors find the schema of a JSON file.
     */
    private static final String SCHEMA_KEY = "$schema";
    private static final String DEFINITIONS = "#/definitions/";

    private final Map<String, JsonObject> schemas = new ConcurrentHashMap<>();

    @Override
    public @NotNull PsiElementVisitor buildVisitor(@NotNull ProblemsHolder holder, boolean isOnTheFly) {
        var file = holder.getFile().getVirtualFile();
        String schemaPath = file != null ? ServerTemplateJsonSchemaFileProvider.findSchemaPath(file) : null;
        if (schemaPath == null) {
            return PsiElementVisitor.EMPTY_VISITOR;
        }
        var root = schemas.computeIfAbsent(schemaPath, UnknownTemplateKeyInspection::readSchema);
        return new JsonElementVisitor() {
            @Override
            public void visitProperty(@NotNull JsonProperty property) {
                var schema = findSchema(property.getParent(), root);
                if (schema != null && isUnknown(property.getName(), schema)) {
                    holder.registerProblem(property.getNameElement(),
                            LanguageServerBundle.message("inspection.template.unknown.key", property.getName()));
                }
            }
        };
    }

    private static boolean isUnknown(@NotNull String key, @NotNull JsonObject schema) {
        var properties = schema.getAsJsonObject("properties");
        // Without a named key they are free, as the names of environment variables. An object whose other keys must be
        // strings, as the commands by OS, still has named ones
        return properties != null && !properties.isEmpty() && !properties.has(key) && !SCHEMA_KEY.equals(key);
    }

    /**
     * Returns the part of the schema which describes the given value, and null if none does, as in an unknown key.
     */
    private static @Nullable JsonObject findSchema(@NotNull PsiElement value, @NotNull JsonObject root) {
        var parent = value.getParent();
        if (parent instanceof JsonFile) {
            return root;
        }
        if (parent instanceof JsonArray) {
            var schema = findSchema(parent, root);
            return schema != null ? resolve(schema.getAsJsonObject("items"), root) : null;
        }
        if (parent instanceof JsonProperty property) {
            var schema = findSchema(property.getParent(), root);
            var properties = schema != null ? schema.getAsJsonObject("properties") : null;
            return properties != null ? resolve(properties.getAsJsonObject(property.getName()), root) : null;
        }
        return null;
    }

    private static @Nullable JsonObject resolve(@Nullable JsonObject schema, @NotNull JsonObject root) {
        if (schema == null || !schema.has("$ref")) {
            return schema;
        }
        String name = schema.get("$ref").getAsString().substring(DEFINITIONS.length());
        return root.getAsJsonObject("definitions").getAsJsonObject(name);
    }

    private static @NotNull JsonObject readSchema(@NotNull String path) {
        try (var schema = new InputStreamReader(Objects.requireNonNull(
                UnknownTemplateKeyInspection.class.getResourceAsStream(path), path), StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(schema).getAsJsonObject();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
