/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.console.explorer;

import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.LSPConsoleToolWindowPanel;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.server.CannotStartServerException;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerFileAssociation;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * What the Info tab of the LSP Consoles shows of a language server, or of one of its processes, at one moment (#3066).
 *
 * @param name      the name of the language server, with that of its instance for a process which has one.
 * @param state     the state, as "started · pid 4711", and null for a language server whose processes tell theirs.
 * @param error     why the process doesn't run, in one line, or null.
 * @param inErrors  true if the tab "Errors" has the error, so that a link leads to it.
 * @param actions   the ids of the actions which the tab has a button for.
 * @param trace     the trace level of the process, while it starts or runs, and null otherwise.
 * @param processes the processes of the language server, and null for a process.
 * @param rows      the setup, and what the process reports.
 */
@ApiStatus.Internal
public record LanguageServerInfo(@NotNull String name,
                                 @Nullable String state,
                                 @Nullable String error,
                                 boolean inErrors,
                                 @NotNull List<String> actions,
                                 @Nullable TraceLevel trace,
                                 @Nullable List<ProcessRow> processes,
                                 @NotNull List<Row> rows) {

    // The connection provider at the end of a message, as ": SocketStreamConnectionProvider [..., commandLine=...]", or
    // ": ProcessStreamConnectionProvider [commands=[...], ...]" for the language server of a plugin
    private static final Pattern STARTED_COMMAND = Pattern.compile(
            "[:.]? [\\w$]*ConnectionProvider \\[.*?(commandLine|commands)=.*");

    static final String SEPARATOR = " · ";
    private static final String STDIO = "stdio";

    /**
     * A line with a label.
     */
    public record Row(@NotNull String label, @NotNull String value) {
    }

    /**
     * The line of a process of a language server, whose name selects the process.
     */
    public record ProcessRow(@NotNull LanguageServerProcessTreeNode node, @NotNull String name, @NotNull String state) {
    }

    /**
     * The trace level of a process.
     *
     * @param level       the level.
     * @param onlyThisRun true if the settings have another level.
     */
    public record TraceLevel(@NotNull ServerTrace level, boolean onlyThisRun) {
    }

    /**
     * Returns what the tab shows of the given language server.
     */
    static @NotNull LanguageServerInfo of(@NotNull LanguageServerTreeNode node) {
        var definition = node.getServerDefinition();
        boolean disabled = node.isDisabled(null);
        var processes = IntStream.range(0, node.getChildCount())
                .mapToObj(node::getChildAt)
                .filter(LanguageServerProcessTreeNode.class::isInstance)
                .map(LanguageServerProcessTreeNode.class::cast)
                .map(LanguageServerInfo::processRow)
                .toList();
        return new LanguageServerInfo(node.getDisplayName(),
                getState(definition, node, disabled),
                null,
                false,
                disabled ? List.of(EnableAndStartServerAction.ACTION_ID) : List.of(),
                null,
                processes,
                setup(definition, null));
    }

    /**
     * Returns what the tab shows of the given process.
     */
    static @NotNull LanguageServerInfo of(@NotNull LanguageServerProcessTreeNode node) {
        var languageServer = node.getLanguageServer();
        var definition = languageServer.getServerDefinition();
        String instance = languageServer.getInstanceLabel();
        var error = getError(node);
        String reason = error != null ? getReason(error) : null;
        if (reason == null && node.getServerStatus() == ServerStatus.not_installed) {
            // While the question whether to install it is open, which nothing reports as an error
            reason = LanguageServerBundle.message("server.installer.lsp.not.installed", definition.getDisplayName());
        }
        boolean started = node.getServerStatus() == ServerStatus.started;
        List<Row> rows = new ArrayList<>(setup(definition,
                started ? languageServer.getConnectionDescription() : null));
        addRow(rows, "language.server.debug.port", getDebugPort(node));
        addRow(rows, "lsp.console.info.server",
                started ? LanguageServerTreeRenderer.formatServerInfo(languageServer.getServerInfo()) : null);
        var startedAt = languageServer.getStartedAt();
        if (startedAt != null) {
            addRow(rows, "lsp.console.info.started", formatStart(languageServer));
        }
        var pendingStop = node.getPendingStopInfo();
        if (pendingStop != null) {
            addRow(rows, "lsp.console.info.pending.stop",
                    LanguageServerBundle.message("lsp.console.info.pending.stop.value", pendingStop.formatTime()));
        }
        return new LanguageServerInfo(
                instance != null ? definition.getDisplayName() + SEPARATOR + instance : definition.getDisplayName(),
                getState(node),
                reason,
                error != null,
                node.getActionIds(),
                getTraceLevel(node),
                null,
                List.copyOf(rows));
    }

    /**
     * Returns why the given process doesn't run: after a crash or a failed start, also once too many of them disabled
     * the language server, and when it isn't installed.
     */
    private static @Nullable Throwable getError(@NotNull LanguageServerProcessTreeNode node) {
        var languageServer = node.getLanguageServer();
        var error = languageServer.getServerError();
        if (node.isDisabled()) {
            boolean disabledByUser = !languageServer.isDisabledByFailedStarts() || LanguageServerEnablement
                    .getDisabledScope(languageServer.getServerDefinition(), languageServer.getProject()) != null;
            return disabledByUser ? null : error;
        }
        return switch (node.getServerStatus()) {
            case stopped -> error;
            case not_installed -> error != null ? error : languageServer.getNotInstalledError();
            default -> null;
        };
    }

    /**
     * Returns the reason of the given error, as the other tabs say it, without the command which was started, whose
     * macros are expanded: their values can be secrets.
     */
    private static @NotNull String getReason(@NotNull Throwable error) {
        while (error instanceof CannotStartServerException && error.getCause() != null) {
            // It only says which language server didn't start
            error = error.getCause();
        }
        return STARTED_COMMAND.matcher(LSPConsoleToolWindowPanel.getReason(error)).replaceFirst(".");
    }

    private static @Nullable TraceLevel getTraceLevel(@NotNull LanguageServerProcessTreeNode node) {
        var status = node.getServerStatus();
        if (node.isDisabled() || (status != ServerStatus.starting && status != ServerStatus.started)) {
            return null;
        }
        var level = node.getLanguageServer().getServerTrace();
        return new TraceLevel(level, level != node.getLanguageServer().getSavedServerTrace());
    }

    /**
     * Returns the debug port which the given process has for this run only, or null.
     */
    private static @Nullable String getDebugPort(@NotNull LanguageServerProcessTreeNode node) {
        var status = node.getServerStatus();
        var options = node.getLanguageServer().getDebugOptionsOfThisRun();
        if (options == null || (status != ServerStatus.starting && status != ServerStatus.started)) {
            return null;
        }
        return LanguageServerBundle.message(node.getLanguageServer().isWaitingForDebugger()
                ? "lsp.console.info.debug.waits"
                : "lsp.console.info.debug.only.this.run", String.valueOf(options.port()));
    }

    private static @NotNull ProcessRow processRow(@NotNull LanguageServerProcessTreeNode node) {
        var languageServer = node.getLanguageServer();
        String instance = languageServer.getInstanceLabel();
        String state = getState(node);
        if (languageServer.getStartedAt() != null) {
            state += SEPARATOR + LanguageServerBundle.message("lsp.console.info.process.since",
                    formatStart(languageServer));
        }
        return new ProcessRow(node, instance != null ? instance : languageServer.getServerDefinition().getDisplayName(),
                state);
    }

    private static @NotNull String formatStart(@NotNull LanguageServerWrapper languageServer) {
        var startedAt = languageServer.getStartedAt();
        return startedAt == null ? "" : LanguageServerTreeRenderer.formatStartTime(startedAt,
                languageServer.getClockInstant(), languageServer.getClockZone());
    }

    /**
     * Returns the state of the given process, with its restarts after an error, and its pid and the address of its
     * socket while it has them.
     */
    private static @NotNull String getState(@NotNull LanguageServerProcessTreeNode node) {
        var languageServer = node.getLanguageServer();
        var status = node.getServerStatus();
        if (node.isDisabled()) {
            return getDisabledState(languageServer.getServerDefinition(), languageServer);
        }
        List<String> parts = new ArrayList<>();
        boolean failed = languageServer.getServerError() != null
                && !LanguageServerProcessTreeNode.isInstallStatus(status);
        parts.add(LanguageServerBundle.message(failed && status == ServerStatus.stopped
                ? "lsp.console.info.state.crashed"
                : "lsp.console.info.state." + status.name()));
        if (failed) {
            parts.add(LanguageServerBundle.message("lsp.console.info.state.restarts",
                    languageServer.getNumberOfRestartAttempts(), languageServer.getMaxNumberOfRestartAttempts()));
        }
        // The language server keeps the pid of a process which ended
        Long pid = status == ServerStatus.started || status == ServerStatus.stopping
                ? languageServer.getCurrentProcessId() : null;
        if (pid != null) {
            // As text: a number would get separators
            parts.add(LanguageServerBundle.message("lsp.console.info.state.pid", pid.toString()));
        }
        String connection = languageServer.getConnectionDescription();
        if (status == ServerStatus.started && connection != null && !STDIO.equals(connection)) {
            parts.add(connection);
        }
        return String.join(SEPARATOR, parts);
    }

    private static @NotNull String getDisabledState(@NotNull LanguageServerDefinition definition,
                                                    @NotNull LanguageServerWrapper languageServer) {
        return getDisabledState(LanguageServerEnablement.getDisabledScope(definition, languageServer.getProject()),
                languageServer.isDisabledByFailedStarts() ? languageServer : null);
    }

    private static @Nullable String getState(@NotNull LanguageServerDefinition definition,
                                             @NotNull LanguageServerTreeNode node, boolean disabled) {
        if (disabled) {
            return getDisabledState(definition, node);
        }
        return node.isWaitingForIndexing(null)
                ? LanguageServerBundle.message("lsp.console.waiting.for.indexing") : null;
    }

    private static @NotNull String getDisabledState(@NotNull LanguageServerDefinition definition,
                                                    @NotNull LanguageServerTreeNode node) {
        return getDisabledState(LanguageServerEnablement.getDisabledScope(definition, node.getProject()),
                node.findDisabledByFailedStarts());
    }

    private static @NotNull String getDisabledState(@Nullable LanguageServerEnablement.Scope scope,
                                                    @Nullable LanguageServerWrapper disabledByFailedStarts) {
        if (scope != null) {
            return LanguageServerBundle.message(scope == LanguageServerEnablement.Scope.ALL_PROJECTS
                    ? "lsp.console.explorer.disabled.in.all.projects"
                    : "lsp.console.explorer.disabled.in.this.project");
        }
        return disabledByFailedStarts != null
                ? LanguageServerBundle.message("lsp.console.info.state.disabled.failed.starts",
                        disabledByFailedStarts.getMaxNumberOfRestartAttempts())
                : LanguageServerBundle.message("lsp.console.info.state.disabled");
    }

    /**
     * Returns the setup of the given language server, as the settings have it: the command with its macros, as their
     * values can be secrets, and without the environment variables.
     *
     * @param connection how LSP4IJ is connected to the process, or null for the transport of the settings.
     */
    private static @NotNull List<Row> setup(@NotNull LanguageServerDefinition definition,
                                            @Nullable String connection) {
        var userDefined = definition instanceof UserDefinedLanguageServerDefinition server ? server : null;
        List<Row> rows = new ArrayList<>();
        addRow(rows, "lsp.console.info.command", userDefined != null ? userDefined.getCommandLine() : null);
        String transport = userDefined != null ? getTransport(userDefined.getTransport()) : null;
        if (connection != null) {
            transport = STDIO.equals(connection) ? LanguageServerBundle.message("language.server.transport.stdio")
                    : LanguageServerBundle.message("lsp.console.info.transport.socket", connection);
        }
        addRow(rows, "lsp.console.info.transport", transport);
        addRow(rows, "lsp.console.info.mappings", getMappings(definition));
        return List.copyOf(rows);
    }

    private static @NotNull String getTransport(@NotNull UserDefinedTransport transport) {
        if (transport.mode() == UserDefinedTransport.Mode.STDIO) {
            return LanguageServerBundle.message("language.server.transport.stdio");
        }
        String address = Stream.of(transport.host(), transport.port() > 0 ? String.valueOf(transport.port()) : null)
                .filter(StringUtil::isNotEmpty)
                .collect(Collectors.joining(":"));
        return address.isEmpty() ? LanguageServerBundle.message("language.server.transport.socket")
                : LanguageServerBundle.message("lsp.console.info.transport.socket", address);
    }

    /**
     * Returns the languages, the file types and the patterns of the given language server, each once.
     */
    private static @NotNull String getMappings(@NotNull LanguageServerDefinition definition) {
        return LanguageServersRegistry.getInstance().getFileAssociations(definition).stream()
                .flatMap(LanguageServerInfo::getMappings)
                .distinct()
                .collect(Collectors.joining(", "));
    }

    private static @NotNull Stream<String> getMappings(@NotNull LanguageServerFileAssociation association) {
        if (association.getLanguage() != null) {
            return Stream.of(association.getLanguage().getDisplayName());
        }
        if (association.getFileType() != null) {
            return Stream.of(association.getFileType().getDisplayName());
        }
        var matchers = association.getFileNameMatchers();
        return matchers == null ? Stream.empty() : matchers.stream().map(FileNameMatcher::getPresentableString);
    }

    private static void addRow(@NotNull List<Row> rows, @NotNull String labelKey, @Nullable String value) {
        if (value != null && !value.isBlank()) {
            rows.add(new Row(LanguageServerBundle.message(labelKey), value.strip()));
        }
    }
}
