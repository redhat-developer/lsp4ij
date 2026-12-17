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
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBTextField;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPSettingsEditor;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTabbedPane;
import javax.swing.SwingUtilities;
import javax.swing.plaf.basic.BasicRadioButtonUI;
import javax.swing.text.BadLocationException;
import java.awt.CardLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Rectangle;
import java.util.List;
import java.util.stream.IntStream;

/**
 * Launch and Attach are one form, as the Transport of a language server (#2558), in the Configuration tab of a debug
 * adapter and in a run configuration: the Debug Mode radio buttons, stacked, with the address and the port of an attach
 * on the line under Attach, aligned with its text, disabled for a launch, and below them, once, the debug configuration
 * of the debug mode and its DAP parameters. Without tabs or cards, the shown parameters are always those of the
 * selected, saved mode (#2551), and the fields of an attach don't move when the debug mode changes: only the comment of
 * the check box which starts the debug adapter is hidden for a launch.
 */
public class DebugModeFormTest extends BasePlatformTestCase {

    private static final String LAUNCH_JSON = "{\"request\": \"launch\"}";
    private static final String ATTACH_JSON = "{\"request\": \"attach\"}";
    private static final String OTHER_LAUNCH_JSON = "{\"request\": \"launch\", \"program\": \"other\"}";
    private static final String EDITED_JSON = "{\"request\": \"launch\", \"program\": \"edited\"}";

    private DebugAdapterServerPanel panel;
    private JPanel component;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = FormBuilder.createFormBuilder();
        panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED,
                getProject());
        Disposer.register(getTestRootDisposable(), panel);
        component = builder.getPanel();
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch", LAUNCH_JSON, DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", ATTACH_JSON, DebugMode.ATTACH)));
    }

    public void testTheParametersOfTheModesHaveNoTabsAndNoCards() {
        // The tabs of the panel (Server, Mappings, Configuration, Installer) and of the Mappings tab remain, but no tab
        // is named after a mode
        var tabTitles = UIUtil.findComponentsOfType(component, JTabbedPane.class).stream()
                .flatMap(tabs -> IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt))
                .toList();
        assertFalse(tabTitles.toString(), tabTitles.isEmpty());
        assertDoesntContain(tabTitles, "Launch", "Attach");
        assertEmpty("no cards", UIUtil.findComponentsOfType(component, JPanel.class).stream()
                .filter(panel -> panel.getLayout() instanceof CardLayout)
                .toList());
    }

    public void testTheDebugConfigurationAndItsDapParametersAreShownOnce() {
        assertEquals("one drop-down of the debug configurations", 1,
                UIUtil.findComponentsOfType(component, JComboBox.class).stream()
                        .filter(combo -> combo.getItemCount() > 0
                                && combo.getItemAt(0) instanceof LaunchConfiguration)
                        .count());
        assertEquals("one editor of the DAP parameters", 1,
                UIUtil.findComponentsOfType(component, JsonTextField.class).stream()
                        .filter(json -> SwingUtilities.isDescendingFrom(json, configurationTab()))
                        .count());
    }

    public void testTheDropDownOfTheSettingsSaysWhatItShows() {
        // Not the tooltip of a run configuration, which refers to the debug configuration which its run uses (#2562)
        var label = label(component, "dap.settings.editor.configuration.debugConfiguration.field");

        assertEquals(DAPBundle.message("dap.settings.editor.configuration.debugConfiguration.tooltip.settings"),
                label.getToolTipText());
        assertEquals(label.getToolTipText(), ((JComponent) label.getLabelFor()).getToolTipText());
    }

    public void testTheDebugModeShowsTheDebugConfigurationsOfItsMode() {
        panel.setDebugMode(DebugMode.ATTACH);
        assertEquals(List.of("attach.json"), debugConfigurationIds());
        assertEquals(ATTACH_JSON, panel.getDapParameters());

        radioButton(component, "dap.settings.editor.configuration.debug.mode.launch").doClick();

        assertEquals(DebugMode.LAUNCH, panel.getDebugMode());
        assertEquals(List.of("launch.json"), debugConfigurationIds());
        assertEquals("launch.json", panel.getDebugConfigurationId());
        assertEquals(LAUNCH_JSON, panel.getDapParameters());
    }

    public void testSwitchingBackToADebugModeBringsBackTheDebugConfigurationAndTheDapParametersEditedInIt() {
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch", LAUNCH_JSON, DebugMode.LAUNCH),
                new LaunchConfiguration("other.json", "Other", OTHER_LAUNCH_JSON, DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", ATTACH_JSON, DebugMode.ATTACH)));
        panel.setDebugMode(DebugMode.LAUNCH);
        panel.setDebugConfigurationId("other.json");
        panel.setDapParameters(EDITED_JSON);

        attachButton(component).doClick();
        assertEquals(ATTACH_JSON, panel.getDapParameters());
        radioButton(component, "dap.settings.editor.configuration.debug.mode.launch").doClick();

        assertEquals("other.json", panel.getDebugConfigurationId());
        assertEquals(EDITED_JSON, panel.getDapParameters());
    }

    public void testSettingTheDebugModeKeepsWhatIsEditedInItAsSwitchingDoes() {
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch", LAUNCH_JSON, DebugMode.LAUNCH),
                new LaunchConfiguration("other.json", "Other", OTHER_LAUNCH_JSON, DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", ATTACH_JSON, DebugMode.ATTACH)));
        panel.setDebugMode(DebugMode.LAUNCH);
        panel.setDebugConfigurationId("other.json");
        panel.setDapParameters(EDITED_JSON);

        // As a plugin may, which the forms of Launch and Attach let keep what each showed
        panel.setDebugMode(DebugMode.LAUNCH);
        assertEquals("other.json", panel.getDebugConfigurationId());
        assertEquals(EDITED_JSON, panel.getDapParameters());
        panel.setDebugMode(DebugMode.ATTACH);
        assertEquals(ATTACH_JSON, panel.getDapParameters());
        panel.setDebugMode(DebugMode.LAUNCH);

        assertEquals("other.json", panel.getDebugConfigurationId());
        assertEquals(EDITED_JSON, panel.getDapParameters());
    }

    public void testOtherDebugConfigurationsForgetTheDapParametersEditedInTheOtherDebugMode() {
        panel.setDebugMode(DebugMode.LAUNCH);
        panel.setDapParameters(EDITED_JSON);
        attachButton(component).doClick();

        // As the debug adapter is reset, or another template is chosen in the dialog of a new one
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch", LAUNCH_JSON, DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", ATTACH_JSON, DebugMode.ATTACH)));
        radioButton(component, "dap.settings.editor.configuration.debug.mode.launch").doClick();

        assertEquals("launch.json", panel.getDebugConfigurationId());
        assertEquals(LAUNCH_JSON, panel.getDapParameters());
    }

    public void testTheFieldsOfAnAttachAreEnabledForAnAttachOnly() {
        panel.setAttachAddress("localhost");
        panel.setAttachPort("4711");

        panel.setDebugMode(DebugMode.LAUNCH);
        assertAttachFieldsEnabled(component, false, false);
        assertTrue("the address of a launch is still shown",
                isVisibleIn(configurationTab(), attachField(component, 0)));
        assertEquals("localhost", panel.getAttachAddress());

        attachButton(component).doClick();
        assertAttachFieldsEnabled(component, true, true);

        // An attach which starts the debug adapter connects to no address and port
        panel.setAttachStartServer(true);
        assertAttachFieldsEnabled(component, true, false);
    }

    public void testTheAddressAndThePortAreOnLinesUnderAttachAlignedWithItsText() {
        layOut(component, 760);
        Rectangle attach = bounds(component, attachButton(component));
        Rectangle address = bounds(component,
                label(component, "dap.settings.editor.configuration.attach.address.field"));
        // In the Configuration tab: the Port of the transport of the Server tab has the same text (#2563)
        Rectangle port = bounds(component, label(configurationTab(),
                "dap.settings.editor.configuration.attach.port.field"));
        Rectangle addressField = bounds(component, attachField(component, 0));
        Rectangle portField = bounds(component, attachField(component, 1));
        Rectangle startServer = bounds(component, startServerCheckBox(component));

        assertTrue("the address follows Attach, on the line under it", address.y >= attach.y + attach.height);
        // On a line of its own, which a narrow dialog can't wrap and cut off
        assertTrue("the port is on the line under the address", port.y >= address.y + address.height);
        assertEquals("the port starts where the address starts", address.x, port.x);
        assertEquals("its field starts where the one of the address starts", addressField.x, portField.x);
        int attachText = attach.x + textOffset(attachButton(component));
        assertEquals("the address starts where the text of Attach starts", attachText, address.x);
        assertEquals("so does the check box which starts the debug adapter", attachText, startServer.x);
        assertTrue("the check box which starts the debug adapter follows the address and the port",
                startServer.y >= port.y + port.height);
    }

    public void testTheCommentOfTheCheckBoxWhichStartsTheDebugAdapterIsShownForAnAttachOnly() {
        panel.setDebugMode(DebugMode.LAUNCH);
        assertFalse("a launch has no use for it", isVisibleIn(configurationTab(), startServerComment(component)));

        attachButton(component).doClick();

        assertTrue(isVisibleIn(configurationTab(), startServerComment(component)));
    }

    public void testTheFieldsOfAnAttachDoNotMoveWhenTheDebugModeChanges() {
        layOut(component, 760);
        JComponent address = label(component, "dap.settings.editor.configuration.attach.address.field");
        Rectangle launchAddress = bounds(component, address);
        Rectangle launchStartServer = bounds(component, startServerCheckBox(component));
        JComponent json = parameters(component);
        int launchJson = bounds(component, json).y;

        attachButton(component).doClick();
        layOut(component, 760);

        assertEquals("the address stays where it is", launchAddress, bounds(component, address));
        assertEquals("so does the check box", launchStartServer, bounds(component, startServerCheckBox(component)));
        // Only the comment of the check box, shown for an attach, moves what is below it, by its own height
        assertEquals("the DAP parameters follow the comment", launchJson + startServerCommentRow().getHeight(),
                bounds(component, json).y);
    }

    public void testASavedAttachConfigurationOpensInTheAttachDebugMode() {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        var configuration = create();

        configuration.setDebugMode(DebugMode.ATTACH);
        editor.resetFrom(configuration);
        assertTrue("a saved Attach configuration must open in the Attach debug mode",
                attachButton(editor.getComponent()).isSelected());
        assertAttachFieldsEnabled(editor.getComponent(), true, true);

        configuration.setDebugMode(DebugMode.LAUNCH);
        editor.resetFrom(configuration);
        assertFalse("a saved Launch configuration must open in the Launch debug mode",
                attachButton(editor.getComponent()).isSelected());
        assertAttachFieldsEnabled(editor.getComponent(), false, false);
    }

    public void testTheFieldsOfAnAttachOfARunConfigurationAreOnTheLineUnderAttach() {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        editor.resetFrom(create());
        JComponent root = editor.getComponent();
        // As wide as the dialog of the run configurations shows it
        layOut(root, 760);

        Rectangle attach = bounds(root, attachButton(root));
        Rectangle address = bounds(root, label(root, "dap.settings.editor.configuration.attach.address.field"));
        Rectangle port = bounds(root, attachField(root, 1));
        assertTrue("the address follows Attach, on the line under it", address.y >= attach.y + attach.height);
        assertTrue("the port, " + (port.x + port.width) + " wide, fits in the page, " + root.getWidth() + " wide",
                port.x + port.width <= root.getWidth());
    }

    private static void assertAttachFieldsEnabled(@NotNull JComponent root, boolean startServer, boolean fields) {
        assertEquals("Start the debug adapter", startServer, startServerCheckBox(root).isEnabled());
        assertEquals("Address", fields, attachField(root, 0).isEnabled());
        assertEquals("Port", fields, attachField(root, 1).isEnabled());
        assertEquals("the label of the address", fields,
                label(root, "dap.settings.editor.configuration.attach.address.field").isEnabled());
    }

    private @NotNull List<String> debugConfigurationIds() {
        @SuppressWarnings("unchecked")
        JComboBox<LaunchConfiguration> combo = (JComboBox<LaunchConfiguration>) UIUtil.findComponentsOfType(component,
                        JComboBox.class).stream()
                .filter(candidate -> candidate.getItemCount() > 0
                        && candidate.getItemAt(0) instanceof LaunchConfiguration)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No drop-down of the debug configurations"));
        return IntStream.range(0, combo.getItemCount()).mapToObj(i -> combo.getItemAt(i).getId()).toList();
    }

    private @NotNull JComponent configurationTab() {
        return (JComponent) parameters(component).getParent();
    }

    private static @NotNull JComponent parameters(@NotNull JComponent root) {
        return (JComponent) label(root, "dap.settings.editor.configuration.parameters.field").getLabelFor();
    }

    private static @NotNull JRadioButton attachButton(@NotNull JComponent root) {
        return radioButton(root, "dap.settings.editor.configuration.debug.mode.attach");
    }

    private static @NotNull JRadioButton radioButton(@NotNull JComponent root, @NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(root, JRadioButton.class).stream()
                .filter(button -> text.equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No radio button " + text));
    }

    private static @NotNull JBCheckBox startServerCheckBox(@NotNull JComponent root) {
        String text = DAPBundle.message("dap.settings.editor.configuration.attach.startServer.field");
        return UIUtil.findComponentsOfType(root, JBCheckBox.class).stream()
                .filter(checkBox -> text.equals(checkBox.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No check box " + text));
    }

    /**
     * Returns the comment of the check box which starts the debug adapter, found by its text.
     */
    private static @NotNull JEditorPane startServerComment(@NotNull JComponent root) {
        String text = DAPBundle.message("dap.settings.editor.configuration.attach.startServer.comment");
        return UIUtil.findComponentsOfType(root, JEditorPane.class).stream()
                .filter(pane -> text.equals(normalize(textOf(pane))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No comment " + text));
    }

    /**
     * Returns the row of the form which has the comment of the check box which starts the debug adapter.
     */
    private @NotNull Component startServerCommentRow() {
        Component row = startServerComment(component);
        while (row.getParent() != configurationTab()) {
            row = row.getParent();
        }
        return row;
    }

    private static @NotNull String textOf(@NotNull JEditorPane pane) {
        try {
            return pane.getDocument().getText(0, pane.getDocument().getLength());
        } catch (BadLocationException e) {
            throw new AssertionError(e);
        }
    }

    private static @NotNull String normalize(@NotNull String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    private static @NotNull JLabel label(@NotNull JComponent root, @NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(root, JLabel.class).stream()
                .filter(label -> text.equals(label.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No label " + text));
    }

    /**
     * Returns the address (0) or the port (1) of an attach.
     */
    private static @NotNull JBTextField attachField(@NotNull JComponent root, int index) {
        var fields = UIUtil.findComponentsOfType(root, AttachFieldAndPreviewLabel.class);
        assertEquals("the address and the port", 2, fields.size());
        return UIUtil.findComponentOfType(fields.get(index), JBTextField.class);
    }

    /**
     * Returns whether the given component and its parents up to the given ancestor are visible.
     */
    private static boolean isVisibleIn(@NotNull Component ancestor, @NotNull Component component) {
        for (Component c = component; c != null && c != ancestor; c = c.getParent()) {
            if (!c.isVisible()) {
                return false;
            }
        }
        return true;
    }

    private static int textOffset(@NotNull JRadioButton button) {
        var icon = button.getIcon();
        if (icon == null && button.getUI() instanceof BasicRadioButtonUI ui) {
            icon = ui.getDefaultIcon();
        }
        return UIUtil.getButtonTextHorizontalOffset(button, button.getPreferredSize(), icon);
    }

    private static @NotNull Rectangle bounds(@NotNull JComponent root, @NotNull Component component) {
        return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), root);
    }

    /**
     * Lays out the given component and all its descendants at the given width and at their preferred height, as a
     * window would.
     */
    private static void layOut(@NotNull JComponent root, int width) {
        root.setSize(width, root.getPreferredSize().height);
        layOut((Component) root);
    }

    private static void layOut(@NotNull Component component) {
        if (component instanceof Container container) {
            container.doLayout();
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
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
