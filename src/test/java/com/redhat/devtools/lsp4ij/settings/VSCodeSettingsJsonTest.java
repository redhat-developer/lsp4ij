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
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.client.SettingsHelper;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings;
import junit.framework.TestCase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Tests {@link VSCodeSettingsJson}: what it reads of a {@code .vscode/settings.json}, the settings which it finds for a
 * language server, and how it merges them between its configurations (#2920).
 */
public class VSCodeSettingsJsonTest extends TestCase {

    private static final String FOLDER = "C:\\work\\my project";

    public void testCommentsAndTrailingCommasAreRead() {
        assertEquals(json("{\"a\": {\"b\": [1, 2]}, \"url\": \"http://x/*y*/,}\", \"q\": \"\\\"//,]\"}"),
                VSCodeSettingsJson.parse("""
                        // The settings
                        {
                          "a": {"b": [1, 2, /* the last */ ], }, // of a
                          "url": "http://x/*y*/,}",
                          "q": "\\"//,]",
                          /* the end, */
                        }
                        """));
        assertEquals("a byte order mark", json("{\"a\": 1}"), VSCodeSettingsJson.parse("\uFEFF{\"a\": 1,}"));
        assertEquals("Windows line separators", json("{\"a\": 1}"),
                VSCodeSettingsJson.parse("{// x\r\n\"a\": 1,\r\n}"));
    }

    public void testAFileWithoutAValueHasNoSettings() {
        for (String none : List.of("", " \n", "// none", "/* none */")) {
            assertEquals(none, new JsonObject(), VSCodeSettingsJson.parse(none));
        }
    }

    public void testABrokenFileIsRefused() {
        for (String broken : List.of("{\"a\": ", "{\"a\": 1", "[1]", "null", "{\"a\": \"x", "{/* open", "text",
                "{\"a\": tru}", "{\"a\": 'x'}", "{a: 1}", "{\"a\": 01}",
                "{\"a\": 1}, \"b\": 2}", "{} text", "{}}", "{}{}")) {
            try {
                JsonObject read = VSCodeSettingsJson.parse(broken);
                fail(broken + " must be refused: " + read);
            } catch (JsonParseException expected) {
                assertNotNull(expected.getMessage());
            }
        }
    }

    public void testTheSectionsAreThoseOfTheSchemaAndTheConfigurations() {
        assertEquals(Set.of("gopls", "go", "java", "rust-analyzer"), VSCodeSettingsJson.getSections(
                "{\"$schema\": \"x\", \"properties\": {\"gopls\": {}, \"go.lint\": {}, \"$comment\": {}}}",
                "{\"java\": {\"home\": 1}}", "{\"rust-analyzer.check.command\": \"clippy\"}"));
        assertEquals("invalid or missing ones have none", Set.of(),
                VSCodeSettingsJson.getSections("{\"properties\": ", null, "", "[1]"));
    }

    public void testTheSectionsOfVSCodeItselfAreNone() {
        assertEquals(Set.of("server"), VSCodeSettingsJson.getSections("{\"properties\": {\"problems\": {}}}",
                "{\"editor.tabSize\": 2, \"files\": {}, \"server\": {}}", "{\"search\": {}}"));
    }

    public void testEslintGetsItsSettingsWithTheNamesOfItsServer() throws IOException {
        assertSent("vscode-eslint-language-server", """
                {
                  "problems.autoReveal": false,
                  "editor.codeActionsOnSave": {"source.fixAll.eslint": "explicit"},
                  "run": "never",
                  "eslint.run": "onSave",
                  "eslint.runtime": "node",
                  "eslint.validate": ["javascript"],
                  "eslint.format.enable": true,
                  "eslint.options": {"overrideConfigFile": "${workspaceFolder}/eslint.config.mjs"},
                  "eslint.nodePath": "${env:HOME}/node",
                  "eslint.rules.customizations": [{"rule": "*", "severity": "warn"}],
                  "eslint.bulkSuppression.enable": true,
                  "eslint": {"quiet": true, "codeActionsOnSave": {"mode": "problems"}}
                }""", """
                {
                  "run": "onSave",
                  "format": true,
                  "options": {"overrideConfigFile": "/project/eslint.config.mjs"},
                  "rulesCustomizations": [{"rule": "*", "severity": "warn"}],
                  "bulkSuppression": {"enable": true},
                  "quiet": true,
                  "codeActionOnSave": {"mode": "problems"}
                }""");
    }

    public void testStylelintGetsItsSettingsInTheSectionWhichItsServerReads() throws IOException {
        assertSent("stylelint-lsp", """
                {
                  "stylelint.validate": ["css"],
                  "stylelint.configFile": "a.json",
                  "stylelint": {"enable": false},
                  "stylelintplus.autoFixOnSave": true
                }""", """
                {"stylelintplus": {"configFile": "a.json", "enable": false, "autoFixOnSave": true}}""");
    }

    public void testTheNameOfTheLanguageServerWinsOverAnotherOne() throws IOException {
        assertSent("stylelint-lsp", "{\"stylelintplus.enable\": true, \"stylelint.enable\": false}",
                "{\"stylelintplus\": {\"enable\": true}}");
        assertSent("stylelint-lsp", "{\"stylelint.enable\": false, \"stylelintplus.enable\": true}",
                "{\"stylelintplus\": {\"enable\": true}}");
    }

    public void testDeclaredSettingsOfGoplsAreThoseOfItsSection() {
        var declared = new VSCodeSettingNames(Map.of("gopls", "gopls"));
        for (String file : List.of("{\"gopls.formatting.gofumpt\": true}", "{\"gopls\": {\"gofumpt\": true}}",
                "{\"gopls\": {\"formatting.gofumpt\": true}}")) {
            JsonObject given = VSCodeSettingsJson.rename(object(file), declared, FOLDER);
            JsonObject derived = VSCodeSettingsJson.filter(object(file), Set.of("gopls"), FOLDER);
            for (String lower : List.of("{}", "{\"gopls\": {\"gofumpt\": false}}")) {
                assertEquals(file + lower, VSCodeSettingsJson.merge(object(lower), derived, null, true),
                        VSCodeSettingsJson.merge(object(lower), given, null, true));
            }
        }
    }

    public void testTheTemplatesWithoutASchemaDeclareTheirSections() throws IOException {
        assertSent("basedpyright", """
                {"basedpyright.analysis.typeCheckingMode": "strict", "python": {"venvPath": "v"}, "pythonX.a": 1}""",
                """
                {"basedpyright": {"analysis": {"typeCheckingMode": "strict"}}, "python": {"venvPath": "v"}}""");
        assertSent("docker-language-server", """
                {"docker.host": "h", "docker.lsp.telemetry": "off",
                 "docker": {"context": "c", "lsp": {"experimental": {"vulnerabilityScanning": true}}}}""", """
                {"docker": {"lsp": {"telemetry": "off", "experimental": {"vulnerabilityScanning": true}}}}""");
        assertSent("vue-js-language-server", """
                {"vue.inlayHints.missingProps": true, "typescript.format.semicolons": "remove", "editor.tabSize": 2}""",
                """
                {"vue": {"inlayHints": {"missingProps": true}}, "typescript": {"format": {"semicolons": "remove"}}}""");
    }

    /**
     * Checks that the language server of the given template gets the expected settings of the file, and gets them over
     * the configuration of its template.
     */
    private static void assertSent(@NotNull String template, @NotNull String file, @NotNull String expected)
            throws IOException {
        var declared = VSCodeSettingNames.of(new Gson().fromJson(read(template, "clientSettings.json"),
                ClientConfigurationSettings.class));
        assertNotNull(template, declared);
        JsonObject given = VSCodeSettingsJson.rename(object(file), declared, "/project");
        assertEquals(template, object(expected), given);

        JsonObject configuration = object(Objects.requireNonNull(read(template, "settings.json")));
        for (boolean expand : new boolean[]{true, false}) {
            assertEquals(template, SettingsHelper.mergeSettings(configuration, given),
                    VSCodeSettingsJson.merge(configuration, given, null, expand));
        }
    }

    public void testAClientConfigurationWithoutNamesDeclaresNone() {
        for (String client : List.of("{}", "{\"vsCodeSettings\": null}", "{\"vsCodeSettings\": {}}",
                "{\"vsCodeSettings\": {\"sections\": [null, \"\"], \"names\": {\"a\": null, \"\": \"b\"}}}")) {
            assertNull(client, VSCodeSettingNames.of(new Gson().fromJson(client, ClientConfigurationSettings.class)));
        }
        assertNull(VSCodeSettingNames.of(null));
    }

    private static @Nullable String read(@NotNull String template, @NotNull String file) throws IOException {
        try (InputStream in = VSCodeSettingsJson.class
                .getResourceAsStream("/templates/lsp/" + template + "/" + file)) {
            return in != null ? new String(in.readAllBytes(), StandardCharsets.UTF_8) : null;
        }
    }

    public void testOnlyTheSettingsOfTheSectionsAreFound() {
        assertEquals(json("{\"gopls\": {\"ui.semanticTokens\": true}, \"gopls.formatting.gofumpt\": true}"),
                filter("""
                        {
                          "gopls": {"ui.semanticTokens": true},
                          "gopls.formatting.gofumpt": true,
                          "goplsx.other": 1,
                          "editor.tabSize": 2,
                          "[gopls]": {"editor.formatOnSave": true}
                        }"""));
        assertEquals("a block of a language is no section, also of that name", new JsonObject(),
                VSCodeSettingsJson.filter(object("{\"[go]\": {\"a\": 1}}"), Set.of("[go]"), FOLDER));
    }

    public void testTheWorkspaceFolderIsResolvedAndOtherVariablesAreLeftOut() {
        JsonObject expected = object("{\"gopls\": {\"kept\": \"$PROJECT_DIR$\"}}");
        expected.getAsJsonObject("gopls").addProperty("root", FOLDER + "/lib");
        expected.getAsJsonObject("gopls").add("paths", json("[{\"path\": \"C:\\\\work\\\\my project\"}, 1]"));
        assertEquals(expected, filter("""
                {
                  "gopls": {
                    "kept": "$PROJECT_DIR$",
                    "root": "${workspaceFolder}/lib",
                    "paths": [{"path": "${workspaceFolder}"}, 1],
                    "home": "${env:HOME}/x",
                    "list": ["a", "${config:go.gopath}"],
                    "nested": {"command": "${command:x}"}
                  },
                  "gopls.other": "${userHome}"
                }"""));
    }

    public void testTheFileIsMergedBetweenTheConfigurations() {
        assertMerged("{\"s\": {\"lower\": 1, \"file\": 2, \"upper\": 3, \"list\": [2], \"off\": null, "
                        + "\"empty\": {\"a\": 1}}}",
                "{\"s\": {\"lower\": 1, \"file\": 1, \"upper\": 1, \"list\": [1, 1], \"off\": 1, "
                        + "\"empty\": {\"a\": 1}}}",
                "{\"s\": {\"file\": 2, \"upper\": 2, \"list\": [2], \"off\": null, \"empty\": {}}}",
                "{\"s\": {\"upper\": 3}}", true);
        assertMerged("without configurations", "{\"s\": {\"file\": 2}}", null, "{\"s.file\": 2}", null, true);
        assertMerged("a configuration without a value is none", "{\"s\": {\"file\": 2}}", "null", "{\"s.file\": 2}",
                "null", true);
    }

    public void testDottedAndNestedKeysAreTheSameSetting() {
        for (boolean expand : List.of(true, false)) {
            assertMerged("the form of a flat configuration", "{\"s.log.level\": 2, \"s.log.file\": 3}",
                    "{\"s.log.level\": 1}", "{\"s\": {\"log\": {\"level\": 2, \"file\": 2}}}", "{\"s.log.file\": 3}",
                    // Expanded, a configuration has no dotted top-level key: this one is as the setting off leaves it
                    expand);
            assertMerged("the form of a nested configuration", "{\"s\": {\"log\": {\"level\": 2, \"file\": 3}}}",
                    "{\"s\": {\"log\": {\"level\": 1}}}", "{\"s.log.level\": 2, \"s.log.file\": 2}",
                    "{\"s\": {\"log\": {\"file\": 3}}}", expand);
            assertMerged("the form of the upper configuration",
                    "{\"s\": {\"log\": {\"file\": 3, \"level\": 2}, \"x\": 2}}", null,
                    "{\"s.log.level\": 2, \"s.x\": 2}", "{\"s\": {\"log\": {\"file\": 3}}}", expand);
            assertMerged("a value of the upper one replaces all below it", "{\"s\": {\"log\": false}}",
                    null, "{\"s.log.level\": 2}", "{\"s\": {\"log\": false}}", expand);
            for (String value : List.of("null", "false", "[1]")) {
                assertMerged("a value of the file replaces an object below it, also under an object of the upper one",
                        "{\"s\": {\"log\": {\"level\": 3}}}", "{\"s\": {\"log\": {\"old\": 1}}}",
                        "{\"s.log\": " + value + "}", "{\"s\": {\"log\": {\"level\": 3}}}", expand);
            }
        }
    }

    public void testANewSettingTakesTheFormOfTheFile() {
        assertMerged("expanded", "{\"s\": {\"log\": {\"level\": 2}}}", null, "{\"s.log.level\": 2}", null, true);
        assertMerged("not expanded", "{\"s.log.level\": 2}", null, "{\"s.log.level\": 2}", null, false);
        for (boolean expand : List.of(true, false)) {
            // As gopls has its settings, also beside a dotted top-level key, which VS Code expands alone
            assertMerged("the keys in an object stay",
                    "{\"gopls\": {\"ui.a\": 2, \"ui.b\": 1, \"ui.c\": 2, \"build.d\": 2}}",
                    "{\"gopls\": {\"ui.a\": 1, \"ui.b\": 1}}",
                    "{\"gopls\": {\"ui.a\": 2, \"ui.c\": 2, \"build.d\": 2}, \"gopls.ui.b\": 1}", null, expand);
        }
    }

    public void testASectionIsNeverWrittenInTwoForms() {
        String nested = "{\"srv\": {\"b\": 2, \"log\": {\"c\": 3}}}";
        String flat = "{\"srv.a\": 1, \"srv.b\": 2, \"srv.log.c\": 3}";
        for (JsonElement merged : List.of(
                VSCodeSettingsJson.merge(json("{\"srv.a\": 1}"), object(nested), null, false),
                VSCodeSettingsJson.merge(null, object(nested), json("{\"srv.a\": 1}"), false),
                VSCodeSettingsJson.merge(null, object("{\"srv.a\": 1, " + nested.substring(1)), null, false))) {
            assertEquals(json(flat), merged);
            // As workspace/configuration asks
            assertEquals(json(flat), SettingsHelper.findSettings("srv", (JsonObject) merged));
            assertEquals(json("2"), SettingsHelper.findSettings("srv.b", (JsonObject) merged));
        }
        assertMerged("in an object too", "{\"srv\": {\"ui.a\": 1, \"ui.b\": 2}}", "{\"srv\": {\"ui.a\": 1}}",
                "{\"srv\": {\"ui\": {\"b\": 2}}}", null, false);
    }

    public void testASectionIsInOneFormAlsoIfTheConfigurationsWriteItInTwo() {
        assertMerged("dotted below", "{\"s.a\": 1, \"s.b\": 2, \"s.c\": 3}",
                "{\"s.a\": 1}", "{\"s.b\": 2}", "{\"s\": {\"c\": 3}}", false);
        assertMerged("nested below", "{\"s\": {\"a\": 1, \"b\": 2, \"c\": 3}}",
                "{\"s\": {\"a\": 1}}", "{\"s.b\": 2}", "{\"s.c\": 3}", false);
        assertMerged("the upper one wins", "{\"s.a\": 3, \"s.b\": 2}",
                "{\"s.a\": 1}", "{\"s.b\": 2}", "{\"s\": {\"a\": 3}}", false);
    }

    public void testAMapKeepsItsKeys() {
        for (String key : List.of("*.txt", "foo.txt", "https://x.y/z")) {
            String map = "{\"" + key + "\": \"text\", \"Makefile\": \"make\"}";
            String nested = "{\"srv\": {\"files\": " + map + "}}";
            String expected = "{\"srv.mode\": 1, \"srv.x\": 2, \"srv.files\": " + map + "}";
            assertMerged("of the upper configuration", expected, "{\"srv.mode\": 1}", "{\"srv.x\": 2}", nested, false);
            assertMerged("of the file", expected, "{\"srv.mode\": 1, \"srv.x\": 2}", nested, null, false);
            assertMerged("of the file, with a dotted name", expected, "{\"srv.mode\": 1, \"srv.x\": 2}",
                    "{\"srv.files\": " + map + "}", null, false);
            assertMerged("with an entry which has a dotted key", expected,
                    "{\"srv.mode\": 1, \"srv.files.Makefile\": \"old\"}", "{\"srv.x\": 2}", nested, false);
            var merged = VSCodeSettingsJson.merge(json("{\"srv.mode\": 1}"), object("{\"srv.x\": 2}"), json(nested),
                    false);
            assertEquals("as workspace/configuration asks", json(map),
                    SettingsHelper.findSettings("srv.files", (JsonObject) merged));
        }
        for (boolean expand : List.of(true, false)) {
            assertMerged("merged by key", "{\"srv\": {\"files\": {\"*\": 3, \"*.txt\": 2, \"*.txt.x\": 1}}}",
                    "{\"srv\": {\"files\": {\"*\": 1, \"*.txt\": 1, \"*.txt.x\": 1}}}",
                    "{\"srv\": {\"files\": {\"*\": 2, \"*.txt\": 2}}}", "{\"srv\": {\"files\": {\"*\": 3}}}", expand);
        }
    }

    public void testAValueReplacesTheDottedSettingsBelowIt() {
        for (String value : List.of("null", "false", "[1]")) {
            String replaced = "{\"s\": " + value + ", \"sx.a\": 1}";
            String lower = "{\"s.a\": 1, \"s.b.c\": 1, \"sx.a\": 1}";
            assertMerged("the file", replaced, lower, "{\"s\": " + value + "}", null, false);
            assertMerged("the upper one", replaced, lower, "{}", "{\"s\": " + value + "}", false);
            assertMerged("in an object of the file", "{\"s.a\": 1, \"s.b\": " + value + "}",
                    "{\"s.a\": 1, \"s.b.c\": 1}", "{\"s\": {\"b\": " + value + "}}", null, false);
            assertMerged("the upper one has a setting below it", "{\"s\": {\"c\": 3}}",
                    "{\"s.a\": 1}", "{\"s\": " + value + "}", "{\"s.c\": 3}", false);
        }
        assertMerged("an empty object replaces nothing", "{\"s.a\": 1}", "{\"s.a\": 1}", "{\"s\": {}}",
                "{\"s\": {}}", false);
        assertMerged("the keys in an object can be patterns", "{\"files\": {\"*.txt\": 1, \"*\": 2}}",
                "{\"files\": {\"*.txt\": 1}}", "{\"files\": {\"*\": 2}}", null, false);
    }

    public void testASettingOfGoplsKeepsTheNameWhichTheConfigurationHas() {
        // gopls reads the last segment only, and refuses a configuration which has the setting twice
        String configuration = "{\"gopls\": {\"ui.diagnostic.staticcheck\": false, \"formatting.gofumpt\": false}}";
        for (String file : List.of("{\"gopls\": {\"staticcheck\": true}}", "{\"gopls.staticcheck\": true}",
                "{\"gopls\": {\"ui.diagnostic.staticcheck\": true}}")) {
            assertMerged("{\"gopls\": {\"ui.diagnostic.staticcheck\": true, \"formatting.gofumpt\": false}}",
                    configuration, file, null, false);
            assertMerged("the project wins", configuration, null, file, configuration, false);
            String dotted = "{\"gopls.ui.diagnostic.staticcheck\": false}";
            assertMerged("dotted top-level keys", "{\"gopls.ui.diagnostic.staticcheck\": true}", dotted, file, null,
                    false);
            assertMerged("dotted top-level keys of the project", dotted, null, file, dotted, false);
        }
        assertMerged("{\"gopls\": {\"ui.diagnostic.staticcheck\": false, \"formatting.gofumpt\": false, "
                        + "\"ui.semanticTokens\": true}}", configuration,
                "{\"gopls\": {\"ui.semanticTokens\": true}}", null, false);
    }

    public void testTheGivenElementsAreNotChanged() {
        JsonObject lower = object("{\"s\": {\"list\": [1]}}");
        JsonObject file = object("{\"s\": {\"other\": [2]}}");
        JsonObject upper = object("{\"s\": {\"third\": [3]}}");
        var merged = (JsonObject) VSCodeSettingsJson.merge(lower, file, upper, true);
        assertNotNull(merged);
        for (String key : List.of("list", "other", "third")) {
            merged.getAsJsonObject("s").getAsJsonArray(key).add("changed");
        }
        assertEquals(json("{\"s\": {\"list\": [1]}}"), lower);
        assertEquals(json("{\"s\": {\"other\": [2]}}"), file);
        assertEquals(json("{\"s\": {\"third\": [3]}}"), upper);
    }

    private static @NotNull JsonObject filter(@NotNull String settings) {
        return VSCodeSettingsJson.filter(object(settings), Set.of("gopls"), FOLDER);
    }

    private static void assertMerged(@NotNull String expected, @Nullable String lower, @NotNull String file,
                                     @Nullable String upper, boolean expand) {
        assertMerged("", expected, lower, file, upper, expand);
    }

    private static void assertMerged(@NotNull String message, @NotNull String expected, @Nullable String lower,
                                     @NotNull String file, @Nullable String upper, boolean expand) {
        assertEquals(message + ", expand " + expand, json(expected), VSCodeSettingsJson.merge(
                lower != null ? json(lower) : null, object(file), upper != null ? json(upper) : null, expand));
    }

    private static @NotNull JsonObject object(@NotNull String content) {
        return json(content).getAsJsonObject();
    }

    private static @NotNull JsonElement json(@NotNull String content) {
        return JsonParser.parseString(content);
    }
}
