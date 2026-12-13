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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.execution.RunManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerPanel;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JTabbedPane;
import java.util.List;
import java.util.stream.IntStream;

/**
 * The editor of a DAP run configuration has no Installer tab: the installer of its debug adapter runs, and the run
 * configuration's own one, which the tab showed, was never used (#2565). The settings page of a user-defined debug
 * adapter and the dialog of a new one keep theirs.
 */
public class DAPSettingsEditorInstallerTabTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "dap-settings-editor-installer-tab-test";

    private static final String INSTALLER = "{\"name\": \"Installer of the debug adapter\"}";

    private UserDefinedDebugAdapterServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Installer tab test", "dlv dap", List.of(), List.of());
        server.setInstallerConfiguration(INSTALLER);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        } finally {
            super.tearDown();
        }
    }

    public void testTheRunConfigurationEditorHasNoInstallerTab() {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        editor.resetFrom(create());

        assertDoesntContain(tabTitles(editor.getComponent()), installerTab());
    }

    public void testTheSettingsPageAndTheDialogOfANewDebugAdapterKeepTheirInstallerTab() {
        for (var mode : List.of(DebugAdapterServerPanel.EditionMode.EDIT_USER_DEFINED,
                DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED)) {
            var builder = FormBuilder.createFormBuilder();
            var panel = new DebugAdapterServerPanel(builder, null, mode, getProject());
            Disposer.register(getTestRootDisposable(), panel);

            assertContainsElements(mode.name(), tabTitles(builder.getPanel()), installerTab());
        }
    }

    public void testSavingTheRunConfigurationDoesNotCopyTheInstallerOfItsDebugAdapter() throws Exception {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        var configuration = create();
        configuration.setServerId(SERVER_ID);

        editor.resetFrom(configuration);
        editor.applyTo(configuration);

        assertDoesntContain(configuration.getOwnDebugAdapterFields(), DebugAdapterField.INSTALLER_CONFIGURATION);
    }

    public void testAnInstallerWhichTheRunConfigurationHasItselfIsKept() throws Exception {
        // As a run configuration of an older LSP4IJ has one, which a later change removes with its other own values
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.getOptions().setOwnInstallerConfiguration("{\"name\": \"Own installer\"}");

        editor.resetFrom(configuration);
        editor.applyTo(configuration);

        assertEquals("{\"name\": \"Own installer\"}", configuration.getOptions().resolveInstallerConfiguration());
    }

    private static @NotNull String installerTab() {
        return DAPBundle.message("dap.settings.editor.installer.tab");
    }

    private static @NotNull List<String> tabTitles(@NotNull JComponent component) {
        return UIUtil.findComponentsOfType(component, JTabbedPane.class).stream()
                .flatMap(tabs -> IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt))
                .toList();
    }

    private @NotNull DAPRunConfiguration create() {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }
}
