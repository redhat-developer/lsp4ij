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

import com.intellij.execution.ExecutionException;
import com.intellij.execution.ExecutionListener;
import com.intellij.execution.ExecutionManager;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.ui.RunContentManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.intellij.xdebugger.XDebuggerUtil;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointHandler;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointHandlerBase;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointProperties;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointType;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * A debug session whose start fails once the process of its debug adapter has started, as when a breakpoint throws
 * while IntelliJ registers it, or when the debug process can't be created, ends that process, which IntelliJ ends only
 * for a session that it initialized, and the next debug session starts (#2654). An empty pattern of the mappings of a
 * run configuration, which threw as IntelliJ registered the breakpoints, is skipped.
 */
public class DAPFailedStartTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 60;
    private static final String IGNORE_HEADLESS = "intellij.progress.task.ignoreHeadless";

    private final List<Throwable> notStartedCauses = new CopyOnWriteArrayList<>();
    private final AtomicReference<XDebugSession> session = new AtomicReference<>();
    // The process of each debug adapter which a run started, also of a run which failed
    private final List<ProcessHandler> processes = new CopyOnWriteArrayList<>();
    private @Nullable String ignoreHeadless;
    private @Nullable FailingDebugAdapter debugAdapter;
    private @Nullable Path dir;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ignoreHeadless = System.setProperty(IGNORE_HEADLESS, "true");
        var bus = getProject().getMessageBus().connect(getTestRootDisposable());
        bus.subscribe(ExecutionManager.EXECUTION_TOPIC, new ExecutionListener() {
            @Override
            public void processNotStarted(@NotNull String executorId, @NotNull ExecutionEnvironment environment,
                                          @Nullable Throwable cause) {
                notStartedCauses.add(cause != null ? cause : new AssertionError("no cause"));
            }
        });
        bus.subscribe(XDebuggerManager.TOPIC, new XDebuggerManagerListener() {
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
            if (debugSession != null) {
                if (!debugSession.isStopped()) {
                    debugSession.stop();
                }
                PlatformTestUtil.waitWithEventsDispatching("the connection to the debug adapter closes",
                        DAPFailedStartTest::isConnectionClosed, BOUND_SECONDS);
            }
            waitForTheEndOfTheProcesses();
            var breakpointManager = XDebuggerManager.getInstance(getProject()).getBreakpointManager();
            WriteAction.run(() -> {
                for (var breakpoint : breakpointManager.getAllBreakpoints()) {
                    breakpointManager.removeBreakpoint(breakpoint);
                }
            });
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            if (debugAdapter != null) {
                try {
                    DebugAdapterManager.getInstance().removeDebugAdapterServer(debugAdapter);
                } catch (Throwable e) {
                    addSuppressedException(e);
                }
            }
            if (dir != null) {
                try {
                    NioFiles.deleteRecursively(dir);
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

    public void testABreakpointWhichThrowsAsItIsRegisteredEndsTheProcessOfTheDebugAdapter() throws Exception {
        assertTheFailedStartEndsTheProcessOfTheDebugAdapter(Failure.DEBUGGABLE_FILE);
    }

    public void testADebugProcessWhichCannotBeCreatedEndsTheProcessOfTheDebugAdapter() throws Exception {
        assertTheFailedStartEndsTheProcessOfTheDebugAdapter(Failure.BREAKPOINT_HANDLER);
    }

    public void testABreakpointHandlerWhoseDisposeThrowsStillEndsTheProcessOfTheDebugAdapter() throws Exception {
        assertTheFailedStartEndsTheProcessOfTheDebugAdapter(Failure.DEBUGGABLE_FILE_AND_DISPOSE);

        // The error of the start stays the error of the run, with the failure of the dispose added to it
        Throwable startError = notStartedCauses.get(0);
        while (!REGISTRATION_ERROR.equals(startError.getMessage()) && startError.getCause() != null) {
            startError = startError.getCause();
        }
        assertEquals(REGISTRATION_ERROR, startError.getMessage());
        assertTrue(Arrays.stream(startError.getSuppressed()).anyMatch(e -> DISPOSE_ERROR.equals(e.getMessage())));
    }

    public void testAnEmptyPatternOfTheMappingsOfARunConfigurationIsSkipped() throws Exception {
        var file = createFile("program.dapmapped");
        var configuration = configuration(new FailingDebugAdapter());
        // As a run configuration whose stored mappings have a pattern which isn't one (#2654)
        configuration.setServerMappings(List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                Arrays.asList(null, " ", "*.dapmapped"), null)));

        assertTrue(configuration.isDebuggableFile(file, getProject()));
        assertFalse(configuration.isDebuggableFile(createFile("other.txt"), getProject()));
    }

    /**
     * Debugs a run configuration whose debug adapter fails with the given failure once its process has started, and
     * checks that its process ends, and that the next debug session, without the failure, starts.
     */
    private void assertTheFailedStartEndsTheProcessOfTheDebugAdapter(@NotNull Failure failure) throws Exception {
        var adapter = new FailingDebugAdapter();
        var configuration = configuration(adapter);
        // A breakpoint, which IntelliJ registers as it initializes the session
        var file = createFile("program.dapfailed");
        var breakpointType = XDebuggerUtil.getInstance().findBreakpointType(DAPBreakpointType.class);
        WriteAction.run(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(breakpointType, file.getUrl(), 0, new DAPBreakpointProperties()));
        Set<Long> before = childProcesses();

        adapter.failure = failure;
        execute(configuration);

        PlatformTestUtil.waitWithEventsDispatching("the start fails", () -> !notStartedCauses.isEmpty(), BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the process of the debug adapter which the failed start started ends",
                () -> childProcesses().stream().noneMatch(pid -> !before.contains(pid)), BOUND_SECONDS);
        waitForTheEndOfTheProcesses();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("no debug session stays", 0, XDebuggerManager.getInstance(getProject()).getDebugSessions().length);
        assertEquals("no tab stays, as the one of the installer which says that the session initializes", List.of(),
                RunContentManager.getInstance(getProject()).getAllDescriptors());
        // A session which IntelliJ announced before it failed to initialize it
        session.set(null);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        adapter.failure = null;
        execute(configuration);
        PlatformTestUtil.waitWithEventsDispatching("the next debug session starts", () -> session.get() != null,
                BOUND_SECONDS);
        // Before the end of the test, which stops it, as a stop while it still starts may leave its process (#2509)
        PlatformTestUtil.waitWithEventsDispatching("the next debug session connects to its debug adapter",
                () -> !isConnectionClosed(), BOUND_SECONDS);
    }

    /**
     * Waits until the end of each process is told to all its listeners, before which the project can't be disposed, see
     * {@link DebugAdapterProcessEnd}. The end of one whose run failed before IntelliJ listened to it is told to none.
     */
    private void waitForTheEndOfTheProcesses() {
        PlatformTestUtil.waitWithEventsDispatching("the end of each debug adapter's process is notified",
                () -> processes.stream().allMatch(process -> !process.isStartNotified()
                        || DebugAdapterProcessEnd.isNotified(process)), BOUND_SECONDS);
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

    /**
     * Returns the ids of the live processes which this test's JVM started, as the processes of debug adapters: by id,
     * as Windows doesn't give the command line of a process.
     */
    private static @NotNull Set<Long> childProcesses() {
        return ProcessHandle.current().descendants()
                .filter(ProcessHandle::isAlive)
                .map(ProcessHandle::pid)
                .collect(Collectors.toSet());
    }

    /**
     * Returns a run configuration of the given debug adapter, which it registers.
     */
    private @NotNull DAPRunConfiguration configuration(@NotNull FailingDebugAdapter adapter) {
        debugAdapter = adapter;
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(adapter);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("failed-start",
                type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(adapter.getId());
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setLaunchConfiguration("{\"request\": \"launch\"}");
        return configuration;
    }

    private @NotNull VirtualFile createFile(@NotNull String name) throws Exception {
        if (dir == null) {
            dir = Files.createTempDirectory("dap-failed-start-");
        }
        var path = dir.resolve(name);
        Files.writeString(path, "run\n");
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        return file;
    }

    private void execute(@NotNull DAPRunConfiguration configuration) throws Exception {
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                .buildAndExecute();
    }

    /**
     * Where the start of a debug session fails, once the process of its debug adapter has started.
     */
    private enum Failure {
        // While IntelliJ registers the breakpoints, as it initializes the session, as a mapping which throws
        DEBUGGABLE_FILE,
        // As the debug process is created, before IntelliJ initializes the session
        BREAKPOINT_HANDLER,
        // As DEBUGGABLE_FILE, with a breakpoint handler of an extension whose dispose throws
        DEBUGGABLE_FILE_AND_DISPOSE
    }

    private static final String REGISTRATION_ERROR = "The test debug adapter fails while IntelliJ registers its breakpoints";
    private static final String DISPOSE_ERROR = "The breakpoint handler of the test debug adapter fails as it is disposed";

    /**
     * A debug adapter, {@link SilentDebugAdapter}, whose debug sessions fail with {@link #failure}, if set.
     */
    private final class FailingDebugAdapter extends UserDefinedDebugAdapterServerDefinition {

        private volatile @Nullable Failure failure;

        FailingDebugAdapter() {
            super(UUID.randomUUID().toString(), "Failing debug adapter", javaCommand(), List.of(), List.of());
        }

        @Override
        public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
            if (failure == Failure.DEBUGGABLE_FILE || failure == Failure.DEBUGGABLE_FILE_AND_DISPOSE) {
                throw new IllegalArgumentException(REGISTRATION_ERROR);
            }
            return file.getName().endsWith(".dapfailed") || super.isDebuggableFile(file, project);
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            var adapter = this;
            return new UserDefinedDebugAdapterDescriptorFactory() {
                @Override
                public DebugAdapterDescriptor createDebugAdapterDescriptor(@NotNull RunConfigurationOptions options,
                                                                           @NotNull ExecutionEnvironment environment) {
                    return new UserDefinedDebugAdapterDescriptor(options, environment, adapter) {
                        @Override
                        public ProcessHandler startServer(@NotNull DebugMode debugMode) throws ExecutionException {
                            var process = super.startServer(debugMode);
                            processes.add(process);
                            return process;
                        }

                        @Override
                        public @NotNull DAPBreakpointHandlerBase<?> createBreakpointHandler(@NotNull XDebugSession session,
                                                                                           Project project) {
                            if (adapter.failure == Failure.BREAKPOINT_HANDLER) {
                                throw new IllegalStateException("The test debug adapter fails as its debug process is created");
                            }
                            if (adapter.failure == Failure.DEBUGGABLE_FILE_AND_DISPOSE) {
                                return new DAPBreakpointHandler(session, this, project) {
                                    @Override
                                    public void dispose() {
                                        super.dispose();
                                        throw new IllegalStateException(DISPOSE_ERROR);
                                    }
                                };
                            }
                            return super.createBreakpointHandler(session, project);
                        }
                    };
                }
            };
        }

        private static @NotNull String javaCommand() {
            String java = ProcessHandle.current().info().command()
                    .orElse(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            return "\"" + java + "\" -cp \"" + PathManager.getJarPathForClass(SilentDebugAdapter.class) + "\" "
                    + SilentDebugAdapter.class.getName();
        }
    }
}
