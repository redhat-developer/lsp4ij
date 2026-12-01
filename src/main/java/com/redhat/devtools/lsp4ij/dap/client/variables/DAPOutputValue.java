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
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import org.eclipse.lsp4j.debug.Variable;
import org.jetbrains.annotations.NotNull;

/**
 * A value of the structured output of a DAP 'output' event, whose 'variablesReference' the debug adapter gives, as for
 * an object that the program logged (#2168). It is read-only, and its children are asked for with the 'variables'
 * request, as those of a variable are, a page at a time for a large array.
 */
public class DAPOutputValue extends XNamedValue {

    private final @NotNull DAPClient client;
    private final @NotNull Variable variable;

    private DAPOutputValue(@NotNull DAPClient client, @NotNull Variable variable) {
        super(variable.getName() != null ? variable.getName() : "");
        this.client = client;
        this.variable = variable;
    }

    /**
     * Returns the value of the given structured output of a DAP session.
     *
     * @param client             the DAP session which sent the output.
     * @param output             the text of the output, which the value shows.
     * @param variablesReference the 'variablesReference' of the output.
     * @return the value of the structured output.
     */
    public static @NotNull DAPOutputValue of(@NotNull DAPClient client, @NotNull String output, int variablesReference) {
        var variable = new Variable();
        variable.setName("");
        variable.setValue(output);
        variable.setVariablesReference(variablesReference);
        return new DAPOutputValue(client, variable);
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
        new DAPVariableChildren(server, variable, client.getValueFormat(), child -> new DAPOutputValue(client, child))
                .load(node);
    }
}
