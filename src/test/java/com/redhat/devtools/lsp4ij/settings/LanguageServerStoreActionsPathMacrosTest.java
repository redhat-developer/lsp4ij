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
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.IdeSettingsRestart;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.SystemProgram;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;

/**
 * Copy to Project and Move to Project of a language server of the IDE write the values whose path macros LSP4IJ expands
 * as it uses them, which the storage of the IDE expanded as it loaded them, as the {@code $USER_HOME$} of the installer
 * and the initialization options of a template, with the paths of the home and of the project as their macros, as the
 * template and {@code base/} have them, so that a teammate who pulls the folder gets the files of their own home (#2588).
 * Move to IDE keeps the macros of the folder, as a language server which the New Language Server dialog creates in the
 * IDE from the template has them.
 */
public class LanguageServerStoreActionsPathMacrosTest extends ProjectLanguageServersTestCase {

    private static final String TEMPLATE_ID = "path-macros-server";
    private static final String COMMAND = "\"$USER_HOME$/.lsp4ij/lsp/path-macros-server/bin/server\" --stdio";
    // As the installer of jdt-ls, which installs into the user's home, and whose command keeps its data there
    private static final String INSTALLER = """
            {
              "id": "path-macros-server",
              "properties": {
                "serverDist": "$USER_HOME$/.lsp4ij/lsp/path-macros-server"
              },
              "run": {
                "configureServer": {
                  "name": "Configure the server command",
                  "command": "\\"${serverDist}/bin/server\\" -data \\"$USER_HOME$/.cache/path-macros-server\\""
                }
              }
            }""";
    // As the initialization options of the templates of Vue and Astro, which name the TypeScript which they install
    private static final String INITIALIZATION_OPTIONS = """
            {
              "typescript": {
                "tsdk": "$USER_HOME$/.lsp4ij/lsp/path-macros-server/node_modules/typescript/lib"
              }
            }""";
    private static final String CONFIGURATION = """
            {
              "server": {
                "cache": "$USER_HOME$/.cache/path-macros-server"
              }
            }""";
    private static final String EXPERIMENTAL = """
            {
              "home": "$USER_HOME$/.path-macros-server"
            }""";

    private final List<String> ideServerIds = new ArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestDialogManager.setTestDialog(TestDialog.OK);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            var registry = LanguageServersRegistry.getInstance();
            for (String serverId : ideServerIds) {
                // The one which a restart registered in place of the one which the test added, if the IDE has it
                if (registry.getServerDefinition(serverId) instanceof UserDefinedLanguageServerDefinition ideServer) {
                    registry.removeServerDefinition(getProject(), ideServer);
                }
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testCopyToProjectWritesTheMacrosOfTheTemplateWhichTheStorageOfTheIdeExpanded() throws Exception {
        var ideServer = restartedIdeServerFromTheTemplate();

        var projectServer = LanguageServerStoreActions.copyToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        projectServers.add(projectServer);
        assertSame("the other projects keep the language server of the IDE", ideServer,
                LanguageServersRegistry.getInstance().getServerDefinition(ideServer.getId()));
        assertTheFolderHasTheMacrosOfTheTemplate(projectServer);
    }

    public void testMoveToProjectWritesTheMacrosOfTheTemplateWhichTheStorageOfTheIdeExpanded() throws Exception {
        var ideServer = restartedIdeServerFromTheTemplate();

        var projectServer = LanguageServerStoreActions.moveToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        projectServers.add(projectServer);
        assertNull("the IDE no longer has it", LanguageServersRegistry.getInstance().getServerDefinition(ideServer.getId()));
        assertTheFolderHasTheMacrosOfTheTemplate(projectServer);
    }

    public void testCopyToProjectWritesAPathInTheHomeWithItsMacroAndKeepsOneOutsideTheHome() throws Exception {
        // The home of this machine, as C:\Users\me on Windows, which the storage writes as C:/Users/me
        String home = FileUtil.toSystemIndependentName(SystemProperties.getUserHome());
        // The home with backslashes, as a path of Windows which a user types, whose backslashes JSON escapes
        String escapedHome = home.replace("/", "\\\\");
        String options = """
                {
                  "macro": "$USER_HOME$/tools/lib",
                  "typed": "%1$s/tools/lib",
                  "escaped": "%2$s\\\\tools\\\\lib",
                  "beside": "%1$s-old/lib",
                  "spaced": "%1$s old/lib",
                  "outside": "/opt/tools/lib"
                }""".formatted(home, escapedHome);
        var server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Typed server", null,
                "", "typed-server --stdio", null, Map.of(), true, null, true, null, options, null, "{}", null, "");
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server, mappings(PATTERN));
        ideServerIds.add(server.getId());
        var ideServer = IdeSettingsRestart.restart(getProject(), server);
        var loaded = JsonParser.parseString(Objects.requireNonNull(initializationOptionsOf(ideServer.getId())))
                .getAsJsonObject();
        assertEquals("the storage of the IDE expanded the macro", home + "/tools/lib",
                FileUtil.toSystemIndependentName(loaded.get("macro").getAsString()));
        assertEquals("and kept the path which the user typed", home + "/tools/lib",
                FileUtil.toSystemIndependentName(loaded.get("typed").getAsString()));

        var projectServer = LanguageServerStoreActions.copyToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        projectServers.add(projectServer);
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        var written = JsonParser.parseString(Files.readString(
                projectServer.getFolder().resolve(INITIALIZATION_OPTIONS_FILE_NAME))).getAsJsonObject();
        assertEquals("a path in the home is written with its macro, as the template has it", "$USER_HOME$/tools/lib",
                written.get("macro").getAsString());
        assertEquals("and as the command is", "$USER_HOME$/tools/lib", written.get("typed").getAsString());
        assertEquals("and with backslashes, which JSON escapes", "$USER_HOME$\\tools\\lib",
                written.get("escaped").getAsString());
        assertEquals("a path beside the home stays as it is", home + "-old/lib",
                FileUtil.toSystemIndependentName(written.get("beside").getAsString()));
        assertEquals("also when its name has a space", home + " old/lib",
                FileUtil.toSystemIndependentName(written.get("spaced").getAsString()));
        assertEquals("and so does one outside it", "/opt/tools/lib",
                FileUtil.toSystemIndependentName(written.get("outside").getAsString()));
    }

    public void testMoveToIdeKeepsTheMacrosOfTheFolderAsALanguageServerCreatedInTheIdeFromTheTemplate() throws Exception {
        // As the New Language Server dialog creates it with This project, from the template
        var template = template();
        var model = new ProjectLanguageServerModel(UUID.randomUUID().toString(), template.getName(), TEMPLATE_ID, null,
                COMMAND, null, UserDefinedTransport.STDIO, List.of(), List.of(), mappings(PATTERN), List.of(), true,
                CONFIGURATION, null, INITIALIZATION_OPTIONS, EXPERIMENTAL, "{}", INSTALLER, null,
                LanguageServerTemplateBase.of(template), null, null);
        var created = ProjectLanguageServers.getInstance(getProject()).create(model, Map.of());
        assertNull(created.failure());
        var projectServer = Objects.requireNonNull(created.definition());
        projectServers.add(projectServer);

        var movedServer = LanguageServerStoreActions.moveToIde(getProject(), projectServer);

        assertNotNull(movedServer);
        ideServerIds.add(movedServer.getId());
        var fromTheTemplate = ideServerFromTheTemplate();
        assertEquals("the language server of the IDE has the values of the folder with their macros, as one created in "
                + "the IDE from the template", valuesOf(fromTheTemplate), valuesOf(movedServer));
        assertEquals(INSTALLER, movedServer.getInstallerConfigurationContent());
        assertEquals(INITIALIZATION_OPTIONS, initializationOptionsOf(movedServer.getId()));
        assertEquals("which the storage of the IDE expands as it loads them, as those of one created from the template",
                valuesOf(IdeSettingsRestart.restart(getProject(), fromTheTemplate)),
                valuesOf(IdeSettingsRestart.restart(getProject(), movedServer)));
    }

    /**
     * Asserts that the folder of the given language server, which a language server of the IDE created from the
     * template was copied to, has the values of the template with their macros, as its base has them, and as the
     * language server of the project has them, as the project would load them from the folder.
     */
    private static void assertTheFolderHasTheMacrosOfTheTemplate(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) throws Exception {
        Path folder = projectServer.getFolder();
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), folder,
                FolderRevision.Format.LANGUAGE_SERVER);
        Map<String, String> files = new LinkedHashMap<>();
        files.put(INSTALLER_FILE_NAME, INSTALLER);
        files.put(INITIALIZATION_OPTIONS_FILE_NAME, INITIALIZATION_OPTIONS);
        files.put(SETTINGS_FILE_NAME, CONFIGURATION);
        files.put(EXPERIMENTAL_FILE_NAME, EXPERIMENTAL);
        Map<String, String> written = new LinkedHashMap<>();
        for (String name : files.keySet()) {
            written.put(name, Files.readString(folder.resolve(name)));
        }
        assertEquals("the files which have the path of the home of this machine: " + written, List.of(),
                written.keySet().stream().filter(name -> hasTheHome(written.get(name))).toList());
        for (var file : files.entrySet()) {
            assertEquals(file.getKey() + " has the values of the template, with their macros",
                    JsonParser.parseString(file.getValue()), JsonParser.parseString(written.get(file.getKey())));
        }
        for (String name : List.of(INSTALLER_FILE_NAME, INITIALIZATION_OPTIONS_FILE_NAME, SETTINGS_FILE_NAME)) {
            assertEquals(name + " is the same as in base/, which an update from the template compares it with",
                    JsonParser.parseString(Files.readString(folder.resolve("base").resolve(name))),
                    JsonParser.parseString(Files.readString(folder.resolve(name))));
        }
        var virtualFolder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
        assertNotNull(virtualFolder);
        assertEquals("the command, which the writer writes with its macros", COMMAND,
                new LanguageServerFolderReader().read(virtualFolder).command());
        var model = projectServer.getModel();
        assertEquals("the language server of the project has the values of its folder, as once the project loads it",
                List.of(INSTALLER, INITIALIZATION_OPTIONS, CONFIGURATION, EXPERIMENTAL),
                List.of(model.installerConfiguration(), model.initializationOptions(), model.configuration(),
                        model.experimental()));
    }

    /**
     * Returns the template, with the path macros of the user's home in its command, its installer, its initialization
     * options, its configuration and its experimental capabilities.
     */
    private static @NotNull LanguageServerTemplate template() {
        var template = new LanguageServerTemplate();
        template.setId(TEMPLATE_ID);
        template.setName("Path macros server");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, COMMAND));
        template.setInstallerConfiguration(INSTALLER);
        template.setInitializationOptions(INITIALIZATION_OPTIONS);
        template.setConfiguration(CONFIGURATION);
        template.setExperimental(EXPERIMENTAL);
        template.setClientConfiguration("{}");
        return template;
    }

    /**
     * Adds the language server of the IDE which the New Language Server dialog creates from the template, with its
     * values as the template has them.
     */
    private @NotNull UserDefinedLanguageServerDefinition ideServerFromTheTemplate() {
        var template = template();
        var server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), TEMPLATE_ID,
                template.getName(), null, "", COMMAND, null, Map.of(), true, CONFIGURATION, true, null,
                INITIALIZATION_OPTIONS, EXPERIMENTAL, "{}", INSTALLER, "");
        server.setTemplateBase(LanguageServerTemplateBase.of(template));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server, mappings(PATTERN));
        ideServerIds.add(server.getId());
        return server;
    }

    /**
     * Returns the language server of the IDE created from the template as the IDE has it once it started again, whose
     * storage expanded the path macros of its values as it loaded them, but those of its command and its base, which
     * its settings collapse back.
     */
    private @NotNull UserDefinedLanguageServerDefinition restartedIdeServerFromTheTemplate() {
        var ideServer = IdeSettingsRestart.restart(getProject(), ideServerFromTheTemplate());
        String serverId = ideServer.getId();
        var configurations = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(serverId);
        assertNotNull(configurations);
        for (String value : List.of(ideServer.getInstallerConfigurationContent(),
                configurations.getInitializationOptionsContent(), configurations.getConfigurationContent(),
                configurations.getExperimentalContent())) {
            assertTrue("the storage of the IDE expanded the path macros: " + value, hasTheHome(value));
        }
        assertEquals(COMMAND, ideServer.getCommandLine());
        assertEquals(INSTALLER, Objects.requireNonNull(ideServer.getTemplateBase()).getInstallerConfiguration());
        return ideServer;
    }

    /**
     * Returns the values of the given language server of the IDE which may have path macros, as the IDE has them.
     */
    private static @NotNull List<String> valuesOf(@NotNull UserDefinedLanguageServerDefinition ideServer) {
        var configurations = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(ideServer.getId());
        assertNotNull(configurations);
        var base = Objects.requireNonNull(ideServer.getTemplateBase());
        return List.of(ideServer.getCommandLine(), ideServer.getInstallerConfigurationContent(),
                configurations.getInitializationOptionsContent(), configurations.getConfigurationContent(),
                configurations.getExperimentalContent(), base.getInstallerConfiguration(),
                base.getInitializationOptions());
    }

    private static @Nullable String initializationOptionsOf(@NotNull String serverId) {
        var configurations = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(serverId);
        assertNotNull(configurations);
        return configurations.getInitializationOptionsContent();
    }

    /**
     * Returns true if the given text has the path of the user's home of this machine, with either separator.
     */
    private static boolean hasTheHome(@Nullable String text) {
        return text != null && FileUtil.toSystemIndependentName(text)
                .contains(FileUtil.toSystemIndependentName(SystemProperties.getUserHome()));
    }

    public void testCopyToProjectSharesTheNameOfTheProgramIfTheUserChoosesIt() {
        var ideServer = ideServerOfTheSystem();
        List<String> questions = answer(Messages.YES);

        var projectServer = LanguageServerStoreActions.copyToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        projectServers.add(projectServer);
        var program = SystemProgram.get();
        assertEquals(List.of(LanguageServerBundle.message("server.store.in.project.command.name", "System server",
                program.path(), program.name())), questions);
        assertEquals(program.name() + " --stdio", projectServer.getModel().command());
        assertEquals(program.name() + " --stdio", projectServer.getCommandLine());
        assertEquals("the one of the IDE keeps its command", program.path() + " --stdio", ideServer.getCommandLine());
    }

    public void testCopyToProjectKeepsThePathOfTheProgramIfTheUserChoosesIt() {
        answer(Messages.NO);

        var projectServer = LanguageServerStoreActions.copyToProject(getProject(), ideServerOfTheSystem());

        assertNotNull(projectServer);
        projectServers.add(projectServer);
        assertEquals(SystemProgram.get().path() + " --stdio", projectServer.getModel().command());
    }

    public void testCopyToProjectDoesntAskForALanguageServerWhichLsp4ijOnlyConnectsTo() {
        var ideServer = ideServerOfTheSystem();
        ideServer.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.ATTACH, "localhost", 1234));
        List<String> questions = answer();

        var projectServer = LanguageServerStoreActions.copyToProject(getProject(), ideServer);

        assertNotNull(projectServer);
        projectServers.add(projectServer);
        assertEmpty(questions);
    }

    public void testMoveToProjectStoresNothingIfTheUserCancelsTheQuestion() {
        var ideServer = ideServerOfTheSystem();
        // The confirmation of the move, and then the question
        List<String> questions = answer(Messages.OK, Messages.CANCEL);

        assertNull(LanguageServerStoreActions.moveToProject(getProject(), ideServer));

        assertEquals(2, questions.size());
        assertSame("the IDE keeps it", ideServer,
                LanguageServersRegistry.getInstance().getServerDefinition(ideServer.getId()));
        assertNull(ProjectLanguageServers.getInstance(getProject()).getServerDefinition(ideServer.getId()));
        assertFalse(Files.exists(folder(getProject(), "System server")));
    }

    private @NotNull UserDefinedLanguageServerDefinition ideServerOfTheSystem() {
        var program = SystemProgram.get();
        var server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "System server", null,
                "", program.path() + " --stdio", null, program.environment().getEnvs(), false, null, true, null, null,
                null, "{}", null, "");
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server, mappings(PATTERN));
        ideServerIds.add(server.getId());
        return server;
    }

    /**
     * Answers the dialogs with the given answers, one after the other.
     *
     * @return the messages of the dialogs which showed.
     */
    private static @NotNull List<String> answer(int... answers) {
        List<String> questions = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            questions.add(message);
            return answers[questions.size() - 1];
        });
        return questions;
    }
}
