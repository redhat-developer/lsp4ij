/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.progress;

import java.util.function.Consumer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * LSP progress support.
 * <p>
 * See <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#progress">Progress Support</a>
 */
public class LSPProgressManager implements Disposable {

    private final Map<String /* token */ , LSPProgressInfo> progressMap;
    // The consumers of the partial results of the requests which LSP4IJ sent with a partial result token, by token (#2244)
    private final Map<String /* token */ , Consumer<Object>> partialResults = new ConcurrentHashMap<>();
    private LanguageServer languageServer;
    private LanguageServerWrapper languageServerWrapper;
    private boolean disposed;

    public LSPProgressManager() {
        // Map which contains current progresses stored by their token.
        this.progressMap = new ConcurrentHashMap<>();
    }

    public void connect(final LanguageServer languageServer, LanguageServerWrapper languageServerWrapper) {
        this.languageServer = languageServer;
        this.languageServerWrapper = languageServerWrapper;
    }

    /**
     * Creates the progress.
     *
     * @param params the {@link WorkDoneProgressCreateParams} to be used to create the progress
     * @return the completable future
     */
    @NotNull
    public CompletableFuture<Void> createProgress(final @NotNull WorkDoneProgressCreateParams params) {
        if (!isDisposed()) {
            String token = getToken(params.getToken());
            getOrCreateProgressInfo(token);
        }
        return CompletableFuture.completedFuture(null);
    }

    private void createTask(LSPProgressInfo progressInfo) {
        String token = progressInfo.getToken();
        if (isProgressAlive(progressInfo)) {
            // The progress has been done, cancelled, or the manager has been disposed.
            // --> don't create background task.
            progressMap.remove(token);
            return;
        }
        if (progressInfo.isTaskStarted()) {
            // A task has already been started for this progress.
            // Non-compliant servers may send multiple 'begin' with the same token.
            // Without this check, we would create multiple IntelliJ tasks reading from the same queue,
            // causing a race condition where notifications are consumed by different tasks.
            // --> don't create another background task.
            return;
        }
        progressInfo.setTaskStarted(true);
        String title = languageServerWrapper.getClientFeatures().getProgressFeature()
                .getProgressTaskTitle(progressInfo.getTitle());
        boolean cancellable = progressInfo.isCancellable();
        var task = new Task.Backgroundable(languageServerWrapper.getProject(), title, cancellable) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    while (!isProgressAlive(progressInfo)) {

                        if (indicator.isCanceled()) {
                            // The user has clicked on cancel icon of the progress bar.
                            progressMap.remove(token);
                            if (languageServer != null) {
                                // Cancel the LSP progress on language server side.
                                final var workDoneProgressCancelParams = new WorkDoneProgressCancelParams();
                                workDoneProgressCancelParams.setToken(token);
                                languageServer.cancelProgress(workDoneProgressCancelParams);
                                throw new ProcessCanceledException();
                            }
                        }

                        // Try to get the next reported progress params.
                        WorkDoneProgressNotification progressNotification;
                        try {
                            progressNotification = progressInfo.getNextProgressNotification();
                        } catch (InterruptedException e) {
                            progressMap.remove(token);
                            Thread.currentThread().interrupt();
                            throw new ProcessCanceledException(e);
                        }
                        if (progressNotification != null) {
                            WorkDoneProgressKind kind = progressNotification.getKind();
                            switch (kind) {
                                case begin -> // 'begin' has been notified
                                        onProgressBegin((WorkDoneProgressBegin) progressNotification, indicator);
                                case report -> // 'report' has been notified
                                        onProgressReport((WorkDoneProgressReport) progressNotification, indicator);
                                case end -> {
                                    // 'end' has been notified
                                    // Process 'end' in the background task (with ProgressIndicator context)
                                    // rather than in the notification thread, ensuring consistent UI updates.
                                    onProgressEnd((WorkDoneProgressEnd) progressNotification);
                                }
                            }
                        }
                    }
                } finally {
                    progressMap.remove(token);
                }
            }
        };
        // Not in the calling thread, which reads the messages of the language server: in a headless application, as in
        // tests, the platform runs a background task in the thread that starts it, which would then read no message,
        // the end of the progress included, until the progress ends
        AppExecutorUtil.getAppExecutorService().execute(() -> ProgressManager.getInstance().run(task));
    }

    private boolean isProgressAlive(LSPProgressInfo progressInfo) {
        return progressInfo.isDone() || progressInfo.isCancelled() || isDisposed();
    }

    private void onProgressBegin(@NotNull WorkDoneProgressBegin begin,
                                 @NotNull ProgressIndicator progressIndicator) {
        languageServerWrapper.getClientFeatures().getProgressFeature()
                .onProgressBegin(begin, progressIndicator);
    }

    private void onProgressReport(@NotNull WorkDoneProgressReport report,
                                  @NotNull ProgressIndicator progressIndicator) {
        languageServerWrapper.getClientFeatures().getProgressFeature()
                .onProgressReport(report, progressIndicator);
    }

    private void onProgressEnd(@NotNull WorkDoneProgressEnd end) {
        languageServerWrapper.getClientFeatures().getProgressFeature()
                .onProgressEnd(end);
    }

    /**
     * Notify progress.
     *
     * @param params the {@link ProgressParams} used for the progress notification
     */
    public void notifyProgress(final @NotNull ProgressParams params) {
        if (params.getValue() == null || params.getToken() == null || isDisposed()) {
            return;
        }
        var value = params.getValue();
        if (value.isRight()) {
            // Partial Result Progress, of a request which LSP4IJ sent with a partial result token (#2244)
            // https://microsoft.github.io/language-server-protocol/specifications/specification-current/#partialResults
            var consumer = partialResults.get(getToken(params.getToken()));
            if (consumer != null) {
                consumer.accept(value.getRight());
            }
            return;
        }

        if (!value.isLeft()) {
            return;
        }

        // Work Done Progress
        // https://microsoft.github.io/language-server-protocol/specifications/specification-current/#workDoneProgress
        WorkDoneProgressNotification progressNotification = value.getLeft();
        WorkDoneProgressKind kind = progressNotification.getKind();
        if (kind == null) {
            return;
        }
        String token = getToken(params.getToken());
        LSPProgressInfo progress = progressMap.get(token);
        if (progress == null) {
            // The server is not spec-compliant and reports progress using server-initiated progress but didn't
            // call window/workDoneProgress/create beforehand. In that case, we check the 'kind' field of the
            // progress data. If the 'kind' field is 'begin', we set up a progress reporter anyway.
            if (kind != WorkDoneProgressKind.begin) {
                return;
            }
            progress = getOrCreateProgressInfo(token);
        }

        // Add the progress notification
        progress.addProgressNotification(progressNotification);
        switch (progressNotification.getKind()) {
            case begin -> {
                // 'begin' progress
                WorkDoneProgressBegin begin = (WorkDoneProgressBegin) progressNotification;
                progress.setTitle(begin.getTitle());
                progress.setCancellable(begin.getCancellable() != null && begin.getCancellable());
                // Increment begin count to track active progress operations.
                // This handles non-compliant servers that may send multiple 'begin' with the same token.
                // The progress is marked as done only when all 'begin' have their corresponding 'end'.
                progress.incrementBeginCount();
                // The IJ task is created on 'begin' and not on 'create' to initialize
                // the Task with the 'begin' title.
                createTask(progress);
            }
            case end -> {
                // Decrement begin count. The progress is automatically marked as done when count reaches 0,
                // ensuring all 'begin' notifications have been matched with their 'end'.
                progress.decrementBeginCount();
            }
        }
    }

    /**
     * Gives the partial results that the language server reports on the given partial result token of a request, with
     * {@code $/progress}, to the given consumer, until {@link #unregisterPartialResults(String)}. The consumer gets the
     * value of each notification as the JSON-RPC message has it, in the order of the notifications, and before the
     * answer to the request.
     *
     * @param token    the partial result token of the request.
     * @param consumer the consumer of the partial results.
     */
    public void registerPartialResults(@NotNull String token, @NotNull Consumer<Object> consumer) {
        partialResults.put(token, consumer);
    }

    /**
     * Stops giving the partial results of the given token to its consumer.
     *
     * @param token the partial result token of the request.
     */
    public void unregisterPartialResults(@NotNull String token) {
        partialResults.remove(token);
    }

    @NotNull
    private synchronized LSPProgressInfo getOrCreateProgressInfo(String token) {
        LSPProgressInfo progress = progressMap.get(token);
        if (progress != null) {
            return progress;
        }
        progress = new LSPProgressInfo(token);
        progressMap.put(token, progress);
        return progress;
    }

    private static String getToken(Either<String, Integer> token) {
        return token.map(Function.identity(), Object::toString);
    }

    /**
     * Dispose the progress manager.
     */
    @Override
    public void dispose() {
        this.disposed = true;
        progressMap.values().forEach(LSPProgressInfo::cancel);
        progressMap.clear();
    }

    public boolean isDisposed() {
        return disposed;
    }
}
