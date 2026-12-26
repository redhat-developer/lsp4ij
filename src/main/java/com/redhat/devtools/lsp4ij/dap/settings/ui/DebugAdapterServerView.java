/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.google.common.collect.Streams;
import com.intellij.diff.requests.SimpleDiffRequest;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComponentValidator;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.ui.IdeBorderFactory;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.JBUI;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapterStore;
import com.redhat.devtools.lsp4ij.settings.ui.DescriptionPanel;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.project.DebugAdapterFolderWriter;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.FolderWriteFailure;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.project.StoredInRow;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateComparison;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;

import javax.swing.*;
import javax.swing.border.TitledBorder;
import java.awt.FlowLayout;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * UI view to define a Debug Adapter Server.
 */
public class DebugAdapterServerView implements Disposable {

    private final DebugAdapterServerNameProvider debugAdapterServerNameProvider;
    private final boolean isUserDefined;
    private final Project project;

    public interface DebugAdapterServerNameProvider {
        String getDisplayName();

        /**
         * Shows the given name of the debug adapter in the name field, which the user didn't edit, as a load of the
         * folder of a debug adapter which a project shares gave it, as by a pull (#2588).
         *
         * @param name the name.
         */
        @ApiStatus.Internal
        default void takeDisplayName(@NotNull String name) {
        }
    }

    // True once the page is disposed, as the settings closed, which a late change of the folder no longer reaches
    private boolean disposed;

    private final JPanel myMainPanel;
    private final @NotNull DebugAdapterServerDefinition debugAdapterServer;

    private DebugAdapterServerPanel debugAdapterServerPanel;

    private ServerMappingsPanel mappingPanel;

    // Compare with template, for a user-defined debug adapter created from a template (#2604), or null
    private @Nullable ActionLink compareWithTemplateLink;

    // The field which shows the problem of the transport, or null (#2563)
    private @Nullable JComponent transportProblemComponent;

    // The revision of the folder of a debug adapter which a project shares (#2588) which the form shows, which its
    // Apply writes against, so that it doesn't write over a change of the folder which it doesn't show: the one which
    // the model was made from when the page was loaded, then the one which the page wrote, or the one which an Apply
    // found instead and told the user of, which the next one writes over, and only that one; null for another debug
    // adapter
    private @Nullable FolderRevision folderBaseline;

    // The command and the transport of a debug adapter which a project shares (#2588) as the form took them: as the
    // page was loaded, or as the fields took those of an installer, then as the page wrote them; null for another
    // debug adapter
    private @Nullable UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport takenCommandLine;

    // The debug configurations of a debug adapter which a project shares (#2588) as the form took them, with their ids
    // then, which the first write of the folder, as by an installer, makes the names of their files
    private @NotNull List<LaunchConfiguration> takenConfigurations = List.of();

    // The revision of the folder of a debug adapter which a project shares which the values of the folder that the
    // page shows were loaded from, or which the page wrote, and those values, as the store had them: a load of the
    // folder since, as by a pull, gives each field which the page didn't edit its new value, rather than an Apply
    // writing the page over it (syncFolderChanges); null for another debug adapter
    private @Nullable FolderRevision loadedRevision;
    private @Nullable Map<FolderField, Object> loadedFolderValues;
    // True once a load of the folder changed a value which the page edited too, until the next Apply, which writes
    // against the folder as the page had it then, and fails as it changed, which the user is told: the loads which
    // come before that Apply don't move the folder which it writes against, which would write the edit over the
    // change without telling
    private boolean unresolvedConflict;

    // Tells where a debug adapter which a project shares is stored, and which of its values are those of this machine
    // only; null for another debug adapter
    private @Nullable StoredInRow storedInRow;

    public DebugAdapterServerView(@NotNull DebugAdapterServerDefinition debugAdapterServer,
                                  @Nullable DebugAdapterServerView.DebugAdapterServerNameProvider dapDescriptorFactoryNameProvider,
                                  @NotNull Project project) {
        this.project = project;
        this.debugAdapterServer = debugAdapterServer;
        this.debugAdapterServerNameProvider = dapDescriptorFactoryNameProvider;
        isUserDefined = debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition;
        JComponent descriptionPanel = DescriptionPanel.create(debugAdapterServer.getDescription());
        JPanel settingsPanel = createSettings(descriptionPanel, isUserDefined);
        if (!isUserDefined) {
            TitledBorder title = IdeBorderFactory.createTitledBorder(debugAdapterServer.getDisplayName());
            settingsPanel.setBorder(title);
        }
        JPanel wrapper = JBUI.Panels.simplePanel(settingsPanel);
        wrapper.setBorder(JBUI.Borders.emptyLeft(10));
        this.myMainPanel = wrapper;
    }

    /**
     * Returns true if there are some modification in the UI fields and false otherwise.
     *
     * @return true if there are some modification in the UI fields and false otherwise.
     */
    public boolean isModified() {
        String descriptorFactoryId = debugAdapterServer.getId();
        if (isUserDefined) {
            UserDefinedDebugAdapterServerSettings.ItemSettings settings = UserDefinedDebugAdapterStore.of(debugAdapterServer).getItemSettings(descriptorFactoryId);
            if (settings == null) {
                return true;
            }
            return !(isEquals(getDisplayName(), settings.getServerName())
                    && isEquals(this.getCommandLine(), settings.getCommandLine())
                    // The environment of this machine, also of a debug adapter of the project, whose workspace keeps
                    // it (#2815)
                    && Objects.equals(this.getEnvData().getEnvs(), settings.getUserEnvironmentVariables())
                    && this.getEnvData().isPassParentEnvs() == settings.isIncludeSystemEnvironmentVariables()
                    && this.getConnectTimeout() == settings.getConnectTimeout()
                    && isEquals(this.getDebugServerReadyPattern(), settings.getDebugServerReadyPattern())
                    && isEquals(this.getAttachAddress(), settings.getAttachAddress())
                    && isEquals(this.getAttachPort(), settings.getAttachPort())
                    && this.isAttachStartServer() == settings.isAttachStartServer()
                    && this.getTransport().equals(settings.getTransport())
                    // In the order of the tables of the page: a file of a project can list a pattern before a file type
                    && Objects.equals(this.getMappings(), ServerMappingsPanel.inTableOrder(settings.getMappings()))
                    && isEquals(this.getInstallerConfiguration(), settings.getInstallerConfiguration()));
        }
        return false;
    }

    static boolean isEquals(String s1, String s2) {
        // the comparison between null and "" should return true
        s1 = s1 == null ? "" : s1;
        s2 = s2 == null ? "" : s2;
        return Objects.equals(s1, s2);
    }

    /**
     * Update the UI from the registered language server definition + settings.
     */
    public void reset() {
        String debugAdapterServerId = debugAdapterServer.getId();

        if (isUserDefined) {
            // User defined language server
            UserDefinedDebugAdapterServerSettings.ItemSettings settings = UserDefinedDebugAdapterStore.of(debugAdapterServer).getItemSettings(debugAdapterServerId);
            if (settings != null) {
                this.setTransport(settings.getTransport());
                this.setCommandLine(settings.getCommandLine());
                if (debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition) {
                    takenCommandLine = new UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport(
                            settings.getCommandLine(), settings.getTransport());
                }
                this.setServerUrl(settings.getServerUrl());
                this.setEnvData(EnvironmentVariablesData.create(
                        settings.getUserEnvironmentVariables(),
                        settings.isIncludeSystemEnvironmentVariables()));
                this.debugAdapterServerPanel.getDebugServerWaitStrategyPanel()
                        .update(null, settings.getConnectTimeout(), settings.getDebugServerReadyPattern());
                this.setAttachAddress(settings.getAttachAddress());
                this.setAttachPort(settings.getAttachPort());
                this.setAttachStartServer(settings.isAttachStartServer());
                
                mappingPanel.setMappings(settings.getMappings());

                this.setInstallerConfiguration(settings.getInstallerConfiguration());
            }
        } else {
            // A debug adapter that a plugin brings: its mappings from the extension points, which the tab shows read only
            mappingPanel.setMappings(debugAdapterServer.getMappingSettings());
        }
        if (debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // Which the settings of the IDE don't have, or have another debug adapter of its id, which it shadows
            debugAdapterServerPanel.setServer(debugAdapterServer);
            takenConfigurations = copiesOf(projectServer.getLaunchConfigurations());
            // The one of the model which the fields show, not the folder as it is now, which may have changed since
            folderBaseline = projectServer.getRevision();
            recordLoadedFolder(projectServer);
            unresolvedConflict = false;
            updateLocalValuesHint();
        } else {
            debugAdapterServerPanel.setServerId(debugAdapterServerId);
        }
    }

    /**
     * Checks the fields which {@link #apply()} saves, as the settings page does before it applies them.
     *
     * @throws ConfigurationException if the transport can't be used (#2563), or if a debug configuration of a debug
     *                                adapter which a project shares (#2588) isn't a JSON object, which its folder
     *                                can't keep: the settings page then saves nothing.
     */
    public void checkFields() throws ConfigurationException {
        checkTransport();
        if (isProjectAdapter()) {
            // Before the folder is written, which would refuse it: the settings of the IDE keep any text
            var configurations = getLaunchConfigurations();
            var notJsonObject = configurations != null ? DebugAdapterFolderWriter.findNotJsonObject(configurations) : null;
            if (notJsonObject != null) {
                throw new ConfigurationException(DAPBundle.message("dap.project.debug.configuration.not.object",
                        notJsonObject.getName()));
            }
        }
    }

    private void checkTransport() throws ConfigurationException {
        var transportProblem = debugAdapterServerPanel.validateTransport();
        if (transportProblem != null && !transportProblem.warning) {
            // The message of a ValidationInfo is HTML, as ComponentValidator shows it
            throw new ConfigurationException(transportProblem.message).withHtmlMessage();
        }
    }

    /**
     * Update the proper debug adapter server from the UI fields.
     *
     * @throws ConfigurationException if the folder of a debug adapter which the project shares (#2588) can't be
     *                                written, in which case nothing is saved, and the page keeps the edits: the
     *                                Settings dialog stays open on OK, for another Apply. Also if the debug adapter
     *                                was removed or replaced since the page was opened, in which case nothing is
     *                                saved, or while its folder was written, or once it was; or if the command and the
     *                                transport which it takes from a load of the folder or from an installer can't be
     *                                used together, as {@link #checkFields()} says, in which case nothing is saved, and
     *                                the page shows them.
     */
    public void apply() throws ConfigurationException {
        if (debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer
                && !isRegistered(projectServer)) {
            // Removed or replaced since the page was opened: nothing is saved, as the folder which the page would write
            // may be the one of a debug adapter registered in its place, which the page isn't
            throw new ConfigurationException(DAPBundle.message("dap.project.unregistered.apply",
                    projectServer.getDisplayName()));
        }
        if (debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // A load of the folder which the page didn't take yet, as by a pull just now, which it keeps
            syncFolderChanges();
            takeCommandLineOfInstallers(projectServer);
            // As the settings page checked them before the Apply, the command and the transport which these took, as
            // the command of an installer which doesn't take ${port} for a socket on an Auto port: they aren't written
            // then, and the page shows them, for the user to change (#2742)
            checkTransport();
        }
        if (debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition userDefinedServer) {
            var request = new DebugAdapterManager.UpdateDebugAdapterServerRequest(
                    userDefinedServer,
                    getDisplayName(),
                    getServerUrl(),
                    getEnvData().getEnvs(),
                    getEnvData().isPassParentEnvs(),
                    getCommandLine(),
                    getConnectTimeout(),
                    getDebugServerReadyPattern(),
                    getLanguageMappings(),
                    getFileTypeMappings(),
                    getLaunchConfigurations(),
                    getAttachAddress(),
                    getAttachPort(),
                    isAttachStartServer(),
                    getInstallerConfiguration(),
                    getTransport());
            // Update the server definition, and its settings, without firing events
            var serverChangedEvent = userDefinedServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer
                    ? writeProjectServer(projectServer, request)
                    : DebugAdapterManager.getInstance().updateServerDefinition(request, false);
            if (serverChangedEvent != null) {
                // Server definition has changed, fire the event
                DebugAdapterManager.getInstance().handleChangeEvent(serverChangedEvent);
            }
            if (userDefinedServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
                // The debug configurations as its folder has them now, of the ids which the write gave them, which the
                // next apply sends again
                debugAdapterServerPanel.setServer(userDefinedServer);
                takenConfigurations = copiesOf(userDefinedServer.getLaunchConfigurations());
                recordLoadedFolder(projectServer);
                updateLocalValuesHint();
            }
        }
    }

    /**
     * Takes the folder as the command of an installer was written to it since the page took its revision, as by an
     * installer which ran from the Installer tab, once the Command field shows that command
     * ({@code DebugAdapterServerConfigurable#resetCommandLine}): a write of LSP4IJ, rather than a change of the folder
     * which the page doesn't show, which the next Apply would otherwise fail for. A page which doesn't show it would
     * write its own command over it without a word: its Apply fails as the folder changed, which tells the user.
     *
     * @return true if the page took the folder as the installers wrote it.
     */
    private boolean adoptWritesOfInstallers(@NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
        var installed = folderBaseline != null
                ? projectServer.getRevisionWrittenByInstallersOver(folderBaseline)
                : null;
        if (installed != null && Objects.equals(getCommandLine(), projectServer.getCommandLine())) {
            folderBaseline = installed;
            return true;
        }
        return false;
    }

    /**
     * Shows the command and the transport which an installer set since the form took them, if the fields show those
     * which it took still, as before {@code DebugAdapterServerConfigurable#resetCommandLine} shows them: the Apply
     * keeps them, rather than take those of the fields for the user's, and replace the installer's by them, whose
     * write, which comes next, would then write nothing, without a word. A command which the user typed is the user's
     * choice, which the Apply writes.
     */
    private void takeCommandLineOfInstallers(@NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
        var current = projectServer.getCommandLineAndTransport();
        if (takenCommandLine != null && !current.equals(takenCommandLine)
                && isEquals(getCommandLine(), takenCommandLine.commandLine())
                && getTransport().equals(takenCommandLine.transport())) {
            setTransport(current.transport());
            setCommandLine(current.commandLine());
            takenCommandLine = current;
        }
    }

    /**
     * The values of the folder of a debug adapter which a project shares which the page shows, apart from its command
     * and its transport: those which {@link #syncFolderChanges()} gives the new value of the folder where the page
     * didn't edit them. The command and the transport are taken as those of an installer are. The name is the one of
     * the name field of the settings, the name of the folder for a folder without one.
     */
    private enum FolderField {
        NAME, URL, CONNECT_TIMEOUT, DEBUG_SERVER_READY_PATTERN, MAPPINGS, DEBUG_CONFIGURATIONS, ATTACH_ADDRESS, ATTACH_PORT,
        ATTACH_START_SERVER, INSTALLER_CONFIGURATION
    }

    /**
     * The values of a debug configuration, which the form edits in place.
     */
    private record DebugConfigurationValues(@Nullable String id, @Nullable String name, @Nullable String content,
                                            @Nullable DebugMode type) {

        private static @NotNull List<DebugConfigurationValues> of(@Nullable List<LaunchConfiguration> configurations) {
            return configurations == null
                    ? List.of()
                    : configurations.stream()
                    .map(configuration -> new DebugConfigurationValues(configuration.getId(), configuration.getName(),
                            configuration.getContent(), configuration.getType()))
                    .toList();
        }
    }

    /**
     * Records the folder of the given debug adapter as the page has it now, once it was loaded or written: its
     * revision, and its values as the store has them, which those of the page are.
     */
    private void recordLoadedFolder(@NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
        loadedRevision = projectServer.getRevision();
        loadedFolderValues = storedFolderValues();
    }

    /**
     * Takes the values of the folder of a debug adapter which a project shares which a load changed since the page
     * loaded them, or wrote them, as after a pull: a field which the page didn't edit takes the new value, and one
     * which it edited keeps the edit. The next Apply then writes the page against the folder as it is now, so that it
     * keeps what the load changed, unless the page edited a value which the load changed too: it then writes against
     * the folder as the page loaded it, and fails as the folder changed, which the user is told, and the Apply after it
     * writes the edit over the change, as the user chose. The command and the transport are taken where the page shows
     * those which it took, also one which an installer set which stays on this machine; an edit of the command which a
     * load changed too is such a conflict. An edit of the command which the installers wrote over is one too, which
     * the write tells: the page doesn't take their write as the folder it writes against
     * ({@link #adoptWritesOfInstallers}), unless it shows their command.
     */
    @ApiStatus.Internal
    public void syncFolderChanges() {
        if (disposed || !(debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer)
                || loadedRevision == null || loadedFolderValues == null) {
            return;
        }
        FolderRevision revision;
        // Null if the folder wasn't loaded or written since: a command which an installer set which the folder
        // couldn't take, which stays on this machine, changes the command only
        Map<FolderField, Object> current = null;
        UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport currentCommandLine;
        synchronized (projectServer) {
            revision = projectServer.getRevision();
            if (revision != null && !revision.equals(loadedRevision)) {
                current = storedFolderValues();
            }
            currentCommandLine = projectServer.getCommandLineAndTransport();
        }
        // Written by installers only, whose command the page takes as the Command field shows it: their write is one
        // of LSP4IJ, which the Apply writes over (adoptWritesOfInstallers)
        boolean byInstallers = current != null
                && projectServer.getRevisionWrittenByInstallersOver(loadedRevision) != null;
        boolean conflict = false;
        if (current != null) {
            var page = pageFolderValues();
            for (var field : FolderField.values()) {
                Object loaded = loadedFolderValues.get(field);
                Object now = current.get(field);
                if (Objects.equals(now, loaded)) {
                    continue;
                }
                if (Objects.equals(page.get(field), loaded)) {
                    setPageFolderValue(field, current, projectServer);
                } else if (!Objects.equals(page.get(field), now)) {
                    conflict = true;
                }
            }
        }
        if (takenCommandLine != null && !currentCommandLine.equals(takenCommandLine)) {
            if (showsCommandLine(takenCommandLine)) {
                setTransport(currentCommandLine.transport());
                setCommandLine(currentCommandLine.commandLine());
                takenCommandLine = currentCommandLine;
            } else if (current != null && !byInstallers && !showsCommandLine(currentCommandLine)) {
                conflict = true;
            }
        }
        unresolvedConflict |= conflict;
        if (current != null) {
            loadedRevision = revision;
            loadedFolderValues = current;
            if (!unresolvedConflict && !byInstallers) {
                folderBaseline = revision;
            }
        }
        updateLocalValuesHint();
    }

    private boolean showsCommandLine(@NotNull UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport commandLine) {
        return isEquals(getCommandLine(), commandLine.commandLine()) && getTransport().equals(commandLine.transport());
    }

    /**
     * Tells whether the page of a debug adapter which a project shares has edits which aren't applied, compared with its
     * folder as the page loaded it last, rather than with the store, which has nothing of the debug adapter once its
     * folder is gone, as after a pull which deleted it, which the list tells the user of then.
     *
     * @return true if the page has edits; false for another debug adapter.
     */
    @ApiStatus.Internal
    public boolean hasEditsOfItsFolder() {
        if (loadedFolderValues == null) {
            return false;
        }
        var page = pageFolderValues();
        return loadedFolderValues.entrySet().stream()
                .anyMatch(loaded -> !Objects.equals(page.get(loaded.getKey()), loaded.getValue()))
                || takenCommandLine != null && !showsCommandLine(takenCommandLine)
                // The environment of this machine, which its debug adapter keeps, and the folder doesn't have (#2815)
                || debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer
                && !getEnvData().equals(ProjectDebugAdapterStore.environmentOf(projectServer));
    }

    /**
     * Returns the values of the folder which the fields of the page have now.
     */
    private @NotNull Map<FolderField, Object> pageFolderValues() {
        Map<FolderField, Object> values = new EnumMap<>(FolderField.class);
        values.put(FolderField.NAME, normalize(getDisplayName()));
        values.put(FolderField.URL, normalize(getServerUrl()));
        values.put(FolderField.CONNECT_TIMEOUT, getConnectTimeout());
        values.put(FolderField.DEBUG_SERVER_READY_PATTERN, normalize(getDebugServerReadyPattern()));
        values.put(FolderField.MAPPINGS, List.copyOf(getMappings()));
        values.put(FolderField.DEBUG_CONFIGURATIONS, DebugConfigurationValues.of(getLaunchConfigurations()));
        values.put(FolderField.ATTACH_ADDRESS, normalize(getAttachAddress()));
        values.put(FolderField.ATTACH_PORT, normalize(getAttachPort()));
        values.put(FolderField.ATTACH_START_SERVER, isAttachStartServer());
        values.put(FolderField.INSTALLER_CONFIGURATION, normalize(getInstallerConfiguration()));
        return values;
    }

    /**
     * Returns the values of the folder as the store has them, as {@link #reset()} reads them, or null if the store has
     * no debug adapter of its id.
     */
    private @Nullable Map<FolderField, Object> storedFolderValues() {
        var settings = UserDefinedDebugAdapterStore.of(debugAdapterServer).getItemSettings(debugAdapterServer.getId());
        if (settings == null) {
            return null;
        }
        Map<FolderField, Object> values = new EnumMap<>(FolderField.class);
        values.put(FolderField.NAME, normalize(settings.getServerName()));
        values.put(FolderField.URL, normalize(settings.getServerUrl()));
        values.put(FolderField.CONNECT_TIMEOUT, settings.getConnectTimeout());
        values.put(FolderField.DEBUG_SERVER_READY_PATTERN, normalize(settings.getDebugServerReadyPattern()));
        // In the order of the tables of the page, which a file can list otherwise, as a pattern before a file type
        values.put(FolderField.MAPPINGS, ServerMappingsPanel.inTableOrder(settings.getMappings()));
        values.put(FolderField.DEBUG_CONFIGURATIONS, DebugConfigurationValues.of(settings.getLaunchConfigurations()));
        values.put(FolderField.ATTACH_ADDRESS, normalize(settings.getAttachAddress()));
        values.put(FolderField.ATTACH_PORT, normalize(settings.getAttachPort()));
        values.put(FolderField.ATTACH_START_SERVER, settings.isAttachStartServer());
        values.put(FolderField.INSTALLER_CONFIGURATION, normalize(settings.getInstallerConfiguration()));
        return values;
    }

    /**
     * Shows the given value of the folder in its field: the connect timeout and the ready pattern share one, which keeps
     * the value of the other; the debug configurations are those of the debug adapter, which the load gave it.
     */
    @SuppressWarnings("unchecked")
    private void setPageFolderValue(@NotNull FolderField field, @NotNull Map<FolderField, Object> current,
                                    @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
        Object value = current.get(field);
        var waitStrategy = debugAdapterServerPanel.getDebugServerWaitStrategyPanel();
        switch (field) {
            case NAME -> {
                if (debugAdapterServerNameProvider != null) {
                    debugAdapterServerNameProvider.takeDisplayName((String) value);
                }
            }
            case URL -> setServerUrl((String) value);
            case CONNECT_TIMEOUT -> waitStrategy.update(null, (Integer) value, getDebugServerReadyPattern());
            case DEBUG_SERVER_READY_PATTERN -> waitStrategy.update(null, getConnectTimeout(), (String) value);
            case MAPPINGS -> mappingPanel.setMappings((List<ServerMappingSettings>) value);
            case DEBUG_CONFIGURATIONS -> {
                debugAdapterServerPanel.setServer(projectServer);
                takenConfigurations = copiesOf(projectServer.getLaunchConfigurations());
            }
            case ATTACH_ADDRESS -> setAttachAddress((String) value);
            case ATTACH_PORT -> setAttachPort((String) value);
            case ATTACH_START_SERVER -> setAttachStartServer((Boolean) value);
            case INSTALLER_CONFIGURATION -> setInstallerConfiguration((String) value);
        }
    }

    private static @NotNull String normalize(@Nullable String value) {
        return value == null ? "" : value;
    }

    /**
     * Tells which values of a debug adapter which a project shares belong to this machine only, and aren't written to
     * its folder: a command which an installer set here, which the folder doesn't have, as one which needs another
     * transport than the folder's, and its environment, which the workspace of the project keeps (#2815).
     */
    private void updateLocalValuesHint() {
        if (storedInRow == null || !(debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer)) {
            return;
        }
        boolean localCommand;
        synchronized (projectServer) {
            var model = projectServer.getModel();
            localCommand = !isEquals(projectServer.getCommandLine(), model.command())
                    || !projectServer.getTransport().equals(model.transport());
        }
        boolean localEnvironment = !EnvironmentVariablesData.DEFAULT.equals(EnvironmentVariablesData.create(
                projectServer.getUserEnvironmentVariables(), projectServer.isIncludeSystemEnvironmentVariables()));
        storedInRow.update(StoredInRow.localValuesText(localCommand, false, localEnvironment));
    }

    @TestOnly
    public @Nullable StoredInRow getStoredInRow() {
        return storedInRow;
    }

    /**
     * Takes the command and the transport of the debug adapter as those which the fields show, as
     * {@code DebugAdapterServerConfigurable#resetCommandLine} shows those which an installer set: those which another
     * installer sets next replace them at the Apply, unless the user edited them since.
     */
    @ApiStatus.Internal
    public void takeCommandLine() {
        if (debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            takenCommandLine = projectServer.getCommandLineAndTransport();
        }
    }

    /**
     * Returns the given request with the ids which the writes of installers which the page takes gave the debug
     * configurations which the form took, by their order: the first write of a folder makes the names of their files
     * their ids, as in the run configurations which select them, which the ids which the form took would no longer
     * select, and whose files the Apply would delete. A write of an installer changes nothing else of them.
     */
    private @NotNull DebugAdapterManager.UpdateDebugAdapterServerRequest withIdsOfInstallers(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer,
            @NotNull DebugAdapterManager.UpdateDebugAdapterServerRequest request) {
        var configurations = request.launchConfigurations();
        var current = projectServer.getLaunchConfigurations();
        if (configurations == null || current == null || current.size() != takenConfigurations.size()) {
            return request;
        }
        Map<DebugMode, Map<String, String>> ids = new EnumMap<>(DebugMode.class);
        for (int i = 0; i < current.size(); i++) {
            var taken = takenConfigurations.get(i);
            var installed = current.get(i);
            if (taken.getType() != installed.getType() || !Objects.equals(taken.getName(), installed.getName())) {
                return request;
            }
            if (taken.getId() != null && installed.getId() != null) {
                ids.computeIfAbsent(taken.getType(), mode -> new LinkedHashMap<>())
                        .putIfAbsent(taken.getId(), installed.getId());
            }
        }
        var withIds = configurations.stream()
                .map(configuration -> {
                    String id = configuration.getId() != null
                            ? ids.getOrDefault(configuration.getType(), Map.of()).get(configuration.getId())
                            : null;
                    return id == null || id.equals(configuration.getId())
                            ? configuration
                            : new LaunchConfiguration(id, configuration.getName(), configuration.getContent(),
                            configuration.getType());
                })
                .toList();
        return new DebugAdapterManager.UpdateDebugAdapterServerRequest(request.serverDefinition(), request.name(),
                request.url(), request.userEnvironmentVariables(), request.includeSystemEnvironmentVariables(),
                request.commandLine(), request.connectTimeout(), request.debugServerReadyPattern(),
                request.languageMappings(), request.fileTypeMappings(), withIds, request.attachAddress(),
                request.attachPort(), request.attachStartServer(), request.installerConfiguration(),
                request.transport());
    }

    private static @NotNull List<LaunchConfiguration> copiesOf(@Nullable List<LaunchConfiguration> configurations) {
        // Not the debug configurations which the form edits, whose names and texts it may change
        return configurations == null
                ? List.of()
                : configurations.stream()
                .map(configuration -> new LaunchConfiguration(configuration.getId(), configuration.getName(),
                        configuration.getContent(), configuration.getType()))
                .toList();
    }

    /**
     * Writes the given debug adapter, which the project shares (#2588), to its folder, on the event dispatch thread,
     * against the revision of the folder which the form shows.
     *
     * @return the change of the debug adapter, which isn't told yet, or null if nothing changed.
     * @throws ConfigurationException if the folder can't be written, which says why, as the only message of the failure:
     *                                the page keeps the edits, which the folder doesn't have, for another Apply, which
     *                                writes them over a change of the folder which this one failed for; or if the debug
     *                                adapter was removed or replaced meanwhile.
     */
    private @Nullable DebugAdapterServerListener.ChangedEvent writeProjectServer(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer,
            @NotNull DebugAdapterManager.UpdateDebugAdapterServerRequest request) throws ConfigurationException {
        var adapters = ProjectDebugAdapters.getInstance(projectServer.getProject());
        var result = adapters.updateFromPage(projectServer, adoptWritesOfInstallers(projectServer)
                ? withIdsOfInstallers(projectServer, request)
                : request, folderBaseline);
        var failure = result.failure();
        if (result.write() == ProjectDebugAdapters.WriteResult.WRITTEN) {
            // The folder as the page wrote it, which the next Apply writes against: not read again, as a change made
            // since would be taken for one which the page shows
            folderBaseline = result.revision();
            unresolvedConflict = false;
            // As the page asked the debug adapter to take them: those which an installer set during the write, which
            // it keeps, the fields take at the next Apply, if they show these still
            takenCommandLine = new UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport(getCommandLine(),
                    getTransport());
        } else if (failure != null && failure.found() != null) {
            // The user, who is told of the change, applies the page over it next: over that change, and no other, as
            // one made after it fails the next Apply too
            folderBaseline = failure.found();
            unresolvedConflict = false;
        }
        // Each result which isn't WRITTEN fails the Apply, a new one too, which the switch makes this page tell
        return switch (result.write()) {
            case WRITTEN -> result.event();
            case FAILED -> throw new ConfigurationException(failureMessage(projectServer,
                    Objects.requireNonNull(failure)));
            // Removed or replaced while a dialog asked to check out a file: the folder isn't written, as it may be the
            // one of the debug adapter which replaced the one of this page
            case UNREGISTERED -> throw new ConfigurationException(DAPBundle.message(
                    "dap.project.write.unregistered.apply", projectServer.getDisplayName()));
            // Removed or replaced once the folder was written, as by a listener of the write: the debug adapter of this
            // page, which is gone, didn't take it
            case UNREGISTERED_AFTER_WRITE -> throw new ConfigurationException(DAPBundle.message(
                    "dap.project.write.unregistered.written.apply", projectServer.getDisplayName()));
        };
    }

    /**
     * Returns why the folder of the given debug adapter couldn't be written, as the user reads it, with what to do, and
     * the files which the write couldn't put back, which the user checks.
     */
    private static @NotNull String failureMessage(@NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer,
                                                  @NotNull FolderWriteFailure failure) {
        Path folder = projectServer.getFolder();
        String message = switch (failure.kind()) {
            // With what the VCS said, or which directory can't be created
            case READ_ONLY -> DAPBundle.message("dap.project.write.failed.apply", folder,
                    projectServer.getDisplayName(), failure.detail());
            // A rename, which only a removal tells apart (Move to IDE), changed the folder for a write
            case CHANGED, RENAMED -> DAPBundle.message("dap.project.write.changed.apply", folder);
            case DELETED -> DAPBundle.message("dap.project.write.deleted.apply", folder);
            // Which the VFS reads, and the next Apply, in a moment, writes
            case REFRESHING -> DAPBundle.message("dap.project.write.refreshing.apply", folder, failure.detail());
            case UNSAVED -> DAPBundle.message("dap.project.write.unsaved.apply", failure.detail());
            case OTHER -> DAPBundle.message("dap.project.write.error.apply", folder, failure.detail());
        };
        return failure.notPutBack().isEmpty()
                ? message
                : FolderWriteFailure.asSentence(message) + " " + DAPBundle.message("dap.project.write.notPutBack",
                String.join(", ", failure.notPutBack()), folder);
    }

    /**
     * Returns true if the given debug adapter, which a project shares in its folder (#2588), is still the one which the
     * project has registered for its id: not once it was removed, or replaced by another one of its id.
     */
    private static boolean isRegistered(@NotNull ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
        return ProjectDebugAdapters.getInstance(projectServer.getProject())
                .getDebugAdapterServer(projectServer.getId()) == projectServer;
    }

    private boolean isProjectAdapter() {
        return debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition;
    }

    private String getDisplayName() {
        return debugAdapterServerNameProvider != null ? debugAdapterServerNameProvider.getDisplayName() : debugAdapterServer.getDisplayName();
    }

    private JPanel createSettings(JComponent description, boolean launchingServerDefinition) {
        FormPanelBuilder builder = new FormPanelBuilder()
                .setFormLeftIndent(10);
        if (debugAdapterServer instanceof ProjectUserDefinedDebugAdapterServerDefinition projectServer) {
            // Above the tabs: where it is stored
            storedInRow = new StoredInRow(project, projectServer::getFolder);
            builder.addComponent(storedInRow.getComponent());
        }
        if (debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition userDefined
                && userDefined.getTemplateId() != null) {
            // Above the tabs, as it compares the values of several of them
            compareWithTemplateLink = TemplateComparison.createLink(userDefined.getTemplateId(), findTemplate(),
                    DAPBundle.message("dap.settings.compare.with.template.tooltip"), this::compareWithTemplate);
            JPanel row = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
            row.add(compareWithTemplateLink);
            builder.addComponent(row);
        }
        this.debugAdapterServerPanel = new DebugAdapterServerPanel(builder,
                description,
                launchingServerDefinition ? DebugAdapterServerPanel.EditionMode.EDIT_USER_DEFINED :
                        DebugAdapterServerPanel.EditionMode.EDIT_EXTENSION, project);
        this.mappingPanel = debugAdapterServerPanel.getMappingsPanel();
        debugAdapterServerPanel.setInstalledDebugAdapter(debugAdapterServer.getId());
        if (debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition def) {
            debugAdapterServerPanel.setCommandLineUpdater(new UICommandLineUpdater(def));
            debugAdapterServerPanel.addTransportValidationListener(this::updateTransportValidation);
        }
        return builder.getPanel();
    }

    /**
     * Shows the problem of the transport, an error or a warning, on its field through {@link ComponentValidator}, and
     * clears the one which no longer applies (#2563).
     */
    private void updateTransportValidation() {
        ValidationInfo problem = debugAdapterServerPanel.validateTransport();
        JComponent component = problem != null ? problem.component : null;
        if (transportProblemComponent != null && transportProblemComponent != component) {
            ComponentValidator.getInstance(transportProblemComponent).ifPresent(validator -> validator.updateInfo(null));
        }
        if (component != null) {
            ComponentValidator.getInstance(component)
                    .orElseGet(() -> new ComponentValidator(this).installOn(component))
                    .updateInfo(problem);
        }
        transportProblemComponent = component;
    }


    /**
     * Returns the template which the user-defined debug adapter was created from.
     *
     * @return the template, or null for a debug adapter created without a template, or from one which LSP4IJ doesn't
     * have.
     */
    private @Nullable DAPTemplate findTemplate() {
        String templateId = debugAdapterServer instanceof UserDefinedDebugAdapterServerDefinition userDefined
                ? userDefined.getTemplateId()
                : null;
        return templateId != null ? DAPTemplateManager.getInstance().findTemplateById(templateId) : null;
    }

    /**
     * Shows the values of the debug adapter, as the page has them, against those of its template, in the diff viewer.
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
     * the debug adapter which differs from its template. The diff viewer edits the installer through its editor on the
     * page: what the user takes over changes the page, which Apply saves. The mappings, which tables edit, and the debug
     * configurations, which the page shows but doesn't keep changes of, are shown read only, each debug configuration
     * by the name of its file in the template.
     *
     * @param template the template which the debug adapter was created from.
     * @return the diff requests of the parts which differ.
     */
    @VisibleForTesting
    @NotNull List<SimpleDiffRequest> createTemplateDiffRequests(@NotNull DAPTemplate template) {
        List<TemplateComparison.Part> parts = new ArrayList<>();
        parts.add(TemplateComparison.Part.readOnly(project,
                LanguageServerBundle.message("template.compare.part.mappings"),
                ServerMappingSettings.toTemplateJson(template.getAllMappings()),
                ServerMappingSettings.toTemplateJson(getMappings())));
        Map<String, LaunchConfiguration> templateConfigurations = byId(template.getLaunchConfigurations());
        Map<String, LaunchConfiguration> serverConfigurations = byId(getLaunchConfigurations());
        Set<String> ids = new LinkedHashSet<>(templateConfigurations.keySet());
        ids.addAll(serverConfigurations.keySet());
        for (String id : ids) {
            var templateConfiguration = templateConfigurations.get(id);
            var serverConfiguration = serverConfigurations.get(id);
            String name = (templateConfiguration != null ? templateConfiguration : serverConfiguration).getName();
            parts.add(TemplateComparison.Part.readOnly(project,
                    DAPBundle.message("dap.settings.compare.with.template.debugConfiguration", name, id),
                    templateConfiguration != null ? templateConfiguration.getContent() : null,
                    serverConfiguration != null ? serverConfiguration.getContent() : null));
        }
        var installer = debugAdapterServerPanel.getInstallerConfigurationWidget();
        if (installer != null) {
            parts.add(TemplateComparison.Part.edited(project,
                    LanguageServerBundle.message("template.compare.part.installer"),
                    template.getInstallerConfiguration(), installer));
        }
        return TemplateComparison.createRequests(project, template, getDisplayName(),
                DAPBundle.message("dap.settings.compare.with.template.server", getDisplayName()), parts);
    }

    /**
     * Returns the given debug configurations by their ids, in their order.
     */
    private static @NotNull Map<String, LaunchConfiguration> byId(@Nullable List<LaunchConfiguration> configurations) {
        Map<String, LaunchConfiguration> byId = new LinkedHashMap<>();
        if (configurations != null) {
            configurations.forEach(configuration ->
                    byId.putIfAbsent(Objects.requireNonNullElse(configuration.getId(), ""), configuration));
        }
        return byId;
    }

    public void setEnvData(@Nullable EnvironmentVariablesData envData) {
        debugAdapterServerPanel.setEnvData(envData);
    }

    public @NotNull EnvironmentVariablesData getEnvData() {
        return debugAdapterServerPanel.getEnvData();
    }

    public JComponent getComponent() {
        return myMainPanel;
    }

    public String getCommandLine() {
        return debugAdapterServerPanel.getCommandLine();
    }

    public void setCommandLine(String commandLine) {
        debugAdapterServerPanel.setCommandLine(commandLine);
    }

    public String getServerUrl() {
        return debugAdapterServerPanel.getServerUrl();
    }

    /**
     * Returns how LSP4IJ talks to the debug adapter, as the Server tab shows it (#2563).
     *
     * @return the transport.
     */
    public @NotNull UserDefinedTransport getTransport() {
        return debugAdapterServerPanel.getTransport();
    }

    public void setTransport(@NotNull UserDefinedTransport transport) {
        debugAdapterServerPanel.setTransport(transport);
    }

    /**
     * Returns the problem of the transport, an error or a warning, as the Server tab shows it, or null.
     *
     * @return the problem of the transport, or null.
     */
    public @Nullable ValidationInfo validateTransport() {
        return debugAdapterServerPanel.validateTransport();
    }

    public void setServerUrl(String serverUrl) {
        debugAdapterServerPanel.setServerUrl(serverUrl);
    }

    public int getConnectTimeout() {
        return debugAdapterServerPanel.getDebugServerWaitStrategyPanel().getConnectTimeout();
    }

    public String getDebugServerReadyPattern() {
        return debugAdapterServerPanel.getDebugServerWaitStrategyPanel().getTrace();
    }

    public String getAttachAddress() {
        return debugAdapterServerPanel.getAttachAddress();
    }

    public void setAttachAddress(String attachAddress) {
        debugAdapterServerPanel.setAttachAddress(attachAddress);
    }

    public String getAttachPort() {
        return debugAdapterServerPanel.getAttachPort();
    }

    public void setAttachPort(String attachPort) {
        debugAdapterServerPanel.setAttachPort(attachPort);
    }

    public boolean isAttachStartServer() {
        return debugAdapterServerPanel.isAttachStartServer();
    }

    public void setAttachStartServer(boolean attachStartServer) {
        debugAdapterServerPanel.setAttachStartServer(attachStartServer);
    }
    
    public ServerTrace getServerTrace() {
        return (ServerTrace) debugAdapterServerPanel.getServerTraceComboBox().getSelectedItem();
    }

    public void setServerTrace(ServerTrace serverTrace) {
        debugAdapterServerPanel.getServerTraceComboBox().setSelectedItem(serverTrace);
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

    public List<ServerMappingSettings> getLanguageMappings() {
        return mappingPanel.getLanguageMappings();
    }

    public List<ServerMappingSettings> getFileTypeMappings() {
        return Streams.concat(mappingPanel.getFileTypeMappings().stream(),
                        mappingPanel.getFileNamePatternMappings().stream())
                .toList();
    }

    public List<ServerMappingSettings> getMappings() {
        return Streams.concat(mappingPanel.getLanguageMappings().stream(),
                        mappingPanel.getFileTypeMappings().stream(),
                        mappingPanel.getFileNamePatternMappings().stream())
                .toList();
    }


    public String getInstallerConfiguration() {
        return debugAdapterServerPanel.getInstallerConfiguration();
    }

    public void setInstallerConfiguration(String installerConfiguration) {
        debugAdapterServerPanel.setInstallerConfiguration(installerConfiguration);
    }

    @Override
    public void dispose() {
        disposed = true;
        debugAdapterServerPanel.dispose();
    }

    public @Nullable List<LaunchConfiguration> getLaunchConfigurations() {
        return debugAdapterServerPanel.getLaunchConfigurations();
    }

}
