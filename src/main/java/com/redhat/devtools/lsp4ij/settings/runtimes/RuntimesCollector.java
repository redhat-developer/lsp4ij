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
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor.ServerKind;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeLookup;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.ServerProcessStart;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import com.redhat.devtools.lsp4ij.templates.ServerTemplateManager;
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
     * The runtimes of the servers of a project.
     *
     * @param rows    the runtimes, by their names.
     * @param unknown the names of the servers, with their kind, of which neither the installer nor the template says a
     *                runtime (#3010).
     */
    record Runtimes(@NotNull List<RuntimeRow> rows, @NotNull List<String> unknown) {
    }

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
    private final Set<String> unknown = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);

    private RuntimesCollector(@NotNull Project project) {
        this.project = project;
    }

    /**
     * Returns the runtimes of the given project. It runs them, so not on the EDT.
     *
     * @throws ProcessCanceledException if the indicator of the thread is cancelled.
     */
    static @NotNull Runtimes collect(@NotNull Project project) {
        var collector = new RuntimesCollector(project);
        for (var definition : LanguageServersRegistry.getInstance().getServerDefinitions(project)) {
            collector.add(definition);
        }
        for (var definition : DebugAdapterManager.getInstance().getDebugAdapterServers(project)) {
            collector.add(definition.getDisplayName(), ServerKind.DEBUG_ADAPTER,
                    () -> getInstaller(definition), () -> getTemplateInstaller(definition),
                    () -> getStart(definition, project));
        }
        // Those which LSP4IJ installed and no server uses, so that they can be removed (#3017)
        for (var installed : InstalledRuntimes.getInstance().list()) {
            if (collector.servers.keySet().stream().noneMatch(
                    runtime -> runtime.path() != null && runtime.path().startsWith(installed.home()))) {
                collector.servers.put(new RuntimeLookup("Node.js", RuntimeLookup.State.FOUND,
                        installed.version().text(), installed.program(), null, null, null, null), Set.of());
            }
        }
        var rows = collector.servers.entrySet().stream()
                .map(entry -> new RuntimeRow(entry.getKey(), List.copyOf(entry.getValue()),
                        InstalledRuntimes.getInstance().findByProgram(entry.getKey().path()).orElse(null)))
                .sorted(Comparator.comparing((RuntimeRow row) -> row.runtime().runtime(), String.CASE_INSENSITIVE_ORDER)
                        .thenComparing(row -> Objects.toString(row.runtime().path(), ""))
                        .thenComparing(row -> Objects.requireNonNullElse(row.runtime().neededVersion(), "")))
                .toList();
        return new Runtimes(rows, List.copyOf(collector.unknown));
    }

    /**
     * Returns the runtimes of the given language server, in the order in which its installer checks them, or an empty
     * list when none is known. It runs them, so not on the EDT.
     *
     * @throws ProcessCanceledException if the indicator of the thread is cancelled.
     */
    static @NotNull List<RuntimeLookup> collect(@NotNull LanguageServerDefinition definition,
                                                @NotNull Project project) {
        var collector = new RuntimesCollector(project);
        collector.add(definition);
        return List.copyOf(collector.servers.keySet());
    }

    private void add(@NotNull LanguageServerDefinition definition) {
        add(definition.getDisplayName(), ServerKind.LANGUAGE_SERVER,
                () -> getInstaller(definition), () -> getTemplateInstaller(definition),
                () -> getStart(definition, project));
    }

    private void add(@NotNull String name,
                     @NotNull ServerKind kind,
                     @NotNull Supplier<@Nullable ServerInstallerDescriptor> getInstaller,
                     @NotNull Supplier<@Nullable ServerInstallerDescriptor> getTemplateInstaller,
                     @NotNull Supplier<@Nullable Start> getStart) {
        ProgressManager.checkCanceled();
        String nameWithKind = kind.describe(name, null);
        try {
            var start = getStart.get();
            if (start == null) {
                return;
            }
            var installer = getInstaller.get();
            boolean checkedAtStart = checksRuntime(installer);
            if (!checkedAtStart) {
                // As the one of a server created before its template had a check (#3010)
                installer = getTemplateInstaller.get();
            }
            if (!checksRuntime(installer)) {
                unknown.add(nameWithKind);
                return;
            }
            var context = ServerInstallerManager.createLookupContext(installer, project, start.command(),
                    start.directory(), start.environment());
            for (var runtime : RuntimeLookup.of(installer, context, cache, checkedAtStart)) {
                servers.computeIfAbsent(runtime, key -> new TreeSet<>(String.CASE_INSENSITIVE_ORDER))
                        .add(nameWithKind);
            }
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (RuntimeException | LinkageError e) {
            // As the installer of a plugin which fails, or which was built for another LSP4IJ: the runtimes of
            // the other servers show
            LOGGER.warn("Cannot look up the runtimes of '{}'", name, e);
            unknown.add(nameWithKind);
        }
    }

    /**
     * Returns true if the given installer says which runtime its server needs, and this LSP4IJ doesn't misread it: it
     * doesn't run an installer which needs a newer one either (#2090).
     */
    private static boolean checksRuntime(@Nullable ServerInstallerDescriptor installer) {
        return installer != null && RuntimeLookup.isDeclaredBy(installer) && installer.checkMinLsp4ijVersion() == null;
    }

    /**
     * Returns the installer which the given template has now, or null without a template, or without an installer.
     */
    private static @Nullable ServerInstallerDescriptor getTemplateInstaller(
            @Nullable String templateId,
            @NotNull ServerTemplateManager<? extends ServerTemplate> templates,
            @NotNull ServerKind kind) {
        var template = templateId != null && !templateId.isBlank() ? templates.findTemplateById(templateId) : null;
        String installer = template != null ? template.getInstallerConfiguration() : null;
        return installer != null && !installer.isBlank()
                ? ServerInstallerManager.getInstance().loadInstaller(installer, kind) : null;
    }

    private static @Nullable ServerInstallerDescriptor getTemplateInstaller(
            @NotNull LanguageServerDefinition definition) {
        return definition instanceof UserDefinedLanguageServerDefinition userDefined
                ? getTemplateInstaller(userDefined.getTemplateId(), LanguageServerTemplateManager.getInstance(),
                ServerKind.LANGUAGE_SERVER) : null;
    }

    private static @Nullable ServerInstallerDescriptor getTemplateInstaller(
            @NotNull DebugAdapterServerDefinition definition) {
        return definition instanceof UserDefinedDebugAdapterServerDefinition userDefined
                ? getTemplateInstaller(userDefined.getTemplateId(), DAPTemplateManager.getInstance(),
                ServerKind.DEBUG_ADAPTER) : null;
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
