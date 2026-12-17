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
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPSettingsEditor;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerConfigurable;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The Installer tab of the settings page of a user-defined debug adapter checks and runs its installer by hand, with
 * Check Installation, Run Installation and Check / Run Installation, and a console, as the LSP console does for a
 * language server (#2570). A run configuration, whose copy of the installer isn't the one that runs, and the dialog of
 * a new debug adapter don't.
 */
public class DebugAdapterInstallByHandTest extends BasePlatformTestCase {

    private static final List<String> LINKS = List.of(
            LanguageServerBundle.message("language.server.installer.check"),
            LanguageServerBundle.message("language.server.installer.run"),
            LanguageServerBundle.message("language.server.installer.check.and.run"));

    public void testTheSettingsPageOfAUserDefinedDebugAdapterRunsItsInstaller() {
        var builder = FormBuilder.createFormBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.EDIT_USER_DEFINED,
                getProject());
        Disposer.register(getTestRootDisposable(), panel);

        assertEquals(LINKS, installerLinks(builder.getPanel()));
        assertSize(1, UIUtil.findComponentsOfType(builder.getPanel(), ConsoleViewImpl.class));
    }

    public void testARunConfigurationDoesNotRunItsCopyOfTheInstaller() {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);

        assertEquals(List.of(), installerLinks((JComponent) editor.getComponent()));
    }

    public void testTheDialogOfANewDebugAdapterDoesNotRunTheInstaller() {
        var builder = FormBuilder.createFormBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED,
                getProject());
        Disposer.register(getTestRootDisposable(), panel);

        assertEquals(List.of(), installerLinks(builder.getPanel()));
    }

    public void testTheConsoleOfTheInstallerIsDisposedWithThePanel() {
        var builder = FormBuilder.createFormBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.EDIT_USER_DEFINED,
                getProject());
        Disposer.register(getTestRootDisposable(), panel);
        var console = UIUtil.findComponentsOfType(builder.getPanel(), ConsoleViewImpl.class).get(0);
        var consoleDisposed = new AtomicBoolean();
        Disposer.register(console, () -> consoleDisposed.set(true));

        Disposer.dispose(panel);

        assertTrue("the console of the installer is disposed with the panel", consoleDisposed.get());
    }

    public void testAnInstallerWhichSetsTheCommandKeepsTheEditsWhichArentAppliedYet() {
        var server = new UserDefinedDebugAdapterServerDefinition("install-by-hand", "Install by hand", "dlv dap",
                List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        try {
            var configurable = new DebugAdapterServerConfigurable(server, () -> {}, getProject());
            configurable.createOptionsPanel();
            configurable.reset();
            Disposer.register(getTestRootDisposable(), configurable::disposeUIResources);
            var view = view(configurable);
            // An edit of the page which isn't applied yet, and the command that the installer which ran sets, as its
            // configureServer task does
            view.setAttachAddress("edited.example.org");
            server.setCommandLine("dlv dap --log");

            // As the settings page does once the command changed
            configurable.resetCommandLine();

            assertEquals("dlv dap --log", view.getCommandLine());
            assertEquals("the edit which isn't applied yet is kept", "edited.example.org", view.getAttachAddress());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        }
    }

    public void testAnInstallerWhichSetsTheCommandKeepsATransportWhichIsntAppliedYet() {
        var server = new UserDefinedDebugAdapterServerDefinition("install-by-hand", "Install by hand", "dap-server",
                List.of(), List.of());
        server.setTransport(UserDefinedTransport.STDIO);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        try {
            var configurable = new DebugAdapterServerConfigurable(server, () -> {}, getProject());
            configurable.createOptionsPanel();
            configurable.reset();
            Disposer.register(getTestRootDisposable(), configurable::disposeUIResources);
            var view = view(configurable);
            var fixed = new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4711);
            view.setTransport(fixed);
            server.setCommandLine("dap-server --listen");

            configurable.resetCommandLine();

            assertEquals("the transport which isn't applied yet is kept", fixed, view.getTransport());

            // The standard input and output which the page shows becomes a socket for a command which takes the port,
            // as the installer makes it for the debug adapter
            view.setTransport(UserDefinedTransport.STDIO);
            server.setCommandLine("dap-server --port ${port}");

            configurable.resetCommandLine();

            assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, view.getTransport());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        }
    }

    public void testAnApplyOfTheStandardInputAndOutputForACommandWhichTakesThePortKeepsIt() throws Exception {
        var server = new UserDefinedDebugAdapterServerDefinition("install-by-hand", "Install by hand",
                "dap-server --port ${port}", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        try {
            var configurable = new DebugAdapterServerConfigurable(server, () -> {}, getProject());
            configurable.createOptionsPanel();
            configurable.reset();
            Disposer.register(getTestRootDisposable(), configurable::disposeUIResources);
            var view = view(configurable);
            assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, view.getTransport());
            // Applied with its warning, which lets it be saved
            view.setTransport(UserDefinedTransport.STDIO);
            configurable.apply();

            // As the settings page does once the apply changed the transport
            configurable.resetCommandLine();

            assertSame("the transport which was applied stays", UserDefinedTransport.STDIO, view.getTransport());
            assertSame(UserDefinedTransport.STDIO, server.getTransport());
            assertFalse("the page has nothing left to apply", configurable.isModified());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        }
    }

    /**
     * Returns the settings page of the configurable, which it creates in createOptionsPanel() and keeps to itself.
     */
    private static @NotNull DebugAdapterServerView view(@NotNull DebugAdapterServerConfigurable configurable) {
        try {
            var field = DebugAdapterServerConfigurable.class.getDeclaredField("myView");
            field.setAccessible(true);
            return (DebugAdapterServerView) field.get(configurable);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static @NotNull List<String> installerLinks(@NotNull JComponent component) {
        return UIUtil.findComponentsOfType(component, HyperlinkLabel.class).stream()
                .map(HyperlinkLabel::getText)
                .filter(LINKS::contains)
                .toList();
    }
}
