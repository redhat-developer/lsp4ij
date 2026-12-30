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

import com.google.gson.Gson;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterProcessEnd;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.debug.json.DebugMessageJsonHandler;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * An attach whose configuration starts the debug adapter (#2337): the session starts the adapter's command, as a
 * launch does, talks to it over its standard input and output, and sends it the attach request.
 */
public class DAPAttachStartsTheDebugAdapterSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the debug adapter, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private XDebugSession session;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (session != null) {
                var process = session.getDebugProcess().getProcessHandler();
                PlatformTestUtil.waitWithEventsDispatching("the end of the debug adapter's process is notified",
                        () -> DebugAdapterProcessEnd.isNotified(process), BOUND_SECONDS);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAnAttachThatStartsTheDebugAdapterSendsItTheAttachRequestOverItsStandardStreams() throws Exception {
        // in a folder that the test framework deletes after the test
        Path record = getTempDir().createDir().resolve("requests.txt");
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("attach", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachStartServer(true);
        configuration.setCommand(adapterCommand(record));
        configuration.setDapParameters("{\"processId\": 4242}");

        // the debug process connects to the debug adapter in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the debug adapter gets the request that starts its session", () -> {
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            if (sessions.length == 1) {
                // Kept also once it ends, so that the end of the test waits for its process
                session = sessions[0];
            }
            return session != null && holdsALine(record);
        }, BOUND_SECONDS);

        String requests = Files.readString(record);
        assertTrue("the started debug adapter gets the attach request with the configuration: " + requests,
                requests.startsWith("attach {processId=4242"));
        assertFalse("an attach sends no launch request: " + requests, requests.contains("launch"));

        // The session's stop ends the debug adapter that it started
        var process = session.getDebugProcess().getProcessHandler();
        session.stop();
        PlatformTestUtil.waitWithEventsDispatching("the debug adapter ends with its session",
                process::isProcessTerminated, BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                DAPAttachStartsTheDebugAdapterSessionTest::isConnectionClosed, BOUND_SECONDS);
    }

    /**
     * Returns true once the connection of the session to the debug adapter has closed. The client reads the output of
     * the debug adapter until its pipe closes, which on Windows comes a moment after the process has ended; the threads
     * that read it would otherwise outlive the test, which fails it with a leaked thread.
     */
    static boolean isConnectionClosed() {
        return Thread.getAllStackTraces().values().stream()
                .flatMap(Arrays::stream)
                .noneMatch(frame -> frame.getClassName().equals(DAPClient.class.getName())
                        && frame.getMethodName().contains("endWhenTheConnectionCloses"));
    }

    /**
     * Returns true when the given record of the debug adapter holds a whole line: the debug adapter creates the file
     * before it writes the line into it, so the file can exist and still be empty.
     */
    static boolean holdsALine(@NotNull Path record) {
        try {
            return Files.exists(record) && Files.readString(record).endsWith("\n");
        } catch (IOException e) {
            return false;
        }
    }

    /**
     * Returns the command that runs {@link StdioAttachAdapter} with the Java of this test, which records its requests
     * in the given file. Its class path holds only what the adapter needs, so that the command stays short.
     */
    static @NotNull String adapterCommand(@NotNull Path record) throws IOException {
        String java = javaExecutable();
        String classPath = Stream.of(StdioAttachAdapter.class, DSPLauncher.class, Launcher.class,
                        DebugMessageJsonHandler.class, Gson.class)
                .map(DAPAttachStartsTheDebugAdapterSessionTest::location)
                .distinct()
                .collect(Collectors.joining(File.pathSeparator));
        return quote(java) + " -cp " + quote(classPath) + " " + StdioAttachAdapter.class.getName() + " " + quote(record.toString());
    }

    /**
     * Returns the jar or the folder of classes that holds the given class.
     */
    private static @NotNull String location(@NotNull Class<?> type) {
        String path = PathManager.getJarPathForClass(type);
        assertNotNull("the jar or the folder of " + type, path);
        return path;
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
