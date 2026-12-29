/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.ui.RunnerLayoutUi;
import com.intellij.openapi.actionSystem.DefaultActionGroup;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugProcessStarter;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.console.actions.AutoFoldingAction;
import com.redhat.devtools.lsp4ij.console.actions.LSPClearConsoleAction;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.OutputEventArguments;
import org.eclipse.lsp4j.debug.OutputEventArgumentsCategory;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A debug session with a trace shows the DAP messages in its tab "DAP Trace", from the first one on, and the output of
 * the program in its console, whose lines the trace no longer hides (#2923).
 */
public class DAPTraceTabTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private static final String THREADS_ERROR = "the threads are not known yet";
    private static final String PROGRAM_OUTPUT = "first line of the program\nsecond line of the program\n";

    private AttachServer server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new AttachServer();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var session : sessions()) {
                if (!session.isStopped()) {
                    session.stop();
                }
            }
            server.close();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTraceHasItsOwnTab() throws Exception {
        var process = debug(ServerTrace.verbose);

        String trace = awaitTrace(process);
        assertTrue("the trace starts with the first message:\n" + trace,
                trace.matches("(?s)\\[Trace - [0-9:]+] Sending request 'initialize - \\(1\\)'\\.\nParams: .*"));
        assertTrue("the content of a message:\n" + trace, trace.contains("\"output\": \"first line of the program\\n"));
        assertConsoleHasOnlyTheProgramOutput(process);
        // The content of a real message folds, as the strings of DAPTraceConsoleViewTest do
        assertTrue("the content of the first message is folded", process.getTraceConsole().getEditor().getFoldingModel()
                .isOffsetCollapsed(trace.indexOf("Params: ")));
        awaitTraceTab(process);
        var content = process.getTraceContent();
        assertEquals("DAP Trace", content.getDisplayName());
        assertFalse("closing it would lose the trace", content.isCloseable());
        assertNotNull("the content is in the layout", content.getManager());
        assertSame(process.getTraceConsole().getComponent(), content.getComponent());
        var actions = List.of(((DefaultActionGroup) content.getActions()).getChildActionsOrStubs());
        assertTrue(actions.toString(), ContainerUtil.exists(actions, AutoFoldingAction.class::isInstance));
        assertTrue(actions.toString(), ContainerUtil.exists(actions, LSPClearConsoleAction.class::isInstance));
    }

    public void testTheTraceOfTheMessagesDoesNotHideTheOutputOfTheProgram() throws Exception {
        var process = debug(ServerTrace.messages);

        String trace = awaitTrace(process);
        assertTrue("the names of the messages:\n" + trace, trace.contains("Received notification 'output'\n"));
        assertFalse("not their content:\n" + trace, trace.contains("Params: "));
        assertConsoleHasOnlyTheProgramOutput(process);
        awaitTraceTab(process);
    }

    public void testASessionWithoutATraceHasNoTab() throws Exception {
        var process = debug(ServerTrace.off);

        assertConsoleHasOnlyTheProgramOutput(process);
        // With its layout, which a session with a trace adds the tab to
        PlatformTestUtil.waitWithEventsDispatching("the tabs of the session exist", process::hasLayout, BOUND_SECONDS);
        assertNull(process.getTraceContent());
        assertNull(process.getTraceConsole());
    }

    public void testTheTraceHasTheMessagesOfTheEndOfTheSession() throws Exception {
        var process = debug(ServerTrace.messages);
        awaitTrace(process);
        // IntelliJ 2026.3 disposes the consoles of a session which stops before it has its tabs
        awaitTraceTab(process);

        process.getSession().stop();

        PlatformTestUtil.waitWithEventsDispatching(() -> "the trace has the last request, not:\n" + traceOf(process),
                () -> traceOf(process).contains("Sending request 'disconnect - ("), BOUND_SECONDS);
    }

    public void testMessagesOfSeveralThreadsKeepTheirOrder() throws Exception {
        var process = debug(ServerTrace.messages);
        awaitTrace(process);

        // Comes from another thread, and waits for the EDT, which sends the next one meanwhile
        ApplicationManager.getApplication().executeOnPooledThread(
                () -> process.printTrace("[Trace - 10:00:00] first\n", null)).get(BOUND_SECONDS, TimeUnit.SECONDS);
        process.printTrace("[Trace - 10:00:00] second\n", null);

        String trace = traceOf(process);
        assertTrue("both are in order:\n" + trace,
                trace.contains("[Trace - 10:00:00] first\n[Trace - 10:00:00] second\n"));
    }

    public void testMessagesWhichComeBeforeTheTabsExistAreInTheTab() throws Exception {
        var process = debugWithoutTabs(ServerTrace.messages);
        String trace = awaitTrace(process);
        assertFalse("the session has no tabs yet", process.hasLayout());
        assertNull(process.getTraceContent());

        var ui = registerTabs(process);

        var content = ui.findContent("dap-trace-tab");
        assertNotNull("the tab of the trace", content);
        assertSame(process.getTraceContent(), content);
        assertTrue("the trace has the first message:\n" + trace,
                trace.contains("Sending request 'initialize - (1)'"));
        assertTrue("the tab has it:\n" + traceOf(process), traceOf(process).startsWith(trace));
    }

    public void testATraceWhoseConsoleIsDisposedGetsNoTab() throws Exception {
        var process = debugWithoutTabs(ServerTrace.messages);
        awaitTrace(process);
        var console = process.getTraceConsole();
        assertNotNull(console.getEditor());

        // As IntelliJ does once a session stops before it has its tabs
        Disposer.dispose(process.getSession().getConsoleView());
        assertNull("the trace goes with the console of the session", console.getEditor());
        var ui = registerTabs(process);
        process.printTrace("[Trace - 10:00:00] Sending request 'disconnect - (9)'.\n", null);

        assertNull(ui.findContent("dap-trace-tab"));
        assertNull("a disposed console gets no editor again, which nothing would release", console.getEditor());
    }

    /**
     * Registers the tabs of the given debug process in a new layout, as IntelliJ does once it shows the session.
     */
    private @NotNull RunnerLayoutUi registerTabs(@NotNull DAPDebugProcess process) {
        var ui = RunnerLayoutUi.Factory.getInstance(getProject())
                .create("trace", "trace", "trace", getTestRootDisposable());
        process.createTabLayouter().registerAdditionalContent(ui);
        return ui;
    }

    private @NotNull String awaitTrace(@NotNull DAPDebugProcess process) {
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the trace has the error of a failed request, not:\n" + traceOf(process),
                () -> traceOf(process).contains(THREADS_ERROR + "\n") && traceOf(process).contains("'output'"),
                BOUND_SECONDS);
        return traceOf(process);
    }

    private static @NotNull String traceOf(@NotNull DAPDebugProcess process) {
        var console = process.getTraceConsole();
        return console != null ? text(console) : "";
    }

    private static void awaitTraceTab(@NotNull DAPDebugProcess process) {
        PlatformTestUtil.waitWithEventsDispatching("the session has the tab of the trace",
                () -> process.getTraceContent() != null, BOUND_SECONDS);
    }

    /**
     * Checks that the console shows the output of the program, visibly, and nothing of the trace.
     */
    private static void assertConsoleHasOnlyTheProgramOutput(@NotNull DAPDebugProcess process) {
        var console = (ConsoleViewImpl) process.getSession().getConsoleView();
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the console has the output of the program, not:\n" + text(console),
                () -> text(console).contains(PROGRAM_OUTPUT), BOUND_SECONDS);
        String text = text(console);
        assertFalse("no trace in the console:\n" + text, text.contains("[Trace"));
        assertFalse("no error of the trace in the console:\n" + text, text.contains(THREADS_ERROR));
        var folding = console.getEditor().getFoldingModel();
        for (String line : PROGRAM_OUTPUT.split("\n")) {
            assertFalse(line + " is folded away", folding.isOffsetCollapsed(text.indexOf(line)));
        }
    }

    private static @NotNull String text(@NotNull ConsoleViewImpl console) {
        // The console's editor exists once its component does
        console.getComponent();
        console.flushDeferredText();
        return console.getEditor().getDocument().getText();
    }

    /**
     * Starts a debug session with the given trace, and returns its process.
     */
    private @NotNull DAPDebugProcess debug(@NotNull ServerTrace trace) throws Exception {
        var environment = environment(trace);
        // No tool window shows the content of a headless session, and disposes it as it closes
        environment.setCallback(descriptor -> Disposer.register(getTestRootDisposable(), descriptor));
        environment.getRunner().execute(environment);
        return awaitProcess();
    }

    /**
     * Starts a debug session with the given trace, which IntelliJ would show once it is suspended, and which has no
     * tabs until then, and returns its process.
     */
    private @NotNull DAPDebugProcess debugWithoutTabs(@NotNull ServerTrace trace) throws Exception {
        var environment = environment(trace);
        var state = (DAPCommandLineState) environment.getState();
        assertNotNull(state);
        XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("trace", null, true,
                new XDebugProcessStarter() {
                    @Override
                    public @NotNull XDebugProcess start(@NotNull XDebugSession session) throws ExecutionException {
                        return new DAPDebugProcess(state, session,
                                state.execute(environment.getExecutor(), environment.getRunner()), true);
                    }
                });
        return awaitProcess();
    }

    private @NotNull DAPDebugProcess awaitProcess() {
        PlatformTestUtil.waitWithEventsDispatching("the session starts", () -> sessions().length == 1, BOUND_SECONDS);
        return (DAPDebugProcess) sessions()[0].getDebugProcess();
    }

    private @NotNull ExecutionEnvironment environment(@NotNull ServerTrace trace) throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("trace",
                type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerName("trace");
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setDapParameters("{}");
        configuration.setServerTrace(trace);
        return ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(),
                configuration).build();
    }

    private XDebugSession @NotNull [] sessions() {
        return XDebuggerManager.getInstance(getProject()).getDebugSessions();
    }

    /**
     * A DAP server whose program prints two lines, and which doesn't know its threads.
     */
    private static class AttachServer {

        private final ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());

        AttachServer() throws IOException {
            CompletableFuture.runAsync(() -> {
                try {
                    while (true) {
                        var socket = serverSocket.accept();
                        var connection = new Connection();
                        var launcher = DSPLauncher.createServerLauncher(connection, socket.getInputStream(),
                                socket.getOutputStream());
                        connection.client = launcher.getRemoteProxy();
                        launcher.startListening();
                    }
                } catch (IOException e) {
                    // closed by the test
                }
            });
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        private static class Connection implements IDebugProtocolServer {

            private volatile IDebugProtocolClient client;

            @Override
            public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
                var capabilities = new Capabilities();
                capabilities.setSupportsConfigurationDoneRequest(true);
                return CompletableFuture.completedFuture(capabilities);
            }

            @Override
            public CompletableFuture<Void> attach(Map<String, Object> args) {
                return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
            }

            @Override
            public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
                var output = new OutputEventArguments();
                output.setCategory(OutputEventArgumentsCategory.STDOUT);
                output.setOutput(PROGRAM_OUTPUT);
                client.output(output);
                return CompletableFuture.completedFuture(null);
            }

            @Override
            public CompletableFuture<ThreadsResponse> threads() {
                return CompletableFuture.failedFuture(new ResponseErrorException(
                        new ResponseError(ResponseErrorCode.InternalError, THREADS_ERROR, null)));
            }

            @Override
            public CompletableFuture<Void> disconnect(DisconnectArguments args) {
                return CompletableFuture.completedFuture(null);
            }
        }
    }
}
