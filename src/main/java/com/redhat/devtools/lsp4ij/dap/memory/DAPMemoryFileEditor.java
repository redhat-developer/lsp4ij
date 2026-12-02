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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.colors.EditorColors;
import com.intellij.openapi.editor.colors.EditorColorsManager;
import com.intellij.openapi.editor.colors.EditorFontType;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.fileEditor.FileEditorState;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.JTable;
import javax.swing.JViewport;
import javax.swing.table.DefaultTableCellRenderer;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Font;
import java.awt.Point;
import java.beans.PropertyChangeListener;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.ADDRESS_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.BYTES_PER_ROW;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_ASCII_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_HEX_COLUMN;

/**
 * The editor of a Memory view (#2112): a table of the memory around a memory reference, a row of 16 bytes at a time,
 * in hexadecimal and in ASCII, which reads its pages with 'readMemory' as it shows them. It opens on the row of the
 * memory reference.
 */
public class DAPMemoryFileEditor extends UserDataHolderBase implements FileEditor {

    private final @NotNull DAPMemoryFile file;
    private final @NotNull MemoryPageCache cache;
    private final @NotNull MemoryTableModel model;
    private final @NotNull JBTable table;
    private final @NotNull JBLabel status = new JBLabel();
    private final @NotNull JPanel component = new JPanel(new BorderLayout());
    private final @NotNull CompletableFuture<Void> referenceShown = new CompletableFuture<>();
    private volatile boolean disposed;

    public DAPMemoryFileEditor(@NotNull DAPMemoryFile file) {
        this.file = file;
        this.cache = new MemoryPageCache(file::getClient, file.getMemoryReference(), this::pageRead);
        this.model = new MemoryTableModel(cache);
        this.table = createTable(model);
        var actions = new DefaultActionGroup(new RefreshAction());
        var toolbar = ActionManager.getInstance().createActionToolbar("DAPMemoryView", actions, true);
        toolbar.setTargetComponent(table);
        var north = new JPanel(new BorderLayout());
        north.add(toolbar.getComponent(), BorderLayout.WEST);
        north.add(status, BorderLayout.CENTER);
        component.add(north, BorderLayout.NORTH);
        component.add(ScrollPaneFactory.createScrollPane(table), BorderLayout.CENTER);
        showReference();
    }

    /**
     * Reads the page of the memory reference first: its address aligns the rows, which then show the memory reference.
     */
    private void showReference() {
        status.setText(DAPBundle.message("dap.memory.reading"));
        cache.page(0).thenAccept(page -> ApplicationManager.getApplication().invokeLater(() -> {
            if (disposed) {
                return;
            }
            model.setReferenceAddress(page.address());
            model.fireTableDataChanged();
            status.setText(page.error() != null ? page.error() : "");
            int row = model.getReferenceRow();
            int column = FIRST_HEX_COLUMN - model.getRowOffset(row);
            table.changeSelection(row, column, false, false);
            // The row of the memory reference in the middle of the view, which starts at a row
            if (table.getParent() instanceof JViewport viewport) {
                int rowHeight = table.getRowHeight();
                int visibleRows = Math.max(1, viewport.getExtentSize().height / rowHeight);
                viewport.setViewPosition(new Point(0, Math.max(0, row - visibleRows / 2) * rowHeight));
            }
            referenceShown.complete(null);
        }, ModalityState.any()));
    }

    private void pageRead(int index) {
        ApplicationManager.getApplication().invokeLater(() -> {
            if (!disposed) {
                model.pageRead(index);
            }
        }, ModalityState.any());
    }

    private @NotNull JBTable createTable(@NotNull MemoryTableModel model) {
        var table = new JBTable(model);
        Font font = EditorColorsManager.getInstance().getGlobalScheme().getFont(EditorFontType.PLAIN);
        table.setFont(font);
        table.getTableHeader().setFont(font);
        table.getTableHeader().setReorderingAllowed(false);
        table.getTableHeader().setDefaultRenderer(new HeaderRenderer());
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setCellSelectionEnabled(true);
        table.setShowGrid(false);
        table.setStriped(false);
        var metrics = table.getFontMetrics(font);
        table.setRowHeight(metrics.getHeight() + JBUI.scale(4));
        int gap = JBUI.scale(8);
        for (int column = 0; column < model.getColumnCount(); column++) {
            int width;
            // A cell is as wide as its text, with the gap before it which the renderer leaves (gapBefore)
            if (column == ADDRESS_COLUMN) {
                width = metrics.stringWidth("0000000000000000") + 2 * gap;
            } else if (column < FIRST_ASCII_COLUMN) {
                width = metrics.stringWidth("00") + gap + gapBefore(column);
            } else {
                width = metrics.charWidth('W') + JBUI.scale(2) + gapBefore(column);
            }
            var tableColumn = table.getColumnModel().getColumn(column);
            tableColumn.setMinWidth(width);
            tableColumn.setPreferredWidth(width);
            tableColumn.setMaxWidth(width);
        }
        table.setDefaultRenderer(Object.class, new MemoryCellRenderer());
        return table;
    }

    /**
     * Returns the gap before the text of the cells of the given column: before the addresses, between the halves of
     * a row, and before the ASCII characters.
     */
    private static int gapBefore(int column) {
        return column == ADDRESS_COLUMN || column == FIRST_HEX_COLUMN + BYTES_PER_ROW / 2 || column == FIRST_ASCII_COLUMN ?
                JBUI.scale(8) : 0;
    }

    /**
     * Draws the bytes in the editor font: the hexadecimal and the ASCII ones centred, the addresses, the
     * non-printable characters and the unreadable bytes quiet, and the row of the memory reference highlighted.
     */
    private final class MemoryCellRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(table, value, isSelected, hasFocus, row, column);
            setFont(table.getFont());
            setHorizontalAlignment(column == ADDRESS_COLUMN ? LEFT : CENTER);
            if (!isSelected) {
                boolean quiet = column == ADDRESS_COLUMN || ".".equals(value) || "?".equals(value) || "??".equals(value);
                setForeground(quiet ? UIUtil.getContextHelpForeground() : table.getForeground());
                Color reference = EditorColorsManager.getInstance().getGlobalScheme().getColor(EditorColors.CARET_ROW_COLOR);
                setBackground(row == model.getReferenceRow() && reference != null ? reference : table.getBackground());
            }
            setBorder(JBUI.Borders.emptyLeft(gapBefore(column)));
            setToolTipText(model.getError(row));
            return this;
        }
    }

    /**
     * Draws the header as the cells, without the padding of the default header, which the narrow columns of the bytes
     * have no room for.
     */
    private static final class HeaderRenderer extends DefaultTableCellRenderer {

        @Override
        public Component getTableCellRendererComponent(JTable table, Object value, boolean isSelected, boolean hasFocus,
                                                       int row, int column) {
            super.getTableCellRendererComponent(table, value, false, false, row, column);
            setFont(table.getFont());
            setHorizontalAlignment(column == ADDRESS_COLUMN ? LEFT : CENTER);
            setForeground(UIUtil.getContextHelpForeground());
            setBackground(table.getTableHeader().getBackground());
            setBorder(JBUI.Borders.emptyLeft(gapBefore(column)));
            return this;
        }
    }

    /**
     * Reads the memory again, as it is now.
     */
    private final class RefreshAction extends DumbAwareAction {

        RefreshAction() {
            super(DAPBundle.message("dap.memory.refresh"), DAPBundle.message("dap.memory.refresh.description"),
                    AllIcons.Actions.Refresh);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            cache.clear();
            model.fireTableDataChanged();
        }
    }

    /**
     * Returns the rows of the view.
     *
     * @return the rows of the view.
     */
    @TestOnly
    public @NotNull MemoryTableModel getModel() {
        return model;
    }

    /**
     * Returns a future which completes once the view shows the memory reference.
     *
     * @return a future which completes once the view shows the memory reference.
     */
    @TestOnly
    public @NotNull CompletableFuture<Void> getReferenceShown() {
        return referenceShown;
    }

    @Override
    public @NotNull JComponent getComponent() {
        return component;
    }

    @Override
    public @Nullable JComponent getPreferredFocusedComponent() {
        return table;
    }

    @Override
    public @NotNull String getName() {
        return DAPBundle.message("dap.memory.editor.name");
    }

    @Override
    public @NotNull VirtualFile getFile() {
        return file;
    }

    @Override
    public void setState(@NotNull FileEditorState state) {
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public boolean isValid() {
        return !disposed;
    }

    @Override
    public void addPropertyChangeListener(@NotNull PropertyChangeListener listener) {
    }

    @Override
    public void removePropertyChangeListener(@NotNull PropertyChangeListener listener) {
    }

    @Override
    public void dispose() {
        disposed = true;
    }
}
