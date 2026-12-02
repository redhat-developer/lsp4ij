/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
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
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.TextRange;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XSourcePosition;
import com.intellij.xdebugger.evaluation.ExpressionInfo;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XValueCallback;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.debug.EvaluateArgumentsContext;
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.VariablePresentationHint;
import org.eclipse.lsp4j.debug.VariablePresentationHintAttributes;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.concurrency.Obsolescent;
import org.jetbrains.concurrency.Promise;
import org.jetbrains.concurrency.Promises;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Debug Adapter Protocol (DAP) debugger evaluator.
 */
public class DAPDebuggerEvaluator extends XDebuggerEvaluator {

    private static final String ORIGIN_INTERFACE_NAME = "com.intellij.xdebugger.impl.ui.tree.nodes.XEvaluationCallbackWithOrigin";
    private static volatile boolean reflectionUnsupported = false;
    private static volatile Method getOriginMethod;
    private static volatile Class<?> originInterface;

    // How often an evaluation checks whether IntelliJ says that its callback is obsolete (#2438)
    private static final long OBSOLESCENCE_CHECK_MILLIS = 200;

    private final @NotNull DAPStackFrame stackFrame;

    public DAPDebuggerEvaluator(@NotNull DAPStackFrame stackFrame) {
        this.stackFrame = stackFrame;
    }

    private static @NotNull String getEvaluationContext(@NotNull XEvaluationCallback callback) {
        // As XEvaluationCallbackWithOrigin is not available on old IntelliJ version  (<=2023.3) and i snot available with >=2025.3, we need to use Java reflection.
        if (reflectionUnsupported) {
            return EvaluateArgumentsContext.WATCH;
        }

        try {
            // Initialisation lazy
            if (originInterface == null || getOriginMethod == null) {
                synchronized (DAPDebuggerEvaluator.class) {
                    if (originInterface == null || getOriginMethod == null) {
                        originInterface = Class.forName(ORIGIN_INTERFACE_NAME);
                        getOriginMethod = originInterface.getMethod("getOrigin");
                    }
                }
            }

            if (originInterface.isInstance(callback)) {
                Object origin = getOriginMethod.invoke(callback);
                if (origin != null) {
                    String originName = origin.toString();
                    return switch (originName) {
                        case "INLINE", "CONSOLE",
                             "DIALOG" -> //  XEvaluationOrigin.INLINE, XEvaluationOrigin.CONSOLE, XEvaluationOrigin.DIALOG
                                EvaluateArgumentsContext.REPL;
                        case "EDITOR" -> // XEvaluationOrigin.EDITOR
                                EvaluateArgumentsContext.HOVER;
                        default -> EvaluateArgumentsContext.WATCH;
                    };
                }
            }
        } catch (ClassNotFoundException e) {
            reflectionUnsupported = true;
        } catch (Exception e) {
            // Do nothing
        }

        return EvaluateArgumentsContext.WATCH;
    }

    public static void errorOccurred(@NotNull Throwable error,
                                     @NotNull XValueCallback callback) {
        if (error instanceof CompletionException && error.getCause() != null) {
            error = error.getCause();
        }
        if (error instanceof CancellationException) {
            callback.errorOccurred(DAPBundle.message("dap.evaluation.cancelled"));
            return;
        }
        String errorMessage = getErrorMessage(error);
        callback.errorOccurred(errorMessage);
    }

    private static String getErrorMessage(@NotNull Throwable error) {
        if (error instanceof ResponseErrorException responseErrorException) {
            if (responseErrorException.getResponseError() != null) {
                String message = responseErrorException.getResponseError().getMessage();
                if (StringUtils.isNotBlank(message)) {
                    return message;
                }
            }
        }
        return error.getMessage();
    }

    @Override
    public void evaluate(@NotNull String expression,
                         @NotNull XEvaluationCallback callback,
                         @Nullable XSourcePosition expressionPosition) {
        DAPClient client = stackFrame.getClient();
        String context = getEvaluationContext(callback);
        int frameId = stackFrame.getFrameId();
        var evaluation = client.evaluate(expression, frameId, context);
        cancelWhenAbandoned(evaluation, callback);
        evaluation
                .thenAccept(evaluateResponse -> {
                    Variable variable = new Variable();
                    // DAPValue which extends XNamedValue requires a non-null name, and "Set Value..." assigns to
                    // the expression with 'setExpression'
                    variable.setName(expression);
                    variable.setValue(evaluateResponse.getResult());
                    variable.setType(evaluateResponse.getType());
                    // "Jump to Value Source" opens the location of the value, as for a variable
                    variable.setValueLocationReference(evaluateResponse.getValueLocationReference());
                    // "View Memory" opens the memory of the value, as for a variable (#2112)
                    variable.setMemoryReference(evaluateResponse.getMemoryReference());
                    variable.setVariablesReference(evaluateResponse.getVariablesReference());
                    variable.setNamedVariables(evaluateResponse.getNamedVariables());
                    variable.setIndexedVariables(evaluateResponse.getIndexedVariables());
                    variable.setPresentationHint(getResultPresentationHint(evaluateResponse.getPresentationHint()));
                    callback.evaluated(new DAPValue(stackFrame, variable, null));
                }).exceptionally(error -> {
                    errorOccurred(error, callback);
                    return null;
                });
    }

    /**
     * Cancels the given evaluation once its result is abandoned (#2438): when the session resumes, steps or stops, as
     * the result is that of the stop where it was asked, and when IntelliJ says that its callback is obsolete, for a
     * callback which can say so (IJPL-260358). Cancelling the request sends the DAP 'cancel' request to a debug adapter
     * which supports it, which stops evaluating, as VS Code has it do; the code of an expression that loops doesn't
     * then keep running, holding the stopped thread.
     *
     * @param evaluation the 'evaluate' request.
     * @param callback   the callback of the evaluation.
     */
    private void cancelWhenAbandoned(@NotNull CompletableFuture<?> evaluation, @NotNull XEvaluationCallback callback) {
        var session = stackFrame.getClient().getSession();
        if (evaluation.isDone() || session == null) {
            return;
        }
        Disposable listening = Disposer.newDisposable("DAP evaluation");
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionResumed() {
                evaluation.cancel(true);
            }

            @Override
            public void sessionStopped() {
                evaluation.cancel(true);
            }
        }, listening);
        ScheduledFuture<?> obsolescence = callback instanceof Obsolescent obsolescent
                ? AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay(() -> {
                    if (obsolescent.isObsolete()) {
                        evaluation.cancel(true);
                    }
                }, OBSOLESCENCE_CHECK_MILLIS, OBSOLESCENCE_CHECK_MILLIS, TimeUnit.MILLISECONDS)
                : null;
        evaluation.whenComplete((result, error) -> {
            Disposer.dispose(listening);
            if (obsolescence != null) {
                obsolescence.cancel(false);
            }
        });
    }

    /**
     * Returns the presentation hint of an Evaluate result, from the one of the 'evaluate' response: "Set Value..." is
     * offered for neither a result which the DAP server marks read-only nor a lazy one, as VS Code sets neither.
     * A lazy result is shown without its 'lazy' flag, as it was before: with its placeholder value and the one
     * variable which gives its value, and which can be set.
     *
     * @param hint the presentation hint of the 'evaluate' response.
     * @return the presentation hint of the Evaluate result.
     */
    static @Nullable VariablePresentationHint getResultPresentationHint(@Nullable VariablePresentationHint hint) {
        if (hint == null || !Boolean.TRUE.equals(hint.getLazy())) {
            return hint;
        }
        var result = new VariablePresentationHint();
        result.setKind(hint.getKind());
        result.setVisibility(hint.getVisibility());
        var attributes = hint.getAttributes() != null ? Arrays.stream(hint.getAttributes()) : Stream.<String>empty();
        result.setAttributes(Stream.concat(attributes, Stream.of(VariablePresentationHintAttributes.READ_ONLY))
                .distinct()
                .toArray(String[]::new));
        return result;
    }

    @Override
    public @NotNull Promise<ExpressionInfo> getExpressionInfoAtOffsetAsync(
            @NotNull Project project,
            @NotNull Document document,
            int offset,
            boolean sideEffectsAllowed
    ) {
        var client = stackFrame.getClient();
        if (!client.isSupportsEvaluateForHovers()) {
            // DAP server doesn't support evaluate for hovers
            return Promises.resolvedPromise(null);
        }
        return ReadAction.nonBlocking(() -> {

                    var file = LSPIJUtils.getFile(document, project);
                    if (file == null || !client.getServerDescriptor().isDebuggableFile(file, project)) {
                        // The current document which is hovered is not managed by the DAP server from the current stack frame
                        return null;
                    }

                    var variableSupport = client.getServerDescriptor().getVariableSupport();
                    return variableSupport.getExpressionInfo(project, file, document, offset, sideEffectsAllowed);
                })
                .withDocumentsCommitted(project)
                .submit(AppExecutorUtil.getAppExecutorService());
    }
}
