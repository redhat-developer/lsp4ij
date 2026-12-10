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
import com.redhat.devtools.lsp4ij.dap.configurations.options.AttachConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.EnvironmentVariablesDataConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.WorkingDirectoryConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.List;
import java.util.Map;

/**
 * Default Debug Adapter Protocol (DAP) run configuration.
 */
public class DAPRunConfiguration extends DAPRunConfigurationBase<DAPRunConfigurationOptions> implements FileOptionConfigurable, WorkingDirectoryConfigurable, AttachConfigurable, EnvironmentVariablesDataConfigurable, DebuggableFile {

    public static final String DEBUG_ADAPTER_CONFIGURATION = "Debug Adapter Configuration";

    private @NotNull EnvironmentVariablesData envData = EnvironmentVariablesData.DEFAULT;

    protected DAPRunConfiguration(@NotNull Project project,
                                  @NotNull ConfigurationFactory factory,
                                  @NotNull String name) {
        super(project, factory, name);
    }

    @NotNull
    @Override
    protected DAPRunConfigurationOptions getOptions() {
        return (DAPRunConfigurationOptions) super.getOptions();
    }

    // Server settings

    public String getServerId() {
        return getOptions().getServerId();
    }

    public void setServerId(String serverId) {
        getOptions().setServerId(serverId);
    }

    public String getServerName() {
        return getOptions().getServerName();
    }

    public void setServerName(String serverName) {
        getOptions().setServerName(serverName);
    }

    public String getServerUrl() {
        return getOptions().getServerUrl();
    }

    public void setServerUrl(String serverUrl) {
        getOptions().setServerUrl(serverUrl);
    }

    public String getCommand() {
        return getOptions().getCommand();
    }

    public void setCommand(String command) {
        getOptions().setCommand(command);
    }

    @Override
    public @NotNull EnvironmentVariablesData getEnvData() {
        return envData;
    }

    @Override
    public void setEnvData(@NotNull EnvironmentVariablesData envData) {
        this.envData = envData;
    }

    /**
     * Retrieves the current strategy used to wait for the debug server.
     *
     * @return the current {@link DebugServerWaitStrategy} instance.
     */
    public DebugServerWaitStrategy getDebugServerWaitStrategy() {
        return getOptions().getDebugServerWaitStrategy();
    }

    /**
     * Set the current strategy used to wait for the debug server.
     */
    public void setDebugServerWaitStrategy(DebugServerWaitStrategy debugServerWaitStrategy) {
        getOptions().setDebugServerWaitStrategy(debugServerWaitStrategy);
    }

    /**
     * Returns the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise.
     *
     * @return the timeout to use when the DAP client must connect to the DAP server, and 0 otherwise.
     */
    public int getConnectTimeout() {
        return getOptions().getConnectTimeout();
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
     * @return
     */
    public String getDebugServerReadyPattern() {
        return getOptions().getDebugServerReadyPattern();
    }

    public void setDebugServerReadyPattern(String debugServerReadyPattern) {
        getOptions().setDebugServerReadyPattern(debugServerReadyPattern);
    }

    @Override
    public @Nullable String getAttachAddress() {
        return getOptions().getAttachAddress();
    }

    @Override
    public void setAttachAddress(@Nullable String attachAddress) {
        getOptions().setAttachAddress(attachAddress);
    }

    @Override
    public @Nullable String getAttachPort() {
        return getOptions().getAttachPort();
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

    @NotNull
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

    public String getLaunchConfigurationId() {
        return getOptions().getLaunchConfigurationId();
    }

    public void setLaunchConfigurationId(String launchConfigurationId) {
        getOptions().setLaunchConfigurationId(launchConfigurationId);
    }

    public String getLaunchConfiguration() {
        return getOptions().getLaunchConfiguration();
    }

    public void setLaunchConfiguration(String launchConfiguration) {
        getOptions().setLaunchConfiguration(launchConfiguration);
    }

    public String getAttachConfigurationId() {
        return getOptions().getAttachConfigurationId();
    }

    public void setAttachConfigurationId(String attachConfigurationId) {
        getOptions().setAttachConfigurationId(attachConfigurationId);
    }

    public String getAttachConfiguration() {
        return getOptions().getAttachConfiguration();
    }

    public void setAttachConfiguration(String attachConfiguration) {
        getOptions().setAttachConfiguration(attachConfiguration);
    }

    public String getInstallerConfiguration() {
        return getOptions().getInstallerConfiguration();
    }

    public void setInstallerConfiguration(String installerConfiguration) {
        getOptions().setInstallerConfiguration(installerConfiguration);
    }

    @NotNull
    @Override
    public SettingsEditor<? extends RunConfiguration> getConfigurationEditor() {
        var serverFactory = getServerFactory();
        return serverFactory != null ?
                serverFactory.getConfigurationEditor(getProject()) :
                new DAPSettingsEditor(getProject());
    }

    @Override
    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
        return getOptions().isDebuggableFile(file, project);
    }

    @Override
    public void checkConfiguration() throws RuntimeConfigurationException {
        if (StringUtils.isBlank(getCommand()) && StringUtils.isBlank(getServerId())) {
            throw new RuntimeConfigurationException("Server command is required", DEBUG_ADAPTER_CONFIGURATION);
        }
        checkAttachPort();
        checkWorkingDirectory();
        checkFile();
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
        String attachPort = getAttachPort();
        if (LaunchUtils.resolveAttachPort(attachPort, parameters) == -1) {
            throw new RuntimeConfigurationError(getAttachPortError(attachPort));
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
            return DAPBundle.message("dap.settings.editor.configuration.attach.port.missing");
        }
        String key = LaunchUtils.getParameterKey(attachPort);
        if (key != null) {
            return DAPBundle.message("dap.settings.editor.configuration.attach.port.unresolved", key, attachPort);
        }
        return DAPBundle.message("dap.settings.editor.configuration.attach.port.notNumber", attachPort);
    }

    @Override
    protected @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
        return getOptions().getDebugAdapterServer();
    }

    /**
     * Copy the configuration into the given configuration.
     *
     * @param configuration the configuration where values must be copied.
     */
    public void copyTo(@NotNull DAPRunConfiguration configuration) {
        // Configuration
        configuration.setWorkingDirectory(getWorkingDirectory());
        configuration.setFile(getFile());
        configuration.setDebugMode(getDebugMode());
        configuration.setLaunchConfiguration(getLaunchConfiguration());
        configuration.setAttachConfiguration(getAttachConfiguration());

        // Mappings
        configuration.setServerMappings(getServerMappings());

        // Server
        configuration.setServerId(getServerId());
        configuration.setServerName(getServerName());
        configuration.setCommand(getCommand());
        configuration.setEnvData(getEnvData());
        configuration.setDebugServerWaitStrategy(getDebugServerWaitStrategy());
        configuration.setConnectTimeout(getConnectTimeout());
        configuration.setDebugServerReadyPattern(getDebugServerReadyPattern());
        configuration.setAttachAddress(getAttachAddress());
        configuration.setAttachPort(getAttachPort());
        configuration.setAttachStartServer(isAttachStartServer());
        configuration.setServerTrace(getServerTrace());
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
    }
}
