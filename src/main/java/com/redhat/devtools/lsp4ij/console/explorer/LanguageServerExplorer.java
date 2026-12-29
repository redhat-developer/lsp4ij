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
package com.redhat.devtools.lsp4ij.console.explorer;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.LoadingDecorator;
import com.intellij.openapi.ui.SimpleToolWindowPanel;
import com.intellij.ui.AnimatedIcon;
import com.intellij.ui.PopupHandler;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper.LSPTraceMessage;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.LSPConsoleToolWindowPanel;
import com.redhat.devtools.lsp4ij.console.explorer.actions.*;
import com.redhat.devtools.lsp4ij.internal.IntelliJPlatformUtils;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleasesListener;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablementListener;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.ToolTipManager;
import javax.swing.event.TreeSelectionListener;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import java.awt.*;
import java.util.*;
import java.util.List;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.invokeLaterIfNeeded;

/**
 * Language server explorer which shows language servers and their process.
 *
 * @author Angelo ZERR
 */
public class LanguageServerExplorer extends SimpleToolWindowPanel implements Disposable {

    private final LSPConsoleToolWindowPanel panel;

    private final Tree tree;
    private final DefaultMutableTreeNode treeRoot;
    private final LoadingDecorator loadingDecorator;
    private final LanguageServerExplorerLifecycleListener listener;
    private final LanguageServerDefinitionListener definitionListener = new LanguageServerDefinitionListener() {

        @Override
        public void handleAdded(@NotNull LanguageServerDefinitionListener.LanguageServerAddedEvent event) {
            // Some server definitions has been added, add those the explorer doesn't show yet: the language servers
            // of a plugin installed without a restart come with an event for each open project (#2530)
            DefaultTreeModel treeModel = (DefaultTreeModel) tree.getModel();
            DefaultMutableTreeNode root = (DefaultMutableTreeNode) treeModel.getRoot();
            LanguageServerTreeNode added = null;
            var projectServers = ProjectLanguageServers.getSnapshot(getProject());
            for (var serverDefinition : event.serverDefinitions) {
                // Not a language server of the IDE which one of this project replaces (#2588)
                if (findNodeForServer(serverDefinition) == null && !projectServers.isShadowed(serverDefinition)) {
                    added = new LanguageServerTreeNode(serverDefinition, getProject());
                    root.add(added);
                }
            }
            if (added == null) {
                return;
            }
            treeModel.reload(root);
            // Select the new language server node
            selectAndExpand(added);
            panel.updateEmptyState();
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerDefinitionListener.LanguageServerRemovedEvent event) {
            // Some server definitions has been removed, remove them from the explorer
            DefaultTreeModel treeModel = (DefaultTreeModel) tree.getModel();
            DefaultMutableTreeNode root = (DefaultMutableTreeNode) treeModel.getRoot();
            for (var serverDefinition : event.serverDefinitions) {
                LanguageServerTreeNode node = findNodeForServer(serverDefinition);
                if (node != null) {
                    // Remove the language server definition from the tree
                    root.remove(node);
                    // Remove the detail, console panel (on the right) of the language server
                    removeConsolePanel(node);

                }
            }
            treeModel.reload(root);
            if (root.getChildCount() > 0) {
                // Select first language server node
                selectAndExpand((DefaultMutableTreeNode) root.getChildAt(0));
            }
            panel.updateEmptyState();
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            if (event.nameChanged) {
                // A server definition name has changed, rename the proper tree node label of the explorer
                DefaultTreeModel treeModel = (DefaultTreeModel) tree.getModel();
                LanguageServerTreeNode node = findNodeForServer(event.serverDefinition);
                if (node != null) {
                    treeModel.nodeChanged(node);
                }
            }
        }
    };


    public @Nullable LanguageServerTreeNode findNodeForServer(@NotNull LanguageServerDefinition serverDefinition) {
        DefaultTreeModel treeModel = (DefaultTreeModel) tree.getModel();
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) treeModel.getRoot();
        Enumeration<TreeNode> children = root.children();
        while (children.hasMoreElements()) {
            TreeNode child = children.nextElement();
            if (child instanceof LanguageServerTreeNode serverTreeNode) {
                if (serverDefinition.equals(serverTreeNode.getServerDefinition())) {
                    return serverTreeNode;
                }
            }
        }
        return null;
    }

    private boolean disposed;

    // What waits until the tree shows the started language servers, or null once it does. Used on the EDT only
    private @Nullable List<Runnable> waitingForServers = new ArrayList<>();

    private final TreeSelectionListener treeSelectionListener = event -> {
        if (isDisposed()) {
            return;
        }
        TreePath selectionPath = event.getPath();
        Object selectedItem = selectionPath != null ? selectionPath.getLastPathComponent() : null;
        if (selectedItem instanceof LanguageServerTreeNode node) {
            onLanguageServerSelected(node);
        } else if (selectedItem instanceof LanguageServerProcessTreeNode node) {
            onLanguageServerProcessSelected(node);
        }
    };

    public LanguageServerExplorer(LSPConsoleToolWindowPanel panel) {
        super(true, false);
        this.panel = panel;
        this.treeRoot = new DefaultMutableTreeNode("Language servers");
        tree = buildTree();

        // Pass the tree's preferred size through to the scroll pane around the explorer.
        loadingDecorator = new LoadingDecorator(tree, this, 0, true);
        this.setContent(loadingDecorator.getComponent());

        listener = new LanguageServerExplorerLifecycleListener(this);
        LanguageServerLifecycleManager.getInstance(panel.getProject())
                .addLanguageServerLifecycleListener(listener);
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(definitionListener);
        // And of the language servers which the project shares, which the registry doesn't tell (#2588)
        ProjectLanguageServers.getInstance(panel.getProject()).addLanguageServerDefinitionListener(definitionListener);
        // A language server switched off or on in its settings shows so, also when it has no instance to refresh it
        ApplicationManager.getApplication().getMessageBus().connect(this)
                .subscribe(LanguageServerEnablementListener.TOPIC, (languageServerId, project, enabled) -> {
                    if (project == null || project == getProject()) {
                        invokeLaterIfNeeded(() -> refreshServerNode(languageServerId));
                    }
                });
        // A newer release of what the installer of a language server downloaded shows on its node (#2835)
        ApplicationManager.getApplication().getMessageBus().connect(this)
                .subscribe(InstalledReleasesListener.TOPIC, serverKey -> {
                    String languageServerId = InstalledReleases.languageServerId(serverKey);
                    if (languageServerId != null) {
                        invokeLaterIfNeeded(() -> refreshServerNode(languageServerId));
                    }
                });
    }

    /**
     * Shows again the node of the language server with the given id and its process nodes, as after it was switched
     * off or on in its settings.
     */
    private void refreshServerNode(@NotNull String languageServerId) {
        if (isDisposed()) {
            return;
        }
        DefaultMutableTreeNode root = (DefaultMutableTreeNode) getTreeModel().getRoot();
        for (int i = 0; i < root.getChildCount(); i++) {
            if (root.getChildAt(i) instanceof LanguageServerTreeNode serverNode
                    && serverNode.getServerDefinition().getId().equals(languageServerId)) {
                for (int j = 0; j < serverNode.getChildCount(); j++) {
                    if (serverNode.getChildAt(j) instanceof LanguageServerProcessTreeNode processTreeNode) {
                        processTreeNode.refresh();
                    }
                }
                getTreeModel().nodeChanged(serverNode);
            }
        }
    }

    private void onLanguageServerSelected(LanguageServerTreeNode treeNode) {
        if (isDisposed()) {
            return;
        }
        panel.selectDetail(treeNode);
    }

    private void onLanguageServerProcessSelected(LanguageServerProcessTreeNode processTreeNode) {
        if (isDisposed()) {
            return;
        }
        panel.selectConsole(processTreeNode);
    }

    /**
     * Builds the Language server tree
     *
     * @return Tree object of all language servers
     */
    private Tree buildTree() {

        Tree tree = new Tree(treeRoot);
        tree.setRootVisible(false);

        ToolTipManager.sharedInstance().registerComponent(tree);

        // Language server definitions will be loaded asynchronously in loadAsync()

        tree.setCellRenderer(new LanguageServerTreeRenderer(getProject()));

        tree.addTreeSelectionListener(treeSelectionListener);

        tree.addMouseListener(new PopupHandler() {
            @Override
            public void invokePopup(Component comp, int x, int y) {
                if (isDisposed()) {
                    return;
                }
                DefaultActionGroup group = createPopupActionGroup();
                if (group.getChildrenCount() > 0) {
                    ActionPopupMenu menu = ActionManager.getInstance().createActionPopupMenu(ActionPlaces.TOOLWINDOW_POPUP, group);
                    menu.getComponent().show(comp, x, y);
                }
            }
        });



        tree.putClientProperty(AnimatedIcon.ANIMATION_IN_RENDERER_ALLOWED, true);

        ((DefaultTreeModel) tree.getModel()).reload(treeRoot);
        return tree;
    }

    /**
     * Creates the actions of the context menu of the selected nodes.
     *
     * @return the actions of the context menu of the selected nodes.
     */
    @ApiStatus.Internal
    @VisibleForTesting
    public @NotNull DefaultActionGroup createPopupActionGroup() {
        final TreePath[] paths = tree.getSelectionPaths();
        DefaultActionGroup group = new DefaultActionGroup();
        if (paths == null || paths.length == 0) {
            group.add(new OpenLanguageServerDialogAction(getProject()));
            // As the settings page of the language servers has it (#2765)
            group.addSeparator();
            group.add(createExportAllAction());
        } else if (paths.length == 1) {
            handleSingleSelection(group);
        } else {
            handleMultipleSelections(paths, group);
        }
        return group;
    }

    /**
     * Handle case when only one object is selected.
     */
    private void handleSingleSelection(DefaultActionGroup group) {
        final TreePath path = tree.getSelectionPath();
        if (path != null) {
            Object node = path.getLastPathComponent();
            if (node instanceof LanguageServerTreeNode serverTreeNode) {
                // Compute popup menu actions for Language Server node
                LanguageServerDefinition languageServerDefinition = serverTreeNode.getServerDefinition();
                if (serverTreeNode.isDisabled(getProject())) {
                    group.add(ActionManager.getInstance().getAction(EnableAndStartServerAction.ACTION_ID));
                }
                if (LanguageServerEnablement.canUserDisable(languageServerDefinition, getProject())) {
                    group.add(ActionManager.getInstance().getAction(DisableServerAction.GROUP_ID));
                }
                group.addSeparator();
                if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition) {
                    // In the order and the groups of the settings page of the language servers (#2765): new, delete |
                    // export | install if needed, reinstall, with Edit Server, which only the LSP Consoles have, after
                    // delete
                    group.add(new OpenLanguageServerDialogAction(getProject()));
                    group.add(new DeleteServerAction(languageServerDefinition));
                    group.add(new EditServerAction(languageServerDefinition));
                    group.addSeparator();
                    group.add(new ExportServerAction(Collections.singletonList(languageServerDefinition)));
                }
                if (languageServerDefinition.hasInstaller()) {
                    group.addSeparator();
                    group.add(new InstallServerAction(languageServerDefinition, getProject()));
                    group.add(new ReinstallServerAction(languageServerDefinition, getProject()));
                }
            } else if (node instanceof LanguageServerProcessTreeNode processTreeNode) {
                // Compute popup menu actions for Language Server process node
                var serverStatus = processTreeNode.getServerStatus();
                var serverWrapper = processTreeNode.getLanguageServer();
                if (processTreeNode.isDisabled()) {
                    // In place of Restart, which for an instance of a definition with several would start the other
                    // instances too
                    group.add(ActionManager.getInstance().getAction(EnableAndStartServerAction.ACTION_ID));
                } else {
                    switch (serverStatus) {
                        case starting:
                        case started:
                            // Stop and disable the language server action
                            if (serverWrapper.getClientFeatures().canStopServerByUser()) {
                                AnAction stopServerAction = ActionManager.getInstance().getAction(StopServerAction.ACTION_ID);
                                group.add(stopServerAction);
                            }
                            if (IntelliJPlatformUtils.isDevMode()) {
                                // In dev mode, enable the "Pause" action
                                AnAction pauseServerAction = ActionManager.getInstance().getAction(PauseServerAction.ACTION_ID);
                                group.add(pauseServerAction);
                            }
                            break;
                        case stopping:
                        case stopped:
                        case installed:
                        // Not installed, as when the user answered Not now to the question of its installer, which a
                        // restart asks again (#1958)
                        case not_installed:
                            // Restart language server action
                            AnAction restartServerAction = ActionManager.getInstance().getAction(RestartServerAction.ACTION_ID);
                            group.add(restartServerAction);
                            break;
                    }
                }
                // It switches the whole language server off, as on its own node
                if (LanguageServerEnablement.canUserDisable(serverWrapper.getServerDefinition(), getProject())) {
                    group.add(ActionManager.getInstance().getAction(DisableServerAction.GROUP_ID));
                }

                if (serverStatus != ServerStatus.starting &&
                        serverStatus != ServerStatus.stopping &&
                        serverStatus != ServerStatus.installing ) {
                    var serverDefinition = serverWrapper.getServerDefinition();
                    if (serverDefinition.hasInstaller()) {
                        group.addSeparator();
                        group.add(new InstallServerAction(serverDefinition, getProject()));
                        group.add(new ReinstallServerAction(serverDefinition, getProject()));
                    }
                }

                AnAction testStartServerAction = ActionManager.getInstance().getAction(CopyStartServerCommandAction.ACTION_ID);
                group.add(testStartServerAction);
            }
        }
    }

    /**
     * Handle selection when multiple objects are selected. Enables exporting multiple servers
     */
    private void handleMultipleSelections(TreePath[] paths, DefaultActionGroup group) {
        List<LanguageServerDefinition> languageServerDefinitions = new ArrayList<>();
        for (TreePath path : paths) {
            Object node = path.getLastPathComponent();
            if (node instanceof LanguageServerTreeNode serverTreeNode) {
                languageServerDefinitions.add(serverTreeNode.getServerDefinition());
            }
        }
        if (languageServerDefinitions.isEmpty() || languageServerDefinitions.size() == 1) {
            // Fallback to single selection if no multiple language servers were selected
            handleSingleSelection(group);
        } else if (languageServerDefinitions.stream().anyMatch(UserDefinedLanguageServerDefinition.class::isInstance)) {
            // Delete Servers, as the settings page of the language servers deletes several (#2765)
            group.add(new DeleteServerAction(languageServerDefinitions));
            group.addSeparator();
        }
        group.add(new ExportServerAction(languageServerDefinitions));

    }

    /**
     * Creates Export All, which exports the user-defined language servers of the project and of the IDE, as the one of
     * the settings page of the language servers does (#2765).
     */
    private @NotNull ExportServerAction createExportAllAction() {
        Project project = getProject();
        return new ExportServerAction(
                () -> project.isDisposed() ? List.of() : Stream.concat(
                                ProjectLanguageServers.getSnapshot(project).getServerDefinitions().stream(),
                                LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                                        .filter(UserDefinedLanguageServerDefinition.class::isInstance))
                        .map(LanguageServerDefinition.class::cast)
                        .toList(),
                LanguageServerBundle.message("language.server.action.export.all"),
                LanguageServerBundle.message("language.server.action.export.all.description"),
                AllIcons.Actions.MenuSaveall,
                ActionUpdateThread.BGT,
                null);
    }

    public Tree getTree() {
        return tree;
    }

    @Override
    public void dispose() {
        this.disposed = true;
        tree.removeTreeSelectionListener(treeSelectionListener);
        LanguageServerLifecycleManager.getInstance(panel.getProject())
                .removeLanguageServerLifecycleListener(listener);
        LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(definitionListener);
        var projectServers = ProjectLanguageServers.getInstanceIfCreated(panel.getProject());
        if (projectServers != null) {
            projectServers.removeLanguageServerDefinitionListener(definitionListener);
        }
    }

    public boolean isDisposed() {
        return disposed || getProject().isDisposed() || listener.isDisposed();
    }

    public void showTrace(LanguageServerProcessTreeNode processTreeNode, String message) {
        panel.showTrace(processTreeNode, message);
    }

    /**
     * Shows the given LSP traces in the tab "LSP Trace" of the given process node, and those of errors in its tab
     * "Errors" too.
     *
     * @param processTreeNode the process node.
     * @param traces          the LSP traces, oldest first.
     */
    @ApiStatus.Internal
    public void showTraces(@NotNull LanguageServerProcessTreeNode processTreeNode,
                           @NotNull List<LSPTraceMessage> traces) {
        panel.showTraces(processTreeNode, traces);
    }

    /**
     * Shows the lines of the Server Log tab of the given language server that wait for the given node of its process,
     * which the explorer just created or gave to it (#2725).
     *
     * @param processTreeNode the process node.
     * @param languageServer  the language server.
     */
    @ApiStatus.Internal
    public void showPendingLogs(@NotNull LanguageServerProcessTreeNode processTreeNode,
                                @NotNull LanguageServerWrapper languageServer) {
        panel.showPendingLogs(processTreeNode, languageServer);
    }

    /**
     * Tells the console of the given process node that its language server starts, see
     * {@link LSPConsoleToolWindowPanel#startsAnew(LanguageServerProcessTreeNode)}.
     *
     * @param processTreeNode the process node.
     */
    @ApiStatus.Internal
    public void startsAnew(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        panel.startsAnew(processTreeNode);
    }

    public void showError(LanguageServerProcessTreeNode processTreeNode, Throwable exception) {
        panel.showError(processTreeNode, exception);
    }

    /**
     * Remove the detail, console panel of the given language server tree node.
     *
     * @param serverTreeNode the language server tree node.
     */
    public void removeConsolePanel(LanguageServerTreeNode serverTreeNode) {
        panel.removeConsolePanel(serverTreeNode);
    }

    public DefaultTreeModel getTreeModel() {
        return (DefaultTreeModel) tree.getModel();
    }

    public void selectAndExpand(DefaultMutableTreeNode treeNode) {
        var treePath = new TreePath(treeNode.getPath());
        tree.setSelectionPath(treePath);
        if (!tree.isExpanded(treePath)) {
            tree.expandPath(treePath);
        }
    }

    public Project getProject() {
        return panel.getProject();
    }

    /**
     * Load language server definitions and started servers asynchronously.
     * This avoids blocking the EDT during tool window initialization.
     */
    public void loadAsync() {
        // Show loading spinner
        loadingDecorator.startLoading(false);

        // Step 1: Load server definitions quickly and populate the tree
        ReadAction.nonBlocking(() -> {
            // Load all language server definitions (may need read access)
            return LanguageServersRegistry.getInstance()
                    .getServerDefinitions(getProject())
                    .stream()
                    .sorted(java.util.Comparator.comparing(LanguageServerDefinition::getDisplayName))
                    .map(serverDefinition -> new LanguageServerTreeNode(serverDefinition, getProject()))
                    .toList();
        })
        .expireWith(this)
        .finishOnUiThread(ModalityState.defaultModalityState(), (serverNodes) -> {
            if (isDisposed()) {
                return;
            }

            // Update tree model with definitions, but those which were added while they loaded, which have their node
            // already (#2530)
            DefaultTreeModel treeModel = (DefaultTreeModel) tree.getModel();
            serverNodes.stream()
                    .filter(node -> findNodeForServer(node.getServerDefinition()) == null)
                    .forEach(treeRoot::add);
            treeModel.reload(treeRoot);

            // Hide loading spinner immediately after tree is updated
            loadingDecorator.stopLoading();

            // Show the empty state when no language server is configured
            panel.updateEmptyState();

            // Step 2: The state of the started servers needs the nodes of their definitions
            loadStartedServersAsync();
        })
        .submit(AppExecutorUtil.getAppExecutorService());
    }

    /**
     * Runs the given action once the tree shows the started language servers, as one which selects a language server
     * needs: at once if it does, or later while the tool window opens. To call on the EDT.
     *
     * @param action the action.
     */
    @ApiStatus.Internal
    public void whenServersAreShown(@NotNull Runnable action) {
        if (waitingForServers != null) {
            waitingForServers.add(action);
        } else {
            action.run();
        }
    }

    private void loadStartedServersAsync() {
        ReadAction.nonBlocking(() -> {
            return LanguageServiceAccessor
                    .getInstance(getProject())
                    .getStartedServers()
                    .stream()
                    .toList();
        })
        .expireWith(this)
        .finishOnUiThread(ModalityState.defaultModalityState(), (startedServers) -> {
            if (isDisposed()) {
                return;
            }
            // Update started servers state
            try {
                startedServers.forEach(ls -> {
                    Throwable serverError = ls.getServerError();
                    listener.handleStatusChanged(ls);
                    if (serverError != null) {
                        listener.handleError(ls, serverError);
                    }
                });
            } finally {
                var waiting = waitingForServers;
                waitingForServers = null;
                if (waiting != null) {
                    waiting.forEach(Runnable::run);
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
        return panel.isEditingCommand(serverNode);
    }
}
