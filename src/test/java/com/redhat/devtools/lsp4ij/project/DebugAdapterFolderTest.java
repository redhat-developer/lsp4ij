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
package com.redhat.devtools.lsp4ij.project;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.createFileNamePatternsMappingSettings;
import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.createLanguageMappingSettings;

/**
 * The folder of a debug adapter which a project shares in {@code .lsp4ij/dap/<name>/} (#2588), as
 * {@link DebugAdapterFolderReader} reads it and {@link DebugAdapterFolderWriter} writes it, in real folders.
 */
public class DebugAdapterFolderTest extends BasePlatformTestCase {

    // Not the OS of the test, so that the test shows the OS is the one given
    private static final String OS = "unix";
    private static final DebugAdapterFolderWriter WRITER = new DebugAdapterFolderWriter(OS, UnaryOperator.identity(), "\n");
    // The id of a debug adapter, as LSP4IJ gives each
    private static final String ID = "4f7d2c1a-9b3e-4d5f-8a6b-1c2d3e4f5a6b";

    private Path root;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The reader parses as the template manager, and the bundled templates are in the jar of LSP4IJ
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        root = Files.createTempDirectory("lsp4ij-dap-folders").toRealPath();
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(root.toFile()));
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), root.toString());
    }

    public void testAWrittenFolderReadsBackAsTheSameDebugAdapter() throws IOException {
        var model = fullModel();
        var folder = folder("full", Map.of());

        write(model, folder);
        var read = read(folder);

        assertSameModel(model, read);
        assertEquals("the command doesn't give the socket", JsonParser.parseString("{\"mode\": \"startAndConnect\", \"port\": 5678}"),
                json(folder, "template.json").get("socket"));
        assertEquals("0.31.0", json(folder, "base/template.json").get("lastChanged").getAsString());
        assertEquals("Base launch", json(folder, "base/launch.json").get("name").getAsString());
        assertEquals("written again, the folder doesn't change", List.of(), write(read, folder));
    }

    public void testWriteIdWrittenWholeKeepsATemplateIdWhichIsntAString() throws IOException {
        // A copy which loads with the id of its name, whose template id isn't a string: the reader gives none
        String newId = "9c8b7a6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d";
        var model = read(folder("numeric-template-id", Map.of("template.json", """
                {"id": "%s", "templateId": 7, "name": "Ids"}""".formatted(ID)))).withId(newId);
        assertNull(model.templateId());
        // A name without quotes, which the scan doesn't read
        String unquoted = "// The adapter\n{name: \"Unquoted\", \"id\": \"%s\", \"templateId\": 7}".formatted(ID);

        String written = WRITER.writeId(model, new DebugAdapterFolderContent(Map.of("template.json", unquoted)))
                .content().get("template.json");

        assertNotNull(written);
        assertFalse("written whole, without its comments", written.contains("// The adapter"));
        var json = JsonParser.parseString(written).getAsJsonObject();
        assertEquals(newId, json.get("id").getAsString());
        assertEquals("the template id which the model hasn't stays as it is", new JsonPrimitive(7), json.get("templateId"));
        assertEquals("Unquoted", json.get("name").getAsString());
    }

    public void testTheSocketIsWrittenOnlyIfTheCommandAndTheReadyPatternDontGiveTheTransport() throws IOException {
        var folder = folder("socket", Map.of("template.json", """
                {"id": "%s", "name": "Socket", "launch": {"default": "adapter --port ${port}"}}""".formatted(ID)));
        var model = read(folder);
        assertEquals("as a template without socket", UserDefinedDebugAdapterServerDefinition.inferTransport(
                "adapter --port ${port}", 0, null), model.transport());

        write(model.toBuilder().name("Socket 2").build(), folder);
        assertFalse("the command gives the transport", json(folder, "template.json").has("socket"));

        write(read(folder).toBuilder().transport(UserDefinedTransport.STDIO).build(), folder);
        assertEquals(JsonParser.parseString("{\"mode\": \"stdio\"}"), json(folder, "template.json").get("socket"));
        assertEquals(UserDefinedTransport.STDIO, read(folder).transport());

        var noted = folder("socket-noted", Map.of("template.json", """
                {"id": "%s", "name": "Noted", "launch": {"default": "adapter"},
                 "socket": {"mode": "startAndConnect", "port": 5678, "note": "kept"}}""".formatted(ID)));
        write(read(noted).toBuilder().transport(UserDefinedTransport.STDIO).build(), noted);
        assertEquals("the command gives stdio, and the note stays", JsonParser.parseString("{\"mode\": \"stdio\", \"note\": \"kept\"}"),
                json(noted, "template.json").get("socket"));
        assertEquals(UserDefinedTransport.STDIO, read(noted).transport());

        var accept = folder("accept", Map.of("template.json", """
                {"name": "Accept", "socket": {"mode": "startAndAccept", "host": "localhost", "port": 7}}"""));
        assertEquals("LSP4IJ connects to a debug adapter, without host, as the settings store it",
                UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(UserDefinedTransport.Mode.START_AND_CONNECT, 7),
                read(accept).transport());
    }

    public void testASocketOfAnotherModeKeepsNoPortOfTheStandardInputAndOutput() throws IOException {
        // A port which the standard input and output reads back without, which a socket of another mode would read with
        var folder = folder("socket-stale", Map.of("template.json", """
                {"id": "%s", "name": "Stale", "launch": {"default": "adapter"},
                 "socket": {"mode": "stdio", "port": 5000, "note": "kept"}}""".formatted(ID)));
        assertEquals(UserDefinedTransport.STDIO, read(folder).transport());
        var auto = UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(UserDefinedTransport.Mode.START_AND_CONNECT, 0);

        write(read(folder).toBuilder().transport(auto).build(), folder);

        assertEquals("a port LSP4IJ chooses, as the settings store it", auto, read(folder).transport());
        assertEquals(JsonParser.parseString("{\"mode\": \"startAndConnect\", \"note\": \"kept\"}"),
                json(folder, "template.json").get("socket"));
    }

    public void testEveryBundledTemplateReadsAndRoundTrips() throws IOException {
        VirtualFile templates = VfsUtil.findFileByURL(DAPTemplateManager.class.getResource("/templates/dap"));
        assertNotNull(templates);
        int count = 0;
        for (VirtualFile templateFolder : templates.getChildren()) {
            String name = templateFolder.getName();
            DAPTemplate template = DAPTemplateManager.getInstance().createDapTemplate(templateFolder);
            assertNotNull(name, template);
            assertNull(name + " has no socket, and reads as before", template.getTransport());
            assertEquals(name, List.of(), template.getProblems());

            var copy = copyOf(templateFolder, name);
            var model = read(copy);
            assertEquals(name, name, model.templateId());
            assertEquals(name + " gets the transport which its command gives", UserDefinedDebugAdapterServerDefinition.inferTransport(
                    model.command(), model.connectTimeout(), model.debugServerReadyPattern()), model.transport());
            assertEquals(name + " written unchanged, the copy doesn't change", List.of(), write(model, copy));

            var withBase = model.toBuilder().templateBase(DAPTemplateBase.of(template)).build();
            var written = folder(name + "-written", Map.of());
            write(withBase, written);
            assertSameModel(withBase, read(written));
            count++;
        }
        assertTrue("the bundled templates are found", count > 10);
    }

    public void testAFolderCopiedFromABundledTemplateTakesItsIdAsTheTemplateId() throws IOException {
        VirtualFile debugpy = VfsUtil.findFileByURL(DAPTemplateManager.class.getResource("/templates/dap/python-debugpy"));
        assertNotNull(debugpy);
        var copy = copyOf(debugpy, "debugpy");
        var otherCopy = copyOf(debugpy, "debugpy-2");

        var model = read(copy);
        var otherModel = read(otherCopy);

        assertEquals("python-debugpy", model.templateId());
        assertEquals("python-debugpy", otherModel.templateId());
        assertEquals(DebugAdapterFolderReader.folderId("debugpy"), model.id());
        assertFalse("two copies are two debug adapters", model.id().equals(otherModel.id()));
        assertFalse("not the id of a language server in a folder of the same name",
                DebugAdapterFolderReader.folderId("debugpy").equals(LanguageServerFolderReader.folderId("debugpy")));

        write(model.toBuilder().name("My debugpy").build(), copy);
        var template = json(copy, "template.json");
        assertEquals("the id of the debug adapter takes the place of that of the template", model.id(),
                template.get("id").getAsString());
        assertEquals("python-debugpy", template.get("templateId").getAsString());
        assertSameModel(model.toBuilder().name("My debugpy").build(), read(copy));
    }

    public void testADebugConfigurationIsTheFileOfItsIdWithItsNameInIt() throws IOException {
        var folder = folder("configurations", Map.of("template.json", """
                {"id": "%s", "name": "Configurations"}""".formatted(ID),
                "launch.json", "{\"name\": \"Debug file\", \"request\": \"launch\"}",
                "attach.pid.json", "{\"request\": \"attach\"}",
                "README.md", "not a configuration"));

        var configurations = read(folder).launchConfigurations();

        assertEquals(List.of("attach.pid.json", "launch.json"), configurations.stream().map(LaunchConfiguration::getId).toList());
        assertEquals(List.of("undefined", "Debug file"), configurations.stream().map(LaunchConfiguration::getName).toList());
        assertEquals(List.of(DebugMode.ATTACH, DebugMode.LAUNCH), configurations.stream().map(LaunchConfiguration::getType).toList());
    }

    public void testOnlyLaunchAndAttachJsonFilesAreDebugConfigurations() throws IOException {
        Map<String, String> others = Map.of("launch.sh", "#!/bin/sh\nexec adapter \"$@\"\n",
                "launch.json.orig", "{\"name\": \"Old\", ", "attach.notes.txt", "attach to port 5005");
        Map<String, String> files = new LinkedHashMap<>(others);
        files.put("template.json", "{\"id\": \"%s\", \"name\": \"Others\"}".formatted(ID));
        files.put("launch.json", "{\"name\": \"Debug file\"}");
        files.put("attach.json", "{\"name\": \"Attach\"}");
        var folder = folder("others", files);

        var model = read(folder);

        assertEquals(List.of("attach.json", "launch.json"), model.launchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        assertEquals(List.of("launch.json"),
                write(model.toBuilder().launchConfigurations(model.launchConfigurations().subList(0, 1)).build(), folder));
        for (var other : others.entrySet()) {
            assertEquals("the user's file stays as it is", other.getValue(), text("others/" + other.getKey()));
        }
    }

    public void testWriteGivesTheIdsWhichTheDebugConfigurationsReadBackWith() throws IOException {
        var folder = folder("migrated", Map.of("template.json", """
                {"id": "%s", "name": "Migrated"}""".formatted(ID)));
        // As the migration of the DAP run configurations creates them
        var model = read(folder).toBuilder().launchConfigurations(List.of(
                new LaunchConfiguration("launch", "Launch", "{\"request\": \"launch\"}", DebugMode.LAUNCH),
                new LaunchConfiguration("attach", "Attach", "{\"request\": \"attach\"}", DebugMode.ATTACH),
                new LaunchConfiguration("launch.tests.json", "Tests", "{}", DebugMode.LAUNCH))).build();

        var result = WriteAction.compute(() -> {
            var written = WRITER.write(model, DebugAdapterFolderContent.read(folder));
            written.content().writeTo(folder, this);
            return written;
        });

        assertEquals(Map.of(DebugMode.LAUNCH, Map.of("launch", "launch.json", "launch.tests.json", "launch.tests.json"),
                DebugMode.ATTACH, Map.of("attach", "attach.json")), result.configurationIds());
        assertSameElements(read(folder).launchConfigurations().stream().map(LaunchConfiguration::getId).toList(),
                result.configurationIds().values().stream().flatMap(ids -> ids.values().stream()).toList());
    }

    public void testADebugConfigurationWhichIsNoJsonObjectIsNotWritten() throws IOException {
        var folder = folder("not-an-object", Map.of("template.json", """
                {"id": "%s", "name": "Not an object"}""".formatted(ID)));
        String template = text("not-an-object/template.json");
        var model = read(folder).toBuilder().name("Changed").launchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Array", "[\"not\", \"an object\"]", DebugMode.LAUNCH))).build();

        try {
            write(model, folder);
            fail("the reader would refuse the folder");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("\"Array\" (launch.json)"));
        }

        assertEquals("nothing is written", template, text("not-an-object/template.json"));
        assertFalse(Files.exists(root.resolve("not-an-object/launch.json")));
    }

    public void testADebugConfigurationWhichIsNoJsonObjectIsRefusedWithItsFile() throws IOException {
        String template = "{\"id\": \"%s\", \"name\": \"Not an object\"}".formatted(ID);
        String reason = "a debug configuration must be a JSON object, which this file isn't";
        // JSON, which the template manager would cast to an object, with an error which names no file
        int i = 0;
        for (String text : List.of("", "[]", "null", "// Nothing yet\n", "\"launch\"")) {
            for (String file : List.of("launch.json", "attach.pid.json")) {
                var folder = folder("not-an-object-" + i++, Map.of("template.json", template, file, text));
                try {
                    read(folder);
                    fail(file + " with " + text + " must be refused");
                } catch (LanguageServerFolderReader.InvalidJsonFileException e) {
                    assertEquals(file, e.getFile());
                    assertEquals(reason, e.getReason());
                }
            }
        }
        // Those of a base, which the template manager reads too if the base has a template.json
        var base = folder("not-an-object-base", Map.of("template.json", template,
                "base/template.json", template, "base/launch.json", "[]"));
        try {
            read(base);
            fail("the debug configuration of the base must be refused");
        } catch (LanguageServerFolderReader.InvalidJsonFileException e) {
            assertEquals("base/launch.json", e.getFile());
            assertEquals(reason, e.getReason());
        }
        // And only then: without one, the base isn't read
        var noBase = folder("not-an-object-no-base", Map.of("template.json", template, "base/launch.json", "[]"));
        assertNull(read(noBase).templateBase());
    }

    public void testWhatTheTemplateSaysOtherwiseThanLsp4ijReadsItIsGivenToTheCaller() throws IOException {
        var folder = folder("problems", Map.of("template.json", """
                {"id": "%s", "name": "Problems", "socket": {"mode": "typo"},
                 "defaultLaunchConfiguration": "launch.missing.json", "defaultAttachConfiguration": 42}"""
                        .formatted(ID),
                "launch.json", "{\"name\": \"Launch\"}",
                "attach.json", "{\"name\": \"Attach\"}"));
        List<String> problems = new ArrayList<>();

        var model = new DebugAdapterFolderReader(OS).read(folder, DebugAdapterFolderContent.read(folder), problems::add);

        assertEquals(List.of(LanguageServerBundle.messageHtmlBody("language.server.template.socket.mode", "typo"),
                DAPBundle.messageHtmlBody("dap.project.folder.default.configuration.missing",
                        "defaultLaunchConfiguration", "launch.missing.json"),
                DAPBundle.messageHtmlBody("dap.project.folder.default.configuration.missing",
                        "defaultAttachConfiguration", "42")), problems);
        assertEquals("the folder loads, with the first ones by name as the defaults", "Launch",
                LaunchConfiguration.findLaunchConfiguration(model.launchConfigurations()).getName());
        assertEquals("Attach", LaunchConfiguration.findAttachConfiguration(model.launchConfigurations()).getName());
        // A default which the folder has, or none, is no problem
        var fine = folder("fine", Map.of("template.json", """
                {"id": "%s", "name": "Fine", "defaultLaunchConfiguration": "launch.json",
                 "defaultAttachConfiguration": null}""".formatted(ID),
                "launch.json", "{\"name\": \"Launch\"}"));
        List<String> none = new ArrayList<>();
        new DebugAdapterFolderReader(OS).read(fine, DebugAdapterFolderContent.read(fine), none::add);
        assertEquals(List.of(), none);
    }

    public void testDebugConfigurationsAreAddedRenamedMovedAndRemoved() throws IOException {
        var folder = folder("changes", Map.of("template.json", """
                {"id": "%s", "name": "Changes"}""".formatted(ID),
                "launch.json", "{\"name\": \"Debug file\"}",
                "launch.tests.json", "{\"name\": \"Tests\", \"args\": [\"--all\"]}",
                "launch.old.json", "{\"name\": \"Old\"}",
                "attach.json", "{\"name\": \"Attach\"}"));
        List<LaunchConfiguration> configurations = new ArrayList<>(read(folder).launchConfigurations());
        String attach = text("changes/attach.json");
        // In the order of their names: attach.json, launch.json, launch.old.json, launch.tests.json
        configurations.get(1).setName("Renamed");
        configurations.remove(2);
        var tests = configurations.remove(2);
        configurations.add(new LaunchConfiguration("launch.unit.json", tests.getName(), tests.getContent(), DebugMode.LAUNCH));
        // As the migration of the DAP run configurations creates them
        configurations.add(new LaunchConfiguration("launch", "New: one", "{\"request\": \"launch\"}", DebugMode.LAUNCH));
        configurations.add(new LaunchConfiguration("attach", "Attach", "{}", DebugMode.ATTACH));

        var written = write(read(folder).toBuilder().launchConfigurations(configurations).build(), folder);

        // template.json names the default debug configurations, launch.json and attach.json, which the new ones sort
        // before
        assertSameElements(written, "template.json", "launch.json", "launch.unit.json", "launch.New_ one.json",
                "attach.Attach.json", "launch.old.json", "launch.tests.json");
        assertEquals("unchanged, untouched", attach, text("changes/attach.json"));
        assertEquals("Renamed", json(folder, "launch.json").get("name").getAsString());
        assertFalse(Files.exists(root.resolve("changes/launch.old.json")));
        assertFalse(Files.exists(root.resolve("changes/launch.tests.json")));
        assertEquals("a debug configuration whose id changed moves", "{\"name\": \"Tests\", \"args\": [\"--all\"]}\n",
                text("changes/launch.unit.json"));
        assertEquals("New: one", json(folder, "launch.New_ one.json").get("name").getAsString());
        var read = read(folder);
        // The default ones first, which template.json names
        assertEquals(List.of("attach.json", "attach.Attach.json", "launch.json", "launch.New_ one.json",
                "launch.unit.json"), read.launchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        assertEquals(List.of(), write(read, folder));
    }

    public void testTheDefaultDebugConfigurationsStayTheFirstOnesOnceTheFolderIsReadAgain() throws IOException {
        var folder = folder("defaults", Map.of("template.json", """
                {"id": "%s", "name": "Defaults"}""".formatted(ID)));
        // As the migration of the DAP run configurations creates them: launch.json and attach.json, then
        // launch.Second.json and attach.Second.json, which sort before them
        var model = read(folder).toBuilder().launchConfigurations(List.of(
                new LaunchConfiguration("launch", "First", "{\"request\": \"launch\"}", DebugMode.LAUNCH),
                new LaunchConfiguration("launch", "Second", "{\"request\": \"launch\"}", DebugMode.LAUNCH),
                new LaunchConfiguration("attach", "First attach", "{\"request\": \"attach\"}", DebugMode.ATTACH),
                new LaunchConfiguration("attach", "Second", "{\"request\": \"attach\"}", DebugMode.ATTACH)))
                .build();

        write(model, folder);

        var configurations = read(folder).launchConfigurations();
        assertEquals("the debug configuration which a run configuration without one uses", "First",
                LaunchConfiguration.findLaunchConfiguration(configurations).getName());
        assertEquals("First attach", LaunchConfiguration.findAttachConfiguration(configurations).getName());
        assertEquals(List.of(), write(read(folder), folder));
        // A folder whose first ones by name are the default ones, as one of a template, keeps template.json without
        var byName = read(folder).toBuilder().launchConfigurations(configurations.stream()
                .filter(configuration -> !configuration.getName().equals("Second"))
                .toList()).build();
        write(byName, folder);
        assertFalse(json(folder, "template.json").has("defaultLaunchConfiguration"));
        assertFalse(json(folder, "template.json").has("defaultAttachConfiguration"));
    }

    public void testTheRevisionOnDiskHasTheDebugConfigurationsOfTheirOwnNames() throws IOException {
        var folder = folder("revision", Map.of("template.json", "{}", "launch.Remote.json", "{\"name\": \"Remote\"}",
                "attach.json", "{\"name\": \"Attach\"}", "launch.sh", "echo", "Launch.json", "{}",
                "base/launch.json", "{\"name\": \"Base\"}", "base/README.md", "the user's"));

        var revision = FolderRevision.readFromDisk(root.resolve("revision"), FolderRevision.Format.DEBUG_ADAPTER);

        // As DebugAdapterFolderContent reads them, by their exact names: not Launch.json, nor the files of the user's
        assertEquals(FolderRevision.of(DebugAdapterFolderContent.read(folder)), revision);
        assertSameElements(revision.files().keySet(), "template.json", "launch.Remote.json", "attach.json",
                "base/launch.json");
    }

    public void testANewFileNameIsNeverThatOfAFileOfTheFolderInAnyCase() {
        var foo = new LaunchConfiguration("launch.foo.json", "Foo", "{}", DebugMode.LAUNCH);
        var other = new LaunchConfiguration("launch", "Foo", "{}", DebugMode.LAUNCH);
        var attachAsLaunch = new LaunchConfiguration("launch.x.json", "X", "{}", DebugMode.ATTACH);

        assertEquals(List.of("launch.json", "launch.Foo (2).json", "attach.json"),
                DebugAdapterFolderWriter.fileNames(List.of(foo, other, attachAsLaunch), Set.of("launch.Foo.json")));
        assertEquals(List.of("launch.foo.json", "launch.json"),
                DebugAdapterFolderWriter.fileNames(List.of(foo, other), Set.of("launch.foo.json")));
        // Names which Windows refuses, or which are too long, which an unchanged save renames too
        var colon = new LaunchConfiguration("launch.a:b.json", "A", "{}", DebugMode.LAUNCH);
        var tooLong = new LaunchConfiguration("launch." + "x".repeat(200) + ".json", "Long", "{}", DebugMode.LAUNCH);
        assertEquals(List.of("launch.json", "launch.Long.json"),
                DebugAdapterFolderWriter.fileNames(List.of(colon, tooLong), Set.of("launch.a:b.json")));
    }

    public void testTheFileNameOfALongNameStaysInAnUnchangedSave() throws IOException {
        var folder = folder("long", Map.of("template.json", """
                {"id": "%s", "name": "Long"}""".formatted(ID), "launch.json", "{}", "attach.json", "{}"));
        List<LaunchConfiguration> configurations = new ArrayList<>(read(folder).launchConfigurations());
        // Beside launch.json and attach.json, whose names they can't have, two of the same name each
        String name = "é".repeat(100);
        configurations.add(new LaunchConfiguration("launch", name, "{}", DebugMode.LAUNCH));
        configurations.add(new LaunchConfiguration("launch", name, "{}", DebugMode.LAUNCH));
        configurations.add(new LaunchConfiguration("attach", "a".repeat(200), "{}", DebugMode.ATTACH));
        configurations.add(new LaunchConfiguration("attach", "a".repeat(200), "{}", DebugMode.ATTACH));

        var written = write(read(folder).toBuilder().launchConfigurations(configurations).build(), folder);

        // The new files, and template.json, which names attach.json, the default, which the new ones sort before
        assertEquals(5, written.size());
        for (String fileName : written) {
            assertTrue(fileName, fileName.getBytes(StandardCharsets.UTF_8).length <= 200);
        }
        var read = read(folder);
        assertEquals(6, read.launchConfigurations().size());
        assertEquals("an unchanged save renames none", List.of(), write(read, folder));
    }

    public void testAClearedCommandIsEmptyUnderTheKeyOfTheOs() throws IOException {
        var byOs = folder("cleared", Map.of("template.json", """
                {"id": "%s", "name": "Cleared", "launch": {"unix": "unix-adapter", "default": "adapter"}}""".formatted(ID)));
        var defaultOnly = folder("cleared-default", Map.of("template.json", """
                {"id": "%s", "name": "Cleared", "launch": {"default": "adapter"}}""".formatted(ID)));
        assertEquals("unix-adapter", read(byOs).command());

        write(read(byOs).toBuilder().command(null).build(), byOs);
        write(read(defaultOnly).toBuilder().command(null).build(), defaultOnly);

        assertEquals(JsonParser.parseString("{\"unix\": \"\", \"default\": \"adapter\"}"), json(byOs, "template.json").get("launch"));
        assertEquals("", read(byOs).command());
        assertFalse(json(defaultOnly, "template.json").has("launch"));
        assertNull(read(defaultOnly).command());
    }

    public void testSavingAnUnchangedHandWrittenFolderWritesNothing() throws IOException {
        // A socket mode with a typo, which reads as stdio, which the command doesn't give; keys which LSP4IJ doesn't
        // know, in an attach and in a mapping too; env, which a project doesn't share; tabs, CRLF, and no final newline
        String template = String.join("\r\n", "{",
                "\t\"launch\": {\"unix\": \"adapter --port ${port}\", \"default\": \"adapter\"},",
                "\t\"note\": \"kept\",",
                "\t\"socket\": {\"mode\": \"conect\"},",
                "\t\"attach\": {\"address\": \"localhost\", \"port\": \"5005\", \"note\": \"kept\"},",
                "\t\"connectTimeout\": 5000,",
                "\t\"debugServerReadyPattern\": \"ready\",",
                "\t\"languageMappings\": [{\"language\": \"TEXT\", \"note\": \"kept\"}],",
                "\t\"env\": {\"HOME_OF_ADAPTER\": \"/opt/adapter\"},",
                "\t\"count\": 1.50",
                "}");
        var folder = folder("hand-written", Map.of("template.json", template, "installer.json", "",
                "launch.json", "{\r\n\t// As VS Code writes it\r\n\t\"request\": \"launch\" /* the default */\r\n}"));

        var model = read(folder);
        assertEquals("the typo reads as stdio", UserDefinedTransport.STDIO, model.transport());
        assertEquals(List.of(), write(model, folder));
        assertEquals(List.of(), write(read(folder), folder));

        assertEquals(List.of("template.json"), write(read(folder).toBuilder().name("Named").build(), folder));
        String written = text("hand-written/template.json");
        var json = JsonParser.parseString(written).getAsJsonObject();
        assertEquals("only the change and the id", List.of("id", "launch", "note", "socket", "attach", "connectTimeout",
                "debugServerReadyPattern", "languageMappings", "env", "count", "name"), List.copyOf(json.keySet()));
        assertEquals("conect", json.getAsJsonObject("socket").get("mode").getAsString());
        assertEquals("kept", json.getAsJsonObject("attach").get("note").getAsString());
        assertEquals("kept", json.getAsJsonArray("languageMappings").get(0).getAsJsonObject().get("note").getAsString());
        assertTrue("the user's env stays as it is", json.has("env"));
        assertTrue("the number as written", written.contains("\"count\": 1.50"));
        assertTrue("the indent and line separators of the file", written.contains("\r\n\t\"name\": \"Named\""));
        assertFalse("no final newline", written.endsWith("\n"));
        assertEquals(0, Files.size(root.resolve("hand-written/installer.json")));
    }

    public void testAnEditChangesOnlyItsEntryOfTheFile() throws IOException {
        var folder = folder("entries", Map.of("template.json", """
                {"id": "%s", "name": "Entries", "launch": {"default": "adapter"},
                 "socket": {"mode": "startAndConnect", "port": 5678, "note": "kept"},
                 "attach": {"address": "localhost", "port": 5005, "note": "kept"},
                 "languageMappings": [{"language": "TEXT", "note": "kept"}],
                 "fileTypeMappings": [{"fileType": {"name": "PLAIN_TEXT"}, "languageId": "text", "note": "kept"}]}""".formatted(ID)));
        var model = read(folder);
        List<ServerMappingSettings> mappings = new ArrayList<>(model.mappings());
        mappings.add(createFileNamePatternsMappingSettings(List.of("*.dap"), "dap"));

        write(model.toBuilder().transport(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 6000))
                .mappings(mappings).attachPort("5006").build(), folder);

        var template = json(folder, "template.json");
        assertEquals("the changed port, and the note", JsonParser.parseString(
                "{\"address\": \"localhost\", \"port\": \"5006\", \"note\": \"kept\"}"), template.get("attach"));
        assertEquals(JsonParser.parseString("{\"mode\": \"startAndConnect\", \"port\": 6000, \"note\": \"kept\"}"),
                template.get("socket"));
        assertEquals(JsonParser.parseString("[{\"language\": \"TEXT\", \"note\": \"kept\"}]"), template.get("languageMappings"));
        assertEquals(JsonParser.parseString("""
                [{"fileType": {"name": "PLAIN_TEXT"}, "languageId": "text", "note": "kept"},
                 {"fileType": {"patterns": ["*.dap"]}, "languageId": "dap"}]"""), template.get("fileTypeMappings"));
        assertEquals(mappings, read(folder).mappings());
    }

    public void testABaseWhichTheDebugAdapterNoLongerHasIsDeletedButTheFilesOfOthers() throws IOException {
        Map<String, String> files = Map.of("template.json", """
                {"id": "%s", "name": "Base"}""".formatted(ID),
                "base/template.json", "{\"lastChanged\": \"0.31.0\"}", "base/launch.json", "{\"name\": \"Base launch\"}");
        var withReadme = folder("base-readme", files);
        Files.writeString(root.resolve("base-readme/base/README.md"), "the user's", StandardCharsets.UTF_8);
        VfsUtil.markDirtyAndRefresh(false, true, true, withReadme);
        var withoutReadme = folder("base-only", files);

        for (var folder : List.of(withReadme, withoutReadme)) {
            var model = read(folder);
            assertNotNull(model.templateBase());
            assertSameElements(write(model.toBuilder().templateBase(null).build(), folder),
                    "base/template.json", "base/launch.json");
            assertNull(read(folder).templateBase());
        }
        assertTrue(Files.exists(root.resolve("base-readme/base/README.md")));
        assertFalse("an empty base/ goes too", Files.exists(root.resolve("base-only/base")));
    }

    public void testTheFilesOfABaseWithoutItsTemplateStay() throws IOException {
        // A base/ without base/template.json, as one which a teammate began by hand, which the reader reads as no base:
        // a write of the debug adapter, as an Apply of its page, keeps its files rather than deleting them (#2742)
        var folder = folder("base-without-template", Map.of("template.json", """
                {"id": "%s", "name": "Hand-made"}""".formatted(ID), "base/launch.json", "{\"name\": \"Base launch\"}"));
        var model = read(folder);
        assertNull(model.templateBase());

        var written = write(model.toBuilder().name("Hand-made 2").build(), folder);

        assertEquals(List.of("template.json"), written);
        assertEquals("{\"name\": \"Base launch\"}", text("base-without-template/base/launch.json"));
        assertNull(read(folder).templateBase());
    }

    public void testABaseWithoutVersionStaysWithout() throws IOException {
        var folder = folder("implicit", Map.of("template.json", """
                {"id": "%s", "name": "Implicit"}""".formatted(ID),
                "base/template.json", "{\"languageMappings\": [{\"language\": \"TEXT\"}]}",
                "base/launch.json", "{\"name\": \"Base launch\"}"));
        var model = read(folder);
        assertNotNull(model.templateBase());
        assertEquals("the hash of its values", model.templateBase().computeHash(), model.templateBase().getTemplateVersion());

        assertEquals(List.of(), write(model, folder));
        write(model.toBuilder().name("Implicit 2").build(), folder);

        assertFalse(json(folder, "base/template.json").has("lastChanged"));
        assertEquals(model.templateBase().getTemplateVersion(), read(folder).templateBase().getTemplateVersion());
    }

    public void testEnvironmentVariablesAreNeitherReadNorWritten() throws IOException {
        var definition = new UserDefinedDebugAdapterServerDefinition(ID, "Env", "adapter", List.of(), List.of());
        definition.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        var folder = folder("env", Map.of());

        write(ProjectDebugAdapterModel.of(definition), folder);

        assertFalse(text("env/template.json").contains("TOKEN"));
        assertFalse(json(folder, "template.json").has("env"));
    }

    public void testAFolderWhichNeedsANewerLsp4ijIsRefused() throws IOException {
        var folder = folder("newer", Map.of("template.json", """
                {"name": "Newer", "minLsp4ijVersion": "999.0.0", "launch": ["a later format"]}"""));
        var newerInstaller = folder("newer-installer", Map.of("template.json", """
                {"name": "Newer"}""", "installer.json", """
                {"minLsp4ijVersion": "999.0.0", "run": "a later step"}"""));

        for (var newer : List.of(folder, newerInstaller)) {
            try {
                read(newer);
                fail(newer.getName() + " must be refused");
            } catch (LanguageServerFolderReader.NewerLsp4ijNeededException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("needs LSP4IJ 999.0.0 or later"));
                assertTrue(e.getMessage(), e.getMessage().contains("debug adapter of " + newer.getName()));
            }
        }
    }

    public void testTheFilesAreUtf8WithoutBomWhateverTheEncodingOfTheIde() throws IOException {
        String bom = "\uFEFF";
        var folder = folder("encoding", Map.of("template.json", bom + """
                {"id": "%s", "name": "Caf\u00e9"}""".formatted(ID),
                "launch.json", bom + "{\"name\": \"D\u00e9j\u00e0 vu\"}"));
        for (String name : List.of("template.json", "launch.json")) {
            file(folder, name).setCharset(StandardCharsets.ISO_8859_1);
        }
        assertFalse("the IDE would misread it", VfsUtilCore.loadText(file(folder, "template.json")).contains("Caf\u00e9"));

        var model = read(folder);

        assertEquals("Caf\u00e9", model.name());
        assertEquals("{\"name\": \"D\u00e9j\u00e0 vu\"}", model.launchConfigurations().get(0).getContent());
        assertEquals("a file which differs only by its BOM is unchanged", List.of(), write(model, folder));
        assertEquals(List.of("template.json"), write(model.toBuilder().name("Caf\u00e9 2").build(), folder));
        assertEquals("Caf\u00e9 2", json(folder, "template.json").get("name").getAsString());
        assertEquals(bom + "{\"name\": \"D\u00e9j\u00e0 vu\"}", text("encoding/launch.json"));
    }

    public void testNoFileIsWrittenOrDeletedIfOneCantBe() throws IOException {
        var folder = folder("read-only", Map.of("template.json", """
                {"id": "%s", "name": "Read only"}""".formatted(ID),
                "launch.json", "{\"name\": \"Launch\"}", "attach.json", "{\"name\": \"Attach\"}"));
        var model = read(folder);
        var withoutAttach = model.toBuilder().name("Changed").launchConfigurations(model.launchConfigurations().subList(1, 2)).build();

        for (String readOnly : List.of("template.json", "attach.json")) {
            VirtualFile file = file(folder, readOnly);
            WriteAction.runAndWait(() -> file.setWritable(false));
            try {
                write(withoutAttach, folder);
                fail(readOnly + " can't be written or deleted");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains(readOnly));
            } finally {
                WriteAction.runAndWait(() -> file.setWritable(true));
            }
            assertEquals("Read only", json(folder, "template.json").get("name").getAsString());
            assertTrue(Files.exists(root.resolve("read-only/attach.json")));
        }
    }

    public void testTheRequestorOfTheWriteCreatesTheBaseAndDeletesTheFiles() throws IOException {
        var folder = folder("requestor", Map.of());
        List<Object> requestors = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                events.stream()
                        .filter(event -> event instanceof VFileCreateEvent create && create.isDirectory()
                                || event instanceof VFileDeleteEvent)
                        .forEach(event -> requestors.add(event.getRequestor()));
            }
        });

        write(fullModel(), folder);
        write(fullModel().toBuilder().launchConfigurations(List.of()).build(), folder);

        assertEquals("the watcher of the folder knows the writes of LSP4IJ", List.of(this, this, this), requestors);
    }

    public void testADebugAdapterWhoseIdIsNoUuidIsNotWritten() throws IOException {
        var folder = folder("not-a-uuid", Map.of());
        var model = ProjectDebugAdapterModel.of(new UserDefinedDebugAdapterServerDefinition("debugpy", "Not a UUID",
                "adapter", List.of(), List.of()));

        try {
            write(model, folder);
            fail("the reader would take the id as that of a template");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("\"debugpy\""));
        }
        try (var files = Files.list(root.resolve("not-a-uuid"))) {
            assertEquals("nothing is written", 0, files.count());
        }
    }

    /**
     * Returns a debug adapter with every value which its folder stores, whose texts end with a newline, as files do,
     * and whose debug configurations have their names in their JSON.
     */
    private static @NotNull ProjectDebugAdapterModel fullModel() {
        var template = new DAPTemplate();
        template.setLastChanged("0.31.0");
        template.addLanguageMapping(createLanguageMappingSettings("TEXT", "plaintext"));
        template.setInstallerConfiguration("{\"id\": \"base-installer\"}\n");
        template.setLaunchConfigurations(List.of(new LaunchConfiguration("launch.json", "Base launch",
                "{\"name\": \"Base launch\", \"request\": \"launch\"}\n", DebugMode.LAUNCH)));
        return new ProjectDebugAdapterModel(ID, "Full", "python-debugpy", "https://example.com/full",
                "full-adapter --listen 5678", UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 5678),
                3000, "listening", List.of(createLanguageMappingSettings("TEXT", "plaintext"),
                createFileNamePatternsMappingSettings(List.of("*.full"), "full")), List.of(),
                List.of(new LaunchConfiguration("launch.json", "Debug file", "{\"name\": \"Debug file\"}\n", DebugMode.LAUNCH),
                        new LaunchConfiguration("attach.remote.json", "Remote", "{\"name\": \"Remote\"}\n", DebugMode.ATTACH)),
                "localhost", "5678", true, "{\"id\": \"installer\"}\n", DAPTemplateBase.of(template), "0.31.1");
    }

    /**
     * Asserts that the given debug adapters have the same values, their texts and those of their bases as the same
     * JSON, as a file has them with or without a final newline.
     */
    private static void assertSameModel(@NotNull ProjectDebugAdapterModel expected, @NotNull ProjectDebugAdapterModel actual) {
        assertEquals(values(expected), values(actual));
        assertSameTexts(List.of(String.valueOf(expected.installerConfiguration())), List.of(String.valueOf(actual.installerConfiguration())));
        assertSameConfigurations(expected.launchConfigurations(), actual.launchConfigurations());
        var base = expected.templateBase();
        var actualBase = actual.templateBase();
        if (base == null || actualBase == null) {
            assertSame("a base on both or on neither", base, actualBase);
            return;
        }
        assertEquals(base.getTemplateVersion(), actualBase.getTemplateVersion());
        assertEquals(base.getMappings(), actualBase.getMappings());
        assertSameTexts(List.of(String.valueOf(base.getInstallerConfiguration())), List.of(String.valueOf(actualBase.getInstallerConfiguration())));
        assertSameConfigurations(base.getLaunchConfigurations(), actualBase.getLaunchConfigurations());
    }

    private static @NotNull List<Object> values(@NotNull ProjectDebugAdapterModel model) {
        return Arrays.asList(model.id(), model.name(), model.templateId(), model.url(), model.command(), model.transport(),
                model.connectTimeout(), model.debugServerReadyPattern(), model.mappings(), model.unresolvedMappings(),
                model.attachAddress(), model.attachPort(), model.attachStartServer(), model.ignoredTemplateVersion());
    }

    private static void assertSameConfigurations(@NotNull List<LaunchConfiguration> expected, @NotNull List<LaunchConfiguration> actual) {
        assertEquals(expected.stream().map(c -> c.getId() + " " + c.getType() + " " + c.getName()).sorted().toList(),
                actual.stream().map(c -> c.getId() + " " + c.getType() + " " + c.getName()).sorted().toList());
        for (var configuration : expected) {
            var read = actual.stream().filter(c -> c.getId().equals(configuration.getId())).findFirst().orElseThrow();
            assertSameTexts(List.of(configuration.getContent()), List.of(read.getContent()));
        }
    }

    private static void assertSameTexts(@NotNull List<String> expected, @NotNull List<String> actual) {
        for (int i = 0; i < expected.size(); i++) {
            assertTrue(expected.get(i) + " is not " + actual.get(i), JsonFileTexts.sameJson(expected.get(i), actual.get(i)));
        }
    }

    private @NotNull VirtualFile copyOf(@NotNull VirtualFile template, @NotNull String name) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        for (VirtualFile file : template.getChildren()) {
            if (!file.isDirectory()) {
                files.put(file.getName(), new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
            }
        }
        return folder(name, files);
    }

    private @NotNull VirtualFile folder(@NotNull String name, @NotNull Map<String, String> files) throws IOException {
        Path folder = Files.createDirectories(root.resolve(name));
        for (var file : files.entrySet()) {
            Path path = folder.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue(), StandardCharsets.UTF_8);
        }
        VirtualFile virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
        assertNotNull(virtualFile);
        VfsUtil.markDirtyAndRefresh(false, true, true, virtualFile);
        return virtualFile;
    }

    private static @NotNull ProjectDebugAdapterModel read(@NotNull VirtualFile folder) throws IOException {
        return new DebugAdapterFolderReader(OS).read(folder);
    }

    private @NotNull List<String> write(@NotNull ProjectDebugAdapterModel model, @NotNull VirtualFile folder) throws IOException {
        return WriteAction.compute(() -> WRITER.write(model, DebugAdapterFolderContent.read(folder)).content().writeTo(folder, this));
    }

    private @NotNull String text(@NotNull String path) throws IOException {
        return Files.readString(root.resolve(path), StandardCharsets.UTF_8);
    }

    private static @NotNull VirtualFile file(@NotNull VirtualFile folder, @NotNull String path) {
        VirtualFile file = folder.findFileByRelativePath(path);
        assertNotNull(path, file);
        return file;
    }

    private static @NotNull JsonObject json(@NotNull VirtualFile folder, @NotNull String path) throws IOException {
        return JsonParser.parseString(new String(file(folder, path).contentsToByteArray(), StandardCharsets.UTF_8)).getAsJsonObject();
    }
}
