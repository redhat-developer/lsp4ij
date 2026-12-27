/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.ide.BrowserUtil;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.OnePixelDivider;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.openapi.ui.LoadingDecorator;
import com.intellij.ui.CardLayoutPanel;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.OnePixelSplitter;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBPanel;
import com.intellij.ui.components.JBPanelWithEmptyText;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.messages.MessageBusConnection;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.StatusText;
import com.redhat.devtools.lsp4ij.LSP4IJWebsiteUrlConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper.LSPLogMessage;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper.LSPTraceMessage;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.console.actions.ApplyLanguageServerSettingsAction;
import com.redhat.devtools.lsp4ij.console.actions.ResetLanguageServerSettingsAction;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent;
import com.redhat.devtools.lsp4ij.settings.LanguageServerListConfigurable;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablementListener;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.*;
import java.awt.event.ActionListener;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.IntStream;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.invokeLaterIfNeeded;

/**
 * LSP consoles
 */
public class LSPConsoleToolWindowPanel extends SimpleToolWindowPanel implements Disposable {

    public static final String LANGUAGE_SERVERS_TOOL_WINDOW_ID = "Language Servers";
    private final Project project;

    private LanguageServerExplorer explorer;

    private ConsolesPanel consoles;
    private LoadingDecorator loadingDecorator;
    private JPanel rightPanel;
    private JPanel emptyStatePanel;
    private boolean emptyStateVisible;
    private boolean disposed;

    private static final String NAME_VIEW_CONSOLES = "consoles";
    private static final String NAME_VIEW_EMPTY = "empty";

    public LSPConsoleToolWindowPanel(@NotNull Project project) {
        super(false, true);
        this.project = project;
        createUI();
    }

    private static JComponent createSplitPanel(@NotNull JComponent left, @NotNull JComponent right) {
        OnePixelSplitter splitter = new OnePixelSplitter(false, 0.15f);
        splitter.setShowDividerControls(true);
        splitter.setHonorComponentsMinimumSize(true);
        splitter.setFirstComponent(left);
        splitter.setSecondComponent(right);
        return splitter;
    }

    // The node whose detail or console was asked for last, which the right side shows. Each one is shown later, from
    // the background, so that one which was asked for before can come after it (#2910). Used on the EDT only
    private @Nullable DefaultMutableTreeNode nodeToShow;

    // The tabs of the console of a process node
    private static final int TRACES_TAB = 0;
    private static final int LOGS_TAB = 1;
    private static final int ERRORS_TAB = 2;

    // The title of a tab, with the number of its entries when it has some, as "Traces (12)"
    private static @NotNull String getTabTitle(@NotNull String key, int count) {
        String title = LanguageServerBundle.message(key);
        return count > 0 ? LanguageServerBundle.message("lsp.console.tabs.title.count", title, count) : title;
    }

    private static ConsoleViewContentType getContentType(@Nullable MessageType type) {
        if (type == null) {
            return ConsoleViewContentType.LOG_INFO_OUTPUT;
        }
        return switch (type) {
            case Error -> ConsoleViewContentType.LOG_ERROR_OUTPUT;
            case Info -> ConsoleViewContentType.LOG_INFO_OUTPUT;
            case Log -> ConsoleViewContentType.LOG_VERBOSE_OUTPUT;
            case Warning -> ConsoleViewContentType.LOG_WARNING_OUTPUT;
            case Debug -> ConsoleViewContentType.LOG_DEBUG_OUTPUT;
        };
    }

    /**
     * Code copied from <a href="https://github.com/apache/commons-lang/blob/24744a40b2c094945e542b71cc1fbf59caa0d70b/src/main/java/org/apache/commons/lang3/exception/ExceptionUtils.java#L400C5-L407C6">...</a>
     *
     * @param throwable the error exception.
     * @return the stack trace as sting.
     */
    @NotNull
    private static String getStackTrace(@Nullable Throwable throwable) {
        if (throwable == null) {
            return "";
        }
        final StringWriter sw = new StringWriter();
        throwable.printStackTrace(new PrintWriter(sw, true));
        return sw.toString();
    }

    /**
     * Configure language server detail toolbar on the left to provide some action like "Apply", "Reset", etc
     *
     * @param languageServerView the language server view
     */
    private static void configureDetailToolbar(@NotNull LanguageServerView languageServerView) {
        DefaultActionGroup myToolbarActions = new DefaultActionGroup();
        myToolbarActions.add(new ApplyLanguageServerSettingsAction(languageServerView));
        myToolbarActions.add(new ResetLanguageServerSettingsAction(languageServerView));

        JComponent detailComponent = languageServerView.getComponent();
        ActionToolbar tb = ActionManager.getInstance().createActionToolbar("LSP Detail", myToolbarActions, false);
        tb.setTargetComponent(detailComponent);
        tb.getComponent().setBorder(JBUI.Borders.merge(tb.getComponent().getBorder(), JBUI.Borders.customLine(OnePixelDivider.BACKGROUND, 0, 0, 0, 1), true));
        tb.getComponent().setName(ApplyLanguageServerSettingsAction.ACTION_TOOLBAR_COMPONENT_NAME);
        detailComponent.add(tb.getComponent(), BorderLayout.WEST);
    }

    /**
     * Load fields (command, mappings, etc) from each tabs from the given language server definition
     *
     * @param languageServerView the language server view which hosts fields.
     */
    private static void loadDetailPanel(@NotNull LanguageServerView languageServerView) {
        languageServerView.reset();
    }

    /**
     * Sets the Trace setting of the given language server to verbose for its project, as the link of an empty tab
     * "Traces" does: the language server is told with <code>$/setTrace</code>, and the console shows its messages from
     * then on.
     *
     * @param languageServer the language server.
     */
    private static void enableTrace(@NotNull LanguageServerWrapper languageServer) {
        var project = languageServer.getProject();
        if (project.isDisposed()) {
            return;
        }
        var settings = ProjectLanguageServerSettings.getInstance(project);
        var languageServerId = languageServer.getServerDefinition().getId();
        // From a copy of the stored settings: updateSettings takes some of their fields as given
        var existing = settings.getLanguageServerSettings(languageServerId);
        var newSettings = existing != null ? existing.copy() : new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        newSettings.setServerTrace(ServerTrace.verbose);
        settings.updateSettings(languageServerId, newSettings);
    }

    private static ConsoleView createConsoleView(boolean withFolding,
                                                 @NotNull LanguageServerDefinition serverDefinition,
                                                 @NotNull Project project) {
        var builder = new LSPTextConsoleBuilderImpl(withFolding, serverDefinition, project);
        builder.setViewer(true);
        return builder.getConsole();
    }

    /**
     * Show the given message parameters in the tab "Logs" of the LSP console of the given server definition.
     *
     * @param serverDefinition the language server definition.
     * @param params           the message parameters.
     * @param project          the project.
     */
    public static void showLog(@NotNull LanguageServerDefinition serverDefinition,
                               @NotNull MessageParams params,
                               @NotNull Project project) {
        invokeOnPanel(project, panel -> panel.showLog(params, params.getType() == MessageType.Error, serverDefinition));
    }

    /**
     * Show the given message parameters in the tab "Logs" of the LSP console of the given language server.
     *
     * @param languageServer the language server.
     * @param params         the message parameters.
     */
    public static void showLog(@NotNull LanguageServerWrapper languageServer,
                               @NotNull MessageParams params) {
        showLog(languageServer, params, params.getType() == MessageType.Error);
    }

    /**
     * Show the given message parameters in the tab "Logs" of the LSP console of the given language server, and in its
     * tab "Errors" too if they are an error.
     *
     * @param languageServer the language server.
     * @param params         the message parameters.
     * @param error          true if the message is an error, which the tab "Errors" shows too.
     */
    @ApiStatus.Internal
    public static void showLog(@NotNull LanguageServerWrapper languageServer,
                               @NotNull MessageParams params,
                               boolean error) {
        // Through the language server, which keeps the line until the node of its process shows it: the node comes from
        // the status of the language server, which can come after the line, as when the window opens after its start
        // (#2725). The lines show in their order, as only the EDT shows them.
        languageServer.addPendingLog(params, error);
        invokeOnPanel(languageServer.getProject(), panel -> panel.showPendingLogs(languageServer));
    }

    /**
     * Selects the tab "Logs" in the LSP console of the given server definition, or its tab "Errors" if the language
     * server logged nothing since it started and there are errors. It doesn't open the tool window.
     *
     * @param serverDefinition the language server definition.
     * @param project          the project.
     */
    public static void selectLogTab(@NotNull LanguageServerDefinition serverDefinition,
                                    @NotNull Project project) {
        invokeOnPanel(project, panel -> panel.explorer.whenServersAreShown(
                () -> panel.selectLogTab(serverDefinition)));
    }

    /**
     * Selects the tab "Logs" in the LSP console of the language server instance with the given root, or of the given
     * definition if it has none, or the tab "Errors" if the language server logged nothing since it started and there
     * are errors. It doesn't open the tool window.
     *
     * @param serverDefinition the language server definition.
     * @param instanceRoot     the root of the language server instance, or null for a language server without one.
     * @param project          the project.
     */
    public static void selectLogTab(@NotNull LanguageServerDefinition serverDefinition,
                                    @Nullable WorkspaceFolder instanceRoot,
                                    @NotNull Project project) {
        invokeOnPanel(project, panel -> panel.explorer.whenServersAreShown(
                () -> panel.selectLogTab(serverDefinition, instanceRoot)));
    }

    /**
     * Opens the Language Servers tool window on the language server instance with the given root, or on the given
     * definition if it has none.
     *
     * @param serverDefinition the language server definition.
     * @param instanceRoot     the root of the language server instance, or null for a language server without one.
     * @param project          the project.
     * @param log              true to select the tab "Logs", or the tab "Errors" if the language server logged nothing
     *                         since it started and there are errors, as for one which failed, and false to leave the
     *                         tab as it is.
     */
    @ApiStatus.Internal
    public static void showServer(@NotNull LanguageServerDefinition serverDefinition,
                                  @Nullable WorkspaceFolder instanceRoot,
                                  @NotNull Project project,
                                  boolean log) {
        var toolWindow = ToolWindowManager.getInstance(project).getToolWindow(LANGUAGE_SERVERS_TOOL_WINDOW_ID);
        if (toolWindow == null) {
            return;
        }
        toolWindow.activate(null);
        if (log) {
            selectLogTab(serverDefinition, instanceRoot, project);
        } else {
            invokeOnPanel(project, panel -> panel.explorer.whenServersAreShown(
                    () -> panel.selectServer(serverDefinition, instanceRoot)));
        }
    }

    private static void invokeOnPanel(@NotNull Project project,
                                      @NotNull Consumer<LSPConsoleToolWindowPanel> action) {
        // Get the LSP tool window
        var toolWindow = ToolWindowManager.getInstance(project).getToolWindow(LANGUAGE_SERVERS_TOOL_WINDOW_ID);
        if (toolWindow == null) {
            return;
        }
        invokeLaterIfNeeded(() -> {
            // Get the panel of the LSP tool window
            var contentManager = toolWindow.getContentManager();
            var content = contentManager.getContent(0);
            if (content != null && content.getComponent() instanceof LSPConsoleToolWindowPanel panel) {
                action.accept(panel);
            }
        });
    }

    @TestOnly
    boolean hasConsolePanel(@NotNull DefaultMutableTreeNode node) {
        return consoles != null && consoles.getValue(node, false) != null;
    }

    /**
     * Returns the view of the tab "Traces" of the given process node.
     *
     * @param processTreeNode the process node.
     * @return the view of the tab "Traces" of the given process node.
     */
    @TestOnly
    @Nullable ConsoleView getTracesConsoleView(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        return consoleOrErrorPanel != null ? consoleOrErrorPanel.tracesConsoleView : null;
    }

    /**
     * Returns true if the tab "Traces" of the given process node says that the trace is off, rather than showing its
     * console.
     *
     * @param processTreeNode the process node.
     * @return true if the tab "Traces" of the given process node says that the trace is off.
     */
    @TestOnly
    boolean isTraceOffShown(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        return consoleOrErrorPanel != null && consoleOrErrorPanel.traceOffShown;
    }

    /**
     * Returns the text which the tab "Traces" of the given process node shows while the trace is off.
     *
     * @param processTreeNode the process node.
     * @return the text, or null if the process node has no console panel.
     */
    @TestOnly
    @Nullable StatusText getTraceOffText(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        return consoleOrErrorPanel != null ? consoleOrErrorPanel.traceOffText : null;
    }

    /**
     * Returns what the link of the tab "Traces" of the given process node, which turns the trace on, does.
     *
     * @param processTreeNode the process node.
     * @return the action of the link, or null if the process node has no console panel.
     */
    @TestOnly
    @Nullable ActionListener getEnableTraceAction(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        return consoleOrErrorPanel != null ? consoleOrErrorPanel.enableTraceAction : null;
    }

    /**
     * Returns the view of the tab "Logs" of the given process node.
     *
     * @param processTreeNode the process node.
     * @return the view of the tab "Logs" of the given process node.
     */
    @TestOnly
    @Nullable ConsoleView getLogsConsoleView(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        return consoleOrErrorPanel != null ? consoleOrErrorPanel.logsConsoleView : null;
    }

    /**
     * Returns the view of the tab "Errors" of the given process node.
     *
     * @param processTreeNode the process node.
     * @return the view of the tab "Errors" of the given process node.
     */
    @TestOnly
    @Nullable ConsoleView getErrorsConsoleView(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        return consoleOrErrorPanel != null ? consoleOrErrorPanel.errorsConsoleView : null;
    }

    /**
     * Returns the titles of the tabs of the given process node.
     *
     * @param processTreeNode the process node.
     * @return the titles of the tabs of the given process node.
     */
    @TestOnly
    @NotNull List<String> getTabTitles(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        var tabbedPane = consoleOrErrorPanel != null ? consoleOrErrorPanel.tabbedPane : null;
        return tabbedPane != null ?
                IntStream.range(0, tabbedPane.getTabCount()).mapToObj(tabbedPane::getTitleAt).toList() :
                List.of();
    }

    /**
     * Returns the node whose detail or console the right side shows.
     *
     * @return the node whose detail or console shows, or null if none does.
     */
    @TestOnly
    @Nullable DefaultMutableTreeNode getShownNode() {
        return consoles.getKey();
    }

    /**
     * Returns the title of the selected tab of the given process node.
     *
     * @param processTreeNode the process node.
     * @return the title of the selected tab of the given process node, or null if it has no tabs.
     */
    @TestOnly
    @Nullable String getSelectedTabTitle(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        var tabbedPane = consoleOrErrorPanel != null ? consoleOrErrorPanel.tabbedPane : null;
        return tabbedPane != null ? tabbedPane.getTitleAt(tabbedPane.getSelectedIndex()) : null;
    }

    /**
     * Returns the detail view of the given language server node, its settings, which this creates if needed.
     *
     * @param serverTreeNode the language server node.
     * @return the detail view of the given language server node.
     */
    @TestOnly
    @Nullable LanguageServerView getDetailView(@NotNull LanguageServerTreeNode serverTreeNode) {
        var detailPanel = consoles.getValue(serverTreeNode, true);
        return detailPanel != null ? detailPanel.detailView : null;
    }

    /**
     * Configure console toolbar on the right of the console to provide some action like "Scroll to End", "Clean", etc
     *
     * @param consoleView the console view.
     */
    private static void configureConsoleToolbar(@NotNull ConsoleView consoleView) {
        DefaultActionGroup myToolbarActions = new DefaultActionGroup();
        myToolbarActions.addAll(consoleView.createConsoleActions());

        JComponent consoleComponent = consoleView.getComponent();
        ActionToolbar tb = ActionManager.getInstance().createActionToolbar("LSP Console", myToolbarActions, false);
        tb.setTargetComponent(consoleComponent);
        tb.getComponent().setBorder(JBUI.Borders.merge(tb.getComponent().getBorder(), JBUI.Borders.customLine(OnePixelDivider.BACKGROUND, 0, 0, 0, 1), true));
        consoleComponent.add(tb.getComponent(), BorderLayout.EAST);
    }

    private void createUI() {
        explorer = new LanguageServerExplorer(this);
        Disposer.register(this, explorer);
        var scrollPane = new JBScrollPane(explorer);
        this.consoles = new ConsolesPanel();

        // Wrap consoles with a loading decorator to show spinner during panel construction
        this.loadingDecorator = new LoadingDecorator(consoles, this, 0);

        // The right side shows the consoles, or an empty state when no language server is configured
        this.rightPanel = new JPanel(new CardLayout());
        this.rightPanel.add(loadingDecorator.getComponent(), NAME_VIEW_CONSOLES);
        this.emptyStatePanel = createEmptyStatePanel();
        this.rightPanel.add(emptyStatePanel, NAME_VIEW_EMPTY);

        var splitPane = createSplitPanel(scrollPane, rightPanel);
        super.setContent(splitPane);
        super.revalidate();
        super.repaint();

        // Load language server definitions and started servers asynchronously
        explorer.loadAsync();
    }

    /**
     * Creates the panel shown on the right side when no language server is configured, with a
     * link to the Getting Started documentation and a link to open the Language Servers
     * settings so a language server can be added.
     *
     * @return the empty state panel.
     */
    private @NotNull JPanel createEmptyStatePanel() {
        var panel = new JBPanel<>();
        panel.setLayout(new BoxLayout(panel, BoxLayout.Y_AXIS));
        panel.setBorder(JBUI.Borders.empty(10));

        panel.add(new JBLabel(LanguageServerBundle.message("lsp.console.empty.title")));

        var gettingStartedLink = new HyperlinkLabel(LanguageServerBundle.message("lsp.console.empty.getting.started.text"));
        gettingStartedLink.addHyperlinkListener(e -> BrowserUtil.browse(LSP4IJWebsiteUrlConstants.GETTING_STARTED_URL));
        panel.add(gettingStartedLink);

        var addServerLink = new HyperlinkLabel(LanguageServerBundle.message("lsp.console.empty.add.server.text"));
        addServerLink.addHyperlinkListener(e -> ShowSettingsUtil.getInstance().showSettingsDialog(project, LanguageServerListConfigurable.class));
        panel.add(addServerLink);

        return panel;
    }

    /**
     * Shows the empty state on the right side when no language server is configured, and the
     * consoles otherwise. Called once the language server definitions have loaded and whenever
     * a language server definition is added or removed.
     */
    public void updateEmptyState() {
        if (isDisposed() || explorer == null || rightPanel == null) {
            return;
        }
        var root = (DefaultMutableTreeNode) explorer.getTreeModel().getRoot();
        emptyStateVisible = root.getChildCount() == 0;
        ((CardLayout) rightPanel.getLayout()).show(rightPanel, emptyStateVisible ? NAME_VIEW_EMPTY : NAME_VIEW_CONSOLES);
    }

    @TestOnly
    boolean isEmptyStateVisible() {
        return emptyStateVisible;
    }

    @TestOnly
    JPanel getEmptyStatePanel() {
        return emptyStatePanel;
    }

    /**
     * Returns the language server explorer of the panel.
     *
     * @return the language server explorer of the panel.
     */
    @TestOnly
    LanguageServerExplorer getExplorer() {
        return explorer;
    }

    public Project getProject() {
        return project;
    }

    public void selectDetail(LanguageServerTreeNode treeNode) {
        if (consoles == null || isDisposed()) {
            return;
        }
        nodeToShow = treeNode;

        // Check if panel already exists in cache
        boolean panelExists = consoles.getValue(treeNode, false) != null;

        // Only show loading spinner if we need to create a new panel
        if (!panelExists && loadingDecorator != null) {
            loadingDecorator.startLoading(false);
        }

        ReadAction.nonBlocking(() -> {
            // Read action needed for document access during UI construction
            return treeNode;
        })
        .expireWith(this)
        .finishOnUiThread(ModalityState.defaultModalityState(), (node) -> {
            try {
                if (consoles != null && !isDisposed() && isInTree(node) && node == nodeToShow) {
                    consoles.select(node, true);
                }
            } finally {
                // Hide loading spinner only if it was started
                if (!panelExists && loadingDecorator != null && !isDisposed()) {
                    loadingDecorator.stopLoading();
                }
            }
        })
        .submit(AppExecutorUtil.getAppExecutorService());
    }

    /**
     * Returns true if the command of the given language server node is editing and false otherwise.
     *
     * @return true if the command of the given language server node is editing and false otherwise.
     */
    public boolean isEditingCommand(LanguageServerTreeNode serverNode) {
        if (consoles == null || isDisposed()) {
            return false;
        }
        var serverPanel = consoles.getValue(serverNode, false);
        if (serverPanel != null && serverPanel.isShowing()) {
            LanguageServerView detailView = serverPanel.detailView;
            if (detailView != null && detailView.getComponent().isShowing()) {
                return detailView.isEditingCommand();
            }
        }
        return false;
    }

    // -------------------------------------------------------------
    // ---------------- Methods used by the Detail view ------------
    // -------------------------------------------------------------

    public void selectConsole(LanguageServerProcessTreeNode processTreeNode) {
        if (consoles == null || isDisposed()) {
            return;
        }
        nodeToShow = processTreeNode;

        // Check if panel already exists in cache
        boolean panelExists = consoles.getValue(processTreeNode, false) != null;

        // Only show loading spinner if we need to create a new panel
        if (!panelExists && loadingDecorator != null) {
            loadingDecorator.startLoading(false);
        }

        ReadAction.nonBlocking(() -> {
            // Read action needed for document access during UI construction
            return processTreeNode;
        })
        .expireWith(this)
        .finishOnUiThread(ModalityState.defaultModalityState(), (node) -> {
            try {
                if (consoles != null && !isDisposed() && isInTree(node) && node == nodeToShow) {
                    consoles.select(node, true);
                }
            } finally {
                // Hide loading spinner only if it was started
                if (!panelExists && loadingDecorator != null && !isDisposed()) {
                    loadingDecorator.stopLoading();
                }
            }
        })
        .submit(AppExecutorUtil.getAppExecutorService());
    }

    private boolean isInTree(@NotNull DefaultMutableTreeNode node) {
        // A node can be gone by the time its selection is shown, for example with its language server
        return node.getRoot() == explorer.getTreeModel().getRoot();
    }

    /**
     * Remove the detail, console panel of the given language server tree node.
     *
     * @param serverTreeNode the language server tree node.
     */
    public void removeConsolePanel(LanguageServerTreeNode serverTreeNode) {
        if (consoles == null || isDisposed()) {
            return;
        }
        consoles.dispose(serverTreeNode);
    }

    @Override
    public void dispose() {
        disposed = true;
        if (consoles != null) {
            consoles.dispose();
        }
        explorer.dispose();
    }

    private boolean isDisposed() {
        return disposed || project.isDisposed();
    }

    // -------------------------------------------------------------
    // ---------------- Methods used by the Console view -----------
    // -------------------------------------------------------------

    private LanguageServerSettingsListener createSettingsChangeListener(@NotNull LanguageServerDefinition serverDefinition,
                                                                        @NotNull LanguageServerView languageServerView) {
        return (event) -> {
            if (isDisposed()) {
                return;
            }
            // Not while the detail saves itself: it has what it saves, and the events of a write of the folder of a
            // language server which the project shares which failed would lose the edits, which it keeps (#2588)
            if (event.languageServerId().equals(serverDefinition.getId()) && !languageServerView.isApplying()) {
                loadDetailPanel(languageServerView);
            }
        };
    }

    @NotNull
    private LanguageServerDefinitionListener createServerDefinitionListener(@NotNull LanguageServerDefinition serverDefinition,
                                                                            @NotNull LanguageServerView languageServerView) {
        return new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerDefinitionListener.LanguageServerAddedEvent event) {
                // Do nothing
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerDefinitionListener.LanguageServerRemovedEvent event) {
                // Do nothing
            }

            @Override
            public void handleChanged(@NotNull LanguageServerDefinitionListener.LanguageServerChangedEvent event) {
                if (isDisposed()) {
                    return;
                }
                if (event.serverDefinition == serverDefinition) {
                    // The update of an installer, and a load of the folder of a language server which the project
                    // shares, as by a pull, are taken where the detail has no edit, rather than by a reset, which would
                    // lose its edits, also those which an Apply that couldn't write the folder kept (#2588)
                    boolean selective = event.getUpdatedBy() == LanguageServerDefinitionEvent.UpdatedBy.INSTALLER
                            || serverDefinition instanceof ProjectUserDefinedLanguageServerDefinition;
                    ApplicationManager.getApplication().invokeLater(() -> {
                        if (isDisposed()) {
                            return;
                        }
                        if (selective) {
                            languageServerView.syncInstallerUpdates();
                        } else {
                            loadDetailPanel(languageServerView);
                        }
                    });
                }
            }
        };
    }

    public void showTrace(@NotNull LanguageServerProcessTreeNode processTreeNode,
                          @NotNull String message) {
        // A late message must not bring back the panel of a node that is gone
        if (isDisposed() || !isInTree(processTreeNode)) {
            return;
        }
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        if (consoleOrErrorPanel != null) {
            consoleOrErrorPanel.showTrace(message);
        }
    }

    /**
     * Shows the given LSP traces in the tab "Traces" of the given process node, and those of errors in its tab "Errors"
     * too.
     *
     * @param processTreeNode the process node.
     * @param traces          the LSP traces, oldest first.
     */
    @ApiStatus.Internal
    public void showTraces(@NotNull LanguageServerProcessTreeNode processTreeNode,
                           @NotNull List<LSPTraceMessage> traces) {
        // A late message must not bring back the panel of a node that is gone
        if (isDisposed() || !isInTree(processTreeNode)) {
            return;
        }
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        if (consoleOrErrorPanel != null) {
            consoleOrErrorPanel.showTraces(traces);
        }
    }

    public void showError(@NotNull LanguageServerProcessTreeNode processTreeNode, Throwable exception) {
        if (isDisposed() || !isInTree(processTreeNode)) {
            return;
        }
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        if (consoleOrErrorPanel != null) {
            consoleOrErrorPanel.showError(exception);
        }
    }

    private void showLog(@NotNull MessageParams params,
                         boolean error,
                         @NotNull LanguageServerDefinition serverDefinition) {
        if (isDisposed()) {
            return;
        }
        LanguageServerTreeNode serverNode = explorer.findNodeForServer(serverDefinition);
        if (serverNode == null) {
            return;
        }
        showLog(params, error, serverNode.getActiveProcessTreeNode());
    }

    /**
     * Shows the lines of the Log tab of the given language server that wait for the node of its process, once the
     * explorer has that node: until then, as before it loaded the language server, they keep waiting (#2725).
     *
     * @param languageServer the language server.
     */
    private void showPendingLogs(@NotNull LanguageServerWrapper languageServer) {
        if (isDisposed()) {
            return;
        }
        LanguageServerTreeNode serverNode = explorer.findNodeForServer(languageServer.getServerDefinition());
        var processTreeNode = serverNode != null ? serverNode.findProcessTreeNode(languageServer) : null;
        if (processTreeNode != null) {
            showPendingLogs(processTreeNode, languageServer);
        }
    }

    /**
     * Shows the lines of the Log tab of the given language server that wait for the given node of its process, in its
     * tabs "Log", and "Errors" for an error, as once the explorer created the node (#2725).
     *
     * @param processTreeNode the process node.
     * @param languageServer  the language server.
     */
    @ApiStatus.Internal
    public void showPendingLogs(@NotNull LanguageServerProcessTreeNode processTreeNode,
                                @NotNull LanguageServerWrapper languageServer) {
        // A late line must not bring back the panel of a node that is gone
        if (isDisposed() || !isInTree(processTreeNode)) {
            return;
        }
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        if (consoleOrErrorPanel == null) {
            return;
        }
        LSPLogMessage log;
        while ((log = languageServer.pollPendingLog()) != null) {
            consoleOrErrorPanel.showLog(log.params(), log.error());
        }
    }

    /**
     * Tells the console of the given process node that its language server starts: what the tab "Logs" has is from
     * before, and doesn't say why this start fails, if it does (#2910).
     *
     * @param processTreeNode the process node.
     */
    @ApiStatus.Internal
    public void startsAnew(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        if (isDisposed()) {
            return;
        }
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, false);
        if (consoleOrErrorPanel != null) {
            consoleOrErrorPanel.logCountAtStart = consoleOrErrorPanel.logCount;
        }
    }

    private void showLog(@NotNull MessageParams params,
                         boolean error,
                         @Nullable LanguageServerProcessTreeNode processTreeNode) {
        if (processTreeNode == null) {
            return;
        }
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        if (consoleOrErrorPanel != null) {
            consoleOrErrorPanel.showLog(params, error);
        }
    }

    /**
     * Selects the tab "Logs", or "Errors", for the given language server definition, see {@link #showServer}.
     *
     * @param serverDefinition the language server definition.
     */
    private void selectLogTab(@NotNull LanguageServerDefinition serverDefinition) {
        if (isDisposed()) {
            return;
        }
        LanguageServerTreeNode serverNode = explorer.findNodeForServer(serverDefinition);
        if (serverNode == null) {
            return;
        }
        selectLogTab(serverNode, serverNode.getActiveProcessTreeNode());
    }

    /**
     * Selects the tab "Logs", or "Errors", for the language server instance with the given root, or for the definition
     * if it has none, see {@link #showServer}.
     *
     * @param serverDefinition the language server definition.
     * @param instanceRoot     the root of the language server instance, or null for a language server without one.
     */
    private void selectLogTab(@NotNull LanguageServerDefinition serverDefinition,
                              @Nullable WorkspaceFolder instanceRoot) {
        if (isDisposed()) {
            return;
        }
        LanguageServerTreeNode serverNode = explorer.findNodeForServer(serverDefinition);
        if (serverNode == null) {
            return;
        }
        var processTreeNode = serverNode.findProcessTreeNode(instanceRoot);
        selectLogTab(serverNode, processTreeNode != null ? processTreeNode : serverNode.getActiveProcessTreeNode());
    }

    private void selectServer(@NotNull LanguageServerDefinition serverDefinition,
                              @Nullable WorkspaceFolder instanceRoot) {
        if (isDisposed()) {
            return;
        }
        LanguageServerTreeNode serverNode = explorer.findNodeForServer(serverDefinition);
        if (serverNode == null) {
            return;
        }
        var processTreeNode = serverNode.findProcessTreeNode(instanceRoot);
        explorer.selectAndExpand(processTreeNode != null ? processTreeNode : serverNode);
    }

    private void selectLogTab(@NotNull LanguageServerTreeNode serverNode,
                              @Nullable LanguageServerProcessTreeNode processTreeNode) {
        if (processTreeNode == null) {
            // Without a process there is no log, as of a language server which went before the tool window opened
            explorer.selectAndExpand(serverNode);
            return;
        }
        // Select the language server process node
        explorer.selectAndExpand(processTreeNode);
        // Select the tab "Logs", or "Errors"
        var consoleOrErrorPanel = consoles.getValue(processTreeNode, true);
        if (consoleOrErrorPanel != null) {
            consoleOrErrorPanel.selectLogTab();
        }
    }

    /**
     * A card-panel that displays panels for each language server instances.
     */
    private class ConsolesPanel extends CardLayoutPanel<DefaultMutableTreeNode, DefaultMutableTreeNode, ConsoleContentPanel> {

        @Override
        protected DefaultMutableTreeNode prepare(DefaultMutableTreeNode key) {
            return key;
        }

        @Override
        protected ConsoleContentPanel create(@NotNull DefaultMutableTreeNode key) {
            if (isDisposed() || LSPConsoleToolWindowPanel.this.isDisposed()) {
                return null;
            }
            return new ConsoleContentPanel(key);
        }

        @Override
        public void dispose() {
            removeAll();
        }

        @Override
        protected void dispose(DefaultMutableTreeNode key, @Nullable ConsoleContentPanel value) {
            if (value != null) {
                value.dispose();
            }
        }

        /**
         * Remove the detail, console panel of the given language server tree node.
         *
         * @param key the language server or process tree node.
         */
        public void dispose(@NotNull DefaultMutableTreeNode key) {
            var value = super.getValue(key, false);
            if (value != null) {
                // Remove the detail panel of the language server, which also disposes it
                remove(value);
            }
            // Remove the console panel of the language server (processes)
            for (int i = 0; i < key.getChildCount(); i++) {
                if (key.getChildAt(i) instanceof DefaultMutableTreeNode treeNode) {
                    dispose(treeNode);
                }
            }
        }
    }

    private class ConsoleContentPanel extends SimpleCardLayoutPanel<JComponent> {

        private static final String NAME_VIEW_DETAIL = "detail";
        private static final String NAME_VIEW_CONSOLE = "console";
        // The cards of the tab "Traces": its console, or what says that the trace is off, with a link which turns it on
        private static final String NAME_TRACES_CONSOLE = "tracesConsole";
        private static final String NAME_TRACES_OFF = "tracesOff";
        private final Set<LanguageServerSettingsListener> settingsChangeListeners = new HashSet<LanguageServerSettingsListener>();
        private final Set<LanguageServerDefinitionListener> serverDefinitionListeners = new HashSet<>();
        // The configurations of the language server of the detail, which the store of the language server keeps: those
        // of the IDE, or those of a language server which the project shares (#2588), which the settings listeners
        // listen to too
        private @Nullable LanguageServerSettings storeConfigurations;
        private @Nullable MessageBusConnection enablementConnection;
        private JBTabbedPane tabbedPane;
        private LanguageServerView detailView;
        private ConsoleView tracesConsoleView;
        private JPanel tracesPanel;
        private StatusText traceOffText;
        private ActionListener enableTraceAction;
        private boolean traceOffShown;
        private ConsoleView logsConsoleView;
        private ConsoleView errorsConsoleView;
        // The number of LSP traces, log messages and errors that each tab got since it was cleared last, which its
        // title shows. They change on the EDT only
        private int traceCount;
        private int logCount;
        private int errorCount;
        // The log messages of them from before the last start of the language server
        private int logCountAtStart;
        // true while an update of the titles of the tabs waits to run
        private boolean titlesUpdatePending;

        public ConsoleContentPanel(@NotNull DefaultMutableTreeNode key) {
            if (key instanceof LanguageServerTreeNode) {
                // Create detail view
                detailView = createDetailView((LanguageServerTreeNode) key);
                Disposer.register(LSPConsoleToolWindowPanel.this, detailView);
                add(detailView.getComponent(), NAME_VIEW_DETAIL);
                configureDetailToolbar(detailView);
                showDetail();
            } else if (key instanceof LanguageServerProcessTreeNode) {
                // Create console Traces/Logs views
                tabbedPane = new JBTabbedPane();
                add(tabbedPane, NAME_VIEW_CONSOLE);

                var languageServer = ((LanguageServerProcessTreeNode) key).getLanguageServer();
                var serverDefinition = languageServer.getServerDefinition();
                tracesConsoleView = createConsoleView(true, serverDefinition, project);
                Disposer.register(LSPConsoleToolWindowPanel.this, tracesConsoleView);
                // While the trace of the language server is off, its empty tab "Traces" says so, with a link which
                // turns it on (#2527)
                tracesPanel = new JPanel(new CardLayout());
                tracesPanel.add(tracesConsoleView.getComponent(), NAME_TRACES_CONSOLE);
                tracesPanel.add(createTraceOffPanel(languageServer), NAME_TRACES_OFF);
                tabbedPane.add(LanguageServerBundle.message("lsp.console.tabs.traces.title"), tracesPanel);
                configureConsoleToolbar(tracesConsoleView);
                // The console shows once the trace is on, or once something prints in it, as an installation does
                if (tracesConsoleView instanceof ConsoleViewImpl consoleViewImpl && consoleViewImpl.getEditor() != null) {
                    consoleViewImpl.getEditor().getDocument().addDocumentListener(new DocumentListener() {
                        @Override
                        public void documentChanged(@NotNull DocumentEvent event) {
                            updateTracesCard(languageServer);
                        }
                    }, tracesConsoleView);
                }
                LanguageServerSettingsListener traceListener = event -> {
                    if (event.serverTraceChanged() && event.languageServerId().equals(serverDefinition.getId())) {
                        invokeLaterIfNeeded(() -> updateTracesCard(languageServer));
                    }
                };
                ProjectLanguageServerSettings.getInstance(project).addSettingsListener(traceListener);
                settingsChangeListeners.add(traceListener);
                updateTracesCard(languageServer);

                var serverInstaller = serverDefinition.getServerInstaller();
                if (serverInstaller != null) {
                    // The language server defines an installer
                    // register the LSP traces consoles as console provider
                    // to show traces from installation
                    serverInstaller.registerConsoleProvider(new ConsoleProvider(tracesConsoleView, project));
                }

                logsConsoleView = createConsoleView(false, serverDefinition, project);
                Disposer.register(LSPConsoleToolWindowPanel.this, logsConsoleView);
                tabbedPane.add(LanguageServerBundle.message("lsp.console.tabs.logs.title"), logsConsoleView.getComponent());
                configureConsoleToolbar(logsConsoleView);

                // The errors among the traces and the logs, and the exceptions. Without folding: a trace folds up to
                // the next one, which would hide a log or an exception after it
                errorsConsoleView = createConsoleView(false, serverDefinition, project);
                Disposer.register(LSPConsoleToolWindowPanel.this, errorsConsoleView);
                tabbedPane.add(LanguageServerBundle.message("lsp.console.tabs.errors.title"), errorsConsoleView.getComponent());
                configureConsoleToolbar(errorsConsoleView);

                // Clearing a tab sets its number back to 0
                onClear(tracesConsoleView, () -> traceCount = 0);
                onClear(logsConsoleView, () -> {
                    logCount = 0;
                    logCountAtStart = 0;
                });
                onClear(errorsConsoleView, () -> errorCount = 0);

                showConsole();
            }
        }

        private LanguageServerView createDetailView(@NotNull LanguageServerTreeNode key) {
            LanguageServerDefinition serverDefinition = key.getServerDefinition();
            Project project = LSPConsoleToolWindowPanel.this.project;
            // Create the language server panel with 'Server', 'Mappings', 'Configuration', 'Debug' tabs
            LanguageServerView languageServerView = new LanguageServerView(serverDefinition, null, true, project);
            loadDetailPanel(languageServerView);

            // Track changes of definition + settings to reload the language server detail (command, mappings, etc):

            // - 1. track changes of language server definition (command, mappings, etc) + associated settings (trace, error reporting kind)
            var serverDefinitionListener = createServerDefinitionListener(serverDefinition, languageServerView);
            LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(serverDefinitionListener);
            // And of a language server which the project shares, which the registry doesn't tell (#2588)
            ProjectLanguageServers.getInstance(project).addLanguageServerDefinitionListener(serverDefinitionListener);
            serverDefinitionListeners.add(serverDefinitionListener);

            // - 2. track changes of associated settings (trace, error reporting kind), and of the configurations, which
            // the store of the language server keeps: those of the IDE, or those of a language server which the project
            // shares (#2588), which a change of the language server of the IDE that it hides, of the same id, leaves
            // as they are, and must not reload the detail, which would lose its edits
            LanguageServerSettingsListener settingsChangeListener = createSettingsChangeListener(serverDefinition, languageServerView);
            ProjectLanguageServerSettings.getInstance(getProject()).addSettingsListener(settingsChangeListener);
            storeConfigurations = UserDefinedLanguageServerStore.of(serverDefinition).getConfigurations();
            storeConfigurations.addSettingsListener(settingsChangeListener);
            settingsChangeListeners.add(settingsChangeListener);

            // - 3. track whether the user switched it off or on, which shows in two check boxes only: Disable from the
            // tree keeps the edits of the other fields which aren't applied yet
            enablementConnection = ApplicationManager.getApplication().getMessageBus().connect(languageServerView);
            enablementConnection.subscribe(LanguageServerEnablementListener.TOPIC, (languageServerId, scopeProject, enabled) -> {
                if (languageServerId.equals(serverDefinition.getId()) && (scopeProject == null || scopeProject == project)) {
                    invokeLaterIfNeeded(() -> {
                        if (!isDisposed()) {
                            languageServerView.resetEnablement();
                        }
                    });
                }
            });

            return languageServerView;
        }

        public void showConsole() {
            show(NAME_VIEW_CONSOLE);
        }

        public void showDetail() {
            show(NAME_VIEW_DETAIL);
        }

        public void showTrace(@NotNull String message) {
            showTraces(List.of(new LSPTraceMessage(message, false)));
        }

        public void showTraces(@NotNull List<LSPTraceMessage> traces) {
            if (tracesConsoleView == null) {
                return;
            }
            StringBuilder text = new StringBuilder();
            StringBuilder errors = new StringBuilder();
            int errorsInTraces = 0;
            for (LSPTraceMessage trace : traces) {
                text.append(trace.text());
                if (trace.error()) {
                    errors.append(trace.text());
                    errorsInTraces++;
                }
            }
            tracesConsoleView.print(text.toString(), ConsoleViewContentType.SYSTEM_OUTPUT);
            traceCount += traces.size();
            if (errorsInTraces > 0) {
                errorsConsoleView.print(errors.toString(), ConsoleViewContentType.SYSTEM_OUTPUT);
                errorCount += errorsInTraces;
            }
            scheduleTitlesUpdate();
        }

        public void showError(@Nullable Throwable exception) {
            if (tracesConsoleView == null) {
                return;
            }
            String stacktrace = getStackTrace(exception);
            tracesConsoleView.print(stacktrace, ConsoleViewContentType.ERROR_OUTPUT);
            errorsConsoleView.print(stacktrace, ConsoleViewContentType.ERROR_OUTPUT);
            errorCount++;
            scheduleTitlesUpdate();
        }

        public void showLog(@NotNull MessageParams params, boolean error) {
            if (logsConsoleView == null) {
                return;
            }
            ConsoleViewContentType contentType = getContentType(params.getType());
            String message = params.getMessage();
            message = message + "\n";
            logsConsoleView.print(message, contentType);
            logCount++;
            if (error) {
                errorsConsoleView.print(message, contentType);
                errorCount++;
            }
            scheduleTitlesUpdate();
        }

        /**
         * Selects the tab "Logs", or the tab "Errors" if the language server logged nothing since it started and there
         * are errors, as when its process can't start: it wrote no log, and its exception says why (#2910).
         */
        public void selectLogTab() {
            // Select "Console" tab
            showConsole();
            tabbedPane.setSelectedIndex(logCount == logCountAtStart && errorCount > 0 ? ERRORS_TAB : LOGS_TAB);
        }

        /**
         * Shows, in the tab "Traces", what says that the trace of the given language server is off while it is off and
         * its console is empty, and the console otherwise.
         *
         * @param languageServer the language server of this panel.
         */
        private void updateTracesCard(@NotNull LanguageServerWrapper languageServer) {
            if (tracesPanel == null || LSPConsoleToolWindowPanel.this.isDisposed() || project.isDisposed()) {
                return;
            }
            traceOffShown = languageServer.getServerTrace() == ServerTrace.off && tracesConsoleView.getContentSize() == 0;
            ((CardLayout) tracesPanel.getLayout()).show(tracesPanel, traceOffShown ? NAME_TRACES_OFF : NAME_TRACES_CONSOLE);
        }

        /**
         * Creates what the tab "Traces" shows while the trace of the given language server is off: one sentence, in the
         * middle of the tab as the empty text of a view, that it is off, with a link which turns it on, at the verbose
         * level (#2534).
         *
         * @param languageServer the language server of this panel.
         * @return the panel.
         */
        private @NotNull JPanel createTraceOffPanel(@NotNull LanguageServerWrapper languageServer) {
            var panel = new JBPanelWithEmptyText();
            traceOffText = panel.getEmptyText();
            enableTraceAction = e -> enableTrace(languageServer);
            traceOffText.setText(LanguageServerBundle.message("lsp.console.traces.off.text") + " ")
                    .appendText(LanguageServerBundle.message("lsp.console.traces.off.enable.text"),
                            SimpleTextAttributes.LINK_PLAIN_ATTRIBUTES, enableTraceAction)
                    .appendText(" " + LanguageServerBundle.message("lsp.console.traces.off.enable.purpose"));
            return panel;
        }

        private void onClear(@NotNull ConsoleView consoleView, @NotNull Runnable resetCount) {
            if (consoleView instanceof LSPConsoleViewBase lspConsoleView) {
                lspConsoleView.addClearListener(() -> invokeLaterIfNeeded(() -> {
                    resetCount.run();
                    scheduleTitlesUpdate();
                }));
            }
        }

        // Updates the titles after the messages which already wait on the EDT, so that many messages in a row, as
        // verbose traces, update them once
        private void scheduleTitlesUpdate() {
            if (titlesUpdatePending) {
                return;
            }
            titlesUpdatePending = true;
            ApplicationManager.getApplication().invokeLater(() -> {
                titlesUpdatePending = false;
                if (tabbedPane != null && !LSPConsoleToolWindowPanel.this.isDisposed()) {
                    tabbedPane.setTitleAt(TRACES_TAB, getTabTitle("lsp.console.tabs.traces.title", traceCount));
                    tabbedPane.setTitleAt(LOGS_TAB, getTabTitle("lsp.console.tabs.logs.title", logCount));
                    tabbedPane.setTitleAt(ERRORS_TAB, getTabTitle("lsp.console.tabs.errors.title", errorCount));
                }
            }, ModalityState.any());
        }

        @Override
        public void dispose() {
            var project = getProject();
            for (LanguageServerSettingsListener settingsChangeListener : settingsChangeListeners) {
                if (!project.isDisposed()) {
                    var projectSettings = ProjectLanguageServerSettings.getInstance(project);
                    if (projectSettings != null) {
                        projectSettings.removeSettingsListener(settingsChangeListener);
                    }
                }
                if (storeConfigurations != null) {
                    storeConfigurations.removeSettingsListener(settingsChangeListener);
                }
            }
            settingsChangeListeners.clear();
            storeConfigurations = null;
            var registry = LanguageServersRegistry.getInstance();
            if (registry != null) {
                for (var serverDefinitionListener : serverDefinitionListeners) {
                    registry.removeLanguageServerDefinitionListener(serverDefinitionListener);
                }
            }
            var projectServers = ProjectLanguageServers.getInstanceIfCreated(project);
            if (projectServers != null) {
                for (var serverDefinitionListener : serverDefinitionListeners) {
                    projectServers.removeLanguageServerDefinitionListener(serverDefinitionListener);
                }
            }
            serverDefinitionListeners.clear();
            if (enablementConnection != null) {
                // The detail view, which it is disposed with, stays until the LSP Consoles close
                enablementConnection.disconnect();
                enablementConnection = null;
            }
            super.dispose();
            // Both are registered on the tool window panel, which would keep them until the project closes
            if (tracesConsoleView != null) {
                tracesConsoleView.dispose();
            }
            if (logsConsoleView != null) {
                logsConsoleView.dispose();
            }
            if (errorsConsoleView != null) {
                errorsConsoleView.dispose();
            }
        }

    }
}
