/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.server.OSProcessStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.ProcessStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.ServerProcessStart;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

import static com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils.createCommandLine;

/**
 * {@link ProcessStreamConnectionProvider} implementation to start a language server with a
 * process command defined by the user.
 */
public class UserDefinedStreamConnectionProvider extends OSProcessStreamConnectionProvider implements ServerProcessStart {

    private final @NotNull UserDefinedLanguageServerDefinition serverDefinition;
    private final @NotNull Project project;

    public UserDefinedStreamConnectionProvider(@NotNull String commandLine,
                                               @Nullable String workingDir,
                                               @NotNull Map<String, String> userEnvironmentVariables,
                                               boolean includeSystemEnvironmentVariables,
                                               @NotNull UserDefinedLanguageServerDefinition serverDefinition,
                                               @NotNull Project project) {
        super(createCommandLine(commandLine, workingDir, userEnvironmentVariables, includeSystemEnvironmentVariables));
        this.project = project;
        this.serverDefinition = serverDefinition;
    }

    @Override
    public Object getInitializationOptions(@Nullable VirtualFile rootUri) {
        // The same as over a socket
        return UserDefinedServerOptions.initializationOptions(serverDefinition, project);
    }

    @Override
    public Object getExperimentalFeaturesPOJO() {
        return UserDefinedServerOptions.experimental(serverDefinition, project);
    }

    @Override
    public @Nullable String getStartCommand() {
        var commandLine = getCommandLine();
        return commandLine != null ? commandLine.getCommandLineString() : null;
    }

    @Override
    public @Nullable String getStartDirectory() {
        var commandLine = getCommandLine();
        var directory = commandLine != null ? commandLine.getWorkDirectory() : null;
        return directory != null ? directory.getPath() : null;
    }

    @Override
    public @NotNull Map<String, String> getStartEnvironment() {
        var commandLine = getCommandLine();
        return commandLine != null ? commandLine.getEffectiveEnvironment() : Map.of();
    }

    @Override
    public void setStartPath(@NotNull String path) {
        var commandLine = getCommandLine();
        if (commandLine != null) {
            commandLine.withEnvironment("PATH", path);
        }
    }
}
