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

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.testFramework.TestActionEvent;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.console.explorer.actions.DeleteServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.InstallServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.OpenLanguageServerDialogAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ReinstallServerAction;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import javax.swing.tree.TreePath;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * The actions which the settings page of the language servers and the LSP Consoles both have look and behave the same
 * (#2765): New Language Server... with the {@code +} icon, Delete Server, or Delete Servers when several are selected,
 * which asks first for a language server of the IDE too, and Reinstall with the arrows, which tell it from Install if
 * Needed.
 */
public class LanguageServerActionsMatchTheLspConsolesTest extends ProjectLanguageServersTestCase {

    private LanguageServerListConfigurable configurable;

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(TestDialog.DEFAULT);
            if (configurable != null) {
                configurable.disposeUIResources();
            }
            // While the project is open: a page computes the preview of its workspace folders in the background
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testNewLanguageServerHasTheTextAndTheIconOfTheLspConsoles() {
        openSettings();
        var console = new OpenLanguageServerDialogAction(getProject());
        var settings = toolbarAction(OpenLanguageServerDialogAction.class);

        // The title of the dialog which it opens
        assertEquals(LanguageServerBundle.message("new.language.server.dialog.title") + "...", text(console));
        assertEquals(text(console), text(settings));
        assertSame(AllIcons.General.Add, icon(console));
        assertSame(icon(console), icon(settings));
    }

    public void testReinstallHasTheArrowsInBothPlacesWhichTellItFromInstallIfNeeded() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        var console = new ReinstallServerAction(ideServer, getProject());
        var settings = toolbarAction(ReinstallServerAction.class);

        assertSame(AllIcons.Actions.ForceRefresh, icon(console));
        assertSame(icon(console), icon(settings));
        assertNotSame(icon(new InstallServerAction(ideServer, getProject())), icon(console));
        assertNotSame(icon(toolbarAction(InstallServerAction.class)), icon(settings));
    }

    public void testTheSharedActionsWorkWhileTheProjectIndexes() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        // The settings dialog has a project, so its toolbar disables an action which isn't DumbAware while the project
        // indexes, as the Remove button which Delete Server replaced wasn't
        for (var type : List.of(OpenLanguageServerDialogAction.class, DeleteServerAction.class,
                InstallServerAction.class, ReinstallServerAction.class)) {
            assertTrue(type.getSimpleName() + " works while the project indexes",
                    DumbService.isDumbAware(toolbarAction(type)));
        }
        assertTrue("Delete Server of the LSP Consoles works while the project indexes",
                DumbService.isDumbAware(new DeleteServerAction(ideServer)));
    }

    public void testDeleteHasTheTextOfTheLspConsolesAndSaysServersWhenSeveralAreSelected() {
        var first = addIdeServer(UUID.randomUUID().toString(), "First server");
        var second = addIdeServer(UUID.randomUUID().toString(), "Second server");
        openSettings();
        var console = new DeleteServerAction(first);
        var settings = toolbarAction(DeleteServerAction.class);

        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.delete.server.text"), text(console));
        assertEquals(text(console), text(settings));
        assertSame(icon(console), icon(settings));

        select(first);
        assertEquals(text(console), update(settings).getText());
        select(first, second);
        Presentation several = update(settings);
        assertTrue(several.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.delete.servers.text"),
                several.getText());
        assertEquals(several.getText(), update(new DeleteServerAction(List.of(first, second))).getText());
    }

    public void testDeletingALanguageServerOfTheIdeAsksFirst() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        openSettings();
        select(ideServer);
        List<String> asked = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return Messages.CANCEL;
        });

        perform(toolbarAction(DeleteServerAction.class));

        assertEquals(List.of(LanguageServerBundle.message(
                "action.lsp.console.explorer.delete.server.confirm.dialog.message", "IDE server")), asked);
        assertSame("cancelled, it stays", ideServer,
                LanguageServersRegistry.getInstance().getServerDefinition(ideServer.getId()));

        TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return Messages.OK;
        });
        perform(toolbarAction(DeleteServerAction.class));

        assertEquals(2, asked.size());
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(ideServer.getId()));
    }

    public void testDeletingSeveralLanguageServersOfTheIdeAsksOnceNamingThem() {
        var first = addIdeServer(UUID.randomUUID().toString(), "First server");
        var second = addIdeServer(UUID.randomUUID().toString(), "Second server");
        openSettings();
        select(first, second);
        List<String> asked = new ArrayList<>();
        TestDialogManager.setTestDialog(message -> {
            asked.add(message);
            return Messages.OK;
        });

        perform(toolbarAction(DeleteServerAction.class));

        assertEquals(List.of(LanguageServerBundle.message(
                "action.lsp.console.explorer.delete.servers.confirm.dialog.message", 2,
                "First server, Second server")), asked);
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(first.getId()));
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(second.getId()));
    }

    private void openSettings() {
        configurable = new LanguageServerListConfigurable(getProject());
        configurable.createComponent();
        configurable.reset();
    }

    private void select(@NotNull LanguageServerDefinition... definitions) {
        var root = (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot();
        configurable.getTree().setSelectionPaths(Stream.of(definitions)
                .map(definition -> {
                    var node = MasterDetailsComponent.findNodeByObject(root, definition);
                    assertNotNull("Expected a node for " + definition.getDisplayName(), node);
                    return new TreePath(node.getPath());
                })
                .toArray(TreePath[]::new));
    }

    private <T extends AnAction> @NotNull T toolbarAction(@NotNull Class<T> type) {
        var actions = configurable.createActions(false).stream()
                .filter(type::isInstance)
                .map(type::cast)
                .toList();
        assertEquals("the toolbar has one " + type.getSimpleName(), 1, actions.size());
        return actions.get(0);
    }

    private static String text(@NotNull AnAction action) {
        return action.getTemplatePresentation().getText();
    }

    private static Object icon(@NotNull AnAction action) {
        return action.getTemplatePresentation().getIcon();
    }

    private static @NotNull Presentation update(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT);
        action.update(event);
        return event.getPresentation();
    }

    private static void perform(@NotNull AnAction action) {
        action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));
    }
}
