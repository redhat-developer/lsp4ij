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
package com.redhat.devtools.lsp4ij.settings.ui;

import com.intellij.ui.ScrollPaneFactory;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.components.BorderLayoutPanel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The inputs of the command of a language server in a table, below its command: what each input is, and its value,
 * which the user fills in (#2368). The inputs themselves come from the template of the language server, so rows are
 * neither added nor removed.
 */
public class InputsTablePanel extends BorderLayoutPanel {

    private final TableView<InputRow> table;
    // Read by an installer, off the event dispatch thread, to know whether an input exists
    private volatile @NotNull List<UserDefinedInput> inputs = List.of();
    private final List<Runnable> changeListeners = new ArrayList<>();

    /**
     * An input and its value, as the table shows it: the user edits the value in place.
     */
    private static final class InputRow {

        private final @NotNull UserDefinedInput input;
        private @NotNull String value;

        private InputRow(@NotNull UserDefinedInput input, @NotNull String value) {
            this.input = input;
            this.value = value;
        }
    }

    public InputsTablePanel() {
        ColumnInfo<?, ?>[] columns = {new InputColumn(), new ValueColumn()};
        ListTableModel<InputRow> model = new ListTableModel<>(columns, new ArrayList<>(), 0);
        table = new TableView<>(model);
        // A value which is being edited is kept when the user goes to another field, as Apply
        table.putClientProperty("terminateEditOnFocusLost", Boolean.TRUE);
        model.addTableModelListener(e -> changeListeners.forEach(Runnable::run));
        addToCenter(ScrollPaneFactory.createScrollPane(table));
    }

    /**
     * Shows the given inputs, with their values.
     *
     * @param inputs the inputs of the command.
     * @param values the values of the inputs, by their id.
     */
    public void setInputs(@NotNull List<UserDefinedInput> inputs, @NotNull Map<String, String> values) {
        this.inputs = List.copyOf(inputs);
        table.setVisibleRowCount(Math.max(1, inputs.size()));
        table.getListTableModel().setItems(inputs.stream()
                .map(input -> new InputRow(input, values.getOrDefault(input.id(), "")))
                .collect(Collectors.toCollection(ArrayList::new)));
    }

    /**
     * Returns the inputs which the table shows. It may be called from any thread.
     *
     * @return the inputs of the command, empty if it has none.
     */
    public @NotNull List<UserDefinedInput> getInputs() {
        return inputs;
    }

    /**
     * Returns the values of the inputs, by their id, without the inputs which are empty.
     *
     * @return the values of the inputs which have one, by their id, in the order of the table.
     */
    public @NotNull Map<String, String> getValues() {
        return table.getListTableModel().getItems().stream()
                .filter(row -> !CommandUtils.isEmptyInputValue(row.value))
                .collect(Collectors.toMap(row -> row.input.id(), row -> row.value, (first, second) -> first,
                        LinkedHashMap::new));
    }

    /**
     * Sets the value of the input of the given id.
     *
     * @param id    the id of the input.
     * @param value the value of the input.
     * @return true if the table has an input of that id, and false otherwise.
     */
    public boolean setValue(@NotNull String id, @NotNull String value) {
        var items = table.getListTableModel().getItems();
        for (int row = 0; row < items.size(); row++) {
            if (items.get(row).input.id().equals(id)) {
                // Through the model, which tells the listeners
                table.getListTableModel().setValueAt(value, row, 1);
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the table, which shows the problems of the inputs.
     *
     * @return the table.
     */
    public @NotNull TableView<?> getTable() {
        return table;
    }

    /**
     * Adds a listener which runs when the inputs or a value change.
     *
     * @param listener the listener.
     */
    public void addChangeListener(@NotNull Runnable listener) {
        changeListeners.add(listener);
    }

    /**
     * The column of what an input is: its description, and whether it is optional or set by the installer.
     */
    private static final class InputColumn extends ColumnInfo<InputRow, String> {

        private InputColumn() {
            super(LanguageServerBundle.message("language.server.inputs.column.input"));
        }

        @Override
        public @Nullable String valueOf(InputRow row) {
            var input = row.input;
            if (input.filledByInstaller()) {
                return LanguageServerBundle.message("language.server.inputs.installer", input.description());
            }
            return input.optional()
                    ? LanguageServerBundle.message("language.server.inputs.optional", input.description())
                    : input.description();
        }

        @Override
        public @NotNull TableCellRenderer getRenderer(InputRow row) {
            // How the command takes the input, so that the user can find it there
            var renderer = new DefaultTableCellRenderer();
            renderer.setToolTipText(LanguageServerBundle.message("language.server.inputs.tooltip",
                    UserDefinedInput.reference(row.input.id())));
            return renderer;
        }
    }

    /**
     * The column of the value of an input, which the user edits.
     */
    private static final class ValueColumn extends ColumnInfo<InputRow, String> {

        private ValueColumn() {
            super(LanguageServerBundle.message("language.server.inputs.column.value"));
        }

        @Override
        public @Nullable String valueOf(InputRow row) {
            return row.value;
        }

        @Override
        public void setValue(InputRow row, String value) {
            row.value = value != null ? value : "";
        }

        @Override
        public boolean isCellEditable(InputRow row) {
            return true;
        }
    }
}
