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
import com.google.gson.JsonPrimitive;
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.icons.AllIcons;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileOperationsHandler;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBList;
import com.intellij.util.ThrowableConsumer;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPFragmentedEditorFixture;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerView;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialogs;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderReader;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.FolderWriteFailure;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterModel;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdaptersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ServerGroupConfigurable;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JRadioButton;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Tests the list of the Debug Adapter Protocol settings with the debug adapters which the project shares in
 * {@code .lsp4ij/dap}: its groups (G20 of #2588), the pages which take a pull and the command of an installer where
 * they weren't edited, the actions which move and copy a debug adapter between the IDE and the project, and remove one
 * of the project (G21), and the banner of a project which isn't trusted.
 */
public class DebugAdapterListProjectGroupsTest extends ProjectDebugAdaptersTestCase {

    private static final String LAUNCH_FILE = "launch.json";
    private static final String ATTACH_FILE = "attach.json";

    private DebugAdapterServerListConfigurable configurable;
    private List<AnAction> popupActions;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestDialogManager.setTestDialog(TestDialog.OK);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            if (configurable != null) {
                configurable.disposeUIResources();
            }
            // The reads of the loads which the tests started, which would outlive the project otherwise
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheListStaysFlatWithoutDebugAdaptersOfTheProject() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        openSettings();

        assertFalse("no group without .lsp4ij/dap", hasGroups());
        assertSame(root(), nodeOf(ideAdapter).getParent());
        assertFalse(configurable.getUntrustedBanner().isVisible());
    }

    public void testTheListGroupsOnceTheProjectSharesADebugAdapter() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        String sharedId = UUID.randomUUID().toString();
        var shadowed = addIdeAdapter(sharedId, "Shadowed adapter");
        openSettings();
        assertFalse(hasGroups());

        var projectAdapter = create(sharedId, "Project adapter");

        assertTrue("the tree groups once the project shares a debug adapter", hasGroups());
        var projectGroup = group(ServerGroupConfigurable.Group.PROJECT);
        var ideGroup = group(ServerGroupConfigurable.Group.IDE);
        assertSame(projectGroup, root().getChildAt(0));
        assertSame(ideGroup, root().getChildAt(1));
        assertSame(projectGroup, nodeOf(projectAdapter).getParent());
        assertSame(ideGroup, nodeOf(ideAdapter).getParent());
        assertSame("a debug adapter of the IDE which the project replaces stays in its group", ideGroup,
                nodeOf(shadowed).getParent());
        assertEquals(LanguageServerBundle.message("language.servers.group.ide.shadowed"),
                nodeOf(shadowed).getLocationString());
        assertNull(nodeOf(ideAdapter).getLocationString());
        assertNull(nodeOf(projectAdapter).getLocationString());
    }

    public void testTheListGroupsWhenTheFolderOfTheDebugAdaptersExists() throws Exception {
        Files.createDirectories(Path.of(getProject().getBasePath(), ".lsp4ij", "dap"));
        openSettings();

        assertTrue(hasGroups());
        assertEquals(0, group(ServerGroupConfigurable.Group.PROJECT).getChildCount());
    }

    public void testAnEditOfAPageStaysWhenAnotherDebugAdapterIsAddedOrRemoved() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        openSettings();
        var view = openPage(ideAdapter);
        view.setCommandLine("ide-adapter --edited");
        assertTrue(configurable.isModified());

        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        ProjectDebugAdapters.getInstance(getProject()).unregister(projectAdapter);

        assertSame("the page of the debug adapter stays, with its edit", view, pageOf(ideAdapter).getView());
        assertEquals("ide-adapter --edited", view.getCommandLine());
        assertTrue(configurable.isModified());
        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectAdapter));
    }

    public void testAnEditOfAPageStaysWhenAnotherDebugAdapterIsImported() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        openSettings();
        var view = openPage(ideAdapter);
        view.setCommandLine("ide-adapter --edited");
        assertTrue(configurable.isModified());

        // As the dialog adds it, which the listener shows
        var imported = addIdeAdapter(UUID.randomUUID().toString(), "Imported adapter");
        configurable.onImportedServerConfirmed(imported);
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertSame("the page of the debug adapter stays, with its edit", view, pageOf(ideAdapter).getView());
        assertEquals("ide-adapter --edited", view.getCommandLine());
        assertTrue(configurable.isModified());
        assertSame("the imported debug adapter is selected", imported, configurable.getSelectedObject());
    }

    public void testImportOfTheToolbarProposesANameWhichNoDebugAdapterOfTheProjectHasAndSelectsTheCreatedOne()
            throws IOException {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        Path dir = Files.createTempDirectory("lsp4ij-dap-toolbar-import");
        try {
            // Named as the debug adapter of the project
            Files.writeString(dir.resolve(ServerTemplate.TEMPLATE_FILE_NAME), """
                    {"id": "toolbar-dap", "name": "%s", "launch": {"default": "toolbar-dap"}}"""
                    .formatted(projectAdapter.getDisplayName()));
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toAbsolutePath().toString());
            var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir);
            assertNotNull(folder);
            openSettings();
            var chosen = NewDebugAdapterServerDialogs.chooseFolder(folder, getTestRootDisposable());
            List<String> proposed = new ArrayList<>();
            var dialogs = NewDebugAdapterServerDialogs.confirmNextDialog(getTestRootDisposable(),
                    dialog -> proposed.add(NewDebugAdapterServerDialogs.getServerName(dialog)));

            perform(toolbarAction("debug.adapter.action.import"));
            ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

            assertEquals(1, chosen.size());
            assertEquals(1, dialogs.size());
            assertEquals(List.of(projectAdapter.getDisplayName() + " (2)"), proposed);
            var created = dialogs.get(0).getCreatedServer();
            assertNotNull(created);
            try {
                assertEquals(projectAdapter.getDisplayName() + " (2)", created.getDisplayName());
                assertSame("the imported debug adapter is selected", created, configurable.getSelectedObject());
            } finally {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(created);
            }
        } finally {
            FileUtil.delete(dir.toFile());
        }
    }

    public void testAPullShowsInTheOpenPageOfTheDebugAdapterWhereThePageWasntEdited() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");

        // A pull which changes the debug configuration
        Path launch = projectAdapter.getFolder().resolve(LAUNCH_FILE);
        var pulled = JsonParser.parseString(Files.readString(launch)).getAsJsonObject();
        pulled.addProperty("pulled", 1);
        Files.writeString(launch, pulled.toString());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertSame("the page stays", view, pageOf(projectAdapter).getView());
        assertTrue("the page shows the pull", contentOfTheLaunch(view.getLaunchConfigurations()).contains("pulled"));
        assertEquals("and keeps its edit", "project-adapter --edited", view.getCommandLine());
        configurable.apply();
        var read = read(projectAdapter);
        assertTrue("the Apply keeps the pull", contentOfTheLaunch(read.launchConfigurations()).contains("pulled"));
        assertEquals("project-adapter --edited", read.command());
    }

    public void testAPullOfAFieldWhichThePageEditedKeepsTheEditForTheUserToApplyAgain() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");

        // A pull which changes the command too
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var pulled = projectAdapter.getModel().toBuilder().command("project-adapter --pulled").build();
        assertEquals(ProjectDebugAdapters.WriteResult.WRITTEN, adapters.write(projectAdapter, pulled));
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertEquals("the page keeps its edit", "project-adapter --edited", view.getCommandLine());
        String failure = ProjectServerTestSupport.messageOfFailed(configurable::apply);
        assertTrue(failure, failure.contains(projectAdapter.getDisplayName()));
        assertEquals("the folder keeps the pull, which the user is told of", "project-adapter --pulled",
                read(projectAdapter).command());
        configurable.apply();
        assertEquals("the Apply after it writes the edit, as the user chose", "project-adapter --edited",
                read(projectAdapter).command());
    }

    public void testTheCommandOfAnInstallerShowsInTheOpenPageWhichDidntEditIt() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.setAttachPort("5005");

        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertEquals("the page shows the command of the installer", "installed-adapter", view.getCommandLine());
        assertEquals("and keeps its edit", "5005", view.getAttachPort());
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        configurable.apply();
        var read = read(projectAdapter);
        assertEquals("installed-adapter", read.command());
        assertEquals("5005", read.attachPort());
    }

    public void testTheCommandOfAnInstallerDoesntReplaceAnEditOfTheCommand() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");

        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);

        assertEquals("the page keeps its edit", "project-adapter --edited", view.getCommandLine());
        // The Apply tells the user that the folder changed, as the edit would replace the command of the installer
        String failure = ProjectServerTestSupport.messageOfFailed(configurable::apply);
        assertTrue(failure, failure.contains(projectAdapter.getDisplayName()));
        assertEquals("installed-adapter", read(projectAdapter).command());
        configurable.apply();
        assertEquals("the Apply after it writes the edit, as the user chose", "project-adapter --edited",
                read(projectAdapter).command());
    }

    public void testThePageOfADebugAdapterOfTheProjectTellsWhereItIsStoredAndWhatStaysOnThisMachine() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        openSettings();
        var view = openPage(projectAdapter);

        var link = UIUtil.uiTraverser(view.getComponent()).filter(ActionLink.class)
                .filter(candidate -> candidate.getText().startsWith(".lsp4ij/"))
                .first();
        assertNotNull("the page links its folder", link);
        assertEquals(".lsp4ij/dap/Project adapter", link.getText());
        assertNull("nothing is local yet", visibleHint(view));

        // A command which takes the port, which the folder, whose transport is the standard input and output for all
        // OSes, can't take: it stays on this machine
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --port ${port}");
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertEquals("installed-adapter --port ${port}", view.getCommandLine());
        assertEquals(StoredInRow.localValuesText(true, false, false), visibleHint(view));
        view.setAttachPort("5005");
        configurable.apply();
        var read = read(projectAdapter);
        assertEquals("the Apply doesn't write it to the folder, as the hint says", "project-adapter", read.command());
        assertSame(UserDefinedTransport.STDIO, read.transport());
        assertEquals("5005", read.attachPort());
        assertEquals(StoredInRow.localValuesText(true, false, false), visibleHint(view));
        // And its environment, which the page shows, and which the workspace of the project keeps (#2815)
        assertTrue("the page shows the environment variables of a debug adapter of the project",
                UIUtil.uiTraverser(view.getComponent()).filter(EnvironmentVariablesComponent.class)
                        .filter(Component::isVisible).isNotEmpty());
        view.setEnvData(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), true));
        configurable.apply();
        assertEquals(Map.of("TOKEN", "secret"), projectAdapter.getUserEnvironmentVariables());
        assertEquals(StoredInRow.localValuesText(true, false, true), visibleHint(view));
        try (var files = Files.walk(projectAdapter.getFolder())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(file + " has the environment of this machine", Files.readString(file).contains("TOKEN"));
            }
        }

        var ideView = openPage(ideAdapter);
        assertTrue("a debug adapter of the IDE is stored in the IDE",
                UIUtil.uiTraverser(ideView.getComponent()).filter(ActionLink.class)
                        .filter(candidate -> candidate.getText().startsWith(".lsp4ij/"))
                        .isEmpty());
    }

    public void testCopyToProjectKeepsTheIdAndTheDebugConfigurationsOfTheDebugAdapter() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Copied adapter");
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugConfigurationId("ide_launch");
        var otherRun = addRunConfiguration(otherProject, "Other run", serverId);
        otherRun.setDebugConfigurationId("ide_launch");
        openSettings();
        select(ideAdapter);

        perform(action("language.server.action.copy.to.project"));

        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId);
        assertNotNull("the project has a debug adapter of the same id", projectAdapter);
        projectAdapters.add(projectAdapter);
        assertSame("the other projects keep the debug adapter of the IDE", ideAdapter,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertEquals(folder(getProject(), "Copied adapter"), projectAdapter.getFolder());
        var read = read(projectAdapter);
        assertEquals(serverId, read.id());
        assertEquals("Copied adapter", read.name());
        assertEquals("ide-adapter", read.command());
        assertEquals(mappings(PATTERN), read.mappings());
        assertEquals(List.of("IDE launch"), read.launchConfigurations().stream().map(LaunchConfiguration::getName).toList());
        var selected = DAPRunConfigurationOptions.findDebugConfiguration(projectAdapter, DebugMode.LAUNCH,
                run.getDebugConfigurationId());
        assertNotNull("the run configuration of the project selects the copy of its debug configuration", selected);
        assertEquals("IDE launch", selected.getName());
        assertEquals("the run configuration of another project keeps its own", "ide_launch",
                otherRun.getDebugConfigurationId());
        assertSame("the copy is selected", projectAdapter, configurable.getSelectedObject());
        assertEquals(LanguageServerBundle.message("language.servers.group.ide.shadowed"),
                nodeOf(ideAdapter).getLocationString());
    }

    public void testMoveToProjectRemovesTheDebugAdapterOfTheIde() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Moved adapter");
        openSettings();
        select(ideAdapter);

        perform(action("language.server.action.move.to.project"));

        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        assertNull("the debug adapter of the IDE is gone",
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertEquals(serverId, read(projectAdapter).id());
        assertNull(MasterDetailsComponent.findNodeByObject(root(), ideAdapter));
    }

    public void testMoveToIdeKeepsTheIdAndTheDebugConfigurationsAndRemovesTheFolder() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        Path folder = projectAdapter.getFolder();
        String launchId = projectAdapter.getLaunchConfigurations().get(0).getId();
        var run = addRunConfiguration(getProject(), "Project run", serverId);
        run.setDebugConfigurationId(launchId);
        openSettings();
        select(projectAdapter);

        perform(action("language.server.action.move.to.ide"));

        assertNull("the project no longer has it",
                ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        var ideAdapter = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertInstanceOf(ideAdapter, UserDefinedDebugAdapterServerDefinition.class);
        try {
            assertFalse(ideAdapter instanceof ProjectUserDefinedDebugAdapterServerDefinition);
            assertEquals("Project adapter", ideAdapter.getDisplayName());
            assertEquals("project-adapter", ((UserDefinedDebugAdapterServerDefinition) ideAdapter).getCommandLine());
            assertEquals(mappings(PATTERN), ideAdapter.getMappingSettings());
            assertFalse("the folder is removed", Files.exists(folder));
            assertEquals(launchId, run.getDebugConfigurationId());
            var selected = DAPRunConfigurationOptions.findDebugConfiguration(ideAdapter, DebugMode.LAUNCH, launchId);
            assertNotNull("the run configuration still selects its debug configuration", selected);
            assertEquals("Project launch", selected.getName());
            assertSame("the debug adapter of the IDE is selected", ideAdapter, configurable.getSelectedObject());
            assertSame(group(ServerGroupConfigurable.Group.IDE), nodeOf(ideAdapter).getParent());
            // A write of LSP4IJ, which the watcher doesn't load again
            ProjectServerTestSupport.assertNoReload(getProject());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);
        }
    }

    public void testMoveToIdeReplacesTheDebugAdapterOfTheIdeOfItsIdOnceTheUserChoseTo() {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeAdapter(serverId, "Replaced adapter");
        var projectAdapter = create(serverId, "Project adapter");
        openSettings();
        select(projectAdapter);

        perform(action("language.server.action.move.to.ide"));

        var ideAdapter = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(ideAdapter);
        try {
            assertNotSame(replaced, ideAdapter);
            assertEquals("Project adapter", ideAdapter.getDisplayName());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);
        }
    }

    public void testMoveToIdeCancelledChangesNothing() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        openSettings();
        select(projectAdapter);
        TestDialogManager.setTestDialog(TestDialog.NO);

        perform(action("language.server.action.move.to.ide"));

        assertSame(projectAdapter, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertNull(DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertTrue(Files.exists(projectAdapter.getFolder()));
    }

    public void testRemoveDeletesTheFolderOfADebugAdapterOfTheProject() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        Path folder = projectAdapter.getFolder();
        openSettings();
        select(projectAdapter);

        perform(toolbarAction("debug.adapter.action.remove"));

        assertNull(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertFalse("the folder is removed", Files.exists(folder));
        assertNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder));
        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectAdapter));
        // A write of LSP4IJ, which the watcher doesn't load again
        ProjectServerTestSupport.assertNoReload(getProject());
    }

    public void testRemovingADebugAdapterOfTheIdeAsksFirst() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        openSettings();
        select(ideAdapter);
        List<String> asked = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return Messages.CANCEL;
        });

        perform(toolbarAction("debug.adapter.action.remove"));

        // As a language server of the IDE asks before it is deleted (#2765)
        assertEquals(List.of(DAPBundle.message("debug.adapter.action.remove.confirm.message", "IDE adapter")), asked);
        assertSame("cancelled, it stays", ideAdapter,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(ideAdapter.getId()));

        TestDialogManager.setTestDialog(TestDialog.OK);
        perform(toolbarAction("debug.adapter.action.remove"));

        assertNull(DebugAdapterManager.getInstance().getDebugAdapterServerById(ideAdapter.getId()));
    }

    public void testRemoveCancelledKeepsTheFolder() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        openSettings();
        select(projectAdapter);
        TestDialogManager.setTestDialog(TestDialog.NO);

        perform(toolbarAction("debug.adapter.action.remove"));

        assertSame(projectAdapter, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertTrue(Files.exists(projectAdapter.getFolder()));
    }

    public void testTheActionsApplyToTheDebugAdaptersOfTheirPlaceAndWaitForTheEditsOfThePage() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();

        select(ideAdapter);
        assertTrue(update(action("language.server.action.copy.to.project")).isEnabledAndVisible());
        assertTrue(update(action("language.server.action.move.to.project")).isEnabledAndVisible());
        assertFalse(update(action("language.server.action.move.to.ide")).isVisible());
        assertIconAndTooltip(action("language.server.action.copy.to.project"), AllIcons.Actions.Copy,
                DAPBundle.message("debug.adapter.action.copy.to.project.description"));
        assertIconAndTooltip(action("language.server.action.move.to.project"), AllIcons.Actions.MoveToButton,
                DAPBundle.message("debug.adapter.action.move.to.project.description"));
        select(projectAdapter);
        assertFalse(update(action("language.server.action.copy.to.project")).isVisible());
        assertTrue(update(action("language.server.action.move.to.ide")).isEnabledAndVisible());
        assertIconAndTooltip(action("language.server.action.move.to.ide"), AllIcons.Actions.MoveToButton,
                DAPBundle.message("debug.adapter.action.move.to.ide.description"));

        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        var presentation = update(action("language.server.action.move.to.ide"));
        assertTrue(presentation.isVisible());
        assertFalse("an edit of the page is applied first", presentation.isEnabled());
        assertIconAndTooltip(action("language.server.action.move.to.ide"), AllIcons.Actions.MoveToButton,
                LanguageServerBundle.message("language.server.action.apply.changes.first"));
    }

    /**
     * Checks that the given action has the given icon, and says in its tooltip, as in its description, what the given
     * text says: the tooltip is what the menu of the settings shows (#2864).
     */
    private static void assertIconAndTooltip(@NotNull AnAction action, @NotNull Icon icon, @NotNull String tooltip) {
        var presentation = update(action);
        assertSame(icon, presentation.getIcon());
        assertEquals(tooltip, presentation.getDescription());
        assertEquals(tooltip, presentation.getClientProperty(ActionUtil.TOOLTIP_TEXT));
    }

    public void testExportAndExportAllWaitForTheEditsOfThePages() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var export = toolbarAction("debug.adapter.action.export");
        var exportAll = actionIn(configurable.createActions(false),
                LanguageServerBundle.message("language.server.action.export.all"));

        configurable.getTree().clearSelection();
        assertFalse("nothing to export is selected", update(export).isEnabled());
        assertTrue(update(exportAll).isEnabled());
        select(ideAdapter);
        assertTrue(update(export).isEnabled());

        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        for (var action : List.of(export, exportAll)) {
            var presentation = update(action);
            assertFalse("an edit of the page is applied first", presentation.isEnabled());
            assertEquals(LanguageServerBundle.message("language.server.action.apply.changes.first"),
                    presentation.getDescription());
        }
        select(ideAdapter);
        assertTrue("an edit of another page doesn't keep the selected one from its export", update(export).isEnabled());
        assertFalse(update(exportAll).isEnabled());
    }

    public void testCopyToProjectIsUnavailableInAProjectWhichIsntTrusted() {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        openSettings();
        select(ideAdapter);
        try (var ignored = ProjectServerTestSupport.distrust(getProject())) {
            assertFalse(update(action("language.server.action.copy.to.project")).isVisible());
        }
    }

    public void testTheBannerTellsTheDebugAdaptersWhichWaitForTheTrustOfTheProject() throws Exception {
        Files.createDirectories(folder(getProject(), "waiting adapter"));
        try (var ignored = ProjectServerTestSupport.distrustAndLoad(getProject())) {
            var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
            class ShownList extends DebugAdapterServerListConfigurable {
                ShownList() {
                    super(getProject());
                }

                /**
                 * Shows the page of the given debug adapter, as the list does once the selection of its tree
                 * settles, which records it as the page which the user saw last, which a reset selects again.
                 */
                void showPage(@NotNull DebugAdapterServerDefinition definition) {
                    setSelectedNode(findNodeByObject(myRoot, definition));
                }
            }
            var list = new ShownList();
            openSettings(list);

            assertTrue(configurable.getUntrustedBanner().isVisible());
            assertEquals(DAPBundle.message("debug.adapters.project.not.trusted", 1),
                    configurable.getUntrustedBanner().getText());
            assertTrue(hasGroups());
            select(ideAdapter);
            list.showPage(ideAdapter);
            configurable.selectProjectGroup();
            configurable.reset();
            var selected = configurable.getTree().getSelectionPath();
            assertNotNull(selected);
            assertTrue("Show in Settings selects the group of the project",
                    ServerGroupConfigurable.isGroup(selected.getLastPathComponent(), ServerGroupConfigurable.Group.PROJECT));
            var page = group(ServerGroupConfigurable.Group.PROJECT).getConfigurable().createOptionsPanel();
            assertTrue("its page lists the folders which wait for the trust of the project",
                    UIUtil.uiTraverser(page).filter(JLabel.class)
                            .filter(label -> label.getText() != null && label.getText().contains("waiting adapter"))
                            .isNotEmpty());
        }
        configurable.reset();
        assertFalse("a trusted project has no banner", configurable.getUntrustedBanner().isVisible());
    }

    public void testTheRunConfigurationsWhichFollowedACopyTakeBackTheIdsOfTheIdeOnceItGoesAndTheCopysOnceItComesBack()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Copied adapter");
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugConfigurationId("ide_launch");
        openSettings();
        select(ideAdapter);
        perform(action("language.server.action.copy.to.project"));
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var copy = adapters.getDebugAdapterServer(serverId);
        assertNotNull(copy);
        projectAdapters.add(copy);
        String copiedId = run.getDebugConfigurationId();
        assertFalse("the copy gives the debug configuration the name of its file: " + copiedId,
                "ide_launch".equals(copiedId));

        // A branch without the copy
        Path folder = copy.getFolder();
        Path elsewhere = Path.of(getProject().getBasePath(), "elsewhere");
        Files.move(folder, elsewhere);
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        assertNull(adapters.getDebugAdapterServer(serverId));
        assertEquals("the run configuration selects the debug configuration of the IDE again", "ide_launch",
                run.getDebugConfigurationId());

        // And back to the branch with it
        Files.move(elsewhere, folder);
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        var back = adapters.getDebugAdapterServer(serverId);
        assertNotNull(back);
        projectAdapters.add(back);
        assertEquals("and that of the copy once it is back", copiedId, run.getDebugConfigurationId());

        // Removed, from the settings
        select(back);
        perform(toolbarAction("debug.adapter.action.remove"));
        assertNull(adapters.getDebugAdapterServer(serverId));
        assertEquals("ide_launch", run.getDebugConfigurationId());
        assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(ideAdapter, DebugMode.LAUNCH,
                run.getDebugConfigurationId()));
    }

    public void testTheRunConfigurationsWhichFollowedACopyTakeBackTheIdsOfTheIdeAlsoOnceAPullRenamedAFileOfIt()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithAnAttach(serverId);
        var launchRun = addRunConfiguration(getProject(), "Launch run", serverId);
        launchRun.setDebugConfigurationId("ide_launch");
        var attachRun = addRunConfiguration(getProject(), "Attach run", serverId);
        attachRun.setDebugMode(DebugMode.ATTACH);
        attachRun.setDebugConfigurationId("ide_attach");
        var copy = copyToProject(ideAdapter);
        assertEquals(LAUNCH_FILE, launchRun.getDebugConfigurationId());
        assertEquals(ATTACH_FILE, attachRun.getDebugConfigurationId());

        // A teammate renamed the file of the launch configuration of the copy
        Path folder = copy.getFolder();
        Files.move(folder.resolve(LAUNCH_FILE), folder.resolve("launch.Renamed.json"));
        loadThePull();
        assertEquals("launch.Renamed.json", launchRun.getDebugConfigurationId());
        select(copy);
        perform(toolbarAction("debug.adapter.action.remove"));

        assertNull(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertEquals("the run configuration takes back the id of the IDE from the renamed file", "ide_launch",
                launchRun.getDebugConfigurationId());
        assertEquals("and so does the other one", "ide_attach", attachRun.getDebugConfigurationId());
    }

    public void testTheRunConfigurationsWhichFollowedACopyTakeBackTheIdsOfTheIdeAlsoOnceAPullDeletedAFileOfIt()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithAnAttach(serverId);
        var launchRun = addRunConfiguration(getProject(), "Launch run", serverId);
        launchRun.setDebugConfigurationId("ide_launch");
        var copy = copyToProject(ideAdapter);
        assertEquals(LAUNCH_FILE, launchRun.getDebugConfigurationId());

        // A teammate deleted the attach configuration of the copy
        Files.delete(copy.getFolder().resolve(ATTACH_FILE));
        loadThePull();
        assertEquals(1, copy.getLaunchConfigurations().size());
        select(copy);
        perform(toolbarAction("debug.adapter.action.remove"));

        assertEquals("the run configuration takes back the id of the IDE of the debug configuration which the copy "
                + "still had", "ide_launch", launchRun.getDebugConfigurationId());
    }

    public void testTheRunConfigurationsFollowACopyWhoseRegistrationAListenerCancelled() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Copied adapter");
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugConfigurationId("ide_launch");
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
        try {
            assertThrows(ProcessCanceledException.class,
                    () -> adapters.create(ProjectDebugAdapterModel.of(ideAdapter)));
        } finally {
            adapters.removeDebugAdapterServerListener(cancels);
        }
        assertFalse("the listener cancelled", cancelling.get());
        var copy = adapters.getDebugAdapterServer(serverId);
        assertNotNull("the copy stays registered, with its folder", copy);
        projectAdapters.add(copy);
        ProjectServerTestSupport.assertRevisionOnDisk(copy.getRevision(), copy.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);

        assertEquals("the run configuration selects the debug configuration of the copy", LAUNCH_FILE,
                run.getDebugConfigurationId());
        assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(copy, DebugMode.LAUNCH,
                run.getDebugConfigurationId()));
        assertNull(adapters.remove(copy));
        assertEquals("and takes back the id of the IDE once the copy goes", "ide_launch",
                run.getDebugConfigurationId());
    }

    public void testTheOpenEditorOfARunConfigurationInAttachModeFollowsACopyToProjectAndItsRemove()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, "Copied adapter", "ide-adapter",
                List.of(), mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("ide_launch", "IDE launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_attach", "IDE attach", """
                        {
                          "request": "attach",
                          "port": 5678
                        }""", DebugMode.ATTACH)));
        addIdeAdapter(ideAdapter);
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugMode(DebugMode.LAUNCH);
        run.setDebugConfigurationId("ide_launch");
        run.setDebugMode(DebugMode.ATTACH);
        run.setDebugConfigurationId("ide_attach");
        // As the Run/Debug Configurations dialog edits it: a copy, which the editor shows, over which Edit... opens
        // the settings
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);
        openSettings();
        select(ideAdapter);

        perform(action("language.server.action.copy.to.project"));
        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        editor.applyTo(copy);

        assertEquals(DebugMode.ATTACH, copy.getDebugMode());
        assertEquals("the debug configuration which the editor shows takes the id of the copy", "attach.json",
                copy.getDebugConfigurationId());
        copy.setDebugMode(DebugMode.LAUNCH);
        assertEquals("and that of the other debug mode, which it doesn't show", "launch.json",
                copy.getDebugConfigurationId());

        // Removed again, in the same settings, once the dialog applied the editor: the run configurations take back
        // the ids of the IDE
        copy.setDebugMode(DebugMode.ATTACH);
        select(projectAdapter);
        perform(toolbarAction("debug.adapter.action.remove"));
        assertNull(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        editor.applyTo(copy);

        assertEquals("ide_attach", copy.getDebugConfigurationId());
        copy.setDebugMode(DebugMode.LAUNCH);
        assertEquals("ide_launch", copy.getDebugConfigurationId());
        run.setDebugMode(DebugMode.LAUNCH);
        assertEquals("as the run configuration itself", "ide_launch", run.getDebugConfigurationId());
    }

    public void testTheOpenEditorOfARunConfigurationFollowsACopyToProjectInTheDebugModeWhichTheUserLeft()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, "Copied adapter", "ide-adapter",
                List.of(), mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("ide_launch", "IDE launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_other_launch", "IDE other launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_attach", "IDE attach", """
                        {
                          "request": "attach",
                          "port": 5678
                        }""", DebugMode.ATTACH)));
        addIdeAdapter(ideAdapter);
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugMode(DebugMode.LAUNCH);
        run.setDebugConfigurationId("ide_other_launch");
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);
        // Away from the launch configuration which isn't the first one, before Edit... opens the settings
        switchDebugMode(editor, DebugMode.ATTACH);
        openSettings();
        select(ideAdapter);

        perform(action("language.server.action.copy.to.project"));
        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        switchDebugMode(editor, DebugMode.LAUNCH);
        editor.applyTo(copy);

        assertEquals(DebugMode.LAUNCH, copy.getDebugMode());
        var selected = DAPRunConfigurationOptions.findDebugConfiguration(projectAdapter, DebugMode.LAUNCH,
                copy.getDebugConfigurationId());
        assertNotNull("the copy has the debug configuration: " + copy.getDebugConfigurationId(), selected);
        assertEquals("the launch configuration which the user chose before switching away", "IDE other launch",
                selected.getName());
    }

    public void testTheOpenEditorOfARunConfigurationFollowsACopyToProjectOfTheDebugAdapterWhichTheUserLeft()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        String attach = """
                {
                  "request": "attach",
                  "port": 5678
                }""";
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, "Copied adapter", "ide-adapter",
                List.of(), mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("ide_launch", "IDE launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_other_launch", "IDE other launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_attach", "IDE attach", attach, DebugMode.ATTACH),
                new LaunchConfiguration("ide_other_attach", "IDE other attach", attach, DebugMode.ATTACH)));
        addIdeAdapter(ideAdapter);
        addIdeAdapter(UUID.randomUUID().toString(), "Other adapter");
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugMode(DebugMode.ATTACH);
        run.setDebugConfigurationId("ide_other_attach");
        run.setDebugMode(DebugMode.LAUNCH);
        run.setDebugConfigurationId("ide_other_launch");
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);
        // Another debug adapter, before Edit... opens the settings
        chooseDebugAdapter(editor, "Other adapter");

        var projectAdapter = copyToProject(ideAdapter);
        // Back to the debug adapter which the run configuration refers to, which restores what it chose for it
        chooseDebugAdapter(editor, "Copied adapter");
        editor.applyTo(copy);

        assertEquals(DebugMode.LAUNCH, copy.getDebugMode());
        var launch = DAPRunConfigurationOptions.findDebugConfiguration(projectAdapter, DebugMode.LAUNCH,
                copy.getDebugConfigurationId());
        assertNotNull("the copy has the launch configuration: " + copy.getDebugConfigurationId(), launch);
        assertEquals("the one which the run configuration chose", "IDE other launch", launch.getName());
        copy.setDebugMode(DebugMode.ATTACH);
        var attachConfiguration = DAPRunConfigurationOptions.findDebugConfiguration(projectAdapter, DebugMode.ATTACH,
                copy.getDebugConfigurationId());
        assertNotNull("the copy has the attach configuration: " + copy.getDebugConfigurationId(),
                attachConfiguration);
        assertEquals("and the one of the other debug mode, which the editor doesn't show", "IDE other attach",
                attachConfiguration.getName());
    }

    public void testTheOpenEditorOfARunConfigurationFollowsAMoveToIdeOfACopyWhichReplacesItsOriginalInBothDebugModes()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithAnAttach(serverId);
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugMode(DebugMode.LAUNCH);
        run.setDebugConfigurationId("ide_launch");
        run.setDebugMode(DebugMode.ATTACH);
        run.setDebugConfigurationId("ide_attach");
        var projectAdapter = copyToProject(ideAdapter);
        assertEquals(ATTACH_FILE, run.getDebugConfigurationId());
        // As the Run/Debug Configurations dialog edits it once the copy is made, in attach mode: a copy, which the
        // editor shows, over which Edit... opens the settings
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);
        select(projectAdapter);

        // Which renames the debug configurations of the debug adapter of the IDE, and then replaces it
        perform(action("language.server.action.move.to.ide"));

        var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            assertNotSame(ideAdapter, moved);
            editor.applyTo(copy);
            assertEquals(DebugMode.ATTACH, copy.getDebugMode());
            assertEquals("the debug configuration which the editor shows takes back the id of the IDE", "ide_attach",
                    copy.getDebugConfigurationId());
            copy.setDebugMode(DebugMode.LAUNCH);
            assertEquals("and so does the one of the other debug mode", "ide_launch", copy.getDebugConfigurationId());
            assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, "ide_launch"));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testMoveToIdeOfACopyWhichReplacesItsOriginalGivesBackTheIdsOfTheIde() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithAnAttach(serverId);
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugConfigurationId("ide_launch");
        var otherRun = addRunConfiguration(otherProject, "Other run", serverId);
        otherRun.setDebugMode(DebugMode.ATTACH);
        otherRun.setDebugConfigurationId("ide_attach");
        var copy = copyToProject(ideAdapter);
        assertEquals(LAUNCH_FILE, run.getDebugConfigurationId());
        // A teammate added a debug configuration to the copy, which the IDE doesn't have
        Files.writeString(copy.getFolder().resolve("launch.Added.json"), LAUNCH);
        loadThePull();
        assertEquals(3, copy.getLaunchConfigurations().size());
        var added = addRunConfiguration(getProject(), "Added run", serverId);
        added.setDebugConfigurationId("launch.Added.json");
        select(copy);

        perform(action("language.server.action.move.to.ide"));

        var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            assertNotSame(ideAdapter, moved);
            var otherSelected = DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.ATTACH,
                    otherRun.getDebugConfigurationId());
            assertNotNull("the run configuration of the other project still finds its debug configuration",
                    otherSelected);
            assertEquals("IDE attach", otherSelected.getName());
            assertEquals("the run configuration of this project takes back the id of the IDE", "ide_launch",
                    run.getDebugConfigurationId());
            assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, "ide_launch"));
            assertEquals("a debug configuration which the IDE didn't have keeps the id of the project",
                    "launch.Added.json", added.getDebugConfigurationId());
            assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH,
                    "launch.Added.json"));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testMoveToIdeOfACopyGivesBackAnIdOfTheIdeWhichADebugConfigurationOfTheOtherDebugModeHasToo()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        // A debug configuration of the IDE whose id is the name of a file of a debug configuration of the other debug
        // mode, as one which an earlier Move to IDE gave it
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, "Copied adapter", "ide-adapter",
                List.of(), mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("attach.Extra.json", "IDE launch", LAUNCH, DebugMode.LAUNCH)));
        addIdeAdapter(ideAdapter);
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugConfigurationId("attach.Extra.json");
        var copy = copyToProject(ideAdapter);
        assertEquals(LAUNCH_FILE, run.getDebugConfigurationId());
        // A teammate added an attach configuration to the copy, whose file has that name
        Files.writeString(copy.getFolder().resolve("attach.Extra.json"), """
                {
                  "request": "attach",
                  "port": 5678
                }""");
        loadThePull();
        assertEquals(2, copy.getLaunchConfigurations().size());
        select(copy);

        perform(action("language.server.action.move.to.ide"));

        var moved = (UserDefinedDebugAdapterServerDefinition) DebugAdapterManager.getInstance()
                .getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            assertEquals("the run configuration takes back the id of the IDE, which an attach has too: a launch and "
                    + "an attach may have the same id", "attach.Extra.json", run.getDebugConfigurationId());
            var launch = DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH,
                    "attach.Extra.json");
            assertNotNull(launch);
            assertEquals("IDE launch", launch.getName());
            assertNotNull("and the attach keeps its id", DAPRunConfigurationOptions.findDebugConfiguration(moved,
                    DebugMode.ATTACH, "attach.Extra.json"));
            assertNull(DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, LAUNCH_FILE));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testMoveToIdeOfACopyWhichReplacesAnotherDebugAdapterKeepsTheIdsWhichTheRunConfigurationsFollowed() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        var run = addRunConfiguration(getProject(), "Project run", serverId);
        run.setDebugConfigurationId(LAUNCH_FILE);
        // A debug adapter of the IDE of the same id, which the project didn't copy
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        openSettings();
        select(projectAdapter);

        perform(action("language.server.action.move.to.ide"));

        var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            assertNotSame(ideAdapter, moved);
            assertEquals("the run configuration keeps the id of the debug configuration which moved", LAUNCH_FILE,
                    run.getDebugConfigurationId());
            assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, LAUNCH_FILE));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testMoveToProjectGivesTheRunConfigurationsTheIdsOfTheDebugConfigurationsInTheProject() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Moved adapter");
        var run = addRunConfiguration(getProject(), "Moved run", serverId);
        run.setDebugConfigurationId("ide_launch");
        openSettings();
        select(ideAdapter);

        perform(action("language.server.action.move.to.project"));

        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        var selected = DAPRunConfigurationOptions.findDebugConfiguration(projectAdapter, DebugMode.LAUNCH,
                run.getDebugConfigurationId());
        assertNotNull("the run configuration selects the debug configuration of the project", selected);
        assertEquals("IDE launch", selected.getName());
    }

    public void testAPulledNameShowsInThePageWhoseNameWasntEditedAndStaysOverItsApply() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");

        pull(projectAdapter, json -> json.addProperty("name", "Pulled adapter"));

        assertEquals("the name field shows the name of the pull", "Pulled adapter",
                pageOf(projectAdapter).getDisplayName());
        configurable.apply();
        var read = read(projectAdapter);
        assertEquals("the Apply keeps the name of the pull", "Pulled adapter", read.name());
        assertEquals("project-adapter --edited", read.command());
    }

    public void testAPulledNameShowsInTheListForAPageWhichWasntShown() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        assertNull("the page isn't shown", pageOf(projectAdapter).getView());

        pull(projectAdapter, json -> json.addProperty("name", "Pulled adapter"));

        assertEquals("Pulled adapter", projectAdapter.getDisplayName());
        assertEquals("the list shows the name of the pull", "Pulled adapter", nodeOf(projectAdapter).getDisplayName());
    }

    public void testANameTypedInThePageStaysOverAPullOfAnotherValue() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        openPage(projectAdapter);
        var page = pageOf(projectAdapter);
        // As the name field does, as the name is typed
        page.setDisplayName("Typed adapter");

        pull(projectAdapter, json -> json.addProperty("pulled", 1));

        assertEquals("the name field keeps what the user typed", "Typed adapter", page.getDisplayName());
        assertEquals("the debug adapter keeps its name until the page is applied", "Project adapter",
                projectAdapter.getDisplayName());
        configurable.apply();
        assertEquals("Typed adapter", read(projectAdapter).name());
    }

    public void testAConflictOfAPullStaysUntilTheNextApplyAlsoOverALaterPull() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        // Not the command, which the rules of the installers keep in conflict as long as the page edits it
        view.setInstallerConfiguration("{\"edited\": 1}");
        Path installer = projectAdapter.getFolder().resolve(ServerTemplate.INSTALLER_FILE_NAME);

        // A pull which changes the installer which the page edited, then one which changes another value
        Files.writeString(installer, "{\"pulled\": 1}");
        loadThePull();
        Path launch = projectAdapter.getFolder().resolve(LAUNCH_FILE);
        var later = JsonParser.parseString(Files.readString(launch)).getAsJsonObject();
        later.addProperty("later", 1);
        Files.writeString(launch, later.toString());
        loadThePull();

        assertTrue("the page takes the later pull, which changed a value it didn't edit",
                contentOfTheLaunch(view.getLaunchConfigurations()).contains("later"));
        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                ProjectServerTestSupport.messageOfFailed(configurable::apply));
        assertEquals("{\"pulled\": 1}", Files.readString(installer));
        configurable.apply();
        // Which 2026.3 saves in the background
        String written = ProjectServerTestSupport.awaitOnDisk(installer,
                text -> text != null && text.contains("edited"), "the edit");
        assertEquals("the Apply after it writes the edit over the pull, as the user chose",
                JsonParser.parseString("{\"edited\": 1}"), JsonParser.parseString(written));
        assertTrue("and keeps the later pull",
                contentOfTheLaunch(read(projectAdapter).launchConfigurations()).contains("later"));
    }

    public void testAPullOfOtherFieldsShowsInTheOpenPageWhichDidntEditThem() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.setCommandLine("project-adapter --edited");

        pull(projectAdapter, json -> {
            json.addProperty("url", "https://example.org/pulled");
            json.addProperty("connectTimeout", 4321);
            json.addProperty("debugServerReadyPattern", "pulled ready");
        });

        assertEquals("https://example.org/pulled", view.getServerUrl());
        assertEquals(4321, view.getConnectTimeout());
        assertEquals("pulled ready", view.getDebugServerReadyPattern());
        configurable.apply();
        var read = read(projectAdapter);
        assertEquals("https://example.org/pulled", read.url());
        assertEquals(4321, read.connectTimeout());
        assertEquals("pulled ready", read.debugServerReadyPattern());
        assertEquals("project-adapter --edited", read.command());
    }

    public void testAPullOfTheMappingsOfAFolderWhichListsAPatternBeforeAFileTypeShowsInTheOpenPage() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        // As a teammate wrote it: a file type after the pattern, which the page shows in the table before the one of
        // the patterns
        Path template = projectAdapter.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.getAsJsonArray("fileTypeMappings").add(fileTypeMapping(PlainTextFileType.INSTANCE.getName()));
        Files.writeString(template, json.toString());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        var fileType = ServerMappingSettings.createFileTypeMappingSettings(PlainTextFileType.INSTANCE.getName(), null);
        assertEquals(List.of(mappings(PATTERN).get(0), fileType), projectAdapter.getModel().mappings());
        openSettings();
        var view = openPage(projectAdapter);
        assertFalse("the page shows the folder as it is", configurable.isModified());

        pull(projectAdapter, pulled -> pulled.getAsJsonArray("fileTypeMappings").get(0).getAsJsonObject()
                .getAsJsonObject("fileType").getAsJsonArray("patterns").set(0, new JsonPrimitive("*.pulled")));

        var pattern = ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.pulled"), null);
        assertEquals("the page, which didn't edit the mappings, shows the pull in the order of its tables",
                List.of(fileType, pattern), view.getMappings());
        assertFalse("and isn't modified", configurable.isModified());
        configurable.apply();
        assertEquals("the Apply keeps the pull, without a conflict", List.of(pattern, fileType),
                read(projectAdapter).mappings());
    }

    public void testAPageWhichIsDisposedDoesntTakeAPull() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        view.dispose();

        pull(projectAdapter, json -> {
            var command = new JsonObject();
            command.addProperty("default", "project-adapter --pulled");
            json.add("launch", command);
        });
        view.syncFolderChanges();

        assertEquals("project-adapter", view.getCommandLine());
    }

    public void testAnEditOfACommandWhichStaysOnThisMachineIsWrittenToTheFolder() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        var view = openPage(projectAdapter);
        // A command which an installer set which the folder couldn't take, which the page takes
        projectAdapter.setCommandLine("installed-adapter");
        view.syncFolderChanges();
        assertEquals("installed-adapter", view.getCommandLine());

        view.setCommandLine("edited-adapter");
        configurable.apply();

        assertEquals("the edit is written to the folder", "edited-adapter", read(projectAdapter).command());
        assertEquals("edited-adapter", projectAdapter.getCommandLine());
    }

    public void testTheActionsOfAModifiedPageDoNothing() {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        openPage(projectAdapter).setCommandLine("project-adapter --edited");
        List<String> messages = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return TestDialog.OK.show(message);
        });

        perform(action("language.server.action.move.to.ide"));

        assertEquals("nothing is asked", List.of(), messages);
        assertSame(projectAdapter,
                ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(projectAdapter.getId()));
    }

    public void testAPullWhichRemovesADebugAdapterWhosePageWasEditedTellsThatTheEditsAreLost() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        var kept = create(UUID.randomUUID().toString(), "Kept adapter");
        openSettings();
        List<String> feedback = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC,
                new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        feedback.add(notification.getContent());
                    }
                });
        openPage(projectAdapter).setCommandLine("project-adapter --edited");
        openPage(kept);

        FileUtil.delete(projectAdapter.getFolder().toFile());
        FileUtil.delete(kept.getFolder().toFile());
        loadThePull();

        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectAdapter));
        assertEquals("only the debug adapter whose page was edited is told",
                List.of(DAPBundle.message("dap.project.gone.edits", "Project adapter")), feedback);
    }

    public void testAPullWhichRemovesADebugAdapterWhoseEnvironmentWasEditedTellsThatTheEditIsLost() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        var applied = create(UUID.randomUUID().toString(), "Applied adapter");
        // An environment of this machine which the page shows as it is, which isn't an edit
        applied.setUserEnvironmentVariables(Map.of("APPLIED", "1"));
        openSettings();
        List<String> feedback = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC,
                new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        feedback.add(notification.getContent());
                    }
                });
        // An edit of the environment of this machine, which the folder doesn't have, and which isn't applied (#2815)
        openPage(projectAdapter).setEnvData(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), true));
        openPage(applied);

        FileUtil.delete(projectAdapter.getFolder().toFile());
        FileUtil.delete(applied.getFolder().toFile());
        loadThePull();

        assertEquals("only the debug adapter whose environment was edited is told",
                List.of(DAPBundle.message("dap.project.gone.edits", "Project adapter")), feedback);
    }

    public void testMoveToProjectWhoseCopyFailsKeepsTheDebugAdapterOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        // As a pull did while the user confirmed: the project has a debug adapter of the id now
        var projectAdapter = create(serverId, "Project adapter");
        var messages = answerEach(Messages.OK);

        assertNull(DebugAdapterStoreActions.moveToProject(getProject(), ideAdapter));

        assertSame("the debug adapter of the IDE stays", ideAdapter,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertSame(projectAdapter, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertEquals(2, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.copy.to.project.failed", "IDE adapter",
                DAPBundle.message("dap.project.create.taken", "Project adapter"))), messages.get(1));
        assertFalse("no other folder is written", Files.exists(folder(getProject(), "IDE adapter")));
    }

    public void testMoveToIdeOfTheIdOfADebugAdapterOfAPluginSaysWhy() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        // Added since the project registered its debug adapter, as by a plugin installed meanwhile
        var pluginAdapter = addIdeAdapter(new DebugAdapterServerDefinition(serverId, "Plugin adapter") {
            @Override
            protected @NotNull DebugAdapterDescriptorFactory createFactory() {
                return new DebugAdapterDescriptorFactory() {
                };
            }

            @Override
            protected @Nullable List<ServerMapping> getServerMappings() {
                return List.of();
            }
        });
        var messages = answerEach(Messages.OK, Messages.OK);

        assertNull(DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));

        assertEquals(FolderWriteFailure.asSentence(DAPBundle.message("debug.adapter.action.move.to.ide.plugin",
                "Project adapter", "Plugin adapter")), messages.get(1));
        assertSame(pluginAdapter, DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertTrue("the folder stays", Files.exists(projectAdapter.getFolder()));
    }

    public void testMoveToIdeOfAFolderWhichCantBeDeletedChangesNothingInTheIde() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeAdapter(serverId, "Replaced adapter");
        var projectAdapter = create(serverId, "Project adapter");
        var typed = typeWithoutSaving(projectAdapter);
        try {
            var messages = answerEach(Messages.OK, Messages.OK, Messages.OK);

            assertNull(DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));

            assertSame("the debug adapter of the IDE stays as it was", replaced,
                    DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
            assertSame(projectAdapter,
                    ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
            assertTrue(Files.exists(projectAdapter.getFolder()));
            assertEquals(3, messages.size());
            assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                    "language.server.action.move.to.ide.failed", "Project adapter", ".lsp4ij/dap/Project adapter",
                    LanguageServerBundle.message("language.server.project.failure.unsaved",
                            typed.getPresentableUrl()))), messages.get(2));
        } finally {
            discardTyped(typed);
        }
    }

    public void testMoveToIdeOfAFolderWhichAPullChangedSinceItLoadedChangesNothingUntilThePullLoads()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        Path launch = projectAdapter.getFolder().resolve(LAUNCH_FILE);
        var pulled = JsonParser.parseString(Files.readString(launch)).getAsJsonObject();
        pulled.addProperty("pulled", 1);
        // A pull which the VFS saw, but which isn't loaded, as the Settings dialog, which is modal, holds its load
        // until it closes
        Files.writeString(launch, pulled.toString());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        assertFalse(contentOfTheLaunch(projectAdapter.getLaunchConfigurations()).contains("pulled"));
        var messages = answerEach(Messages.OK, Messages.OK);

        assertNull(DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));

        assertNull("the IDE doesn't get the values from before the pull",
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertSame(projectAdapter, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertTrue("the folder keeps the pull", Files.readString(launch).contains("pulled"));
        assertEquals(2, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.move.to.ide.changed", "Project adapter", ".lsp4ij/dap/Project adapter")),
                messages.get(1));

        // Once the pull loaded, as once the dialog closed, the move takes it
        ProjectServerTestSupport.loadTheChanges(getProject());
        assertTrue(contentOfTheLaunch(projectAdapter.getLaunchConfigurations()).contains("pulled"));
        answerEach(Messages.OK);
        var moved = DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter);
        assertNotNull(moved);
        try {
            assertTrue(contentOfTheLaunch(moved.getLaunchConfigurations()).contains("pulled"));
            assertFalse("the folder is removed", Files.exists(projectAdapter.getFolder()));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testMoveToIdeOfADebugAdapterWhoseRemovalAListenerCancelledAddsItToTheIde() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
                if (cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
            }
        };
        adapters.addDebugAdapterServerListener(cancels);
        answerEach(Messages.OK);
        try {
            try {
                assertThrows(ProcessCanceledException.class,
                        () -> DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));
            } finally {
                adapters.removeDebugAdapterServerListener(cancels);
            }

            assertFalse("the listener cancelled", cancelling.get());
            assertNull(adapters.getDebugAdapterServer(serverId));
            assertFalse("the folder is removed", Files.exists(projectAdapter.getFolder()));
            assertTrue("the IDE has it all the same", DebugAdapterManager.getInstance()
                    .getDebugAdapterServerById(serverId) instanceof UserDefinedDebugAdapterServerDefinition);
        } finally {
            removeTheIdeAdapterOf(serverId);
        }
    }

    public void testMoveToIdeKeepsTheMappingsOfAFileTypeWhichThisIdeDoesntHaveWithoutModifyingThePage()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        openSettings();
        // A file type of a plugin which isn't installed, which the folder keeps for the teammates who have it, after
        // the pattern of the folder
        pull(projectAdapter, json -> {
            var fileType = new JsonObject();
            fileType.addProperty("name", "NoSuchFileType");
            var mapping = new JsonObject();
            mapping.add("fileType", fileType);
            json.getAsJsonArray("fileTypeMappings").add(mapping);
        });
        var model = projectAdapter.getModel();
        assertEquals(1, model.unresolvedMappings().size());
        select(projectAdapter);

        perform(action("language.server.action.move.to.ide"));

        var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            var settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId);
            assertEquals("the settings of the IDE keep the mapping which it doesn't resolve, in the order of the tables "
                            + "of its page, the file types before the patterns",
                    List.of(model.unresolvedMappings().get(0), model.mappings().get(0)), settings.getMappings());
            openPage(moved);
            assertFalse("the page of the debug adapter which moved isn't modified", pageOf(moved).isModified());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testRemoveOfAFolderWhichCantBeDeletedKeepsTheDebugAdapterAndSaysWhy() throws Exception {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        var typed = typeWithoutSaving(projectAdapter);
        try {
            var messages = answerEach(Messages.OK, Messages.OK);

            assertFalse(DebugAdapterStoreActions.removeFromProject(getProject(), projectAdapter));

            assertSame(projectAdapter,
                    ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(projectAdapter.getId()));
            assertTrue(Files.exists(projectAdapter.getFolder()));
            assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                    "language.server.action.remove.from.project.failed", "Project adapter",
                    ".lsp4ij/dap/Project adapter", LanguageServerBundle.message(
                            "language.server.project.failure.unsaved", typed.getPresentableUrl()))),
                    messages.get(1));
        } finally {
            discardTyped(typed);
        }
    }

    // Helpers

    /**
     * Adds a debug adapter of the IDE with the given id, with a launch configuration, {@code ide_launch}, and an attach
     * configuration, {@code ide_attach}.
     */
    public void testMoveToIdeOfAFolderWhichAPullDeletedWhileTheSettingsShowCompletesTheMove() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        // A pull which the VFS saw, but which isn't loaded, as the Settings dialog, which is modal, holds its load
        // until it closes
        FileUtil.delete(projectAdapter.getFolder().toFile());
        ProjectServerTestSupport.refreshItsFolder(getProject());
        assertSame(projectAdapter, adapters.getDebugAdapterServer(serverId));
        var messages = answerEach(Messages.OK);

        var moved = DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter);

        try {
            assertNotNull("nothing is left to delete: the move completes", moved);
            assertEquals("only the move is asked", 1, messages.size());
            assertSame(moved, DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
            assertEquals("project-adapter", moved.getCommandLine());
            assertNull(adapters.getDebugAdapterServer(serverId));
            ProjectServerTestSupport.loadTheChanges(getProject());
            assertNull("the load of the pull, once the dialog closed, changes nothing",
                    adapters.getDebugAdapterServer(serverId));
            assertSame(moved, DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        } finally {
            if (moved != null) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
            }
        }
    }

    public void testMoveToIdeOfAFolderWhichAPullRenamedWhileTheSettingsShowSaysSoAndChangesNothingInTheIde()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var replaced = addIdeAdapter(serverId, "Replaced adapter");
        var projectAdapter = create(serverId, "Project adapter");
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        // A pull which renamed the folder, which the VFS saw, but which isn't loaded, as the Settings dialog, which is
        // modal, holds its load until it closes: the debug adapter, whose id its template.json has, takes the renamed
        // folder then
        Path renamed = folder(getProject(), "Renamed folder");
        Files.move(projectAdapter.getFolder(), renamed);
        ProjectServerTestSupport.refreshItsFolder(getProject());
        var messages = answerEach(Messages.OK, Messages.OK, Messages.OK);

        assertNull(DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));

        assertSame("the debug adapter of the IDE stays as it was", replaced,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertSame(projectAdapter, adapters.getDebugAdapterServer(serverId));
        assertTrue("the renamed folder stays", Files.exists(renamed.resolve(ServerTemplate.TEMPLATE_FILE_NAME)));
        assertEquals(3, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.move.to.ide.renamed", "Project adapter", ".lsp4ij/dap/Project adapter",
                ".lsp4ij/dap/Renamed folder")), messages.get(2));

        // Once the pull loaded, as once the dialog closed, the debug adapter has the renamed folder
        ProjectServerTestSupport.loadTheChanges(getProject());
        var loaded = adapters.getDebugAdapterServer(serverId);
        assertNotNull(loaded);
        projectAdapters.add(loaded);
        assertEquals(renamed, loaded.getFolder());
    }

    public void testMoveToIdeWhoseAddFailsOnceAListenerCancelledTheRemovalThrowsTheFailureWithTheCancellation() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Moved adapter");
        // A run configuration which a plugin keeps, whose rename fails, as with a bug, once the debug adapter is back
        // in the IDE
        var failing = new AtomicBoolean();
        var run = addRunConfiguration(new DAPRunConfiguration(getProject(), dapFactory(), "Failing run") {
            @Override
            public void renameDebugConfigurationIds(@NotNull DebugAdapterServerDefinition debugAdapter,
                                                    @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
                if (failing.getAndSet(false)) {
                    throw new IllegalStateException("The rename failed");
                }
                super.renameDebugConfigurationIds(debugAdapter, configurationIds);
            }
        }, serverId);
        run.setDebugConfigurationId("ide_launch");
        answerEach(Messages.OK);
        var projectAdapter = DebugAdapterStoreActions.moveToProject(getProject(), ideAdapter);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        assertEquals(LAUNCH_FILE, run.getDebugConfigurationId());
        var cancelling = cancelOnceAListenerIsTold(false);
        failing.set(true);

        try {
            RuntimeException error = null;
            try {
                DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter);
            } catch (RuntimeException e) {
                error = e;
            }

            assertFalse("the listener cancelled", cancelling.get());
            assertFalse("the rename failed", failing.get());
            assertNotNull(error);
            assertFalse("the failure of the add goes first, which the cancellation would hide: " + error,
                    error instanceof ProcessCanceledException);
            assertTrue("with the cancellation", Arrays.stream(error.getSuppressed())
                    .anyMatch(ProcessCanceledException.class::isInstance));
            assertTrue("the IDE has it", DebugAdapterManager.getInstance()
                    .getDebugAdapterServerById(serverId) instanceof UserDefinedDebugAdapterServerDefinition);
        } finally {
            removeTheIdeAdapterOf(serverId);
        }
    }

    public void testACopyWhoseRegistrationAListenerCancelledThrowsTheFailureOfARunConfigurationWhichDidntFollowIt() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Copied adapter");
        var failing = new AtomicBoolean(true);
        var run = addRunConfiguration(new DAPRunConfiguration(getProject(), dapFactory(), "Failing run") {
            @Override
            public void renameDebugConfigurationIds(@NotNull DebugAdapterServerDefinition debugAdapter,
                                                    @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
                if (failing.getAndSet(false)) {
                    throw new IllegalStateException("The rename failed");
                }
                super.renameDebugConfigurationIds(debugAdapter, configurationIds);
            }
        }, serverId);
        run.setDebugConfigurationId("ide_launch");
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var cancelling = cancelOnceAListenerIsTold(true);

        RuntimeException error = null;
        try {
            adapters.create(ProjectDebugAdapterModel.of(ideAdapter));
        } catch (RuntimeException e) {
            error = e;
        }

        assertFalse("the listener cancelled", cancelling.get());
        assertNotNull(error);
        assertFalse("the failure of the run configuration goes first, which the cancellation would hide: " + error,
                error instanceof ProcessCanceledException);
        assertTrue("with the cancellation", Arrays.stream(error.getSuppressed())
                .anyMatch(ProcessCanceledException.class::isInstance));
        var copy = adapters.getDebugAdapterServer(serverId);
        assertNotNull("the copy stays registered, with its folder", copy);
        projectAdapters.add(copy);
    }

    public void testMoveToProjectWhoseRegistrationAListenerCancelledRemovesTheDebugAdapterOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Moved adapter");
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var cancelling = cancelOnceAListenerIsTold(true);
        answerEach(Messages.OK);

        assertThrows(ProcessCanceledException.class,
                () -> DebugAdapterStoreActions.moveToProject(getProject(), ideAdapter));

        assertFalse("the listener cancelled", cancelling.get());
        var projectAdapter = adapters.getDebugAdapterServer(serverId);
        assertNotNull("the copy stays registered, with its folder", projectAdapter);
        projectAdapters.add(projectAdapter);
        assertTrue(Files.exists(projectAdapter.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME)));
        assertNull("and the move goes on: the IDE no longer has it",
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
    }

    public void testMoveToProjectOfADebugAdapterWhichAListenerUnregisteredAsItWasAddedKeepsTheOneOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Moved adapter");
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var unregistering = new AtomicBoolean(true);
        var unregisters = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
                if (unregistering.getAndSet(false)) {
                    event.serverDefinitions.forEach(definition ->
                            adapters.unregister((ProjectUserDefinedDebugAdapterServerDefinition) definition));
                }
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
            }
        };
        adapters.addDebugAdapterServerListener(unregisters);
        Disposer.register(getTestRootDisposable(), () -> adapters.removeDebugAdapterServerListener(unregisters));
        var messages = answerEach(Messages.OK);

        assertNull(DebugAdapterStoreActions.moveToProject(getProject(), ideAdapter));

        assertFalse("the listener unregistered it", unregistering.get());
        assertSame("the debug adapter of the IDE stays", ideAdapter,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertNull(adapters.getDebugAdapterServer(serverId));
        assertEquals(2, messages.size());
        assertEquals(FolderWriteFailure.asSentence(LanguageServerBundle.message(
                "language.server.action.copy.to.project.failed", "Moved adapter",
                DAPBundle.message("dap.project.create.not.registered"))), messages.get(1));
        assertFalse("its folder is deleted", Files.exists(folder(getProject(), "Moved adapter")));
    }

    public void testMoveToIdeOfADebugAdapterWhoseDeletionAListenerCancelledAddsItToTheIde() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        var cancelling = cancelOnceTheVfsDeletes(projectAdapter.getFolder(), false);
        answerEach(Messages.OK);

        try {
            assertThrows(ProcessCanceledException.class,
                    () -> DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));

            assertFalse("the listener cancelled", cancelling.get());
            assertFalse("the folder is removed", Files.exists(projectAdapter.getFolder()));
            var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
            assertTrue("the IDE has it all the same", moved instanceof UserDefinedDebugAdapterServerDefinition);
            assertFalse(moved instanceof ProjectUserDefinedDebugAdapterServerDefinition);
            // The VFS hears of the deletion as it refreshes, whose load removes the debug adapter of the project
            ProjectServerTestSupport.refreshItsFolder(getProject());
            ProjectServerTestSupport.loadTheChanges(getProject());
            assertNull(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        } finally {
            removeTheIdeAdapterOf(serverId);
        }
    }

    public void testMoveToIdeWhoseDeletionAListenerCancelledBeforeItKeepsTheDebugAdapterInTheProject() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = create(serverId, "Project adapter");
        var cancelling = cancelOnceTheVfsDeletes(projectAdapter.getFolder(), true);
        answerEach(Messages.OK);

        try {
            assertThrows(ProcessCanceledException.class,
                    () -> DebugAdapterStoreActions.moveToIde(getProject(), projectAdapter));

            assertFalse("the listener cancelled", cancelling.get());
            assertTrue("the folder stays", Files.exists(projectAdapter.getFolder().resolve(
                    ServerTemplate.TEMPLATE_FILE_NAME)));
            assertSame(projectAdapter, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
            assertNull("the IDE doesn't get it",
                    DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        } finally {
            removeTheIdeAdapterOf(serverId);
        }
    }

    public void testRemoveOfADebugAdapterWhosePageWasEditedDoesntTellThatTheEditsAreLost() {
        var projectAdapter = create(UUID.randomUUID().toString(), "Project adapter");
        openSettings();
        List<String> feedback = new ArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC,
                new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        feedback.add(notification.getContent());
                    }
                });
        openPage(projectAdapter).setCommandLine("project-adapter --edited");
        select(projectAdapter);

        perform(toolbarAction("debug.adapter.action.remove"));

        assertNull(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(projectAdapter.getId()));
        assertNull(MasterDetailsComponent.findNodeByObject(root(), projectAdapter));
        assertEquals("the user removed its edits with it", List.of(), feedback);
    }

    public void testCopyToProjectKeepsTheEnvironmentOfTheDebugAdapterOnThisMachineWithoutAsking() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        ideAdapter.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        ideAdapter.setIncludeSystemEnvironmentVariables(false);
        var messages = answerEach();

        var projectAdapter = DebugAdapterStoreActions.copyToProject(getProject(), ideAdapter);

        assertNotNull(projectAdapter);
        assertEquals("the copy loses nothing, which nobody is asked about", List.of(), messages);
        assertEquals(Map.of("TOKEN", "secret"), projectAdapter.getUserEnvironmentVariables());
        assertFalse(projectAdapter.isIncludeSystemEnvironmentVariables());
        assertNoEnvironmentIn(projectAdapter.getFolder());
    }

    public void testMoveToProjectAndBackToTheIdeKeepsTheEnvironmentOfTheDebugAdapterOnThisMachine() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        ideAdapter.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        var messages = answerEach(Messages.OK);

        var projectAdapter = DebugAdapterStoreActions.moveToProject(getProject(), ideAdapter);

        assertNotNull(projectAdapter);
        assertEquals(List.of(DAPBundle.message("debug.adapter.action.move.to.project.confirm", "IDE adapter")),
                messages);
        assertEquals(Map.of("TOKEN", "secret"), projectAdapter.getUserEnvironmentVariables());
        assertTrue(projectAdapter.isIncludeSystemEnvironmentVariables());
        assertNoEnvironmentIn(projectAdapter.getFolder());

        openSettings();
        select(projectAdapter);
        perform(action("language.server.action.move.to.ide"));

        var back = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertInstanceOf(back, UserDefinedDebugAdapterServerDefinition.class);
        try {
            assertFalse(back instanceof ProjectUserDefinedDebugAdapterServerDefinition);
            assertEquals(Map.of("TOKEN", "secret"),
                    ((UserDefinedDebugAdapterServerDefinition) back).getUserEnvironmentVariables());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(back);
        }
    }

    /**
     * Asserts that no file of the given folder of a debug adapter has its environment, which belongs to this machine
     * (#2815).
     */
    private static void assertNoEnvironmentIn(@NotNull Path folder) throws IOException {
        try (var files = Files.walk(folder)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String content = Files.readString(file);
                assertFalse(file + " has the environment of this machine", content.contains("TOKEN")
                        || content.contains("secret") || content.contains("includeSystemEnvironmentVariables"));
            }
        }
    }

    public void testARunConfigurationOfADebugConfigurationWhichTookTheFileOfADeletedOneOfACopyKeepsItOnceTheCopyGoes() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithTwoLaunches(serverId);
        var copy = copyToProject(ideAdapter);
        var testsRun = takeTheFileOfADeletedDebugConfiguration(copy);
        select(copy);

        perform(toolbarAction("debug.adapter.action.remove"));

        assertNull(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
        assertEquals("the run configuration doesn't take the debug configuration of the IDE which the file had first",
                LAUNCH_FILE, testsRun.getDebugConfigurationId());
    }

    public void testMoveToIdeOfACopyDoesntGiveADebugConfigurationWhichTookTheFileOfADeletedOneItsIdOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithTwoLaunches(serverId);
        var otherRun = addRunConfiguration(otherProject, "Other run", serverId);
        otherRun.setDebugConfigurationId("ide_launch");
        var copy = copyToProject(ideAdapter);
        var testsRun = takeTheFileOfADeletedDebugConfiguration(copy);

        assertNotNull(DebugAdapterStoreActions.moveToIde(getProject(), copy));

        var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            assertNotSame(ideAdapter, moved);
            assertNull("the run configuration of the other project doesn't run another debug configuration",
                    DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH,
                            otherRun.getDebugConfigurationId()));
            assertEquals(LAUNCH_FILE, testsRun.getDebugConfigurationId());
            var tests = DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, LAUNCH_FILE);
            assertNotNull(tests);
            assertEquals("Debug tests", tests.getName());
            var other = DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, "ide_other");
            assertNotNull("the debug configuration which the copy kept takes back its id of the IDE", other);
            assertEquals("Other launch", other.getName());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testMoveToIdeOfADebugAdapterWhichMoveToProjectMovedGivesBackTheIdsOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithAnAttach(serverId);
        var run = addRunConfiguration(getProject(), "Moved run", serverId);
        run.setDebugConfigurationId("ide_launch");
        var otherRun = addRunConfiguration(otherProject, "Other run", serverId);
        otherRun.setDebugMode(DebugMode.ATTACH);
        otherRun.setDebugConfigurationId("ide_attach");
        openSettings();
        select(ideAdapter);
        perform(action("language.server.action.move.to.project"));
        var projectAdapter = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        assertNull(DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId));
        assertEquals(LAUNCH_FILE, run.getDebugConfigurationId());
        select(projectAdapter);

        perform(action("language.server.action.move.to.ide"));

        var moved = DebugAdapterManager.getInstance().getDebugAdapterServerById(serverId);
        assertNotNull(moved);
        try {
            var otherSelected = DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.ATTACH,
                    otherRun.getDebugConfigurationId());
            assertNotNull("the run configuration of the other project finds its debug configuration again",
                    otherSelected);
            assertEquals("IDE attach", otherSelected.getName());
            assertEquals("the run configuration of this project takes back the id of the IDE", "ide_launch",
                    run.getDebugConfigurationId());
            assertNotNull(DAPRunConfigurationOptions.findDebugConfiguration(moved, DebugMode.LAUNCH, "ide_launch"));
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(moved);
        }
    }

    public void testTheOpenEditorOfARunConfigurationFollowsTwoWritesInTheDebugModeWhichItDoesntShow()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapterWithAnAttach(serverId);
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugMode(DebugMode.LAUNCH);
        run.setDebugConfigurationId("ide_launch");
        run.setDebugMode(DebugMode.ATTACH);
        run.setDebugConfigurationId("ide_attach");
        // As the Run/Debug Configurations dialog edits it, in attach mode: a copy, which the editor shows, over which
        // Edit... opens the settings
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);
        var projectAdapter = copyToProject(ideAdapter);
        // And, before the dialog applied the editor, a write of the copy which gives a new debug configuration its
        // file, as an Apply of its page which added one
        List<LaunchConfiguration> configurations = new ArrayList<>(projectAdapter.getLaunchConfigurations());
        configurations.add(new LaunchConfiguration("new_launch", "Debug tests", LAUNCH, DebugMode.LAUNCH));
        assertEquals(ProjectDebugAdapters.WriteResult.WRITTEN, ProjectDebugAdapters.getInstance(getProject())
                .write(projectAdapter, projectAdapter.getModel().toBuilder().launchConfigurations(configurations)
                        .build()));

        editor.applyTo(copy);

        assertEquals(DebugMode.ATTACH, copy.getDebugMode());
        assertEquals(ATTACH_FILE, copy.getDebugConfigurationId());
        copy.setDebugMode(DebugMode.LAUNCH);
        assertEquals("the debug mode which the editor doesn't show keeps the id which the first write gave",
                LAUNCH_FILE, copy.getDebugConfigurationId());
    }

    public void testTheOpenEditorOfARunConfigurationFollowsACopyWhichARunConfigurationFailedToFollow()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "Copied adapter");
        // A run configuration which a plugin keeps, whose rename fails, as with a bug
        var failing = new AtomicBoolean(true);
        var failingRun = addRunConfiguration(new DAPRunConfiguration(getProject(), dapFactory(), "Failing run") {
            @Override
            public void renameDebugConfigurationIds(@NotNull DebugAdapterServerDefinition debugAdapter,
                                                    @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
                if (failing.getAndSet(false)) {
                    throw new IllegalStateException("The rename failed");
                }
                super.renameDebugConfigurationIds(debugAdapter, configurationIds);
            }
        }, serverId);
        failingRun.setDebugConfigurationId("ide_launch");
        var run = addRunConfiguration(getProject(), "Copied run", serverId);
        run.setDebugConfigurationId("ide_launch");
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);
        var adapters = ProjectDebugAdapters.getInstance(getProject());

        assertThrows(IllegalStateException.class, () -> adapters.create(ProjectDebugAdapterModel.of(ideAdapter)));
        var projectAdapter = adapters.getDebugAdapterServer(serverId);
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        editor.applyTo(copy);

        assertFalse("the rename failed", failing.get());
        assertEquals("the editor follows the copy all the same", LAUNCH_FILE, copy.getDebugConfigurationId());
        assertEquals("as the run configuration itself", LAUNCH_FILE, run.getDebugConfigurationId());
    }

    private @NotNull UserDefinedDebugAdapterServerDefinition addIdeAdapterWithAnAttach(@NotNull String serverId) {
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, "Copied adapter", "ide-adapter",
                List.of(), mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("ide_launch", "IDE launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_attach", "IDE attach", """
                        {
                          "request": "attach",
                          "port": 5678
                        }""", DebugMode.ATTACH)));
        return addIdeAdapter(ideAdapter);
    }

    /**
     * Copies the given debug adapter of the IDE to the project with Copy to Project, and returns its copy.
     */
    private @NotNull ProjectUserDefinedDebugAdapterServerDefinition copyToProject(
            @NotNull UserDefinedDebugAdapterServerDefinition ideAdapter) {
        openSettings();
        select(ideAdapter);
        perform(action("language.server.action.copy.to.project"));
        var copy = ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(ideAdapter.getId());
        assertNotNull(copy);
        projectAdapters.add(copy);
        ProjectServerTestSupport.assertRevisionOnDisk(copy.getRevision(), copy.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        return copy;
    }

    /**
     * Switches the given editor to the given debug mode with its radio button, as the user does.
     */
    private static void switchDebugMode(@NotNull DAPFragmentedEditorFixture editor, @NotNull DebugMode debugMode) {
        String text = DAPBundle.message(debugMode == DebugMode.ATTACH
                ? "dap.settings.editor.configuration.debug.mode.attach"
                : "dap.settings.editor.configuration.debug.mode.launch");
        UIUtil.findComponentsOfType(editor.getComponent(), JRadioButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No radio button " + text))
                .doClick();
    }

    /**
     * Chooses the debug adapter of the given name in the drop-down of the given editor, as the user does.
     */
    private static void chooseDebugAdapter(@NotNull DAPFragmentedEditorFixture editor, @NotNull String name) {
        String label = DAPBundle.message("dap.settings.editor.server.field");
        var combo = UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(candidate -> label.equals(candidate.getText()))
                .map(JLabel::getLabelFor)
                .filter(JComboBox.class::isInstance)
                .map(field -> (JComboBox<?>) field)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field labeled " + label));
        chooseIn(combo, name);
    }

    private static <T> void chooseIn(@NotNull JComboBox<T> combo, @NotNull String name) {
        var renderer = combo.getRenderer();
        for (int i = 0; i < combo.getItemCount(); i++) {
            T entry = combo.getItemAt(i);
            Component rendered = renderer.getListCellRendererComponent(new JBList<T>(), entry, i, false, false);
            var labels = rendered instanceof JLabel label
                    ? List.of(label)
                    : UIUtil.findComponentsOfType((JComponent) rendered, JLabel.class);
            String text = labels.isEmpty()
                    ? rendered.getAccessibleContext().getAccessibleName()
                    : labels.stream().map(JLabel::getText).collect(Collectors.joining());
            if (name.equals(text)) {
                combo.setSelectedItem(entry);
                return;
            }
        }
        throw new AssertionError("No debug adapter " + name);
    }

    /**
     * Types in the template.json of the given debug adapter without saving it, which keeps its folder from being
     * deleted, and returns the file.
     */
    private @NotNull VirtualFile typeWithoutSaving(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) {
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                projectAdapter.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME));
        assertNotNull(file);
        var document = FileDocumentManager.getInstance().getDocument(file);
        assertNotNull(document);
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, " "));
        assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(document));
        return file;
    }

    /**
     * Drops what the test typed in the document of the given file, which it didn't save.
     */
    private static void discardTyped(@NotNull VirtualFile file) {
        var document = FileDocumentManager.getInstance().getCachedDocument(file);
        if (document != null && file.isValid()) {
            FileDocumentManager.getInstance().reloadFromDisk(document);
        }
    }

    /**
     * Answers the dialogs which show with the given answers, in their order, OK once they are used, and returns the
     * messages of the dialogs which showed.
     */
    private static @NotNull List<String> answerEach(int... answers) {
        List<String> messages = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            messages.add(message);
            return messages.size() <= answers.length ? answers[messages.size() - 1] : Messages.OK;
        });
        return messages;
    }

    private void openSettings() {
        openSettings(new DebugAdapterServerListConfigurable(getProject()));
    }

    private void openSettings(@NotNull DebugAdapterServerListConfigurable list) {
        configurable = list;
        configurable.createComponent();
        configurable.reset();
        popupActions = configurable.createActions(true);
    }

    private @NotNull ProjectUserDefinedDebugAdapterServerDefinition create(@NotNull String serverId,
                                                                           @NotNull String name) {
        var result = ProjectDebugAdapters.getInstance(getProject())
                .create(model(serverId).toBuilder().name(name).build());
        assertNull(result.failure());
        var projectAdapter = result.definition();
        assertNotNull(projectAdapter);
        projectAdapters.add(projectAdapter);
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        return projectAdapter;
    }

    /**
     * Changes the template.json of the given debug adapter on disk, as a pull does, and loads the change.
     */
    private void pull(@NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter,
                      @NotNull Consumer<JsonObject> change) throws Exception {
        Path template = projectAdapter.getFolder().resolve(ServerTemplate.TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        change.accept(json);
        Files.writeString(template, json.toString());
        loadThePull();
    }

    /**
     * Removes the debug adapter of the IDE of the given id, as a move to the IDE adds it, if there is one, also once an
     * assertion failed: the fixture doesn't know of it, and it would stay for the next tests.
     */
    private static void removeTheIdeAdapterOf(@NotNull String serverId) {
        var manager = DebugAdapterManager.getInstance();
        var ideAdapter = manager.getDebugAdapterServerById(serverId);
        if (ideAdapter != null) {
            manager.removeDebugAdapterServer(ideAdapter);
        }
    }

    /**
     * Returns the entry of {@code fileTypeMappings} of a template.json which maps the file type of the given name.
     */
    private static @NotNull JsonObject fileTypeMapping(@NotNull String fileTypeName) {
        var fileType = new JsonObject();
        fileType.addProperty("name", fileTypeName);
        var mapping = new JsonObject();
        mapping.add("fileType", fileType);
        return mapping;
    }

    /**
     * Loads the changes which a test made in .lsp4ij on disk, as a pull, and runs the updates of the pages after it,
     * also those of a change which no event tells, which the Settings take as they ask the list whether it is
     * modified, as they do each time they update their buttons.
     */
    private void loadThePull() {
        ProjectServerTestSupport.refreshItsFolder(getProject());
        ProjectServerTestSupport.loadTheChanges(getProject());
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        configurable.isModified();
    }

    private static @NotNull ProjectDebugAdapterModel read(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) throws Exception {
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
        var folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectAdapter.getFolder());
        assertNotNull(folder);
        return new DebugAdapterFolderReader().read(folder);
    }

    private static @NotNull String contentOfTheLaunch(@Nullable List<LaunchConfiguration> configurations) {
        assertNotNull(configurations);
        assertEquals(1, configurations.size());
        return configurations.get(0).getContent();
    }

    private @NotNull MasterDetailsComponent.MyNode root() {
        return (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot();
    }

    private boolean hasGroups() {
        for (int i = 0; i < root().getChildCount(); i++) {
            if (ServerGroupConfigurable.isGroup(root().getChildAt(i))) {
                return true;
            }
        }
        return false;
    }

    private @NotNull MasterDetailsComponent.MyNode group(@NotNull ServerGroupConfigurable.Group group) {
        for (int i = 0; i < root().getChildCount(); i++) {
            TreeNode child = root().getChildAt(i);
            if (ServerGroupConfigurable.isGroup(child, group)) {
                return (MasterDetailsComponent.MyNode) child;
            }
        }
        throw new AssertionError("No group " + group);
    }

    private @NotNull MasterDetailsComponent.MyNode nodeOf(@NotNull DebugAdapterServerDefinition definition) {
        var node = MasterDetailsComponent.findNodeByObject(root(), definition);
        assertNotNull("Expected a node for " + definition.getDisplayName(), node);
        return node;
    }

    private @NotNull DebugAdapterServerConfigurable pageOf(@NotNull DebugAdapterServerDefinition definition) {
        return (DebugAdapterServerConfigurable) nodeOf(definition).getConfigurable();
    }

    /**
     * Selects the given debug adapter, and returns its page, as the list shows it.
     */
    private @NotNull DebugAdapterServerView openPage(@NotNull DebugAdapterServerDefinition definition) {
        configurable.selectNodeAndInitializeDetails(definition);
        var view = pageOf(definition).getView();
        assertNotNull(view);
        return view;
    }

    private void select(@NotNull DebugAdapterServerDefinition definition) {
        configurable.getTree().setSelectionPath(new TreePath(nodeOf(definition).getPath()));
    }

    /**
     * Returns the hint of the given page which tells which values stay on this machine, if it shows.
     */
    private static @Nullable String visibleHint(@NotNull DebugAdapterServerView view) {
        Set<String> hints = new HashSet<>();
        for (int values = 1; values < 8; values++) {
            hints.add(StoredInRow.localValuesText((values & 1) != 0, (values & 2) != 0, (values & 4) != 0));
        }
        return UIUtil.uiTraverser(view.getComponent()).filter(JLabel.class)
                .filter(label -> label.isShowing() || label.isVisible())
                .filter(label -> hints.contains(label.getText()))
                .filter(JLabel::isVisible)
                .map(JLabel::getText)
                .first();
    }

    private @NotNull AnAction action(@NotNull String key) {
        return actionIn(popupActions, LanguageServerBundle.message(key));
    }

    private @NotNull AnAction toolbarAction(@NotNull String key) {
        return actionIn(configurable.createActions(false), DAPBundle.message(key));
    }

    private static @NotNull AnAction actionIn(@NotNull List<AnAction> actions, @NotNull String text) {
        return new ArrayList<>(actions).stream()
                .filter(action -> !(action instanceof Separator))
                .filter(action -> text.equals(action.getTemplatePresentation().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No action " + text));
    }

    private static @NotNull Presentation update(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT);
        action.update(event);
        return event.getPresentation();
    }

    private static void perform(@NotNull AnAction action) {
        action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));
    }

    private @NotNull UserDefinedDebugAdapterServerDefinition addIdeAdapterWithTwoLaunches(@NotNull String serverId) {
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, "Copied adapter", "ide-adapter",
                List.of(), mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("ide_launch", "IDE launch", LAUNCH, DebugMode.LAUNCH),
                new LaunchConfiguration("ide_other", "Other launch", LAUNCH, DebugMode.LAUNCH)));
        return addIdeAdapter(ideAdapter);
    }

    /**
     * Has the page of the given copy delete the debug configuration whose file is {@code launch.json}, with an Apply,
     * and then add "Debug tests", which takes the file, with another, and returns a run configuration which selects
     * it.
     */
    private @NotNull DAPRunConfiguration takeTheFileOfADeletedDebugConfiguration(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition copy) {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var kept = copy.getLaunchConfigurations().stream()
                .filter(configuration -> !LAUNCH_FILE.equals(configuration.getId()))
                .toList();
        assertEquals(1, kept.size());
        assertWritten(copy, adapters.write(copy, copy.getModel().toBuilder().launchConfigurations(kept).build()));
        assertFalse(Files.exists(copy.getFolder().resolve(LAUNCH_FILE)));
        List<LaunchConfiguration> added = new ArrayList<>(copy.getLaunchConfigurations());
        added.add(new LaunchConfiguration("new_launch", "Debug tests", LAUNCH, DebugMode.LAUNCH));
        assertWritten(copy, adapters.write(copy, copy.getModel().toBuilder().launchConfigurations(added).build()));
        // As the page takes its own writes
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        configurable.isModified();
        var tests = DAPRunConfigurationOptions.findDebugConfiguration(copy, DebugMode.LAUNCH, LAUNCH_FILE);
        assertNotNull("the new debug configuration takes the free file", tests);
        assertEquals("Debug tests", tests.getName());
        var testsRun = addRunConfiguration(getProject(), "Tests run", copy.getId());
        testsRun.setDebugConfigurationId(LAUNCH_FILE);
        return testsRun;
    }

    /**
     * Has a listener of the debug adapters of the project cancel what it does the next time that it hears of an added
     * debug adapter, if added, or else of a removed one, and returns whether it is still to cancel.
     */
    private @NotNull AtomicBoolean cancelOnceAListenerIsTold(boolean added) {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
                if (added && cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
                if (!added && cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
            }
        };
        adapters.addDebugAdapterServerListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> adapters.removeDebugAdapterServerListener(cancels));
        return cancelling;
    }

    /**
     * Has a handler of the operations of the local file system, as one of a VCS, cancel what it does as the given
     * folder is deleted, before the deletion, if before, or else once the folder is deleted, before the VFS hears of
     * it, and returns whether it is still to cancel.
     */
    private @NotNull AtomicBoolean cancelOnceTheVfsDeletes(@NotNull Path folder, boolean before) {
        var cancelling = new AtomicBoolean(true);
        var deleting = new AtomicBoolean();
        var deleted = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder);
        assertNotNull(deleted);
        var handler = new LocalFileOperationsHandler() {
            @Override
            public boolean delete(@NotNull VirtualFile file) {
                if (deleted.equals(file)) {
                    if (before && cancelling.getAndSet(false)) {
                        throw new ProcessCanceledException();
                    }
                    deleting.set(true);
                }
                return false;
            }

            @Override
            public boolean move(@NotNull VirtualFile file, @NotNull VirtualFile toDir) {
                return false;
            }

            @Override
            public @Nullable File copy(@NotNull VirtualFile file,
                                       @NotNull VirtualFile toDir,
                                       @NotNull String copyName) {
                return null;
            }

            @Override
            public boolean rename(@NotNull VirtualFile file, @NotNull String newName) {
                return false;
            }

            @Override
            public boolean createFile(@NotNull VirtualFile dir, @NotNull String name) {
                return false;
            }

            @Override
            public boolean createDirectory(@NotNull VirtualFile dir, @NotNull String name) {
                return false;
            }

            @Override
            public void afterDone(
                    @NotNull ThrowableConsumer<? super LocalFileOperationsHandler, ? extends IOException> invoker) {
                if (deleting.getAndSet(false) && !before && cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }
        };
        LocalFileSystem.getInstance().registerAuxiliaryFileOperationsHandler(handler);
        Disposer.register(getTestRootDisposable(),
                () -> LocalFileSystem.getInstance().unregisterAuxiliaryFileOperationsHandler(handler));
        return cancelling;
    }
}
