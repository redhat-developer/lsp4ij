/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.evaluation;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XValue;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.DAPClientTestAccess;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPOutputValue;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.console.DAPConsoleView;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import org.eclipse.lsp4j.debug.CancelArguments;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.ContinueArguments;
import org.eclipse.lsp4j.debug.ContinueResponse;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.PauseArguments;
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
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The global evaluation of a running program (DAPGlobalEvaluator), against a controlled DAP server which never stops
 * the program by itself: Evaluate Expression sends 'evaluate' without 'frameId' while the program runs, shows its result
 * or the error of the debug adapter, ends at its timeout or at the end of the session, drops a late answer, and is never
 * repeated; the program is neither paused nor resumed for it. An evaluation in the selected frame of a stop sends the
 * frame's id, and a failed one is never sent again without it.
 */
public class DAPGlobalEvaluationSessionTest extends HeavyPlatformTestCase {

    // Bounds the waits for the session and the DAP server, so that a test fails instead of hanging
    private static final int BOUND_SECONDS = 120;

    private static final String TIMEOUT_START = "The debug adapter did not answer within ";
    private static final String SESSION_ENDED = "The debug session ended before the debug adapter answered the evaluation.";

    private final List<EvaluationServer> servers = new CopyOnWriteArrayList<>();
    private XDebugSession session;
    private @Nullable DebugAdapterServerDefinition serverDefinition;

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var debugSession : XDebuggerManager.getInstance(getProject()).getDebugSessions()) {
                if (!debugSession.isStopped()) {
                    debugSession.stop();
                }
            }
            for (var server : servers) {
                server.close();
            }
            if (serverDefinition != null) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(serverDefinition);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testAGlobalEvaluationSendsEvaluateWithoutFrameIdWhileTheProgramRuns() throws Exception {
        var server = debug(false);

        var result = new Result();
        globalEvaluator().evaluate("1 + 2", result, null);

        var value = (DAPOutputValue) result.awaitValue();
        assertEquals("3", value.getVariable().getValue());
        assertEquals("1 + 2", value.getName());
        var sent = server.single();
        assertNull("no frameId", sent.getFrameId());
        assertEquals("repl", sent.getContext());
        assertFalse("the program still runs", session.isSuspended());
        assertEquals("neither pause nor continue", List.of(), server.controlRequests);
    }

    public void testAGlobalResultKeepsItsReferenceForItsChildren() throws Exception {
        debug(false);

        var result = new Result();
        globalEvaluator().evaluate("globalThis.probe", result, null);

        var value = (DAPOutputValue) result.awaitValue();
        assertEquals(7, value.getVariable().getVariablesReference());
        assertEquals("Object", value.getVariable().getType());
    }

    public void testAStructuredErrorIsShown_andTheSessionStaysUsable() throws Exception {
        var server = debug(false);

        var error = new Result();
        globalEvaluator().evaluate("structured", error, null);
        // Its text is up to DAPDebuggerEvaluator.errorOccurred, as for every evaluation
        assertFalse(error.awaitError().isBlank());
        assertEquals(1, error.calls());

        var result = new Result();
        globalEvaluator().evaluate("1 + 2", result, null);
        assertEquals("3", ((DAPOutputValue) result.awaitValue()).getVariable().getValue());
        assertEquals("each evaluation is sent once", List.of("structured", "1 + 2"), server.expressions());
    }

    public void testNotStoppedIsShown_withoutPauseOrRetry() throws Exception {
        var server = debug(false);

        var error = new Result();
        globalEvaluator().evaluate("notStopped", error, null);

        assertTrue(error.awaitError(), error.awaitError().contains("notStopped"));
        // A stop after the error doesn't send the evaluation again
        server.stop();
        PlatformTestUtil.waitWithEventsDispatching("the session is suspended", () -> session.isSuspended()
                && session.getCurrentStackFrame() instanceof DAPStackFrame, BOUND_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of("notStopped"), server.expressions());
        assertEquals("no pause, no continue", List.of(), server.controlRequests);
        assertEquals(1, error.calls());
    }

    public void testARawMessageAndAnErrorWithoutTextAreShown() throws Exception {
        var server = debug(false);

        var running = new Result();
        globalEvaluator().evaluate("running", running, null);
        assertEquals("process is running", running.awaitError());

        var bare = new Result();
        globalEvaluator().evaluate("bare", bare, null);
        assertFalse(bare.awaitError().isBlank());
        assertEquals(1, bare.calls());
        assertEquals(List.of("running", "bare"), server.expressions());
    }

    public void testAnUnansweredEvaluationEndsAtItsTimeout_isNotRepeated_andItsLateAnswerIsDropped() throws Exception {
        var server = debug(false);
        var evaluator = globalEvaluator();
        evaluator.setTimeout(Duration.ofMillis(500));

        var hang = new Result();
        evaluator.evaluate("hang", hang, null);

        String error = hang.awaitError();
        assertTrue(error, error.startsWith(TIMEOUT_START + "0.5 seconds"));
        assertTrue(error, error.contains("unknown"));
        // The late answer goes over the connection before the answer of the next evaluation, and the client handles
        // the answers of a connection one after the other: once the next one is there, the late one has been dropped
        server.answerHanging("late");
        // A next evaluation works, without the short timeout of this test
        evaluator.setTimeout(DAPGlobalEvaluator.DEFAULT_TIMEOUT);
        var result = new Result();
        evaluator.evaluate("1 + 2", result, null);
        assertEquals("3", ((DAPOutputValue) result.awaitValue()).getVariable().getValue());
        // The late answer doesn't replace the timeout
        assertEquals(1, hang.calls());
        assertNull(hang.value);
        // Without the cancel capability, no 'cancel' request
        assertEquals(List.of(), server.cancels);
        assertEquals("the timeout sends no evaluation again", List.of("hang", "1 + 2"), server.expressions());
    }

    public void testATimeoutCancelsTheRequest_whenTheDebugAdapterSupportsCancel() throws Exception {
        var server = debug(true);
        var evaluator = globalEvaluator();
        evaluator.setTimeout(Duration.ofMillis(500));

        var hang = new Result();
        evaluator.evaluate("hang", hang, null);

        assertTrue(hang.awaitError().startsWith(TIMEOUT_START));
        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the cancel request",
                () -> !server.cancels.isEmpty(), BOUND_SECONDS);
        assertEquals(List.of(server.evaluationIds.get(0)), server.cancels);
        assertEquals(1, hang.calls());
    }

    public void testAnEvaluationWhichEndsBeforeItsRequestIsSent_isNeverSent_alsoWithoutTheCancelCapability()
            throws Exception {
        var server = debug(false);
        var evaluator = globalEvaluator();
        var client = Objects.requireNonNull(evaluator.getRootClient());
        // The requests of the client wait, as behind the write of a request to a debug adapter which doesn't read its
        // input (#2646)
        Queue<Runnable> waiting = new ConcurrentLinkedQueue<>();
        DAPClientTestAccess.setRequestExecutor(client, waiting::add);
        var expired = new Result();
        try {
            evaluator.setTimeout(Duration.ofMillis(500));
            evaluator.evaluate("counter++", expired, null);
            assertTrue(expired.awaitError().startsWith(TIMEOUT_START));
        } finally {
            DAPClientTestAccess.setRequestExecutor(client, AppExecutorUtil.getAppExecutorService());
            evaluator.setTimeout(DAPGlobalEvaluator.DEFAULT_TIMEOUT);
        }
        // The request which waited goes now, as the write which held it ends
        for (var request : waiting) {
            ApplicationManager.getApplication().executeOnPooledThread(request).get(BOUND_SECONDS, TimeUnit.SECONDS);
        }
        var result = new Result();
        evaluator.evaluate("1 + 2", result, null);
        assertEquals("3", ((DAPOutputValue) result.awaitValue()).getVariable().getValue());

        assertEquals("an evaluation which ended before its request was sent must never be sent, as it could change the "
                + "program after it ended", List.of("1 + 2"), server.expressions());
        assertEquals(List.of(), server.cancels);
        assertEquals(1, expired.calls());
    }

    public void testAnEvaluationWhichEndsIsNotSent_alsoWhenItsRequestGoesOnWhileTheCallerIsTold() throws Exception {
        var server = debug(false);
        var evaluator = globalEvaluator();
        var client = Objects.requireNonNull(evaluator.getRootClient());
        Queue<Runnable> waiting = new ConcurrentLinkedQueue<>();
        DAPClientTestAccess.setRequestExecutor(client, waiting::add);
        var told = new CompletableFuture<String>();
        try {
            evaluator.setTimeout(Duration.ofMillis(500));
            evaluator.evaluate("counter++", new XDebuggerEvaluator.XEvaluationCallback() {
                @Override
                public void evaluated(@NotNull XValue result) {
                    told.complete("evaluated");
                }

                @Override
                public void errorOccurred(@NotNull String errorMessage) {
                    // As the write which held the request ends while the caller is told that the evaluation timed out
                    waiting.forEach(Runnable::run);
                    told.complete(errorMessage);
                }
            }, null);
            assertTrue(told.get(BOUND_SECONDS, TimeUnit.SECONDS).startsWith(TIMEOUT_START));
        } finally {
            DAPClientTestAccess.setRequestExecutor(client, AppExecutorUtil.getAppExecutorService());
            evaluator.setTimeout(DAPGlobalEvaluator.DEFAULT_TIMEOUT);
        }
        var result = new Result();
        evaluator.evaluate("1 + 2", result, null);
        assertEquals("3", ((DAPOutputValue) result.awaitValue()).getVariable().getValue());

        assertEquals("the request of an evaluation which ended is cancelled before the caller is told, so that it is never "
                + "sent, as it could change the program after the evaluation ended", List.of("1 + 2"), server.expressions());
    }

    public void testTheEndOfTheSessionEndsAPendingEvaluation_andANewSessionHasItsOwnEvaluator() throws Exception {
        var first = debug(false);
        var evaluator = globalEvaluator();

        var hang = new Result();
        evaluator.evaluate("hang", hang, null);
        PlatformTestUtil.waitWithEventsDispatching("the DAP server evaluates", () -> !first.evaluations.isEmpty(), BOUND_SECONDS);

        var ended = session;
        ended.stop();

        assertEquals(SESSION_ENDED, hang.awaitError());
        PlatformTestUtil.waitWithEventsDispatching("the session stops", ended::isStopped, BOUND_SECONDS);
        assertNull("no evaluator once the session stopped", ended.getDebugProcess().getEvaluator());
        // An evaluator of the ended session doesn't send anything
        var afterEnd = new Result();
        evaluator.evaluate("1 + 2", afterEnd, null);
        assertEquals(SESSION_ENDED, afterEnd.awaitError());

        var second = debug(false);
        assertNotSame(evaluator, globalEvaluator());
        // The late answer of the first session reaches neither the ended evaluation nor the new session
        first.answerHanging("late");
        var result = new Result();
        globalEvaluator().evaluate("1 + 2", result, null);
        assertEquals("3", ((DAPOutputValue) result.awaitValue()).getVariable().getValue());
        assertEquals(1, hang.calls());
        assertEquals(List.of("hang"), first.expressions());
        assertEquals(List.of("1 + 2"), second.expressions());
    }

    public void testAnEvaluationInAFrameSendsTheFrameId_andAFailedOneIsNotSentWithoutIt() throws Exception {
        var server = debug(false);
        server.stop();
        PlatformTestUtil.waitWithEventsDispatching("the session is suspended in a frame", () -> session.isSuspended()
                && session.getCurrentStackFrame() instanceof DAPStackFrame, BOUND_SECONDS);

        var evaluator = session.getDebugProcess().getEvaluator();
        assertInstanceOf(evaluator, DAPDebuggerEvaluator.class);
        var result = new Result();
        evaluator.evaluate("1 + 2", result, null);
        assertNotNull(result.awaitValue());
        var error = new Result();
        evaluator.evaluate("running", error, null);
        assertEquals("process is running", error.awaitError());

        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of("1 + 2", "running"), server.expressions());
        for (var sent : server.evaluations) {
            assertEquals(Integer.valueOf(1), sent.getFrameId());
        }
    }

    /**
     * A debug adapter whose descriptor turns global evaluation off, as one which takes the lines of the Debug console as
     * the program's input does (#2719): while the program runs, the debug process gives no evaluator, so Evaluate
     * Expression isn't available, and sends nothing. A line typed in the Debug console still goes to the debug adapter,
     * as the same 'evaluate' request, and Evaluate Expression in a stopped frame is unchanged.
     */
    public void testADescriptorWhichTurnsGlobalEvaluationOffGivesNoEvaluatorWhileTheProgramRuns() throws Exception {
        serverDefinition = new NoGlobalEvaluationServerDefinition();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(serverDefinition);
        var server = debug(false, serverDefinition.getId());

        assertNull("no evaluator while the program runs", session.getDebugProcess().getEvaluator());

        var console = (DAPConsoleView) session.getDebugProcess().createConsole();
        var input = console.getInputHandler();
        assertNotNull("the debug console takes input", input);
        input.accept("1 + 2");
        PlatformTestUtil.waitWithEventsDispatching("the console line reaches the debug adapter",
                () -> !server.evaluations.isEmpty(), BOUND_SECONDS);
        var line = server.single();
        assertEquals("1 + 2", line.getExpression());
        assertNull("no frameId", line.getFrameId());
        assertEquals("repl", line.getContext());

        server.stop();
        PlatformTestUtil.waitWithEventsDispatching("the session is suspended in a frame", () -> session.isSuspended()
                && session.getCurrentStackFrame() instanceof DAPStackFrame, BOUND_SECONDS);
        var evaluator = session.getDebugProcess().getEvaluator();
        assertInstanceOf(evaluator, DAPDebuggerEvaluator.class);
        var result = new Result();
        evaluator.evaluate("1 + 2", result, null);
        assertNotNull(result.awaitValue());
        assertEquals(2, server.evaluations.size());
        assertEquals("the evaluation in the frame", Integer.valueOf(1), server.evaluations.get(1).getFrameId());
    }

    private @NotNull DAPGlobalEvaluator globalEvaluator() {
        var evaluator = session.getDebugProcess().getEvaluator();
        assertInstanceOf(evaluator, DAPGlobalEvaluator.class);
        return (DAPGlobalEvaluator) evaluator;
    }

    /**
     * An evaluation callback which records its result or its error, and how often it was called.
     */
    private static class Result implements XDebuggerEvaluator.XEvaluationCallback {

        private final CompletableFuture<Object> outcome = new CompletableFuture<>();
        private final List<Object> calls = new CopyOnWriteArrayList<>();
        private volatile @Nullable XValue value;

        @Override
        public void evaluated(@NotNull XValue result) {
            value = result;
            calls.add(result);
            outcome.complete(result);
        }

        @Override
        public void errorOccurred(@NotNull String errorMessage) {
            calls.add(errorMessage);
            outcome.complete(errorMessage);
        }

        int calls() {
            return calls.size();
        }

        @NotNull XValue awaitValue() {
            Object result = await();
            assertTrue("a value, not the error: " + result, result instanceof XValue);
            return (XValue) result;
        }

        @NotNull String awaitError() {
            Object result = await();
            assertTrue("an error, not a value: " + result, result instanceof String);
            return (String) result;
        }

        private Object await() {
            PlatformTestUtil.waitWithEventsDispatching("the evaluation ends", outcome::isDone, BOUND_SECONDS);
            return outcome.join();
        }
    }

    /**
     * Starts debugging, attached to a new {@link EvaluationServer}, and waits until the program runs and the debug
     * process has its DAP client.
     */
    private @NotNull EvaluationServer debug(boolean supportsCancel) throws Exception {
        return debug(supportsCancel, null);
    }

    /**
     * Starts debugging, as {@link #debug(boolean)} does, with the debug adapter of the given id, or the default one.
     * The descriptor of the debug adapter may turn global evaluation off: the program then runs once the DAP server is
     * configured, as the debug process made its DAP client before it connected.
     */
    private @NotNull EvaluationServer debug(boolean supportsCancel, @Nullable String serverId) throws Exception {
        var server = new EvaluationServer(supportsCancel);
        servers.add(server);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("global evaluation", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        if (serverId != null) {
            configuration.setServerId(serverId);
        }
        // In the background, as DAPEvaluationCancelSessionTest explains
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the program runs in a debug session", () -> {
            // no session tab is selected in tests, so there is no current session
            session = Arrays.stream(XDebuggerManager.getInstance(getProject()).getDebugSessions())
                    .filter(s -> !s.isStopped())
                    .findFirst().orElse(null);
            return session != null && server.configured.isDone()
                    && session.getDebugProcess() instanceof DAPDebugProcess debugProcess
                    && (!debugProcess.getServerDescriptor().isGlobalEvaluationEnabled()
                    || debugProcess.getEvaluator() instanceof DAPGlobalEvaluator);
        }, BOUND_SECONDS);
        return server;
    }

    /**
     * A debug adapter whose descriptor turns global evaluation off, as the descriptor of one which takes the lines of
     * the Debug console as the program's input does.
     */
    private static class NoGlobalEvaluationServerDefinition extends DebugAdapterServerDefinition {

        NoGlobalEvaluationServerDefinition() {
            super("dap-no-global-evaluation-test", "No global evaluation");
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            return new DebugAdapterDescriptorFactory() {
                @Override
                public DebugAdapterDescriptor createDebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                                                           @NotNull ExecutionEnvironment environment) {
                    return new DefaultDebugAdapterDescriptor(options, environment, getServerDefinition()) {
                        @Override
                        public boolean isGlobalEvaluationEnabled() {
                            return false;
                        }
                    };
                }
            };
        }

        @Override
        protected List<ServerMapping> getServerMappings() {
            return List.of();
        }
    }

    /**
     * A DAP server of a program with one thread, 'main', which runs once configured, and stops only when the test says
     * so. It answers an 'evaluate' by its expression, records the 'evaluate', 'pause' and 'continue' requests and the
     * ids that 'cancel' cancels, and supports 'cancel' if told so.
     */
    private static class EvaluationServer implements IDebugProtocolServer {

        private final boolean supportsCancel;
        private final ServerSocket serverSocket;
        private final List<EvaluateArguments> evaluations = new CopyOnWriteArrayList<>();
        private final List<Integer> evaluationIds = new CopyOnWriteArrayList<>();
        private final List<String> controlRequests = new CopyOnWriteArrayList<>();
        private final List<Integer> cancels = new CopyOnWriteArrayList<>();
        private final Map<String, CompletableFuture<EvaluateResponse>> hanging = new ConcurrentHashMap<>();
        private final CompletableFuture<Void> configured = new CompletableFuture<>();
        private volatile IDebugProtocolClient client;

        EvaluationServer(boolean supportsCancel) throws IOException {
            this.supportsCancel = supportsCancel;
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var accept = new java.lang.Thread(() -> {
                try {
                    var socket = serverSocket.accept();
                    var serverLauncher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream(),
                            null, consumer -> message -> {
                                if (message instanceof RequestMessage request) {
                                    switch (request.getMethod()) {
                                        case "evaluate" -> evaluationIds.add(Integer.valueOf(request.getId()));
                                        case "pause", "continue" -> controlRequests.add(request.getMethod());
                                        default -> {
                                        }
                                    }
                                }
                                consumer.consume(message);
                            });
                    client = serverLauncher.getRemoteProxy();
                    serverLauncher.startListening();
                } catch (IOException e) {
                    // closed by the test
                }
            }, "Global evaluation DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        @NotNull List<String> expressions() {
            return evaluations.stream().map(EvaluateArguments::getExpression).toList();
        }

        @NotNull EvaluateArguments single() {
            assertEquals(1, evaluations.size());
            return evaluations.get(0);
        }

        /**
         * Stops the program, as a breakpoint would.
         */
        void stop() {
            var stopped = new StoppedEventArguments();
            stopped.setReason(StoppedEventArgumentsReason.BREAKPOINT);
            stopped.setThreadId(1);
            stopped.setAllThreadsStopped(true);
            client.stopped(stopped);
        }

        /**
         * Answers the evaluations which it has not answered so far with the given result.
         */
        void answerHanging(@NotNull String result) {
            hanging.values().forEach(future -> future.complete(response(result, 0)));
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsCancelRequest(supportsCancel);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            // The program runs: no stop
            configured.complete(null);
            return CompletableFuture.completedFuture(null);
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
            evaluations.add(args);
            return switch (args.getExpression()) {
                case "1 + 2" -> CompletableFuture.completedFuture(response("3", 0));
                case "globalThis.probe" -> {
                    var response = response("{marker: 'dap-global-evaluation'}", 7);
                    response.setType("Object");
                    yield CompletableFuture.completedFuture(response);
                }
                // As Delve refuses an 'evaluate' while the program runs
                case "structured" -> error("Unable to process `evaluate`", Map.of("error", Map.of("id", 2003,
                        "format", "Unable to process `evaluate`: {reason}",
                        "variables", Map.of("reason", "debuggee is running"), "showUser", true)));
                case "notStopped" -> error("notStopped", null);
                case "running" -> error("process is running", null);
                case "bare" -> error(null, null);
                case "hang" -> {
                    var future = new CompletableFuture<EvaluateResponse>();
                    hanging.put(args.getExpression() + evaluations.size(), future);
                    yield future;
                }
                default -> error("unknown expression", null);
            };
        }

        private static @NotNull EvaluateResponse response(@NotNull String result, int variablesReference) {
            var response = new EvaluateResponse();
            response.setResult(result);
            response.setVariablesReference(variablesReference);
            return response;
        }

        private static @NotNull CompletableFuture<EvaluateResponse> error(@Nullable String message, @Nullable Object body) {
            return CompletableFuture.failedFuture(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.UnknownErrorCode, message, body)));
        }

        @Override
        public CompletableFuture<Void> cancel(CancelArguments args) {
            cancels.add(args.getRequestId());
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> pause(PauseArguments args) {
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
