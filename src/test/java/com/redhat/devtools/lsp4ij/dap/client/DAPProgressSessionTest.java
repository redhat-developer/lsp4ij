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
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.impl.CoreProgressManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.CancelArguments;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.ProgressEndEventArguments;
import org.eclipse.lsp4j.debug.ProgressStartEventArguments;
import org.eclipse.lsp4j.debug.ProgressUpdateEventArguments;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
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
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The progress of a DAP server, in a debug session: the client declares {@code supportsProgressReporting}, each
 * progress shows as a background task, and the user's cancel of a cancellable one sends the {@code cancel} request with
 * its {@code progressId} (#2107).
 */
public class DAPProgressSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final String CONFIGURATION_NAME = "progress";

    // Runs the background tasks as outside tests, where a task has an indicator which shows its title and text
    private static final String IGNORE_HEADLESS = "intellij.progress.task.ignoreHeadless";

    private ProgressServer server;
    private XDebugSession session;
    private @Nullable String ignoreHeadless;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ignoreHeadless = System.setProperty(IGNORE_HEADLESS, "true");
    }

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
            if (ignoreHeadless != null) {
                System.setProperty(IGNORE_HEADLESS, ignoreHeadless);
            } else {
                System.clearProperty(IGNORE_HEADLESS);
            }
            super.tearDown();
        }
    }

    public void testTheInitializeRequestSaysThatTheClientReportsProgress() throws Exception {
        debug();

        var arguments = server.initializeArguments;
        assertNotNull("The DAP server got the arguments of 'initialize'", arguments);
        assertEquals("supportsProgressReporting in the arguments of 'initialize'", Boolean.TRUE, arguments.getSupportsProgressReporting());
    }

    public void testAProgressShowsAsATaskWhichEndsWithIt() throws Exception {
        debug();

        server.progressStart("load", "Loading symbols", "libc", false);
        var indicator = waitForIndicator("libc");

        server.progressUpdate("load", "libm", 50.0);
        PlatformTestUtil.waitWithEventsDispatching("the task shows the update",
                () -> "libm".equals(indicator.getText2()) && indicator.getFraction() == 0.5, BOUND_SECONDS);

        server.progressEnd("load");
        PlatformTestUtil.waitWithEventsDispatching("the task ends with its progress", () -> !indicator.isRunning(), BOUND_SECONDS);
        assertEquals(List.of(), server.cancels);
    }

    public void testCancellingTheTaskOfACancellableProgressSendsCancelWithItsId() throws Exception {
        debug();

        server.progressStart("approval", "Waiting for browser approval", "Open the page in the browser", true);
        var indicator = waitForIndicator("Open the page in the browser");

        // as the user does with the button of the task
        indicator.cancel();
        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the cancel request of the progress",
                () -> !server.cancels.isEmpty(), BOUND_SECONDS);
        assertEquals(List.of("progressId=approval, requestId=null"), server.cancels);

        // DAP: the progress still ends with 'progressEnd'
        server.progressEnd("approval");
        PlatformTestUtil.waitWithEventsDispatching("the task ends", () -> !indicator.isRunning(), BOUND_SECONDS);
        assertEquals(List.of("progressId=approval, requestId=null"), server.cancels);
    }

    /**
     * Waits until a background task which shows the given message runs, as it does
     * {@value DAPProgressManager#SHOW_DELAY_MILLIS} ms after its progress started, and returns its indicator. The
     * title of a task is not in its indicator, whose second line shows the message of the progress.
     */
    private static @NotNull ProgressIndicator waitForIndicator(@NotNull String message) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "a task which shows '" + message + "' runs, among: "
                        + CoreProgressManager.getCurrentIndicators().stream()
                        .map(indicator -> indicator.getClass().getSimpleName() + " '" + indicator.getText2() + "'")
                        .toList(),
                () -> findIndicator(message) != null, BOUND_SECONDS);
        return Objects.requireNonNull(findIndicator(message));
    }

    private static @Nullable ProgressIndicator findIndicator(@NotNull String message) {
        return CoreProgressManager.getCurrentIndicators().stream()
                .filter(indicator -> message.equals(indicator.getText2()))
                .findFirst()
                .orElse(null);
    }

    /**
     * Starts debugging, attached to a new {@link ProgressServer}, and waits until the session is configured.
     */
    private void debug() throws Exception {
        server = new ProgressServer();
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration(CONFIGURATION_NAME, type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        // the debug process connects to the DAP server in the background, as it does outside tests (setUp)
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
     * A DAP server of a program with one thread, 'main', which sends the progress events that the test asks for, and
     * records the 'cancel' requests of the client.
     */
    private static class ProgressServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final CompletableFuture<Void> configured = new CompletableFuture<>();
        private final List<String> cancels = new CopyOnWriteArrayList<>();
        private volatile @Nullable InitializeRequestArguments initializeArguments;
        private volatile IDebugProtocolClient client;

        ProgressServer() throws IOException {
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
            }, "Progress DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        void progressStart(@NotNull String id, @NotNull String title, @NotNull String message, boolean cancellable) {
            var args = new ProgressStartEventArguments();
            args.setProgressId(id);
            args.setTitle(title);
            args.setMessage(message);
            args.setCancellable(cancellable);
            client.progressStart(args);
        }

        void progressUpdate(@NotNull String id, @Nullable String message, @Nullable Double percentage) {
            var args = new ProgressUpdateEventArguments();
            args.setProgressId(id);
            args.setMessage(message);
            args.setPercentage(percentage);
            client.progressUpdate(args);
        }

        void progressEnd(@NotNull String id) {
            var args = new ProgressEndEventArguments();
            args.setProgressId(id);
            client.progressEnd(args);
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            initializeArguments = args;
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> cancel(CancelArguments args) {
            cancels.add("progressId=" + args.getProgressId() + ", requestId=" + args.getRequestId());
            return CompletableFuture.completedFuture(null);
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
        public CompletableFuture<ThreadsResponse> threads() {
            var thread = new Thread();
            thread.setId(1);
            thread.setName("main");
            var response = new ThreadsResponse();
            response.setThreads(new Thread[]{thread});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
