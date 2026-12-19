/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.google.gson.JsonParseException;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.*;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.configurations.options.AttachConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.EnvironmentVariablesDataConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.WorkingDirectoryConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;

/**
 * Default Debug Adapter Protocol (DAP) run configuration. It refers to a debug adapter of the settings, or of a plugin,
 * and uses its current settings for what it doesn't set itself (see {@link DAPRunConfigurationOptions}).
 */
public class DAPRunConfiguration extends DAPRunConfigurationBase<DAPRunConfigurationOptions> implements FileOptionConfigurable, WorkingDirectoryConfigurable, AttachConfigurable, EnvironmentVariablesDataConfigurable, DebuggableFile {

    public static final String DEBUG_ADAPTER_CONFIGURATION = "Debug Adapter Configuration";

    private @NotNull EnvironmentVariablesData envData = EnvironmentVariablesData.DEFAULT;

    protected DAPRunConfiguration(@NotNull Project project,
                                  @NotNull ConfigurationFactory factory,
                                  @NotNull String name) {
        super(project, factory, name);
        // A new run configuration, whose own values override those of its debug adapter. Stored options are read into
        // new ones, without it if an older LSP4IJ stored them
        getOptions().setRefersToDebugAdapter();
    }

    @NotNull
    @Override
    protected DAPRunConfigurationOptions getOptions() {
        var options = (DAPRunConfigurationOptions) super.getOptions();
        // The platform replaces the options as it reads the stored ones, and as it clones the run configuration: those
        // in use get the project, whose workspace keeps the debug adapter which the user chose in this IDE (#2587)
        options.attachProject(getProject());
        return options;
    }

    // Server settings

    public String getServerId() {
        return getOptions().getServerId();
    }

    public void setServerId(String serverId) {
        getOptions().setServerId(serverId);
    }

    /**
     * Makes the run configuration refer to the given debug adapter, as one created from a file does: by its id, with
     * its name, which names it if it is removed later, and which isn't an own value of its name (#2556), and with the
     * id of its template, which finds it in another IDE (#2587).
     *
     * @param debugAdapter the debug adapter.
     */
    @ApiStatus.Internal
    public void referTo(@NotNull DebugAdapterServerDefinition debugAdapter) {
        setServerId(debugAdapter.getId());
        getOptions().rememberDebugAdapter(debugAdapter);
        // Made by this LSP4IJ, also from a template which an older one stored as a copy
        getOptions().setRefersToDebugAdapter();
    }

    /**
     * Returns the name of the debug adapter: the run configuration's own one, if it has one, and otherwise the one of
     * its debug adapter.
     *
     * @return the name of the debug adapter, or an empty string if there is none.
     * @deprecated since 0.31.0, the name belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getServerName() {
        return getOptions().resolveServerName();
    }

    public void setServerName(String serverName) {
        getOptions().setServerName(serverName);
    }

    /**
     * Returns the URL of the debug adapter: the run configuration's own one, if it has one, and otherwise the one of
     * its user-defined debug adapter.
     *
     * @return the URL of the debug adapter, or an empty string if there is none.
     * @deprecated since 0.31.0, the URL belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getServerUrl() {
        return getOptions().resolveServerUrl();
    }

    public void setServerUrl(String serverUrl) {
        getOptions().setServerUrl(serverUrl);
    }

    /**
     * Returns the command which starts the debug adapter: the run configuration's own one, if it has one, and otherwise
     * the one of its user-defined debug adapter.
     *
     * @return the command which starts the debug adapter, or an empty string if there is none.
     * @deprecated since 0.31.0, the command belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getCommand() {
        // As the run starts it: through the options, whose getCommand() a plugin may override
        return getOptions().getRunCommand();
    }

    /**
     * Sets the run configuration's own command, which overrides the one of its debug adapter. A blank command refers to
     * the one of the debug adapter again.
     *
     * @param command the command which starts the debug adapter.
     */
    public void setCommand(String command) {
        getOptions().setCommand(command);
    }

    /**
     * Returns the environment variables of the process of the debug adapter: the run configuration's own ones, if it
     * has some, and otherwise those of its user-defined debug adapter.
     *
     * @return the environment variables of the process of the debug adapter.
     * @deprecated since 0.31.0, the environment variables belong to the debug adapter which the run configuration
     * refers to ({@link #getServerId()}): a run configuration has its own ones only to override them.
     */
    @Override
    @Deprecated(since = "0.31.0")
    public @NotNull EnvironmentVariablesData getEnvData() {
        return resolveEnvData();
    }

    /**
     * Sets the run configuration's own environment variables, which override those of its debug adapter.
     * {@link EnvironmentVariablesData#DEFAULT} refers to those of the debug adapter again.
     *
     * @param envData the environment variables of the process of the debug adapter.
     */
    @Override
    public void setEnvData(@NotNull EnvironmentVariablesData envData) {
        this.envData = envData;
    }

    /**
     * Returns the environment variables of the process of the debug adapter: the run configuration's own ones if it has
     * some, and otherwise the variables of its user-defined debug adapter, and whether it gets those of the IDE too,
     * also for a copy which an older LSP4IJ stored ({@link DAPRunConfigurationOptions#isCopyOfDebugAdapter()}).
     *
     * @return the environment variables of the process of the debug adapter.
     */
    @ApiStatus.Internal
    public @NotNull EnvironmentVariablesData resolveEnvData() {
        if (!EnvironmentVariablesData.DEFAULT.equals(envData)) {
            return envData;
        }
        // Those of the debug adapter for a copy too: Debug from a file in an older LSP4IJ copied the debug adapter into
        // the run configuration, but not its environment variables, so that a copy most likely has none only because
        // they weren't copied
        if (getOptions().getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server) {
            return EnvironmentVariablesData.create(server.getUserEnvironmentVariables(),
                    server.isIncludeSystemEnvironmentVariables());
        }
        return envData;
    }

    /**
     * Returns the run configuration's own environment variables, as they are stored.
     *
     * @return the own environment variables, or {@link EnvironmentVariablesData#DEFAULT} if it has none.
     */
    @ApiStatus.Internal
    public @NotNull EnvironmentVariablesData getOwnEnvData() {
        return envData;
    }

    /**
     * Returns the settings of the debug adapter which the run configuration overrides with its own values.
     *
     * @return the settings of the debug adapter which the run configuration overrides.
     */
    @ApiStatus.Internal
    public @NotNull EnumSet<DebugAdapterField> getOwnDebugAdapterFields() {
        EnumSet<DebugAdapterField> fields = getOptions().getOwnDebugAdapterFields();
        if (!EnvironmentVariablesData.DEFAULT.equals(envData)) {
            fields.add(DebugAdapterField.ENVIRONMENT_VARIABLES);
        }
        return fields;
    }

    /**
     * Removes the run configuration's own values of the settings of the debug adapter: it then uses those of its debug
     * adapter, once it is marked as one which refers to it
     * ({@link DAPRunConfigurationOptions#setRefersToDebugAdapter()}), which a copy that an older LSP4IJ stored isn't
     * until the change which clears them is complete. Marking it keeps the debug configuration of its debug mode only,
     * as a run configuration which refers to its debug adapter stores it (#2559).
     */
    @ApiStatus.Internal
    public void clearOwnDebugAdapterFields() {
        getOptions().clearOwnDebugAdapterFields();
        envData = EnvironmentVariablesData.DEFAULT;
    }

    /**
     * Retrieves the current strategy used to wait for the debug server: the run configuration's own one, if it has
     * one, and otherwise the one of its user-defined debug adapter.
     *
     * @return the current {@link DebugServerWaitStrategy} instance.
     * @deprecated since 0.31.0, how to wait for the debug server belongs to the debug adapter which the run
     * configuration refers to ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public DebugServerWaitStrategy getDebugServerWaitStrategy() {
        return getOptions().resolveDebugServerWait().strategy();
    }

    /**
     * Set the current strategy used to wait for the debug server.
     */
    public void setDebugServerWaitStrategy(DebugServerWaitStrategy debugServerWaitStrategy) {
        getOptions().setDebugServerWaitStrategy(debugServerWaitStrategy);
    }

    /**
     * Returns the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise: the run
     * configuration's own one, if it has one, and otherwise the one of its user-defined debug adapter.
     *
     * @return the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise.
     * @deprecated since 0.31.0, how to wait for the debug server belongs to the debug adapter which the run
     * configuration refers to ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public int getConnectTimeout() {
        return getOptions().resolveDebugServerWait().connectTimeout();
    }

    /**
     * Set the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise.
     *
     * @param connectTimeout the timeout.
     */
    public void setConnectTimeout(int connectTimeout) {
        getOptions().setConnectTimeout(connectTimeout);
    }

    /**
     * Returns the pattern of the trace which says that the debug server is ready: the run configuration's own one, if
     * it has one, and otherwise the one of its user-defined debug adapter.
     *
     * @return the debug server ready pattern, or an empty string if there is none.
     * @deprecated since 0.31.0, how to wait for the debug server belongs to the debug adapter which the run
     * configuration refers to ({@link #getServerId()}): a run configuration has its own one only to override it.
     */
    @Deprecated(since = "0.31.0")
    public String getDebugServerReadyPattern() {
        return getOptions().resolveDebugServerWait().readyPattern();
    }

    public void setDebugServerReadyPattern(String debugServerReadyPattern) {
        getOptions().setDebugServerReadyPattern(debugServerReadyPattern);
    }

    /**
     * Returns the address which an attach connects to: the run configuration's own one if it has one, and otherwise the
     * one of the attach of its user-defined debug adapter.
     *
     * @return the attach address, or an empty string if there is none.
     * @implNote Since 0.31.0, it gives the one of the debug adapter when the run configuration has none of its own:
     * setting what it gives back with {@link #setAttachAddress(String)} would make it its own one, which a later change
     * of the debug adapter doesn't reach.
     */
    @Override
    public @Nullable String getAttachAddress() {
        return getOptions().resolveAttachAddress();
    }

    @Override
    public void setAttachAddress(@Nullable String attachAddress) {
        getOptions().setAttachAddress(attachAddress);
    }

    /**
     * Returns the port which an attach connects to: the run configuration's own one if it has one, and otherwise the
     * one of the attach of its user-defined debug adapter.
     *
     * @return the attach port, or an empty string if there is none.
     * @implNote Since 0.31.0, it gives the one of the debug adapter when the run configuration has none of its own:
     * setting what it gives back with {@link #setAttachPort(String)} would make it its own one, which a later change of
     * the debug adapter doesn't reach.
     */
    @Override
    public @Nullable String getAttachPort() {
        return getOptions().resolveAttachPort();
    }

    @Override
    public void setAttachPort(@Nullable String attachPort) {
        getOptions().setAttachPort(attachPort);
    }

    @Override
    public boolean isAttachStartServer() {
        return getOptions().isAttachStartServer();
    }

    @Override
    public void setAttachStartServer(boolean attachStartServer) {
        getOptions().setAttachStartServer(attachStartServer);
    }

    public ServerTrace getServerTrace() {
        return getOptions().getServerTrace();
    }

    public void setServerTrace(ServerTrace serverTrace) {
        getOptions().setServerTrace(serverTrace);
    }

    // Mappings settings

    /**
     * Returns the mappings of the files which the debug adapter debugs: the run configuration's own ones, if it has
     * some, and otherwise the ones of its debug adapter.
     *
     * @return the run configuration's own mappings as they are stored, which a change changes as before 0.31.0, also
     * when there are none and its debug adapter has none either, or else copies of those of its debug adapter, which
     * can't be changed.
     * @deprecated since 0.31.0, the mappings belong to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}): a run configuration has its own ones only to override them.
     */
    @NotNull
    @Deprecated(since = "0.31.0")
    public List<ServerMappingSettings> getServerMappings() {
        return getOptions().getServerMappings();
    }

    public void setServerMappings(@NotNull List<ServerMappingSettings> serverMappings) {
        getOptions().setServerMappings(serverMappings);
    }

    // Configuration settings

    @Override
    public @Nullable String getWorkingDirectory() {
        return getOptions().getWorkingDirectory();
    }

    @Override
    public void setWorkingDirectory(@Nullable String workingDirectory) {
        getOptions().setWorkingDirectory(workingDirectory);
    }

    @Override
    public @Nullable String getFile() {
        return getOptions().getFile();
    }

    @Override
    public void setFile(@Nullable String file) {
        getOptions().setFile(file);
    }

    /**
     * Returns the file to run with: {@link #getFile()} with a leading {@code ~} expanded, and a relative path resolved
     * against the working directory when one is set, and otherwise against the project's directory, see
     * {@link DAPRunConfigurationOptions#getResolvedFile(Project)}.
     *
     * @return the file to run with, or null or blank if none is set.
     */
    public @Nullable String getResolvedFile() {
        return getOptions().getResolvedFile(getProject());
    }

    public DebugMode getDebugMode() {
        return getOptions().getDebugMode();
    }

    public void setDebugMode(DebugMode debugMode) {
        getOptions().setDebugMode(debugMode);
    }

    /**
     * Returns the id of the debug configuration of its debug adapter which the run configuration refers to, of its
     * debug mode, see {@link DAPRunConfigurationOptions#getDebugConfigurationId()}.
     *
     * @return the id, or an empty string for the first debug configuration of the debug mode.
     */
    public @NotNull String getDebugConfigurationId() {
        return getOptions().getDebugConfigurationId();
    }

    /**
     * Sets the id of the debug configuration of its debug adapter which the run configuration refers to, of its debug
     * mode, see {@link DAPRunConfigurationOptions#setDebugConfigurationId(String)}: set the debug mode first.
     *
     * @param debugConfigurationId the id, or a blank one for the first debug configuration of the debug mode.
     */
    public void setDebugConfigurationId(@Nullable String debugConfigurationId) {
        getOptions().setDebugConfigurationId(debugConfigurationId);
    }

    /**
     * Makes the run configuration, if it uses the given debug adapter, refer to the new ids of its debug
     * configurations, which the folder of a debug adapter of a project gives them as it writes them (#2588).
     *
     * @param debugAdapter     the debug adapter.
     * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
     */
    @ApiStatus.Internal
    public void renameDebugConfigurationIds(@NotNull DebugAdapterServerDefinition debugAdapter,
                                            @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        var options = getOptions();
        if (options.getDebugAdapterServer() == debugAdapter) {
            options.renameDebugConfigurationIds(configurationIds);
        }
    }

    /**
     * Returns the renames of the given ones which {@link #renameDebugConfigurationIds} would make now, if the run
     * configuration uses the given debug adapter: those of the debug configurations which it refers to (#2588).
     *
     * @param debugAdapter     the debug adapter.
     * @param configurationIds the new id of each debug configuration, by its debug mode and its old id.
     * @return the new id of each debug configuration which the run configuration refers to and which is renamed, by
     * its debug mode and its old id, or none if it uses another debug adapter.
     */
    @ApiStatus.Internal
    public @NotNull Map<DebugMode, Map<String, String>> getRenamesOfDebugConfigurationIds(
            @NotNull DebugAdapterServerDefinition debugAdapter,
            @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
        var options = getOptions();
        return options.getDebugAdapterServer() == debugAdapter
                ? options.renamesOfDebugConfigurationIds(configurationIds)
                : Map.of();
    }

    /**
     * Returns the DAP parameters (JSON) which the run sends, of the debug mode, see
     * {@link DAPRunConfigurationOptions#getDapParameters()}.
     *
     * @return the DAP parameters, or an empty string if the debug configuration isn't found.
     * @implNote It gives those of the debug configuration when the run configuration has none of its own: setting what
     * it gives back with {@link #setDapParameters(String)} would make them its own copy, which a later change of the
     * debug configuration doesn't reach.
     */
    public String getDapParameters() {
        return getOptions().getDapParameters();
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of its debug mode, see
     * {@link DAPRunConfigurationOptions#setDapParameters(String)}: set the debug mode first.
     *
     * @param dapParameters the DAP parameters, or a blank value for none.
     */
    public void setDapParameters(@Nullable String dapParameters) {
        getOptions().setDapParameters(dapParameters);
    }

    /**
     * Returns the id of the launch configuration which the run configuration stores, see
     * {@link DAPRunConfigurationOptions#getLaunchConfigurationId()}: the one which it refers to in the Launch debug
     * mode, and in the Attach debug mode the one which it stores too, which the run doesn't use.
     *
     * @return the stored id, or an empty string if it stores none: in the Launch debug mode, for the first launch
     * configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #getDebugMode()} and {@link #getDebugConfigurationId()}.
     */
    @Deprecated(since = "0.31.0")
    public String getLaunchConfigurationId() {
        // Through the getter of the options, which those of a plugin may override
        return getOptions().getLaunchConfigurationId();
    }

    /**
     * Sets the id of the launch configuration which the run configuration refers to in the Launch debug mode, see
     * {@link DAPRunConfigurationOptions#setLaunchConfigurationId(String)}.
     *
     * @param launchConfigurationId the id, or a blank one for the first launch configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDebugConfigurationId(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setLaunchConfigurationId(String launchConfigurationId) {
        getOptions().setLaunchConfigurationId(launchConfigurationId);
    }

    /**
     * Returns the DAP parameters (JSON) of a launch, see {@link DAPRunConfigurationOptions#getLaunchConfiguration()}.
     *
     * @return the DAP parameters of a launch, or an empty string if the launch configuration isn't found.
     * @implNote Since 0.31.0, it gives those of the debug configuration when the run configuration has none of its
     * own: setting what it gives back with {@link #setLaunchConfiguration(String)} would make them its own copy, which
     * a later change of the debug configuration doesn't reach.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #getDapParameters()}.
     */
    @Deprecated(since = "0.31.0")
    public String getLaunchConfiguration() {
        return getOptions().resolveLaunchConfiguration();
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of a launch, see
     * {@link DAPRunConfigurationOptions#setLaunchConfiguration(String)}.
     *
     * @param launchConfiguration the DAP parameters of a launch.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDapParameters(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setLaunchConfiguration(String launchConfiguration) {
        getOptions().setLaunchConfiguration(launchConfiguration);
    }

    /**
     * Returns the id of the attach configuration which the run configuration stores, see
     * {@link DAPRunConfigurationOptions#getAttachConfigurationId()}: the one which it refers to in the Attach debug
     * mode, and in the Launch debug mode the one which it stores too, which the run doesn't use.
     *
     * @return the stored id, or an empty string if it stores none: in the Attach debug mode, for the first attach
     * configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #getDebugMode()} and {@link #getDebugConfigurationId()}.
     */
    @Deprecated(since = "0.31.0")
    public String getAttachConfigurationId() {
        // Through the getter of the options, which those of a plugin may override
        return getOptions().getAttachConfigurationId();
    }

    /**
     * Sets the id of the attach configuration which the run configuration refers to in the Attach debug mode, see
     * {@link DAPRunConfigurationOptions#setAttachConfigurationId(String)}.
     *
     * @param attachConfigurationId the id, or a blank one for the first attach configuration.
     * @deprecated since 0.31.0, a run configuration stores the debug configuration of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDebugConfigurationId(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setAttachConfigurationId(String attachConfigurationId) {
        getOptions().setAttachConfigurationId(attachConfigurationId);
    }

    /**
     * Returns the DAP parameters (JSON) of an attach, see {@link DAPRunConfigurationOptions#getAttachConfiguration()}.
     *
     * @return the DAP parameters of an attach, or an empty string if the attach configuration isn't found.
     * @implNote Since 0.31.0, it gives those of the debug configuration when the run configuration has none of its
     * own: setting what it gives back with {@link #setAttachConfiguration(String)} would make them its own copy, which
     * a later change of the debug configuration doesn't reach.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #getDapParameters()}.
     */
    @Deprecated(since = "0.31.0")
    public String getAttachConfiguration() {
        return getOptions().resolveAttachConfiguration();
    }

    /**
     * Sets the run configuration's own DAP parameters (JSON) of an attach, see
     * {@link DAPRunConfigurationOptions#setAttachConfiguration(String)}.
     *
     * @param attachConfiguration the DAP parameters of an attach.
     * @deprecated since 0.31.0, a run configuration has the DAP parameters of its debug mode only (#2559): use
     * {@link #setDebugMode(DebugMode)} and then {@link #setDapParameters(String)}.
     */
    @Deprecated(since = "0.31.0")
    public void setAttachConfiguration(String attachConfiguration) {
        getOptions().setAttachConfiguration(attachConfiguration);
    }

    /**
     * Returns the installer (JSON) of the debug adapter: the run configuration's own one, if it has one, and otherwise
     * the one of its user-defined debug adapter. A run doesn't run it as it starts, the installer of its debug adapter
     * does: only the Installer tab of a debug session whose debug adapter isn't user-defined shows it.
     *
     * @return the installer, or an empty string if there is none.
     * @deprecated since 0.31.0, the installer belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}), and the run configuration's own one will be removed (#2565).
     */
    @Deprecated(since = "0.31.0", forRemoval = true)
    public String getInstallerConfiguration() {
        return getOptions().resolveInstallerConfiguration();
    }

    /**
     * Sets the run configuration's own installer (JSON). A run doesn't run it as it starts, the installer of its debug
     * adapter does: only the Installer tab of a debug session whose debug adapter isn't user-defined shows it.
     *
     * @param installerConfiguration the installer.
     * @deprecated since 0.31.0, the installer belongs to the debug adapter which the run configuration refers to
     * ({@link #getServerId()}), and the run configuration's own one will be removed (#2565).
     */
    @Deprecated(since = "0.31.0", forRemoval = true)
    public void setInstallerConfiguration(String installerConfiguration) {
        getOptions().setOwnInstallerConfiguration(installerConfiguration);
    }

    /**
     * Returns the editor of this run configuration: the platform's fragmented editor (#2557), unless the factory of its
     * debug adapter gives an editor of its own, by overriding
     * {@link DebugAdapterDescriptorFactory#getConfigurationEditor(Project)}, which may be {@link DAPSettingsEditor}
     * itself. The run configuration decides, as the fragmented editor needs it, which that method doesn't get.
     *
     * @return the editor of this run configuration.
     */
    @NotNull
    @Override
    public SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
        var serverFactory = getServerFactory();
        return serverFactory != null && hasEditorOfItsOwn(serverFactory) ?
                serverFactory.getConfigurationEditor(getProject()) :
                new DAPFragmentedSettingsEditor(this);
    }

    /**
     * Returns true if the given factory gives an editor of its own: its class, or one between it and
     * {@link DebugAdapterDescriptorFactory}, overrides {@link DebugAdapterDescriptorFactory#getConfigurationEditor},
     * whose default gives {@link DAPSettingsEditor}, which the fragmented editor replaces (#2557).
     *
     * @param factory the factory of the debug adapter.
     * @return true if the factory gives an editor of its own.
     */
    static boolean hasEditorOfItsOwn(@NotNull DebugAdapterDescriptorFactory factory) {
        try {
            return factory.getClass().getMethod("getConfigurationEditor", Project.class).getDeclaringClass()
                    != DebugAdapterDescriptorFactory.class;
        } catch (NoSuchMethodException e) {
            // DebugAdapterDescriptorFactory declares it, public, so that every factory has it
            throw new IllegalStateException(e);
        }
    }

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
        return getOptions().isDebuggableFile(file, project);
    }

    @Override
    public void checkConfiguration() throws RuntimeConfigurationException {
        // The errors, with which the run doesn't start, before the warnings
        checkDebugAdapter();
        checkDebugConfiguration();
        checkAttachPort();
        checkDebugAdapterFound();
        checkDebugAdapterCommand();
        checkWorkingDirectory();
        checkFile();
    }

    /**
     * Reports a run configuration which has no debug adapter to start, as an error: it refers to none, or to one which
     * isn't found, as one which was removed from the settings, and has no command either, of its own or from the
     * options of a plugin, which may override {@link DAPRunConfigurationOptions#getCommand()}. Without a debug adapter,
     * an attach which starts none needs neither: it connects to a debug server which runs, as one which an older LSP4IJ
     * stored without a debug adapter does.
     *
     * @throws RuntimeConfigurationError if the run configuration has no debug adapter and no command.
     */
    private void checkDebugAdapter() throws RuntimeConfigurationError {
        // The command which the run starts, as the options of a plugin may give it
        if (getDebugAdapterServer() != null || StringUtils.isNotBlank(getOptions().getRunCommand())) {
            return;
        }
        if (getOptions().hasDebugAdapterId()) {
            throw getDebugAdapterNotFoundError();
        }
        if (getDebugMode() == DebugMode.ATTACH && !isAttachStartServer()) {
            // Its address and port are checked as those of any attach which starts no debug adapter
            return;
        }
        throw new RuntimeConfigurationError(DAPBundle.message("dap.settings.editor.configuration.server.none"));
    }

    /**
     * Returns the error of a run configuration which refers to a debug adapter which isn't found, which names it by its
     * last known name, as the editor does, and by its id. When several debug adapters of the settings match it, as a
     * shared run configuration in another IDE (#2587), the error names them, and its fix chooses one.
     */
    private @NotNull RuntimeConfigurationError getDebugAdapterNotFoundError() {
        String label = getOptions().getMissingDebugAdapterLabel(getServerId());
        var resolution = getOptions().resolveDebugAdapter();
        if (resolution.isAmbiguous()) {
            return new RuntimeConfigurationError(DAPBundle.message("dap.settings.editor.configuration.server.ambiguous",
                    label, ChooseDebugAdapterFix.toNames(resolution.candidates())),
                    new ChooseDebugAdapterFix(getProject(), getServerId(), label, resolution.candidates()));
        }
        return new RuntimeConfigurationError(DAPBundle.message("dap.settings.editor.configuration.server.notFound",
                label));
    }

    /**
     * Reports a run configuration which refers to a debug adapter which isn't found, but has a command of its own, as a
     * warning: it runs with its own values, without the settings of that debug adapter. When several debug adapters of
     * the settings match it, the warning names them, and its fix chooses one.
     *
     * @throws RuntimeConfigurationWarning if the run configuration refers to a debug adapter which isn't found.
     */
    private void checkDebugAdapterFound() throws RuntimeConfigurationWarning {
        if (getDebugAdapterServer() != null || !getOptions().hasDebugAdapterId()) {
            return;
        }
        String label = getOptions().getMissingDebugAdapterLabel(getServerId());
        var resolution = getOptions().resolveDebugAdapter();
        if (resolution.isAmbiguous()) {
            var warning = new RuntimeConfigurationWarning(DAPBundle.message(
                    "dap.settings.editor.configuration.server.ambiguous.ownCommand", label,
                    ChooseDebugAdapterFix.toNames(resolution.candidates())));
            warning.setQuickFix(new ChooseDebugAdapterFix(getProject(), getServerId(), label,
                    resolution.candidates()));
            throw warning;
        }
        throw new RuntimeConfigurationWarning(
                DAPBundle.message("dap.settings.editor.configuration.server.notFound.ownCommand", label));
    }

    /**
     * Reports a user-defined debug adapter which has no command, and no installer which could give it one, as a
     * warning, when the run starts it, as a launch does, and an attach which starts it: the run then fails, and the
     * command is entered in the settings of the debug adapter, which the editor of a run configuration only shows.
     * One with an installer gets its command as the installer runs, before the first debug session.
     *
     * @throws RuntimeConfigurationWarning if the debug adapter which the run starts has no command.
     */
    private void checkDebugAdapterCommand() throws RuntimeConfigurationWarning {
        if (getDebugMode() == DebugMode.ATTACH && !isAttachStartServer()) {
            return;
        }
        if (getDebugAdapterServer() instanceof UserDefinedDebugAdapterServerDefinition server
                && StringUtils.isBlank(getOptions().getRunCommand())
                && StringUtils.isBlank(server.getInstallerConfiguration())) {
            throw new RuntimeConfigurationWarning(DAPBundle.message(
                    "dap.settings.editor.configuration.server.noCommand", server.getDisplayName()));
        }
    }

    /**
     * Reports a run configuration whose DAP parameters of its debug mode come from a debug configuration which isn't
     * found, as one which was removed from its debug adapter, as an error: it has no DAP parameters to send. When the
     * debug adapter itself isn't found, the error names it instead, as what to fix.
     *
     * @throws RuntimeConfigurationError if the debug configuration which the run configuration refers to isn't found,
     *                                   and it has no DAP parameters of its own.
     */
    private void checkDebugConfiguration() throws RuntimeConfigurationError {
        var options = getOptions();
        DebugMode debugMode = getDebugMode();
        boolean attach = debugMode == DebugMode.ATTACH;
        // Through the getter of the options which the run reads them with, which those of a plugin may override, as the
        // getters of each debug mode which it calls: the run configuration's own ones, else those of the debug
        // configuration
        String parameters = options.getDapParameters();
        String id = options.getDebugConfigurationId();
        if (StringUtils.isBlank(parameters) && StringUtils.isNotBlank(id)
                && options.findDebugConfiguration(debugMode) == null) {
            if (getDebugAdapterServer() == null && options.hasDebugAdapterId()) {
                // The debug configuration is one of the debug adapter which isn't found, which is the cause to fix
                throw getDebugAdapterNotFoundError();
            }
            throw new RuntimeConfigurationError(DAPBundle.message(attach
                    ? "dap.settings.editor.configuration.attach.notFound"
                    : "dap.settings.editor.configuration.launch.notFound", id));
        }
    }

    /**
     * Reports a file which, with {@code ~} expanded and a relative path resolved as the run resolves it, doesn't exist,
     * as a warning, with which the run still starts, as before: a debug adapter which gets it, as {@code ${file}},
     * can't run it. A file with a {@code $}, as an IntelliJ macro, is left to the run, which expands it, and so is a
     * relative path which no directory resolves.
     *
     * @throws RuntimeConfigurationWarning if the file is set and doesn't exist.
     */
    private void checkFile() throws RuntimeConfigurationWarning {
        String file = getOptions().getResolvedFile(getProject());
        if (StringUtils.isNotBlank(file) && file.indexOf('$') == -1 && FileUtil.isAbsolute(file)
                && !new File(file).exists()) {
            throw new RuntimeConfigurationWarning(
                    DAPBundle.message("dap.settings.editor.configuration.file.notFound", file));
        }
    }

    /**
     * Reports a working directory which, with {@code ~} expanded and a relative path resolved against the project's
     * directory, isn't a directory, as a warning, with which the run still starts, as before: a Debug Adapter which
     * the run starts can't start in it, and starts in the IDE's working directory instead.
     *
     * @throws RuntimeConfigurationWarning if the working directory is set and isn't a directory.
     */
    private void checkWorkingDirectory() throws RuntimeConfigurationWarning {
        String workingDirectory = getOptions().getResolvedWorkingDirectory(getProject());
        if (StringUtils.isNotBlank(workingDirectory) && !new File(workingDirectory).isDirectory()) {
            throw new RuntimeConfigurationWarning(
                    DAPBundle.message("dap.settings.editor.configuration.cwd.notDirectory", workingDirectory));
        }
    }

    /**
     * Reports an attach port which can't be resolved, such as {@code $port} when the DAP parameters have no
     * {@code port}, as an error, which keeps the run from starting: the client of an attach connects to that port, and
     * a socket can't connect without one. Only an attach with the Debug Adapter descriptor of LSP4IJ is checked, the
     * one of a configuration without a server or with a user-defined server: the descriptor of a server from an
     * extension point can reach its Debug Adapter in another way for an attach.
     *
     * @throws RuntimeConfigurationError if the attach connects to the attach port and that port can't be resolved.
     */
    private void checkAttachPort() throws RuntimeConfigurationError {
        if (getDebugMode() != DebugMode.ATTACH || isAttachStartServer() || !connectsToAttachPort()) {
            return;
        }
        Map<String, Object> parameters;
        try {
            parameters = LaunchUtils.getDapParameters(getOptions());
        } catch (JsonParseException e) {
            // DAP parameters which aren't valid JSON fail as the run starts, with the message of the parser
            return;
        }
        String attachPort = getOptions().resolveAttachPort();
        if (LaunchUtils.resolveAttachPort(attachPort, parameters) == -1) {
            var error = new RuntimeConfigurationError(getAttachPortError(attachPort));
            error.withHtmlMessage();
            throw error;
        }
    }

    /**
     * Returns true if an attach connects to the attach port, as the Debug Adapter descriptor of LSP4IJ does: the one
     * of a configuration without a server, or with a user-defined server.
     */
    private boolean connectsToAttachPort() {
        var server = getDebugAdapterServer();
        return server == null || server instanceof UserDefinedDebugAdapterServerDefinition;
    }

    /**
     * Returns the error for the given attach port, which can't be resolved: it names the field and how to fix it.
     *
     * @param attachPort the attach port: blank, a reference to a value in the DAP parameters ({@code $port} or
     *                   {@code ${port}}), or a text which isn't a number.
     * @return the error for the given attach port.
     */
    private static @NotNull String getAttachPortError(@Nullable String attachPort) {
        if (StringUtils.isBlank(attachPort)) {
            return DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.missing");
        }
        String key = LaunchUtils.getParameterKey(attachPort);
        if (key != null) {
            return DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.unresolved", key, attachPort);
        }
        return DAPBundle.messageHtmlBody("dap.settings.editor.configuration.attach.port.notNumber", attachPort);
    }

    @Override
    protected @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
        return getOptions().getDebugAdapterServer();
    }

    /**
     * Copy the configuration into the given configuration, as it is stored: the copy refers to the same debug adapter
     * and the same debug configurations, and has the same own values, which override the settings of the debug adapter,
     * and no others.
     *
     * @param configuration the configuration where values must be copied.
     */
    public void copyTo(@NotNull DAPRunConfiguration configuration) {
        getOptions().copyRawTo(configuration.getOptions());
        configuration.setEnvData(envData);
    }

    @Override
    public void writeExternal(@NotNull Element element) {
        super.writeExternal(element);
        envData.writeExternal(element);
    }

    @Override
    public void readExternal(@NotNull Element element) throws InvalidDataException {
        super.readExternal(element);
        envData = EnvironmentVariablesData.readExternal(element);
        if (getDebugAdapterServer() == null) {
            // Its debug sessions run without a debug adapter, and keep their exception breakpoint filters in the run
            // configuration. An LSP4IJ before 0.31.0 kept them under its name, the id of their descriptor, in the
            // settings of the IDE, which it takes when it has none of its own (#2603)
            getOptions().takeExceptionFiltersOf(getName());
        }
    }
}
