/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.console;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterProcessEnd;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A debug adapter that talks DAP over its process's stdio, as debugpy's adapter does, writes the DAP messages on its
 * standard output, which only the DAP client reads: the debug console shows none of them, also a message much larger
 * than a read of the process output, or one written in pieces, or several written at once, whatever the trace setting
 * (#2494). It shows the debug adapter's standard error and the program's output, which comes as an 'output' event.
 */
public class DAPStdioConsoleSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the debug adapter, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private final AtomicReference<XDebugSession> session = new AtomicReference<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(XDebuggerManager.TOPIC,
                new XDebuggerManagerListener() {
                    @Override
                    public void processStarted(@NotNull XDebugProcess debugProcess) {
                        session.set(debugProcess.getSession());
                    }
                });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var debugSession = session.get();
            if (debugSession != null && !debugSession.isStopped()) {
                debugSession.stop();
            }
            PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                    DAPStdioConsoleSessionTest::isConnectionClosed, BOUND_SECONDS);
            if (debugSession != null) {
                var process = debugSession.getDebugProcess().getProcessHandler();
                PlatformTestUtil.waitWithEventsDispatching("the end of the debug adapter's process is notified",
                        () -> DebugAdapterProcessEnd.isNotified(process), BOUND_SECONDS);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheConsoleShowsNoDapMessageOfAStdioDebugAdapter() throws Exception {
        String classPath = PathManager.getJarPathForClass(StdioDebugAdapter.class);
        assertNotNull("the folder of the classes of the tests", classPath);
        debug(quote(javaExecutable()) + " -cp " + quote(classPath) + " " + StdioDebugAdapter.class.getName());

        // The 'output' event comes after the 'initialize' response, which is much larger than a read of the process
        // output, and after the two messages written at once
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows the program's output, not:\n" + getConsoleText(),
                () -> getConsoleText().contains(StdioDebugAdapter.PROGRAM_OUTPUT), BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows the standard error of the debug adapter, not:\n"
                + getConsoleText(), () -> getConsoleText().contains(StdioDebugAdapter.STDERR_LINE), BOUND_SECONDS);

        String console = getConsoleText();
        for (String dap : List.of("Content-Length", "\"seq\"", "\"request_seq\"", "\"type\": \"event\"",
                StdioDebugAdapter.PADDING_FIELD, "xxxxxxxxxx", "yyyyyyyyyy")) {
            assertFalse("the console shows no part of a DAP message, " + dap + ", in:\n" + console, console.contains(dap));
        }
    }

    /**
     * Debugs a launch configuration whose debug adapter runs the given command and talks over its stdio, with the trace
     * off.
     */
    private void debug(@NotNull String command) throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("stdio", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerName("stdio");
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setCommand(command);
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TIMEOUT);
        configuration.setConnectTimeout(0);
        configuration.setDapParameters("{\"request\": \"launch\"}");

        // the debug process connects to the debug adapter in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
    }

    private @NotNull String getConsoleText() {
        var debugSession = session.get();
        var console = debugSession != null ? (ConsoleViewImpl) debugSession.getConsoleView() : null;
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
     * Returns true once the connection of the session to the debug adapter has closed. The client reads the output of
     * the debug adapter until its pipe closes, which on Windows comes a moment after the process has ended; the threads
     * that read it would otherwise outlive the test, which fails it with a leaked thread.
     */
    private static boolean isConnectionClosed() {
        return Thread.getAllStackTraces().values().stream()
                .flatMap(Arrays::stream)
                .noneMatch(frame -> frame.getClassName().equals(DAPClient.class.getName())
                        && frame.getMethodName().contains("endWhenTheConnectionCloses"));
    }

    private static @NotNull String quote(@NotNull String text) {
        return "\"" + text + "\"";
    }

    /**
     * Returns the Java executable of this test's JVM.
     */
    private static @NotNull String javaExecutable() {
        return ProcessHandle.current().info().command()
                .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
    }
}
