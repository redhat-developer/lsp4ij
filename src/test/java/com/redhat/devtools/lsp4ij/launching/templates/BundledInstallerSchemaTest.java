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

import com.google.gson.JsonObject;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryPointBean;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskRegistry;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.settings.jsonSchema.ServerInstallerJsonSchemaFileProvider;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * The schema which the Installer tab of a language server or a debug adapter gives to its {@code installer.json}, for
 * completion and validation, describes the format which {@link InstallerTaskRegistry} and the task factories load
 * (#2816): the bundled installers follow it, it flags a key which LSP4IJ doesn't read, and it has every key which the
 * loader reads.
 */
public class BundledInstallerSchemaTest extends JsonSchemaTestCase {

    private static final String SCHEMA = "/jsonSchema/installerSettings.schema.json";

    /**
     * The key which the loader reads but ignores: a task which is a reference to another one does nothing yet.
     */
    private static final Set<String> IGNORED_BY_THE_LOADER = Set.of("ref");

    public BundledInstallerSchemaTest() {
        super(SCHEMA);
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
        JsonObject schema = readSchema(SCHEMA);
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
}
