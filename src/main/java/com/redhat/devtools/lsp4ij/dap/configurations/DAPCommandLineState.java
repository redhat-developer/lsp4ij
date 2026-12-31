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

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.CommandLineState;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.dap.DAPServerReadyTracker;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.options.EnvironmentVariablesDataConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.ServerTraceConfigurable;
import com.redhat.devtools.lsp4ij.dap.console.DAPTextConsoleBuilderImpl;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.ServerReadyConfig;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Debug Adapter Protocol (DAP) command line state.
 */
public class DAPCommandLineState extends CommandLineState implements CommandLineUpdater {

    private final @NotNull RunConfigurationOptions options;
    private final @NotNull DebugAdapterDescriptor serverDescriptor;

    public DAPCommandLineState(@NotNull DebugAdapterDescriptor serverDescriptor,
                               @NotNull RunConfigurationOptions options,
                               @NotNull ExecutionEnvironment environment) {
        super(environment);
        super.setConsoleBuilder(new DAPTextConsoleBuilderImpl(environment.getProject()));
        this.serverDescriptor = serverDescriptor;
        this.options = options;
    }

    @Override
    protected @NotNull ProcessHandler startProcess() throws ExecutionException {
        var debugMode = getDebugMode();
        var config = getServerReadyConfig(debugMode);
        // a launch starts the Debug Adapter server; an attach connects to one that runs, unless the descriptor starts it
        ProcessHandler processHandler = serverDescriptor.startServer(debugMode);
        // An attach that starts the Debug Adapter server waits for it as a launch does, before it connects
        var readiness = debugMode == DebugMode.ATTACH && serverDescriptor.isServerStartedForAttach()
                ? DebugMode.LAUNCH
                : debugMode;
        new DAPServerReadyTracker(config, readiness, processHandler);
        return processHandler;
    }

    @Nullable
    public FileType getFileType() {
        return serverDescriptor.getFileType();
    }

    public @NotNull ServerReadyConfig getServerReadyConfig(@NotNull DebugMode debugMode) {
        return serverDescriptor.getServerReadyConfig(debugMode);
    }

    @NotNull
    public Map<String, Object> getDAPParameters() {
        return serverDescriptor.getDapParameters();
    }

    public @NotNull DebugAdapterDescriptor getServerDescriptor() {
        return serverDescriptor;
    }

    public DebugMode getDebugMode() {
        return serverDescriptor.getDebugMode();
    }

    /**
     * Returns the request which starts the session, {@code launch} or {@code attach}: the one of the debug mode. An
     * attach which connects to a Debug Adapter that runs sends {@code launch} when its DAP parameters have
     * {@code "request": "launch"}, as for the Debug Adapter of the Godot editor, which runs already and starts the
     * scene itself (#3021). As in VS Code, where {@code request} is what a debug configuration sends.
     *
     * @param dapParameters the DAP parameters of the session.
     * @return the request which starts the session.
     */
    @ApiStatus.Internal
    public @NotNull DebugMode getRequest(@NotNull Map<String, Object> dapParameters) {
        DebugMode debugMode = getDebugMode();
        return debugMode == DebugMode.ATTACH
                && !serverDescriptor.isServerStartedForAttach()
                && "launch".equals(dapParameters.get("request"))
                ? DebugMode.LAUNCH : debugMode;
    }

    public ServerTrace getServerTrace() {
        if (options instanceof ServerTraceConfigurable serverTraceConfigurable) {
            ServerTrace serverTrace = serverTraceConfigurable.getServerTrace();
            if (serverTrace != null) {
                return serverTrace;
            }
        }
        return serverDescriptor.getServerTrace();
    }

    public String getServerName() {
        return serverDescriptor.getServerName();
    }

    @Nullable
    public String getFile() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            return dapOptions.getResolvedFile(getEnvironment().getProject());
        }
        if (options instanceof FileOptionConfigurable fileOptions) {
            return fileOptions.getFile();
        }
        return null;
    }

    @Override
    public @Nullable String getCommandLine() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            // The command of the run configuration, else the current one of its debug adapter
            return dapOptions.resolveCommand();
        }
        if (options instanceof CommandLineUpdater commandLineUpdater) {
            return commandLineUpdater.getCommandLine();
        }
        return null;
    }

    @Override
    public void setCommandLine(String commandLine) {
        if (options instanceof CommandLineUpdater commandLineUpdater) {
            commandLineUpdater.setCommandLine(commandLine);
        }
    }

    /**
     * Returns true if the run configuration has a command of its own, which overrides the one of its debug adapter, and
     * which an update of the command of the debug adapter, as by its installer, must update too. Other options are taken
     * to have a command of their own when they are a {@link CommandLineUpdater}, which is updated as before.
     *
     * @return true if the run configuration has a command of its own.
     */
    @ApiStatus.Internal
    public boolean hasOwnCommandLine() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            return StringUtils.isNotBlank(dapOptions.getOwnCommand());
        }
        return options instanceof CommandLineUpdater;
    }

    /**
     * Gives the run configuration the given command, which its debug adapter has now, as its installer updated it,
     * only if it has a command of its own ({@link #hasOwnCommandLine()}), which the update then replaces. Otherwise it
     * uses the command of its debug adapter, and stores none (#2556). The runner, after the installation which starts a
     * debug session, and the Installer tab of a debug session follow this rule.
     *
     * @param commandLine the command which the debug adapter has now.
     */
    @ApiStatus.Internal
    public void updateOwnCommandLine(@Nullable String commandLine) {
        if (hasOwnCommandLine()) {
            setCommandLine(commandLine);
        }
    }

    /**
     * Returns the command which starts the Debug Adapter, as its descriptor starts it: the command of the run
     * configuration, or else the current one of its Debug Adapter server, or null when there is none. The
     * {@code start} of the installer of the Debug Adapter checks with it before each debug session (#2502).
     *
     * @return the command which starts the Debug Adapter, or null.
     */
    public @Nullable String getStartCommand() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            // As the descriptor starts it, through the getter, which the options of a plugin may override
            String command = dapOptions.getRunCommand();
            return StringUtils.isBlank(command) ? null : command;
        }
        return getCommandLine();
    }

    /**
     * Returns the transport which the descriptor talks to the Debug Adapter with, as it starts the command of
     * {@link #getStartCommand()}: the one of its user-defined debug adapter, which the run keeps with the command that
     * the {@code start} check of its installer checks (#2563).
     *
     * @return the transport, or null if the run talks as without one, as it does with a command of its own.
     */
    @ApiStatus.Internal
    public @Nullable UserDefinedTransport getStartTransport() {
        return options instanceof DAPRunConfigurationOptions dapOptions ? dapOptions.resolveTransport() : null;
    }

    /**
     * Returns the directory where the Debug Adapter starts, as its descriptor starts it: the working directory of the
     * run configuration, or else the directory of its file, or else the directory of the project, if it is a
     * directory, or null otherwise. The {@code start} of the installer of the Debug Adapter checks in it before each
     * debug session (#2502).
     *
     * @return the directory where the Debug Adapter starts, or null.
     */
    public @Nullable String getStartDirectory() {
        if (!(options instanceof DAPRunConfigurationOptions dapOptions)) {
            return null;
        }
        Project project = getEnvironment().getProject();
        String directory = LaunchUtils.getWorkingDirectory(dapOptions.getResolvedWorkingDirectory(project),
                dapOptions.getResolvedFile(project), project);
        return directory != null && new File(directory).isDirectory() ? directory : null;
    }

    /**
     * Returns the environment of the process of the Debug Adapter, as its descriptor starts it: the environment
     * variables of the run configuration over those of the IDE, with the environment of the directory where it
     * starts. The {@code start} of the installer of the Debug Adapter checks in it (#2502).
     *
     * @return the environment of the process of the Debug Adapter.
     */
    public @NotNull Map<String, String> getStartEnvironment() {
        return getStartEnvironment(getStartEnvData());
    }

    /**
     * Returns a copy of the environment variables which the descriptor starts the process of the Debug Adapter with:
     * those of the run configuration, else those of its debug adapter, which the {@code start} check of its installer
     * checks, and which the run then keeps, as the settings may change while the check runs (#2612).
     *
     * @return a copy of the environment variables of the process, or null if the run configuration has none.
     */
    @ApiStatus.Internal
    public @Nullable EnvironmentVariablesData getStartEnvData() {
        if (getEnvironment().getRunProfile() instanceof EnvironmentVariablesDataConfigurable configurable) {
            // Through the getter, as the descriptor starts the process: the one of a DAP run configuration gives its
            // own ones, else those of its debug adapter
            var envData = configurable.getEnvData();
            if (envData != null) {
                return EnvironmentVariablesData.create(new LinkedHashMap<>(envData.getEnvs()), envData.isPassParentEnvs());
            }
        }
        return null;
    }

    /**
     * Returns the environment of the process of the Debug Adapter with the given environment variables, as
     * {@link #getStartEnvironment()} does.
     *
     * @param envData the environment variables, or null if the run configuration has none.
     * @return the environment of the process of the Debug Adapter.
     */
    @ApiStatus.Internal
    public @NotNull Map<String, String> getStartEnvironment(@Nullable EnvironmentVariablesData envData) {
        Map<String, String> variables = Map.of();
        boolean includeSystemEnvironmentVariables = true;
        if (envData != null) {
            variables = envData.getEnvs();
            includeSystemEnvironmentVariables = envData.isPassParentEnvs();
        }
        String command = getStartCommand();
        return CommandUtils.createCommandLine(command != null ? command : "debug-adapter", getStartDirectory(), variables,
                includeSystemEnvironmentVariables).getEffectiveEnvironment();
    }

    public @Nullable String getInstallerConfiguration() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            return dapOptions.resolveInstallerConfiguration();
        }
        return null;
    }

}
