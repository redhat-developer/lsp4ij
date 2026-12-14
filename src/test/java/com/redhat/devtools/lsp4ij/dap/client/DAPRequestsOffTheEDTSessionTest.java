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
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ThreeState;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.evaluation.EvaluationMode;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XExecutionStack;
import com.intellij.xdebugger.frame.XStackFrame;
import com.intellij.xdebugger.frame.XSuspendContext;
import com.intellij.xdebugger.frame.XValue;
import com.intellij.xdebugger.frame.XValueModifier;
import com.intellij.xdebugger.impl.breakpoints.XExpressionImpl;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.ContinueArguments;
import org.eclipse.lsp4j.debug.ContinueResponse;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.NextArguments;
import org.eclipse.lsp4j.debug.PauseArguments;
import org.eclipse.lsp4j.debug.RestartFrameArguments;
import org.eclipse.lsp4j.debug.ReverseContinueArguments;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.SetExpressionArguments;
import org.eclipse.lsp4j.debug.SetExpressionResponse;
import org.eclipse.lsp4j.debug.SetVariableArguments;
import org.eclipse.lsp4j.debug.SetVariableResponse;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.StackTraceResponse;
import org.eclipse.lsp4j.debug.StepBackArguments;
import org.eclipse.lsp4j.debug.StepInArguments;
import org.eclipse.lsp4j.debug.StepOutArguments;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * IntelliJ asks for Resume Program, the steps and Pause on the EDT, and so do the actions of LSP4IJ for Step Back,
 * Reverse Continue and Drop Frame. Their DAP requests are sent off the EDT, since LSP4J writes a request on the thread
 * which sends it, which a debug adapter that doesn't read its input would block (#2416). The requests of the client are
 * kept in a queue here: each action returns with its request in the queue, unsent, and the request is sent once a
 * thread of the application's pool runs it.
 */
public class DAPRequestsOffTheEDTSessionTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 120;

    private ActionServer server;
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

    /**
     * Reset Frame is offered for a frame of the DAP server, which supports 'restartFrame', and not for another frame.
     * IntelliJ asks canDropFrame, or canDropFrameAsync, which asks it; the default of canDropFrame asks the deprecated
     * canDrop, whose own default throws an AbstractMethodError.
     */
    public void testResetFrameIsOfferedForTheFramesOfTheDAPServer() throws Exception {
        debug();
        var dropFrameHandler = ((DAPDebugProcess) session.getDebugProcess()).getDropFrameHandler();
        var frame = stopFrame();
        assertNotNull("the session is suspended in a frame", frame);

        assertEquals(ThreeState.YES, dropFrameHandler.canDropFrame(frame));
        var canDropFrameAsync = dropFrameHandler.canDropFrameAsync(frame);
        PlatformTestUtil.waitWithEventsDispatching("the frame is told droppable or not", canDropFrameAsync::isDone,
                BOUND_SECONDS);
        assertEquals(Boolean.TRUE, canDropFrameAsync.get(BOUND_SECONDS, TimeUnit.SECONDS));
        assertEquals("a frame of another debugger", ThreeState.NO, dropFrameHandler.canDropFrame(new XStackFrame() {
        }));
    }

    public void testTheRequestsOfTheDebuggerActionsAreSentOffTheEDT() throws Exception {
        debug();
        var debugProcess = (DAPDebugProcess) session.getDebugProcess();
        var client = ((DAPSuspendContext) session.getSuspendContext()).getClient();
        Queue<Runnable> requests = new ConcurrentLinkedQueue<>();
        client.setRequestExecutor(requests::add);
        try {
            assertSentOffTheEDT("next", requests, () -> session.stepOver(false));
            assertSentOffTheEDT("stepIn", requests, () -> session.stepInto());
            assertSentOffTheEDT("stepOut", requests, () -> session.stepOut());
            assertSentOffTheEDT("stepBack", requests, () -> debugProcess.startStepBack(session.getSuspendContext()));
            assertSentOffTheEDT("reverseContinue", requests,
                    () -> debugProcess.startReverseContinue(session.getSuspendContext()));
            assertSentOffTheEDT("restartFrame", requests,
                    () -> debugProcess.getDropFrameHandler().drop(stopFrame()));

            // Resume Program: the program runs
            session.resume();
            send(requests);
            PlatformTestUtil.waitWithEventsDispatching("the DAP server gets 'continue'",
                    () -> server.requests.contains("continue"), BOUND_SECONDS);
            assertFalse(session.isSuspended());

            // Pause: the program stops
            assertSentOffTheEDT("pause", requests, () -> session.pause());
        } finally {
            client.setRequestExecutor(AppExecutorUtil.getAppExecutorService());
        }
        assertEquals(List.of("next", "stepIn", "stepOut", "stepBack", "reverseContinue", "restartFrame", "continue", "pause"),
                server.requests);
    }

    /**
     * An action which resumes the program ends the execution epoch of the stop on the EDT without waiting for a request
     * of the stop which is being written, as one which a debug adapter that doesn't read its input blocks: its own
     * request is written once that request is, on the thread of the requests, so that the request of the stop is still
     * written before the program resumes (#2651).
     */
    public void testTheActionsWhichResumeTheProgramDoNotWaitOnTheEDTForARequestOfTheStopWhichIsWritten()
            throws Exception {
        debug();
        var debugProcess = (DAPDebugProcess) session.getDebugProcess();
        assertResumesWithoutWaiting("next", () -> session.stepOver(false));
        assertResumesWithoutWaiting("stepIn", () -> session.stepInto());
        assertResumesWithoutWaiting("stepOut", () -> session.stepOut());
        assertResumesWithoutWaiting("stepBack", () -> debugProcess.startStepBack(session.getSuspendContext()));
        assertResumesWithoutWaiting("reverseContinue",
                () -> debugProcess.startReverseContinue(session.getSuspendContext()));
        assertResumesWithoutWaiting("restartFrame",
                () -> debugProcess.getDropFrameHandler().drop(stopFrame()));
        assertResumesWithoutWaiting("continue", () -> session.resume());
    }

    /**
     * IntelliJ evaluates an expression, as Evaluate Expression, a watch and the hover do, and sets a value, on the EDT,
     * and LSP4IJ evaluates a line typed in the debug console there: their requests are sent off the EDT too, in the
     * order they were asked for (#2642).
     */
    public void testTheEvaluationsAndTheAssignmentsOfValuesAreSentOffTheEDT() throws Exception {
        debug();
        var frame = stopFrame();
        assertNotNull(frame);
        var client = frame.getClient();
        var evaluator = frame.getEvaluator();
        assertNotNull(evaluator);
        Queue<Runnable> requests = new ConcurrentLinkedQueue<>();
        client.setRequestExecutor(requests::add);
        try {
            var evaluated = new CompletableFuture<XValue>();
            assertRequestSentOffTheEDT("evaluate", requests, () -> evaluator.evaluate("x",
                    new XDebuggerEvaluator.XEvaluationCallback() {
                        @Override
                        public void evaluated(@NotNull XValue result) {
                            evaluated.complete(result);
                        }

                        @Override
                        public void errorOccurred(@NotNull String errorMessage) {
                            evaluated.completeExceptionally(new AssertionError(errorMessage));
                        }
                    }, null));
            PlatformTestUtil.waitWithEventsDispatching("the expression is evaluated", evaluated::isDone, BOUND_SECONDS);

            // A variable, set with 'setVariable' in its parent, and an expression, set with 'setExpression'
            var variable = new Variable();
            variable.setName("x");
            variable.setValue("1");
            variable.setEvaluateName("x");
            assertRequestSentOffTheEDT("setVariable", requests, () -> setValue(new DAPValue(frame, variable, 3)));
            assertRequestSentOffTheEDT("setExpression", requests, () -> setValue(new DAPValue(frame, variable, null)));

            assertRequestSentOffTheEDT("evaluate", requests, () -> client.evaluateConsoleLine("x", frame.getFrameId()));
        } finally {
            client.setRequestExecutor(AppExecutorUtil.getAppExecutorService());
        }
        assertEquals(List.of("evaluate", "setVariable", "setExpression", "evaluate"), server.requests);
    }

    /**
     * Runs the given action on the EDT, which must leave its request in the given queue, unsent, and then sends the
     * request, and waits for the DAP server to get it.
     */
    private void assertRequestSentOffTheEDT(@NotNull String request,
                                            @NotNull Queue<Runnable> requests,
                                            @NotNull Runnable action) {
        assertTrue(ApplicationManager.getApplication().isDispatchThread());
        int sent = server.requests.size();
        action.run();
        assertEquals("The EDT must leave '" + request + "' to another thread", 1, requests.size());
        assertEquals("'" + request + "' must not be sent yet", sent, server.requests.size());
        send(requests);
        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets '" + request + "'",
                () -> server.requests.size() > sent && request.equals(server.requests.get(sent)), BOUND_SECONDS);
    }

    /**
     * Writes a request of the stop on a thread of the application's pool, held in its write as by a debug adapter which
     * doesn't read its input, runs the given action, which resumes the program, on the EDT, which must return while the
     * request is still held, and then lets the request be written: the DAP server must get it before the request of the
     * action, and the program must stop again, unless the action is Resume Program.
     */
    private void assertResumesWithoutWaiting(@NotNull String request, @NotNull Runnable action) throws Exception {
        assertTrue(ApplicationManager.getApplication().isDispatchThread());
        var frame = stopFrame();
        assertNotNull(frame);
        var client = frame.getClient();
        var dapServer = client.getDebugProtocolServer();
        assertNotNull(dapServer);
        var writing = new CountDownLatch(1);
        var mayWrite = new CountDownLatch(1);
        var held = ApplicationManager.getApplication().executeOnPooledThread(() ->
                client.sendInExecutionEpoch(frame, () -> {
                    writing.countDown();
                    try {
                        assertTrue(mayWrite.await(BOUND_SECONDS, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        java.lang.Thread.currentThread().interrupt();
                    }
                    var args = new EvaluateArguments();
                    args.setExpression("x");
                    args.setFrameId(frame.getFrameId());
                    return dapServer.evaluate(args);
                }));
        assertTrue("the request of the stop is written: " + whatTheSessionSaw(null) + ", the frame's epoch "
                + frame.getExecutionEpoch(), writing.await(BOUND_SECONDS, TimeUnit.SECONDS));
        // Lets the request go after a while, so that an action which waits for it on the EDT returns, too late
        var release = AppExecutorUtil.getAppScheduledExecutorService().schedule(mayWrite::countDown, 10,
                TimeUnit.SECONDS);
        XSuspendContext before = session.getSuspendContext();
        int sent = server.requests.size();
        try {
            action.run();
            assertEquals("'" + request + "' must not wait on the EDT for the request of the stop which is written (#2651)",
                    1, mayWrite.getCount());
        } finally {
            mayWrite.countDown();
            release.cancel(false);
        }
        held.get(BOUND_SECONDS, TimeUnit.SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets '" + request + "'",
                () -> server.requests.size() >= sent + 2, BOUND_SECONDS);
        assertEquals("the request of the stop is written before '" + request + "'", List.of("evaluate", request),
                server.requests.subList(sent, sent + 2));
        if (!"continue".equals(request)) {
            PlatformTestUtil.waitWithEventsDispatching(() -> "the program stops again after '" + request + "': "
                            + whatTheSessionSaw(before),
                    () -> isStopped() && session.getSuspendContext() != before, BOUND_SECONDS);
        }
    }

    /**
     * Sets the given value as "Set Value…" does once the user typed a new value and pressed Enter.
     */
    private static void setValue(@NotNull DAPValue value) {
        XValueModifier modifier = value.getModifier();
        assertNotNull("\"Set Value…\" is offered", modifier);
        modifier.setValue(new XExpressionImpl("2", null, null, EvaluationMode.EXPRESSION),
                new XValueModifier.XModificationCallback() {
                    @Override
                    public void valueModified() {
                    }

                    @Override
                    public void errorOccurred(@NotNull String errorMessage) {
                    }
                });
    }

    /**
     * Runs the given action on the EDT, which must leave its request in the given queue, unsent, and then sends the
     * request, and waits for the program to stop again.
     */
    private void assertSentOffTheEDT(@NotNull String request,
                                     @NotNull Queue<Runnable> requests,
                                     @NotNull Runnable action) {
        assertTrue(ApplicationManager.getApplication().isDispatchThread());
        XSuspendContext before = session.getSuspendContext();
        int sent = server.requests.size();
        action.run();
        assertEquals("The EDT must leave '" + request + "' to another thread", 1, requests.size());
        assertEquals("'" + request + "' must not be sent yet", sent, server.requests.size());
        send(requests);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the DAP server gets '" + request + "' and the program stops "
                        + "again: " + whatTheSessionSaw(before),
                () -> server.requests.contains(request) && isStopped() && session.getSuspendContext() != before,
                BOUND_SECONDS);
    }

    /**
     * Sends the request in the given queue on a thread of the application's pool.
     */
    private static void send(@NotNull Queue<Runnable> requests) {
        var request = requests.poll();
        assertNotNull(request);
        AppExecutorUtil.getAppExecutorService().execute(request);
    }

    /**
     * Starts debugging, attached to a new {@link ActionServer}, and waits for the program to stop.
     */
    private void debug() throws Exception {
        server = new ActionServer();
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("actions", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setDapParameters("{}");
        // the debug process connects to the DAP server in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the program stops", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return isStopped();
        }, BOUND_SECONDS);
    }

    /**
     * Says what the DAP server got and where the session is, for the message of a wait which timed out (#2683): the
     * requests in order, whether the session is suspended, whether its suspend context is still the given one, and
     * its current frame and the top frame of its suspend context.
     */
    private @NotNull String whatTheSessionSaw(@Nullable XSuspendContext before) {
        XSuspendContext context = session.getSuspendContext();
        XExecutionStack stack = context != null ? context.getActiveExecutionStack() : null;
        XStackFrame top = stack != null ? stack.getTopFrame() : null;
        return "the DAP server got " + server.requests + ", the session is " + (session.isSuspended() ? "" : "not ")
                + "suspended, its suspend context is " + (context == null ? "none" : context == before ? "the one before"
                : "another one") + ", its current frame is " + describe(session.getCurrentStackFrame())
                + ", the top frame of its suspend context is " + describe(top);
    }

    private static @NotNull String describe(@Nullable XStackFrame frame) {
        return frame instanceof DAPStackFrame dapFrame
                ? "frame " + dapFrame.getFrameId() + " of epoch " + dapFrame.getExecutionEpoch() : String.valueOf(frame);
    }

    /**
     * Returns true when the session is suspended at a stop of the program, with a frame of the DAP server
     * ({@link #stopFrame()}).
     */
    private boolean isStopped() {
        return session != null && session.isSuspended() && stopFrame() != null;
    }

    /**
     * Returns the frame of the program's stop: the top frame of the active stack of the session's suspend context, which
     * has the execution epoch of that stop. Not the session's current stack frame, which IntelliJ sets after it
     * publishes the suspend context (XDebugSessionImpl.updateSuspendContext), and which its Frames view can leave at a
     * frame of the stop before (#2460): the epoch of that frame has ended, and the test would wait for its requests,
     * which are not sent (#2683).
     */
    private @Nullable DAPStackFrame stopFrame() {
        XSuspendContext context = session != null ? session.getSuspendContext() : null;
        XExecutionStack stack = context != null ? context.getActiveExecutionStack() : null;
        return stack != null && stack.getTopFrame() instanceof DAPStackFrame frame ? frame : null;
    }

    /**
     * A DAP server of a program with one thread, stopped in one frame, which stops again after each step, Step Back,
     * Reverse Continue, restart of the frame and pause, and runs after 'continue'. It keeps the names of these requests,
     * in the order it received them.
     */
    private static class ActionServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final List<String> requests = new CopyOnWriteArrayList<>();
        private volatile IDebugProtocolClient client;

        ActionServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var accept = new java.lang.Thread(() -> {
                try {
                    var socket = serverSocket.accept();
                    var launcher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream());
                    client = launcher.getRemoteProxy();
                    launcher.startListening();
                } catch (IOException e) {
                    // closed by the test
                }
            }, "DAP server of the actions");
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
            capabilities.setSupportsStepBack(true);
            capabilities.setSupportsRestartFrame(true);
            capabilities.setSupportsSetVariable(true);
            capabilities.setSupportsSetExpression(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> stop(StoppedEventArgumentsReason.PAUSE));
        }

        @Override
        public CompletableFuture<Void> next(NextArguments args) {
            return stopsAgain("next", StoppedEventArgumentsReason.STEP);
        }

        @Override
        public CompletableFuture<Void> stepIn(StepInArguments args) {
            return stopsAgain("stepIn", StoppedEventArgumentsReason.STEP);
        }

        @Override
        public CompletableFuture<Void> stepOut(StepOutArguments args) {
            return stopsAgain("stepOut", StoppedEventArgumentsReason.STEP);
        }

        @Override
        public CompletableFuture<Void> stepBack(StepBackArguments args) {
            return stopsAgain("stepBack", StoppedEventArgumentsReason.STEP);
        }

        @Override
        public CompletableFuture<Void> reverseContinue(ReverseContinueArguments args) {
            return stopsAgain("reverseContinue", StoppedEventArgumentsReason.BREAKPOINT);
        }

        @Override
        public CompletableFuture<Void> restartFrame(RestartFrameArguments args) {
            // The reason that DAP gives a restarted frame, which LSP4J has no constant for
            return stopsAgain("restartFrame", "restart");
        }

        @Override
        public CompletableFuture<Void> pause(PauseArguments args) {
            return stopsAgain("pause", StoppedEventArgumentsReason.PAUSE);
        }

        @Override
        public CompletableFuture<ContinueResponse> continue_(ContinueArguments args) {
            requests.add("continue");
            var response = new ContinueResponse();
            response.setAllThreadsContinued(true);
            return CompletableFuture.completedFuture(response);
        }

        /**
         * Keeps the given request, and answers it, after which the program stops again with the given reason.
         */
        private CompletableFuture<Void> stopsAgain(@NotNull String request, @NotNull String reason) {
            requests.add(request);
            return CompletableFuture.completedFuture(null).thenRun(() -> stop(reason));
        }

        private void stop(String reason) {
            var stopped = new StoppedEventArguments();
            stopped.setReason(reason);
            stopped.setThreadId(1);
            stopped.setAllThreadsStopped(true);
            client.stopped(stopped);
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
            frame.setId(7);
            frame.setName("run");
            frame.setLine(5);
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
            requests.add("evaluate");
            var response = new EvaluateResponse();
            response.setResult("1");
            response.setVariablesReference(0);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<SetVariableResponse> setVariable(SetVariableArguments args) {
            requests.add("setVariable");
            var response = new SetVariableResponse();
            response.setValue(args.getValue());
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<SetExpressionResponse> setExpression(SetExpressionArguments args) {
            requests.add("setExpression");
            var response = new SetExpressionResponse();
            response.setValue(args.getValue());
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
