/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.console.explorer;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.ui.JBColor;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.WrapLayout;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.PauseServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartWithDebugServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.StopServerAction;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.Scrollable;
import javax.swing.SwingConstants;
import javax.swing.event.PopupMenuEvent;
import javax.swing.event.PopupMenuListener;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.KeyboardFocusManager;
import java.awt.Rectangle;
import java.awt.event.KeyEvent;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The Info tab of a language server or of one of its processes in the LSP Consoles: its state, the actions for it, and
 * its setup, which only the settings page changes (#3066).
 */
@ApiStatus.Internal
public class LanguageServerInfoPanel extends JPanel implements Scrollable {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerInfoPanel.class);

    private static final int GAP = 8;
    private static final String ERROR = "error";
    private static final String STATE = "state";
    private static final String TRACE = "trace";
    private static final Color WARNING_FOREGROUND =
            JBColor.namedColor("Label.warningForeground", new JBColor(0xA46704, 0xBA9752));

    private final @NotNull LanguageServerExplorer explorer;
    private final @NotNull DefaultMutableTreeNode node;
    private final @NotNull Runnable showErrors;
    private final Map<String, JTextArea> texts = new HashMap<>();
    private @Nullable LanguageServerInfo shown;
    private @Nullable JButton firstButton;
    // Kept, as the texts are, when another part changes
    private final ComboBox<ServerTrace> traceLevels = new ComboBox<>(ServerTrace.values());
    private boolean updatesTraceLevels;
    private boolean traceListOpen;

    /**
     * @param explorer   the tree of the language servers.
     * @param node       the node of the language server, or of the process, which this tab shows.
     * @param showErrors selects the tab "Errors" of the process.
     */
    public LanguageServerInfoPanel(@NotNull LanguageServerExplorer explorer,
                                   @NotNull DefaultMutableTreeNode node,
                                   @NotNull Runnable showErrors) {
        super(new VerticalLayout(JBUI.scale(GAP)));
        this.explorer = explorer;
        this.node = node;
        this.showErrors = showErrors;
        traceLevels.setName(TRACE);
        traceLevels.setToolTipText(LanguageServerBundle.message("lsp.console.info.trace.tooltip"));
        traceLevels.addActionListener(event -> {
            // The arrow keys go through the levels while the list is open: the one on which it closes counts
            if (!traceListOpen && !updatesTraceLevels) {
                setTraceLevel(traceLevels.getSelectedItem());
            }
        });
        traceLevels.addPopupMenuListener(new PopupMenuListener() {
            private @Nullable Object openedOn;

            @Override
            public void popupMenuWillBecomeVisible(PopupMenuEvent event) {
                traceListOpen = true;
                openedOn = traceLevels.getSelectedItem();
            }

            @Override
            public void popupMenuCanceled(PopupMenuEvent event) {
                if (openedOn instanceof ServerTrace level) {
                    selectTraceLevel(level);
                }
            }

            @Override
            public void popupMenuWillBecomeInvisible(PopupMenuEvent event) {
                if (!traceListOpen) {
                    return;
                }
                traceListOpen = false;
                if (EventQueue.getCurrentEvent() instanceof KeyEvent key && key.getKeyCode() == KeyEvent.VK_ESCAPE) {
                    // The combo box of the IDE closes its list on Escape without telling that it was canceled
                    popupMenuCanceled(event);
                }
                // No choice if it is the same: the level can have changed while the list was open, as in the settings
                var level = traceLevels.getSelectedItem() == openedOn ? null : traceLevels.getSelectedItem();
                // Once the list is closed, as it goes, and comes back, with the update
                ApplicationManager.getApplication().invokeLater(() -> {
                    setTraceLevel(level);
                    update();
                }, ModalityState.any(), unused -> explorer.isDisposed());
            }
        });
        setBorder(JBUI.Borders.empty(12));
        update();
    }

    /**
     * Shows the current state and setup, if they changed.
     */
    public void update() {
        if (traceListOpen) {
            // Which would close: it updates the tab once the user closed it
            return;
        }
        var info = createInfo();
        if (info.equals(shown)) {
            return;
        }
        shown = info;
        boolean hadFocus = UIUtil.isFocusAncestor(this);
        String focused = hadFocus ? KeyboardFocusManager.getCurrentKeyboardFocusManager().getFocusOwner().getName()
                : null;
        var oldTexts = Map.copyOf(texts);
        texts.clear();
        removeAll();
        firstButton = null;
        add(createHeader(info));
        if (info.error() != null) {
            add(createError(info.error(), info.inErrors(), oldTexts));
        }
        if (!info.actions().isEmpty()) {
            add(createButtons(info.actions()));
        }
        // A disabled language server starts with no file, which the line for no process promises
        if (info.processes() != null && !(info.processes().isEmpty() && info.state() != null)) {
            add(createProcesses(info.processes()));
        }
        addRows(info.trace(), info.rows(), oldTexts);
        revalidate();
        repaint();
        if (hadFocus) {
            // The first button if the one which had the focus, as the one of Stop, is gone
            var next = focused == null ? null : UIUtil.uiTraverser(this)
                    .filter(component -> focused.equals(component.getName()))
                    .traverse().first();
            if (next == null) {
                next = firstButton;
            }
            if (next != null) {
                next.requestFocusInWindow();
            }
        }
    }

    private @NotNull LanguageServerInfo createInfo() {
        try {
            return node instanceof LanguageServerProcessTreeNode process ? LanguageServerInfo.of(process)
                    : LanguageServerInfo.of((LanguageServerTreeNode) node);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            // The client features of a plugin: the tree, and the other tabs, go on
            LOGGER.warn("Error while getting the info of the language server '{}'", getServerId(), e);
            return new LanguageServerInfo(getServerId(), LanguageServerBundle.message("lsp.console.info.failed"), null,
                    false, List.of(), null, null, List.of());
        }
    }

    /**
     * Returns what this tab shows.
     */
    public @Nullable LanguageServerInfo getInfo() {
        return shown;
    }

    private @NotNull JComponent createHeader(@NotNull LanguageServerInfo info) {
        var header = createLine();
        var name = new JBLabel(info.name());
        name.setIcon(getIcon());
        name.setFont(name.getFont().deriveFont(Font.BOLD));
        header.add(name);
        if (info.state() != null) {
            header.add(createState(info));
        }
        var editSettings = LanguageServerBundle.message("action.lsp.console.explorer.edit.server.text");
        header.add(createLink(editSettings,
                () -> LanguageServerListConfigurable.showServer(explorer.getProject(), getServerId())));
        return header;
    }

    /**
     * Creates the line of the state, whose first part is green while the process runs, red when it failed, and yellow
     * when it isn't installed, as its icon is.
     */
    private @NotNull JComponent createState(@NotNull LanguageServerInfo info) {
        var state = new SimpleColoredComponent();
        state.setName(STATE);
        state.setOpaque(false);
        state.setIpad(JBUI.emptyInsets());
        int end = info.state().indexOf(LanguageServerInfo.SEPARATOR);
        state.append(end < 0 ? info.state() : info.state().substring(0, end), getStateAttributes(info));
        if (end >= 0) {
            state.append(info.state().substring(end), SimpleTextAttributes.GRAYED_ATTRIBUTES);
        }
        return state;
    }

    private @NotNull SimpleTextAttributes getStateAttributes(@NotNull LanguageServerInfo info) {
        if (isNotInstalled()) {
            return new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, WARNING_FOREGROUND);
        }
        if (info.error() != null) {
            return SimpleTextAttributes.ERROR_ATTRIBUTES;
        }
        boolean started = node instanceof LanguageServerProcessTreeNode process && !process.isDisabled()
                && process.getServerStatus() == ServerStatus.started;
        return started ? new SimpleTextAttributes(SimpleTextAttributes.STYLE_PLAIN, UIUtil.getLabelSuccessForeground())
                : SimpleTextAttributes.GRAYED_ATTRIBUTES;
    }

    private boolean isNotInstalled() {
        return node instanceof LanguageServerProcessTreeNode process
                && process.getServerStatus() == ServerStatus.not_installed;
    }

    /**
     * Creates the box which says why the process doesn't run, with the link to its errors.
     */
    private @NotNull JComponent createError(@NotNull String error, boolean inErrors,
                                            @NotNull Map<String, JTextArea> oldTexts) {
        boolean notInstalled = isNotInstalled();
        var box = new JPanel(new BorderLayout(JBUI.scale(GAP), 0));
        box.setBackground(notInstalled ? JBUI.CurrentTheme.Banner.WARNING_BACKGROUND
                : JBUI.CurrentTheme.Banner.ERROR_BACKGROUND);
        box.setBorder(JBUI.Borders.compound(JBUI.Borders.customLine(notInstalled
                        ? JBUI.CurrentTheme.Banner.WARNING_BORDER_COLOR : JBUI.CurrentTheme.Banner.ERROR_BORDER_COLOR),
                JBUI.Borders.empty(GAP)));
        box.add(createText(ERROR, error, oldTexts), BorderLayout.CENTER);
        if (inErrors) {
            var link = createLink(LanguageServerBundle.message("lsp.console.see.errors.text"), showErrors);
            link.setVerticalAlignment(SwingConstants.TOP);
            box.add(link, BorderLayout.EAST);
        }
        return box;
    }

    private static @NotNull ActionLink createLink(@NotNull String text, @NotNull Runnable action) {
        var link = new ActionLink(text, event -> {
            action.run();
        });
        link.setName(text);
        return link;
    }

    private @Nullable Icon getIcon() {
        return node instanceof LanguageServerProcessTreeNode process ? process.getIcon()
                : ((LanguageServerTreeNode) node).getIcon();
    }

    private @NotNull String getServerId() {
        var definition = node instanceof LanguageServerProcessTreeNode process
                ? process.getLanguageServer().getServerDefinition()
                : ((LanguageServerTreeNode) node).getServerDefinition();
        return definition.getId();
    }

    private @NotNull JComponent createButtons(@NotNull List<String> actionIds) {
        var buttons = createLine();
        for (String actionId : actionIds) {
            var presentation = ActionManager.getInstance().getAction(actionId).getTemplatePresentation();
            var button = new JButton(presentation.getText(), presentation.getIcon());
            button.setName(actionId);
            button.setToolTipText(presentation.getDescription());
            button.addActionListener(event -> perform(actionId));
            buttons.add(button);
            if (firstButton == null) {
                firstButton = button;
            }
        }
        return buttons;
    }

    private void perform(@NotNull String actionId) {
        if (explorer.isDisposed()) {
            return;
        }
        if (EnableAndStartServerAction.ACTION_ID.equals(actionId)) {
            EnableAndStartServerAction.enableAndStart(node, explorer.getProject());
        } else if (node instanceof LanguageServerProcessTreeNode process) {
            // The language server which the node shows now, as another one can have taken it over
            var languageServer = process.getLanguageServer();
            switch (actionId) {
                case RestartWithDebugServerAction.ACTION_ID ->
                        RestartWithDebugServerAction.askAndRestart(process::getLanguageServer);
                case RestartServerAction.ACTION_ID -> RestartServerAction.restart(languageServer);
                case StopServerAction.ACTION_ID -> languageServer.stopAndDisable();
                case PauseServerAction.ACTION_ID -> languageServer.stop();
                default -> throw new IllegalArgumentException(actionId);
            }
        }
    }

    private void setTraceLevel(@Nullable Object selected) {
        // Not once the process is gone, as while the list was open: the level would be for its next run
        if (!explorer.isDisposed() && node instanceof LanguageServerProcessTreeNode process
                && selected instanceof ServerTrace level && createInfo().trace() != null) {
            process.getLanguageServer().setServerTraceForThisRun(level);
            // The tab "LSP Trace" says whether the trace is off
            process.refresh();
        }
    }

    private void selectTraceLevel(@NotNull ServerTrace level) {
        updatesTraceLevels = true;
        try {
            traceLevels.setSelectedItem(level);
        } finally {
            updatesTraceLevels = false;
        }
    }

    private @NotNull JComponent createTraceLevel(@NotNull LanguageServerInfo.TraceLevel trace) {
        selectTraceLevel(trace.level());
        var line = createLine();
        line.add(traceLevels);
        if (trace.onlyThisRun()) {
            line.add(new JBLabel(LanguageServerBundle.message("lsp.console.info.trace.only.this.run"),
                    UIUtil.ComponentStyle.REGULAR, UIUtil.FontColor.BRIGHTER));
        }
        return line;
    }

    private @NotNull JComponent createProcesses(@NotNull List<LanguageServerInfo.ProcessRow> processes) {
        if (processes.isEmpty()) {
            return new JBLabel(LanguageServerBundle.message("lsp.console.info.no.process"),
                    UIUtil.ComponentStyle.REGULAR, UIUtil.FontColor.BRIGHTER);
        }
        var list = new JPanel(new VerticalLayout(JBUI.scale(GAP / 2)));
        list.setOpaque(false);
        for (var process : processes) {
            var line = createLine();
            line.add(new JBLabel(process.node().getIcon()));
            line.add(createLink(process.name(), () -> explorer.selectAndExpand(process.node())));
            line.add(new JBLabel(process.state(), UIUtil.ComponentStyle.REGULAR, UIUtil.FontColor.BRIGHTER));
            list.add(line);
        }
        return list;
    }

    private void addRows(@Nullable LanguageServerInfo.TraceLevel trace, @NotNull List<LanguageServerInfo.Row> rows,
                         @NotNull Map<String, JTextArea> oldTexts) {
        Map<JBLabel, JComponent> lines = new LinkedHashMap<>();
        if (trace != null) {
            lines.put(new JBLabel(LanguageServerBundle.message("language.server.trace")), createTraceLevel(trace));
        }
        for (var row : rows) {
            var label = new JBLabel(row.label());
            label.setVerticalAlignment(JBLabel.TOP);
            lines.put(label, createText(row.label(), row.value(), oldTexts));
        }
        int width = lines.keySet().stream().mapToInt(label -> label.getPreferredSize().width).max().orElse(0);
        lines.forEach((label, value) -> {
            label.setPreferredSize(new Dimension(width, label.getPreferredSize().height));
            label.setLabelFor(value instanceof JTextArea ? value : traceLevels);
            var line = new JPanel(new BorderLayout(JBUI.scale(GAP), 0));
            line.setOpaque(false);
            line.add(label, BorderLayout.WEST);
            line.add(value, BorderLayout.CENTER);
            add(line);
        });
    }

    /**
     * Creates a line whose components go on in the next one when the view is narrow.
     */
    private static @NotNull JPanel createLine() {
        var line = new JPanel(new WrapLayout(FlowLayout.LEFT, JBUI.scale(GAP), 0));
        line.setOpaque(false);
        // Without the gap with which the layout starts, so that the line starts where the others do
        line.setBorder(JBUI.Borders.emptyLeft(-GAP));
        return line;
    }

    /**
     * Creates a text which wraps, and which can be selected and copied. A text which didn't change keeps its component,
     * and so its selection.
     */
    private @NotNull JTextArea createText(@NotNull String name, @NotNull String text,
                                          @NotNull Map<String, JTextArea> oldTexts) {
        var old = oldTexts.get(name);
        var area = old != null && old.getText().equals(text) ? old : new JTextArea(text);
        texts.put(name, area);
        area.setName(name);
        area.setEditable(false);
        area.setLineWrap(true);
        area.setWrapStyleWord(true);
        area.setOpaque(false);
        area.setBorder(JBUI.Borders.empty());
        area.setFont(UIUtil.getLabelFont());
        area.setForeground(UIUtil.getLabelForeground());
        return area;
    }

    @Override
    public void setBounds(int x, int y, int width, int height) {
        boolean widthChanged = width != getWidth();
        super.setBounds(x, y, width, height);
        if (widthChanged) {
            // The height of the lines which wrap depends on the width, which they know only now
            doLayout();
            for (var line : getComponents()) {
                line.doLayout();
            }
            revalidate();
        }
    }

    @Override
    public @NotNull Dimension getPreferredScrollableViewportSize() {
        return getPreferredSize();
    }

    @Override
    public int getScrollableUnitIncrement(@NotNull Rectangle visible, int orientation, int direction) {
        return JBUI.scale(16);
    }

    @Override
    public int getScrollableBlockIncrement(@NotNull Rectangle visible, int orientation, int direction) {
        return visible.height;
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return false;
    }
}
