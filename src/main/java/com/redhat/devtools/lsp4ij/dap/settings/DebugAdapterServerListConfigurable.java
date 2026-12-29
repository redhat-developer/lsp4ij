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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.icons.AllIcons;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.TreeUIHelper;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.util.IconUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.tree.TreeUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialog;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.ServerStoreChoice;
import com.redhat.devtools.lsp4ij.settings.ServerGroupConfigurable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.*;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Show list of Debug Adapter Servers as master: in two groups, those which the project shares in {@code .lsp4ij/dap}
 * and those of the IDE, once the project shares debug adapters (G20 of #2588).
 */
public class DebugAdapterServerListConfigurable extends MasterDetailsComponent implements SearchableConfigurable {

    @NonNls
    private static final String ID = "debugAdapterDescriptorFactories";
    private final Project project;
    private String displayNodeName = null;
    private String displayNodeId = null;
    private final DebugAdapterServerListener listener = new DebugAdapterServerListener() {

        @Override
        public void handleAdded(@NotNull DebugAdapterServerListener.AddedEvent event) {
            // The nodes of the other debug adapters stay, with their edits
            onEventDispatchThread(DebugAdapterServerListConfigurable.this::syncTree);
        }

        @Override
        public void handleRemoved(@NotNull DebugAdapterServerListener.RemovedEvent event) {
            onEventDispatchThread(DebugAdapterServerListConfigurable.this::syncTree);
        }

        @Override
        public void handleChanged(@NotNull DebugAdapterServerListener.ChangedEvent event) {
            var serverDefinition = event.serverDefinition;
            if (serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition) {
                // A load of its folder, as by a pull, and the command which an installer set, are taken by its page
                // where it has no edit (#2588)
                ApplicationManager.getApplication().invokeLater(() -> {
                    var configurable = findConfigurable(serverDefinition);
                    if (configurable != null) {
                        configurable.syncFolderChanges();
                    }
                }, ModalityState.any(), project.getDisposed());
                return;
            }
            if (event.commandChanged || event.transportChanged) {
                // The command of DAP server has changed, and with it, its transport, as an installer may set them.
                MyNode[] selectedNodes = myTree.getSelectedNodes(MyNode.class, null);
                for (var selectedNode : selectedNodes) {
                    if (isUserDefined(selectedNode)) {
                        var configurable = ((DebugAdapterServerConfigurable) selectedNode.getConfigurable());
                        var current = configurable.getEditableObject();
                        if (current == serverDefinition) {
                            // -> the command field in the UI must be updated accordingly, and only it: the other
                            // fields keep their edits, which aren't applied yet
                            ApplicationManager.getApplication().invokeLater(configurable::resetCommandLine);
                        }
                    }
                }
            }
        }
    };

    private boolean isTreeInitialized;
    // True to select the group of the debug adapters of the project once the tree is loaded, as Show in Settings of the
    // notification of a project which isn't trusted does (#2588)
    private boolean selectProjectGroup;
    // True once the settings closed, which a load which the banner started no longer updates
    private boolean disposed;
    // Tells that the project isn't trusted, and that its debug adapters wait for it, with an action which trusts it;
    // hidden otherwise
    private final EditorNotificationPanel untrustedBanner = new EditorNotificationPanel(EditorNotificationPanel.Status.Warning);
    // The debug adapters of the project, which the list listens to; null for a disposed or the default project
    private final @Nullable ProjectDebugAdapters projectAdapters;
    // The debug adapters of the project which the user removes with Remove, while it runs: the sync which the removal
    // makes doesn't warn that the edits of their pages are lost, as by a pull
    private final Set<DebugAdapterServerDefinition> removedByTheUser =
            Collections.newSetFromMap(new IdentityHashMap<>());

    public DebugAdapterServerListConfigurable(@NotNull Project project) {
        this.project = project;
        DebugAdapterManager.getInstance().addDebugAdapterServerListener(listener);
        // And the debug adapters which the project shares, which the manager doesn't tell of (#2588)
        projectAdapters = project.isDisposed() || project.isDefault() ? null : ProjectDebugAdapters.getInstance(project);
        if (projectAdapters != null) {
            projectAdapters.addDebugAdapterServerListener(listener);
        }
        untrustedBanner.createActionLabel(LanguageServerBundle.message("language.server.project.not.trusted.trust"),
                this::trustProject);
        untrustedBanner.setVisible(false);
    }

    private static boolean isUserDefined(MyNode node) {
        return node.getConfigurable() instanceof DebugAdapterServerConfigurable configurable
                && configurable.getEditableObject() instanceof UserDefinedDebugAdapterServerDefinition;
    }

    @Override
    @NotNull
    public JComponent createComponent() {
        if (!isTreeInitialized) {
            initTree();
            isTreeInitialized = true;
        }
        return JBUI.Panels.simplePanel(super.createComponent()).addToTop(untrustedBanner);
    }

    @Override
    public @NotNull @NonNls String getId() {
        return ID;
    }

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return DAPBundle.message("debug.adapter");
    }

    @Nullable
    @Override
    public Runnable enableSearch(final String option) {
        return () -> Objects.requireNonNull(SpeedSearchSupply.getSupply(myTree, true)).findAndSelectElement(option);
    }

    @Override
    protected void initTree() {
        super.initTree();
        TreeUIHelper.getInstance()
                .installTreeSpeedSearch(myTree, treePath -> ((MyNode) treePath.getLastPathComponent()).getDisplayName(), true);
    }

    /**
     * Lists the group of the debug adapters of the project first, then that of the IDE, and the debug adapters of a
     * group by their names.
     */
    @Override
    protected Comparator<MyNode> getNodeComparator() {
        Comparator<MyNode> byGroup = Comparator.comparingInt(node ->
                ServerGroupConfigurable.isGroup(node, ServerGroupConfigurable.Group.PROJECT) ? 0
                        : ServerGroupConfigurable.isGroup(node, ServerGroupConfigurable.Group.IDE) ? 1 : 2);
        return byGroup.thenComparing(super.getNodeComparator());
    }

    @Override
    protected @Nullable List<AnAction> createActions(boolean fromPopup) {
        var addAction = new DumbAwareAction(DAPBundle.message("debug.adapter.action.add"), null, IconUtil.getAddIcon()) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                var dialog = new NewDebugAdapterServerDialog(project);
                dialog.show();
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.BGT;
            }
        };
        var removeAction = new DumbAwareAction(DAPBundle.message("debug.adapter.action.remove"), null, IconUtil.getRemoveIcon()) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                MyNode[] selectedNodes = myTree.getSelectedNodes(MyNode.class, null);
                List<DebugAdapterServerDefinition> selected = Stream.of(selectedNodes)
                        .filter(DebugAdapterServerListConfigurable::isUserDefined)
                        .map(node -> ((DebugAdapterServerConfigurable) node.getConfigurable()).getEditableObject())
                        .toList();
                // A debug adapter of the IDE once the user confirmed it, as a language server of the IDE (#2765); one
                // of the project asks on its own, as its folder is removed for everybody
                List<DebugAdapterServerDefinition> ofTheIde = selected.stream()
                        .filter(serverDefinition ->
                                !(serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition))
                        .toList();
                if (!ofTheIde.isEmpty() && !confirmRemoval(ofTheIde)) {
                    return;
                }
                for (var serverDefinition : selected) {
                    if (serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) {
                        // With its folder, once the user confirmed that it is removed for everybody (#2588). The
                        // user removes the edits of its page too, which the sync of the removal doesn't warn of
                        removedByTheUser.add(projectAdapter);
                        try {
                            DebugAdapterStoreActions.removeFromProject(project, projectAdapter);
                        } finally {
                            removedByTheUser.remove(projectAdapter);
                        }
                    } else {
                        DebugAdapterManager.getInstance().removeDebugAdapterServer(serverDefinition);
                    }
                }
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                MyNode[] selectedNodes = myTree.getSelectedNodes(MyNode.class, null);
                boolean enabled = selectedNodes.length > 0 && Stream.of(selectedNodes)
                        .anyMatch(DebugAdapterServerListConfigurable::isUserDefined);
                e.getPresentation().setEnabled(enabled);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                // It reads the selection of the tree, which only the event dispatch thread may, as Delete Server of the
                // language servers does
                return ActionUpdateThread.EDT;
            }
        };

        var importAction = new DumbAwareAction(DAPBundle.message("debug.adapter.action.import"),
                DAPBundle.message("debug.adapter.action.import.description"),
                AllIcons.ToolbarDecorator.Import) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed()) {
                    return;
                }
                // Filled from the template, as the dialog of Add, which the user confirms before it is created
                var dialog = NewDebugAdapterServerDialog.chooseAndCreateImportedDialog(project, myTree);
                if (dialog != null) {
                    // As Add shows it: the debug adapter is created only if the user confirmed it
                    dialog.show();
                    onImportedServerConfirmed(dialog.getCreatedServer());
                }
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setEnabled(!project.isDisposed());
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.BGT;
            }
        };

        // To a zip with a folder for each debug adapter, which Import... reads, as the language servers are exported
        // (#2858)
        var exportAction = new ExportDebugAdapterAction(project, DAPBundle.message("debug.adapter.action.export"),
                DAPBundle.message("debug.adapter.action.export.description"), AllIcons.ToolbarDecorator.Export,
                this::getSelectedUserDefinedDefinitions, this::isAnySelectedUserDefinedNodeModified);
        var exportAllAction = new ExportDebugAdapterAction(project,
                LanguageServerBundle.message("language.server.action.export.all"),
                DAPBundle.message("debug.adapter.action.export.all.description"), AllIcons.Actions.MenuSaveall,
                this::getAllUserDefinedDefinitions, this::isAnyUserDefinedNodeModified);

        List<AnAction> actions = new ArrayList<>(Arrays.asList(addAction, removeAction, Separator.create(),
                importAction, exportAction, exportAllAction));
        if (fromPopup) {
            // Between the IDE and the project, which shares a debug adapter in .lsp4ij/dap (G21 of #2588)
            actions.add(Separator.create());
            actions.add(new StoreAction(LanguageServerBundle.message("language.server.action.copy.to.project"),
                    DAPBundle.message("debug.adapter.action.copy.to.project.description"),
                    AllIcons.Actions.Copy,
                    definition -> isOfTheIde(definition) && ServerStoreChoice.canStoreIn(project),
                    definition -> DebugAdapterStoreActions.copyToProject(project,
                            (UserDefinedDebugAdapterServerDefinition) definition)));
            actions.add(new StoreAction(LanguageServerBundle.message("language.server.action.move.to.project"),
                    DAPBundle.message("debug.adapter.action.move.to.project.description"),
                    AllIcons.Actions.MoveToButton,
                    definition -> isOfTheIde(definition) && ServerStoreChoice.canStoreIn(project),
                    definition -> DebugAdapterStoreActions.moveToProject(project,
                            (UserDefinedDebugAdapterServerDefinition) definition)));
            actions.add(new StoreAction(LanguageServerBundle.message("language.server.action.move.to.ide"),
                    DAPBundle.message("debug.adapter.action.move.to.ide.description"),
                    AllIcons.Actions.MoveToButton,
                    definition -> definition instanceof ProjectUserDefinedDebugAdapterServerDefinition,
                    definition -> DebugAdapterStoreActions.moveToIde(project,
                            (ProjectUserDefinedDebugAdapterServerDefinition) definition)));
        }
        return actions;
    }

    /**
     * Asks the user to confirm that the given debug adapters of the IDE are removed, naming the debug adapter, or the
     * number of them and their names, as the settings of the language servers ask before they delete one (#2765).
     *
     * @return true if the user confirmed it.
     */
    private boolean confirmRemoval(@NotNull List<DebugAdapterServerDefinition> servers) {
        boolean single = servers.size() == 1;
        String message = single
                ? DAPBundle.message("debug.adapter.action.remove.confirm.message", servers.get(0).getDisplayName())
                : DAPBundle.message("debug.adapter.action.remove.confirm.message.several", servers.size(),
                servers.stream().map(DebugAdapterServerDefinition::getDisplayName).collect(Collectors.joining(", ")));
        return Messages.showOkCancelDialog(project, message,
                DAPBundle.message(single
                        ? "debug.adapter.action.remove.confirm.title"
                        : "debug.adapter.action.remove.confirm.title.several"),
                DAPBundle.message("debug.adapter.action.remove.confirm.ok"),
                Messages.getCancelButton(), Messages.getWarningIcon()) == Messages.OK;
    }

    /**
     * Selects the debug adapter which was imported, which the listener has added to the tree, and tells that it was
     * imported.
     *
     * @param created the debug adapter which was created, or null if none was.
     */
    void onImportedServerConfirmed(@Nullable UserDefinedDebugAdapterServerDefinition created) {
        if (created == null || project.isDisposed()) {
            return;
        }
        // By its id: two debug adapters may have the same name
        setDisplayNodeId(created.getId());
        // The nodes of the other debug adapters stay, with their edits
        syncTree();
        Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                DAPBundle.message("debug.adapter.action.import.success.title"),
                DAPBundle.message("debug.adapter.action.import.success.message", created.getDisplayName()),
                NotificationType.INFORMATION), project);
    }

    /**
     * Returns true if the given debug adapter is a user-defined one of the IDE which the project doesn't replace with
     * one of its own, which can be copied or moved to the project.
     */
    private boolean isOfTheIde(@NotNull DebugAdapterServerDefinition definition) {
        return definition instanceof UserDefinedDebugAdapterServerDefinition
                && !(definition instanceof ProjectUserDefinedDebugAdapterServerDefinition)
                && !ProjectDebugAdapters.getSnapshot(project).isShadowed(definition);
    }

    /**
     * An action of the context menu which copies or moves the selected debug adapter between the IDE and the project:
     * it runs at once, as Add and Remove do, on one debug adapter which it applies to, and waits for the edits of its
     * page to be applied first, as they would otherwise be lost, or be written to the other place.
     */
    private final class StoreAction extends DumbAwareAction {

        private final @NotNull String description;
        private final Predicate<DebugAdapterServerDefinition> appliesTo;
        private final Function<DebugAdapterServerDefinition, ? extends @Nullable DebugAdapterServerDefinition> run;

        private StoreAction(@NotNull String text,
                            @NotNull String description,
                            @NotNull Icon icon,
                            @NotNull Predicate<DebugAdapterServerDefinition> appliesTo,
                            @NotNull Function<DebugAdapterServerDefinition, ? extends @Nullable DebugAdapterServerDefinition> run) {
            super(text, description, icon);
            this.description = description;
            this.appliesTo = appliesTo;
            this.run = run;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var configurable = getSingleSelectedConfigurable();
            if (project.isDisposed() || configurable == null || !appliesTo.test(configurable.getEditableObject())
                    || configurable.isModified()) {
                return;
            }
            var result = run.apply(configurable.getEditableObject());
            if (result != null) {
                syncTree();
                var node = findNodeByObject(myRoot, result);
                if (node != null) {
                    selectNodeInTree(node);
                }
            }
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var configurable = project.isDisposed() ? null : getSingleSelectedConfigurable();
            boolean applies = configurable != null && appliesTo.test(configurable.getEditableObject());
            e.getPresentation().setVisible(applies);
            boolean modified = applies && configurable.isModified();
            e.getPresentation().setEnabled(applies && !modified);
            String shown = modified
                    ? LanguageServerBundle.message("language.server.action.apply.changes.first")
                    : description;
            e.getPresentation().setDescription(shown);
            // The settings dialog has no status bar, which would show the description: the menu shows it as the tooltip
            // of the action since IntelliJ 2026.2 (#2864)
            e.getPresentation().putClientProperty(ActionUtil.TOOLTIP_TEXT, shown);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }
    }

    /**
     * Returns the user-defined debug adapters which are selected, which Export exports.
     */
    private @NotNull List<UserDefinedDebugAdapterServerDefinition> getSelectedUserDefinedDefinitions() {
        if (myTree == null) {
            return List.of();
        }
        return Stream.of(myTree.getSelectedNodes(MyNode.class, null))
                .filter(DebugAdapterServerListConfigurable::isUserDefined)
                .map(node -> (UserDefinedDebugAdapterServerDefinition)
                        ((DebugAdapterServerConfigurable) node.getConfigurable()).getEditableObject())
                .toList();
    }

    /**
     * Returns the user-defined debug adapters, which Export All exports: those which the project shares, as the list
     * shows them first (#2588), and those of the IDE, also one which a debug adapter of the project replaces, as for
     * the language servers. The export has no ids, so that its import makes new ones.
     */
    private @NotNull List<UserDefinedDebugAdapterServerDefinition> getAllUserDefinedDefinitions() {
        if (project.isDisposed()) {
            return List.of();
        }
        return Stream.concat(ProjectDebugAdapters.getSnapshot(project).getDebugAdapterServers().stream(),
                        DebugAdapterManager.getInstance().getDebugAdapterServers().stream()
                                .filter(UserDefinedDebugAdapterServerDefinition.class::isInstance)
                                .map(UserDefinedDebugAdapterServerDefinition.class::cast))
                .toList();
    }

    private boolean isAnySelectedUserDefinedNodeModified() {
        return myTree != null && Stream.of(myTree.getSelectedNodes(MyNode.class, null))
                .filter(DebugAdapterServerListConfigurable::isUserDefined)
                .anyMatch(node -> node.getConfigurable().isModified());
    }

    private boolean isAnyUserDefinedNodeModified() {
        return serverConfigurables().stream()
                .anyMatch(configurable -> configurable.isModified()
                        && configurable.getEditableObject() instanceof UserDefinedDebugAdapterServerDefinition);
    }

    /**
     * Returns the page of the one debug adapter which is selected, or null if none, or several, are.
     */
    private @Nullable DebugAdapterServerConfigurable getSingleSelectedConfigurable() {
        MyNode[] selectedNodes = myTree.getSelectedNodes(MyNode.class, null);
        return selectedNodes.length == 1 && selectedNodes[0].getConfigurable() instanceof DebugAdapterServerConfigurable configurable
                ? configurable
                : null;
    }

    /**
     * Returns the page of the given debug adapter, which the tree has, or null.
     */
    private @Nullable DebugAdapterServerConfigurable findConfigurable(@NotNull DebugAdapterServerDefinition definition) {
        return serverConfigurables().stream()
                .filter(configurable -> configurable.getEditableObject() == definition)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the pages of the debug adapters of the list, also those in its groups.
     */
    private @NotNull List<DebugAdapterServerConfigurable> serverConfigurables() {
        if (myRoot == null) {
            return List.of();
        }
        return TreeUtil.treeNodeTraverser(myRoot)
                .filter(MyNode.class)
                .filterMap(node -> node.getConfigurable() instanceof DebugAdapterServerConfigurable configurable
                        ? configurable
                        : null)
                .toList();
    }

    /**
     * Runs the given change of the tree on the event dispatch thread, at once if it is there.
     */
    private void onEventDispatchThread(@NotNull Runnable change) {
        if (ApplicationManager.getApplication().isDispatchThread()) {
            change.run();
        } else {
            ApplicationManager.getApplication().invokeLater(change, ModalityState.any(), project.getDisposed());
        }
    }

    /**
     * Returns true if the list shows the debug adapters in two groups, those of the project and those of the IDE: only
     * once the project shares debug adapters, or has their folder {@code .lsp4ij/dap}, so that the list of those who
     * don't use them stays as it was (G20 of #2588).
     */
    private boolean isGrouped() {
        if (project.isDisposed() || project.isDefault()) {
            return false;
        }
        if (!ProjectDebugAdapters.getSnapshot(project).isEmpty()) {
            return true;
        }
        Path folder = ProjectServersLoader.getServersFolder(project, false);
        return folder != null && Files.isDirectory(folder);
    }

    /**
     * Loads the tree again, with a new page for each debug adapter, which loses their edits, as Reset does.
     */
    private void reloadTree() {
        for (var configurable : serverConfigurables()) {
            configurable.disposeUIResources();
        }
        myRoot.removeAllChildren();
        syncTree();
    }

    /**
     * Updates the tree with the debug adapters of the IDE and of the project as they are now: the node of a debug
     * adapter which is still there stays, with its page and its edits, under its group, a new one gets a node, and the
     * node of one which is gone is removed. The groups come and go as the project shares debug adapters or not
     * ({@link #isGrouped()}), and a debug adapter of the IDE which one of the project replaces shows that it is
     * replaced.
     */
    private void syncTree() {
        if (project.isDisposed() || myRoot == null || myTree == null) {
            return;
        }
        var selected = getSelectedNode();
        // The node of each debug adapter which the tree has, by its definition
        Map<DebugAdapterServerDefinition, MyNode> nodes = new IdentityHashMap<>();
        MyNode projectGroup = null;
        MyNode ideGroup = null;
        for (var node : TreeUtil.treeNodeTraverser(myRoot).filter(MyNode.class)) {
            if (node.getConfigurable() instanceof DebugAdapterServerConfigurable configurable) {
                nodes.put(configurable.getEditableObject(), node);
            } else if (ServerGroupConfigurable.isGroup(node, ServerGroupConfigurable.Group.PROJECT)) {
                projectGroup = node;
            } else if (ServerGroupConfigurable.isGroup(node, ServerGroupConfigurable.Group.IDE)) {
                ideGroup = node;
            }
        }
        List<MyNode> ideNodes = new ArrayList<>();
        for (var definition : DebugAdapterManager.getInstance().getDebugAdapterServers()) {
            ideNodes.add(nodeOf(definition, nodes));
        }
        List<MyNode> projectNodes = new ArrayList<>();
        for (var definition : ProjectDebugAdapters.getSnapshot(project).getDebugAdapterServers()) {
            projectNodes.add(nodeOf(definition, nodes));
        }
        // What remains are the nodes of the debug adapters which are gone, as the folder of one of the project which a
        // pull deleted, whose edits are lost with them, which the user is told, unless the user removed it
        List<String> lostEdits = new ArrayList<>();
        for (var gone : nodes.values()) {
            if (gone.getConfigurable() instanceof DebugAdapterServerConfigurable configurable
                    && !removedByTheUser.contains(configurable.getEditableObject())
                    && configurable.hasEditsOfItsFolder()) {
                lostEdits.add(configurable.getDisplayName());
            }
            gone.getConfigurable().disposeUIResources();
        }
        for (var node : TreeUtil.treeNodeTraverser(myRoot).filter(MyNode.class).toList()) {
            node.removeAllChildren();
        }
        myRoot.removeAllChildren();
        var comparator = getNodeComparator();
        ideNodes.sort(comparator);
        projectNodes.sort(comparator);
        if (isGrouped()) {
            if (projectGroup == null) {
                projectGroup = new MyNode(new ServerGroupConfigurable(ServerGroupConfigurable.Group.PROJECT,
                        DAPBundle.message("debug.adapters.group.project"), this::createProjectGroupPage));
            } else {
                // Which tells the folders which wait for the trust of the project, which a load after it lists
                ((ServerGroupConfigurable) projectGroup.getConfigurable()).updatePage();
            }
            if (ideGroup == null) {
                ideGroup = new MyNode(new ServerGroupConfigurable(ServerGroupConfigurable.Group.IDE,
                        LanguageServerBundle.message("language.servers.group.ide"),
                        () -> createGroupPage(DAPBundle.message("debug.adapters.group.ide.description"))));
            }
            myRoot.add(projectGroup);
            myRoot.add(ideGroup);
            projectNodes.forEach(projectGroup::add);
            ideNodes.forEach(ideGroup::add);
        } else {
            ideNodes.forEach(myRoot::add);
            projectNodes.forEach(myRoot::add);
        }
        ((DefaultTreeModel) myTree.getModel()).reload();
        TreeUtil.expandAll(myTree);
        updateUntrustedBanner();
        if (selected != null && selected.getParent() != null) {
            selectNodeInTree(selected);
        }
        selectProjectGroupIfAsked();
        if (!lostEdits.isEmpty()) {
            Notifications.Bus.notify(new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    DAPBundle.message("dap.project.gone.title"),
                    DAPBundle.message("dap.project.gone.edits", String.join(", ", lostEdits)),
                    NotificationType.WARNING), project);
        }

        // Select the correct node if name is set, reset name
        if (displayNodeName != null) {
            ApplicationManager.getApplication().invokeLater(() -> {
                selectNodeInTree(displayNodeName);
                displayNodeName = null;
            });
        }
        selectDisplayNode();
    }

    /**
     * Selects the node of {@link #displayNodeId}, if it is set, by its id, which tells apart debug adapters of the same
     * name: the one which the project shares, which replaces the one of the IDE of its id in the project.
     */
    private void selectDisplayNode() {
        String id = displayNodeId;
        if (id == null) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            var debugAdapter = project.isDisposed()
                    ? null
                    : DebugAdapterManager.getInstance().getDebugAdapterServerById(project, id);
            var node = debugAdapter != null ? findNodeByObject(myRoot, debugAdapter) : null;
            if (node != null) {
                selectNodeInTree(node);
            }
            displayNodeId = null;
        });
    }

    /**
     * Returns the node of the given debug adapter, which the tree has already, and which is taken out of the given
     * nodes, or a new one.
     */
    private @NotNull MyNode nodeOf(@NotNull DebugAdapterServerDefinition definition,
                                   @NotNull Map<DebugAdapterServerDefinition, MyNode> nodes) {
        MyNode node = nodes.remove(definition);
        return node != null ? node : new ServerNode(new DebugAdapterServerConfigurable(definition, TREE_UPDATER, project));
    }

    /**
     * The node of a debug adapter, which tells that a debug adapter of the project replaces it, for one of the IDE
     * whose id the project has.
     */
    private final class ServerNode extends MyNode {

        private ServerNode(@NotNull DebugAdapterServerConfigurable configurable) {
            super(configurable);
        }

        @Override
        public @Nullable String getLocationString() {
            if (!(getConfigurable() instanceof DebugAdapterServerConfigurable configurable)) {
                // The settings closed, which takes the page from the node, and the tree still measures the row as it
                // loses the focus (#2878)
                return null;
            }
            var definition = configurable.getEditableObject();
            return !project.isDisposed() && !(definition instanceof ProjectUserDefinedDebugAdapterServerDefinition)
                    && ProjectDebugAdapters.getSnapshot(project).isShadowed(definition)
                    ? LanguageServerBundle.message("language.servers.group.ide.shadowed")
                    : null;
        }
    }

    /**
     * Creates the page of the group of the debug adapters of the project: where they are stored, and those which wait
     * for the trust of a project which isn't trusted, which the list doesn't show yet.
     */
    private @NotNull JComponent createProjectGroupPage() {
        var text = new StringBuilder(DAPBundle.message("debug.adapters.group.project.description"));
        if (isWaitingForTrust()) {
            var waiting = ProjectServersLoader.getServerFolderNames(project, false);
            if (waiting == null) {
                // Which the log tells why
                text.append("<br><br>").append(DAPBundle.message("debug.adapters.group.project.waiting.unlisted"));
            } else if (!waiting.isEmpty()) {
                text.append("<br><br>").append(LanguageServerBundle.message("language.servers.group.project.waiting",
                        StringUtil.escapeXmlEntities(String.join(", ", waiting))));
            }
        }
        return createGroupPage(text.toString());
    }

    /**
     * Returns true if the debug adapters of the project wait for its trust: the last load found it untrusted, also
     * once the IDE trusts it in another way, which loads nothing until the user trusts it from LSP4IJ.
     */
    private boolean isWaitingForTrust() {
        return !project.isDisposed() && !project.isDefault()
                && ProjectServersLoader.getInstance(project).isWaitingForTrust();
    }

    private static @NotNull JComponent createGroupPage(@NotNull String html) {
        var label = new JBLabel("<html>" + html + "</html>");
        label.setVerticalAlignment(JBLabel.TOP);
        label.setAllowAutoWrapping(true);
        return JBUI.Panels.simplePanel().addToTop(label);
    }

    /**
     * Shows the banner of a project which isn't trusted, whose debug adapters wait for its trust, or hides it: as the
     * list is shown, and once the user acted, as the IDE tells no change of the trust which LSP4IJ may listen to.
     */
    private void updateUntrustedBanner() {
        var waiting = isWaitingForTrust() ? ProjectServersLoader.getServerFolderNames(project, false) : List.<String>of();
        if (waiting == null) {
            // The folders couldn't be listed, which the log tells why: the banner still tells that they wait
            untrustedBanner.setText(DAPBundle.message("debug.adapters.project.not.trusted.unlisted"));
        } else if (!waiting.isEmpty()) {
            untrustedBanner.setText(DAPBundle.message("debug.adapters.project.not.trusted", waiting.size()));
        }
        untrustedBanner.setVisible(waiting == null || !waiting.isEmpty());
    }

    /**
     * Asks the user to trust the project, from the banner, and lists its debug adapters once they are loaded.
     */
    private void trustProject() {
        if (project.isDisposed()) {
            return;
        }
        var loader = ProjectServersLoader.getInstance(project);
        loader.trust();
        updateUntrustedBanner();
        loader.whenLoaded().thenRun(() -> onEventDispatchThread(() -> {
            // Not once the settings closed
            if (!disposed) {
                syncTree();
            }
        }));
    }

    private void selectProjectGroupIfAsked() {
        if (!selectProjectGroup || myRoot == null) {
            return;
        }
        for (int i = 0; i < myRoot.getChildCount(); i++) {
            if (ServerGroupConfigurable.isGroup(myRoot.getChildAt(i), ServerGroupConfigurable.Group.PROJECT)) {
                selectProjectGroup = false;
                selectNodeInTree((MyNode) myRoot.getChildAt(i));
                return;
            }
        }
    }

    /**
     * Selects the group of the debug adapters of the project once the list is shown, as Show in Settings of the
     * notification of a project which isn't trusted does, whose page lists those which wait for its trust.
     */
    @ApiStatus.Internal
    public void selectProjectGroup() {
        this.selectProjectGroup = true;
    }

    /**
     * Set the node which should be displayed when opening the setting
     *
     * @param displayNodeName display name of the language server definition
     */
    public void setDisplayNodeName(String displayNodeName) {
        this.displayNodeName = displayNodeName;
    }

    /**
     * Sets the debug adapter which should be displayed when opening the settings, by its id, which, unlike its name,
     * is unique.
     *
     * @param displayNodeId the id of the debug adapter.
     */
    public void setDisplayNodeId(@NotNull String displayNodeId) {
        this.displayNodeId = displayNodeId;
    }

    /**
     * Opens the settings with the debug adapter of the given id selected.
     *
     * @param project  the project whose settings open.
     * @param serverId the id of the debug adapter.
     */
    @ApiStatus.Internal
    public static void showServer(@NotNull Project project, @NotNull String serverId) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, DebugAdapterServerListConfigurable.class,
                configurable -> {
                    configurable.displayNodeId = serverId;
                    if (configurable.myRoot.getChildCount() > 0) {
                        // Settings in a window which isn't modal, which shows this page already, don't load it again
                        configurable.selectDisplayNode();
                    }
                });
    }

    @Override
    public void reset() {
        // Asked before the tree is loaded, which selects the group already, as the reset of the list selects the node
        // selected the last time the list was shown after it
        boolean selectGroup = selectProjectGroup;
        reloadTree();
        super.reset();
        selectProjectGroup |= selectGroup;
        selectProjectGroupIfAsked();
    }

    @Override
    public void disposeUIResources() {
        disposed = true;
        super.disposeUIResources();
        DebugAdapterManager.getInstance().removeDebugAdapterServerListener(listener);
        if (projectAdapters != null) {
            projectAdapters.removeDebugAdapterServerListener(listener);
        }
    }

    @TestOnly
    void selectNodeAndInitializeDetails(@NotNull DebugAdapterServerDefinition definition) {
        MyNode node = findNodeByObject(myRoot, definition);
        if (node != null) {
            setSelectedNode(node);
            myTree.setSelectionPath(new TreePath(node.getPath()));
        }
    }

    @TestOnly
    @NotNull EditorNotificationPanel getUntrustedBanner() {
        return untrustedBanner;
    }
}
