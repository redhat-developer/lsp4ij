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
import com.intellij.util.ui.FormBuilder;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPSettingsEditor;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.awt.*;
import java.util.Arrays;
import java.util.stream.IntStream;

/**
 * The parameters of the Launch and of the Attach debug mode are cards which only the Debug Mode radio buttons switch,
 * without tab headers: the shown parameters are always those of the selected, saved mode (#2551). With tabs, a click
 * on the tab of the other mode showed its parameters, while the radio button, which is saved, kept its mode.
 */
public class DebugModeCardsTest extends BasePlatformTestCase {

    private DebugAdapterServerPanel panel;
    private JPanel component;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = FormBuilder.createFormBuilder();
        panel = new DebugAdapterServerPanel(builder, null, DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, getProject());
        component = builder.getPanel();
    }

    public void testTheParametersOfTheModesHaveNoTabs() {
        // The tabs of the panel (Server, Mappings, Configuration, Installer) and of the Mappings tab remain, but no tab
        // is named after a mode
        var tabTitles = UIUtil.findComponentsOfType(component, JTabbedPane.class).stream()
                .flatMap(tabs -> IntStream.range(0, tabs.getTabCount()).mapToObj(tabs::getTitleAt))
                .toList();
        assertFalse(tabTitles.toString(), tabTitles.isEmpty());
        assertDoesntContain(tabTitles, "Launch", "Attach");
    }

    public void testTheDebugModeShowsTheCardOfItsParameters() {
        panel.setDebugMode(DebugMode.ATTACH);
        assertTrue("the Attach mode must show the attach card", showsTheAttachCard(component));

        panel.setDebugMode(DebugMode.LAUNCH);
        assertFalse("the Launch mode must show the launch card", showsTheAttachCard(component));

        panel.setDebugMode(DebugMode.ATTACH);
        assertTrue("the Attach mode must show the attach card again", showsTheAttachCard(component));
    }

    public void testASavedAttachConfigurationOpensOnTheAttachCard() {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        var configuration = create();

        configuration.setDebugMode(DebugMode.ATTACH);
        editor.resetFrom(configuration);
        assertTrue("a saved Attach configuration must open on the attach card", showsTheAttachCard(editor.getComponent()));

        configuration.setDebugMode(DebugMode.LAUNCH);
        editor.resetFrom(configuration);
        assertFalse("a saved Launch configuration must open on the launch card", showsTheAttachCard(editor.getComponent()));
    }

    /**
     * Returns whether the visible card of the parameters is the one of the Attach mode, the only one with the previews
     * of the address and the port.
     */
    private static boolean showsTheAttachCard(@NotNull JComponent root) {
        var cards = UIUtil.findComponentsOfType(root, JPanel.class).stream()
                .filter(panel -> panel.getLayout() instanceof CardLayout)
                .toList();
        assertEquals("one panel of cards", 1, cards.size());
        var visibleCards = Arrays.stream(cards.get(0).getComponents())
                .filter(Component::isVisible)
                .toList();
        assertEquals("one visible card", 1, visibleCards.size());
        var visibleCard = visibleCards.get(0);
        return visibleCard instanceof JComponent card
                && !UIUtil.findComponentsOfType(card, AttachFieldAndPreviewLabel.class).isEmpty();
    }

    private @NotNull DAPRunConfiguration create() {
        // DAPConfigurationType is not public: found by its id
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull(type);
        var factory = type.getConfigurationFactories()[0];
        return (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test", factory).getConfiguration();
    }
}
