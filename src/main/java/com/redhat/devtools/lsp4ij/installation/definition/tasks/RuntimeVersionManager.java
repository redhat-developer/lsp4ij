/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.PathEnvironmentVariableUtil;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.execution.process.ProcessOutput;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.SystemProperties;
import com.intellij.util.ThreeState;
import com.intellij.util.text.VersionComparatorUtil;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A version manager, mise or asdf, whose shim of a tool, as {@code node}, runs the version of the tool that the
 * directory where it runs sets, and fails in a directory which sets none (#2501). When the program that a
 * {@code checkRuntime} task runs is one of its shims, the message of the failed check offers to set a version of the
 * tool for the project, with the version manager: the newest version that the version manager has installed.
 */
enum RuntimeVersionManager {

    MISE("mise", "mise", "MISE_DATA_DIR", "https://mise.jdx.dev/"),
    ASDF("asdf", ".asdf", "ASDF_DATA_DIR", "https://asdf-vm.com/");

    private static final Logger LOGGER = LoggerFactory.getLogger(RuntimeVersionManager.class);
    // The name of a distribution before its version, as temurin- in asdf-java's temurin-21.0.1+12.0.LTS
    private static final Pattern DISTRIBUTION = Pattern.compile("^\\D*?-(?=\\d)");
    // How long a command of the version manager may run, as one which lists the installed versions
    static final int TIMEOUT_MILLIS = 30_000;
    private static final Pattern VERSION = Pattern.compile("(\\d+)\\.(\\d+)");
    // How a shim fails in a directory which sets no version of its tool, as mise's "No version is set for shim: rdbg"
    // and asdf's "No version is set for command rdbg"
    private static final String NO_VERSION_SET = "No version is set for ";

    private final @NotNull String id;
    private final @NotNull String dataDirName;
    private final @NotNull String dataDirVariable;
    private final @NotNull String url;

    RuntimeVersionManager(@NotNull String id,
                          @NotNull String dataDirName,
                          @NotNull String dataDirVariable,
                          @NotNull String url) {
        this.id = id;
        this.dataDirName = dataDirName;
        this.dataDirVariable = dataDirVariable;
        this.url = url;
    }

    /**
     * Returns the name of the version manager, which is also the name of its program, and its key in the
     * {@code versionManagers} of a {@code checkRuntime} task.
     *
     * @return the name of the version manager.
     */
    @NotNull String getId() {
        return id;
    }

    /**
     * Returns the URL of the documentation of the version manager.
     *
     * @return the URL of the documentation of the version manager.
     */
    @NotNull String getUrl() {
        return url;
    }

    /**
     * Returns the version manager whose shim the given file is, or null if it is no shim: a shim is in the
     * {@code shims} directory of the data directory of its version manager, which its environment variable gives, as
     * {@code MISE_DATA_DIR}, or else whose name is the default one, as {@code ~/.local/share/mise} or {@code ~/.asdf}.
     *
     * @param program     the file of the program, as the PATH finds it.
     * @param environment the environment, which has the data directories of the version managers that set one.
     * @return the version manager whose shim the program is, or null.
     */
    static @Nullable RuntimeVersionManager ofShim(@NotNull Path program, @NotNull Map<String, String> environment) {
        Path shims = program.toAbsolutePath().normalize().getParent();
        if (shims == null || shims.getFileName() == null || !"shims".equals(shims.getFileName().toString())) {
            return null;
        }
        Path dataDir = shims.getParent();
        if (dataDir == null || dataDir.getFileName() == null) {
            return null;
        }
        for (var manager : values()) {
            // Windows ignores the case of the name of a variable, which the environment of a process keeps
            String configured = CommandUtils.getVariable(environment, manager.dataDirVariable);
            if (configured != null && !configured.isBlank() && samePath(dataDir, configured)) {
                return manager;
            }
        }
        String name = dataDir.getFileName().toString();
        return Arrays.stream(values())
                .filter(manager -> manager.dataDirName.equals(name))
                .findFirst()
                .orElse(null);
    }

    private static boolean samePath(@NotNull Path path, @NotNull String other) {
        try {
            return path.equals(Path.of(other).toAbsolutePath().normalize());
        } catch (InvalidPathException e) {
            return false;
        }
    }

    /**
     * Returns the file of the given program which the PATH of the given environment finds, which can run, with the
     * executable extensions of Windows, or the program itself when it is a path, or null when none is found.
     *
     * @param program     the program, as {@code node} or the path of a {@code node}.
     * @param environment the environment.
     * @return the file of the program, or null.
     */
    static @Nullable Path findProgram(@NotNull String program, @NotNull Map<String, String> environment) {
        try {
            if (program.contains("/") || program.contains("\\")) {
                Path path = Path.of(program);
                return Files.isRegularFile(path) ? path : null;
            }
            List<String> names = new ArrayList<>();
            if (SystemInfo.isWindows) {
                // Before the program itself, which can be a script for Git Bash next to the one which Windows runs, as
                // a shim of mise
                String pathExt = Objects.requireNonNullElse(CommandUtils.getVariable(environment, "PATHEXT"),
                        ".COM;.EXE;.BAT;.CMD");
                Arrays.stream(pathExt.split(";"))
                        .filter(extension -> !extension.isBlank())
                        .forEach(extension -> names.add(program + extension.toLowerCase()));
            }
            names.add(program);
            // As Path on Windows, whose environment of a process keeps the case of the name of a variable
            String path = CommandUtils.getVariable(environment, "PATH");
            if (path == null) {
                return null;
            }
            for (String directory : PathEnvironmentVariableUtil.getPathDirs(path)) {
                for (String name : names) {
                    Path candidate = Path.of(directory, name);
                    // As the lookup of a command does: a file which can't run isn't the program
                    if (Files.isRegularFile(candidate) && (SystemInfo.isWindows || Files.isExecutable(candidate))) {
                        return candidate;
                    }
                }
            }
        } catch (InvalidPathException e) {
            // A PATH entry or a program which is no path
        }
        return null;
    }

    /**
     * Returns the program of this version manager, which the PATH of the given environment finds, or else the one in
     * the directory where its installer puts it, or null when none is found.
     *
     * @param environment the environment.
     * @return the program of this version manager, or null.
     */
    @Nullable Path findExecutable(@NotNull Map<String, String> environment) {
        Path executable = findProgram(id, environment);
        if (executable != null) {
            return executable;
        }
        String home = SystemProperties.getUserHome();
        Path installed = switch (this) {
            case MISE -> Path.of(home, ".local", "bin", SystemInfo.isWindows ? "mise.exe" : "mise");
            case ASDF -> Path.of(home, ".asdf", "bin", "asdf");
        };
        return Files.isRegularFile(installed) ? installed : null;
    }

    /**
     * Returns the versions of the given tool which this version manager has installed, as its command lists them in
     * the given directory, or an empty list when it lists none or fails.
     *
     * @param executable  the program of this version manager.
     * @param tool        the name of the tool for this version manager, as {@code node} for mise and {@code nodejs}
     *                    for asdf.
     * @param directory   the directory where the command runs.
     * @param environment the environment of the command.
     * @return the installed versions of the tool.
     */
    @NotNull List<String> installedVersions(@NotNull Path executable,
                                            @NotNull String tool,
                                            @NotNull Path directory,
                                            @NotNull Map<String, String> environment) {
        var output = run(this == MISE
                        ? List.of(executable.toString(), "ls", "--installed", "--json", tool)
                        : List.of(executable.toString(), "list", tool),
                directory, environment);
        if (output == null) {
            return List.of();
        }
        if (output.isTimeout() || output.getExitCode() != 0) {
            // As a mise config which isn't trusted, or a plugin of asdf which fails: no action can set a version then
            LOGGER.info(id + " didn't list the versions of " + tool + " in " + directory + ": "
                    + (output.isTimeout() ? "it didn't end in time" : "it exited with " + output.getExitCode()));
            return List.of();
        }
        return this == MISE ? parseMiseVersions(output.getStdout(), tool) : parseAsdfVersions(output.getStdout());
    }

    /**
     * Returns whether the given directory sets no version of the given tool, as this version manager says: yes, no if
     * it sets one, or unsure if the version manager doesn't say it, as when it fails or doesn't end in time. The error
     * of a shim doesn't tell it: a shim of asdf, and of mise before October 2026, says that no version is set also when
     * the one which is set doesn't have its program, so that another version would replace the one of the project
     * (#2865).
     *
     * @param executable  the program of this version manager.
     * @param tool        the name of the tool for this version manager.
     * @param directory   the directory where the command runs.
     * @param environment the environment of the command.
     * @return whether the directory sets no version of the tool.
     */
    @NotNull ThreeState setsNoVersion(@NotNull Path executable,
                          @NotNull String tool,
                          @NotNull Path directory,
                          @NotNull Map<String, String> environment) {
        var output = run(this == MISE
                        ? List.of(executable.toString(), "ls", "--current", "--json", tool)
                        : List.of(executable.toString(), "current", tool),
                directory, environment);
        // asdf exits with an error also when it says that no version is set
        return output == null || output.isTimeout() || this == MISE && output.getExitCode() != 0
                ? ThreeState.UNSURE : saysNoVersion(this == MISE ? output.getStdout()
                // Where asdf before 0.16 says that no version is set, or that the one which is set isn't installed
                : output.getStdout() + "\n" + output.getStderr(), tool);
    }

    /**
     * Returns what the given output of the command of {@link #setsNoVersion} says: mise lists the versions which are
     * set in a JSON array, and asdf writes a line with the tool, whose version and source are {@code ______} when none
     * is set.
     */
    @NotNull ThreeState saysNoVersion(@NotNull String output, @NotNull String tool) {
        if (this == MISE) {
            String versions = output.replaceAll("\\s", "");
            return "[]".equals(versions) ? ThreeState.YES
                    : versions.startsWith("[") ? ThreeState.NO : ThreeState.UNSURE;
        }
        return output.contains("______") ? ThreeState.YES
                : Pattern.compile("(?m)^" + Pattern.quote(tool) + "\\s+\\S").matcher(output).find() ? ThreeState.NO
                : ThreeState.UNSURE;
    }

    /**
     * Returns the file of the program which the given shim runs in the given directory, as the {@code which} of this
     * version manager says, or null if no version which is set there has it, or if it fails: running the shim doesn't
     * tell it, as mise then runs the program of the system, if there is one, and the program can be one which waits
     * for its client.
     *
     * @param executable  the program of this version manager.
     * @param shim        the file of the shim.
     * @param directory   the directory where the command runs.
     * @param environment the environment of the command.
     * @return the file of the program, or null.
     */
    @Nullable String which(@NotNull Path executable,
                           @NotNull Path shim,
                           @NotNull Path directory,
                           @NotNull Map<String, String> environment) {
        return which(executable, shim, directory, environment, TIMEOUT_MILLIS, null);
    }

    /**
     * Returns the file of the program which the given shim runs, as {@link #which(Path, Path, Path, Map)} does, or null
     * if the version manager doesn't say it in the given time, or before the given indicator is cancelled.
     */
    @Nullable String which(@NotNull Path executable,
                           @NotNull Path shim,
                           @NotNull Path directory,
                           @NotNull Map<String, String> environment,
                           int timeoutMillis,
                           @Nullable ProgressIndicator indicator) {
        String name = shim.getFileName().toString();
        if (SystemInfo.isWindows) {
            // As ruby-lsp of ruby-lsp.cmd
            name = name.replaceFirst("(?i)\\.(exe|cmd|bat)$", "");
        }
        var output = run(List.of(executable.toString(), "which", name), directory, environment, timeoutMillis,
                indicator);
        return output == null || output.isTimeout() || output.isCancelled() || output.getExitCode() != 0
                || output.getStdout().isBlank()
                ? null : output.getStdout().strip();
    }

    /**
     * Returns true if the given directory sets the given version of the given tool, as this version manager says, and
     * false if it sets another one, as in a directory with a version of its own, or if the version manager fails.
     */
    boolean setsVersion(@NotNull Path executable,
                        @NotNull String tool,
                        @NotNull String version,
                        @NotNull Path directory,
                        @NotNull Map<String, String> environment) {
        var output = run(this == MISE
                        ? List.of(executable.toString(), "ls", "--current", "--json", tool)
                        : List.of(executable.toString(), "current", tool),
                directory, environment);
        if (output == null || output.isTimeout() || output.getExitCode() != 0) {
            return false;
        }
        return this == MISE ? parseMiseVersions(output.getStdout(), tool).contains(version)
                : output.getStdout().lines().map(line -> List.of(line.strip().split("\\s+")))
                .anyMatch(words -> words.size() > 1 && tool.equals(words.get(0)) && version.equals(words.get(1)));
    }

    /**
     * Returns the version of the given tool which the given output of a shim of this version manager names, as one
     * which has the program of the shim, when the shim says that no version is set, or null if it names none or failed
     * for another reason (#2865). mise names it in the command which sets it, as {@code mise use -g ruby@4.0.9}, and
     * asdf in a line, as {@code ruby 4.0.9}. Whether the directory sets none is what {@link #setsNoVersion} says.
     *
     * @param output the output of the shim which failed.
     * @param tool   the name of the tool for this version manager.
     * @return the newest version which the output names, or null.
     */
    @Nullable String versionToSet(@NotNull String output, @NotNull String tool) {
        if (!output.contains(NO_VERSION_SET)) {
            return null;
        }
        var version = Pattern.compile(this == MISE
                ? "mise use -g " + Pattern.quote(tool) + "@([^`\\s]+)"
                : "(?m)^" + Pattern.quote(tool) + " (\\S+)\\s*$");
        return newest(version.matcher(output).results().map(named -> named.group(1)).toList());
    }

    /**
     * Returns the command which sets the given version of the given tool for the directory where it runs: mise's
     * {@code mise use node@22.11.0}, which writes it in the {@code mise.toml} of the directory, or asdf's
     * {@code asdf set nodejs 22.11.0}, which writes it in its {@code .tool-versions}, or {@code asdf local} before
     * asdf 0.16, which has no {@code set}.
     *
     * @param executable  the program of this version manager.
     * @param tool        the name of the tool for this version manager.
     * @param version     the version.
     * @param directory   the directory where the command runs, which asks asdf for its version.
     * @param environment the environment of the command.
     * @return the command which sets the version.
     */
    @NotNull List<String> useCommand(@NotNull Path executable,
                                     @NotNull String tool,
                                     @NotNull String version,
                                     @NotNull Path directory,
                                     @NotNull Map<String, String> environment) {
        if (this == MISE) {
            return List.of(executable.toString(), "use", tool + "@" + version);
        }
        var output = run(List.of(executable.toString(), "--version"), directory, environment);
        boolean hasSet = output == null || hasAsdfSet(output.getStdout());
        return List.of(executable.toString(), hasSet ? "set" : "local", tool, version);
    }

    /**
     * Returns true if the given output of {@code asdf --version} is of asdf 0.16 or later, which sets a version with
     * {@code asdf set}, as {@code asdf version 0.16.7}, and false if it is of an older asdf, which does it with
     * {@code asdf local}, as {@code v0.14.1-f00f759}. An output without a version is taken for a newer asdf.
     *
     * @param versionOutput the output of {@code asdf --version}.
     * @return true if asdf has {@code asdf set}.
     */
    @VisibleForTesting
    static boolean hasAsdfSet(@NotNull String versionOutput) {
        Matcher version = VERSION.matcher(versionOutput);
        if (!version.find()) {
            return true;
        }
        int major = Integer.parseInt(version.group(1));
        int minor = Integer.parseInt(version.group(2));
        return major > 0 || minor >= 16;
    }

    /**
     * Returns the versions in the given output of {@code mise ls --installed --json <tool>}: an array of objects
     * with a {@code version}, or an object which has that array under the name of the tool.
     *
     * @param json the output.
     * @param tool the name of the tool.
     * @return the versions, empty if the output has none or isn't such JSON.
     */
    @VisibleForTesting
    static @NotNull List<String> parseMiseVersions(@NotNull String json, @NotNull String tool) {
        JsonElement installed;
        try {
            installed = JsonParser.parseString(json);
        } catch (JsonParseException e) {
            LOGGER.info("mise listed the versions of " + tool + " in a JSON which can't be read: " + e.getMessage());
            return List.of();
        }
        if (installed.isJsonObject()) {
            installed = installed.getAsJsonObject().get(tool);
        }
        if (installed == null || !installed.isJsonArray()) {
            return List.of();
        }
        List<String> versions = new ArrayList<>();
        for (JsonElement element : installed.getAsJsonArray()) {
            JsonElement version = element.isJsonObject() ? element.getAsJsonObject().get("version") : null;
            if (version != null && version.isJsonPrimitive()) {
                versions.add(version.getAsString());
            }
        }
        return versions;
    }

    /**
     * Returns the versions in the given output of {@code asdf list <tool>}: one per line, the current one marked with
     * {@code *}, as {@code 22.11.0}, or a name with a version, as asdf-java's {@code temurin-21.0.1+12.0.LTS}. A line
     * with a space is none, as {@code No versions installed}.
     *
     * @param output the output.
     * @return the versions, empty if it has none.
     */
    @VisibleForTesting
    static @NotNull List<String> parseAsdfVersions(@NotNull String output) {
        return output.lines()
                .map(line -> line.trim().replaceFirst("^\\*", "").trim())
                .filter(line -> !line.isEmpty() && !line.contains(" ") && !"system".equals(line))
                .toList();
    }

    /**
     * Returns the newest of the given versions, or null if there is none: by the version after the name of its
     * distribution, as {@code 21.0.1+12.0.LTS} of asdf-java's {@code temurin-21.0.1+12.0.LTS}, so that a Java 8 of
     * one distribution isn't newer than a Java 21 of another one by its name, and then by its name.
     *
     * @param versions the versions.
     * @return the newest version, or null.
     */
    static @Nullable String newest(@NotNull List<String> versions) {
        return versions.stream()
                .max(Comparator.<String, String>comparing(version -> DISTRIBUTION.matcher(version).replaceFirst(""),
                                VersionComparatorUtil::compare)
                        .thenComparing(VersionComparatorUtil::compare))
                .orElse(null);
    }

    /**
     * Runs the given command in the given directory, and returns its output, or null if it couldn't run.
     */
    static @Nullable ProcessOutput run(@NotNull List<String> command,
                                       @NotNull Path directory,
                                       @NotNull Map<String, String> environment) {
        return run(command, directory, environment, TIMEOUT_MILLIS);
    }

    /**
     * Runs the given command in the given directory for the given time at most, and returns its output, or null if it
     * couldn't run.
     */
    static @Nullable ProcessOutput run(@NotNull List<String> command,
                                       @NotNull Path directory,
                                       @NotNull Map<String, String> environment,
                                       int timeoutMillis) {
        return run(command, directory, environment, timeoutMillis, null);
    }

    /**
     * Runs the given command as {@link #run(List, Path, Map, int)} does, until the given indicator, if there is one, is
     * cancelled.
     */
    private static @Nullable ProcessOutput run(@NotNull List<String> command,
                                               @NotNull Path directory,
                                               @NotNull Map<String, String> environment,
                                               int timeoutMillis,
                                               @Nullable ProgressIndicator indicator) {
        var commandLine = new GeneralCommandLine(command)
                .withEnvironment(environment)
                .withCharset(StandardCharsets.UTF_8)
                .withWorkingDirectory(directory);
        try {
            var handler = new CapturingProcessHandler(commandLine);
            return indicator != null ? handler.runProcessWithProgressIndicator(indicator, timeoutMillis)
                    : handler.runProcess(timeoutMillis);
        } catch (ExecutionException e) {
            LOGGER.info("'" + String.join(" ", command) + "' couldn't run in " + directory + ": " + e.getMessage());
            return null;
        }
    }
}
