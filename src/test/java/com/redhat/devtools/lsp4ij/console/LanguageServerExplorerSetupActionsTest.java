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

import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.actions.DeleteServerAction;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.TreePath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The context menu of the LSP Consoles is for what runs: the setup actions are on the settings page of the language
 * servers only (#3075). There, Delete Server removes a language server of the project with its folder, rather than only
 * until the next load of {@code .lsp4ij}.
 */
public class LanguageServerExplorerSetupActionsTest extends ProjectLanguageServersTestCase {

    private LSPConsoleToolWindowPanel panel;

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            if (panel != null) {
                Disposer.dispose(panel);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheMenuOfALanguageServerHasNoActionOfTheSettingsPage() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        var explorer = openExplorer();
        select(explorer, ideServer);

        assertEquals(List.of(List.of(message("group.lsp.console.explorer.disable.text")),
                List.of(message("action.lsp.console.explorer.edit.server.text"))), groups(popupActions(explorer)));
    }

    public void testWithNoneOrSeveralLanguageServersSelectedThereIsNoMenu() {
        var first = addIdeServer(UUID.randomUUID().toString(), "First server");
        var second = addIdeServer(UUID.randomUUID().toString(), "Second server");
        var explorer = openExplorer();
        select(explorer, first, second);

        assertEmpty(popupActions(explorer));

        explorer.getTree().clearSelection();

        assertEmpty(popupActions(explorer));
    }

    public void testDeleteServerRemovesALanguageServerOfTheProjectWithItsFolder() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        Path folder = projectServer.getFolder();
        List<String> asked = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return Messages.OK;
        });

        perform(new DeleteServerAction(projectServer));

        // The confirmation of the settings page, which says that its folder is removed for everybody
        assertEquals(1, asked.size());
        assertFalse(asked.get(0), asked.get(0).equals(message(
                "action.lsp.console.explorer.delete.server.confirm.dialog.message", "Project server")));
        assertNull(ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertFalse("the folder is removed, as the next load would bring it back", Files.exists(folder));
    }

    public void testDeleteServerCancelledKeepsALanguageServerOfTheProjectAndItsFolder() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = create(serverId, "Project server");
        TestDialogManager.setTestDialog(TestDialog.NO);

        perform(new DeleteServerAction(projectServer));

        assertSame(projectServer, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
        assertTrue(Files.exists(projectServer.getFolder()));
    }

    private @NotNull LanguageServerExplorer openExplorer() {
        panel = new LSPConsoleToolWindowPanel(getProject());
        return panel.getExplorer();
    }

    private @NotNull ProjectUserDefinedLanguageServerDefinition create(@NotNull String serverId, @NotNull String name) {
        var result = ProjectLanguageServers.getInstance(getProject())
                .create(model(serverId, PATTERN).toBuilder().name(name).build(), Map.of());
        assertNull(result.failure());
        var projectServer = result.definition();
        assertNotNull(projectServer);
        projectServers.add(projectServer);
        return projectServer;
    }

    private static void select(@NotNull LanguageServerExplorer explorer,
                               @NotNull LanguageServerDefinition... definitions) {
        explorer.getTree().setSelectionPaths(Stream.of(definitions)
                .map(definition -> new TreePath(awaitNode(explorer, definition).getPath()))
                .toArray(TreePath[]::new));
    }

    private static @NotNull DefaultMutableTreeNode awaitNode(@NotNull LanguageServerExplorer explorer,
                                                             @NotNull LanguageServerDefinition definition) {
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server " + definition.getId(),
                () -> explorer.findNodeForServer(definition) != null, IN_MEMORY_TIMEOUT_SECONDS);
        return explorer.findNodeForServer(definition);
    }

    private static @NotNull List<AnAction> popupActions(@NotNull LanguageServerExplorer explorer) {
        return List.of(explorer.createPopupActionGroup().getChildActionsOrStubs());
    }

    /**
     * Returns the texts of the given actions, in the groups which their separators make.
     */
    private static @NotNull List<List<String>> groups(@NotNull List<AnAction> actions) {
        List<List<String>> groups = new ArrayList<>();
        List<String> group = new ArrayList<>();
        for (var action : actions) {
            if (action instanceof Separator) {
                if (!group.isEmpty()) {
                    groups.add(group);
                    group = new ArrayList<>();
                }
            } else {
                group.add(action.getTemplatePresentation().getText());
            }
        }
        if (!group.isEmpty()) {
            groups.add(group);
        }
        return groups;
    }

    private @NotNull AnActionEvent event(@NotNull AnAction action) {
        return TestActionEvent.createTestEvent(action, SimpleDataContext.getProjectContext(getProject()));
    }

    private void perform(@NotNull AnAction action) {
        action.actionPerformed(event(action));
    }

    private static @NotNull String message(@NotNull String key, Object @NotNull ... params) {
        return LanguageServerBundle.message(key, params);
    }
}
