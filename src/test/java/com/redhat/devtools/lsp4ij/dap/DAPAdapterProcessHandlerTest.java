/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at https://www.eclipse.org/legal/epl-v20.html
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessListener;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.Key;
import com.intellij.testFramework.HeavyPlatformTestCase;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Assertions;

/**
 * Real child processes: no mocked ProcessHandler can prove that Stop did not kill a pending protocol reply.
 */
public class DAPAdapterProcessHandlerTest extends HeavyPlatformTestCase {
    private Path temp;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        temp = Path.of(getTempDir().createDir().toString());
    }

    public void testStopFromEDTWaitsForReplyThenEOFAndNormalExit() throws Exception {
        runCooperative("normal", false);
    }

    public void testRepeatedAndConcurrentStopOnlyRequestsOneClose() throws Exception {
        runCooperative("normal", true);
    }

    public void testCleanupAfterEOFCanFinishBeforeTheExitDeadline() throws Exception {
        runCooperative("delayed", false);
    }

    private void runCooperative(String mode, boolean repeated) throws Exception {
        Path trace = temp.resolve("trace");
        var response = new CompletableFuture<Void>();
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(trace, mode, 3000, 3000, ready, response, output);
        var calls = new AtomicInteger();
        var mayClose = new CompletableFuture<Void>();
        h.setStopAction(() -> {
            calls.incrementAndGet();
            try {
                h.getProcess().getOutputStream().write("disconnect\n".getBytes());
                h.getProcess().getOutputStream().flush();
            } catch (Exception e) {
                response.completeExceptionally(e);
            }
            return response.thenCompose(ignored -> mayClose);
        });
        try {
            ready.get(10, TimeUnit.SECONDS);
            Assertions.assertTrue(SwingUtilities.isEventDispatchThread());
            h.destroyProcess();
            Assertions.assertFalse(h.isProcessTerminated(), "EDT returned while the adapter still owes its delayed response");
            if (repeated) {
                // destroyProcess() calls destroyProcessImpl() only once: the handler's own guard is what a direct call
                // checks, as made by the debug process's own stop and by a terminated event at once
                CompletableFuture.allOf(CompletableFuture.runAsync(h::destroyProcessImpl),
                        CompletableFuture.runAsync(h::destroyProcessImpl)).get(5, TimeUnit.SECONDS);
            }
            mayClose.complete(null);
            Assertions.assertTrue(h.waitFor(10000), output.toString());
            Assertions.assertEquals(0, h.getExitCode());
            Assertions.assertEquals(1, calls.get());
            Assertions.assertEquals(List.of("ready", "disconnect", "response", "eof", "exit"), Files.readAllLines(trace));
            Assertions.assertFalse(output.toString().contains("forcing termination"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testSilentAdapterTimesOutAndForceKillIsExplicit() throws Exception {
        Path trace = temp.resolve("trace");
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(trace, "stubborn", 150, 150, ready, new CompletableFuture<>(), output);
        h.setStopAction(CompletableFuture::new);
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.destroyProcess();
            Assertions.assertTrue(h.waitFor(10000), output.toString());
            Assertions.assertNotEquals(0, h.getExitCode());
            Assertions.assertTrue(output.toString().contains("DAP shutdown did not complete successfully"), output.toString());
            Assertions.assertTrue(output.toString().contains("forcing termination"), output.toString());
            Assertions.assertFalse(output.toString().contains("exited normally"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testARefusedShutdownShowsTheMessageOfTheAdapterForTheUser() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(temp.resolve("trace"), "stubborn", 150, 150, ready, new CompletableFuture<>(), output);
        var body = Map.of("error", Map.of("id", 1.0, "format", "The program can't be ended"));
        h.setStopAction(() -> CompletableFuture.failedFuture(new ResponseErrorException(
                new ResponseError(ResponseErrorCode.UnknownErrorCode, "end_failed", body))));
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.destroyProcess();
            Assertions.assertTrue(h.waitFor(10000), output.toString());
            Assertions.assertTrue(output.toString().contains(
                    "DAP shutdown did not complete successfully: The program can't be ended"), output.toString());
            Assertions.assertFalse(output.toString().contains("end_failed"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testADetachedSilentAdapterIsForceKilledRatherThanLeftBehind() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(temp.resolve("trace"), "stubborn", 150, 150, ready, new CompletableFuture<>(), output);
        h.setStopAction(CompletableFuture::new);
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.detachProcess();
            Assertions.assertTrue(h.waitFor(10000), output.toString());
            Assertions.assertFalse(h.getProcess().isAlive(), output.toString());
            Assertions.assertTrue(output.toString().contains("forcing termination"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testAWriteBlockedOnAFullStdinPipeDoesNotPreventTheForcedTermination() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        // The adapter never reads its stdin, so that its pipe fills, and a write of the DAP client blocks in the stream
        var h = handler(temp.resolve("trace"), "stubborn", 150, 150, ready, new CompletableFuture<>(), output);
        h.setStopAction(CompletableFuture::new);
        // One write of more than a pipe holds: it can't end before the adapter reads, and holds the stream's lock
        var writer = new Thread(() -> {
            try {
                h.getProcess().getOutputStream().write(new byte[4 * 1024 * 1024]);
            } catch (Exception e) {
                // The pipe breaks once the adapter is killed
            }
        }, "blocked DAP writer");
        writer.setDaemon(true);
        try {
            ready.get(10, TimeUnit.SECONDS);
            writer.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (!isWritingToTheProcess(writer)) {
                Assertions.assertTrue(writer.isAlive() && System.nanoTime() < deadline,
                        "the write must block in the stream of the adapter's stdin");
                Thread.sleep(10);
            }
            h.destroyProcess();
            Assertions.assertTrue(h.waitFor(10000), output.toString());
            Assertions.assertTrue(output.toString().contains("forcing termination"), output.toString());
            writer.join(10000);
            Assertions.assertFalse(writer.isAlive(), "the blocked write ends with the adapter");
        } finally {
            reap(h);
        }
    }

    public void testASocketAdapterIsEndedOnceItsSessionEndedWithoutWaitingForAnEOF() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        // It never reads its stdin, and would wait the whole exit bound for an EOF
        var h = handler(temp.resolve("trace"), "stubborn", 3000, 10000, ready, new CompletableFuture<>(), output);
        h.setSocketTransport();
        h.setStopAction(() -> CompletableFuture.completedFuture(null));
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.destroyProcess();
            Assertions.assertTrue(h.waitFor(5000), output.toString());
            Assertions.assertFalse(output.toString().contains("forcing termination"), output.toString());
            Assertions.assertFalse(output.toString().contains("DAP shutdown"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testTheDeadlineOfAStopOfTheDebugProcessEndsTheAdapterWithoutADestroyOfItsProcess() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        // As the stop after a 'terminated' event, which may block on the adapter's stdin before the session asks the
        // handler to destroy the process
        var h = handler(temp.resolve("trace"), "stubborn", 500, 500, ready, new CompletableFuture<>(), output);
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.startForcedTerminationDeadline();
            h.startForcedTerminationDeadline();
            Assertions.assertTrue(h.waitFor(5000), output.toString());
            Assertions.assertTrue(output.toString().contains("did not end within 1000 ms after the stop"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testFailedCloseStillDeliversEOFButDoesNotClaimSuccess() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(temp.resolve("trace"), "eof", 1000, 2000, ready, new CompletableFuture<>(), output);
        h.setStopAction(() -> CompletableFuture.failedFuture(new IllegalStateException("close rejected")));
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.destroyProcess();
            Assertions.assertTrue(h.waitFor(10000));
            Assertions.assertEquals(0, h.getExitCode());
            Assertions.assertTrue(output.toString().contains("close rejected"), output.toString());
            Assertions.assertFalse(output.toString().contains("exited normally"), output.toString());
        } finally {
            reap(h);
        }
    }

    public void testStopBeforeClientBindingClosesOwnedInput() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(temp.resolve("trace"), "eof", 1000, 2000, ready, new CompletableFuture<>(), output);
        try {
            ready.get(10, TimeUnit.SECONDS);
            h.destroyProcess();
            Assertions.assertTrue(h.waitFor(10000));
            Assertions.assertEquals(0, h.getExitCode());
        } finally {
            reap(h);
        }
    }

    public void testAlreadyExitedProcessDoesNotSendAnotherClose() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var h = handler(temp.resolve("trace"), "exit", 1000, 1000, ready, new CompletableFuture<>(), output);
        var calls = new AtomicInteger();
        h.setStopAction(() -> {
            calls.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        });
        try {
            Assertions.assertTrue(h.waitFor(10000));
            h.destroyProcess();
            Assertions.assertEquals(0, calls.get());
            Assertions.assertEquals(0, h.getExitCode());
        } finally {
            reap(h);
        }
    }

    public void testThrowingStopActionStillClosesOwnedInput() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var handler = handler(temp.resolve("trace"), "eof", 1000, 2000, ready, new CompletableFuture<>(), output);
        handler.setStopAction(() -> {
            throw new IllegalStateException("stop action failed");
        });
        try {
            ready.get(10, TimeUnit.SECONDS);
            handler.destroyProcess();
            Assertions.assertTrue(handler.waitFor(10000));
            Assertions.assertEquals(0, handler.getExitCode());
            Assertions.assertTrue(output.toString().contains("stop action failed"));
            Assertions.assertFalse(output.toString().contains("exited normally"));
        } finally {
            reap(handler);
        }
    }

    public void testCancelledStopActionStillClosesOwnedInput() throws Exception {
        var ready = new CompletableFuture<Void>();
        StringBuffer output = new StringBuffer();
        var handler = handler(temp.resolve("trace"), "eof", 1000, 2000, ready, new CompletableFuture<>(), output);
        var cancelled = new CompletableFuture<Void>();
        cancelled.cancel(false);
        handler.setStopAction(() -> cancelled);
        try {
            ready.get(10, TimeUnit.SECONDS);
            handler.destroyProcess();
            Assertions.assertTrue(handler.waitFor(10000));
            Assertions.assertEquals(0, handler.getExitCode());
            Assertions.assertTrue(output.toString().contains(
                    "DAP shutdown did not complete successfully: The request was cancelled"), output.toString());
            Assertions.assertFalse(output.toString().contains("exited normally"));
        } finally {
            reap(handler);
        }
    }

    private DAPAdapterProcessHandler handler(Path trace, String mode, long close, long exit, CompletableFuture<Void> ready,
                                             CompletableFuture<Void> response, StringBuffer output) throws Exception {
        var command = new GeneralCommandLine(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                PathManager.getJarPathForClass(Adapter.class), Adapter.class.getName(), trace.toString(), mode);
        var h = new DAPAdapterProcessHandler(command, close, exit);
        h.addProcessListener(new ProcessListener() {
            @Override
            @SuppressWarnings("rawtypes") // The parameter of the ProcessListener of IntelliJ is raw
            public void onTextAvailable(@NotNull ProcessEvent e, @NotNull Key type) {
                output.append(e.getText());
                if (output.toString().contains("ready")) {
                    ready.complete(null);
                }
                if (output.toString().contains("response")) {
                    response.complete(null);
                }
            }
        });
        h.startNotify();
        return h;
    }

    /**
     * Returns true once the thread is in the native write of a FileOutputStream, which the stdin of a process is: there
     * it holds the lock of the stream around it.
     */
    private static boolean isWritingToTheProcess(Thread writer) {
        return Arrays.stream(writer.getStackTrace()).anyMatch(frame ->
                frame.getClassName().equals("java.io.FileOutputStream") && frame.getMethodName().startsWith("write"));
    }

    private static void reap(DAPAdapterProcessHandler h) throws Exception {
        if (h.getProcess().isAlive()) {
            h.getProcess().destroyForcibly();
        }
        Assertions.assertTrue(h.waitFor(10000), "test child was not reaped");
    }

    public static final class Adapter {
        public static void main(String[] args) throws Exception {
            Path trace = Path.of(args[0]);
            String mode = args[1];
            Files.writeString(trace, "ready\n");
            System.out.println("ready");
            System.out.flush();
            if (mode.equals("exit")) {
                return;
            }
            if (mode.equals("stubborn")) {
                Thread.sleep(60000);
                return;
            }
            var reader = new BufferedReader(new InputStreamReader(System.in));
            String line;
            while ((line = reader.readLine()) != null) {
                Files.writeString(trace, line + "\n", StandardOpenOption.APPEND);
                Thread.sleep(250);
                Files.writeString(trace, "response\n", StandardOpenOption.APPEND);
                System.out.println("response");
                System.out.flush();
            }
            Files.writeString(trace, "eof\n", StandardOpenOption.APPEND);
            if (mode.equals("delayed")) {
                Thread.sleep(300);
            }
            Files.writeString(trace, "exit\n", StandardOpenOption.APPEND);
        }
    }
}
