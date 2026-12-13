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

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;
import java.util.List;

/**
 * The "Use the launch configuration:" and "Use the attach configuration:" drop-downs show only while the debug adapter
 * has predefined configurations. Otherwise a hint says that it has none, with a link to how to provide them, instead of
 * an empty drop-down (#2567).
 */
public class PredefinedConfigurationsHintTest extends BasePlatformTestCase {

    private DebugAdapterServerPanel panel;
    private JPanel component;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = FormBuilder.createFormBuilder();
        panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, getProject());
        component = builder.getPanel();
    }

    public void testADebugAdapterWithoutConfigurationsShowsTheHintInsteadOfTheDropDowns() {
        panel.refreshLaunchConfigurations(List.of());

        assertEquals(List.of(false, false), dropDownsShown());
        assertEquals(List.of(true, true), hintsShown());
    }

    public void testTheHintOfTheSettingsSaysWhatARunConfigurationUses() {
        // A run configuration shows them read only, and has a hint of its own
        panel.refreshLaunchConfigurations(List.of());

        // The settings don't keep the DAP parameters which are edited there (#2558)
        assertTrue(shownIn(card("dap.settings.editor.configuration.launch.use"),
                "a run configuration uses the default DAP parameters, or its own with Edit DAP parameters"));
        assertTrue(shownIn(card("dap.settings.editor.configuration.attach.use"),
                "a run configuration uses the default DAP parameters, or its own with Edit DAP parameters"));
    }

    public void testADebugAdapterWithConfigurationsShowsTheDropDowns() {
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch", "{}", DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", "{}", DebugMode.ATTACH)));

        assertEquals(List.of(true, true), dropDownsShown());
        assertEquals(List.of(false, false), hintsShown());
    }

    public void testADebugAdapterWithOnlyAnAttachConfigurationShowsTheHintForTheLaunch() {
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("attach.json", "Attach", "{}", DebugMode.ATTACH)));

        assertEquals(List.of(false, true), dropDownsShown());
        assertEquals(List.of(true, false), hintsShown());
    }

    /**
     * Returns whether the launch and the attach drop-downs, with their labels, are shown, in this order.
     */
    private @NotNull List<Boolean> dropDownsShown() {
        return List.of(labelShown("dap.settings.editor.configuration.launch.use"),
                labelShown("dap.settings.editor.configuration.attach.use"));
    }

    private boolean labelShown(@NotNull String key) {
        var label = label(key);
        assertNotNull(key, label.getLabelFor());
        assertEquals("the drop-down follows its label", label.isVisible(), label.getLabelFor().isVisible());
        return label.isVisible();
    }

    /**
     * Returns whether the hints of the launch and the attach card are shown, in this order: a hint is shown when it
     * and its parents up to its card are visible.
     */
    private @NotNull List<Boolean> hintsShown() {
        return List.of(
                shownIn(card("dap.settings.editor.configuration.launch.use"), "no predefined launch configurations"),
                shownIn(card("dap.settings.editor.configuration.attach.use"), "no predefined attach configurations"));
    }

    private @NotNull JComponent card(@NotNull String key) {
        return (JComponent) label(key).getParent();
    }

    private static boolean shownIn(@NotNull JComponent card, @NotNull String text) {
        var panes = UIUtil.findComponentsOfType(card, JEditorPane.class).stream()
                // The HTML of the hint breaks its lines between words
                .filter(pane -> pane.getText().replaceAll("\\s+", " ").contains(text))
                .toList();
        assertEquals("one hint in the card", 1, panes.size());
        for (Component component = panes.get(0); component != card; component = component.getParent()) {
            if (!component.isVisible()) {
                return false;
            }
        }
        return true;
    }

    private @NotNull JBLabel label(@NotNull String key) {
        String text = DAPBundle.message(key);
        var labels = UIUtil.findComponentsOfType(component, JBLabel.class).stream()
                .filter(label -> text.equals(label.getText()))
                .toList();
        assertEquals(text, 1, labels.size());
        return labels.get(0);
    }
}
