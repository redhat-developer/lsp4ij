/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.runners.ExecutionUtil;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Rerun of a DAP debug session that still runs, as the Rerun button of its tab does: IntelliJ stops the session, waits
 * until its process has ended, and runs the configuration again from where the documents can't be saved. The DAP
 * runner then saves them as soon as it can, before the run, instead of failing with "Write-unsafe context".
 */
public class DAPRerunTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private RerunServer server;

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var session : XDebuggerManager.getInstance(getProject()).getDebugSessions()) {
                if (!session.isStopped()) {
                    session.stop();
                }
            }
            if (server != null) {
                server.close();
            }
        } finally {
            super.tearDown();
        }
    }

    public void testARerunOfASessionThatRunsRunsTheConfigurationAgain() throws Exception {
        server = new RerunServer();
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("rerun", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        var environment = ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(),
                configuration).build();
        environment.getRunner().execute(environment);
        var session = waitForTheSessionOfAttach(1);

        // As the Rerun button of the session's tab does
        environment.setContentToReuse(session.getRunContentDescriptor());
        ExecutionUtil.restart(environment);

        PlatformTestUtil.waitWithEventsDispatching("the configuration runs again, which attaches again",
                () -> server.attaches.get() == 2, BOUND_SECONDS);
        var rerun = waitForTheSessionOfAttach(2);
        assertNotSame("the rerun has a session of its own", session, rerun);
        assertTrue("the earlier session has stopped", session.isStopped());
    }

    /**
     * Waits until the given attach is configured, and returns the debug session that runs then.
     */
    private XDebugSession waitForTheSessionOfAttach(int attach) {
        XDebugSession[] running = new XDebugSession[1];
        PlatformTestUtil.waitWithEventsDispatching("the debug session of attach " + attach + " starts and is configured", () -> {
            var sessions = Arrays.stream(XDebuggerManager.getInstance(getProject()).getDebugSessions())
                    .filter(session -> !session.isStopped())
                    .toList();
            running[0] = sessions.size() == 1 ? sessions.get(0) : null;
            return running[0] != null && server.configurations.get() >= attach;
        }, BOUND_SECONDS);
        return running[0];
    }

    /**
     * A DAP server of a program with one thread, 'main', which accepts a connection per run of the configuration.
     */
    private static class RerunServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final AtomicInteger attaches = new AtomicInteger();
        private final AtomicInteger configurations = new AtomicInteger();

        RerunServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            CompletableFuture.runAsync(() -> {
                try {
                    while (true) {
                        var socket = serverSocket.accept();
                        var connection = new Connection();
                        var launcher = DSPLauncher.createServerLauncher(connection, socket.getInputStream(), socket.getOutputStream());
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

        /**
         * The DAP server of one connection.
         */
        private class Connection implements IDebugProtocolServer {

            private volatile IDebugProtocolClient client;

            @Override
            public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
                var capabilities = new Capabilities();
                capabilities.setSupportsConfigurationDoneRequest(true);
                return CompletableFuture.completedFuture(capabilities);
            }

            @Override
            public CompletableFuture<Void> attach(Map<String, Object> args) {
                attaches.incrementAndGet();
                return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
            }

            @Override
            public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
                configurations.incrementAndGet();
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
            public CompletableFuture<Void> disconnect(DisconnectArguments args) {
                return CompletableFuture.completedFuture(null);
            }
        }
    }
}
