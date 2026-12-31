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
package com.redhat.devtools.lsp4ij.settings.runtimes;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.Configurable;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.ui.ColoredTableCellRenderer;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.ToolbarDecorator;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTextArea;
import com.intellij.ui.table.TableView;
import com.intellij.util.ui.ColumnInfo;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.ListTableModel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes;
import com.redhat.devtools.lsp4ij.installation.download.NodejsInstallation;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JTable;
import javax.swing.table.TableCellRenderer;
import java.awt.Dimension;
import java.io.IOException;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.intellij.openapi.util.text.StringUtil.escapeXmlEntities;

/**
 * The page Runtimes below the one of the language servers: the runtimes, as Node.js, which the language servers and
 * debug adapters need, with their versions, and where they are found (#3007). LSP4IJ can download Node.js, and remove
 * what it downloaded (#3017).
 */
@ApiStatus.Internal
public class RuntimesConfigurable implements SearchableConfigurable, Configurable.NoScroll {

    private static final Logger LOGGER = LoggerFactory.getLogger(RuntimesConfigurable.class);

    @NonNls
    public static final String ID = "LanguageServers.Runtimes";

    // Those of the columns before the path, in their order, which their texts need
    private static final int[] COLUMN_WIDTHS = {80, 78, 88, 104};
    // The one of the path, and of the servers, which get most of the rest
    private static final int WIDE_COLUMN_WIDTH = 500;

    private final @NotNull Project project;
    private @Nullable TableView<RuntimeRow> table;
    // Below the table: the servers whose runtime isn't known (#3010)
    private @Nullable JBTextArea unknownServers;
    // The lookup which runs, whose result shows; only on the EDT
    private @Nullable ProgressIndicator lookup;
    private @NotNull Future<?> lookupTask = CompletableFuture.completedFuture(null);

    public RuntimesConfigurable(@NotNull Project project) {
        this.project = project;
    }

    @Override
    public @NotNull @NonNls String getId() {
        return ID;
    }

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return LanguageServerBundle.message("runtimes.title");
    }

    @Override
    public @NotNull JComponent createComponent() {
        table = new TableView<>(new ListTableModel<>(
                new Column("runtimes.column.runtime", row -> row.runtime().runtime()),
                new Column("runtimes.column.version", row -> Objects.requireNonNullElse(row.runtime().version(), "")),
                new Column("runtimes.column.needed",
                        row -> Objects.requireNonNullElse(row.runtime().neededVersion(), "")),
                new Column("runtimes.column.state", row -> getStateText(row.runtime().state()),
                        row -> getStateIcon(row.runtime().state())),
                new Column("runtimes.column.path", row -> getPathText(row.runtime())),
                new Column("runtimes.column.used.by", row -> String.join(", ", row.usedBy()))));
        for (int column = 0; column < table.getColumnCount(); column++) {
            var tableColumn = table.getColumnModel().getColumn(column);
            if (column < COLUMN_WIDTHS.length) {
                tableColumn.setMinWidth(JBUI.scale(COLUMN_WIDTHS[column]));
                tableColumn.setPreferredWidth(JBUI.scale(COLUMN_WIDTHS[column]));
            } else {
                tableColumn.setPreferredWidth(JBUI.scale(WIDE_COLUMN_WIDTH));
            }
        }
        // It wraps the names, and stays visible also without a text, as it needs its width to know its height
        unknownServers = new JBTextArea() {
            @Override
            public Dimension getMinimumSize() {
                // Not its current width, as it wraps: the tree of the settings could then not be made wider
                return new Dimension(0, super.getMinimumSize().height);
            }
        };
        unknownServers.setEditable(false);
        unknownServers.setLineWrap(true);
        unknownServers.setWrapStyleWord(true);
        unknownServers.setOpaque(false);
        unknownServers.setBorder(JBUI.Borders.empty());
        unknownServers.setFont(JBUI.Fonts.label());
        unknownServers.setForeground(UIUtil.getContextHelpForeground());
        var panel = JBUI.Panels.simplePanel(0, JBUI.scale(8))
                .addToTop(new JBLabel(LanguageServerBundle.message("runtimes.description")))
                .addToCenter(ToolbarDecorator.createDecorator(table)
                        .disableAddAction()
                        .disableRemoveAction()
                        .disableUpDownActions()
                        .addExtraAction(new DownloadAction())
                        .addExtraAction(new RemoveAction())
                        .addExtraAction(new RefreshAction())
                        .createPanel())
                .addToBottom(unknownServers);
        refresh();
        return panel;
    }

    @Override
    public boolean isModified() {
        return false;
    }

    @Override
    public void apply() {
        // Nothing to apply: a download and a removal are done at once
    }

    @Override
    public void disposeUIResources() {
        cancelLookup();
        table = null;
        unknownServers = null;
    }

    private void cancelLookup() {
        if (lookup != null) {
            lookup.cancel();
            lookup = null;
        }
    }

    /**
     * Looks the runtimes up in the background, in place of a lookup which runs. The rows from before stay meanwhile.
     */
    @VisibleForTesting
    void refresh() {
        if (table == null) {
            return;
        }
        cancelLookup();
        var indicator = new EmptyProgressIndicator();
        lookup = indicator;
        table.setPaintBusy(true);
        table.getEmptyText().setText(LanguageServerBundle.message("runtimes.looking.up"));
        lookupTask = ApplicationManager.getApplication().executeOnPooledThread(() -> {
            RuntimesCollector.Runtimes runtimes = null;
            try {
                runtimes = ProgressManager.getInstance()
                        .runProcess(() -> RuntimesCollector.collect(project), indicator);
            } catch (ProcessCanceledException e) {
                if (indicator.isCanceled()) {
                    // The page is closed, or looks up again
                    return;
                }
                // Something else is, as a service which is disposed: the page says that the lookup failed
            } catch (RuntimeException | LinkageError e) {
                LOGGER.warn("Cannot look up the runtimes", e);
            }
            var found = runtimes;
            // Any modality: the page is in a modal dialog, and only its own table changes
            ApplicationManager.getApplication().invokeLater(() -> show(found, indicator), ModalityState.any());
        });
    }

    private void show(@Nullable RuntimesCollector.Runtimes runtimes, @NotNull ProgressIndicator indicator) {
        if (table == null || unknownServers == null || lookup != indicator) {
            return;
        }
        lookup = null;
        table.setPaintBusy(false);
        table.getEmptyText().setText(LanguageServerBundle.message(
                runtimes != null ? "runtimes.empty" : "runtimes.failed"));
        table.getListTableModel().setItems(runtimes != null ? runtimes.rows() : List.of());
        unknownServers.setText(runtimes != null && !runtimes.unknown().isEmpty()
                ? LanguageServerBundle.message("runtimes.unknown", String.join(", ", runtimes.unknown())) : "");
    }

    @VisibleForTesting
    boolean isLookingUp() {
        return lookup != null;
    }

    /**
     * Returns the task of the last lookup, which ends soon after the page is closed.
     */
    @VisibleForTesting
    @NotNull Future<?> getLookupTask() {
        return lookupTask;
    }

    @VisibleForTesting
    @Nullable TableView<RuntimeRow> getTable() {
        return table;
    }

    @VisibleForTesting
    @NotNull String getUnknownServersText() {
        return unknownServers != null ? unknownServers.getText() : "";
    }

    @VisibleForTesting
    static @NotNull String getPathText(@NotNull RuntimeLookup runtime) {
        if (runtime.path() == null) {
            return "";
        }
        if (runtime.shimOf() == null) {
            return runtime.path().toString();
        }
        return runtime.shimTarget() != null
                ? LanguageServerBundle.message("runtimes.path.shim.target", runtime.path(), runtime.shimOf(),
                runtime.shimTarget())
                : LanguageServerBundle.message("runtimes.path.shim", runtime.path(), runtime.shimOf());
    }

    static @NotNull String getStateText(@NotNull RuntimeLookup.State state) {
        return LanguageServerBundle.message(switch (state) {
            case FOUND -> "runtimes.state.found";
            case MISSING -> "runtimes.state.missing";
            case DOES_NOT_RUN -> "runtimes.state.does.not.run";
            case TOO_OLD -> "runtimes.state.too.old";
            case TOO_NEW -> "runtimes.state.too.new";
            case NOT_CHECKED -> "runtimes.state.not.checked";
        });
    }

    static @NotNull Icon getStateIcon(@NotNull RuntimeLookup.State state) {
        return switch (state) {
            case FOUND -> AllIcons.General.InspectionsOK;
            case MISSING, DOES_NOT_RUN -> AllIcons.General.Error;
            case TOO_OLD, TOO_NEW -> AllIcons.General.Warning;
            case NOT_CHECKED -> AllIcons.General.QuestionDialog;
        };
    }

    /**
     * Returns the tooltip of a cell: its text, which can be cut, and why the runtime can't be used, in HTML.
     */
    @VisibleForTesting
    static @Nullable String getTooltip(@NotNull String text, @NotNull RuntimeLookup runtime) {
        String lines = Stream.of(text, Objects.requireNonNullElse(runtime.problem(), ""))
                .filter(line -> !line.isBlank())
                .map(line -> escapeXmlEntities(line).replace("\n", "<br>"))
                .collect(Collectors.joining("<br>"));
        return lines.isEmpty() ? null : "<html>" + lines + "</html>";
    }

    private static final class Column extends ColumnInfo<RuntimeRow, String> {

        private final @NotNull Function<RuntimeRow, @NotNull String> text;
        private final @NotNull Function<RuntimeRow, @Nullable Icon> icon;

        Column(@NotNull @PropertyKey(resourceBundle = LanguageServerBundle.BUNDLE) String key,
               @NotNull Function<RuntimeRow, @NotNull String> text) {
            this(key, text, row -> null);
        }

        Column(@NotNull @PropertyKey(resourceBundle = LanguageServerBundle.BUNDLE) String key,
               @NotNull Function<RuntimeRow, @NotNull String> text,
               @NotNull Function<RuntimeRow, @Nullable Icon> icon) {
            super(LanguageServerBundle.message(key));
            this.text = text;
            this.icon = icon;
        }

        @Override
        public @NotNull String valueOf(@NotNull RuntimeRow row) {
            return text.apply(row);
        }

        @Override
        public @NotNull TableCellRenderer getRenderer(@NotNull RuntimeRow row) {
            return new ColoredTableCellRenderer() {
                @Override
                protected void customizeCellRenderer(@NotNull JTable table, @Nullable Object value, boolean selected,
                                                     boolean hasFocus, int rowIndex, int column) {
                    setIcon(icon.apply(row));
                    append(valueOf(row), SimpleTextAttributes.REGULAR_ATTRIBUTES);
                    setToolTipText(getTooltip(valueOf(row), row.runtime()));
                }
            };
        }
    }

    private @Nullable RuntimeRow getSelectedRow() {
        return table != null ? table.getSelectedObject() : null;
    }

    /**
     * Downloads the runtime of the given row, after a question, and shows it. The question and the progress are in
     * front of the settings.
     */
    @VisibleForTesting
    void download(@NotNull RuntimeRow row) {
        String reason = row.usedBy().isEmpty() ? null
                : LanguageServerBundle.message("runtimes.download.reason.servers", String.join(", ", row.usedBy()));
        String title = LanguageServerBundle.message("runtimes.download.title");
        new Task.Modal(project, title, true) {
            private @Nullable String error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                NodejsInstallation.askAndInstall(row.runtime().neededVersion(), reason, project, indicator,
                        failure -> error = failure);
            }

            @Override
            public void onFinished() {
                if (error != null) {
                    // The settings hide a notification
                    Messages.showErrorDialog(project, error, title);
                }
                refresh();
            }
        }.queue();
    }

    /**
     * Removes the given version, after a question which names the servers that use it.
     */
    @VisibleForTesting
    void remove(@NotNull InstalledRuntimes.InstalledRuntime installed) {
        // It has a row for each range of its servers
        List<String> usedBy = table == null ? List.of() : table.getItems().stream()
                .filter(row -> installed.equals(row.installed()))
                .flatMap(row -> row.usedBy().stream())
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
        String version = installed.version().text();
        String title = LanguageServerBundle.message("runtimes.remove.title", version);
        String question = usedBy.isEmpty()
                ? LanguageServerBundle.message("runtimes.remove.question", version, installed.home())
                : LanguageServerBundle.message("runtimes.remove.question.used", version, installed.home(),
                String.join(", ", usedBy));
        if (Messages.showOkCancelDialog(project, question, title, LanguageServerBundle.message("runtimes.remove.ok"),
                Messages.getCancelButton(), Messages.getQuestionIcon()) != Messages.OK) {
            return;
        }
        new Task.Modal(project, title, true) {
            private @Nullable String error;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    InstalledRuntimes.getInstance().remove(installed, indicator);
                } catch (IOException e) {
                    LOGGER.warn("Cannot remove {}", installed.home(), e);
                    error = Objects.requireNonNullElse(e.getMessage(), e.toString());
                }
            }

            @Override
            public void onFinished() {
                if (error != null) {
                    Messages.showErrorDialog(project,
                            LanguageServerBundle.message("runtimes.remove.failed", version, error), title);
                }
                refresh();
            }
        }.queue();
    }

    private final class DownloadAction extends DumbAwareAction {

        DownloadAction() {
            super(LanguageServerBundle.message("runtimes.download.action"),
                    LanguageServerBundle.message("runtimes.download.description"), AllIcons.Actions.Download);
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var row = getSelectedRow();
            if (row != null && row.runtime().downloadable()) {
                download(row);
            }
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var row = getSelectedRow();
            e.getPresentation().setEnabled(row != null && row.runtime().downloadable() && !isLookingUp());
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }
    }

    private final class RemoveAction extends DumbAwareAction {

        RemoveAction() {
            super(LanguageServerBundle.message("runtimes.remove.action"),
                    LanguageServerBundle.message("runtimes.remove.description"), AllIcons.General.Remove);
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var row = getSelectedRow();
            if (row != null && row.installed() != null) {
                remove(row.installed());
            }
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var row = getSelectedRow();
            e.getPresentation().setEnabled(row != null && row.installed() != null && !isLookingUp());
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }
    }

    private final class RefreshAction extends DumbAwareAction {

        RefreshAction() {
            super(LanguageServerBundle.message("runtimes.refresh"),
                    LanguageServerBundle.message("runtimes.refresh.description"), AllIcons.Actions.Refresh);
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            refresh();
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }
    }
}
