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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.*;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.WorkingDirectoryCommandLine;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import java.util.stream.Stream;

/**
 * <pre>
 * " exec": {
 *     "name": "Check typescript-language-server",*
 *     "command": {
 *       "windows": "where typescript-language-server",
 *       "default": "which typescript-language-server"
 *     },
 *     "onFail": { ...
 *     }
 * }
 * </pre>
 */
public class ExecTask extends InstallerTask {

    private static final Logger LOGGER = LoggerFactory.getLogger(ExecTask.class);

    // How much of the output of a failed command the message of a check before a start shows: its last lines, which
    // say why, as the "No version is set" of a shim of mise
    private static final int MAX_MESSAGE_LINES = 5;
    private static final int MAX_MESSAGE_LENGTH = 600;

    /**
     * How many characters of the PATH, and of the output of a command whose task fails, the IDE's log gets at INFO by
     * default, so that a long output, as that of npm install, doesn't fill it up. The consoles show them all.
     */
    @VisibleForTesting
    static final int DEFAULT_MAX_LOGGED_LENGTH = 4000;

    /**
     * The JVM system property, as set in Help | Edit Custom Properties, which sets another length than
     * {@link #DEFAULT_MAX_LOGGED_LENGTH}.
     */
    @VisibleForTesting
    static final String MAX_LOGGED_LENGTH_PROPERTY = "lsp4ij.installer.log.maxLength";

    /**
     * The environment variable which sets another length than {@link #DEFAULT_MAX_LOGGED_LENGTH}, when the system
     * property {@link #MAX_LOGGED_LENGTH_PROPERTY} doesn't.
     */
    @VisibleForTesting
    static final String MAX_LOGGED_LENGTH_VARIABLE = "LSP4IJ_INSTALLER_LOG_MAX_LENGTH";

    /**
     * The length that the IDE's log gets, read once, the first time an installer logs a PATH or an output.
     */
    private static final class MaxLoggedLength {
        static final int VALUE = maxLoggedLength(System.getProperty(MAX_LOGGED_LENGTH_PROPERTY),
                EnvironmentUtil.getValue(MAX_LOGGED_LENGTH_VARIABLE));
    }

    /**
     * The locks of the working directories that exec tasks declare, by the absolute path that {@link #getLockedDir}
     * gives, so that a {@code node_modules} folder shares the lock of the folder above it: the installers of two
     * language servers which install into the same directory, as the CSS and ESLint language servers, which share their
     * npm package, run there one at a time, else two {@code npm install} would break each other's install.
     */
    private static final Map<Path, ReentrantLock> WORKING_DIR_LOCKS = new ConcurrentHashMap<>();

    /**
     * The directory of the lock files of the working directories, which keep the exec tasks of the other IDEs with
     * LSP4IJ, as IntelliJ IDEA and WebStorm, out of a working directory, since they share the directories into which
     * the installers install, as {@code $USER_HOME$/.lsp4ij/lsp}.
     */
    private static final Path LOCK_FILES_DIR = Path.of(SystemProperties.getUserHome(), ".lsp4ij", "locks");

    /**
     * The directory of the lock files in the tests, instead of {@link #LOCK_FILES_DIR}, or null outside of them.
     */
    private static volatile @Nullable Path testLockFilesDir;

    private final @NotNull List<String> command;
    private final @Nullable Integer timeout;
    private final @Nullable String workingDir;
    private final boolean ignoreStderr;
    private final @Nullable String outputMatches;

    public ExecTask(@Nullable String id,
                    @Nullable String name,
                    @Nullable InstallerTask onFail,
                    @Nullable InstallerTask onSuccess,
                    @NotNull List<String> command,
                    @Nullable String workingDir,
                    @Nullable Integer timeout,
                    boolean ignoreStderr,
                    @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        this(id, name, onFail, onSuccess, command, workingDir, timeout, ignoreStderr, null, serverInstallerDeclaration);
    }

    /**
     * Creates an exec task.
     *
     * @param outputMatches the regular expression that the standard output of the command must match somewhere, as
     *                      {@link Matcher#find()} does, for the task to succeed, or null to succeed whatever the output.
     */
    public ExecTask(@Nullable String id,
                    @Nullable String name,
                    @Nullable InstallerTask onFail,
                    @Nullable InstallerTask onSuccess,
                    @NotNull List<String> command,
                    @Nullable String workingDir,
                    @Nullable Integer timeout,
                    boolean ignoreStderr,
                    @Nullable String outputMatches,
                    @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        super(id, name, onFail, onSuccess, serverInstallerDeclaration);
        this.command = command;
        this.workingDir = workingDir;
        this.timeout = timeout;
        this.ignoreStderr = ignoreStderr;
        this.outputMatches = outputMatches;
    }

    /**
     * Returns the command which this task runs, as its arguments, for this OS, before LSP4IJ expands its macros, such as
     * {@code $USER_HOME$}, and {@code ${server.command}}.
     *
     * @return the command which this task runs, as its arguments.
     */
    public @NotNull List<String> getCommand() {
        return List.copyOf(command);
    }

    private static List<String> resolveServerCommand(@NotNull List<String> command,
                                                     @NotNull InstallerContext context) {
        if (command.size() == 1 && command.get(0).equals("${server.command}")) {
            // Specific case: resolve "${server.command}"
            // create an array string of the resolved command
            String resolved = context.resolveValues(command.get(0));
            return CommandUtils.createCommands(resolved);
        }
        return command;
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        String error = getUnresolvedPropertyError(context);
        if (error != null) {
            // Before the lock of the working directory, which would create a lock file for a folder with that name.
            // Only the console and the log say it, as for a command which fails, whose onFail can still go on
            context.printError("The step '" + (getName() != null ? getName() : "exec") + "' can't run: " + error);
            return false;
        }
        Pattern outputPattern;
        try {
            outputPattern = outputMatches != null ? Pattern.compile(outputMatches) : null;
        } catch (PatternSyntaxException e) {
            // The command doesn't run: its output couldn't decide whether the task succeeds
            context.printError("The outputMatches of the step '" + getName() + "' isn't a valid regular expression: "
                    + e.getMessage());
            return false;
        }
        try (@Nullable WorkingDirLock workingDirLock = lockWorkingDir(context)) {
            if (workingDirLock != null && context.isCheckAgainAfterWaiting()
                    && (context.isInstalledMeanwhile(workingDirLock.dir())
                    || workingDirLock.waited() && checkAgain(context))) {
                // As when the installers of the CSS and ESLint language servers start together: the one which waited
                // doesn't install their npm package again (#1960). Its later commands in the directory don't run
                // either, as the npm install after an npm init (#2870)
                context.addInstalledMeanwhileDir(workingDirLock.dir());
                context.print("The installation which ran in the working directory meanwhile installed it: the command doesn't run");
                return true;
            }
            return runCommand(context, outputPattern, false).succeeded();
        }
    }

    /**
     * Returns which property of the command, or of the working directory, of this task the installer doesn't have, or
     * null if none is found: the command would get it as it is, or run in a folder with its name (#2868, #2869). In the
     * command, only a property of LSP4IJ is found, see {@link InstallerContext#getUnresolvedPropertyOfCommand(String)}.
     */
    @Nullable String getUnresolvedPropertyError(@NotNull InstallerContext context) {
        for (String argument : command) {
            String property = context.getUnresolvedPropertyOfCommand(argument);
            if (property != null) {
                return "its command has " + context.describeUnresolvedProperty(property);
            }
        }
        String property = workingDir != null ? context.getUnresolvedPropertyOfPath(workingDir) : null;
        return property != null
                ? "its workingDir '" + workingDir + "' has " + context.describeUnresolvedProperty(property)
                : null;
    }

    /**
     * Runs the command without the lock of its working directory, which only keeps two installations from running in
     * one directory at the same time: as a check that a runtime runs, which installs nothing (#2502), and which
     * shouldn't wait for an installation in the directory where the server starts. A command which still runs at the
     * timeout fails, as a runtime which hangs, unlike one which the task runs otherwise.
     *
     * @param context the context.
     * @return how the command ended, and why it failed if it did.
     */
    @NotNull Outcome runWithoutLock(@NotNull InstallerContext context) {
        return runCommand(context, null, true);
    }

    /**
     * How a command ended: whether it succeeded, and if it didn't, why, as the message of a check before a start says
     * it (#2502).
     *
     * @param succeeded true if the command succeeded.
     * @param reason    why it failed, as {@code exited with 1}, or null if it succeeded.
     * @param output    the last lines of its standard error, or else of its standard output, without the values which
     *                  can be secrets, or null if it printed nothing, or succeeded.
     * @param printed   what a command which succeeded printed, as the version of a runtime, with its secrets: its
     *                  standard output, and then its standard error. Otherwise empty.
     */
    record Outcome(boolean succeeded, @Nullable String reason, @Nullable String output, @NotNull List<String> printed) {

        private static @NotNull Outcome succeeded(@NotNull ProcessOutput result) {
            return new Outcome(true, null, null, List.of(result.getStdout(), result.getStderr()));
        }

        private static @NotNull Outcome failed(@NotNull String reason) {
            return failed(reason, null);
        }

        private static @NotNull Outcome failed(@NotNull String reason, @Nullable String output) {
            return new Outcome(false, reason, output, List.of());
        }
    }

    /**
     * Runs the check of the installer again, and returns true if it passes and false otherwise, or without a check. The
     * commands of the check all run, also in a directory where those of the installation don't, as a command which
     * doesn't run succeeds, and the check would pass without checking anything.
     */
    private boolean checkAgain(@NotNull InstallerContext context) {
        InstallerTask check = getServerInstallerDeclaration().getCheck();
        if (check == null) {
            return false;
        }
        context.setCheckAgainAfterWaiting(false);
        try {
            return check.execute(context);
        } finally {
            context.setCheckAgainAfterWaiting(true);
        }
    }

    /**
     * Waits until no other exec task runs in the working directory that this task declares, in this IDE or in another
     * one, and returns the lock of the directory, which the caller must close; or null without a declared working
     * directory. The wait ends with a {@link ProcessCanceledException} if the installation is cancelled.
     */
    private @Nullable WorkingDirLock lockWorkingDir(@NotNull InstallerContext context) {
        if (this.workingDir == null) {
            return null;
        }
        Path workingDir;
        try {
            workingDir = getWorkingDir(this.workingDir, context);
        } catch (InvalidPathException e) {
            // The command reports it
            return null;
        }
        if (workingDir == null) {
            return null;
        }
        Path dir = getLockedDir(workingDir);
        ReentrantLock lock = WORKING_DIR_LOCKS.computeIfAbsent(dir, key -> new ReentrantLock());
        boolean waited = !lock.tryLock();
        if (waited) {
            await(() -> lock.tryLock(100, TimeUnit.MILLISECONDS));
        }
        if (lock.getHoldCount() > 1) {
            // This thread runs in the directory already, as the check that the run of an installer runs again, and
            // holds its lock file
            return new WorkingDirLock(dir, lock, null, false);
        }
        @Nullable FileChannel lockFile = openLockFile(dir);
        try {
            if (lockFile != null && !tryLockFile(lockFile)) {
                waited = true;
                await(() -> {
                    Thread.sleep(100);
                    return tryLockFile(lockFile);
                });
            }
        } catch (RuntimeException e) {
            // Cancelled
            new WorkingDirLock(dir, lock, lockFile, false).close();
            throw e;
        }
        return new WorkingDirLock(dir, lock, lockFile, waited);
    }

    /**
     * Tries the given attempt to lock until it succeeds, or ends with a {@link ProcessCanceledException} if the
     * installation is cancelled.
     */
    private static void await(@NotNull LockAttempt attempt) {
        try {
            while (!attempt.tryLock()) {
                ProgressManager.checkCanceled();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProcessCanceledException(e);
        }
    }

    /**
     * Returns the directory whose lock the given working directory takes: the directory itself, or, for a
     * {@code node_modules} folder, the folder above it, since an {@code npm install} in {@code node_modules} installs
     * into the folder above, as one which runs in that folder does once it has a {@code package.json}: the installers
     * of the npm templates before and since #2870.
     */
    private static @NotNull Path getLockedDir(@NotNull Path workingDir) {
        Path dir = workingDir.toAbsolutePath().normalize();
        return dir.endsWith("node_modules") && dir.getParent() != null ? dir.getParent() : dir;
    }

    /**
     * Returns the lock file of the given working directory, that of {@link #getLockedDir}, in {@link #LOCK_FILES_DIR},
     * or in the directory which the tests gave with {@link #setLockFilesDir(Path)}.
     */
    @VisibleForTesting
    static @NotNull Path getLockFile(@NotNull Path workingDir) {
        Path dir = getLockedDir(workingDir);
        String name = dir.getFileName() != null ? dir.getFileName().toString() : "root";
        UUID id = UUID.nameUUIDFromBytes(dir.toString().getBytes(StandardCharsets.UTF_8));
        return Objects.requireNonNullElse(testLockFilesDir, LOCK_FILES_DIR).resolve(name + "-" + id + ".lock");
    }

    /**
     * Puts the lock files of the working directories into the given directory instead of {@link #LOCK_FILES_DIR}, for
     * the tests: their working directories are new temp folders, whose lock files would pile up in the home of the user
     * (#2140). Null puts them back into {@link #LOCK_FILES_DIR}.
     */
    @TestOnly
    static void setLockFilesDir(@Nullable Path dir) {
        testLockFilesDir = dir;
    }

    /**
     * Opens the lock file of the given working directory, or returns null if it can't, as in a read-only home: the
     * exec tasks of the other IDEs are then not kept out of the directory.
     */
    private static @Nullable FileChannel openLockFile(@NotNull Path dir) {
        Path lockFile = getLockFile(dir);
        try {
            Files.createDirectories(lockFile.getParent());
            return FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        } catch (IOException e) {
            LOGGER.warn("Cannot open the lock file '{}' of the working directory '{}'", lockFile, dir, e);
            return null;
        }
    }

    /**
     * Tries to lock the given lock file, and returns true if it is locked, or if it can't be, as on a file system
     * without file locks, and false if another IDE holds it.
     */
    private static boolean tryLockFile(@NotNull FileChannel lockFile) {
        try {
            return lockFile.tryLock() != null;
        } catch (OverlappingFileLockException e) {
            // This IDE holds it, for another working directory whose lock file has the same name
            return false;
        } catch (IOException e) {
            LOGGER.warn("Cannot lock the lock file of a working directory", e);
            return true;
        }
    }

    /**
     * Runs the command, which succeeds if it exits with 0, without writing on its standard error unless the task
     * ignores it, or if it still runs at the timeout of the task, and, with the given pattern, if its standard output
     * matches the pattern somewhere. Before a start, a task without a timeout has {@link CheckRuntimeTask}'s, since
     * the start waits for it, and a cancelled start stops the command.
     */
    private @NotNull Outcome runCommand(@NotNull InstallerContext context, @Nullable Pattern outputPattern, boolean timeoutFails) {
        CapturingProcessHandler handler = null;
        // What the console and the log say about the command, once known
        String commandText = null;
        String directory = null;
        WorkingDirectoryCommandLine processCommandLine = null;
        try {
            @Nullable var project = context.getProject();
            List<String> command = resolveServerCommand(this.command, context);
            // The properties of the installer, as ${serverDist} or ${server.command.program} (#2502), then the macros
            List<String> resolvedCommand = command
                    .stream()
                    .map(args -> CommandUtils.resolveCommandLine(context.resolveValues(args), project))
                    .toList();
            commandText = String.join(" ", resolvedCommand);
            context.print("> " + commandText);

            // With a working directory, the tools which its environment selects, as the language server gets them
            processCommandLine = new WorkingDirectoryCommandLine(resolvedCommand);
            GeneralCommandLine cmdLine = processCommandLine
                    .withEnvironment(context.getEnvironment());
            Path workingDir = getWorkingDir(this.workingDir, context);
            if (workingDir != null) {
                if (!Files.exists(workingDir)) {
                    Files.createDirectories(workingDir);
                }
                cmdLine = cmdLine
                        .withWorkDirectory(workingDir.toFile());
            }
            cmdLine.setCharset(java.nio.charset.StandardCharsets.UTF_8);
            // Without a working directory, the command runs in the directory of the IDE, as / for an IDE started from
            // the Dock (#2295)
            directory = workingDir != null
                    ? workingDir.toAbsolutePath().toString()
                    : Path.of("").toAbsolutePath() + " (the directory of the IDE)";
            printDetail("Working directory: " + directory, context);

            handler = new CapturingProcessHandler(cmdLine);
            // The PATH in which the command was looked up, which the process got as it started
            printPath(processCommandLine.getProcessPath(), context);
            handler.addProcessListener(new ProcessListener() {
                @Override
                @SuppressWarnings("rawtypes") // The parameter of the ProcessListener of IntelliJ is raw
                public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
                    // The output of the command, which can be long, as that of npm install, is logged line by line at
                    // DEBUG only, its standard error too, where commands also write their warnings; logRun logs it at
                    // INFO once the command ends, cut, if the task fails
                    context.print(event.getText(), outputType == ProcessOutputType.STDERR
                            ? ConsoleViewContentType.ERROR_OUTPUT
                            : ConsoleViewContentType.NORMAL_OUTPUT, Level.FINE);
                }
            });

            boolean beforeStart = context.getAction() == InstallerContext.InstallerAction.START;
            Integer limit = timeout != null ? timeout : beforeStart ? CheckRuntimeTask.DEFAULT_TIMEOUT_MILLIS : null;
            // The task of a debug session which checks its start has one, whose cancel stops the command
            ProgressIndicator indicator = beforeStart ? ProgressManager.getGlobalProgressIndicator() : null;
            ProcessOutput result = indicator != null
                    ? limit != null ? handler.runProcessWithProgressIndicator(indicator, limit) : handler.runProcessWithProgressIndicator(indicator)
                    : limit != null ? handler.runProcess(limit) : handler.runProcess();
            if (result.isCancelled()) {
                throw new ProcessCanceledException();
            }
            // A command which still runs at the timeout succeeds, as a server which runs, unless the task says so, or
            // unless it runs before a start, whose limit only the start sets, and which it would let start unchecked
            boolean succeeded = result.isTimeout() ? !timeoutFails && timeout != null
                    : result.getExitCode() == 0 && (ignoreStderr || result.getStderr().isEmpty());
            boolean outputMismatch = succeeded && outputPattern != null
                    && !outputPattern.matcher(result.getStdout()).find();
            // The log says how the command ended as the task does: its output at INFO only if the task fails
            logRun(result, limit, commandText, directory, processCommandLine.getProcessPath(),
                    succeeded && !outputMismatch, context);
            if (outputMismatch) {
                // The warning names the command and the regular expression only; logRun logged the output at INFO,
                // without the secrets that the log recognises, and the console shows it again here
                context.printError("The output of '" + String.join(" ", resolvedCommand) + "' doesn't match "
                        + outputPattern.pattern() + (result.getStdout().isBlank() ? ": it printed nothing" : ":"));
                if (!result.getStdout().isBlank()) {
                    context.print(result.getStdout().strip(), ConsoleViewContentType.ERROR_OUTPUT, Level.FINE);
                }
                return Outcome.failed("printed what doesn't match " + outputPattern.pattern(),
                        lastLines(result.getStdout(), context));
            }
            if (succeeded) {
                return Outcome.succeeded(result);
            }
            String reason = result.isTimeout() ? "still ran after " + limit + " ms"
                    : result.getExitCode() != 0 ? "exited with " + result.getExitCode()
                    : "wrote on its standard error";
            return Outcome.failed(reason,
                    lastLines(result.getStderr().isBlank() ? result.getStdout() : result.getStderr(), context));
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (Exception e) {
            if (handler == null && processCommandLine != null && directory != null) {
                // The command didn't start, as one which isn't found in the PATH: the error below says why
                String path = processCommandLine.getProcessPath();
                printPath(path, context);
                context.log(Level.INFO, "the command didn't start, in " + directory + ": " + commandText);
                logPath(path, context);
            }
            context.printError("", e);
            return Outcome.failed(handler == null ? "didn't start: " + context.redact(String.valueOf(e.getMessage()))
                    : "failed: " + context.redact(String.valueOf(e.getMessage())));
        } finally {
            if (handler != null) {
                handler.destroyProcess();
            }
        }
    }

    /**
     * Returns the last lines of the given output of a command, without the values which can be secrets, for a message
     * which says why it failed, or null if it is blank.
     */
    private static @Nullable String lastLines(@NotNull String output, @NotNull InstallerContext context) {
        if (output.isBlank()) {
            return null;
        }
        // Without its secrets before it is cut, as for the log: a secret can be on the line after its option
        List<String> lines = context.redact(StringUtil.convertLineSeparators(output.strip())).lines().toList();
        String last = String.join("\n", lines.subList(Math.max(0, lines.size() - MAX_MESSAGE_LINES), lines.size()));
        return last.length() > MAX_MESSAGE_LENGTH ? "…" + last.substring(last.length() - MAX_MESSAGE_LENGTH) : last;
    }

    /**
     * Prints the given detail of the command, as its working directory, in the consoles only: the IDE's log gets the
     * details once the command ends, from {@link #logRun}.
     */
    private static void printDetail(@NotNull String detail, @NotNull InstallerContext context) {
        context.print(detail, ConsoleViewContentType.SYSTEM_OUTPUT, Level.OFF);
    }

    /**
     * Prints how the command ended in the consoles, and writes to the IDE's log at INFO, also when the task succeeds,
     * how the command ended, in which directory, and with which PATH, so that a check which finds the wrong tool can be
     * understood from the log (#2296). The log gets the output of the command at INFO only when the task fails, without
     * the values which can be secrets and cut to {@link #maxLoggedLength()} characters, so that a failed installation
     * can be understood from it too. The output of a task which succeeds stays at DEBUG, line by line, since it can hold
     * a secret that the log doesn't recognise, and a default log is attached to bug reports (#2156).
     *
     * @param succeeded true if the task succeeds, as {@link #runCommand} returns it, and false otherwise.
     */
    private void logRun(@NotNull ProcessOutput result,
                        @Nullable Integer limit,
                        @NotNull String commandText,
                        @NotNull String directory,
                        @Nullable String path,
                        boolean succeeded,
                        @NotNull InstallerContext context) {
        if (result.isTimeout()) {
            printDetail("Stopped at the timeout of " + limit + " ms", context);
            context.log(Level.INFO, "the command still ran at its timeout of " + limit + " ms, in " + directory
                    + ": " + commandText);
        } else {
            printDetail("Exit code: " + result.getExitCode(), context);
            context.log(Level.INFO, "the command exited with " + result.getExitCode() + ", in " + directory + ": "
                    + commandText);
        }
        logPath(path, context);
        if (!succeeded) {
            logOutput("standard output", result.getStdout(), context);
            logOutput("standard error", result.getStderr(), context);
        }
    }

    private static void printPath(@Nullable String path, @NotNull InstallerContext context) {
        printDetail("PATH: " + Objects.requireNonNullElse(path, "none"), context);
    }

    private static void logPath(@Nullable String path, @NotNull InstallerContext context) {
        context.log(Level.INFO, "the PATH of the command: " + loggedPath(path, context));
    }

    /**
     * Returns the given PATH as the IDE's log gets it: without the values which can be secrets, those of the
     * environment of the server too, then cut to {@link #maxLoggedLength()} characters, in this order, so that the cut
     * can't leave a part of a secret which the redaction no longer recognises, as the start of a GitHub token.
     *
     * @param path    the PATH of the command, or null if it has none.
     * @param context the context, whose environment has the secrets of the server.
     * @return the PATH as the IDE's log gets it.
     */
    @VisibleForTesting
    static @NotNull String loggedPath(@Nullable String path, @NotNull InstallerContext context) {
        return path != null ? truncate(context.redact(path)) : "none";
    }

    /**
     * Writes the given output of a command whose task failed to the IDE's log at INFO, unless it is blank, as one
     * record, without the values which can be secrets and cut to {@link #maxLoggedLength()} characters.
     */
    @VisibleForTesting
    static void logOutput(@NotNull String stream, @NotNull String output, @NotNull InstallerContext context) {
        if (!output.isBlank()) {
            // Without its secrets, those of the environment of the server too, before it is cut, so that no part of a
            // secret is left which the log can't recognise
            String lines = StringUtil.convertLineSeparators(output.strip());
            context.log(Level.INFO, "the " + stream + " of the command:\n" + truncate(context.redact(lines)));
        }
    }

    /**
     * Returns the given text, or, if it is longer than {@link #maxLoggedLength()} characters, its start and its end,
     * with how many characters are left out between them: a check prints the version of a tool at its start, and a
     * failed installation says why at its end.
     *
     * @param text the text, as the output of a command.
     * @return the text, or its start and its end.
     */
    @VisibleForTesting
    static @NotNull String truncate(@NotNull String text) {
        int maxLength = maxLoggedLength();
        if (text.length() <= maxLength) {
            return text;
        }
        int half = maxLength / 2;
        return text.substring(0, half) + "\n[... " + (text.length() - 2 * half) + " characters left out ...]\n"
                + text.substring(text.length() - half);
    }

    /**
     * Returns how many characters of the PATH, and of the output of a command whose task fails, the IDE's log gets at
     * INFO: the system property {@value #MAX_LOGGED_LENGTH_PROPERTY}, or else the environment variable
     * {@value #MAX_LOGGED_LENGTH_VARIABLE}, or else {@value #DEFAULT_MAX_LOGGED_LENGTH}.
     *
     * @return how many characters of a PATH or an output the IDE's log gets at INFO.
     */
    @VisibleForTesting
    static int maxLoggedLength() {
        return MaxLoggedLength.VALUE;
    }

    /**
     * Returns the length that the given system property, or else the given environment variable, sets, or
     * {@link #DEFAULT_MAX_LOGGED_LENGTH} if neither sets a positive number.
     *
     * @param property the value of the system property {@value #MAX_LOGGED_LENGTH_PROPERTY}, or null if it isn't set.
     * @param variable the value of the environment variable {@value #MAX_LOGGED_LENGTH_VARIABLE}, or null if it isn't
     *                 set.
     * @return the length that the IDE's log gets.
     */
    @VisibleForTesting
    static int maxLoggedLength(@Nullable String property, @Nullable String variable) {
        return Stream.of(property, variable)
                .filter(value -> value != null && !value.isBlank())
                .map(value -> {
                    try {
                        return Integer.parseInt(value.strip());
                    } catch (NumberFormatException e) {
                        LOGGER.warn("{} or {} is '{}', which isn't a number of characters",
                                MAX_LOGGED_LENGTH_PROPERTY, MAX_LOGGED_LENGTH_VARIABLE, value);
                        return -1;
                    }
                })
                .filter(length -> length > 0)
                .findFirst()
                .orElse(DEFAULT_MAX_LOGGED_LENGTH);
    }

    /**
     * Returns the directory where a command runs: the given one, with its properties and macros, or else, before a
     * start, the directory where the server starts, {@code ${server.workingDir}}, or else the directory of the project.
     *
     * @param workingDir the directory that the task gives, or null.
     * @param context    the context of the task.
     * @return the directory where the command runs, or null for the IDE's working directory.
     */
    static @Nullable Path getWorkingDir(@Nullable String workingDir,
                                        @NotNull InstallerContext context) {
        @Nullable var project = context.getProject();
        if (workingDir != null) {
            String resolved = CommandUtils.resolveCommandLine(context.resolveValues(workingDir), project);
            if (resolved != null) {
                return Paths.get(resolved);
            }
        }
        // Before a start, where the server starts, which a version manager can tell from the project (#2502)
        if (context.getProperty(InstallerContext.SERVER_WORKING_DIR_PROPERTY) instanceof String serverDirectory) {
            return Paths.get(serverDirectory);
        }
        if (project != null) {
            var projectDir = ProjectUtil.guessProjectDir(project);
            if (projectDir != null) {
                return projectDir.toNioPath();
            }
        }
        return null;
    }

    /**
     * An attempt to lock, which can wait.
     */
    @FunctionalInterface
    private interface LockAttempt {
        boolean tryLock() throws InterruptedException;
    }

    /**
     * The lock of a working directory that an exec task holds: the lock of the directory in this IDE, and the lock file
     * of the directory, whose file lock keeps out the exec tasks of the other IDEs, if this task holds it.
     *
     * @param dir      the directory which is locked.
     * @param lock     the lock of the directory in this IDE.
     * @param lockFile the lock file of the directory, if this task holds it.
     * @param waited   true if the exec task waited for another one to leave the directory, and false otherwise.
     */
    private record WorkingDirLock(@NotNull Path dir,
                                  @NotNull ReentrantLock lock,
                                  @Nullable FileChannel lockFile,
                                  boolean waited) implements AutoCloseable {

        @Override
        public void close() {
            try {
                if (lockFile != null) {
                    // Releases its file lock
                    lockFile.close();
                }
            } catch (IOException e) {
                LOGGER.warn("Cannot close the lock file of a working directory", e);
            } finally {
                lock.unlock();
            }
        }
    }
}
