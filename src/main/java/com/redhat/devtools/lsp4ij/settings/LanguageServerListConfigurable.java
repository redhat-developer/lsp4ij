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

import com.intellij.icons.AllIcons;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.options.SearchableConfigurable;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.ui.TreeUIHelper;
import com.intellij.ui.components.JBTabbedPane;
import com.intellij.ui.speedSearch.SpeedSearchSupply;
import com.intellij.util.IconUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.console.explorer.actions.CopyStartServerCommandAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ExportServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.InstallServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ReinstallServerAction;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerInstaller;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.JComponent;
import javax.swing.tree.DefaultTreeModel;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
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

    private final Project project;
    private final LanguageServerDefinitionListener listener = new LanguageServerDefinitionListener() {

        @Override
        public void handleAdded(@NotNull LanguageServerDefinitionListener.LanguageServerAddedEvent event) {
            reloadTree();
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerDefinitionListener.LanguageServerRemovedEvent event) {
            reloadTree();
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            // Do nothing
        }
    };

    private boolean isTreeInitialized;
    private final LanguageServersConfigurationTab configurationTab = new LanguageServersConfigurationTab();
    private @NotNull Supplier<@Nullable VirtualFile> templateFolderChooser;
    private @NotNull Supplier<? extends @NotNull Collection<? extends LanguageServerDefinition>> serverDefinitionsSupplier;

    public LanguageServerListConfigurable(@NotNull Project project) {
        this.project = project;
        this.templateFolderChooser = () -> NewLanguageServerDialog.chooseTemplateFolder(this.project);
        this.serverDefinitionsSupplier = () -> LanguageServersRegistry.getInstance().getServerDefinitions();
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(listener);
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
        tabs.addTab(LanguageServerBundle.message("language.servers.tab.servers"), super.createComponent());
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

    @Override
    protected @Nullable List<AnAction> createActions(boolean fromPopup) {
        var addAction = new DumbAwareAction(LanguageServerBundle.message("language.server.action.add"), null, IconUtil.getAddIcon()) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed()) {
                    return;
                }
                NewLanguageServerDialog dialog = new NewLanguageServerDialog(project);
                dialog.show();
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
        var removeAction = new DumbAwareAction(LanguageServerBundle.message("language.server.action.remove"), null, IconUtil.getRemoveIcon()) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed()) {
                    return;
                }
                for (var serverDefinition : getSelectedUserDefinedDefinitions()) {
                    LanguageServersRegistry.getInstance().removeServerDefinition(project, serverDefinition);
                }
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                boolean enabled = !project.isDisposed() && !getSelectedUserDefinedDefinitions().isEmpty();
                e.getPresentation().setEnabled(enabled);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };
        var importAction = new DumbAwareAction(
                LanguageServerBundle.message("language.server.action.import"),
                LanguageServerBundle.message("language.server.action.import.description"),
                AllIcons.ToolbarDecorator.Import) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed()) {
                    return;
                }
                NewLanguageServerDialog dialog = createImportedServerDialog(templateFolderChooser.get());
                if (dialog != null) {
                    dialog.show();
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
        var exportSelectedAction = new ExportServerAction(this::getSelectedExportableDefinitions, ActionUpdateThread.EDT);
        var exportAllAction = new ExportServerAction(
                this::getAllExportableDefinitions,
                LanguageServerBundle.message("language.server.action.export.all"),
                LanguageServerBundle.message("language.server.action.export.all.description"),
                AllIcons.Actions.MenuSaveall,
                ActionUpdateThread.BGT);
        var installAction = new InstallServerAction(
                this::getSingleSelectedDefinition,
                LanguageServerListConfigurable::hasInstaller,
                ActionUpdateThread.EDT,
                project);
        var reinstallAction = new ReinstallServerAction(
                this::getSingleSelectedDefinition,
                LanguageServerListConfigurable::hasInstaller,
                ActionUpdateThread.EDT,
                project);
        reinstallAction.getTemplatePresentation().setIcon(AllIcons.Actions.ForceRefresh);
        var copyStartCommandAction = new DumbAwareAction(
                LanguageServerBundle.message("action.lsp.console.explorer.copy.command.text"),
                LanguageServerBundle.message("language.server.action.copy.command.description"),
                AllIcons.Actions.Copy) {
            @Override
            public void actionPerformed(@NotNull AnActionEvent e) {
                if (project.isDisposed()) {
                    return;
                }
                String command = getConfiguredStartCommand(getSingleSelectedDefinition());
                if (command != null) {
                    CopyStartServerCommandAction.copyToClipboard(command);
                }
            }

            @Override
            public void update(@NotNull AnActionEvent e) {
                boolean enabled = !project.isDisposed()
                        && getConfiguredStartCommand(getSingleSelectedDefinition()) != null;
                e.getPresentation().setEnabled(enabled);
            }

            @Override
            public @NotNull ActionUpdateThread getActionUpdateThread() {
                return ActionUpdateThread.EDT;
            }
        };

        return Arrays.asList(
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
        );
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

    private @NotNull List<LanguageServerDefinition> getAllExportableDefinitions() {
        if (project.isDisposed()) {
            return List.of();
        }
        return serverDefinitionsSupplier.get().stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .map(LanguageServerDefinition.class::cast)
                .toList();
    }

    static boolean hasInstaller(@NotNull LanguageServerDefinition definition) {
        if (!definition.hasInstaller()) {
            return false;
        }
        if (definition instanceof UserDefinedLanguageServerDefinition userDef
                && definition.getServerInstaller() instanceof UserDefinedLanguageServerInstaller) {
            var descriptor = userDef.getServerInstallerDescriptor();
            return descriptor != null && (descriptor.getCheck() != null || descriptor.getRun() != null);
        }
        return true;
    }

    static @Nullable String getConfiguredStartCommand(@Nullable LanguageServerDefinition definition) {
        if (!(definition instanceof UserDefinedLanguageServerDefinition userDef)) {
            return null;
        }
        if (!userDef.getTransport().startsLanguageServer()) {
            return null;
        }
        String commandLine = userDef.getCommandLine();
        return StringUtils.isNotBlank(commandLine) ? commandLine.trim() : null;
    }

    @TestOnly
    void setTemplateFolderChooser(@NotNull Supplier<@Nullable VirtualFile> templateFolderChooser) {
        this.templateFolderChooser = templateFolderChooser;
    }

    @TestOnly
    void setServerDefinitionsSupplier(
            @NotNull Supplier<? extends @NotNull Collection<? extends LanguageServerDefinition>> serverDefinitionsSupplier) {
        this.serverDefinitionsSupplier = serverDefinitionsSupplier;
    }

    @Nullable NewLanguageServerDialog createImportedServerDialog(@Nullable VirtualFile templateFolder) {
        if (project.isDisposed() || templateFolder == null) {
            return null;
        }
        LanguageServerTemplate template = NewLanguageServerDialog.importTemplate(templateFolder);
        if (template == null) {
            return null;
        }
        NewLanguageServerDialog dialog = new NewLanguageServerDialog(project);
        dialog.loadFromTemplate(template);
        return dialog;
    }

    private void addLanguageServerDefinitionNode(LanguageServerDefinition languageServerDefinition) {
        MyNode node = new MyNode(new LanguageServerConfigurable(languageServerDefinition, TREE_UPDATER, project));
        addNode(node, myRoot);
    }

    private void reloadTree() {
        myRoot.removeAllChildren();
        for (LanguageServerDefinition languageServerDefinition : LanguageServersRegistry.getInstance().getServerDefinitions()) {
            addLanguageServerDefinitionNode(languageServerDefinition);
        }
        ((DefaultTreeModel) myTree.getModel()).reload();

        // Select the correct node if name is set, reset name
        if (displayNodeName != null) {
            ApplicationManager.getApplication().invokeLater(() -> {
                selectNodeInTree(displayNodeName);
                displayNodeName = null;
            });
        }
    }

    /**
     * Set the node which should be displayed when opening the setting
     * @param displayNodeName display name of the language server definition
     */
    public void setDisplayNodeName(String displayNodeName) {
        this.displayNodeName = displayNodeName;
    }

    @Override
    public boolean isModified() {
        return configurationTab.isModified() || super.isModified();
    }

    @Override
    public void apply() throws ConfigurationException {
        configurationTab.apply();
        super.apply();
    }

    @Override
    public void reset() {
        reloadTree();
        configurationTab.reset();
        super.reset();
    }

    @Override
    public void disposeUIResources() {
        super.disposeUIResources();
        configurationTab.dispose();
        LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(listener);
    }

}
