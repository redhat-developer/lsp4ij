/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The base of a server has the values of its template, and a version which is a hash of them (#2604): it changes when
 * a value changes, and only then.
 */
public class ServerTemplateBaseTest extends LightPlatformTestCase {

    public void testTheBaseOfALanguageServerHasTheValuesOfItsTemplate() {
        var template = languageServerTemplate(t -> {});

        var base = LanguageServerTemplateBase.of(template);

        assertEquals("{\"trace\": true}", base.getClientConfiguration());
        assertEquals("{\"server\": {\"lint\": true}}", base.getConfiguration());
        assertEquals("{\"type\": \"object\"}", base.getConfigurationSchema());
        assertEquals("{\"provideFormatter\": true}", base.getInitializationOptions());
        assertEquals("{\"id\": \"server\"}", base.getInstallerConfiguration());
        assertEquals(template.getAllMappings(), base.getMappings());
        assertNotSame("a copy", template.getFileTypeMappings().get(0), base.getMappings().get(1));
        assertTrue(base.getTemplateVersion(), base.getTemplateVersion().matches("sha256:[0-9a-f]{64}"));
    }

    public void testTheVersionOfALanguageServerTemplateChangesWithEachOfItsValues() {
        String version = LanguageServerTemplateBase.of(languageServerTemplate(t -> {})).getTemplateVersion();

        assertEquals("the same values", version,
                LanguageServerTemplateBase.of(languageServerTemplate(t -> {})).getTemplateVersion());
        List<Consumer<LanguageServerTemplate>> changes = List.of(
                t -> t.setClientConfiguration("{\"trace\": false}"),
                t -> t.setConfiguration("{}"),
                t -> t.setConfigurationSchema(null),
                t -> t.setInitializationOptions("{\"provideFormatter\": false}"),
                t -> t.setInstallerConfiguration("{\"id\": \"other\"}"),
                t -> t.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("JSON", "json")),
                t -> t.getFileTypeMappings().set(0, ServerMappingSettings.createFileNamePatternsMappingSettings(
                        List.of("*.srv", "*.server"), "server")));
        for (var change : changes) {
            assertFalse(version.equals(LanguageServerTemplateBase.of(languageServerTemplate(change))
                    .getTemplateVersion()));
        }
    }

    public void testTheValuesWhichTheBaseDoesNotHaveDoNotChangeTheVersion() {
        String version = LanguageServerTemplateBase.of(languageServerTemplate(t -> {})).getTemplateVersion();

        // The command and the working directory have the user's own paths, and the name is the user's
        assertEquals(version, LanguageServerTemplateBase.of(languageServerTemplate(t -> {
            t.setName("Renamed");
            t.setWorkingDir("$USER_HOME$/server");
            t.setExperimental("{\"experimental\": true}");
        })).getTemplateVersion());
    }

    public void testTheLineSeparatorsOfTheTemplateDoNotChangeTheVersion() {
        String version = LanguageServerTemplateBase.of(languageServerTemplate(
                t -> t.setConfiguration("{\n  \"server\": {}\n}\n"))).getTemplateVersion();

        assertEquals(version, LanguageServerTemplateBase.of(languageServerTemplate(
                t -> t.setConfiguration("{\r\n  \"server\": {}\r\n}\r\n"))).getTemplateVersion());
    }

    public void testTheBaseOfADebugAdapterHasTheValuesOfItsTemplate() {
        var template = debugAdapterTemplate(t -> {});

        var base = DAPTemplateBase.of(template);

        assertEquals(2, base.getLaunchConfigurations().size());
        var launch = base.getLaunchConfigurations().get(0);
        assertEquals("launch.json", launch.getId());
        assertEquals("Launch file", launch.getName());
        assertEquals("{\"request\": \"launch\"}", launch.getContent());
        assertSame(DebugMode.LAUNCH, launch.getType());
        assertNotSame("a copy", template.getLaunchConfigurations().get(0), launch);
        assertEquals("{\"id\": \"adapter\"}", base.getInstallerConfiguration());
        assertEquals(template.getAllMappings(), base.getMappings());
        assertTrue(base.getTemplateVersion(), base.getTemplateVersion().matches("sha256:[0-9a-f]{64}"));
    }

    public void testTheVersionOfADebugAdapterTemplateChangesWithEachOfItsValues() {
        String version = DAPTemplateBase.of(debugAdapterTemplate(t -> {})).getTemplateVersion();

        assertEquals("the same values", version,
                DAPTemplateBase.of(debugAdapterTemplate(t -> {})).getTemplateVersion());
        List<Consumer<DAPTemplate>> changes = List.of(
                t -> t.getLaunchConfigurations().get(0).setContent("{\"request\": \"launch\", \"stopOnEntry\": true}"),
                t -> t.getLaunchConfigurations().get(1).setName("Attach to a process"),
                t -> t.getLaunchConfigurations().remove(1),
                t -> t.setInstallerConfiguration(null),
                t -> t.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("Python", "python")));
        for (var change : changes) {
            assertFalse(version.equals(DAPTemplateBase.of(debugAdapterTemplate(change)).getTemplateVersion()));
        }
        // The command and the attach settings aren't in the base
        assertEquals(version, DAPTemplateBase.of(debugAdapterTemplate(t -> {
            t.setAttachPort("5678");
            t.setConnectTimeout(5000);
        })).getTemplateVersion());
    }

    public void testTheMappingsAreWrittenAsATemplateWritesThem() {
        // A mapping with neither a language nor a file type, which the settings can't have, is left out
        var neither = new ServerMappingSettings();
        neither.setLanguageId("less");
        var mappings = List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.mts", "tsconfig.json"), "ts"),
                ServerMappingSettings.createLanguageMappingSettings("TypeScript", "typescript"),
                neither,
                ServerMappingSettings.createFileTypeMappingSettings("JavaScript", null));
        assertEquals("""
                {
                  "languageMappings": [
                    {
                      "language": "TypeScript",
                      "languageId": "typescript"
                    }
                  ],
                  "fileTypeMappings": [
                    {
                      "fileType": {
                        "name": "JavaScript"
                      }
                    },
                    {
                      "fileType": {
                        "patterns": [
                          "*.mts",
                          "tsconfig.json"
                        ]
                      },
                      "languageId": "ts"
                    }
                  ]
                }""", ServerMappingSettings.toTemplateJson(mappings));
    }

    public void testTheMappingsAreWrittenTheSameWayHoweverTheSettingsKeepThem() {
        // As a template declares them, a file type with its patterns, and as the settings page of a language server
        // keeps them, the file type in its table and the patterns in theirs
        String declared = ServerMappingSettings.toTemplateJson(List.of(
                fileTypeWithPatterns("Ada", "*.ada", "ada"),
                fileTypeWithPatterns("GNAT Project", "*.gpr", "gpr")));
        String kept = ServerMappingSettings.toTemplateJson(List.of(
                ServerMappingSettings.createFileTypeMappingSettings("GNAT Project", "gpr"),
                ServerMappingSettings.createFileTypeMappingSettings("Ada", "ada"),
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.gpr"), "gpr"),
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.ada"), "ada")));

        assertEquals(declared, kept);
        assertEquals("""
                {
                  "languageMappings": [],
                  "fileTypeMappings": [
                    {
                      "fileType": {
                        "name": "Ada"
                      },
                      "languageId": "ada"
                    },
                    {
                      "fileType": {
                        "name": "GNAT Project"
                      },
                      "languageId": "gpr"
                    },
                    {
                      "fileType": {
                        "patterns": [
                          "*.ada"
                        ]
                      },
                      "languageId": "ada"
                    },
                    {
                      "fileType": {
                        "patterns": [
                          "*.gpr"
                        ]
                      },
                      "languageId": "gpr"
                    }
                  ]
                }""", declared);
    }

    private static @NotNull LanguageServerTemplate languageServerTemplate(
            @NotNull Consumer<LanguageServerTemplate> change) {
        var template = new LanguageServerTemplate();
        template.setId("server");
        template.setName("Server");
        template.setClientConfiguration("{\"trace\": true}");
        template.setConfiguration("{\"server\": {\"lint\": true}}");
        template.setConfigurationSchema("{\"type\": \"object\"}");
        template.setInitializationOptions("{\"provideFormatter\": true}");
        template.setInstallerConfiguration("{\"id\": \"server\"}");
        template.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("TEXT", "text"));
        template.addFileTypeMapping(fileTypeWithPatterns("Server", "*.srv", "server"));
        change.accept(template);
        return template;
    }

    private static @NotNull DAPTemplate debugAdapterTemplate(@NotNull Consumer<DAPTemplate> change) {
        var template = new DAPTemplate();
        template.setId("adapter");
        template.setName("Adapter");
        template.setLaunchConfigurations(new ArrayList<>(List.of(
                new LaunchConfiguration("launch.json", "Launch file", "{\"request\": \"launch\"}", DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", "{\"request\": \"attach\"}", DebugMode.ATTACH))));
        template.setInstallerConfiguration("{\"id\": \"adapter\"}");
        template.addFileTypeMapping(fileTypeWithPatterns("Python", "*.py", "python"));
        change.accept(template);
        return template;
    }

    /**
     * Returns a mapping of a file type with its patterns, as a template declares it.
     */
    private static @NotNull ServerMappingSettings fileTypeWithPatterns(@NotNull String fileType,
                                                                       @NotNull String pattern,
                                                                       @NotNull String languageId) {
        var json = new JsonObject();
        var fileTypeJson = new JsonObject();
        fileTypeJson.addProperty("name", fileType);
        var patterns = new JsonArray();
        patterns.add(pattern);
        fileTypeJson.add("patterns", patterns);
        json.add("fileType", fileTypeJson);
        json.addProperty("languageId", languageId);
        return new Gson().fromJson(json, ServerMappingSettings.class);
    }
}
