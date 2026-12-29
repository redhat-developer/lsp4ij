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
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.icons.AllIcons;
import com.intellij.ide.BrowserUtil;
import com.intellij.ide.DataManager;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.MessageType;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.popup.Balloon;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.CheckedDisposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.EditorNotificationPanel;
import com.intellij.ui.TreeUIHelper;
import com.intellij.ui.awt.RelativePoint;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.ui.tree.TreeUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.console.explorer.actions.CopyStartServerCommandAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.DeleteServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ExportServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.InstallServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.OpenLanguageServerDialogAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ReinstallServerAction;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.ShowMessageTask;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.ServerStoreChoice;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;
import org.jetbrains.annotations.TestOnly;

import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.SwingUtilities;
import javax.swing.event.HyperlinkEvent;
import javax.swing.tree.DefaultTreeModel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.Point;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * UI settings which show:
 *
 * <ul>
 *     <li>list of language server as master on the left</li>
 *     <li>the settings detail of the selected language server on the right</li>
 * </ul>
 */
public class LanguageServerListConfigurable extends MasterDetailsComponent implements SearchableConfigurable {

    @NonNls
    private static final String ID = "LanguageServers";
    private String displayNodeName = null;
    private @Nullable String displayNodeId = null;

    private final Project project;
    private final LanguageServerDefinitionListener listener = new LanguageServerDefinitionListener() {

        @Override
        public void handleAdded(@NotNull LanguageServerDefinitionListener.LanguageServerAddedEvent event) {
            onEventDispatchThread(LanguageServerListConfigurable.this::syncTree);
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerDefinitionListener.LanguageServerRemovedEvent event) {
            // The nodes of the other language servers stay, with their edits
            onEventDispatchThread(LanguageServerListConfigurable.this::syncTree);
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            // An update of an installer, and a load of the folder of a language server which the project shares, as
            // by a pull, are taken by its page where it has no edit (#2588)
            if (event.getUpdatedBy() != LanguageServerDefinitionEvent.UpdatedBy.INSTALLER
                    && !(event.serverDefinition instanceof ProjectUserDefinedLanguageServerDefinition)) {
                return;
            }
            syncLater(event.serverDefinition.getId());
        }
    };
    // The configurations of the language servers of the project, which a load of their folders changes, as a pull of
    // their settings.json, which the listener above doesn't hear of: their pages take them where they have no edit
    private final LanguageServerSettingsListener configurationsListener = event -> syncLater(event.languageServerId());

    private boolean isTreeInitialized;
    private final LanguageServersConfigurationTab configurationTab = new LanguageServersConfigurationTab();
    private final CheckedDisposable balloonDisposable = Disposer.newCheckedDisposable("LanguageServerListConfigurable.balloons");
    private final Set<String> pendingInstallerUpdateServerIds = ConcurrentHashMap.newKeySet();
    private final Map<Notification, AtomicReference<Balloon>> preparedFeedbackBalloons = Collections.synchronizedMap(new WeakHashMap<>());
    private @NotNull Supplier<? extends @NotNull Collection<? extends LanguageServerDefinition>> serverDefinitionsSupplier;
    private @Nullable BiConsumer<@Nullable Component, @NotNull Notification> feedbackObserver;
    private @Nullable Balloon lastFeedbackBalloon;
    private @Nullable JPanel lastFeedbackPanel;
    private long lastFeedbackFadeoutTime = -1L;
    // True to select the group of the language servers of the project once the tree is loaded, as Show in Settings of
    // the notification of a project which isn't trusted does (#2588)
    private boolean selectProjectGroup;
    // Tells that the project isn't trusted, and that its language servers wait for it, with an action which trusts it;
    // hidden otherwise
    private final EditorNotificationPanel untrustedBanner = new EditorNotificationPanel(EditorNotificationPanel.Status.Warning);
    // The language servers of the project, which the list listens to; null for a disposed or the default project
    private final @Nullable ProjectLanguageServers projectServers;
    // The language servers of the project which the user removes with Remove, while it runs: the sync which the removal
    // makes doesn't warn that the edits of their pages are lost, as by a pull
    private final Set<LanguageServerDefinition> removedByTheUser = Collections.newSetFromMap(new IdentityHashMap<>());

    public LanguageServerListConfigurable(@NotNull Project project) {
        this.project = project;
        this.serverDefinitionsSupplier = () -> LanguageServersRegistry.getInstance().getServerDefinitions();
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(listener);
        // And the language servers which the project shares, which the registry doesn't tell of (#2588)
        projectServers = project.isDisposed() || project.isDefault() ? null : ProjectLanguageServers.getInstance(project);
        if (projectServers != null) {
            projectServers.addLanguageServerDefinitionListener(listener);
            projectServers.getStore().getConfigurations().addSettingsListener(configurationsListener);
        }
        untrustedBanner.createActionLabel(LanguageServerBundle.message("language.server.project.not.trusted.trust"),
                this::trustProject);
        untrustedBanner.setVisible(false);
    }

    @Override
    @NotNull
    public JComponent createComponent() {
        if (!isTreeInitialized) {
            initTree();
            isTreeInitialized = true;
        }
        // Two tabs: the list of language servers, and the settings for all of them (#2383)
        var tabs = new JBTabbedPane();
        tabs.addTab(LanguageServerBundle.message("language.servers.tab.servers"),
                JBUI.Panels.simplePanel(super.createComponent()).addToTop(untrustedBanner));
        tabs.addTab(LanguageServerBundle.message("language.servers.tab.configuration"), configurationTab.createComponent());
        return tabs;
    }

    @Override
    public @NotNull @NonNls String getId() {
        return ID;
    }

    @Override
    public @NlsContexts.ConfigurableName String getDisplayName() {
        return LanguageServerBundle.message("language.servers");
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
     * Lists the group of the language servers of the project first, then that of the IDE, and the language servers of
     * a group by their names.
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
        // The actions of the LSP Consoles, with their texts and icons, so that both places match (#2765)
        var addAction = new OpenLanguageServerDialogAction(project, this::takenServerNames);
        var removeAction = new DeleteServerAction(this::getSelectedUserDefinedDefinitions, ActionUpdateThread.EDT,
                project,
                (owner, projectServer) -> {
                    // The user removes the edits of its page too, which the sync of the removal doesn't warn of
                    removedByTheUser.add(projectServer);
                    try {
                        return LanguageServerStoreActions.removeFromProject(owner, projectServer);
                    } finally {
                        removedByTheUser.remove(projectServer);
                    }
                });
        var importAction = new DumbAwareAction(
                LanguageServerBundle.message("language.server.action.import"),
                LanguageServerBundle.message("language.server.action.import.description"),
                AllIcons.ToolbarDecorator.Import) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed()) {
                    return;
                }
                NewLanguageServerDialog dialog = createImportedServerDialog(
                        NewLanguageServerDialog.chooseTemplateFolder(project),
                        resolveAnchorComponent(e));
                if (dialog != null && dialog.showAndGet()) {
                    onImportedServerConfirmed(e, dialog.getCreatedDefinition());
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
        var exportSelectedAction = new ExportServerAction(
                this::getSelectedExportableDefinitions,
                ActionUpdateThread.EDT,
                this::showSettingsFeedback);
        exportSelectedAction.setDisabledReasonSupplier(() -> applyChangesFirstReason(isAnySelectedUserDefinedNodeModified()));
        var exportAllAction = new ExportServerAction(
                this::getAllExportableDefinitions,
                LanguageServerBundle.message("language.server.action.export.all"),
                LanguageServerBundle.message("language.server.action.export.all.description"),
                AllIcons.Actions.MenuSaveall,
                ActionUpdateThread.EDT,
                this::showSettingsFeedback);
        exportAllAction.setDisabledReasonSupplier(() -> applyChangesFirstReason(isAnyUserDefinedNodeModified()));
        var installAction = new InstallServerAction(
                this::getSingleSelectedDefinition,
                LanguageServerListConfigurable::hasInstaller,
                ActionUpdateThread.EDT,
                project);
        installAction.setFeedbackHandler(this::showSettingsFeedback);
        installAction.setNotificationPreparer(this::prepareSettingsFeedback);
        installAction.setDisabledReasonSupplier(() -> applyChangesFirstReason(isSingleSelectedNodeModified()));
        var reinstallAction = new ReinstallServerAction(
                this::getSingleSelectedDefinition,
                LanguageServerListConfigurable::hasInstaller,
                ActionUpdateThread.EDT,
                project);
        reinstallAction.setFeedbackHandler(this::showSettingsFeedback);
        reinstallAction.setNotificationPreparer(this::prepareSettingsFeedback);
        reinstallAction.setDisabledReasonSupplier(() -> applyChangesFirstReason(isSingleSelectedNodeModified()));
        var copyStartCommandAction = new DumbAwareAction(
                LanguageServerBundle.message("language.server.action.copy.command.text"),
                LanguageServerBundle.message("language.server.action.copy.command.description"),
                AllIcons.Actions.Copy) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed() || isSingleSelectedNodeModified()) {
                    return;
                }
                String command = getConfiguredStartCommand(getSingleSelectedDefinition(), project);
                if (command != null) {
                    CopyStartServerCommandAction.copyToClipboard(command);
                }
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                e.getPresentation().setDescription(LanguageServerBundle.message("language.server.action.copy.command.description"));
                if (project.isDisposed()) {
                    e.getPresentation().setEnabled(false);
                    return;
                }
                if (isSingleSelectedNodeModified()) {
                    e.getPresentation().setEnabled(false);
                    e.getPresentation().setDescription(LanguageServerBundle.message("language.server.action.apply.changes.first"));
                    return;
                }
                boolean enabled = getConfiguredStartCommand(getSingleSelectedDefinition(), project) != null;
                e.getPresentation().setEnabled(enabled);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };

        List<AnAction> actions = new ArrayList<>(Arrays.asList(
                addAction,
                removeAction,
                Separator.create(),
                importAction,
                exportSelectedAction,
                exportAllAction,
                Separator.create(),
                installAction,
                reinstallAction,
                Separator.create(),
                copyStartCommandAction
        ));
        if (fromPopup) {
            // Between the IDE and the project, which shares a language server in .lsp4ij/lsp (G21 of #2588)
            actions.add(Separator.create());
            actions.add(new StoreAction("language.server.action.copy.to.project", AllIcons.Actions.Copy,
                    definition -> isOfTheIde(definition) && ServerStoreChoice.canStoreIn(project),
                    definition -> LanguageServerStoreActions.copyToProject(project,
                            (UserDefinedLanguageServerDefinition) definition)));
            actions.add(new StoreAction("language.server.action.move.to.project", AllIcons.Actions.MoveToButton,
                    definition -> isOfTheIde(definition) && ServerStoreChoice.canStoreIn(project),
                    definition -> LanguageServerStoreActions.moveToProject(project,
                            (UserDefinedLanguageServerDefinition) definition)));
            actions.add(new StoreAction("language.server.action.move.to.ide", AllIcons.Actions.MoveToButton,
                    definition -> definition instanceof ProjectUserDefinedLanguageServerDefinition,
                    definition -> LanguageServerStoreActions.moveToIde(project,
                            (ProjectUserDefinedLanguageServerDefinition) definition)));
        }
        return actions;
    }

    /**
     * Returns true if the given language server is a user-defined one of the IDE which the project doesn't replace
     * with one of its own, which can be copied or moved to the project.
     */
    private boolean isOfTheIde(@NotNull LanguageServerDefinition definition) {
        return definition instanceof UserDefinedLanguageServerDefinition
                && !(definition instanceof ProjectUserDefinedLanguageServerDefinition)
                && !ProjectLanguageServers.getSnapshot(project).isShadowed(definition);
    }

    /**
     * An action of the context menu which copies or moves the selected language server between the IDE and the
     * project: it runs at once, as Add and Remove do, on one language server which it applies to, and waits for the
     * edits of its page to be applied first, as they would otherwise be lost, or be written to the other place.
     */
    private final class StoreAction extends DumbAwareAction {

        private final Predicate<LanguageServerDefinition> appliesTo;
        private final Function<LanguageServerDefinition, ? extends @Nullable LanguageServerDefinition> run;

        private StoreAction(@NotNull @PropertyKey(resourceBundle = LanguageServerBundle.BUNDLE) String key,
                            @NotNull Icon icon,
                            @NotNull Predicate<LanguageServerDefinition> appliesTo,
                            @NotNull Function<LanguageServerDefinition, ? extends @Nullable LanguageServerDefinition> run) {
            super(LanguageServerBundle.message(key), LanguageServerBundle.message(key + ".description"), icon);
            this.appliesTo = appliesTo;
            this.run = run;
        }

        @Override
        public void actionPerformed(@NotNull AnActionEvent e) {
            var definition = getSingleSelectedDefinition();
            if (project.isDisposed() || definition == null || !appliesTo.test(definition)
                    || isSingleSelectedNodeModified()) {
                return;
            }
            var result = run.apply(definition);
            if (result != null) {
                syncTree();
                selectNodeAndInitializeDetails(result);
            }
        }

        @Override
        public void update(@NotNull AnActionEvent e) {
            var definition = project.isDisposed() ? null : getSingleSelectedDefinition();
            boolean applies = definition != null && appliesTo.test(definition);
            e.getPresentation().setVisible(applies);
            String reason = applies ? applyChangesFirstReason(isSingleSelectedNodeModified()) : null;
            e.getPresentation().setEnabled(applies && reason == null);
            String description = reason != null ? reason : getTemplatePresentation().getDescription();
            e.getPresentation().setDescription(description);
            // The settings dialog has no status bar, which would show the description: the menu shows it as the tooltip
            // of the action since IntelliJ 2026.2 (#2864)
            e.getPresentation().putClientProperty(ActionUtil.TOOLTIP_TEXT, description);
        }

        @Override
        public @NotNull ActionUpdateThread getActionUpdateThread() {
            return ActionUpdateThread.EDT;
        }
    }

    private @NotNull List<LanguageServerDefinition> getSelectedDefinitions() {
        if (project.isDisposed()) {
            return List.of();
        }
        MyNode[] selectedNodes = myTree.getSelectedNodes(MyNode.class, null);
        if (selectedNodes.length == 0) {
            return List.of();
        }
        return Stream.of(selectedNodes)
                .map(MyNode::getConfigurable)
                .filter(LanguageServerConfigurable.class::isInstance)
                .map(LanguageServerConfigurable.class::cast)
                .map(LanguageServerConfigurable::getEditableObject)
                .filter(Objects::nonNull)
                .toList();
    }

    private @Nullable LanguageServerDefinition getSingleSelectedDefinition() {
        List<LanguageServerDefinition> selected = getSelectedDefinitions();
        return selected.size() == 1 ? selected.get(0) : null;
    }

    private @NotNull List<LanguageServerDefinition> getSelectedUserDefinedDefinitions() {
        return getSelectedDefinitions().stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .toList();
    }

    private @NotNull List<LanguageServerDefinition> getSelectedExportableDefinitions() {
        return getSelectedUserDefinedDefinitions();
    }

    /**
     * Returns the user-defined language servers of the list, which Export All exports: those which the project shares,
     * as the list shows them first (#2588), and those of the IDE, also one which a language server of the project
     * replaces. The export has no ids, so that its import, which stores a language server in the IDE unless the user
     * stores it in the project, makes new ones.
     */
    private @NotNull List<LanguageServerDefinition> getAllExportableDefinitions() {
        if (project.isDisposed()) {
            return List.of();
        }
        return Stream.concat(ProjectLanguageServers.getSnapshot(project).getServerDefinitions().stream(),
                        serverDefinitionsSupplier.get().stream()
                                .filter(UserDefinedLanguageServerDefinition.class::isInstance))
                .map(LanguageServerDefinition.class::cast)
                .toList();
    }

    static boolean hasInstaller(@NotNull LanguageServerDefinition definition) {
        if (!definition.hasInstaller()) {
            return false;
        }
        if (definition instanceof UserDefinedLanguageServerDefinition userDef
                && definition.getServerInstaller() instanceof UserDefinedLanguageServerInstaller) {
            return !isEmptyInstallerConfiguration(userDef.getInstallerConfigurationContent());
        }
        return true;
    }

    private static boolean isEmptyInstallerConfiguration(@Nullable String content) {
        if (StringUtils.isBlank(content)) {
            return true;
        }
        String trimmed = content.trim();
        if ("{}".equals(trimmed)) {
            return true;
        }
        try {
            JsonElement parsed = JsonParser.parseString(trimmed);
            return parsed.isJsonObject() && parsed.getAsJsonObject().isEmpty();
        } catch (Exception e) {
            // Non-blank invalid JSON stays enabled so the installer reports the problem
            return false;
        }
    }

    private boolean isNodeModified(@Nullable MyNode node) {
        return node != null && node.getConfigurable() instanceof LanguageServerConfigurable lsConfigurable
                && lsConfigurable.isModified();
    }

    private boolean isAnySelectedUserDefinedNodeModified() {
        syncPendingInstallerUpdates(null);
        if (project.isDisposed()) {
            return false;
        }
        MyNode[] selectedNodes = myTree.getSelectedNodes(MyNode.class, null);
        for (MyNode node : selectedNodes) {
            if (node.getConfigurable() instanceof LanguageServerConfigurable lsConfigurable
                    && lsConfigurable.getEditableObject() instanceof UserDefinedLanguageServerDefinition
                    && lsConfigurable.isModified()) {
                return true;
            }
        }
        return false;
    }

    private boolean isSingleSelectedNodeModified() {
        syncPendingInstallerUpdates(null);
        if (project.isDisposed()) {
            return false;
        }
        // The language server which the actions of one apply to (getSingleSelectedDefinition), also with a group
        // selected with it
        var selectedServers = Stream.of(myTree.getSelectedNodes(MyNode.class, null))
                .filter(node -> node.getConfigurable() instanceof LanguageServerConfigurable)
                .toList();
        return selectedServers.size() == 1 && isNodeModified(selectedServers.get(0));
    }

    private boolean isAnyUserDefinedNodeModified() {
        syncPendingInstallerUpdates(null);
        if (project.isDisposed() || myRoot == null) {
            return false;
        }
        for (var lsConfigurable : serverConfigurables()) {
            if (lsConfigurable.getEditableObject() instanceof UserDefinedLanguageServerDefinition
                    && lsConfigurable.isModified()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the pages of the language servers of the list, also those in its groups.
     */
    private @NotNull List<LanguageServerConfigurable> serverConfigurables() {
        return TreeUtil.treeNodeTraverser(myRoot)
                .filter(MyNode.class)
                .filterMap(node -> node.getConfigurable() instanceof LanguageServerConfigurable lsConfigurable
                        ? lsConfigurable
                        : null)
                .toList();
    }

    private static @Nullable String applyChangesFirstReason(boolean modified) {
        return modified ? LanguageServerBundle.message("language.server.action.apply.changes.first") : null;
    }

    private static final Pattern TRUSTED_HTML_TOKEN = Pattern.compile(
            "(?is)<(/?)(b|i|code|ul|li|p)\\s*>|<br\\s*/?>|<a\\s+href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')\\s*>|</a>");
    private static final Pattern UNESCAPED_AMPERSAND = Pattern.compile(
            "&(?!(?:lt|gt|amp|quot|apos|#\\d+|#x[0-9a-fA-F]+);)");

    private @Nullable Component resolveAnchorComponent(@Nullable AnActionEvent e) {
        if (e != null) {
            var inputEvent = e.getInputEvent();
            if (inputEvent != null && inputEvent.getComponent() != null && inputEvent.getComponent().isShowing()) {
                return inputEvent.getComponent();
            }
            Component contextComponent = e.getData(PlatformDataKeys.CONTEXT_COMPONENT);
            if (contextComponent != null && contextComponent.isShowing()) {
                return contextComponent;
            }
        }
        return myTree != null && myTree.isShowing() ? myTree : null;
    }

    void prepareSettingsFeedback(@NotNull Notification notification) {
        AtomicReference<Balloon> balloonRef = new AtomicReference<>();
        preparedFeedbackBalloons.put(notification, balloonRef);
        registerFeedbackExpiryListener(notification, balloonRef);
    }

    /**
     * Hides the balloon of the given notification once it expires. The handler holds the balloon only, not this page:
     * a notification which IntelliJ keeps in its history, as the result of an export, would otherwise keep a closed
     * Settings page (#2657), whose {@link #disposeUIResources()} lets go of the balloon as well.
     */
    private static void registerFeedbackExpiryListener(@NotNull Notification notification,
                                                       @NotNull AtomicReference<Balloon> balloonRef) {
        notification.whenExpired(() -> {
            // The entry of a prepared notification stays, so that showSettingsFeedback finds that its handler is
            // registered, also once it ran: a second whenExpired, while expire() runs on the installer thread, would
            // add to the list which expire() iterates, which IntelliJ 2025.3 doesn't synchronize
            // (ConcurrentModificationException). The entry goes with the notification, as the map is weak.
            Balloon balloon = balloonRef.getAndSet(null);
            if (balloon == null) {
                return;
            }
            Runnable hideBalloon = () -> {
                if (!balloon.isDisposed()) {
                    balloon.hide();
                }
                if (!balloon.isDisposed()) {
                    Disposer.dispose(balloon);
                }
            };
            if (ApplicationManager.getApplication().isDispatchThread()) {
                hideBalloon.run();
            } else {
                // The balloon goes with the page, whose disposable is its parent, as when the project closes
                ApplicationManager.getApplication().invokeLater(
                        hideBalloon, ModalityState.any(), ignored -> balloon.isDisposed());
            }
        });
    }

    void showSettingsFeedback(@Nullable AnActionEvent e, @NotNull Notification notification) {
        if (notification.isExpired()) {
            preparedFeedbackBalloons.remove(notification);
            return;
        }
        Runnable show = () -> {
            if (notification.isExpired()) {
                preparedFeedbackBalloons.remove(notification);
                return;
            }
            if (project.isDisposed() || balloonDisposable.isDisposed()) {
                preparedFeedbackBalloons.remove(notification);
                return;
            }
            Component anchor = resolveAnchorComponent(e);
            if (feedbackObserver != null) {
                feedbackObserver.accept(anchor, notification);
            }
            if (anchor instanceof JComponent jc && jc.isShowing() && SwingUtilities.getRootPane(jc) != null) {
                MessageType messageType = switch (notification.getType()) {
                    case ERROR -> MessageType.ERROR;
                    case WARNING -> MessageType.WARNING;
                    default -> MessageType.INFO;
                };
                // A link of the message (#2655) waits for no answer, as the link of its text didn't, nor does Show
                // Installer Output (#2772), so a balloon whose only actions are such fades, as it did before.
                boolean hasActions = notification.getActions().stream()
                        .anyMatch(action -> !(action instanceof NotificationLinks.ShowingAction));
                boolean isWaitingPrompt = ShowMessageTask.isWaitingInstallerPrompt(notification);
                Balloon[] balloonRef = new Balloon[1];
                AtomicBoolean actionHandled = new AtomicBoolean();
                JPanel contentPanel = createFeedbackBalloonContent(jc, notification, messageType, balloonRef, actionHandled, isWaitingPrompt);
                long fadeoutTime = (notification.getType() == NotificationType.ERROR || hasActions) ? 0L : 7000L;
                Balloon balloon = JBPopupFactory.getInstance()
                        .createBalloonBuilder(contentPanel)
                        .setFillColor(messageType.getPopupBackground())
                        .setBorderColor(messageType.getBorderColor())
                        .setFadeoutTime(fadeoutTime)
                        .setHideOnClickOutside(!isWaitingPrompt)
                        .setHideOnKeyOutside(!isWaitingPrompt)
                        .setCloseButtonEnabled(!isWaitingPrompt)
                        .setDisposable(balloonDisposable)
                        .createBalloon();
                balloonRef[0] = balloon;
                // The entry stays, so that disposeUIResources() lets go of the balloon which its handler holds
                AtomicReference<Balloon> expiryBalloonRef = preparedFeedbackBalloons.get(notification);
                if (expiryBalloonRef != null) {
                    // Prepared before it was published, with its handler: never a second one, also when it expired
                    expiryBalloonRef.set(balloon);
                } else {
                    // Not prepared, so not published by an installer thread which could expire it meanwhile
                    expiryBalloonRef = new AtomicReference<>(balloon);
                    preparedFeedbackBalloons.put(notification, expiryBalloonRef);
                    registerFeedbackExpiryListener(notification, expiryBalloonRef);
                }
                if (notification.isExpired()) {
                    expiryBalloonRef.compareAndSet(balloon, null);
                    if (!balloon.isDisposed()) {
                        balloon.hide();
                    }
                    if (!balloon.isDisposed()) {
                        Disposer.dispose(balloon);
                    }
                    return;
                }
                lastFeedbackBalloon = balloon;
                lastFeedbackPanel = contentPanel;
                lastFeedbackFadeoutTime = fadeoutTime;
                Point point = new Point(jc.getWidth() / 2, jc.getHeight());
                balloon.show(new RelativePoint(jc, point), Balloon.Position.below);
            } else if (notification.getType() == NotificationType.ERROR) {
                String title = StringUtils.isNotBlank(notification.getTitle())
                        ? ShowMessageTask.toPlainText(notification.getTitle())
                        : LanguageServerBundle.message("language.servers");
                String content = StringUtils.isNotBlank(notification.getContent())
                        ? ShowMessageTask.toPlainText(notification.getContent())
                        : title;
                Component parent = myTree != null && myTree.isShowing() ? myTree : null;
                if (parent != null) {
                    Messages.showErrorDialog(parent, content, title);
                } else {
                    Messages.showErrorDialog(project, content, title);
                }
            }
        };
        if (ApplicationManager.getApplication().isDispatchThread()) {
            show.run();
        } else {
            ApplicationManager.getApplication().invokeLater(show, ModalityState.any());
        }
    }

    private @NotNull JPanel createFeedbackBalloonContent(@NotNull JComponent anchorComponent,
                                                         @NotNull Notification notification,
                                                         @NotNull MessageType messageType,
                                                         @NotNull Balloon[] balloonRef,
                                                         @NotNull AtomicBoolean actionHandled,
                                                         boolean isWaitingPrompt) {
        Color background = messageType.getPopupBackground();
        JPanel root = new JPanel(new BorderLayout(JBUI.scale(8), 0));
        root.setBackground(background);
        root.setBorder(JBUI.Borders.empty(6, 8));

        JLabel iconLabel = new JBLabel(messageType.getDefaultIcon());
        JPanel iconWrapper = new JPanel(new BorderLayout());
        iconWrapper.setOpaque(false);
        iconWrapper.add(iconLabel, BorderLayout.NORTH);
        root.add(iconWrapper, BorderLayout.WEST);

        JPanel body = new JPanel(new BorderLayout(0, JBUI.scale(6)));
        body.setOpaque(false);

        JEditorPane htmlPane = new JEditorPane("text/html",
                "<html><body style='margin:0;padding:0;'>" + formatNotificationHtml(notification) + "</body></html>");
        htmlPane.setEditable(false);
        htmlPane.setOpaque(false);
        htmlPane.putClientProperty(JEditorPane.HONOR_DISPLAY_PROPERTIES, Boolean.TRUE);
        htmlPane.setFont(UIUtil.getLabelFont());
        htmlPane.setForeground(UIUtil.getLabelForeground());
        if (htmlPane.getPreferredSize().width > JBUI.scale(420)) {
            htmlPane.setSize(new Dimension(JBUI.scale(420), Short.MAX_VALUE));
        }
        htmlPane.addHyperlinkListener(hyperlinkEvent -> {
            if (hyperlinkEvent.getEventType() != HyperlinkEvent.EventType.ACTIVATED) {
                return;
            }
            if (hyperlinkEvent.getURL() != null) {
                BrowserUtil.browse(hyperlinkEvent.getURL());
            } else if (notification.getListener() != null) {
                notification.getListener().hyperlinkUpdate(notification, hyperlinkEvent);
            }
        });
        body.add(htmlPane, BorderLayout.CENTER);

        List<AnAction> actions = notification.getActions();
        if (!actions.isEmpty()) {
            JPanel actionsPanel = new JPanel(new FlowLayout(FlowLayout.LEFT, JBUI.scale(10), 0));
            actionsPanel.setOpaque(false);
            actionsPanel.setBorder(JBUI.Borders.empty());
            for (AnAction action : actions) {
                String actionText = action.getTemplatePresentation().getText();
                if (StringUtils.isBlank(actionText)) {
                    continue;
                }
                // A link of the message opens as the link of its text did (#2655), and Show Installer Output shows what
                // the installation printed (#2772): neither answers the notification, whose balloon stays with the
                // actions which do, as those of an installer which waits for a choice
                boolean answers = !(action instanceof NotificationLinks.ShowingAction);
                ActionLink link = new ActionLink(actionText, actionEvent -> {
                    if (notification.isExpired() || (answers && !actionHandled.compareAndSet(false, true))) {
                        return;
                    }
                    if (answers) {
                        for (Component child : actionsPanel.getComponents()) {
                            child.setEnabled(false);
                        }
                    }
                    try {
                        DataContext actionContext = SimpleDataContext.builder()
                                .setParent(DataManager.getInstance().getDataContext(anchorComponent))
                                .add(Notification.KEY, notification)
                                .add(CommonDataKeys.PROJECT, project)
                                .build();
                        // As the deprecated ActionUtil.invokeAction(AnAction, DataContext, String, InputEvent, Runnable)
                        // does, with the kind of UI of a notification's place
                        AnActionEvent event = AnActionEvent.createEvent(action, actionContext, null,
                                ActionPlaces.NOTIFICATION, ActionUiKind.NONE, null);
                        ActionUtil.performAction(action, event);
                    } finally {
                        Balloon balloon = balloonRef[0];
                        if (answers && balloon != null && !balloon.isDisposed()) {
                            balloon.hide(true);
                        }
                    }
                });
                actionsPanel.add(link);
            }
            if (actionsPanel.getComponentCount() > 0) {
                body.add(actionsPanel, BorderLayout.SOUTH);
            }
        }

        root.add(body, BorderLayout.CENTER);
        if (isWaitingPrompt) {
            JButton closeButton = new JButton(AllIcons.Actions.Close);
            closeButton.setRolloverIcon(AllIcons.Actions.CloseHovered);
            closeButton.setBorderPainted(false);
            closeButton.setContentAreaFilled(false);
            closeButton.setFocusPainted(false);
            closeButton.setOpaque(false);
            closeButton.setMargin(JBUI.emptyInsets());
            closeButton.setBorder(JBUI.Borders.empty(2));
            closeButton.setToolTipText(LanguageServerBundle.message("language.server.feedback.close"));
            closeButton.getAccessibleContext().setAccessibleName(
                    LanguageServerBundle.message("language.server.feedback.close"));
            closeButton.addActionListener(actionEvent -> {
                if (!actionHandled.get() && !notification.isExpired()) {
                    notification.expire();
                }
                Balloon balloon = balloonRef[0];
                if (balloon != null && !balloon.isDisposed()) {
                    balloon.hide(true);
                }
            });
            JPanel closeWrapper = new JPanel(new BorderLayout());
            closeWrapper.setOpaque(false);
            closeWrapper.add(closeButton, BorderLayout.NORTH);
            root.add(closeWrapper, BorderLayout.EAST);
        }
        return root;
    }

    static @NotNull String formatNotificationHtml(@NotNull Notification notification) {
        String title = notification.getTitle();
        String content = notification.getContent();
        String escapedTitle = StringUtils.isNotBlank(title) ? escapePreservingTrustedHtml(title) : "";
        String escapedContent = StringUtils.isNotBlank(content) ? escapePreservingTrustedHtml(content) : "";
        if (!escapedTitle.isEmpty() && !escapedContent.isEmpty()) {
            return "<b>" + escapedTitle + "</b><br/>" + escapedContent;
        }
        return !escapedTitle.isEmpty() ? "<b>" + escapedTitle + "</b>" : escapedContent;
    }

    static @NotNull String escapePreservingTrustedHtml(@NotNull String input) {
        StringBuilder sb = new StringBuilder(input.length());
        Deque<String> openTags = new ArrayDeque<>();
        Map<String, Integer> openTagCounts = new HashMap<>();
        Matcher matcher = TRUSTED_HTML_TOKEN.matcher(input);
        int last = 0;
        while (matcher.find()) {
            appendEscapedText(sb, input.substring(last, matcher.start()));
            String whole = matcher.group();
            String simpleTag = matcher.group(2);
            if (simpleTag != null) {
                String tagName = simpleTag.toLowerCase(Locale.ROOT);
                boolean closing = "/".equals(matcher.group(1));
                if (!closing) {
                    pushTrustedTag(openTags, openTagCounts, tagName);
                    sb.append('<').append(tagName).append('>');
                } else {
                    closeTrustedTag(sb, openTags, openTagCounts, tagName, whole);
                }
            } else if (whole.toLowerCase(Locale.ROOT).startsWith("<br")) {
                sb.append("<br/>");
            } else if (whole.equalsIgnoreCase("</a>")) {
                closeTrustedTag(sb, openTags, openTagCounts, "a", whole);
            } else {
                String href = matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
                if (isSafeHref(href)) {
                    pushTrustedTag(openTags, openTagCounts, "a");
                    sb.append("<a href=\"");
                    appendEscapedText(sb, href);
                    sb.append("\">");
                } else {
                    appendEscapedText(sb, whole);
                }
            }
            last = matcher.end();
        }
        appendEscapedText(sb, input.substring(last));
        while (!openTags.isEmpty()) {
            String popped = openTags.pop();
            decrementTagCount(openTagCounts, popped);
            sb.append("</").append(popped).append('>');
        }
        return sb.toString();
    }

    private static void pushTrustedTag(@NotNull Deque<String> openTags,
                                       @NotNull Map<String, Integer> openTagCounts,
                                       @NotNull String tagName) {
        openTags.push(tagName);
        openTagCounts.merge(tagName, 1, Integer::sum);
    }

    private static void decrementTagCount(@NotNull Map<String, Integer> openTagCounts,
                                          @NotNull String tagName) {
        int remaining = openTagCounts.getOrDefault(tagName, 0) - 1;
        if (remaining <= 0) {
            openTagCounts.remove(tagName);
        } else {
            openTagCounts.put(tagName, remaining);
        }
    }

    private static void closeTrustedTag(@NotNull StringBuilder sb,
                                        @NotNull Deque<String> openTags,
                                        @NotNull Map<String, Integer> openTagCounts,
                                        @NotNull String tagName,
                                        @NotNull String rawClosingTag) {
        if (openTagCounts.getOrDefault(tagName, 0) <= 0) {
            appendEscapedText(sb, rawClosingTag);
            return;
        }
        while (!openTags.isEmpty()) {
            String popped = openTags.pop();
            decrementTagCount(openTagCounts, popped);
            sb.append("</").append(popped).append('>');
            if (tagName.equals(popped)) {
                break;
            }
        }
    }

    private static boolean isSafeHref(@Nullable String href) {
        if (href == null) {
            return false;
        }
        String normalized = href.trim().toLowerCase(Locale.ROOT);
        return normalized.startsWith("http://") || normalized.startsWith("https://");
    }

    private static void appendEscapedText(@NotNull StringBuilder sb, @NotNull String text) {
        if (text.isEmpty()) {
            return;
        }
        String withAmp = UNESCAPED_AMPERSAND.matcher(text).replaceAll("&amp;");
        for (int i = 0; i < withAmp.length(); i++) {
            char c = withAmp.charAt(i);
            switch (c) {
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
    }

    static @Nullable String getConfiguredStartCommand(@Nullable LanguageServerDefinition definition,
                                                      @Nullable Project project) {
        if (!(definition instanceof UserDefinedLanguageServerDefinition userDef)) {
            return null;
        }
        if (!userDef.getTransport().startsLanguageServer()) {
            return null;
        }
        String commandLine = userDef.getCommandLine();
        if (StringUtils.isBlank(commandLine)) {
            return null;
        }
        String withInputs = CommandUtils.withInputs(commandLine.trim(), userDef.getInputs(), userDef.getInputValues());
        String resolved = project != null ? CommandUtils.resolveCommandLine(withInputs, project) : withInputs;
        return StringUtils.isNotBlank(resolved) ? resolved.trim() : null;
    }

    @TestOnly
    @Nullable Balloon getLastFeedbackBalloon() {
        return lastFeedbackBalloon;
    }

    @TestOnly
    @Nullable JPanel getLastFeedbackPanel() {
        return lastFeedbackPanel;
    }

    @TestOnly
    long getLastFeedbackFadeoutTime() {
        return lastFeedbackFadeoutTime;
    }

    @TestOnly
    @NotNull EditorNotificationPanel getUntrustedBanner() {
        return untrustedBanner;
    }

    @TestOnly
    boolean hasPendingInstallerUpdates() {
        return !pendingInstallerUpdateServerIds.isEmpty();
    }

    @TestOnly
    void setServerDefinitionsSupplier(
            @NotNull Supplier<? extends @NotNull Collection<? extends LanguageServerDefinition>> serverDefinitionsSupplier) {
        this.serverDefinitionsSupplier = serverDefinitionsSupplier;
    }

    @TestOnly
    void setFeedbackObserver(
            @Nullable BiConsumer<@Nullable Component, @NotNull Notification> feedbackObserver) {
        this.feedbackObserver = feedbackObserver;
    }

    @TestOnly
    void selectNodeAndInitializeDetails(@NotNull LanguageServerDefinition definition) {
        MyNode node = findNodeByObject(myRoot, definition);
        if (node != null) {
            setSelectedNode(node);
            myTree.setSelectionPath(new javax.swing.tree.TreePath(node.getPath()));
        }
    }

    @Nullable NewLanguageServerDialog createImportedServerDialog(@Nullable VirtualFile templateFolder) {
        return createImportedServerDialog(templateFolder, null);
    }

    @Nullable NewLanguageServerDialog createImportedServerDialog(@Nullable VirtualFile templateFolder,
                                                                 @Nullable Component parentComponent) {
        if (project.isDisposed() || templateFolder == null) {
            return null;
        }
        LanguageServerTemplate template = NewLanguageServerDialog.importTemplate(
                templateFolder, parentComponent, project);
        return createImportedServerDialog(template);
    }

    @Nullable NewLanguageServerDialog createImportedServerDialog(@Nullable LanguageServerTemplate template) {
        if (project.isDisposed() || template == null) {
            return null;
        }
        NewLanguageServerDialog dialog = new NewLanguageServerDialog(project);
        // The template's name, unless a language server has it, as the export of one which comes back: then the name
        // with a number, as CSS Language Server (2)
        dialog.setTakenNames(this::takenServerNames);
        if (!dialog.tryLoadFromTemplate(template)) {
            Disposer.dispose(dialog.getDisposable());
            return null;
        }
        return dialog;
    }

    /**
     * Returns the names which a new language server of this page can't take: those of the user-defined language
     * servers which the page lists, of the IDE, and of the project, which the list shows too (#2588, #2770).
     */
    @NotNull Set<String> takenServerNames() {
        return takenServerNames(null);
    }

    /**
     * Returns the names which a language server other than the one of the given id can't take: those of the
     * user-defined language servers of the IDE and of the project, and those which their pages have, as a rename of a
     * language server of the project, which it takes only once the page is applied (#2770).
     */
    private @NotNull Set<String> takenServerNames(@Nullable String exceptId) {
        var taken = new HashSet<>(LanguageServerNames.takenIn(project, exceptId));
        taken.addAll(LanguageServerNames.takenBy(serverDefinitionsSupplier.get().stream(), exceptId));
        if (myRoot != null) {
            serverConfigurables().stream()
                    .filter(page -> page.getEditableObject() instanceof UserDefinedLanguageServerDefinition definition
                            && !definition.getId().equals(exceptId))
                    .map(LanguageServerConfigurable::getDisplayName)
                    .filter(Objects::nonNull)
                    .map(String::trim)
                    .forEach(taken::add);
        }
        return taken;
    }

    void onImportedServerConfirmed(@Nullable AnActionEvent e,
                                   @Nullable UserDefinedLanguageServerDefinition created) {
        if (created == null || project.isDisposed()) {
            return;
        }
        if (findNodeByObject(myRoot, created) == null) {
            syncTree();
        }
        selectNodeAndInitializeDetails(created);
        Notification notification = new Notification(
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                LanguageServerBundle.message("language.server.action.import.success.title"),
                LanguageServerBundle.message("language.server.action.import.success.message", created.getDisplayName()),
                NotificationType.INFORMATION);
        showSettingsFeedback(e, notification);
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
     * Returns true if the list shows the language servers in two groups, those of the project and those of the IDE:
     * only once the project shares language servers, or has their folder {@code .lsp4ij/lsp}, so that the list of
     * those who don't use them stays as it was (G20 of #2588).
     */
    private boolean isGrouped() {
        if (project.isDisposed() || project.isDefault()) {
            return false;
        }
        if (!ProjectLanguageServers.getSnapshot(project).isEmpty()) {
            return true;
        }
        Path folder = ProjectServersLoader.getServersFolder(project, true);
        return folder != null && Files.isDirectory(folder);
    }

    /**
     * Loads the tree again, with a new page for each language server, which loses their edits, as Reset does.
     */
    private void reloadTree() {
        for (var lsConfigurable : serverConfigurables()) {
            lsConfigurable.disposeUIResources();
        }
        myRoot.removeAllChildren();
        syncTree();
    }

    /**
     * Updates the tree with the language servers of the IDE and of the project as they are now: the node of a
     * language server which is still there stays, with its page and its edits, under its group, a new one gets a
     * node, and the node of one which is gone is removed. The groups come and go as the project shares language
     * servers or not ({@link #isGrouped()}), and a language server of the IDE which one of the project replaces shows
     * that it is replaced.
     */
    private void syncTree() {
        if (project.isDisposed() || myRoot == null || myTree == null) {
            return;
        }
        var selected = getSelectedNode();
        // The node of each language server which the tree has, by its definition
        Map<LanguageServerDefinition, MyNode> nodes = new IdentityHashMap<>();
        MyNode projectGroup = null;
        MyNode ideGroup = null;
        for (var node : TreeUtil.treeNodeTraverser(myRoot).filter(MyNode.class)) {
            if (node.getConfigurable() instanceof LanguageServerConfigurable lsConfigurable) {
                nodes.put(lsConfigurable.getEditableObject(), node);
            } else if (ServerGroupConfigurable.isGroup(node, ServerGroupConfigurable.Group.PROJECT)) {
                projectGroup = node;
            } else if (ServerGroupConfigurable.isGroup(node, ServerGroupConfigurable.Group.IDE)) {
                ideGroup = node;
            }
        }
        var snapshot = ProjectLanguageServers.getSnapshot(project);
        List<MyNode> ideNodes = new ArrayList<>();
        for (var definition : LanguageServersRegistry.getInstance().getServerDefinitions()) {
            ideNodes.add(nodeOf(definition, nodes));
        }
        List<MyNode> projectNodes = new ArrayList<>();
        for (var definition : snapshot.getServerDefinitions()) {
            projectNodes.add(nodeOf(definition, nodes));
        }
        // What remains are the nodes of the language servers which are gone, as the folder of one of the project which
        // a pull deleted, whose edits are lost with them, which the user is told, unless the user removed it
        List<String> lostEdits = new ArrayList<>();
        for (var gone : nodes.values()) {
            if (gone.getConfigurable() instanceof LanguageServerConfigurable lsConfigurable
                    && !removedByTheUser.contains(lsConfigurable.getEditableObject())
                    && lsConfigurable.hasEditsOfItsFolder()) {
                lostEdits.add(lsConfigurable.getDisplayName());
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
                        LanguageServerBundle.message("language.servers.group.project"), this::createProjectGroupPage));
            } else {
                // Which tells the folders which wait for the trust of the project, which a load after it lists
                ((ServerGroupConfigurable) projectGroup.getConfigurable()).updatePage();
            }
            if (ideGroup == null) {
                ideGroup = new MyNode(new ServerGroupConfigurable(ServerGroupConfigurable.Group.IDE,
                        LanguageServerBundle.message("language.servers.group.ide"),
                        () -> createGroupPage(LanguageServerBundle.message("language.servers.group.ide.description"))));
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
            showSettingsFeedback(null, new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    LanguageServerBundle.message("language.server.project.gone.title"),
                    LanguageServerBundle.message("language.server.project.gone.edits",
                            String.join(", ", lostEdits)),
                    NotificationType.WARNING));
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
     * Selects the node of {@link #displayNodeId}, if it is set, by its id, which tells apart language servers of the
     * same name: the one which the project shares, which replaces the one of the IDE of its id in the project.
     */
    private void selectDisplayNode() {
        String id = displayNodeId;
        if (id == null) {
            return;
        }
        ApplicationManager.getApplication().invokeLater(() -> {
            var languageServer = project.isDisposed()
                    ? null
                    : LanguageServersRegistry.getInstance().getServerDefinition(project, id);
            var node = languageServer != null ? findNodeByObject(myRoot, languageServer) : null;
            if (node != null) {
                selectNodeInTree(node);
            }
            displayNodeId = null;
        });
    }

    /**
     * Returns the node of the given language server, which the tree has already, and which is taken out of the given
     * nodes, or a new one.
     */
    private @NotNull MyNode nodeOf(@NotNull LanguageServerDefinition definition,
                                   @NotNull Map<LanguageServerDefinition, MyNode> nodes) {
        MyNode node = nodes.remove(definition);
        if (node != null) {
            return node;
        }
        var page = new LanguageServerConfigurable(definition, TREE_UPDATER, project);
        page.setTakenNames(() -> takenServerNames(definition.getId()));
        return new ServerNode(page);
    }

    /**
     * The node of a language server, which tells that a language server of the project replaces it, for one of the
     * IDE whose id the project has.
     */
    private final class ServerNode extends MyNode {

        private ServerNode(@NotNull LanguageServerConfigurable configurable) {
            super(configurable);
        }

        @Override
        public @Nullable String getLocationString() {
            if (!(getConfigurable() instanceof LanguageServerConfigurable configurable)) {
                // The settings closed, which takes the page from the node, and the tree still measures the row as it
                // loses the focus (#2878)
                return null;
            }
            var definition = configurable.getEditableObject();
            return !project.isDisposed() && !(definition instanceof ProjectUserDefinedLanguageServerDefinition)
                    && ProjectLanguageServers.getSnapshot(project).isShadowed(definition)
                    ? LanguageServerBundle.message("language.servers.group.ide.shadowed")
                    : null;
        }
    }

    /**
     * Creates the page of the group of the language servers of the project: where they are stored, and those which
     * wait for the trust of a project which isn't trusted, which the list doesn't show yet.
     */
    private @NotNull JComponent createProjectGroupPage() {
        var text = new StringBuilder(LanguageServerBundle.message("language.servers.group.project.description"));
        if (isWaitingForTrust()) {
            var waiting = ProjectServersLoader.getServerFolderNames(project, true);
            if (waiting == null) {
                // Which the log tells why
                text.append("<br><br>").append(LanguageServerBundle.message(
                        "language.servers.group.project.waiting.unlisted"));
            } else if (!waiting.isEmpty()) {
                text.append("<br><br>").append(LanguageServerBundle.message("language.servers.group.project.waiting",
                        StringUtil.escapeXmlEntities(String.join(", ", waiting))));
            }
        }
        return createGroupPage(text.toString());
    }

    /**
     * Returns true if the language servers of the project wait for its trust: the last load found it untrusted, also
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
     * Shows the banner of a project which isn't trusted, whose language servers wait for its trust, or hides it: as
     * the list is shown, and once the user acted, as the IDE tells no change of the trust which LSP4IJ may listen to.
     */
    private void updateUntrustedBanner() {
        var waiting = isWaitingForTrust() ? ProjectServersLoader.getServerFolderNames(project, true) : List.<String>of();
        if (waiting == null) {
            // The folders couldn't be listed, which the log tells why: the banner still tells that they wait
            untrustedBanner.setText(LanguageServerBundle.message("language.servers.project.not.trusted.unlisted"));
        } else if (!waiting.isEmpty()) {
            untrustedBanner.setText(LanguageServerBundle.message("language.servers.project.not.trusted",
                    waiting.size()));
        }
        untrustedBanner.setVisible(waiting == null || !waiting.isEmpty());
    }

    /**
     * Asks the user to trust the project, from the banner, and lists its language servers once they are loaded.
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
            if (!balloonDisposable.isDisposed()) {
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
     * Selects the group of the language servers of the project once the list is shown, as Show in Settings of the
     * notification of a project which isn't trusted does, whose page lists those which wait for its trust.
     */
    @ApiStatus.Internal
    public void selectProjectGroup() {
        this.selectProjectGroup = true;
    }

    /**
     * Set the node which should be displayed when opening the setting
     * @param displayNodeName display name of the language server definition
     */
    public void setDisplayNodeName(String displayNodeName) {
        this.displayNodeName = displayNodeName;
    }

    /**
     * Opens the settings with the language server of the given id selected. Its name isn't enough: two language servers
     * may have the same one.
     *
     * @param project  the project whose settings open.
     * @param serverId the id of the language server.
     */
    @ApiStatus.Internal
    public static void showServer(@NotNull Project project, @NotNull String serverId) {
        ShowSettingsUtil.getInstance().showSettingsDialog(project, LanguageServerListConfigurable.class,
                configurable -> {
                    configurable.displayNodeId = serverId;
                    if (configurable.myRoot.getChildCount() > 0) {
                        // Settings in a window which isn't modal, which shows this page already, don't load it again
                        configurable.selectDisplayNode();
                    }
                });
    }

    /**
     * Has the pages of the language servers of the given id take the updates of their installers, and the changes of
     * their folders which a load made, once the event dispatch thread gets to it.
     */
    private void syncLater(@NotNull String serverId) {
        pendingInstallerUpdateServerIds.add(serverId);
        ApplicationManager.getApplication().invokeLater(() -> syncPendingInstallerUpdates(serverId),
                ModalityState.any(), project.getDisposed());
    }

    private void syncPendingInstallerUpdates(@Nullable String specificServerId) {
        if (!ApplicationManager.getApplication().isDispatchThread()) {
            return;
        }
        if (project.isDisposed() || myRoot == null) {
            if (specificServerId != null) {
                pendingInstallerUpdateServerIds.remove(specificServerId);
            } else {
                pendingInstallerUpdateServerIds.clear();
            }
            return;
        }
        if (specificServerId != null) {
            if (!pendingInstallerUpdateServerIds.remove(specificServerId)) {
                return;
            }
            for (var lsConfigurable : serverConfigurables()) {
                if (lsConfigurable.getEditableObject() != null
                        && specificServerId.equals(lsConfigurable.getEditableObject().getId())) {
                    lsConfigurable.syncInstallerUpdates();
                }
            }
            return;
        }
        // Reconcile all open user-defined nodes even if pendingInstallerUpdateServerIds is empty,
        // so an installer write persisted before its change event is queued cannot be overwritten by Apply.
        pendingInstallerUpdateServerIds.clear();
        for (var lsConfigurable : serverConfigurables()) {
            if (lsConfigurable.getEditableObject() instanceof UserDefinedLanguageServerDefinition) {
                lsConfigurable.syncInstallerUpdates();
            }
        }
    }

    @Override
    public boolean isModified() {
        syncPendingInstallerUpdates(null);
        return configurationTab.isModified() || super.isModified();
    }

    @Override
    public void apply() throws ConfigurationException {
        syncPendingInstallerUpdates(null);
        configurationTab.apply();
        super.apply();
    }

    @Override
    public void reset() {
        pendingInstallerUpdateServerIds.clear();
        // Asked before the tree is loaded, which selects the group already, as the reset of the list selects the node
        // selected the last time the list was shown after it
        boolean selectGroup = selectProjectGroup;
        reloadTree();
        configurationTab.reset();
        super.reset();
        // Which reloaded the tree, with the node selected the last time the list was shown
        TreeUtil.expandAll(myTree);
        selectProjectGroup |= selectGroup;
        selectProjectGroupIfAsked();
    }

    @Override
    public void disposeUIResources() {
        pendingInstallerUpdateServerIds.clear();
        super.disposeUIResources();
        configurationTab.dispose();
        Disposer.dispose(balloonDisposable);
        // The handlers of the notifications, which IntelliJ may keep in its history, no longer hold their balloons
        synchronized (preparedFeedbackBalloons) {
            preparedFeedbackBalloons.values().forEach(balloonRef -> balloonRef.set(null));
        }
        LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(listener);
        if (projectServers != null) {
            projectServers.removeLanguageServerDefinitionListener(listener);
            projectServers.getStore().getConfigurations().removeSettingsListener(configurationsListener);
        }
    }

}
