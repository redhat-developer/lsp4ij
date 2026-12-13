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
package com.redhat.devtools.lsp4ij.dap.client;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.reflect.TypeToken;
import com.intellij.ide.macro.Macro;
import com.intellij.ide.macro.MacroManager;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Type;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.resolveCommandLine;

/**
 * Launch utilities.
 */
public class LaunchUtils {

    /**
     * The placeholder of the file to run or debug in the DAP parameters, and in the command which starts the debug
     * adapter.
     */
    @ApiStatus.Internal
    public static final String FILE_VARIABLE = "${file}";

    public enum VariableName {
        file,
        workspaceFolder
    }

    public static class LaunchContext extends HashMap<String, String> {

        public LaunchContext() {
        }

        public LaunchContext(@Nullable String file,
                             @Nullable String workspaceFolder) {
            set(VariableName.file, getValidPath(file))
                    .set(VariableName.workspaceFolder, getValidPath(workspaceFolder));
        }

        public LaunchContext set(@NotNull VariableName name,
                                 @Nullable String value) {
            if (value != null) {
                super.put("${" + name.name() + "}", value);
            }
            return this;
        }
    }

    public static Map<String, Object> getDapParameters(
            @NotNull DAPRunConfigurationOptions dapOptions) {
        return getDapParameters(dapOptions, null);
    }

    public static Map<String, Object> getDapParameters(
            @NotNull DAPRunConfigurationOptions dapOptions,
            @Nullable Project project) {
        return getDapParameters(dapOptions, project, null);
    }

    public static Map<String, Object> getDapParameters(
            @NotNull DAPRunConfigurationOptions dapOptions,
            @Nullable Project project,
            @Nullable VirtualFile selectedFile) {
        return getDapParameters(dapOptions, project, selectedFile, null);
    }

    /**
     * Returns the DAP parameters of the given configuration, with its placeholders replaced: {@code ${file}} and
     * {@code ${workspaceFolder}} (see {@link #getFile(DAPRunConfigurationOptions, Project, String)} and
     * {@link #getWorkspaceFolder(String, Project)}), and the IntelliJ macros, such as {@code $FilePath$}.
     *
     * @param dapOptions   the options of the configuration.
     * @param project      the project, or null if it isn't known.
     * @param selectedFile the file which the IntelliJ macros of a file name, or null.
     * @param editorFile   the path on disk of the file of the selected editor, which {@code ${file}} names when the
     *                     configuration has no file (see {@link #getPathOnDisk(VirtualFile)}), or null.
     * @return the DAP parameters.
     */
    @ApiStatus.Internal
    public static Map<String, Object> getDapParameters(
            @NotNull DAPRunConfigurationOptions dapOptions,
            @Nullable Project project,
            @Nullable VirtualFile selectedFile,
            @Nullable String editorFile) {

        Map<String, Object> parameters =
                getDapParameters(dapOptions.getDapParameters(), createLaunchContext(dapOptions, project, editorFile));

        if (project == null || parameters.isEmpty()) {
            return parameters;
        }

        DataContext dataContext = selectedFile == null
                ? null
                : SimpleDataContext.builder()
                        .add(CommonDataKeys.PROJECT, project)
                        .add(CommonDataKeys.VIRTUAL_FILE, selectedFile)
                        .build();

        Map<String, Object> expanded = new HashMap<>();
        for (Map.Entry<String, Object> entry : parameters.entrySet()) {
            expanded.put(
                    entry.getKey(),
                    expandDapValue(entry.getValue(), project, dataContext));
        }
        return expanded;
    }

    /**
     * Returns the values of {@code ${file}} and {@code ${workspaceFolder}} in the DAP parameters of the given
     * configuration (see {@link #getFile(DAPRunConfigurationOptions, Project, String)} and
     * {@link #getWorkspaceFolder(String, Project)}).
     *
     * @param dapOptions the options of the configuration.
     * @param project    the project, or null if it isn't known.
     * @param editorFile the path on disk of the file of the selected editor, which {@code ${file}} names when the
     *                   configuration has no file, or null.
     * @return the values of the variables of the DAP parameters, without those which have none.
     */
    @ApiStatus.Internal
    public static @NotNull LaunchContext createLaunchContext(@NotNull DAPRunConfigurationOptions dapOptions,
                                                             @Nullable Project project,
                                                             @Nullable String editorFile) {
        // The Debug Adapter doesn't know ~, nor the directory which a relative path is relative to
        return new LaunchContext(getFile(dapOptions, project, editorFile),
                getWorkspaceFolder(dapOptions.getResolvedWorkingDirectory(project), project));
    }

    private static Object expandDapValue(
            Object value,
            @NotNull Project project,
            @Nullable DataContext dataContext) {

        if (value instanceof String stringValue) {
            if (dataContext == null) {
                return resolveCommandLine(stringValue, project);
            }

            try {
                return MacroManager.getInstance()
                        .expandMacrosInString(stringValue, true, dataContext);
            } catch (Macro.ExecutionCancelledException e) {
                return stringValue;
            }
        }

        if (value instanceof Map<?, ?> map) {
            Map<String, Object> expanded = new HashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() instanceof String key) {
                    expanded.put(
                            key,
                            expandDapValue(entry.getValue(), project, dataContext));
                }
            }
            return expanded;
        }

        if (value instanceof List<?> list) {
            List<Object> expanded = new ArrayList<>();
            for (Object item : list) {
                expanded.add(expandDapValue(item, project, dataContext));
            }
            return expanded;
        }

        return value;
    }

    /**
     * Returns the file which {@code ${file}} names in the DAP parameters: the file of the configuration if one is set,
     * and otherwise, as in VS Code, the file of the selected editor, when that file is on disk.
     *
     * @param dapOptions the options of the configuration.
     * @param project    the project, or null if it isn't known.
     * @param editorFile the path on disk of the file of the selected editor (see {@link #getPathOnDisk(VirtualFile)}),
     *                   or null if the selected editor shows no file on disk, or there is none.
     * @return the file which {@code ${file}} names, or null if there is none.
     */
    @ApiStatus.Internal
    public static @Nullable String getFile(@NotNull DAPRunConfigurationOptions dapOptions,
                                           @Nullable Project project,
                                           @Nullable String editorFile) {
        String file = dapOptions.getResolvedFile(project);
        return StringUtils.isNotBlank(file) ? file : editorFile;
    }

    /**
     * Returns the path of the given file, as the debug adapter reads it, if the file is on disk: not a file of an
     * archive, nor one which only the IDE has, as the disassembly of a debug session.
     *
     * @param file the file, as the one of the selected editor, or null.
     * @return the path of the file on disk, or null if it isn't on disk.
     */
    @ApiStatus.Internal
    public static @Nullable String getPathOnDisk(@Nullable VirtualFile file) {
        return file != null && LocalFileSystem.PROTOCOL.equals(file.getFileSystem().getProtocol())
                ? FileUtil.toSystemDependentName(file.getPath())
                : null;
    }

    /**
     * Returns true if the DAP parameters of the given configuration use {@code ${file}} and nothing gives it a value:
     * the configuration has no file, and the selected editor shows no file on disk (see
     * {@link #getFile(DAPRunConfigurationOptions, Project, String)}). The debug adapter would then get {@code ${file}}
     * as it is.
     *
     * @param dapOptions the options of the configuration.
     * @param project    the project, or null if it isn't known.
     * @param editorFile the path on disk of the file of the selected editor, or null.
     * @return true if the DAP parameters use {@code ${file}} and nothing gives it a value, and false otherwise.
     */
    @ApiStatus.Internal
    public static boolean isFileUnresolved(@NotNull DAPRunConfigurationOptions dapOptions,
                                           @Nullable Project project,
                                           @Nullable String editorFile) {
        String parameters = dapOptions.getDapParameters();
        return parameters != null
                && parameters.contains(FILE_VARIABLE)
                && getFile(dapOptions, project, editorFile) == null;
    }

    /**
     * Returns true if the given command, which a run of the given configuration starts its debug adapter with, uses
     * {@code ${file}} and nothing gives it a value, as {@link #isFileUnresolved(DAPRunConfigurationOptions, Project,
     * String)} says of the DAP parameters. The debug adapter would then get {@code ${file}} as it is.
     *
     * @param command    the command which the run starts, as the run starts it, so that the check and the start
     *                   read the same one.
     * @param dapOptions the options of the configuration.
     * @param project    the project, or null if it isn't known.
     * @param editorFile the path on disk of the file of the selected editor, or null.
     * @return true if the command uses {@code ${file}} and nothing gives it a value, and false otherwise.
     */
    @ApiStatus.Internal
    public static boolean isFileUnresolvedInCommand(@NotNull String command,
                                                    @NotNull DAPRunConfigurationOptions dapOptions,
                                                    @Nullable Project project,
                                                    @Nullable String editorFile) {
        return command.contains(FILE_VARIABLE) && getFile(dapOptions, project, editorFile) == null;
    }

    /**
     * Returns the given command which starts a debug adapter with {@code ${file}} replaced by the given file, as it is:
     * the command is split at the spaces outside double quotes, so a command takes it as {@code "${file}"}, for a path
     * with a space to stay one argument. Without a file, {@code ${file}} stays as it is, as in the DAP parameters.
     *
     * @param command the command, with its macros expanded already, so that a {@code $} of the path stays as it is.
     * @param file    the file which {@code ${file}} names (see
     *                {@link #getFile(DAPRunConfigurationOptions, Project, String)}), or null if there is none.
     * @return the command with {@code ${file}} replaced.
     */
    @ApiStatus.Internal
    public static @NotNull String fillFileInCommand(@NotNull String command, @Nullable String file) {
        // As it is, unlike in the DAP parameters, whose JSON escapes the \ of a Windows path
        return StringUtils.isEmpty(file) ? command : command.replace(FILE_VARIABLE, file);
    }

    /**
     * Returns the folder which {@code ${workspaceFolder}} names in the DAP parameters: the working directory of the
     * configuration if one is set, and otherwise the project's directory. It doesn't follow the directory of the
     * configuration's file, where a Debug Adapter without a working directory runs (see
     * {@link #getWorkingDirectory(String, String, Project)}), so that a launch configuration keeps the
     * {@code ${workspaceFolder}} which a configuration created from a file had when it stored the project's directory
     * as its working directory.
     *
     * @param workingDirectory the working directory of the configuration, or null or blank if none is set.
     * @param project          the project, or null if it isn't known.
     * @return the folder which {@code ${workspaceFolder}} names, or null if there is none, as in the default project.
     */
    public static @Nullable String getWorkspaceFolder(@Nullable String workingDirectory,
                                                      @Nullable Project project) {
        if (StringUtils.isNotBlank(workingDirectory)) {
            return workingDirectory;
        }
        VirtualFile projectDir = project != null ? ProjectUtil.guessProjectDir(project) : null;
        return projectDir != null ? projectDir.getPath() : null;
    }

    /**
     * Returns the working directory of the Debug Adapter's process. A working directory set in the configuration wins.
     * Without one, the Debug Adapter runs in the directory of the configuration's file (the file itself when it is a
     * folder), so that it gets the environment of that directory, as with mise or direnv, and without a file in the
     * project's directory. A file whose directory isn't on disk, as one in an archive, gives the project's directory,
     * and a project's directory which isn't on disk, or the default project, gives none, so that the process still
     * starts.
     *
     * @param workingDirectory the working directory of the configuration, or null or blank if none is set.
     * @param file             the file of the configuration, or null or blank if it has none.
     * @param project          the project, or null if it isn't known.
     * @return the working directory of the Debug Adapter's process, or null if it has none.
     */
    public static @Nullable String getWorkingDirectory(@Nullable String workingDirectory,
                                                       @Nullable String file,
                                                       @Nullable Project project) {
        if (StringUtils.isNotBlank(workingDirectory)) {
            return workingDirectory;
        }
        String fileDirectory = getDirectoryOnDisk(file);
        if (fileDirectory != null) {
            return fileDirectory;
        }
        VirtualFile projectDir = project != null ? ProjectUtil.guessProjectDir(project) : null;
        // Not one in an archive, nor the one in memory of the light tests
        return projectDir != null && projectDir.isInLocalFileSystem() && isDirectoryOnDisk(projectDir.getPath())
                ? projectDir.getPath()
                : null;
    }

    /**
     * Returns the directory of the given file on disk: the file itself if it is a folder, and otherwise its parent.
     *
     * @param file the absolute path of the file, or null.
     * @return the directory of the file, or null if it isn't on disk.
     */
    private static @Nullable String getDirectoryOnDisk(@Nullable String file) {
        if (StringUtils.isBlank(file)) {
            return null;
        }
        if (isDirectoryOnDisk(file)) {
            // A folder to debug, such as a Go package
            return file;
        }
        try {
            Path parent = Path.of(file).getParent();
            return parent != null && isDirectoryOnDisk(parent.toString()) ? parent.toString() : null;
        } catch (InvalidPathException e) {
            return null;
        }
    }

    /**
     * Returns true if the given absolute path is a directory on disk.
     *
     * @param path the path.
     * @return true if the given absolute path is a directory on disk, and false otherwise.
     */
    private static boolean isDirectoryOnDisk(@NotNull String path) {
        try {
            Path directory = Path.of(path);
            return directory.isAbsolute() && Files.isDirectory(directory);
        } catch (InvalidPathException e) {
            return false;
        }
    }

    @Nullable
    public static String getValidPath(@Nullable String path) {
        if (path == null) {
            return null;
        }
        return path.replace("\\", "\\\\");
    }

    @NotNull
    public static Map<String, Object> getDapParameters(
            @Nullable String launchJson,
            @Nullable Map<String, String> context) {

        if (launchJson == null || StringUtils.isBlank(launchJson)) {
            return Collections.emptyMap();
        }

        launchJson = fillVariables(launchJson, context);

        Gson gson = new GsonBuilder()
                .registerTypeAdapter(
                        new TypeToken<Map<String, Object>>() {}.getType(),
                        new IntegerPreservingMapDeserializer())
                .create();

        Type mapType = new TypeToken<Map<String, Object>>() {}.getType();
        Map<String, Object> parameters = gson.fromJson(launchJson, mapType);
        // The JSON null has no parameters
        return parameters != null ? parameters : Collections.emptyMap();
    }

    /**
     * Returns the given DAP parameters (JSON) with their variables, as {@code ${file}}, replaced by their values in
     * the given context, as the run sends them. A variable without a value stays as it is.
     *
     * @param launchJson the DAP parameters (JSON).
     * @param context    the values of the variables ({@link LaunchContext}), or null.
     * @return the DAP parameters with their variables filled in.
     */
    @ApiStatus.Internal
    public static @NotNull String fillVariables(@NotNull String launchJson,
                                                @Nullable Map<String, String> context) {
        if (context == null) {
            return launchJson;
        }
        String filled = launchJson;
        for (Map.Entry<String, String> entry : context.entrySet()) {
            String value = entry.getValue();
            if (!StringUtils.isEmpty(value)) {
                filled = filled.replace(entry.getKey(), value);
            }
        }
        return filled;
    }

    /**
     * Returns the key of a reference into the DAP parameters which the Address and the Port of an attach take: {@code $}
     * and the key, with {@code .} for a value of a nested object, as {@code $port} or {@code $connect.host}, or the same
     * in braces, as {@code ${port}}, as LSP4IJ writes its other placeholders.
     *
     * @param value the value of the field.
     * @return the key, or null if the value is no reference but the address or the port itself.
     */
    public static @Nullable String getParameterKey(@Nullable String value) {
        if (value == null || StringUtils.isBlank(value) || value.charAt(0) != '$') {
            return null;
        }
        if (value.startsWith("${") && value.endsWith("}")) {
            return value.substring(2, value.length() - 1);
        }
        return value.substring(1);
    }

    /**
     * Returns the value of the given key in the DAP parameters, following the {@code .} of a nested object, or null if
     * the parameters have no such value.
     */
    private static @Nullable Object getParameter(@NotNull String key, @NotNull Map<String, Object> parameters) {
        Object current = parameters;
        for (var part : key.split("[.]")) {
            if (!(current instanceof Map<?, ?> map)) {
                return null;
            }
            current = map.get(part);
        }
        return current;
    }

    @NotNull
    public static String resolveAttachAddress(
            @Nullable String attachAddress,
            @NotNull Map<String, Object> parameters) {

        if (attachAddress == null || StringUtils.isBlank(attachAddress)) {
            return "";
        }

        String key = getParameterKey(attachAddress);
        if (key != null) {
            Object value = getParameter(key, parameters);
            return value != null ? value.toString() : "?";
        }

        return attachAddress;
    }

    public static int resolveAttachPort(
            @Nullable String attachPort,
            Map<String, Object> parameters) {

        if (attachPort == null || StringUtils.isBlank(attachPort)) {
            return -1;
        }

        String key = getParameterKey(attachPort);
        if (key != null) {
            Object value = getParameter(key, parameters);
            if (value instanceof Double port) {
                return port.intValue();
            }
            if (value instanceof Float port) {
                return port.intValue();
            }
            if (value instanceof Long port) {
                return port.intValue();
            }
            if (value instanceof Integer port) {
                return port;
            }
            return -1;
        }

        try {
            return Integer.parseInt(attachPort);
        } catch (Exception e) {
            // Do nothing.
        }

        return -1;
    }
}
