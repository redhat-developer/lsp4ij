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

import com.google.gson.JsonParser;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.json.codeinsight.JsonStandardComplianceInspection;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.util.ReflectionUtil;
import com.jetbrains.jsonSchema.impl.inspections.JsonSchemaComplianceInspection;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.LSPJsonSchemaProviderFactory;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.VSCodeSettingsJsonSchemaManager;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Tests {@code .vscode/settings.json} with the JSON module of the IDE (#2920): the completion and the validation of the
 * settings of the language servers, and the settings of a file which isn't valid.
 */
public class VSCodeSettingsJsonModuleTest extends UsefulTestCase {

    private static final String PROVIDER = "LSP4IJ .vscode/settings.json";

    private static final String SCHEMA = """
            {
              "$schema": "http://json-schema.org/draft-07/schema#",
              "type": "object",
              "additionalProperties": false,
              "definitions": { "level": { "enum": ["low", "high"] } },
              "properties": {
                "demo.trace": { "type": "boolean", "description": "Traces" },
                "demo.level": { "$ref": "#/definitions/level" },
                "nested": { "type": "object", "properties": { "check": { "type": "boolean" } } },
                "editor.demo": { "type": "boolean" }
              }
            }""";

    private CodeInsightTestFixture fixture;
    private final List<UserDefinedLanguageServerDefinition> definitions = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var factory = IdeaTestFixtureFactory.getFixtureFactory();
        fixture = factory.createCodeInsightFixture(factory.createFixtureBuilder(getName()).getFixture());
        fixture.setUp();
        // The IDE inspects only the files of a module
        WriteAction.runAndWait(() -> {
            var project = fixture.getProject();
            var base = Path.of(Objects.requireNonNull(project.getBasePath()));
            var folder = Objects.requireNonNull(VfsUtil.createDirectoryIfMissing(base.toString()));
            var module = ModuleManager.getInstance(project).newModule(base.resolve("test.iml"), "EMPTY_MODULE");
            ModuleRootModificationUtil.addContentRoot(module, folder);
        });
        addServer(SCHEMA);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            definitions.forEach(definition -> LanguageServersRegistry.getInstance()
                    .removeServerDefinition(fixture.getProject(), definition));
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            try {
                fixture.tearDown();
            } finally {
                super.tearDown();
            }
        }
    }

    public void testCompletionOfTheSettingsOfTheLanguageServers() throws Exception {
        assertContainsElements(complete("{ <caret> }"), "demo.trace", "demo.level", "nested", "nested.check");
        assertDoesntContain(complete("{ <caret> }"), "editor.demo");
        assertContainsElements(complete("{ \"nested\": { <caret> } }"), "check");
        assertContainsElements(complete("{ \"demo.level\": <caret> }"), "low", "high");
        assertContainsElements(complete("{ \"nested.check\": <caret> }"), "true", "false");
    }

    public void testALanguageServerWhichIsAddedLaterIsCompleted() throws Exception {
        assertDoesntContain(complete("{ <caret> }"), "later.key");

        addServer("{\"properties\": {\"later.key\": {\"type\": \"string\"}}}");
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        assertContainsElements(complete("{ <caret> }"), "later.key", "demo.trace");

        var added = definitions.remove(1);
        LanguageServersRegistry.getInstance().removeServerDefinition(fixture.getProject(), added);
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        assertDoesntContain(complete("{ <caret> }"), "later.key");
    }

    public void testAChangedSchemaOfALanguageServerIsUsed() throws Exception {
        fixture.enableInspections(new JsonSchemaComplianceInspection());
        assertContainsElements(complete("{ <caret> }"), "demo.trace");

        setSchema(definitions.get(0), "{\"properties\": {\"new.a\": {\"type\": \"string\"}, \"new.b\": {}}}");
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        var items = complete("{ <caret> }");
        assertContainsElements(items, "new.a", "new.b");
        assertDoesntContain(items, "demo.trace");
        open(".vscode/settings.json", "{ \"demo.trace\": 5, \"new.a\": 6 }");
        assertEquals(List.of("6"), problems());
    }

    public void testTheNamesWhichTheClientConfigurationDeclaresAreCompleted() throws Exception {
        assertContainsElements(complete("{ <caret> }"), "demo.trace", "nested.check");

        setClientConfiguration(definitions.get(0), """
                {"vsCodeSettings": {"sections": ["demo.level"], "names": {"lint": "nested"}}}""");
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        var items = complete("{ <caret> }");
        assertContainsElements(items, "demo.level", "lint", "lint.check");
        assertDoesntContain(items, "demo.trace", "nested", "nested.check");
        assertContainsElements(complete("{ \"demo.level\": <caret> }"), "low", "high");
    }

    public void testALanguageServerWhichTheProjectSharesIsCompleted() throws Exception {
        assertDoesntContain(complete("{ <caret> }"), "shared.a");

        Path folder = Files.createDirectories(Path.of(Objects.requireNonNull(fixture.getProject().getBasePath()))
                .resolve(".lsp4ij").resolve("lsp").resolve("shared"));
        Files.writeString(folder.resolve("template.json"), """
                {
                  "id": "%s",
                  "name": "Shared",
                  "programArgs": {"default": "server"},
                  "fileTypeMappings": [{"fileType": {"patterns": ["*.sharedvsjson"]}, "languageId": "shared"}]
                }""".formatted(UUID.randomUUID()));
        Files.writeString(folder.resolve("settings.schema.json"), "{\"properties\": {\"shared.a\": {}}}");
        loadTheSharedServers();
        assertContainsElements(complete("{ <caret> }"), "shared.a", "demo.trace");

        Files.writeString(folder.resolve("settings.schema.json"), "{\"properties\": {\"shared.other\": {}}}");
        loadTheSharedServers();
        var items = complete("{ <caret> }");
        assertContainsElements(items, "shared.other");
        assertDoesntContain(items, "shared.a");
    }

    private void loadTheSharedServers() {
        ProjectServerTestSupport.refreshItsFolder(fixture.getProject());
        ProjectServerTestSupport.loadTheChanges(fixture.getProject());
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
    }

    public void testAClosedProjectListensNoLonger() throws Exception {
        // The project of the test listens before
        assertTrue(hasProvider(fixture.getProject()));
        long before = countListeners();
        var lifetime = Disposer.newDisposable();
        try {
            assertTrue(hasProvider(
                    PlatformTestUtil.loadAndOpenProject(
                            FileUtil.createTempDirectory("vscode-settings", null, true).toPath(), lifetime)));
            assertEquals("the project hears of the language servers and of their settings", before + 2,
                    countListeners());
        } finally {
            Disposer.dispose(lifetime);
        }
        assertEquals(before, countListeners());
    }

    /**
     * Counts the listeners of the schema of the file in the services of the IDE, which outlive a project. A search for
     * the project from there also finds what the IDE itself still holds of it, as a timer of the highlighting.
     */
    private static long countListeners() {
        return Stream.of(
                        ReflectionUtil.getField(LanguageServersRegistry.class, LanguageServersRegistry.getInstance(),
                                Collection.class, "listeners"),
                        ReflectionUtil.getField(LanguageServerSettings.class,
                                GlobalLanguageServerSettings.getInstance(), Collection.class, "listeners"))
                .flatMap(listeners -> Stream.of(listeners.toArray()))
                .filter(listener -> listener.getClass().getName()
                        .startsWith(VSCodeSettingsJsonSchemaManager.class.getName()))
                .count();
    }

    private static boolean hasProvider(@NotNull Project project) {
        return new LSPJsonSchemaProviderFactory().getProviders(project).stream()
                .anyMatch(provider -> provider.getName().equals(PROVIDER));
    }

    public void testTheDefaultProjectHasNoSettingsFile() {
        assertFalse(hasProvider(ProjectManager.getInstance().getDefaultProject()));
    }

    public void testAnotherSettingsFileHasNoCompletion() throws Exception {
        for (String path : List.of("other/settings.json", "sub/.vscode/settings.json")) {
            open(path, "{ <caret> }");
            fixture.completeBasic();
            assertDoesntContain(Objects.requireNonNullElse(fixture.getLookupElementStrings(), List.of()),
                    "demo.trace");
        }
    }

    public void testOnlyWrongValuesOfTheLanguageServersAreMarked() throws Exception {
        fixture.enableInspections(new JsonSchemaComplianceInspection(), new JsonStandardComplianceInspection());
        String content = """
                {
                  // A comment
                  "editor.fontSize": 12,
                  "[go]": { "editor.formatOnSave": true },
                  "demo.level": "high",
                  "nested.check": true,
                }""";
        open(".vscode/settings.json", content);
        assertEquals("nothing is wrong", List.of(), problems());

        open(".vscode/settings.json", "{ \"demo.trace\": 5, \"demo.level\": \"none\", \"nested.check\": 1 }");
        assertEquals(List.of("5", "\"none\"", "1"), problems());

        open("sub/.vscode/settings.json", content);
        assertFalse("elsewhere, a comment is marked", problems().isEmpty());
    }

    public void testTheReadableSettingsOfAnInvalidFile() {
        assertRecovered("{\"a\": 1, \"b\": true}", "{\"a\": 1, \"b\": true, <<<<<<<");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": ");
        assertRecovered("{\"a\": 1, \"c\": [1, null, \"x\"]}", "{\"a\": 1, \"b\": , \"c\": [1, null, \"x\"]}");
        assertRecovered("{\"a\": 1, \"b\": -2.5}", "{\"a\": 1\n \"b\": -2.5}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": \"not closed\n}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, 'b': 2, \"c\": 'single', \"d\": tru}");
        assertRecovered("{\"a\": {\"b\": \"x\\\"y\"}}", "{/* c */ \"a\": {\"b\": \"x\\\"y\", \"c\":}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": {\"x\": true,\n \"c\": 2");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": [[\"x\",\n \"c\": 1}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": [{\"x\": [\"y\",\n \"c\": 1}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": [\"x\", 'y', \"z\"], \"c\": [1,,2], d: 3}");
        assertRecovered("{\"a\": 1, \"b\": 3, \"c\": 4}", """
                {
                  "a": 1,
                <<<<<<< HEAD
                  "b": 2,
                =======
                  "b": 3,
                >>>>>>> other
                  "c": 4
                }""");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\":\n \"c\": \"x\"}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": // none\n \"c\" /* c */ : \"x\"}");
        assertRecovered("{\"a\": 1}", "{\"a\": 1, \"b\": [\"x\",\n \"c\": \"y\"}");
        assertNull("no setting", recover("{"));
        assertNull("no object", recover("[1, "));
        assertNull("nothing", recover("<<<"));
    }

    private void assertRecovered(@NotNull String expected, @NotNull String content) {
        assertEquals(content, JsonParser.parseString(expected), recover(content));
    }

    private Object recover(@NotNull String content) {
        return Objects.requireNonNull(VSCodeSettingsRecovery.getInstance()).recover(fixture.getProject(), content);
    }

    private @NotNull List<String> problems() {
        return fixture.doHighlighting().stream()
                .filter(info -> info.getInspectionToolId() != null)
                .map(HighlightInfo::getText)
                .toList();
    }

    private @NotNull List<String> complete(@NotNull String content) throws Exception {
        open(".vscode/settings.json", content);
        fixture.completeBasic();
        var items = fixture.getLookupElementStrings();
        assertNotNull("several items", items);
        // The IDE lists a name with the quotes which it inserts
        return items.stream().map(StringUtil::unquoteString).toList();
    }

    private void open(@NotNull String path, @NotNull String content) throws Exception {
        String text = content.replace("<caret>", "");
        var file = WriteAction.computeAndWait(() -> {
            String project = Objects.requireNonNull(fixture.getProject().getBasePath());
            var folder = VfsUtil.createDirectoryIfMissing(project + "/" + path.substring(0, path.lastIndexOf('/')));
            var child = folder.findOrCreateChildData(this, path.substring(path.lastIndexOf('/') + 1));
            VfsUtil.saveText(child, text);
            FileDocumentManager.getInstance().reloadFiles(child);
            return child;
        });
        fixture.configureFromExistingVirtualFile(file);
        fixture.getEditor().getCaretModel().moveToOffset(Math.max(0, content.indexOf("<caret>")));
    }

    private void addServer(@NotNull String schema) {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test", null,
                null, "test-server", "", Map.of(), false, "", true, schema, null, null, "", "", null);
        LanguageServersRegistry.getInstance().addServerDefinition(fixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.vsjson"), null)));
        definitions.add(definition);
    }

    private void setClientConfiguration(@NotNull UserDefinedLanguageServerDefinition definition,
                                        @NotNull String content) {
        LanguageServersRegistry.getInstance().updateServerDefinition(
                new LanguageServersRegistry.UpdateServerDefinitionRequest(fixture.getProject(), definition,
                        definition.getDisplayName(), null, definition.getCommandLine(),
                        definition.getWorkingDir(), Map.of(), false,
                        List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                                List.of("*.vsjson"), null)),
                        content, null, null, definition.getTransport()), true);
    }

    private static void setSchema(@NotNull UserDefinedLanguageServerDefinition definition, @NotNull String schema) {
        var global = GlobalLanguageServerSettings.getInstance();
        var settings = Objects.requireNonNull(global.getLanguageServerSettings(definition.getId())).copy();
        settings.setConfigurationSchemaContent(schema);
        global.updateSettings(definition.getId(), settings, true);
    }
}
