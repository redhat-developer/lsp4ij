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
package com.redhat.devtools.lsp4ij.launching.ui;

import com.google.gson.JsonParser;
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.SystemProgram;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.ServerStoreChoice;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.InputsTablePanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.JRadioButton;
import java.awt.Component;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tests the choice of the New Language Server dialog to store the language server in the project, which shares it in
 * {@code .lsp4ij/lsp} (G19 of #2588).
 */
public class NewLanguageServerDialogStoreInTest extends ProjectLanguageServersTestCase {

    public void testTheLanguageServerIsStoredInTheIdeByDefault() {
        var dialog = dialog("IDE server");
        assertFalse(dialog.getStoreChoice().isProjectChosen());
        assertEquals(LanguageServerBundle.message("new.server.dialog.store.in.ide.hint"),
                dialog.getStoreChoice().getHint().getText());

        dialog.doOKAction();

        var created = dialog.getCreatedDefinition();
        assertNotNull(created);
        try {
            assertFalse(created instanceof ProjectUserDefinedLanguageServerDefinition);
            assertSame(created, LanguageServersRegistry.getInstance().getServerDefinition(created.getId()));
            assertFalse("nothing is written to the project",
                    Files.exists(Path.of(getProject().getBasePath(), ".lsp4ij")));
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), created);
        }
    }

    public void testOkWithThisProjectWritesTheFolderAndRegistersTheLanguageServer() throws Exception {
        var dialog = dialog("Shared server");
        dialog.getStoreChoice().getProjectButton().doClick();
        assertTrue(dialog.getStoreChoice().isProjectChosen());
        assertEquals("the hint shows the folder which the language server gets",
                LanguageServerBundle.message("new.server.dialog.store.in.project.hint", ".lsp4ij/lsp/Shared server"),
                dialog.getStoreChoice().getHint().getText());

        dialog.doOKAction();

        assertEquals(DialogWrapper.OK_EXIT_CODE, dialog.getExitCode());
        var created = dialog.getCreatedDefinition();
        assertInstanceOf(created, ProjectUserDefinedLanguageServerDefinition.class);
        var projectServer = (ProjectUserDefinedLanguageServerDefinition) created;
        projectServers.add(projectServer);
        assertEquals(folder(getProject(), "Shared server"), projectServer.getFolder());
        assertSame("the language server is registered at once, without waiting for the watcher of .lsp4ij",
                projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(created.getId()));
        assertNull("the IDE doesn't have it", LanguageServersRegistry.getInstance().getServerDefinition(created.getId()));
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        var model = new LanguageServerFolderReader().read(folder);
        assertEquals(created.getId(), model.id());
        assertEquals("Shared server", model.name());
        assertEquals("shared-server --stdio", model.command());
    }

    public void testOkWithThisProjectWritesTheMappingsOfTheDialog() throws Exception {
        var template = new LanguageServerTemplate();
        template.setName("Mapped server");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, "shared-server --stdio"));
        template.setTransport(UserDefinedTransport.STDIO);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.mapped"),
                null));
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template);
        dialog.getStoreChoice().getProjectButton().doClick();

        dialog.doOKAction();

        assertEquals(DialogWrapper.OK_EXIT_CODE, dialog.getExitCode());
        var created = dialog.getCreatedDefinition();
        assertInstanceOf(created, ProjectUserDefinedLanguageServerDefinition.class);
        var projectServer = (ProjectUserDefinedLanguageServerDefinition) created;
        projectServers.add(projectServer);
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        assertEquals("the folder has the mappings of the dialog", mappings("*.mapped"),
                new LanguageServerFolderReader().read(folder).mappings());
    }

    public void testOkWithThisProjectWritesTheValuesOfTheTemplateWithTheirMacros() throws Exception {
        // As the installer of jdt-ls and the initialization options of Vue, which name what they install into the home
        String installer = """
                {
                  "id": "macros-server",
                  "properties": {
                    "serverDist": "$USER_HOME$/.lsp4ij/lsp/macros-server"
                  }
                }""";
        String initializationOptions = """
                {
                  "typescript": {
                    "tsdk": "$USER_HOME$/.lsp4ij/lsp/macros-server/node_modules/typescript/lib"
                  }
                }""";
        var template = new LanguageServerTemplate();
        template.setId("macros-server");
        template.setName("Macros server");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY,
                "\"$USER_HOME$/.lsp4ij/lsp/macros-server/bin/server\" --stdio"));
        template.setTransport(UserDefinedTransport.STDIO);
        template.setInstallerConfiguration(installer);
        template.setInitializationOptions(initializationOptions);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.macros"),
                null));
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template);
        dialog.getStoreChoice().getProjectButton().doClick();

        dialog.doOKAction();

        assertEquals(DialogWrapper.OK_EXIT_CODE, dialog.getExitCode());
        var created = dialog.getCreatedDefinition();
        assertInstanceOf(created, ProjectUserDefinedLanguageServerDefinition.class);
        var projectServer = (ProjectUserDefinedLanguageServerDefinition) created;
        projectServers.add(projectServer);
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        Path folder = projectServer.getFolder();
        for (var file : Map.of(ServerTemplate.INSTALLER_FILE_NAME, installer,
                LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME, initializationOptions).entrySet()) {
            var written = JsonParser.parseString(Files.readString(folder.resolve(file.getKey())));
            assertEquals(file.getKey() + " has the values of the template, with their macros",
                    JsonParser.parseString(file.getValue()), written);
            assertEquals("as base/" + file.getKey() + " has them",
                    JsonParser.parseString(Files.readString(folder.resolve("base").resolve(file.getKey()))), written);
        }
    }

    public void testOkWhoseLanguageServerAListenerCancelledClosesTheDialogWithIt() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                if (cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }
        };
        servers.addLanguageServerDefinitionListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(cancels));
        var dialog = dialog("Shared server");
        dialog.getStoreChoice().getProjectButton().doClick();

        assertThrows(ProcessCanceledException.class, dialog::doOKAction);

        assertFalse("the listener cancelled", cancelling.get());
        var created = dialog.getCreatedDefinition();
        assertInstanceOf(created, ProjectUserDefinedLanguageServerDefinition.class);
        projectServers.add((ProjectUserDefinedLanguageServerDefinition) created);
        assertSame("the language server stays registered", created, servers.getServerDefinition(created.getId()));
        assertEquals("the dialog closes, as another OK would create another one", DialogWrapper.OK_EXIT_CODE,
                dialog.getExitCode());
    }

    public void testANameWhichAFolderHasGetsAFolderOfItsOwn() throws Exception {
        Files.createDirectories(folder(getProject(), "Shared server"));
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder(getProject(), "Shared server"));
        var dialog = dialog("Shared server");
        dialog.getStoreChoice().getProjectButton().doClick();
        assertEquals(LanguageServerBundle.message("new.server.dialog.store.in.project.hint",
                ".lsp4ij/lsp/Shared server (2)"), dialog.getStoreChoice().getHint().getText());

        dialog.doOKAction();

        var created = (ProjectUserDefinedLanguageServerDefinition) dialog.getCreatedDefinition();
        assertNotNull(created);
        projectServers.add(created);
        assertEquals(folder(getProject(), "Shared server (2)"), created.getFolder());
        assertEquals("Shared server", created.getDisplayName());
    }

    public void testThisProjectIsUnavailableInAProjectWhichIsntTrusted() {
        try (var ignored = ProjectServerTestSupport.distrust(getProject())) {
            assertFalse(TrustedProjects.isProjectTrusted(getProject()));
            var dialog = dialog("Shared server");
            try {
                var button = dialog.getStoreChoice().getProjectButton();
                assertFalse(button.isEnabled());
                assertEquals(LanguageServerBundle.message("new.server.dialog.store.in.project.untrusted"),
                        button.getToolTipText());
                button.setSelected(true);
                assertFalse("a disabled choice stores nothing in the project",
                        dialog.getStoreChoice().isProjectChosen());
            } finally {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
        }
    }

    public void testAProjectNoLongerTrustedAtOkKeepsTheDialogOpen() {
        var dialog = dialog("Shared server");
        dialog.getStoreChoice().getProjectButton().doClick();
        try (var ignored = ProjectServerTestSupport.distrust(getProject())) {
            dialog.doOKAction();

            assertFalse("the dialog stays open", dialog.isDisposed());
            assertNull(dialog.getCreatedDefinition());
            assertTrue(ProjectLanguageServers.getInstance(getProject()).getServerDefinitions().isEmpty());
            assertFalse(Files.exists(folder(getProject(), "Shared server")));
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testThisProjectIsUnavailableInTheDefaultProject() {
        var choice = new ServerStoreChoice(ProjectManager.getInstance().getDefaultProject(), true);
        assertFalse(choice.getProjectButton().isEnabled());
        assertEquals(LanguageServerBundle.message("new.server.dialog.store.in.project.unavailable"),
                choice.getProjectButton().getToolTipText());
        assertFalse(ServerStoreChoice.canStoreIn(ProjectManager.getInstance().getDefaultProject()));
        assertFalse(ServerStoreChoice.canStoreIn(null));
    }

    public void testAFolderWhichCantBeWrittenKeepsTheDialogOpenWithWhy() throws Exception {
        // A file where the folder of the language servers would be
        Path lsp = folder(getProject(), "x").getParent();
        Files.createDirectories(lsp.getParent());
        Files.writeString(lsp, "not a folder");
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(lsp);
        var dialog = dialog("Shared server");
        try {
            dialog.getStoreChoice().getProjectButton().doClick();

            dialog.doOKAction();

            assertFalse("the dialog stays open, with what the user typed", dialog.isDisposed());
            assertNull(dialog.getCreatedDefinition());
            assertTrue(ProjectLanguageServers.getInstance(getProject()).getServerDefinitions().isEmpty());
            // What the validation of the fields, which runs as the dialog shows, tells below them
            String failure = storeFailureOf(dialog);
            assertNotNull("the validation of the fields tells why, rather than replace it", failure);
            assertTrue(failure, failure.startsWith(LanguageServerBundle.message(
                    "new.server.dialog.store.in.project.failed", "")));
            // The path in the message of the IO error, with the separators of the platform or with /
            assertTrue("with the folder which couldn't be created: " + failure,
                    FileUtil.toSystemIndependentName(failure).contains(FileUtil.toSystemIndependentName(lsp.toString())));
            assertTrue("OK tries again", dialog.doValidateAll().stream().allMatch(problem -> problem.okEnabled));

            UIUtil.uiTraverser(dialog.getStoreChoice().getComponent()).filter(JRadioButton.class)
                    .filter(button -> LanguageServerBundle.message("new.server.dialog.store.in.ide").equals(button.getText()))
                    .first()
                    .doClick();
            assertNull("the failure goes once the user changes the choice", storeFailureOf(dialog));
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            FileUtil.delete(lsp.toFile());
        }
    }

    public void testTheValuesOfTheInputsOfALanguageServerOfTheProjectStayOnThisMachine() throws Exception {
        var dialog = dialog("Shared server");
        var template = new LanguageServerTemplate();
        template.setName("Shared server");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, "${input:javahome}/bin/java -jar server.jar"));
        template.setInputs(List.of(new UserDefinedInput("javahome", "Path to the JDK", false, false)));
        dialog.loadFromTemplate(template);
        var inputs = UIUtil.findComponentOfType((JComponent) top(dialog), InputsTablePanel.class);
        assertNotNull(inputs);
        inputs.getTable().setValueAt("/opt/jdk-21", 0, 1);
        dialog.getStoreChoice().getProjectButton().doClick();

        dialog.doOKAction();

        var projectServer = (ProjectUserDefinedLanguageServerDefinition) dialog.getCreatedDefinition();
        assertNotNull(projectServer);
        projectServers.add(projectServer);
        assertEquals("the language server starts with the values of its inputs", Map.of("javahome", "/opt/jdk-21"),
                projectServer.getInputValues());
        assertEquals("which stay on this machine", Map.of("javahome", "/opt/jdk-21"),
                projectServer.getStore().localValuesOf(projectServer).getInputValues(projectServer.getId()));
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
        for (var file : List.of(ServerTemplate.TEMPLATE_FILE_NAME, "settings.json")) {
            Path path = projectServer.getFolder().resolve(file);
            assertFalse("the folder, which the project shares, doesn't have them: " + file,
                    Files.exists(path) && Files.readString(path).contains("/opt/jdk-21"));
        }
    }

    public void testTheEnvironmentOfALanguageServerStoredInTheProjectStaysOnThisMachine() throws Exception {
        var dialog = dialog("Shared server");
        dialog.getStoreChoice().getProjectButton().doClick();
        var environment = UIUtil.findComponentOfType((JComponent) top(dialog), EnvironmentVariablesComponent.class);
        assertNotNull(environment);
        environment.setEnvData(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false));
        assertTrue("nothing is lost, which the dialog would warn of", dialog.doValidateAll().stream()
                .noneMatch(problem -> problem.message != null && problem.message.contains("environment")));

        dialog.doOKAction();

        var created = (ProjectUserDefinedLanguageServerDefinition) dialog.getCreatedDefinition();
        assertNotNull(created);
        projectServers.add(created);
        assertEquals(Map.of("TOKEN", "secret"), created.getUserEnvironmentVariables());
        assertFalse(created.isIncludeSystemEnvironmentVariables());
        try (var files = Files.walk(created.getFolder())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(file + " has the environment of this machine", Files.readString(file).contains("TOKEN"));
            }
        }
    }

    public void testTheHintShowsTheFoldersAsTheProjectWasChosenAndOkTakesAFolderWhichIsFreeThen() throws Exception {
        var dialog = dialog("Shared server");
        dialog.getStoreChoice().getProjectButton().doClick();
        String hint = LanguageServerBundle.message("new.server.dialog.store.in.project.hint",
                ".lsp4ij/lsp/Shared server");
        assertEquals(hint, dialog.getStoreChoice().getHint().getText());
        // Created by another process, as a pull, while the dialog shows
        Files.createDirectories(folder(getProject(), "Shared server"));
        // Typed again: the hint doesn't list the disk at each key
        dialog.getStoreChoice().setName("Shared server");
        assertEquals(hint, dialog.getStoreChoice().getHint().getText());

        dialog.doOKAction();

        var created = (ProjectUserDefinedLanguageServerDefinition) dialog.getCreatedDefinition();
        assertNotNull(created);
        projectServers.add(created);
        assertEquals("OK lists the folders again", folder(getProject(), "Shared server (2)"), created.getFolder());
    }

    /**
     * Returns why the last OK couldn't store the language server in the project, as the validation of the fields of the
     * given dialog tells it, or null if it doesn't.
     */
    private static @Nullable String storeFailureOf(@NotNull NewLanguageServerDialog dialog) {
        String prefix = LanguageServerBundle.message("new.server.dialog.store.in.project.failed", "");
        return dialog.doValidateAll().stream()
                .map(problem -> problem.message)
                .filter(message -> message != null && message.startsWith(prefix))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the top of the dialog's form: the topmost parent of its server name field, without a window.
     */
    private static @NotNull Component top(@NotNull NewLanguageServerDialog dialog) {
        Component top = dialog.getPreferredFocusedComponent();
        assertNotNull(top);
        while (top.getParent() != null) {
            top = top.getParent();
        }
        return top;
    }

    private @NotNull NewLanguageServerDialog dialog(@NotNull String name) {
        var template = new LanguageServerTemplate();
        template.setName(name);
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, "shared-server --stdio"));
        template.setTransport(UserDefinedTransport.STDIO);
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template);
        return dialog;
    }

    public void testOkWithThisProjectAsksWhetherToShareTheNameOfTheProgram() {
        var program = SystemProgram.get();
        var template = new LanguageServerTemplate();
        template.setName("System server");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, program.path() + " --stdio"));
        template.setTransport(UserDefinedTransport.STDIO);
        var dialog = new NewLanguageServerDialog(getProject());
        dialog.loadFromTemplate(template);
        dialog.getStoreChoice().getProjectButton().doClick();
        var environment = UIUtil.findComponentOfType((JComponent) top(dialog), EnvironmentVariablesComponent.class);
        assertNotNull(environment);
        environment.setEnvData(program.environment());
        try {
            TestDialogManager.setTestDialog(message -> Messages.CANCEL);
            dialog.doOKAction();
            assertNull("nothing is stored", dialog.getCreatedDefinition());
            assertFalse("the dialog stays open", dialog.isOK());
            assertFalse(Files.exists(folder(getProject(), "System server")));

            TestDialogManager.setTestDialog(message -> Messages.YES);
            dialog.doOKAction();
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
        }

        var created = (ProjectUserDefinedLanguageServerDefinition) dialog.getCreatedDefinition();
        assertNotNull(created);
        projectServers.add(created);
        assertEquals(program.name() + " --stdio", created.getModel().command());
    }
}
