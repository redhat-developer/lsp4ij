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
package com.redhat.devtools.lsp4ij.dap.runInTerminal.external;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.dap.runInTerminal.RunInTerminalService;
import com.redhat.devtools.lsp4ij.internal.ResponseErrorExceptionWrapper;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.debug.RunInTerminalRequestArguments;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * macOS implementation of {@link ExternalTerminalService}: the command runs in a new window of Terminal, which
 * {@code osascript} opens, as VS Code does with its
 * <a href="https://github.com/microsoft/vscode/blob/62093721f21b6b178ea92d9f6c9da74c6afdeaf5/src/vs/platform/externalTerminal/node/externalTerminalService.ts#L144">MacExternalTerminalService</a>
 * (#1199).
 * <p>
 * The window runs the login shell of the user, which runs the command, and stays open once the command ends. The
 * shell of the window doesn't inherit the environment of the IDE, so that the working directory and the environment
 * variables of the request are part of the command. The first time, macOS asks the user whether the IDE may control
 * Terminal.
 * </p>
 */
public class MacExternalTerminalService extends ExternalTerminalService {

    private static final String OSASCRIPT = "/usr/bin/osascript";

    /**
     * The AppleScript which opens a window of Terminal that runs the command given as its first argument, with the
     * title given as its second, when it isn't empty.
     */
    @VisibleForTesting
    static final List<String> SCRIPT = List.of(
            "on run argv",
            "tell application \"Terminal\"",
            "activate",
            "set commandTab to do script (item 1 of argv)",
            "if (item 2 of argv) is not \"\" then set custom title of commandTab to (item 2 of argv)",
            "end tell",
            "end run");

    // The words which the shells read as they are, without quotes
    private static final Pattern UNQUOTED_WORD = Pattern.compile("[\\w@%/+=,.:-]+");

    @Override
    public boolean isApplicable() {
        return SystemInfo.isMac;
    }

    /**
     * Executes the {@code runInTerminal} request in a new window of Terminal.
     *
     * @param args    the DAP {@link RunInTerminalRequestArguments} containing command, environment and working directory.
     * @param project the IntelliJ {@link Project} in which this terminal is being launched
     * @return a {@link CompletableFuture} that completes once Terminal runs the command.
     */
    @Override
    protected CompletableFuture<Void> doRunInTerminal(@NotNull RunInTerminalRequestArguments args,
                                                      @NotNull Project project) {
        return CompletableFuture.runAsync(() -> {
            try {
                Process process = new ProcessBuilder(createCommands(args))
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
                String error = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8).trim();
                int exitCode = process.waitFor();
                if (exitCode != 0) {
                    // As "Not authorized to send Apple events to Terminal. (-1743)", when the user doesn't allow the
                    // IDE to control Terminal
                    throw new ResponseErrorExceptionWrapper(error.isEmpty() ?
                            "osascript failed with exit code " + exitCode :
                            error.lines().findFirst().orElse(error));
                }
            } catch (IOException e) {
                throw new ResponseErrorExceptionWrapper(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ResponseErrorExceptionWrapper(e);
            }
        }, AppExecutorUtil.getAppExecutorService());
    }

    /**
     * Returns the command line of {@code osascript}, which runs {@link #SCRIPT} with the shell command of the request
     * and its title.
     */
    @VisibleForTesting
    static @NotNull List<String> createCommands(@NotNull RunInTerminalRequestArguments args) {
        List<String> commands = new ArrayList<>();
        commands.add(OSASCRIPT);
        for (String line : SCRIPT) {
            commands.add("-e");
            commands.add(line);
        }
        commands.add(createShellCommand(args));
        commands.add(Objects.requireNonNullElse(args.getTitle(), ""));
        return commands;
    }

    /**
     * Returns the command that the shell of the window runs: it goes to the working directory of the request, and runs
     * its arguments with its environment variables. When the debug adapter asks for the shell to interpret the
     * arguments (argsCanBeInterpretedByShell), {@code /bin/sh -c} interprets them as they are, run with the environment
     * variables of the request, so that they see them, whatever the shell of the window, as the shells of the other
     * terminals do; the arguments are quoted otherwise.
     * <p>
     * The command starts with a space, as those of VS Code, which keeps it out of the history of a shell that ignores
     * such commands, and which {@code osascript} can't take for one of its options.
     * </p>
     */
    @VisibleForTesting
    static @NotNull String createShellCommand(@NotNull RunInTerminalRequestArguments args) {
        StringBuilder command = new StringBuilder(" ");
        if (StringUtils.isNotBlank(args.getCwd())) {
            command.append("cd ").append(quote(args.getCwd())).append(" && ");
        }
        var env = args.getEnv();
        if (env != null && !env.isEmpty()) {
            command.append("/usr/bin/env");
            // A variable whose value is null is removed from the environment, with -u, which env reads only before
            // the first assignment: the removals come first
            env.forEach((name, value) -> {
                if (value == null) {
                    command.append(" -u ").append(quote(name));
                }
            });
            env.forEach((name, value) -> {
                if (value != null) {
                    command.append(' ').append(quote(name + "=" + value));
                }
            });
            command.append(' ');
        }
        command.append(RunInTerminalService.isArgsInterpretedByShell(args) ?
                "/bin/sh -c " + quote(String.join(" ", args.getArgs())) :
                Arrays.stream(args.getArgs()).map(MacExternalTerminalService::quote).collect(Collectors.joining(" ")));
        return command.toString();
    }

    /**
     * Returns the given word quoted for the shell, which reads it as it is: sh, bash and zsh, which macOS has, and fish.
     * A quote and a backslash are escaped outside the single quotes, since fish reads them as escapes inside.
     */
    @VisibleForTesting
    static @NotNull String quote(@NotNull String word) {
        if (UNQUOTED_WORD.matcher(word).matches()) {
            return word;
        }
        StringBuilder quoted = new StringBuilder("'");
        for (char c : word.toCharArray()) {
            switch (c) {
                case '\'' -> quoted.append("'\\''");
                case '\\' -> quoted.append("'\\\\'");
                default -> quoted.append(c);
            }
        }
        return quoted.append('\'').toString();
    }
}
