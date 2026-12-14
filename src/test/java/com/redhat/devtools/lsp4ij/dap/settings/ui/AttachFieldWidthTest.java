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

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPSettingsEditor;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.util.List;

/**
 * The address and the port of an attach show a reference whole, as {@code ${connect.port}}, the longest one of the
 * templates of LSP4IJ, written in braces: in a run configuration, where they show the values of the debug adapter while
 * they are empty, and in the settings of a debug adapter. Both have a width of their own, on the line under Attach,
 * which doesn't change as they are typed (#2558). The port of a run configuration was too narrow for the
 * {@code $connect.port} of Python - Debugpy (#2556).
 */
public class AttachFieldWidthTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "attach-field-width-test";
    private static final String ADDRESS = "${connect.host}";
    private static final String PORT = "${connect.port}";

    private UserDefinedDebugAdapterServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Attach field width test", "python -m debugpy",
                List.of(), List.of());
        server.setAttachAddress(ADDRESS);
        server.setAttachPort(PORT);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheEmptyFieldsOfARunConfigurationShowTheReferencesOfTheDebugAdapterWhole() {
        var fields = runConfigurationFields();

        assertEquals(List.of(ADDRESS, PORT), fields.stream().map(field -> field.getEmptyText().getText()).toList());
        assertShowsWhole(fields.get(0), ADDRESS);
        assertShowsWhole(fields.get(1), PORT);
    }

    public void testTheTypedReferencesOfARunConfigurationAreShownWhole() {
        var fields = runConfigurationFields();

        fields.get(0).setText(ADDRESS);
        fields.get(1).setText(PORT);

        assertShowsWhole(fields.get(0), ADDRESS);
        assertShowsWhole(fields.get(1), PORT);
    }

    public void testThePortOfARunConfigurationIsNoWiderThanTheAddress() {
        // The row of the address, with its longer preview, stays the widest one: the page keeps its width
        var fields = runConfigurationFields();

        assertTrue(fields.get(1).getPreferredSize().width <= fields.get(0).getPreferredSize().width);
    }

    public void testAnEmptyFieldOfTheSettingsIsAsWideAsOneWithAReference() {
        var builder = FormBuilder.createFormBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED,
                getProject());
        var fields = attachFields(builder.getPanel());
        int emptyWidth = fields.get(0).getPreferredSize().width;

        panel.setAttachAddress(ADDRESS);

        // So that the port, on the line of the address, doesn't move as the address is typed
        assertEquals(emptyWidth, fields.get(0).getPreferredSize().width);
    }

    public void testTheFieldsOfTheSettingsShowTheReferencesWhole() {
        var builder = FormBuilder.createFormBuilder();
        var panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED,
                getProject());
        panel.setAttachAddress(ADDRESS);
        panel.setAttachPort(PORT);

        var fields = attachFields(builder.getPanel());

        assertShowsWhole(fields.get(0), ADDRESS);
        assertShowsWhole(fields.get(1), PORT);
    }

    /**
     * Returns the address and the port of the editor of a run configuration in the Attach debug mode which refers to
     * the debug adapter, and has none of its own, in this order.
     */
    private @NotNull List<JBTextField> runConfigurationFields() {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        var configuration = create();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        editor.resetFrom(configuration);
        return attachFields(editor.getComponent());
    }

    /**
     * Returns the address and the port of an attach, in this order.
     */
    private static @NotNull List<JBTextField> attachFields(@NotNull JComponent root) {
        var fields = UIUtil.findComponentsOfType(root, AttachFieldAndPreviewLabel.class).stream()
                .map(preview -> UIUtil.findComponentOfType(preview, JBTextField.class))
                .toList();
        assertEquals("the address and the port", 2, fields.size());
        return fields;
    }

    /**
     * Asserts that the given field, at its preferred width, shows the given text whole, as its text or as its
     * placeholder: it is at least as wide as a field of the same font which Swing sizes to that text, with its insets
     * and the caret after it.
     */
    private static void assertShowsWhole(@NotNull JBTextField field, @NotNull String text) {
        var sizedToText = new JBTextField(text);
        sizedToText.setFont(field.getFont());
        int width = field.getPreferredSize().width;
        int needed = sizedToText.getPreferredSize().width;
        assertTrue(text + " needs a width of " + needed + ", the field has " + width, width >= needed);
    }

    private @NotNull DAPRunConfiguration create() {
        // DAPConfigurationType is not public: found by its id
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull(type);
        var factory = type.getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory)
                .getConfiguration();
    }
}
