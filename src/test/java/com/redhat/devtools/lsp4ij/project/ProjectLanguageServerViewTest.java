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

import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.DisableServerAction;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.settings.DisabledLanguageServers;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement.Scope;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * The settings of a language server which a project shares in {@code .lsp4ij/lsp/} (#2588), beside the language server
 * of the IDE with its id, which runs in the other project: the project server has no environment variables, which a
 * project doesn't share, it is switched off in its project only, and its installer stops it, and not the language
 * server of the IDE, nor the other way round.
 */
public class ProjectLanguageServerViewTest extends ProjectLanguageServersTestCase {

    private final List<LanguageServerView> views = new ArrayList<>();

    @Override
    protected void tearDown() throws Exception {
        try {
            // While the project is open: a page computes the preview of its workspace folders in the background, from
            // the services of the project, and a computation which ends once the project is closed fails the test
            views.forEach(Disposer::dispose);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            views.clear();
            super.tearDown();
        }
    }

    public void testTheEnvironmentOfAProjectServerStaysOnThisMachineAndRestartsIt() throws Exception {
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        List<LanguageServerChangedEvent> changes = new CopyOnWriteArrayList<>();
        ProjectLanguageServers.getInstance(getProject()).addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                changes.add(event);
            }
        });
        var view = newView(projectServer, getProject());
        var environmentVariables = UIUtil.findComponentOfType(view.getComponent(), EnvironmentVariablesComponent.class);
        assertNotNull("the page of a language server of the project has its environment variables (#2815)",
                environmentVariables);
        assertTrue(environmentVariables.isVisible());
        assertFalse(view.isModified());

        environmentVariables.setEnvData(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false));
        assertTrue(view.isModified());
        view.apply();

        assertFalse(view.isModified());
        assertEquals(Map.of("TOKEN", "secret"), projectServer.getUserEnvironmentVariables());
        assertFalse(projectServer.isIncludeSystemEnvironmentVariables());
        assertEquals(1, changes.size());
        assertTrue("a new environment restarts the language server", changes.get(0).userEnvironmentVariablesChanged);
        assertTrue(changes.get(0).includeSystemEnvironmentVariablesChanged);
        assertFalse(changes.get(0).commandChanged);
        try (var files = Files.walk(projectServer.getFolder())) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                assertFalse(file + " has the environment of this machine", Files.readString(file).contains("TOKEN"));
            }
        }
    }

    public void testAFolderWithoutANameIsntEditedAfterReset() {
        // A template.json without a name: the page shows the name of the folder, which the server goes by, and isn't
        // edited after a Reset, as the page of a debug adapter (#2742)
        var unnamed = model(UUID.randomUUID().toString(), PATTERN).toBuilder().name(null).build();
        var projectServer = registerProjectServer(newProjectServer(getProject(), unnamed,
                folder(getProject(), "unnamed-server"), newMockServer()));
        var view = newView(projectServer, getProject());

        assertEquals("unnamed-server", projectServer.getDisplayName());
        assertFalse(view.isModified());
        view.reset();
        assertFalse(view.isModified());
    }

    public void testALanguageServerOfTheIdeHasItsEnvironmentVariables() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        var view = newView(ideServer, getProject());
        var environmentVariables = UIUtil.findComponentOfType(view.getComponent(), EnvironmentVariablesComponent.class);
        assertNotNull(environmentVariables);
        assertFalse(view.isModified());

        environmentVariables.setEnvs(Map.of("NAME", "value"));

        assertTrue(view.isModified());
    }

    public void testAProjectServerIsSwitchedOffInItsProjectOnly() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        var projectServer = registerProjectServer(serverId);
        VirtualFile fileOfB = myFixture.getTempDirFixture().createFile("b.pls", "");
        FileEditorManager.getInstance(otherProject).openFile(fileOfB, true);
        waitUntilConnected(otherProject, fileOfB, ideServer, "the IDE server must open the file of the other project");
        var stopsOfB = recordStops(otherProject, otherProjectLifetime);
        var view = newView(projectServer, getProject());
        try {
            // In this project, through the page, and in all projects, as Disable of the LSP Consoles did
            view.setEnabledInThisProject(false);
            view.apply();
            LanguageServerEnablement.setEnabled(projectServer, Scope.ALL_PROJECTS, false, getProject());

            assertEquals(Scope.PROJECT, LanguageServerEnablement.getDisabledScope(projectServer, getProject()));
            assertTrue("nothing must be switched off in all projects",
                    LanguageServerEnablement.isEnabled(serverId, Scope.ALL_PROJECTS, otherProject));
            assertNull(LanguageServerEnablement.getDisabledScope(ideServer, otherProject));
            assertTrue("the IDE server must still start in the other project", ideServer.isEnabled(otherProject));
            assertEquals("the IDE server must keep running in the other project", Set.of(), stopsOfB);
            assertTrue(isStarted(otherProject, ideServer));

            assertNull("a project server has no Enabled in all projects",
                    findCheckBox(view, "language.server.enabled.in.all.projects"));
            assertNotNull(findCheckBox(view, "language.server.enabled.in.this.project"));
            var projectServerNode = new LanguageServerTreeNode(projectServer, getProject());
            assertFalse("nor a Disable in all projects in the LSP Consoles",
                    isEnabledAndVisible(new DisableServerAction.InAllProjects(), projectServerNode));
            assertTrue("the language server of the IDE keeps it", isEnabledAndVisible(
                    new DisableServerAction.InAllProjects(), new LanguageServerTreeNode(ideServer, otherProject)));
        } finally {
            // The settings of the IDE outlive the test
            DisabledLanguageServers.InAllProjects.getInstance().setDisabled(serverId, false);
        }
    }

    public void testALanguageServerOfTheIdeSwitchedOffInAllProjectsLeavesTheProjectServerOfItsId() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        var projectServer = registerProjectServer(serverId);
        try {
            LanguageServerEnablement.setEnabled(ideServer, Scope.ALL_PROJECTS, false, otherProject);
            assertEquals(Scope.ALL_PROJECTS, LanguageServerEnablement.getDisabledScope(ideServer, otherProject));

            VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();

            waitUntilConnected(getProject(), fileOfA, projectServer,
                    "the project server must start for a file of its project");
            assertNull(LanguageServerEnablement.getDisabledScope(projectServer, getProject()));
        } finally {
            DisabledLanguageServers.InAllProjects.getInstance().setDisabled(serverId, false);
        }
    }

    public void testAProjectServerSwitchedOffLeavesTheLanguageServerOfTheIdeOnOnceItIsGone() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        var projectServer = registerProjectServer(serverId);
        VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), fileOfA, projectServer, "the project server must open the file of its project");
        var view = newView(projectServer, getProject());
        view.setEnabledInThisProject(false);
        view.apply();
        assertEquals(Scope.PROJECT, LanguageServerEnablement.getDisabledScope(projectServer, getProject()));
        assertFalse("a new page must show it switched off", newView(projectServer, getProject()).isEnabledInThisProject());
        assertFalse("the LSP Consoles must not offer to switch it off again", isEnabledAndVisible(
                new DisableServerAction.InThisProject(), new LanguageServerTreeNode(projectServer, getProject())));

        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
        projectServers.remove(projectServer);

        assertTrue("the IDE server must keep its own switch in this project",
                LanguageServerEnablement.isEnabled(ideServer, Scope.PROJECT, getProject()));
        assertNull(LanguageServerEnablement.getDisabledScope(ideServer, getProject()));
        waitUntilConnected(getProject(), fileOfA, ideServer, "the IDE server must start once the project server is gone");
    }

    public void testALanguageServerOfTheIdeSwitchedOffInAProjectLeavesTheProjectServerOfItsIdOn() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        LanguageServerEnablement.setEnabled(ideServer, Scope.PROJECT, false, getProject());
        var projectServer = registerProjectServer(serverId);
        VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();

        assertNull(LanguageServerEnablement.getDisabledScope(projectServer, getProject()));
        waitUntilConnected(getProject(), fileOfA, projectServer, "the project server must start in the project");
        // Switched off and on again, as with Disable and then Enable and Start of the LSP Consoles
        LanguageServerEnablement.setEnabled(projectServer, Scope.PROJECT, false, getProject());
        LanguageServerEnablement.enableInAllScopes(projectServer, getProject());
        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
        projectServers.remove(projectServer);

        assertEquals("the IDE server must stay switched off in this project", Scope.PROJECT,
                LanguageServerEnablement.getDisabledScope(ideServer, getProject()));
        assertEquals(List.of(), getServers(getProject(), ideServer));
    }

    public void testTheInstallerOfAProjectServerStopsItAndNotTheLanguageServerOfTheIdeWithItsId() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        var projectServer = registerProjectServer(serverId);
        startBoth(projectServer, ideServer);
        var stopsOfA = recordStops(getProject(), getTestRootDisposable());
        var stopsOfB = recordStops(otherProject, otherProjectLifetime);

        runInstaller(newView(projectServer, getProject()), getProject());

        assertEquals("the project server must stop", Set.of(projectServer), stopsOfA);
        assertEquals("the IDE server must keep running in the other project", Set.of(), stopsOfB);
        assertTrue("the installer must switch the project server on again", projectServer.isEnabled(getProject()));
        assertTrue(ideServer.isEnabled(otherProject));
    }

    public void testTheInstallerOfALanguageServerOfTheIdeStopsItWhereNoProjectServerReplacesIt() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        var projectServer = registerProjectServer(serverId);
        startBoth(projectServer, ideServer);
        var stopsOfA = recordStops(getProject(), getTestRootDisposable());
        var stopsOfB = recordStops(otherProject, otherProjectLifetime);

        runInstaller(newView(ideServer, otherProject), otherProject);

        assertEquals("the IDE server must stop", Set.of(ideServer), stopsOfB);
        assertEquals("the project server which replaces it must keep running", Set.of(), stopsOfA);
        assertTrue("the installer must switch the IDE server on again", ideServer.isEnabled(otherProject));
        assertTrue(projectServer.isEnabled(getProject()));
    }

    /**
     * Starts the given project server for a file of this project, and the given language server of the IDE with its id
     * for a file of the other project.
     */
    private void startBoth(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                           @NotNull LanguageServerDefinition ideServer) throws Exception {
        VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();
        VirtualFile fileOfB = myFixture.getTempDirFixture().createFile("b.pls", "");
        FileEditorManager.getInstance(otherProject).openFile(fileOfB, true);
        waitUntilConnected(getProject(), fileOfA, projectServer,
                "the project server must open the file of this project");
        waitUntilConnected(otherProject, fileOfB, ideServer, "the IDE server must open the file of the other project");
    }

    /**
     * Runs the installer of the given page, as its Run Installation link does, in the background, and waits until it
     * ends, which its notification in the given project tells.
     */
    private static void runInstaller(@NotNull LanguageServerView view, @NotNull Project project) {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        var connection = project.getMessageBus().connect();
        try {
            connection.subscribe(Notifications.TOPIC, new Notifications() {
                @Override
                public void notify(@NotNull Notification notification) {
                    notifications.add(notification);
                }
            });
            // A task of no consequence, as the installer runs only with one
            view.setInstallerConfigurationContent("""
                    {
                      "name": "Hooks",
                      "run": {
                        "fileExists": {
                          "name": "Check a missing file",
                          "file": "missing"
                        }
                      }
                    }
                    """);
            String run = LanguageServerBundle.message("language.server.installer.run");
            UIUtil.findComponentsOfType(view.getComponent(), HyperlinkLabel.class).stream()
                    .filter(link -> run.equals(link.getText()))
                    .findFirst()
                    .orElseThrow()
                    .doClick();
            PlatformTestUtil.waitWithEventsDispatching("the installation must end", () -> !notifications.isEmpty(),
                    IN_MEMORY_TIMEOUT_SECONDS);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Returns the definitions of the language servers which stop in the given project from now on, until the given
     * disposable is disposed.
     */
    private static @NotNull Set<LanguageServerDefinition> recordStops(@NotNull Project project,
                                                                      @NotNull Disposable parent) {
        Set<LanguageServerDefinition> stops = new CopyOnWriteArraySet<>();
        var listener = new LanguageServerLifecycleListener() {
            @Override
            public void handleStatusChanged(@NotNull LanguageServerWrapper languageServer) {
                var status = languageServer.getServerStatus();
                if (status == ServerStatus.stopping || status == ServerStatus.stopped) {
                    stops.add(languageServer.getServerDefinition());
                }
            }

            @Override
            public void handleLSPMessage(@NotNull Message message,
                                         @NotNull MessageConsumer messageConsumer,
                                         @NotNull LanguageServerWrapper languageServer) {
            }

            @Override
            public void handleError(@NotNull LanguageServerWrapper languageServer, @NotNull Throwable exception) {
            }

            @Override
            public void dispose() {
            }
        };
        var lifecycleManager = LanguageServerLifecycleManager.getInstance(project);
        lifecycleManager.addLanguageServerLifecycleListener(listener);
        Disposer.register(parent, () -> lifecycleManager.removeLanguageServerLifecycleListener(listener));
        return stops;
    }

    private static boolean isStarted(@NotNull Project project, @NotNull LanguageServerDefinition definition) {
        var servers = getServers(project, definition);
        return !servers.isEmpty() && servers.stream()
                .map(LanguageServerWrapper::getServerStatus)
                .allMatch(status -> status == ServerStatus.started);
    }

    private static @Nullable JBCheckBox findCheckBox(@NotNull LanguageServerView view, @NotNull String key) {
        String text = LanguageServerBundle.message(key);
        return UIUtil.findComponentsOfType(view.getComponent(), JBCheckBox.class).stream()
                .filter(checkBox -> text.equals(checkBox.getText()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns whether the given action of the LSP Consoles is shown and enabled for the given node, as its context menu
     * asks.
     */
    private static boolean isEnabledAndVisible(@NotNull AnAction action, @NotNull LanguageServerTreeNode node) {
        var tree = new Tree(new DefaultTreeModel(node));
        tree.setSelectionPath(new TreePath(node.getPath()));
        var event = TestActionEvent.createTestEvent(action,
                SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, tree));
        action.update(event);
        return event.getPresentation().isEnabledAndVisible();
    }

    /**
     * Returns the page of the settings of the given language server in the given project, with its values and its
     * installer, which is disposed at the end of the test.
     */
    private @NotNull LanguageServerView newView(@NotNull LanguageServerDefinition definition,
                                                @NotNull Project project) {
        var view = new LanguageServerView(definition, null, true, project);
        views.add(view);
        view.reset();
        return view;
    }
}
