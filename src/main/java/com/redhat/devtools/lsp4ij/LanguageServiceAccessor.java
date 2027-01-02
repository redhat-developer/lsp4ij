/*******************************************************************************
 * Copyright (c) 2019 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.lang.Language;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.ModificationTracker;
import com.intellij.openapi.util.SimpleModificationTracker;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EditServerAction;
import com.redhat.devtools.lsp4ij.internal.PsiFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.VirtualFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerFileAssociation;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.runCancellableReadAction;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Language server accessor.
 * <p>
 * This class is considered internal and should not be used in other plugins.
 * <p>
 * If adopters need to collect some language servers, LSP4IJ must provide an API for that.
 */
@ApiStatus.Internal
public class LanguageServiceAccessor implements Disposable {
    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServiceAccessor.class);
    private static final Predicate<LanguageServerWrapper> ACCEPT_ALL_SERVERS = server -> true;
    // The open files connect to a language server which is added, started, enabled or restarted here, one read action
    // per file, rather than on the application pool itself: IntelliJ reports a place that has more than 10 read actions
    // waiting there at once, as when a plugin which brings language servers is installed without a restart, and adds
    // them under a write action while many files are open (#2520)
    private static final ExecutorService OPEN_FILES_EXECUTOR = AppExecutorUtil.createBoundedApplicationPoolExecutor(
            "LSP4IJ open files connection", Runtime.getRuntime().availableProcessors());

    private final Project project;
    private final SimpleModificationTracker modificationTracker = new SimpleModificationTracker();
    // Instances of a definition can start at any time, while other threads go through the started servers. The set
    // keeps the order in which the language servers were created, so that the first one of a definition is its oldest
    private final Set<LanguageServerWrapper> startedServers = new CopyOnWriteArraySet<>();
    // The definitions with instances that said once that an open file gets none, until their configuration changes
    private final Set<LanguageServerDefinition> definitionsWithoutInstanceHint = ConcurrentHashMap.newKeySet();
    // How often the instances of each definition were replaced: the root of an instance chosen before a replacement
    // can come from the configuration before it
    private final Map<LanguageServerDefinition, Integer> replacements = new ConcurrentHashMap<>();
    private final LanguageServerDefinitionListener serverDefinitionListener = new LanguageServerDefinitionListener() {

        @Override
        public void handleAdded(@NotNull LanguageServerDefinitionListener.LanguageServerAddedEvent event) {
            // Bump the accessor-level modification tracker
            modificationTracker.incModificationCount();

            // Check the open files of this project for files that match the added language server and start it if
            // necessary. The accessor of each other open project does so for the files of its own project
            checkCurrentlyOpenFiles(event.serverDefinitions);
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerDefinitionListener.LanguageServerRemovedEvent event) {
            // Bump the accessor-level modification tracker
            modificationTracker.incModificationCount();
            event.serverDefinitions.forEach(definitionsWithoutInstanceHint::remove);
            event.serverDefinitions.forEach(replacements::remove);

            // Dispose all servers which are removed
            // and remove code vision, inlay hints, folding from editors
            List<LanguageServerWrapper> serversToDispose = startedServers
                    .stream()
                    .filter(server -> event.serverDefinitions.contains(server.getServerDefinition()))
                    .toList();
            for (var wrapper : serversToDispose) {
                try {
                    // dispose by removing code vision, inlay hints, folding from editors
                    disposeLoggingFailure(wrapper, !ApplicationManager.getApplication().isUnitTestMode());
                } finally {
                    // Remove each server from the cache once it had its dispose: a cancellation ends the loop, and the
                    // servers it never reached stay started, for a later removal or close to dispose
                    synchronized (startedServers) {
                        startedServers.remove(wrapper);
                    }
                }
            }
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
            List<LanguageServerWrapper> languageServerWrappers = startedServers
                    .stream()
                    .filter(server -> event.serverDefinition.equals(server.getServerDefinition()))
                    .toList();

            // Bump the modification trackers, and the one of the instance roots that the lookups of a file remember
            languageServerWrappers.forEach(LanguageServerWrapper::incrementModificationCount);
            incrementModificationCount();
            // A changed configuration can leave an open file without an instance again
            definitionsWithoutInstanceHint.remove(event.serverDefinition);

            if (event.clientConfigurationContentChanged) {
                // The client configuration can turn the semantic tokens of the language server off, or on again: the
                // open files ask for them again, as when the language server stops, rather than keep the colors they
                // show until they change
                for (var languageServer : languageServerWrappers) {
                    for (var document : languageServer.getOpenedDocuments()) {
                        var file = document.getFile();
                        EditorFeatureManager.getInstance(project).refreshEditorFeature(file,
                                EditorFeatureType.SEMANTIC_TOKENS, true, new VirtualFileCancelChecker(file));
                    }
                }
            }

            // Those which wait for their installation start once they are installed, with the new settings (#2924)
            var startedByTheirInstaller = event.changesInstallation()
                    ? languageServerWrappers.stream().filter(LanguageServerWrapper::isStartedByItsInstaller).toList()
                    : List.<LanguageServerWrapper>of();
            startedByTheirInstaller.forEach(LanguageServerWrapper::expireStartError);

            // Restart all servers where command, working dir or mappings has changed
            // if changes doesn't come from installer.
            if (event.getUpdatedBy() != LanguageServerDefinitionEvent.UpdatedBy.INSTALLER
                    && (event.commandChanged ||
                    event.workingDirChanged ||
                    event.userEnvironmentVariablesChanged ||
                    event.includeSystemEnvironmentVariablesChanged ||
                    event.mappingsChanged ||
                    event.workspaceFolderStrategyConfigurationChanged)) {
                // Without language servers, there is nothing to restart, but the changed strategy can give open files one
                if (usesServerInstances(event.serverDefinition, languageServerWrappers)
                        || (event.workspaceFolderStrategyConfigurationChanged && languageServerWrappers.isEmpty())) {
                    replaceServers(event.serverDefinition, languageServerWrappers);
                } else {
                    for (var languageServer : languageServerWrappers) {
                        // A restart would only ask again whether to install it
                        if (!startedByTheirInstaller.contains(languageServer)) {
                            languageServer.restart();
                        }
                    }
                }
            }
        }
    };

    private LanguageServiceAccessor(@NotNull Project project) {
        this.project = project;
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(serverDefinitionListener);
        if (!project.isDefault()) {
            // And of the language servers which the project shares, which the registry doesn't tell (#2588)
            ProjectLanguageServers.getInstance(project).addLanguageServerDefinitionListener(serverDefinitionListener);
        }
    }

    public static LanguageServiceAccessor getInstance(@NotNull Project project) {
        return project.getService(LanguageServiceAccessor.class);
    }

    /**
     * Handles exceptions from CompletableFuture chains, silently ignoring cancellations
     * (which are normal when a language server is stopped/restarted) and re-throwing
     * all other exceptions so they are not swallowed.
     *
     * @param ex the exception thrown in the future chain.
     * @return null if the exception is a normal cancellation, otherwise rethrows.
     */
    @Nullable
    static <T> T handleFutureException(@NotNull Throwable ex) {
        Throwable cause = ex instanceof CompletionException ? ex.getCause() : ex;
        if (cause instanceof CancellationException || cause instanceof ProcessCanceledException) {
            // A cancellation means the language server was stopped or restarted while
            // this request was in flight — this is a normal lifecycle event, not an error.
            return null;
        }
        // Unexpected error: propagate so it is not silently swallowed.
        throw ex instanceof CompletionException
                ? (CompletionException) ex
                : new CompletionException(ex);
    }

    /**
     * A language server that a request for the language servers of a file, or of definitions, left out, as it failed
     * to start or to connect the file, with its failure.
     */
    private record LeftOutServer(@NotNull LanguageServerWrapper server, @NotNull Throwable failure) {
    }

    /**
     * Leaves the given language server out of a request for the language servers of a file, or of definitions, when it
     * fails to start or to connect the file. Each language server of the request starts and connects on its own, and
     * the failure of one must not take the others away.
     * <ul>
     * <li>A cancellation, as when the language server is stopped or restarted while the request waits for it, is no
     * failure: the language server is left out without one, as before.</li>
     * <li>An {@link Error} is not the failure of one language server, but of the JVM or of LSP4IJ: it still fails the
     * request.</li>
     * <li>Any other failure is kept in the given queue, for {@link #serversOrFailure(List, Queue, String)}.</li>
     * </ul>
     *
     * @param server  the language server.
     * @param error   the failure of its start, or of its connection of the file.
     * @param leftOut the language servers that the request left out so far, in the order in which they failed.
     * @return null, as the language server serves nothing.
     */
    private static <T> @Nullable T leaveOut(@NotNull LanguageServerWrapper server,
                                            @NotNull Throwable error,
                                            @NotNull Queue<LeftOutServer> leftOut) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof CancellationException || cause instanceof ProcessCanceledException) {
            return null;
        }
        if (cause instanceof Error) {
            throw error instanceof CompletionException completion ? completion : new CompletionException(error);
        }
        leftOut.add(new LeftOutServer(server, cause));
        return null;
    }

    /**
     * Returns the language servers that a request for the language servers of a file, or of definitions, got, once
     * each one has started and connected the file, or has been left out by
     * {@link #leaveOut(LanguageServerWrapper, Throwable, Queue)}. When it left out all of them, the request fails with
     * the failure of the first one, as it did before: a feature keeps no failed result, and asks again, as once the
     * pause after a failed restart is over, while it keeps an empty one until the file changes.
     * <p>
     * The failure of every other language server left out is logged, as nothing passes it on. A language server that
     * cannot start, or that stopped, fails with a {@link LanguageServerException}, which it has reported already, with
     * its "Cannot start server" notification, and with its status and error in the Language Servers view: it is logged
     * at the debug level only. Any other failure is unexpected, and nothing else reports it: it is logged as a warning,
     * since IntelliJ would show an error as an IDE error, at each request.
     *
     * @param servers the language servers that the request got.
     * @param leftOut the language servers that the request left out, in the order in which they failed.
     * @param fileUrl the URL of the file of the request, or null for a request for definitions.
     * @return the language servers that the request got.
     */
    private static @NotNull List<LanguageServerItem> serversOrFailure(@NotNull List<LanguageServerItem> servers,
                                                                      @NotNull Queue<LeftOutServer> leftOut,
                                                                      @Nullable String fileUrl) {
        var passedOn = servers.isEmpty() ? leftOut.peek() : null;
        String request = fileUrl != null ? fileUrl : "the project";
        for (var leftOutServer : leftOut) {
            if (leftOutServer == passedOn) {
                continue;
            }
            String name = leftOutServer.server().getServerDefinition().getDisplayName();
            if (ExceptionUtil.causedBy(leftOutServer.failure(), LanguageServerException.class)) {
                LOGGER.debug("Left out the language server '{}' of the language servers of {}, as it is not running",
                        name, request, leftOutServer.failure());
            } else {
                LOGGER.warn("Left out the language server '{}' of the language servers of {}, as it failed",
                        name, request, leftOutServer.failure());
            }
        }
        if (passedOn != null) {
            throw new CompletionException(passedOn.failure());
        }
        return servers;
    }

    @Nullable
    private static Map<LanguageServerWrapper, LanguageServerWrapper.LSPFileConnectionInfo> getFileConnectionInfoMap(@NotNull VirtualFile file,
                                                                                                                    @NotNull Collection<LanguageServerWrapper> languageServers,
                                                                                                                    @Nullable Document document,
                                                                                                                    @NotNull Project project) {
        Map<LanguageServerWrapper, LanguageServerWrapper.LSPFileConnectionInfo> connectionFileInfo = null;
        for (var ls : languageServers) {
            var uri = ls.toUri(file);
            if (uri != null && !ls.isConnectedTo(uri)) {
                // The file is not connected to the current language server
                // Get the required information for the didOpen (text and languageId) which requires a ReadAction.
                if (document != null) {
                    if (connectionFileInfo == null) {
                        connectionFileInfo = new HashMap<>();
                    }
                    var info = ls.createFileConnectionInfo(file, document, true);
                    connectionFileInfo.put(ls, info);
                }
            }
        }
        return connectionFileInfo;
    }

    private static void sendPendingChanges(@NotNull VirtualFile file,
                                           @NotNull Collection<LanguageServerWrapper> languageServers) {
        for (var ls : languageServers) {
            var openedDocument = ls.getOpenedDocument(ls.toUri(file));
            if (openedDocument != null && openedDocument.getSynchronizer() != null) {
                openedDocument.getSynchronizer().sendPendingChanges();
            }
        }
    }

    /**
     * Returns whether the document matcher of the given mapping matches the given file, in a read action. A matcher that
     * throws an exception doesn't match the file, so that the other mappings of the file still match it. Nothing else
     * reports its exception, so it is logged as a warning, with the name of the definition. The exception is caught in
     * the read action, so that a caller without read access gets the same answer as one with it. A cancellation, as a
     * {@link ProcessCanceledException}, still cancels the caller, and an {@link Error} is not the failure of one
     * matcher: both propagate.
     *
     * @param file        the file.
     * @param fileProject the project of the file.
     * @param mapping     the mapping, which is matched synchronously.
     * @return whether the document matcher of the mapping matches the file.
     */
    private static boolean match(VirtualFile file, Project fileProject, LanguageServerFileAssociation mapping) {
        if (!ApplicationManager.getApplication().isReadAccessAllowed()) {
            return runCancellableReadAction(() -> matchInReadAction(file, fileProject, mapping), fileProject);
        }
        return matchInReadAction(file, fileProject, mapping);
    }

    private static boolean matchInReadAction(@NotNull VirtualFile file,
                                             @NotNull Project fileProject,
                                             @NotNull LanguageServerFileAssociation mapping) {
        try {
            return mapping.match(file, fileProject);
        } catch (ProcessCanceledException cancellation) {
            throw cancellation;
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (Exception e) {
            logMatchFailure(file, mapping, e);
            return false;
        }
    }

    private static void logMatchFailure(@NotNull VirtualFile file,
                                        @NotNull LanguageServerFileAssociation mapping,
                                        @NotNull Throwable failure) {
        LOGGER.warn("Cannot match {} to the language server '{}', as its document matcher failed",
                file.getUrl(), mapping.getServerDefinition().getDisplayName(), failure);
    }

    /**
     * Asks the document matcher of the given mapping whether it matches the given file, asynchronously. A matcher whose
     * matchAsync throws fails as one whose future fails: the returned future fails with its exception, for
     * {@link #noMatch(VirtualFile, LanguageServerFileAssociation, Throwable)}. A cancellation, as a
     * {@link ProcessCanceledException}, cancels the caller, as before, and an {@link Error} is not the failure of one
     * matcher: both propagate.
     *
     * @param file        the file.
     * @param fileProject the project of the file.
     * @param mapping     the mapping, which is matched asynchronously.
     * @return whether the document matcher of the mapping matches the file.
     */
    private static @NotNull CompletableFuture<Boolean> matchAsync(@NotNull VirtualFile file,
                                                                  @NotNull Project fileProject,
                                                                  @NotNull LanguageServerFileAssociation mapping) {
        try {
            return mapping.matchAsync(file, fileProject);
        } catch (ProcessCanceledException cancellation) {
            throw cancellation;
        } catch (CancellationException cancellation) {
            throw cancellation;
        } catch (Exception e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /**
     * Counts a document matcher that failed to match the given file asynchronously as no match for its definition.
     * Each mapping of the file is matched on its own, and the failure of one must not take away the other definitions
     * of the file.
     * <ul>
     * <li>A cancellation of the match is no failure, and still cancels the match of the file, as before. An
     * {@link AbstractDocumentMatcher} cancels its earlier matches of a file when it is asked again, as by several
     * features at once: a feature whose request is cancelled asks again, while it would keep a result without the
     * language server of the matcher until the file changes.</li>
     * <li>An {@link Error} is not the failure of one matcher, but of the JVM or of LSP4IJ: it still fails the
     * match of the file.</li>
     * <li>Any other failure is logged as a warning, with the name of the definition, as nothing else reports it.</li>
     * </ul>
     *
     * @param file    the file.
     * @param mapping the mapping, whose document matcher failed.
     * @param error   the failure of the matcher.
     * @return null, as the matcher doesn't match the file.
     */
    private static <T> @Nullable T noMatch(@NotNull VirtualFile file,
                                           @NotNull LanguageServerFileAssociation mapping,
                                           @NotNull Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof CancellationException || cause instanceof ProcessCanceledException
                || cause instanceof Error) {
            throw error instanceof CompletionException completion ? completion : new CompletionException(error);
        }
        logMatchFailure(file, mapping, cause);
        return null;
    }

    /**
     * Checks the open files of the project of this accessor, and starts the language servers of the given definitions
     * that match one of them, if they are not started yet.
     * <p>
     * Only the files of this project: the language servers started here belong to it, with its root and its workspace
     * folders. Every project hears of the added definitions through its own accessor, and starts their language servers
     * for its own files. A file of another open project would otherwise get a language server of this project too, as a
     * second instance next to the one of its own project.
     *
     * @param definitions definition of the language server to match to the wrapper
     */
    private void checkCurrentlyOpenFiles(Collection<LanguageServerDefinition> definitions) {
        if (definitions.isEmpty() || project.isDisposed() || project.isDefault()) {
            return;
        }
        var projectServers = ProjectLanguageServers.getSnapshot(project);
        for (LanguageServerDefinition definition : definitions) {
            if (projectServers.isShadowed(definition)) {
                // A language server of the IDE which one of this project replaces, as when it is changed (#2588)
                continue;
            }
            try {
                findAndStartLanguageServerIfNeeded(definition, false, project);
            } catch (Exception e) {
                LOGGER.error("Error while starting language server for the language server '{}'.", definition.getDisplayName(), e);
            }
        }
    }

    public void findAndStartLanguageServerIfNeeded(@NotNull LanguageServerDefinition serverDefinition,
                                                   boolean forceStart,
                                                   @NotNull Project project) {
        if (forceStart) {
            // The language server must be started even if there is no open file corresponding to it.
            LinkedHashSet<LanguageServerWrapper> matchedServers = new LinkedHashSet<>();
            collectLanguageServersFromDefinition(null, Set.of(serverDefinition), matchedServers, null);
            for (var ls : matchedServers) {
                ls.restart();
            }
        } else {
            // The language server should only be started if there is an open file corresponding to it.
            sendDidOpenAndRefreshEditorFeatureForOpenedFiles(serverDefinition, project);
        }
    }

    /**
     * For all opened files of the project:
     * <ul>
     * <li>1. send a textDocument/didOpen notification to the language server of the given server definition.</li>
     * <li>2. refresh code vision, inlay hints, folding for all opened editors
     * which edit the files associated to the language server.</li>
     * </ul>
     *
     * @param serverDefinition the language server definition.
     * @param project          the project.
     * @return a future that completes once each open file is connected, or its connection has ended without it.
     */
    CompletableFuture<Void> sendDidOpenAndRefreshEditorFeatureForOpenedFiles(@NotNull LanguageServerDefinition serverDefinition,
                                                                             @NotNull Project project) {
        return sendDidOpenAndRefreshEditorFeatureForOpenedFiles(serverDefinition, project, null);
    }

    /**
     * As {@link #sendDidOpenAndRefreshEditorFeatureForOpenedFiles(LanguageServerDefinition, Project)} does, for the open
     * files that the given language server instance serves: the other instances of its definition don't start.
     *
     * @param instance the language server instance.
     * @return a future that completes once each open file is connected, or its connection has ended without it.
     */
    CompletableFuture<Void> sendDidOpenAndRefreshEditorFeatureForOpenedFiles(@NotNull LanguageServerWrapper instance) {
        return sendDidOpenAndRefreshEditorFeatureForOpenedFiles(instance.getServerDefinition(), instance.getProject(),
                clientFeatures -> clientFeatures.getServerWrapper() == instance);
    }

    private CompletableFuture<Void> sendDidOpenAndRefreshEditorFeatureForOpenedFiles(@NotNull LanguageServerDefinition serverDefinition,
                                                                                     @NotNull Project project,
                                                                                     @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter) {
        VirtualFile[] files = FileEditorManager.getInstance(project).getOpenFiles();
        List<CompletableFuture<Void>> connections = new ArrayList<>(files.length);
        for (VirtualFile file : files) {
            connections.add(sendDidOpenAndRefreshEditorFeatureFor(file, serverDefinition, beforeStartingServerFilter));
        }
        return CompletableFuture.allOf(connections.toArray(CompletableFuture[]::new));
    }

    private CompletableFuture<Void> sendDidOpenAndRefreshEditorFeatureFor(@NotNull VirtualFile file,
                                                                          @NotNull LanguageServerDefinition serverDefinition,
                                                                          @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter) {
        // Completes also when the connection fails or is cancelled, as by a later one for the same file
        var connected = new CompletableFuture<Void>();
        ReadAction.nonBlocking(() -> {
                    if (project.isDisposed()) {
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    // The PSI of the file as it is now, in this read action: the IDE can make a new PSI for the file
                    // after the file was listed, as when it loads a plugin, which makes the PSI from before invalid (#2709)
                    PsiFile psiFile = LSPIJUtils.getPsiFile(file, project);
                    if (psiFile == null) {
                        return CompletableFuture.<Void>completedFuture(null);
                    }
                    // Try to send a textDocument/didOpen notification if the file is associated to the language server definition
                    return LanguageServiceAccessor.getInstance(project)
                            .getLanguageServers(psiFile, beforeStartingServerFilter, null, serverDefinition)
                            .thenAccept(servers -> {
                                // textDocument/didOpen notification has been sent
                                if (servers.isEmpty()) {
                                    return;
                                }
                                // refresh IJ code visions, inlay hints, folding features, color, structure view
                                EditorFeatureManager.getInstance(project)
                                        .refreshEditorFeature(psiFile, EditorFeatureType.ALL, true, new PsiFileCancelChecker(psiFile));
                            });
                })
                .coalesceBy(this, file)
                .submit(OPEN_FILES_EXECUTOR)
                .onSuccess(sent -> sent.whenComplete((unused, error) -> connected.complete(null)))
                .onError(error -> connected.complete(null));
        return connected;
    }

    /**
     * Returns true if the given file matches one of started language server with the given filter and false otherwise.
     *
     * @param file   the file.
     * @param filter the filter.
     * @return true if the given file matches one of started language server with the given filter and false otherwise.
     */
    public boolean hasAny(@NotNull PsiFile file,
                          @NotNull Predicate<LanguageServerWrapper> filter) {
        var startedServers = getStartedServers();
        if (startedServers.isEmpty()) {
            return false;
        }
        MatchedLanguageServerDefinitions mappings = getMatchedLanguageServerDefinitions(file, true);
        if (mappings == MatchedLanguageServerDefinitions.NO_MATCH) {
            return false;
        }
        var matched = mappings.getMatched();
        var instanceFilter = filter.and(instancesOf(file));
        for (var startedServer : startedServers) {
            try {
                if (isMatchingStartedServer(file, startedServer, matched, instanceFilter)) {
                    return true;
                }
            } catch (IndexNotReadyException e) {
                // Its plugin asks an index: it doesn't keep the other language servers of the file from matching
                LOGGER.debug("The language server '{}' needs the indexes to tell whether it serves {}",
                        startedServer.getServerDefinition().getId(), file.getName());
            }
        }
        return false;
    }

    /**
     * Returns true if a language server which the given file is mapped to can only be matched with it asynchronously,
     * as one whose document matcher waits for the indexes while the IDE builds them, so that the language servers of
     * the file are known later only.
     *
     * @param file the file.
     * @return true if a language server which the file is mapped to is matched with it asynchronously.
     */
    @ApiStatus.Internal
    public boolean isMatchedAsynchronously(@NotNull PsiFile file) {
        return mappingsMatchedAsynchronously(file).findAny().isPresent();
    }

    private @NotNull Stream<LanguageServerFileAssociation> mappingsMatchedAsynchronously(@NotNull PsiFile file) {
        var registry = LanguageServersRegistry.getInstance();
        return Stream.of(
                        registry.findLanguageServerDefinitionFor(project, LSPIJUtils.getFileLanguage(file), null,
                                file.getName()),
                        registry.findLanguageServerDefinitionFor(project, null, file.getFileType(), file.getName()))
                .flatMap(Collection::stream)
                .filter(mapping -> mapping != null && mapping.isEnabled(project)
                        && mapping.shouldBeMatchedAsynchronously(project));
    }

    /**
     * Returns the enabled language server definitions which serve the given file, whether their servers are started
     * or not. A definition whose mapping matches the file only asynchronously isn't included.
     *
     * @param file the file.
     * @return the definitions which serve the file.
     */
    @ApiStatus.Internal
    public @NotNull Set<LanguageServerDefinition> getMatchedLanguageServerDefinitions(@NotNull PsiFile file) {
        return getMatchedLanguageServerDefinitions(file, false).getMatched();
    }

    /**
     * Returns the started language servers of the given file which the filter accepts, without connecting the file to
     * them, and without starting any: for a request which names the file by its URI and needs no open document, as a
     * request about an item that a language server gave, such as the calls of a call hierarchy item. As the LSP
     * specification says, a language server's ability to answer a request is independent of whether a text document is
     * open or closed (#2341).
     *
     * @param file   the file.
     * @param filter the filter of the client features of the language servers, or null for all.
     * @return the started language servers of the file which the filter accepts.
     */
    public @NotNull List<LanguageServerItem> getStartedLanguageServers(@NotNull PsiFile file,
                                                                       @Nullable Predicate<LSPClientFeatures> filter) {
        List<LanguageServerItem> servers = new ArrayList<>();
        processLanguageServers(file, wrapper -> {
            var server = wrapper.getLanguageServer();
            if (server != null && (filter == null || filter.test(wrapper.getClientFeatures()))) {
                servers.add(new LanguageServerItem(server, wrapper));
            }
        });
        return servers;
    }

    /**
     * Returns true if a started language server has the given file connected.
     *
     * @param file the file.
     * @return true if a started language server has the given file connected, and false otherwise.
     */
    public boolean isConnected(@NotNull VirtualFile file) {
        return getStartedServers().stream().anyMatch(server -> {
            var uri = server.toUri(file);
            return uri != null && server.isConnectedTo(uri);
        });
    }

    /**
     * Applies the provided processor to all language servers for the specified file.
     *
     * @param file      the file
     * @param processor the processor
     */
    public void processLanguageServers(@NotNull PsiFile file,
                                       @NotNull Consumer<LanguageServerWrapper> processor) {
        var startedServers = getStartedServers();
        if (startedServers.isEmpty()) {
            return;
        }

        MatchedLanguageServerDefinitions mappings = getMatchedLanguageServerDefinitions(file, true);
        if (mappings == MatchedLanguageServerDefinitions.NO_MATCH) {
            return;
        }

        Set<LanguageServerDefinition> matchedServerDefinitions = mappings.getMatched();
        var instanceFilter = instancesOf(file);
        for (var startedServer : startedServers) {
            if (isMatchingStartedServer(file, startedServer, matchedServerDefinitions, instanceFilter)) {
                processor.accept(startedServer);
            }
        }
    }

    /**
     * Returns the language servers of this project which the given file is mapped to, whatever their status, as one
     * which starts, or one which too many failed starts switched off, without starting or connecting any. One which
     * runs is left out if its client features aren't enabled for the file. A document matcher isn't asked, as for
     * {@link #processLanguageServers}.
     *
     * @param file the file.
     * @return the language servers which the file is mapped to.
     */
    @ApiStatus.Internal
    public @NotNull Set<LanguageServerWrapper> getLanguageServersMappedTo(@NotNull PsiFile file) {
        var virtualFile = file.getVirtualFile();
        if (virtualFile == null || startedServers.isEmpty()) {
            return Set.of();
        }
        var registry = LanguageServersRegistry.getInstance();
        Set<LanguageServerDefinition> definitions = new HashSet<>();
        for (var mappings : List.of(
                registry.findLanguageServerDefinitionFor(
                        project, LSPIJUtils.getFileLanguage(file), null, file.getName()),
                registry.findLanguageServerDefinitionFor(project, null, file.getFileType(), file.getName()))) {
            for (LanguageServerFileAssociation mapping : mappings) {
                if (mapping != null) {
                    definitions.add(mapping.getServerDefinition());
                }
            }
        }
        var instanceFilter = instancesOf(file);
        Set<LanguageServerWrapper> servers = new HashSet<>();
        for (var server : startedServers) {
            try {
                if (definitions.contains(server.getServerDefinition()) && instanceFilter.test(server)
                        // A language server which runs says itself which files it isn't for
                        && (server.getServerStatus() != ServerStatus.started
                        || server.getClientFeatures().isEnabled(virtualFile))) {
                    servers.add(server);
                }
            } catch (ProcessCanceledException e) {
                throw e;
            } catch (CancellationException e) {
                // Of a future of the plugin, unless the caller is cancelled. The IDE doesn't log such an exception
                ProgressManager.checkCanceled();
                LOGGER.warn("Cannot tell whether the language server '{}' serves {}: {}",
                        server.getServerDefinition().getId(), virtualFile.getUrl(), e.toString());
            } catch (IndexNotReadyException e) {
                // Its plugin asks an index, and tells once the IDE has indexed
                LOGGER.debug("The language server '{}' needs the indexes to tell whether it serves {}",
                        server.getServerDefinition().getId(), virtualFile.getUrl());
            } catch (Exception | LinkageError e) {
                LOGGER.warn("Cannot tell whether the language server '{}' serves {}",
                        server.getServerDefinition().getId(), virtualFile.getUrl(), e);
            }
        }
        return servers;
    }

    private static boolean isMatchingStartedServer(@NotNull PsiFile file,
                                                   @NotNull LanguageServerWrapper server,
                                                   @NotNull Set<LanguageServerDefinition> matchedDefinitions,
                                                   @NotNull Predicate<LanguageServerWrapper> filter) {
        var virtualFile = file.getVirtualFile();
        return virtualFile != null &&
                ServerStatus.started.equals(server.getServerStatus()) &&
                matchedDefinitions.contains(server.getServerDefinition()) &&
                server.getClientFeatures().isEnabled(virtualFile) && filter.test(server);
    }

    @NotNull
    public CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(@Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                                                   @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter) {
        Set<LanguageServerDefinition> serverDefinitions = new HashSet<>(LanguageServersRegistry.getInstance().getServerDefinitions(project));
        return getLanguageServers(serverDefinitions, beforeStartingServerFilter, afterStartingServerFilter);
    }

    @NotNull
    CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(@NotNull Set<LanguageServerDefinition> serverDefinitions,
                                                                            @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                                            @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter) {
        Set<LanguageServerWrapper> matchedServers = new LinkedHashSet<>();
        collectLanguageServersFromDefinition(null, serverDefinitions, matchedServers, beforeStartingServerFilter);
        final List<LanguageServerItem> servers = Collections.synchronizedList(new ArrayList<>());
        final Queue<LeftOutServer> leftOut = new ConcurrentLinkedQueue<>();
        try {
            return CompletableFuture.allOf(matchedServers
                            .stream()
                            .filter(LanguageServerWrapper::isEnabled)
                            .map(wrapper ->
                                    wrapper.getInitializedServer()
                                            .thenComposeAsync(server -> {
                                                if (server != null &&
                                                        (afterStartingServerFilter == null || afterStartingServerFilter.test(wrapper.getClientFeatures()))) {
                                                    servers.add(new LanguageServerItem(server, wrapper));
                                                }
                                                return CompletableFuture.completedFuture(null);
                                            })
                                            // A server that fails to start, or that is stopped or restarted
                                            // mid-flight, is left out, so that the others still serve the request
                                            .exceptionally(error -> leaveOut(wrapper, error, leftOut)))
                            .toArray(CompletableFuture[]::new))
                    .thenApply(theVoid -> serversOrFailure(servers, leftOut, null));
        } catch (ProcessCanceledException cancellation) {
            throw cancellation;
        } catch (Exception e) {
            LOGGER.warn(e.getLocalizedMessage(), e);
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
    }

    @NotNull
    public CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(@NotNull PsiFile file,
                                                                                   @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                                                   @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter) {
        return getLanguageServers(file, beforeStartingServerFilter, afterStartingServerFilter, null);
    }

    /**
     * Connects matching servers for one bounded operation. Close the scope after consuming
     * the response; existing editor and ordinary feature connections remain connected.
     */
    public CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServersForScope(
            @NotNull PsiFile file, @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
            @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter,
            @NotNull DocumentConnectionScope scope) {
        if (project.isDisposed() || project.isDefault()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        return getLanguageServers(file, beforeStartingServerFilter, afterStartingServerFilter, null, scope);
    }

    /**
     * Connects the language servers of one definition which match the file, for one bounded operation, without waiting
     * for the other language servers of the file, of which one can start for a while.
     *
     * @see #getLanguageServersForScope(PsiFile, Predicate, Predicate, DocumentConnectionScope)
     */
    @ApiStatus.Internal
    public CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServersForScope(
            @NotNull PsiFile file, @NotNull LanguageServerDefinition serverDefinition,
            @NotNull DocumentConnectionScope scope) {
        if (project.isDisposed() || project.isDefault()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        return getLanguageServers(file, null, null, serverDefinition, scope);
    }

    /**
     * Connects the given file to its language servers which start while the IDE indexes, as
     * {@link LSPClientFeatures#canStartServerWhileIndexing()} tells, and starts them. Each on its own, without waiting
     * for the others. The other language servers of the file, and those whose document matcher needs the indexes, get
     * the file once the IDE has indexed.
     *
     * @param file         the file, which an editor shows.
     * @param editorCloses how many times the last editor of the file had closed before that was checked.
     */
    void connectWhileIndexing(@NotNull PsiFile file, int editorCloses) {
        if (project.isDisposed() || project.isDefault()) {
            return;
        }
        // Those whose document matcher needs the indexes to answer
        Set<String> waiting = mappingsMatchedAsynchronously(file)
                .map(mapping -> mapping.getServerDefinition().getId())
                .collect(Collectors.toCollection(HashSet::new));
        for (var serverDefinition : getMatchedLanguageServerDefinitions(file)) {
            try {
                if (!connectWhileIndexing(file, serverDefinition, editorCloses)) {
                    waiting.add(serverDefinition.getId());
                }
            } catch (ProcessCanceledException e) {
                throw e;
            } catch (CancellationException e) {
                // Of a future of the plugin, unless the caller is cancelled. The IDE doesn't log such an exception
                ProgressManager.checkCanceled();
                LOGGER.warn("Cannot tell whether the language server '{}' starts while the IDE indexes: {}",
                        serverDefinition.getId(), e.toString());
            } catch (IndexNotReadyException e) {
                // Its plugin asks an index, so it starts once the IDE has indexed
                LOGGER.debug("The language server '{}' needs the indexes to start", serverDefinition.getId());
                waiting.add(serverDefinition.getId());
            } catch (Exception | LinkageError e) {
                // The other language servers of the file still start
                LOGGER.warn("Cannot tell whether the language server '{}' starts while the IDE indexes",
                        serverDefinition.getId(), e);
            }
        }
        // One which another file started before has its language server
        getStartedServers().forEach(server -> waiting.remove(server.getServerDefinition().getId()));
        ProjectIndexingManager.getInstance(project).addWaitingServers(waiting);
    }

    /**
     * Connects the file to the language server of the given definition if it starts while the IDE indexes.
     *
     * @return false if the language server starts for the file once the IDE has indexed, and true otherwise, also when
     * it has no instance for the file.
     */
    private boolean connectWhileIndexing(@NotNull PsiFile file, @NotNull LanguageServerDefinition serverDefinition,
                                         int editorCloses) {
        for (var server : getStartedServers()) {
            if (server.getServerDefinition().equals(serverDefinition)
                    && !server.getClientFeatures().canStartServerWhileIndexing()) {
                // It runs for another file, and gets this one once the IDE has indexed
                return false;
            }
        }
        var waits = new AtomicBoolean();
        var connection = DocumentConnectionScope.forEditor(editorCloses);
        try {
            getLanguageServers(file, clientFeatures -> {
                boolean starts = clientFeatures.canStartServerWhileIndexing();
                waits.set(!starts);
                return starts;
            }, null, serverDefinition, connection).whenComplete((servers, error) -> connection.close());
        } catch (Throwable e) {
            connection.close();
            throw e;
        }
        return !waits.get();
    }

    @NotNull
    CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(@NotNull PsiFile psiFile,
                                                                            @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                                            @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter,
                                                                            @Nullable LanguageServerDefinition matchServerDefinition) {
        return getLanguageServers(psiFile, beforeStartingServerFilter, afterStartingServerFilter, matchServerDefinition, null);
    }

    private CompletableFuture<@NotNull List<LanguageServerItem>> getLanguageServers(
            @NotNull PsiFile psiFile, @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
            @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter,
            @Nullable LanguageServerDefinition matchServerDefinition, @Nullable DocumentConnectionScope scope) {
        // The place of the file before its language servers are matched and their instances chosen: a language server
        // can start for a while, and if the file moves meanwhile, its new place may no longer match the language
        // server, or belong to another instance, so the language server of its earlier place must not get the file
        var file = psiFile.getVirtualFile();
        if (file == null) {
            // A file made from text, with no virtual file, has no language servers, and no editor whose closes count
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        var url = file.getUrl();
        // A close of the file's last editor after this, as when a feature of the editor asks just as it closes,
        // disconnects the file, which the connection made later must not connect again. It is read before the language
        // servers are matched, which can wait for other threads, so that a close meanwhile counts as one after it
        int editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, project);
        // A close that the count includes has already cancelled the request if the closed editor made it: the IDE
        // disposes an editor, which cancels what it computes for the editor in the background, such as the folding of
        // an editor that it is still creating, before it tells that the file closed. Such a request ends here, rather
        // than connect the file after the close, which its language servers would then keep open
        ProgressManager.checkCanceled();
        // Collect started (or not) language servers which matches the given file.
        CompletableFuture<Collection<LanguageServerWrapper>> matchedServers = getMatchedLanguageServersWrappers(psiFile, matchServerDefinition, beforeStartingServerFilter);
        var matchedServersNow = matchedServers.getNow(Collections.emptyList());
        if (matchedServers.isDone() && matchedServersNow.isEmpty()) {
            // None language servers matches the given file
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        // getLanguageServers is generally called with Read Access.
        // We get the Document instance now, to avoid creating a new Read Action thread to get it from the file.
        // The document instance is only used when the file is opened, to add
        // LSP document listener to manage didOpen, didChange, etc.
        boolean writeAccessAllowed = ApplicationManager.getApplication().isWriteAccessAllowed();
        boolean readAccessAllowed = ApplicationManager.getApplication().isReadAccessAllowed();
        Document document = readAccessAllowed || (!writeAccessAllowed) ? LSPIJUtils.getDocument(psiFile) : null;

        // Try to get document, languageId information (used by didOpen) for each matched language server wrapper
        // since here we should be in Read Action allowed
        // to avoid creating a new ReadAction when didOpen occurs and avoid freeze
        @Nullable
        Map<LanguageServerWrapper, LanguageServerWrapper.LSPFileConnectionInfo> connectionFileInfo =
                getFileConnectionInfoMap(file, matchedServersNow, document, project);
        if (readAccessAllowed) {
            // Send the changes made to the file now, while this thread can read it. The request waits for
            // them to be dispatched, which needs no read access, so a caller holding a write action, as
            // when a character is typed, can wait for it. Send them to every server that has the file open,
            // since the matched servers may not be known yet.
            sendPendingChanges(file, new ArrayList<>(getStartedServers()));
        }

        // Returns the language servers which match the given file, start them and connect the file to each matched language server
        final List<LanguageServerItem> servers = Collections.synchronizedList(new ArrayList<>());
        final Queue<LeftOutServer> leftOut = new ConcurrentLinkedQueue<>();
        try {
            return matchedServers
                    .thenComposeAsync(result -> CompletableFuture.allOf(result
                            .stream()
                            .filter(LanguageServerWrapper::isEnabled)
                            .filter(wrapper -> wrapper.getClientFeatures().isEnabled(file))
                            .map(wrapper -> {
                                        var clientFeatures = wrapper.getClientFeatures();
                                        return wrapper.getInitializedServer()
                                                .thenComposeAsync(server -> {
                                                    if (server != null &&
                                                            (afterStartingServerFilter == null || afterStartingServerFilter.test(clientFeatures))) {
                                                        var info = connectionFileInfo != null ? connectionFileInfo.get(wrapper) : null;
                                                        if (info == null) {
                                                            info = new LanguageServerWrapper.LSPFileConnectionInfo(document, null, null, !writeAccessAllowed);
                                                        }
                                                        // The connection compares the file with it as it opens the
                                                        // document, which can be a while after this
                                                        return scope == null
                                                                ? wrapper.connect(file, info, editorCloses, url)
                                                                : wrapper.connect(file, info, scope, url);
                                                    }
                                                    return CompletableFuture.completedFuture(null);
                                                }).thenAccept(server -> {
                                                    // A server that has the file as a notebook gets no
                                                    // request about it as a text document
                                                    if (server != null && !wrapper.isSynchronizedAsNotebook(file)) {
                                                        servers.add(new LanguageServerItem(server, wrapper));
                                                    }
                                                })
                                                // A server that fails to start or to connect the file, or that is
                                                // stopped or restarted mid-flight, is left out, so that the others
                                                // still serve the file
                                                .exceptionally(error -> leaveOut(wrapper, error, leftOut));
                                    }
                            ).toArray(CompletableFuture[]::new)))
                    .thenApply(theVoid -> serversOrFailure(servers, leftOut, url));
        } catch (final ProcessCanceledException cancellation) {
            throw cancellation;
        } catch (final Exception e) {
            LOGGER.warn(e.getLocalizedMessage(), e);
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
    }

    /**
     * Return the started servers.
     *
     * @return the started servers.
     */
    public Set<LanguageServerWrapper> getStartedServers() {
        return Collections.unmodifiableSet(startedServers);
    }

    public void projectClosing(Project project) {
        // On project closing, we dispose all language servers
        disposeAllServers();
    }

    @NotNull
    private CompletableFuture<Collection<LanguageServerWrapper>> getMatchedLanguageServersWrappers(
            @NotNull PsiFile file,
            @Nullable LanguageServerDefinition matchServerDefinition,
            @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter) {
        // With a definition, only its mappings are matched, as by isFileMappedToServer: a definition that matches the
        // file asynchronously answers too, and no other definition does
        MatchedLanguageServerDefinitions mappings = getMatchedLanguageServerDefinitions(file, false, matchServerDefinition);
        if (mappings == MatchedLanguageServerDefinitions.NO_MATCH) {
            // There are no mapping for the given file
            return CompletableFuture.completedFuture(Collections.emptyList());
        }

        Set<LanguageServerWrapper> matchedServers = new LinkedHashSet<>();

        // Collect sync server definitions
        collectLanguageServersFromDefinition(file, mappings.getMatched(), matchedServers, beforeStartingServerFilter);

        CompletableFuture<Set<LanguageServerDefinition>> async = mappings.getAsyncMatched();
        if (async != null) {
            // Collect async server definitions
            return async
                    .thenApply(asyncServerDefinitions -> {
                        collectLanguageServersFromDefinition(file, asyncServerDefinitions, matchedServers, beforeStartingServerFilter);
                        return matchedServers;
                    });
        }
        return CompletableFuture.completedFuture(matchedServers);
    }

    /**
     * Get or create a language server wrapper for the given server definitions and add then to the given  matched servers.
     *
     * @param psiFile                    the file.
     * @param serverDefinitions          the server definitions.
     * @param matchedServers             the list to update with get/created language server.
     * @param beforeStartingServerFilter
     */
    private void collectLanguageServersFromDefinition(@Nullable PsiFile psiFile,
                                                      @NotNull Set<LanguageServerDefinition> serverDefinitions,
                                                      @NotNull Set<LanguageServerWrapper> matchedServers,
                                                      @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter) {
        var file = psiFile != null ? psiFile.getVirtualFile() : null;
        // A workspace folder strategy can do I/O, so ask it before entering the monitor
        var instanceChoices = file != null ? chooseInstances(file, serverDefinitions) : Map.<LanguageServerDefinition, InstanceChoice>of();
        if (file != null) {
            for (var serverDefinition : serverDefinitions) {
                if (serverDefinition.hasServerInstances() && !instanceChoices.containsKey(serverDefinition)) {
                    hintAboutAnOpenFileWithoutInstance(file, serverDefinition);
                }
            }
        }
        synchronized (startedServers) {
            for (var serverDefinition : serverDefinitions) {
                if (serverDefinition.hasServerInstances()) {
                    if (file == null) {
                        collectStartedInstances(serverDefinition, matchedServers, beforeStartingServerFilter);
                    } else if (instanceChoices.containsKey(serverDefinition)) {
                        collectInstanceOfFile(file, serverDefinition, instanceChoices.get(serverDefinition), matchedServers, beforeStartingServerFilter);
                    }
                    continue;
                }
                boolean useExistingServer = false;
                // Loop for started language servers
                for (var startedServer : startedServers) {
                    if (startedServer.getServerDefinition().equals(serverDefinition)
                            && (psiFile == null || startedServer.canOperate(psiFile.getVirtualFile()))
                            && (beforeStartingServerFilter == null || beforeStartingServerFilter.test(startedServer.getClientFeatures()))) {
                        // A started language server match the file, use it
                        matchedServers.add(startedServer);
                        useExistingServer = true;
                        break;
                    }
                }
                if (!useExistingServer) {
                    // There are none started servers which matches the file, create and add it.
                    LanguageServerWrapper wrapper = new LanguageServerWrapper(project, serverDefinition);
                    boolean accepted = false;
                    try {
                        accepted = beforeStartingServerFilter == null || beforeStartingServerFilter.test(wrapper.getClientFeatures());
                    } finally {
                        if (!accepted) {
                            Disposer.dispose(wrapper);
                        }
                    }
                    if (accepted) {
                        startedServers.add(wrapper);
                        matchedServers.add(wrapper);
                    }
                }
            }
        }
    }

    private static boolean usesServerInstances(@NotNull LanguageServerDefinition serverDefinition,
                                               @NotNull List<LanguageServerWrapper> languageServers) {
        return serverDefinition.hasServerInstances()
                || languageServers.stream().anyMatch(languageServer -> languageServer.getInstanceRoot() != null);
    }

    /**
     * Replaces the language servers of a changed definition with several instances, as a restart would also start the
     * instances that stopped when idle. And if the workspace folder strategy has changed, the instances that run may no
     * longer be the ones that it asks for, and open documents would stay with them.
     */
    private void replaceServers(@NotNull LanguageServerDefinition serverDefinition,
                                @NotNull List<LanguageServerWrapper> languageServers) {
        if (!languageServers.isEmpty()) {
            // As a restart does: a stop or too many failed starts must not outlast a changed configuration
            serverDefinition.setEnabled(true, project);
        }
        synchronized (startedServers) {
            languageServers.forEach(startedServers::remove);
            replacements.merge(serverDefinition, 1, Integer::sum);
        }
        boolean refreshEditorFeature = !ApplicationManager.getApplication().isUnitTestMode();
        for (int i = 0; i < languageServers.size(); i++) {
            try {
                stopAndDisposeReplaced(languageServers.get(i), refreshEditorFeature);
            } catch (ProcessCanceledException cancellation) {
                // As a canceled dispose does: the language servers it did not reach stay started, for a later change,
                // removal or close to dispose
                synchronized (startedServers) {
                    startedServers.addAll(languageServers.subList(i + 1, languageServers.size()));
                }
                throw cancellation;
            }
        }
        sendDidOpenAndRefreshEditorFeatureForOpenedFiles(serverDefinition, project);
    }

    /**
     * Stops and disposes a replaced language server, which is no longer among the started servers. A stop that fails
     * or is canceled disposes it all the same, so that it doesn't keep running unknown to LSP4IJ.
     */
    private static void stopAndDisposeReplaced(@NotNull LanguageServerWrapper languageServer,
                                               boolean refreshEditorFeature) {
        try {
            languageServer.stopAndDispose(refreshEditorFeature);
        } catch (ProcessCanceledException cancellation) {
            // The stop disposes the language server only once it has stopped
            disposeLoggingFailure(languageServer, refreshEditorFeature);
            throw cancellation;
        } catch (Exception e) {
            // A language server that fails to stop must neither keep running nor keep the others running
            LOGGER.warn("Error while stopping the language server '{}'.", languageServer.getServerDefinition().getId(), e);
            disposeLoggingFailure(languageServer, refreshEditorFeature);
        }
    }

    /**
     * The language server instance of a file for a definition with several instances: the instance that has the file
     * connected or provides it, which keeps it, or the root of the instance that serves it, with how often the instances
     * of the definition were replaced before the choice, and the URL of the place of the file that it was made for.
     */
    record InstanceChoice(@Nullable LanguageServerWrapper connected, @Nullable WorkspaceFolder root,
                          int replacements, @NotNull String url) {

        boolean isFor(@NotNull LanguageServerWrapper instance) {
            if (connected != null) {
                return connected == instance;
            }
            var instanceRoot = instance.getInstanceRoot();
            return root != null && instanceRoot != null && root.getUri().equals(instanceRoot.getUri());
        }
    }

    /**
     * Chooses the language server instances of the given file for the definitions with several instances. A definition
     * has no entry if no instance serves the file.
     */
    private @NotNull Map<LanguageServerDefinition, InstanceChoice> chooseInstances(@NotNull VirtualFile file,
                                                                                   @NotNull Set<LanguageServerDefinition> serverDefinitions) {
        Map<LanguageServerDefinition, InstanceChoice> choices = new HashMap<>();
        for (var serverDefinition : serverDefinitions) {
            if (!serverDefinition.hasServerInstances()) {
                continue;
            }
            var choice = chooseInstance(file, serverDefinition);
            if (choice.connected() != null || choice.root() != null) {
                choices.put(serverDefinition, choice);
            }
        }
        return choices;
    }

    /**
     * Returns the language server instance that serves the given file for a definition with several instances: the
     * one that has the file connected or provides it, or the one of its root, created if there is none. Returns null if
     * no instance serves the file. A strategy can do I/O, so don't call this method in a synchronized block.
     */
    @Nullable
    LanguageServerWrapper getOrCreateInstanceOf(@NotNull VirtualFile file,
                                                @NotNull LanguageServerDefinition serverDefinition) {
        return getOrCreateInstanceOf(file, serverDefinition, chooseInstance(file, serverDefinition), null);
    }

    /**
     * Returns the language server instance of the given choice for a file: the one that has the file connected or
     * provides it, or the one of its root, created if there is none and the given filter accepts its client features.
     * The client features of an instance can decide by its root, so only those of the instance itself can tell. An
     * instance that the filter doesn't accept is disposed, as for a request, unless its client features wait for the
     * check of the installation, see {@link LSPClientFeatures#isWaitingForServerInstallation()}: it stays without the
     * file then, and the start of the definition at the end of the check connects the file. Returns null if no instance
     * serves the file, if the filter doesn't accept the instance that it would create, or if the instances of the
     * definition were replaced since the choice, which connects the open files again.
     */
    @Nullable
    LanguageServerWrapper getOrCreateInstanceOf(@NotNull VirtualFile file,
                                                @NotNull LanguageServerDefinition serverDefinition,
                                                @NotNull InstanceChoice choice,
                                                @Nullable Predicate<LSPClientFeatures> beforeCreatingInstanceFilter) {
        if (choice.connected() == null && choice.root() == null) {
            return null;
        }
        synchronized (startedServers) {
            if (choice.connected() != null) {
                // As for a request: a replacement can have removed the instance since the choice
                return startedServers.contains(choice.connected())
                        ? choice.connected()
                        : findInstanceConnectedTo(file, serverDefinition);
            }
            if (choice.replacements() != replacementsOf(serverDefinition)) {
                // As for a request: a replacement after the choice connects the open files again
                return null;
            }
            var instance = findInstance(serverDefinition, choice.root());
            if (instance == null) {
                instance = LanguageServerWrapper.forInstanceRoot(project, serverDefinition, choice.root());
                boolean accepted = false;
                boolean waiting = false;
                try {
                    accepted = beforeCreatingInstanceFilter == null
                            || beforeCreatingInstanceFilter.test(instance.getClientFeatures());
                    // As for a request: unless its client features can't tell yet, as their installer checks the
                    // installation. The start of the definition at the end of the check connects the file
                    waiting = !accepted && instance.getClientFeatures().isWaitingForServerInstallation();
                } finally {
                    // As for a request: also when the filter throws, as a cancellation does
                    if (!accepted && !waiting) {
                        Disposer.dispose(instance);
                    }
                }
                if (accepted || waiting) {
                    startedServers.add(instance);
                }
                if (!accepted) {
                    return null;
                }
            }
            return instance;
        }
    }

    /**
     * Returns the language server instance with the given root of a definition with several instances, and creates it
     * if there is none.
     */
    @NotNull
    LanguageServerWrapper getOrCreateInstance(@NotNull LanguageServerDefinition serverDefinition,
                                              @NotNull WorkspaceFolder instanceRoot) {
        synchronized (startedServers) {
            var instance = findInstance(serverDefinition, instanceRoot);
            if (instance == null) {
                instance = LanguageServerWrapper.forInstanceRoot(project, serverDefinition, instanceRoot);
                startedServers.add(instance);
            }
            return instance;
        }
    }

    /**
     * Chooses the language server instance of the given file for a definition with several instances, without
     * creating it. A strategy can do I/O, so don't call this method in a synchronized block.
     */
    @NotNull
    InstanceChoice chooseInstance(@NotNull VirtualFile file,
                                  @NotNull LanguageServerDefinition serverDefinition) {
        // Before the root: a replacement or a move while the strategy is asked can make the root outdated
        int replaced = replacementsOf(serverDefinition);
        var url = file.getUrl();
        var connected = findInstanceConnectedTo(file, serverDefinition);
        return connected != null
                ? new InstanceChoice(connected, null, replaced, url)
                : new InstanceChoice(null, serverDefinition.getServerInstanceRoot(file, project), replaced, url);
    }

    private int replacementsOf(@NotNull LanguageServerDefinition serverDefinition) {
        return replacements.getOrDefault(serverDefinition, 0);
    }

    /**
     * Says once per definition, until its configuration changes, that a file open in an editor has no root, so that no
     * instance of the definition serves it: the language server then provides no features for that file.
     */
    private void hintAboutAnOpenFileWithoutInstance(@NotNull VirtualFile file,
                                                    @NotNull LanguageServerDefinition serverDefinition) {
        if (definitionsWithoutInstanceHint.contains(serverDefinition)
                || !FileEditorManager.getInstance(project).isFileOpen(file)
                || !definitionsWithoutInstanceHint.add(serverDefinition)) {
            return;
        }
        var notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                serverDefinition.getDisplayName(),
                LanguageServerBundle.message("language.server.instances.noInstance", file.getName()),
                NotificationType.INFORMATION);
        notification.addAction(new EditServerAction(serverDefinition));
        Notifications.Bus.notify(notification, project);
    }

    /**
     * Returns a filter for one pass over the started language servers that keeps those that serve the given file. It
     * asks a workspace folder strategy at most once per definition, as the strategy can do I/O, and not at all if an
     * instance has the file.
     *
     * @param file the file, without a file, all language servers are kept.
     * @return the filter.
     */
    private @NotNull Predicate<LanguageServerWrapper> instancesOf(@NotNull PsiFile psiFile) {
        var file = psiFile.getVirtualFile();
        if (file == null) {
            return ACCEPT_ALL_SERVERS;
        }
        Map<LanguageServerDefinition, InstanceChoice> choices = new HashMap<>();
        return server -> server.getInstanceRoot() == null
                || choices.computeIfAbsent(server.getServerDefinition(), serverDefinition -> {
                    int replaced = replacementsOf(serverDefinition);
                    var url = file.getUrl();
                    var connected = findInstanceConnectedTo(file, serverDefinition);
                    return connected != null
                            ? new InstanceChoice(connected, null, replaced, url)
                            : new InstanceChoice(null, getRememberedServerInstanceRoot(psiFile, file, serverDefinition), replaced, url);
                }).isFor(server);
    }

    /**
     * Returns the root of the language server instance of a file that no instance has connected, for the lookups that
     * run as the file is edited, on the UI thread. It is remembered until the files or the roots of the project, or a
     * configuration, change, so that the strategy doesn't look for markers on disk at each key typed.
     */
    private @Nullable WorkspaceFolder getRememberedServerInstanceRoot(@NotNull PsiFile psiFile,
                                                                     @NotNull VirtualFile file,
                                                                     @NotNull LanguageServerDefinition serverDefinition) {
        Map<LanguageServerDefinition, Optional<WorkspaceFolder>> roots = CachedValuesManager.getCachedValue(psiFile,
                () -> CachedValueProvider.Result.create(
                        new ConcurrentHashMap<LanguageServerDefinition, Optional<WorkspaceFolder>>(),
                        VirtualFileManager.VFS_STRUCTURE_MODIFICATIONS, ProjectRootManager.getInstance(project),
                        modificationTracker));
        var root = roots.get(serverDefinition);
        if (root == null) {
            // Not in computeIfAbsent: the strategy can do I/O
            root = Optional.ofNullable(serverDefinition.getServerInstanceRoot(file, project));
            roots.putIfAbsent(serverDefinition, root);
        }
        return root.orElse(null);
    }

    private @Nullable LanguageServerWrapper findInstanceConnectedTo(@NotNull VirtualFile file,
                                                                    @NotNull LanguageServerDefinition serverDefinition) {
        for (var startedServer : startedServers) {
            if (startedServer.getServerDefinition().equals(serverDefinition)
                    && (startedServer.isSynchronizing(file) || startedServer.providesDocument(file))) {
                return startedServer;
            }
        }
        return null;
    }

    /**
     * Adds the language server instance that serves a file, and creates it if needed.
     */
    private void collectInstanceOfFile(@NotNull VirtualFile file,
                                       @NotNull LanguageServerDefinition serverDefinition,
                                       @NotNull InstanceChoice choice,
                                       @NotNull Set<LanguageServerWrapper> matchedServers,
                                       @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter) {
        if (!choice.url().equals(file.getUrl())) {
            // The file moved since the choice, which can be for its earlier place: its new place decides. The move found
            // no document of the file to take along, so an open file asks again, as the next request would
            askAgainForTheInstanceOf(file, serverDefinition);
            return;
        }
        LanguageServerWrapper instance;
        if (choice.connected() != null) {
            // The choice was made before the monitor was entered, and a replacement can have removed the instance since.
            // The file then goes to the instance that has it now, or to none, until the replacement connects it again
            instance = startedServers.contains(choice.connected()) ? choice.connected() : findInstanceConnectedTo(file, serverDefinition);
            if (instance == null) {
                return;
            }
        } else if (choice.replacements() != replacementsOf(serverDefinition)) {
            // The root was chosen before a replacement, so it can come from the configuration before it: the
            // replacement connects the open files again
            return;
        } else {
            instance = findInstance(serverDefinition, choice.root());
        }
        boolean created = instance == null;
        if (created) {
            instance = LanguageServerWrapper.forInstanceRoot(project, serverDefinition, choice.root());
        }
        boolean accepted = false;
        boolean waiting = false;
        try {
            // The client features of a new instance can decide by its root, so only they can tell whether it takes the
            // file: an instance that leaves out the file which it is created for would stay without a document
            accepted = (beforeStartingServerFilter == null || beforeStartingServerFilter.test(instance.getClientFeatures()))
                    && (!created || instance.getClientFeatures().isEnabled(file));
            // Unless they can't tell yet, also when the filter asked them, as their installer checks the installation,
            // and starts the definition once the check ends: the instance waits for that, as the language server of a
            // definition without instances does. A new instance would have a new installer, which would check again
            waiting = created && !accepted && instance.getClientFeatures().isWaitingForServerInstallation();
        } finally {
            // As for a language server without instances: also when the filter throws, as a cancellation does
            if (created && !accepted && !waiting) {
                Disposer.dispose(instance);
            }
        }
        if (created && (accepted || waiting)) {
            startedServers.add(instance);
        }
        if (accepted) {
            matchedServers.add(instance);
        }
    }

    /**
     * Asks again for the instance of the given definition for a file that moved since its request chose the instance,
     * if the file is open: the move found no document of the file to take along. The request is made off this thread,
     * which holds the monitor, and in a read action, as the open files of a replaced definition are connected again,
     * and only a definition that still applies to the file at its new place answers.
     */
    private void askAgainForTheInstanceOf(@NotNull VirtualFile file, @NotNull LanguageServerDefinition serverDefinition) {
        ReadAction.nonBlocking(() -> {
                    var psiFile = isOpen(file) ? LSPIJUtils.getPsiFile(file, project) : null;
                    if (psiFile == null) {
                        return null;
                    }
                    var url = file.getUrl();
                    // A request for this definition only, so that no other definition chooses an instance for the file
                    getLanguageServers(psiFile, null, null, serverDefinition)
                            .whenComplete((servers, failure) -> {
                                if (failure != null) {
                                    // As an asynchronous match that fails: the file would stay without the language
                                    // server, and nothing else reports it
                                    var cause = failure instanceof CompletionException ? failure.getCause() : failure;
                                    if (!(cause instanceof CancellationException || cause instanceof ProcessCanceledException)) {
                                        LOGGER.warn("Cannot connect moved file {} to '{}'", url,
                                                serverDefinition.getDisplayName(), failure);
                                    }
                                    return;
                                }
                                ApplicationManager.getApplication().invokeLater(() -> {
                                    // The request counts the closes of the editors from its start, after the file was
                                    // found open, so a file whose last editor closed in between is disconnected here.
                                    // An operation that connected the file in a scope since keeps it until its scope
                                    // ends
                                    if (isOpen(file)) {
                                        return;
                                    }
                                    for (var server : servers) {
                                        var languageServer = server.getServerWrapper();
                                        languageServer.disconnectUnlessScoped(file, !languageServer.isDisposed());
                                    }
                                }, ModalityState.any());
                            });
                    return null;
                })
                .expireWhen(project::isDisposed)
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    private boolean isOpen(@NotNull VirtualFile file) {
        return file.isValid() && (FileEditorManager.getInstance(project).isFileOpen(file)
                || LSPIJUtils.editorsForFile(file, project).length > 0);
    }

    /**
     * Adds all started language server instances of a definition with several instances. Without a file, nothing tells
     * which instance to start. An instance that waits for the check of its own installer starts once its installer
     * starts the definition, so it isn't added.
     */
    private void collectStartedInstances(@NotNull LanguageServerDefinition serverDefinition,
                                         @NotNull Set<LanguageServerWrapper> matchedServers,
                                         @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter) {
        for (var startedServer : startedServers) {
            if (startedServer.getServerDefinition().equals(serverDefinition)
                    && !startedServer.isWaitingForItsInstallation()
                    && (beforeStartingServerFilter == null || beforeStartingServerFilter.test(startedServer.getClientFeatures()))) {
                matchedServers.add(startedServer);
            }
        }
    }

    @Nullable
    LanguageServerWrapper findInstance(@NotNull LanguageServerDefinition serverDefinition,
                                       @NotNull WorkspaceFolder instanceRoot) {
        for (var startedServer : startedServers) {
            var root = startedServer.getInstanceRoot();
            if (startedServer.getServerDefinition().equals(serverDefinition)
                    && root != null && instanceRoot.getUri().equals(root.getUri())) {
                return startedServer;
            }
        }
        return null;
    }

    public LanguageServerWrapper forceCreateServer(@NotNull LanguageServerDefinition serverDefinition) {
        LanguageServerWrapper wrapper = new LanguageServerWrapper(project, serverDefinition);
        startedServers.add(wrapper);
        return wrapper;
    }

    /**
     * Checks whether a file matches the given server's enabled associations.
     * Evaluates document matchers without starting the server or connecting the
     * document.
     *
     * @param file       the file to check
     * @param definition the server definition whose associations are checked
     * @return a future containing {@code true} for a matching association
     */
    public CompletableFuture<Boolean> isFileMappedToServer(@NotNull VirtualFile file,
                                                           @NotNull LanguageServerDefinition definition) {
        var mappings = runCancellableReadAction(() -> {
            if (project.isDisposed() || !file.isValid()) {
                return MatchedLanguageServerDefinitions.NO_MATCH;
            }
            var psiFile = PsiManager.getInstance(project).findFile(file);
            return psiFile == null ? MatchedLanguageServerDefinitions.NO_MATCH
                    : getMatchedLanguageServerDefinitions(psiFile, false, definition);
        }, project);
        if (mappings.getMatched().contains(definition)) {
            return CompletableFuture.completedFuture(true);
        }
        var async = mappings.getAsyncMatched();
        return async == null ? CompletableFuture.completedFuture(false)
                : async.thenApply(definitions -> definitions.contains(definition));
    }

    /**
     * Returns the matched language server definitions for the given file.
     *
     * @param psiFile     the file.
     * @param ignoreMatch true if {@link DocumentMatcher} must be ignored when mapping matches the given file and false otherwise.
     * @return the matched language server definitions for the given file.
     */
    private MatchedLanguageServerDefinitions getMatchedLanguageServerDefinitions(@NotNull PsiFile psiFile,
                                                                                 boolean ignoreMatch) {
        return getMatchedLanguageServerDefinitions(psiFile, ignoreMatch, null);
    }

    @NotNull
    private MatchedLanguageServerDefinitions getMatchedLanguageServerDefinitions(@NotNull PsiFile psiFile,
                                                                                 boolean ignoreMatch,
                                                                                 @Nullable LanguageServerDefinition onlyDefinition) {
        var file = psiFile.getVirtualFile();
        if (file == null) {
            return MatchedLanguageServerDefinitions.NO_MATCH;
        }
        Set<LanguageServerDefinition> syncMatchedDefinitions = null;
        Set<LanguageServerFileAssociation> asyncMatchedDefinitions = null;
        Set<LanguageServerFileAssociation> unmatchedMappings = null;

        // The mappings of the file's language, and then those of its file type
        Language language = LSPIJUtils.getFileLanguage(psiFile);
        FileType fileType = psiFile.getFileType();
        var registry = LanguageServersRegistry.getInstance();
        // Those of this project, with the language servers which it shares rather than those which they replace (#2588)
        for (var mappings : List.of(registry.findLanguageServerDefinitionFor(project, language, null, psiFile.getName()),
                registry.findLanguageServerDefinitionFor(project, null, fileType, psiFile.getName()))) {
            for (LanguageServerFileAssociation mapping : mappings) {
                if (mapping == null || !mapping.isEnabled(project)
                        || (onlyDefinition != null && !onlyDefinition.equals(mapping.getServerDefinition()))
                        || (syncMatchedDefinitions != null && syncMatchedDefinitions.contains(mapping.getServerDefinition()))) {
                    // the mapping is disabled
                    // or the server definition has been already added
                    continue;
                }
                if (ignoreMatch) {
                    if (syncMatchedDefinitions == null) {
                        syncMatchedDefinitions = new HashSet<>();
                    }
                    syncMatchedDefinitions.add(mapping.getServerDefinition());
                } else {
                    if (mapping.shouldBeMatchedAsynchronously(project)) {
                        // Async mapping
                        // Mapping must be done asynchronously because the match of DocumentMatcher of the mapping need to be done asynchronously
                        // This usecase comes from for instance when custom match need to collect classes from the Java project and requires read only action.
                        if (asyncMatchedDefinitions == null) {
                            asyncMatchedDefinitions = new HashSet<>();
                        }
                        asyncMatchedDefinitions.add(mapping);
                    } else if (unmatchedMappings == null || !unmatchedMappings.contains(mapping)) {
                        // Sync mapping, asked once: a file name pattern mapping is found again for the file type of
                        // the file, and a matcher that throws is logged once
                        if (match(file, project, mapping)) {
                            if (syncMatchedDefinitions == null) {
                                syncMatchedDefinitions = new HashSet<>();
                            }
                            syncMatchedDefinitions.add(mapping.getServerDefinition());
                        } else {
                            if (unmatchedMappings == null) {
                                unmatchedMappings = new HashSet<>();
                            }
                            unmatchedMappings.add(mapping);
                        }
                    }
                }
            }
        }
        if (syncMatchedDefinitions != null || asyncMatchedDefinitions != null) {
            // Some match...
            CompletableFuture<Set<LanguageServerDefinition>> async = null;
            if (asyncMatchedDefinitions != null) {
                // Async match, compute a future which process all matchAsync and return a list of server definitions
                final Set<LanguageServerDefinition> serverDefinitions = Collections.synchronizedSet(new HashSet<>());
                async = CompletableFuture.allOf(asyncMatchedDefinitions
                                .stream()
                                .map(mapping -> matchAsync(file, project, mapping)
                                        .thenApply(result -> {
                                            if (result) {
                                                serverDefinitions.add(mapping.getServerDefinition());
                                            }
                                            return null;
                                        })
                                        // A matcher that fails doesn't match the file, so that the other
                                        // definitions, matched synchronously or not, still serve it. A cancelled
                                        // match still cancels the match of the file
                                        .exceptionally(error -> noMatch(file, mapping, error))
                                )
                                .toArray(CompletableFuture[]::new))
                        .thenApply(theVoid -> serverDefinitions);
            }
            return new MatchedLanguageServerDefinitions(syncMatchedDefinitions != null ? syncMatchedDefinitions : Collections.emptySet(), async);
        }
        // No match...
        return MatchedLanguageServerDefinitions.NO_MATCH;
    }

    @Override
    public void dispose() {
        // LanguageServersRegistry (application-level service) may already be disposed
        // during dynamic plugin unloading before this project-level service is disposed.
        var registry = LanguageServersRegistry.getInstance();
        if (registry != null) {
            registry.removeLanguageServerDefinitionListener(serverDefinitionListener);
        }
        // Its listeners go with the project anyway
        var projectServers = ProjectLanguageServers.getInstanceIfCreated(project);
        if (projectServers != null) {
            projectServers.removeLanguageServerDefinitionListener(serverDefinitionListener);
        }
        disposeAllServers();
    }

    private void disposeAllServers() {
        synchronized (startedServers) {
            // The iterator of the set is a snapshot, which can't remove a server
            for (var ls : startedServers) {
                try {
                    if (project.equals(ls.getProject())) {
                        disposeLoggingFailure(ls, false);
                    }
                } finally {
                    // Forget each server once it had its dispose: a cancellation ends the loop, and the servers it
                    // never reached stay started, for a later close to dispose
                    startedServers.remove(ls);
                }
            }
        }
    }

    /**
     * Disposes the given language server, and logs a failure of its dispose, for instance as its connection fails to
     * stop, so that it neither keeps the other servers from being disposed nor stays among the started servers. Then
     * disposes its children and takes it out of the Disposer tree, also when its dispose fails or is canceled.
     *
     * @param wrapper              the language server to dispose.
     * @param refreshEditorFeature true if the code vision, inlay hints and folding of its opened editors must be
     *                             removed and false otherwise.
     */
    private static void disposeLoggingFailure(@NotNull LanguageServerWrapper wrapper, boolean refreshEditorFeature) {
        try {
            wrapper.dispose(refreshEditorFeature);
        } catch (ProcessCanceledException cancellation) {
            throw cancellation;
        } catch (Exception e) {
            LOGGER.warn("Error while disposing the language server '{}'.", wrapper.getServerDefinition().getId(), e);
        } finally {
            disposeThroughTheDisposer(wrapper);
        }
    }

    /**
     * Disposes the children of the given language server, such as its file listener and the synchronizers of its
     * documents, and takes it out of the Disposer tree, where it is a child of its project: its own dispose does
     * neither, so that it would stay there, with its language client, its client features and what they refer to,
     * until the project is disposed, for good when its definition is removed while the project stays open (#2674). Its
     * own dispose doesn't run again. On the UI thread, as a stop that completes does: while it processes a VFS event,
     * the platform goes through a live view of the async file listeners, so removing the listener of this language
     * server from another thread can make the event fail.
     */
    private static void disposeThroughTheDisposer(@NotNull LanguageServerWrapper wrapper) {
        var application = ApplicationManager.getApplication();
        if (application.isDispatchThread()) {
            Disposer.dispose(wrapper);
        } else {
            application.invokeLater(() -> Disposer.dispose(wrapper), ModalityState.any());
        }
    }

    /**
     * Increments the project-level language server accessor's modification tracker when any server status has changed.
     */
    void incrementModificationCount() {
        modificationTracker.incModificationCount();
    }

    /**
     * Returns the modification count of the language servers of the project: it advances when a language server
     * definition is added or removed, and when a language server changes its status, as when it starts or stops.
     *
     * @return the modification count of the language servers of the project.
     */
    @ApiStatus.Internal
    public long getModificationCount() {
        return modificationTracker.getModificationCount();
    }

    /**
     * Returns a modification count for a server's file associations, including
     * project-level definition additions/removals and the wrapper's configuration.
     *
     * @param wrapper the server whose cached matching decisions are checked
     * @return a count that advances when any matching dependency changes
     */
    public long getFileMappingModificationCount(@NotNull LanguageServerWrapper wrapper) {
        return modificationTracker.getModificationCount() + wrapper.getModificationTracker().getModificationCount();
    }

    /**
     * Returns the modification trackers for all language server definitions for the file.
     *
     * @param file the PSI file
     * @return all relevant modification trackers
     */
    @NotNull
    @ApiStatus.Internal
    public Set<ModificationTracker> getModificationTrackers(@NotNull PsiFile file) {
        Set<ModificationTracker> modificationTrackers = new LinkedHashSet<>();

        // Add the accessor-level modification tracker for language server definition additions/removals
        modificationTrackers.add(modificationTracker);

        // Add modification trackers for all of the file's language server wrappers for config changes
        MatchedLanguageServerDefinitions mappings = getMatchedLanguageServerDefinitions(file, true);
        if (mappings != MatchedLanguageServerDefinitions.NO_MATCH) {
            Set<LanguageServerDefinition> languageServerDefinitions = mappings.getMatched();
            var instanceFilter = instancesOf(file);
            Set<LanguageServerWrapper> languageServerWrappers = new HashSet<>(getStartedServers())
                    .stream()
                    .filter(languageServerWrapper -> languageServerDefinitions.contains(languageServerWrapper.getServerDefinition())
                            && instanceFilter.test(languageServerWrapper))
                    .collect(Collectors.toSet());
            for (LanguageServerWrapper languageServerWrapper : languageServerWrappers) {
                if (languageServerDefinitions.contains(languageServerWrapper.getServerDefinition())) {
                    modificationTrackers.add(languageServerWrapper.getModificationTracker());
                }
            }
        }

        return modificationTrackers;
    }

    /**
     * Store the matched language server definitions for a given file.
     */
    private static class MatchedLanguageServerDefinitions {

        public static final MatchedLanguageServerDefinitions NO_MATCH = new MatchedLanguageServerDefinitions(Collections.emptySet(), null);

        private final Set<LanguageServerDefinition> matched;

        private final CompletableFuture<Set<LanguageServerDefinition>> asyncMatched;

        public MatchedLanguageServerDefinitions(@NotNull Set<LanguageServerDefinition> matchedLanguageServersDefinition, CompletableFuture<Set<LanguageServerDefinition>> async) {
            this.matched = matchedLanguageServersDefinition;
            this.asyncMatched = async;
        }

        /**
         * Return the matched server definitions get synchronously.
         *
         * @return the matched server definitions get synchronously.
         */
        public @NotNull Set<LanguageServerDefinition> getMatched() {
            return matched;
        }

        /**
         * Return the matched server definitions get asynchronously or null otherwise.
         *
         * @return the matched server definitions get asynchronously or null otherwise.
         */
        public CompletableFuture<Set<LanguageServerDefinition>> getAsyncMatched() {
            return asyncMatched;
        }
    }
}
