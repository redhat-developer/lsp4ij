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
package com.redhat.devtools.lsp4ij.console;

import com.google.gson.JsonParser;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.redhat.devtools.lsp4ij.console.actions.ApplyLanguageServerSettingsAction;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.LanguageServerFolderReader;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers.WriteResult;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;

/**
 * The detail of a language server which the project shares in {@code .lsp4ij/lsp/} (#2588), in the LSP Consoles, hears
 * of the changes of its own configurations, and not of those of the language server of the IDE with the same id, which
 * it hides: those would reload it, and lose the edits which aren't applied yet. An Apply which can't write the folder
 * keeps them too, and says why.
 */
public class LSPConsoleProjectServerDetailTest extends ProjectLanguageServersTestCase {

    public void testAChangeOfTheConfigurationOfTheIdeServerWhichItHidesKeepsTheEditsOfTheDetail() {
        String serverId = UUID.randomUUID().toString();
        addIdeServer(serverId, "IDE server");
        var projectServer = registerProjectServer(serverId);
        var globalSettings = GlobalLanguageServerSettings.getInstance();
        List<String> globalChanges = new CopyOnWriteArrayList<>();
        LanguageServerSettingsListener recorder = event -> globalChanges.add(event.languageServerId());
        globalSettings.addSettingsListener(recorder);
        var panel = new LSPConsoleToolWindowPanel(getProject());
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The LSP Consoles must show the project server",
                    () -> explorer.findNodeForServer(projectServer) != null, IN_MEMORY_TIMEOUT_SECONDS);
            var detail = panel.getDetailView(explorer.findNodeForServer(projectServer));
            assertNotNull(detail);
            assertEquals("project-server", detail.getCommandLine());
            detail.setCommandLine("project-server --edited");

            // As an Apply of the configuration of the IDE server in another project
            var settings = new GlobalLanguageServerSettings.LanguageServerDefinitionSettings();
            settings.setConfigurationContent("{\"ide\": true}");
            globalSettings.updateSettings(serverId, settings, true);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertEquals("the configuration of the IDE server must change", List.of(serverId), globalChanges);
            assertEquals("project-server --edited", detail.getCommandLine());
            assertTrue(detail.isModified());

            // A change of its own configurations reloads it
            var withConfiguration = projectServer.getModel().toBuilder().configuration("{\"project\": true}").build();
            assertEquals(WriteResult.WRITTEN, ProjectLanguageServers.getInstance(getProject())
                    .write(projectServer, withConfiguration));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertEquals("project-server", detail.getCommandLine());
            assertEquals("{\"project\": true}", detail.getConfigurationContent());
        } finally {
            Disposer.dispose(panel);
            globalSettings.removeSettingsListener(recorder);
            globalSettings.getState().myState.remove(serverId);
        }
    }

    public void testAnApplyOfTheDetailWhichCantWriteTheFolderKeepsItsEditsAndSaysWhy() throws Exception {
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, ProjectLanguageServers.getInstance(getProject())
                .write(projectServer, projectServer.getModel()));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        List<String> errors = new CopyOnWriteArrayList<>();
        var previousDialog = TestDialogManager.setTestDialog(message -> {
            errors.add(message);
            return Messages.OK;
        });
        var panel = new LSPConsoleToolWindowPanel(getProject());
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The LSP Consoles must show the project server",
                    () -> explorer.findNodeForServer(projectServer) != null, IN_MEMORY_TIMEOUT_SECONDS);
            var detail = panel.getDetailView(explorer.findNodeForServer(projectServer));
            assertNotNull(detail);
            detail.setCommandLine("project-server --edited");
            // A new settings.json, which the folder can't take while it is read-only, and whose configuration goes
            // back to that of the folder then, which the detail hears of
            detail.setConfigurationContent("{\"new\": true}");

            WriteAction.run(() -> folder.setWritable(false));
            try {
                apply(detail);
            } finally {
                WriteAction.run(() -> folder.setWritable(true));
            }
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertSize(1, errors);
            assertTrue(errors.get(0), errors.get(0).contains(projectServer.getFolder().toString()));
            assertEquals("project-server --edited", detail.getCommandLine());
            assertEquals("{\"new\": true}", detail.getConfigurationContent());
            assertEquals("nothing is written", "project-server", projectServer.getCommandLine());
            assertFalse(Files.exists(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));

            apply(detail);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertSize(1, errors);
            assertEquals("project-server --edited", new LanguageServerFolderReader().read(folder).command());
            assertEquals(JsonParser.parseString("{\"new\": true}"),
                    JsonParser.parseString(Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME))));
            assertEquals("project-server --edited", detail.getCommandLine());
            assertFalse(detail.isModified());
        } finally {
            Disposer.dispose(panel);
            TestDialogManager.setTestDialog(previousDialog);
        }
    }

    public void testAnInstallerOfTheLanguageServerKeepsTheEditsOfTheDetail() throws Exception {
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, ProjectLanguageServers.getInstance(getProject())
                .write(projectServer, projectServer.getModel()));
        var panel = new LSPConsoleToolWindowPanel(getProject());
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The LSP Consoles must show the project server",
                    () -> explorer.findNodeForServer(projectServer) != null, IN_MEMORY_TIMEOUT_SECONDS);
            var detail = panel.getDetailView(explorer.findNodeForServer(projectServer));
            assertNotNull(detail);
            assertEquals("{\"shared\": 1}", detail.getConfigurationContent());
            detail.setConfigurationContent("{\"edited\": true}");

            // As an installer which runs from the Installer tab of the detail, which writes its command to the folder
            new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");
            ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                    FolderRevision.Format.LANGUAGE_SERVER);
            // Once the detail has handled the events of the installer, which it does later on the event dispatch
            // thread, after a write action which may hold them
            var handled = new AtomicBoolean();
            ApplicationManager.getApplication().invokeLater(() -> handled.set(true));
            PlatformTestUtil.waitWithEventsDispatching("the detail must handle the events of the installer",
                    handled::get, IN_MEMORY_TIMEOUT_SECONDS);

            assertEquals("the detail takes the command of the installer", "installed-server", detail.getCommandLine());
            assertEquals("and keeps its edit, rather than being reset", "{\"edited\": true}",
                    detail.getConfigurationContent());
            assertTrue(detail.isModified());
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testARenameFromTheSettingsStaysOverAnApplyOfTheDetail() throws Exception {
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var servers = ProjectLanguageServers.getInstance(getProject());
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        var panel = new LSPConsoleToolWindowPanel(getProject());
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The LSP Consoles must show the project server",
                    () -> explorer.findNodeForServer(projectServer) != null, IN_MEMORY_TIMEOUT_SECONDS);
            var detail = panel.getDetailView(explorer.findNodeForServer(projectServer));
            assertNotNull(detail);

            // As an Apply of the Settings, which renamed the language server
            assertEquals(WriteResult.WRITTEN, servers.write(projectServer,
                    projectServer.getModel().toBuilder().name("Renamed server").build()));
            ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
            assertEquals("Renamed server", projectServer.getDisplayName());
            assertFalse("the detail, which has no name field, has no edit", detail.isModified());
            detail.setCommandLine("project-server --edited");
            apply(detail);
            ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

            ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                    FolderRevision.Format.LANGUAGE_SERVER);
            VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
            assertNotNull(folder);
            var written = new LanguageServerFolderReader().read(folder);
            assertEquals("the Apply of the detail keeps the name which the Settings gave", "Renamed server",
                    written.name());
            assertEquals("project-server --edited", written.command());
        } finally {
            Disposer.dispose(panel);
        }
    }

    /**
     * Applies the given detail through the action of its toolbar, which shows the error of an Apply which fails.
     */
    private void apply(@NotNull LanguageServerView detail) {
        var action = new ApplyLanguageServerSettingsAction(detail);
        action.actionPerformed(TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(getProject())));
    }
}
