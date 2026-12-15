/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.execution.configuration.EnvironmentVariablesTextFieldWithBrowseButton;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.EditorTextField;
import com.intellij.ui.PortField;
import com.intellij.ui.components.JBRadioButton;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.internal.UiTexts;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.TransportSupport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import com.redhat.devtools.lsp4ij.settings.ui.WorkspaceFoldersPanel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Tests live field validation in {@link LanguageServerView} through {@link ComponentValidator}: errors and warnings
 * appear on their fields while editing and clear when fixed, warnings do not block {@link LanguageServerView#apply()},
 * and errors still block it.
 */
public class LanguageServerViewValidationTest extends BasePlatformTestCase {

    private static final String TYPESCRIPT_TEMPLATE = "typescript-language-server";

    private UserDefinedLanguageServerDefinition definition;
    private LanguageServerView view;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "node server.js --stdio", null, Map.of(), false, null, false, null, null, null, null, null,
                null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        view = new LanguageServerView(definition, null, false, getProject());
        view.reset();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(view);
            // The light project outlives the test: the settings of the project which it left for its removed language
            // server would apply to the next one of the same name (#2587)
            ProjectLanguageServerSettings.getInstance(getProject()).getState().myState.remove(definition.getId());
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testCommandLineErrorAppearsAndClearsWhileTyping() {
        var command = commandLine();
        assertNoValidation(command);

        command.setText("");

        assertError(command, LanguageServerBundle.message("new.language.server.dialog.validation.commandLine.must.be.set"));

        command.setText("node server.js --stdio");

        assertNoValidation(command);
    }

    public void testCommandLineWarningAppearsLiveAndDoesNotBlockApply() throws ConfigurationException {
        var command = commandLine();
        command.setText("node server.js --socket=${port}");

        assertWarning(command, LanguageServerBundle.message("language.server.validation.stdio.port.macro",
                UserDefinedTransport.PORT_MACRO));

        view.apply();
        assertEquals("node server.js --socket=${port}", definition.getCommandLine());

        command.setText("node server.js --stdio");
        assertNoValidation(command);
    }

    public void testTransportErrorsAppearAndClearWhileEditing() {
        var command = commandLine();
        var port = portField();
        var attach = radio("language.server.socket.attach");

        radio("language.server.transport.socket").doClick();
        assertError(command, LanguageServerBundle.message("language.server.validation.socket.port.macro",
                UserDefinedTransport.PORT_MACRO));

        attach.doClick();
        assertNoValidation(command);
        assertError(port, LanguageServerBundle.message("language.server.validation.socket.port"));

        var host = hostField();
        host.setText("http://localhost");
        assertNoValidation(port);
        assertError(host, LanguageServerBundle.message("language.server.validation.socket.host"));

        host.setText("localhost");
        assertNoValidation(host);
        assertError(port, LanguageServerBundle.message("language.server.validation.socket.port"));

        portText(port).setText("6005");
        assertNoValidation(port);
    }

    public void testEnvironmentVariableErrorAppearsAndClearsWhileEditing() {
        var envField = environmentVariables();
        assertNoValidation(envField);

        envField.setText("PATH=/usr/bin;DEBUG");
        assertError(envField, UiTexts.body(LanguageServerBundle.message("language.server.validation.environment.variable", "DEBUG")));

        radio("language.server.transport.socket").doClick();
        radio("language.server.socket.attach").doClick();
        assertNoValidation(envField);

        radio("language.server.transport.stdio").doClick();
        assertError(envField, UiTexts.body(LanguageServerBundle.message("language.server.validation.environment.variable", "DEBUG")));

        envField.setText("PATH=/usr/bin;DEBUG=1");
        assertNoValidation(envField);
    }

    public void testTemplateWarningShowsOnResetAndAlongsideErrorsWithoutBlockingApply() throws ConfigurationException {
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        LanguageServerTemplateManager.getInstance();

        var fromTemplate = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), TYPESCRIPT_TEMPLATE,
                "My TypeScript server", null, null, "node my-server.js --stdio", null, Map.of(), false, null, false,
                null, null, null, null, null, null);
        fromTemplate.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), fromTemplate, List.of());
        var page = new LanguageServerView(fromTemplate, null, false, getProject());
        try {
            page.reset();

            var socket = radio(page, "language.server.transport.socket");
            var command = UIUtil.findComponentOfType(page.getComponent(), CommandLineWidget.class);
            assertWarning(socket, LanguageServerBundle.message("language.server.validation.socket.stdio.only"));
            assertError(command, LanguageServerBundle.message("language.server.validation.socket.port.macro",
                    UserDefinedTransport.PORT_MACRO));

            try {
                page.apply();
                fail("apply() must still fail when an error is present");
            } catch (ConfigurationException e) {
                assertEquals(LanguageServerBundle.message("language.server.validation.socket.port.macro",
                        UserDefinedTransport.PORT_MACRO), e.getLocalizedMessage());
            }

            command.setText("node my-server.js --socket=${port}");
            assertNoValidation(command);
            assertWarning(socket, LanguageServerBundle.message("language.server.validation.socket.stdio.only"));

            page.apply();
            assertEquals("node my-server.js --socket=${port}", fromTemplate.getCommandLine());

            radio(page, "language.server.transport.stdio").doClick();
            assertNoValidation(socket);
        } finally {
            Disposer.dispose(page);
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), fromTemplate);
        }
    }

    public void testWorkspaceFolderInstancesErrorUpdatesLive() {
        radio("language.server.transport.socket").doClick();
        var attach = radio("language.server.socket.attach");
        attach.doClick();
        portText(portField()).setText("6005");
        assertNoValidation(attach);

        WorkspaceFoldersPanel workspaceFolders = UIUtil.findComponentOfType(view.getComponent(), WorkspaceFoldersPanel.class);
        assertNotNull(workspaceFolders);
        EditorTextField workspaceJson = UIUtil.findComponentOfType(workspaceFolders, EditorTextField.class);
        assertNotNull(workspaceJson);
        WriteCommandAction.runWriteCommandAction(getProject(),
                () -> workspaceJson.setText("{\"serverInstances\": {}}"));

        assertError(attach, UiTexts.body(LanguageServerBundle.message("language.server.validation.socket.instances.attach")));

        WriteCommandAction.runWriteCommandAction(getProject(),
                () -> workspaceJson.setText(""));

        assertNoValidation(attach);
    }

    public void testResetClearsUnsavedFieldErrors() {
        var command = commandLine();
        command.setText("");
        assertError(command, LanguageServerBundle.message("new.language.server.dialog.validation.commandLine.must.be.set"));

        view.reset();

        assertEquals("node server.js --stdio", command.getText());
        assertNoValidation(command);
    }

    public void testTypingInHostDoesNotRewriteCommandLineWhileUpdatingLiveValidation() {
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        var templateManager = LanguageServerTemplateManager.getInstance();

        String templateId = "host-validation-regression-test-server";
        var template = new LanguageServerTemplate();
        template.setId(templateId);
        template.setName("Host validation regression server");
        template.setSupportedTransports(List.of(
                new TransportSupport(UserDefinedTransport.Mode.STDIO, "--stdio"),
                new TransportSupport(UserDefinedTransport.Mode.START_AND_ACCEPT, "--socket=${port}")));
        var bundled = templateManager.getTemplates();
        bundled.add(template);
        Disposer.register(getTestRootDisposable(), () -> bundled.remove(template));

        var fromTemplate = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), templateId,
                "Host regression server", null, null, "node my-server.js --stdio", null, Map.of(), false, null, false,
                null, null, null, null, null, null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), fromTemplate, List.of());
        var page = new LanguageServerView(fromTemplate, null, false, getProject());
        try {
            page.reset();

            radio(page, "language.server.transport.socket").doClick();
            var command = UIUtil.findComponentOfType(page.getComponent(), CommandLineWidget.class);
            assertEquals("node my-server.js --socket=${port}", command.getText());

            // Manually set the command back to --stdio while Socket is selected
            command.setText("node my-server.js --stdio");
            assertError(command, LanguageServerBundle.message("language.server.validation.socket.port.macro",
                    UserDefinedTransport.PORT_MACRO));

            // Typing in Host must not invoke updateCommandFields() / swapTransportArgument()
            var host = hostField(page);
            host.setText("127.0.0.1");
            assertEquals("node my-server.js --stdio", command.getText());

            // Switch to Attach and verify live validation updates on Host edits without rewriting command line
            radio(page, "language.server.socket.attach").doClick();
            assertNoValidation(command);
            var port = UIUtil.findComponentOfType(page.getComponent(), PortField.class);
            assertError(port, LanguageServerBundle.message("language.server.validation.socket.port"));

            host.setText("http://localhost");
            assertEquals("node my-server.js --stdio", command.getText());
            assertNoValidation(port);
            assertError(host, LanguageServerBundle.message("language.server.validation.socket.host"));

            host.setText("localhost");
            assertEquals("node my-server.js --stdio", command.getText());
            assertNoValidation(host);
            assertError(port, LanguageServerBundle.message("language.server.validation.socket.port"));
        } finally {
            Disposer.dispose(page);
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), fromTemplate);
        }
    }

    private static void assertError(@NotNull JComponent component, @NotNull String expectedMessage) {
        ValidationInfo info = validationInfo(component);
        assertNotNull("Expected validation error on " + component, info);
        assertFalse("Expected error, got warning", info.warning);
        assertEquals(expectedMessage, info.message);
        assertEquals("error", component.getClientProperty("JComponent.outline"));
    }

    private static void assertWarning(@NotNull JComponent component, @NotNull String expectedMessage) {
        ValidationInfo info = validationInfo(component);
        assertNotNull("Expected validation warning on " + component, info);
        assertTrue("Expected warning, got error", info.warning);
        assertTrue("Warning should keep OK enabled", info.okEnabled);
        assertEquals(expectedMessage, info.message);
        assertEquals("warning", component.getClientProperty("JComponent.outline"));
    }

    private static void assertNoValidation(@NotNull JComponent component) {
        assertNull("Expected no validation info on " + component, validationInfo(component));
        assertNull("Expected no outline on " + component, component.getClientProperty("JComponent.outline"));
    }

    private static @Nullable ValidationInfo validationInfo(@NotNull JComponent component) {
        return ComponentValidator.getInstance(component)
                .map(ComponentValidator::getValidationInfo)
                .orElse(null);
    }

    private @NotNull CommandLineWidget commandLine() {
        return UIUtil.findComponentOfType(view.getComponent(), CommandLineWidget.class);
    }

    private @NotNull EnvironmentVariablesTextFieldWithBrowseButton environmentVariables() {
        return UIUtil.findComponentOfType(view.getComponent(), EnvironmentVariablesTextFieldWithBrowseButton.class);
    }

    private @NotNull PortField portField() {
        return UIUtil.findComponentOfType(view.getComponent(), PortField.class);
    }

    private static @NotNull JFormattedTextField portText(@NotNull PortField port) {
        return ((JSpinner.DefaultEditor) port.getEditor()).getTextField();
    }

    private @NotNull JBTextField hostField() {
        return hostField(view);
    }

    private static @NotNull JBTextField hostField(@NotNull LanguageServerView page) {
        return UIUtil.findComponentsOfType(page.getComponent(), JBTextField.class).stream()
                .filter(field -> field.getClass() == JBTextField.class)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No host field"));
    }

    private @NotNull JBRadioButton radio(@NotNull String key) {
        return radio(view, key);
    }

    private static @NotNull JBRadioButton radio(@NotNull LanguageServerView page, @NotNull String key) {
        String text = LanguageServerBundle.message(key);
        return UIUtil.findComponentsOfType(page.getComponent(), JBRadioButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No radio button " + text));
    }
}
