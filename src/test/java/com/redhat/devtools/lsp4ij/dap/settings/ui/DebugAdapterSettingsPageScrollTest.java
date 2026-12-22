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

import com.intellij.openapi.ui.DialogPanel;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.EditorTextField;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.scale.JBUIScale;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerConfigurable;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JRadioButton;
import javax.swing.JScrollPane;
import javax.swing.JTabbedPane;
import javax.swing.JViewport;
import javax.swing.SwingUtilities;
import javax.swing.text.BadLocationException;
import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.util.List;

/**
 * The settings page of a debug adapter (Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol),
 * which doesn't scroll, and the dialog of a new debug adapter, show all of a tab when they are small: its content
 * scrolls inside the tab, below the tab headers (#2561). As in the tabs of a language server, a tab of fields is in a
 * scroll pane, and the Installer tab, whose JSON editor fills it and scrolls itself, is not, as a scroll pane around a
 * JSON editor breaks its keyboard navigation (#655). The Configuration tab, of fields and of a JSON editor, fills the
 * tab while it is high enough for its fields, its JSON editor taking the rest of it, and scrolls otherwise, at its
 * minimum height, so that the JSON editor never grows to the height of its text in the scroll pane. Its fields are the
 * same for both debug modes (#2558): only the comment of the check box which starts the debug adapter is shown for an
 * attach only.
 */
public class DebugAdapterSettingsPageScrollTest extends BasePlatformTestCase {

    private static final String SERVER_TAB = "dap.settings.editor.server.tab";
    private static final String MAPPINGS_TAB = "dap.settings.editor.mappings.tab";
    private static final String CONFIGURATION_TAB = "dap.settings.editor.configuration.tab";
    private static final String INSTALLER_TAB = "dap.settings.editor.installer.tab";

    private UserDefinedDebugAdapterServerDefinition server;
    private DebugAdapterServerConfigurable configurable;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (configurable != null) {
                configurable.disposeUIResources();
            }
            if (server != null) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTabsScrollButTheInstallerTabWhoseJsonEditorFillsIt() {
        var builder = new FormPanelBuilder();
        var newDebugAdapterPanel = new DebugAdapterServerPanel(builder, null,
                DebugAdapterServerPanel.EditionMode.NEW_USER_DEFINED, getProject());
        Disposer.register(getTestRootDisposable(), newDebugAdapterPanel);

        for (JComponent page : List.of(settingsPage(), builder.getPanel())) {
            JTabbedPane tabs = mainTabs(page);
            for (String tabKey : List.of(SERVER_TAB, MAPPINGS_TAB, CONFIGURATION_TAB)) {
                assertInstanceOf(tab(tabs, tabKey), JScrollPane.class);
            }
            Component installerTab = tab(tabs, INSTALLER_TAB);
            List<EditorTextField> editors = UIUtil.findComponentsOfType((JComponent) installerTab,
                    EditorTextField.class);
            assertFalse("The Installer tab has a JSON editor", editors.isEmpty());
            for (EditorTextField editor : editors) {
                assertNull("The JSON editor of the Installer tab is in a scroll pane",
                        SwingUtilities.getAncestorOfClass(JScrollPane.class, editor));
            }
        }
    }

    public void testASmallPageScrollsTheServerTabBelowTheTabHeaders() {
        JComponent page = settingsPage();
        JTabbedPane tabs = mainTabs(page);
        JViewport viewport = select(tabs, SERVER_TAB);

        // As high as the fields of the Server tab, which the name of the debug adapter and the tab headers take room
        // from
        layOut(page, viewport.getView().getPreferredSize().height);

        assertTrue("The tabs, with their headers, end at " + bottomIn(page, tabs) + ", within the page, "
                + page.getHeight() + " high", bottomIn(page, tabs) <= page.getHeight());
        assertScrolls(viewport);
    }

    public void testTheJsonEditorOfTheConfigurationTabTakesTheRestOfALargeTab() {
        JComponent page = settingsPage();
        JTabbedPane tabs = mainTabs(page);
        JViewport viewport = select(tabs, CONFIGURATION_TAB);

        // Higher than the page would like to be, as a large Settings dialog
        layOut(page, page.getPreferredSize().height + JBUIScale.scale(200));

        assertEquals("The content fills the Configuration tab, without scrolling",
                viewport.getExtentSize().height, viewport.getViewSize().height);
        EditorTextField editor = shownJsonEditor((JComponent) viewport.getView());
        assertTrue("The JSON editor, " + editor.getHeight() + " high, takes what the fields of the tab leave: more "
                + "than the " + editor.getPreferredSize().height + " it would like",
                editor.getHeight() > editor.getPreferredSize().height);
        assertTrue("The JSON editor ends at " + bottomIn(viewport, editor) + ", within the tab, "
                + viewport.getHeight() + " high", bottomIn(viewport, editor) <= viewport.getHeight());
    }

    public void testALongLineOfTheJsonEditorDoesNotScrollTheConfigurationTabSideways() {
        JComponent page = settingsPage();
        JTabbedPane tabs = mainTabs(page);
        JViewport viewport = select(tabs, CONFIGURATION_TAB);
        // DAP parameters with a line far wider than the tab, as a long path of a program, which the JSON editor wraps
        shownJsonEditor((JComponent) viewport.getView())
                .setText("{\"program\": \"" + "/a/long/path".repeat(40) + "\"}");

        layOut(page, page.getPreferredSize().height + JBUIScale.scale(200));

        assertEquals("The content takes the width of the Configuration tab, without scrolling sideways",
                viewport.getExtentSize().width, viewport.getViewSize().width);
    }

    public void testASmallConfigurationTabScrollsWithoutGrowingTheJsonEditorToItsText() {
        JComponent page = settingsPage();
        JTabbedPane tabs = mainTabs(page);
        JViewport viewport = select(tabs, CONFIGURATION_TAB);
        var content = (JComponent) viewport.getView();
        // As the JSON editor of DAP parameters whose text is far higher than the tab
        shownJsonEditor(content).setPreferredSize(new Dimension(JBUIScale.scale(400), JBUIScale.scale(2000)));

        // Smaller than the minimum height of the content of the Configuration tab
        layOut(page, content.getMinimumSize().height);

        assertScrolls(viewport);
        assertEquals("The content scrolls at its minimum height, the JSON editor at its own minimum height, not as "
                + "high as its text", content.getMinimumSize().height, viewport.getViewSize().height);
    }

    public void testTheConfigurationTabOfAnAttachNeedsOnlyTheCommentOfTheCheckBoxMore() {
        JComponent page = settingsPage();
        var content = (JComponent) select(mainTabs(page), CONFIGURATION_TAB).getView();
        int launchHeight = content.getMinimumSize().height;
        Component commentRow = startServerCommentRow(content);
        assertFalse("a launch has no use for the comment", commentRow.isVisible());

        UIUtil.findComponentsOfType(content, JRadioButton.class).stream()
                .filter(button -> DAPBundle.message("dap.settings.editor.configuration.debug.mode.attach")
                        .equals(button.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The Configuration tab has the Attach debug mode"))
                .doClick();

        // One form, whose fields of an attach are disabled for a launch, rather than hidden (#2558): only the comment
        // of the check box, which says what an attach does, takes its own height
        assertTrue(commentRow.isVisible());
        assertEquals(launchHeight + commentRow.getMinimumSize().height, content.getMinimumSize().height);
    }

    /**
     * Returns the row of the form of the Configuration tab which has the comment of the check box which starts the
     * debug adapter, found by its text.
     */
    private static @NotNull Component startServerCommentRow(@NotNull JComponent configurationTab) {
        String text = DAPBundle.message("dap.settings.editor.configuration.attach.startServer.comment");
        Component comment = UIUtil.findComponentsOfType(configurationTab, JEditorPane.class).stream()
                .filter(pane -> text.equals(textOf(pane).replaceAll("\\s+", " ").trim()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No comment " + text));
        // The form, the outermost panel which the Kotlin UI DSL lays out in the tab: the comment itself is one too
        DialogPanel form = null;
        for (Container parent = comment.getParent(); parent != null && parent != configurationTab;
             parent = parent.getParent()) {
            if (parent instanceof DialogPanel panel) {
                form = panel;
            }
        }
        assertNotNull("The Configuration tab has a form", form);
        // The row which is aligned with the text of the check box, in the form
        Component row = comment;
        while (row.getParent() != form) {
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

    /**
     * Returns the settings page of a user-defined debug adapter, with its four tabs, as the Debug Adapter Protocol
     * settings show it.
     */
    private @NotNull JComponent settingsPage() {
        server = new UserDefinedDebugAdapterServerDefinition("settings-page-scroll", "Settings page", "dlv dap",
                List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        configurable = new DebugAdapterServerConfigurable(server, () -> {}, getProject());
        JComponent page = configurable.createComponent();
        assertNotNull(page);
        configurable.reset();
        return page;
    }

    /**
     * Lays out the page at the width of the settings and at the given height, as a Settings dialog of that size shows
     * it.
     */
    private static void layOut(@NotNull JComponent page, int height) {
        page.setSize(JBUIScale.scale(760), height);
        layOut((Component) page);
    }

    /**
     * Selects the tab of the given title, which is in a scroll pane, and returns its viewport.
     */
    private static @NotNull JViewport select(@NotNull JTabbedPane tabs, @NotNull String titleKey) {
        Component tab = tab(tabs, titleKey);
        assertInstanceOf(tab, JScrollPane.class);
        tabs.setSelectedComponent(tab);
        return ((JScrollPane) tab).getViewport();
    }

    /**
     * Returns the JSON editor of the DAP parameters of the Configuration tab.
     */
    private static @NotNull EditorTextField shownJsonEditor(@NotNull JComponent configurationTab) {
        List<EditorTextField> editors = UIUtil.findComponentsOfType(configurationTab, EditorTextField.class).stream()
                .filter(DebugAdapterSettingsPageScrollTest::isShown)
                .toList();
        assertEquals("The Configuration tab shows one JSON editor of the DAP parameters", 1, editors.size());
        return editors.getFirst();
    }

    private static void assertScrolls(@NotNull JViewport viewport) {
        assertTrue("The content of the tab, " + viewport.getViewSize().height + " high, scrolls in the tab, "
                        + viewport.getExtentSize().height + " high",
                viewport.getViewSize().height > viewport.getExtentSize().height);
    }

    private static @NotNull JTabbedPane mainTabs(@NotNull JComponent page) {
        return UIUtil.findComponentsOfType(page, JBTabbedPane.class).stream()
                .filter(tabs -> SwingUtilities.getAncestorOfClass(JTabbedPane.class, tabs) == null)
                .findFirst()
                .orElseThrow(() -> new AssertionError("The page has no tabs"));
    }

    private static @NotNull Component tab(@NotNull JTabbedPane tabs, @NotNull String titleKey) {
        int index = tabs.indexOfTab(DAPBundle.message(titleKey));
        assertTrue("The page has the tab " + titleKey, index >= 0);
        return tabs.getComponentAt(index);
    }

    /**
     * Returns the bottom of the given component in the given ancestor.
     */
    private static int bottomIn(@NotNull Component ancestor, @NotNull Component component) {
        return SwingUtilities.convertPoint(component.getParent(), component.getLocation(), ancestor).y
                + component.getHeight();
    }

    /**
     * Returns whether the component and all its parents are visible.
     */
    private static boolean isShown(@NotNull Component component) {
        for (Component c = component; c != null; c = c.getParent()) {
            if (!c.isVisible()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Lays out the given component and all its descendants at their current sizes, as a window would.
     */
    private static void layOut(@NotNull Component component) {
        if (component instanceof Container container) {
            container.doLayout();
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
    }
}
