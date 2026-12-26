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

import com.intellij.execution.Executor;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.executors.DefaultRunExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.ui.RunContentDescriptor;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JPanel;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@code Show Installer Tab}, in the notification of the installation of a debug adapter which failed, brings the debug
 * session of that debug adapter to the front, also in IntelliJ 2026.1 and later, where the descriptor which the session
 * gives is in no tool window (#2916).
 */
public class DAPShowInstallerTabTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private final UserDefinedDebugAdapterServerDefinition debugAdapter = new UserDefinedDebugAdapterServerDefinition(
            UUID.randomUUID().toString(), "Test debug adapter", "never-started-debug-adapter", List.of(), List.of());
    private AttachServer server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new AttachServer();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var session : sessions()) {
                if (!session.isStopped()) {
                    session.stop();
                }
            }
            DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
            server.close();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testShowInstallerTabBringsTheSessionToTheFront() throws Exception {
        var executor = DefaultDebugExecutor.getDebugExecutorInstance();

        assertBroughtToTheFront(executor, executor, executor);
    }

    public void testShowInstallerTabBringsASessionWhichRunStartedToTheFront() throws Exception {
        var executor = DefaultRunExecutor.getRunExecutorInstance();

        // In the Run tool window, as in IntelliJ 2025.3
        assertBroughtToTheFront(executor, executor, executor);
    }

    public void testShowInstallerTabFindsASessionWhichRunStartedInTheDebugToolWindow() throws Exception {
        var debugExecutor = DefaultDebugExecutor.getDebugExecutorInstance();

        // As since IntelliJ 2026.1
        assertBroughtToTheFront(DefaultRunExecutor.getRunExecutorInstance(), debugExecutor, debugExecutor);
    }

    /**
     * Starts a session with the given executor, which the tool window of the given other one shows, and checks that
     * Show Installer Tab brings the content of its process to the front, in the tool window of the expected one. The
     * tool windows don't show the sessions of a headless IDE, so that this records what is asked of them.
     */
    private void assertBroughtToTheFront(@NotNull Executor executor,
                                         @NotNull Executor shownBy,
                                         @NotNull Executor expected) throws Exception {
        var broughtToTheFront = new CopyOnWriteArrayList<Pair<Object, Object>>();
        var platformManager = RunContentManager.getInstance(getProject());
        var manager = (RunContentManager) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{RunContentManager.class}, (proxy, method, args) -> {
                    if (method.getName().equals("toFrontRunContent")) {
                        broughtToTheFront.add(Pair.create(args[0], args[1]));
                        return null;
                    }
                    if (method.getName().equals("findContentDescriptor")) {
                        // By the process of the session, as the tool window finds its content
                        return args[0] == shownBy && isProcessOfTheSession(args[1])
                                ? new RunContentDescriptor(null, (ProcessHandler) args[1], new JPanel(), "shown")
                                : null;
                    }
                    try {
                        return method.invoke(platformManager, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        ServiceContainerUtil.replaceService(getProject(), RunContentManager.class, manager, getTestRootDisposable());
        var session = start(executor);

        var action = DAPDebugProcess.createShowInstallerTabAction(getProject(), debugAdapter);
        var notification = new Notification("LSP4IJ", "The installation failed.", NotificationType.ERROR);
        // The layout of the session, with its tab "Installer", can come later than the session
        PlatformTestUtil.waitWithEventsDispatching("Show Installer Tab brings the session to the front", () -> {
            Notification.fire(notification, action, null);
            return !broughtToTheFront.isEmpty();
        }, BOUND_SECONDS);
        assertEquals(Pair.create(expected, session.getDebugProcess().getProcessHandler()), broughtToTheFront.get(0));
        PlatformTestUtil.waitWithEventsDispatching("Show Installer Tab selects the tab",
                ((DAPDebugProcess) session.getDebugProcess())::isInstallerTabSelected, BOUND_SECONDS);
    }

    private boolean isProcessOfTheSession(@Nullable Object processHandler) {
        return Arrays.stream(sessions())
                .anyMatch(session -> session.getDebugProcess().getProcessHandler() == processHandler);
    }

    /**
     * Starts a session of the debug adapter with the given executor, and returns it once it is configured.
     */
    private @NotNull XDebugSession start(@NotNull Executor executor) throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("installer-tab",
                type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(debugAdapter.getId());
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setDapParameters("{}");
        var environment = ExecutionEnvironmentBuilder.create(getProject(), executor, configuration).build();
        // No tool window shows the content of a headless session, and disposes it as it closes
        environment.setCallback(descriptor -> Disposer.register(getTestRootDisposable(), descriptor));
        environment.getRunner().execute(environment);

        PlatformTestUtil.waitWithEventsDispatching("the session starts and is configured",
                () -> server.configurations.get() > 0 && sessions().length == 1, BOUND_SECONDS);
        return sessions()[0];
    }

    private XDebugSession @NotNull [] sessions() {
        return XDebuggerManager.getInstance(getProject()).getDebugSessions();
    }

    /**
     * A DAP server of a program with one thread, 'main'.
     */
    private static class AttachServer {

        private final ServerSocket serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        private final AtomicInteger configurations = new AtomicInteger();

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
