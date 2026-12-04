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
package com.redhat.devtools.lsp4ij.dap.evaluation;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XValue;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.CancelArguments;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.ContinueArguments;
import org.eclipse.lsp4j.debug.ContinueResponse;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.StackTraceResponse;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.concurrency.Obsolescent;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * An evaluation whose result is abandoned is cancelled with the DAP 'cancel' request, as VS Code does (#2438): when the
 * session resumes while the debug adapter evaluates, and when IntelliJ says that its callback is obsolete.
 */
public class DAPEvaluationCancelSessionTest extends HeavyPlatformTestCase {

    // Bounds the waits for the session and the DAP server, so that a test fails instead of hanging
    private static final int BOUND_SECONDS = 120;

    private EvaluationServer server;
    private XDebugSession session;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (server != null) {
                server.close();
            }
        } finally {
            super.tearDown();
        }
    }

    public void testAnEvaluationWhichTheSessionResumesFromIsCancelled() throws Exception {
        debug();
        var errors = new CopyOnWriteArrayList<String>();
        evaluator().evaluate("loop()", callback(errors, new AtomicBoolean()), null);
        PlatformTestUtil.waitWithEventsDispatching("the DAP server evaluates", () -> !server.evaluations.isEmpty(), BOUND_SECONDS);

        session.resume();

        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the cancel request of the evaluation",
                () -> !server.cancels.isEmpty(), BOUND_SECONDS);
        assertEquals(List.of(server.evaluations.get(0)), server.cancels);
        PlatformTestUtil.waitWithEventsDispatching("the evaluation ends", () -> !errors.isEmpty(), BOUND_SECONDS);
    }

    public void testAnEvaluationWhoseCallbackIsObsoleteIsCancelled() throws Exception {
        debug();
        var obsolete = new AtomicBoolean();
        evaluator().evaluate("loop()", callback(new CopyOnWriteArrayList<>(), obsolete), null);
        PlatformTestUtil.waitWithEventsDispatching("the DAP server evaluates", () -> !server.evaluations.isEmpty(), BOUND_SECONDS);

        // As IntelliJ says once the Evaluate dialog no longer wants the result (IJPL-260358)
        obsolete.set(true);

        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the cancel request of the evaluation",
                () -> !server.cancels.isEmpty(), BOUND_SECONDS);
        assertEquals(List.of(server.evaluations.get(0)), server.cancels);
        assertTrue("the session is still suspended", session.isSuspended());
    }

    private @NotNull XDebuggerEvaluator evaluator() {
        var frame = (DAPStackFrame) Objects.requireNonNull(session.getCurrentStackFrame());
        return Objects.requireNonNull(frame.getEvaluator());
    }

    /**
     * Returns an evaluation callback which records its errors, and is obsolete once the given flag is set.
     */
    private static @NotNull XDebuggerEvaluator.XEvaluationCallback callback(@NotNull List<String> errors,
                                                                            @NotNull AtomicBoolean obsolete) {
        record ObsolescentCallback(List<String> errors, AtomicBoolean obsolete)
                implements XDebuggerEvaluator.XEvaluationCallback, Obsolescent {

            @Override
            public void evaluated(@NotNull XValue result) {
            }

            @Override
            public void errorOccurred(@NotNull String errorMessage) {
                errors.add(errorMessage);
            }

            @Override
            public boolean isObsolete() {
                return obsolete.get();
            }
        }
        return new ObsolescentCallback(errors, obsolete);
    }

    /**
     * Starts debugging, attached to a new {@link EvaluationServer}, and waits until the session is suspended where the
     * program stopped.
     */
    private void debug() throws Exception {
        server = new EvaluationServer();
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("evaluation", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        // The debug process connects to the DAP server in the background, as it does outside tests. Headless, its task
        // would run inside the constructor of the debug process, and the stop which the server sends during
        // configurationDone could reach the session before it has its debug process (a NullPointerException in
        // XDebugSessionImpl.getDebugProcess, seen once on IntelliJ 2026.3)
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the debug session is suspended where the program stopped", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && session.isSuspended() && session.getCurrentStackFrame() instanceof DAPStackFrame;
        }, BOUND_SECONDS);
    }

    /**
     * A DAP server of a program with one thread, 'main', which supports the 'cancel' request, stops once configured,
     * never answers an 'evaluate', and records the ids of the 'evaluate' requests and of those that 'cancel' cancels.
     */
    private static class EvaluationServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final List<Integer> evaluations = new CopyOnWriteArrayList<>();
        private final List<Integer> cancels = new CopyOnWriteArrayList<>();
        private volatile IDebugProtocolClient client;

        EvaluationServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var accept = new java.lang.Thread(() -> {
                try {
                    var socket = serverSocket.accept();
                    var serverLauncher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream(),
                            null, consumer -> message -> {
                                // The ids of the 'evaluate' requests, which 'cancel' names
                                if (message instanceof RequestMessage request
                                        && "evaluate".equals(request.getMethod())) {
                                    evaluations.add(Integer.valueOf(request.getId()));
                                }
                                consumer.consume(message);
                            });
                    client = serverLauncher.getRemoteProxy();
                    serverLauncher.startListening();
                } catch (IOException e) {
                    // closed by the test
                }
            }, "Evaluation DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsCancelRequest(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> {
                var stopped = new StoppedEventArguments();
                stopped.setReason(StoppedEventArgumentsReason.PAUSE);
                stopped.setThreadId(1);
                stopped.setAllThreadsStopped(true);
                client.stopped(stopped);
            });
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var thread = new Thread();
            thread.setId(1);
            thread.setName("main");
            var response = new ThreadsResponse();
            response.setThreads(new Thread[]{thread});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<StackTraceResponse> stackTrace(StackTraceArguments args) {
            var frame = new StackFrame();
            frame.setId(1);
            frame.setName("main");
            frame.setLine(1);
            var response = new StackTraceResponse();
            response.setStackFrames(new StackFrame[]{frame});
            response.setTotalFrames(1);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<ScopesResponse> scopes(ScopesArguments args) {
            var response = new ScopesResponse();
            response.setScopes(new Scope[0]);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<EvaluateResponse> evaluate(EvaluateArguments args) {
            // An expression which loops: the debug adapter answers only once the evaluation is cancelled
            return new CompletableFuture<>();
        }

        @Override
        public CompletableFuture<Void> cancel(CancelArguments args) {
            cancels.add(args.getRequestId());
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<ContinueResponse> continue_(ContinueArguments args) {
            var response = new ContinueResponse();
            response.setAllThreadsContinued(true);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
