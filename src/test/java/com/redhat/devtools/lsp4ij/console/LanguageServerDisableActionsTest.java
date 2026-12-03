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

import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.DisableServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.WorkspaceLanguageServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.event.TreeModelEvent;
import javax.swing.event.TreeModelListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Tests the {@code Disable} menu of the LSP Consoles (#1393): {@code In All Projects} and {@code In This Project} switch
 * a language server off in its settings, which stops it and keeps it off, also for the files that it serves and after a
 * restart of the IDE, until {@code Enable and Start} switches it on again.
 */
public class LanguageServerDisableActionsTest extends LSPCodeInsightFixtureTestCase {

    private static final String ID = "disable-actions-server";

    private Project project;
    private CountingDefinition definition;
    private @Nullable Disposable otherProjectLifetime;
    private @Nullable Project otherProject;
    private @Nullable LanguageServerSettings.MyState globalState;

    public LanguageServerDisableActionsTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new CountingDefinition();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.disable"), null)));
        // A reload of the settings replaces their state, which the other tests share
        globalState = GlobalLanguageServerSettings.getInstance().getState();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var globalSettings = GlobalLanguageServerSettings.getInstance();
            if (globalState != null) {
                globalSettings.loadState(globalState);
            }
            globalSettings.getState().myState.remove(ID);
            for (var server : definition.servers) {
                server.waitBeforeTearDown();
            }
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        } finally {
            try {
                if (otherProjectLifetime != null) {
                    Disposer.dispose(otherProjectLifetime);
                }
            } finally {
                super.tearDown();
            }
        }
    }

    public void testDisabledInThisProjectItDoesNotStartForItsFilesAndStaysOffAfterARestartUntilEnableAndStart() throws Exception {
        var serverNode = new LanguageServerTreeNode(definition, project);

        runTreeAction(new DisableServerAction.InThisProject(), serverNode);

        assertFalse(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        assertTrue("the other projects keep it", GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        var file = myFixture.configureByText("this.disable", "text");
        assertDoesNotStart(project, file);
        // The LSP Consoles show it switched off, and why, and offer Enable and Start
        assertTrue(serverNode.isDisabled(project));
        assertEquals("[disabled]", serverNode.getStatusBadge(project));
        assertTrue(serverNode.getToolTipText(project), serverNode.getToolTipText(project)
                .contains("<b>Reason:</b> Disabled in this project"));

        // As after a restart of the IDE, which loads the settings that it saved
        reload(WorkspaceLanguageServerSettings.getInstance(project));

        assertFalse(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        assertDoesNotStart(project, file);

        runTreeAction(new EnableAndStartServerAction(), serverNode);

        assertTrue(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        waitUntilStarted(project);
    }

    public void testDisabledInAllProjectsItStopsAndDoesNotStartInAnyOpenProjectUntilEnableAndStart() throws Exception {
        openOtherProject();
        var file = myFixture.configureByText("this.disable", "text");
        var otherFile = openInOtherProject("other.disable");
        awaitServer(project, file);
        awaitServer(otherProject, otherFile);

        runTreeAction(new DisableServerAction.InAllProjects(), new LanguageServerTreeNode(definition, project));

        assertFalse(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        assertTrue("this project's settings keep it", WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        waitUntilStopped(project);
        waitUntilStopped(otherProject);

        // As after a restart of the IDE, which loads the settings that it saved
        reload(GlobalLanguageServerSettings.getInstance());

        assertFalse(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        assertDoesNotStart(project, file);
        assertDoesNotStart(otherProject, otherFile);

        runTreeAction(new EnableAndStartServerAction(), new LanguageServerTreeNode(definition, project));

        assertTrue(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        assertTrue(definition.isEnabled(otherProject));
        waitUntilStarted(project);
        // The open file of the other project gets its language server again
        waitUntilStarted(otherProject);
    }

    public void testDisableStopsTheRunningLanguageServerWithoutAStop() throws Exception {
        var file = myFixture.configureByText("running.disable", "text");
        var languageServer = awaitServer(project, file);
        assertTrue(languageServer.isConnectedTo(languageServer.toUri(file.getVirtualFile())));

        runTreeAction(new DisableServerAction.InThisProject(), new LanguageServerTreeNode(definition, project));

        waitUntilStopped(project);
        assertFalse(languageServer.isEnabled());
        assertFalse(languageServer.isConnectedTo(languageServer.toUri(file.getVirtualFile())));
        // Only the settings keep it off: switched on there, without Enable and Start, it can start again
        WorkspaceLanguageServerSettings.getInstance(project).setLanguageServerEnabled(ID, true);
        assertTrue(definition.isEnabled(project));
        assertTrue(languageServer.isEnabled());
    }

    public void testEachDisableActionIsGrayedOutWhereTheSettingsAlreadySwitchItOff() {
        var serverNode = new LanguageServerTreeNode(definition, project);
        var inAllProjects = new DisableServerAction.InAllProjects();
        var inThisProject = new DisableServerAction.InThisProject();
        assertTrue(isEnabled(inAllProjects, serverNode));
        assertTrue(isEnabled(inThisProject, serverNode));

        runTreeAction(inThisProject, serverNode);

        assertTrue(isEnabled(inAllProjects, serverNode));
        assertFalse(isEnabled(inThisProject, serverNode));

        runTreeAction(inAllProjects, serverNode);

        assertFalse(isEnabled(inAllProjects, serverNode));
        assertFalse(isEnabled(inThisProject, serverNode));
        assertTrue(serverNode.getToolTipText(project), serverNode.getToolTipText(project)
                .contains("<b>Reason:</b> Disabled in all projects"));
    }

    public void testTheLSPConsolesShowALanguageServerWithoutAnInstanceSwitchedOff() {
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The view must show the language server",
                    () -> explorer.findNodeForServer(definition) != null, IN_MEMORY_TIMEOUT_SECONDS);
            var serverNode = explorer.findNodeForServer(definition);
            List<Object> changed = new CopyOnWriteArrayList<>();
            explorer.getTreeModel().addTreeModelListener(new ChangedNodes(changed));

            runTreeAction(new DisableServerAction.InThisProject(), serverNode);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            // Nothing runs, so no status change tells the tree
            assertContainsElements(changed, serverNode);
            assertEquals("[disabled]", serverNode.getStatusBadge(project));
        } finally {
            Disposer.dispose(panel);
        }
    }

    /**
     * Runs the given action of the LSP Consoles on the given node, as its context menu does.
     */
    private static void runTreeAction(@NotNull AnAction action, @NotNull DefaultMutableTreeNode node) {
        action.actionPerformed(createEvent(action, node));
    }

    private static boolean isEnabled(@NotNull AnAction action, @NotNull DefaultMutableTreeNode node) {
        var event = createEvent(action, node);
        action.update(event);
        return event.getPresentation().isEnabled();
    }

    private static @NotNull AnActionEvent createEvent(@NotNull AnAction action, @NotNull DefaultMutableTreeNode node) {
        var tree = new Tree(new DefaultTreeModel(node.getParent() != null ? (DefaultMutableTreeNode) node.getRoot() : node));
        tree.setSelectionPath(new TreePath(node.getPath()));
        return TestActionEvent.createTestEvent(action, SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, tree));
    }

    /**
     * Loads the given settings from what the IDE saves of them, as when it starts again: the values which are the
     * default ones are not saved.
     */
    private static void reload(@NotNull LanguageServerSettings settings) {
        var saved = XmlSerializer.serialize(settings.getState(), new SkipDefaultsSerializationFilter());
        settings.loadState(XmlSerializer.deserialize(saved, LanguageServerSettings.MyState.class));
    }

    /**
     * Asserts that no language server of the definition starts in the given project for the given file.
     */
    private void assertDoesNotStart(@NotNull Project project, @NotNull PsiFile file) throws Exception {
        int starts = definition.servers.size();
        var servers = LanguageServiceAccessor.getInstance(project).getLanguageServers(file, null, null)
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEmpty(servers.stream().filter(server -> server.getServerWrapper().getServerDefinition() == definition).toList());
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("the language server must not start", starts, definition.servers.size());
        assertEmpty(serversOf(project).stream().filter(LanguageServerDisableActionsTest::isRunning).toList());
    }

    private @NotNull LanguageServerWrapper awaitServer(@NotNull Project project, @NotNull PsiFile file) throws Exception {
        var servers = LanguageServiceAccessor.getInstance(project).getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return servers.stream()
                .map(LanguageServerItem::getServerWrapper)
                .filter(server -> server.getServerDefinition() == definition)
                .findFirst()
                .orElseThrow(() -> new AssertionError("the language server must start for " + file.getName()));
    }

    private void waitUntilStarted(@NotNull Project project) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the language server must start in " + project.getName(),
                () -> serversOf(project).stream().anyMatch(server -> server.getServerStatus() == ServerStatus.started),
                SERVER_START_TIMEOUT_SECONDS);
    }

    private void waitUntilStopped(@NotNull Project project) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the language server must stop in " + project.getName(),
                () -> serversOf(project).stream().noneMatch(LanguageServerDisableActionsTest::isRunning),
                SERVER_START_TIMEOUT_SECONDS);
    }

    private static boolean isRunning(@NotNull LanguageServerWrapper server) {
        return server.getServerStatus() == ServerStatus.starting || server.getServerStatus() == ServerStatus.started;
    }

    private @NotNull List<LanguageServerWrapper> serversOf(@NotNull Project project) {
        return LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                .filter(server -> server.getServerDefinition() == definition)
                .toList();
    }

    private void openOtherProject() throws IOException {
        // Closed before the fixture's tear down, which checks that nothing of the test, editors included, is left open
        otherProjectLifetime = Disposer.newDisposable();
        otherProject = PlatformTestUtil.loadAndOpenProject(
                FileUtil.createTempDirectory("otherProject", null, true).toPath(), otherProjectLifetime);
    }

    /**
     * Opens a new file with the given name in the editor of the other project, and returns it.
     */
    private @NotNull PsiFile openInOtherProject(@NotNull String name) throws IOException {
        VirtualFile file = myFixture.getTempDirFixture().createFile(name, "text");
        FileEditorManager.getInstance(otherProject).openFile(file, true);
        return ReadAction.compute(() -> PsiManager.getInstance(otherProject).findFile(file));
    }

    /**
     * Collects the nodes of which the tree is told that they changed.
     */
    private record ChangedNodes(@NotNull List<Object> changed) implements TreeModelListener {

        @Override
        public void treeNodesChanged(TreeModelEvent e) {
            if (e.getChildren() != null) {
                changed.addAll(List.of(e.getChildren()));
            } else {
                changed.add(e.getTreePath().getLastPathComponent());
            }
        }

        @Override
        public void treeNodesInserted(TreeModelEvent e) {
        }

        @Override
        public void treeNodesRemoved(TreeModelEvent e) {
        }

        @Override
        public void treeStructureChanged(TreeModelEvent e) {
        }
    }

    /**
     * The definition of a language server which has a mock language server of its own for each start, in each project.
     */
    private static final class CountingDefinition extends MockLanguageServerDefinition {

        final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();

        CountingDefinition() {
            super(ID, false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            // No code vision asks for the language server of an open file, which would start it on its own: only
            // switching it on starts it again
            return super.createClientFeatures().setCodeLensFeature(new LSPCodeLensFeature() {
                @Override
                public boolean isEnabled(@NotNull PsiFile file) {
                    return false;
                }
            });
        }
    }
}
