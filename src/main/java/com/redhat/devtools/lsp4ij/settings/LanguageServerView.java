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

import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.lang.Language;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.HtmlBuilder;
import com.intellij.openapi.util.text.HtmlChunk;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerStore;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.launching.ServerLocalValues;
import com.redhat.devtools.lsp4ij.launching.UserDefinedInputSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.FolderWriteFailure;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerFileAssociation;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement.Scope;
import com.redhat.devtools.lsp4ij.settings.runtimes.RuntimeLinks;
import com.redhat.devtools.lsp4ij.settings.ui.JsonTextField;
import com.redhat.devtools.lsp4ij.settings.ui.LanguageServerPanel;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.settings.ui.WorkspaceFoldersPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateComparison;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.PropertyKey;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.swing.*;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * UI settings view to configure a given language server:
 *
 * <ul>
 *     <li>Enabled in all projects, and in this project</li>
 *     <li>Report language server error kind (None, In Notification, In Log)</li>
 *     <li>Server trace</li>
 *     <li>Debug port</li>
 *     <li>Suspend and wait for a debugger?</li>
 * </ul>
 */
public class LanguageServerView implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerView.class);

    private final LanguageServerNameProvider languageServerNameProvider;
    private final boolean canExecuteInstaller;
    private final JPanel myMainPanel;
    private final LanguageServerDefinition languageServerDefinition;
    private final UserDefinedLanguageServerStore store;
    private final Project project;
    private final JBCheckBox enabledInAllProjectsCheckBox = new JBCheckBox(LanguageServerBundle.message("language.server.enabled.in.all.projects"));
    private final JBCheckBox enabledInThisProjectCheckBox = new JBCheckBox(LanguageServerBundle.message("language.server.enabled.in.this.project"));
    private LanguageServerPanel languageServerPanel;
    private ServerMappingsPanel mappingPanel;
    // Compare with template, for a user-defined language server created from a template (#2604), or null
    private @Nullable ActionLink compareWithTemplateLink;
    // The runtimes which the language server needs (#3011)
    private final RuntimeLinks runtimeLinks;
    private final Set<JComponent> validatedComponents = new LinkedHashSet<>();
    private boolean suppressValidation;
    private boolean disposed;
    private boolean hasInstallerSyncBaseline;
    private @Nullable String syncedCommandLine;
    private @Nullable UserDefinedTransport syncedTransport;
    private @NotNull Map<String, String> syncedInputValues = Collections.emptyMap();
    private @Nullable Runnable beforeApplyServerDefinitionCommit;
    // true while apply() saves the page, on the event dispatch thread
    private boolean applying;
    // The revision of the folder of a language server which a project shares (#2588) which the form shows, which its
    // Apply writes against, so that it doesn't write over a change of the folder which it doesn't show: the one which
    // the model was made from when the page was loaded, then the one which the page wrote, or the one which an Apply
    // found instead and told the user of, which the next one writes over, and only that one; null for another
    // language server
    private @Nullable FolderRevision folderBaseline;
    // The revision of the folder of a language server which a project shares which the values of the folder that the
    // page shows were loaded from, or which the page wrote, and those values, as the store had them: a load of the
    // folder since, as by a pull, gives each field which the page didn't edit its new value, rather than an Apply
    // writing the page over it (syncFolderChanges); null for another language server
    private @Nullable FolderRevision loadedRevision;
    private @Nullable Map<FolderField, Object> loadedFolderValues;
    // True once a load of the folder changed a value which the page edited too, until the next Apply, which writes
    // against the folder as the page had it then, and fails as it changed, which the user is told: the loads which
    // come before that Apply don't move the folder which it writes against, which would write the edit over the
    // change without telling
    private boolean unresolvedConflict;
    // Tells where a language server which a project shares is stored, and which of its values are those of this
    // machine only, which an Apply doesn't write to the folder; null for another language server
    private @Nullable StoredInRow storedInRow;

    public LanguageServerView(@NotNull LanguageServerDefinition languageServerDefinition,
                              @Nullable LanguageServerNameProvider languageServerNameProvider,
                              boolean canExecuteInstaller,
                              @NotNull Project project) {
        this.canExecuteInstaller = canExecuteInstaller;
        this.languageServerDefinition = languageServerDefinition;
        this.store = UserDefinedLanguageServerStore.of(languageServerDefinition);
        this.languageServerNameProvider = languageServerNameProvider;
        this.project = project;
        JPanel wrapper = JBUI.Panels.simplePanel();
        this.runtimeLinks = new RuntimeLinks(languageServerDefinition, project, wrapper);
        boolean isLaunchConfiguration = languageServerDefinition instanceof UserDefinedLanguageServerDefinition;
        JComponent descriptionPanel = DescriptionPanel.create(languageServerDefinition.getDescription());
        JPanel settingsPanel = createSettings(descriptionPanel, isLaunchConfiguration);
        if (!isLaunchConfiguration) {
            settingsPanel = JBUI.Panels.simplePanel(settingsPanel)
                    .addToTop(createHeader(languageServerDefinition.getDisplayName()));
        }
        wrapper.add(settingsPanel, BorderLayout.CENTER);
        wrapper.setBorder(JBUI.Borders.emptyLeft(10));
        this.myMainPanel = wrapper;
    }

    /**
     * Creates the header which names the language server above its settings: a label in the font of the IDE, which
     * shortens the name with an ellipsis when the view is narrower than it, and shows all of it in its tooltip.
     *
     * @param displayName the name of the language server.
     * @return the header.
     */
    private static @NotNull JBLabel createHeader(@NotNull String displayName) {
        JBLabel header = new JBLabel(displayName);
        header.setToolTipText(displayName);
        header.setBorder(JBUI.Borders.empty(4, 0));
        // The header takes the width of the view, and doesn't keep the view from being narrower than the name
        header.setMinimumSize(JBUI.emptySize());
        return header;
    }

    static boolean isEquals(String s1, String s2) {
        // the comparison between null and "" should return true
        s1 = s1 == null ? "" : s1;
        s2 = s2 == null ? "" : s2;
        return Objects.equals(s1, s2);
    }

    static boolean isEquals(ServerTrace st1, ServerTrace st2) {
        // the comparison between null and default value trace should return true
        st1 = st1 == null ? ServerTrace.getDefaultValue() : st1;
        st2 = st2 == null ? ServerTrace.getDefaultValue() : st2;
        return Objects.equals(st1, st2);
    }

    static boolean isEquals(ErrorReportingKind k1, ErrorReportingKind k2) {
        // the comparison between null and default value error reporting kind should return true
        k1 = k1 == null ? ErrorReportingKind.getDefaultValue() : k1;
        k2 = k2 == null ? ErrorReportingKind.getDefaultValue() : k2;
        return Objects.equals(k1, k2);
    }

    private static @Nullable String getUrl(UserDefinedLanguageServerDefinition definition) {
        return getUrl(definition.getUrl(), definition.getTemplateId());
    }

    /**
     * Returns the given URL of a language server, or that of the given template of it if it has none.
     */
    private static @Nullable String getUrl(@Nullable String url, @Nullable String templateId) {
        if (url != null) {
            return url;
        }
        if (templateId != null) {
            var template = LanguageServerTemplateManager.getInstance().findTemplateById(templateId);
            return template != null ? template.getUrl() : null;
        }
        return null;
    }

    /**
     * Returns true if there are some modification in the UI fields and false otherwise.
     *
     * @return true if there are some modification in the UI fields and false otherwise.
     */
    public boolean isModified() {
        if (ApplicationManager.getApplication().isDispatchThread()) {
            syncInstallerUpdates();
        }
        String languageServerId = languageServerDefinition.getId();

        // Check if the language server is switched on or off (user defined language server + extension point)
        if (isEnabledInAllProjects() != isEnabledInSettings(Scope.ALL_PROJECTS)
                || isEnabledInThisProject() != isEnabledInSettings(Scope.PROJECT)) {
            return true;
        }

        // Check if there are some modification for user defined language server
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition) {
            // Check is user defined language server settings has changed
            UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings = store
                    .getItemSettings(languageServerId);
            if (settings == null) {
                return true;
            }
            // An environment variable which IntelliJ drops is still a change, so that Apply can say why it isn't saved
            if (languageServerPanel.validateEnvironmentVariables() != null) {
                return true;
            }
            if (!(isEquals(getDisplayName(), settings.getServerName())
                    && isEquals(this.getCommandLine(), settings.getCommandLine())
                    && isEquals(this.getWorkingDir(), settings.getWorkingDir())
                    && this.getTransport().equals(settings.getTransport())
                    && Objects.equals(this.getUserEnvironmentVariables(), settings.getUserEnvironmentVariables())
                    && this.isIncludeSystemEnvironmentVariables() == settings.isIncludeSystemEnvironmentVariables()
                    && this.getInputValues().equals(localValues().getInputValues(languageServerId))
                    // In the order of the tables of the page: a file of a project can list a pattern before a file type
                    && Objects.deepEquals(this.getMappings(), ServerMappingsPanel.inTableOrder(settings.getMappings()))
                    && isEquals(this.getClientConfigurationContent(), settings.getClientConfigurationContent())
                    && isEquals(this.getInstallerConfigurationContent(), settings.getInstallerConfigurationContent())
                    // As the Workspace Folders tab holds it: a file of a folder with {} is none
                    && isEquals(this.getWorkspaceFolderStrategyConfiguration(),
                    WorkspaceFoldersPanel.toJsonConfiguration(settings.getWorkspaceFolderStrategyConfiguration())))) {
                return true;
            }
            if (hasEditsKeptOverInstallerUpdates()) {
                return true;
            }
        }

        // Check if there are some modification from commons settings (project scope)
        ProjectLanguageServerSettings.LanguageServerDefinitionSettings projectSettings = ProjectLanguageServerSettings.getInstance(project)
                .getLanguageServerSettings(languageServerId);
        if (isProjectScopeModified(projectSettings)) {
            return true;
        }

        // Check if there are some modification from commons settings (global scope)
        GlobalLanguageServerSettings.LanguageServerDefinitionSettings globalSettings = store.getConfigurations()
                .getLanguageServerSettings(languageServerId);
        return isGlobalScopeModified(globalSettings);
    }

    private boolean isProjectScopeModified(LanguageServerSettings.LanguageServerDefinitionSettings settings) {
        if (isDebugPortAndSuspendModified(settings) || isProjectConfigurationModified(settings)) {
            return true;
        }
        if (settings == null) {
            // There is no settings, check if the view is filled with default value
            return !(isEquals(this.getServerTrace(), ServerTrace.getDefaultValue())
                    && isEquals(this.getReportErrorKind(), ErrorReportingKind.getDefaultValue())
            );
        }

        // The settings exist.
        return (!(isEquals(this.getServerTrace(), settings.getServerTrace()) &&
                isEquals(this.getReportErrorKind(), settings.getErrorReportingKind())));
    }

    /**
     * Returns true if the debug port or Suspend of the Debug tab differ from the given settings, or from their default
     * values when there are no settings. The page of a user-defined language server doesn't show them, so they never
     * make it modified.
     *
     * @param settings the project settings of the language server, or null if it has none.
     * @return true if the debug port or Suspend differ from the given settings and false otherwise.
     */
    private boolean isDebugPortAndSuspendModified(@Nullable LanguageServerSettings.LanguageServerDefinitionSettings settings) {
        if (!isShowDebugPortAndSuspend()) {
            return false;
        }
        if (settings == null) {
            return this.isDebugSuspend() || !StringUtils.isEmpty(this.getDebugPort());
        }
        return !(isEquals(this.getDebugPort(), settings.getDebugPort())
                && this.isDebugSuspend() == settings.isDebugSuspend());
    }

    /**
     * Returns true if the configuration of the project differs from the given settings, an empty one and none being
     * the same. A page without its editor, as the page of the default project, is never modified by it.
     *
     * @param settings the project settings of the language server, or null if it has none.
     * @return true if the configuration of the project differs from the given settings and false otherwise.
     */
    private boolean isProjectConfigurationModified(@Nullable LanguageServerSettings.LanguageServerDefinitionSettings settings) {
        if (languageServerPanel.getProjectConfigurationContent() == null) {
            return false;
        }
        return !Objects.equals(getProjectConfigurationContent(),
                toProjectConfigurationContent(settings != null ? settings.getConfigurationContent() : null));
    }

    /**
     * Returns the given configuration of a project, or null if it is empty: an empty configuration is none.
     */
    private static @Nullable String toProjectConfigurationContent(@Nullable String content) {
        return StringUtils.isBlank(content) ? null : content;
    }

    /**
     * Returns true if the Debug tab shows the debug port and Suspend, which only the language server of an extension
     * uses, when its plugin starts it with {@code JavaProcessCommandBuilder}, and false for a user-defined language
     * server, which its own command starts.
     *
     * @return true if the Debug tab shows the debug port and Suspend and false otherwise.
     */
    private boolean isShowDebugPortAndSuspend() {
        return !(languageServerDefinition instanceof UserDefinedLanguageServerDefinition);
    }

    private boolean isGlobalScopeModified(LanguageServerSettings.LanguageServerDefinitionSettings settings) {
        if (settings == null) {
            return false;
        }

        // The settings exist.
        return (!(isEquals(this.getConfigurationContent(), settings.getConfigurationContent())
                && isEquals(this.getConfigurationSchemaContent(), settings.getConfigurationSchemaContent())
                && this.isExpandConfiguration() == settings.isExpandConfiguration()
                && isEquals(this.getInitializationOptionsContent(), settings.getInitializationOptionsContent())
                && isEquals(this.getExperimentalContent(), settings.getExperimentalContent())));
    }

    /**
     * Update the UI from the registered language server definition + settings.
     */
    public void reset() {
        suppressValidation = true;
        try {
            resetFields();
            recordSyncedInstallerBaseline();
            if (languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
                // The one of the model which the fields show, not the folder as it is now, which may have changed
                // since
                folderBaseline = projectServer.getRevision();
                recordLoadedFolder(projectServer);
                unresolvedConflict = false;
            }
            updateLocalValuesHint();
            updateVSCodeSettingsHint();
        } finally {
            suppressValidation = false;
        }
        updateValidation();
        runtimeLinks.refreshIfChanged();
    }

    /**
     * Returns true if the page keeps an edit of the command, the transport or an input value over the updates of an
     * installer ({@link #syncInstallerUpdates()}), also one that equals what an installer has saved since: the next
     * update of an installer keeps it too, so the page is modified until it is applied or reset, and the actions which
     * need the applied settings, as Reinstall, wait for it. Otherwise a Reinstall could save another command, which a
     * later Apply of the kept edit would write over (#2657).
     *
     * @return true if the page keeps an edit over the updates of an installer.
     */
    private boolean hasEditsKeptOverInstallerUpdates() {
        if (!hasInstallerSyncBaseline) {
            return false;
        }
        if (!isEquals(this.getCommandLine(), syncedCommandLine) || !Objects.equals(this.getTransport(), syncedTransport)) {
            return true;
        }
        Map<String, String> currentInputValues = this.getInputValues();
        Set<String> keys = new LinkedHashSet<>(currentInputValues.keySet());
        keys.addAll(syncedInputValues.keySet());
        for (String key : keys) {
            if (!Objects.equals(normalizeNullable(currentInputValues.get(key)), normalizeNullable(syncedInputValues.get(key)))) {
                return true;
            }
        }
        return false;
    }

    private void recordSyncedInstallerBaseline() {
        if (!(languageServerDefinition instanceof UserDefinedLanguageServerDefinition)) {
            return;
        }
        this.syncedCommandLine = normalizeNullable(this.getCommandLine());
        this.syncedTransport = this.getTransport();
        this.syncedInputValues = new LinkedHashMap<>(this.getInputValues());
        this.hasInstallerSyncBaseline = true;
    }

    /**
     * The command, the transport and the values of the inputs of the installers which the page took, which an update
     * of an installer is compared with.
     */
    private record StoredInstallerValues(@NotNull String commandLine,
                                         @Nullable UserDefinedTransport transport,
                                         @NotNull Map<String, String> inputValues) {
    }

    /**
     * Records the given values of the installers which the page took when it applied as what an update of an installer
     * is compared with, as after a write which failed, and takes the updates of an installer since: the page keeps its
     * edits, which aren't stored, and takes the value of an installer for a field which it didn't edit, which the next
     * Apply would otherwise save over it.
     */
    private void syncInstallerUpdatesSince(@NotNull StoredInstallerValues synced) {
        this.syncedCommandLine = synced.commandLine();
        this.syncedTransport = synced.transport();
        this.syncedInputValues = new LinkedHashMap<>(synced.inputValues());
        this.hasInstallerSyncBaseline = true;
        syncInstallerUpdates();
    }

    @ApiStatus.Internal
    public void setBeforeApplyServerDefinitionCommit(@Nullable Runnable beforeApplyServerDefinitionCommit) {
        this.beforeApplyServerDefinitionCommit = beforeApplyServerDefinitionCommit;
    }

    /**
     * Selectively updates the command line, transport, and command input values from persisted settings
     * after an installer run, preserving any user edits made in unrelated fields or modified installer fields, and,
     * for a language server which a project shares, the values of its folder which a load changed since the page
     * loaded them, as after a pull, for the fields which the page didn't edit ({@link #syncFolderChanges()}).
     */
    @ApiStatus.Internal
    public void syncInstallerUpdates() {
        runtimeLinks.refreshIfChanged();
        syncFolderChanges();
        syncInstallerValues();
        updateLocalValuesHint();
    }

    /**
     * The values of the folder of a language server which a project shares which the page shows, apart from its
     * command, its transport and the values of its inputs: those which {@link #syncFolderChanges()} gives the new value
     * of the folder where the page didn't edit them. The command, the transport and the inputs are taken as an update of
     * an installer is ({@link #syncInstallerValues()}). The name is the one of the name field of the settings, the name
     * of the folder for a folder without one, and the URL the one which the page shows, that of the template for a
     * language server without one.
     */
    private enum FolderField {
        NAME, URL, WORKING_DIR, MAPPINGS, CLIENT_CONFIGURATION, INSTALLER_CONFIGURATION, WORKSPACE_FOLDER_STRATEGY,
        CONFIGURATION, EXPAND_CONFIGURATION, CONFIGURATION_SCHEMA, INITIALIZATION_OPTIONS, EXPERIMENTAL
    }

    /**
     * Records the folder of the given language server as the page has it now, once it was loaded or written: its
     * revision, and its values as the store has them, which those of the page are.
     */
    private void recordLoadedFolder(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        loadedRevision = projectServer.getRevision();
        loadedFolderValues = storedFolderValues();
    }

    /**
     * Takes the values of the folder of a language server which a project shares which a load changed since the page
     * loaded them, or wrote them, as after a pull: a field which the page didn't edit takes the new value, and one
     * which it edited keeps the edit. The next Apply then writes the page against the folder as it is now, so that it
     * keeps what the load changed, unless the page edited a value which the load changed too: it then writes against
     * the folder as the page loaded it, and fails as the folder changed, which the user is told, and the Apply after it
     * writes the edit over the change, as the user chose. The command, the transport and the values of the inputs are
     * taken as those of an installer are, where the page didn't edit them; an edit of the command which a load changed
     * too is such a conflict, but not one of a command which the installers wrote, which the Apply writes over theirs.
     */
    private void syncFolderChanges() {
        if (disposed || !(languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition projectServer)
                || loadedRevision == null || loadedFolderValues == null) {
            return;
        }
        FolderRevision revision;
        Map<FolderField, Object> current;
        String storedCommandLine;
        UserDefinedTransport storedTransport;
        synchronized (projectServer) {
            revision = projectServer.getRevision();
            if (revision == null || revision.equals(loadedRevision)) {
                return;
            }
            current = storedFolderValues();
            var settings = store.getItemSettings(projectServer.getId());
            storedCommandLine = settings != null ? settings.getCommandLine() : projectServer.getCommandLine();
            storedTransport = settings != null ? settings.getTransport() : projectServer.getTransport();
        }
        if (current == null) {
            return;
        }
        // Written by installers only, whose command the page takes as their updates: their write is one of LSP4IJ,
        // which the Apply writes over (writeProjectServer)
        boolean byInstallers = projectServer.getRevisionWrittenByInstallersOver(loadedRevision) != null;
        boolean conflict = false;
        var page = pageFolderValues();
        suppressValidation = true;
        try {
            for (var field : FolderField.values()) {
                Object loaded = loadedFolderValues.get(field);
                Object now = current.get(field);
                if (!page.containsKey(field) || !current.containsKey(field) || Objects.equals(now, loaded)) {
                    continue;
                }
                if (Objects.equals(page.get(field), loaded)) {
                    setPageFolderValue(field, now);
                } else if (!Objects.equals(page.get(field), now)) {
                    conflict = true;
                }
            }
            if (!byInstallers && hasInstallerSyncBaseline
                    && (!isEquals(getCommandLine(), syncedCommandLine) || !Objects.equals(getTransport(), syncedTransport))
                    && (!isEquals(storedCommandLine, syncedCommandLine) || !Objects.equals(storedTransport, syncedTransport))
                    && (!isEquals(getCommandLine(), storedCommandLine) || !Objects.equals(getTransport(), storedTransport))) {
                conflict = true;
            }
        } finally {
            suppressValidation = false;
        }
        loadedRevision = revision;
        loadedFolderValues = current;
        unresolvedConflict |= conflict;
        if (!unresolvedConflict && !byInstallers) {
            folderBaseline = revision;
        }
        updateValidation();
    }

    /**
     * Tells whether the page of a language server which a project shares has edits which aren't applied, compared with
     * its folder as the page loaded it last, rather than with the store, which has nothing of the language server once
     * its folder is gone, as after a pull which deleted it, which the list tells the user of then.
     *
     * @return true if the page has edits; false for another language server.
     */
    boolean hasEditsOfItsFolder() {
        if (loadedFolderValues == null) {
            return false;
        }
        var page = pageFolderValues();
        return loadedFolderValues.entrySet().stream()
                .anyMatch(loaded -> !Objects.equals(page.get(loaded.getKey()), loaded.getValue()))
                || hasEditsKeptOverInstallerUpdates()
                || hasEditsOfItsEnvironment();
    }

    /**
     * Tells whether the environment variables of the page aren't those of its language server of the project, which
     * keeps the environment of this machine (#2815), as an edit which isn't applied: the folder doesn't have them.
     */
    private boolean hasEditsOfItsEnvironment() {
        if (!(languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition projectServer)) {
            return false;
        }
        var page = EnvironmentVariablesData.create(Objects.requireNonNullElse(getUserEnvironmentVariables(), Map.of()),
                isIncludeSystemEnvironmentVariables());
        return !page.equals(ProjectLanguageServerStore.environmentOf(projectServer));
    }

    /**
     * Returns the values of the folder which the fields of the page have now.
     */
    private @NotNull Map<FolderField, Object> pageFolderValues() {
        Map<FolderField, Object> values = new EnumMap<>(FolderField.class);
        values.put(FolderField.NAME, normalizeNullable(getDisplayName()));
        values.put(FolderField.URL, normalizeNullable(getServerUrl()));
        values.put(FolderField.WORKING_DIR, normalizeNullable(getWorkingDir()));
        values.put(FolderField.MAPPINGS, List.copyOf(getMappings()));
        values.put(FolderField.CLIENT_CONFIGURATION, normalizeNullable(getClientConfigurationContent()));
        values.put(FolderField.INSTALLER_CONFIGURATION, normalizeNullable(getInstallerConfigurationContent()));
        values.put(FolderField.WORKSPACE_FOLDER_STRATEGY, normalizeNullable(getWorkspaceFolderStrategyConfiguration()));
        values.put(FolderField.CONFIGURATION, normalizeNullable(getConfigurationContent()));
        values.put(FolderField.EXPAND_CONFIGURATION, isExpandConfiguration());
        values.put(FolderField.CONFIGURATION_SCHEMA, normalizeNullable(getConfigurationSchemaContent()));
        values.put(FolderField.INITIALIZATION_OPTIONS, normalizeNullable(getInitializationOptionsContent()));
        values.put(FolderField.EXPERIMENTAL, normalizeNullable(getExperimentalContent()));
        return values;
    }

    /**
     * Returns the values of the folder as the store has them, as {@link #resetFields()} reads them: without the
     * configurations if the store has none for the language server, whose fields the page then keeps; or null if the
     * store has no language server of its id.
     */
    private @Nullable Map<FolderField, Object> storedFolderValues() {
        String languageServerId = languageServerDefinition.getId();
        var settings = store.getItemSettings(languageServerId);
        if (settings == null) {
            return null;
        }
        Map<FolderField, Object> values = new EnumMap<>(FolderField.class);
        values.put(FolderField.NAME, normalizeNullable(settings.getServerName()));
        // As the page shows it: the URL of its template for a language server without one
        values.put(FolderField.URL, normalizeNullable(languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDef
                ? getUrl(settings.getServerUrl(), userDef.getTemplateId())
                : settings.getServerUrl()));
        values.put(FolderField.WORKING_DIR, normalizeNullable(settings.getWorkingDir()));
        // In the order of the tables of the page, which a file can list otherwise, as a pattern before a file type
        values.put(FolderField.MAPPINGS, ServerMappingsPanel.inTableOrder(settings.getMappings()));
        values.put(FolderField.CLIENT_CONFIGURATION, normalizeNullable(settings.getClientConfigurationContent()));
        values.put(FolderField.INSTALLER_CONFIGURATION, normalizeNullable(settings.getInstallerConfigurationContent()));
        // As the Workspace Folders tab holds it, as for the page: a file of the folder with {} is none
        values.put(FolderField.WORKSPACE_FOLDER_STRATEGY, normalizeNullable(
                WorkspaceFoldersPanel.toJsonConfiguration(settings.getWorkspaceFolderStrategyConfiguration())));
        var configurations = store.getConfigurations().getLanguageServerSettings(languageServerId);
        if (configurations != null) {
            values.put(FolderField.CONFIGURATION, normalizeNullable(configurations.getConfigurationContent()));
            values.put(FolderField.EXPAND_CONFIGURATION, configurations.isExpandConfiguration());
            values.put(FolderField.CONFIGURATION_SCHEMA, normalizeNullable(configurations.getConfigurationSchemaContent()));
            values.put(FolderField.INITIALIZATION_OPTIONS,
                    normalizeNullable(configurations.getInitializationOptionsContent()));
            values.put(FolderField.EXPERIMENTAL, normalizeNullable(configurations.getExperimentalContent()));
        }
        return values;
    }

    @SuppressWarnings("unchecked")
    private void setPageFolderValue(@NotNull FolderField field, @NotNull Object value) {
        switch (field) {
            case NAME -> {
                // The name field of the settings; the detail of the console has none, whose name is the one of the
                // language server, which the load set
                if (languageServerNameProvider != null) {
                    languageServerNameProvider.takeDisplayName((String) value);
                }
            }
            case URL -> setServerUrl((String) value);
            case WORKING_DIR -> setWorkingDir((String) value);
            case MAPPINGS -> setMappings((List<ServerMappingSettings>) value);
            case CLIENT_CONFIGURATION -> setClientConfigurationContent((String) value);
            case INSTALLER_CONFIGURATION -> setInstallerConfigurationContent((String) value);
            case WORKSPACE_FOLDER_STRATEGY -> setWorkspaceFolderStrategyConfiguration((String) value);
            case CONFIGURATION -> setConfigurationContent((String) value);
            case EXPAND_CONFIGURATION -> setExpandConfiguration((Boolean) value);
            case CONFIGURATION_SCHEMA -> setConfigurationSchemaContent((String) value);
            case INITIALIZATION_OPTIONS -> setInitializationOptionsContent((String) value);
            case EXPERIMENTAL -> setExperimentalContent((String) value);
        }
    }

    /**
     * Returns the values of this machine of the language server, as its registration has them, which a language server
     * of a project keeps only while it is registered.
     */
    private @NotNull ServerLocalValues localValues() {
        return languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDef
                ? store.localValuesOf(userDef)
                : store.localValues();
    }

    /**
     * Tells which values of a language server which a project shares belong to this machine only, and aren't written
     * to its folder: a command which an installer set here, which the folder doesn't have, as one which needs another
     * transport than the folder's, the values of its inputs and its environment, which the workspace of the project keeps
     * (#2815). An edit of one of them doesn't write the other.
     */
    private void updateLocalValuesHint() {
        if (storedInRow == null || !(languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition projectServer)) {
            return;
        }
        boolean localCommand;
        synchronized (projectServer) {
            var model = projectServer.getModel();
            localCommand = !isEquals(projectServer.getCommandLine(), model.command())
                    || !projectServer.getTransport().equals(model.transport());
        }
        boolean localInputs = !localValues().getInputValues(projectServer.getId()).isEmpty();
        boolean localEnvironment = !EnvironmentVariablesData.DEFAULT.equals(EnvironmentVariablesData.create(
                projectServer.getUserEnvironmentVariables(), projectServer.isIncludeSystemEnvironmentVariables()));
        storedInRow.update(StoredInRow.localValuesText(localCommand, localInputs, localEnvironment));
    }

    private void syncInstallerValues() {
        if (disposed || !(languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDef)) {
            return;
        }
        String newCommandLine;
        UserDefinedTransport newTransport;
        List<UserDefinedInput> newInputs;
        Map<String, String> newInputValues;
        synchronized (userDef) {
            UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings userSettings =
                    store.getItemSettings(userDef.getId());
            newCommandLine = userSettings != null ? userSettings.getCommandLine() : userDef.getCommandLine();
            newTransport = userSettings != null ? userSettings.getTransport() : userDef.getTransport();
            newInputs = userSettings != null
                    ? UserDefinedInputSettings.toInputs(userSettings.getInputs())
                    : userDef.getInputs();
            newInputValues = userSettings != null
                    ? new LinkedHashMap<>(localValues().getInputValues(userDef.getId()))
                    : new LinkedHashMap<>(userDef.getInputValues());
        }

        boolean formChanged = false;
        suppressValidation = true;
        try {
            if (!hasInstallerSyncBaseline) {
                recordSyncedInstallerBaseline();
            }

            // Treat command line and transport as one logical pair: only apply installer updates
            // when neither field has been edited by the user relative to the last synced baseline.
            boolean commandMatchesBaseline = isEquals(this.getCommandLine(), syncedCommandLine);
            boolean transportMatchesBaseline = Objects.equals(this.getTransport(), syncedTransport);
            if (commandMatchesBaseline && transportMatchesBaseline) {
                if (!isEquals(this.getCommandLine(), newCommandLine)) {
                    this.setCommandLine(newCommandLine);
                    formChanged = true;
                }
                if (!Objects.equals(this.getTransport(), newTransport)) {
                    this.setTransport(newTransport);
                    formChanged = true;
                }
                syncedCommandLine = normalizeNullable(newCommandLine);
                syncedTransport = newTransport;
            }

            Map<String, String> currentInputValues = this.getInputValues();
            Map<String, String> mergedInputValues = new LinkedHashMap<>(currentInputValues);
            Map<String, String> updatedSyncedInputValues = new LinkedHashMap<>(syncedInputValues);
            Set<String> allInputKeys = new LinkedHashSet<>();
            allInputKeys.addAll(currentInputValues.keySet());
            allInputKeys.addAll(syncedInputValues.keySet());
            allInputKeys.addAll(newInputValues.keySet());
            for (String key : allInputKeys) {
                String currentValue = normalizeNullable(currentInputValues.get(key));
                String syncedValue = normalizeNullable(syncedInputValues.get(key));
                if (Objects.equals(currentValue, syncedValue)) {
                    if (newInputValues.containsKey(key)) {
                        String newValue = newInputValues.get(key);
                        mergedInputValues.put(key, newValue);
                        updatedSyncedInputValues.put(key, newValue);
                    } else {
                        mergedInputValues.remove(key);
                        updatedSyncedInputValues.remove(key);
                    }
                }
            }
            if (!Objects.equals(languageServerPanel.getInputs(), newInputs)
                    || !Objects.equals(currentInputValues, mergedInputValues)) {
                languageServerPanel.setInputs(newInputs, mergedInputValues);
                formChanged = true;
            }
            syncedInputValues = updatedSyncedInputValues;
        } finally {
            suppressValidation = false;
        }
        if (formChanged) {
            updateValidation();
        }
    }

    private static @NotNull String normalizeNullable(@Nullable String value) {
        return value != null ? value : "";
    }

    @TestOnly
    void setInputsAndValues(@NotNull List<UserDefinedInput> inputs, @NotNull Map<String, String> values) {
        languageServerPanel.setInputs(inputs, values);
    }

    private void resetFields() {
        String languageServerId = languageServerDefinition.getId();

        // Switched on or off (user defined language server + extension point)
        resetEnablement();

        // Commons settings (user defined language server + extension point)
        ProjectLanguageServerSettings.LanguageServerDefinitionSettings projectSettings = ProjectLanguageServerSettings.getInstance(project)
                .getLanguageServerSettings(languageServerId);
        final ErrorReportingKind errorReportingKind = projectSettings != null && projectSettings.getErrorReportingKind() != null ? projectSettings.getErrorReportingKind() : ErrorReportingKind.as_notification;
        final ServerTrace serverTrace = projectSettings != null && projectSettings.getServerTrace() != null ? projectSettings.getServerTrace() : ServerTrace.off;
        this.setReportErrorKind(errorReportingKind);
        this.setServerTrace(serverTrace);
        this.setProjectConfigurationContent(projectSettings != null ? projectSettings.getConfigurationContent() : null);

        GlobalLanguageServerSettings.LanguageServerDefinitionSettings globalSettings = store.getConfigurations()
                .getLanguageServerSettings(languageServerId);
        if (globalSettings != null) {
            this.setConfigurationContent(globalSettings.getConfigurationContent());
            this.setExpandConfiguration(globalSettings.isExpandConfiguration());
            this.setConfigurationSchemaContent(globalSettings.getConfigurationSchemaContent());
            this.setInitializationOptionsContent(globalSettings.getInitializationOptionsContent());
            this.setExperimentalContent(globalSettings.getExperimentalContent());
        }

        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDef) {
            UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings userSettings = store
                    .getItemSettings(languageServerId);
            this.setServerUrl(getUrl(userDef));
            // User defined language server
            if (userSettings != null) {
                // The command, the transport and the inputs as one snapshot: an installer writes them together, under
                // the lock of the definition (UICommandLineUpdater), so that an update which lands while the page
                // resets can't leave the old command with the new transport, which the baseline of the installer
                // updates would then record, and which Apply would save with an edit of the command (#2657)
                String commandLine;
                UserDefinedTransport transport;
                var inputs = new ArrayList<UserDefinedInputSettings>();
                Map<String, String> inputValues;
                synchronized (userDef) {
                    commandLine = userSettings.getCommandLine();
                    transport = userSettings.getTransport();
                    inputs.addAll(userSettings.getInputs());
                    inputValues = new LinkedHashMap<>(localValues().getInputValues(languageServerId));
                }
                this.setCommandLine(commandLine);
                this.setWorkingDir(userSettings.getWorkingDir());
                this.setTransport(transport);
                String templateId = userDef.getTemplateId();
                if (templateId != null) {
                    var template = LanguageServerTemplateManager.getInstance().findTemplateById(templateId);
                    if (template != null) {
                        languageServerPanel.setSupportedTransports(template.getSupportedTransports());
                    }
                }
                this.setEnvData(EnvironmentVariablesData.create(
                        userSettings.getUserEnvironmentVariables(),
                        userSettings.isIncludeSystemEnvironmentVariables()));
                languageServerPanel.setInputs(UserDefinedInputSettings.toInputs(inputs), inputValues);
                this.setClientConfigurationContent(userSettings.getClientConfigurationContent());
                this.setInstallerConfigurationContent(userSettings.getInstallerConfigurationContent());
                this.setWorkspaceFolderStrategyConfiguration(userSettings.getWorkspaceFolderStrategyConfiguration());

                // Each in exactly one table: a mapping with a file type name and patterns is one row, not one in the file
                // type table and one in the pattern table, which Apply would store as two mappings (#2626)
                this.setMappings(userSettings.getMappings());
            }
        } else {
            // Language server from extension point
            if (projectSettings != null) {
                this.setDebugPort(projectSettings.getDebugPort());
                this.setDebugSuspend(projectSettings.isDebugSuspend());
            } else {
                // No saved settings: no debug port and no Suspend, as for Trace and Error reporting above
                this.setDebugPort("");
                this.setDebugSuspend(false);
            }
            List<LanguageServerFileAssociation> mappings = LanguageServersRegistry.getInstance().findLanguageServerDefinitionFor(languageServerId);
            List<ServerMappingSettings> languageMappings = mappings
                    .stream()
                    .filter(mapping -> mapping.getLanguage() != null)
                    .map(mapping -> {
                        Language language = mapping.getLanguage();
                        String languageId = mapping.getLanguageId();
                        return ServerMappingSettings.createLanguageMappingSettings(language.getID(), languageId);
                    })
                    .collect(Collectors.toList());
            this.setLanguageMappings(languageMappings);

            List<ServerMappingSettings> fileTypeMappings = mappings
                    .stream()
                    .filter(mapping -> mapping.getFileType() != null)
                    .map(mapping -> {
                        FileType fileType = mapping.getFileType();
                        String languageId = mapping.getLanguageId();
                        return ServerMappingSettings.createFileTypeMappingSettings(fileType.getName(), languageId);
                    })
                    .collect(Collectors.toList());
            this.setFileTypeMappings(fileTypeMappings);

            List<ServerMappingSettings> fileNamePatternMappings = mappings
                    .stream()
                    .filter(mapping -> mapping.getFileNameMatchers() != null)
                    .map(mapping -> {
                        List<FileNameMatcher> matchers = mapping.getFileNameMatchers();
                        String languageId = mapping.getLanguageId();
                        return ServerMappingSettings.createFileNamePatternsMappingSettings(matchers.
                                stream()
                                .map(FileNameMatcher::getPresentableString)
                                .toList(), languageId);
                    })
                    .collect(Collectors.toList());
            this.setFileNamePatternMappings(fileNamePatternMappings);
        }
    }

    /**
     * Fills "Enabled in all projects" and "Enabled in this project" from the settings, and leaves the other fields as
     * they are: for a language server which the user switched off or on elsewhere, as with Disable of the LSP Consoles,
     * while this page keeps the edits which aren't applied yet. Both are grayed out for a language server whose plugin
     * doesn't let the user stop it, as Stop and Disable are left out for it.
     */
    @ApiStatus.Internal
    public void resetEnablement() {
        setEnabledInAllProjects(isEnabledInSettings(Scope.ALL_PROJECTS));
        setEnabledInThisProject(isEnabledInSettings(Scope.PROJECT));
        boolean canDisable = LanguageServerEnablement.canUserDisable(languageServerDefinition, project);
        enabledInAllProjectsCheckBox.setEnabled(canDisable);
        enabledInThisProjectCheckBox.setEnabled(canDisable);
        enabledInAllProjectsCheckBox.setToolTipText(LanguageServerBundle.message(canDisable
                ? "language.server.enabled.in.all.projects.tooltip"
                : "language.server.enabled.cannot.stop.tooltip"));
        enabledInThisProjectCheckBox.setToolTipText(LanguageServerBundle.message(canDisable
                ? "language.server.enabled.in.this.project.tooltip"
                : "language.server.enabled.cannot.stop.tooltip"));
    }

    /**
     * Update the proper language server settings and language server definition from the UI fields. "Enabled in all
     * projects" and "Enabled in this project" stop the language server in the scope which is unchecked, and start it
     * for the open files that it serves in the scope which is checked again, see {@link LanguageServerEnablement}: the
     * stops come before the events of the other settings, which can restart it, and the starts after them, so that it
     * starts once, with the new settings, and a failure of the one doesn't skip the others.
     *
     * @throws ConfigurationException if a JSON field is not valid JSON, the transport can't be used, or a required
     *                                input of the command is empty, in which case nothing is saved, also when an update
     *                                of an installer made them so. A warning, such as a stdio command which takes the
     *                                port, doesn't keep the settings from being saved. Also if the folder of a
     *                                language server which the project shares (#2588) can't be written, in which case
     *                                what goes there isn't saved, but the settings of the project are, and the page
     *                                keeps the edits. Also if that language server is no longer registered, in which
     *                                case nothing is saved.
     */
    public void apply() throws ConfigurationException {
        applying = true;
        try {
            applyFields();
        } finally {
            applying = false;
        }
        runtimeLinks.refreshIfChanged();
    }

    /**
     * Returns whether {@link #apply()} is saving this page, whose events a page which listens to the settings, as the
     * detail of the LSP Consoles, doesn't reload it for: the page has what it saves, and after a write of the folder of
     * a language server which the project shares (#2588) which failed, the events of the settings which go back to
     * those of the folder would lose the edits, which the page keeps for another Apply.
     *
     * @return true while the page is saved.
     */
    @ApiStatus.Internal
    public boolean isApplying() {
        return applying;
    }

    private void applyFields() throws ConfigurationException {
        if (languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition projectServer
                && !isRegistered(projectServer)) {
            // Removed or replaced since the page was opened: nothing is saved, as the settings which the page would save
            // by its id and its enablement would go to a language server registered in its place, which the page isn't
            throw new ConfigurationException(LanguageServerBundle.message(
                    "language.server.project.unregistered.apply", projectServer.getDisplayName()));
        }
        syncInstallerUpdates();
        throwIfInvalid();
        AppliedChanges changes;
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDef) {
            if (beforeApplyServerDefinitionCommit != null) {
                beforeApplyServerDefinitionCommit.run();
            }
            // Until the settings are saved, no update of an installer lands, which writes under the same lock
            // (UICommandLineUpdater): one which landed since the sync above is merged now, as it merges any, and the
            // values which are checked are those which are saved, rather than the edits of this page with an update of
            // an installer, which may be invalid together, as a command which takes an input that the page left empty
            // (#2657). Nothing is saved when they are invalid, and the page shows the update.
            StoredInstallerValues synced;
            synchronized (userDef) {
                syncInstallerUpdates();
                throwIfInvalid();
                // What the page took of the installers as it applies, which an update of an installer during the write
                // of the folder of a project is compared with, if the write fails: not what the store has, which may
                // be the value of an edit of the page, as one which an installer stored too, and which the page would
                // then take for one which it didn't edit
                synced = new StoredInstallerValues(normalizeNullable(syncedCommandLine), syncedTransport,
                        new LinkedHashMap<>(syncedInputValues));
                changes = saveSettings();
                // What the page saved is what an update of an installer is compared with from now on, also if one of
                // the events below fails, which would otherwise let the next Apply save the page over an update
                recordSyncedInstallerBaseline();
            }
            changes = writeProjectServer(changes, synced);
        } else {
            changes = saveSettings();
        }
        fireChanges(changes);
    }

    /**
     * What {@link #saveSettings()} changed, whose events {@link #fireChanges(AppliedChanges)} fires.
     */
    private record AppliedChanges(boolean enabledInAllProjects,
                                  boolean enabledInThisProject,
                                  @Nullable LanguageServerSettingsListener.LanguageServerSettingsChangedEvent projectSettingsChangedEvent,
                                  @Nullable LanguageServerSettingsListener.LanguageServerSettingsChangedEvent globalSettingsChangedEvent,
                                  @Nullable LanguageServerDefinitionListener.LanguageServerChangedEvent serverChangedEvent,
                                  @Nullable LanguageServersRegistry.UpdateServerDefinitionRequest projectServerUpdate,
                                  @Nullable Map<String, String> projectServerInputValues,
                                  boolean projectServerKeepsCommandLine) {
    }

    /**
     * Updates the language server which the project shares in its folder (#2588) with what {@link #saveSettings()}
     * took for it under the lock of the definition, once the lock is left: the update writes the folder, which can ask
     * to check out a file of the VCS in a dialog, and takes the write lock, while the installer of the language server
     * waits for the lock of the definition from its thread, maybe in a read action. The installer writes its command
     * later, on the event dispatch thread, so that it doesn't land between the two.
     *
     * @param changes what {@link #saveSettings()} changed.
     * @param synced  the values of the installers which the page took when it applied, which the updates of an
     *                installer during the write are compared with, if it fails.
     * @throws ConfigurationException if the folder can't be written, which says why, as the only message of the
     *                                failure, once the events of the settings of the project, which are saved, fire:
     *                                the Settings dialog stays open on OK, with the edits, for another Apply, which
     *                                writes them over a change of the folder which this one failed for.
     */
    private @NotNull AppliedChanges writeProjectServer(@NotNull AppliedChanges changes,
                                                       @NotNull StoredInstallerValues synced)
            throws ConfigurationException {
        var request = changes.projectServerUpdate();
        if (request == null || !(request.serverDefinition() instanceof ProjectUserDefinedLanguageServerDefinition projectServer)) {
            return changes;
        }
        var servers = ProjectLanguageServers.getInstance(projectServer.getProject());
        // Against the revision of the folder which the form shows, as the command of an installer was written to it
        // since, as by an installer which ran from the Installer tab, if the form took it (syncInstallerUpdates): a
        // write of LSP4IJ, rather than a change of the folder which the page doesn't show, which the Apply would
        // otherwise fail for. A form which keeps its own command over it fails as changed, so that the next Apply
        // writes it over that of the installer as the user's choice, as the page of a debug adapter does
        var installed = folderBaseline != null
                ? projectServer.getRevisionWrittenByInstallersOver(folderBaseline)
                : null;
        if (installed != null && changes.projectServerKeepsCommandLine()) {
            folderBaseline = installed;
        }
        var result = servers.updateFromPage(projectServer, request,
                Objects.requireNonNull(changes.projectServerInputValues()), changes.projectServerKeepsCommandLine(),
                folderBaseline);
        if (result.write() == ProjectLanguageServers.WriteResult.WRITTEN) {
            // The folder as the page wrote it, which the next Apply writes against: not read again, as a change made
            // since would be taken for one which the page shows
            folderBaseline = result.revision();
            recordLoadedFolder(projectServer);
            unresolvedConflict = false;
        } else if (result.failure() != null && result.failure().found() != null) {
            // The user, who is told of the change, applies the page over it next: over that change, and no other, as
            // one made after it fails the next Apply too
            folderBaseline = result.failure().found();
            unresolvedConflict = false;
        }
        // Each result which isn't WRITTEN fails the Apply, a new one too, which the switch makes this page tell
        var failure = switch (result.write()) {
            case WRITTEN -> null;
            case FAILED -> new ConfigurationException(failureMessage(projectServer,
                    Objects.requireNonNull(result.failure())));
            // Removed or replaced while a dialog asked to check out a file: the folder isn't written, and the values of
            // this machine, as those of the inputs, which the language server kept, are gone with it
            case UNREGISTERED -> new ConfigurationException(LanguageServerBundle.message(
                    "language.server.project.write.unregistered.apply", projectServer.getDisplayName()));
            // Removed or replaced once the folder was written, as by a listener of the write: the values of this
            // machine, which the language server kept, are gone with it
            case UNREGISTERED_AFTER_WRITE -> new ConfigurationException(LanguageServerBundle.message(
                    "language.server.project.write.unregistered.written.apply", projectServer.getDisplayName()));
        };
        if (failure != null) {
            try {
                if (result.write() == ProjectLanguageServers.WriteResult.FAILED) {
                    // The page keeps the edits, which the folder doesn't have: an update of an installer is what
                    // differs from the values stored when the page applied, which the page takes where it has no edit
                    syncInstallerUpdatesSince(synced);
                }
                // The configurations went back to those of the folder, which the update told their listeners of
                fireChanges(projectSettingsChanges(changes, projectServer));
            } catch (RuntimeException e) {
                // The failure of the folder is what the dialog tells, which an error of the page or of a listener
                // mustn't hide
                FolderWriteFailure.rethrowIfCancellation(e);
                LOGGER.error("Couldn't tell the changes of the settings of '{}'", projectServer.getId(), e);
            }
            throw failure;
        }
        return new AppliedChanges(changes.enabledInAllProjects(), changes.enabledInThisProject(),
                changes.projectSettingsChangedEvent(), changes.globalSettingsChangedEvent(), result.event(), null, null,
                false);
    }

    /**
     * Returns why the folder of the given language server couldn't be written, as the user reads it, with what to do,
     * and the files which the write couldn't put back, which the user checks.
     */
    private static @NotNull String failureMessage(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                                  @NotNull FolderWriteFailure failure) {
        Path folder = projectServer.getFolder();
        String message = switch (failure.kind()) {
            // With what the VCS said, or which directory can't be created
            case READ_ONLY -> LanguageServerBundle.message("language.server.project.write.failed.apply", folder,
                    projectServer.getDisplayName(), failure.detail());
            // A rename, which only a removal tells apart, changed the folder for a write
            case CHANGED, RENAMED -> LanguageServerBundle.message("language.server.project.write.changed.apply",
                    folder);
            case DELETED -> LanguageServerBundle.message("language.server.project.write.deleted.apply", folder);
            // Which the VFS reads, and the next Apply, in a moment, writes
            case REFRESHING -> LanguageServerBundle.message("language.server.project.write.refreshing.apply", folder,
                    failure.detail());
            case UNSAVED -> LanguageServerBundle.message("language.server.project.write.unsaved.apply",
                    failure.detail());
            case OTHER -> LanguageServerBundle.message("language.server.project.write.error.apply", folder,
                    failure.detail());
        };
        return failure.notPutBack().isEmpty()
                ? message
                : FolderWriteFailure.asSentence(message) + " " + LanguageServerBundle.message(
                "language.server.project.write.notPutBack", String.join(", ", failure.notPutBack()), folder);
    }

    /**
     * Returns the changes of the settings of the project among the given ones, which are saved before the folder of the
     * given language server is written, and stay when it isn't, with the enablement of the page while the language
     * server is registered. Once it isn't, its enablement stays as its settings say: a language server registered in
     * its place has its key ({@link LanguageServerEnablement#enablementKey}), and the page isn't its own.
     */
    private @NotNull AppliedChanges projectSettingsChanges(@NotNull AppliedChanges changes,
                                                           @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        boolean registered = isRegistered(projectServer);
        return new AppliedChanges(registered ? changes.enabledInAllProjects() : isEnabledInSettings(Scope.ALL_PROJECTS),
                registered ? changes.enabledInThisProject() : isEnabledInSettings(Scope.PROJECT),
                changes.projectSettingsChangedEvent(), null, null, null, null, false);
    }

    private static boolean isRegistered(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        return ProjectLanguageServers.getInstance(projectServer.getProject())
                .getServerDefinition(projectServer.getId()) == projectServer;
    }

    /**
     * Throws the errors of the fields, as the New Language Server dialog shows them, every error listed. Warnings don't
     * block Apply, as they don't block OK in the dialog.
     */
    private void throwIfInvalid() throws ConfigurationException {
        var problems = languageServerPanel.validateFields().stream().filter(problem -> !problem.warning).toList();
        if (problems.size() == 1) {
            // The message of a ValidationInfo is HTML, as ComponentValidator shows it
            throw new ConfigurationException(problems.get(0).message).withHtmlMessage();
        }
        if (!problems.isEmpty()) {
            throw new ConfigurationException(new HtmlBuilder()
                    .appendWithSeparators(HtmlChunk.br(), problems.stream().map(problem -> HtmlChunk.raw(problem.message)).toList())
                    .wrapWithHtmlBody()
                    .toString()).withHtmlMessage();
        }
    }

    /**
     * Saves the fields in the settings, without firing their events.
     *
     * @return what changed.
     */
    private @NotNull AppliedChanges saveSettings() {
        String languageServerId = languageServerDefinition.getId();
        // Read before anything is saved: a change of the settings fills the LSP console again from them
        boolean enabledInAllProjects = isEnabledInAllProjects();
        boolean enabledInThisProject = isEnabledInThisProject();

        // Update commons settings
        ProjectLanguageServerSettings.LanguageServerDefinitionSettings projectSettings = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        projectSettings.setServerTrace(getServerTrace());
        projectSettings.setErrorReportingKind(getReportErrorKind());
        var storedSettings = ProjectLanguageServerSettings.getInstance(project)
                .getLanguageServerSettings(languageServerId);
        if (isShowDebugPortAndSuspend()) {
            projectSettings.setDebugPort(getDebugPort());
            projectSettings.setDebugSuspend(isDebugSuspend());
        } else if (storedSettings != null) {
            // The page doesn't show them, so it keeps what is stored
            projectSettings.setDebugPort(storedSettings.getDebugPort());
            projectSettings.setDebugSuspend(storedSettings.isDebugSuspend());
        }
        // The configuration of the project: an empty one clears it, and a page without its editor, as the page of the
        // default project, keeps it with null
        if (languageServerPanel.getProjectConfigurationContent() != null) {
            projectSettings.setConfigurationContent(Objects.requireNonNullElse(getProjectConfigurationContent(), ""));
        }

        // Update contribute settings
        GlobalLanguageServerSettings.LanguageServerDefinitionSettings globalSettings = new GlobalLanguageServerSettings.LanguageServerDefinitionSettings();
        globalSettings.setConfigurationContent(getConfigurationContent());
        globalSettings.setExpandConfiguration(isExpandConfiguration());
        globalSettings.setConfigurationSchemaContent(getConfigurationSchemaContent());
        globalSettings.setInitializationOptionsContent(getInitializationOptionsContent());
        globalSettings.setExperimentalContent(getExperimentalContent());

        // Register project settings  without firing events
        var projectSettingsChangedEvent = ProjectLanguageServerSettings
                .getInstance(project)
                .updateSettings(languageServerId, projectSettings, false);

        // Register global settings without firing events
        var globalSettingsChangedEvent = store
                .getConfigurations()
                .updateSettings(languageServerId, globalSettings, false);

        LanguageServerDefinitionListener.LanguageServerChangedEvent serverChangedEvent = null;
        LanguageServersRegistry.UpdateServerDefinitionRequest projectServerUpdate = null;
        Map<String, String> projectServerInputValues = null;
        boolean projectServerKeepsCommandLine = false;
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDef) {
            String commandLineToSave = getCommandLine();
            UserDefinedTransport transportToSave = getTransport();
            Map<String, String> inputValuesToSave = getInputValues();
            List<UserDefinedInput> updatedInputs = null;
            boolean updatedCommandOrTransportFromPersisted = false;
            boolean updatedInputsFromPersisted = false;
            synchronized (userDef) {
                UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings userSettings =
                        store.getItemSettings(userDef.getId());
                String persistedCommandLine = userSettings != null ? userSettings.getCommandLine() : userDef.getCommandLine();
                UserDefinedTransport persistedTransport = userSettings != null ? userSettings.getTransport() : userDef.getTransport();
                List<UserDefinedInput> persistedInputs = userSettings != null
                        ? UserDefinedInputSettings.toInputs(userSettings.getInputs())
                        : userDef.getInputs();
                Map<String, String> persistedInputValues = userSettings != null
                        ? new LinkedHashMap<>(localValues().getInputValues(userDef.getId()))
                        : new LinkedHashMap<>(userDef.getInputValues());

                if (hasInstallerSyncBaseline) {
                    boolean commandMatchesBaseline = isEquals(commandLineToSave, syncedCommandLine);
                    boolean transportMatchesBaseline = Objects.equals(transportToSave, syncedTransport);
                    if (commandMatchesBaseline && transportMatchesBaseline
                            && (!isEquals(commandLineToSave, persistedCommandLine)
                            || !Objects.equals(transportToSave, persistedTransport))) {
                        commandLineToSave = persistedCommandLine;
                        transportToSave = persistedTransport;
                        updatedCommandOrTransportFromPersisted = true;
                    }

                    Map<String, String> mergedInputValues = new LinkedHashMap<>(inputValuesToSave);
                    Set<String> allInputKeys = new LinkedHashSet<>();
                    allInputKeys.addAll(inputValuesToSave.keySet());
                    allInputKeys.addAll(syncedInputValues.keySet());
                    allInputKeys.addAll(persistedInputValues.keySet());
                    for (String key : allInputKeys) {
                        String currentValue = normalizeNullable(inputValuesToSave.get(key));
                        String syncedValue = normalizeNullable(syncedInputValues.get(key));
                        if (Objects.equals(currentValue, syncedValue)) {
                            if (persistedInputValues.containsKey(key)) {
                                mergedInputValues.put(key, persistedInputValues.get(key));
                            } else {
                                mergedInputValues.remove(key);
                            }
                        }
                    }
                    if (!Objects.equals(languageServerPanel.getInputs(), persistedInputs)
                            || !Objects.equals(inputValuesToSave, mergedInputValues)) {
                        updatedInputs = persistedInputs;
                        inputValuesToSave = mergedInputValues;
                        updatedInputsFromPersisted = true;
                    }
                }

                var request = new LanguageServersRegistry.UpdateServerDefinitionRequest(project,
                        languageServerDefinition,
                        getDisplayName(),
                        getServerUrl(),
                        commandLineToSave,
                        getWorkingDir(),
                        getEnvData() != null ? getEnvData().getEnvs() : null,
                        isIncludeSystemEnvironmentVariables(),
                        getMappings(),
                        getClientConfigurationContent(),
                        getInstallerConfigurationContent(),
                        getWorkspaceFolderStrategyConfiguration(),
                        transportToSave,
                        inputValuesToSave);
                if (userDef instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
                    // Written by apply() once it leaves the lock of the definition, see writeProjectServer, which
                    // keeps a value which an installer sets since, as the values which the page took are these, and
                    // a command which it sets since, unless the page changes the one which it took
                    projectServerUpdate = request;
                    projectServerInputValues = userDef.getInputValues();
                    projectServerKeepsCommandLine = ProjectLanguageServers.keepsCommandLine(projectServer, request);
                } else {
                    // Update user-defined language server definition atomically with the persisted installer comparison
                    serverChangedEvent = LanguageServersRegistry.getInstance().updateServerDefinition(request, false);
                }
            }
            if (updatedCommandOrTransportFromPersisted || updatedInputsFromPersisted) {
                suppressValidation = true;
                try {
                    if (updatedCommandOrTransportFromPersisted) {
                        if (!isEquals(this.getCommandLine(), commandLineToSave)) {
                            this.setCommandLine(commandLineToSave);
                        }
                        if (!Objects.equals(this.getTransport(), transportToSave)) {
                            this.setTransport(transportToSave);
                        }
                    }
                    if (updatedInputsFromPersisted && updatedInputs != null) {
                        languageServerPanel.setInputs(updatedInputs, inputValuesToSave);
                    }
                } finally {
                    suppressValidation = false;
                }
            }
        }

        return new AppliedChanges(enabledInAllProjects, enabledInThisProject, projectSettingsChangedEvent,
                globalSettingsChangedEvent, serverChangedEvent, projectServerUpdate, projectServerInputValues,
                projectServerKeepsCommandLine);
    }

    /**
     * Fires the events of the given changes, outside the lock of the definition, as they can restart the language
     * server.
     */
    private void fireChanges(@NotNull AppliedChanges changes) {
        // Switched off before the events, which can restart the language server, and on after them, so that it starts
        // once, with the new settings
        try {
            applyEnablement(false, changes.enabledInAllProjects(), changes.enabledInThisProject());
        } finally {
            try {
                var projectSettingsChangedEvent = changes.projectSettingsChangedEvent();
                var globalSettingsChangedEvent = changes.globalSettingsChangedEvent();
                if (projectSettingsChangedEvent != null) {
                    // Settings has changed, fire the event
                    ProjectLanguageServerSettings
                            .getInstance(project)
                            .handleChanged(withoutConfigurationToldBy(projectSettingsChangedEvent, globalSettingsChangedEvent));
                }
                if (globalSettingsChangedEvent != null) {
                    // Settings has changed, fire the event
                    store
                            .getConfigurations()
                            .handleChanged(globalSettingsChangedEvent);
                }
                if (changes.serverChangedEvent() != null) {
                    // Server definition has changed, fire the event
                    LanguageServersRegistry.getInstance().handleChangeEvent(changes.serverChangedEvent());
                }
            } finally {
                applyEnablement(true, changes.enabledInAllProjects(), changes.enabledInThisProject());
            }
        }
        // The configuration or the JSON Schema may have another section now
        updateVSCodeSettingsHint();
    }

    /**
     * Returns the given event of the settings of the project, without its change of the configuration if the given
     * event of the settings of all projects tells it: the language servers of this project listen to both, and the
     * settings which they are sent merge both configurations, so that they are sent once.
     *
     * @param projectEvent the event of the settings of the project.
     * @param globalEvent  the event of the settings of all projects, or null if they didn't change.
     * @return the event of the settings of the project to fire.
     */
    private static @NotNull LanguageServerSettingsListener.LanguageServerSettingsChangedEvent withoutConfigurationToldBy(
            @NotNull LanguageServerSettingsListener.LanguageServerSettingsChangedEvent projectEvent,
            @Nullable LanguageServerSettingsListener.LanguageServerSettingsChangedEvent globalEvent) {
        if (!projectEvent.configurationContentChanged() || globalEvent == null
                || !(globalEvent.configurationContentChanged() || globalEvent.expandConfigurationChanged())) {
            return projectEvent;
        }
        return new LanguageServerSettingsListener.LanguageServerSettingsChangedEvent(projectEvent.languageServerId(),
                projectEvent.settings(),
                false,
                projectEvent.expandConfigurationChanged(),
                projectEvent.configurationSchemaContentChanged(),
                projectEvent.initializationOptionsContentChanged(),
                projectEvent.experimentalContentChanged(),
                projectEvent.debugPortChanged(),
                projectEvent.debugSuspendChanged(),
                projectEvent.errorReportingKindChanged(),
                projectEvent.serverTraceChanged(),
                projectEvent.workspaceFolderStrategyConfigurationChanged());
    }

    /**
     * Returns false if the language server is switched off in the given scope of its settings, and true otherwise, as
     * for a scope which it hasn't, whose check box isn't shown: all projects for a language server which a project
     * shares, see {@link LanguageServerEnablement#hasScope}.
     */
    private boolean isEnabledInSettings(@NotNull Scope scope) {
        return !LanguageServerEnablement.hasScope(languageServerDefinition, scope)
                || LanguageServerEnablement.isEnabled(languageServerDefinition, scope, project);
    }

    /**
     * Switches the language server off, or on, in each scope whose check box says so, which stops it, or starts it for
     * the open files that it serves. A scope whose settings already say so stays as it is.
     *
     * @param enabled              false to switch the language server off, true to switch it on.
     * @param enabledInAllProjects whether "Enabled in all projects" is checked.
     * @param enabledInThisProject whether "Enabled in this project" is checked.
     */
    private void applyEnablement(boolean enabled, boolean enabledInAllProjects, boolean enabledInThisProject) {
        if (enabledInAllProjects == enabled) {
            LanguageServerEnablement.setEnabled(languageServerDefinition, Scope.ALL_PROJECTS, enabled, project);
        }
        if (enabledInThisProject == enabled) {
            LanguageServerEnablement.setEnabled(languageServerDefinition, Scope.PROJECT, enabled, project);
        }
    }

    /**
     * Shows each field problem of {@link LanguageServerPanel#validateFields()} on its field through
     * {@link ComponentValidator}, errors and warnings alike, and clears those that no longer apply.
     */
    private void updateValidation() {
        if (suppressValidation || disposed) {
            return;
        }
        Map<JComponent, ValidationInfo> problemsByComponent = new LinkedHashMap<>();
        for (ValidationInfo problem : languageServerPanel.validateFields()) {
            if (problem.component != null) {
                problemsByComponent.merge(problem.component, problem,
                        (existing, incoming) -> existing.warning && !incoming.warning ? incoming : existing);
            }
        }
        for (JComponent component : validatedComponents) {
            if (!problemsByComponent.containsKey(component)) {
                ComponentValidator.getInstance(component).ifPresent(validator -> validator.updateInfo(null));
            }
        }
        for (var entry : problemsByComponent.entrySet()) {
            JComponent component = entry.getKey();
            ValidationInfo info = entry.getValue();
            ComponentValidator.getInstance(component)
                    .orElseGet(() -> new ComponentValidator(this).installOn(component))
                    .updateInfo(info);
            validatedComponents.add(component);
        }
    }

    /**
     * Returns every problem of the fields, the warnings which Apply lets through included.
     */
    @TestOnly
    @NotNull List<ValidationInfo> validateFields() {
        return languageServerPanel.validateFields();
    }

    private String getDisplayName() {
        return languageServerNameProvider != null ? languageServerNameProvider.getDisplayName() : languageServerDefinition.getDisplayName();
    }

    private JPanel createSettings(JComponent description, boolean launchingServerDefinition) {
        FormPanelBuilder builder = new FormPanelBuilder()
                .setFormLeftIndent(10);
        var uiConfiguration = createUIConfiguration();

        // Get workspace folder strategy from language server definition
        com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy workspaceFolderStrategy = null;
        try {
            var clientFeatures = languageServerDefinition.createClientFeatures();
            clientFeatures.setServerDefinition(languageServerDefinition);
            workspaceFolderStrategy = clientFeatures.getWorkspaceFolderFeature().getStrategy();
        } catch (Exception e) {
            // Ignore, will use default
        }

        // Above the tabs: where a language server which a project shares is stored, and whether it runs at all
        if (languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition projectServer) {
            storedInRow = new StoredInRow(project, projectServer::getFolder);
            builder.addComponent(storedInRow.getComponent());
        }
        builder.addComponent(createEnablementPanel());
        builder.addComponent(runtimeLinks.getComponent());
        this.languageServerPanel = new LanguageServerPanel(builder,
                description,
                uiConfiguration,
                canExecuteInstaller,
                workspaceFolderStrategy,
                project);
        // Register the panel with this LanguageServerView as parent to avoid memory leak
        Disposer.register(this, languageServerPanel);
        languageServerPanel.addValidationListener(this::updateValidation);
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition def) {
            languageServerPanel.setCommandLineUpdater(new UICommandLineUpdater(def, project));
        }
        if (languageServerDefinition.getId() != null) {
            languageServerPanel.setInstalledLanguageServer(languageServerDefinition.getId());
        }
        // Stop and disable the language server when installation is started
        languageServerPanel.addPreInstallAction(() -> {
            // Where it runs, and not where another language server of its id, which a project shares, replaces it
            for (Project project : getProjectsOfLanguageServer()) {
                LanguageServerManager.getInstance(project)
                        .stop(languageServerDefinition, LanguageServerManager.StopOptions.DEFAULT);
                languageServerDefinition.setEnabled(false, project);
            }
        });
        // Re-enable the language server when installation is terminated, in the project of this page, where it runs:
        // its own for a language server which a project shares. A user-defined language server is switched off and on
        // for the IDE session, so that this switches it on again in the other projects too
        languageServerPanel.addPostInstallAction(() -> {
            languageServerDefinition.setEnabled(true, project);
        });
        if (languageServerPanel.getVSCodeSettingsHint() != null) {
            VSCodeSettings.getInstance(project).addChangeListener(this::updateVSCodeSettingsHint, this);
        }
        this.mappingPanel = languageServerPanel.getMappingsPanel();
        return builder.getPanel();
    }

    /**
     * Tells whether {@code .vscode/settings.json} has settings for the language server, once the file is read.
     */
    private void updateVSCodeSettingsHint() {
        var hint = languageServerPanel.getVSCodeSettingsHint();
        if (hint != null) {
            var vsCodeSettings = VSCodeSettings.getInstance(project);
            vsCodeSettings.readLater();
            hint.update(vsCodeSettings.getUse(languageServerDefinition),
                    languageServerDefinition instanceof ProjectUserDefinedLanguageServerDefinition);
        }
    }

    /**
     * Returns the open projects where the language server of this page is the one of its id, where its installer stops
     * it: its own project for a language server which a project shares (#2588), and else each open project but those
     * which share a language server of its id, which replaces it there.
     */
    private @NotNull List<Project> getProjectsOfLanguageServer() {
        var registry = LanguageServersRegistry.getInstance();
        String languageServerId = languageServerDefinition.getId();
        return Arrays.stream(ProjectManager.getInstance().getOpenProjects())
                .filter(openProject -> !openProject.isDisposed())
                .filter(openProject ->
                        registry.getServerDefinition(openProject, languageServerId) == languageServerDefinition)
                .toList();
    }

    /**
     * Creates the row of "Enabled in all projects" and "Enabled in this project", which switch the language server off
     * or on in its settings, for a user-defined language server and for one of a plugin alike, and of "Enabled in this
     * project" only for a language server which a project shares (#2588).
     */
    private @NotNull JComponent createEnablementPanel() {
        enabledInAllProjectsCheckBox.setToolTipText(LanguageServerBundle.message("language.server.enabled.in.all.projects.tooltip"));
        enabledInThisProjectCheckBox.setToolTipText(LanguageServerBundle.message("language.server.enabled.in.this.project.tooltip"));
        JPanel panel = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
        // Not for a language server which a project shares, which is switched off in its project only
        if (LanguageServerEnablement.hasScope(languageServerDefinition, Scope.ALL_PROJECTS)) {
            panel.add(enabledInAllProjectsCheckBox);
            panel.add(Box.createHorizontalStrut(JBUI.scale(20)));
        }
        panel.add(enabledInThisProjectCheckBox);
        if (languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDefined
                && userDefined.getTemplateId() != null) {
            // Above the tabs, as it compares the values of several of them
            compareWithTemplateLink = TemplateComparison.createLink(userDefined.getTemplateId(), findTemplate(),
                    LanguageServerBundle.message("language.server.compare.with.template.tooltip"),
                    this::compareWithTemplate);
            panel.add(Box.createHorizontalStrut(JBUI.scale(20)));
            panel.add(compareWithTemplateLink);
        }
        return panel;
    }

    /**
     * Returns the template which the user-defined language server was created from.
     *
     * @return the template, or null for a language server created without a template, or from one which LSP4IJ doesn't
     * have, as an imported one.
     */
    private @Nullable LanguageServerTemplate findTemplate() {
        String templateId = languageServerDefinition instanceof UserDefinedLanguageServerDefinition userDefined
                ? userDefined.getTemplateId()
                : null;
        return templateId != null ? LanguageServerTemplateManager.getInstance().findTemplateById(templateId) : null;
    }

    /**
     * Shows the values of the language server, as the page has them, against those of its template, in the diff viewer.
     */
    private void compareWithTemplate() {
        var template = findTemplate();
        if (template != null && compareWithTemplateLink != null) {
            TemplateComparison.show(project, compareWithTemplateLink, template, getDisplayName(),
                    createTemplateDiffRequests(template));
        }
    }

    /**
     * Returns the diff requests of Compare with template, in the order of the tabs of the page: one for each part of
     * the language server which differs from its template. The diff viewer edits the configuration, the initialization
     * options, the client configuration and the installer through their editors on the page, and the JSON Schema of the
     * configuration as Edit JSON Schema does: what the user takes over changes the page, which Apply saves. The mappings,
     * which tables edit, are shown read only. The mappings of the template are those which it gives a language server in
     * this IDE, without those of the names of file types which this IDE doesn't know (#2656).
     *
     * @param template the template which the language server was created from.
     * @return the diff requests of the parts which differ.
     */
    @VisibleForTesting
    @NotNull List<SimpleDiffRequest> createTemplateDiffRequests(@NotNull LanguageServerTemplate template) {
        List<TemplateComparison.Part> parts = new ArrayList<>();
        parts.add(TemplateComparison.Part.readOnly(project,
                LanguageServerBundle.message("template.compare.part.mappings"),
                ServerMappingSettings.toTemplateJson(ServerMappingsPanel.getMappingsOf(template)),
                ServerMappingSettings.toTemplateJson(getMappings())));
        addEditedPart(parts, "template.compare.part.configuration", template.getConfiguration(),
                languageServerPanel.getConfigurationWidget());
        parts.add(TemplateComparison.Part.edited(project,
                LanguageServerBundle.message("template.compare.part.configurationSchema"),
                template.getConfigurationSchema(),
                getConfigurationSchemaContent(),
                schema -> {
                    // As Edit JSON Schema sets it, which the configuration is then checked against
                    if (!disposed) {
                        setConfigurationSchemaContent(schema);
                    }
                },
                this));
        addEditedPart(parts, "template.compare.part.initializationOptions", template.getInitializationOptions(),
                languageServerPanel.getInitializationOptionsWidget());
        addEditedPart(parts, "template.compare.part.clientConfiguration", template.getClientConfiguration(),
                languageServerPanel.getClientConfigurationWidget());
        addEditedPart(parts, "template.compare.part.installer", template.getInstallerConfiguration(),
                languageServerPanel.getInstallerConfigurationWidget());
        return TemplateComparison.createRequests(project, template, getDisplayName(),
                LanguageServerBundle.message("language.server.compare.with.template.server", getDisplayName()), parts);
    }

    /**
     * Adds the part of the given JSON editor of the page, which the diff viewer edits, if the page shows it.
     */
    private void addEditedPart(@NotNull List<TemplateComparison.Part> parts,
                               @NotNull @PropertyKey(resourceBundle = LanguageServerBundle.BUNDLE) String titleKey,
                               @Nullable String template,
                               @Nullable JsonTextField field) {
        if (field != null) {
            parts.add(TemplateComparison.Part.edited(project, LanguageServerBundle.message(titleKey), template, field));
        }
    }

    private UIConfiguration createUIConfiguration() {
        boolean isUserDefined = languageServerDefinition instanceof UserDefinedLanguageServerDefinition;
        var settingsContributor = languageServerDefinition.getLanguageServerSettingsContributor();
        UIConfiguration configuration = new UIConfiguration();

        // Server tab configuration
        configuration.setShowServerName(false);
        configuration.setShowCommandLine(isUserDefined);

        // Mappings tab configuration
        configuration.setServerMappingsEditable(isUserDefined);

        // Configuration tab configuration
        configuration.setShowServerConfiguration(settingsContributor != null && settingsContributor.getServerConfigurationContributor() != null);
        // "Settings for New Projects" edit the default project, which has no configuration of its own
        configuration.setShowProjectConfiguration(!project.isDefault());
        configuration.setShowVSCodeSettings(isUserDefined && !project.isDefault());
        configuration.setShowServerInitializationOptions(settingsContributor != null && settingsContributor.getServerInitializationOptionsContributor() != null);
        configuration.setShowServerExperimental(settingsContributor != null && settingsContributor.getServerExperimentalContributor() != null);
        configuration.setShowClientConfiguration(isUserDefined);

        // Debug tab configuration
        configuration.setShowDebug(true);
        configuration.setShowDebugPortAndSuspend(isShowDebugPortAndSuspend());

        // Installer tab configuration
        configuration.setShowInstaller(isUserDefined);

        // Workspace folders tab configuration
        configuration.setShowWorkspaceFolders(true);

        return configuration;
    }


    public JComponent getComponent() {
        return myMainPanel;
    }

    /**
     * Returns true if "Enabled in all projects" is checked.
     *
     * @return true if "Enabled in all projects" is checked.
     */
    public boolean isEnabledInAllProjects() {
        return enabledInAllProjectsCheckBox.isSelected();
    }

    /**
     * Checks or unchecks "Enabled in all projects". Apply saves it in the settings of this IDE, and then stops the
     * language server in all open projects, or starts it there again for the open files that it serves.
     *
     * @param enabled true to check it.
     */
    public void setEnabledInAllProjects(boolean enabled) {
        enabledInAllProjectsCheckBox.setSelected(enabled);
    }

    /**
     * Returns true if "Enabled in this project" is checked.
     *
     * @return true if "Enabled in this project" is checked.
     */
    public boolean isEnabledInThisProject() {
        return enabledInThisProjectCheckBox.isSelected();
    }

    /**
     * Checks or unchecks "Enabled in this project". Apply saves it in the user's own settings of the project, the
     * workspace file, and then stops the language server in this project, or starts it here again for the open files
     * that it serves.
     *
     * @param enabled true to check it.
     */
    public void setEnabledInThisProject(boolean enabled) {
        enabledInThisProjectCheckBox.setSelected(enabled);
    }

    public String getDebugPort() {
        var debugPortField = languageServerPanel.getDebugPortField();
        return debugPortField.getNumber() <= 0 ? "" : Integer.toString(debugPortField.getNumber());
    }

    public void setDebugPort(String debugPort) {
        var debugPortField = languageServerPanel.getDebugPortField();
        int port = 0;
        try {
            port = Integer.parseInt(debugPort);
            if (port < debugPortField.getMin() || port > debugPortField.getMax()) {
                port = 0;
            }
        } catch (Exception ignore) {
        }
        debugPortField.setNumber(port);
    }

    public boolean isDebugSuspend() {
        return languageServerPanel.getDebugSuspendCheckBox().isSelected();
    }

    public void setDebugSuspend(boolean debugSuspend) {
        languageServerPanel.getDebugSuspendCheckBox().setSelected(debugSuspend);
    }

    public ServerTrace getServerTrace() {
        return (ServerTrace) languageServerPanel.getServerTraceComboBox().getSelectedItem();
    }

    public void setServerTrace(ServerTrace serverTrace) {
        languageServerPanel.getServerTraceComboBox().setSelectedItem(serverTrace);
    }

    public ErrorReportingKind getReportErrorKind() {
        return (ErrorReportingKind) languageServerPanel.getErrorReportingKindCombo().getSelectedItem();
    }

    public void setReportErrorKind(ErrorReportingKind errorReportingKind) {
        languageServerPanel.getErrorReportingKindCombo().setSelectedItem(errorReportingKind);
    }

    public @Nullable String getCommandLine() {
        return languageServerPanel.getCommandLine();
    }

    public void setCommandLine(@Nullable String commandLine) {
        languageServerPanel.setCommandLine(commandLine);
    }

    public @Nullable String getWorkingDir() {
        return languageServerPanel.getWorkingDir();
    }

    public void setWorkingDir(@Nullable String workingDir) {
        languageServerPanel.setWorkingDir(workingDir);
    }

    public @NotNull UserDefinedTransport getTransport() {
        return languageServerPanel.getTransport();
    }

    public void setTransport(@NotNull UserDefinedTransport transport) {
        languageServerPanel.setTransport(transport);
    }

    public String getServerUrl() {
        return languageServerPanel.getServerUrl();
    }

    private void setServerUrl(@Nullable String url) {
        languageServerPanel.setServerUrl(url);
    }

    public boolean isIncludeSystemEnvironmentVariables() {
        return languageServerPanel.isIncludeSystemEnvironmentVariables();
    }

    public void setEnvData(@Nullable EnvironmentVariablesData envData) {
        languageServerPanel.setEnvData(envData);
    }

    public @Nullable EnvironmentVariablesData getEnvData() {
        return languageServerPanel.getEnvData();
    }

    public @Nullable Map<String, String> getUserEnvironmentVariables() {
        return languageServerPanel.getUserEnvironmentVariables();
    }

    /**
     * Returns the values of the inputs of the command, by their id, without those which are empty.
     *
     * @return the values of the inputs which have one, by their id.
     */
    public @NotNull Map<String, String> getInputValues() {
        return languageServerPanel.getInputValues();
    }

    /**
     * Shows the given mappings, each in exactly one table of the Mappings tab, as the settings page of a debug adapter
     * does (#2552, #2626).
     *
     * @param mappings all the mappings, as {@link #getMappings()} returns them.
     */
    public void setMappings(@NotNull List<ServerMappingSettings> mappings) {
        mappingPanel.setMappings(mappings);
    }

    public void setLanguageMappings(@NotNull List<ServerMappingSettings> mappings) {
        mappingPanel.setLanguageMappings(mappings);
    }

    public void setFileTypeMappings(@NotNull List<ServerMappingSettings> mappings) {
        mappingPanel.setFileTypeMappings(mappings);
    }

    public void setFileNamePatternMappings(List<ServerMappingSettings> mappings) {
        mappingPanel.setFileNamePatternMappings(mappings);
    }

    public @Nullable String getConfigurationContent() {
        return languageServerPanel.getConfigurationContent();
    }

    public void setConfigurationContent(@Nullable String configurationContent) {
        languageServerPanel.setConfigurationContent(configurationContent);
    }

    /**
     * Returns the configuration of the language server for this project, which is merged over the configuration of all
     * projects, as the Configuration tab shows it. Apply saves it in the settings of the project,
     * {@code .idea/LanguageServersSettings.xml}, which a team that commits {@code .idea} shares.
     *
     * @return the configuration of this project, or null if it is empty or if the page doesn't show it: the page of the
     * default project, or of a language server without a configuration.
     */
    public @Nullable String getProjectConfigurationContent() {
        return toProjectConfigurationContent(languageServerPanel.getProjectConfigurationContent());
    }

    /**
     * Shows the configuration of the language server for this project in the Configuration tab, if the page shows it.
     *
     * @param projectConfigurationContent the configuration of this project, or null if it has none.
     */
    public void setProjectConfigurationContent(@Nullable String projectConfigurationContent) {
        languageServerPanel.setProjectConfigurationContent(projectConfigurationContent);
    }

    public boolean isExpandConfiguration() {
        return languageServerPanel.isExpandConfiguration();
    }

    public void setExpandConfiguration(boolean expandConfiguration) {
        languageServerPanel.setExpandConfiguration(expandConfiguration);
    }

    public String getConfigurationSchemaContent() {
        return languageServerPanel.getConfigurationSchemaContent();
    }

    public void setConfigurationSchemaContent(String configurationSchemaContent) {
        languageServerPanel.setConfigurationSchemaContent(configurationSchemaContent);
    }

    public String getInitializationOptionsContent() {
        return languageServerPanel.getInitializationOptionsContent();
    }

    public void setInitializationOptionsContent(String initializationOptionsContent) {
        languageServerPanel.setInitializationOptionsContent(initializationOptionsContent);
    }

    public String getExperimentalContent() {
        return languageServerPanel.getExperimentalContent();
    }

    public void setExperimentalContent(String experimentalContent) {
        languageServerPanel.setExperimentalContent(experimentalContent);
    }

    public String getClientConfigurationContent() {
        return languageServerPanel.getClientConfigurationContent();
    }

    public void setClientConfigurationContent(String clientConfigurationContent) {
        languageServerPanel.setClientConfigurationContent(clientConfigurationContent);
    }

    public String getInstallerConfigurationContent() {
        return languageServerPanel.getInstallerConfigurationContent();
    }

    public void setInstallerConfigurationContent(String installerConfigurationContent) {
        languageServerPanel.setInstallerConfigurationContent(installerConfigurationContent);
    }

    public String getWorkspaceFolderStrategyConfiguration() {
        return languageServerPanel.getWorkspaceFoldersPanel() != null ?
                languageServerPanel.getWorkspaceFoldersPanel().getJsonConfiguration() : null;
    }

    public void setWorkspaceFolderStrategyConfiguration(String workspaceFolderStrategyConfiguration) {
        if (languageServerPanel.getWorkspaceFoldersPanel() != null) {
            // Through the panel, which also shows where the language server runs without a working directory
            languageServerPanel.setWorkspaceFolderStrategyConfiguration(workspaceFolderStrategyConfiguration);
        }
    }

    @Override
    public void dispose() {
        disposed = true;
        runtimeLinks.dispose();
        languageServerPanel.dispose();
    }

    public List<ServerMappingSettings> getMappings() {
        return mappingPanel.getAllMappings();
    }

    /**
     * Returns true if the command is editing and false otherwise.
     *
     * @return true if the command is editing and false otherwise.
     */
    public boolean isEditingCommand() {
        return languageServerPanel.getCommandLineWidget() != null && languageServerPanel.getCommandLineWidget().hasFocus();
    }


    public interface LanguageServerNameProvider {
        String getDisplayName();

        /**
         * Shows the given name of the language server in the name field, which the user didn't edit, as a load of the
         * folder of a language server which a project shares gave it, as by a pull (#2588).
         *
         * @param name the name.
         */
        @ApiStatus.Internal
        default void takeDisplayName(@NotNull String name) {
        }
    }
}
