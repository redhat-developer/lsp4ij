/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Restarts the program of a DAP debug session in the same session, with the 'restart' request of the DAP server
 * (#2108): the session, its tab and its console stay, without a new start of the DAP server. Shown only when the DAP
 * server supports 'restart', as its capabilities say now; IntelliJ's Rerun still runs the configuration again.
 */
public class DAPRestartSessionAction extends AnAction implements DumbAware {

    public static final @NotNull String ID = "DAP.RestartSession";

    /**
     * Returns the DAP debug process of the event's debug session, or of the project's current one, and null when it
     * is not a DAP debug session.
     */
    private static @Nullable DAPDebugProcess getDebugProcess(@NotNull AnActionEvent e) {
        XDebugSession session = e.getDataContext().getData(XDebugSession.DATA_KEY);
        if (session == null) {
            Project project = e.getProject();
            session = project != null ? XDebuggerManager.getInstance(project).getCurrentSession() : null;
        }
        return session != null && session.getDebugProcess() instanceof DAPDebugProcess dapDebugProcess ? dapDebugProcess : null;
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        DAPDebugProcess debugProcess = getDebugProcess(e);
        e.getPresentation().setEnabledAndVisible(debugProcess != null && debugProcess.isSupportsRestartRequest());
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        DAPDebugProcess debugProcess = getDebugProcess(e);
        if (debugProcess != null && debugProcess.isSupportsRestartRequest()) {
            // On the EDT, which can read the data context that resolving the configuration may need
            debugProcess.restart();
        }
    }
}
