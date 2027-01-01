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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettingNames;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.ServerSchema;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettingsJson;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Makes one JSON Schema for {@code .vscode/settings.json} of those of the configurations of the language servers
 * (#2920). It allows any other key, which can be a setting of VS Code or of an extension which LSP4IJ doesn't know.
 */
final class VSCodeSettingsSchema {

    private static final Logger LOGGER = LoggerFactory.getLogger(VSCodeSettingsSchema.class);

    /**
     * The most settings of a language server which have a dotted key: definitions which refer to others twice each can
     * make millions of a small schema. The settings in the objects are all there.
     */
    static final int MAX_SETTINGS = 20_000;

    private static final String PROPERTIES = "properties";
    private static final String DEFINITIONS = "definitions";
    private static final String ANY_OF = "anyOf";
    private static final String REF = "$ref";
    private static final String DESCRIPTION = "description";

    private VSCodeSettingsSchema() {
    }

    /**
     * Returns the schema with the settings of the given ones. A setting in an object, as {@code verboseOutput}
     * in {@code gopls}, is there with its dotted key too, {@code gopls.verboseOutput}, as LSP4IJ reads both.
     *
     * @param schemas the JSON Schemas, with the name of their language server. One which isn't valid is
     *                left out.
     */
    static @NotNull String create(@NotNull Map<ServerSchema, String> schemas) {
        var properties = new JsonObject();
        var definitions = new JsonObject();
        for (var content : schemas.entrySet()) {
            JsonObject schema = parse(content.getKey().content(), content.getValue());
            if (schema == null || !(schema.get(PROPERTIES) instanceof JsonObject own)) {
                continue;
            }
            var declared = content.getKey().declared();
            Map<String, JsonElement> settings = new LinkedHashMap<>();
            own.entrySet().stream()
                    .filter(entry -> declared != null || VSCodeSettingsJson.isOfLanguageServer(entry.getKey()))
                    .forEach(entry -> settings.put(entry.getKey(), entry.getValue()));
            own.entrySet().stream()
                    .filter(entry -> settings.containsKey(entry.getKey()))
                    .forEach(entry -> addDottedKeys(entry.getKey(), entry.getValue(), schema, Set.of(), settings));
            // The whole schema is a definition of the new one, for the references to a part of it
            String definition = "server" + definitions.size();
            if (moveReferences(schema, "#/" + DEFINITIONS + "/" + definition)) {
                schema.remove("$id");
                schema.remove("$schema");
                definitions.add(definition, schema);
            }
            (declared != null ? rename(settings, declared) : settings)
                    .forEach((key, setting) -> add(properties, key, setting));
        }
        var result = new JsonObject();
        result.addProperty("$schema", "http://json-schema.org/draft-07/schema#");
        result.addProperty("type", "object");
        result.add(PROPERTIES, properties);
        result.add(DEFINITIONS, definitions);
        return result.toString();
    }

    /**
     * Returns those of the given settings which the language server declares, with their names in the file.
     */
    private static @NotNull Map<String, JsonElement> rename(@NotNull Map<String, JsonElement> settings,
                                                            @NotNull VSCodeSettingNames declared) {
        Map<String, JsonElement> renamed = new LinkedHashMap<>();
        declared.names().forEach((name, serverName) -> settings.forEach((key, setting) -> {
            if (key.equals(serverName) || key.startsWith(serverName + ".")) {
                renamed.putIfAbsent(name + key.substring(serverName.length()), setting);
            }
        }));
        return renamed;
    }

    private static @Nullable JsonObject parse(@NotNull String schema, @NotNull String serverName) {
        try {
            return JsonParser.parseString(schema) instanceof JsonObject object ? object : null;
        } catch (JsonParseException e) {
            LOGGER.warn("The JSON Schema of the configuration of {} isn't valid, and .vscode/settings.json has no"
                    + " completion of its settings: {}", serverName, e.getMessage());
            return null;
        }
    }

    /**
     * Makes the references to the schema itself in the given element references to the given place.
     *
     * @return true if there is one.
     */
    private static boolean moveReferences(@NotNull JsonElement element, @NotNull String place) {
        boolean moved = false;
        if (element instanceof JsonObject object) {
            if (object.get(REF) instanceof JsonElement reference && reference.isJsonPrimitive()
                    && reference.getAsString().startsWith("#")) {
                object.addProperty(REF, place + reference.getAsString().substring(1));
                moved = true;
            }
            for (var entry : object.entrySet()) {
                moved |= moveReferences(entry.getValue(), place);
            }
        } else if (element instanceof JsonArray array) {
            for (var item : array) {
                moved |= moveReferences(item, place);
            }
        }
        return moved;
    }

    /**
     * Adds the settings in the given one with their dotted keys.
     *
     * @param references the references which led to the setting: a definition can have itself in it.
     */
    private static void addDottedKeys(@NotNull String key,
                                      @NotNull JsonElement setting,
                                      @NotNull JsonObject schema,
                                      @NotNull Set<String> references,
                                      @NotNull Map<String, JsonElement> settings) {
        if (setting instanceof JsonObject object && object.get(REF) instanceof JsonPrimitive reference) {
            String path = reference.getAsString();
            JsonElement definition = references.contains(path) ? null : find(schema, path);
            if (definition != null) {
                addDottedKeys(key, definition, schema, ContainerUtil.union(references, Set.of(path)), settings);
            }
            return;
        }
        if (setting instanceof JsonObject object && object.get(PROPERTIES) instanceof JsonObject members) {
            for (var member : members.entrySet()) {
                if (settings.size() >= MAX_SETTINGS) {
                    return;
                }
                String dotted = key + "." + member.getKey();
                settings.putIfAbsent(dotted, member.getValue());
                addDottedKeys(dotted, member.getValue(), schema, references, settings);
            }
        }
    }

    /**
     * Returns the part of the schema which the given reference is to, or null if it isn't a path in it.
     */
    private static @Nullable JsonElement find(@NotNull JsonObject schema, @NotNull String reference) {
        if (!reference.startsWith("#/")) {
            return null;
        }
        JsonElement found = schema;
        for (String name : reference.substring(2).split("/")) {
            found = found instanceof JsonObject object ? object.get(name) : null;
        }
        return found;
    }

    /**
     * Adds a setting, which another language server may have too: a value is right if it is for one of them.
     */
    private static void add(@NotNull JsonObject properties, @NotNull String key, @NotNull JsonElement setting) {
        JsonElement existing = properties.get(key);
        if (existing == null) {
            properties.add(key, setting);
        } else if (!existing.equals(setting)) {
            var both = new JsonObject();
            if (existing instanceof JsonObject object && object.has(DESCRIPTION)) {
                both.add(DESCRIPTION, object.get(DESCRIPTION));
            }
            var choices = new JsonArray();
            choices.add(existing);
            choices.add(setting);
            both.add(ANY_OF, choices);
            properties.add(key, both);
        }
    }
}
