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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterModel;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * A user-defined debug adapter which is exported, to a zip with a folder for each debug adapter, comes back with the
 * same values once {@code Import...} imports its folder, as a custom template (#2858).
 */
public class DebugAdapterExportImportTest extends BasePlatformTestCase {

    private static final String LAUNCH_FILE = """
            {
              "type": "exported",
              "request": "launch",
              "program": "${file}"
            }""";
    private static final String LAUNCH_TESTS = """
            {
              "type": "exported",
              "request": "launch",
              "program": "${file}",
              "args": ["--tests"]
            }""";
    private static final String ATTACH = """
            {
              "type": "exported",
              "request": "attach"
            }""";
    private static final String INSTALLER = """
            {
              "id": "exported-dap",
              "name": "Exported DAP",
              "check": {
                "exec": {
                  "name": "Check exported-dap",
                  "command": "exported-dap --version"
                }
              }
            }""";

    private final List<Path> folders = new ArrayList<>();

    @Override
    protected void tearDown() throws Exception {
        try {
            folders.forEach(folder -> FileUtil.delete(folder.toFile()));
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAnExportedDebugAdapterIsImportedWithTheSameValues() throws IOException {
        var exported = new UserDefinedDebugAdapterServerDefinition("exported-" + System.nanoTime(), "Exported DAP",
                "exported-dap --port ${port}",
                List.of(ServerMappingSettings.createLanguageMappingSettings("TEXT", null)),
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.exp"), "exported")));
        exported.setUrl("https://example.com/exported-dap");
        exported.setConnectTimeout(2000);
        exported.setDebugServerReadyPattern("Exported DAP listening at ${port}");
        exported.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, "127.0.0.1", 0));
        // The default launch configuration, the first, isn't the first by the names of the files
        exported.setLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.tests.json", "Launch tests", LAUNCH_TESTS, DebugMode.LAUNCH),
                new LaunchConfiguration("launch-file", "Launch file", LAUNCH_FILE, DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", ATTACH, DebugMode.ATTACH)));
        exported.setAttachAddress("localhost");
        exported.setAttachPort("4711");
        exported.setAttachStartServer(true);
        exported.setInstallerConfiguration(INSTALLER);
        // Which belong to the IDE which has it, and aren't exported
        exported.setTemplateId("codelldb");
        exported.setIgnoredTemplateVersion("0.31.0");
        exported.setUserEnvironmentVariables(Map.of("EXPORTED", "not exported"));

        var files = exportAndUnzip(exported).get("Exported DAP");
        assertNotNull(files);
        assertEquals(List.of("attach.json", "installer.json", "launch.json", "launch.tests.json", "template.json"),
                List.copyOf(files.keySet()));
        JsonObject template = JsonParser.parseString(files.get("template.json")).getAsJsonObject();
        for (String key : List.of("id", "templateId", "ignoredTemplateVersion", "env")) {
            assertFalse(key + " isn't exported", template.has(key));
        }
        assertEquals("launch.tests.json", template.get("defaultLaunchConfiguration").getAsString());
        assertEquals("exported-dap --port ${port}", template.getAsJsonObject("launch").get("default").getAsString());

        var dialog = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder(files), null);
        assertNotNull(dialog);
        dialog.doOKAction();
        UserDefinedDebugAdapterServerDefinition imported = dialog.getCreatedServer();
        assertNotNull(imported);
        try {
            assertFalse(imported.getId().equals(exported.getId()));
            assertEquals("Exported DAP", imported.getDisplayName());
            assertEquals("https://example.com/exported-dap", imported.getUrl());
            assertEquals(exported.getCommandLine(), imported.getCommandLine());
            assertEquals(exported.getTransport(), imported.getTransport());
            assertEquals(2000, imported.getConnectTimeout());
            assertEquals(exported.getDebugServerReadyPattern(), imported.getDebugServerReadyPattern());
            assertEquals(mappings(exported.getLanguageMappings()), mappings(imported.getLanguageMappings()));
            assertEquals(mappings(exported.getFileTypeMappings()), mappings(imported.getFileTypeMappings()));
            assertEquals("the default of each debug mode first",
                    List.of("Launch tests " + json(LAUNCH_TESTS), "Launch file " + json(LAUNCH_FILE)),
                    configurations(imported.getLaunchConfigurations(), DebugMode.LAUNCH));
            assertEquals(List.of("Attach " + json(ATTACH)),
                    configurations(imported.getLaunchConfigurations(), DebugMode.ATTACH));
            assertEquals("localhost", imported.getAttachAddress());
            assertEquals("4711", imported.getAttachPort());
            assertTrue(imported.isAttachStartServer());
            assertEquals(json(INSTALLER), json(imported.getInstallerConfiguration()));
            assertNull("the importer chooses the template", imported.getTemplateId());
            assertNull(imported.getIgnoredTemplateVersion());
            assertTrue(imported.getUserEnvironmentVariables().isEmpty());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(imported);
        }
    }

    public void testADebugAdapterWithoutInstallerAndDebugConfigurationsHasTheirFilesNot() throws IOException {
        var exported = new UserDefinedDebugAdapterServerDefinition("exported-" + System.nanoTime(), "Plain DAP",
                "plain-dap", List.of(), List.of());

        var files = exportAndUnzip(exported).get("Plain DAP");

        assertNotNull(files);
        assertEquals(List.of("template.json"), List.copyOf(files.keySet()));
        var dialog = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder(files), null);
        assertNotNull(dialog);
        try {
            assertEquals("plain-dap", dialog.getDebugAdapterServerPanel().getCommandLine());
            assertTrue(dialog.getDebugAdapterServerPanel().getLaunchConfigurations().isEmpty());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testDebugAdaptersOfTheSameNameHaveAFolderEach() throws IOException {
        var first = new UserDefinedDebugAdapterServerDefinition("exported-first", "Same name", "first", List.of(),
                List.of());
        var second = new UserDefinedDebugAdapterServerDefinition("exported-second", "Same name", "second", List.of(),
                List.of());

        var folders = exportAndUnzip(first, second);

        assertEquals(2, folders.size());
        assertEquals(List.of("first", "second"), folders.values().stream()
                .map(files -> JsonParser.parseString(files.get("template.json")).getAsJsonObject()
                        .getAsJsonObject("launch").get("default").getAsString())
                .sorted()
                .toList());
    }

    public void testADebugAdapterOfTheProjectHasTheCommandsOfTheOtherOsesOfItsFolder() throws IOException {
        // The folder which the team shares, with the command of Windows and the one of the other OSes
        Path folder = Files.createTempDirectory("lsp4ij-dap-project-folder");
        folders.add(folder);
        String templateJson = """
                {
                  "id": "00000000-0000-0000-0000-000000002858",
                  "name": "Project DAP",
                  "launch": {
                    "default": "project-dap",
                    "windows": "project-dap.exe"
                  }
                }""";
        // What the folder has now: a merge broke it, while the debug adapter keeps the model it read before
        Files.writeString(folder.resolve("template.json"), "<<<<<<< HEAD", StandardCharsets.UTF_8);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), folder.toString());
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
        String command = SystemInfo.isWindows ? "project-dap.exe" : "project-dap";
        var model = new ProjectDebugAdapterModel("00000000-0000-0000-0000-000000002858", "Project DAP", null, null,
                command, UserDefinedTransport.STDIO, 0, null, List.of(), List.of(), List.of(), null, null, false, null,
                null, null);
        var projectAdapter = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model, folder);
        ProjectServerTestSupport.setRevision(projectAdapter,
                new FolderRevision(true, Map.of("template.json", templateJson)));

        var files = exportAndUnzip(projectAdapter).get("Project DAP");

        assertNotNull(files);
        JsonObject launch = JsonParser.parseString(files.get("template.json")).getAsJsonObject()
                .getAsJsonObject("launch");
        assertEquals("project-dap", launch.get("default").getAsString());
        assertEquals("project-dap.exe", launch.get("windows").getAsString());
    }

    public void testADebugConfigurationWhichIsntAJsonObjectFailsTheExportWithAnErrorWhichNamesTheDebugAdapter()
            throws IOException {
        var exported = new UserDefinedDebugAdapterServerDefinition("exported-" + System.nanoTime(), "Broken DAP",
                "broken-dap", List.of(), List.of());
        exported.setLaunchConfigurations(List.of(new LaunchConfiguration("launch.json", "Launch", "[]",
                DebugMode.LAUNCH)));
        VirtualFile zip = zipFile();

        try {
            DAPTemplateManager.getInstance().exportDebugAdapters(zip, List.of(exported));
            fail("the import would refuse the folder");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("Broken DAP: "));
        }
        assertEquals("the zip isn't written", 0, zip.getLength());
    }

    public void testADebugAdapterOfTheProjectKeepsTheSocketWhichTheCommandsOfTheOtherOsesNeed() throws IOException {
        Path folder = Files.createTempDirectory("lsp4ij-dap-project-folder");
        folders.add(folder);
        // The standard input and output, which the command of the other OSes gives without a socket, but not the one
        // of Windows, whose ${port} would make it a socket which LSP4IJ starts and connects to
        String templateJson = """
                {
                  "id": "00000000-0000-0000-0000-000000002860",
                  "name": "Wrapped DAP",
                  "launch": {
                    "default": "wrapped-dap",
                    "windows": "wrapper.exe ${port}"
                  },
                  "socket": {
                    "mode": "stdio"
                  }
                }""";
        String command = SystemInfo.isWindows ? "wrapper.exe ${port}" : "wrapped-dap";
        var model = new ProjectDebugAdapterModel("00000000-0000-0000-0000-000000002860", "Wrapped DAP", null, null,
                command, UserDefinedTransport.STDIO, 0, null, List.of(), List.of(), List.of(), null, null, false, null,
                null, null);
        var projectAdapter = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model, folder);
        ProjectServerTestSupport.setRevision(projectAdapter,
                new FolderRevision(true, Map.of("template.json", templateJson)));

        var files = exportAndUnzip(projectAdapter).get("Wrapped DAP");

        assertNotNull(files);
        JsonObject template = JsonParser.parseString(files.get("template.json")).getAsJsonObject();
        assertEquals("wrapper.exe ${port}", template.getAsJsonObject("launch").get("windows").getAsString());
        assertTrue(files.get("template.json"), template.has("socket"));
        assertEquals("stdio", template.getAsJsonObject("socket").get("mode").getAsString());
    }

    public void testADebugAdapterOfTheProjectWhoseTemplateIsntKnownFailsTheExportRatherThanLoseTheOtherCommands()
            throws IOException {
        Path folder = Files.createTempDirectory("lsp4ij-dap-project-folder");
        folders.add(folder);
        var model = new ProjectDebugAdapterModel("00000000-0000-0000-0000-000000002859", "Unread DAP", null, null,
                "unread-dap", UserDefinedTransport.STDIO, 0, null, List.of(), List.of(), List.of(), null, null, false,
                null, null, null);
        // Not registered, so without the revision of its folder
        var projectAdapter = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model, folder);
        VirtualFile zip = zipFile();

        try {
            DAPTemplateManager.getInstance().exportDebugAdapters(zip, List.of(projectAdapter));
            fail("the commands of the other OSes would be lost");
        } catch (IOException e) {
            assertTrue(e.getMessage(), e.getMessage().startsWith("Unread DAP: the template.json of its folder "));
        }
        assertEquals("the zip isn't written", 0, zip.getLength());
    }

    public void testThePathsOfTheHomeAreExportedAsTheirMacro() throws IOException {
        String home = SystemProperties.getUserHome();
        var exported = new UserDefinedDebugAdapterServerDefinition("exported-" + System.nanoTime(), "Home DAP",
                "home-dap", List.of(), List.of());
        // As the storage of the IDE expands $USER_HOME$ as it loads them
        String installer = """
                {"id": "home-dap", "run": {"download": {"url": "https://example.com/home-dap.zip",
                "output": {"dir": "%s/.lsp4ij/dap/home-dap"}}}}""".formatted(home.replace("\\", "/"));
        exported.setInstallerConfiguration(installer);
        exported.setLaunchConfigurations(List.of(new LaunchConfiguration("launch.json", "Launch",
                "{\"program\": \"%s/bin/app\"}".formatted(home.replace("\\", "/")), DebugMode.LAUNCH)));

        var files = exportAndUnzip(exported).get("Home DAP");

        assertNotNull(files);
        assertTrue(files.get("installer.json"),
                files.get("installer.json").contains("$USER_HOME$/.lsp4ij/dap/home-dap"));
        assertFalse(files.get("installer.json"), files.get("installer.json").contains(home.replace("\\", "/")));
        assertTrue(files.get("launch.json"), files.get("launch.json").contains("$USER_HOME$/bin/app"));
    }

    public void testAnImportedDebugAdapterWithTheInstallerOfATemplateIsLinkedToItAtOnce() throws IOException {
        var codelldb = DAPTemplateManager.getInstance().findTemplateById("codelldb");
        assertNotNull(codelldb);
        var exported = new UserDefinedDebugAdapterServerDefinition("exported-" + System.nanoTime(), "My CodeLLDB",
                "codelldb --port ${port}", List.of(), List.of());
        exported.setInstallerConfiguration(codelldb.getInstallerConfiguration());
        exported.setTemplateId("codelldb");

        var files = exportAndUnzip(exported).get("My CodeLLDB");
        assertNotNull(files);
        var dialog = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder(files), null);
        assertNotNull(dialog);
        dialog.doOKAction();
        UserDefinedDebugAdapterServerDefinition imported = dialog.getCreatedServer();
        assertNotNull(imported);
        try {
            assertEquals("as the IDE links it as it loads it, from the id of its installer", "codelldb",
                    imported.getTemplateId());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(imported);
        }
    }

    public void testADefaultWhichNamesNoDebugConfigurationIsAProblemOfTheImportedTemplate() throws IOException {
        VirtualFile folder = folder(Map.of(
                "template.json", """
                        {"name": "Renamed DAP", "launch": {"default": "renamed-dap"},
                         "defaultLaunchConfiguration": "launch.tests.json"}""",
                "launch.json", LAUNCH_FILE,
                "launch.test.json", LAUNCH_TESTS));

        var template = DAPTemplateManager.getInstance().createDapTemplate(folder);

        assertEquals("the first one by name is the default", "launch.json",
                template.getLaunchConfigurations().get(0).getId());
        assertSize(1, template.getProblems());
        assertTrue(template.getProblems().get(0), template.getProblems().get(0).contains("launch.tests.json"));
    }

    /**
     * Exports the given debug adapters to a zip, and returns the files of each of its folders, by the names of the
     * folders and of the files.
     */
    private @NotNull Map<String, Map<String, String>> exportAndUnzip(
            @NotNull UserDefinedDebugAdapterServerDefinition... definitions) throws IOException {
        VirtualFile zip = zipFile();
        assertEquals(definitions.length,
                DAPTemplateManager.getInstance().exportDebugAdapters(zip, List.of(definitions)));
        Map<String, Map<String, String>> folders = new TreeMap<>();
        try (InputStream in = zip.getInputStream(); var unzip = new ZipInputStream(in)) {
            for (ZipEntry entry = unzip.getNextEntry(); entry != null; entry = unzip.getNextEntry()) {
                String[] path = entry.getName().split("/");
                assertEquals(entry.getName(), 2, path.length);
                folders.computeIfAbsent(path[0], name -> new TreeMap<>())
                        .put(path[1], new String(unzip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return folders;
    }

    private @NotNull VirtualFile zipFile() throws IOException {
        Path dir = Files.createTempDirectory("lsp4ij-dap-export");
        folders.add(dir);
        Path zip = Files.createFile(dir.resolve("export.zip"));
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toString());
        VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(zip);
        assertNotNull(file);
        return file;
    }

    /**
     * Writes the given files of a folder of the export to a folder, which Import... reads.
     */
    private @NotNull VirtualFile folder(@NotNull Map<String, String> files) throws IOException {
        Path dir = Files.createTempDirectory("lsp4ij-dap-import");
        folders.add(dir);
        for (var file : files.entrySet()) {
            Files.writeString(dir.resolve(file.getKey()), file.getValue(), StandardCharsets.UTF_8);
        }
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toString());
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir);
        assertNotNull(folder);
        folder.refresh(false, true);
        return folder;
    }

    private static @NotNull List<String> mappings(@NotNull List<ServerMappingSettings> mappings) {
        return mappings.stream()
                .map(mapping -> mapping.getLanguage() + " " + mapping.getFileType() + " "
                        + mapping.getFileNamePatterns() + " " + mapping.getLanguageId())
                .toList();
    }

    /**
     * Returns the name and the JSON of each of the given debug configurations of the given debug mode, in their order,
     * without the name in its JSON, which the export writes there.
     */
    private static @NotNull List<String> configurations(@NotNull List<LaunchConfiguration> configurations,
                                                        @NotNull DebugMode mode) {
        return configurations.stream()
                .filter(configuration -> configuration.getType() == mode)
                .map(configuration -> {
                    JsonObject json = JsonParser.parseString(configuration.getContent()).getAsJsonObject();
                    json.remove("name");
                    return configuration.getName() + " " + json;
                })
                .toList();
    }

    private static @NotNull String json(@NotNull String text) {
        return JsonParser.parseString(text).toString();
    }
}
