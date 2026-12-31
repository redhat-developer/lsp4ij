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
package com.redhat.devtools.lsp4ij.settings.runtimes;

import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor.ServerKind;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.ServerProcessStart;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Supplier;

/**
 * Looks up the runtimes which the language servers and debug adapters of a project need, as the {@code start} of their
 * installers says, where each of them starts: with its command, in its directory and in its environment (#3007).
 */
final class RuntimesCollector {

    private static final Logger LOGGER = LoggerFactory.getLogger(RuntimesCollector.class);

    /**
     * How a server starts.
     */
    private record Start(@Nullable String command,
                         @Nullable String directory,
                         @NotNull Map<String, String> environment) {
    }

    private final @NotNull Project project;
    private final RuntimeLookup.Cache cache = new RuntimeLookup.Cache();
    // Each runtime, as it is found, with the servers which find it like that
    private final Map<RuntimeLookup, Set<String>> servers = new LinkedHashMap<>();

    private RuntimesCollector(@NotNull Project project) {
        this.project = project;
    }

    /**
     * Returns the runtimes of the given project, by their names. It runs them, so not on the EDT.
     *
     * @throws ProcessCanceledException if the indicator of the thread is cancelled.
     */
    static @NotNull List<RuntimeRow> collect(@NotNull Project project) {
        var collector = new RuntimesCollector(project);
        for (var definition : LanguageServersRegistry.getInstance().getServerDefinitions(project)) {
            collector.add(definition.getDisplayName(), ServerKind.LANGUAGE_SERVER,
                    () -> getInstaller(definition), () -> getStart(definition, project));
        }
        for (var definition : DebugAdapterManager.getInstance().getDebugAdapterServers(project)) {
            collector.add(definition.getDisplayName(), ServerKind.DEBUG_ADAPTER,
                    () -> getInstaller(definition), () -> getStart(definition, project));
        }
        return collector.servers.entrySet().stream()
                .map(entry -> new RuntimeRow(entry.getKey(), List.copyOf(entry.getValue())))
                .sorted(Comparator.comparing((RuntimeRow row) -> row.runtime().runtime(), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(row -> Objects.toString(row.runtime().path(), ""))
                        .thenComparing(row -> Objects.requireNonNullElse(row.runtime().neededVersion(), "")))
                .toList();
    }

    private void add(@NotNull String name,
                     @NotNull ServerKind kind,
                     @NotNull Supplier<@Nullable ServerInstallerDescriptor> getInstaller,
                     @NotNull Supplier<@Nullable Start> getStart) {
        ProgressManager.checkCanceled();
        try {
            var installer = getInstaller.get();
            if (installer == null || installer.getStart() == null || installer.checkMinLsp4ijVersion() != null) {
                // Without a start, or with one which this LSP4IJ would misread, and doesn't run either (#2090)
                return;
            }
            var start = getStart.get();
            if (start == null) {
                return;
            }
            var context = ServerInstallerManager.createLookupContext(installer, project, start.command(),
                    start.directory(), start.environment());
            for (var runtime : RuntimeLookup.of(installer, context, cache)) {
                servers.computeIfAbsent(runtime, key -> new TreeSet<>(String.CASE_INSENSITIVE_ORDER))
                        .add(kind.describe(name, null));
            }
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            // As the installer of a plugin which fails, or which was built for another LSP4IJ: the runtimes of
            // the other servers show
            LOGGER.warn("Cannot look up the runtimes of '{}'", name, e);
        }
    }

    private static @Nullable ServerInstallerDescriptor getInstaller(@NotNull LanguageServerDefinition definition) {
        return definition instanceof UserDefinedLanguageServerDefinition userDefined
                ? userDefined.getServerInstallerDescriptor()
                : getDeclaredInstaller(definition.getServerInstaller());
    }

    private static @Nullable ServerInstallerDescriptor getInstaller(@NotNull DebugAdapterServerDefinition definition) {
        return definition instanceof UserDefinedDebugAdapterServerDefinition userDefined
                ? userDefined.getServerInstallerDescriptor()
                : getDeclaredInstaller(definition.getServerInstaller());
    }

    private static @Nullable ServerInstallerDescriptor getDeclaredInstaller(@Nullable ServerInstaller installer) {
        return installer instanceof ServerInstallerBase base ? base.getDeclaredInstaller() : null;
    }

    /**
     * Returns how the given language server starts, or null if LSP4IJ starts none, but connects to one which runs.
     */
    private static @Nullable Start getStart(@NotNull LanguageServerDefinition definition, @NotNull Project project) {
        if (!(definition instanceof UserDefinedLanguageServerDefinition userDefined)) {
            // How a plugin starts its language server isn't known before it starts
            return createStart(null, Map.of(), true, project);
        }
        try {
            // It starts nothing before its start()
            if (userDefined.createConnectionProvider(project) instanceof ServerProcessStart start) {
                String command = start.getStartCommand();
                return command != null
                        ? new Start(command, start.getStartDirectory(), start.getStartEnvironment()) : null;
            }
        } catch (CannotStartProcessException e) {
            // An input of its command is empty, which its runtime doesn't depend on
            LOGGER.debug("The command of '{}' isn't complete", definition.getDisplayName(), e);
        }
        return createStart(userDefined.getCommandLine(), userDefined.getUserEnvironmentVariables(),
                userDefined.isIncludeSystemEnvironmentVariables(), project);
    }

    /**
     * Returns how the given debug adapter starts in the directory of the project: a run configuration can give it
     * another directory, or other environment variables.
     */
    private static @NotNull Start getStart(@NotNull DebugAdapterServerDefinition definition, @NotNull Project project) {
        return definition instanceof UserDefinedDebugAdapterServerDefinition userDefined
                ? createStart(userDefined.getCommandLine(), userDefined.getUserEnvironmentVariables(),
                userDefined.isIncludeSystemEnvironmentVariables(), project)
                : createStart(null, Map.of(), true, project);
    }

    private static @NotNull Start createStart(@Nullable String commandLine,
                                              @Nullable Map<String, String> variables,
                                              boolean includeSystemEnvironment,
                                              @NotNull Project project) {
        String command = commandLine != null && !commandLine.isBlank()
                ? CommandUtils.resolveCommandLine(commandLine, project) : null;
        String directory = LaunchUtils.getWorkingDirectory(null, null, project);
        // With the environment that the directory gives, as with mise or direnv
        var process = CommandUtils.createCommandLine(command != null ? command : "server", directory,
                variables != null ? variables : Map.of(), includeSystemEnvironment);
        return new Start(command, directory, process.getEffectiveEnvironment());
    }
}
