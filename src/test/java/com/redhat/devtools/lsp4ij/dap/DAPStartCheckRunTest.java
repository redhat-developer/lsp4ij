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

import com.intellij.execution.CantRunException;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManager;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.OSProcessHandler;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.runners.ExecutionUtil;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.installation.DebugAdapterServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.InstallerMessageShownException;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import java.util.function.Consumer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Before each debug session, the {@code start} of the installer of its debug adapter checks that the runtime which
 * the debug adapter needs runs, with the program of its command and in the directory where it starts: the working
 * directory of the run configuration (#2502). When it doesn't run, a balloon says so, and the debug run ends without a
 * debug session and without a balloon of IntelliJ, as when the installer shows what is missing (#2481); when it runs,
 * the debug session starts, with the command which the check checked (#2607).
 */
public class DAPStartCheckRunTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 60;
    private static final String NAME = "Test debug adapter with a start check";
    private static final String TITLE = "Java doesn&#39;t run";
    // The tasks of the check and of the debug process run in the background, as they do outside tests: the debug
    // session starts once the check has passed, after the run was started
    private static final String IGNORE_HEADLESS = "intellij.progress.task.ignoreHeadless";
    // What the tests add to the command of the debug adapter, which the debug adapter ignores
    private static final String CHANGED = "--changed-in-the-settings";

    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private final List<Throwable> notStartedCauses = new CopyOnWriteArrayList<>();
    private final AtomicReference<XDebugSession> session = new AtomicReference<>();
    private final AtomicReference<ProcessHandler> processHandler = new AtomicReference<>();
    private UserDefinedDebugAdapterServerDefinition debugAdapter;
    private BlockingStartCheck blockingStartCheck;
    private Path workingDirectory;
    private String ignoreHeadless;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ignoreHeadless = System.setProperty(IGNORE_HEADLESS, "true");
        workingDirectory = getTempDir().createDir();
        var bus = getProject().getMessageBus().connect(getTestRootDisposable());
        bus.subscribe(ExecutionManager.EXECUTION_TOPIC, new ExecutionListener() {
            @Override
            public void processNotStarted(@NotNull String executorId, @NotNull ExecutionEnvironment environment,
                                          @Nullable Throwable cause) {
                notStartedCauses.add(cause != null ? cause : new AssertionError("no cause"));
            }
        });
        bus.subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
            @Override
            public void processStarted(@NotNull XDebugProcess debugProcess) {
                session.set(debugProcess.getSession());
                processHandler.set(debugProcess.getProcessHandler());
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (blockingStartCheck != null) {
                // A test which failed before it released the check doesn't leave its task waiting
                blockingStartCheck.release.countDown();
            }
            var debugSession = session.get();
            ProcessHandler handler = processHandler.get();
            if (handler == null && debugSession != null) {
                handler = debugSession.getDebugProcess().getProcessHandler();
            }
            if (debugSession != null && !debugSession.isStopped()) {
                debugSession.stop();
            }
            PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                    DAPStartCheckRunTest::isConnectionClosed, BOUND_SECONDS);
            if (handler != null) {
                if (!handler.isProcessTerminated() && !handler.isProcessTerminating()) {
                    handler.destroyProcess();
                }
                ProcessHandler terminatingHandler = handler;
                // Not only until the process has terminated, see DebugAdapterProcessEnd
                PlatformTestUtil.waitWithEventsDispatching("the end of the debug adapter's process is notified",
                        () -> DebugAdapterProcessEnd.isNotified(terminatingHandler), BOUND_SECONDS);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            // Also when a wait above failed, so that the next test doesn't find the debug adapter of this one
            if (debugAdapter != null) {
                try {
                    DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
                } catch (Throwable e) {
                    addSuppressedException(e);
                }
            }
            if (ignoreHeadless != null) {
                System.setProperty(IGNORE_HEADLESS, ignoreHeadless);
            } else {
                System.clearProperty(IGNORE_HEADLESS);
            }
            super.tearDown();
        }
    }

    public void testTheRunGetsThePathWithTheInstalledRuntimeOverItsOwn() {
        // The other environment variables stay, also whether those of the IDE are passed (#3017)
        var own = DAPDebugRunner.withPath(EnvironmentVariablesData.create(
                Map.of("PATH", "own", "A", "1"), false), "runtime");
        assertEquals(Map.of("PATH", "runtime", "A", "1"), own.getEnvs());
        assertFalse(own.isPassParentEnvs());

        var none = DAPDebugRunner.withPath(null, "runtime");
        assertEquals(Map.of("PATH", "runtime"), none.getEnvs());
        assertTrue(none.isPassParentEnvs());
    }

    public void testADebugAdapterWhoseRuntimeDoesNotRunWhereItStartsHasNoDebugSession() throws Exception {
        // A Java which fails, as its main class isn't there
        var configuration = debug(List.of("\"${server.command.program}\"", "-cp", quote(getTempDir().createDir().toString()), "LSP4IJNoSuchRuntime"),
                DebugMode.LAUNCH);

        PlatformTestUtil.waitWithEventsDispatching("the run ends, not started", () -> !notStartedCauses.isEmpty(), BOUND_SECONDS);
        // An error which IntelliJ handles without a balloon of its own, whose cause says why
        assertInstanceOf(notStartedCauses.get(0), CantRunException.CustomProcessedCantRunException.class);
        assertInstanceOf(notStartedCauses.get(0).getCause(), InstallerMessageShownException.class);
        assertEquals("no debug session starts", 0, XDebuggerManager.getInstance(getProject()).getDebugSessions().length);
        assertNull(session.get());

        PlatformTestUtil.waitWithEventsDispatching("a balloon says that the runtime doesn't run",
                () -> notifications.stream().anyMatch(notification -> TITLE.equals(notification.getTitle())), BOUND_SECONDS);
        assertEquals("the balloon of the check, and no other of LSP4IJ", List.of(TITLE), notifications.stream()
                .filter(notification -> ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID.equals(notification.getGroupId()))
                .map(Notification::getTitle)
                .toList());
        String content = notifications.stream().filter(n -> TITLE.equals(n.getTitle())).findFirst().orElseThrow().getContent();
        assertTrue("the balloon names the working directory of the run configuration: " + content,
                content.contains("failed in <code>" + StringUtil.escapeXmlEntities(workingDirectory.toString())
                        + "</code>, where <code>" + StringUtil.escapeXmlEntities(NAME) + "</code> starts"));
        assertTrue("the balloon names the program of the command of the debug adapter: " + content,
                content.contains("<code>" + StringUtil.escapeXmlEntities(javaExecutable()) + "</code> is in your PATH"));

        // The next debug session, of the debug adapter which its installer now counts as installed, is checked again
        execute(configuration);
        PlatformTestUtil.waitWithEventsDispatching("the second run ends, not started", () -> notStartedCauses.size() == 2,
                BOUND_SECONDS);
        assertInstanceOf(notStartedCauses.get(1).getCause(), InstallerMessageShownException.class);
        PlatformTestUtil.waitWithEventsDispatching("a second balloon says that the runtime doesn't run", () -> notifications
                .stream().filter(notification -> TITLE.equals(notification.getTitle())).count() == 2, BOUND_SECONDS);
        assertNull("no debug session starts", session.get());
    }

    public void testADebugAdapterWhoseRuntimeRunsWhereItStartsHasADebugSession() throws Exception {
        debug(List.of("\"${server.command.program}\"", "-version"), DebugMode.LAUNCH);

        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> session.get() != null, BOUND_SECONDS);
        assertEquals(List.of(), notStartedCauses);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse(notifications.stream().anyMatch(notification -> TITLE.equals(notification.getTitle())));
        // Before the end of the test, which stops the session and then waits until its connection closes: a stop while
        // the debug adapter still started came before that wait began, and on Windows CI the process outlived the stop
        // (#2509)
        PlatformTestUtil.waitWithEventsDispatching("the session is connected to the debug adapter",
                () -> !isConnectionClosed(), BOUND_SECONDS);
    }

    public void testAnAttachToADebugAdapterWhichRunsAlreadyDoesNotCheckItsRuntime() throws Exception {
        // A check which would fail: an attach which connects to a debug adapter that runs already starts none, whose
        // runtime the check would be about
        debug(List.of("\"${server.command.program}\"", "-cp", quote(getTempDir().createDir().toString()), "LSP4IJNoSuchRuntime"),
                DebugMode.ATTACH);

        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> session.get() != null, BOUND_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("no check says that the runtime doesn't run", notifications.stream()
                .anyMatch(notification -> TITLE.equals(notification.getTitle())));
    }

    public void testADebugSessionStartsTheCommandWhichTheStartCheckChecked() throws Exception {
        String command = javaCommand(SilentDebugAdapter.class);
        execute(configurationOfTheDebugAdapter(command));

        PlatformTestUtil.waitWithEventsDispatching("the start check runs",
                () -> blockingStartCheck.checking.getCount() == 0, BOUND_SECONDS);
        // Applied in the settings of the debug adapter while the check runs, as
        // DebugAdapterManager.updateServerDefinition sets it: the run configuration has no command of its own, and uses
        // the one of its debug adapter
        debugAdapter.setCommandLine(command + " " + CHANGED);
        blockingStartCheck.release.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> session.get() != null,
                BOUND_SECONDS);
        assertEquals("the check checks the command of the debug adapter", List.of(command),
                blockingStartCheck.commands);
        String started = startedCommand(session.get());
        assertTrue("the process starts the command which the check checked: " + started,
                started.endsWith(SilentDebugAdapter.class.getName()));
        // Before the end of the test, which stops the session (#2509)
        waitUntilConnected();
    }

    public void testADebugSessionTalksWithTheTransportWhichTheStartCheckChecked() throws Exception {
        String command = javaCommand(SilentDebugAdapter.class);
        var configuration = configurationOfTheDebugAdapter(command);
        debugAdapter.setTransport(UserDefinedTransport.STDIO);
        execute(configuration);

        PlatformTestUtil.waitWithEventsDispatching("the start check runs",
                () -> blockingStartCheck.checking.getCount() == 0, BOUND_SECONDS);
        // Applied in the settings of the debug adapter while the check runs: a socket on a port where nothing listens
        debugAdapter.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null,
                freePort()));
        blockingStartCheck.release.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> session.get() != null,
                BOUND_SECONDS);
        // Over the standard input and output of the command which the check checked, and not over a socket (#2563)
        waitUntilConnected();
        assertEquals(List.of(), notStartedCauses);
    }

    public void testADebugSessionStartsWithTheEnvironmentVariablesWhichTheStartCheckChecked() throws Exception {
        Path recorded = workingDirectory.resolve("environment.txt");
        var configuration = configurationOfTheDebugAdapter(
                javaCommand(EnvironmentRecordingDebugAdapter.class) + " " + quote(recorded.toString()));
        debugAdapter.setUserEnvironmentVariables(Map.of(EnvironmentRecordingDebugAdapter.VARIABLE, "checked"));
        execute(configuration);

        PlatformTestUtil.waitWithEventsDispatching("the start check runs",
                () -> blockingStartCheck.checking.getCount() == 0, BOUND_SECONDS);
        // Applied in the settings of the debug adapter while the check runs: the run configuration has no environment
        // variables of its own, and uses those of its debug adapter
        debugAdapter.setUserEnvironmentVariables(Map.of(EnvironmentRecordingDebugAdapter.VARIABLE, "changed"));
        blockingStartCheck.release.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> session.get() != null,
                BOUND_SECONDS);
        assertEquals("the check checks the environment variables of the debug adapter", List.of("checked"),
                blockingStartCheck.variables);
        PlatformTestUtil.waitWithEventsDispatching("the process of the debug adapter records its environment",
                () -> Files.exists(recorded), BOUND_SECONDS);
        assertEquals("the process starts with the environment variables which the check checked (#2612)", "checked",
                Files.readString(recorded));
        waitUntilConnected();
    }

    public void testARunWithoutAStartCheckStartsTheCurrentCommand() throws Exception {
        String command = javaCommand(SilentDebugAdapter.class);
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configurationOfTheDebugAdapter(command)).build();
        blockingStartCheck.release.countDown();
        environment.getRunner().execute(environment);
        PlatformTestUtil.waitWithEventsDispatching("the debug session starts", () -> session.get() != null,
                BOUND_SECONDS);
        var first = session.get();
        assertEquals(List.of(command), blockingStartCheck.commands);
        assertTrue(startedCommand(first).endsWith(SilentDebugAdapter.class.getName()));
        waitUntilConnected();
        first.stop();
        PlatformTestUtil.waitWithEventsDispatching("the connection to the first debug adapter closes",
                DAPStartCheckRunTest::isConnectionClosed, BOUND_SECONDS);
        var firstProcess = first.getDebugProcess().getProcessHandler();
        PlatformTestUtil.waitWithEventsDispatching("the end of the first debug adapter's process is notified",
                () -> DebugAdapterProcessEnd.isNotified(firstProcess), BOUND_SECONDS);

        // The debug adapter no longer checks its start, and has another command, which the run of the same environment,
        // whose user data has the command which the first run checked, as the Rerun button runs it, starts
        blockingStartCheck.startCheck = false;
        debugAdapter.setCommandLine(command + " " + CHANGED);
        ExecutionUtil.restart(environment);

        PlatformTestUtil.waitWithEventsDispatching("the debug session of the rerun starts",
                () -> session.get() != first, BOUND_SECONDS);
        assertEquals("the rerun isn't checked", List.of(command), blockingStartCheck.commands);
        String started = startedCommand(session.get());
        assertTrue("the rerun starts the current command of the debug adapter: " + started, started.endsWith(CHANGED));
        waitUntilConnected();
    }

    /**
     * Returns a run configuration without a command of its own, whose debug adapter has the given command, and whose
     * installer, which says that it is installed, checks the start of each debug session with
     * {@link BlockingStartCheck}.
     */
    private @NotNull DAPRunConfiguration configurationOfTheDebugAdapter(@NotNull String command) {
        blockingStartCheck = new BlockingStartCheck();
        debugAdapter = new DebugAdapterWithInstaller(UUID.randomUUID().toString(), NAME, command, blockingStartCheck);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);

        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("checked-command",
                type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(debugAdapter.getId());
        configuration.setWorkingDirectory(workingDirectory.toString());
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setDapParameters("{\"request\": \"launch\"}");
        return configuration;
    }

    /**
     * Waits until the session is connected to the debug adapter: a stop while the debug adapter still started came
     * before the wait for the end of its connection began, and on Windows CI the process outlived the stop (#2509).
     */
    private static void waitUntilConnected() {
        PlatformTestUtil.waitWithEventsDispatching("the session is connected to the debug adapter",
                () -> !isConnectionClosed(), BOUND_SECONDS);
    }

    /**
     * Returns the command line of the process of the debug adapter of the given debug session.
     */
    private static @NotNull String startedCommand(@NotNull XDebugSession debugSession) {
        return assertInstanceOf(debugSession.getDebugProcess().getProcessHandler(), OSProcessHandler.class)
                .getCommandLine();
    }

    /**
     * Debugs a run configuration whose debug adapter, which never answers, runs in the working directory of the test,
     * and whose installer checks, before the session, with the given command. An attach connects to a port where no
     * debug adapter listens, without starting one. Returns the run configuration.
     */
    private @NotNull DAPRunConfiguration debug(@NotNull List<String> check, @NotNull DebugMode debugMode) throws Exception {
        String installer = """
                {
                  "name": "%s",
                  "start": {
                    "checkRuntime": {
                      "name": "Check that Java runs",
                      "runtime": "Java",
                      "command": "%s"
                    }
                  }
                }""".formatted(NAME, String.join(" ", check).replace("\\", "\\\\").replace("\"", "\\\""));
        debugAdapter = new UserDefinedDebugAdapterServerDefinition(UUID.randomUUID().toString(), NAME,
                javaCommand(SilentDebugAdapter.class), List.of(), List.of());
        debugAdapter.setInstallerConfiguration(installer);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(debugAdapter);

        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("start-check", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(debugAdapter.getId());
        configuration.setCommand(javaCommand(SilentDebugAdapter.class));
        configuration.setWorkingDirectory(workingDirectory.toString());
        configuration.setDebugMode(debugMode);
        if (debugMode == DebugMode.ATTACH) {
            configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
            configuration.setAttachPort(String.valueOf(freePort()));
            configuration.setDapParameters("{}");
        } else {
            configuration.setDapParameters("{\"request\": \"launch\"}");
        }

        execute(configuration);
        return configuration;
    }

    /**
     * Debugs the given run configuration.
     */
    private void execute(@NotNull DAPRunConfiguration configuration) throws Exception {
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                .buildAndExecute();
    }

    /**
     * Returns the command that runs the given debug adapter of the tests with the Java of this test.
     */
    private static @NotNull String javaCommand(@NotNull Class<?> adapter) {
        return quote(javaExecutable()) + " -cp " + quote(PathManager.getJarPathForClass(adapter)) + " " + adapter.getName();
    }

    /**
     * Returns a port of the loopback address on which nothing listens.
     */
    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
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

    /**
     * A user-defined debug adapter with the given installer.
     */
    private static final class DebugAdapterWithInstaller extends UserDefinedDebugAdapterServerDefinition {

        private final @NotNull ServerInstaller installer;

        DebugAdapterWithInstaller(@NotNull String id, @NotNull String name, @NotNull String command,
                                  @NotNull ServerInstaller installer) {
            super(id, name, command, List.of(), List.of());
            this.installer = installer;
        }

        @Override
        public @NotNull ServerInstaller getServerInstaller() {
            return installer;
        }
    }

    /**
     * The installer of a debug adapter which is installed, whose check before each debug session, while
     * {@link #startCheck} is true, records the command which it checks, and passes once the test releases it.
     */
    private static final class BlockingStartCheck extends DebugAdapterServerInstallerBase {

        private final List<String> commands = new CopyOnWriteArrayList<>();
        // The value of EnvironmentRecordingDebugAdapter.VARIABLE in the environment of each check
        private final List<String> variables = new CopyOnWriteArrayList<>();
        private final CountDownLatch checking = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private volatile boolean startCheck = true;

        @Override
        protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) {
            return true;
        }

        @Override
        protected void install(@NotNull ProgressIndicator indicator) {
        }

        @Override
        public boolean hasStartCheck() {
            return startCheck;
        }

        @Override
        public @Nullable InstallerContext.StartFailure checkStart(@Nullable Project project,
                                                                 @Nullable String commandLine,
                                                                 @Nullable String startDirectory,
                                                                 @Nullable Map<String, String> environment,
                                                                 @Nullable Runnable startAgain,
                                                                 @NotNull Consumer<String> runtimePath) {
            commands.add(String.valueOf(commandLine));
            variables.add(String.valueOf(environment != null ? environment.get(EnvironmentRecordingDebugAdapter.VARIABLE) : null));
            checking.countDown();
            try {
                if (!release.await(BOUND_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The test didn't release the start check");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
            return null;
        }
    }

    /**
     * Returns true once the connection of the session to the debug adapter has closed, so that the threads which read
     * the output of the debug adapter don't outlive the test.
     */
    private static boolean isConnectionClosed() {
        return Thread.getAllStackTraces().values().stream()
                .flatMap(Arrays::stream)
                .noneMatch(frame -> frame.getClassName().equals(DAPClient.class.getName())
                        && frame.getMethodName().contains("endWhenTheConnectionCloses"));
    }
}
