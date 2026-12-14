/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the Eclipse Public License v2.0
 * which accompanies this distribution, and is available at https://www.eclipse.org/legal/epl-v20.html
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.google.gson.Gson;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.OutputEventArguments;
import org.eclipse.lsp4j.debug.TerminateArguments;
import org.eclipse.lsp4j.debug.TerminatedEventArguments;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.debug.json.DebugMessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;

import java.io.File;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Full session.stop() through the actual process of a debug adapter that LSP4IJ starts, over its stdio or over a
 * socket, rather than a socket attach's NopProcessHandler.
 */
public class DAPAdapterStopTest extends HeavyPlatformTestCase {
    private XDebugSession session;
    // What the console of the session prints, also once IntelliJ disposed it as the session stopped (#2543)
    private DebugSessionConsoleText consoleText;
    private Path trace;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null) {
                session.stop();
                // Not only terminated: the session publishes its stop while the end is notified, before the project
                // may be disposed
                PlatformTestUtil.waitWithEventsDispatching("owned adapter exited",
                        () -> DebugAdapterProcessEnd.isNotified(session.getDebugProcess().getProcessHandler()), 30);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testStdioStopReceivesDelayedDisconnectAnswerThenEOFAndExitsNormally() throws Exception {
        debug("answer");
        session.stop();
        session.stop();
        waitForExit();
        assertEquals(0, session.getDebugProcess().getProcessHandler().getExitCode().intValue());
        assertEquals(List.of("launch", "disconnect", "response", "eof"), Files.readAllLines(trace));
        assertFalse(console().contains("forcing termination"));
        assertFalse(console().contains("DAP shutdown did not complete successfully"));
    }

    public void testStdioCloseErrorIsVisibleAndDoesNotClaimSuccess() throws Exception {
        debug("error");
        session.stop();
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(),
                () -> console().contains("DAP shutdown failed")
                        || console().contains("DAP shutdown did not complete successfully"), 10);
        assertFalse(console(), console().contains("Disconnected successfully"));
        assertFalse(console(), console().contains("Debug adapter exited normally after EOF."));
        assertEquals(0, session.getDebugProcess().getProcessHandler().getExitCode().intValue());
        assertTrue(Files.readAllLines(trace).contains("eof"));
    }

    public void testStdioMissingCloseAnswerTimesOutAndStillClosesInput() throws Exception {
        debug("silent");
        session.stop();
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(),
                () -> console().contains("DAP shutdown failed")
                        || console().contains("DAP shutdown did not complete successfully"), 10);
        assertFalse(console(), console().contains("Disconnected successfully"));
        assertFalse(console(), console().contains("Debug adapter exited normally after EOF."));
        assertEquals(0, session.getDebugProcess().getProcessHandler().getExitCode().intValue());
        assertEquals(List.of("launch", "disconnect", "eof"), Files.readAllLines(trace));
    }

    public void testARefusalJustBeforeTheAdapterExitsIsStillAnError() throws Exception {
        debug("refuse-exit");
        session.stop();
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(), () -> console().contains("DAP shutdown failed")
                || console().contains("DAP shutdown did not complete successfully"), 10);
        assertFalse(console(), console().contains("Debug adapter exited normally after EOF."));
        assertEquals(List.of("launch", "disconnect"), Files.readAllLines(trace).subList(0, 2));
    }

    public void testOutputOfAStdioAdapterAfterTheEndOfItsSessionDoesNotKillIt() throws Exception {
        debug("late-output");
        session.stop();
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(),
                () -> console().contains("Debug adapter exited normally after EOF."), 10);
        assertEquals(0, session.getDebugProcess().getProcessHandler().getExitCode().intValue());
        assertFalse(console(), console().contains("forcing termination"));
        assertEquals(List.of("launch", "disconnect", "response", "eof", "output"), Files.readAllLines(trace));
    }

    public void testAnAdapterWhichSentTerminatedStillGetsDisconnectButNotTerminate() throws Exception {
        // As VS Code does: 'disconnect' lets the adapter end the session and clean up, and terminateDebuggee false
        // leaves the debuggee running, which 'terminated' doesn't say has exited
        debug("terminated-event");
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(), () -> console().contains("Debug session ended."), 10);
        assertEquals(0, session.getDebugProcess().getProcessHandler().getExitCode().intValue());
        assertEquals(List.of("launch", "terminated", "disconnect terminateDebuggee=false", "response", "eof"),
                Files.readAllLines(trace));
        assertFalse(console(), console().contains("DAP shutdown"));
    }

    public void testAStdioAdapterWhichExitsAtDisconnectWithoutAnAnswerEndsTheSessionWithoutAnError() throws Exception {
        debug("exit");
        session.stop();
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(), () -> console().contains("Debug session ended."), 10);
        // The closed connection ends the stop, not the timeout of the answer, which would print a TimeoutException
        assertFalse(console(), console().contains("DAP shutdown"));
        assertFalse(console(), console().contains("forcing termination"));
        assertEquals(List.of("launch", "disconnect"), Files.readAllLines(trace));
    }

    public void testASocketAdapterWhichGoesOnRunningAfterDisconnectIsEndedAtOnceWithoutAnError() throws Exception {
        // As VSCode JS Debug's dapDebugServer.js: it never reads its stdin, and listens again once a connection closed
        debug("socket");
        long start = System.nanoTime();
        session.stop();
        waitForExit();
        PlatformTestUtil.waitWithEventsDispatching(() -> console(), () -> console().contains("Debug session ended."), 10);
        // Without the wait for an EOF that it never reads
        assertTrue(console(), TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 5000);
        assertFalse(console(), console().contains("forcing termination"));
        assertFalse(console(), console().contains("DAP shutdown"));
        assertEquals(List.of("launch", "disconnect"), Files.readAllLines(trace).subList(0, 2));
    }

    /**
     * Waits until the process handler of the debug adapter has the exit code of its process. It says that the process
     * terminated just before it stores the code (ProcessHandler.notifyTerminated), so that the code is still null for
     * a moment once isProcessTerminated() is true.
     */
    private void waitForExit() {
        PlatformTestUtil.waitWithEventsDispatching(() -> console(),
                () -> session.getDebugProcess().getProcessHandler().getExitCode() != null, 30);
    }

    private void debug(String mode) throws Exception {
        trace = Path.of(getTempDir().createDir().toString()).resolve("stop-trace");
        Files.createFile(trace);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions()).filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("adapter-stop-" + getName(), type.getConfigurationFactories()[0]);
        var cfg = (DAPRunConfiguration) settings.getConfiguration();
        cfg.setDebugMode(DebugMode.LAUNCH);
        String cp = Stream.of(Adapter.class, DSPLauncher.class, Launcher.class, DebugMessageJsonHandler.class, Gson.class)
                .map(PathManager::getJarPathForClass).filter(Objects::nonNull).distinct().collect(Collectors.joining(File.pathSeparator));
        cfg.setCommand(quote(Path.of(System.getProperty("java.home"), "bin", "java").toString()) + " -cp " + quote(cp) + " " + Adapter.class.getName() + " " + quote(trace.toString()) + " " + mode
                + (mode.equals("socket") ? " ${port}" : ""));
        if (mode.equals("socket")) {
            // Connected once it listens, as VSCode JS Debug's template does
            cfg.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
            cfg.setDebugServerReadyPattern("Debug server listening at ");
        }
        cfg.setDapParameters("{}");
        // The session of an earlier test may still be listed while it ends
        var earlier = Set.of(XDebuggerManager.getInstance(getProject()).getDebugSessions());
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), cfg).buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching(() -> "session launched, console:\n" + console() + "\ntrace:\n" + readTrace(), () -> {
            var started = Arrays.stream(XDebuggerManager.getInstance(getProject()).getDebugSessions())
                    .filter(listed -> !earlier.contains(listed))
                    .findFirst().orElse(null);
            if (started != null && started != session) {
                // Kept once it ended too, so that a failure shows its console. Found as the run starts it, before its
                // debug adapter, which has yet to start, can end it
                session = started;
                consoleText = DebugSessionConsoleText.keep(started, getTestRootDisposable());
            }
            try {
                return session != null && Files.readString(trace).contains("launch");
            } catch (Exception e) {
                return false;
            }
        }, 60);
    }

    private String readTrace() {
        try {
            return Files.readString(trace);
        } catch (Exception e) {
            return e.toString();
        }
    }

    private String console() {
        return consoleText != null ? consoleText.get() : "";
    }

    private static String quote(String s) {
        return "\"" + s + "\"";
    }

    public static final class Adapter implements IDebugProtocolServer {
        private static Path trace;
        private static String mode;
        private static IDebugProtocolClient client;

        private static void record(String s) {
            try {
                Files.writeString(trace, s + "\n", StandardOpenOption.APPEND);
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }

        public static void main(String[] args) throws Exception {
            trace = Path.of(args[0]);
            mode = args[1];
            if (mode.equals("socket")) {
                // On every address, as the client tries both loopback addresses, IPv4 and IPv6
                try (var server = new ServerSocket(Integer.parseInt(args[2]))) {
                    System.out.println("Debug server listening at " + server.getLocalPort());
                    System.out.flush();
                    while (true) {
                        // Each connection in turn, and never its stdin, until the process is ended
                        try (Socket connection = server.accept()) {
                            DSPLauncher.createServerLauncher(new Adapter(), connection.getInputStream(),
                                    connection.getOutputStream()).startListening().get();
                        } catch (ExecutionException closed) {
                            // The client closed the connection
                        }
                    }
                }
            }
            // In mode refuse-exit, it exits right after it wrote its refusal of the end request, so that its connection
            // closes just after the answer
            var launcher = DSPLauncher.createServerLauncher(new Adapter(), System.in, System.out,
                    Executors.newCachedThreadPool(), consumer -> message -> {
                        consumer.consume(message);
                        if (mode.equals("refuse-exit") && message instanceof ResponseMessage response
                                && response.getError() != null) {
                            Runtime.getRuntime().halt(0);
                        }
                    });
            client = launcher.getRemoteProxy();
            launcher.startListening().get();
            record("eof");
            if (mode.equals("late-output")) {
                // An event after the end of the session, as a 'terminated' event that comes late, before the exit
                TimeUnit.MILLISECONDS.sleep(300);
                var event = new OutputEventArguments();
                event.setOutput("late\n");
                client.output(event);
                System.out.flush();
                record("output");
                TimeUnit.MILLISECONDS.sleep(300);
            }
            System.exit(0);
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            // So that a 'terminate' would be sent if the client chose it
            capabilities.setSupportsTerminateRequest(mode.equals("terminated-event"));
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> terminate(TerminateArguments args) {
            record("terminate");
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> launch(Map<String, Object> args) {
            record("launch");
            if (mode.equals("terminated-event")) {
                // Its program ends by itself a moment after the launch
                new Thread(() -> {
                    try {
                        TimeUnit.MILLISECONDS.sleep(300);
                    } catch (InterruptedException ignored) {
                    }
                    record("terminated");
                    client.terminated(new TerminatedEventArguments());
                }).start();
            }
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var r = new ThreadsResponse();
            r.setThreads(new org.eclipse.lsp4j.debug.Thread[0]);
            return CompletableFuture.completedFuture(r);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            record(mode.equals("terminated-event") ? "disconnect terminateDebuggee=" + args.getTerminateDebuggee()
                    : "disconnect");
            if (mode.equals("silent")) {
                return new CompletableFuture<>();
            }
            if (mode.equals("exit")) {
                // As an adapter which exits or crashes once it gets the end request: its connection closes unanswered
                Runtime.getRuntime().halt(0);
            }
            if (mode.equals("socket")) {
                return CompletableFuture.completedFuture(null);
            }
            if (mode.equals("error") || mode.equals("refuse-exit")) {
                return CompletableFuture.failedFuture(new IllegalStateException("close rejected by fixture"));
            }
            return CompletableFuture.runAsync(() -> {
                try {
                    TimeUnit.MILLISECONDS.sleep(300);
                } catch (InterruptedException e) {
                    throw new RuntimeException(e);
                }
                record("response");
            });
        }
    }
}
