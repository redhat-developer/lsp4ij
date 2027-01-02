/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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

import com.intellij.icons.AllIcons;
import com.intellij.openapi.util.text.Formats;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.ui.AnimatedIcon;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.PauseServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartWithDebugServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.StopServerAction;
import com.redhat.devtools.lsp4ij.internal.IntelliJPlatformUtils;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * Language server process node. It shows the language server of its definition and root: a language server that
 * replaces it, with the same root, takes the node over, with the traces and logs so far, as a restarted language
 * server keeps them.
 */
public class LanguageServerProcessTreeNode extends DefaultMutableTreeNode {

    private static final Icon RUNNING_ICON = new AnimatedIcon.Default();

    /**
     * The order of the process nodes of a definition: by the name of their language server instance, the one without
     * a root first.
     */
    static final Comparator<LanguageServerProcessTreeNode> ORDER = Comparator.comparing(
            (LanguageServerProcessTreeNode node) -> node.getLanguageServer().getInstanceLabel(),
            Comparator.nullsFirst(Comparator.<String>naturalOrder()));

    private volatile LanguageServerWrapper languageServer;

    private final @Nullable WorkspaceFolder instanceRoot;

    private final DefaultTreeModel treeModel;

    private ServerStatus serverStatus;

    private long startTime = -1;

    private String displayName;

    public LanguageServerProcessTreeNode(LanguageServerWrapper languageServer, DefaultTreeModel treeModel) {
        this.languageServer = languageServer;
        this.instanceRoot = languageServer.getInstanceRoot();
        this.treeModel = treeModel;
        setServerStatus(ServerStatus.none);
    }

    /**
     * Returns true if this node shows the language server instance with the given root, or the language server without
     * a root for null.
     *
     * @param instanceRoot the root of a language server instance, or null.
     * @return true if this node shows the language server instance with the given root.
     */
    public boolean hasInstanceRoot(@Nullable WorkspaceFolder instanceRoot) {
        return this.instanceRoot == null
                ? instanceRoot == null
                : instanceRoot != null && Objects.equals(this.instanceRoot.getUri(), instanceRoot.getUri());
    }

    /**
     * Shows the given language server, which replaces the one of this node and has the same root.
     *
     * @param languageServer the language server.
     */
    void setLanguageServer(@NotNull LanguageServerWrapper languageServer) {
        this.languageServer = languageServer;
    }

    /**
     * Shows the current status again, for a change that has no status of its own, such as that of the enabled flag
     * of the definition or an updated error.
     */
    void refresh() {
        displayName = getDisplayName(serverStatus);
        this.setUserObject(displayName);
        TreeNode parent = getParent();
        if (parent instanceof LanguageServerTreeNode serverNode) {
            // Under the monitor of the language server node, which an insertion of a process node takes, so that no
            // insertion comes between the check and the notifications
            synchronized (serverNode) {
                if (serverNode.isInsertionPending()) {
                    // The tree doesn't know the children of the language server node yet, which it reads again soon: a
                    // change notified now would name a child by an index that the tree doesn't have (#2381)
                    return;
                }
                treeModel.nodeChanged(this);
                treeModel.nodeChanged(serverNode);
            }
            return;
        }
        treeModel.nodeChanged(this);
        if (parent != null) {
            treeModel.nodeChanged(parent);
        }
    }

    public void setServerStatus(ServerStatus serverStatus) {
        this.serverStatus = serverStatus;
        if (isEnabled()) {
            switch (serverStatus) {
                case starting:
                case stopping:
                case checking_installed:
                case installing:
                    startTime = System.currentTimeMillis();
                    break;
                case stopped:
                case started:
                case installed:
                    startTime = -1;
                    break;
            }
        } else {
            startTime = -1;
        }
        refresh();
    }

    private String getDisplayName(@NotNull ServerStatus serverStatus) {
        String instanceLabel = languageServer.getInstanceLabel();
        String statusName = getStatusName(serverStatus);
        return instanceLabel != null ? instanceLabel + ": " + statusName : statusName;
    }

    /**
     * Returns true if the language server of this node is enabled. A disposed one, whose node stays until another
     * language server with its root takes it over, counts as its definition does.
     */
    private boolean isEnabled() {
        var languageServer = this.languageServer;
        return languageServer.isDisposed()
                ? languageServer.getServerDefinition().isEnabled(languageServer.getProject())
                : languageServer.isEnabled();
    }

    /**
     * Returns true if the language server of this node is switched off, and is not being installed: the LSP Consoles
     * then offer to switch it on and start it.
     *
     * @return true if the language server of this node is switched off.
     */
    public boolean isDisabled() {
        return !isEnabled() && !isInstallStatus(serverStatus);
    }

    /**
     * Returns the ids of the actions which start and stop the language server of this node in its current state, which
     * the context menu and the Info tab have (#3066).
     *
     * @return the ids of the actions.
     */
    @NotNull List<String> getActionIds() {
        return getActionIds(IntelliJPlatformUtils.isDevMode());
    }

    @NotNull List<String> getActionIds(boolean devMode) {
        if (isDisabled()) {
            return List.of(EnableAndStartServerAction.ACTION_ID);
        }
        return switch (serverStatus) {
            case starting, started -> {
                if (!languageServer.getClientFeatures().canStopServerByUser()) {
                    yield List.of();
                }
                // Pause is for testing LSP4IJ: the next request for an open file starts the language server again
                yield withDebug(devMode
                        ? List.of(RestartServerAction.ACTION_ID, StopServerAction.ACTION_ID,
                                PauseServerAction.ACTION_ID)
                        : List.of(RestartServerAction.ACTION_ID, StopServerAction.ACTION_ID));
            }
            // Not installed, as when the user answered Not now to the question of its installer, which a restart asks
            // again (#1958)
            case not_installed -> List.of(RestartServerAction.ACTION_ID);
            case stopping, stopped, installed -> withDebug(List.of(RestartServerAction.ACTION_ID));
            case none, checking_installed, installing -> List.of();
        };
    }

    /**
     * Adds Restart with Debug... to the given actions, if the command of the language server takes a debug port.
     */
    private @NotNull List<String> withDebug(@NotNull List<String> actionIds) {
        return languageServer.canRestartWithDebug()
                ? Stream.concat(actionIds.stream(), Stream.of(RestartWithDebugServerAction.ACTION_ID)).toList()
                : actionIds;
    }

    private String getStatusName(@NotNull ServerStatus serverStatus) {
        if (isInstallStatus(serverStatus)) {
            return serverStatus.name();
        }
        if (!isEnabled()) {
            // Unless the user switched it off in its settings since
            return languageServer.isDisabledByFailedStarts()
                    && !languageServer.getServerDefinition().isDisabledInSettings(languageServer.getProject())
                    ? getDisabledByFailedStartsText(languageServer)
                    : "disabled";
        }
        Throwable serverError = languageServer.getServerError();
        StringBuilder name = new StringBuilder();
        if (serverError == null) {
            name.append(serverStatus.name());
        } else {
            name.append(serverStatus == ServerStatus.stopped ? "crashed" : serverStatus.name());
            int nbTryRestart = languageServer.getNumberOfRestartAttempts();
            int nbTryRestartMax = languageServer.getMaxNumberOfRestartAttempts();
            name.append(" [");
            name.append(nbTryRestart);
            name.append("/");
            name.append(nbTryRestartMax);
            name.append("]");
        }
        Long pid = languageServer.getCurrentProcessId();
        if (pid != null) {
            name.append(" pid:");
            name.append(pid);
        }
        return name.toString();
    }

    public LanguageServerWrapper getLanguageServer() {
        return languageServer;
    }

    public ServerStatus getServerStatus() {
        return serverStatus;
    }

    /**
     * Returns the text that says that too many failed starts switched the given language server off.
     *
     * @param languageServer the language server.
     * @return the text that says that too many failed starts switched the given language server off.
     */
    static @NotNull String getDisabledByFailedStartsText(@NotNull LanguageServerWrapper languageServer) {
        return "disabled after " + languageServer.getMaxNumberOfRestartAttempts() + " failed starts";
    }

    public Icon getIcon() {
        if (isDisabled()) {
            return AllIcons.Actions.Cancel;
        }
        boolean hasError = languageServer.getServerError() != null;
        return switch (serverStatus) {
            case started -> {
                if (hasError) {
                    yield AllIcons.RunConfigurations.TestFailed;
                }
                yield AllIcons.Actions.Commit;
            }
            case stopped -> {
                if (hasError) {
                    yield AllIcons.RunConfigurations.TestError;
                }
                yield AllIcons.Actions.Suspend;
            }
            case installed -> AllIcons.Actions.Install;
            // Nothing runs: the language server waits to be installed, as when the user answered Not now to the
            // question of its installer (#1958)
            case not_installed -> AllIcons.General.Warning;
            default -> RUNNING_ICON;
        };
    }

    static boolean isInstallStatus(@NotNull ServerStatus serverStatus) {
        return serverStatus == ServerStatus.checking_installed ||
                serverStatus == ServerStatus.installing ||
                serverStatus == ServerStatus.installed;
    }

    public String getDisplayName() {
        return displayName;
    }

    public @Nullable String getElapsedTime() {
        if (!isEnabled() || startTime < 0) {
            // A status that the node took while its language server was switched off has no start time: switched on
            // since, it would show the time since 1970 (#1335)
            return null;
        }
        long endTime = System.currentTimeMillis();
        long duration = endTime - startTime;
        return Formats.formatDuration(duration, "\u2009");
    }

    public @Nullable String getSecondaryText() {
        return languageServer.getConnectionDescription();
    }

    /**
     * Returns the pending idle stop text for this process node, or {@code null} if no idle stop is pending.
     */
    public @Nullable String getPendingStopText() {
        PendingStopInfo pendingStop = getPendingStopInfo();
        return pendingStop != null ? pendingStop.formatTreeText() : null;
    }

    @Nullable PendingStopInfo getPendingStopInfo() {
        var server = this.languageServer;
        if (!isEnabled() || server.isDisposed() || serverStatus != ServerStatus.started) {
            return null;
        }
        int timeoutSeconds = server.getServerDefinition().getLastDocumentDisconnectedTimeout();
        if (timeoutSeconds <= 0) {
            return null;
        }
        Instant pendingStopAt = server.getPendingStopAt();
        if (pendingStopAt == null) {
            return null;
        }
        return new PendingStopInfo(pendingStopAt, timeoutSeconds, server.getClockZone());
    }

    long getStartTime() {
        return startTime;
    }

    public @Nullable String getToolTipText() {
        StringBuilder sb = new StringBuilder("<html>");
        String label = languageServer.getInstanceLabel();
        if (label != null) {
            sb.append("<b>Instance:</b> ").append(escapeHtml(label)).append("<br/>");
        }
        sb.append("<b>Status:</b> ").append(escapeHtml(getStatusName(serverStatus)));
        PendingStopInfo pendingStop = getPendingStopInfo();
        if (pendingStop != null) {
            sb.append("<br/><b>Pending Stop:</b> ").append(pendingStop.formatTooltipText());
        }
        String connectionDesc = languageServer.getConnectionDescription();
        if (connectionDesc != null) {
            sb.append("<br/><b>Connection:</b> ").append(escapeHtml(connectionDesc));
        }
        Instant startedAt = languageServer.getStartedAt();
        if (startedAt != null) {
            sb.append("<br/><b>Started:</b> ").append(escapeHtml(LanguageServerTreeRenderer.formatStartTime(startedAt,
                    languageServer.getClockInstant(), languageServer.getClockZone())));
        }
        Long pid = languageServer.getCurrentProcessId();
        if (pid != null) {
            sb.append("<br/><b>PID:</b> ").append(pid);
        }
        var commandLine = languageServer.getCurrentProcessCommandLine();
        if (commandLine != null && !commandLine.isEmpty()) {
            // As text, as the other lines: IntelliJ styles <code> with the colors of the editor, which a tooltip of
            // another background, as the dark one of a light theme, can't be read on (#2532)
            sb.append("<br/><b>Command:</b> ");
            for (int i = 0; i < commandLine.size(); i++) {
                if (i > 0) {
                    sb.append(" ");
                }
                sb.append(escapeHtml(commandLine.get(i)));
            }
        }
        Throwable error = languageServer.getServerError();
        if (error != null && error.getMessage() != null) {
            sb.append("<br/><b>Error:</b> ").append(escapeHtml(error.getMessage()));
        }
        sb.append("</html>");
        return sb.toString();
    }

    private static @NotNull String escapeHtml(@Nullable String text) {
        return text != null ? StringUtil.escapeXmlEntities(text) : "";
    }

    record PendingStopInfo(@NotNull Instant stopAt, int timeoutSeconds, @NotNull ZoneId zoneId) {

        @NotNull String formatTime() {
            return LanguageServerTreeRenderer.formatPendingStopTime(stopAt, zoneId);
        }

        @NotNull String formatTreeText() {
            return LanguageServerTreeRenderer.formatPendingStopText(stopAt, timeoutSeconds, zoneId);
        }

        @NotNull String formatTooltipText() {
            return LanguageServerTreeRenderer.formatPendingStopTooltip(stopAt, timeoutSeconds, zoneId);
        }
    }
}
