/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.evaluation;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.evaluation.ExpressionInfo;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPOutputValue;
import org.eclipse.lsp4j.debug.EvaluateArgumentsContext;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.concurrency.Obsolescent;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Evaluates an expression in the global scope of a DAP session whose program runs, with an 'evaluate' request without
 * 'frameId', as DAP defines it: "If no frameId is given, the expression is evaluated in the global scope".
 * <p>
 * IntelliJ's Evaluate Expression asks the debug process for its evaluator; while the program runs, there is no stack
 * frame whose evaluator it could use, and {@link DAPDebugProcess#getEvaluator()} gives
 * this one. An evaluation is only ever one the user asked for: this evaluator gives no expression for a hover, and no
 * evaluation is repeated, as an expression may change the program.
 * <p>
 * Whether a debug adapter evaluates while the program runs is up to it: DAP has no capability that says so. A debug
 * adapter which can't refuses with an error response, with the raw message {@code notStopped} or another one, which is
 * shown as {@link DAPDebuggerEvaluator#errorOccurred} shows the errors of every evaluation. The evaluation is not
 * retried at the next stop, and the program is neither paused nor resumed for it.
 * <p>
 * The evaluation ends once, with the first of:
 * <ul>
 *     <li>the answer of the debug adapter: its result, or its error;</li>
 *     <li>the timeout, if the debug adapter has not answered by then: whether the expression ran, and its result, are
 *     then unknown;</li>
 *     <li>the end of the debug session;</li>
 *     <li>the end of its DAP session before its request is sent, as a child session which terminates while the debug
 *     session goes on: the request is then never sent;</li>
 *     <li>its callback saying that it is obsolete, for a callback which implements {@link Obsolescent}, as
 *     {@link DAPDebuggerEvaluator} checks it too. The callback of the Evaluate dialog doesn't implement it in IntelliJ
 *     2025.3: closing the dialog doesn't end the evaluation, which ends with one of the others.</li>
 * </ul>
 * An answer which comes after that is dropped. When the evaluation ends without its answer, the 'evaluate' request is
 * cancelled with the 'cancel' request, if the debug adapter supports it: that is a request to stop evaluating, which the
 * debug adapter may not honor, and the evaluation never waits for its answer.
 */
@ApiStatus.Internal
public class DAPGlobalEvaluator extends XDebuggerEvaluator {

    private static final Logger LOGGER = LoggerFactory.getLogger(DAPGlobalEvaluator.class);

    /**
     * How long an evaluation waits for the answer of the debug adapter. DAP sets no timeout, and VS Code waits as long
     * as it takes: this one is LSP4IJ's choice, long enough for an expression which really takes long to run, such as
     * one which reads a file or waits for the network, and short enough that an evaluation which the debug adapter
     * never answers, as one which it queues until the program stops, doesn't look as if it was still running.
     */
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    // How often an evaluation checks whether IntelliJ says that its callback is obsolete, as DAPDebuggerEvaluator does
    private static final long OBSOLESCENCE_CHECK_MILLIS = 200;

    private final @NotNull XDebugSession session;
    private final @NotNull Supplier<@Nullable DAPClient> rootClient;
    // Which only a test changes
    private volatile @NotNull Duration timeout = DEFAULT_TIMEOUT;

    /**
     * @param session    the debug session whose program is evaluated in.
     * @param rootClient gives the client of the DAP session which the debug session started, or null while there is
     *                   none.
     */
    public DAPGlobalEvaluator(@NotNull XDebugSession session, @NotNull Supplier<@Nullable DAPClient> rootClient) {
        this.session = session;
        this.rootClient = rootClient;
    }

    @Override
    public void evaluate(@NotNull String expression,
                         @NotNull XEvaluationCallback callback,
                         @Nullable XSourcePosition expressionPosition) {
        if (session.isStopped()) {
            callback.errorOccurred(DAPBundle.message("dap.evaluation.global.error.sessionEnded"));
            return;
        }
        Target target = getTarget(rootClient.get());
        if (target.client() == null) {
            callback.errorOccurred(target.error());
            return;
        }
        DAPClient client = target.client();
        // The references of the result are valid until the program stops or resumes
        int epoch = client.getExecutionEpoch();
        CompletableFuture<EvaluateResponse> request = client.evaluateInLiveSession(expression,
                EvaluateArgumentsContext.REPL);
        new Evaluation(client, expression, request, callback, epoch).start();
    }

    /**
     * The DAP session which a global evaluation is sent to, or the error which says why there is none.
     */
    public record Target(@Nullable DAPClient client, @NotNull String error) {
    }

    /**
     * Returns the DAP session of the given tree of DAP sessions to evaluate in: its only connected topmost live session
     * below the root ({@link DAPClient#getTopmostLiveClients()}), or the root without one. Without any, or with several,
     * which one the user means is unknown, and the evaluation is not sent.
     *
     * @param root the client of the DAP session which the debug session started, or null while there is none.
     * @return the DAP session to evaluate in, or the error which says why there is none.
     */
    public static @NotNull Target getTarget(@Nullable DAPClient root) {
        if (root == null) {
            return new Target(null, DAPBundle.message("dap.evaluation.global.error.notConnected"));
        }
        List<DAPClient> connected = root.getTopmostLiveClients().stream()
                .filter(client -> client.getDebugProtocolServer() != null && !client.isConnectionClosed())
                .toList();
        if (connected.size() == 1) {
            return new Target(connected.get(0), "");
        }
        if (connected.isEmpty()) {
            return new Target(null, DAPBundle.message("dap.evaluation.global.error.notConnected"));
        }
        return new Target(null, DAPBundle.message("dap.evaluation.global.error.ambiguous", connected.size()));
    }

    /**
     * Gives no expression at an offset of an editor, so that IntelliJ never evaluates one for a hover while the program
     * runs: a global evaluation is only one which the user asks for.
     */
    @Override
    public @NotNull Promise<ExpressionInfo> getExpressionInfoAtOffsetAsync(@NotNull Project project,
                                                                          @NotNull Document document,
                                                                          int offset,
                                                                          boolean sideEffectsAllowed) {
        return Promises.resolvedPromise(null);
    }

    /**
     * Sets how long an evaluation waits for the answer of the debug adapter, for a test.
     */
    @ApiStatus.Internal
    public void setTimeout(@NotNull Duration timeout) {
        this.timeout = timeout;
    }

    /**
     * Returns how long an evaluation waits for the answer of the debug adapter.
     */
    public @NotNull Duration getTimeout() {
        return timeout;
    }

    /**
     * Returns the client of the root of the tree of DAP sessions which the evaluations go to, for a test.
     */
    @TestOnly
    public @Nullable DAPClient getRootClient() {
        return rootClient.get();
    }

    /**
     * An evaluation that is sent, which ends once, as {@link DAPGlobalEvaluator} says.
     */
    private class Evaluation {

        private final @NotNull DAPClient client;
        private final @NotNull String expression;
        private final @NotNull CompletableFuture<EvaluateResponse> request;
        private final @NotNull XEvaluationCallback callback;
        private final int epoch;
        private final AtomicBoolean ended = new AtomicBoolean();
        private final Disposable listening = Disposer.newDisposable("DAP global evaluation");
        private volatile @Nullable ScheduledFuture<?> timeoutTask;
        private volatile @Nullable ScheduledFuture<?> obsolescenceTask;

        Evaluation(@NotNull DAPClient client,
                   @NotNull String expression,
                   @NotNull CompletableFuture<EvaluateResponse> request,
                   @NotNull XEvaluationCallback callback,
                   int epoch) {
            this.client = client;
            this.expression = expression;
            this.request = request;
            this.callback = callback;
            this.epoch = epoch;
        }

        void start() {
            session.addSessionListener(new XDebugSessionListener() {
                @Override
                public void sessionStopped() {
                    endWithoutAnswer(DAPBundle.message("dap.evaluation.global.error.sessionEnded"));
                }
            }, listening);
            var scheduler = AppExecutorUtil.getAppScheduledExecutorService();
            long timeoutMillis = timeout.toMillis();
            timeoutTask = scheduler.schedule(() -> endWithoutAnswer(DAPBundle.message("dap.evaluation.global.error.timeout",
                    formatSeconds(timeoutMillis))), timeoutMillis, TimeUnit.MILLISECONDS);
            if (callback instanceof Obsolescent obsolescent) {
                obsolescenceTask = scheduler.scheduleWithFixedDelay(() -> {
                    if (obsolescent.isObsolete()) {
                        endWithoutAnswer(DAPBundle.message("dap.evaluation.cancelled"));
                    }
                }, OBSOLESCENCE_CHECK_MILLIS, OBSOLESCENCE_CHECK_MILLIS, TimeUnit.MILLISECONDS);
            }
            if (ended.get()) {
                // The session stopped after its listener was added, and the evaluation ended before its tasks were set
                cancel(timeoutTask);
                cancel(obsolescenceTask);
            }
            request.whenComplete(this::answered);
            if (session.isStopped()) {
                // The session stopped before its listener was added
                endWithoutAnswer(DAPBundle.message("dap.evaluation.global.error.sessionEnded"));
            }
        }

        private void answered(@Nullable EvaluateResponse response, @Nullable Throwable error) {
            boolean shown = end(() -> {
                if (error != null) {
                    LOGGER.debug("The global evaluation of '{}' failed", expression, error);
                    DAPDebuggerEvaluator.errorOccurred(error, callback);
                } else if (response == null) {
                    // DAPClient.evaluate answers null when it is not connected
                    callback.errorOccurred(DAPBundle.message("dap.evaluation.global.error.notConnected"));
                } else {
                    callback.evaluated(DAPOutputValue.ofEvaluation(client, expression, response, epoch));
                }
            });
            if (!shown && !(error instanceof CancellationException)) {
                // A request which this evaluation cancelled itself, once it ended, brings no late answer
                LOGGER.info("The answer of the debug adapter to the global evaluation of '{}' came after the evaluation ended: it is dropped",
                        expression);
            }
        }

        /**
         * Ends the evaluation without the answer of the debug adapter, with the given error, and cancels its request
         * before the caller is told: a request which waits behind another one of the client (#2646) is then never sent,
         * also while the caller is told, as an expression such as {@code counter++} would change the program after the
         * evaluation ended. The 'cancel' request of one which was sent goes to the debug adapter only if it supports
         * it, which DAPClientLauncher checks.
         */
        private void endWithoutAnswer(@NotNull String error) {
            end(() -> {
                // Best effort for a request which was sent: the debug adapter may still evaluate, and its answer is dropped
                request.cancel(true);
                callback.errorOccurred(error);
            });
        }

        /**
         * Ends the evaluation with the given result, unless it has ended already.
         *
         * @return true if the evaluation ended with the given result, and false if it had ended before.
         */
        private boolean end(@NotNull Runnable result) {
            if (!ended.compareAndSet(false, true)) {
                return false;
            }
            Disposer.dispose(listening);
            cancel(timeoutTask);
            cancel(obsolescenceTask);
            result.run();
            return true;
        }

        private static void cancel(@Nullable ScheduledFuture<?> task) {
            if (task != null) {
                task.cancel(false);
            }
        }
    }

    private static @NotNull String formatSeconds(long millis) {
        return millis % 1000 == 0 ? String.valueOf(millis / 1000) : String.valueOf(millis / 1000.0);
    }
}
