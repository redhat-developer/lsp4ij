/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.frame.XStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.CapabilitiesEventArguments;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.RestartArguments;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.StackTraceResponse;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.eclipse.lsp4j.debug.TerminateArguments;
import org.eclipse.lsp4j.debug.TerminatedEventArguments;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A DAP session whose DAP server supports the 'restart' request restarts its program in place with the action Restart
 * Debug Session (#2108): the request carries the configuration, and the same session goes on.
 */
public class DAPRestartSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    // The expression of a request of the stop, which the DAP server sees as it reads it
    private static final String HELD_EXPRESSION = "held request of the stop";
    private static final String CONFIGURATION = "{\"program\": \"app.js\", \"port\": 9229}";

    private String parameters = CONFIGURATION;
    private RestartServer server;
    private XDebugSession session;
    private DAPRunConfiguration configuration;

    @Override
    protected void tearDown() throws Exception {
        try {
            // The sessions of the runs which restarted too
            for (var debugSession : XDebuggerManager.getInstance(getProject()).getDebugSessions()) {
                if (!debugSession.isStopped()) {
                    debugSession.stop();
                }
            }
            if (server != null) {
                server.close();
            }
        } finally {
            super.tearDown();
        }
    }

    public void testARestartSendsTheConfigurationAndTheSameSessionStopsAgain() throws Exception {
        debug(true);
        server.stop("run");
        waitForTheStopAt("run");
        var firstStop = session.getSuspendContext();

        performRestart();

        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the restart request",
                () -> server.restartArguments() != null, BOUND_SECONDS);
        // The attach configuration, which the 'attach' request had too
        assertEquals(JsonParser.parseString(CONFIGURATION), server.restartArguments());
        // The DAP server restarted the program, which stops again
        waitForTheStopAt("restarted");
        assertNotSame("the session stops again, at a new stop", firstStop, session.getSuspendContext());
        assertEquals("the same session goes on", 1, XDebuggerManager.getInstance(getProject()).getDebugSessions().length);
        assertSame(session, XDebuggerManager.getInstance(getProject()).getDebugSessions()[0]);
        waitForConsoleLine("Restarting the program in this session");
    }

    public void testARestartDoesNotWaitOnTheEDTForARequestOfTheStopWhichIsWritten() throws Exception {
        debug(true);
        server.stop("run");
        waitForTheStopAt("run");
        var frame = (DAPStackFrame) stopFrame();
        assertNotNull(frame);
        var client = frame.getClient();
        var dapServer = client.getDebugProtocolServer();
        assertNotNull(dapServer);
        var writing = new CountDownLatch(1);
        var mayWrite = new CountDownLatch(1);
        // A request of the stop, held in its write as by a debug adapter which doesn't read its input
        var held = ApplicationManager.getApplication().executeOnPooledThread(() ->
                client.sendInExecutionEpoch(frame, () -> {
                    writing.countDown();
                    try {
                        assertTrue(mayWrite.await(BOUND_SECONDS, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        java.lang.Thread.currentThread().interrupt();
                    }
                    var args = new EvaluateArguments();
                    args.setExpression(HELD_EXPRESSION);
                    args.setFrameId(frame.getFrameId());
                    return dapServer.evaluate(args);
                }));
        assertTrue(writing.await(BOUND_SECONDS, TimeUnit.SECONDS));
        // Lets the request go after a while, so that a restart which waits for it on the EDT returns, too late
        var release = AppExecutorUtil.getAppScheduledExecutorService().schedule(mayWrite::countDown, 10,
                TimeUnit.SECONDS);
        try {
            performRestart();
            assertEquals("Restart must not wait on the EDT for the request of the stop which is written (#2651)", 1,
                    mayWrite.getCount());
        } finally {
            mayWrite.countDown();
            release.cancel(false);
        }
        held.get(BOUND_SECONDS, TimeUnit.SECONDS);

        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the restart request",
                () -> server.restartArguments() != null, BOUND_SECONDS);
        var commands = server.messagesRead().stream()
                .filter(message -> message.has("command"))
                .map(message -> "evaluate".equals(message.get("command").getAsString())
                        ? message.getAsJsonObject("arguments").get("expression").getAsString()
                        : message.get("command").getAsString())
                .toList();
        assertTrue("the request of the stop is written before the restart: " + commands,
                commands.indexOf(HELD_EXPRESSION) >= 0 && commands.indexOf(HELD_EXPRESSION) < commands.indexOf("restart"));
        waitForTheStopAt("restarted");
    }

    public void testARefusedRestartLeavesTheSessionAsItIs() throws Exception {
        debug(true);
        server.refusesRestart = true;
        server.stop("run");
        waitForTheStopAt("run");
        var stop = session.getSuspendContext();

        performRestart();

        waitForConsoleLine("Cannot restart the program: the program can't restart");
        assertSame("the session stays suspended where it was", stop, session.getSuspendContext());
        assertTrue(session.isSuspended());
        assertEquals(1, XDebuggerManager.getInstance(getProject()).getDebugSessions().length);
    }

    public void testTheActionShowsOnceTheDAPServerSaysThatItSupportsRestart() throws Exception {
        debug(false);
        var action = ActionManager.getInstance().getAction(DAPRestartSessionAction.ID);
        assertNotNull("the action is registered", action);
        assertFalse("the action is hidden without the capability", isShown(action));

        // As lldb-dap announces it, after 'initialize'
        server.supportsRestartLater();

        PlatformTestUtil.waitWithEventsDispatching("the action shows once the capability comes", () -> isShown(action),
                BOUND_SECONDS);
    }

    public void testATerminatedEventWhichAsksToRestartRunsTheConfigurationAgainWithItsValue() throws Exception {
        debug(false);

        // As debugpy does when the configuration asks for "restart": true
        server.terminate(Map.of("x", 1));

        PlatformTestUtil.waitWithEventsDispatching("the configuration runs again, which attaches again",
                () -> server.requestsRead("attach").size() == 2, BOUND_SECONDS);
        var attaches = server.requestsRead("attach");
        assertFalse("the first run has no __restart", attaches.get(0).getAsJsonObject("arguments").has("__restart"));
        assertEquals("the run that the terminated event asked for sends its restart as __restart",
                JsonParser.parseString("{\"x\": 1}"), attaches.get(1).getAsJsonObject("arguments").get("__restart"));
    }

    public void testTheValueOfATerminatedEventGoesOnlyToTheRunThatItAskedFor() throws Exception {
        debug(false);
        var first = session;
        // As a 'terminated' event with 'restart' asks: its run starts once the first run has ended
        ((DAPDebugProcess) first.getDebugProcess()).runAgain(Map.of("x", 1));

        // Another run of the configuration starts meanwhile, as when the configuration allows parallel runs
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                .buildAndExecute();
        PlatformTestUtil.waitWithEventsDispatching("the other run attaches",
                () -> server.requestsRead("attach").size() == 2, BOUND_SECONDS);
        assertFalse("the other run has no __restart",
                server.requestsRead("attach").get(1).getAsJsonObject("arguments").has("__restart"));

        first.stop();
        PlatformTestUtil.waitWithEventsDispatching("the run that the terminated event asked for attaches once the first has ended",
                () -> server.requestsRead("attach").size() == 3, BOUND_SECONDS);
        assertEquals(JsonParser.parseString("{\"x\": 1}"),
                server.requestsRead("attach").get(2).getAsJsonObject("arguments").get("__restart"));
    }

    /**
     * As the debug adapter of the Godot editor, which runs already, and starts the scene itself (#3021).
     */
    public void testAnAttachWhoseParametersAskForALaunchSendsItToTheRunningDAPServer() throws Exception {
        parameters = "{\"request\": \"launch\", \"scene\": \"main\"}";
        debug(true);
        server.stop("run");
        waitForTheStopAt("run");

        var launch = assertOneElement(server.requestsRead("launch"));
        assertEquals(JsonParser.parseString("{\"request\": \"launch\", \"scene\": \"main\", \"noDebug\": false}"),
                launch.get("arguments"));
        assertEmpty(server.requestsRead("attach"));

        performRestart();
        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the restart request",
                () -> server.restartArguments() != null, BOUND_SECONDS);
        assertEquals("the restart has the arguments of the launch", launch.get("arguments"), server.restartArguments());

        session.stop();
        PlatformTestUtil.waitWithEventsDispatching("Stop ends the program, as for a launch",
                () -> !server.requestsRead("terminate").isEmpty(), BOUND_SECONDS);
    }

    public void testTheArgumentsOfALaunchSayWhetherItDebugs() {
        Map<String, Object> configuration = Map.of("program", "app.js");

        assertEquals(Map.of("program", "app.js", "noDebug", false),
                DAPDebugProcess.launchOrAttachArguments(configuration, DebugMode.LAUNCH, true));
        assertEquals(Map.of("program", "app.js", "noDebug", true),
                DAPDebugProcess.launchOrAttachArguments(configuration, DebugMode.LAUNCH, false));
        assertEquals(configuration, DAPDebugProcess.launchOrAttachArguments(configuration, DebugMode.ATTACH, true));
    }

    private boolean isShown(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, SimpleDataContext.getSimpleContext(XDebugSession.DATA_KEY, session));
        action.update(event);
        return event.getPresentation().isEnabledAndVisible();
    }

    /**
     * Performs Restart Debug Session, as the button of the session's toolbar does.
     */
    private void performRestart() {
        var action = ActionManager.getInstance().getAction(DAPRestartSessionAction.ID);
        var event = TestActionEvent.createTestEvent(action, SimpleDataContext.getSimpleContext(XDebugSession.DATA_KEY, session));
        action.update(event);
        assertTrue("the action shows when the DAP server supports restart", event.getPresentation().isEnabledAndVisible());
        action.actionPerformed(event);
    }

    /**
     * Waits until the session is suspended at the stop whose top frame has the given name: the top frame of the active
     * stack of its suspend context, not its current frame, which the Frames view can leave at a frame of the stop before
     * (#2460), as at the stop before a restart.
     */
    private void waitForTheStopAt(@NotNull String frame) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the session stops at '" + frame + "', but it is "
                        + (session.isSuspended() ? "" : "not ") + "suspended, at a stop whose top frame is "
                        + frameName(stopFrame()) + ", and its current frame is " + frameName(session.getCurrentStackFrame()),
                () -> session.isSuspended() && frame.equals(frameName(stopFrame())), BOUND_SECONDS);
    }

    /**
     * Returns the frame of the stop where the session is suspended: the top frame of the active stack of its suspend
     * context, rather than its current frame, which IntelliJ's Frames view can set meanwhile, on the EDT, to a frame of
     * the stop before, as the session doesn't check that the frame is one of its stop
     * (XDebugSessionImpl.setCurrentStackFrame).
     */
    private @Nullable XStackFrame stopFrame() {
        var context = session.getSuspendContext();
        var stack = context != null ? context.getActiveExecutionStack() : null;
        return stack != null ? stack.getTopFrame() : null;
    }

    private static @Nullable String frameName(@Nullable XStackFrame frame) {
        return frame instanceof DAPStackFrame stackFrame ? stackFrame.getStackFrame().getName() : null;
    }

    private void waitForConsoleLine(@NotNull String line) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows \"" + line + "\", not:\n" + getConsoleText(),
                () -> getConsoleText().lines().anyMatch(line::equals), BOUND_SECONDS);
    }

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
     * Starts debugging, attached to a new {@link RestartServer}, and waits until the session is configured.
     */
    private void debug(boolean supportsRestart) throws Exception {
        server = new RestartServer(supportsRestart);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("restart", type.getConfigurationFactories()[0]);
        configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setDapParameters(parameters);
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                .buildAndExecute();
        PlatformTestUtil.waitWithEventsDispatching("the debug session starts and is configured", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && server.configured.isDone();
        }, BOUND_SECONDS);
    }

    /**
     * A DAP server of a program with one thread, 'main', which stops where the test says. It restarts the program on
     * the 'restart' request, which then stops in 'restarted', unless it refuses. It keeps what it reads, to find the
     * arguments of the 'restart' request as they were sent: LSP4J's typed {@link RestartArguments} would keep only
     * noDebug and __restart of the configuration.
     */
    private static class RestartServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final boolean supportsRestart;
        private final CompletableFuture<Void> configured = new CompletableFuture<>();
        // What this server read, a buffer per connection, as a run of the configuration connects
        private final List<ByteArrayOutputStream> connections = new CopyOnWriteArrayList<>();
        private final AtomicInteger stops = new AtomicInteger();
        private volatile String frame = "run";
        private volatile boolean refusesRestart;
        private volatile IDebugProtocolClient client;

        RestartServer(boolean supportsRestart) throws IOException {
            this.supportsRestart = supportsRestart;
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            CompletableFuture.runAsync(() -> {
                try {
                    while (true) {
                        var socket = serverSocket.accept();
                        var read = new ByteArrayOutputStream();
                        connections.add(read);
                        var launcher = DSPLauncher.createServerLauncher(this, keepingWhatIsRead(socket.getInputStream(), read),
                                socket.getOutputStream());
                        client = launcher.getRemoteProxy();
                        launcher.startListening();
                    }
                } catch (IOException e) {
                    // closed by the test
                }
            });
        }

        private static @NotNull InputStream keepingWhatIsRead(@NotNull InputStream in, @NotNull ByteArrayOutputStream read) {
            return new FilterInputStream(in) {
                @Override
                public int read() throws IOException {
                    int b = super.read();
                    if (b >= 0) {
                        synchronized (read) {
                            read.write(b);
                        }
                    }
                    return b;
                }

                @Override
                public int read(byte @NotNull [] buffer, int offset, int length) throws IOException {
                    int count = super.read(buffer, offset, length);
                    if (count > 0) {
                        synchronized (read) {
                            read.write(buffer, offset, count);
                        }
                    }
                    return count;
                }
            };
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        /**
         * Stops the program in the given frame of its thread 'main'.
         */
        void stop(@NotNull String frame) {
            this.frame = frame;
            var stopped = new StoppedEventArguments();
            stopped.setReason(StoppedEventArgumentsReason.PAUSE);
            stopped.setThreadId(1);
            stopped.setAllThreadsStopped(true);
            client.stopped(stopped);
        }

        void supportsRestartLater() {
            var capabilities = new Capabilities();
            capabilities.setSupportsRestartRequest(true);
            var args = new CapabilitiesEventArguments();
            args.setCapabilities(capabilities);
            client.capabilities(args);
        }

        /**
         * Returns the arguments of the 'arguments' of the 'restart' request that this server read, or null.
         */
        @Nullable JsonObject restartArguments() {
            var restarts = requestsRead("restart");
            return restarts.isEmpty() ? null : restarts.get(0).getAsJsonObject("arguments").getAsJsonObject("arguments");
        }

        /**
         * Ends the session, asking the client to restart it with the given value.
         */
        void terminate(@NotNull Object restart) {
            var terminated = new TerminatedEventArguments();
            terminated.setRestart(restart);
            client.terminated(terminated);
        }

        /**
         * Returns the requests of the given command that this server read, in the order of the connections.
         */
        @NotNull List<JsonObject> requestsRead(@NotNull String command) {
            return messagesRead().stream()
                    .filter(message -> message.has("command") && command.equals(message.get("command").getAsString()))
                    .toList();
        }

        private @NotNull List<JsonObject> messagesRead() {
            var messages = new ArrayList<JsonObject>();
            for (var read : connections) {
                byte[] bytes;
                synchronized (read) {
                    bytes = read.toByteArray();
                }
                var text = new String(bytes, StandardCharsets.ISO_8859_1);
                int at = 0;
                while (true) {
                    int header = text.indexOf("Content-Length:", at);
                    int body = header >= 0 ? text.indexOf("\r\n\r\n", header) : -1;
                    if (body < 0) {
                        break;
                    }
                    int length = Integer.parseInt(text.substring(header + "Content-Length:".length(), body).trim());
                    int start = body + 4;
                    if (start + length > bytes.length) {
                        break;
                    }
                    messages.add(JsonParser.parseString(new String(bytes, start, length, StandardCharsets.UTF_8)).getAsJsonObject());
                    at = start + length;
                }
            }
            return messages;
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsRestartRequest(supportsRestart);
            // Only the stop of a launch sends it
            capabilities.setSupportsTerminateRequest(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> launch(Map<String, Object> args) {
            return attach(args);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> configured.complete(null));
        }

        @Override
        public CompletableFuture<Void> restart(RestartArguments args) {
            if (refusesRestart) {
                return CompletableFuture.failedFuture(new ResponseErrorException(
                        new ResponseError(ResponseErrorCode.InvalidRequest, "the program can't restart", null)));
            }
            // The program starts again, and stops again: its 'stopped' event may come before or after the answer
            CompletableFuture.runAsync(() -> stop("restarted"));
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
            var stackFrame = new StackFrame();
            stackFrame.setId(stops.incrementAndGet());
            stackFrame.setName(frame);
            stackFrame.setLine(1);
            var response = new StackTraceResponse();
            response.setStackFrames(new StackFrame[]{stackFrame});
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
        public CompletableFuture<Void> terminate(TerminateArguments args) {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
