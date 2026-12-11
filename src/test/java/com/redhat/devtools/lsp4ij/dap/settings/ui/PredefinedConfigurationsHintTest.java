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
 * The drop-down of the debug configurations of the debug mode shows only while the debug adapter has predefined
 * configurations of that debug mode. Otherwise a hint says that it has none, with a link to how to provide them,
 * instead of an empty drop-down (#2567). The one form of both debug modes (#2558) shows the hint of the debug mode
 * which is selected.
 */
public class PredefinedConfigurationsHintTest extends BasePlatformTestCase {

    private DebugAdapterServerPanel panel;
    private JPanel component;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = FormBuilder.createFormBuilder();
        panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED,
                getProject());
        component = builder.getPanel();
    }

    public void testADebugAdapterWithoutConfigurationsShowsTheHintInsteadOfTheDropDown() {
        panel.refreshLaunchConfigurations(List.of());

        assertFalse(dropDownShown());
        assertEquals(List.of("no predefined launch configurations"), hintsShown());
        panel.setDebugMode(DebugMode.ATTACH);
        assertFalse(dropDownShown());
        assertEquals(List.of("no predefined attach configurations"), hintsShown());
    }

    public void testTheHintOfTheSettingsSaysWhatARunConfigurationUses() {
        // A run configuration shows them read only, and has a hint of its own
        panel.refreshLaunchConfigurations(List.of());

        // The settings don't keep the DAP parameters which are edited there (#2558)
        for (DebugMode debugMode : DebugMode.values()) {
            panel.setDebugMode(debugMode);
            assertTrue(debugMode.name(), shownHintText().contains(
                    "a run configuration uses the default DAP parameters, or its own with Edit DAP parameters"));
        }
    }

    public void testADebugAdapterWithConfigurationsShowsTheDropDown() {
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("launch.json", "Launch", "{}", DebugMode.LAUNCH),
                new LaunchConfiguration("attach.json", "Attach", "{}", DebugMode.ATTACH)));

        for (DebugMode debugMode : DebugMode.values()) {
            panel.setDebugMode(debugMode);
            assertTrue(debugMode.name(), dropDownShown());
            assertEmpty(debugMode.name(), hintsShown());
        }
    }

    public void testADebugAdapterWithOnlyAnAttachConfigurationShowsTheHintForTheLaunch() {
        panel.refreshLaunchConfigurations(List.of(
                new LaunchConfiguration("attach.json", "Attach", "{}", DebugMode.ATTACH)));

        // It opens in the Attach debug mode, whose drop-down shows
        assertEquals(DebugMode.ATTACH, panel.getDebugMode());
        assertTrue(dropDownShown());
        assertEmpty(hintsShown());
        panel.setDebugMode(DebugMode.LAUNCH);
        assertFalse(dropDownShown());
        assertEquals(List.of("no predefined launch configurations"), hintsShown());
    }

    /**
     * Returns whether the drop-down of the debug configurations, with its label, is shown.
     */
    private boolean dropDownShown() {
        var label = label(panel.getDebugMode() == DebugMode.ATTACH
                ? "dap.settings.editor.configuration.attach.use"
                : "dap.settings.editor.configuration.launch.use");
        assertNotNull(label.getLabelFor());
        assertEquals("the drop-down follows its label", label.isVisible(), label.getLabelFor().isVisible());
        return label.isVisible();
    }

    /**
     * Returns which hints of a debug adapter without predefined configurations are shown.
     */
    private @NotNull List<String> hintsShown() {
        return List.of("no predefined launch configurations", "no predefined attach configurations").stream()
                .filter(text -> isShown(hint(text)))
                .toList();
    }

    private @NotNull String shownHintText() {
        return UIUtil.findComponentsOfType(component, JEditorPane.class).stream()
                .filter(this::isShown)
                .map(pane -> pane.getText().replaceAll("\\s+", " "))
                .filter(text -> text.contains("no predefined"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No hint is shown"));
    }

    private @NotNull JEditorPane hint(@NotNull String text) {
        var panes = UIUtil.findComponentsOfType(component, JEditorPane.class).stream()
                // The HTML of the hint breaks its lines between words
                .filter(pane -> pane.getText().replaceAll("\\s+", " ").contains(text))
                .toList();
        assertEquals("one hint " + text, 1, panes.size());
        return panes.get(0);
    }

    /**
     * Returns whether the given component and its parents are visible up to the Configuration tab, which isn't the
     * selected tab.
     */
    private boolean isShown(@NotNull Component hint) {
        for (Component c = hint; c != null && !(c.getParent() instanceof JTabbedPane); c = c.getParent()) {
            if (!c.isVisible()) {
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
