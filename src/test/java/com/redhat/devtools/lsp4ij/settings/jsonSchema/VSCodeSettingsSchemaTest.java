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

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettingNames;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.ServerSchema;
import org.jetbrains.annotations.NotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Tests the JSON Schema which {@link VSCodeSettingsSchema} makes of those of several language servers (#2920).
 */
public class VSCodeSettingsSchemaTest extends BasePlatformTestCase {

    public void testASettingInAnObjectHasItsDottedKeyToo() {
        assertProperties("""
                {
                  "a": {"properties": {"b": {"properties": {"c": {"type": "string"}}}}},
                  "a.b": {"properties": {"c": {"type": "string"}}},
                  "a.b.c": {"type": "string"}
                }""", """
                {"properties": {"a": {"properties": {"b": {"properties": {"c": {"type": "string"}}}}}}}""");
    }

    public void testASettingOfTwoLanguageServersAllowsTheValuesOfBoth() {
        String first = "{\"properties\": {\"a\": {\"type\": \"string\", \"description\": \"First\"}, \"b\": {}}}";
        String second = "{\"properties\": {\"a\": {\"type\": \"number\"}, \"b\": {}}}";
        assertProperties("""
                {
                  "a": {"description": "First", "anyOf": [{"type": "string", "description": "First"},
                                                          {"type": "number"}]},
                  "b": {}
                }""", first, second);
    }

    public void testAReferenceIsToTheSchemaOfItsLanguageServer() {
        String schema = "{\"$id\": \"x\", \"definitions\": {\"d\": {\"type\": \"%s\"}},"
                + " \"properties\": {\"%s\": {\"$ref\": \"#/definitions/d\"}}}";
        var result = create(schema.formatted("string", "a"), schema.formatted("number", "b"));
        assertEquals("string", resolve(result, "a").get("type").getAsString());
        assertEquals("number", resolve(result, "b").get("type").getAsString());
        assertFalse(result.getAsJsonObject("definitions").getAsJsonObject("server0").has("$id"));
    }

    public void testASettingBehindAReferenceHasItsDottedKeyToo() {
        var properties = create("""
                {
                  "definitions": {"d": {"properties": {"b": {"type": "string"}, "again": {"$ref": "#/definitions/d"}}}},
                  "properties": {"a": {"$ref": "#/definitions/d"}, "c": {"$ref": "#/definitions/none"}}
                }""").getAsJsonObject("properties");
        assertEquals(Set.of("a", "a.b", "a.again", "c"), properties.keySet());
    }

    public void testASchemaWhichBranchesHasALimitedNumberOfDottedKeys() {
        var definitions = new StringBuilder("\"d0\": {\"type\": \"boolean\"}");
        for (int i = 1; i <= 24; i++) {
            definitions.append(", \"d%d\": {\"properties\": {\"l\": {\"$ref\": \"#/definitions/d%d\"}, "
                    .formatted(i, i - 1)).append("\"r\": {\"$ref\": \"#/definitions/d%d\"}}}".formatted(i - 1));
        }
        var result = create("{\"definitions\": {" + definitions + "}, \"properties\": {"
                + "\"a\": {\"$ref\": \"#/definitions/d24\"}, \"b\": {\"type\": \"string\"}}}");
        var properties = result.getAsJsonObject("properties");
        assertEquals(VSCodeSettingsSchema.MAX_SETTINGS, properties.size());
        assertTrue("the other settings stay", properties.has("b"));
        assertReferences(result, properties);
    }

    public void testWhatIsNoSchemaIsLeftOut() {
        assertProperties("{\"a\": {}}", "{\"properties\": ", "[]", "{}", "{\"properties\": 1}",
                "{\"properties\": {\"a\": {}, \"files.a\": {}, \"$schema\": {}}}");
    }

    public void testTheSchemasOfAllTemplatesTogether() {
        var schemas = LanguageServerTemplateManager.getInstance().getTemplates().stream()
                .map(template -> template.getConfigurationSchema())
                .filter(schema -> schema != null && !schema.isBlank())
                .toList();
        assertTrue("the templates must have schemas", schemas.size() > 5);
        var result = create(schemas.toArray(String[]::new));
        assertFalse("any other key is allowed", result.has("additionalProperties"));
        assertTrue(result.getAsJsonObject("properties").has("gopls"));
        assertTrue(result.getAsJsonObject("properties").has("typescript.format.indentSize"));
        assertReferences(result, result);
        for (String schema : schemas) {
            int size = create(schema).getAsJsonObject("properties").size();
            assertTrue("each setting has its dotted key: " + size, size < VSCodeSettingsSchema.MAX_SETTINGS / 2);
        }
    }

    public void testTheSettingsWhichALanguageServerDeclaresHaveTheirNamesInTheFile() {
        Map<String, String> names = new LinkedHashMap<>();
        names.put("lint.run", "run");
        names.put("lint.save.mode", "save.mode");
        names.put("lint.problems", "problems");
        names.put("lint.none", "none");
        String schema = """
                {"properties": {"run": {"type": "string"}, "other": {}, "problems": {"properties": {"a": {}}},
                                "save": {"properties": {"mode": {"type": "boolean"}, "rules": {}}}}}""";
        var result = JsonParser.parseString(VSCodeSettingsSchema.create(
                Map.of(new ServerSchema(schema, new VSCodeSettingNames(names)), "Test"))).getAsJsonObject();
        assertEquals(JsonParser.parseString("""
                {"lint.run": {"type": "string"}, "lint.save.mode": {"type": "boolean"},
                 "lint.problems": {"properties": {"a": {}}}, "lint.problems.a": {}}"""), result.get("properties"));
    }

    public void testTheSettingsOfTheTemplatesHaveTheirNamesInTheFile() {
        JsonObject eslint = createOfTemplate("vscode-eslint-language-server");
        assertContainsElements(eslint.keySet(), "eslint.run", "eslint.format.enable", "eslint.codeActionsOnSave.mode",
                "eslint.rules.customizations", "eslint.codeAction.disableRuleComment.location");
        assertEmpty("only those of the extension of VS Code",
                eslint.keySet().stream().filter(key -> !key.startsWith("eslint.")).toList());
        assertEquals("boolean", eslint.getAsJsonObject("eslint.format.enable").get("type").getAsString());

        JsonObject basedpyright = createOfTemplate("basedpyright");
        assertContainsElements(basedpyright.keySet(), "basedpyright", "basedpyright.analysis.typeCheckingMode",
                "basedpyright.analysis.diagnosticSeverityOverrides", "basedpyright.analysis.inlayHints.variableTypes",
                "python.pythonPath");

        assertContainsElements(createOfTemplate("vue-js-language-server").keySet(), "vue.inlayHints.missingProps",
                "vue.format.template.initialIndent", "vue.complete.casing.tags");
        // Without "docker", whose other settings the server doesn't get
        assertSameElements(createOfTemplate("docker-language-server").keySet(), "docker.lsp", "docker.lsp.telemetry",
                "docker.lsp.experimental", "docker.lsp.experimental.vulnerabilityScanning",
                "docker.lsp.experimental.scout", "docker.lsp.experimental.scout.criticalHighVulnerabilities",
                "docker.lsp.experimental.scout.notPinnedDigest", "docker.lsp.experimental.scout.recommendedTag");
    }

    public void testTheConfigurationsOfTheTemplatesHaveOnlySettingsOfTheirSchema() {
        for (String id : List.of("vscode-eslint-language-server", "stylelint-lsp", "basedpyright",
                "vue-js-language-server", "docker-language-server")) {
            var template = template(id);
            assertHasSettings(id, JsonParser.parseString(template.getConfigurationSchema()).getAsJsonObject(),
                    JsonParser.parseString(template.getConfiguration()).getAsJsonObject());
        }
    }

    private static void assertHasSettings(@NotNull String path, @NotNull JsonObject schema,
                                          @NotNull JsonObject configuration) {
        var properties = schema.getAsJsonObject("properties");
        if (properties == null) {
            return;
        }
        for (var entry : configuration.entrySet()) {
            String setting = path + "." + entry.getKey();
            var property = properties.getAsJsonObject(entry.getKey());
            assertNotNull(setting, property);
            String type = entry.getValue().isJsonObject() ? "object" : entry.getValue().isJsonArray() ? "array"
                    : entry.getValue().getAsJsonPrimitive().isBoolean() ? "boolean" : "string";
            assertTrue(setting + " must be a " + type, property.get("type").toString().contains('"' + type + '"'));
            if (property.has("enum")) {
                assertTrue(setting, property.getAsJsonArray("enum").contains(entry.getValue()));
            }
            if (entry.getValue() instanceof JsonObject child) {
                assertHasSettings(setting, property, child);
            }
        }
    }

    private static @NotNull JsonObject createOfTemplate(@NotNull String id) {
        var template = template(id);
        var definition = new UserDefinedLanguageServerDefinition(id, null, "Test", null, null, "", "", Map.of(), false,
                "", true, null, null, null, template.getClientConfiguration(), "", null);
        var declared = VSCodeSettingNames.of(definition.getLanguageServerClientConfiguration());
        var schema = new ServerSchema(template.getConfigurationSchema(), Objects.requireNonNull(declared));
        return JsonParser.parseString(VSCodeSettingsSchema.create(Map.of(schema, "Test"))).getAsJsonObject()
                .getAsJsonObject("properties");
    }

    private static @NotNull LanguageServerTemplate template(@NotNull String id) {
        return Objects.requireNonNull(LanguageServerTemplateManager.getInstance().findTemplateById(id), id);
    }

    private static void assertReferences(@NotNull JsonObject root, @NotNull JsonElement element) {
        if (element instanceof JsonObject object) {
            if (object.has("$ref") && object.get("$ref").isJsonPrimitive()) {
                find(root, object.get("$ref").getAsString());
            }
            object.entrySet().forEach(entry -> assertReferences(root, entry.getValue()));
        } else if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(item -> assertReferences(root, item));
        }
    }

    private static @NotNull JsonObject resolve(@NotNull JsonObject root, @NotNull String property) {
        return find(root, root.getAsJsonObject("properties").getAsJsonObject(property).get("$ref").getAsString());
    }

    private static @NotNull JsonObject find(@NotNull JsonObject root, @NotNull String reference) {
        assertTrue(reference, reference.startsWith("#/"));
        JsonObject current = root;
        for (String name : reference.substring(2).split("/")) {
            current = Objects.requireNonNull(current.getAsJsonObject(name), reference);
        }
        return current;
    }

    private static @NotNull JsonObject create(@NotNull String... schemas) {
        Map<ServerSchema, String> names = new LinkedHashMap<>();
        List.of(schemas).forEach(schema -> names.put(new ServerSchema(schema, null), "Test"));
        return JsonParser.parseString(VSCodeSettingsSchema.create(names)).getAsJsonObject();
    }

    private static void assertProperties(@NotNull String expected, @NotNull String... schemas) {
        assertEquals(JsonParser.parseString(expected), create(schemas).get("properties"));
    }
}
