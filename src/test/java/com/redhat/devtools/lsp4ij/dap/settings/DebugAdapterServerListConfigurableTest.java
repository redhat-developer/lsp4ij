/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.tree.ui.DefaultTreeUI;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;

import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import java.util.List;

/**
 * The settings page of the debug adapters opens on the debug adapter which a run configuration refers to, which
 * {@code Edit…} names by its id: two debug adapters may have the same name.
 */
public class DebugAdapterServerListConfigurableTest extends LightPlatformTestCase {

    public void testTheDebugAdapterToShowIsSelectedByItsIdAmongThoseOfTheSameName() {
        var first = new UserDefinedDebugAdapterServerDefinition("dap-list-configurable-first", "Same name",
                "first-dap-server", List.of(), List.of());
        var second = new UserDefinedDebugAdapterServerDefinition("dap-list-configurable-second", "Same name",
                "second-dap-server", List.of(), List.of());
        var manager = DebugAdapterManager.getInstance();
        manager.addDebugAdapterServerWithoutNotification(first);
        manager.addDebugAdapterServerWithoutNotification(second);
        var configurable = new DebugAdapterServerListConfigurable(getProject());
        try {
            configurable.setDisplayNodeId(second.getId());
            configurable.createComponent();

            configurable.reset();
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertSame(second, configurable.getSelectedObject());
        } finally {
            configurable.disposeUIResources();
            manager.removeDebugAdapterServer(first);
            manager.removeDebugAdapterServer(second);
        }
    }

    public void testTheToolbarHasImportAsTheSettingsOfTheLanguageServers() {
        var configurable = new DebugAdapterServerListConfigurable(getProject());
        try {
            configurable.createComponent();
            var actions = configurable.createActions(false);
            assertNotNull(actions);
            assertTrue(actions.stream().anyMatch(action -> DAPBundle.message("debug.adapter.action.import")
                    .equals(action.getTemplatePresentation().getText())));
        } finally {
            configurable.disposeUIResources();
        }
    }

    public void testAnImportedDebugAdapterIsSelected() {
        var first = new UserDefinedDebugAdapterServerDefinition("dap-list-configurable-imported-first", "Imported",
                "first-dap-server", List.of(), List.of());
        var imported = new UserDefinedDebugAdapterServerDefinition("dap-list-configurable-imported", "Imported",
                "imported-dap-server", List.of(), List.of());
        var manager = DebugAdapterManager.getInstance();
        manager.addDebugAdapterServerWithoutNotification(first);
        var configurable = new DebugAdapterServerListConfigurable(getProject());
        try {
            configurable.createComponent();
            configurable.reset();
            // As the dialog adds it, which the listener shows
            manager.addDebugAdapterServer(imported);

            configurable.onImportedServerConfirmed(imported);
            ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

            assertSame(imported, configurable.getSelectedObject());
        } finally {
            configurable.disposeUIResources();
            manager.removeDebugAdapterServer(first);
            manager.removeDebugAdapterServer(imported);
        }
    }

    public void testARowIsMeasuredWithoutAnErrorOnceTheSettingsClosed() {
        // As the tree does when it loses the focus after the settings closed: it still has the row, whose node has no
        // page anymore (#2878)
        var definition = new UserDefinedDebugAdapterServerDefinition("dap-list-configurable-closed", "Closed",
                "closed-dap-server", List.of(), List.of());
        var manager = DebugAdapterManager.getInstance();
        manager.addDebugAdapterServerWithoutNotification(definition);
        var configurable = new DebugAdapterServerListConfigurable(getProject());
        boolean closed = false;
        try {
            configurable.createComponent();
            var tree = configurable.getTree();
            // The UI of the trees in the IDE, which the look and feel of the tests may not have
            tree.setUI(new DefaultTreeUI());
            configurable.reset();
            configurable.selectNodeAndInitializeDetails(definition);
            var path = tree.getSelectionPath();
            assertNotNull(path);
            // The tree forgets the size of the row, as Swing makes it do when the tree leaves its window
            ((DefaultTreeModel) tree.getModel()).nodeChanged((TreeNode) path.getLastPathComponent());

            configurable.disposeUIResources();
            closed = true;

            var node = (MasterDetailsComponent.MyNode) path.getLastPathComponent();
            assertNull(node.getConfigurable());
            assertNull(node.getLocationString());
            // The renderer logs an exception rather than throwing it, and a logged error fails the test
            assertNotNull(tree.getPathBounds(path));
        } finally {
            if (!closed) {
                configurable.disposeUIResources();
            }
            manager.removeDebugAdapterServer(definition);
        }
    }
}
