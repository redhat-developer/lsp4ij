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
package com.redhat.devtools.lsp4ij.dap.stepping;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.DAPSuspendContext;
import com.redhat.devtools.lsp4ij.dap.client.DAPThreadRunState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.CapabilitiesEventArguments;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.NextArguments;
import org.eclipse.lsp4j.debug.ReverseContinueArguments;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.StackTraceResponse;
import org.eclipse.lsp4j.debug.StepBackArguments;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.UnaryOperator;

/**
 * Step Back and Reverse Continue in a debug session, against a DAP server in the test's process which the session
 * attaches to, and which announces that it supports stepping back once the program runs, as CodeLLDB and Delve do. The
 * actions follow Step Out in the toolbar of the session, and are shown only when the DAP server supports them. They
 * send 'stepBack' and 'reverseContinue' for the stopped thread; the session runs once the DAP server has answered, and
 * the 'stopped' event which follows suspends it where the program stopped. A request which the DAP server refuses
 * leaves the session suspended where it was.
 */
public class DAPReverseDebuggingSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final int MAIN = 3;
    private static final String NO_REVERSE_CONTINUE = "Reverse Continue is not supported. Only \"Step back\" is supported.";

    private ReversingServer server;
    private XDebugSession session;
    private @Nullable DebugAdapterServerDefinition serverDefinition;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (server != null) {
                server.close();
            }
            if (serverDefinition != null) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(serverDefinition);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testStepBackAndReverseContinueRunTheProgramBackwardsWhenTheDAPServerSupportsIt() throws Exception {
        debug(true, false);
        var stepBack = action(DAPStepBackAction.ID, "Step Back");
        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");

        // IntelliJ asks the debug process for the actions of the session's toolbar, which has Step Out
        var stepOut = ActionManager.getInstance().getAction("StepOut");
        assertNotNull("IntelliJ's Step Out action", stepOut);
        var topToolbar = new DefaultActionGroup(stepOut);
        session.getDebugProcess().registerAdditionalActions(new DefaultActionGroup(), topToolbar, new DefaultActionGroup());
        assertEquals("The actions of the toolbar", List.of(stepOut, stepBack, reverseContinue),
                Arrays.asList(topToolbar.getChildActionsOrStubs()));
        assertTrue("Step Back is shown and enabled while the program is stopped",
                update(stepBack).getPresentation().isEnabledAndVisible());
        assertTrue("Reverse Continue is shown and enabled while the program is stopped",
                update(reverseContinue).getPresentation().isEnabledAndVisible());

        var client = ((DAPSuspendContext) session.getSuspendContext()).getClient();
        stepBack.actionPerformed(update(stepBack));
        var stepBackArgs = (StepBackArguments) request();
        assertEquals("The thread which steps back", MAIN, stepBackArgs.getThreadId());
        assertNull(stepBackArgs.getGranularity());
        assertNull(stepBackArgs.getSingleThread());
        waitUntilResumed("once the DAP server answered Step Back");
        // The Threads tab shows the thread running once the DAP server accepted Step Back, as for a step
        PlatformTestUtil.waitWithEventsDispatching("the thread shows running once the DAP server accepted Step Back",
                () -> client.getThreadRunStates().getState(MAIN) == DAPThreadRunState.RUNNING, BOUND_SECONDS);
        var running = update(stepBack).getPresentation();
        assertTrue("Step Back is shown while the program runs", running.isVisible());
        assertFalse("Step Back is disabled while the program runs", running.isEnabled());
        server.stop(StoppedEventArgumentsReason.STEP);
        waitUntilStoppedAt(2, "where the thread stepped back to");

        reverseContinue.actionPerformed(update(reverseContinue));
        var reverseContinueArgs = (ReverseContinueArguments) request();
        assertEquals("The thread of the stop which the program runs backwards from", MAIN, reverseContinueArgs.getThreadId());
        assertNull(reverseContinueArgs.getSingleThread());
        waitUntilResumed("once the DAP server answered Reverse Continue");
        // The program ran back to the start of its recording
        server.stop(StoppedEventArgumentsReason.ENTRY);
        waitUntilStoppedAt(3, "where the program stopped running backwards");
    }

    public void testStepBackAndReverseContinueResumeOnlyTheCurrentThreadOnceStepOnlyTheCurrentThreadIsSelected() throws Exception {
        debug(true, false);
        ((DAPDebugProcess) session.getDebugProcess()).setStepOnlyCurrentThread(true);

        var stepBack = action(DAPStepBackAction.ID, "Step Back");
        stepBack.actionPerformed(update(stepBack));
        assertEquals(Boolean.TRUE, ((StepBackArguments) request()).getSingleThread());
        waitUntilResumed("once the DAP server answered Step Back");
        server.stop(StoppedEventArgumentsReason.STEP);
        waitUntilStoppedAt(2, "where the thread stepped back to");

        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");
        reverseContinue.actionPerformed(update(reverseContinue));
        assertEquals(Boolean.TRUE, ((ReverseContinueArguments) request()).getSingleThread());
        waitUntilResumed("once the DAP server answered Reverse Continue");
    }

    public void testARefusedReverseContinueLeavesTheSessionSuspendedWhereItWas() throws Exception {
        debug(true, true);
        var resumed = new AtomicInteger();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionResumed() {
                resumed.incrementAndGet();
            }
        }, getTestRootDisposable());
        var context = (DAPSuspendContext) session.getSuspendContext();
        var client = context.getClient();

        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");
        reverseContinue.actionPerformed(update(reverseContinue));
        assertInstanceOf(request(), ReverseContinueArguments.class);
        // The execution epoch of the stop ended before the request was sent, and is the current one again once the
        // refusal is handled: the values of the stop can still be set
        PlatformTestUtil.waitWithEventsDispatching("the execution epoch of the stop is the current one again, once the DAP server refused Reverse Continue",
                () -> client.getExecutionEpoch() == context.getExecutionEpoch(), BOUND_SECONDS);
        assertTrue("The session stays suspended", session.isSuspended());
        assertSame("The session stays at the stop where it was", context, session.getSuspendContext());
        assertEquals(1, currentFrameId());
        assertEquals("The times the session resumed", 0, resumed.get());
        assertEquals("The Threads tab still shows the thread stopped", DAPThreadRunState.STOPPED,
                client.getThreadRunStates().getState(MAIN));

        // Step Back still runs from there
        var stepBack = action(DAPStepBackAction.ID, "Step Back");
        stepBack.actionPerformed(update(stepBack));
        assertInstanceOf(request(), StepBackArguments.class);
        waitUntilResumed("once the DAP server answered Step Back");
        server.stop(StoppedEventArgumentsReason.STEP);
        waitUntilStoppedAt(2, "where the thread stepped back to");
    }

    public void testReverseContinueRefusedTwiceLeavesTheSessionSuspendedWithTheExecutionEpochOfItsStop() throws Exception {
        debug(true, true);
        server.holdsAnswers = true;
        var context = (DAPSuspendContext) session.getSuspendContext();
        var client = context.getClient();
        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");

        reverseContinue.actionPerformed(update(reverseContinue));
        assertInstanceOf(request(), ReverseContinueArguments.class);
        // The session stays suspended until the DAP server answers, so that Reverse Continue can be performed again
        assertTrue("Reverse Continue is still enabled while the DAP server hasn't answered",
                update(reverseContinue).getPresentation().isEnabled());
        reverseContinue.actionPerformed(update(reverseContinue));
        assertInstanceOf(request(), ReverseContinueArguments.class);
        // The DAP server refuses both, in order. The client handles a refusal on the thread of LSP4J, in the order of
        // the answers, or, when the DAP server answered before the thread which sent the request chained its handling
        // to it, on that thread, later: a later answer doesn't tell that both were handled. Each handling prints why
        // the DAP server refused once it has made the execution epoch of the stop the current one again, if it does
        server.answer();
        server.answer();
        var refusal = DAPBundle.message("dap.stepping.reverseContinue.failed", NO_REVERSE_CONTINUE);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows \"" + refusal + "\" twice, not:\n"
                        + getConsoleText(),
                () -> getConsoleText().lines().filter(refusal::equals).count() == 2, BOUND_SECONDS);

        assertEquals("The execution epoch of the stop is the current one again: the values of the stop can still be set",
                context.getExecutionEpoch(), client.getExecutionEpoch());
        assertSame("The session stays at the stop where it was", context, session.getSuspendContext());
        assertEquals("The Threads tab still shows the thread stopped", DAPThreadRunState.STOPPED,
                client.getThreadRunStates().getState(MAIN));
    }

    public void testAStopWhichTheDAPServerSendsBeforeItAnswersReverseContinueShowsTheThreadStopped() throws Exception {
        debug(true, false);
        server.stopsBeforeAnswering = true;
        var client = ((DAPSuspendContext) session.getSuspendContext()).getClient();
        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");

        reverseContinue.actionPerformed(update(reverseContinue));
        assertInstanceOf(request(), ReverseContinueArguments.class);
        waitUntilStoppedAt(2, "where the program stopped running backwards");

        // The answer, which the client handled after the 'stopped' event, doesn't show the thread running, which would
        // also show "running" instead of its frames in the Frames view of the stop
        assertEquals("The Threads tab shows the thread which stopped as stopped", DAPThreadRunState.STOPPED,
                client.getThreadRunStates().getState(MAIN));
    }

    public void testAnAnswerToReverseContinueHandledOnTheEDTWhileTheStopSentBeforeItSuspendsTheSessionLeavesItSuspendedThere() throws Exception {
        // The EDT, which sends Reverse Continue, handles the answer itself: the client returns the request only once
        // LSP4J has handled the answer, after the 'stopped' event which the DAP server sent first, as a busy EDT finds it
        debugHandingAnswersOver();
        server.stopsBeforeAnswering = true;
        var client = ((DAPSuspendContext) session.getSuspendContext()).getClient();
        // The stop suspends the session once the DAP server gives the frames of the stop, which it holds
        var frames = new CompletableFuture<Void>();
        server.stackTraces = frames;
        var suspendedAtTheStop = new CompletableFuture<Void>();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionPaused() {
                if (stopFrameId() == 2) {
                    suspendedAtTheStop.complete(null);
                }
            }

            @Override
            public void beforeSessionResume() {
                // The answer resumes the session, which it found still suspended where Reverse Continue was performed:
                // the stop suspends it meanwhile, on the thread which gets the frames
                frames.complete(null);
                waitFor(suspendedAtTheStop, "the stop suspends the session while the answer resumes it");
            }
        }, getTestRootDisposable());
        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");

        reverseContinue.actionPerformed(update(reverseContinue));
        assertInstanceOf(request(), ReverseContinueArguments.class);
        // The answer is handled: the stop suspends the session, unless it did while the answer resumed it
        frames.complete(null);
        PlatformTestUtil.waitWithEventsDispatching("the stop suspends the session", suspendedAtTheStop::isDone, BOUND_SECONDS);

        // The answer, which came after the stop, leaves the session as the stop suspended it
        waitUntilStoppedAt(2, "where the program stopped running backwards");
        assertEquals("The Threads tab shows the thread which stopped as stopped", DAPThreadRunState.STOPPED,
                client.getThreadRunStates().getState(MAIN));
    }

    public void testAStopHandledWhileTheAnswerToReverseContinueResumesTheSessionOnTheEDTSuspendsTheSessionOnceItResumed() throws Exception {
        // The EDT, which sends Reverse Continue, handles the answer itself, as a busy EDT finds it: the client returns
        // the request only once LSP4J has handled the answer, which the DAP server sends before the 'stopped' event
        debugHandingAnswersOver();
        var client = (HandingAnswersOverClient) ((DAPSuspendContext) session.getSuspendContext()).getClient();
        var stopHandled = new CompletableFuture<Void>();
        var stopSent = new AtomicBoolean();
        var events = new CopyOnWriteArrayList<String>();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void beforeSessionResume() {
                if (!stopSent.compareAndSet(false, true)) {
                    return;
                }
                // The answer resumes the session, which it found still suspended where Reverse Continue was performed:
                // the program stops meanwhile, and the client handles the stop on the thread which gets its frames
                client.signalOnceTheNextStopIsHandled(stopHandled);
                server.stop(StoppedEventArgumentsReason.ENTRY);
                waitFor(stopHandled, "the client handles the stop while the answer resumes the session");
            }

            @Override
            public void sessionResumed() {
                events.add("resumed");
            }

            @Override
            public void sessionPaused() {
                events.add("suspended in the frame " + stopFrameId());
            }
        }, getTestRootDisposable());
        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");

        reverseContinue.actionPerformed(update(reverseContinue));
        assertInstanceOf(request(), ReverseContinueArguments.class);
        PlatformTestUtil.waitWithEventsDispatching("the session resumes, and is suspended at the stop",
                () -> events.size() >= 2, BOUND_SECONDS);

        // The answer resumed the session, and the stop suspended it then, rather than the other way round
        assertEquals(List.of("resumed", "suspended in the frame 2"), events);
        waitUntilStoppedAt(2, "where the program stopped running backwards");
        assertEquals("The Threads tab shows the thread which stopped as stopped", DAPThreadRunState.STOPPED,
                client.getThreadRunStates().getState(MAIN));
    }

    public void testStepBackAndReverseContinueAreHiddenWhenTheDAPServerDoesNotSupportStepBack() throws Exception {
        debug(false, false);
        var stepBack = action(DAPStepBackAction.ID, "Step Back");
        var reverseContinue = action(DAPReverseContinueAction.ID, "Reverse Continue");
        assertFalse("Step Back is hidden", update(stepBack).getPresentation().isVisible());
        assertFalse("Reverse Continue is hidden", update(reverseContinue).getPresentation().isVisible());

        // Performed anyway, they send nothing: the next request which the DAP server gets is the step which follows
        stepBack.actionPerformed(update(stepBack));
        reverseContinue.actionPerformed(update(reverseContinue));
        assertTrue("The session stays suspended", session.isSuspended());
        session.stepOver(false);
        assertInstanceOf(request(), NextArguments.class);
    }

    /**
     * Starts debugging, attached to a new {@link ReversingServer}, and waits for the program to stop.
     */
    private void debug(boolean supportsStepBack, boolean refusesReverseContinue) throws Exception {
        debug(supportsStepBack, refusesReverseContinue, null);
    }

    /**
     * Starts debugging, as {@link #debug(boolean, boolean)} does, with the client of the
     * {@link HandingAnswersOverServerDefinition}: the DAP server supports stepping back, and accepts Reverse Continue.
     */
    private void debugHandingAnswersOver() throws Exception {
        serverDefinition = new HandingAnswersOverServerDefinition();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(serverDefinition);
        debug(true, false, serverDefinition.getId());
    }

    /**
     * Starts debugging, attached to a new {@link ReversingServer}, with the debug adapter of the given id, or the
     * default one, and waits for the session to be suspended where the program first stopped, and for IntelliJ to have
     * told the listeners of the session that it paused there, so that a listener which the test adds from then on
     * isn't told of that pause.
     */
    private void debug(boolean supportsStepBack, boolean refusesReverseContinue, @Nullable String serverId) throws Exception {
        server = new ReversingServer(supportsStepBack, refusesReverseContinue);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("reversing", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        if (serverId != null) {
            configuration.setServerId(serverId);
        }
        // the debug process connects to the DAP server in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the session starts, and the DAP server is configured", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && server.configured;
        }, BOUND_SECONDS);
        // IntelliJ tells the listeners of the session that it paused only after the session shows the stop, on the
        // thread which suspended it: a listener which a test adds once the stop shows may still be told of it, as of a
        // newer pause. So the program first stops once a listener of the session is there, and the test goes on once
        // IntelliJ has told it: a listener added from then on isn't told of that pause
        var firstPause = new CompletableFuture<Void>();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionPaused() {
                firstPause.complete(null);
            }
        }, getTestRootDisposable());
        server.stop(StoppedEventArgumentsReason.PAUSE);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the program stops, the session is suspended where it stopped, "
                        + "in the frame 1, and IntelliJ has told the listeners of the session that it paused there; "
                        + "IntelliJ has " + (firstPause.isDone() ? "" : "not ") + "told them, and " + describeSuspension(),
                () -> firstPause.isDone() && isSuspendedAt(1), BOUND_SECONDS);
    }

    /**
     * Returns the frame of the stop where the session is suspended: the top frame of the active stack of its suspend
     * context, which suspends the session there, rather than its current frame, which IntelliJ's Frames view can set
     * meanwhile, on the EDT, to a frame of the stop before, as the session doesn't check that the frame is one of its
     * stop (XDebugSessionImpl.setCurrentStackFrame).
     */
    private int stopFrameId() {
        var context = session.getSuspendContext();
        var stack = context != null ? context.getActiveExecutionStack() : null;
        return stack != null && stack.getTopFrame() instanceof DAPStackFrame frame ? frame.getFrameId() : -1;
    }

    private int currentFrameId() {
        return session.getCurrentStackFrame() instanceof DAPStackFrame frame ? frame.getFrameId() : -1;
    }

    /**
     * Waits until the session is no longer suspended, and has cleared the frames of its stop, as after a step.
     */
    private void waitUntilResumed(@NotNull String after) {
        PlatformTestUtil.waitWithEventsDispatching("the session resumes " + after + ", and clears the frames of its stop",
                () -> !session.isSuspended() && session.getCurrentStackFrame() == null, BOUND_SECONDS);
    }

    /**
     * Waits until the session is suspended in the frame of the given stop of the program, counted from 1.
     */
    private void waitUntilStoppedAt(int stop, @NotNull String where) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the session is suspended " + where + ", in the frame " + stop
                + "; " + describeSuspension(), () -> isSuspendedAt(stop), BOUND_SECONDS);
    }

    /**
     * Returns whether the session is suspended at the given stop of the program, counted from 1: at the stop whose top
     * frame is the frame of that stop ({@link #stopFrameId()}). Not its current frame, which the Frames view can leave
     * at a frame of the stop before (#2460): the Frames view selects that frame on the EDT, and when it does so once the
     * session has made the top frame of the next stop its current frame, but before the session tells the Frames view
     * that it paused there, the Frames view takes the stack of the stop before as the one to show
     * (XFramesView.processSessionEvent), and doesn't select the top frame of the next stop.
     */
    private boolean isSuspendedAt(int stop) {
        return session.isSuspended() && stopFrameId() == stop;
    }

    /**
     * Returns the text which the console of the debug session shows.
     */
    private @NotNull String getConsoleText() {
        var console = (ConsoleViewImpl) session.getConsoleView();
        if (console == null) {
            return "";
        }
        // The console's editor exists once its component does
        console.getComponent();
        console.flushDeferredText();
        var editor = console.getEditor();
        return editor != null ? editor.getDocument().getText() : "";
    }

    /**
     * Describes where the session is, for the message of a wait which fails: whether it is suspended, the top frame of
     * the stop where it is, and its current frame.
     */
    private @NotNull String describeSuspension() {
        return "the session is " + (session.isSuspended() ? "" : "not ") + "suspended, at a stop whose top frame is "
                + frameName(stopFrameId()) + ", and its current frame is " + frameName(currentFrameId());
    }

    private static @NotNull String frameName(int frameId) {
        return frameId != -1 ? "the frame " + frameId : "none";
    }

    /**
     * Returns the arguments of the next request which the DAP server received, other than those which describe the
     * program.
     */
    private @NotNull Object request() throws InterruptedException {
        PlatformTestUtil.waitWithEventsDispatching("the DAP server receives a request which resumes the program",
                () -> !server.requests.isEmpty(), BOUND_SECONDS);
        return server.requests.take();
    }

    /**
     * Waits for the given future without dispatching events, as on the thread which handles an answer of the DAP server.
     */
    private static void waitFor(@NotNull CompletableFuture<?> future, @NotNull String what) {
        try {
            future.get(BOUND_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException | ExecutionException | TimeoutException e) {
            throw new AssertionError(what, e);
        }
    }

    private static @NotNull AnAction action(@NotNull String id, @NotNull String text) {
        var action = ActionManager.getInstance().getAction(id);
        assertInstanceOf(action, DAPReverseExecutionAction.class);
        assertEquals(text, action.getTemplatePresentation().getText());
        return action;
    }

    private @NotNull AnActionEvent update(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, SimpleDataContext.getSimpleContext(XDebugSession.DATA_KEY, session));
        action.update(event);
        return event;
    }

    /**
     * A DAP server of a program with one thread, which the test stops, first once the configuration is done. At its
     * n-th stop, counted from 1, the thread is in the frame n. It supports single thread execution requests, and, when
     * asked to, announces that it supports stepping back once the configuration is done, as CodeLLDB and Delve announce
     * it once the program runs on rr.
     */
    private static class ReversingServer implements IDebugProtocolServer {

        private final boolean supportsStepBack;
        private final boolean refusesReverseContinue;
        private final ServerSocket serverSocket;
        private final AtomicInteger stops = new AtomicInteger();
        // The arguments of the requests which resume the program
        private final LinkedBlockingQueue<Object> requests = new LinkedBlockingQueue<>();
        // The answers to Reverse Continue which the DAP server holds, in the order of the requests
        private final LinkedBlockingQueue<CompletableFuture<Void>> heldAnswers = new LinkedBlockingQueue<>();
        private volatile IDebugProtocolClient client;
        // Set once the configuration is done, and the DAP server announced that it supports stepping back if it does:
        // the program first stops when the test says
        private volatile boolean configured;
        // Set by the test: the DAP server answers Reverse Continue only when the test says so (answer())
        volatile boolean holdsAnswers;
        // Set by the test: the DAP server sends the 'stopped' event of Reverse Continue before it answers, which DAP
        // allows, as it orders only the answer to a step before the 'stopped' event
        volatile boolean stopsBeforeAnswering;
        // Set by the test: the DAP server gives the frames of the thread once this future completes
        volatile @Nullable CompletableFuture<Void> stackTraces;

        ReversingServer(boolean supportsStepBack, boolean refusesReverseContinue) throws IOException {
            this.supportsStepBack = supportsStepBack;
            this.refusesReverseContinue = refusesReverseContinue;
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
            }, "Reversing DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        /**
         * Gives the answer to the oldest Reverse Continue which the DAP server holds.
         */
        void answer() {
            var answer = heldAnswers.poll();
            assertNotNull("A Reverse Continue whose answer the DAP server holds", answer);
            answer.complete(null);
        }

        /**
         * Sends that the thread stopped, with the given reason.
         */
        void stop(@NotNull String reason) {
            stops.incrementAndGet();
            var stopped = new StoppedEventArguments();
            stopped.setReason(reason);
            stopped.setThreadId(MAIN);
            stopped.setAllThreadsStopped(true);
            client.stopped(stopped);
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsSingleThreadExecutionRequests(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> {
                if (supportsStepBack) {
                    var capabilities = new Capabilities();
                    capabilities.setSupportsStepBack(true);
                    var event = new CapabilitiesEventArguments();
                    event.setCapabilities(capabilities);
                    client.capabilities(event);
                }
                configured = true;
            });
        }

        @Override
        public CompletableFuture<Void> stepBack(StepBackArguments args) {
            requests.add(args);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> reverseContinue(ReverseContinueArguments args) {
            // As rdbg answers, when it refuses
            CompletableFuture<Void> answer = refusesReverseContinue ?
                    CompletableFuture.failedFuture(new ResponseErrorException(
                            new ResponseError(ResponseErrorCode.RequestFailed, NO_REVERSE_CONTINUE, null))) :
                    CompletableFuture.completedFuture(null);
            if (!holdsAnswers) {
                requests.add(args);
                if (stopsBeforeAnswering) {
                    // The program ran back to the start of its recording
                    stop(StoppedEventArgumentsReason.ENTRY);
                }
                return answer;
            }
            // Held before the test sees the request
            var held = new CompletableFuture<Void>();
            heldAnswers.add(held);
            requests.add(args);
            return held.thenCompose(given -> answer);
        }

        @Override
        public CompletableFuture<Void> next(NextArguments args) {
            requests.add(args);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var thread = new Thread();
            thread.setId(MAIN);
            thread.setName("main");
            var response = new ThreadsResponse();
            response.setThreads(new Thread[]{thread});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<StackTraceResponse> stackTrace(StackTraceArguments args) {
            var frame = new StackFrame();
            frame.setId(stops.get());
            frame.setName("run");
            frame.setLine(stops.get());
            var response = new StackTraceResponse();
            response.setStackFrames(new StackFrame[]{frame});
            response.setTotalFrames(1);
            var given = stackTraces;
            return given != null ? given.thenApply(ignored -> response) : CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<ScopesResponse> scopes(ScopesArguments args) {
            var response = new ScopesResponse();
            response.setScopes(new Scope[0]);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }
    }

    /**
     * A debug adapter whose client handles the answer to Reverse Continue on the thread which sent the request, once
     * LSP4J has handled the answer, and the events before it, on its own thread: as when the DAP server answers before
     * the thread which sends the request, such as the EDT, is done sending it.
     */
    private static class HandingAnswersOverServerDefinition extends DebugAdapterServerDefinition {

        HandingAnswersOverServerDefinition() {
            super("dap-reverse-debugging-test", "Handing answers over");
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            return new DebugAdapterDescriptorFactory() {
                @Override
                public DebugAdapterDescriptor createDebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                                                           @NotNull ExecutionEnvironment environment) {
                    return new DefaultDebugAdapterDescriptor(options, environment, getServerDefinition()) {
                        @Override
                        public @NotNull DAPClient createClient(@NotNull DAPDebugProcess debugProcess,
                                                               @NotNull Map<String, Object> dapParameters,
                                                               boolean isDebug,
                                                               @NotNull DebugMode debugMode,
                                                               @NotNull ServerTrace serverTrace,
                                                               @Nullable DAPClient parentClient) {
                            return new HandingAnswersOverClient(debugProcess, dapParameters, isDebug, debugMode,
                                    serverTrace, parentClient);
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
     * The client of the {@link HandingAnswersOverServerDefinition}: it sends Reverse Continue to the DAP server, and
     * returns the future of the answer only once LSP4J has completed it.
     */
    private static class HandingAnswersOverClient extends DAPClient {

        // Set by the test: completed once the client has handled the next stop with its frames
        private final AtomicReference<@Nullable CompletableFuture<Void>> nextStopHandled = new AtomicReference<>();

        HandingAnswersOverClient(@NotNull DAPDebugProcess debugProcess,
                                 @NotNull Map<String, Object> dapParameters,
                                 boolean isDebug,
                                 @NotNull DebugMode debugMode,
                                 @NotNull ServerTrace serverTrace,
                                 @Nullable DAPClient parentClient) {
            super(debugProcess, dapParameters, isDebug, debugMode, serverTrace, parentClient);
        }

        /**
         * Completes the given future once the client has handled the next stop with its frames: the stage which
         * handles the frames of the next 'stackTrace', on the default executor, has run, whether it suspended the
         * session or left that to the thread which resumes it.
         */
        void signalOnceTheNextStopIsHandled(@NotNull CompletableFuture<Void> handled) {
            nextStopHandled.set(handled);
        }

        @Override
        protected Launcher<? extends IDebugProtocolServer> createLauncher(UnaryOperator<MessageConsumer> wrapper,
                                                                          InputStream in, OutputStream out,
                                                                          ExecutorService threadPool) {
            var launcher = super.createLauncher(wrapper, in, out, threadPool);
            var server = launcher.getRemoteProxy();
            var handingAnswersOver = (IDebugProtocolServer) Proxy.newProxyInstance(IDebugProtocolServer.class.getClassLoader(),
                    new Class<?>[]{IDebugProtocolServer.class}, (proxy, method, args) -> {
                        if (method.getDeclaringClass() == Object.class) {
                            return switch (method.getName()) {
                                case "equals" -> proxy == args[0];
                                case "hashCode" -> System.identityHashCode(proxy);
                                default -> "Handing answers over: " + server;
                            };
                        }
                        Object result;
                        try {
                            result = method.invoke(server, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                        if ("reverseContinue".equals(method.getName())) {
                            waitFor(((CompletableFuture<?>) result).handle((answer, error) -> null),
                                    "the DAP server answers Reverse Continue");
                        }
                        if ("stackTrace".equals(method.getName())) {
                            var handled = nextStopHandled.getAndSet(null);
                            if (handled != null) {
                                return signalling((CompletableFuture<?>) result, handled);
                            }
                        }
                        return result;
                    });
            return new Launcher<IDebugProtocolServer>() {
                @Override
                public Future<Void> startListening() {
                    return launcher.startListening();
                }

                @Override
                public IDebugProtocolServer getRemoteProxy() {
                    return handingAnswersOver;
                }

                @Override
                public RemoteEndpoint getRemoteEndpoint() {
                    return launcher.getRemoteEndpoint();
                }
            };
        }

        /**
         * Returns the given answer as a {@link SignallingFuture}, which completes the given future once the stage
         * which handles the answer asynchronously has run.
         */
        private static <T> CompletableFuture<T> signalling(@NotNull CompletableFuture<T> answer,
                                                           @NotNull CompletableFuture<Void> handled) {
            var signalling = new SignallingFuture<T>(handled);
            answer.whenComplete((value, error) -> {
                if (error != null) {
                    signalling.completeExceptionally(error);
                } else {
                    signalling.complete(value);
                }
            });
            return signalling;
        }
    }

    /**
     * A future whose dependent stages which run asynchronously on the default executor, as the client's handling of
     * the frames of a stop does, complete the given future once they have run.
     */
    private static final class SignallingFuture<T> extends CompletableFuture<T> {

        private final CompletableFuture<Void> handled;

        SignallingFuture(@NotNull CompletableFuture<Void> handled) {
            this.handled = handled;
        }

        @Override
        public <U> CompletableFuture<U> newIncompleteFuture() {
            return new SignallingFuture<>(handled);
        }

        @Override
        public Executor defaultExecutor() {
            var executor = super.defaultExecutor();
            return task -> executor.execute(() -> {
                try {
                    task.run();
                } finally {
                    handled.complete(null);
                }
            });
        }
    }
}
