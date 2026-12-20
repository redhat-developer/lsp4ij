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

import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;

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
}
