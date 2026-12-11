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
import com.intellij.openapi.editor.ScrollType;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.Container;
import java.awt.Point;
import java.awt.Rectangle;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The page of a DAP run configuration keeps its fields together in a dialog which is narrower than the page, as the
 * Edit Configuration dialog which opens before a run at a fixed size (#2618): no gap above the debug adapter or below
 * the trace, the DAP parameters as high as in a wide dialog, and both links of the hint of the own values. The DAP
 * parameters are as high as their JSON, up to 15 lines, and scroll to their caret beyond.
 */
public class DAPRunConfigurationLayoutTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "dap-run-configuration-layout-test";
    // A user-defined debug adapter which isn't in the settings, whose whole id the drop-down shows
    private static final String MISSING_SERVER_ID = "c34f87cd-6b1d-4f3a-9a6e-2618aa000001";

    private static final String ATTACH = """
            {
              "type": "rdbg",
              "name": "Attach with rdbg",
              "request": "attach",
              "localfs": true,
              "port": 12345
            }""";

    // Where the page is shown, which the test removes again
    private JPanel window;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Ruby Debug", "rdbg", List.of(),
                List.of());
        server.setLaunchConfigurations(List.of(
                new LaunchConfiguration("attach_rdbg", "Attach with rdbg", ATTACH, DebugMode.ATTACH)));
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        Disposer.register(getTestRootDisposable(),
                () -> DebugAdapterManager.getInstance().removeDebugAdapterServer(server));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (window != null) {
                window.removeNotify();
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testANarrowDialogKeepsTheFieldsOfTheDebugAdapterTogether() {
        // As in the issue: an attach with its own copy of the DAP parameters
        var editor = createEditor(attach(SERVER_ID, ATTACH));

        assertTheNarrowPageKeepsItsLayout(editor);
    }

    public void testANarrowDialogKeepsTheFieldsOfAMissingDebugAdapterTogether() {
        // "Missing: <id>" makes the drop-down, and the page, wide
        var editor = createEditor(attach(MISSING_SERVER_ID, ATTACH));

        assertTheNarrowPageKeepsItsLayout(editor);
    }

    public void testANarrowDialogShowsBothLinksOfTheHintOfTheOwnValues() {
        // A copy of its debug adapter with a command of its own, as an earlier LSP4IJ stored it, which the migration
        // leaves as it is when it is shared
        var configuration = attach(SERVER_ID, ATTACH);
        configuration.getOptions().setCopyOfDebugAdapter();
        configuration.setCommand("rdbg --open --port 12345");
        var editor = createEditor(configuration);

        assertTheNarrowPageKeepsItsLayout(editor);

        // The page is laid out at the narrow width
        for (String key : List.of("dap.settings.editor.override.use", "dap.settings.editor.override.convert")) {
            var link = link(editor, key);
            assertTrue(link.getText() + " is shown", link.isVisible());
            assertTrue(link.getText() + " is shown whole", isShownWhole(link, editor.getComponent()));
        }
    }

    public void testANarrowDialogShowsThePortOfAnAttachWithALongAddress() {
        // The address of a reference to the DAP parameters, whose value the field shows next to it
        var configuration = attach(SERVER_ID, """
                {
                  "type": "rdbg",
                  "request": "attach",
                  "host": "a-debug-server-with-a-long-name.build-agents.example.org",
                  "port": 12345
                }""");
        configuration.setAttachAddress("${host}");
        var editor = createEditor(configuration);
        int preferredWidth = editor.getComponent().getPreferredSize().width;

        var page = show(editor, preferredWidth - 150);

        var port = labeled(editor, "dap.settings.editor.configuration.attach.port.field");
        assertTrue("the Port is shown whole", isShownWhole(port, page));
    }

    public void testTheDapParametersAreAsHighAsTheirJson() {
        var editor = createEditor(attach(SERVER_ID, ATTACH));
        show(editor, editor.getComponent().getPreferredSize().width);

        var jsonEditor = editorOf(parameters(editor));
        assertEquals("every line shows", jsonEditor.getContentComponent().getHeight(),
                jsonEditor.getScrollingModel().getVisibleArea().height);
        assertFalse("no scroll bar", jsonEditor.getScrollPane().getVerticalScrollBar().isVisible());
    }

    public void testLongerDapParametersScrollToTheirCaret() {
        String parameters = IntStream.range(0, 40)
                .mapToObj(i -> "  \"key" + i + "\": " + i)
                .collect(Collectors.joining(",\n", "{\n", "\n}"));
        var editor = createEditor(attach(SERVER_ID, parameters));
        show(editor, editor.getComponent().getPreferredSize().width);

        var jsonEditor = editorOf(parameters(editor));
        int lineHeight = jsonEditor.getLineHeight();
        assertEquals("15 lines of the 42 show", 15 * lineHeight,
                jsonEditor.getScrollingModel().getVisibleArea().height);
        assertTrue("a scroll bar", jsonEditor.getScrollPane().getVerticalScrollBar().isVisible());

        // As the editor scrolls when the caret moves, by the keyboard or as you type, at once rather than by an
        // animation, which a timer runs
        jsonEditor.getScrollingModel().disableAnimation();
        jsonEditor.getCaretModel().moveToOffset(jsonEditor.getDocument().getTextLength());
        jsonEditor.getScrollingModel().scrollToCaret(ScrollType.MAKE_VISIBLE);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        Rectangle visible = jsonEditor.getScrollingModel().getVisibleArea();
        Point caret = jsonEditor.visualPositionToXY(jsonEditor.getCaretModel().getVisualPosition());
        assertTrue("it scrolled: " + visible, visible.y > 0);
        assertTrue("the caret at " + caret + " is in " + visible,
                visible.y <= caret.y && caret.y + lineHeight <= visible.y + visible.height);
    }

    // Helpers

    /**
     * Asserts that the page of the given editor, laid out narrower than its preferred width, at the height of its
     * content, has its fields where it has them when it is wide enough, and that none is cut off.
     */
    private void assertTheNarrowPageKeepsItsLayout(@NotNull DAPSettingsEditor editor) {
        int preferredWidth = editor.getComponent().getPreferredSize().width;
        var wide = Layout.of(editor, show(editor, preferredWidth + 200));
        // The switch in the issue is sudden, between 575 and 615 points
        var narrow = Layout.of(editor, show(editor, preferredWidth - 150));

        assertEquals("no gap above the debug adapter", wide.debugAdapter().y, narrow.debugAdapter().y);
        assertEquals("the DAP parameters are as high", wide.json().height, narrow.json().height);
        assertEquals("no space below the trace", wide.spaceBelowTrace(), narrow.spaceBelowTrace());
        assertEquals("the trace is where it is in a wide dialog", wide.trace().y, narrow.trace().y);
        var fields = List.of(debugAdapterCombo(editor), parameters(editor), resetLink(editor), traceCombo(editor));
        for (var field : fields) {
            assertTrue(field + " is shown whole", isShownWhole(field, editor.getComponent()));
        }
        assertTrue("the DAP parameters are within the page",
                narrow.json().x + narrow.json().width <= preferredWidth - 150);
    }

    /**
     * The bounds of the fields of a page, in the page.
     */
    private record Layout(@NotNull Rectangle debugAdapter, @NotNull Rectangle json, @NotNull Rectangle trace,
                          int spaceBelowTrace) {

        static @NotNull Layout of(@NotNull DAPSettingsEditor editor, @NotNull JComponent page) {
            var trace = traceCombo(editor);
            Rectangle traceBounds = boundsIn(trace, page);
            // The form of the page, whose last row is the trace
            Rectangle form = boundsIn(trace.getParent(), page);
            return new Layout(boundsIn(debugAdapterCombo(editor), page), boundsIn(parameters(editor), page),
                    traceBounds, form.y + form.height - (traceBounds.y + traceBounds.height));
        }
    }

    private @NotNull DAPRunConfiguration attach(@NotNull String serverId, @NotNull String parameters) {
        var factory = DAPConfigurationType.getInstance().getConfigurationFactories()[0];
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject())
                .createConfiguration("Debug Ruby", factory)
                .getConfiguration();
        configuration.setServerId(serverId);
        configuration.setAttachConfigurationId("attach_rdbg");
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachConfiguration(parameters);
        return configuration;
    }

    private @NotNull DAPSettingsEditor createEditor(@NotNull DAPRunConfiguration configuration) {
        var editor = new DAPSettingsEditor(getProject());
        Disposer.register(getTestRootDisposable(), editor);
        editor.resetFrom(configuration);
        return editor;
    }

    /**
     * Shows the page of the given editor at the given width, as the dialog does: higher than its content, which is as
     * high as its preferred height, with "Before launch" below it, and with a peer for the editor of the DAP
     * parameters, which has none without one.
     *
     * @return the page.
     */
    private @NotNull JComponent show(@NotNull DAPSettingsEditor editor, int width) {
        JComponent page = editor.getComponent();
        if (window == null) {
            window = new JPanel(new BorderLayout());
            window.add(page, BorderLayout.CENTER);
            window.addNotify();
        }
        // Twice: the editor of the DAP parameters wraps its lines at the width which it gets
        for (int i = 0; i < 2; i++) {
            window.setSize(width, page.getPreferredSize().height + 300);
            layOut(window);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        }
        layOut(window);
        return page;
    }

    private static void layOut(@NotNull Component component) {
        component.doLayout();
        if (component instanceof Container container) {
            for (Component child : container.getComponents()) {
                layOut(child);
            }
        }
    }

    private static @NotNull Rectangle boundsIn(@NotNull Component component, @NotNull Component page) {
        return SwingUtilities.convertRectangle(component.getParent(), component.getBounds(), page);
    }

    /**
     * Returns true if the given component is within each of its parents up to the page, which would otherwise cut it
     * off.
     */
    private static boolean isShownWhole(@NotNull Component component, @NotNull Component page) {
        Rectangle bounds = component.getBounds();
        for (Container parent = component.getParent(); parent != null && parent != page.getParent();
             parent = parent.getParent()) {
            if (!new Rectangle(0, 0, parent.getWidth(), parent.getHeight()).contains(bounds)) {
                return false;
            }
            bounds = SwingUtilities.convertRectangle(parent, bounds, parent.getParent());
        }
        return true;
    }

    private static @NotNull JComponent labeled(@NotNull DAPSettingsEditor editor, @NotNull String labelKey) {
        String text = DAPBundle.message(labelKey);
        return UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(label -> text.equals(label.getText()) && label.getLabelFor() instanceof JComponent)
                .map(label -> (JComponent) label.getLabelFor())
                .findFirst()
                .orElseThrow(() -> new AssertionError("No field labeled " + text));
    }

    private static @NotNull JComponent debugAdapterCombo(@NotNull DAPSettingsEditor editor) {
        return labeled(editor, "dap.settings.editor.server.field");
    }

    private static @NotNull JComponent traceCombo(@NotNull DAPSettingsEditor editor) {
        return labeled(editor, "dap.settings.editor.server.serverTrace.field");
    }

    private static @NotNull JsonTextField parameters(@NotNull DAPSettingsEditor editor) {
        return (JsonTextField) labeled(editor, "dap.settings.editor.configuration.parameters.field");
    }

    private static @NotNull EditorEx editorOf(@NotNull JsonTextField json) {
        // The one of the text field of the platform, which it creates once it is shown
        return assertInstanceOf(json.getEditor(), EditorEx.class);
    }

    private static @NotNull HyperlinkLabel link(@NotNull DAPSettingsEditor editor, @NotNull String key) {
        String text = DAPBundle.message(key);
        return UIUtil.findComponentsOfType(editor.getComponent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    /**
     * Returns "Reset to the debug configuration", below the own DAP parameters.
     */
    private static @NotNull HyperlinkLabel resetLink(@NotNull DAPSettingsEditor editor) {
        String text = DAPBundle.message("dap.settings.editor.configuration.parameters.reset");
        return UIUtil.findComponentsOfType((JComponent) parameters(editor).getParent(), HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }
}
