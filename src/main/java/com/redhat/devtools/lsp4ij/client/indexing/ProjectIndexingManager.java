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
package com.redhat.devtools.lsp4ij.client.indexing;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.messages.Topic;
import com.redhat.devtools.lsp4ij.ConnectDocumentToLanguageServerSetupParticipant;
import com.redhat.devtools.lsp4ij.DocumentConnectionScope;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.PsiFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import org.eclipse.lsp4j.jsonrpc.CompletableFutures;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Project indexing manager is used to track the indexing project process. A language server starts
 * once this process is finished, to take care of good performances when IntelliJ is started with previous opened
 * editors, unless it may start meanwhile, as
 * {@link com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures#canStartServerWhileIndexing()} tells.
 */
public class ProjectIndexingManager implements Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(ProjectIndexingManager.class);

    private final @NotNull Project project;
    // From the start of a dumb mode until IntelliJ is smart again and no longer scans the files of the project
    private volatile boolean indexing;
    // Whether an indexing of the project was followed from its start or in its course
    private volatile boolean followed;
    // Connects the files which editors show, once they are found
    private volatile @NotNull Executor connector = AppExecutorUtil.getAppExecutorService();
    // Done once the last refresh has connected the files it found, and asked for the refresh of their editors, for the
    // tests. It is pending from the end of the indexing on
    private volatile @NotNull CompletableFuture<?> lastRefresh = CompletableFuture.completedFuture(null);
    private final Set<VirtualFile> filesToRefresh;
    // The ids of the language servers which a selected file is for, and which start once IntelliJ has indexed
    private final Set<String> waitingServers = ConcurrentHashMap.newKeySet();

    private static CompletableFuture<Void> waitForIndexingAllFuture;

    ProjectIndexingManager(@NotNull Project project) {
        this.project = project;
        this.filesToRefresh = new CopyOnWriteArraySet<>();
        if (DumbService.isDumb(project)) {
            // As any project which opens: it is dumb from the start, without an event, until its first scan ends
            onStartedIndexing();
        }
    }

    public static ProjectIndexingManager getInstance(@NotNull Project project) {
        return project.getService(ProjectIndexingManager.class);
    }

    public static boolean isIndexing(Project project) {
        return getInstance(project).isIndexing();
    }

    public boolean isIndexing() {
        return indexing || DumbService.isDumb(project);
    }

    /**
     * Returns true if all project are indexing and false otherwise.
     *
     * @return true if all project are indexing and false otherwise.
     */
    public static boolean isIndexingAll() {
        for (var project : ProjectManager.getInstance().getOpenProjects()) {
            if (isIndexing(project)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if the IDE indexes the given project, or any other open one, so that the LSP features which need
     * the indexes wait, and false otherwise.
     *
     * @param project the project.
     * @return true if the IDE indexes the given project, or any other open one, and false otherwise.
     */
    @ApiStatus.Internal
    public static boolean isWaitingForIndexing(@NotNull Project project) {
        return DumbService.isDumb(project) || isIndexingAll();
    }

    /**
     * The project is indexing from now on, until IntelliJ is smart and no longer scans the files of the project, which
     * {@link DumbService#runWhenSmart(Runnable)} waits for.
     */
    private void onStartedIndexing() {
        indexing = true;
        followed = true;
        DumbService.getInstance(project).runWhenSmart(this::onFinishedIndexing);
    }

    private void onFinishedIndexing() {
        indexing = false;
        refreshEditorsIfIndexed();
    }

    /**
     * Sets whether the project is indexing, as IntelliJ does while it isn't dumb and still scans the files.
     *
     * @param indexing true if the project is indexing, and false once it has finished.
     */
    @TestOnly
    public void setConnector(@NotNull Executor connector) {
        this.connector = connector;
    }

    @TestOnly
    public @NotNull CompletableFuture<?> getLastRefresh() {
        return lastRefresh;
    }

    @TestOnly
    public void setIndexing(boolean indexing) {
        if (indexing) {
            this.indexing = true;
        } else {
            onFinishedIndexing();
        }
    }

    /**
     * Once no open project is indexing, connects the files which the LSP features asked about during the indexing, and
     * refreshes their editors: the code vision, the inlay hints, the folding, etc. Those of each open project, as the
     * features of a project also wait for the indexing of the others.
     */
    @ApiStatus.Internal
    public static void refreshEditorsIfIndexed() {
        if (isIndexingAll()) {
            return;
        }
        for (var project : ProjectManager.getInstance().getOpenProjects()) {
            if (!project.isDisposed()) {
                getInstance(project).refreshEditors();
            }
        }
    }

    /**
     * Adds language servers which a selected file is for, and which start only once IntelliJ has indexed.
     *
     * @param languageServerIds the ids of the language servers.
     */
    @ApiStatus.Internal
    public void addWaitingServers(@NotNull Set<String> languageServerIds) {
        if (waitingServers.addAll(languageServerIds)) {
            notifyWaitingServers(languageServerIds);
        }
        if (!isWaitingForIndexing(project)) {
            // It ended meanwhile, without these language servers
            clearWaitingServers();
        }
    }

    /**
     * Returns true if the given language server starts for a selected file once IntelliJ has indexed.
     *
     * @param languageServerId the id of the language server.
     * @return true if the language server waits for the indexing, and false otherwise.
     */
    @ApiStatus.Internal
    public boolean isWaitingServer(@NotNull String languageServerId) {
        return waitingServers.contains(languageServerId);
    }

    private void clearWaitingServers() {
        var ended = Set.copyOf(waitingServers);
        if (!ended.isEmpty()) {
            waitingServers.removeAll(ended);
            notifyWaitingServers(ended);
        }
    }

    private void notifyWaitingServers(@NotNull Set<String> languageServerIds) {
        if (!project.isDisposed()) {
            project.getMessageBus().syncPublisher(WaitingServersListener.TOPIC)
                    .waitingServersChanged(languageServerIds);
        }
    }

    /**
     * Tells which language servers begin or end to wait for the indexing, on any thread.
     */
    @ApiStatus.Internal
    public interface WaitingServersListener {

        @Topic.ProjectLevel
        Topic<WaitingServersListener> TOPIC = new Topic<>(WaitingServersListener.class, Topic.BroadcastDirection.NONE);

        /**
         * @param languageServerIds the ids of the language servers.
         */
        void waitingServersChanged(@NotNull Set<String> languageServerIds);
    }

    private void refreshEditors() {
        clearWaitingServers();
        var asked = Set.copyOf(filesToRefresh);
        if (asked.isEmpty()) {
            return;
        }
        filesToRefresh.removeAll(asked);
        var refreshed = new CompletableFuture<Void>();
        lastRefresh = refreshed;
        // Not on the EDT, on which the indexing ends: the language servers of a file are searched
        ReadAction.nonBlocking(() -> asked.stream()
                        // A feature can ask about a file which no editor shows, as Find Usages from the Project view:
                        // the file has no editor to refresh, and isn't connected for good (#2341)
                        .map(file -> findShownFile(file, project))
                        .filter(Objects::nonNull)
                        .toList())
                .expireWith(this)
                .submit(AppExecutorUtil.getAppExecutorService())
                // Not in the read action of the search, which a write action cancels: the files would be lost
                .onSuccess(files -> connector.execute(() -> connect(files, asked)
                        .whenComplete((unused, error) -> refreshed.complete(null))))
                .onError(error -> refreshed.complete(null));
    }

    /**
     * A file which an editor shows, and how many times its last editor had closed before that was checked.
     */
    private record ShownFile(@NotNull PsiFile file, int editorCloses) {
    }

    private static @Nullable ShownFile findShownFile(@NotNull VirtualFile file, @NotNull Project project) {
        // Before the check of its editors: a close after it is counted, and the connection then leaves the file
        // disconnected, rather than connecting it after the close (#2717)
        int editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, project);
        var psiFile = isShownInAnEditor(file, project) ? LSPIJUtils.getPsiFile(file, project) : null;
        return psiFile != null ? new ShownFile(psiFile, editorCloses) : null;
    }

    /**
     * Refreshes the editors of the given files at the end of the indexing.
     */
    private void refreshOnceIndexed(@NotNull Set<VirtualFile> files) {
        filesToRefresh.addAll(files);
        if (!isIndexingAll()) {
            // It ended meanwhile, without these files
            refreshEditorsIfIndexed();
        }
    }

    private @NotNull CompletableFuture<?> connect(@NotNull List<ShownFile> files, @NotNull Set<VirtualFile> asked) {
        if (project.isDisposed()) {
            return CompletableFuture.completedFuture(null);
        }
        if (isIndexingAll()) {
            // Indexes again: the end of that indexing refreshes the files
            refreshOnceIndexed(asked);
            return CompletableFuture.completedFuture(null);
        }
        var refreshes = new ArrayList<CompletableFuture<?>>();
        for (var file : files) {
            try {
                refreshes.add(refreshEditorsOf(file));
            } catch (CancellationException e) {
                // The project closes, or the file is gone. ProcessCanceledException is one too
            } catch (RuntimeException e) {
                // The other files are still refreshed
                LOGGER.warn("Error while refreshing the editors of '{}' after the indexing", file.file().getName(), e);
            }
        }
        return CompletableFuture.allOf(refreshes.toArray(CompletableFuture[]::new));
    }

    private @NotNull CompletableFuture<?> refreshEditorsOf(@NotNull ShownFile shownFile) {
        var file = shownFile.file();
        // The editor which shows the file keeps it connected once the scope is closed
        var connection = DocumentConnectionScope.forEditor(shownFile.editorCloses());
        CompletableFuture<List<LanguageServerItem>> connected;
        try {
            // Sends a textDocument/didOpen notification if the file is associated to a language server
            connected = LanguageServiceAccessor.getInstance(project)
                    .getLanguageServersForScope(file, null, null, connection);
        } catch (RuntimeException e) {
            connection.close();
            throw e;
        }
        return connected.thenAccept(servers -> {
            if (!servers.isEmpty()) {
                EditorFeatureManager.getInstance(project)
                        .refreshEditorFeature(file, EditorFeatureType.ALL, true, new PsiFileCancelChecker(file));
            }
        }).whenComplete((unused, error) -> connection.close());
    }

    /**
     * Returns true if a tab, or an editor outside a tab, as a preview, shows the given file.
     */
    private static boolean isShownInAnEditor(@NotNull VirtualFile file, @NotNull Project project) {
        return file.isValid() && (FileEditorManager.getInstance(project).isFileOpen(file)
                || LSPIJUtils.editorsForFile(file, project).length > 0);
    }

    /**
     * Tells the project that a dumb mode starts, after the first one, which the project opens with, or that it ends.
     */
    @ApiStatus.Internal
    public static class DumbModeListener implements DumbService.DumbModeListener {

        private final @NotNull Project project;

        public DumbModeListener(@NotNull Project project) {
            this.project = project;
        }

        @Override
        public void enteredDumbMode() {
            getInstance(project).onStartedIndexing();
        }

        @Override
        public void exitDumbMode() {
            var manager = getInstance(project);
            if (!manager.followed) {
                // Nothing asked during the first dumb mode whether the project is indexing. It can end before the first
                // scan, which another dumb mode follows
                manager.onStartedIndexing();
            }
        }
    }

    @Override
    public void dispose() {
        if (ProjectManager.getInstance().getOpenProjects().length == 0) {
            // The other open projects still wait for it
            CancellationSupport.cancel(waitForIndexingAllFuture);
        }
    }

    public static CompletableFuture<Void> waitForIndexingAll() {
        if (shouldInitialize()) {
            return initialize();
        }
        return waitForIndexingAllFuture;
    }

    private static boolean shouldInitialize() {
        return waitForIndexingAllFuture == null || waitForIndexingAllFuture.isDone();
    }

    private synchronized static CompletableFuture<Void> initialize() {
        if (!shouldInitialize()) {
            return waitForIndexingAllFuture;
        }
        waitForIndexingAllFuture = CompletableFutures.computeAsync(cancelChecker -> {
            while (isIndexingAll()) {
                try {
                    Thread.sleep(1000);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                cancelChecker.checkCanceled();
            }
            return null;
        });
        return waitForIndexingAllFuture;
    }

    /**
     * Returns the execute LSP feature status for the given Psi file.
     *
     * @param file the Psi file.
     * @return the execute LSP feature status for the given Psi file.
     */
    public static ExecuteLSPFeatureStatus canExecuteLSPFeature(@Nullable PsiFile file) {
        if (file == null || !LanguageServersRegistry.getInstance().isFileSupported(file)) {
            // The file is not associated to a language server, don't execute the LSP feature.
            return ExecuteLSPFeatureStatus.NOT;
        }
        return doCanExecuteLSPFeature(file.getVirtualFile(), file.getProject());
    }

    /**
     * Returns the execute LSP feature status for the given virtual file and project.
     *
     * @param file    the virtual file.
     * @param project the project.
     * @return the execute LSP feature status for the given virtual file and project.
     */
    public static ExecuteLSPFeatureStatus canExecuteLSPFeature(@Nullable VirtualFile file,
                                                               @NotNull Project project) {
        if (!LanguageServersRegistry.getInstance().isFileSupported(file, project)) {
            // The file is not associated to a language server, don't execute the LSP feature.
            return ExecuteLSPFeatureStatus.NOT;
        }
        return doCanExecuteLSPFeature(file, project);
    }

    private static @NotNull ExecuteLSPFeatureStatus doCanExecuteLSPFeature(@Nullable VirtualFile file,
                                                                           @NotNull Project project) {
        ProjectIndexingManager manager = getInstance(project);
        if (ProjectIndexingManager.isIndexingAll()) {
            // The file is associated to a language server, but the project is indexing
            // Execute the LSP feature when the project indexing process is finished.
            manager.refreshOnceIndexed(Set.of(file));
            return ExecuteLSPFeatureStatus.AFTER_INDEXING;
        }
        // The file is associated to a language server, execute the LSP feature now.
        return ExecuteLSPFeatureStatus.NOW;
    }
}
