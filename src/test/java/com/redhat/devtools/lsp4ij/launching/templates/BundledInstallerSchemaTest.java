/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.jetbrains.jsonSchema.impl.inspections.JsonSchemaComplianceInspection;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryPointBean;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskRegistry;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.ServerInstallerJsonSchemaFileProvider;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The schema which the Installer tab of a language server or a debug adapter gives to its {@code installer.json}, for
 * completion and validation, describes the format which {@link InstallerTaskRegistry} and the task factories load
 * (#2816): the bundled installers follow it, it flags a key which LSP4IJ doesn't read, and it has every key which the
 * loader reads.
 */
public class BundledInstallerSchemaTest extends BasePlatformTestCase {

    private static final String SCHEMA = "/jsonSchema/installerSettings.schema.json";

    /**
     * The key which the loader reads but ignores: a task which is a reference to another one does nothing yet.
     */
    private static final Set<String> IGNORED_BY_THE_LOADER = Set.of("ref");

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The files of the IDE can still have the schema of an older build, from another run of the tests. LSP4IJ
        // refreshes it as it is first used, and IntelliJ then restarts the highlighting which uses it, which fails here
        URL url = ServerInstallerJsonSchemaFileProvider.class.getResource(SCHEMA);
        assertNotNull(SCHEMA, url);
        var schema = VfsUtil.findFileByURL(url);
        assertNotNull(SCHEMA, schema);
        schema.refresh(false, false);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        myFixture.enableInspections(new JsonSchemaComplianceInspection());
    }

    public void testEveryBundledInstallerFollowsTheSchema() throws Exception {
        var installers = BundledTemplateCommandsTest.bundledTexts("installer\\.json");
        assertTrue("the installers of the bundled templates: " + installers.keySet(), installers.size() > 40);
        var problems = new TreeMap<String, List<String>>();
        installers.forEach((file, text) -> {
            var found = problemsOf(file, text);
            if (!found.isEmpty()) {
                problems.put(file, found);
            }
        });
        assertEquals("the problems which the schema finds in the bundled installers", Map.of(), problems);
    }

    public void testTheSchemaFlagsWhatTheLoaderDoesNotRead() {
        var problems = problemsOf("lsp/old/installer.json", """
                {
                  "name": "Old format",
                  "steps": [],
                  "check": {
                    "exec": {
                      "name": "Check",
                      "comand": "which old"
                    }
                  },
                  "run": {
                    "fileExists": {
                      "file": { "linux": "/usr/bin/old" }
                    }
                  }
                }
                """);
        assertTrue("the steps of the old format: " + problems, problems.stream().anyMatch(p -> p.contains("steps")));
        assertTrue("a misspelt key of an exec: " + problems, problems.stream().anyMatch(p -> p.contains("comand")));
        assertTrue("linux, which the loader doesn't read, rather than unix: " + problems,
                problems.stream().anyMatch(p -> p.contains("linux")));
    }

    /**
     * The version of a checkRuntime is a range which the list of the runtimes can compare (#3007).
     */
    public void testTheSchemaFlagsAVersionWhichIsNoRange() {
        var ranges = List.of(">=25", ">=22.2 <25", "<25");
        var others = List.of("25", ">25", ">= 25", "^22", ">=22  <25", ">=22 || >=24", "");
        for (int i = 0; i < ranges.size(); i++) {
            assertEquals(ranges.get(i), List.of(), problemsOfVersion("range" + i, ranges.get(i)));
        }
        for (int i = 0; i < others.size(); i++) {
            assertSize(1, problemsOfVersion("other" + i, others.get(i)));
        }
    }

    private @NotNull List<String> problemsOfVersion(@NotNull String folder, @NotNull String version) {
        return problemsOf("lsp/" + folder + "/installer.json", """
                { "name": "Range", "start": { "checkRuntime": { "command": "java -version", "version": "%s" } } }
                """.formatted(version));
    }

    public void testTheSchemaLetsAPluginAddATypeOfTask() {
        assertEquals(List.of(), problemsOf("lsp/plugin/installer.json", """
                {
                  "name": "A task of a plugin",
                  "run": {
                    "myTask": {
                      "name": "My task",
                      "myKey": "my value",
                      "onSuccess": { "initialize": { "timeout": 5000 } }
                    }
                  }
                }
                """));
    }

    public void testCompletionOffersTheKeysWhichTheLoaderReads() {
        myFixture.configureByText(ServerInstallerJsonSchemaFileProvider.INSTALLER_JSON_FILE_NAME, "{\n  <caret>\n}");
        var keys = completeKeys();
        assertContainsElements(keys, "check", "run", "start", "minLsp4ijVersion", "executeOnStartServer");
        assertDoesntContain(keys, "steps");

        myFixture.configureByText(ServerInstallerJsonSchemaFileProvider.INSTALLER_JSON_FILE_NAME,
                "{\n  \"run\": {\n    <caret>\n  }\n}");
        assertContainsElements(completeKeys(),
                "exec", "download", "checkRuntime", "initialize", "fileExists", "configureServer",
                "replaceTemplateCommand", "setInput", "showMessage", "textMateBundle");
    }

    public void testTheSchemaHasEveryKeyWhichTheLoaderReads() throws Exception {
        JsonObject schema = readSchema();
        var missing = new TreeSet<String>();

        var installerKeys = schema.getAsJsonObject("properties").keySet();
        var readByTheRegistry = new TreeSet<>(jsonProperties(InstallerTaskRegistry.class));
        readByTheRegistry.add(MinLsp4ijVersion.JSON_PROPERTY);
        readByTheRegistry.removeAll(IGNORED_BY_THE_LOADER);
        readByTheRegistry.stream().filter(key -> !installerKeys.contains(key))
                .forEach(key -> missing.add("installer: " + key));

        var definitions = schema.getAsJsonObject("definitions");
        var taskTypes = schema.getAsJsonObject("definitions").getAsJsonObject("task")
                .getAsJsonObject("properties").keySet();
        var factories = InstallerTaskFactoryPointBean.EP_NAME.getExtensionList();
        assertFalse("the task factories of LSP4IJ", factories.isEmpty());
        for (var factory : factories) {
            if (!taskTypes.contains(factory.type)) {
                missing.add("task type: " + factory.type);
                continue;
            }
            var keys = new TreeSet<String>();
            collectProperties(definitions.get(factory.type), definitions, keys, new TreeSet<>());
            var read = new TreeSet<>(jsonProperties(Class.forName(factory.factoryClass)));
            read.addAll(jsonProperties(InstallerTaskFactoryBase.class));
            read.stream().filter(key -> !keys.contains(key)).forEach(key -> missing.add(factory.type + ": " + key));
        }
        assertEquals("the keys which the loader reads and the schema doesn't describe", Set.of(), missing);
    }

    /**
     * Returns the keys which completion offers at the caret, without the quotes which it adds to them.
     */
    private @NotNull List<String> completeKeys() {
        myFixture.completeBasic();
        return Objects.requireNonNull(myFixture.getLookupElementStrings()).stream()
                .map(key -> key.replaceAll("^\"|\"$", ""))
                .toList();
    }

    /**
     * Returns the problems which the schema finds in the given installer, opened under the given path.
     */
    private @NotNull List<String> problemsOf(@NotNull String path, @NotNull String text) {
        var file = myFixture.addFileToProject(path, text);
        assertEquals(ServerInstallerJsonSchemaFileProvider.INSTALLER_JSON_FILE_NAME, file.getName());
        myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
        List<String> problems = new ArrayList<>();
        for (HighlightInfo info : myFixture.doHighlighting()) {
            if (info.getSeverity().compareTo(HighlightSeverity.WEAK_WARNING) >= 0 && info.getDescription() != null) {
                problems.add(info.getDescription() + " at " + text.substring(info.getStartOffset(), info.getEndOffset()));
            }
        }
        return problems;
    }

    /**
     * Returns the keys of the JSON which the given class reads, its constants named {@code *_JSON_PROPERTY}.
     */
    private static @NotNull Set<String> jsonProperties(@NotNull Class<?> type) throws IllegalAccessException {
        var keys = new TreeSet<String>();
        for (Field field : type.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) && field.getType() == String.class
                    && field.getName().endsWith("JSON_PROPERTY")) {
                field.setAccessible(true);
                keys.add((String) field.get(null));
            }
        }
        return keys;
    }

    /**
     * Collects the names of the properties of the given part of the schema and of the parts in it, following the
     * references to definitions, but not to the definition of a task, whose keys are those of its own type.
     */
    private static void collectProperties(@NotNull JsonElement element,
                                          @NotNull JsonObject definitions,
                                          @NotNull Set<String> keys,
                                          @NotNull Set<String> followed) {
        if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(item -> collectProperties(item, definitions, keys, followed));
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        var object = element.getAsJsonObject();
        if (object.has("$ref")) {
            String name = object.get("$ref").getAsString().substring("#/definitions/".length());
            if (!name.equals("task") && followed.add(name)) {
                collectProperties(definitions.get(name), definitions, keys, followed);
            }
        }
        if (object.has("properties")) {
            keys.addAll(object.getAsJsonObject("properties").keySet());
        }
        for (var member : object.entrySet()) {
            if (!member.getKey().equals("$ref")) {
                collectProperties(member.getValue(), definitions, keys, followed);
            }
        }
    }

    private static @NotNull JsonObject readSchema() throws IOException {
        try (InputStream schema = ServerInstallerJsonSchemaFileProvider.class.getResourceAsStream(SCHEMA)) {
            assertNotNull(SCHEMA, schema);
            return JsonParser.parseString(new String(schema.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
    }
}
