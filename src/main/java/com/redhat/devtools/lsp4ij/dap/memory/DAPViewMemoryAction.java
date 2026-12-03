/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.project.DumbAware;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPBreakOnValueChangeAction;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * "View Memory" in the context menu of a value in the Variables view, in Watches and in the Evaluate dialog: opens the
 * Memory view of the memory reference of the value, when the debug adapter gives one and reads memory (#2112).
 */
public class DAPViewMemoryAction extends AnAction implements DumbAware {

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabledAndVisible(getValue(e.getDataContext()) != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        var project = e.getProject();
        var value = getValue(e.getDataContext());
        if (project == null || value == null) {
            return;
        }
        String memoryReference = getMemoryReference(value);
        if (memoryReference != null) {
            DAPMemoryFile.open(project, value.getClient(), value.getName(), memoryReference, value.getExpression(),
                    value.getStackFrame());
        }
    }

    /**
     * Returns the selected DAP value when it has a memory reference and its debug adapter reads memory, and null
     * otherwise.
     *
     * @param dataContext the data context of the view.
     * @return the selected DAP value whose memory can be viewed, or null.
     */
    static @Nullable DAPValue getValue(@NotNull DataContext dataContext) {
        return DAPBreakOnValueChangeAction.getSelectedValue(dataContext) instanceof DAPValue value
                && getMemoryReference(value) != null
                && value.getClient().isSupportsReadMemoryRequest() ? value : null;
    }

    /**
     * Returns the memory reference of the given value, or null: the one of the variable that it shows, as a lazy
     * variable may give its memory reference only with its value, once the user asked for it.
     *
     * @param value the DAP value.
     * @return the memory reference of the value, or null.
     */
    static @Nullable String getMemoryReference(@NotNull DAPValue value) {
        return value.getShownVariable().getMemoryReference();
    }
}
