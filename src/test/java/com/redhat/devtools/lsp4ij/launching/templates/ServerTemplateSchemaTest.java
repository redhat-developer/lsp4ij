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
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderReader;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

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
     * A file which was written for a newer LSP4IJ may have keys which this one doesn't know.
     */
    public void testAKeyWhichLsp4ijDoesNotKnowIsNoProblem() {
        String text = """
                { "name": "Newer", "newKey": { "a": 1 }, "socket": { "mode": "stdio", "newKey": true } }
                """;
        assertEquals(List.of(), problemsOf(".lsp4ij/lsp/newer/template.json", text));
        assertEquals(List.of(), problemsOf(".lsp4ij/dap/newer/template.json", text));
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
    }

    public void testOnlyTheTemplatesOfAProjectHaveTheSchemas() {
        String text = """
                { "programArgs": "my-server", "launch": "my-adapter" }
                """;
        assertSize(1, problemsOf(".lsp4ij/lsp/server/template.json", text));
        assertSize(1, problemsOf(".lsp4ij/dap/adapter/template.json", text));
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
        }
        missing.removeAll(notRead);
        missing.removeAll(described);
        return missing;
    }

    private @NotNull List<String> completeKeysOf(@NotNull String path, @NotNull String text) {
        myFixture.configureFromExistingVirtualFile(myFixture.addFileToProject(path, text).getVirtualFile());
        return completeKeys();
    }
}
