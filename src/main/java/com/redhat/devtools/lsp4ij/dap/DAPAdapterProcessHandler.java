/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at https://www.eclipse.org/legal/epl-v20.html
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.ColoredProcessHandler;
import com.intellij.execution.process.ProcessOutputTypes;
import com.intellij.execution.process.ProcessTerminatedListener;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.concurrency.AppExecutorUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * The process of a debug adapter that LSP4IJ starts. IntelliJ destroys its process handler before it asks the debug
 * process to stop, so the destroy first waits, in the background, for the end of the DAP session:
 * <ul>
 * <li>A debug adapter which talks DAP over its stdio is then sent EOF on its stdin, and has a bounded time to exit
 * before its process tree is killed.</li>
 * <li>A debug adapter which talks DAP over a socket doesn't read its stdin, and would never see that EOF: as VS Code
 * does, it is ended as soon as its session ended.</li>
 * </ul>
 * An attach to a DAP server which LSP4IJ didn't start keeps its NopProcessHandler and never comes here.
 */
@ApiStatus.Internal
public final class DAPAdapterProcessHandler extends ColoredProcessHandler {
    private static final long CLOSE_MILLIS = 6000;
    private static final long EXIT_MILLIS = 10000;
    // The part of the bound of the stop which is left once the debug adapter had its time to answer the end request
    private static final int END_ANSWER_MARGIN_DIVISOR = 6;
    private final long closeMillis;
    private final long exitMillis;
    private final AtomicBoolean stopping = new AtomicBoolean();
    private final AtomicBoolean forced = new AtomicBoolean();
    private volatile Supplier<CompletableFuture<Void>> stopAction = () -> CompletableFuture.completedFuture(null);
    private volatile boolean socketTransport;
    // The forced termination at the end of both bounds, scheduled once by the first stop
    private ScheduledFuture<?> deadline;

    public DAPAdapterProcessHandler(@NotNull GeneralCommandLine commandLine) throws ExecutionException {
        this(commandLine, CLOSE_MILLIS, EXIT_MILLIS);
    }

    // Shorter bounds for process-level tests; production deadlines are not configurable through DAP input.
    DAPAdapterProcessHandler(@NotNull GeneralCommandLine commandLine, long closeMillis, long exitMillis)
            throws ExecutionException {
        super(commandLine);
        this.closeMillis = closeMillis;
        this.exitMillis = exitMillis;
    }

    /**
     * Sets what ends the DAP session before the process is ended: the stop of the debug process.
     */
    @ApiStatus.Internal
    public void setStopAction(@NotNull Supplier<CompletableFuture<Void>> action) {
        stopAction = action;
    }

    /**
     * Says that the debug adapter talks DAP over a socket, not over its stdio, so that its stop doesn't wait for it to
     * exit after EOF.
     */
    @ApiStatus.Internal
    public void setSocketTransport() {
        socketTransport = true;
    }

    /**
     * Returns how long the debug adapter has to answer the request which ends its session. It is shorter than the bound
     * of the stop, so that the stop ends with the answer, or with the error which says that it is missing, rather than
     * with its own timeout, and longer than a client waits for a debug adapter which LSP4IJ didn't start: the end of
     * this session is followed by EOF, or by the end of the process, which would cut the cleanup of the adapter off.
     */
    @ApiStatus.Internal
    public long getEndAnswerTimeoutMillis() {
        return closeMillis - closeMillis / END_ANSWER_MARGIN_DIVISOR;
    }

    /**
     * Schedules the forced termination of the adapter's process tree at the end of both bounds, once. The stop of the
     * debug process calls it as well, as when the adapter ended the session with a 'terminated' event: that stop may
     * block on the adapter's stdin before the session asks this handler to destroy the process.
     */
    @ApiStatus.Internal
    public synchronized @NotNull ScheduledFuture<?> startForcedTerminationDeadline() {
        if (deadline == null) {
            // A deadline of its own: the stop can block on the adapter's stdin, as behind a DAP request whose write
            // waits for an adapter that no longer reads its full pipe. Neither the stop action nor the stream may delay
            // it.
            deadline = AppExecutorUtil.getAppScheduledExecutorService().schedule(
                    () -> forceTermination(DAPBundle.message("dap.shutdown.force.deadline",
                            String.valueOf(closeMillis + exitMillis))),
                    closeMillis + exitMillis, TimeUnit.MILLISECONDS);
        }
        return deadline;
    }

    @Override
    protected void destroyProcessImpl() {
        if (!stopping.compareAndSet(false, true)) {
            return;
        }
        ScheduledFuture<?> deadline = startForcedTerminationDeadline();
        AppExecutorUtil.getAppExecutorService().execute(() -> {
            boolean closed = false;
            try {
                // No wait on the EDT. The action is idempotent, including calls made by a terminated event.
                stopAction.get().get(closeMillis, TimeUnit.MILLISECONDS);
                closed = true;
            } catch (Exception e) {
                Throwable failure = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null
                        ? e.getCause() : e;
                message(DAPBundle.message("dap.shutdown.failed", failure.toString()), true);
            }
            if (socketTransport) {
                // Its session has ended: end it as before, at once and without an error, as it has no EOF to wait for
                if (getProcess().isAlive() && !forced.get()) {
                    doDestroyProcess();
                }
                deadline.cancel(false);
                return;
            }
            // Closing only our adapter's input lets its own EOF cleanup finish. Do not kill its tree on a normal stop.
            try {
                getProcess().getOutputStream().close();
            } catch (IOException e) {
                if (getProcess().isAlive()) {
                    message(DAPBundle.message("dap.shutdown.stdin.failed", e.getMessage()), true);
                }
            }
            try {
                if (getProcess().waitFor(exitMillis, TimeUnit.MILLISECONDS)) {
                    deadline.cancel(false);
                    int exit = getProcess().exitValue();
                    if (forced.get()) {
                        // Its forced termination has been reported
                    } else if (exit != 0) {
                        message(DAPBundle.message("dap.shutdown.exit.nonzero",
                                ProcessTerminatedListener.stringifyExitCode(exit)), true);
                    } else if (closed) {
                        message(DAPBundle.message("dap.shutdown.exit.normal"), false);
                    }
                    return;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                message(DAPBundle.message("dap.shutdown.interrupted"), true);
            }
            forceTermination(DAPBundle.message("dap.shutdown.force", String.valueOf(exitMillis)));
        });
    }

    /**
     * Ends the debug adapter as a stop does: 'Disconnect' in the dialog which IntelliJ shows as it exits, or as the tab
     * of a running session is closed, detaches the process. The detach of the platform closes the streams at once, so
     * that no 'disconnect' reaches the debug adapter any more, and doesn't wait for its process, which nothing would
     * end if it didn't exit by itself.
     */
    @Override
    protected void detachProcessImpl() {
        destroyProcessImpl();
    }

    /**
     * Kills the adapter's process tree once, with the given message. Not through destroyProcessImpl() of
     * KillableProcessHandler, which flushes the adapter's stdin first, and would block on it as well.
     */
    private void forceTermination(@NotNull String text) {
        if (!getProcess().isAlive() || !forced.compareAndSet(false, true)) {
            return;
        }
        message(text, true);
        doDestroyProcess();
    }

    /**
     * Kills the process tree of the debug adapter, at the deadline of a stop or as the user kills it, but not a program
     * which the debug adapter attached to, which the operating system may show in that tree.
     */
    @Override
    protected void killProcessTree(@NotNull Process process) {
        if (SystemInfo.isUnix && process.isAlive()) {
            var tree = DAPAdapterProcessTree.of(process.toHandle());
            if (tree.hasAttachedProgram()) {
                tree.ownProcesses().forEach(ProcessHandle::destroyForcibly);
                return;
            }
        }
        super.killProcessTree(process);
    }

    private void message(String text, boolean error) {
        notifyTextAvailable(text + "\n", error ? ProcessOutputTypes.STDERR : ProcessOutputTypes.SYSTEM);
    }
}
