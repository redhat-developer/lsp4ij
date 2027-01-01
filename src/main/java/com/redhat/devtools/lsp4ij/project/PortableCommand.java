/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Consumer;

/**
 * A command which starts its program with a path of this machine, as {@code /opt/homebrew/bin/lua-language-server},
 * and the same command with the name of the program, as {@code lua-language-server}, which the {@code PATH} finds here
 * too. A server which is stored in the project can have the name, so that it starts on a machine which has the program
 * in another folder (#3054).
 *
 * @param path    the path which the command starts with, without its quotes.
 * @param name    the name of the program, which the {@code PATH} of this machine finds the same file with.
 * @param command the command with the name in place of the path.
 */
@ApiStatus.Internal
public record PortableCommand(@NotNull String path, @NotNull String name, @NotNull String command) {

    /**
     * Returns the given command with the name of its program, or null if it stays as it is: it doesn't start with an
     * absolute path, the folder of the server has the path with a macro, as one in the project or in the user's home,
     * or the name finds another file, or none, in the {@code PATH}.
     *
     * @param command     the command, or null for none.
     * @param codec       the codec of the paths of the project.
     * @param environment the environment which the program gets on this machine.
     * @return the command with the name of its program, or null.
     */
    static @Nullable PortableCommand of(@Nullable String command,
                                        @NotNull ProjectServerPathCodec codec,
                                        @NotNull Map<String, String> environment) {
        if (command == null) {
            return null;
        }
        String line = command.stripLeading();
        boolean quoted = line.startsWith("\"");
        int start = quoted ? 1 : 0;
        int end = start;
        while (end < line.length() && (quoted ? line.charAt(end) != '"' : !Character.isWhitespace(line.charAt(end)))) {
            end++;
        }
        String path = line.substring(start, end);
        // Without the quote which ends the path
        String arguments = line.substring(quoted ? Math.min(end + 1, line.length()) : end);
        var parts = CommandUtils.createCommands(line);
        if (parts.isEmpty() || !path.equals(parts.get(0)) || !codec.collapse(path).equals(path)) {
            // No command, a first part which is written in another way, or a path which has a macro in the folder
            return null;
        }
        try {
            Path program = Path.of(path);
            if (!program.isAbsolute() || program.getFileName() == null) {
                return null;
            }
            String name = CommandUtils.withoutWindowsExecutableExtension(program.getFileName().toString(), environment);
            var found = CommandUtils.findExecutable(name, environment);
            if (found == null || !isSameProgram(found.toPath(), program)) {
                return null;
            }
            boolean spaces = name.chars().anyMatch(Character::isWhitespace);
            return new PortableCommand(path, name, (spaces ? '"' + name + '"' : name) + arguments);
        } catch (InvalidPathException | IOException e) {
            // Not the path of a program of this machine
            return null;
        }
    }

    /**
     * Returns true if the given files are the same, as a link of Homebrew and the program which it leads to, and start
     * the same program. The Python of a virtual environment is a link to another Python, but has the packages of the
     * environment, which it finds from the path that it is started with: only the folder of the environment has it,
     * whichever of the two files is in one.
     */
    private static boolean isSameProgram(@NotNull Path found, @NotNull Path program) throws IOException {
        if (!Files.isSameFile(found, program)) {
            return false;
        }
        return !isInVirtualEnvironment(found) && !isInVirtualEnvironment(program)
                || Files.isSameFile(found.getParent(), program.getParent());
    }

    private static boolean isInVirtualEnvironment(@NotNull Path program) {
        Path directory = program.getParent();
        Path environment = directory != null ? directory.getParent() : null;
        return environment != null && Files.exists(environment.resolve("pyvenv.cfg"));
    }

    /**
     * Asks the user whether a server which is about to be stored in the project has the name of its program rather than
     * its path on this machine, if the name finds the same program here. The {@code PATH} is the one of the IDE and of
     * the environment variables of the server, without the changes which a plugin makes for its working directory.
     *
     * @param project     the project.
     * @param serverName  the name of the server.
     * @param command     the command of the server, or null for none, as of one which LSP4IJ only connects to.
     * @param environment the environment of the server on this machine.
     * @param setCommand  takes the command with the name, if the user chose it.
     * @return false if the user cancelled, so that the server isn't stored.
     */
    public static boolean ask(@NotNull Project project,
                              @NotNull String serverName,
                              @Nullable String command,
                              @NotNull EnvironmentVariablesData environment,
                              @NotNull Consumer<String> setCommand) {
        // As the command line which starts the server, whose variables ignore the case of their names on Windows
        Map<String, String> variables = SystemInfo.isWindows
                ? new TreeMap<>(String.CASE_INSENSITIVE_ORDER)
                : new HashMap<>();
        if (environment.isPassParentEnvs()) {
            variables.putAll(EnvironmentUtil.getEnvironmentMap());
        }
        variables.putAll(environment.getEnvs());
        var portable = of(command, ProjectServerPathCodec.of(project), variables);
        if (portable == null) {
            return true;
        }
        int answer = Messages.showYesNoCancelDialog(project,
                LanguageServerBundle.message("server.store.in.project.command.name", serverName, portable.path(),
                        portable.name()),
                LanguageServerBundle.message("server.store.in.project.command.name.title"),
                LanguageServerBundle.message("server.store.in.project.command.name.use", portable.name()),
                LanguageServerBundle.message("server.store.in.project.command.name.keep"),
                Messages.getCancelButton(), Messages.getQuestionIcon());
        if (answer == Messages.YES) {
            setCommand.accept(portable.command());
        }
        return answer == Messages.YES || answer == Messages.NO;
    }
}
