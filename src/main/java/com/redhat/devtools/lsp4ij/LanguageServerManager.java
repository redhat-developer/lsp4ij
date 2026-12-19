/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

public class LanguageServerManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerManager.class);

    private final Project project;

    private LanguageServerManager(Project project) {
        this.project = project;
    }

    /**
     * Returns the language server manager instance for the given project.
     *
     * @param project the project.
     * @return the language server manager instance for the given project.
     */
    public static LanguageServerManager getInstance(@NotNull Project project) {
        return project.getService(LanguageServerManager.class);
    }

    /**
     * Returns the server status of the given language server id and null otherwise. For a definition with several
     * language server instances, this is the status of the one created first; a plugin that knows the root uses
     * {@link #getServerStatus(String, WorkspaceFolder)}, which gives the status of the instance with that root.
     *
     * @param languageServerId the language server id.
     * @return the server status of the given language server id and null otherwise.
     */
    @Nullable
    public ServerStatus getServerStatus(@NotNull String languageServerId) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return null;
        }
        return getServerStatus(serverDefinition);
    }

    /**
     * Returns the server status of the given language server.
     *
     * @param serverDefinition the language server definition.
     * @return the server status of the given language server.
     */
    @NotNull
    private ServerStatus getServerStatus(@NotNull LanguageServerDefinition serverDefinition) {
        // The started servers keep the order in which they were created, so this is the instance created first
        for (var ls : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
            if (serverDefinition.equals(ls.getServerDefinition())) {
                return ls.getServerStatus();
            }
        }
        return ServerStatus.none;
    }

    /**
     * Returns the server status of the language server instance with the given root, for a definition with several
     * instances, see {@link com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy#hasServerInstances()}.
     * For a definition without instances, this is {@link #getServerStatus(String)}.
     *
     * @param languageServerId the language server id.
     * @param instanceRoot     the root of the language server instance.
     * @return the server status of the instance, {@link ServerStatus#none} if there is none, and null if there is no
     * language server with the given id.
     */
    @Nullable
    public ServerStatus getServerStatus(@NotNull String languageServerId,
                                        @NotNull WorkspaceFolder instanceRoot) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return null;
        }
        if (!serverDefinition.hasServerInstances()) {
            return getServerStatus(serverDefinition);
        }
        var instance = LanguageServiceAccessor.getInstance(project)
                .findInstance(serverDefinition, serverDefinition.normalizeServerInstanceRoot(instanceRoot));
        return instance != null ? instance.getServerStatus() : ServerStatus.none;
    }

    // --------------------- Server status

    /**
     * Start the given language server id with default {@link StartOptions#DEFAULT}
     *
     * @param languageServerId the language server id to start.
     */
    public void start(@NotNull String languageServerId) {
        start(languageServerId, StartOptions.DEFAULT);
    }

    /**
     * Start the given language server id with the given start options.
     *
     * @param languageServerId the language server id to start.
     */
    public void start(@NotNull String languageServerId,
                      @NotNull StartOptions options) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return;
        }
        start(serverDefinition, options);
    }

    // --------------------- Start language server

    /**
     * Start the given language server with default {@link StartOptions#DEFAULT}
     *
     * @param serverDefinition the language server to start.
     */
    public void start(@NotNull LanguageServerDefinition serverDefinition) {
        start(serverDefinition, StartOptions.DEFAULT);
    }

    /**
     * Start the given language server with the given start options. For a definition with several language server
     * instances, an instance that a stop or too many failed starts switched off starts again only with
     * {@link StartOptions#isWillEnable()}, as a definition that is switched off does.
     * <p>
     * A language server that the user switched off in its settings, in all projects or in this project, doesn't start,
     * whatever the options: this returns without doing anything, and logs it. It doesn't throw, and doesn't switch the
     * language server on, as {@link StartOptions#isWillEnable()}, which the default options have, does otherwise, also
     * not with {@link LanguageServerEnablementSupport#setEnabled(boolean, Project)} of its factory. Only its settings,
     * or Enable and Start, switch it on again.
     * </p>
     *
     * @param serverDefinition the language server to start.
     * @param options          the start options.
     * @throws LanguageServerException if the definition is switched off, as by a stop or by its factory, and the options
     *                                 don't switch it on.
     */
    public void start(@NotNull LanguageServerDefinition serverDefinition,
                      @NotNull StartOptions options) {
        if (checkDisabledInSettings(serverDefinition)) {
            return;
        }
        if (!serverDefinition.isEnabled(project) && !options.isWillEnable()) {
            throw new LanguageServerException("Server definition '" + serverDefinition.getId() + "' cannot be forced to be enable.");
        }
        // 1. Try to start the language server which has been already started.
        boolean started = false;
        for (var ls : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
            if (serverDefinition.equals(ls.getServerDefinition())) {
                // An instance that waits for the check of its own installer starts once its installer starts the
                // definition, not when the installer of another instance does
                if ((ls.isEnabled() || options.isWillEnable())
                        && (options.isForceRestart() || ls.getServerStatus() != ServerStatus.started)
                        && !ls.isWaitingForItsInstallation()) {
                    ls.restart();
                }
                started = true;
            }
        }
        if (started) {
            return;
        }
        // 2. The language server has never started, start it.
        LanguageServiceAccessor.getInstance(project).findAndStartLanguageServerIfNeeded(serverDefinition, options.isForceStart(), project);
    }

    /**
     * Starts the language server instance with the given root, for a definition with several instances, see
     * {@link com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy#hasServerInstances()}. The
     * instance is restarted if it isn't started, or if {@link StartOptions#isForceRestart()} is set. If there is no
     * instance with that root, {@link StartOptions#isForceStart()} creates and starts it; without it, the open files of
     * the language server are connected, as {@link #start(String, StartOptions)} does. An instance that a stop or too
     * many failed starts switched off starts again only with {@link StartOptions#isWillEnable()}, as a definition that
     * is switched off does. For a definition without instances, this is {@link #start(String, StartOptions)}.
     * <p>
     * A language server that the user switched off in its settings, in all projects or in this project, doesn't start,
     * whatever the options: this returns without doing anything, and logs it, as
     * {@link #start(LanguageServerDefinition, StartOptions)} does.
     * </p>
     *
     * @param languageServerId the language server id.
     * @param instanceRoot     the root of the language server instance.
     * @param options          the start options.
     * @throws LanguageServerException if the instance or its definition is switched off, as by a stop, and the options
     *                                 don't switch it on.
     */
    public void start(@NotNull String languageServerId,
                      @NotNull WorkspaceFolder instanceRoot,
                      @NotNull StartOptions options) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return;
        }
        if (!serverDefinition.hasServerInstances()) {
            start(serverDefinition, options);
            return;
        }
        if (checkDisabledInSettings(serverDefinition)) {
            return;
        }
        if (!serverDefinition.isEnabled(project) && !options.isWillEnable()) {
            throw new LanguageServerException("Server definition '" + serverDefinition.getId() + "' cannot be forced to be enable.");
        }
        var accessor = LanguageServiceAccessor.getInstance(project);
        var root = serverDefinition.normalizeServerInstanceRoot(instanceRoot);
        var instance = options.isForceStart()
                ? accessor.getOrCreateInstance(serverDefinition, root)
                : accessor.findInstance(serverDefinition, root);
        if (instance == null) {
            if (options.isWillEnable()) {
                // The open files get no instance of a definition that is switched off, and there is no instance that a
                // restart would switch on
                serverDefinition.setEnabled(true, project);
            }
            // As without a root: the instance starts if one of its files is open
            accessor.findAndStartLanguageServerIfNeeded(serverDefinition, false, project);
            return;
        }
        if (!instance.isEnabled() && !options.isWillEnable()) {
            throw new LanguageServerException("The language server instance '" + root.getUri() + "' of '"
                    + serverDefinition.getId() + "' cannot be forced to be enabled.");
        }
        if (options.isForceRestart() || instance.getServerStatus() != ServerStatus.started) {
            instance.restartOnItsOwn();
        }
    }

    /**
     * Returns true if the user switched the given language server off in its settings, and logs that it doesn't start:
     * before a restart or {@link StartOptions#isWillEnable()}, which would switch it on, or throw for it.
     */
    private boolean checkDisabledInSettings(@NotNull LanguageServerDefinition serverDefinition) {
        var scope = LanguageServerEnablement.getDisabledScope(serverDefinition, project);
        if (scope == null) {
            return false;
        }
        LOGGER.info("The language server '{}' doesn't start: the user disabled it {}", serverDefinition.getId(),
                scope == LanguageServerEnablement.Scope.ALL_PROJECTS
                        ? "in all projects"
                        : "in the project '" + project.getName() + "'");
        return true;
    }

    // --------------------- Stop language server

    /**
     * Stop the given language server id with default {@link StopOptions#DEFAULT}
     *
     * @param languageServerId the language server id to stop.
     */
    public void stop(@NotNull String languageServerId) {
        stop(languageServerId, StopOptions.DEFAULT);
    }

    /**
     * Stop the given language server id with the given stop options.
     *
     * @param languageServerId the language server id to stop.
     */
    public void stop(@NotNull String languageServerId,
                     @NotNull StopOptions options) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return;
        }
        stop(serverDefinition, options);
    }

    /**
     * Stop the given language server with the given start options. With {@link StopOptions#isWillDisable()}, the
     * definition is switched off, which keeps all its language server instances off until it is switched on again; an
     * instance that a stop with its root switched off stays off then.
     *
     * @param serverDefinition the language server to stop.
     */
    public void stop(@NotNull LanguageServerDefinition serverDefinition,
                     @NotNull StopOptions options) {
        if (options.isWillDisable()) {
            // 1. Disable language server, also when none runs, and so all its instances, which aren't switched off on
            // their own: switching the definition on again, as after an installation, switches them on
            serverDefinition.setEnabled(false, project);
        }
        // 2. Stop language server
        for (var ls : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
            if (serverDefinition.equals(ls.getServerDefinition())) {
                if (!options.isWillDisable()) {
                    ls.stop();
                } else if (ls.getInstanceRoot() != null) {
                    ls.stopAndRefreshEditorFeature();
                } else {
                    ls.stopAndDisable();
                }
            }
        }
    }

    /**
     * Stops the language servers of the given definition in this project, and removes the code vision, inlay hints and
     * folding of their open editors, as a stop which switches the definition off does, for a definition that the user
     * switched off in its settings: the settings keep it off, so the switch of the IDE session stays as it is. An
     * instance whose stop fails doesn't keep the others from stopping.
     *
     * @param serverDefinition the language server definition, switched off in its settings.
     * @throws RuntimeException the failure of the first instance whose stop failed, with those of the others suppressed,
     *                          once all of them were stopped.
     */
    @ApiStatus.Internal
    public void stopAndRefreshEditorFeature(@NotNull LanguageServerDefinition serverDefinition) {
        RuntimeException failure = null;
        for (var ls : instancesOf(serverDefinition)) {
            try {
                ls.stopAndRefreshEditorFeature();
            } catch (RuntimeException e) {
                if (e instanceof ControlFlowException) {
                    throw e;
                }
                if (failure == null) {
                    failure = e;
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    /**
     * Stops the language server instance with the given root, for a definition with several instances, see
     * {@link com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy#hasServerInstances()}. With
     * {@link StopOptions#isWillDisable()}, only that instance is switched off, and the others keep working; a restart
     * of it, or {@link #start(String, WorkspaceFolder, StartOptions)} with {@link StartOptions#isWillEnable()}, switches
     * it on again. For a definition without instances, this is {@link #stop(String, StopOptions)}.
     *
     * @param languageServerId the language server id.
     * @param instanceRoot     the root of the language server instance.
     * @param options          the stop options.
     */
    public void stop(@NotNull String languageServerId,
                     @NotNull WorkspaceFolder instanceRoot,
                     @NotNull StopOptions options) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return;
        }
        if (!serverDefinition.hasServerInstances()) {
            stop(serverDefinition, options);
            return;
        }
        var instance = LanguageServiceAccessor.getInstance(project)
                .findInstance(serverDefinition, serverDefinition.normalizeServerInstanceRoot(instanceRoot));
        if (instance == null) {
            return;
        }
        if (options.isWillDisable()) {
            instance.stopAndDisable();
        } else {
            instance.stop();
        }
    }

    // --------------------- Install language server

    /**
     * Install the given language server id with the given server installation context.
     *
     * @param languageServerId the language server id to install.
     */
    public void install(@NotNull String languageServerId,
                        @NotNull ServerInstallationContext context) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return;
        }
        install(serverDefinition, context);
    }

    /**
     * Install the given language server definition with the given server installation context.
     *
     * @param serverDefinition the language server to install.     *
     * @param context          the server installation context.
     */
    public void install(@NotNull LanguageServerDefinition serverDefinition,
                        @NotNull ServerInstallationContext context) {
        if (serverDefinition.hasServerInstances()) {
            installForInstances(serverDefinition, context);
            return;
        }
        boolean found = false;
        for (var ls : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
            if (serverDefinition.equals(ls.getServerDefinition())) {
                // The language server has already been started, use this instance to install it
                found = true;
                ls.install(context);
            }
        }
        if (!found) {
            // The language server has never been started, create a new instance and install it
            var ls = LanguageServiceAccessor.getInstance(project)
                    .forceCreateServer(serverDefinition);
            ls.install(context);
        }
    }

    /**
     * Installs a language server with several instances: the installer runs once, as it installs the language server
     * for all of them. The instances that run are stopped for it, and started again once it is done, as a language
     * server without instances is. Without an instance, a language server is created only for the installation: one
     * without a root would serve every file of the definition.
     */
    private void installForInstances(@NotNull LanguageServerDefinition serverDefinition,
                                     @NotNull ServerInstallationContext context) {
        var instances = instancesOf(serverDefinition);
        if (instances.isEmpty()) {
            var installation = new LanguageServerWrapper(project, serverDefinition);
            installation.install(context)
                    .whenComplete((status, error) -> installation.stopAndDispose(false));
            return;
        }
        List<LanguageServerWrapper> running = new ArrayList<>();
        for (var instance : instances) {
            if (instance.getServerStatus() == ServerStatus.starting || instance.getServerStatus() == ServerStatus.started
                    // Or would have, as the user answered Not now to the question of its installer (#1958)
                    || instance.isWaitingForTheUserToInstall()) {
                running.add(instance);
            }
        }
        // The installing instance stops and starts again by itself
        var installing = running.isEmpty() ? instances.get(0) : running.get(0);
        var others = running.stream().filter(instance -> instance != installing).toList();
        CompletableFuture.allOf(others.stream().map(LanguageServerWrapper::stop).toArray(CompletableFuture[]::new))
                // A stop that fails must not keep the installation from running
                .handle((unused, error) -> null)
                .thenCompose(unused -> installing.install(context))
                // The instances that were stopped for the installation ran before it, so they start again, also when
                // it failed, but not those switched off meanwhile
                .whenComplete((status, error) -> others.forEach(LanguageServerWrapper::startIfEnabled));
    }

    /**
     * Returns the language server instances of the given definition, in the order in which they were created.
     */
    private @NotNull List<LanguageServerWrapper> instancesOf(@NotNull LanguageServerDefinition serverDefinition) {
        return LanguageServiceAccessor.getInstance(project).getStartedServers()
                .stream()
                .filter(languageServer -> serverDefinition.equals(languageServer.getServerDefinition()))
                .toList();
    }

    // --------------------- Get language server

    /**
     * Returns the initialized language server item from the given language server id and null otherwise. For a
     * definition with several language server instances, this is the one created first, which is started if it
     * stopped, of those that don't wait for the check of their installer; a plugin that knows the file uses
     * {@link #getLanguageServer(String, VirtualFile)}, which gives the instance that serves it, and
     * {@link #getLanguageServers(String)} gives all of them. {@link #getStartedLanguageServers(String)} gives those that
     * are started without starting any.
     *
     * @param languageServerId the language server id.
     * @return the initialized language server item from the given language server id and null otherwise.
     */
    public CompletableFuture<@Nullable LanguageServerItem> getLanguageServer(@NotNull String languageServerId) {
        LanguageServerDefinition serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (serverDefinition.hasServerInstances()) {
            // Without a file, nothing tells which instance is meant: take the one created first, and create none. An
            // instance that waits for the check of its own installer starts once its installer starts the definition
            return instancesOf(serverDefinition).stream()
                    .filter(instance -> !instance.isWaitingForItsInstallation())
                    .findFirst()
                    .map(LanguageServerManager::getInitializedServer)
                    .orElseGet(() -> CompletableFuture.completedFuture(null));
        }
        return LanguageServiceAccessor.getInstance(project)
                .getLanguageServers(Set.of(serverDefinition), null, null)
                .thenApply(servers -> {
                    if (servers.isEmpty()) {
                        return null;
                    }
                    return servers.get(0);
                });
    }

    /**
     * Returns the initialized language server item that serves the given file, and null if there is none. For a
     * definition with several language server instances, see
     * {@link com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy#hasServerInstances()}, this is
     * the instance that has the file connected, or the instance of the file's root, which is created and started if
     * needed. The file isn't connected to the language server. For a definition without instances, this is
     * {@link #getLanguageServer(String)}.
     *
     * @param languageServerId the language server id.
     * @param file             the file.
     * @return the initialized language server item that serves the given file, and null if there is none.
     */
    public CompletableFuture<@Nullable LanguageServerItem> getLanguageServer(@NotNull String languageServerId,
                                                                            @NotNull VirtualFile file) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return CompletableFuture.completedFuture(null);
        }
        if (!serverDefinition.hasServerInstances()) {
            return getLanguageServer(languageServerId);
        }
        // A workspace folder strategy can need read access, and do I/O
        CompletableFuture<LanguageServerWrapper> instance = new CompletableFuture<>();
        ReadAction.nonBlocking(() -> LanguageServiceAccessor.getInstance(project).getOrCreateInstanceOf(file, serverDefinition))
                .expireWith(project)
                .submit(AppExecutorUtil.getAppExecutorService())
                .onSuccess(instance::complete)
                .onError(error -> {
                    if (error instanceof CancellationException || error instanceof ProcessCanceledException) {
                        instance.complete(null);
                    } else {
                        instance.completeExceptionally(error);
                    }
                });
        return instance.thenCompose(languageServer -> languageServer != null
                ? getInitializedServer(languageServer)
                : CompletableFuture.completedFuture(null));
    }

    /**
     * Returns the initialized language server items of the given language server id: all instances of a definition
     * with several, in the order in which they were created, and the one language server of a definition without
     * instances. Instances that stopped are started again, so this starts the process of each of them. A language
     * server that goes meanwhile, as its definition is removed or changed, is left out.
     *
     * @param languageServerId the language server id.
     * @return the initialized language server items of the given language server id.
     */
    public CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(@NotNull String languageServerId) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return CompletableFuture.completedFuture(List.of());
        }
        var accessor = LanguageServiceAccessor.getInstance(project);
        return accessor.getLanguageServers(Set.of(serverDefinition), null, null)
                .thenApply(servers -> {
                    // In the order of the instances, instead of the order in which they were initialized
                    var order = new ArrayList<>(accessor.getStartedServers());
                    var sorted = new ArrayList<>(servers);
                    // An instance that left the started servers since, as its definition was removed or changed, is
                    // gone: it is left out, rather than sorted first
                    sorted.removeIf(server -> !order.contains(server.getServerWrapper()));
                    sorted.sort(Comparator.comparingInt(server -> order.indexOf(server.getServerWrapper())));
                    return sorted;
                });
    }

    /**
     * Returns the initialized language servers of the given file which the filters accept, with the file connected to
     * each of them, as the features of LSP4IJ get them: for a feature that a plugin implements itself, such as a
     * {@code FormattingService}, a rename handler or an import optimizer, whose requests must reach a language server
     * that has the current text of the file.
     * <ul>
     * <li>The language servers whose mappings match the file are started if needed, and the file's document is opened
     * with each of them, with its unsaved text, also when no editor shows the file.</li>
     * <li>When the caller can read the file, which includes a write action, the edits of the file which weren't sent
     * yet are sent now, so that a request made after them reaches the language server after them.</li>
     * <li>A language server whose client features aren't enabled for the file, see
     * {@link LSPClientFeatures#isEnabled(VirtualFile)}, is left out, and so is one that fails to start or to connect
     * the file, unless all are: the future then completes exceptionally with the failure of the first.</li>
     * </ul>
     * Unlike {@link #getLanguageServer(String, VirtualFile)}, this connects the file.
     * <p>
     * Experimental while it is new: it came with LSP4IJ 0.30.3, and graduates once a release has kept it unchanged, see
     * <a href="https://github.com/redhat-developer/lsp4ij/issues/2753">#2753</a>.
     *
     * @param file                       the file.
     * @param beforeStartingServerFilter the filter of the client features of each matched language server, before it
     *                                   is started, or null for all: a language server that it rejects isn't started.
     * @param afterStartingServerFilter  the filter of the client features of each language server once it is
     *                                   initialized, for example on its server capabilities, or null for all.
     * @return the initialized language servers of the file which the filters accept, each with the file connected.
     */
    @ApiStatus.Experimental
    public CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(@NotNull PsiFile file,
                                                                                   @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                                                   @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter) {
        return LanguageServiceAccessor.getInstance(project)
                .getLanguageServers(file, beforeStartingServerFilter, afterStartingServerFilter);
    }

    /**
     * Returns the started language server items of the given language server id: the instances of a definition with
     * several that are started, in the order in which they were created, and the one language server of a definition
     * without instances if it is started. A language server is started once it is initialized. Unlike
     * {@link #getLanguageServer(String)} and {@link #getLanguageServers(String)}, this starts nothing: it neither
     * creates, starts nor restarts a language server, and doesn't wait for one that is starting. The list is empty
     * when none is started, and when there is no language server with the given id.
     *
     * @param languageServerId the language server id.
     * @return the started language server items of the given language server id.
     */
    @NotNull
    public List<LanguageServerItem> getStartedLanguageServers(@NotNull String languageServerId) {
        var serverDefinition = LanguageServersRegistry.getInstance().getServerDefinition(project, languageServerId);
        if (serverDefinition == null) {
            return List.of();
        }
        return instancesOf(serverDefinition).stream()
                .map(LanguageServerManager::getStartedServer)
                .filter(Objects::nonNull)
                .toList();
    }

    private static @Nullable LanguageServerItem getStartedServer(@NotNull LanguageServerWrapper languageServer) {
        // Read once: a stop clears it
        var server = languageServer.getLanguageServer();
        return server != null && languageServer.getServerStatus() == ServerStatus.started
                ? new LanguageServerItem(server, languageServer)
                : null;
    }

    private static @NotNull CompletableFuture<@Nullable LanguageServerItem> getInitializedServer(@NotNull LanguageServerWrapper languageServer) {
        if (!languageServer.isEnabled()) {
            return CompletableFuture.completedFuture(null);
        }
        return languageServer.getInitializedServer()
                .thenApply(server -> server != null ? new LanguageServerItem(server, languageServer) : null)
                // As for the language servers of a request: a stop or restart while it starts is no error
                .exceptionally(LanguageServiceAccessor::handleFutureException);
    }

    /**
     * The start options.
     */
    public static class StartOptions {

        public static final StartOptions DEFAULT = new StartOptions();

        private boolean forceRestart;

        private boolean forceStart;

        private boolean willEnable;

        public StartOptions() {
            setWillEnable(true)
                    .setForceStart(false)
                    .setForceRestart(true);
        }

        /**
         * Returns true if the language server should be started even if there are no open files corresponding to the language server and false otherwise.
         *
         * @return true if the language server should be started even if there are no open files corresponding to the language server and false otherwise.
         */
        public boolean isForceStart() {
            return forceStart;
        }

        /**
         * Set true if the language server should be started even if there are no open files corresponding to the language server and false otherwise.
         *
         * <p>
         * For a definition with several language server instances, nothing tells which instance to create without a
         * file, so this starts none if none exists yet: {@link LanguageServerManager#start(String, WorkspaceFolder, StartOptions)} starts the
         * instance with a given root.
         * </p>
         *
         * @param forceStart true if the language server should be started even if there are no open files corresponding to the language server and false otherwise.
         * @return the start options instance.
         */
        public StartOptions setForceStart(boolean forceStart) {
            this.forceStart = forceStart;
            return this;
        }

        /**
         * Returns true if the enabled state must be set before startup and false otherwise.
         *
         * <p>
         * If enable and start is set to false, and the language server is disabled, the start method will throw  {@link LanguageServerException}.
         * </p>
         *
         * @return true if the enabled state must be set before startup and false otherwise.
         */
        public boolean isWillEnable() {
            return willEnable;
        }

        /**
         * Set true if the enabled state must be set before startup and false otherwise.
         *
         * <p>
         * If enable and start is set to false, and the language server is disabled, the start method will throw  {@link LanguageServerException}.
         * </p>
         *
         * @param willEnable true if the enabled state must be set before startup and false otherwise.
         * @return the start options.
         */
        public StartOptions setWillEnable(boolean willEnable) {
            this.willEnable = willEnable;
            return this;
        }

        public boolean isForceRestart() {
            return forceRestart;
        }

        public StartOptions setForceRestart(boolean forceRestart) {
            this.forceRestart = forceRestart;
            return this;
        }
    }

    /**
     * The stop options.
     */
    public static class StopOptions {

        public static final StopOptions DEFAULT = new StopOptions();

        private boolean willDisable;

        public StopOptions() {
            setWillDisable(true);
        }

        /**
         * Returns true if the language server must be disabled after stopping the language server and false otherwise.
         *
         * @return true if the language server must be disabled after stopping the language server and false otherwise.
         */
        public boolean isWillDisable() {
            return willDisable;
        }

        /**
         * Set true if the language server must be disabled after stopping the language server and false otherwise.
         *
         * @param willDisable true if the language server must be disabled after stopping the language server and false otherwise.
         * @return the stop options.
         */
        public StopOptions setWillDisable(boolean willDisable) {
            this.willDisable = willDisable;
            return this;
        }
    }


}
