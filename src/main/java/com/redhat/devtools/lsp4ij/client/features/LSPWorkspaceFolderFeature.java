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
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.ConfigurableWorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.ProjectWorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Workspace folder feature for LSP.
 *
 * <p>This feature manages how workspace folders are discovered and sent to the language server.
 * By default, it uses the project base directories. You can customize this by providing a JSON
 * configuration to use content roots and/or marker-based detection.</p>
 */
@ApiStatus.Experimental
public class LSPWorkspaceFolderFeature {

    private LSPClientFeatures clientFeatures;

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPWorkspaceFolderFeature.class);

    private WorkspaceFolderStrategy strategy;

    // Set and reset with the lock, which is not held while the strategy is created: a stop of the language server
    // resets the strategy with the monitor of the language server, and must not wait for createStrategy(), which
    // can be a plugin's
    private final Object strategyLock = new Object();
    private int strategyResets;

    // Thread-safe set for tracking notified workspace folders
    private final Set<String> notifiedWorkspaceFolders = ConcurrentHashMap.newKeySet();

    /**
     * Sets the containing client features.
     *
     * @param clientFeatures the client features to associate with this workspace folder feature
     */
    void setClientFeatures(@NotNull LSPClientFeatures clientFeatures) {
        this.clientFeatures = clientFeatures;
    }

    /**
     * Returns the containing client features.
     *
     * @return the associated {@link LSPClientFeatures}
     */
    @NotNull
    protected LSPClientFeatures getClientFeatures() {
        return clientFeatures;
    }

    /**
     * Returns the workspace folder strategy, which {@link #createStrategy()} creates when it is first asked for, and
     * again after a reset. Threads that ask for it at once get the same strategy.
     *
     * @return the workspace folder strategy
     */
    @NotNull
    public WorkspaceFolderStrategy getStrategy() {
        while (true) {
            int resets;
            synchronized (strategyLock) {
                if (strategy != null) {
                    return strategy;
                }
                resets = strategyResets;
            }
            // Without the lock: createStrategy() can be a plugin's, and the strategy can be reset meanwhile
            var created = createStrategy();
            synchronized (strategyLock) {
                if (strategy == null && resets == strategyResets) {
                    strategy = created;
                }
                if (strategy != null) {
                    // This one, or the one that another thread created since the last reset and kept first
                    return strategy;
                }
            }
            // A reset came meanwhile, after which this one can come from the configuration before
        }
    }

    /**
     * Creates the default workspace folder strategy.
     * Override this method to provide a different default strategy. It can be called by several threads at once, and
     * again for a strategy reset while it was created, of which one strategy is kept.
     *
     * @return the default workspace folder strategy
     */
    @NotNull
    protected WorkspaceFolderStrategy createStrategy() {
        return new ProjectWorkspaceFolderStrategy();
    }

    /**
     * Drops the workspace folder strategy, so that the next {@link #getStrategy()} creates it again with
     * {@link #createStrategy()}, as when the configuration that the strategy is created from changes.
     */
    @ApiStatus.Internal
    protected final void resetStrategy() {
        synchronized (strategyLock) {
            strategy = null;
            // A strategy that is being created meanwhile can come from the configuration before, so it is not kept
            strategyResets++;
        }
    }

    /**
     * Returns the initial workspace folders to send during initialization.
     *
     * @param project the project
     * @return the list of workspace folders
     */
    @ApiStatus.Internal
    @NotNull
    public List<WorkspaceFolder> getInitialWorkspaceFolders(@NotNull Project project) {
        List<WorkspaceFolder> folders = getStrategy().getInitialWorkspaceFolders(project, getClientFeatures());

        var instanceRoot = getInstanceRoot();
        if (instanceRoot != null) {
            folders = getFoldersOfInstance(folders, instanceRoot, project);
        }

        // Track folders that were sent during initialization
        for (WorkspaceFolder folder : folders) {
            notifiedWorkspaceFolders.add(folder.getUri());
        }

        return folders;
    }

    private @Nullable WorkspaceFolder getInstanceRoot() {
        var languageServer = getClientFeatures().getServerWrapper();
        return languageServer != null ? languageServer.getInstanceRoot() : null;
    }

    private boolean belongsToInstance(@NotNull WorkspaceFolder folder,
                                      @NotNull WorkspaceFolder instanceRoot,
                                      @NotNull Project project) {
        try {
            return getStrategy().belongsToServerInstance(folder, instanceRoot, project, getClientFeatures());
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (Exception e) {
            // A failing strategy must not stop the language server: the folder just doesn't reach it
            LOGGER.warn("Cannot tell whether the workspace folder '" + folder.getUri() + "' belongs to the language server instance '" + instanceRoot.getUri() + "'", e);
            return false;
        }
    }

    private @NotNull List<WorkspaceFolder> getFoldersOfInstance(@NotNull List<WorkspaceFolder> folders,
                                                                @NotNull WorkspaceFolder instanceRoot,
                                                                @NotNull Project project) {
        var strategy = getStrategy();
        var foldersOfInstance = folders.stream()
                .filter(folder -> belongsToInstance(folder, instanceRoot, project))
                .toList();
        return foldersOfInstance.isEmpty() && strategy.sendAllFoldersOnInitialization() ?
                List.of(instanceRoot) : foldersOfInstance;
    }

    /**
     * Computes the workspace folder to notify for the given file without marking it as notified.
     * This method performs I/O operations and should be called outside synchronized blocks.
     *
     * @param file the file being opened
     * @return the workspace folder to notify, or null if not needed
     */
    @ApiStatus.Internal
    @Nullable
    public WorkspaceFolder computeWorkspaceFolderToNotify(@NotNull VirtualFile file) {
        if (getStrategy().sendAllFoldersOnInitialization()) {
            // Strategy sends all folders at initialization, no dynamic notification needed
            return null;
        }

        Project project = getClientFeatures().getProject();
        WorkspaceFolder folder = getStrategy().getWorkspaceFolderForFile(file, project, getClientFeatures());

        var instanceRoot = getInstanceRoot();
        if (folder != null && instanceRoot != null && !belongsToInstance(folder, instanceRoot, project)) {
            // A folder that belongs to no instance or to another one doesn't reach this one
            folder = instanceRoot;
        }

        if (folder != null && !notifiedWorkspaceFolders.contains(folder.getUri())) {
            return folder;
        }

        return null;
    }

    /**
     * Marks a workspace folder as notified.
     * This is a fast operation that should be called inside synchronized blocks.
     *
     * @param folder the workspace folder to mark as notified
     * @return true if the folder was newly added, false if it was already notified
     */
    @ApiStatus.Internal
    public boolean markFolderAsNotified(@NotNull WorkspaceFolder folder) {
        return notifiedWorkspaceFolders.add(folder.getUri());
    }

    /**
     * Clears the tracking of notified workspace folders.
     * This should be called when the language server is restarted.
     */
    @ApiStatus.Internal
    public void reset() {
        notifiedWorkspaceFolders.clear();
    }
}
