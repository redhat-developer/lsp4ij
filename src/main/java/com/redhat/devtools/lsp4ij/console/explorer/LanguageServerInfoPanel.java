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
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.panels.VerticalLayout;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.WrapLayout;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.PauseServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.StopServerAction;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.Scrollable;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Rectangle;
import java.util.List;

/**
 * The Info tab of a language server or of one of its processes in the LSP Consoles: its state, the actions for it, and
 * its setup, which only the settings page changes (#3066).
 */
@ApiStatus.Internal
public class LanguageServerInfoPanel extends JPanel implements Scrollable {

    private static final int GAP = 8;

    private final @NotNull LanguageServerExplorer explorer;
    private final @NotNull DefaultMutableTreeNode node;
    private final @NotNull Runnable showErrors;
    private @Nullable LanguageServerInfo shown;
    private @Nullable JButton firstButton;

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
        setBorder(JBUI.Borders.empty(12));
        update();
    }

    /**
     * Shows the current state and setup, if they changed.
     */
    public void update() {
        var info = node instanceof LanguageServerProcessTreeNode process ? LanguageServerInfo.of(process)
                : LanguageServerInfo.of((LanguageServerTreeNode) node);
        if (info.equals(shown)) {
            return;
        }
        shown = info;
        boolean hadFocus = UIUtil.isFocusAncestor(this);
        removeAll();
        firstButton = null;
        add(createHeader(info));
        if (info.error() != null) {
            add(createText(info.error()));
        }
        if (!info.actions().isEmpty()) {
            add(createButtons(info.actions()));
        }
        if (info.processes() != null) {
            add(createProcesses(info.processes()));
        }
        addRows(info.rows());
        revalidate();
        repaint();
        if (hadFocus && firstButton != null) {
            // The button which had it, as the one of Stop, is gone
            firstButton.requestFocusInWindow();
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
            header.add(new JBLabel(info.state(), UIUtil.ComponentStyle.REGULAR, UIUtil.FontColor.BRIGHTER));
        }
        if (info.error() != null) {
            header.add(new ActionLink(LanguageServerBundle.message("lsp.console.see.errors.text"), event -> {
                showErrors.run();
            }));
        }
        var editSettings = LanguageServerBundle.message("action.lsp.console.explorer.edit.server.text");
        header.add(new ActionLink(editSettings, event -> {
            LanguageServerListConfigurable.showServer(explorer.getProject(), getServerId());
        }));
        return header;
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
                case RestartServerAction.ACTION_ID -> RestartServerAction.restart(languageServer);
                case StopServerAction.ACTION_ID -> languageServer.stopAndDisable();
                case PauseServerAction.ACTION_ID -> languageServer.stop();
                default -> throw new IllegalArgumentException(actionId);
            }
        }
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
            line.add(new ActionLink(process.name(), event -> {
                explorer.selectAndExpand(process.node());
            }));
            line.add(new JBLabel(process.state(), UIUtil.ComponentStyle.REGULAR, UIUtil.FontColor.BRIGHTER));
            list.add(line);
        }
        return list;
    }

    private void addRows(@NotNull List<LanguageServerInfo.Row> rows) {
        var labels = rows.stream().map(row -> new JBLabel(row.label())).toList();
        int width = labels.stream().mapToInt(label -> label.getPreferredSize().width).max().orElse(0);
        for (int i = 0; i < rows.size(); i++) {
            var label = labels.get(i);
            label.setVerticalAlignment(JBLabel.TOP);
            label.setPreferredSize(new Dimension(width, label.getPreferredSize().height));
            var value = createText(rows.get(i).value());
            label.setLabelFor(value);
            var line = new JPanel(new BorderLayout(JBUI.scale(GAP), 0));
            line.setOpaque(false);
            line.add(label, BorderLayout.WEST);
            line.add(value, BorderLayout.CENTER);
            add(line);
        }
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
     * Creates a text which wraps, and which can be selected and copied.
     */
    private static @NotNull JTextArea createText(@NotNull String text) {
        var area = new JTextArea(text);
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
