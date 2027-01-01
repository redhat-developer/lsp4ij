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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterSettingsRestart;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterModel;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdaptersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.SystemProgram;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;

/**
 * Copy to Project and Move to Project of a debug adapter of the IDE write its installer and its debug configurations,
 * which the storage of the IDE expanded the path macros of as it loaded them, as the {@code $USER_HOME$} of the
 * installer of the template of CodeLLDB, with the paths of the home and of the project as their macros, as the template
 * and {@code base/} have them, so that a teammate who pulls the folder gets the files of their own home (#2588), as for a
 * language server. Move to IDE keeps the macros of the folder, as a debug adapter which the New Debug Adapter Server
 * dialog creates in the IDE from the template has them.
 */
public class DebugAdapterStoreActionsPathMacrosTest extends ProjectDebugAdaptersTestCase {

    private static final String TEMPLATE_ID = "path-macros-adapter";
    private static final String LAUNCH_ID = "launch.json";
    private static final String COMMAND = "\"$USER_HOME$/.lsp4ij/dap/path-macros-adapter/adapter\"";
    // As the installer of CodeLLDB, which installs into the user's home, and gives the command of each OS
    private static final String INSTALLER = """
            {
              "id": "path-macros-adapter",
              "properties": {
                "serverDist": "$USER_HOME$/.lsp4ij/dap/path-macros-adapter"
              },
              "run": {
                "configureServer": {
                  "name": "Configure the debug adapter command",
                  "command": {
                    "windows": "\\"$USER_HOME$/.lsp4ij/dap/path-macros-adapter/adapter.exe\\"",
                    "default": "\\"$USER_HOME$/.lsp4ij/dap/path-macros-adapter/adapter\\""
                  }
                }
              }
            }""";
    // A source map of the toolchain which the user installed into the home, as rustup does
    private static final String LAUNCH = """
            {
              "type": "lldb",
              "request": "launch",
              "program": "${file}",
              "sourceMap": {
                "/rustc": "$USER_HOME$/.rustup"
              }
            }""";

    private final List<String> ideAdapterIds = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestDialogManager.setTestDialog(TestDialog.OK);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            var manager = DebugAdapterManager.getInstance();
            for (String serverId : ideAdapterIds) {
                // The one which a restart registered in place of the one which the test added, if the IDE has it
                var ideAdapter = manager.getDebugAdapterServerById(serverId);
                if (ideAdapter != null) {
                    manager.removeDebugAdapterServer(ideAdapter);
                }
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testCopyToProjectWritesTheMacrosOfTheTemplateWhichTheStorageOfTheIdeExpanded() throws Exception {
        var ideAdapter = restartedIdeAdapterFromTheTemplate();

        var projectAdapter = DebugAdapterStoreActions.copyToProject(getProject(), ideAdapter);

        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        assertSame("the other projects keep the debug adapter of the IDE", ideAdapter,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(ideAdapter.getId()));
        assertTheFolderHasTheMacrosOfTheTemplate(projectAdapter);
    }

    public void testMoveToProjectWritesTheMacrosOfTheTemplateWhichTheStorageOfTheIdeExpanded() throws Exception {
        var ideAdapter = restartedIdeAdapterFromTheTemplate();

        var projectAdapter = DebugAdapterStoreActions.moveToProject(getProject(), ideAdapter);

        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        assertNull("the IDE no longer has it",
                DebugAdapterManager.getInstance().getDebugAdapterServerById(ideAdapter.getId()));
        assertTheFolderHasTheMacrosOfTheTemplate(projectAdapter);
    }

    public void testMoveToIdeKeepsTheMacrosOfTheFolderAsADebugAdapterCreatedInTheIdeFromTheTemplate() {
        // As the New Debug Adapter Server dialog creates it with This project, from the template
        var model = new ProjectDebugAdapterModel(UUID.randomUUID().toString(), "Path macros adapter", TEMPLATE_ID, null,
                COMMAND, UserDefinedTransport.STDIO, 0, null, mappings(PATTERN), List.of(),
                List.of(new LaunchConfiguration(LAUNCH_ID, "Launch", LAUNCH, DebugMode.LAUNCH)), null, null, false,
                INSTALLER, DAPTemplateBase.of(template()), null);
        var created = ProjectDebugAdapters.getInstance(getProject()).create(model);
        assertNull(created.failure());
        var projectAdapter = Objects.requireNonNull(created.definition());
        projectAdapters.add(projectAdapter);

        var movedAdapter = DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter);

        assertNotNull(movedAdapter);
        ideAdapterIds.add(movedAdapter.getId());
        var fromTheTemplate = ideAdapterFromTheTemplate();
        assertEquals("the debug adapter of the IDE has the values of the folder with their macros, as one created in the "
                + "IDE from the template", valuesOf(fromTheTemplate), valuesOf(movedAdapter));
        assertEquals(INSTALLER, movedAdapter.getInstallerConfiguration());
        assertEquals(LAUNCH, launchOf(movedAdapter));
        assertEquals("which the storage of the IDE expands as it loads them, as those of one created from the template",
                valuesOf(DebugAdapterSettingsRestart.restart(fromTheTemplate)),
                valuesOf(DebugAdapterSettingsRestart.restart(movedAdapter)));
    }

    /**
     * Asserts that the folder of the given debug adapter, which a debug adapter of the IDE created from the template was
     * copied to, has the values of the template with their macros, as its base has them, and as the debug adapter of
     * the project has them, as the project would load them from the folder.
     */
    private static void assertTheFolderHasTheMacrosOfTheTemplate(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) throws Exception {
        Path folder = projectAdapter.getFolder();
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), folder,
                FolderRevision.Format.DEBUG_ADAPTER);
        String installer = Files.readString(folder.resolve(INSTALLER_FILE_NAME));
        String launch = Files.readString(folder.resolve(LAUNCH_ID));
        var written = Map.of(INSTALLER_FILE_NAME, installer, LAUNCH_ID, launch);
        assertEquals("the files which have the path of the home of this machine: " + written, List.of(),
                Stream.of(INSTALLER_FILE_NAME, LAUNCH_ID).filter(name -> hasTheHome(written.get(name))).toList());
        assertEquals("installer.json has the installer of the template, with its macros",
                JsonParser.parseString(INSTALLER), JsonParser.parseString(installer));
        assertEquals("as base/installer.json has it, which an update from the template compares it with",
                JsonParser.parseString(Files.readString(folder.resolve("base").resolve(INSTALLER_FILE_NAME))),
                JsonParser.parseString(installer));
        assertEquals("the debug configuration has the source map of the template, with its macro", "$USER_HOME$/.rustup",
                JsonParser.parseString(launch).getAsJsonObject().getAsJsonObject("sourceMap").get("/rustc")
                        .getAsString());
        var model = projectAdapter.getModel();
        assertEquals("the debug adapter of the project has the values of its folder, as once the project loads it",
                INSTALLER, model.installerConfiguration());
        assertEquals(List.of(JsonParser.parseString(LAUNCH)), model.launchConfigurations().stream()
                .map(configuration -> withoutName(configuration.getContent()))
                .toList());
    }

    /**
     * Returns the template, with the path macros of the user's home in its command, its installer and its debug
     * configuration.
     */
    private static @NotNull DAPTemplate template() {
        var template = new DAPTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Path macros adapter");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, COMMAND));
        template.setInstallerConfiguration(INSTALLER);
        template.setLaunchConfigurations(List.of(new LaunchConfiguration(LAUNCH_ID, "Launch", LAUNCH, DebugMode.LAUNCH)));
        return template;
    }

    /**
     * Adds the debug adapter of the IDE which the New Debug Adapter Server dialog creates from the template, with its
     * values as the template has them.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition ideAdapterFromTheTemplate() {
        var adapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Path macros adapter",
                COMMAND, List.of(), mappings(PATTERN));
        adapter.setLaunchConfigurations(List.of(new LaunchConfiguration(LAUNCH_ID, "Launch", LAUNCH, DebugMode.LAUNCH)));
        adapter.setInstallerConfiguration(INSTALLER);
        adapter.setTemplateId(TEMPLATE_ID);
        adapter.setTemplateBase(DAPTemplateBase.of(template()));
        DebugAdapterManager.getInstance().addDebugAdapterServer(adapter);
        ideAdapterIds.add(adapter.getId());
        return adapter;
    }

    /**
     * Returns the debug adapter of the IDE created from the template as the IDE has it once it started again, whose
     * storage expanded the path macros of its installer and its debug configurations as it loaded them, but those of
     * its command and its base, which its settings collapse back.
     */
    private @NotNull UserDefinedDebugAdapterServerDefinition restartedIdeAdapterFromTheTemplate() {
        var ideAdapter = DebugAdapterSettingsRestart.restart(ideAdapterFromTheTemplate());
        assertTrue("the storage of the IDE expanded the path macros of the installer",
                hasTheHome(ideAdapter.getInstallerConfiguration()));
        assertTrue("and of the debug configuration", hasTheHome(launchOf(ideAdapter)));
        assertEquals(COMMAND, ideAdapter.getCommandLine());
        assertEquals(INSTALLER, Objects.requireNonNull(ideAdapter.getTemplateBase()).getInstallerConfiguration());
        return ideAdapter;
    }

    /**
     * Returns the values of the given debug adapter of the IDE which may have path macros, as the IDE has them.
     */
    private static @NotNull List<String> valuesOf(@NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        var base = Objects.requireNonNull(ideAdapter.getTemplateBase());
        return List.of(ideAdapter.getCommandLine(), Objects.requireNonNull(ideAdapter.getInstallerConfiguration()),
                Objects.requireNonNull(launchOf(ideAdapter)), base.getInstallerConfiguration(),
                base.getLaunchConfigurations().get(0).getContent());
    }

    private static @Nullable String launchOf(@NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        var configurations = Objects.requireNonNull(ideAdapter.getLaunchConfigurations());
        assertEquals(1, configurations.size());
        return configurations.get(0).getContent();
    }

    /**
     * Returns the given debug configuration without its name, which its file in a folder has.
     */
    private static @NotNull JsonObject withoutName(@NotNull String content) {
        var json = JsonParser.parseString(content).getAsJsonObject();
        json.remove("name");
        return json;
    }

    /**
     * Returns true if the given text has the path of the user's home of this machine, with either separator.
     */
    private static boolean hasTheHome(@Nullable String text) {
        return text != null && FileUtil.toSystemIndependentName(text)
                .contains(FileUtil.toSystemIndependentName(SystemProperties.getUserHome()));
    }

    public void testCopyToProjectSharesTheNameOfTheProgramIfTheUserChoosesIt() {
        var program = SystemProgram.get();
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "System adapter",
                program.path() + " --dap", List.of(), List.of());
        ideAdapter.setUserEnvironmentVariables(program.environment().getEnvs());
        ideAdapter.setIncludeSystemEnvironmentVariables(false);
        DebugAdapterManager.getInstance().addDebugAdapterServer(ideAdapter);
        ideAdapterIds.add(ideAdapter.getId());
        List<String> questions = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            questions.add(message);
            return Messages.YES;
        });

        var projectAdapter = DebugAdapterStoreActions.copyToProject(getProject(), ideAdapter);

        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        assertEquals(1, questions.size());
        assertEquals(program.name() + " --dap", projectAdapter.getModel().command());
        assertEquals("the one of the IDE keeps its command", program.path() + " --dap", ideAdapter.getCommandLine());
    }
}
