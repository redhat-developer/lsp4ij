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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Language server node.
 */
public class LanguageServerTreeNode extends DefaultMutableTreeNode {

    private final @NotNull LanguageServerDefinition serverDefinition;
    private final @Nullable Project project;
    // Whether a process node was inserted under this node, which the tree hasn't been told of yet. Guarded by this.
    private boolean insertionPending;

    public LanguageServerTreeNode(@NotNull LanguageServerDefinition serverDefinition, @Nullable Project project) {
        this.serverDefinition = serverDefinition;
        this.project = project;
    }

    public LanguageServerTreeNode(@NotNull LanguageServerDefinition serverDefinition) {
        this(serverDefinition, null);
    }

    public @NotNull LanguageServerDefinition getServerDefinition() {
        return serverDefinition;
    }

    /**
     * Returns the process node to show when nothing tells which language server instance is meant: the node of the
     * instance created first, as the language server manager takes it, or else the first node.
     *
     * @return the process node to show, and null if there is none.
     */
    public @Nullable LanguageServerProcessTreeNode getActiveProcessTreeNode() {
        if (super.getChildCount() == 0) {
            return null;
        }
        var first = (LanguageServerProcessTreeNode) super.getChildAt(0);
        var project = first.getLanguageServer().getProject();
        if (!project.isDisposed()) {
            for (var languageServer : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
                if (serverDefinition.equals(languageServer.getServerDefinition())) {
                    var processTreeNode = findProcessTreeNode(languageServer.getInstanceRoot());
                    return processTreeNode != null ? processTreeNode : first;
                }
            }
        }
        return first;
    }

    /**
     * Returns the process node of the given language server: the node that shows it, or else the node of its root,
     * which shows the language server of that root that replaced it or that it replaced.
     *
     * @param languageServer the language server.
     * @return the process node of the given language server and null if it has none yet.
     */
    public @Nullable LanguageServerProcessTreeNode findProcessTreeNode(@NotNull LanguageServerWrapper languageServer) {
        for (int i = 0; i < super.getChildCount(); i++) {
            if (super.getChildAt(i) instanceof LanguageServerProcessTreeNode processTreeNode
                    && processTreeNode.getLanguageServer() == languageServer) {
                return processTreeNode;
            }
        }
        return findProcessTreeNode(languageServer.getInstanceRoot());
    }

    /**
     * Returns the process node of the language server instance with the given root, or of the language server without
     * a root for null.
     *
     * @param instanceRoot the root of the language server instance, or null.
     * @return the process node of the given root and null if there is none.
     */
    public @Nullable LanguageServerProcessTreeNode findProcessTreeNode(@Nullable WorkspaceFolder instanceRoot) {
        for (int i = 0; i < super.getChildCount(); i++) {
            if (super.getChildAt(i) instanceof LanguageServerProcessTreeNode processTreeNode
                    && processTreeNode.hasInstanceRoot(instanceRoot)) {
                return processTreeNode;
            }
        }
        return null;
    }

    /**
     * Inserts the given process node at its place among the process nodes, as a language server instance starts, on
     * any thread. The tree hears of it once {@link #showInsertions(DefaultTreeModel)} runs on the EDT; until then,
     * {@link #isInsertionPending()} is true.
     *
     * @param processTreeNode the process node.
     */
    synchronized void insertProcessNode(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        insertionPending = true;
        insert(processTreeNode, getInsertionIndex(processTreeNode));
    }

    /**
     * Tells the tree of the process nodes inserted so far, on the EDT. The tree reads the children again, so that a node
     * which another thread inserted meanwhile isn't shown twice, as two insert events would show it. Under the lock,
     * so that no node is inserted between the read and the end of {@link #isInsertionPending()}.
     *
     * @param treeModel the model of the tree.
     */
    synchronized void showInsertions(@NotNull DefaultTreeModel treeModel) {
        treeModel.nodeStructureChanged(this);
        insertionPending = false;
    }

    /**
     * Returns true while a process node inserted under this node isn't in the tree yet. Until then, the tree doesn't
     * know the children of this node as the model has them, and a change of one of them, which the tree finds by its
     * index, must not be notified: the tree would look for a child that it doesn't have.
     *
     * @return true while a process node inserted under this node isn't in the tree yet.
     */
    synchronized boolean isInsertionPending() {
        return insertionPending;
    }

    /**
     * Returns the index at which the given process node goes, so that the nodes are sorted by the name of their
     * language server instance, the one without a root first.
     *
     * @param processTreeNode the process node.
     * @return the index at which the given process node goes.
     */
    int getInsertionIndex(@NotNull LanguageServerProcessTreeNode processTreeNode) {
        int index = 0;
        while (index < super.getChildCount()
                && super.getChildAt(index) instanceof LanguageServerProcessTreeNode other
                && LanguageServerProcessTreeNode.ORDER.compare(other, processTreeNode) <= 0) {
            index++;
        }
        return index;
    }

    public Icon getIcon() {
        return serverDefinition.getIcon();
    }

    public String getDisplayName() {
        return serverDefinition.getDisplayName();
    }

    /**
     * Returns the server information returned by the language server upon initialization,
     * or {@code null} if no server instance has initialized or provided server info.
     *
     * @return the server information, or {@code null}
     */
    public @Nullable ServerInfo getServerInfo() {
        var activeNode = getActiveProcessTreeNode();
        return activeNode != null ? activeNode.getLanguageServer().getServerInfo() : null;
    }

    public @Nullable Project getProject() {
        if (project != null) {
            return project;
        }
        if (super.getChildCount() > 0 && super.getChildAt(0) instanceof LanguageServerProcessTreeNode first) {
            return first.getLanguageServer().getProject();
        }
        return null;
    }

    public boolean isEnabled(@Nullable Project project) {
        Project p = project != null ? project : getProject();
        // The settings apart, as its language servers check them, for a definition whose isEnabled doesn't ask them
        return p != null && !serverDefinition.isDisabledInSettings(p) && serverDefinition.isEnabled(p);
    }

    public boolean isEnabled() {
        return isEnabled(null);
    }

    /**
     * Returns true if this language server is switched off: its definition, or each of its instances. The LSP Consoles
     * then offer to switch it on and start it.
     *
     * @param project the project, or null for the one of the process nodes.
     * @return true if this language server is switched off.
     */
    public boolean isDisabled(@Nullable Project project) {
        if (!isEnabled(project)) {
            return true;
        }
        int total = getChildCount();
        if (total == 0) {
            return false;
        }
        for (int i = 0; i < total; i++) {
            if (getChildAt(i) instanceof LanguageServerProcessTreeNode child && child.getLanguageServer().isEnabled()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns an instance of this language server when too many failed starts switched off each of its instances, and
     * null otherwise.
     */
    @Nullable LanguageServerWrapper findDisabledByFailedStarts() {
        int total = getChildCount();
        LanguageServerProcessTreeNode last = null;
        for (int i = 0; i < total; i++) {
            if (!(getChildAt(i) instanceof LanguageServerProcessTreeNode child)
                    || !child.getLanguageServer().isDisabledByFailedStarts()) {
                return null;
            }
            last = child;
        }
        return last != null ? last.getLanguageServer() : null;
    }

    /**
     * Returns the text that says that too many failed starts switched this language server off, when they switched off
     * each of its instances, and null otherwise.
     */
    private @Nullable String getDisabledByFailedStartsText() {
        var languageServer = findDisabledByFailedStarts();
        return languageServer != null
                ? LanguageServerProcessTreeNode.getDisabledByFailedStartsText(languageServer) : null;
    }

    /**
     * Returns the scope in which the user switched this language server off in its settings, and null if they didn't.
     */
    private @Nullable LanguageServerEnablement.Scope getDisabledScope(@Nullable Project project) {
        return LanguageServerEnablement.getDisabledScope(serverDefinition, project != null ? project : getProject());
    }

    /**
     * Returns the text that says that too many failed starts switched this language server off, as
     * {@link #getDisabledByFailedStartsText()} does, unless the user switched it off in its settings since.
     */
    private @Nullable String getDisabledByFailedStartsText(@Nullable Project project) {
        return getDisabledScope(project) == null ? getDisabledByFailedStartsText() : null;
    }

    private @NotNull String getDisabledBadge(@Nullable Project project) {
        return "[" + Objects.requireNonNullElse(getDisabledByFailedStartsText(project), "disabled") + "]";
    }

    /**
     * Returns why this language server is switched off: its settings, too many failed starts, or else a stop.
     */
    private @NotNull String getDisabledReason(@Nullable Project project) {
        var scope = getDisabledScope(project);
        if (scope != null) {
            return LanguageServerBundle.message(scope == LanguageServerEnablement.Scope.ALL_PROJECTS
                    ? "lsp.console.explorer.disabled.in.all.projects"
                    : "lsp.console.explorer.disabled.in.this.project");
        }
        String failedStarts = getDisabledByFailedStartsText();
        return failedStarts != null ? StringUtil.capitalize(failedStarts) : "Server is disabled";
    }

    public @Nullable String getStatusBadge(@Nullable Project project) {
        if (!isEnabled(project)) {
            return getDisabledBadge(project);
        }
        int total = getChildCount();
        if (total == 0) {
            return isWaitingForIndexing(project)
                    ? "[" + LanguageServerBundle.message("lsp.console.waiting.for.indexing") + "]" : null;
        }
        int startedCount = 0;
        int crashedCount = 0;
        int transitionalCount = 0;
        int instanceDisabledCount = 0;

        for (int i = 0; i < total; i++) {
            if (getChildAt(i) instanceof LanguageServerProcessTreeNode child) {
                ServerStatus status = child.getServerStatus();
                boolean enabled = child.getLanguageServer().isEnabled();
                boolean hasError = child.getLanguageServer().getServerError() != null;

                if (!enabled) {
                    instanceDisabledCount++;
                } else if (status == ServerStatus.started) {
                    startedCount++;
                } else if (status == ServerStatus.stopped && hasError) {
                    crashedCount++;
                } else if (isTransitional(status)) {
                    transitionalCount++;
                }
            }
        }

        if (instanceDisabledCount == total) {
            return getDisabledBadge(project);
        }
        if (startedCount == total) {
            return "[started]";
        }
        if (startedCount > 0) {
            return "[" + startedCount + "/" + total + " started]";
        }
        if (transitionalCount > 0) {
            return "[starting]";
        }
        if (crashedCount > 0) {
            return total > 1 ? "[" + crashedCount + "/" + total + " crashed]" : "[crashed]";
        }
        return "[stopped]";
    }

    /**
     * Returns true if this language server has no process yet, and starts for a selected file once IntelliJ has
     * indexed.
     *
     * @param project the project, or null for the one of this node.
     * @return true if this language server waits for the indexing, and false otherwise.
     */
    boolean isWaitingForIndexing(@Nullable Project project) {
        Project p = project != null ? project : getProject();
        return getChildCount() == 0 && p != null && !p.isDisposed()
                && ProjectIndexingManager.getInstance(p).isWaitingServer(serverDefinition.getId());
    }

    public @Nullable String getStatusBadge() {
        return getStatusBadge(null);
    }

    /**
     * Returns the pending idle stop text to show on this server node, or {@code null} when no idle stop is pending
     * or when multiple instances of this definition would make a single pending stop display misleading.
     */
    public @Nullable String getPendingStopText(@Nullable Project project) {
        PendingStopSummary summary = collectPendingStopSummary(project);
        if (summary != null && summary.unambiguous()) {
            return summary.pendingChildren().get(0).info().formatTreeText();
        }
        return null;
    }

    public @Nullable String getPendingStopText() {
        return getPendingStopText(null);
    }

    public @Nullable String getToolTipText(@Nullable Project project) {
        StringBuilder sb = new StringBuilder("<html>");
        sb.append("<b>Language Server:</b> ").append(escapeHtml(getDisplayName()));
        sb.append(" (").append(escapeHtml(serverDefinition.getId())).append(")");
        String serverInfo = LanguageServerTreeRenderer.formatServerInfo(getServerInfo());
        if (serverInfo != null) {
            sb.append("<br/><b>Server:</b> ").append(escapeHtml(serverInfo));
        }
        sb.append("<br/>");
        boolean disabled = isDisabled(project);
        sb.append("<b>Status:</b> ").append(disabled ? "Disabled" : "Enabled");
        int total = getChildCount();
        if (total > 0) {
            sb.append("<br/><b>Instances:</b> ").append(total);
            String badge = getStatusBadge(project);
            if (badge != null) {
                sb.append(" ").append(escapeHtml(badge));
            }
        }
        if (disabled) {
            sb.append("<br/><b>Reason:</b> ").append(escapeHtml(getDisabledReason(project)));
        }
        PendingStopSummary pendingStopSummary = disabled ? null : collectPendingStopSummary(project);
        if (pendingStopSummary != null && !pendingStopSummary.pendingChildren().isEmpty()) {
            if (pendingStopSummary.unambiguous()) {
                sb.append("<br/><b>Pending Stop:</b> ")
                        .append(pendingStopSummary.pendingChildren().get(0).info().formatTooltipText());
            } else {
                for (PendingChild entry : pendingStopSummary.pendingChildren()) {
                    String instanceLabel = entry.node().getLanguageServer().getInstanceLabel();
                    sb.append("<br/><b>Pending Stop");
                    if (instanceLabel != null) {
                        sb.append(" (").append(escapeHtml(instanceLabel)).append(")");
                    }
                    sb.append(":</b> ").append(entry.info().formatTooltipText());
                }
            }
        }
        Throwable error = findFirstError();
        if (error != null && error.getMessage() != null) {
            sb.append("<br/><b>Error:</b> ").append(escapeHtml(error.getMessage()));
        }
        var update = getUpdate();
        if (update != null) {
            sb.append("<br/>").append(escapeHtml(LanguageServerBundle.message(
                    "lsp.console.explorer.update.available.tooltip", update.latest(), update.installed())));
        }
        sb.append("</html>");
        return sb.toString();
    }

    public @Nullable String getToolTipText() {
        return getToolTipText(null);
    }

    /**
     * Returns the text which says that a newer release of what the installer of the language server downloaded is
     * available, as "Update available: 0.17.1", or null if there is none (#2835).
     *
     * @return the text of the newer release, or null.
     */
    @ApiStatus.Internal
    public @Nullable String getUpdateText() {
        var update = getUpdate();
        return update != null ? LanguageServerBundle.message("lsp.console.explorer.update.available", update.latest())
                : null;
    }

    private @Nullable InstalledReleases.Update getUpdate() {
        String id = serverDefinition.getId();
        if (id == null || ApplicationManager.getApplication() == null) {
            // Without an application, as in a unit test of the renderer, nothing was installed
            return null;
        }
        return InstalledReleases.getInstance().getUpdate(InstalledReleases.languageServerKey(id));
    }

    private @Nullable Throwable findFirstError() {
        for (int i = 0; i < getChildCount(); i++) {
            if (getChildAt(i) instanceof LanguageServerProcessTreeNode child) {
                Throwable err = child.getLanguageServer().getServerError();
                if (err != null) {
                    return err;
                }
            }
        }
        return null;
    }

    private static @NotNull String escapeHtml(@Nullable String text) {
        return text != null ? StringUtil.escapeXmlEntities(text) : "";
    }

    private @Nullable PendingStopSummary collectPendingStopSummary(@Nullable Project project) {
        if (!isEnabled(project)) {
            return null;
        }
        int total = getChildCount();
        if (total == 0) {
            return null;
        }
        int startedCount = 0;
        boolean hasTransitional = false;
        boolean hasActiveStarted = false;
        List<PendingChild> pendingChildren = new ArrayList<>();

        for (int i = 0; i < total; i++) {
            if (getChildAt(i) instanceof LanguageServerProcessTreeNode child) {
                if (!child.getLanguageServer().isEnabled()) {
                    continue;
                }
                ServerStatus status = child.getServerStatus();
                if (isTransitional(status)) {
                    hasTransitional = true;
                } else if (status == ServerStatus.started) {
                    startedCount++;
                    var info = child.getPendingStopInfo();
                    if (info == null) {
                        hasActiveStarted = true;
                    } else {
                        pendingChildren.add(new PendingChild(child, info));
                    }
                }
            }
        }

        if (pendingChildren.isEmpty()) {
            return null;
        }
        boolean unambiguous = !hasTransitional && !hasActiveStarted && startedCount > 0 && hasUniformStopDisplay(pendingChildren);
        return new PendingStopSummary(unambiguous, pendingChildren);
    }

    private static boolean hasUniformStopDisplay(@NotNull List<PendingChild> pendingChildren) {
        if (pendingChildren.size() <= 1) {
            return true;
        }
        var first = pendingChildren.get(0).info();
        String firstTime = first.formatTime();
        for (int i = 1; i < pendingChildren.size(); i++) {
            var current = pendingChildren.get(i).info();
            if (current.timeoutSeconds() != first.timeoutSeconds()
                    || !Objects.equals(current.stopAt(), first.stopAt())
                    || !Objects.equals(current.formatTime(), firstTime)) {
                return false;
            }
        }
        return true;
    }

    private record PendingChild(@NotNull LanguageServerProcessTreeNode node,
                                @NotNull LanguageServerProcessTreeNode.PendingStopInfo info) {
    }

    private record PendingStopSummary(boolean unambiguous, @NotNull List<PendingChild> pendingChildren) {
    }

    private static boolean isTransitional(ServerStatus status) {
        return status == ServerStatus.starting
                || status == ServerStatus.stopping
                || status == ServerStatus.checking_installed
                || status == ServerStatus.installing;
    }
}
