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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.google.gson.JsonElement;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.server.ServerProcessStart;
import com.redhat.devtools.lsp4ij.server.SocketStreamConnectionProvider;
import java.util.concurrent.atomic.AtomicReference;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.function.IntFunction;

/**
 * {@link SocketStreamConnectionProvider} of a user-defined language server, which LSP4IJ reaches over a socket. It
 * gives the language server the initialization options and experimental settings of the user, as
 * {@link UserDefinedStreamConnectionProvider} does.
 */
public class UserDefinedSocketStreamConnectionProvider extends SocketStreamConnectionProvider implements ServerProcessStart {

    private final @NotNull UserDefinedLanguageServerDefinition serverDefinition;
    private final @NotNull Project project;
    // Creates the command line of the language server with its port, or null if LSP4IJ connects to one which runs
    private final @Nullable IntFunction<GeneralCommandLine> commandLine;
    // The PATH which the check before the start sets, which each command line then gets, or null
    private final @NotNull AtomicReference<@Nullable String> startPath;

    public UserDefinedSocketStreamConnectionProvider(@NotNull Direction direction,
                                                     @Nullable String host,
                                                     int port,
                                                     @Nullable IntFunction<GeneralCommandLine> commandLine,
                                                     @NotNull UserDefinedLanguageServerDefinition serverDefinition,
                                                     @NotNull Project project) {
        this(direction, host, port, commandLine, serverDefinition, project, new AtomicReference<>());
    }

    private UserDefinedSocketStreamConnectionProvider(@NotNull Direction direction,
                                                      @Nullable String host,
                                                      int port,
                                                      @Nullable IntFunction<GeneralCommandLine> commandLine,
                                                      @NotNull UserDefinedLanguageServerDefinition serverDefinition,
                                                      @NotNull Project project,
                                                      @NotNull AtomicReference<@Nullable String> startPath) {
        super(direction, host, port, withPath(commandLine, startPath));
        this.startPath = startPath;
        this.serverDefinition = serverDefinition;
        this.project = project;
        this.commandLine = withPath(commandLine, startPath);
    }

    private static @Nullable IntFunction<GeneralCommandLine> withPath(
            @Nullable IntFunction<GeneralCommandLine> commandLine,
            @NotNull AtomicReference<@Nullable String> startPath) {
        return commandLine == null ? null : port -> {
            String path = startPath.get();
            var created = commandLine.apply(port);
            return path != null ? created.withEnvironment("PATH", path) : created;
        };
    }

    @Override
    public @Nullable JsonElement getInitializationOptions(@Nullable VirtualFile rootUri) {
        return UserDefinedServerOptions.initializationOptions(serverDefinition, project);
    }

    @Override
    public @Nullable JsonElement getExperimentalFeaturesPOJO() {
        return UserDefinedServerOptions.experimental(serverDefinition, project);
    }

    /**
     * Returns the command which starts the language server, with 0 as its port, which the command gets as it starts:
     * the program and the directory, which a check before the start runs with, don't depend on it.
     */
    @Override
    public @Nullable String getStartCommand() {
        return commandLine != null ? commandLine.apply(0).getCommandLineString() : null;
    }

    @Override
    public @Nullable String getStartDirectory() {
        var directory = commandLine != null ? commandLine.apply(0).getWorkDirectory() : null;
        return directory != null ? directory.getPath() : null;
    }

    @Override
    public @NotNull Map<String, String> getStartEnvironment() {
        return commandLine != null ? commandLine.apply(0).getEffectiveEnvironment() : Map.of();
    }

    @Override
    public void setStartPath(@NotNull String path) {
        startPath.set(path);
    }
}
