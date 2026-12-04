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
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.PathManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A debug adapter whose process ends by itself before it answered the 'initialize' request, as one which {@code node}
 * runs when {@code node} can't run, is reported as a debug adapter which didn't start, in the console and in a
 * balloon, with its exit code and the end of its error output, and not as "Disconnected successfully from the debug
 * server." (#2481). A debug adapter which the Stop button ends while the session starts is no failure.
 */
public class DAPAdapterExitsAtStartTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the debug adapter, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final String DISCONNECTED = "Disconnected successfully from the debug server.";

    private final AtomicReference<XDebugSession> session = new AtomicReference<>();
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(XDebuggerManager.TOPIC,
                new XDebuggerManagerListener() {
                    @Override
                    public void processStarted(@NotNull XDebugProcess debugProcess) {
                        // The session of a debug adapter which ends at once stops before a test could look it up
                        session.set(debugProcess.getSession());
                    }
                });
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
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
                    DAPAdapterExitsAtStartTest::isConnectionClosed, BOUND_SECONDS);
        } finally {
            super.tearDown();
        }
    }

    public void testADebugAdapterWhichEndsBeforeItAnsweredInitializeDidNotStart() throws Exception {
        // As the Java of this test without the class it runs, which exits with code 1 and says why on its error output
        debug(quote(javaExecutable()) + " -cp " + quote(getTempDir().createDir().toString()) + " NoSuchDebugAdapter");

        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says that the debug adapter did not start, not:\n"
                        + getConsoleText(),
                () -> getConsoleText().contains("exited with code 1 before it answered the 'initialize' request"),
                BOUND_SECONDS);
        String console = getConsoleText();
        assertTrue("the console names the debug adapter: " + console,
                console.contains(DAPBundle.message("dap.session.adapter.exited", "exits-at-start", "1")));
        String errorOutput = DAPBundle.message("dap.session.adapter.exited.errorOutput") + "\n";
        assertTrue("the console shows the end of the error output of the debug adapter: " + console,
                console.contains(errorOutput));
        assertTrue("the end of the error output is what the debug adapter wrote on it: " + console,
                console.substring(console.indexOf(errorOutput)).contains("Could not find or load main class NoSuchDebugAdapter"));
        assertFalse("a debug adapter which did not start is not disconnected successfully: " + console,
                console.contains(DISCONNECTED));

        PlatformTestUtil.waitWithEventsDispatching("a balloon says that the debug adapter did not start",
                () -> notifications.stream().anyMatch(DAPAdapterExitsAtStartTest::isStartFailure), BOUND_SECONDS);
        Notification balloon = notifications.stream().filter(DAPAdapterExitsAtStartTest::isStartFailure).findFirst().orElseThrow();
        assertTrue("the balloon names the debug adapter and its exit code: " + balloon.getContent(),
                balloon.getContent().contains("exits-at-start") && balloon.getContent().contains("exited with code 1"));
        assertTrue("the balloon shows the end of the error output: " + balloon.getContent(),
                balloon.getContent().contains("Could not find or load main class NoSuchDebugAdapter"));
    }

    public void testADebugAdapterWhichTheStopButtonEndsWhileTheSessionStartsIsDisconnected() throws Exception {
        String classPath = PathManager.getJarPathForClass(SilentDebugAdapter.class);
        assertNotNull("the folder of the classes of the tests", classPath);
        debug(quote(javaExecutable()) + " -cp " + quote(classPath) + " " + SilentDebugAdapter.class.getName());
        PlatformTestUtil.waitWithEventsDispatching("the debug adapter runs",
                () -> session.get() != null && session.get().getDebugProcess().getProcessHandler().isStartNotified(),
                BOUND_SECONDS);

        // As the Stop button of the session does, while the debug adapter hasn't answered 'initialize'
        session.get().stop();

        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says that the session is disconnected, not:\n"
                + getConsoleText(), () -> getConsoleText().contains(DISCONNECTED), BOUND_SECONDS);
        assertFalse("a debug adapter which the Stop button ends did start: " + getConsoleText(),
                getConsoleText().contains("before it answered the 'initialize' request"));
        assertFalse("no balloon says that the debug adapter did not start",
                notifications.stream().anyMatch(DAPAdapterExitsAtStartTest::isStartFailure));
    }

    /**
     * Debugs a launch configuration whose debug adapter runs the given command with a free port, and which waits for
     * the debug adapter to write that it listens on it, as the vscode-js-debug template does.
     */
    private void debug(@NotNull String command) throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("exits-at-start", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerName("exits-at-start");
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setCommand(command + " ${port}");
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
        configuration.setDebugServerReadyPattern("Debug server listening at ");
        configuration.setLaunchConfiguration("{\"request\": \"launch\"}");

        // the debug process connects to the debug adapter in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
    }

    private static boolean isStartFailure(@NotNull Notification notification) {
        return DAPBundle.message("dap.session.adapter.exited.title").equals(notification.getTitle());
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
