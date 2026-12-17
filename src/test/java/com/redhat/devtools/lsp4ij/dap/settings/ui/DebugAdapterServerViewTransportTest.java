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

import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBRadioButton;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.awt.Component;
import java.awt.Container;
import java.util.List;
import java.util.UUID;

/**
 * The Transport of a user-defined debug adapter on its settings page (#2563): Stdio or Socket, and for a socket an Auto
 * or a Fixed port, before the command, without the socket modes and the host of a language server. The page shows the
 * transport of the debug adapter, checks it as it changes, with an error for a socket on an Auto port which nothing
 * gives the port and a warning for a command which takes the port over the standard input and output, and saves it.
 */
public class DebugAdapterServerViewTransportTest extends BasePlatformTestCase {

    private static final UserDefinedTransport FIXED =
            new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4711);

    private UserDefinedDebugAdapterServerDefinition server;
    private DebugAdapterServerView view;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), "Transport test",
                "dap-server --port ${port}", List.of(), List.of());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (view != null) {
                Disposer.dispose(view);
            }
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTransportComesBeforeTheCommandWithoutTheSocketModesAndTheHost() {
        openView();

        Container form = commandLine().getParent();
        while (!form.isAncestorOf(radio("language.server.transport.socket"))) {
            form = form.getParent();
        }
        assertTrue("the transport comes first", indexIn(form, radio("language.server.transport.socket"))
                < indexIn(form, commandLine()));
        assertNull("a debug adapter has one socket mode", findRadio("language.server.socket.startAndConnect"));
        assertNull(findRadio("language.server.socket.attach"));
        assertNull(findRadio("language.server.socket.startAndAccept"));
    }

    public void testThePageShowsTheTransportOfTheDebugAdapter() {
        server.setTransport(FIXED);
        openView();

        assertTrue(radio("language.server.transport.socket").isSelected());
        assertTrue(radio("language.server.socket.port.fixed").isSelected());
        assertEquals(FIXED, view.getTransport());
        assertFalse(view.isModified());
    }

    public void testAnInferredTransportIsShownForADebugAdapterWhoseCommandTakesThePort() {
        openView();

        assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, view.getTransport());
        assertTrue(radio("language.server.socket.port.auto").isSelected());
    }

    public void testASocketOnAnAutoPortWhichNothingGivesThePortIsAnErrorWhileEditing() {
        server.setCommandLine("dap-server");
        openView();
        assertSame(UserDefinedTransport.Mode.STDIO, view.getTransport().mode());
        assertNull(validationInfo(commandLine()));

        radio("language.server.transport.socket").doClick();

        var error = validationInfo(commandLine());
        assertNotNull("an error shows on the command", error);
        assertFalse(error.warning);
        assertEquals(socketPortMacroError(), error.message);
        assertTrue(view.isModified());
        try {
            view.checkFields();
            fail("a socket with no port to connect to can't be applied");
        } catch (ConfigurationException e) {
            assertEquals(socketPortMacroError(), e.getLocalizedMessage());
        }

        commandLine().setText("dap-server --port ${port}");
        assertNull("the command takes the port", validationInfo(commandLine()));
    }

    public void testASocketOnAnAutoPortWhichTheReadyPatternFindsIsNoError() throws ConfigurationException {
        // As Go Delve, which prints the port it listens on
        server.setCommandLine("dlv dap");
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern("DAP server listening at: ${address}:${port}");
        openView();

        assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, view.getTransport());
        assertNull(validationInfo(commandLine()));
        view.checkFields();
    }

    public void testACommandWhichTakesThePortOverTheStandardInputAndOutputIsAWarning() throws ConfigurationException {
        openView();

        radio("language.server.transport.stdio").doClick();

        var warning = validationInfo(commandLine());
        assertNotNull("a warning shows on the command", warning);
        assertTrue(warning.warning);
        assertTrue("it doesn't block OK or Apply", warning.okEnabled);
        assertEquals(DAPBundle.message("dap.settings.editor.server.validation.stdio.port.macro",
                UserDefinedTransport.PORT_MACRO), warning.message);
        view.checkFields();

        radio("language.server.transport.socket").doClick();
        assertNull(validationInfo(commandLine()));
    }

    public void testAFixedPortOfZeroIsAnError() {
        openView();
        radio("language.server.socket.port.fixed").doClick();

        try {
            view.checkFields();
            fail("a fixed port of 0 can't be applied");
        } catch (ConfigurationException e) {
            assertEquals(LanguageServerBundle.message("language.server.validation.socket.port.fixed"),
                    e.getLocalizedMessage());
        }
    }

    public void testApplySavesTheTransport() throws ConfigurationException {
        openView();
        view.setTransport(FIXED);
        assertTrue(view.isModified());

        view.checkFields();
        view.apply();

        assertEquals(FIXED, server.getTransport());
        var settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(server.getId());
        assertNotNull(settings);
        assertEquals(FIXED, settings.getTransport());
        assertFalse(view.isModified());
    }

    private void openView() {
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        view = new DebugAdapterServerView(server, null, getProject());
        view.reset();
    }

    private static @NotNull String socketPortMacroError() {
        return DAPBundle.message("dap.settings.editor.server.validation.socket.port.macro",
                UserDefinedTransport.PORT_MACRO);
    }

    private @NotNull CommandLineWidget commandLine() {
        return UIUtil.findComponentOfType(view.getComponent(), CommandLineWidget.class);
    }

    private @NotNull JBRadioButton radio(@NotNull String key) {
        var radio = findRadio(key);
        assertNotNull("No radio button " + key, radio);
        return radio;
    }

    private @Nullable JBRadioButton findRadio(@NotNull String key) {
        String text = LanguageServerBundle.message(key);
        return UIUtil.findComponentsOfType(view.getComponent(), JBRadioButton.class).stream()
                .filter(radio -> text.equals(radio.getText()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the index of the child of the given form which holds the given component.
     */
    private static int indexIn(@NotNull Container form, @NotNull Component component) {
        Component child = component;
        while (child.getParent() != form) {
            child = child.getParent();
        }
        return form.getComponentZOrder(child);
    }

    private static @Nullable ValidationInfo validationInfo(@NotNull JComponent component) {
        return ComponentValidator.getInstance(component)
                .map(ComponentValidator::getValidationInfo)
                .orElse(null);
    }
}
