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

import com.google.gson.JsonObject;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.lang.annotation.HighlightSeverity;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderReader;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.UnknownTemplateKeyInspection;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;

import java.lang.reflect.Modifier;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * The schemas which the editor gives to the {@code template.json} of the language servers and of the debug adapters
 * which a project shares in {@code .lsp4ij} (#3056) describe the format which LSP4IJ loads: the bundled templates
 * follow them, and they have every key which the loaders read.
 */
public class ServerTemplateSchemaTest extends JsonSchemaTestCase {

    private static final String LSP_SCHEMA = "/jsonSchema/languageServerTemplate.schema.json";
    private static final String DAP_SCHEMA = "/jsonSchema/debugAdapterTemplate.schema.json";

    /**
     * The key of a template which only the loader of the language servers reads.
     */
    private static final Set<String> NOT_OF_A_DEBUG_ADAPTER = Set.of(ServerTemplate.WORKING_DIR_JSON_PROPERTY);

    public ServerTemplateSchemaTest() {
        super(LSP_SCHEMA, DAP_SCHEMA);
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        myFixture.enableInspections(new UnknownTemplateKeyInspection());
    }

    /**
     * Neither a wrong value nor an unknown key: the bundled templates belong to this version of LSP4IJ.
     */
    public void testEveryBundledTemplateFollowsItsSchema() throws Exception {
        var templates = BundledTemplateCommandsTest.bundledTexts("template\\.json");
        assertTrue("the bundled templates: " + templates.keySet(), templates.size() > 60);
        var problems = new TreeMap<String, List<String>>();
        templates.forEach((file, text) -> {
            var found = problemsOf(".lsp4ij/" + file, text);
            if (!found.isEmpty()) {
                problems.put(file, found);
            }
        });
        assertEquals("the problems which the schemas find in the bundled templates", Map.of(), problems);
    }

    public void testTheSchemaOfALanguageServerFlagsWrongValues() {
        var problems = problemsOf(".lsp4ij/lsp/wrong/template.json", """
                {
                  "programArgs": "my-server --stdio",
                  "socket": { "mode": "startAndListen", "port": 70000 },
                  "transports": [ { "argument": "--stdio" } ],
                  "inputs": [ { "id": "jar", "description": "The JAR", "filledBy": "user" } ],
                  "fileTypeMappings": [ { "languageId": "my" } ],
                  "expandConfiguration": "true",
                  "minLsp4ijVersion": "next"
                }
                """);
        assertSize(8, problems);
        for (String value : List.of("my-server", "startAndListen", "70000", "--stdio", "\"user\"", "languageId",
                "\"true\"", "next")) {
            assertTrue(value + ": " + problems, problems.stream().anyMatch(problem -> problem.contains(value)));
        }
    }

    public void testTheSchemaOfADebugAdapterFlagsWrongValues() {
        var problems = problemsOf(".lsp4ij/dap/wrong/template.json", """
                {
                  "launch": "my-adapter",
                  "connectTimeout": "5000",
                  "attach": { "port": true, "startServer": "yes" }
                }
                """);
        assertSize(4, problems);
    }

    /**
     * A file which was written for a newer LSP4IJ may have keys which this one doesn't know, so they are no error. The
     * keys in an unknown one aren't marked too (#3064).
     */
    public void testAKeyWhichLsp4ijDoesNotKnowIsAWeakWarning() {
        for (String folder : List.of("lsp", "dap")) {
            var problems = problemsOf(".lsp4ij/" + folder + "/newer/template.json", """
                    {
                      "$schema": "./my.schema.json",
                      "name": "Newer",
                      "newKey": { "a": 1 },
                      "socket": { "mode": "stdio", "newPort": 1 },
                      "fileTypeMappings": [ { "fileType": { "name": "My", "pattern": ["*.my"] }, "languageId": "my" } ],
                      "env": { "variables": { "ANY_NAME": "1" }, "includeSystemEnvironmentVariable": true }
                    }
                    """);
            assertSameElements(problems, unknown("newKey"), unknown("newPort"), unknown("pattern"),
                    unknown("includeSystemEnvironmentVariable"));
        }
        assertEquals(Set.of(HighlightSeverity.WEAK_WARNING), myFixture.doHighlighting().stream()
                .filter(info -> info.getDescription() != null && info.getDescription().startsWith("Unknown key"))
                .map(HighlightInfo::getSeverity)
                .collect(Collectors.toSet()));
    }

    public void testAMisspeltKeyOfTheOtherKindOfServerIsMarked() {
        String text = """
                { "programArg": "my-server", "launch": { "default": "my-adapter", "linux": "my-adapter" } }
                """;
        assertSameElements(problemsOf(".lsp4ij/lsp/misspelt/template.json", text), unknown("programArg"),
                unknown("launch"));
        assertSameElements(problemsOf(".lsp4ij/dap/misspelt/template.json", text), unknown("programArg"),
                unknown("linux"));
        assertEquals("a template.json elsewhere", List.of(), problemsOf("misspelt/template.json", text));
    }

    /**
     * Only the commands for default, windows, mac and unix are read.
     */
    public void testACommandForAnUnknownOSIsMarked() {
        assertSameElements(problemsOf(".lsp4ij/lsp/os/template.json", """
                { "programArgs": { "default": "my", "unix": "my", "linux": "my", "macos": "my" } }
                """), unknown("linux"), unknown("macos"));
    }

    private static @NotNull String unknown(@NotNull String key) {
        return LanguageServerBundle.message("inspection.template.unknown.key", key) + " at \"" + key + "\"";
    }

    /**
     * The values which LSP4IJ writes, or reads, in more than one form.
     */
    public void testTheOtherFormsOfAValueAreNoProblem() {
        assertEquals(List.of(), problemsOf(".lsp4ij/lsp/forms/template.json", """
                { "url": null, "socket": { "mode": "attach", "host": "localhost", "port": 5007 } }
                """));
        // No command, and an input whose description is its id, which LSP4IJ doesn't write
        assertEquals(List.of(), problemsOf(".lsp4ij/lsp/inputs/template.json", """
                { "programArgs": null, "inputs": [ { "id": "home" } ] }
                """));
        assertEquals(List.of(), problemsOf(".lsp4ij/dap/forms/template.json", """
                { "url": null, "attach": { "address": "$connect.host", "port": 5678 } }
                """));
        // An OS whose command is null has that of default, and no command if that is null too
        String commands = "{ \"default\": null, \"windows\": null, \"mac\": null, \"unix\": null }";
        assertEquals(List.of(), problemsOf(".lsp4ij/lsp/nulls/template.json", "{ \"programArgs\": " + commands + " }"));
        assertEquals(List.of(), problemsOf(".lsp4ij/dap/nulls/template.json", "{ \"launch\": " + commands + " }"));
    }

    public void testOnlyTheTemplatesOfAProjectHaveTheSchemas() {
        String text = """
                { "programArgs": "my-server", "launch": "my-adapter" }
                """;
        // A wrong value, and a key of the other kind of server
        assertSize(2, problemsOf(".lsp4ij/lsp/server/template.json", text));
        assertSize(2, problemsOf(".lsp4ij/dap/adapter/template.json", text));
        for (String path : List.of("template.json", "lsp/server/template.json", ".lsp4ij/template.json",
                ".lsp4ij/lsp/template.json", ".lsp4ij/lsp/server/base/template.json",
                ".lsp4ij/lsp/server/settings.json")) {
            assertEquals(path, List.of(), problemsOf(path, text));
        }
    }

    public void testCompletionOffersTheKeysOfTheKindOfServer() {
        var lsp = completeKeysOf(".lsp4ij/lsp/complete/template.json", "{\n  <caret>\n}");
        assertContainsElements(lsp, "name", "programArgs", "inputs", "fileTypeMappings");
        assertDoesntContain(lsp, "launch", "attach", "debugServerReadyPattern");

        var dap = completeKeysOf(".lsp4ij/dap/complete/template.json", "{\n  <caret>\n}");
        assertContainsElements(dap, "name", "launch", "attach", "defaultLaunchConfiguration", "fileTypeMappings");
        assertDoesntContain(dap, "programArgs", "inputs", "transports");

        var modes = completeKeysOf(".lsp4ij/lsp/mode/template.json", "{ \"socket\": { \"mode\": <caret> } }");
        assertContainsElements(modes, "stdio", "attach", "startAndConnect", "startAndAccept");
    }

    public void testTheSchemasHaveEveryKeyWhichTheLoadersRead() throws Exception {
        assertEquals("the keys of a language server which the schema doesn't describe", Set.of(),
                missingKeys(LSP_SCHEMA, Set.of(), ServerTemplate.class, LanguageServerTemplate.class,
                        LanguageServerFolderReader.class));
        assertEquals("the keys of a debug adapter which the schema doesn't describe", Set.of(),
                missingKeys(DAP_SCHEMA, NOT_OF_A_DEBUG_ADAPTER, ServerTemplate.class, DAPTemplate.class,
                        DebugAdapterFolderReader.class));
    }

    /**
     * The test above knows the keys by their names only, so it misses one which the schema still has elsewhere.
     */
    public void testAKeyWithTheNameOfAnotherIsDescribedAtEachPlace() throws Exception {
        assertEquals(Map.of(
                "description", Set.of("description", "inputs[].description"),
                "id", Set.of("id", "inputs[].id"),
                "language", Set.of("language", "languageMappings[].language"),
                "languageId", Set.of("fileTypeMappings[].languageId", "languageMappings[].languageId"),
                "mode", Set.of("socket.mode", "transports[].mode"),
                "name", Set.of("name", "fileTypeMappings[].fileType.name")), placesOfSharedNames(LSP_SCHEMA));
        assertEquals(Map.of(
                "language", Set.of("language", "languageMappings[].language"),
                "languageId", Set.of("fileTypeMappings[].languageId", "languageMappings[].languageId"),
                "name", Set.of("name", "fileTypeMappings[].fileType.name"),
                "port", Set.of("attach.port", "socket.port")), placesOfSharedNames(DAP_SCHEMA));
    }

    /**
     * The keys which the loaders read are found by the names of their constants.
     */
    public void testTheConstantOfAKeyIsNamedAsOne() {
        var others = new TreeSet<String>();
        for (Class<?> reader : List.of(ServerTemplate.class, LanguageServerTemplate.class, DAPTemplate.class,
                LanguageServerFolderReader.class, DebugAdapterFolderReader.class)) {
            for (var field : reader.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class
                        && !field.getName().matches(".*_(PROPERTY|KEY|FILE_NAME|FILE_START_NAME)")) {
                    others.add(field.getName());
                }
            }
        }
        assertEquals("constants which are a key by another name: add them to missingKeys",
                Set.of("DISABLE_PROMOTION_FOR"), others);
    }

    /**
     * The two schemas have the definitions which they share each for itself, as each file must be complete.
     */
    public void testTheSchemasShareTheirDefinitions() throws Exception {
        assertEquals(readSchema(LSP_SCHEMA).get("definitions"), readSchema(DAP_SCHEMA).get("definitions"));
    }

    private static @NotNull Set<String> missingKeys(@NotNull String schemaPath,
                                                    @NotNull Set<String> notRead,
                                                    @NotNull Class<?>... readers) throws Exception {
        JsonObject schema = readSchema(schemaPath);
        var described = new TreeSet<String>();
        collectProperties(schema, schema.getAsJsonObject("definitions"), described, new TreeSet<>());
        var missing = new TreeSet<>(Set.of(MinLsp4ijVersion.JSON_PROPERTY,
                LanguageServerFolderReader.TEMPLATE_ID_JSON_PROPERTY,
                LanguageServerFolderReader.IGNORED_TEMPLATE_VERSION_JSON_PROPERTY));
        for (Class<?> reader : readers) {
            missing.addAll(jsonProperties(reader));
            if (reader == LanguageServerTemplate.class) {
                missing.add(LanguageServerTemplate.DISABLE_PROMOTION_FOR);
            }
        }
        missing.removeAll(notRead);
        missing.removeAll(described);
        return missing;
    }

    /**
     * Returns the places of each key whose name the given schema has at more than one.
     */
    private static @NotNull Map<String, Set<String>> placesOfSharedNames(@NotNull String schemaPath) throws Exception {
        JsonObject schema = readSchema(schemaPath);
        var places = new TreeMap<String, Set<String>>();
        collectPlaces(schema, schema.getAsJsonObject("definitions"), "", places);
        places.values().removeIf(paths -> paths.size() == 1);
        return places;
    }

    private static void collectPlaces(@NotNull JsonObject schema,
                                      @NotNull JsonObject definitions,
                                      @NotNull String path,
                                      @NotNull Map<String, Set<String>> places) {
        if (schema.has("$ref")) {
            String name = schema.get("$ref").getAsString().substring("#/definitions/".length());
            collectPlaces(definitions.getAsJsonObject(name), definitions, path, places);
        }
        if (schema.has("items")) {
            collectPlaces(schema.getAsJsonObject("items"), definitions, path + "[]", places);
        }
        if (schema.has("properties")) {
            for (var property : schema.getAsJsonObject("properties").entrySet()) {
                String place = path.isEmpty() ? property.getKey() : path + "." + property.getKey();
                places.computeIfAbsent(property.getKey(), name -> new TreeSet<>()).add(place);
                collectPlaces(property.getValue().getAsJsonObject(), definitions, place, places);
            }
        }
    }

    private @NotNull List<String> completeKeysOf(@NotNull String path, @NotNull String text) {
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject(path, text).getVirtualFile());
        return completeKeys();
    }
}
