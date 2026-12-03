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

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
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
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.LanguageClientImpl;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.DisableServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.DisabledLanguageServers;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement.Scope;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.actions.EnableAndStartLanguageServerAction;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.event.TreeModelEvent;
import javax.swing.event.TreeModelListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Tests the {@code Disable} menu of the LSP Consoles (#1393): {@code In All Projects} and {@code In This Project} switch
 * a language server off in its settings, which stops it and keeps it off, also for the files that it serves and after a
 * restart of the IDE, until {@code Enable and Start} switches it on again. The tree and the detail of a language server
 * show it, and a language server whose plugin doesn't let the user stop it has no {@code Disable}.
 */
public class LanguageServerDisableActionsTest extends LSPCodeInsightFixtureTestCase {

    private static final String ID = "disable-actions-server";

    private Project project;
    private CountingDefinition definition;
    private final List<LanguageServerDefinition> otherDefinitions = new ArrayList<>();
    private @Nullable Disposable otherProjectLifetime;
    private @Nullable Project otherProject;

    public LanguageServerDisableActionsTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new CountingDefinition(ID, true);
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.disable"), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // The settings of the IDE outlive the test
            DisabledLanguageServers.InAllProjects.getInstance().setDisabled(ID, false);
            for (var server : definition.servers) {
                server.waitBeforeTearDown();
            }
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
            for (var otherDefinition : otherDefinitions) {
                LanguageServersRegistry.getInstance().removeServerDefinition(project, otherDefinition);
            }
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

        assertTrue(DisabledLanguageServers.InProject.getInstance(project).isDisabled(ID));
        assertFalse("the other projects keep it", DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
        var file = myFixture.configureByText("this.disable", "text");
        assertDoesNotStart(project, file);
        // The LSP Consoles show it switched off, and why, and offer Enable and Start
        assertTrue(serverNode.isDisabled(project));
        assertEquals("[disabled]", serverNode.getStatusBadge(project));
        assertTrue(serverNode.getToolTipText(project), serverNode.getToolTipText(project)
                .contains("<b>Reason:</b> Disabled in this project"));

        // As after a restart of the IDE, which loads what it saved
        reload(DisabledLanguageServers.InProject.getInstance(project));

        assertTrue(DisabledLanguageServers.InProject.getInstance(project).isDisabled(ID));
        assertDoesNotStart(project, file);

        runTreeAction(new EnableAndStartServerAction(), serverNode);

        assertFalse(DisabledLanguageServers.InProject.getInstance(project).isDisabled(ID));
        waitUntilStarted(project);
    }

    public void testDisabledInAllProjectsItStopsAndDoesNotStartInAnyOpenProjectUntilEnableAndStart() throws Exception {
        openOtherProject();
        var file = myFixture.configureByText("this.disable", "text");
        var otherFile = openInOtherProject("other.disable");
        awaitServer(project, file);
        awaitServer(otherProject, otherFile);

        runTreeAction(new DisableServerAction.InAllProjects(), new LanguageServerTreeNode(definition, project));

        assertTrue(DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
        assertFalse("this project's settings keep it", DisabledLanguageServers.InProject.getInstance(project).isDisabled(ID));
        waitUntilStopped(project);
        waitUntilStopped(otherProject);

        // As after a restart of the IDE, which loads what it saved
        reload(DisabledLanguageServers.InAllProjects.getInstance());

        assertTrue(DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
        assertDoesNotStart(project, file);
        assertDoesNotStart(otherProject, otherFile);

        runTreeAction(new EnableAndStartServerAction(), new LanguageServerTreeNode(definition, project));

        assertFalse(DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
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
        DisabledLanguageServers.InProject.getInstance(project).setDisabled(ID, false);
        assertTrue(definition.isEnabled(project));
        assertTrue(languageServer.isEnabled());
    }

    public void testAStopWhichFailsInOneProjectStillStopsTheOthersAndIsNotifiedOnce() throws Exception {
        openOtherProject();
        awaitServer(project, myFixture.configureByText("failing.disable", "text"));
        awaitServer(otherProject, openInOtherProject("other-failing.disable"));
        List<Notification> failures = new CopyOnWriteArrayList<>();
        // It is notified in the project of the Disable
        project.getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        if ("LSP4IJ general notifications".equals(notification.getGroupId())) {
                            failures.add(notification);
                        }
                    }
                });

        // This project comes first
        definition.failingStopProject = project;
        try {
            runTreeAction(new DisableServerAction.InAllProjects(), new LanguageServerTreeNode(definition, project));
        } finally {
            definition.failingStopProject = null;
        }

        assertTrue(DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
        waitUntilStopped(otherProject);
        PlatformTestUtil.waitWithEventsDispatching("The failure must be notified", () -> !failures.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        assertSize(1, failures);
        String content = failures.get(0).getContent();
        assertTrue(content, content.contains(project.getName()));
        assertFalse(content, content.contains(otherProject.getName()));
    }

    public void testEnableAndStartOnAProcessNodeSwitchesOnARunningLanguageServerDisabledInEitherScope() throws Exception {
        var file = myFixture.configureByText("process.disable", "text");
        var languageServer = awaitServer(project, file);
        var processNode = new LanguageServerProcessTreeNode(languageServer, new DefaultTreeModel(new DefaultMutableTreeNode()));

        for (var disable : List.of(new DisableServerAction.InThisProject(), new DisableServerAction.InAllProjects())) {
            runTreeAction(disable, processNode);

            assertNotNull("the language server must be disabled from its process node",
                    LanguageServerEnablement.getDisabledScope(ID, project));
            waitUntilStopped(project);
            assertTrue(processNode.isDisabled());

            runTreeAction(new EnableAndStartServerAction(), processNode);

            assertNull(LanguageServerEnablement.getDisabledScope(ID, project));
            waitUntilStarted(project);
            assertSame("the same language server starts again", languageServer, serversOf(project).get(0));
        }
    }

    public void testTheEnableAndStartOfTheNotificationOfFailedStartsSwitchesOnBothScopesAndStarts() throws Exception {
        var file = myFixture.configureByText("notification.disable", "text");
        var languageServer = awaitServer(project, file);
        LanguageServerEnablement.setEnabled(definition, Scope.PROJECT, false, project);
        LanguageServerEnablement.setEnabled(definition, Scope.ALL_PROJECTS, false, project);
        waitUntilStopped(project);
        var notification = new Notification("LSP4IJ general notifications", "Failed starts", "error",
                NotificationType.ERROR);
        var enableAndStart = new EnableAndStartLanguageServerAction(languageServer);

        enableAndStart.actionPerformed(TestActionEvent.createTestEvent(enableAndStart,
                SimpleDataContext.getProjectContext(project)), notification);

        assertTrue(notification.isExpired());
        assertTrue(LanguageServerEnablement.isEnabled(ID, Scope.PROJECT, project));
        assertTrue(LanguageServerEnablement.isEnabled(ID, Scope.ALL_PROJECTS, project));
        waitUntilStarted(project);
    }

    public void testEachDisableActionIsGrayedOutWhereItsOwnScopeAlreadySwitchesItOff() {
        var serverNode = new LanguageServerTreeNode(definition, project);
        var inAllProjects = new DisableServerAction.InAllProjects();
        var inThisProject = new DisableServerAction.InThisProject();
        assertTrue(isEnabled(inAllProjects, serverNode));
        assertTrue(isEnabled(inThisProject, serverNode));

        runTreeAction(inAllProjects, serverNode);

        assertFalse(isEnabled(inAllProjects, serverNode));
        assertTrue("it can be kept off in this project", isEnabled(inThisProject, serverNode));

        runTreeAction(inThisProject, serverNode);

        assertFalse(isEnabled(inAllProjects, serverNode));
        assertFalse(isEnabled(inThisProject, serverNode));
        assertTrue(serverNode.getToolTipText(project), serverNode.getToolTipText(project)
                .contains("<b>Reason:</b> Disabled in all projects"));
    }

    public void testTheDisableMenuOfThePluginHasAnActionForEachScope() {
        var group = ActionManager.getInstance().getAction(DisableServerAction.GROUP_ID);

        assertInstanceOf(group, ActionGroup.class);
        assertEquals("Disable", group.getTemplatePresentation().getText());
        assertTrue(group.getTemplatePresentation().isPopupGroup());
        var children = ((ActionGroup) group).getChildren(null);
        assertSize(2, children);
        assertInstanceOf(children[0], DisableServerAction.InAllProjects.class);
        assertEquals("In All Projects", children[0].getTemplatePresentation().getText());
        assertInstanceOf(children[1], DisableServerAction.InThisProject.class);
        assertEquals("In This Project", children[1].getTemplatePresentation().getText());
    }

    public void testTheLSPConsolesShowALanguageServerWithoutAnInstanceSwitchedOffAndOnInEitherScope() {
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var serverNode = awaitNode(panel.getExplorer(), definition);
            List<Object> changed = new CopyOnWriteArrayList<>();
            panel.getExplorer().getTreeModel().addTreeModelListener(new ChangedNodes(changed));

            for (Scope scope : Scope.values()) {
                changed.clear();
                LanguageServerEnablement.setEnabled(definition, scope, false, project);
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

                // Nothing runs, so no status change tells the tree
                assertContainsElements(changed, serverNode);
                assertEquals("[disabled]", serverNode.getStatusBadge(project));

                changed.clear();
                LanguageServerEnablement.setEnabled(definition, scope, true, project);
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

                assertContainsElements(changed, serverNode);
                assertNull(serverNode.getStatusBadge(project));
            }
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testTheDetailOfTheLSPConsolesShowsADisableFromTheTreeAndKeepsItsEdits() {
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var serverNode = awaitNode(panel.getExplorer(), definition);
            var detail = panel.getDetailView(serverNode);
            assertNotNull(detail);
            assertTrue(detail.isEnabledInAllProjects());
            assertTrue(detail.isEnabledInThisProject());
            assertFalse(detail.isModified());

            runTreeAction(new DisableServerAction.InThisProject(), serverNode);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertTrue(detail.isEnabledInAllProjects());
            assertFalse(detail.isEnabledInThisProject());
            assertFalse(detail.isModified());

            // An edit which isn't applied yet stays
            detail.setServerTrace(ServerTrace.verbose);
            assertTrue(detail.isModified());

            runTreeAction(new DisableServerAction.InAllProjects(), serverNode);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertFalse(detail.isEnabledInAllProjects());
            assertFalse(detail.isEnabledInThisProject());
            assertEquals(ServerTrace.verbose, detail.getServerTrace());
            detail.setServerTrace(ServerTrace.off);
            assertFalse("only the edit differs from the settings", detail.isModified());
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testALanguageServerWhosePluginDoesNotLetTheUserStopItHasNoDisable() throws Exception {
        var unstoppable = new CountingDefinition("unstoppable-server", false);
        otherDefinitions.add(unstoppable);
        LanguageServersRegistry.getInstance().addServerDefinition(project, unstoppable,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.unstoppable"), null)));
        var disableGroup = ActionManager.getInstance().getAction(DisableServerAction.GROUP_ID);
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var explorer = panel.getExplorer();
            var unstoppableNode = awaitNode(explorer, unstoppable);
            var serverNode = awaitNode(explorer, definition);

            // Without an instance, the client features of the definition say so
            assertDoesntContain(popupActions(explorer, unstoppableNode), disableGroup);
            assertContainsElements(popupActions(explorer, serverNode), disableGroup);

            // With one, its own client features
            var unstoppableServer = awaitServer(project, myFixture.configureByText("main.unstoppable", "text"), unstoppable);
            var serverOfFile = awaitServer(project, myFixture.configureByText("main.disable", "text"));
            var unstoppableProcessNode = awaitProcessNode(unstoppableNode, unstoppableServer);
            var processNode = awaitProcessNode(serverNode, serverOfFile);

            assertDoesntContain(popupActions(explorer, unstoppableNode), disableGroup);
            assertDoesntContain(popupActions(explorer, unstoppableProcessNode), disableGroup);
            assertContainsElements(popupActions(explorer, serverNode), disableGroup);
            assertContainsElements(popupActions(explorer, processNode), disableGroup);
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
     * Returns the actions of the context menu of the given node of the LSP Consoles, which it selects.
     */
    private static @NotNull List<AnAction> popupActions(@NotNull LanguageServerExplorer explorer,
                                                        @NotNull DefaultMutableTreeNode node) {
        explorer.getTree().setSelectionPath(new TreePath(node.getPath()));
        return List.of(explorer.createPopupActionGroup().getChildActionsOrStubs());
    }

    private static @NotNull LanguageServerTreeNode awaitNode(@NotNull LanguageServerExplorer explorer,
                                                             @NotNull LanguageServerDefinition serverDefinition) {
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server " + serverDefinition.getId(),
                () -> explorer.findNodeForServer(serverDefinition) != null, IN_MEMORY_TIMEOUT_SECONDS);
        return explorer.findNodeForServer(serverDefinition);
    }

    private static @NotNull LanguageServerProcessTreeNode awaitProcessNode(@NotNull LanguageServerTreeNode serverNode,
                                                                           @NotNull LanguageServerWrapper languageServer) {
        PlatformTestUtil.waitWithEventsDispatching("The view must show the process of " + languageServer,
                () -> serverNode.findProcessTreeNode(languageServer) != null, IN_MEMORY_TIMEOUT_SECONDS);
        return serverNode.findProcessTreeNode(languageServer);
    }

    /**
     * Loads the given store from what the IDE saves of it, as when it starts again.
     */
    private static void reload(@NotNull DisabledLanguageServers store) {
        var saved = XmlSerializer.serialize(store.getState());
        store.loadState(XmlSerializer.deserialize(saved, DisabledLanguageServers.IdsState.class));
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
        return awaitServer(project, file, definition);
    }

    private static @NotNull LanguageServerWrapper awaitServer(@NotNull Project project,
                                                              @NotNull PsiFile file,
                                                              @NotNull LanguageServerDefinition serverDefinition) throws Exception {
        var servers = LanguageServiceAccessor.getInstance(project).getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return servers.stream()
                .map(LanguageServerItem::getServerWrapper)
                .filter(server -> server.getServerDefinition() == serverDefinition)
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
        // The project in which the stop of the language server fails, as its language client fails to be disposed
        volatile @Nullable Project failingStopProject;
        private final boolean canStopServerByUser;

        CountingDefinition(@NotNull String id, boolean canStopServerByUser) {
            super(id, false);
            this.canStopServerByUser = canStopServerByUser;
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LanguageClientImpl createLanguageClient(@NotNull Project project) {
            return new LanguageClientImpl(project) {
                @Override
                public void dispose() {
                    super.dispose();
                    if (project == failingStopProject) {
                        throw new IllegalStateException("The language client fails to be disposed");
                    }
                }
            };
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            var clientFeatures = new LSPClientFeatures() {
                @Override
                public boolean canStopServerByUser() {
                    return canStopServerByUser;
                }
            };
            // No code vision asks for the language server of an open file, which would start it on its own: only
            // switching it on starts it again
            return clientFeatures.setCodeLensFeature(new LSPCodeLensFeature() {
                @Override
                public boolean isEnabled(@NotNull PsiFile file) {
                    return false;
                }
            });
        }
    }
}
