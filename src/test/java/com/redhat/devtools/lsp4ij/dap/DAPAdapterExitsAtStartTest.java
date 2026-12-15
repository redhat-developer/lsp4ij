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

import com.google.gson.Gson;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.debug.json.DebugMessageJsonHandler;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * A debug adapter whose process ends by itself before it answered the 'initialize' request, as one which {@code node}
 * runs when {@code node} can't run, is reported as a debug adapter which didn't start, in the console and in a
 * balloon, with its exit code and the end of its error output, and not as "Disconnected successfully from the debug
 * server." (#2481): one whose process the session runs as its command, one which talks over a socket and closes its
 * connection a moment before its process ends, and one which talks over its standard streams. A debug adapter which
 * closes its connection before it answered and whose process goes on running is reported as one which closed its
 * connection (#2503). A debug adapter which the Stop button ends while the session starts, and one which ends after it
 * answered 'initialize', as with a short program, are no failure. The session publishes its stop once the process of
 * its debug adapter has terminated, while the end of the process is notified: the tests join that before they dispose
 * their project.
 */
public class DAPAdapterExitsAtStartTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the debug adapter, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final String DISCONNECTED = "Debug session ended.";

    private final AtomicReference<XDebugSession> session = new AtomicReference<>();
    // What the console of the last session prints, also once IntelliJ disposed it as the session stopped (#2543)
    private DebugSessionConsoleText consoleText;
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
            if (debugSession != null) {
                // Protocol EOF can precede the owned process's bounded EOF grace. Join it before checking thread leaks,
                // and before the project is disposed, once the session has published its stop
                PlatformTestUtil.waitWithEventsDispatching("the end of the owned debug adapter process is notified",
                        () -> DebugAdapterProcessEnd.isNotified(debugSession.getDebugProcess().getProcessHandler()),
                        BOUND_SECONDS);
            }
        } finally {
            super.tearDown();
        }
    }

    public void testADebugAdapterWhichEndsBeforeItAnsweredInitializeDidNotStart() throws Exception {
        // As the Java of this test without the class it runs, which exits with code 1 and says why on its error output,
        // in the language of the JVM, which names the class whatever the language
        debug(quote(javaExecutable()) + " -cp " + quote(getTempDir().createDir().toString()) + " NoSuchDebugAdapter", true);

        assertTheDebugAdapterDidNotStart("NoSuchDebugAdapter");
    }

    public void testASocketDebugAdapterWhichClosesItsConnectionAndThenEndsBeforeItAnsweredInitializeDidNotStart()
            throws Exception {
        // The session stops as the connection closes, before IntelliJ has seen the process end
        debug(javaCommand(SocketExitAdapter.class), true);

        assertTheDebugAdapterDidNotStart(SocketExitAdapter.ERROR);
    }

    public void testASocketDebugAdapterWhichClosesItsConnectionBeforeItAnsweredInitializeAndGoesOnRunningDidNotStart()
            throws Exception {
        // The process runs on for longer than the session waits for it to end: the session says that its connection
        // closed, rather than an exit code, which it doesn't have
        debug(javaCommand(SocketCloseAdapter.class), true);

        assertTheDebugAdapterDidNotStart(DAPBundle.message("dap.session.adapter.closed", "exits-at-start"),
                SocketCloseAdapter.ERROR);
    }

    public void testAStdioDebugAdapterWhichEndsBeforeItAnsweredInitializeDidNotStart() throws Exception {
        debug(javaCommand(StdioExitAdapter.class), false);

        assertTheDebugAdapterDidNotStart(StdioExitAdapter.ERROR);
    }

    public void testADebugAdapterWhichAnsweredInitializeAndThenEndsIsDisconnected() throws Exception {
        // As a debug adapter which ends with a short program
        debug(javaCommand(InitializeThenExitAdapter.class), false);

        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says that the session is disconnected, not:\n"
                + getConsoleText(), () -> getConsoleText().contains(DISCONNECTED), BOUND_SECONDS);
        assertFalse("a debug adapter which answered 'initialize' did start: " + getConsoleText(),
                getConsoleText().contains(startFailure("0")));
        assertFalse("no balloon says that the debug adapter did not start",
                notifications.stream().anyMatch(DAPAdapterExitsAtStartTest::isStartFailure));
    }

    public void testADebugAdapterWhichTheStopButtonEndsWhileTheSessionStartsIsDisconnected() throws Exception {
        debug(javaCommand(SilentDebugAdapter.class), true);
        PlatformTestUtil.waitWithEventsDispatching("the debug adapter runs",
                () -> session.get() != null && session.get().getDebugProcess().getProcessHandler().isStartNotified(),
                BOUND_SECONDS);

        // As the Stop button of the session does, while the debug adapter hasn't answered 'initialize'
        session.get().stop();

        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says that the session is disconnected, not:\n"
                + getConsoleText(), () -> getConsoleText().contains(DISCONNECTED), BOUND_SECONDS);
        assertFalse("a debug adapter which the Stop button ends did start: " + getConsoleText(),
                getConsoleText().contains(DAPBundle.message("dap.session.adapter.exited.errorOutput")));
        assertFalse("no balloon says that the debug adapter did not start",
                notifications.stream().anyMatch(DAPAdapterExitsAtStartTest::isStartFailure));
    }

    public void testTheEndOfTheProcessOfADebugAdapterIsNotifiedOnlyOnceItsSessionHasPublishedItsStop() throws Exception {
        var publishing = new CompletableFuture<Void>();
        var published = new CompletableFuture<Void>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(XDebuggerManager.TOPIC,
                new XDebuggerManagerListener() {
                    @Override
                    public void processStopped(@NotNull XDebugProcess debugProcess) {
                        // Holds the publication of the stop, on the thread which waited for the process
                        publishing.complete(null);
                        try {
                            published.get(BOUND_SECONDS, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        } catch (ExecutionException | TimeoutException e) {
                            // The test has failed: the publication goes on
                        }
                    }
                });
        debug(javaCommand(SocketExitAdapter.class), true);
        try {
            PlatformTestUtil.waitWithEventsDispatching("the session publishes its stop", publishing::isDone,
                    BOUND_SECONDS);
            var processHandler = session.get().getDebugProcess().getProcessHandler();

            // The project of a test which joined the end with this would be disposed under the publication
            assertTrue("the process has terminated while its session publishes its stop",
                    processHandler.isProcessTerminated());
            assertFalse("the end of the process is not notified while its session publishes its stop",
                    DebugAdapterProcessEnd.isNotified(processHandler));
        } finally {
            published.complete(null);
        }
        PlatformTestUtil.waitWithEventsDispatching("the end of the process is notified once the stop is published",
                () -> DebugAdapterProcessEnd.isNotified(session.get().getDebugProcess().getProcessHandler()),
                BOUND_SECONDS);
    }

    /**
     * Asserts that the console and a balloon say that the debug adapter, which exited with 1, did not start, with the
     * end of its error output, which has the given text, and that the console doesn't say that it disconnected.
     */
    private void assertTheDebugAdapterDidNotStart(@NotNull String errorOutputText) {
        assertTheDebugAdapterDidNotStart(startFailure("1"), errorOutputText);
    }

    /**
     * Asserts that the console and a balloon say, with the given message, that the debug adapter did not start, with
     * the end of its error output, which has the given text, and that the console doesn't say that it disconnected.
     */
    private void assertTheDebugAdapterDidNotStart(@NotNull String startFailure, @NotNull String errorOutputText) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console says that the debug adapter did not start, not:\n"
                + getConsoleText(), () -> getConsoleText().contains(startFailure), BOUND_SECONDS);
        String console = getConsoleText();
        String errorOutput = DAPBundle.message("dap.session.adapter.exited.errorOutput") + "\n";
        assertTrue("the console shows the end of the error output of the debug adapter: " + console,
                console.contains(startFailure + "\n" + errorOutput));
        assertTrue("the end of the error output is what the debug adapter wrote on it: " + console,
                console.substring(console.indexOf(errorOutput)).contains(errorOutputText));
        assertFalse("a debug adapter which did not start is not disconnected successfully: " + console,
                console.contains(DISCONNECTED));

        PlatformTestUtil.waitWithEventsDispatching("a balloon says that the debug adapter did not start",
                () -> notifications.stream().anyMatch(DAPAdapterExitsAtStartTest::isStartFailure), BOUND_SECONDS);
        Notification balloon = notifications.stream().filter(DAPAdapterExitsAtStartTest::isStartFailure).findFirst().orElseThrow();
        assertTrue("the balloon says why the debug adapter did not start: " + balloon.getContent(),
                StringUtil.unescapeXmlEntities(balloon.getContent().replace("<b><code>", "").replace("</code></b>", "")).contains(startFailure));
        assertTrue("the balloon shows the end of the error output: " + balloon.getContent(),
                balloon.getContent().contains(StringUtil.escapeXmlEntities(errorOutputText)));
    }

    /**
     * Returns the message which says that the debug adapter of the tests exited with the given code before the session
     * started.
     */
    private static @NotNull String startFailure(@NotNull String exitCode) {
        return DAPBundle.messagePlain("dap.session.adapter.exited", "exits-at-start", exitCode);
    }

    /**
     * Debugs a launch configuration whose debug adapter runs the given command. With a trace, the command gets a free
     * port, and the session waits for the debug adapter to write that it listens on it, as the vscode-js-debug template
     * does; without one, the debug adapter talks over its standard streams.
     */
    private void debug(@NotNull String command, boolean trace) throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("exits-at-start", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerName("exits-at-start");
        configuration.setDebugMode(DebugMode.LAUNCH);
        if (trace) {
            configuration.setCommand(command + " ${port}");
            configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
            configuration.setDebugServerReadyPattern("Debug server listening at ");
        } else {
            configuration.setCommand(command);
        }
        configuration.setLaunchConfiguration("{\"request\": \"launch\"}");

        // the debug process connects to the debug adapter in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        // The run has started the session, which can stop only once the events of the EDT are dispatched
        assertNotNull("the run starts its debug session", session.get());
        consoleText = DebugSessionConsoleText.keep(session.get(), getTestRootDisposable());
    }

    /**
     * Returns the command that runs the given debug adapter of the tests with the Java of this test. Its class path
     * holds only what the debug adapter needs, so that the command stays short.
     */
    private static @NotNull String javaCommand(@NotNull Class<?> adapter) {
        String classPath = Stream.of(adapter, DSPLauncher.class, Launcher.class, DebugMessageJsonHandler.class, Gson.class)
                .map(PathManager::getJarPathForClass)
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.joining(File.pathSeparator));
        return quote(javaExecutable()) + " -cp " + quote(classPath) + " " + adapter.getName();
    }

    private static boolean isStartFailure(@NotNull Notification notification) {
        return DAPBundle.message("dap.session.adapter.exited.title").equals(notification.getTitle());
    }

    private @NotNull String getConsoleText() {
        return consoleText != null ? consoleText.get() : "";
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
