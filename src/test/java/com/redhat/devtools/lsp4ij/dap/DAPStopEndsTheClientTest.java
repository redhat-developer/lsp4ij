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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Stopping a debug session ends its DAP client, also when the debug adapter doesn't answer and goes on running, and
 * when the session stops while its client is being created or connected (#2509). Otherwise a thread of the client, or
 * the task which starts the session, waits for good for a debug adapter which never answers or closes its connection.
 */
public class DAPStopEndsTheClientTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session, its client and the debug adapter, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private SilentDebugAdapterServer server;
    private StopTestServerDefinition serverDefinition;
    private XDebugSession session;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (serverDefinition != null) {
                // lets a client which a test held back go on, so that the debug process doesn't wait for it
                serverDefinition.mayCreateClient.complete(null);
                serverDefinition.mayFinishConnecting.complete(null);
                DebugAdapterManager.getInstance().removeDebugAdapterServer(serverDefinition);
            }
            if (server != null) {
                server.close();
            }
        } finally {
            super.tearDown();
        }
    }

    public void testStoppingASessionWhoseDebugAdapterDoesNotAnswerEndsItsClient() throws Exception {
        debug(true, true);
        PlatformTestUtil.waitWithEventsDispatching("the client sends 'initialize'",
                () -> server.hasRead("\"initialize\""), BOUND_SECONDS);

        session.stop();

        PlatformTestUtil.waitWithEventsDispatching("the client sends 'disconnect'",
                () -> server.hasRead("\"disconnect\""), BOUND_SECONDS);
        // The debug adapter never answers 'disconnect', and goes on running with its connection open
        PlatformTestUtil.waitWithEventsDispatching("the client ends all the same",
                serverDefinition.clientDisposed::isDone, BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                () -> server.hasClosedAConnectionWhichRead("\"disconnect\""), BOUND_SECONDS);
    }

    public void testStoppingASessionWhileItsClientIsCreatedEndsTheClient() throws Exception {
        debug(false, true);
        PlatformTestUtil.waitWithEventsDispatching("the debug process creates its client",
                serverDefinition.creatingClient::isDone, BOUND_SECONDS);

        session.stop();
        // The stop ends the debug process before it has a client
        waitForConsoleLine("Disconnected successfully from the debug server.");
        serverDefinition.mayCreateClient.complete(null);

        PlatformTestUtil.waitWithEventsDispatching(() -> "the client which the debug process created meanwhile ends, "
                        + "but the console shows:\n" + getConsoleText(),
                serverDefinition.clientDisposed::isDone, BOUND_SECONDS);
        // Everything the client sent has been read once its connection closed
        PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                () -> server.hasClosedAConnectionWhichRead(""), BOUND_SECONDS);
        assertFalse("the client doesn't start the session", server.hasRead("\"initialize\""));
    }

    public void testStoppingASessionWhileItsClientConnectsEndsTheStart() throws Exception {
        debug(true, false);
        PlatformTestUtil.waitWithEventsDispatching("the client connects, and sends 'initialize'",
                () -> serverDefinition.connecting.isDone() && server.hasRead("\"initialize\""), BOUND_SECONDS);

        session.stop();
        // The stop ends the debug process before it has the future of the connection
        waitForConsoleLine("Disconnected successfully from the debug server.");
        serverDefinition.mayFinishConnecting.complete(null);

        // The debug adapter never answers 'initialize': the task which starts the session waits for that answer until
        // the future is cancelled
        PlatformTestUtil.waitWithEventsDispatching(() -> "the start of the session ends, but the console shows:\n"
                        + getConsoleText(),
                () -> serverDefinition.connecting.join().isCancelled(), BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the client ends",
                serverDefinition.clientDisposed::isDone, BOUND_SECONDS);
    }

    /**
     * Starts debugging, attached to a new {@link SilentDebugAdapterServer} with the client of a new
     * {@link StopTestServerDefinition}, and waits for the session.
     *
     * @param createClient     true to create the client of the session at once, and false to hold it back until the
     *                         test completes {@link StopTestServerDefinition#mayCreateClient}.
     * @param finishConnecting true to let the client finish connecting at once, and false to hold it back, once it
     *                         has sent 'initialize', until the test completes
     *                         {@link StopTestServerDefinition#mayFinishConnecting}.
     */
    private void debug(boolean createClient, boolean finishConnecting) throws Exception {
        server = new SilentDebugAdapterServer();
        serverDefinition = new StopTestServerDefinition();
        if (createClient) {
            serverDefinition.mayCreateClient.complete(null);
        }
        if (finishConnecting) {
            serverDefinition.mayFinishConnecting.complete(null);
        }
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(serverDefinition);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("stop", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        configuration.setServerId(serverDefinition.getId());
        // the debug process creates and connects its client in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null;
        }, BOUND_SECONDS);
    }

    private void waitForConsoleLine(@NotNull String line) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows \"" + line + "\", not:\n" + getConsoleText(),
                () -> getConsoleText().contains(line), BOUND_SECONDS);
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
     * A debug adapter which reads its requests, never answers them, and keeps each connection open until the client
     * closes it, as a debug adapter which goes on running does.
     */
    private static class SilentDebugAdapterServer {

        private final ServerSocket serverSocket;
        private final List<Connection> connections = new CopyOnWriteArrayList<>();
        // Threads of its own for its blocking accept and reads: on the common pool they could take all its threads, as
        // on a runner with 3 processors, and a task of the client on that pool would never run
        private final ExecutorService threads = Executors.newCachedThreadPool();
        private final Future<?> accepting;

        SilentDebugAdapterServer() throws IOException {
            serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            accepting = threads.submit(() -> {
                try {
                    while (true) {
                        var connection = new Connection(serverSocket.accept());
                        connections.add(connection);
                        threads.execute(connection::readUntilClosed);
                    }
                } catch (IOException e) {
                    // closed by the test
                }
            });
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        boolean hasRead(@NotNull String text) {
            return connections.stream().anyMatch(connection -> connection.read().contains(text));
        }

        boolean hasClosedAConnectionWhichRead(@NotNull String text) {
            return connections.stream().anyMatch(connection -> connection.closed.isDone() && connection.read().contains(text));
        }

        void close() throws Exception {
            serverSocket.close();
            // No connection is accepted once the accept loop has ended, so that each one is closed below
            accepting.get(BOUND_SECONDS, TimeUnit.SECONDS);
            for (Connection connection : connections) {
                connection.socket.close();
            }
            threads.shutdown();
            assertTrue("the threads of the debug adapter end", threads.awaitTermination(BOUND_SECONDS, TimeUnit.SECONDS));
        }

        /**
         * A connection of a client.
         */
        private static class Connection {

            private final Socket socket;
            private final ByteArrayOutputStream read = new ByteArrayOutputStream();
            private final CompletableFuture<Void> closed = new CompletableFuture<>();

            Connection(@NotNull Socket socket) {
                this.socket = socket;
            }

            void readUntilClosed() {
                try (InputStream in = socket.getInputStream()) {
                    byte[] buffer = new byte[4096];
                    int count;
                    while ((count = in.read(buffer)) != -1) {
                        synchronized (read) {
                            read.write(buffer, 0, count);
                        }
                    }
                } catch (IOException e) {
                    // closed by the test
                } finally {
                    closed.complete(null);
                }
            }

            @NotNull
            String read() {
                synchronized (read) {
                    return read.toString(StandardCharsets.UTF_8);
                }
            }
        }
    }

    /**
     * A debug adapter definition whose client says when the debug process starts to create it, when it has sent
     * 'initialize', with the future of its answer, and when it is disposed. The debug process gets the client only
     * once the test completes {@link #mayCreateClient}, and the client returns from connectToServer only once the test
     * completes {@link #mayFinishConnecting}.
     */
    private static class StopTestServerDefinition extends DebugAdapterServerDefinition {

        private final CompletableFuture<Void> creatingClient = new CompletableFuture<>();
        private final CompletableFuture<Void> mayCreateClient = new CompletableFuture<>();
        private final CompletableFuture<CompletableFuture<Void>> connecting = new CompletableFuture<>();
        private final CompletableFuture<Void> mayFinishConnecting = new CompletableFuture<>();
        private final CompletableFuture<Void> clientDisposed = new CompletableFuture<>();

        StopTestServerDefinition() {
            super("dap-stop-ends-the-client-test", "Stop ends the client");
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
                            creatingClient.complete(null);
                            mayCreateClient.orTimeout(BOUND_SECONDS, TimeUnit.SECONDS).join();
                            return new DAPClient(debugProcess, dapParameters, isDebug, debugMode, serverTrace, parentClient) {
                                @Override
                                public @NotNull CompletableFuture<Void> connectToServer(@NotNull ProgressIndicator indicator) {
                                    var initialized = super.connectToServer(indicator);
                                    connecting.complete(initialized);
                                    mayFinishConnecting.orTimeout(BOUND_SECONDS, TimeUnit.SECONDS).join();
                                    return initialized;
                                }

                                @Override
                                public void dispose() {
                                    super.dispose();
                                    clientDisposed.complete(null);
                                }
                            };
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
}
