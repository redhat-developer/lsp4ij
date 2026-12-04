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
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.configurations.options.EnvironmentVariablesDataConfigurable;
import com.redhat.devtools.lsp4ij.dap.configurations.options.FileOptionConfigurable;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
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
@ApiStatus.Experimental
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
            String command = dapOptions.getCommand();

            if (StringUtils.isBlank(command)) {
                var server = dapOptions.getDebugAdapterServer();
                if (server instanceof CommandLineUpdater userDefinedServer) {
                    command = userDefinedServer.getCommandLine();
                }
            }

            // Environment variables
            Map<String, String> userEnvironmentVariables = new HashMap<>();
            boolean includeSystemEnvironmentVariables = true;
            var envData = getEnvData();

            if (envData != null) {
                userEnvironmentVariables.putAll(envData.getEnvs());
                includeSystemEnvironmentVariables = envData.isPassParentEnvs();
            }

            String resolvedCommandLine =
                    resolveCommandLine(command, environment.getProject());

            return createStartServerCommandLine(
                    workingDirectory,
                    resolvedCommandLine,
                    userEnvironmentVariables,
                    includeSystemEnvironmentVariables);
        }

        return null;
    }

    protected @Nullable EnvironmentVariablesData getEnvData() {
        if (environment.getRunProfile()
                instanceof EnvironmentVariablesDataConfigurable runConfiguration) {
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
     * Starts the Debug Adapter server, unless the DAP parameters use {@code ${file}} and nothing gives it a value: the
     * configuration has no file, and no editor is selected. The run then fails before the Debug Adapter starts, as VS
     * Code fails it, instead of sending {@code ${file}} as it is.
     */
    @Override
    public ProcessHandler startServer(@NotNull DebugMode debugMode) throws ExecutionException {
        if (options instanceof DAPRunConfigurationOptions dapOptions
                && LaunchUtils.isFileUnresolved(dapOptions, environment.getProject(), getEditorFile())) {
            throw new ExecutionException(DAPBundle.message("dap.launch.file.unresolved", LaunchUtils.FILE_VARIABLE));
        }
        return super.startServer(debugMode);
    }

    @NotNull
    public Map<String, Object> getDapParameters() {
        if (options instanceof DAPRunConfigurationOptions dapOptions) {
            Project project = environment.getProject();

            DataContext dataContext = environment.getDataContext();

            VirtualFile selectedFile = dataContext != null
                    ? CommonDataKeys.VIRTUAL_FILE.getData(dataContext)
                    : null;

            VirtualFile editorFile = getEditorFile();
            if (selectedFile == null) {
                selectedFile = editorFile;
            }

            return LaunchUtils.getDapParameters(
                    dapOptions, project, selectedFile, editorFile);
        }

        return Collections.emptyMap();
    }

    /**
     * Returns the file of the selected editor, which {@code ${file}} names when the configuration has no file.
     *
     * @return the file of the selected editor, or null if there is none.
     */
    private @Nullable VirtualFile getEditorFile() {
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
            serverName = dapOptions.getServerName();
        }

        if (StringUtils.isBlank(serverName)) {
            return super.getServerName();
        }

        return serverName;
    }

    @Override
    public boolean isDebuggableFile(
            @NotNull VirtualFile file,
            @NotNull Project project) {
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
