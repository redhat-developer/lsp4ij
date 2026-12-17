/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tests the "inputs" of a language server template (#2368): what an imported template reads, what LSP4IJ couldn't
 * use in them, which the New Language Server dialog shows as warnings, and what an exported user-defined language
 * server writes: what each input is, but not its value.
 */
public class LanguageServerTemplateInputsTest extends LightPlatformTestCase {

    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapter(UserDefinedLanguageServerDefinition.class, new LanguageServerDefinitionSerializer())
            .registerTypeAdapter(LanguageServerTemplate.class, new LanguageServerTemplateDeserializer())
            .create();

    private static final UserDefinedInput INSTALL_PATH = new UserDefinedInput("installpath", "Path to the camel-lsp-server JAR", false, true);
    private static final UserDefinedInput DEFINITIONS = new UserDefinedInput("definitions", "Path to globalTypes.d.luau", true, false);
    private static final UserDefinedInput JAVA_HOME = new UserDefinedInput("javahome", "Path to the JDK", false, false);

    public void testATemplateDeclaresTheInputsOfItsCommand() {
        var template = template("""
                {
                  "name": "Camel",
                  "programArgs": {
                    "default": "${input:javahome}/bin/java -jar ${input:installpath} --definitions=${input:definitions}"
                  },
                  "inputs": [
                    { "id": "installpath", "description": "Path to the camel-lsp-server JAR", "filledBy": "installer" },
                    { "id": "definitions", "description": "Path to globalTypes.d.luau", "optional": true },
                    { "id": "javahome", "description": "Path to the JDK", "optional": false }
                  ]
                }""");

        assertEquals(List.of(INSTALL_PATH, DEFINITIONS, JAVA_HOME), template.getInputs());
        assertEmpty(template.getProblems());
    }

    public void testATemplateWithoutInputsHasNone() {
        var template = template("""
                {
                  "name": "Server",
                  "programArgs": { "default": "server --port=${port} ${instanceRoot}" }
                }""");

        assertEmpty(template.getInputs());
        assertEmpty(template.getProblems());
    }

    public void testWhatCanNotBeUsedInTheInputsIsAProblem() {
        var template = template("""
                {
                  "name": "Server",
                  "programArgs": {
                    "windows": "server.exe ${input:config}",
                    "default": "server ${input:installpath} ${input:definitions} ${input:config} ${input:config}"
                  },
                  "inputs": [
                    "installpath",
                    { "description": "Path to the configuration" },
                    { "id": "installpath", "description": "Path to the server", "filledBy": "installer" },
                    { "id": "installpath", "description": "Another path to the server" },
                    { "id": "definitions", "optional": true },
                    { "id": "javahome", "description": "Path to the JDK", "filledBy": "user" }
                  ]
                }""");

        // An input which can't be told apart is left out, another is kept with what LSP4IJ does instead
        assertEquals(List.of(
                new UserDefinedInput("installpath", "Path to the server", false, true),
                new UserDefinedInput("definitions", "definitions", true, false),
                JAVA_HOME), template.getInputs());
        assertEquals(List.of(
                LanguageServerBundle.messageHtmlBody("language.server.template.input.not.object"),
                LanguageServerBundle.messageHtmlBody("language.server.template.input.id.missing"),
                LanguageServerBundle.messageHtmlBody("language.server.template.input.id.duplicate", "installpath"),
                LanguageServerBundle.messageHtmlBody("language.server.template.input.description.missing", "definitions"),
                LanguageServerBundle.messageHtmlBody("language.server.template.input.filledBy", "javahome", "user"),
                // once, whatever the OS of its command
                LanguageServerBundle.messageHtmlBody("language.server.template.input.undeclared", "${input:config}", "config")),
                template.getProblems());
    }

    public void testInputsWhichAreNotAnArrayAreAProblem() {
        var template = template("""
                {
                  "name": "Server",
                  "programArgs": { "default": "server" },
                  "inputs": { "id": "installpath", "description": "Path to the server" }
                }""");

        assertEmpty(template.getInputs());
        assertEquals(List.of(LanguageServerBundle.messageHtmlBody("language.server.template.inputs.not.array")),
                template.getProblems());
    }

    public void testAnExportedLanguageServerHasItsInputsButNotTheirValues() {
        var definition = definition("${input:javahome}/bin/java -jar ${input:installpath} --definitions=${input:definitions}");
        definition.setInputs(List.of(INSTALL_PATH, DEFINITIONS, JAVA_HOME));
        definition.setInputValues(Map.of("installpath", "/opt/camel/camel-lsp-server.jar", "javahome", "/opt/jdk-21"));

        JsonObject json = GSON.toJsonTree(definition).getAsJsonObject();

        assertEquals(JsonParser.parseString("""
                [
                  { "id": "installpath", "description": "Path to the camel-lsp-server JAR", "filledBy": "installer" },
                  { "id": "definitions", "description": "Path to globalTypes.d.luau", "optional": true },
                  { "id": "javahome", "description": "Path to the JDK" }
                ]"""), json.get("inputs"));
        // The values are the user's, as paths on their machine
        assertFalse(json.toString(), json.toString().contains("/opt/"));
        // and an import of the export declares the same inputs
        var imported = GSON.fromJson(json, LanguageServerTemplate.class);
        assertEquals(definition.getInputs(), imported.getInputs());
        assertEmpty(imported.getProblems());
    }

    public void testAnExportedLanguageServerWithoutInputsHasNone() {
        JsonObject json = GSON.toJsonTree(definition("server --stdio")).getAsJsonObject();

        assertFalse(json.toString(), json.has("inputs"));
    }

    public void testTheLuauLanguageServerStartsWithoutItsOptionalInputsAsBefore() {
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, which is outside the roots that a
        // test may read when the checkout isn't in the user's home directory
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        var template = LanguageServerTemplateManager.getInstance().findTemplateById("luau-lsp");
        assertNotNull(template);

        assertEquals(List.of(
                new UserDefinedInput("definitions", "Path to a type definitions file, such as globalTypes.d.luau", true, false),
                new UserDefinedInput("docs", "Path to a documentation file, such as en-us.json", true, false)),
                template.getInputs());
        assertEmpty(template.getProblems());
        assertNull("This LSP4IJ reads the template", template.checkMinLsp4ijVersion());
        String luau = SystemInfo.isWindows ? "luau-lsp.exe" : "luau-lsp";
        assertEquals("\"$USER_HOME$/.lsp4ij/lsp/luau-lsp/" + luau + "\" lsp",
                CommandUtils.resolveInputs(template.getProgramArgs(), template.getInputs(), Map.of()));
        assertEquals("\"$USER_HOME$/.lsp4ij/lsp/luau-lsp/" + luau + "\" lsp \"--definitions=$USER_HOME$/luau/globalTypes.d.luau\"",
                CommandUtils.resolveInputs(template.getProgramArgs(), template.getInputs(),
                        Map.of("definitions", "$USER_HOME$/luau/globalTypes.d.luau")));
    }

    private static @NotNull LanguageServerTemplate template(@NotNull String json) {
        return GSON.fromJson(json, LanguageServerTemplate.class);
    }

    private static @NotNull UserDefinedLanguageServerDefinition definition(@NotNull String commandLine) {
        return new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Server", null, null,
                commandLine, null, Map.of(), false, null, false, null, null, null, null, null, null);
    }
}
