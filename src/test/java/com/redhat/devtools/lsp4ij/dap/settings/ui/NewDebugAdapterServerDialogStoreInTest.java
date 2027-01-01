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

import com.google.gson.JsonParser;
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderReader;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdaptersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.SystemProgram;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import javax.swing.JComponent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.Component;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tests the choice of the New Debug Adapter Server dialog to store the debug adapter in the project, which shares it in
 * {@code .lsp4ij/dap} (G19 of #2588), as the New Language Server dialog does for a language server.
 */
public class NewDebugAdapterServerDialogStoreInTest extends ProjectDebugAdaptersTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testTheDebugAdapterIsStoredInTheIdeByDefault() {
        var dialog = dialog();
        assertFalse(dialog.getStoreChoice().isProjectChosen());

        dialog.doOKAction();

        var created = dialog.getCreatedServer();
        assertNotNull(created);
        try {
            assertFalse(created instanceof ProjectUserDefinedDebugAdapterServerDefinition);
            assertSame(created, DebugAdapterManager.getInstance().getDebugAdapterServerById(created.getId()));
            assertFalse("nothing is written to the project",
                    Files.exists(Path.of(getProject().getBasePath(), ".lsp4ij")));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(created);
        }
    }

    public void testOkWithThisProjectWritesTheFolderAndRegistersTheDebugAdapter() throws Exception {
        var dialog = dialog();
        dialog.getStoreChoice().getProjectButton().doClick();
        assertTrue(dialog.getStoreChoice().isProjectChosen());
        assertEquals("the hint shows the folder which the debug adapter gets",
                LanguageServerBundle.message("new.server.dialog.store.in.project.hint", ".lsp4ij/dap/Go - Delve"),
                dialog.getStoreChoice().getHint().getText());

        dialog.doOKAction();

        assertEquals(DialogWrapper.OK_EXIT_CODE, dialog.getExitCode());
        var created = dialog.getCreatedServer();
        assertInstanceOf(created, ProjectUserDefinedDebugAdapterServerDefinition.class);
        var projectAdapter = (ProjectUserDefinedDebugAdapterServerDefinition) created;
        projectAdapters.add(projectAdapter);
        assertEquals(folder(getProject(), "Go - Delve"), projectAdapter.getFolder());
        assertSame("the debug adapter is registered at once, without waiting for the watcher of .lsp4ij",
                projectAdapter, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(created.getId()));
        assertNull("the IDE doesn't have it",
                DebugAdapterManager.getInstance().getDebugAdapterServerById(created.getId()));
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectAdapter.getFolder());
        assertNotNull(folder);
        var model = new DebugAdapterFolderReader().read(folder);
        assertEquals(created.getId(), model.id());
        assertEquals("Go - Delve", model.name());
        assertEquals("go-delve", model.templateId());
        assertFalse(model.launchConfigurations().isEmpty());
        assertEquals("the debug configurations have the names of their files as their ids, as when they are loaded",
                model.launchConfigurations().stream().map(LaunchConfiguration::getId).toList(),
                projectAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
    }

    public void testTheEnvironmentOfADebugAdapterStoredInTheProjectStaysOnThisMachine() throws Exception {
        var dialog = dialog();
        dialog.getStoreChoice().getProjectButton().doClick();
        var environment = UIUtil.findComponentOfType((JComponent) top(dialog), EnvironmentVariablesComponent.class);
        assertNotNull(environment);
        environment.setEnvData(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false));
        assertTrue("nothing is lost, which the dialog would warn of (#2815)", dialog.doValidateAll().stream()
                .noneMatch(problem -> problem.message != null && problem.message.contains("environment")));

        dialog.doOKAction();

        assertEquals(DialogWrapper.OK_EXIT_CODE, dialog.getExitCode());
        var created = (ProjectUserDefinedDebugAdapterServerDefinition) dialog.getCreatedServer();
        assertNotNull(created);
        projectAdapters.add(created);
        assertEquals(Map.of("TOKEN", "secret"), created.getUserEnvironmentVariables());
        assertFalse(created.isIncludeSystemEnvironmentVariables());
        try (var files = Files.walk(created.getFolder())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(file + " has the environment of this machine", Files.readString(file).contains("TOKEN"));
            }
        }
    }

    /**
     * Returns the window of the given dialog, which has its fields.
     */
    private static @NotNull Component top(@NotNull NewDebugAdapterServerDialog dialog) {
        Component top = dialog.getPreferredFocusedComponent();
        assertNotNull(top);
        while (top.getParent() != null) {
            top = top.getParent();
        }
        return top;
    }

    public void testOkWithThisProjectWritesTheInstallerOfTheTemplateWithItsMacros() throws Exception {
        // The installer of CodeLLDB installs into the user's home
        DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById("codelldb");
        assertNotNull(template);
        assertTrue(template.getInstallerConfiguration(), template.getInstallerConfiguration().contains("$USER_HOME$"));
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template);
        dialog.getStoreChoice().getProjectButton().doClick();

        dialog.doOKAction();

        assertEquals(DialogWrapper.OK_EXIT_CODE, dialog.getExitCode());
        var created = dialog.getCreatedServer();
        assertInstanceOf(created, ProjectUserDefinedDebugAdapterServerDefinition.class);
        var projectAdapter = (ProjectUserDefinedDebugAdapterServerDefinition) created;
        projectAdapters.add(projectAdapter);
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        Path folder = projectAdapter.getFolder();
        var installer = JsonParser.parseString(Files.readString(folder.resolve(ServerTemplate.INSTALLER_FILE_NAME)));
        assertEquals("installer.json has the installer of the template, with its macros",
                JsonParser.parseString(template.getInstallerConfiguration()), installer);
        assertEquals("as base/installer.json has it", JsonParser.parseString(Files.readString(
                folder.resolve("base").resolve(ServerTemplate.INSTALLER_FILE_NAME))), installer);
    }

    public void testOkWhoseDebugAdapterAListenerCancelledClosesTheDialogWithIt() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
                if (cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
            }
        };
        adapters.addDebugAdapterServerListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> adapters.removeDebugAdapterServerListener(cancels));
        var dialog = dialog();
        dialog.getStoreChoice().getProjectButton().doClick();

        assertThrows(ProcessCanceledException.class, dialog::doOKAction);

        assertFalse("the listener cancelled", cancelling.get());
        var created = dialog.getCreatedServer();
        assertInstanceOf(created, ProjectUserDefinedDebugAdapterServerDefinition.class);
        projectAdapters.add((ProjectUserDefinedDebugAdapterServerDefinition) created);
        assertSame("the debug adapter stays registered", created, adapters.getDebugAdapterServer(created.getId()));
        assertEquals("the dialog closes, as another OK would create another one", DialogWrapper.OK_EXIT_CODE,
                dialog.getExitCode());
    }

    public void testThisProjectIsUnavailableInAProjectWhichIsntTrusted() {
        try (var ignored = ProjectServerTestSupport.distrust(getProject())) {
            var dialog = dialog();
            try {
                var button = dialog.getStoreChoice().getProjectButton();
                assertFalse(button.isEnabled());
                assertEquals(LanguageServerBundle.message("new.server.dialog.store.in.project.untrusted"),
                        button.getToolTipText());
            } finally {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
        }
    }

    public void testAFolderWhichCantBeWrittenKeepsTheDialogOpenWithWhy() throws Exception {
        // A file where the folder of the debug adapters would be
        Path dap = folder(getProject(), "x").getParent();
        Files.createDirectories(dap.getParent());
        Files.writeString(dap, "not a folder");
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dap);
        var dialog = dialog();
        try {
            dialog.getStoreChoice().getProjectButton().doClick();

            dialog.doOKAction();

            assertFalse("the dialog stays open, with what the user typed", dialog.isDisposed());
            assertNull(dialog.getCreatedServer());
            assertTrue(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServers().isEmpty());
            // What the validation of the fields, which runs as the dialog shows, tells below them
            String failure = storeFailureOf(dialog);
            assertNotNull("the validation of the fields tells why, rather than replace it", failure);
            // The path in the message of the IO error, with the separators of the platform or with /
            assertTrue("with the folder which couldn't be created: " + failure,
                    FileUtil.toSystemIndependentName(failure).contains(FileUtil.toSystemIndependentName(dap.toString())));
            assertFalse("not that the project isn't trusted: " + failure, failure.contains(
                    LanguageServerBundle.message("new.server.dialog.store.in.project.untrusted")));
            assertTrue("OK tries again", dialog.doValidateAll().stream().allMatch(problem -> problem.okEnabled));
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            FileUtil.delete(dap.toFile());
        }
    }

    public void testThisProjectWhichCantTakeTheDebugAdapterAtOkTellsWhy() throws Exception {
        Files.createDirectories(folder(getProject(), "x").getParent());
        List<String> shown = new ArrayList<>();
        DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById("go-delve");
        assertNotNull(template);
        var dialog = new NewDebugAdapterServerDialog(getProject()) {
            @Override
            protected void setErrorText(@Nullable String text) {
                shown.add(text);
                super.setErrorText(text);
            }
        };
        dialog.loadFromTemplate(template);
        try {
            dialog.getStoreChoice().getProjectButton().doClick();
            assertTrue(dialog.getStoreChoice().isProjectChosen());
            // Distrusted while the dialog shows, and trusted again from the banner of the IDE, which LSP4IJ doesn't
            // hear of: its debug adapters wait to be loaded
            try (var ignored = ProjectServerTestSupport.distrustAndLoad(getProject())) {
                TrustedProjects.setProjectTrusted(Path.of(getProject().getBasePath()), true);

                dialog.doOKAction();

                assertFalse("the dialog stays open", dialog.isDisposed());
                assertNull(dialog.getCreatedServer());
                String waiting = LanguageServerBundle.message("new.server.dialog.store.in.project.not.loaded");
                assertEquals("the dialog tells why, which isn't that the project isn't trusted", List.of(waiting),
                        shown);
                assertTrue("as its validation does", dialog.doValidateAll().stream()
                        .anyMatch(problem -> waiting.equals(problem.message)));
            }
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    /**
     * Returns why the last OK couldn't store the debug adapter in the project, as the validation of the fields of the
     * given dialog tells it, or null if it doesn't.
     */
    private static @Nullable String storeFailureOf(@NotNull NewDebugAdapterServerDialog dialog) {
        String prefix = LanguageServerBundle.message("new.server.dialog.store.in.project.failed", "");
        return dialog.doValidateAll().stream()
                .map(problem -> problem.message)
                .filter(message -> message != null && message.startsWith(prefix))
                .findFirst()
                .orElse(null);
    }

    private @NotNull NewDebugAdapterServerDialog dialog() {
        DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById("go-delve");
        assertNotNull(template);
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template);
        return dialog;
    }

    public void testOkWithThisProjectAsksWhetherToShareTheNameOfTheProgram() {
        var program = SystemProgram.get();
        var template = new DAPTemplate();
        template.setName("System server");
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, program.path() + " --stdio"));
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template);
        dialog.getStoreChoice().getProjectButton().doClick();
        var environment = UIUtil.findComponentOfType((JComponent) top(dialog), EnvironmentVariablesComponent.class);
        assertNotNull(environment);
        environment.setEnvData(program.environment());
        try {
            TestDialogManager.setTestDialog(message -> Messages.CANCEL);
            dialog.doOKAction();
            assertNull("nothing is stored", dialog.getCreatedServer());
            assertFalse("the dialog stays open", dialog.isOK());
            assertFalse(Files.exists(folder(getProject(), "System server")));

            TestDialogManager.setTestDialog(message -> Messages.YES);
            dialog.doOKAction();
        } finally {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
        }

        var created = (ProjectUserDefinedDebugAdapterServerDefinition) dialog.getCreatedServer();
        assertNotNull(created);
        projectAdapters.add(created);
        assertEquals(program.name() + " --stdio", created.getModel().command());
    }
}
