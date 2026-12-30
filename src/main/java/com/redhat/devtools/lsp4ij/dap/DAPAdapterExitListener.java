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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.process.BaseProcessHandler;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.openapi.util.Key;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Watches the process of a debug adapter, so that a debug adapter which ends by itself before it could start a debug
 * session, as vscode-js-debug when its {@code node} starts but fails, is reported with its exit code and the end of its
 * error output (#2481): whether the process ended by itself, and not because it was asked to end, as the Stop button
 * of the debug session asks, and the last lines that it wrote to its error output.
 */
final class DAPAdapterExitListener implements ProcessListener {

    /**
     * How many lines of the end of the error output are kept.
     */
    static final int MAX_LINES = 10;
    // Keeps the error output short enough for a message, whatever the debug adapter writes
    private static final int MAX_CHARS = 4000;

    private final @NotNull ProcessHandler processHandler;
    // The end of the error output, guarded by this
    private final StringBuilder errorOutput = new StringBuilder();
    private volatile boolean askedToEnd;

    private DAPAdapterExitListener(@NotNull ProcessHandler processHandler) {
        this.processHandler = processHandler;
    }

    /**
     * Watches the given process of a debug adapter, from before the debug session tells its process handler that it
     * has started ({@code startNotify}), from when its output is read, so that none of its output is missed.
     *
     * @param processHandler the process handler of the debug adapter.
     * @return the listener.
     */
    static @NotNull DAPAdapterExitListener attach(@NotNull ProcessHandler processHandler) {
        var listener = new DAPAdapterExitListener(processHandler);
        processHandler.addProcessListener(listener);
        return listener;
    }

    @Override
    @SuppressWarnings("rawtypes") // The parameter of the ProcessListener of IntelliJ is raw
    public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
        if (!ProcessOutputType.isStderr(outputType)) {
            return;
        }
        synchronized (this) {
            errorOutput.append(event.getText());
            if (errorOutput.length() > MAX_CHARS) {
                errorOutput.delete(0, errorOutput.length() - MAX_CHARS);
            }
        }
    }

    @Override
    public void processWillTerminate(@NotNull ProcessEvent event, boolean willBeDestroyed) {
        // Asked to end while it still runs, as the Stop button of the debug session asks. A process which ends by
        // itself has ended when it is told that it will terminate
        if (processHandler instanceof BaseProcessHandler<?> handler && handler.getProcess().isAlive()) {
            askedToEnd = true;
        }
    }

    /**
     * Returns true if something asked the process of the debug adapter to end while it ran, as the Stop button of the
     * debug session does.
     *
     * @return true if the process was asked to end, and false otherwise.
     */
    boolean isAskedToEnd() {
        return askedToEnd;
    }

    /**
     * Returns true if the process of the debug adapter has ended by itself: it has ended, and nothing asked it to end.
     * Only a process of a debug adapter which LSP4IJ started can end by itself: a debug adapter which runs on its own,
     * to which an attach connects, has no process of LSP4IJ.
     *
     * @return true if the process of the debug adapter has ended by itself, and false otherwise.
     */
    boolean hasEndedByItself() {
        return processHandler instanceof BaseProcessHandler<?>
                && processHandler.isProcessTerminated()
                && !askedToEnd;
    }

    /**
     * Returns the last lines that the debug adapter wrote to its error output, without blank lines.
     *
     * @return the last lines of the error output, or an empty text if there is none.
     */
    synchronized @NotNull String getErrorOutputEnd() {
        List<String> lines = errorOutput.toString().lines()
                .filter(line -> !line.isBlank())
                .toList();
        return String.join("\n", lines.subList(Math.max(0, lines.size() - MAX_LINES), lines.size()));
    }
}
