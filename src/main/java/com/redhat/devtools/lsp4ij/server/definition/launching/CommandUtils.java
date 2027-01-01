/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.PathEnvironmentVariableUtil;
import com.intellij.execution.util.ProgramParametersUtil;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Command utilities.
 */
public class CommandUtils {

    // The executable extensions of Windows when the environment has no PATHEXT
    private static final String WINDOWS_DEFAULT_PATHEXT = ".COM;.EXE;.BAT;.CMD";

    // An input of the command, which the user or the installer of the language server fills in (#2368)
    private static final String INPUT_PREFIX = "${input:";
    private static final Pattern INPUT_REFERENCE = Pattern.compile("\\$\\{input:([^}]*)}");

    /**
     * Returns the commands to execute with {@link Process} from the given commandline.
     *
     * @param commandLine the command line.
     *
     * @return the commands to execute with {@link Process} from the given commandline.
     */
    @NotNull
    public static List<String> createCommands(@NotNull String commandLine) {
        List<String> commands = new ArrayList<>();
        StringBuilder commandPart = new StringBuilder();
        boolean inString = false;
        for (int i = 0; i < commandLine.length(); i++) {
            char c = commandLine.charAt(i);
            switch(c) {
                case '"':
                    inString = !inString;
                    break;
                case ' ':
                    if (inString) {
                        commandPart.append(c);
                    } else {
                        addArg(commandPart, commands);
                        commandPart.setLength(0);
                    }
                    break;
                default:
                    commandPart.append(c);
                    break;
            }
        }
        if (commandPart.length() > 0) {
            addArg(commandPart, commands);
            commandPart.setLength(0);
        }
        return commands;
    }

    private static void addArg(StringBuilder commandPart, List<String> commands) {
        String arg = commandPart.toString().trim();
        if (!arg.isEmpty()) {
            commands.add(arg);
        }
    }

    /**
     * Creates a {@link GeneralCommandLine} from the given command line and environment settings.
     *
     * @param commandLine the command line string to execute.
     * @param userEnvironmentVariables explicitly configured user environment variables.
     * @param includeSystemEnvironmentVariables whether to inherit system environment variables.
     * @return the initialized command line.
     */
    @NotNull
    public static GeneralCommandLine createCommandLine(@NotNull String commandLine,
                                                       @NotNull Map<String, String> userEnvironmentVariables,
                                                       boolean includeSystemEnvironmentVariables) {
        return createCommandLine(commandLine, null, userEnvironmentVariables, includeSystemEnvironmentVariables);
    }

    /**
     * Creates a {@link GeneralCommandLine} from the given command line, working directory and environment settings.
     * With a working directory, the executable is looked up as the process starts, in the environment that the
     * process gets there, see {@link WorkingDirectoryCommandLine}.
     *
     * @param commandLine the command line string to execute.
     * @param workingDir the working directory, or null if unspecified.
     * @param userEnvironmentVariables explicitly configured user environment variables.
     * @param includeSystemEnvironmentVariables whether to inherit system environment variables.
     * @return the initialized command line.
     */
    @NotNull
    public static GeneralCommandLine createCommandLine(@NotNull String commandLine,
                                                       @Nullable String workingDir,
                                                       @NotNull Map<String, String> userEnvironmentVariables,
                                                       boolean includeSystemEnvironmentVariables) {
        GeneralCommandLine generalCommandLine = new WorkingDirectoryCommandLine(CommandUtils.createCommands(commandLine));
        if (includeSystemEnvironmentVariables) {
            generalCommandLine.withEnvironment(EnvironmentUtil.getEnvironmentMap());
        }
        // After the system variables, which they override. The command line's map ignores the case of a name on
        // Windows, as Windows does.
        generalCommandLine.withEnvironment(userEnvironmentVariables);
        if (workingDir != null && !workingDir.isBlank()) {
            generalCommandLine.setWorkDirectory(workingDir);
        }
        return generalCommandLine;
    }

    /**
     * Looks up the executable of a command line with a working directory in the PATH of the environment that its
     * process gets there, so that the tool which the directory provides, as with mise or direnv, is the one that
     * starts. A command line without a working directory, or whose executable is a path, is left as it is.
     * <p>
     * This is for a command line that a plugin creates. The platform lets plugins customize the environment of a
     * process for its working directory ({@code CommandLineEnvCustomizer}) when the process starts, but it looks up
     * the executable before that, in the PATH given to the command line only.
     * {@link GeneralCommandLine#getEffectiveEnvironment()} is the environment that the process gets, with those
     * customizations, so the customizers run for the lookup, and again when the process starts. A
     * {@link WorkingDirectoryCommandLine}, which LSP4IJ creates, looks up its executable as its process starts instead,
     * and is left as it is.
     * <p>
     * On Windows, the executable is looked up as Windows does, see {@link #findInWindowsPath(String, String, String)}.
     *
     * @param commandLine the command line.
     */
    @ApiStatus.Internal
    public static void resolveExecutable(@NotNull GeneralCommandLine commandLine) {
        if (commandLine.getWorkDirectory() == null || commandLine instanceof WorkingDirectoryCommandLine) {
            // No directory to take the environment from, or a command line which looks it up as it starts
            return;
        }
        String executable = getExecutable(commandLine);
        if (executable == null) {
            // No executable, as for a command without parts: the platform reports it when the process starts
            return;
        }
        if (isPath(executable)) {
            // A path to the executable, which the platform doesn't look up either. Checked before the environment,
            // whose customizers it would run for nothing.
            return;
        }
        File found = findExecutable(executable, commandLine.getEffectiveEnvironment());
        if (found != null) {
            commandLine.setExePath(found.getPath());
        }
    }

    /**
     * Returns the executable of the command line, or null if it has none, as a command without parts. The platform
     * annotates {@link GeneralCommandLine#getExePath()} with {@code @NotNull}, and its instrumented build throws an
     * {@link IllegalStateException} there when no executable is set.
     */
    static @Nullable String getExecutable(@NotNull GeneralCommandLine commandLine) {
        try {
            String executable = commandLine.getExePath();
            return StringUtil.isEmptyOrSpaces(executable) ? null : executable;
        } catch (IllegalStateException noExecutable) {
            return null;
        }
    }

    /**
     * Returns true if the executable is a path, which the platform doesn't look up either. Windows takes '/' as a
     * separator too.
     */
    private static boolean isPath(@NotNull String executable) {
        return executable.indexOf('/') != -1 || executable.indexOf(File.separatorChar) != -1;
    }

    /**
     * Looks up an executable in the PATH of the environment of a process.
     *
     * @param executable  the executable of the command line.
     * @param environment the environment of the process.
     * @return the executable, or null if it is a path, or none is found.
     */
    @ApiStatus.Internal
    public static @Nullable File findExecutable(@NotNull String executable, @NotNull Map<String, String> environment) {
        if (isPath(executable)) {
            return null;
        }
        String path = getVariable(environment, "PATH");
        if (path == null) {
            return null;
        }
        return SystemInfo.isWindows
                ? findInWindowsPath(executable, path, getVariable(environment, "PATHEXT"))
                : findInPath(executable, path);
    }

    /**
     * Returns the variable of the environment. Windows ignores the case of its name, and the environment of a
     * {@link ProcessBuilder} keeps the case that the name has, such as {@code Path}.
     */
    @ApiStatus.Internal
    public static @Nullable String getVariable(@NotNull Map<String, String> environment, @NotNull String name) {
        String value = environment.get(name);
        if (value != null || !SystemInfo.isWindows) {
            return value;
        }
        return environment.entrySet().stream()
                .filter(variable -> variable.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    /**
     * Looks up an executable in the given PATH as Windows does. A name without one of the executable extensions of
     * PATHEXT, such as {@code node} or {@code npx}, is looked up with each of them, directory by directory, so that
     * {@code node.exe} or {@code npx.cmd} is found, and not the shell script without an extension that Node.js ships
     * next to {@code npx.cmd}, which Windows can't start. A name with one of them is looked up as it is.
     * <p>
     * The platform's own lookup finds the exact name only, so a command such as {@code node} would otherwise be left to
     * Windows, which looks it up in the IDE's PATH, and not in the PATH of the working directory's environment.
     *
     * @param executable the name of the executable, without a path.
     * @param path       the PATH to look it up in.
     * @param pathExt    the PATHEXT of the environment, or null for the default executable extensions of Windows.
     * @return the executable, or null if none is found.
     */
    static @Nullable File findInWindowsPath(@NotNull String executable,
                                            @NotNull String path,
                                            @Nullable String pathExt) {
        if (hasWindowsExecutableExtension(executable, pathExt)) {
            return findInPath(executable, path);
        }
        List<String> extensions = getWindowsExecutableExtensions(pathExt);
        return PathEnvironmentVariableUtil.getPathDirs(path).stream()
                .map(File::new)
                .filter(File::isAbsolute)
                .flatMap(directory -> extensions.stream().map(extension -> new File(directory, executable + extension)))
                .filter(File::isFile)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns true if the name of the executable ends with one of the executable extensions of Windows, as
     * {@code node.exe} or {@code npx.cmd}.
     *
     * @param executable the name of the executable.
     * @param pathExt    the PATHEXT of the environment, or null for the default executable extensions of Windows.
     * @return true if the name ends with one of the executable extensions and false otherwise.
     */
    static boolean hasWindowsExecutableExtension(@NotNull String executable, @Nullable String pathExt) {
        return getWindowsExecutableExtensions(pathExt).stream()
                .anyMatch(extension -> StringUtil.endsWithIgnoreCase(executable, extension));
    }

    /**
     * Returns the given name of an executable without its executable extension of Windows, as {@code node} for
     * {@code node.exe}, which {@link #findExecutable} finds too, and which the other operating systems have. On them,
     * the name stays as it is.
     *
     * @param executable  the name of the executable.
     * @param environment the environment of the process.
     * @return the name without the extension.
     */
    @ApiStatus.Internal
    public static @NotNull String withoutWindowsExecutableExtension(@NotNull String executable,
                                                                    @NotNull Map<String, String> environment) {
        return SystemInfo.isWindows && hasWindowsExecutableExtension(executable, getVariable(environment, "PATHEXT"))
                ? executable.substring(0, executable.lastIndexOf('.'))
                : executable;
    }

    /**
     * Returns the executable extensions of Windows, in lower case, in the order of the given PATHEXT, or the default
     * ones without it.
     */
    private static @NotNull List<String> getWindowsExecutableExtensions(@Nullable String pathExt) {
        return StringUtil.split(pathExt != null ? pathExt : WINDOWS_DEFAULT_PATHEXT, ";", true, true)
                .stream()
                .filter(extension -> extension.startsWith("."))
                .map(extension -> extension.toLowerCase(Locale.ROOT))
                .toList();
    }

    /**
     * Looks up an executable in the given PATH: the file of that name that can be executed in the first of its
     * directories which has one, as {@code PathEnvironmentVariableUtil.findInPath} does. IntelliJ 2026.3 schedules
     * {@code findInPath} for removal, and the {@code findFirst} which replaces it is experimental, and new in 2026.3.
     *
     * @param executable the name of the executable, without a path.
     * @param path       the PATH to look it up in.
     * @return the executable, or null if none is found.
     */
    static @Nullable File findInPath(@NotNull String executable, @NotNull String path) {
        return PathEnvironmentVariableUtil.getPathDirs(path).stream()
                .map(File::new)
                .filter(directory -> directory.isAbsolute() && directory.isDirectory())
                .map(directory -> new File(directory, executable))
                .filter(file -> file.isFile() && file.canExecute())
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the resolved command line with expanded macros.
     *
     * @param project the project.
     * @return the resolved command line with expanded macros.
     * @see <a href="https://www.jetbrains.com/help/idea/built-in-macros.html">Built In Macro</a>
     */
    public static String resolveCommandLine(@NotNull String commandLine, @Nullable Project project) {
        var nonNullProject = project!= null ? project : ProjectManager.getInstance().getDefaultProject();
        return ProgramParametersUtil.expandPathAndMacros(commandLine, null, nonNullProject);
    }

    /**
     * Returns the ids of the inputs which the given command takes as {@code ${input:id}}, each once, in the order in
     * which the command first takes them.
     *
     * @param commandLine the command line.
     * @return the ids of the inputs which the command takes, empty if it takes none.
     */
    public static @NotNull Set<String> getInputReferences(@NotNull String commandLine) {
        return INPUT_REFERENCE.matcher(commandLine).results()
                .map(reference -> reference.group(1))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Returns the command line with each {@code ${input:id}} replaced with the value of its input, before the macros
     * of the command are expanded, so that a value can have macros such as {@code $USER_HOME$}. An argument which
     * takes an optional input that is empty is left out entirely, as {@code --definitions=${input:definitions}}: the
     * arguments are told apart as {@link #createCommands(String)} does, at the spaces outside double quotes, and an
     * argument in double quotes is left out with its quotes. A command without inputs is returned as it is.
     *
     * @param commandLine the command line.
     * @param inputs      the inputs of the language server.
     * @param values      the values of the inputs, by their id.
     * @return the command line with its inputs replaced.
     * @throws CannotStartProcessException if the command takes an input which the language server doesn't have, or a
     *                                     required input which is empty: the language server can't start then.
     */
    public static @NotNull String resolveInputs(@NotNull String commandLine,
                                                @NotNull List<UserDefinedInput> inputs,
                                                @NotNull Map<String, String> values) throws CannotStartProcessException {
        if (!commandLine.contains(INPUT_PREFIX)) {
            return commandLine;
        }
        Map<String, UserDefinedInput> inputsById = byId(inputs);
        for (String id : getInputReferences(commandLine)) {
            UserDefinedInput input = inputsById.get(id);
            if (input == null) {
                throw new CannotStartProcessException(LanguageServerBundle.message("language.server.input.undeclared",
                        UserDefinedInput.reference(id)));
            }
            if (!input.optional() && isEmptyInputValue(values.get(id))) {
                throw new CannotStartProcessException(LanguageServerBundle.message(input.filledByInstaller()
                        ? "language.server.input.empty.installer"
                        : "language.server.input.empty", input.description()));
            }
        }
        return withInputs(commandLine, inputsById, values);
    }

    /**
     * Returns the command line with its inputs replaced, as {@link #resolveInputs(String, List, Map)} does, but
     * without refusing any: an input which the language server doesn't have, or a required input which is empty,
     * stays as {@code ${input:id}}, as the preview of the command shows it while the user fills the inputs in.
     *
     * @param commandLine the command line.
     * @param inputs      the inputs of the language server.
     * @param values      the values of the inputs, by their id.
     * @return the command line with the inputs which have a value replaced.
     */
    public static @NotNull String withInputs(@NotNull String commandLine,
                                             @NotNull List<UserDefinedInput> inputs,
                                             @NotNull Map<String, String> values) {
        if (!commandLine.contains(INPUT_PREFIX)) {
            return commandLine;
        }
        return withInputs(commandLine, byId(inputs), values);
    }

    /**
     * Returns true if the given value of an input counts as empty: none, or only spaces.
     *
     * @param value the value of an input, or null if it has none.
     * @return true if the value counts as empty.
     */
    public static boolean isEmptyInputValue(@Nullable String value) {
        return value == null || value.isBlank();
    }

    private static @NotNull Map<String, UserDefinedInput> byId(@NotNull List<UserDefinedInput> inputs) {
        // The first of two inputs with the same id, as a template keeps it
        return inputs.stream().collect(Collectors.toMap(UserDefinedInput::id, Function.identity(), (first, second) -> first));
    }

    private static @NotNull String withInputs(@NotNull String commandLine,
                                              @NotNull Map<String, UserDefinedInput> inputsById,
                                              @NotNull Map<String, String> values) {
        List<Argument> arguments = splitArguments(commandLine);
        StringBuilder resolved = new StringBuilder();
        int previousEnd = 0;
        boolean kept = false;
        for (Argument argument : arguments) {
            // An argument which is left out takes the spaces before it along, and the first argument which is kept has
            // the spaces before the first argument of the command, so that the command keeps its spacing
            String spaces = kept
                    ? commandLine.substring(previousEnd, argument.start())
                    : commandLine.substring(0, arguments.get(0).start());
            previousEnd = argument.end();
            String replaced = replaceInputs(commandLine.substring(argument.start(), argument.end()), inputsById, values);
            if (replaced != null) {
                resolved.append(spaces).append(replaced);
                kept = true;
            }
        }
        return resolved.append(commandLine.substring(previousEnd)).toString();
    }

    /**
     * Returns the argument with each {@code ${input:id}} replaced with the value of its input, or null if the argument
     * takes an optional input which is empty, and so is left out. An input which the language server doesn't have, or
     * a required input which is empty, stays as it is written.
     */
    private static @Nullable String replaceInputs(@NotNull String argument,
                                                  @NotNull Map<String, UserDefinedInput> inputsById,
                                                  @NotNull Map<String, String> values) {
        if (!argument.contains(INPUT_PREFIX)) {
            return argument;
        }
        boolean leftOut = INPUT_REFERENCE.matcher(argument).results().anyMatch(reference -> {
            UserDefinedInput input = inputsById.get(reference.group(1));
            return input != null && input.optional() && isEmptyInputValue(values.get(input.id()));
        });
        if (leftOut) {
            return null;
        }
        return INPUT_REFERENCE.matcher(argument).replaceAll(reference -> {
            String value = inputsById.containsKey(reference.group(1)) ? values.get(reference.group(1)) : null;
            return Matcher.quoteReplacement(isEmptyInputValue(value) ? reference.group() : value);
        });
    }

    /**
     * Where an argument of a command line starts and ends.
     */
    private record Argument(int start, int end) {
    }

    /**
     * Returns where each argument of the command line starts and ends, as {@link #createCommands(String)} tells them
     * apart: at the spaces outside double quotes, which stay in the argument here.
     */
    private static @NotNull List<Argument> splitArguments(@NotNull String commandLine) {
        List<Argument> arguments = new ArrayList<>();
        boolean inString = false;
        int start = -1;
        for (int i = 0; i < commandLine.length(); i++) {
            char c = commandLine.charAt(i);
            if (c == ' ' && !inString) {
                if (start != -1) {
                    arguments.add(new Argument(start, i));
                    start = -1;
                }
            } else {
                if (start == -1) {
                    start = i;
                }
                if (c == '"') {
                    inString = !inString;
                }
            }
        }
        if (start != -1) {
            arguments.add(new Argument(start, commandLine.length()));
        }
        return arguments;
    }

    /**
     * Returns the given command line or path with the paths of the application's path macros written as those macros,
     * as {@code $USER_HOME$} for the user's home, also inside a longer text: as the storage of the application saves
     * it. The storage expands the path macros of the settings when it loads them, so that a command which an installer
     * gave as {@code "$USER_HOME$/.lsp4ij/lsp/clangd/bin/clangd"} would show, and export, with the path of the user's
     * home; {@link #resolveCommandLine(String, Project)} expands the macros again when the server starts.
     *
     * @param text the command line or path, or null.
     * @return the given command line or path with the paths of the application's path macros written as those macros.
     */
    public static @Nullable String collapsePathMacros(@Nullable String text) {
        return text != null ? PathMacroManager.getInstance(ApplicationManager.getApplication()).collapsePath(text, true) : null;
    }

}
