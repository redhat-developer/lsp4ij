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

import com.google.gson.JsonParser;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XValue;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterProcessEnd;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugSessionConsoleText;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.console.DAPConsoleView;
import com.redhat.devtools.lsp4ij.dap.evaluation.DAPGlobalEvaluator;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.StartDebuggingRequestArguments;
import org.eclipse.lsp4j.debug.StartDebuggingRequestArgumentsType;
import org.eclipse.lsp4j.debug.TerminatedEventArguments;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * The sessions of a tree, which a debug adapter starts with 'startDebugging' as vscode-js-debug does for the iframes
 * and the workers of a page, keep the debug session running while one of them is alive, and the last one to terminate
 * stops it. A session whose connection closes without a 'terminated' event ends as if it had sent one.
 */
public class DAPSessionTreeTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for something to happen, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private SessionServer server;
    private XDebugSession session;
    // The debug adapter of a session which starts one, rather than attach to the server
    private @Nullable ProcessHandler adapterProcess;
    // What the console of the session prints, also once IntelliJ disposed it as the session stopped
    private DebugSessionConsoleText consoleText;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (adapterProcess != null) {
                // The project is disposed once the end of the process is told to all its listeners, see
                // DebugAdapterProcessEnd, and the threads which read its output are gone
                PlatformTestUtil.waitWithEventsDispatching("the debug adapter ends with its session",
                        () -> DebugAdapterProcessEnd.isNotified(adapterProcess), BOUND_SECONDS);
                PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                        DAPAttachStartsTheDebugAdapterSessionTest::isConnectionClosed, BOUND_SECONDS);
            }
        } catch (Throwable e) {
            // Not lost under the threads of the server, which the test framework would report instead
            addSuppressedException(e);
        } finally {
            try {
                if (server != null) {
                    server.close();
                }
            } catch (Throwable e) {
                addSuppressedException(e);
            } finally {
                super.tearDown();
            }
        }
    }

    public void testTheDebugSessionKeepsRunningWhenAChildSessionTerminates() throws Exception {
        var root = debug();
        var child = startChildSession(root);

        // As when an iframe or a worker of the page goes away. The client answers with 'disconnect', and closes the
        // connection of the child session once it is answered (#2623): a ping on that connection could lose its answer
        child.terminated();
        waitForDisconnect(child);
        PlatformTestUtil.waitWithEventsDispatching("the client closes the connection of the child session",
                child.listening::isDone, BOUND_SECONDS);
        assertTheDebugSessionKeepsRunning(root);

        root.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testAChildSessionSendsTheRequestWhichTheDebugAdapterAsksFor() throws Exception {
        var root = debug();
        assertEquals("attach", root.startedWith);

        var launched = startChildSession(root, StartDebuggingRequestArgumentsType.LAUNCH);
        assertEquals("launch", launched.startedWith);

        // As debugpy, which has the client attach to each process that the launched program starts (#2947)
        var attached = startChildSession(launched, StartDebuggingRequestArgumentsType.ATTACH);
        assertEquals("attach", attached.startedWith);

        // Without the request, which the protocol requires: as the session which starts it
        assertEquals("launch", startChildSession(launched, null).startedWith);
        root.terminated();
    }

    public void testAChildSessionOfAnAdapterOnItsStandardStreamsConnectsToTheAddressItNames() throws Exception {
        server = new SessionServer();
        Path trace = launchOnStandardStreams(server.getPort());

        var child = nextSession("the child session connects to the address of its configuration");
        PlatformTestUtil.waitWithEventsDispatching("the child session is configured", child.configured::isDone,
                BOUND_SECONDS);
        assertEquals("attach", child.startedWith);
        waitForLine(trace, "startDebugging succeeded");
        // The first session goes on over the standard streams, whose requests are its own
        assertEquals(1, Files.readAllLines(trace).stream().filter("initialize"::equals).count());

        session.stop();
        waitForLine(trace, "disconnect");
        PlatformTestUtil.waitWithEventsDispatching("the client closes the connection of the child session",
                child.listening::isDone, BOUND_SECONDS);
    }

    public void testAChildSessionOfAnAdapterOnItsStandardStreamsWithoutAnAddressIsRefused() throws Exception {
        Path trace = launchOnStandardStreams(0);
        String message = DAPBundle.message("dap.child.session.without.address");

        waitForLine(trace, "startDebugging failed: " + message);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says why: " + console(),
                () -> console().contains(message), BOUND_SECONDS);
        assertFalse("the debug session keeps running", getDebugProcess().isStopping());
        assertEquals(1, Files.readAllLines(trace).stream().filter("initialize"::equals).count());
    }

    /**
     * Launches a program with a {@link StdioChildSessionAdapter}, whose child session gets the given port, and returns
     * the file where it records what it gets, once the debug session started.
     */
    private @NotNull Path launchOnStandardStreams(int port) throws Exception {
        Path trace = getTempDir().createDir().resolve("trace.txt");
        var configuration = createConfiguration();
        configuration.setDebugMode(DebugMode.LAUNCH);
        String classPath = PathManager.getJarPathForClass(StdioChildSessionAdapter.class) + File.pathSeparator
                + PathManager.getJarPathForClass(JsonParser.class);
        Path java = Path.of(System.getProperty("java.home"), "bin", "java");
        configuration.setCommand("\"" + java + "\" -cp \"" + classPath + "\" "
                + StdioChildSessionAdapter.class.getName() + " " + port + " \"" + trace + "\"");
        // As the template of debugpy
        configuration.setAttachAddress("$connect.host");
        configuration.setAttachPort("$connect.port");
        execute(configuration);
        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", this::findSession, BOUND_SECONDS);
        adapterProcess = session.getDebugProcess().getProcessHandler();
        return trace;
    }

    private static void waitForLine(@NotNull Path trace, @NotNull String line) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the debug adapter gets '" + line + "', not only "
                + readLines(trace), () -> readLines(trace).contains(line), BOUND_SECONDS);
    }

    private static @NotNull List<String> readLines(@NotNull Path file) {
        try {
            return Files.exists(file) ? Files.readAllLines(file) : List.of();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void testAChildSessionWhoseStartIsRefusedEndsAndDoesNotKeepTheDebugSessionRunning() throws Exception {
        var root = debug();
        server.refuseAttach = true;

        var answer = root.startChildSession();
        var child = nextSession("the child session connects");

        PlatformTestUtil.waitWithEventsDispatching("the debug adapter gets the error as the answer to 'startDebugging'",
                answer::isCompletedExceptionally, BOUND_SECONDS);
        waitForDisconnect(child);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows the error: " + console(),
                () -> console().contains(Session.ATTACH_ERROR), BOUND_SECONDS);
        assertTheDebugSessionKeepsRunning(root);

        root.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testTheDebugSessionKeepsRunningWhileAChildSessionIsAlive() throws Exception {
        var root = debug();
        var child = startChildSession(root);

        root.terminated();
        assertTheDebugSessionKeepsRunning(root);

        child.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testALiveSessionBelowATerminatedChildKeepsTheDebugSessionRunning() throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var grandchild = startChildSession(child);

        child.terminated();
        root.terminated();
        assertTheDebugSessionKeepsRunning(child, root);

        grandchild.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testAGlobalEvaluationGoesToTheTopmostLiveSessionBelowTheRoot_notToTheSessionOfAWorker() throws Exception {
        var root = debug();
        // As vscode-js-debug starts a session for a process, and one below it for each of its workers
        var process = startChildSession(root);
        var worker = startChildSession(process);
        var otherWorker = startChildSession(process);

        var answer = evaluateGlobally();
        PlatformTestUtil.waitWithEventsDispatching("the session of the process gets the evaluation",
                process.evaluated::isDone, BOUND_SECONDS);
        assertFalse("the root session doesn't get it", root.evaluated.isDone());
        assertFalse("the session of a worker doesn't get it", worker.evaluated.isDone());
        assertFalse("the session of a worker doesn't get it", otherWorker.evaluated.isDone());
        assertAnswered(answer);

        worker.terminated();
        otherWorker.terminated();
        process.terminated();
        root.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testALineTypedInTheConsoleWhileTheProgramRunsGoesToTheSessionOfEvaluateExpression() throws Exception {
        var root = debug();
        // As vscode-js-debug starts a session for a process, and one below it for each of its workers
        var process = startChildSession(root);
        var worker = startChildSession(process);

        typeInTheConsole("1 + 1");

        PlatformTestUtil.waitWithEventsDispatching("the session of the process gets the line", process.evaluated::isDone,
                BOUND_SECONDS);
        assertEquals("1 + 1", process.evaluated.get());
        assertFalse("the root session, which runs no program, doesn't get it (#2679)", root.evaluated.isDone());
        assertFalse("the session of the worker doesn't get it", worker.evaluated.isDone());

        worker.terminated();
        process.terminated();
        root.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testALineTypedInTheConsoleWhileTheProgramRunsInTwoProcessesIsNotSent() throws Exception {
        var root = debug();
        var first = startChildSession(root);
        var second = startChildSession(root);

        typeInTheConsole("1 + 1");

        String ambiguous = DAPBundle.message("dap.evaluation.global.error.ambiguous", 2);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says which session is unknown, console:\n" + console(),
                () -> console().contains(ambiguous), BOUND_SECONDS);
        assertFalse("the root session doesn't get it", root.evaluated.isDone());
        assertFalse(first.evaluated.isDone());
        assertFalse(second.evaluated.isDone());

        first.terminated();
        second.terminated();
        root.terminated();
        waitForTheDebugSessionToStop();
    }

    /**
     * Types the given line in the debug console, as its input handler takes it once the user pressed Enter.
     */
    private void typeInTheConsole(@NotNull String line) {
        var console = (DAPConsoleView) getDebugProcess().createConsole();
        var input = console.getInputHandler();
        assertNotNull("the debug console takes input", input);
        input.accept(line);
    }

    public void testAGlobalEvaluationGoesToALiveSessionBelowATerminatedChild() throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var grandchild = startChildSession(child);

        // As when the session of a process ends while the session of its worker goes on
        child.terminated();
        assertTheDebugSessionKeepsRunning(child);

        var answer = evaluateGlobally();
        PlatformTestUtil.waitWithEventsDispatching("the grandchild session gets the evaluation",
                grandchild.evaluated::isDone, BOUND_SECONDS);
        assertFalse("the root session doesn't get it", root.evaluated.isDone());
        assertFalse("the terminated child session doesn't get it", child.evaluated.isDone());
        assertAnswered(answer);

        grandchild.terminated();
        root.terminated();
        waitForTheDebugSessionToStop();
    }

    public void testAGlobalEvaluationWhichWaitsWhileItsSessionTerminates_isNotSent() throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var evaluator = (DAPGlobalEvaluator) Objects.requireNonNull(getDebugProcess().getEvaluator());
        var childClients = Objects.requireNonNull(evaluator.getRootClient()).getTopmostLiveClients();
        assertSize(1, childClients);
        // The requests of the child session wait, as behind the write of a request to a debug adapter which doesn't read
        // its input (#2646)
        Queue<Runnable> waiting = new ConcurrentLinkedQueue<>();
        DAPClientTestAccess.setRequestExecutor(childClients.get(0), waiting::add);
        // Its connection stays open until the test answers its 'disconnect'
        var disconnectAnswer = new CompletableFuture<Void>();
        child.answerDisconnectWith(disconnectAnswer);
        var outcome = new CompletableFuture<String>();
        evaluator.evaluate("counter++", new XDebuggerEvaluator.XEvaluationCallback() {
            @Override
            public void evaluated(@NotNull XValue result) {
                outcome.complete("evaluated");
            }

            @Override
            public void errorOccurred(@NotNull String errorMessage) {
                outcome.complete(errorMessage);
            }
        }, null);
        assertSize(1, waiting);

        // As the session of a worker which ends while the debug session goes on
        child.terminated();
        waitForDisconnect(child);
        // The request which waited goes now, as the write which held it ends
        for (var request : waiting) {
            ApplicationManager.getApplication().executeOnPooledThread(request).get(BOUND_SECONDS, TimeUnit.SECONDS);
        }

        PlatformTestUtil.waitWithEventsDispatching("the evaluation ends", outcome::isDone, BOUND_SECONDS);
        assertEquals(DAPBundle.message("dap.evaluation.global.error.terminated"), outcome.join());
        assertFalse("an evaluation never reaches a session which has ended, as it could change the program",
                child.evaluated.isDone());
        disconnectAnswer.complete(null);
        assertTheDebugSessionKeepsRunning(root);
    }

    /**
     * Evaluates an expression with the evaluator of the debug process while the program runs: there is no stack
     * frame, so the evaluation is global. Returns the future of its answer, which fails with the error of a refusal.
     */
    private @NotNull CompletableFuture<XValue> evaluateGlobally() {
        var evaluator = getDebugProcess().getEvaluator();
        assertNotNull(evaluator);
        var answer = new CompletableFuture<XValue>();
        evaluator.evaluate("1 + 1", new XDebuggerEvaluator.XEvaluationCallback() {
            @Override
            public void evaluated(@NotNull XValue result) {
                answer.complete(result);
            }

            @Override
            public void errorOccurred(@NotNull String errorMessage) {
                answer.completeExceptionally(new AssertionError("the global evaluation is sent, not refused: " + errorMessage));
            }
        }, null);
        return answer;
    }

    /**
     * Waits until the client has the answer of the debug adapter to the given evaluation, which must not be refused.
     * A test waits for it before it ends the sessions: the server has the request before it answers, and the end of
     * the debug session, which another session's connection can bring first, refuses an evaluation whose answer the
     * client hasn't read yet.
     */
    private static void assertAnswered(@NotNull CompletableFuture<XValue> answer) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the client gets the answer of the evaluation", answer::isDone,
                BOUND_SECONDS);
        try {
            answer.get();
        } catch (ExecutionException e) {
            throw (AssertionError) e.getCause();
        }
    }

    public void testTheDebugSessionStopsWhenItsConnectionClosesWithoutTerminated() throws Exception {
        var root = debug();

        root.dropConnection();

        waitForTheDebugSessionToStop();
    }

    public void testAChildSessionWhoseConnectionClosedNoLongerKeepsTheDebugSessionRunning() throws Exception {
        var root = debug();
        var child = startChildSession(root);

        root.terminated();
        assertTheDebugSessionKeepsRunning(root);

        // As a debug adapter which crashed while debugging a worker
        child.dropConnection();
        waitForTheDebugSessionToStop();
    }

    public void testTheClientEndsItsChildSessionsWhenItsConnectionClosesBeforeDisconnectIsAnswered() throws Exception {
        var root = debug();
        var child = startChildSession(root);
        // As a debug adapter which crashes, or exits, before it answers
        root.dropConnectionOnDisconnect();

        session.stop();

        PlatformTestUtil.waitWithEventsDispatching("the client closes the connection of the child session",
                child.listening::isDone, BOUND_SECONDS);
    }

    public void testAChildSessionWhichSentTerminatedGetsDisconnect() throws Exception {
        var root = debug();
        var child = startChildSession(root);

        // As VS Code answers 'terminated' of any session, so that the debug adapter ends it and cleans up
        child.terminated();

        assertEquals(Boolean.FALSE, waitForDisconnect(child).getTerminateDebuggee());
        assertTheRootGetsNoDisconnectOnceTheClientEnded(root, child);
    }

    public void testTheStopEndsWithoutErrorWhenTheAdapterAnswersDisconnectOnlyOnceItsChildSessionsAreDisconnected()
            throws Exception {
        var root = debug();
        var child = startChildSession(root);
        // As vscode-js-debug does for an attach to Node: the child session terminates, and the root session answers
        // 'disconnect' once the child session got 'disconnect' as well
        root.answerDisconnectOnceDisconnected(child);

        session.stop();

        PlatformTestUtil.waitWithEventsDispatching(() -> "the stop ends, console:\n" + console(),
                () -> console().contains("Debug session ended.") || console().contains("DAP shutdown failed"),
                BOUND_SECONDS);
        assertFalse(console(), console().contains("DAP shutdown failed"));
        assertEquals(Boolean.FALSE, waitForDisconnect(child).getTerminateDebuggee());
    }

    public void testAChildSessionWhichTerminatedWhileItsOwnChildWasAliveGetsDisconnectOnceThatChildEnds() throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var grandchild = startChildSession(child);

        child.terminated();
        assertTheDebugSessionKeepsRunning(child);
        assertFalse("no 'disconnect' while a session below it is alive, which ending it would cut off",
                child.disconnected.isDone());

        grandchild.terminated();

        assertEquals(Boolean.FALSE, waitForDisconnect(grandchild).getTerminateDebuggee());
        assertEquals("once the session below it ended, the child session gets 'disconnect' too (#2641)", Boolean.FALSE,
                waitForDisconnect(child).getTerminateDebuggee());
        assertTheRootGetsNoDisconnectOnceTheClientEnded(root, child);
    }

    public void testAChildSessionGetsDisconnectOnceTheConnectionOfTheSessionBelowItClosed() throws Exception {
        var root = debug();
        var parent = startChildSession(root);
        var child = startChildSession(parent);
        var grandchild = startChildSession(child);
        child.terminated();
        assertTheDebugSessionKeepsRunning(child);

        // As a debug adapter which closed the connection of a worker without 'terminated'
        grandchild.dropConnection();

        assertEquals("once the session below it ended, the child session gets 'disconnect' (#2641)", Boolean.FALSE,
                waitForDisconnect(child).getTerminateDebuggee());
        parent.terminated();
        assertEquals("the session above it doesn't wait for it any more", Boolean.FALSE,
                waitForDisconnect(parent).getTerminateDebuggee());
        assertTheRootGetsNoDisconnectOnceTheClientEnded(root, parent);
    }

    public void testAChildSessionWhichAsksToRestartDoesNotKeepItsParentFromGettingDisconnect() throws Exception {
        var root = debug();
        var parent = startChildSession(root);
        var child = startChildSession(parent);
        parent.terminated();
        assertTheDebugSessionKeepsRunning(parent);

        // Which LSP4IJ doesn't do for a child session
        child.terminatedAskingToRestart(Map.of("worker", 1));

        assertEquals("the child session no longer keeps it alive (#2641)", Boolean.FALSE,
                waitForDisconnect(parent).getTerminateDebuggee());
        assertTheRootGetsNoDisconnectOnceTheClientEnded(root, parent);
    }

    public void testASessionWhichGetsNoDisconnectPassesTheEndOfTheSessionsBelowItToItsParent() throws Exception {
        var root = debug();
        var parent = startChildSession(root);
        var child = startChildSession(parent);
        var grandchild = startChildSession(child);
        parent.terminated();
        // Which gets no 'disconnect', while the session below it is alive
        child.terminatedAskingToRestart(Map.of("worker", 1));
        assertTheDebugSessionKeepsRunning(child);

        grandchild.terminated();

        assertEquals(Boolean.FALSE, waitForDisconnect(grandchild).getTerminateDebuggee());
        assertEquals("once the last session below it ended, through the one which gets no 'disconnect' (#2641)",
                Boolean.FALSE, waitForDisconnect(parent).getTerminateDebuggee());
        assertFalse("the session which asked to restart gets no 'disconnect'", child.disconnected.isDone());
        assertTheRootGetsNoDisconnectOnceTheClientEnded(root, parent);
    }

    /**
     * Asserts that the root session gets no 'disconnect' once the client has ended the given session below it, after
     * which a wrong end of the root would come at once.
     */
    private void assertTheRootGetsNoDisconnectOnceTheClientEnded(@NotNull Session root, @NotNull Session ended)
            throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the client ends the session below the root", ended.listening::isDone,
                BOUND_SECONDS);
        assertFalse("the root session gets no disconnect while it is alive", becomesDone(root.disconnected));
        assertTheDebugSessionKeepsRunning(root);
    }

    public void testAChildSessionGetsDisconnectOnlyOnceEverySessionBelowItHasEnded() throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var first = startChildSession(child);
        var second = startChildSession(child);
        child.terminated();
        assertTheDebugSessionKeepsRunning(child);
        // The second session below it answers 'disconnect' only when the test says
        var secondAnswer = new CompletableFuture<Void>();
        second.answerDisconnectWith(secondAnswer);
        second.terminated();
        waitForDisconnect(second);

        first.terminated();
        waitForDisconnect(first);
        PlatformTestUtil.waitWithEventsDispatching("the client ends the first session", first.listening::isDone,
                BOUND_SECONDS);

        assertFalse("no 'disconnect' while the 'disconnect' of a session below it isn't answered, which ending it would "
                + "cut off (#2641)", becomesDone(child.disconnected));
        assertFalse("the connection of the second session stays open until it answered", second.listening.isDone());
        secondAnswer.complete(null);
        assertEquals(Boolean.FALSE, waitForDisconnect(child).getTerminateDebuggee());
        assertTheDebugSessionKeepsRunning(root);
    }

    /**
     * Returns true if the given future is done within a second, dispatching the events of the IDE meanwhile: for what
     * must not happen, which ends a few milliseconds after its cause when it does.
     */
    private static boolean becomesDone(@NotNull Future<?> future) throws InterruptedException {
        long end = System.currentTimeMillis() + 1000;
        while (System.currentTimeMillis() < end) {
            if (future.isDone()) {
                return true;
            }
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            Thread.sleep(10);
        }
        return future.isDone();
    }

    public void testTheStopEndsWithoutErrorWhenTheAdapterAnswersDisconnectOnlyOnceANestedChildSessionIsDisconnected()
            throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var grandchild = startChildSession(child);
        // As a page whose worker goes on: the child session terminates while the session below it is alive
        child.terminated();
        assertTheDebugSessionKeepsRunning(child);
        // As vscode-js-debug: at the 'disconnect' of the root, the worker terminates, and the root answers once every
        // session below it got 'disconnect', the child session too (#2641)
        root.answerDisconnectOnceDisconnected(grandchild, child);

        session.stop();

        PlatformTestUtil.waitWithEventsDispatching(() -> "the stop ends, console:\n" + console(),
                () -> console().contains("Debug session ended.") || console().contains("DAP shutdown failed"),
                BOUND_SECONDS);
        assertFalse(console(), console().contains("DAP shutdown failed"));
        assertEquals(Boolean.FALSE, waitForDisconnect(child).getTerminateDebuggee());
    }

    public void testTheStopEndsWithoutErrorWhenTheConnectionOfANestedChildSessionClosesAtTheDisconnectOfTheRoot()
            throws Exception {
        var root = debug();
        var child = startChildSession(root);
        var grandchild = startChildSession(child);
        // The child session terminates while the session below it is alive
        child.terminated();
        assertTheDebugSessionKeepsRunning(child);
        // At the 'disconnect' of the root, the worker goes away without 'terminated', and the root answers once every
        // session below it got 'disconnect': the child session, which waited for the worker, gets it then too
        root.answerDisconnectOnceDisconnectedDropping(grandchild, child);

        session.stop();

        PlatformTestUtil.waitWithEventsDispatching(() -> "the stop ends, console:\n" + console(),
                () -> console().contains("Debug session ended.") || console().contains("DAP shutdown failed"),
                BOUND_SECONDS);
        assertFalse(console(), console().contains("DAP shutdown failed"));
        assertEquals(Boolean.FALSE, waitForDisconnect(child).getTerminateDebuggee());
    }

    /**
     * Starts debugging, attached to a new {@link SessionServer}, and returns the root session once it is configured.
     */
    private @NotNull Session debug() throws Exception {
        server = new SessionServer();
        var configuration = createConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        execute(configuration);
        var root = nextSession("the debug session connects");
        PlatformTestUtil.waitWithEventsDispatching("the debug session starts and its root session is configured",
                () -> findSession() && root.configured.isDone(), BOUND_SECONDS);
        return root;
    }

    private @NotNull DAPRunConfiguration createConfiguration() {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("session tree", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDapParameters("{}");
        return configuration;
    }

    private void execute(@NotNull DAPRunConfiguration configuration) throws Exception {
        // the debug process connects to the DAP server in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
    }

    private boolean findSession() {
        // no session tab is selected in tests, so there is no current session
        var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
        if (session == null && sessions.length == 1) {
            session = sessions[0];
            // Before the session can stop, as IntelliJ disposes its console then
            consoleText = DebugSessionConsoleText.keep(session, getTestRootDisposable());
        }
        return session != null;
    }

    /**
     * Asks the client of the given session to start a child session, and returns it once it is configured.
     */
    private @NotNull Session startChildSession(@NotNull Session parent) {
        return startChildSession(parent, StartDebuggingRequestArgumentsType.ATTACH);
    }

    private @NotNull Session startChildSession(@NotNull Session parent,
                                               @Nullable StartDebuggingRequestArgumentsType request) {
        parent.startChildSession(request);
        var child = nextSession("the child session connects");
        PlatformTestUtil.waitWithEventsDispatching("the child session is configured", child.configured::isDone, BOUND_SECONDS);
        return child;
    }

    /**
     * Returns the next session that connects to the server, dispatching events meanwhile: the debug process may need
     * them to connect.
     */
    private @NotNull Session nextSession(@NotNull String what) {
        PlatformTestUtil.waitWithEventsDispatching(what, () -> !server.sessions.isEmpty(), BOUND_SECONDS);
        return server.sessions.remove();
    }

    /**
     * Waits until the client has handled the messages which the given sessions sent, and asserts that nothing has asked
     * the debug process to stop.
     */
    private void assertTheDebugSessionKeepsRunning(@NotNull Session... senders) {
        waitUntilHandled(senders);
        assertFalse("the debug session keeps running", getDebugProcess().isStopping());
    }


    /**
     * Waits until the client has handled the messages which each of the given sessions has sent: it handles the
     * messages of a connection one after the other, so once it has answered a request which a session sends after
     * them, it has handled them. Not for a child session which sent 'terminated' and has no live session below it: the
     * client then disconnects it and closes its connection, which may close before the answer is sent.
     */
    private static void waitUntilHandled(@NotNull Session... senders) {
        var answers = Arrays.stream(senders).map(Session::ping).toList();
        PlatformTestUtil.waitWithEventsDispatching("the client handles the messages of the sessions",
                () -> answers.stream().allMatch(CompletableFuture::isDone), BOUND_SECONDS);
    }

    /**
     * Waits until something asks the debug process to stop, as the 'terminated' event of the last live session or the
     * end of a connection does. A ping, as {@link #waitUntilHandled} sends, would not do: stopping the debug process
     * closes the connections of the sessions, and may close the one of the ping before the client answers it.
     */
    private void waitForTheDebugSessionToStop() {
        PlatformTestUtil.waitWithEventsDispatching("the debug session stops", getDebugProcess()::isStopping, BOUND_SECONDS);
    }

    /**
     * Returns the arguments of the first 'disconnect' which the given session gets, once it got it.
     */
    private static @NotNull DisconnectArguments waitForDisconnect(@NotNull Session session) {
        PlatformTestUtil.waitWithEventsDispatching("the session gets 'disconnect'", session.disconnected::isDone,
                BOUND_SECONDS);
        return session.disconnected.join();
    }

    private @NotNull String console() {
        return consoleText != null ? consoleText.get() : "";
    }

    private @NotNull DAPDebugProcess getDebugProcess() {
        return (DAPDebugProcess) session.getDebugProcess();
    }

    /**
     * A DAP server which accepts a connection per DAP session, as a debug adapter that starts child sessions with
     * 'startDebugging' does.
     */
    private static class SessionServer {

        private final ServerSocket serverSocket;
        // Runs the loop which accepts the connections and the message loop of each session, so that close() can stop
        // them all: the test framework reports the threads which a test leaves running
        private final ExecutorService executor = Executors.newCachedThreadPool();
        // The sessions which no test has taken yet, and all of them
        private final LinkedBlockingQueue<Session> sessions = new LinkedBlockingQueue<>();
        private final List<Session> all = new CopyOnWriteArrayList<>();
        // Whether the next sessions refuse 'attach'
        private volatile boolean refuseAttach;
        private final Future<?> accepting;

        SessionServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
            this.accepting = executor.submit(() -> {
                try {
                    while (!serverSocket.isClosed()) {
                        var session = new Session(serverSocket.accept(), executor, refuseAttach);
                        all.add(session);
                        sessions.add(session);
                    }
                } catch (IOException e) {
                    // closed by the test
                }
            });
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        /**
         * Waits until the client has closed the connection of each session, as it does once the debug session has
         * stopped, then closes the server and its connections, and stops its threads.
         */
        void close() throws Exception {
            try {
                PlatformTestUtil.waitWithEventsDispatching("the client closes the connection of each session",
                        () -> all.stream().allMatch(session -> session.listening.isDone()), BOUND_SECONDS);
            } finally {
                serverSocket.close();
                // A connection accepted just before is registered by the loop: let the loop end before closing them
                accepting.get(BOUND_SECONDS, TimeUnit.SECONDS);
                for (var session : all) {
                    session.socket.close();
                }
                executor.shutdownNow();
                assertTrue("the threads of the DAP server stop", executor.awaitTermination(BOUND_SECONDS, TimeUnit.SECONDS));
            }
        }
    }

    /**
     * A DAP session of a {@link SessionServer}, over its own connection.
     */
    private static class Session implements IDebugProtocolServer {

        static final String ATTACH_ERROR = "The target is gone";

        private final Socket socket;
        private final boolean refuseAttach;
        private final IDebugProtocolClient client;
        private final RemoteEndpoint remoteEndpoint;
        // Done once the client has closed the connection
        private final Future<Void> listening;
        private final CompletableFuture<Void> configured = new CompletableFuture<>();
        // Done with the arguments of the first 'disconnect' which the client sends
        private final CompletableFuture<DisconnectArguments> disconnected = new CompletableFuture<>();
        // Done with its expression once the client has sent this session an 'evaluate' request
        private final CompletableFuture<String> evaluated = new CompletableFuture<>();
        private volatile boolean dropConnectionOnDisconnect;
        // At 'disconnect', the session which it sends 'terminated' on, or whose connection it closes, and the one whose
        // 'disconnect' it answers after
        private volatile Session terminatedOnDisconnect;
        private volatile Session droppedOnDisconnect;
        private volatile Session answerOnceDisconnected;
        private volatile @Nullable CompletableFuture<Void> disconnectAnswer;
        // The request which started this session, once it got it: 'launch' or 'attach'
        private volatile @Nullable String startedWith;

        Session(@NotNull Socket socket, @NotNull ExecutorService executor, boolean refuseAttach) throws IOException {
            this.socket = socket;
            this.refuseAttach = refuseAttach;
            var launcher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream(),
                    executor, consumer -> consumer);
            this.client = launcher.getRemoteProxy();
            this.remoteEndpoint = launcher.getRemoteEndpoint();
            this.listening = launcher.startListening();
        }

        /**
         * Asks the client to start a child session, which connects to the server on its own connection.
         */
        CompletableFuture<Void> startChildSession() {
            return startChildSession(StartDebuggingRequestArgumentsType.ATTACH);
        }

        CompletableFuture<Void> startChildSession(@Nullable StartDebuggingRequestArgumentsType request) {
            var args = new StartDebuggingRequestArguments();
            args.setConfiguration(Map.of());
            if (request != null) {
                args.setRequest(request);
            }
            return client.startDebugging(args);
        }

        void terminated() {
            client.terminated(new TerminatedEventArguments());
        }

        /**
         * Sends 'terminated' asking the client to restart the session, with the given value as '__restart'.
         */
        void terminatedAskingToRestart(@NotNull Object restart) {
            var args = new TerminatedEventArguments();
            args.setRestart(restart);
            client.terminated(args);
        }

        /**
         * Sends the client a request which it doesn't know, and returns the future of its answer, an error: the client
         * answers it once it has handled the messages which this session sent before.
         */
        CompletableFuture<Object> ping() {
            return remoteEndpoint.request("lsp4ij/test/ping", null);
        }

        /**
         * Closes the connection without a 'terminated' event, as a debug adapter which crashed does.
         */
        void dropConnection() throws IOException {
            socket.close();
        }

        /**
         * Answers 'disconnect' with the given future, which the test completes.
         */
        void answerDisconnectWith(@NotNull CompletableFuture<Void> answer) {
            disconnectAnswer = answer;
        }

        /**
         * Closes the connection when the client sends 'disconnect', without answering it.
         */
        void dropConnectionOnDisconnect() {
            dropConnectionOnDisconnect = true;
        }

        /**
         * At 'disconnect', sends 'terminated' on the given session, and answers once that session got 'disconnect'.
         */
        void answerDisconnectOnceDisconnected(@NotNull Session child) {
            answerDisconnectOnceDisconnected(child, child);
        }

        /**
         * At 'disconnect', sends 'terminated' on the given session, and answers once the other one got 'disconnect'.
         */
        void answerDisconnectOnceDisconnected(@NotNull Session terminated, @NotNull Session disconnected) {
            terminatedOnDisconnect = terminated;
            answerOnceDisconnected = disconnected;
        }

        /**
         * At 'disconnect', closes the connection of the given session without 'terminated', as a worker which goes away
         * does, and answers once the other one got 'disconnect'.
         */
        void answerDisconnectOnceDisconnectedDropping(@NotNull Session dropped, @NotNull Session disconnected) {
            droppedOnDisconnect = dropped;
            answerOnceDisconnected = disconnected;
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> launch(Map<String, Object> args) {
            startedWith = "launch";
            return CompletableFuture.completedFuture(null).thenRun(client::initialized);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            startedWith = "attach";
            if (refuseAttach) {
                return CompletableFuture.failedFuture(new ResponseErrorException(
                        new ResponseError(ResponseErrorCode.RequestFailed, ATTACH_ERROR, null)));
            }
            return CompletableFuture.completedFuture(null).thenRun(client::initialized);
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> configured.complete(null));
        }

        @Override
        public CompletableFuture<EvaluateResponse> evaluate(EvaluateArguments args) {
            evaluated.complete(args.getExpression());
            var response = new EvaluateResponse();
            response.setResult("2");
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var response = new ThreadsResponse();
            response.setThreads(new org.eclipse.lsp4j.debug.Thread[0]);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            disconnected.complete(args);
            var answer = disconnectAnswer;
            if (answer != null) {
                return answer;
            }
            var child = answerOnceDisconnected;
            if (child != null) {
                var dropped = droppedOnDisconnect;
                if (dropped != null) {
                    try {
                        dropped.dropConnection();
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                } else {
                    terminatedOnDisconnect.terminated();
                }
                return child.disconnected.thenApply(childArgs -> null);
            }
            if (dropConnectionOnDisconnect) {
                try {
                    dropConnection();
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                return new CompletableFuture<>();
            }
            return CompletableFuture.completedFuture(null);
        }
    }
}
