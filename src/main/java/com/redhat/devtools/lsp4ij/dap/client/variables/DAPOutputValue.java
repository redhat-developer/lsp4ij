/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client.variables;

import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XNamedValue;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueNode;
import com.intellij.xdebugger.frame.XValuePlace;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.VariablesArguments;
import org.eclipse.lsp4j.debug.VariablesResponse;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;

import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

/**
 * A value whose 'variablesReference' the debug adapter gives outside a stack frame: a value of the structured output of
 * a DAP 'output' event, as for an object that the program logged (#2168), or the result of a global evaluation, which
 * has no stack frame (see {@code DAPGlobalEvaluator}). It is read-only, and its children are asked for with the
 * 'variables' request, as those of a variable are, a page at a time for a large array. Its references are valid only in
 * the execution epoch of the output or the evaluation, as DAP says, until the program stops or resumes: then its
 * children are no longer asked for, as the debug adapter can have given the references to other values since.
 */
public class DAPOutputValue extends XNamedValue {

    private final @NotNull DAPClient client;
    private final @NotNull Variable variable;
    private final int epoch;
    // The error of a child asked for once the epoch has ended
    private final @NotNull String staleMessageKey;

    private DAPOutputValue(@NotNull DAPClient client, @NotNull Variable variable, int epoch,
                           @NotNull String staleMessageKey) {
        super(variable.getName() != null ? variable.getName() : "");
        this.client = client;
        this.variable = variable;
        this.epoch = epoch;
        this.staleMessageKey = staleMessageKey;
    }

    /**
     * Returns the value of the given structured output of a DAP session.
     *
     * @param client             the DAP session which sent the output.
     * @param output             the text of the output, which the value shows.
     * @param variablesReference the 'variablesReference' of the output.
     * @param epoch              the execution epoch in which the output arrived, whose end ends its references.
     * @return the value of the structured output.
     */
    public static @NotNull DAPOutputValue of(@NotNull DAPClient client, @NotNull String output, int variablesReference,
                                             int epoch) {
        var variable = new Variable();
        variable.setName("");
        variable.setValue(output);
        variable.setVariablesReference(variablesReference);
        return new DAPOutputValue(client, variable, epoch, "dap.output.value.stale");
    }

    /**
     * Returns the result of an 'evaluate' request without a stack frame, as the global evaluation of a running program
     * gets it. It is read-only, as it belongs to no frame in which it could be set, and its references are valid, as
     * those of an output, until the program stops or resumes.
     *
     * @param client     the DAP session which evaluated the expression.
     * @param expression the expression, which names the result.
     * @param response   the answer of the 'evaluate' request.
     * @param epoch      the execution epoch in which the expression was evaluated, whose end ends its references.
     * @return the result of the evaluation.
     */
    public static @NotNull DAPOutputValue ofEvaluation(@NotNull DAPClient client, @NotNull String expression,
                                                       @NotNull EvaluateResponse response, int epoch) {
        var variable = new Variable();
        variable.setName(expression);
        variable.setValue(response.getResult() != null ? response.getResult() : "");
        variable.setType(response.getType());
        variable.setPresentationHint(response.getPresentationHint());
        variable.setVariablesReference(response.getVariablesReference());
        variable.setNamedVariables(response.getNamedVariables());
        variable.setIndexedVariables(response.getIndexedVariables());
        variable.setMemoryReference(response.getMemoryReference());
        return new DAPOutputValue(client, variable, epoch, "dap.evaluation.global.value.stale");
    }

    /**
     * Returns the DAP variable which this value shows.
     *
     * @return the DAP variable which this value shows.
     */
    public @NotNull Variable getVariable() {
        return variable;
    }

    @Override
    public void computePresentation(@NotNull XValueNode node, @NotNull XValuePlace place) {
        var variableSupport = client.getServerDescriptor().getVariableSupport();
        node.setPresentation(variableSupport.getIcon(variable), variableSupport.getValuePresentation(variable),
                variable.getVariablesReference() > 0);
    }

    @Override
    public void computeChildren(@NotNull XCompositeNode node) {
        var server = client.getDebugProtocolServer();
        if (server == null || variable.getVariablesReference() <= 0) {
            node.addChildren(XValueChildrenList.EMPTY, true);
            return;
        }
        new DAPVariableChildren(args -> variables(server, args), variable, client.getValueFormat(),
                child -> new DAPOutputValue(client, child, epoch, staleMessageKey))
                .load(node);
    }

    /**
     * Sends the 'variables' request, off the EDT, if the execution epoch of the output is still the current one, and
     * otherwise fails, as an error of the debug adapter does, with the message that says that the program has run.
     */
    private @NotNull CompletableFuture<VariablesResponse> variables(@NotNull IDebugProtocolServer server,
                                                                    @NotNull VariablesArguments args) {
        // The request is written under the lock of the epoch, on the calling thread, as LSP4J writes it
        return CompletableFuture.supplyAsync(() -> client.sendInExecutionEpoch(epoch, () -> server.variables(args),
                        DAPBundle.message(staleMessageKey)), AppExecutorUtil.getAppExecutorService())
                .thenCompose(Function.identity());
    }
}
