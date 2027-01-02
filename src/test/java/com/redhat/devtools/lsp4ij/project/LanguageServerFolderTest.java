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
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.createFileNamePatternsMappingSettings;
import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.createFileTypeMappingSettings;
import static com.redhat.devtools.lsp4ij.templates.ServerMappingSettings.createLanguageMappingSettings;

/**
 * The folder of a language server which a project shares in {@code .lsp4ij/lsp/<name>/} (#2588), as
 * {@link LanguageServerFolderReader} reads it and {@link LanguageServerFolderWriter} writes it, in real folders.
 */
public class LanguageServerFolderTest extends BasePlatformTestCase {

    // Not the OS of the test, so that the test shows the OS is the one given
    private static final String OS = "unix";
    private static final LanguageServerFolderWriter WRITER = new LanguageServerFolderWriter(OS, UnaryOperator.identity(), "\n");
    // The id of a language server, as LSP4IJ gives each
    private static final String ID = "0b6f3d36-8f0e-4c55-9a4b-6a3e1f2d7c91";
    // The id of its copy, which Write New Id writes
    private static final String NEW_ID = "5d1e9a2c-7b3f-4e8a-9c6d-2f4b8a1e3c57";

    private Path root;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The reader parses as the template manager, which reads the bundled templates from the jar of LSP4IJ
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        root = Files.createTempDirectory("lsp4ij-folders").toRealPath();
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(root.toFile()));
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), root.toString());
    }

    public void testAWrittenFolderReadsBackAsTheSameLanguageServer() throws IOException {
        var model = fullModel();
        var folder = folder("full", Map.of());

        write(WRITER, model, folder);
        var read = read(folder);

        assertSameModel(model, read);
        assertSameModel(read, read(folder));
        assertTrue("an empty file isn't created", Files.notExists(root.resolve("full/experimental.json")));
        assertTrue(Files.exists(root.resolve("full/base/settings.schema.json")));
        assertEquals("0.31.0", json(folder, "base/template.json").get("lastChanged").getAsString());
        assertEquals("written again, the folder doesn't change", List.of(), write(WRITER, read, folder));
    }

    public void testIdTemplateIdAndUrlAreTheKeysOfTheFolder() throws IOException {
        var folder = folder("ids", Map.of("template.json", """
                {"id": "%s", "templateId": "clangd", "name": "Ids", "programArgs": {"default": "server"}}""".formatted(ID)));

        var model = read(folder);

        assertEquals(ID, model.id());
        assertEquals("clangd", model.templateId());
        assertNull("no link to the documentation of a bundled template of the id", model.url());
        write(WRITER, model.toBuilder().name("Ids 2").build(), folder);
        var template = json(folder, "template.json");
        assertEquals(ID, template.get("id").getAsString());
        assertEquals("clangd", template.get("templateId").getAsString());
        assertFalse("a file without a link stays without the key", template.has("url"));

        var created = folder("ids-created", Map.of());
        write(WRITER, model, created);
        assertTrue("null in a new file, as a template without url links to a bundled template",
                json(created, "template.json").get("url").isJsonNull());
        assertEquals(List.of("id", "name", "templateId", "url"), List.copyOf(json(created, "template.json").keySet()).subList(0, 4));

        write(WRITER, read(folder).toBuilder().url("https://example.com/server").build(), folder);
        assertEquals("https://example.com/server", read(folder).url());
        write(WRITER, read(folder).toBuilder().url(null).build(), folder);
        assertTrue("a cleared link is null, not the link of a bundled template", json(folder, "template.json").get("url").isJsonNull());

        var exported = JsonParser.parseString(LanguageServerFolderWriter.export(model).get("template.json")).getAsJsonObject();
        assertFalse(exported.has("id"));
        assertFalse(exported.has("templateId"));
        assertFalse(exported.has("url"));
    }

    public void testAnIdWhichIsNoUuidIsThatOfATemplate() throws IOException {
        var withTemplateId = folder("with-template-id", Map.of("template.json", """
                {"id": "not-a-uuid", "templateId": "clangd", "name": "Both"}"""));
        var shortUuid = folder("short-uuid", Map.of("template.json", """
                {"id": "1-2-3-4-5", "name": "Short"}"""));
        var upperCase = folder("upper-case", Map.of("template.json", """
                {"id": "%s"}""".formatted(ID.toUpperCase())));

        var both = read(withTemplateId);

        assertEquals(LanguageServerFolderReader.folderId("with-template-id"), both.id());
        assertEquals("clangd", both.templateId());
        assertEquals("a short form which UUID.fromString takes isn't the id of a language server",
                LanguageServerFolderReader.folderId("short-uuid"), read(shortUuid).id());
        assertEquals(ID.toUpperCase(), read(upperCase).id());
    }

    public void testAFolderCopiedFromABundledTemplateTakesItsIdAsTheTemplateId() throws IOException {
        VirtualFile clangd = VfsUtil.findFileByURL(LanguageServerTemplateManager.class.getResource("/templates/lsp/clangd"));
        assertNotNull(clangd);
        Map<String, String> files = new LinkedHashMap<>();
        for (VirtualFile file : clangd.getChildren()) {
            files.put(file.getName(), new String(file.contentsToByteArray(), StandardCharsets.UTF_8));
        }
        var copy = folder("clangd", files);
        var otherCopy = folder("clangd-2", files);

        var model = read(copy);
        var otherModel = read(otherCopy);

        assertEquals("clangd", model.templateId());
        assertEquals("clangd", otherModel.templateId());
        assertEquals(LanguageServerFolderReader.folderId("clangd"), model.id());
        assertFalse("two copies are two language servers", model.id().equals(otherModel.id()));
        assertEquals("written unchanged, the copy doesn't change", List.of(), write(WRITER, model, copy));

        write(WRITER, model.toBuilder().name("My clangd").build(), copy);
        var template = json(copy, "template.json");
        assertEquals("the id of the language server takes the place of that of the template", model.id(),
                template.get("id").getAsString());
        assertEquals("clangd", template.get("templateId").getAsString());
        assertSameModel(model.toBuilder().name("My clangd").build(), read(copy));
    }

    public void testALanguageServerWhoseIdIsNoUuidIsNotWritten() throws IOException {
        var folder = folder("not-a-uuid", Map.of());
        var model = ProjectLanguageServerModel.of(new UserDefinedLanguageServerDefinition("clangd", null, "Not a UUID",
                null, null, "server", null, Map.of(), false, null, false, null, null, null, null, null, null));

        try {
            write(WRITER, model, folder);
            fail("the reader would take the id as that of a template");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage(), e.getMessage().contains("\"clangd\""));
        }

        try (var files = Files.list(root.resolve("not-a-uuid"))) {
            assertEquals("nothing is written", 0, files.count());
        }
        assertNotNull("the export has no id", LanguageServerFolderWriter.export(model).get("template.json"));
    }

    public void testABomIsNoPartOfTheTextAndStaysInAnUnchangedFile() throws IOException {
        String bom = "\uFEFF";
        var folder = folder("bom", Map.of("template.json", bom + """
                {"id": "%s", "name": "Bom", "programArgs": {"default": "server"}}""".formatted(ID),
                "settings.json", bom + "{\"a\": 1}"));

        var model = read(folder);

        assertEquals("Bom", model.name());
        assertEquals("{\"a\": 1}", model.configuration());
        assertEquals("a file which differs only by its BOM is unchanged", List.of(), write(WRITER, model, folder));
        assertEquals(List.of("template.json"), write(WRITER, model.toBuilder().name("Bom 2").build(), folder));
        assertEquals("Bom 2", read(folder).name());
        assertEquals(bom + "{\"a\": 1}", text("bom/settings.json"));
    }

    public void testTheIdOfAFolderIsTheSameForANameInAnyUnicodeForm() {
        String composed = "Caf\u00e9";
        String decomposed = "Cafe\u0301";

        assertEquals("macOS gives names decomposed", LanguageServerFolderReader.folderId(composed),
                LanguageServerFolderReader.folderId(decomposed));
    }

    public void testAFolderWithoutIdHasAnIdMadeFromItsName() throws IOException {
        String template = """
                {"name": "No id", "programArgs": {"default": "server"}}""";
        var folder = folder("no-id", Map.of("template.json", template));
        var clone = folder("clone/no-id", Map.of("template.json", template));
        var other = folder("other-name", Map.of("template.json", template));

        String id = read(folder).id();

        assertEquals(UUID.nameUUIDFromBytes("lsp4ij:lsp/no-id".getBytes(StandardCharsets.UTF_8)).toString(), id);
        assertEquals("every clone has the same id", id, read(clone).id());
        assertFalse(id.equals(read(other).id()));
        assertEquals("reading doesn't write the id", template, text("no-id/template.json"));
        assertEquals("nor does saving without a change", List.of(), write(WRITER, read(folder), folder));
        write(WRITER, read(folder).toBuilder().name("Renamed").build(), folder);
        assertEquals("a change writes it, first", List.of("id", "name", "programArgs"),
                List.copyOf(json(folder, "template.json").keySet()));
        assertEquals(id, json(folder, "template.json").get("id").getAsString());
    }

    public void testAChangedFileKeepsItsLineSeparatorsAndTheOthersTheirText() throws IOException {
        String template = "{\r\n  \"id\": \"" + ID + "\",\r\n  \"name\": \"CRLF\",\r\n  \"url\": null,\r\n"
                + "  \"programArgs\": {\r\n    \"default\": \"server\"\r\n  }\r\n}\r\n";
        String initializationOptions = "{\r\n  \"b\": 1\r\n}";
        var folder = folder("crlf", Map.of("template.json", template,
                "settings.json", "{\r\n  \"a\": 1\r\n}\r\n",
                "initializationOptions.json", initializationOptions));
        long templateStamp = file(folder, "template.json").getModificationStamp();
        var crlfWriter = new LanguageServerFolderWriter(OS, UnaryOperator.identity(), "\r\n");

        var written = write(crlfWriter, read(folder).toBuilder().configuration("{\n  \"a\": 2\n}").build(), folder);

        assertEquals(List.of("settings.json"), written);
        assertEquals("{\r\n  \"a\": 2\r\n}\r\n", text("crlf/settings.json"));
        assertEquals(template, text("crlf/template.json"));
        assertEquals(templateStamp, file(folder, "template.json").getModificationStamp());
        assertEquals(initializationOptions, text("crlf/initializationOptions.json"));

        write(crlfWriter, read(folder).toBuilder().initializationOptions("{\n  \"b\": 2\n}\n").build(), folder);
        assertEquals("without the final newline it hasn't", "{\r\n  \"b\": 2\r\n}", text("crlf/initializationOptions.json"));
        write(crlfWriter, read(folder).toBuilder().experimental("{\"c\": 1}").build(), folder);
        assertEquals("a new file has the given line separator and a final newline", "{\"c\": 1}\r\n",
                text("crlf/experimental.json"));
    }

    public void testAnUnchangedFileIsNotWritten() throws IOException {
        var folder = folder("stamps", Map.of());
        write(WRITER, fullModel(), folder);
        Map<String, Long> stamps = new LinkedHashMap<>();
        for (String path : LanguageServerFolderContent.read(folder).files().keySet()) {
            stamps.put(path, file(folder, path).getModificationStamp());
        }

        assertEquals(List.of(), write(WRITER, fullModel(), folder));
        assertEquals(List.of("template.json"), write(WRITER, fullModel().toBuilder().name("Renamed").build(), folder));

        stamps.forEach((path, stamp) -> {
            if (!path.equals("template.json")) {
                assertEquals(path, stamp.longValue(), file(folder, path).getModificationStamp());
            }
        });
    }

    public void testUnknownKeysAndTheOrderOfTheKeysStay() throws IOException {
        var folder = folder("order", Map.of("template.json", """
                {
                  "zzz": {"nested": [1, 2]},
                  "name": "Ordered",
                  "minLsp4ijVersion": "0.1.0",
                  "programArgs": {"default": "server"},
                  "aaa": true
                }
                """));

        write(WRITER, read(folder).toBuilder().name("Renamed").build(), folder);

        var template = json(folder, "template.json");
        assertEquals(List.of("id", "zzz", "name", "minLsp4ijVersion", "programArgs", "aaa"), List.copyOf(template.keySet()));
        assertEquals("Renamed", template.get("name").getAsString());
        assertEquals(JsonParser.parseString("{\"nested\": [1, 2]}"), template.get("zzz"));
    }

    public void testTheCommandGoesBackToTheKeyOfTheOsItWasReadFrom() throws IOException {
        String template = """
                {"name": "OS", "programArgs": {"windows": "win-server", "default": "any-server"}}""";
        var windows = folder("windows", Map.of("template.json", template));
        var mac = folder("mac", Map.of("template.json", template));

        var onWindows = new LanguageServerFolderReader("windows").read(windows);
        var onMac = new LanguageServerFolderReader("mac").read(mac);
        assertEquals("win-server", onWindows.command());
        assertEquals("any-server", onMac.command());

        write(new LanguageServerFolderWriter("windows", UnaryOperator.identity(), "\n"),
                onWindows.toBuilder().command("win-server --v2").build(), windows);
        write(new LanguageServerFolderWriter("mac", UnaryOperator.identity(), "\n"),
                onMac.toBuilder().command("mac-server").build(), mac);

        assertEquals(JsonParser.parseString("{\"windows\": \"win-server --v2\", \"default\": \"any-server\"}"),
                json(windows, "template.json").get("programArgs"));
        assertEquals(JsonParser.parseString("{\"windows\": \"win-server\", \"default\": \"mac-server\"}"),
                json(mac, "template.json").get("programArgs"));
    }

    public void testAClearedCommandIsEmptyUnderTheKeyOfTheOs() throws IOException {
        var folder = folder("cleared", Map.of("template.json", """
                {"name": "Cleared", "programArgs": {"unix": "unix-server", "default": "any-server"}}"""));
        var onDefault = folder("cleared-default", Map.of("template.json", """
                {"name": "Cleared", "programArgs": {"windows": "win-server", "default": "any-server"}}"""));

        write(WRITER, read(folder).toBuilder().command("").build(), folder);
        write(WRITER, read(onDefault).toBuilder().command(null).build(), onDefault);

        assertEquals(JsonParser.parseString("{\"unix\": \"\", \"default\": \"any-server\"}"),
                json(folder, "template.json").get("programArgs"));
        assertEquals("not the command of default", "", read(folder).command());
        assertEquals(JsonParser.parseString("{\"windows\": \"win-server\"}"), json(onDefault, "template.json").get("programArgs"));
        assertNull(read(onDefault).command());

        // The template of a language server takes an empty command of the OS too
        var template = new LanguageServerTemplate();
        template.setProgramArgs(Map.of(ServerTemplate.OS_KEY, "", ServerTemplate.DEFAULT_KEY, "any-server"));
        assertEquals("", template.getOSProgramArgs());
    }

    public void testPathsOfTheProjectAndOfTheHomeAreWrittenWithMacros() throws IOException {
        String projectDir = getProject().getBasePath();
        assertNotNull(projectDir);
        String home = FileUtil.toSystemIndependentName(SystemProperties.getUserHome());
        var folder = folder("macros", Map.of());

        write(LanguageServerFolderWriter.forProject(getProject()), fullModel().toBuilder()
                .command("\"" + projectDir + "/bin/server\" --log " + home + "/logs")
                .workingDir(projectDir + "/work").build(), folder);

        var template = json(folder, "template.json");
        assertEquals("\"$PROJECT_DIR$/bin/server\" --log $USER_HOME$/logs", template.getAsJsonObject("programArgs").get("default").getAsString());
        assertEquals("$PROJECT_DIR$/work", template.get("workingDir").getAsString());
    }

    public void testAMappingWhichThisIdeCantResolveStays() throws IOException {
        var folder = folder("unresolved", Map.of("template.json", """
                {"name": "Unresolved", "programArgs": {"default": "server"},
                 "languageMappings": [{"language": "TEXT", "languageId": "plaintext"}, {"language": "NoSuchLanguage", "languageId": "x"}],
                 "fileTypeMappings": [{"fileType": {"name": "NoSuchFileType"}, "languageId": "y"}]}"""));

        var model = read(folder);
        assertEquals(List.of(createLanguageMappingSettings("TEXT", "plaintext")), model.mappings());
        assertEquals(List.of(createLanguageMappingSettings("NoSuchLanguage", "x"),
                createFileTypeMappingSettings("NoSuchFileType", "y")), model.unresolvedMappings());

        // As the settings of the language server, which have only the mappings this IDE has, change them
        write(WRITER, model.toBuilder().mappings(List.of(createFileNamePatternsMappingSettings(List.of("*.foo"), "foo"))).build(), folder);

        var template = json(folder, "template.json");
        assertEquals(JsonParser.parseString("[{\"language\": \"NoSuchLanguage\", \"languageId\": \"x\"}]"),
                template.get("languageMappings"));
        assertEquals(JsonParser.parseString("[{\"fileType\": {\"name\": \"NoSuchFileType\"}, \"languageId\": \"y\"},"
                + " {\"fileType\": {\"patterns\": [\"*.foo\"]}, \"languageId\": \"foo\"}]"), template.get("fileTypeMappings"));
    }

    public void testEnvironmentVariablesAreNotWrittenAndIgnoredOnRead() throws IOException {
        assertTrue("#2588 part D adds them", Arrays.stream(ProjectLanguageServerModel.class.getRecordComponents())
                .noneMatch(component -> component.getName().toLowerCase().contains("env")));
        var definition = new UserDefinedLanguageServerDefinition(ID, null, "Env", null, null, "server", null,
                Map.of("TOKEN", "secret"), false, null, false, null, null, null, null, null, null);
        var folder = folder("env-written", Map.of());

        write(WRITER, ProjectLanguageServerModel.of(definition), folder);

        assertFalse(text("env-written/template.json").contains("TOKEN"));
        assertFalse(json(folder, "template.json").has("env"));
        assertFalse(json(folder, "template.json").has("includeSystemEnvironmentVariables"));

        String template = """
                {"id": "%s", "name": "Env", "programArgs": {"default": "server"}%s}""";
        var withEnv = folder("env", Map.of("template.json", template.formatted(ID,
                ", \"env\": {\"variables\": {\"TOKEN\": \"secret\"}, \"includeSystemEnvironmentVariables\": false}")));
        var withoutEnv = folder("no-env", Map.of("template.json", template.formatted(ID, "")));
        var read = read(withEnv);
        assertSameModel(read(withoutEnv), read);
        write(WRITER, read.toBuilder().name("Env 2").build(), withEnv);
        assertTrue("the user's env stays as it is", json(withEnv, "template.json").has("env"));
    }

    public void testAFolderWhichNeedsANewerLsp4ijIsRefused() throws IOException {
        var folder = folder("newer", Map.of("template.json", """
                {"name": "Newer", "minLsp4ijVersion": "999.0.0", "programArgs": {"default": "server"}}"""));
        // A later format, which this LSP4IJ can't parse: programArgs is an object here
        var newerFormat = folder("newer-format", Map.of("template.json", """
                {"name": "Newer", "minLsp4ijVersion": "999.0.0", "programArgs": ["server", "--stdio"]}"""));
        var newerInstaller = folder("newer-installer", Map.of("template.json", """
                {"name": "Newer"}""", "installer.json", """
                {"minLsp4ijVersion": "999.0.0", "run": "a later step"}"""));

        for (var newer : List.of(folder, newerFormat, newerInstaller)) {
            try {
                read(newer);
                fail(newer.getName() + " must be refused");
            } catch (LanguageServerFolderReader.NewerLsp4ijNeededException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("needs LSP4IJ 999.0.0 or later"));
            }
        }
    }

    public void testWriteIdChangesOnlyTheValuesOfTheIdAndTheTemplateIdInTheText() throws IOException {
        var withTemplateId = read(folder("with-template-id", Map.of("template.json", """
                {"id": "%s", "templateId": "clangd", "name": "Ids"}""".formatted(ID)))).withId(NEW_ID);
        // Comments of both styles, which a folder may have, strings which look like members, and members of the same
        // names in a value, which aren't those of the template
        String commented = """
                // The server of the team
                {
                    "name": "Team server", # its name
                    "id" :  "%s",   /* the id of the original, "id": "x" */
                    "description": "a \\"quoted\\" { \\"id\\": 1 } // not a comment",
                    'templateId': 'clangd',
                    "nested": {"id": "inner", "templateId": ["clangd"]},
                    "programArgs": {"default": "server --id=1"}
                }
                """.formatted(ID);

        assertEquals("only the value of the id changes", commented.replace(ID, NEW_ID),
                writeId(withTemplateId, commented));
        // A name with an escape is the one which Gson reads
        assertEquals("{\"i\\u0064\": \"%s\", \"templateId\": \"clangd\"}".formatted(NEW_ID),
                writeId(withTemplateId, "{\"i\\u0064\": \"%s\", \"templateId\": \"clangd\"}".formatted(ID)));
    }

    public void testWriteIdAddsTheMembersWhichTheTemplateHasntAfterItsOpeningBrace() throws IOException {
        var withTemplateId = read(folder("with-template-id", Map.of("template.json", """
                {"id": "%s", "templateId": "clangd", "name": "Ids"}""".formatted(ID)))).withId(NEW_ID);
        var withoutTemplateId = read(folder("without-template-id", Map.of("template.json", """
                {"id": "%s", "name": "Ids"}""".formatted(ID)))).withId(NEW_ID);

        // On lines of their own, in the indent and with the line separators of the file
        assertEquals("""
                {\r
                    "id": "%s",\r
                    "templateId": "clangd",\r
                    // The name\r
                    "name": "No id"\r
                }\r
                """.formatted(NEW_ID), writeId(withTemplateId, """
                {\r
                    // The name\r
                    "name": "No id"\r
                }\r
                """));
        // On the line of the brace, as the members are, with their separator
        assertEquals("{\"templateId\":\"clangd\", \"id\":\"%s\", \"name\":\"One line\"}".formatted(NEW_ID),
                writeId(withTemplateId, "{\"id\":\"%s\", \"name\":\"One line\"}".formatted(ID)));
        assertEquals("{\"id\": \"%s\", \"name\": \"One line\"}".formatted(NEW_ID),
                writeId(withoutTemplateId, "{\"name\": \"One line\"}"));
        // In an object without members
        assertEquals("{\"id\": \"%s\"}".formatted(NEW_ID), writeId(withoutTemplateId, "{}"));
        assertEquals("{\n  \"id\": \"%s\"\n}\n".formatted(NEW_ID), writeId(withoutTemplateId, "{\n}\n"));
    }

    public void testWriteIdWritesTheWholeTemplateOnlyIfItsTextCantBeScanned() throws IOException {
        var model = read(folder("without-template-id", Map.of("template.json", """
                {"id": "%s", "name": "Ids"}""".formatted(ID)))).withId(NEW_ID);
        // A name without quotes, which Gson reads leniently, and the scan doesn't
        String unquoted = "// The server\n{name: \"Unquoted\", \"id\": \"%s\"}".formatted(ID);

        String written = writeId(model, unquoted);

        var json = JsonParser.parseString(written).getAsJsonObject();
        assertEquals(NEW_ID, json.get("id").getAsString());
        assertEquals("Unquoted", json.get("name").getAsString());
        assertFalse("written whole, without its comments", written.contains("// The server"));
    }

    public void testWriteIdTakesAQuoteInAValueWithoutQuotesAsPartOfItAsGsonDoes() throws IOException {
        var model = read(folder("without-template-id", Map.of("template.json", """
                {"id": "%s", "name": "Ids"}""".formatted(ID)))).withId(NEW_ID);
        // Gson reads a'b and c'd as values, and the rest of the line after # as a comment: its "id" is no member
        String nested = """
                {"id": "%s", "n": {"k": a'b # '}, "id": "%s"
                , "q": {"r": c'd}} # '}
                }""".formatted(ID, ID);
        assertEquals("only the id of the template changes, and the comment stays", nested.replaceFirst(ID, NEW_ID),
                writeId(model, nested));

        // A value without quotes of the template itself
        String topLevel = "{\"id\": \"%s\", \"n\": a'b # ', \"id\": \"%s\"\n}".formatted(ID, ID);
        assertEquals(topLevel.replaceFirst(ID, NEW_ID), writeId(model, topLevel));

        // A name without quotes of the template itself, which the scan doesn't read: written whole
        String unquotedName = "{\"id\": \"%s\", n'm: 1 # ', \"id\": \"%s\"\n}".formatted(ID, ID);
        String written = writeId(model, unquotedName);
        assertFalse(written, written.contains("#"));
        var json = JsonParser.parseString(written).getAsJsonObject();
        assertEquals(NEW_ID, json.get("id").getAsString());
        assertEquals(1, json.get("n'm").getAsInt());
    }

    public void testWriteIdWithoutATemplateIdLeavesTheOneOfTheFileAsItIs() throws IOException {
        // The reader gives no template id for one which isn't a string, and LanguageServerFolderWriter.putIdentity may
        // be given none for one which is
        String commented = """
                // The server of the team
                {"id": "%s", "templateId": "clangd", "name": "Ids"}
                """.formatted(ID);
        Map<String, String> files = new LinkedHashMap<>();

        WRITER.putIdentity(files, new LanguageServerFolderContent(Map.of("template.json", commented)), NEW_ID, null);

        assertEquals("only the value of the id changes", commented.replace(ID, NEW_ID), files.get("template.json"));
    }

    public void testWriteIdWrittenWholeKeepsATemplateIdWhichIsntAString() throws IOException {
        // A copy which loads with the id of its name, whose template id isn't a string: the reader gives none
        var model = read(folder("numeric-template-id", Map.of("template.json", """
                {"id": "%s", "templateId": 7, "name": "Ids"}""".formatted(ID)))).withId(NEW_ID);
        assertNull(model.templateId());
        // A name without quotes, which the scan doesn't read
        String unquoted = "// The server\n{name: \"Unquoted\", \"id\": \"%s\", \"templateId\": 7}".formatted(ID);

        String written = writeId(model, unquoted);

        assertFalse("written whole, without its comments", written.contains("// The server"));
        var json = JsonParser.parseString(written).getAsJsonObject();
        assertEquals(NEW_ID, json.get("id").getAsString());
        assertEquals("the template id which the model hasn't stays as it is", new JsonPrimitive(7), json.get("templateId"));
        assertEquals("Unquoted", json.get("name").getAsString());
    }

    public void testAFileWithoutAValueOrWithCommentsIsJsonAndOneWithConflictMarkersIsNot() throws IOException {
        // As LSP4IJ reads them, leniently: an empty settings.json is no configuration, and comments are kept
        LanguageServerFolderReader.checkJson(Map.of("settings.json", "",
                "initializationOptions.json", "// The options\n{\"a\": 1 /* one */}"));

        // Conflict markers in the value, which Gson can't read: in its words, without its link
        assertInvalidJson("Expected ':' at line 2 column 10 path $.<<<<<<<", "base/template.json",
                Map.of("template.json", "{\"name\": \"Server\"}",
                        "base/template.json", "{\n<<<<<<< HEAD\n  \"a\": 1\n=======\n  \"a\": 2\n>>>>>>> other\n}"));
        // The whole file in conflict: Gson reads the first marker leniently, as a string without quotes, and refuses
        // what follows it, in words which would tell the user to make its reader lenient
        assertInvalidJson(trailingText(1, 9), "settings.json",
                Map.of("settings.json", "<<<<<<< HEAD\n{\"a\": 1}\n=======\n{\"a\": 2}\n>>>>>>> other\n"));
    }

    public void testANullWithConflictMarkersAfterItIsNotJson() throws IOException {
        // A null is JSON, and so is a file with comments only, which has no value
        LanguageServerFolderReader.checkJson(Map.of("settings.json", "null\n",
                "initializationOptions.json", "// No options yet\n"));

        // Gson checks what follows any other value, but not a null
        assertInvalidJson(trailingText(2, 1), "settings.json",
                Map.of("settings.json", "null\n<<<<<<< HEAD\n{\"a\": 1}\n=======\n{\"a\": 2}\n>>>>>>> other\n"));
        // Each marker, also after a comment, which may follow a null, at its own place
        for (String marker : List.of("<<<<<<< HEAD", "=======", ">>>>>>> other")) {
            assertInvalidJson(trailingText(2, 1), "settings.json", Map.of("settings.json", "null\n" + marker + "\n"));
            assertInvalidJson(trailingText(2, 1), "settings.json",
                    Map.of("settings.json", "null // ours\n" + marker + "\n"));
            assertInvalidJson(trailingText(1, 17), "settings.json",
                    Map.of("settings.json", "null /* ours */ " + marker));
            assertInvalidJson(trailingText(3, 11), "settings.json",
                    Map.of("settings.json", "null # ours\r\n/* and\n theirs */" + marker));
        }
        // Alone, as Gson reads the first marker as a string without quotes, and can't read the second
        assertInvalidJson(trailingText(1, 9), "settings.json", Map.of("settings.json", "<<<<<<< HEAD\n"));
        assertInvalidJson("Expected value at line 1 column 1 path $", "settings.json", Map.of("settings.json", "=======\n"));
        assertInvalidJson(trailingText(1, 9), "settings.json", Map.of("settings.json", ">>>>>>> other\n"));
    }

    public void testANullMayHaveCommentsAfterItAndAnyValueWhiteSpace() throws IOException {
        // As the parsers which read the files read a null whatever follows it, and any value with white space after it
        LanguageServerFolderReader.checkJson(Map.of("settings.json", "null // None",
                "initializationOptions.json", "null /* None */\n",
                "experimental.json", "null\n# None\n",
                "clientSettings.json", "// None\nnull // one\n/* two\n */ # three\r\n",
                "installer.json", "{\"a\": 1}  \n\t\n",
                "settings.schema.json", "[1]\r\n",
                "base/settings.json", "\"one\" \n"));
    }

    public void testACommentAfterAnyOtherValueIsNotJson() {
        // As the parsers which read the files then refuse it, which would lose the values of the file
        assertInvalidJson(trailingText(2, 1), "settings.json", Map.of("settings.json", "{\"a\": 1}\n// The end\n"));
        assertInvalidJson(trailingText(2, 3), "settings.json", Map.of("settings.json", "{\"a\": 1}\n  /* The end */"));
        assertInvalidJson(trailingText(1, 5), "settings.json", Map.of("settings.json", "[1] # The end"));
        assertInvalidJson(trailingText(1, 7), "settings.json", Map.of("settings.json", "\"one\" // The end"));
    }

    public void testTwoValuesInAFileAreNotJson() {
        assertInvalidJson(trailingText(1, 9), "settings.json", Map.of("settings.json", "{\"a\": 1}{\"b\": 2}"));
        assertInvalidJson(trailingText(2, 1), "settings.json", Map.of("settings.json", "\"one\"\n\"two\""));
        // Nor is a null with anything but comments after it
        assertInvalidJson(trailingText(1, 6), "settings.json", Map.of("settings.json", "null null"));
        assertInvalidJson(trailingText(3, 1), "settings.json", Map.of("settings.json", "null\n// The next\n{\"a\": 1}"));
        assertInvalidJson(trailingText(1, 6), "settings.json", Map.of("settings.json", "null none"));
        assertInvalidJson(trailingText(1, 6), "settings.json", Map.of("settings.json", "null /* not closed"));
    }

    /**
     * Asserts that the given files aren't JSON, as the given file of them, for the given reason, all of it.
     */
    private static void assertInvalidJson(@NotNull String reason, @NotNull String file, @NotNull Map<String, String> files) {
        try {
            LanguageServerFolderReader.checkJson(files);
            fail(file + " isn't JSON");
        } catch (LanguageServerFolderReader.InvalidJsonFileException e) {
            assertEquals(file, e.getFile());
            assertEquals(reason, e.getReason());
            assertEquals(file + " is invalid: " + reason, e.getMessage());
        }
    }

    /**
     * Returns why a text with something after its value, which starts at the given line and column, isn't JSON.
     */
    private static @NotNull String trailingText(int line, int column) {
        return "unexpected text after the JSON value at line " + line + " column " + column
                + " (a merge conflict marker, or a comment, which isn't supported there)";
    }

    public void testSavingAnUnchangedHandWrittenFolderWritesNothing() throws IOException {
        // A socket mode with a typo, which reads as stdio, and no port; a transport which this LSP4IJ doesn't know; an
        // input without description, with optional false and a key LSP4IJ doesn't know; no url and no name; empty files
        String template = """
                {
                \t%s"programArgs": {"default": "server ${home}"},
                \t"socket": {"mode": "conect", "host": "localhost"},
                \t"transports": [{"mode": "stdio"}, {"mode": "carrier-pigeon", "argument": "--coo"}],
                \t"inputs": [{"id": "home", "optional": false, "note": "kept"}],
                \t"count": 1.50
                }
                """;
        var withId = folder("hand-written", Map.of("template.json", template.formatted("\"id\": \"" + ID + "\",\n\t"),
                "installer.json", "", "settings.json", "", "workspaceFolderSettings.json", " \n"));
        var withoutId = folder("hand-written-without-id", Map.of("template.json", template.formatted(""),
                "installer.json", "", "settings.json", ""));

        for (var folder : List.of(withId, withoutId)) {
            var model = read(folder);
            assertNull("no name", model.name());
            assertEquals("the typo reads as stdio", UserDefinedTransport.STDIO, model.transport());
            assertEquals(folder.getName(), List.of(), write(WRITER, model, folder));
            assertEquals(List.of(), write(WRITER, read(folder), folder));
        }
        assertEquals(0, Files.size(root.resolve("hand-written/installer.json")));

        write(WRITER, read(withoutId).toBuilder().name("Named").build(), withoutId);
        String written = text("hand-written-without-id/template.json");
        var json = JsonParser.parseString(written).getAsJsonObject();
        assertEquals("only the change and the id", List.of("id", "programArgs", "socket", "transports", "inputs", "count", "name"),
                List.copyOf(json.keySet()));
        assertEquals("conect", json.getAsJsonObject("socket").get("mode").getAsString());
        assertFalse(json.getAsJsonObject("socket").has("port"));
        assertEquals(2, json.getAsJsonArray("transports").size());
        assertEquals(JsonParser.parseString("[{\"id\": \"home\", \"optional\": false, \"note\": \"kept\"}]"), json.get("inputs"));
        assertTrue("the number as written", written.contains("\"count\": 1.50"));
        assertTrue("the indent of the file", written.contains("\n\t\"name\": \"Named\""));
        assertFalse(json.has("url"));
    }

    public void testAChangedSocketWritesNoPortZeroAndInputsNoDescriptionWhichIsTheirId() throws IOException {
        var folder = folder("socket", Map.of("template.json", """
                {"name": "Socket", "programArgs": {"default": "server"}}"""));

        write(WRITER, read(folder).toBuilder()
                .transport(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0))
                .inputs(List.of(new UserDefinedInput("home", "home", false, false))).build(), folder);

        var template = json(folder, "template.json");
        assertEquals(JsonParser.parseString("{\"mode\": \"startAndConnect\"}"), template.get("socket"));
        assertEquals(JsonParser.parseString("[{\"id\": \"home\"}]"), template.get("inputs"));
        assertEquals(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0), read(folder).transport());
    }

    public void testTheFilesAreUtf8WhateverTheEncodingOfTheIde() throws IOException {
        var folder = folder("encoding", Map.of("template.json", """
                {"id": "%s", "name": "Caf\u00e9", "programArgs": {"default": "server"}}""".formatted(ID),
                "settings.json", "{\"greeting\": \"d\u00e9j\u00e0 vu\"}"));
        for (String name : List.of("template.json", "settings.json")) {
            file(folder, name).setCharset(StandardCharsets.ISO_8859_1);
        }
        assertFalse("the IDE would misread it", VfsUtilCore.loadText(file(folder, "template.json")).contains("Caf\u00e9"));

        var model = read(folder);

        assertEquals("Caf\u00e9", model.name());
        assertEquals("{\"greeting\": \"d\u00e9j\u00e0 vu\"}", model.configuration());
        assertEquals(List.of(), write(WRITER, model, folder));
        write(WRITER, model.toBuilder().name("Caf\u00e9 2").build(), folder);
        assertEquals("Caf\u00e9 2", json(folder, "template.json").get("name").getAsString());
    }

    public void testNoFileIsWrittenIfOneCantBe() throws IOException {
        var folder = folder("read-only", Map.of("template.json", """
                {"id": "%s", "name": "Read only", "programArgs": {"default": "server"}}""".formatted(ID),
                "settings.json", "{\"a\": 1}"));
        VirtualFile template = file(folder, "template.json");
        WriteAction.runAndWait(() -> template.setWritable(false));
        try {
            assertFalse(template.isWritable());

            try {
                write(WRITER, read(folder).toBuilder().name("Changed").configuration("{\"a\": 2}").build(), folder);
                fail("template.json can't be written");
            } catch (IOException e) {
                assertTrue(e.getMessage(), e.getMessage().contains("template.json"));
            }

            assertEquals("settings.json isn't written without template.json", "{\"a\": 1}", text("read-only/settings.json"));
        } finally {
            WriteAction.runAndWait(() -> template.setWritable(true));
        }
    }

    public void testBaseIsCreatedByTheRequestorOfTheWrite() throws IOException {
        var folder = folder("requestor", Map.of());
        List<Object> requestors = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
            @Override
            public void after(@NotNull List<? extends VFileEvent> events) {
                events.stream()
                        .filter(event -> event instanceof VFileCreateEvent create && create.isDirectory())
                        .forEach(event -> requestors.add(event.getRequestor()));
            }
        });

        write(WRITER, fullModel(), folder);

        assertEquals("the watcher of the folder knows the base for a write of LSP4IJ", List.of(this), requestors);
    }

    public void testAnEditOfAnInputATransportOrTheSocketKeepsTheRestOfTheirJson() throws IOException {
        var folder = folder("merged", Map.of("template.json", """
                {
                  "id": "%s",
                  "name": "Merged",
                  "programArgs": {"default": "server --port=${port}"},
                  "socket": {"mode": "startAndConnect", "host": "localhost", "port": 1, "timeout": 5},
                  "transports": [{"mode": "stdio", "argument": "--stdio", "note": "kept"}, {"mode": "carrier-pigeon"},
                                 {"mode": "startAndConnect", "argument": "--port"}],
                  "inputs": [{"id": "home", "description": "Home", "note": "kept"}, {"id": "jdk", "description": "JDK", "x": 1}]
                }
                """.formatted(ID)));
        var model = read(folder);

        write(WRITER, model.toBuilder()
                .transport(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, "localhost", 2))
                .supportedTransports(List.of(model.supportedTransports().get(0),
                        new TransportSupport(UserDefinedTransport.Mode.START_AND_CONNECT, "--port=${port}")))
                .inputs(List.of(model.inputs().get(0), new UserDefinedInput("jdk", "Java", false, false))).build(), folder);

        var template = json(folder, "template.json");
        assertEquals(JsonParser.parseString("{\"mode\": \"startAndConnect\", \"host\": \"localhost\", \"port\": 2, \"timeout\": 5}"),
                template.get("socket"));
        assertEquals(JsonParser.parseString("[{\"mode\": \"stdio\", \"argument\": \"--stdio\", \"note\": \"kept\"}, {\"mode\": \"carrier-pigeon\"},"
                + " {\"mode\": \"startAndConnect\", \"argument\": \"--port=${port}\"}]"), template.get("transports"));
        assertEquals(JsonParser.parseString("[{\"id\": \"home\", \"description\": \"Home\", \"note\": \"kept\"},"
                + " {\"id\": \"jdk\", \"description\": \"Java\", \"x\": 1}]"), template.get("inputs"));
    }

    public void testASwitchOfTheSocketToStdioKeepsTheKeysWhichLsp4ijDoesNotKnow() throws IOException {
        var folder = folder("stdio", Map.of("template.json", """
                {
                  "id": "%s",
                  "name": "Stdio",
                  "programArgs": {"default": "server"},
                  "socket": {"mode": "startAndConnect", "host": "localhost", "port": 1, "timeout": 5}
                }
                """.formatted(ID)));
        var bare = folder("bare", Map.of("template.json", """
                {
                  "id": "%s",
                  "name": "Bare",
                  "programArgs": {"default": "server"},
                  "socket": {"mode": "startAndConnect", "port": 1}
                }
                """.formatted(ID)));

        write(WRITER, read(folder).toBuilder().transport(UserDefinedTransport.STDIO).build(), folder);
        write(WRITER, read(bare).toBuilder().transport(UserDefinedTransport.STDIO).build(), bare);

        assertEquals(JsonParser.parseString("{\"mode\": \"stdio\", \"timeout\": 5}"), json(folder, "template.json").get("socket"));
        assertEquals(UserDefinedTransport.STDIO, read(folder).transport());
        assertFalse("a socket with no other keys goes", json(bare, "template.json").has("socket"));
        assertEquals(UserDefinedTransport.STDIO, read(bare).transport());
    }

    public void testAnEditOfAMappingKeepsTheOthersAndAReorderIsWritten() throws IOException {
        var folder = folder("mappings", Map.of("template.json", """
                {
                  "id": "%s",
                  "name": "Mappings",
                  "languageMappings": [{"language": "TEXT", "languageId": "plaintext", "note": "kept"}],
                  "fileTypeMappings": [
                    {"fileType": {"name": "PLAIN_TEXT"}, "languageId": "text", "note": "kept too"},
                    {"fileType": {"patterns": ["*.foo"]}, "languageId": "foo"},
                    {"fileType": {"patterns": ["a.foo"]}, "languageId": "a", "note": "moves"}
                  ]
                }
                """.formatted(ID)));
        var model = read(folder);
        var text = createLanguageMappingSettings("TEXT", "plaintext");
        var plainText = createFileTypeMappingSettings("PLAIN_TEXT", "text");
        var foo = createFileNamePatternsMappingSettings(List.of("*.foo"), "foo");
        var aFoo = createFileNamePatternsMappingSettings(List.of("a.foo"), "a");
        assertEquals(List.of(text, plainText, foo, aFoo), model.mappings());

        write(WRITER, model.toBuilder().mappings(List.of(text, plainText,
                createFileNamePatternsMappingSettings(List.of("*.foo"), "foo2"), aFoo)).build(), folder);

        var template = json(folder, "template.json");
        assertEquals(JsonParser.parseString("[{\"language\": \"TEXT\", \"languageId\": \"plaintext\", \"note\": \"kept\"}]"),
                template.get("languageMappings"));
        assertEquals("kept too", template.getAsJsonArray("fileTypeMappings").get(0).getAsJsonObject().get("note").getAsString());
        assertEquals("foo2", template.getAsJsonArray("fileTypeMappings").get(1).getAsJsonObject().get("languageId").getAsString());

        // The first pattern which matches a file wins, so their order is written
        var reordered = List.of(text, plainText, aFoo, createFileNamePatternsMappingSettings(List.of("*.foo"), "foo2"));
        assertEquals(List.of("template.json"), write(WRITER, read(folder).toBuilder().mappings(reordered).build(), folder));
        assertEquals(reordered, read(folder).mappings());
        assertEquals("moves", json(folder, "template.json").getAsJsonArray("fileTypeMappings").get(1).getAsJsonObject().get("note").getAsString());
    }

    public void testAnUnchangedBlankCommandIsKeptAsItIs() throws IOException {
        var emptyDefault = folder("empty-default", Map.of("template.json", """
                {"name": "Empty", "programArgs": {"default": ""}}"""));
        var blankOverride = folder("blank-override", Map.of("template.json", """
                {"name": "Blank", "programArgs": {"unix": "  ", "default": "server"}}"""));

        for (var folder : List.of(emptyDefault, blankOverride)) {
            assertEquals(folder.getName() + " doesn't change, nor gets an id", List.of(), write(WRITER, read(folder), folder));
        }
    }

    public void testAnUnchangedBaseWithoutLastChangedStaysWithout() throws IOException {
        var folder = folder("implicit-base", Map.of("template.json", """
                {"id": "%s", "name": "Implicit base"}""".formatted(ID)));
        Files.createDirectories(root.resolve("implicit-base/base"));
        Files.writeString(root.resolve("implicit-base/base/template.json"), """
                {"languageMappings": [{"language": "TEXT", "languageId": "plaintext"}]}""");
        Files.writeString(root.resolve("implicit-base/base/settings.json"), "{\"a\": 1}");
        VfsUtil.markDirtyAndRefresh(false, true, true, folder);

        var model = read(folder);

        assertNotNull(model.templateBase());
        assertEquals("the version is the hash of the values", model.templateBase().computeHash(), model.templateBase().getTemplateVersion());
        assertEquals(List.of(), write(WRITER, model, folder));
        assertFalse(json(folder, "base/template.json").has("lastChanged"));
    }

    public void testAClearedBaseDeletesItsFilesButOthers() throws IOException {
        var withReadme = folder("cleared-base", Map.of());
        var withoutReadme = folder("cleared-base-only", Map.of());
        write(WRITER, fullModel(), withReadme);
        write(WRITER, fullModel(), withoutReadme);
        Files.writeString(root.resolve("cleared-base/base/README.md"), "Notes of the team");
        VfsUtil.markDirtyAndRefresh(false, true, true, withReadme);

        var written = write(WRITER, read(withReadme).toBuilder().templateBase(null).build(), withReadme);
        write(WRITER, read(withoutReadme).toBuilder().templateBase(null).build(), withoutReadme);

        assertTrue(written.toString(), written.containsAll(List.of("base/template.json", "base/settings.json")));
        assertNull(read(withReadme).templateBase());
        try (var files = Files.list(root.resolve("cleared-base/base"))) {
            assertEquals("a file which LSP4IJ doesn't write stays", List.of("README.md"),
                    files.map(file -> file.getFileName().toString()).toList());
        }
        assertTrue("an empty base is removed", Files.notExists(root.resolve("cleared-base-only/base")));
        assertNull(read(withoutReadme).templateBase());
    }

    public void testTheFilesOfABaseWithoutItsTemplateStay() throws IOException {
        // A base/ without base/template.json, as one which a teammate began by hand, which the reader reads as no base:
        // a write of the language server, as an Apply of its page, keeps its files rather than deleting them (#2742)
        Files.createDirectories(root.resolve("base-without-template/base"));
        var folder = folder("base-without-template", Map.of("template.json", """
                {"id": "%s", "name": "Hand-made"}""".formatted(ID),
                "base/settings.json", "{\"a\": 1}", "base/initializationOptions.json", "{\"b\": 2}"));
        var model = read(folder);
        assertNull(model.templateBase());

        var written = write(WRITER, model.toBuilder().name("Hand-made 2").build(), folder);

        assertEquals(List.of("template.json"), written);
        assertEquals("{\"a\": 1}", text("base-without-template/base/settings.json"));
        assertEquals("{\"b\": 2}", text("base-without-template/base/initializationOptions.json"));
        assertNull(read(folder).templateBase());
    }

    public void testAFileWhereTheFolderWouldBeIsntTakenAsAMissingFolder() throws IOException {
        Path file = root.resolve("file");
        Files.writeString(file, "not a folder");

        // A write would otherwise create the folder, which it can't
        assertThrows(NotDirectoryException.class,
                () -> FolderRevision.readFromDisk(file, FolderRevision.Format.LANGUAGE_SERVER));
    }

    public void testAFolderWhichCantBeLookedAtIsntTakenAsAMissingOne() throws IOException {
        // An assumption fails a JUnit 3 test rather than skipping it: Windows has no POSIX permissions
        if (!root.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return;
        }
        Path locked = root.resolve("locked");
        Path folder = Files.createDirectories(locked.resolve("server"));
        Files.writeString(folder.resolve(ServerTemplate.TEMPLATE_FILE_NAME), "{}");
        var permissions = Files.getPosixFilePermissions(locked);
        Files.setPosixFilePermissions(locked, Set.of());
        try {
            if (Files.isDirectory(folder)) {
                // As the superuser, whom the permissions don't stop
                return;
            }
            assertThrows(AccessDeniedException.class,
                    () -> FolderRevision.readFromDisk(folder, FolderRevision.Format.LANGUAGE_SERVER));
        } finally {
            Files.setPosixFilePermissions(locked, permissions);
        }
    }

    public void testASymbolicLinkWhoseTargetIsMissingIsntTakenAsAMissingFolderOrFile() throws IOException {
        Path folder = root.resolve("linked");
        Path file = Files.createDirectories(root.resolve("server")).resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        try {
            Files.createSymbolicLink(folder, root.resolve("missing"));
            Files.createSymbolicLink(file, root.resolve("missing.json"));
        } catch (UnsupportedOperationException | IOException e) {
            // As on Windows without the privilege to create one; an assumption fails a JUnit 3 test rather than
            // skipping it
            return;
        }

        // A write would otherwise create a folder, or a file, in its place
        assertThrows(FileSystemException.class,
                () -> FolderRevision.readFromDisk(folder, FolderRevision.Format.LANGUAGE_SERVER));
        assertThrows(FileSystemException.class,
                () -> FolderRevision.readFromDisk(file.getParent(), FolderRevision.Format.LANGUAGE_SERVER));
    }

    public void testTheRevisionWhichAWriteWritesIsTheOneWhichItsFolderHasOnDisk() throws IOException {
        // A text which UTF-8 can't encode as it is, with a lone surrogate, as a configuration which a user pasted
        Map<String, String> texts = Map.of(LanguageServerTemplate.SETTINGS_FILE_NAME, "{\"pasted\": \"\uD800\"}",
                "base/template.json", "{}");
        Path folder = root.resolve("written");
        Files.createDirectories(folder.resolve(LanguageServerFolderContent.BASE_FOLDER));
        // As the write writes them
        for (var text : texts.entrySet()) {
            Files.write(folder.resolve(text.getKey()), text.getValue().getBytes(StandardCharsets.UTF_8));
        }

        assertEquals(FolderRevision.readFromDisk(folder, FolderRevision.Format.LANGUAGE_SERVER),
                FolderRevision.MISSING.written(texts, Set.of()));
    }

    public void testTheRevisionOnDiskHasTheFilesOfTheFolderOfTheirExactNames() throws IOException {
        folder("on-disk", Map.of("Template.json", "{\"a\": 1}", "settings.json", "{\"b\": 2}",
                "README.md", "the user's"));
        Files.createDirectories(root.resolve("on-disk/base"));
        Files.writeString(root.resolve("on-disk/base/template.json"), "{\"c\": 3}", StandardCharsets.UTF_8);
        // Of the folder, not of its base
        Files.writeString(root.resolve("on-disk/base/workspaceFolderSettings.json"), "{}", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("on-disk/base/README.md"), "the user's", StandardCharsets.UTF_8);

        var revision = FolderRevision.readFromDisk(root.resolve("on-disk"), FolderRevision.Format.LANGUAGE_SERVER);

        // Not template.json, which the VFS doesn't find as Template.json, also where the file system ignores the case
        assertEquals(new FolderRevision(true,
                Map.of("settings.json", "{\"b\": 2}", "base/template.json", "{\"c\": 3}")), revision);
        assertEquals(FolderRevision.MISSING,
                FolderRevision.readFromDisk(root.resolve("missing"), FolderRevision.Format.LANGUAGE_SERVER));
    }

    public void testAClearedBaseKeepsAFileWhichTheVfsHasntSeen() throws IOException {
        var folder = folder("cleared-base-unseen", Map.of());
        write(WRITER, fullModel(), folder);
        // As another process writes it, which the VFS hasn't refreshed: base/ looks empty to it, once its files go
        Files.writeString(root.resolve("cleared-base-unseen/base/README.md"), "Notes of the team");

        write(WRITER, read(folder).toBuilder().templateBase(null).build(), folder);

        assertNull(read(folder).templateBase());
        assertEquals("a file which LSP4IJ doesn't write stays", "Notes of the team",
                text("cleared-base-unseen/base/README.md"));
    }

    /**
     * Returns a language server with every value which its folder stores, whose texts end with a newline, as files do.
     */
    private static @NotNull ProjectLanguageServerModel fullModel() {
        var template = new LanguageServerTemplate();
        template.setLastChanged("0.31.0");
        template.addLanguageMapping(createLanguageMappingSettings("TEXT", "plaintext"));
        template.setConfiguration("{\"base\": 1}\n");
        template.setConfigurationSchema("{\"type\": \"object\"}\n");
        template.setInitializationOptions("{\"baseInit\": 1}\n");
        template.setClientConfiguration("{}");
        template.setInstallerConfiguration("{\"id\": \"base-installer\"}\n");
        return new ProjectLanguageServerModel("6f1c6b55-3a3f-4d0b-9a43-0c2f3b1e2a10", "Full", "typescript-language-server",
                "https://example.com/full", "full-server --stdio", "$PROJECT_DIR$/work",
                UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, "localhost", 6009),
                List.of(new TransportSupport(UserDefinedTransport.Mode.STDIO, "--stdio"),
                        new TransportSupport(UserDefinedTransport.Mode.START_AND_CONNECT, "--port=${port}")),
                List.of(new UserDefinedInput("home", "Home of the server", true, true)),
                List.of(createLanguageMappingSettings("TEXT", "plaintext"), createFileTypeMappingSettings("PLAIN_TEXT", "text"),
                        createFileNamePatternsMappingSettings(List.of("*.full", "Fullfile"), "full")),
                List.of(), true, "{\n  \"a\": 1\n}\n", "{\"type\": \"object\"}\n", "{\"init\": true}\n", "{}",
                "{\"client\": 1}\n", "{\"id\": \"installer\"}\n", "{\"wf\": 1}\n", LanguageServerTemplateBase.of(template),
                "0.31.1", null);
    }

    /**
     * Asserts that the given language servers have the same values, their texts and those of their bases as the same
     * JSON, as a file has them with or without a final newline.
     */
    private static void assertSameModel(@NotNull ProjectLanguageServerModel expected, @NotNull ProjectLanguageServerModel actual) {
        assertEquals(values(expected), values(actual));
        assertSameTexts(texts(expected), texts(actual));
        var base = expected.templateBase();
        var actualBase = actual.templateBase();
        if (base == null || actualBase == null) {
            assertSame("a base on both or on neither", base, actualBase);
            return;
        }
        assertEquals(base.getTemplateVersion(), actualBase.getTemplateVersion());
        assertEquals(base.getMappings(), actualBase.getMappings());
        assertSameTexts(baseTexts(base), baseTexts(actualBase));
    }

    private static @NotNull List<Object> values(@NotNull ProjectLanguageServerModel model) {
        return Arrays.asList(model.id(), model.name(), model.templateId(), model.url(), model.command(), model.workingDir(),
                model.transport(), model.supportedTransports(), model.inputs(), model.mappings(), model.unresolvedMappings(),
                model.expandConfiguration(), model.ignoredTemplateVersion());
    }

    private static @NotNull List<String> texts(@NotNull ProjectLanguageServerModel model) {
        return Arrays.asList(model.configuration(), model.configurationSchema(), model.initializationOptions(),
                model.experimental(), model.clientConfiguration(), model.installerConfiguration(),
                model.workspaceFolderStrategyConfiguration());
    }

    private static @NotNull List<String> baseTexts(@NotNull LanguageServerTemplateBase base) {
        return Arrays.asList(base.getConfiguration(), base.getConfigurationSchema(), base.getInitializationOptions(),
                base.getClientConfiguration(), base.getInstallerConfiguration());
    }

    private static void assertSameTexts(@NotNull List<String> expected, @NotNull List<String> actual) {
        for (int i = 0; i < expected.size(); i++) {
            assertTrue(expected.get(i) + " is not " + actual.get(i), JsonFileTexts.sameJson(expected.get(i), actual.get(i)));
        }
    }

    private @NotNull VirtualFile folder(@NotNull String name, @NotNull Map<String, String> files) throws IOException {
        Path folder = Files.createDirectories(root.resolve(name));
        for (var file : files.entrySet()) {
            Files.writeString(folder.resolve(file.getKey()), file.getValue(), StandardCharsets.UTF_8);
        }
        VirtualFile virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
        assertNotNull(virtualFile);
        VfsUtil.markDirtyAndRefresh(false, true, true, virtualFile);
        return virtualFile;
    }

    /**
     * Returns the given text of {@code template.json} as {@link LanguageServerFolderWriter#writeId} writes the id and
     * the template id of the given model to it.
     */
    private static @NotNull String writeId(@NotNull ProjectLanguageServerModel model, @NotNull String template)
            throws IOException {
        var written = WRITER.writeId(model, new LanguageServerFolderContent(Map.of("template.json", template)));
        return Objects.requireNonNull(written.get("template.json"));
    }

    private static @NotNull ProjectLanguageServerModel read(@NotNull VirtualFile folder) throws IOException {
        return new LanguageServerFolderReader(OS).read(folder);
    }

    private @NotNull List<String> write(@NotNull LanguageServerFolderWriter writer,
                                        @NotNull ProjectLanguageServerModel model,
                                        @NotNull VirtualFile folder) throws IOException {
        return WriteAction.compute(() -> writer.write(model, LanguageServerFolderContent.read(folder)).writeTo(folder, this));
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
