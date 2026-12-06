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
import java.util.concurrent.TimeUnit;

/**
 * Stopping a debug session ends its DAP client, also when the debug adapter doesn't answer and goes on running, and
 * when the session stops while its client is being created (#2509). Otherwise a thread of the client waits for good
 * for a connection which the debug adapter never closes.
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
            if (serverDefinition != null) {
                // lets a client which a test held back be created, so that the debug process doesn't wait for it
                serverDefinition.mayCreateClient.complete(null);
                DebugAdapterManager.getInstance().removeDebugAdapterServer(serverDefinition);
            }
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

    public void testStoppingASessionWhoseDebugAdapterDoesNotAnswerEndsItsClient() throws Exception {
        debug(true);
        PlatformTestUtil.waitWithEventsDispatching("the client sends 'initialize'",
                () -> server.hasRead("\"initialize\""), BOUND_SECONDS);

        session.stop();

        PlatformTestUtil.waitWithEventsDispatching("the client sends 'disconnect'",
                () -> server.hasRead("\"disconnect\""), BOUND_SECONDS);
        // The debug adapter never answers 'disconnect', and goes on running with its connection open
        PlatformTestUtil.waitWithEventsDispatching("the client ends all the same",
                serverDefinition.clientDisposed::isDone, BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                () -> server.hasClosedTheConnectionWhichRead("\"disconnect\""), BOUND_SECONDS);
    }

    public void testStoppingASessionWhileItsClientIsCreatedEndsTheClient() throws Exception {
        debug(false);
        PlatformTestUtil.waitWithEventsDispatching("the debug process creates its client",
                serverDefinition.creatingClient::isDone, BOUND_SECONDS);

        session.stop();
        // The stop ends the debug process before it has a client
        PlatformTestUtil.waitWithEventsDispatching(() -> "the stop ends the debug process, but the console shows:\n"
                        + getConsoleText(),
                () -> getConsoleText().contains("Disconnected successfully from the debug server."), BOUND_SECONDS);
        serverDefinition.mayCreateClient.complete(null);

        PlatformTestUtil.waitWithEventsDispatching("the client which the debug process created meanwhile ends",
                serverDefinition.clientDisposed::isDone, BOUND_SECONDS);
        assertFalse("the client doesn't start the session", server.hasRead("\"initialize\""));
    }

    /**
     * Starts debugging, attached to a new {@link SilentDebugAdapterServer} with the client of a new
     * {@link StopTestServerDefinition}, and waits for the session.
     *
     * @param createClient true to create the client of the session at once, and false to hold it back until the test
     *                     completes {@link StopTestServerDefinition#mayCreateClient}.
     */
    private void debug(boolean createClient) throws Exception {
        server = new SilentDebugAdapterServer();
        serverDefinition = new StopTestServerDefinition();
        if (createClient) {
            serverDefinition.mayCreateClient.complete(null);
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

        SilentDebugAdapterServer() throws IOException {
            serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            CompletableFuture.runAsync(() -> {
                try {
                    while (true) {
                        var connection = new Connection(serverSocket.accept());
                        connections.add(connection);
                        CompletableFuture.runAsync(connection::readUntilClosed);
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

        boolean hasClosedTheConnectionWhichRead(@NotNull String text) {
            return connections.stream().anyMatch(connection -> connection.read().contains(text) && connection.closed.isDone());
        }

        void close() throws IOException {
            serverSocket.close();
            for (Connection connection : connections) {
                connection.socket.close();
            }
        }

        /**
         * A connection of a client, or of the check that the port is open, which connects and closes at once.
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
     * A debug adapter whose client tells when the debug process creates it and when it is disposed, and which the
     * debug process creates only once the test lets it.
     */
    private static class StopTestServerDefinition extends DebugAdapterServerDefinition {

        private final CompletableFuture<Void> creatingClient = new CompletableFuture<>();
        private final CompletableFuture<Void> mayCreateClient = new CompletableFuture<>();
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
