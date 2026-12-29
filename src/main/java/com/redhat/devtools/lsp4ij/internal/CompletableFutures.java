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
package com.redhat.devtools.lsp4ij.internal;

import com.intellij.openapi.application.ex.ApplicationEx;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.progress.util.ProgressIndicatorUtils;
import com.intellij.psi.PsiFile;
import com.intellij.util.ExceptionUtil;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.eclipse.lsp4j.jsonrpc.CompletableFutures.FutureCancelChecker;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.*;
import java.util.function.Function;

/**
 * {@link CompletableFuture} utility class.
 *
 * @author Angelo ZERR
 */
public class CompletableFutures {

    /**
     * How often {@link #awaitUnlessWriteActionPending(Future)} checks whether a write action waits for the lock.
     */
    private static final long WRITE_ACTION_CHECK_INTERVAL_MS = 10;

    private static final Logger LOGGER = LoggerFactory.getLogger(CompletableFutures.class);

    private CompletableFutures() {

    }

    /**
     * It's a copy of
     * {@link org.eclipse.lsp4j.jsonrpc.CompletableFutures#computeAsync} that
     * accepts a function that returns a CompletableFuture.
     *
     * @param <R>  the return type of the asynchronous computation
     * @param code the code to run asynchronously
     * @return a future that sends the correct $/cancelRequest notification when
     * canceled
     * @see CompletableFutures#computeAsyncCompose(Function)
     */
    public static <R> CompletableFuture<R> computeAsyncCompose(
            Function<CancelChecker, CompletableFuture<R>> code) {
        CompletableFuture<CancelChecker> start = new CompletableFuture<>();
        CompletableFuture<R> result = start.thenComposeAsync(code);
        start.complete(new FutureCancelChecker(result));
        return result;
    }

    /**
     * Merge the given futures List<CompletableFuture<List<T>>> in one future CompletableFuture<List<T>.
     *
     * @param futures             the list of futures which return a List<T>.
     * @param cancellationSupport the cancellation support.
     * @param <T>                 the merged futures.
     * @return the future.
     */
    public static <T> @NotNull CompletableFuture<List<T>> mergeInOneFuture(@NotNull List<CompletableFuture<List<T>>> futures,
                                                                           @NotNull CancellationSupport cancellationSupport) {
        CompletableFuture<Void> allFutures = cancellationSupport
                .execute(CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])));
        return allFutures.thenApply(Void -> {
            List<T> mergedDataList = new ArrayList<>(futures.size());
            for (CompletableFuture<List<T>> dataListFuture : futures) {
                var data = dataListFuture.join();
                if (data != null) {
                    mergedDataList.addAll(data);
                }
            }
            return mergedDataList;
        });
    }

    /**
     * Merges the given futures of the requests of several language servers in one future, as
     * {@link #mergeInOneFuture(List, CancellationSupport)} does, and remembers whether a language server answered. A
     * future completed with null stands for a language server that didn't answer: its request failed, with an error
     * that {@link CancellationSupport} has reported, or was cancelled.
     * <p>
     * The merged future completes as the one of {@link #mergeInOneFuture(List, CancellationSupport)} does: with the
     * data of the language servers that answered, and with an empty list when none of them answered. That empty list
     * is marked: {@link #answersOf(CompletableFuture)} tells it from the empty answers of language servers that found
     * nothing.
     *
     * @param futures             the list of futures which return a List<T>, or null for a language server which
     *                            didn't answer.
     * @param cancellationSupport the cancellation support.
     * @param <T>                 the merged futures.
     * @return the future.
     */
    @ApiStatus.Internal
    public static <T> @NotNull CompletableFuture<List<T>> mergeAnswersInOneFuture(@NotNull List<CompletableFuture<List<T>>> futures,
                                                                                  @NotNull CancellationSupport cancellationSupport) {
        CompletableFuture<Void> allFutures = cancellationSupport
                .execute(CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])));
        return allFutures.thenApply(ignored -> {
            List<List<T>> answers = futures.stream()
                    .map(CompletableFuture::join)
                    .filter(Objects::nonNull)
                    .toList();
            if (answers.isEmpty()) {
                return new NoAnswers<>();
            }
            List<T> mergedDataList = new ArrayList<>(answers.size());
            answers.forEach(mergedDataList::addAll);
            return mergedDataList;
        });
    }

    /**
     * Returns the answers of the language servers merged by the given future of
     * {@link #mergeAnswersInOneFuture(List, CancellationSupport)}: a future which completes as the given one does,
     * but fails when no language server answered, as there is no answer to show. A merged future completed with null,
     * as a support completes it when no language server can be asked, has no answer either.
     * {@link #awaitWithCheckCanceled(Future)} logs that failure only at the debug level, as there is nothing more to
     * report.
     *
     * @param merged the future of {@link #mergeAnswersInOneFuture(List, CancellationSupport)}, or null.
     * @param <T>    the merged data.
     * @return the future of the answers, or null when the given future is null.
     */
    @ApiStatus.Internal
    public static <T> @Nullable CompletableFuture<List<T>> answersOf(@Nullable CompletableFuture<List<T>> merged) {
        if (merged == null) {
            return null;
        }
        CompletableFuture<List<T>> answers = new CompletableFuture<>();
        merged.whenComplete((data, error) -> {
            if (error != null) {
                // The same failure, or cancellation, as the merged future
                answers.completeExceptionally(error);
            } else if (isNoAnswer(data)) {
                answers.completeExceptionally(new NoAnswerException());
            } else {
                answers.complete(data);
            }
        });
        return answers;
    }

    /**
     * Returns the failure of a request that no language server answered, as {@link #answersOf(CompletableFuture)} fails
     * it with, which {@link #awaitWithCheckCanceled(Future)} logs only at the debug level.
     *
     * @return the failure of a request that no language server answered.
     */
    @ApiStatus.Internal
    public static @NotNull RuntimeException noAnswer() {
        return new NoAnswerException();
    }

    /**
     * Returns true if the given future of {@link #mergeAnswersInOneFuture(List, CancellationSupport)} has completed
     * without an answer of any language server, or with null as no language server could be asked, and false
     * otherwise.
     *
     * @param merged the future of {@link #mergeAnswersInOneFuture(List, CancellationSupport)}, or null.
     * @return true if the given future has completed without an answer of any language server, and false otherwise.
     */
    @ApiStatus.Internal
    public static boolean isUnanswered(@Nullable CompletableFuture<?> merged) {
        return isDoneNormally(merged) && isNoAnswer(merged.getNow(null));
    }

    /**
     * Returns true if the given data of a merged request holds no answer of a language server: the marked empty list of
     * {@link #mergeAnswersInOneFuture(List, CancellationSupport)}, or null, with which a support completes the request
     * when no language server can be asked, and false otherwise. A language server which answers null still adds an
     * empty list.
     *
     * @param data the data of the merged request.
     * @return true if the given data holds no answer of a language server, and false otherwise.
     */
    private static boolean isNoAnswer(@Nullable Object data) {
        return data == null || data instanceof NoAnswers;
    }

    /**
     * Returns true if the given {@link CompletableFuture} is done normally and false otherwise.
     *
     * @param future the completable future.
     * @return true if the given {@link CompletableFuture} is done normally and false otherwise.
     */
    public static boolean isDoneNormally(@Nullable CompletableFuture<?> future) {
        return future != null && future.isDone() && !future.isCancelled() && !future.isCompletedExceptionally();
    }

    /**
     * Wait in Task (which is cancellable) for the done of the given future and stop the wait if {@link ProcessCanceledException} is thrown.
     *
     * @param future the future to wait.
     * @param title  the task title.
     * @param file   the Psi file.
     */
    public static void waitUntilDoneAsync(@Nullable CompletableFuture<?> future,
                                          @NotNull String title,
                                          @NotNull PsiFile file) {

        if (future == null) {
            return;
        }
        ProgressManager.getInstance().run(new Task.Backgroundable(file.getProject(), title, true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    ProgressIndicatorUtils.awaitWithCheckCanceled(future);
                } catch (ProcessCanceledException e) {
                    // A CancellationException too, caught first to be thrown again
                    CancellationSupport.cancel(future);
                    throw e;
                } catch (CancellationException e) {
                    CancellationSupport.cancel(future);
                } catch (Exception e) {
                    // Errors are handled by the caller's future.handle((response, error) -> ...)
                }
            }
        });
    }

    /**
     * Wait for the done of the given future and stop the wait if {@link ProcessCanceledException} is thrown.
     * <p>
     * A failure of the future is not thrown: the caller checks {@link #isDoneNormally(CompletableFuture)}
     * and skips a failed future.
     *
     * @param future the future to wait.
     * @throws CancellationException if the future is cancelled, or the progress is canceled
     *                               ({@link ProcessCanceledException}).
     */
    public static void awaitWithCheckCanceled(@Nullable Future<?> future) {
        if (future == null) {
            return;
        }
        try {
            ProgressIndicatorUtils.awaitWithCheckCanceled(future);
        } catch (ProcessCanceledException e) {
            CancellationException cancellation = cancellationOf(future, e);
            if (cancellation == null) {
                throw e;
            }
            // A progress cancelled too still throws its own
            ProgressManager.checkCanceled();
            throw cancellation;
        } catch (CancellationException e) {
            // The future was cancelled (a ProcessCanceledException is caught above)
            throw e;
        } catch (RuntimeException e) {
            // ProgressIndicatorUtils rethrows the failure of the future, an ExecutionException, in a RuntimeException
            if (!(e.getCause() instanceof ExecutionException failure)) {
                throw e;
            }
            logFailure(failure);
        }
    }

    /**
     * Waits for the done of the given future as {@link #awaitWithCheckCanceled(Future)} does, but stops waiting, and
     * returns false, when a write action waits for the read lock that the caller holds.
     * <p>
     * IntelliJ cancels most read actions when a write action needs the lock, and {@link #awaitWithCheckCanceled(Future)}
     * then stops. A caller whose read action a write action doesn't cancel, such as a {@code GotoDeclarationHandler},
     * which IntelliJ calls in a plain read action under a modal progress, uses this wait instead: waiting there for the
     * language server would keep the write action, and the UI with it, waiting for as long as the server takes. So do
     * the highlighting passes and the completion, whose read actions IntelliJ cancels for a write action, but not
     * always (#2017, #2018).
     *
     * @param future the future to wait.
     * @return true if the future is done, and false if a write action waits for the lock before it is.
     * @throws CancellationException as {@link #awaitWithCheckCanceled(Future)} does.
     */
    public static boolean awaitUnlessWriteActionPending(@Nullable Future<?> future) {
        if (future == null) {
            return true;
        }
        ApplicationEx application = ApplicationManagerEx.getApplicationEx();
        while (!future.isDone()) {
            ProgressManager.checkCanceled();
            if (application.isReadAccessAllowed() && application.isWriteActionPending()) {
                return false;
            }
            try {
                future.get(WRITE_ACTION_CHECK_INTERVAL_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // Not done yet: check again
            } catch (ExecutionException | CancellationException e) {
                // Done: awaitWithCheckCanceled reports it below
                break;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new ProcessCanceledException(e);
            }
        }
        awaitWithCheckCanceled(future);
        return true;
    }

    /**
     * Returns the cancellation of the given future when the given ProcessCanceledException, thrown by a wait for it,
     * reports it, and null when it reports the cancellation of the operation, such as a cancelled progress.
     * <p>
     * Since Java 25, the get() of a cancelled future throws a CancellationException caused by the future's, which the
     * platform reports as a ProcessCanceledException caused by that one. A cancelled progress is reported without it,
     * even when the future is cancelled too, and even when the progress's own checks don't throw.
     *
     * @param future the awaited future.
     * @param e      the ProcessCanceledException thrown by the wait.
     * @return the future's cancellation, or null.
     */
    public static @Nullable CancellationException cancellationOf(@NotNull Future<?> future,
                                                                 @NotNull ProcessCanceledException e) {
        return future.isCancelled()
                && e.getCause() instanceof CancellationException cancellation
                && !(cancellation instanceof ProcessCanceledException)
                ? cancellation
                : null;
    }

    /**
     * Logs the failure of an awaited future, which the wait doesn't throw.
     * <p>
     * A language server which cannot start, or which stopped, has already been reported when it failed, and an LSP
     * error response is reported by {@link CancellationSupport}, which completes the request with null. A request
     * that no language server answered, which {@link #answersOf(CompletableFuture)} fails, has nothing more to report.
     * Any other failure is unexpected.
     *
     * @param failure the failure of the future.
     */
    static void logFailure(@NotNull ExecutionException failure) {
        if (ExceptionUtil.causedBy(failure, LanguageServerException.class)) {
            LOGGER.debug("Skipped a future whose language server is not running", failure);
        } else if (ExceptionUtil.causedBy(failure, NoAnswerException.class)) {
            LOGGER.debug("Skipped a future that no language server answered", failure);
        } else {
            LOGGER.warn("Skipped a failed future", failure);
        }
    }

    /**
     * The data of a merged request that none of its language servers answered: an empty list, as
     * {@link #mergeInOneFuture(List, CancellationSupport)} gives then.
     */
    private static final class NoAnswers<T> extends ArrayList<T> {
    }

    /**
     * The failure of a merged request that none of its language servers answered. It has nothing to add: the error of
     * each language server has been reported by {@link CancellationSupport}, as the settings of the language server
     * ask, or its request was cancelled.
     */
    private static final class NoAnswerException extends RuntimeException {

        private NoAnswerException() {
            // No stack trace: the failure is expected, and only logged at the debug level
            super("No language server answered", null, false, false);
        }
    }

    public static CompletableFuture<Void> allOf(CompletableFuture<?>... cfs) {
        var allOff = CompletableFuture.allOf(cfs);
        CancellationSupport.forwardCancellation(allOff, cfs);
        return allOff;
    }

    /**
     * Returns a future which completes once all the given ones did, or exceptionally with the first of them which
     * fails, where {@link CompletableFuture#allOf} waits for the others first, of which one may never complete then.
     *
     * @param futures the futures.
     * @return the future of all the given ones, or of the first failure.
     */
    public static @NotNull CompletableFuture<@Nullable Void> allOfOrFirstFailure(
            @NotNull Collection<? extends CompletableFuture<?>> futures) {
        var all = CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
        for (var future : futures) {
            future.whenComplete((ignored, error) -> {
                if (error != null) {
                    all.completeExceptionally(error);
                }
            });
        }
        return all;
    }

    /**
     * Returns an exception handler that silently ignores all exceptions.
     * Useful for operations where errors (including cancellations) can be safely ignored,
     * such as real-time color picker updates where rapid changes may cancel pending requests.
     *
     * @param <T> the type of the CompletableFuture result
     * @return a function that returns null for any exception
     */
    public static <T> Function<Throwable, T> ignoreAllExceptions() {
        return ex -> null;
    }
}
