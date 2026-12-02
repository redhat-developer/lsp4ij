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
package com.redhat.devtools.lsp4ij.dap.runInTerminal;

import com.intellij.openapi.util.SystemInfo;
import org.eclipse.lsp4j.debug.RunInTerminalRequestArguments;
import org.eclipse.lsp4j.debug.RunInTerminalRequestArgumentsKind;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assume;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertTrue;

/**
 * Runs the command that a terminal would run for a 'runInTerminal' request in a real shell, in a directory of its own,
 * with the environment variable {@link #VALUE_VARIABLE}, and returns what the command wrote in {@link #OUTPUT_FILE}.
 */
public final class ShellCommands {

    public static final String VALUE_VARIABLE = "LSP4IJ_TEST_VALUE";
    public static final String VALUE = "it works";
    public static final String OUTPUT_FILE = "out.txt";

    private ShellCommands() {
    }

    /**
     * Returns the arguments of a 'runInTerminal' request.
     */
    public static @NotNull RunInTerminalRequestArguments request(@Nullable Boolean argsCanBeInterpretedByShell,
                                                                 @NotNull String... args) {
        var request = new RunInTerminalRequestArguments();
        request.setKind(RunInTerminalRequestArgumentsKind.EXTERNAL);
        request.setTitle("test");
        request.setArgs(args);
        request.setArgsCanBeInterpretedByShell(argsCanBeInterpretedByShell);
        return request;
    }

    /**
     * Runs the given command with the given shell, as {@code <shell> -c <command>}, in the given directory, and
     * returns the content of {@link #OUTPUT_FILE} in it, or null when the command didn't write it.
     */
    public static @Nullable String run(@NotNull String shell, @NotNull String command, @NotNull Path directory) throws Exception {
        execute(shell, command, directory);
        return read(directory);
    }

    /**
     * Returns the content of {@link #OUTPUT_FILE} in the given directory, or null when there is none.
     */
    public static @Nullable String read(@NotNull Path directory) throws IOException {
        var output = directory.resolve(OUTPUT_FILE);
        return Files.exists(output) ? Files.readString(output, StandardCharsets.UTF_8) : null;
    }

    /**
     * Runs the given command with the given shell, as {@code <shell> -c <command>}, in the given directory.
     */
    public static void execute(@NotNull String shell, @NotNull String command, @NotNull Path directory) throws Exception {
        Assume.assumeFalse("a POSIX shell", SystemInfo.isWindows);
        Assume.assumeTrue(shell + " is installed", new File(shell).canExecute());
        var builder = new ProcessBuilder(List.of(shell, "-c", command))
                .directory(directory.toFile())
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD);
        builder.environment().putAll(Map.of(VALUE_VARIABLE, VALUE));
        var process = builder.start();
        // A command which reads, as 'read' does, gets the end of the input
        process.getOutputStream().close();
        assertTrue(shell + " runs the command: " + command, process.waitFor(30, TimeUnit.SECONDS));
    }

    /**
     * Returns a new empty directory.
     */
    public static @NotNull Path newDirectory() throws IOException {
        var directory = Files.createTempDirectory("lsp4ij-runInTerminal");
        directory.toFile().deleteOnExit();
        return directory;
    }
}
