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
package com.redhat.devtools.lsp4ij.dap.descriptors;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.configurations.options.EnvironmentVariablesDataConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;

/**
 * Debug Adapter Protocol (DAP) server descriptor.
 */
public class DefaultDebugAdapterDescriptor extends DebugAdapterDescriptor {

    private final @NotNull String id;

    public DefaultDebugAdapterDescriptor(
            @NotNull RunConfigurationOptions options,
            @NotNull ExecutionEnvironment environment,
            @NotNull DebugAdapterServerDefinition serverDefinition) {
        super(options, environment, serverDefinition);
        this.id = serverDefinition.getId();
    }

    public DefaultDebugAdapterDescriptor(
            @NotNull RunConfigurationOptions options,
            @NotNull ExecutionEnvironment environment,
            @NotNull String runConfigurationName) {
        super(options, environment, null);
        this.id = runConfigurationName;
    }

    @Override
    public @NotNull String getId() {
        return id;
    }

    // Start the Debug Adapter server.

    @Override
    public ProcessHandler startServer() throws ExecutionException {
        GeneralCommandLine commandLine = createStartServerCommandLine(options);
        if (commandLine == null) {
            throw new ExecutionException(
                    "Cannot starts the server, the command must be specified!");
        }
        return startServer(commandLine);
    }

    @Nullable
    protected GeneralCommandLine createStartServerCommandLine(
            @NotNull RunConfigurationOptions options) throws ExecutionException {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            // Without a working directory, the directory of the file, whose environment the Debug Adapter then gets.
            // Both with ~ expanded and a relative path resolved against the project's directory
            Project project = environment.getProject();
            String workingDirectory = LaunchUtils.getWorkingDirectory(dapOptions.getResolvedWorkingDirectory(project),
                    dapOptions.getResolvedFile(project), project);
            // The command which the start check of the installer checked, else the one of the run configuration, else
            // the current one of its debug adapter
            String command = getRunCommand(dapOptions);
            if (StringUtils.isBlank(command) && dapOptions.getDebugAdapterServer() instanceof
                    UserDefinedDebugAdapterServerDefinition server) {
                // Its command is entered in the settings of the debug adapter, which the run configuration only shows
                throw new ExecutionException(DAPBundle.message("dap.settings.editor.configuration.server.noCommand",
                        server.getDisplayName()));
            }

            // Environment variables: those of the run configuration, else those of its debug adapter
            Map<String, String> userEnvironmentVariables = new HashMap<>();
            boolean includeSystemEnvironmentVariables = true;
            var envData = getEnvData();

            if (envData != null) {
                userEnvironmentVariables.putAll(envData.getEnvs());
                includeSystemEnvironmentVariables = envData.isPassParentEnvs();
            }

            // ${file} goes in last (see fillCommandAfterPort)
            String resolvedCommandLine = resolveCommandLine(command, project);

            // The command of a user-defined debug adapter talks as its transport says (#2563), and any other one as
            // before, with a socket on a free port for its ${port}
            var transport = resolveRunTransport(dapOptions);
            if (transport != null) {
                return createStartServerCommandLine(
                        workingDirectory,
                        resolvedCommandLine,
                        userEnvironmentVariables,
                        includeSystemEnvironmentVariables,
                        transport);
            }
            return createStartServerCommandLine(
                    workingDirectory,
                    resolvedCommandLine,
                    userEnvironmentVariables,
                    includeSystemEnvironmentVariables);
        }

        return null;
    }

    @Override
    protected @NotNull String fillCommandAfterPort(@NotNull String command) {
        // ${file} after the macros and ${port}, so that a $ or a ${port} in the path of the file stays as it is
        return options instanceof DAPRunConfigurationOptions dapOptions
                ? LaunchUtils.fillFileInCommand(command,
                LaunchUtils.getFile(dapOptions, environment.getProject(), getEditorFile()))
                : command;
    }

    protected @Nullable EnvironmentVariablesData getEnvData() {
        // Those which the start check of the installer checked before this run, also when the settings have others since
        var checked = environment.getUserData(CHECKED_ENV_DATA);
        if (checked != null) {
            return checked;
        }
        // Through the getter, which a run configuration of a plugin may override: the one of a DAP run configuration
        // gives its own ones, else those of its debug adapter
        if (environment.getRunProfile() instanceof EnvironmentVariablesDataConfigurable runConfiguration) {
            return runConfiguration.getEnvData();
        }
        return null;
    }

    public @Nullable FileType getFileType() {
        if (options instanceof FileOptionConfigurable fileOptions) {
            String file = options instanceof DAPRunConfigurationOptions dapOptions
                    ? dapOptions.getResolvedFile(environment.getProject())
                    : fileOptions.getFile();
            int index = file != null ? file.lastIndexOf('.') : -1;

            if (index != -1) {
                String fileExtension = file.substring(index + 1);
                return FileTypeManager.getInstance()
                        .getFileTypeByExtension(fileExtension);
            }
        }

        return null;
    }

    /**
     * The path on disk of the file of the selected editor, which {@code ${file}} names for a configuration without a
     * file, as the run resolved it first. A restart of the program in its debug session, a rerun, and a run again which
     * a 'terminated' event asks for, which copies the environment, resolve the same file, and not the file of the
     * editor which is selected then, as one where the program stopped.
     */
    @ApiStatus.Internal
    public static final Key<String> EDITOR_FILE = Key.create("lsp4ij.dap.editorFile");

    /**
     * The command which the {@code start} check of the installer of the debug adapter checked before this run (#2502),
     * empty if it checked without one, which the run then starts. A run configuration without a command of its own
     * uses the current one of its debug adapter, which the user can change in the settings while the check runs: the
     * run starts the command which was checked, and not the new one (#2607). The runner sets it for each run which
     * checks its start, and removes it at the start of every run, so that a run without that check, as the next run
     * whose debug adapter no longer checks its start, resolves the current command again.
     */
    @ApiStatus.Internal
    public static final Key<String> CHECKED_COMMAND = Key.create("lsp4ij.dap.checkedCommand");

    /**
     * The environment variables which the {@code start} check of the installer of the debug adapter checked before
     * this run, which the run then starts with, as {@link #CHECKED_COMMAND} for the command: a run configuration
     * without environment variables of its own uses the current ones of its debug adapter, which the user can change
     * in the settings while the check runs (#2612). The runner sets and removes it with {@link #CHECKED_COMMAND}.
     */
    @ApiStatus.Internal
    public static final Key<EnvironmentVariablesData> CHECKED_ENV_DATA = Key.create("lsp4ij.dap.checkedEnvData");

    /**
     * The transport of the debug adapter when the {@code start} check of its installer checked its command
     * ({@link #CHECKED_COMMAND}), which the run then talks with, as it starts that command: the user can change the
     * transport in the settings while the check runs (#2563). Null with a checked command for a run which talks as
     * without a transport, as one with a command of the run configuration itself. The runner sets and removes it with
     * {@link #CHECKED_COMMAND}.
     */
    @ApiStatus.Internal
    public static final Key<UserDefinedTransport> CHECKED_TRANSPORT = Key.create("lsp4ij.dap.checkedTransport");

    /**
     * Starts the Debug Adapter server, unless the DAP parameters, or the command which the run starts, use
     * {@code ${file}} and nothing gives it a value (see {@link #checkFile()}).
     */
    @Override
    public ProcessHandler startServer(@NotNull DebugMode debugMode) throws ExecutionException {
        checkFile();
        return super.startServer(debugMode);
    }

    /**
     * Checks that the DAP parameters, and the command of the Debug Adapter when the run starts it, can be resolved:
     * when they use {@code ${file}}, the configuration has a file, or the selected editor shows a file on disk.
     * Otherwise the run fails before the Debug Adapter starts, as VS Code fails it, instead of sending or running
     * {@code ${file}} as it is.
     *
     * @throws ExecutionException if the DAP parameters or the command use {@code ${file}} and nothing gives it a value.
     */
    @ApiStatus.Internal
    public void checkFile() throws ExecutionException {
        if (!(options instanceof DAPRunConfigurationOptions dapOptions)) {
            return;
        }
        Project project = environment.getProject();
        String editorFile = getEditorFile();
        boolean commandUnresolved = startsServer()
                && LaunchUtils.isFileUnresolvedInCommand(getRunCommand(dapOptions), dapOptions, project, editorFile);
        if (LaunchUtils.isFileUnresolved(dapOptions, project, editorFile) || commandUnresolved) {
            throw new ExecutionException(DAPBundle.message("dap.launch.file.unresolved", LaunchUtils.FILE_VARIABLE));
        }
    }

    /**
     * Returns true if the run starts the Debug Adapter, with its command: a launch does, and an attach which starts it
     * (see {@link #startServer(DebugMode)}). An attach which connects to a Debug Adapter that runs needs no command.
     */
    private boolean startsServer() {
        return getDebugMode() != DebugMode.ATTACH || isServerStartedForAttach();
    }

    /**
     * Returns the command which the run starts the Debug Adapter with, with its placeholders: the one which the start
     * check of its installer checked before this run ({@link #CHECKED_COMMAND}), also when the settings of the debug
     * adapter have another one since, else the one of the run configuration, else the current one of its debug adapter,
     * through the getter, which the options of a plugin may override. The check of {@code ${file}} and the start read
     * it here, so that they read the same command.
     */
    private @NotNull String getRunCommand(@NotNull DAPRunConfigurationOptions dapOptions) {
        String checkedCommand = environment.getUserData(CHECKED_COMMAND);
        return checkedCommand != null ? checkedCommand : dapOptions.getRunCommand();
    }

    @NotNull
    public Map<String, Object> getDapParameters() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            Project project = environment.getProject();

            DataContext dataContext = environment.getDataContext();

            VirtualFile selectedFile = dataContext != null
                    ? CommonDataKeys.VIRTUAL_FILE.getData(dataContext)
                    : null;

            if (selectedFile == null) {
                selectedFile = getSelectedEditorFile();
            }

            return LaunchUtils.getDapParameters(
                    dapOptions, project, selectedFile, getEditorFile());
        }

        return Collections.emptyMap();
    }

    /**
     * Returns the path on disk of the file of the selected editor, which {@code ${file}} names when the configuration
     * has no file: the one which this run resolved first (see {@link #EDITOR_FILE}), or else the one of the editor
     * which is selected now, which this run then keeps.
     *
     * @return the path on disk of the file of the selected editor, or null if the selected editor shows no file on
     * disk, or there is none.
     */
    private @Nullable String getEditorFile() {
        String editorFile = environment.getUserData(EDITOR_FILE);
        if (editorFile == null) {
            editorFile = LaunchUtils.getPathOnDisk(getSelectedEditorFile());
            if (editorFile != null) {
                environment.putUserData(EDITOR_FILE, editorFile);
            }
        }
        return editorFile;
    }

    /**
     * Returns the file of the selected editor.
     *
     * @return the file of the selected editor, or null if there is none.
     */
    private @Nullable VirtualFile getSelectedEditorFile() {
        VirtualFile[] selectedFiles = FileEditorManager.getInstance(environment.getProject()).getSelectedFiles();
        return selectedFiles.length > 0 ? selectedFiles[0] : null;
    }

    /**
     * Returns the debug mode (launch or attach).
     *
     * @return the debug mode (launch or attach).
     */
    @NotNull
    public DebugMode getDebugMode() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            return dapOptions.getDebugMode();
        }
        return super.getDebugMode();
    }

    /**
     * Returns the DAP server name.
     *
     * @return the DAP server name.
     */
    @Nullable
    public String getServerName() {
        String serverName = null;

        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            serverName = dapOptions.resolveServerName();
        }

        if (StringUtils.isBlank(serverName)) {
            return super.getServerName();
        }

        return serverName;
    }

    /**
     * Returns the exception breakpoint filters of the debug sessions of this descriptor: those of the run configuration
     * when it has no debug adapter, as the id of this descriptor is then its name (#2603), or one of its project, whose
     * folder doesn't keep them (#2588), or once the user changed them in one of its debug sessions (#2774), and
     * otherwise those which the settings of the IDE keep under the id of its debug adapter, the last ones which the
     * user chose for it.
     *
     * @return the exception breakpoint filters of the debug sessions of this descriptor.
     */
    @Override
    @ApiStatus.Internal
    public @NotNull FilterItemSettings getExceptionFilterSettings() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            var serverDefinition = getServerDefinition();
            if (serverDefinition == null
                    || serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition) {
                dapOptions.dropExceptionFiltersOfAnotherDebugAdapter();
            }
            if (serverDefinition == null) {
                // Shared, copied, renamed and deleted with the run configuration, and not shared with a run
                // configuration of the same name in another project
                return dapOptions.getOrCreateExceptionFilters();
            }
            if (serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition) {
                // Those which a debug adapter of the IDE of its id had, once, which the settings keep for the others
                dapOptions.takeExceptionFiltersOf(serverDefinition.getId());
                return dapOptions.getOrCreateExceptionFilters();
            }
            var own = dapOptions.getExceptionFiltersOfDebugAdapter();
            if (own != null) {
                return own;
            }
        }
        return super.getExceptionFilterSettings();
    }

    /**
     * Keeps the given exception breakpoint filters, which the user changed in a debug session, in the run
     * configuration (#2774): not before, so that a run configuration which a team shares doesn't change because it is
     * debugged. The settings of the IDE keep a copy of them under the id of its debug adapter, unless it is one of the
     * project, for the run configurations without their own, as one which is made from the next file to debug.
     */
    @Override
    @ApiStatus.Internal
    public void keepExceptionFilterSettings(@NotNull FilterItemSettings filters) {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            var serverDefinition = getServerDefinition();
            if (serverDefinition != null
                    && !(serverDefinition instanceof ProjectUserDefinedDebugAdapterServerDefinition)) {
                // The filters which the session shows, which it changes in place
                dapOptions.setExceptionFiltersOfDebugAdapter(filters);
                UserDefinedDebugAdapterServerSettings.getInstance().setFilterSettings(getId(), filters.copy());
            }
        }
    }

    @Override
    public boolean isDebuggableFile(
            @NotNull VirtualFile file,
            @NotNull Project project) {
        if (options instanceof DAPRunConfigurationOptions dapOptions && !dapOptions.getOwnServerMappings().isEmpty()
                && !dapOptions.isCopyOfDebugAdapter()
                && getServerDefinition() instanceof UserDefinedDebugAdapterServerDefinition) {
            // The run configuration's own mappings override those of its user-defined debug adapter. Those of a copy
            // which an older LSP4IJ stored add to them, as they did, and so do those which a run configuration has over
            // a debug adapter of a plugin, as a preset of the plugin sets them, as before 0.31.0
            return dapOptions.isDebuggableFile(file, project);
        }

        if (getServerDefinition() != null
                && super.isDebuggableFile(file, project)) {
            return true;
        }

        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            return dapOptions.isDebuggableFile(file, project);
        }

        return false;
    }
}
