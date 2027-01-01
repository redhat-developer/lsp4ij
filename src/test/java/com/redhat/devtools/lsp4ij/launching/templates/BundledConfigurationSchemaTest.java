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
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.LSPServerConfigurationJsonSchemaManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The client settings, the settings and the debug configurations of the bundled templates follow their schemas, and the
 * schemas of the settings are schemas themselves (#3058).
 */
public class BundledConfigurationSchemaTest extends JsonSchemaTestCase {

    private static final String CLIENT_SETTINGS_SCHEMA = "/jsonSchema/clientSettings.schema.json";
    private static final List<String> OWN_SCHEMAS = List.of(CLIENT_SETTINGS_SCHEMA,
            "/jsonSchema/debugAdapterTemplate.schema.json",
            "/jsonSchema/installerSettings.schema.json",
            "/jsonSchema/languageServerTemplate.schema.json",
            "/jsonSchema/workspaceFolders.schema.json");
    private static final String DRAFT_7 = "http://json-schema.org/draft-07/schema#";

    /**
     * The template whose schema is empty, so that nothing checks its settings.
     */
    private static final Set<String> WITHOUT_KEYS = Set.of("lsp/vscode-eslint-language-server/settings.json");

    private final @NotNull List<Integer> usedProviders = new ArrayList<>();

    public BundledConfigurationSchemaTest() {
        super(CLIENT_SETTINGS_SCHEMA);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            usedProviders.forEach(LSPServerConfigurationJsonSchemaManager.getInstance(getProject())::reset);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheClientSettingsFollowTheirSchema() throws Exception {
        var schema = readSchema(CLIENT_SETTINGS_SCHEMA);
        var files = BundledTemplateCommandsTest.bundledTexts("clientSettings\\.json");
        assertTrue("the client settings: " + files.keySet(), files.size() > 40);
        var problems = new TreeMap<String, List<String>>();
        files.forEach((file, text) -> {
            var found = new ArrayList<>(problemsOf(file, text));
            found.addAll(unknownKeys(text, schema));
            putIfAny(problems, file, found);
        });
        assertEquals("the problems of the client settings", Map.of(), problems);
    }

    public void testTheSettingsFollowTheSchemaOfTheirTemplate() throws Exception {
        var schemas = BundledTemplateCommandsTest.bundledTexts("settings\\.schema\\.json");
        assertTrue("the schemas: " + schemas.keySet(), schemas.size() > 30);
        var settings = BundledTemplateCommandsTest.bundledTexts("settings\\.json");
        var problems = new TreeMap<String, List<String>>();
        var unchecked = new TreeSet<String>();
        schemas.forEach((schemaFile, schema) -> {
            String file = schemaFile.replace("settings.schema.json", "settings.json");
            String text = settings.get(file);
            if (text == null) {
                putIfAny(problems, schemaFile, List.of("no settings.json"));
                return;
            }
            var found = new ArrayList<>(problemsOfSettings(text, schema));
            found.addAll(unknownKeys(text, parse(schema)));
            putIfAny(problems, file, found);
            if (!parse(schema).has("properties") && !parse(text).isEmpty()) {
                unchecked.add(file);
            }
        });
        assertEquals("the problems of the settings", Map.of(), problems);
        assertEquals("the settings whose schema has no keys", WITHOUT_KEYS, unchecked);
    }

    /**
     * The preferences of TypeScript which take a boolean or a string took no value at all, as their type was an object.
     */
    public void testTheSchemaOfTypeScriptTakesItsPreferencesForTheOrderOfImports() throws Exception {
        String schema = BundledTemplateCommandsTest.bundledTexts("settings\\.schema\\.json")
                .get("lsp/typescript-language-server/settings.schema.json");
        assertNotNull(schema);
        assertEquals(List.of(), problemsOfSettings("""
                { "typescript": { "preferences": {
                  "organizeImportsIgnoreCase": "auto", "organizeImportsCaseFirst": false
                } } }
                """, schema));
        assertEquals(List.of(), problemsOfSettings("""
                { "typescript": { "preferences": {
                  "organizeImportsIgnoreCase": true, "organizeImportsCaseFirst": "upper"
                } } }
                """, schema));
        assertSize(1, problemsOfSettings("""
                { "typescript": { "preferences": { "organizeImportsCaseFirst": "middle" } } }
                """, schema));
    }

    /**
     * The settings of the TypeScript language server which are for no language were marked as not allowed (#3062).
     */
    public void testTheSchemaOfTypeScriptTakesTheSettingsOfNoLanguage() throws Exception {
        String schema = BundledTemplateCommandsTest.bundledTexts("settings\\.schema\\.json")
                .get("lsp/typescript-language-server/settings.schema.json");
        assertNotNull(schema);
        String settings = """
                {
                  "diagnostics": { "ignoredCodes": [6133], "eagerClear": true },
                  "implicitProjectConfiguration": {
                    "checkJs": true, "experimentalDecorators": true, "module": "NodeNext", "strict": false,
                    "strictFunctionTypes": false, "strictNullChecks": false, "target": "ES2022"
                  }
                }
                """;
        assertEquals(List.of(), problemsOfSettings(settings, schema));
        assertEquals("each is described", List.of(), unknownKeys(settings, parse(schema)));
        assertSize(1, problemsOfSettings("""
                { "diagnostics": { "ignoredCodes": ["6133"] } }
                """, schema));
        assertSize(1, problemsOfSettings("""
                { "implicitProjectConfiguration": { "checkJs": "yes" } }
                """, schema));
    }

    public void testEverySchemaIsASchema() throws Exception {
        var schemas = BundledTemplateCommandsTest.bundledTexts("settings\\.schema\\.json");
        for (String path : OWN_SCHEMAS) {
            schemas.put(path.substring(1), readSchema(path).toString());
        }
        var problems = new TreeMap<String, List<String>>();
        schemas.forEach((file, text) -> putIfAny(problems, file, problemsOfSchema(file, text)));
        assertEquals("the problems of the schemas", Map.of(), problems);
    }

    /**
     * A debug configuration has a name, which the run configuration shows, and the request which it sends. The other
     * keys are those of its debug adapter. An attach.json may launch, as those of Godot do.
     */
    public void testADebugConfigurationHasANameAndARequest() throws Exception {
        var files = BundledTemplateCommandsTest.bundledTexts("(launch|attach)(\\..*)?\\.json");
        assertTrue("the debug configurations: " + files.keySet(), files.size() > 30);
        var problems = new TreeMap<String, List<String>>();
        files.forEach((file, text) -> {
            var configuration = parse(text);
            var found = new ArrayList<String>();
            String name = string(configuration, "name");
            if (name == null || name.isBlank()) {
                found.add("no name");
            }
            String request = string(configuration, "request");
            if (request == null || !Set.of("launch", "attach").contains(request)) {
                found.add("request: " + request);
            }
            putIfAny(problems, file, found);
        });
        assertEquals("the problems of the debug configurations", Map.of(), problems);
    }

    /**
     * The checks above find what they are for.
     */
    public void testTheChecksFindAMistake() {
        String schema = """
                {
                  "$schema": "http://json-schema.org/draft-07/schema#",
                  "properties": {
                    "css.validate": { "type": "boolean" },
                    "css": { "$ref": "#/definitions/css" },
                    "free": { "type": "object" },
                    "selector": { "type": "array", "items": { "properties": { "language": { "type": "string" } } } }
                  },
                  "definitions": { "css": { "properties": { "trace": { "type": "string" } } } }
                }
                """;
        assertEquals(List.of(), problemsOfSettings("{ \"css.validate\": true }", schema));
        assertSize(1, problemsOfSettings("{ \"css.validate\": \"yes\" }", schema));

        assertEquals(List.of(), unknownKeys("""
                { "css.validate": true, "css": { "validate": true, "trace": "off" }, "free": { "any": 1 } }
                """, parse(schema)));
        assertEquals(List.of(), unknownKeys("{ \"selector\": [ { \"language\": \"rust\" } ] }", parse(schema)));
        assertEquals(List.of("unknown key: selector.langauge"),
                unknownKeys("{ \"selector\": [ { \"langauge\": \"rust\" } ] }", parse(schema)));
        assertEquals(List.of("unknown key: css.valdate", "unknown key: csss"), unknownKeys("""
                { "css": { "valdate": true }, "csss": { } }
                """, parse(schema)));

        assertEquals(List.of(), problemsOfSchema("good/settings.schema.json", schema));
        assertSize(1, problemsOfSchema("bad/settings.schema.json",
                "{ \"properties\": { \"a\": { \"type\": \"strin\" } } }"));
    }

    /**
     * Returns the problems which the editor of the {@code Configuration} tab finds in the given settings.
     */
    private @NotNull List<String> problemsOfSettings(@NotNull String settings, @NotNull String schema) {
        // As each editor of the settings has a provider of its own
        var manager = LSPServerConfigurationJsonSchemaManager.getInstance(getProject());
        Integer index = manager.getUnusedIndex();
        assertNotNull("a free provider", index);
        String fileName = manager.setJsonSchemaContent(index, schema);
        usedProviders.add(index);
        return problemsOf("settings" + usedProviders.size() + "/" + fileName, settings);
    }

    /**
     * Returns the problems which the schema of the schemas finds in the given one, of draft 7 if it doesn't say.
     */
    private @NotNull List<String> problemsOfSchema(@NotNull String file, @NotNull String text) {
        var schema = parse(text);
        if (!schema.has("$schema")) {
            schema.addProperty("$schema", DRAFT_7);
        }
        removeDefaults(schema);
        return problemsOf("schemas/" + file, schema.toString());
    }

    /**
     * Removes the default values of the given schema, which may be any: IntelliJ takes the {@code pattern} of one, as
     * a glob, for the regular expression of a schema. A key which a server names {@code default} stays.
     */
    private static void removeDefaults(@NotNull JsonElement schema) {
        if (schema instanceof JsonArray parts) {
            parts.forEach(BundledConfigurationSchemaTest::removeDefaults);
        } else if (schema instanceof JsonObject object) {
            object.remove("default");
            for (var member : object.entrySet()) {
                if (Set.of("properties", "patternProperties", "definitions").contains(member.getKey())) {
                    member.getValue().getAsJsonObject().entrySet().forEach(key -> removeDefaults(key.getValue()));
                } else {
                    removeDefaults(member.getValue());
                }
            }
        }
    }

    /**
     * Returns the keys of the given settings which the given schema doesn't describe, also where it allows others: the
     * server of a bundled template ignores a misspelt one. Nested keys may be those of a key with dots in the schema,
     * as the settings are sent expanded.
     */
    private static @NotNull List<String> unknownKeys(@NotNull String settings, @NotNull JsonObject schema) {
        List<String> unknown = new ArrayList<>();
        collectUnknownKeys(parse(settings), List.of(schema), schema, "", unknown);
        return unknown;
    }

    private static void collectUnknownKeys(@NotNull JsonElement value,
                                           @NotNull List<JsonObject> schemas,
                                           @NotNull JsonObject root,
                                           @NotNull String path,
                                           @NotNull List<String> unknown) {
        List<JsonObject> applied = new ArrayList<>();
        schemas.forEach(schema -> collectApplied(schema, root, applied));
        if (value instanceof JsonArray entries) {
            var ofEntries = applied.stream()
                    .map(schema -> schema.get("items"))
                    .filter(items -> items != null && items.isJsonObject())
                    .map(JsonElement::getAsJsonObject)
                    .toList();
            if (!ofEntries.isEmpty()) {
                entries.forEach(entry -> collectUnknownKeys(entry, ofEntries, root, path, unknown));
            }
            return;
        }
        if (!value.isJsonObject()) {
            return;
        }
        if (applied.stream().anyMatch(BundledConfigurationSchemaTest::takesAnyKey)) {
            return;
        }
        for (var member : value.getAsJsonObject().entrySet()) {
            List<JsonObject> described = new ArrayList<>();
            for (JsonObject schema : applied) {
                var nested = new JsonObject();
                for (var property : schema.getAsJsonObject("properties").entrySet()) {
                    if (!property.getValue().isJsonObject()) {
                        continue;
                    }
                    if (property.getKey().equals(member.getKey())) {
                        described.add(property.getValue().getAsJsonObject());
                    } else if (property.getKey().startsWith(member.getKey() + ".")) {
                        nested.add(property.getKey().substring(member.getKey().length() + 1), property.getValue());
                    }
                }
                if (!nested.isEmpty()) {
                    var schemaOfNested = new JsonObject();
                    schemaOfNested.add("properties", nested);
                    described.add(schemaOfNested);
                }
            }
            if (described.isEmpty()) {
                unknown.add("unknown key: " + path + member.getKey());
            } else {
                collectUnknownKeys(member.getValue(), withKeysOnly(described), root, path + member.getKey() + ".",
                        unknown);
            }
        }
    }

    /**
     * Returns the given schemas of a key, without those which say nothing about its keys if another one does.
     */
    private static @NotNull List<JsonObject> withKeysOnly(@NotNull List<JsonObject> schemas) {
        var withKeys = schemas.stream().filter(schema -> schema.has("properties") || schema.has("$ref")).toList();
        return withKeys.isEmpty() ? schemas : withKeys;
    }

    /**
     * Collects the given schema and those which it refers to or combines.
     */
    private static void collectApplied(@NotNull JsonObject schema,
                                       @NotNull JsonObject root,
                                       @NotNull List<JsonObject> applied) {
        String ref = string(schema, "$ref");
        if (ref != null) {
            assertTrue(ref, ref.startsWith("#/definitions/"));
            String name = ref.substring("#/definitions/".length());
            collectApplied(root.getAsJsonObject("definitions").getAsJsonObject(name), root, applied);
            return;
        }
        boolean combines = false;
        for (String key : List.of("allOf", "anyOf", "oneOf")) {
            if (schema.get(key) instanceof JsonArray parts) {
                combines = true;
                parts.forEach(part -> collectApplied(part.getAsJsonObject(), root, applied));
            }
        }
        if (!combines || schema.has("properties")) {
            applied.add(schema);
        }
    }

    private static boolean takesAnyKey(@NotNull JsonObject schema) {
        return !schema.has("properties") || schema.has("patternProperties")
                || schema.has("additionalProperties") && schema.get("additionalProperties").isJsonObject();
    }

    private static @NotNull JsonObject parse(@NotNull String text) {
        return JsonParser.parseString(text).getAsJsonObject();
    }

    private static @Nullable String string(@NotNull JsonObject json, @NotNull String key) {
        return json.get(key) instanceof JsonElement value && value.isJsonPrimitive() ? value.getAsString() : null;
    }

    private static void putIfAny(@NotNull Map<String, List<String>> problems,
                                 @NotNull String file,
                                 @NotNull List<String> found) {
        if (!found.isEmpty()) {
            problems.put(file, found);
        }
    }
}
