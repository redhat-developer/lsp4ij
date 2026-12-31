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

import com.google.gson.JsonParser;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.impl.CoreProgressManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerUtil;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointProperties;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPBreakpointType;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * A stop of a debug session whose debug adapter ({@link PendingLaunchAdapter}) hasn't answered 'launch' and
 * 'setBreakpoints' yet, and which takes a moment to clean up before it answers 'disconnect'. A debug adapter which
 * LSP4IJ started has longer for that answer than one which it only connects to: ending the
 * connection earlier reported a cleanup which succeeds as a failed shutdown, and cut its input off meanwhile.
 */
public class DAPStopDuringLaunchTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 60;
    private static final String IGNORE_HEADLESS = "intellij.progress.task.ignoreHeadless";
    // Longer than the 2 seconds which a debug adapter that LSP4IJ didn't start has to answer
    private static final long SLOW_CLEANUP_MILLIS = 3000;

    private XDebugSession session;
    private DebugSessionConsoleText consoleText;
    private Path trace;
    private ProgressIndicator start;
    private String ignoreHeadless;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // Runs the task which starts the session as outside tests, with an indicator which the user can cancel
        ignoreHeadless = System.setProperty(IGNORE_HEADLESS, "true");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null) {
                session.stop();
                PlatformTestUtil.waitWithEventsDispatching("the debug adapter ends",
                        () -> DebugAdapterProcessEnd.isNotified(session.getDebugProcess().getProcessHandler()),
                        BOUND_SECONDS);
            }
        } finally {
            if (ignoreHeadless != null) {
                System.setProperty(IGNORE_HEADLESS, ignoreHeadless);
            } else {
                System.clearProperty(IGNORE_HEADLESS);
            }
            super.tearDown();
        }
    }

    public void testCancelOfTheStartWaitsForASlowCleanup() throws Exception {
        debug(PendingLaunchAdapter.CLEANUP, SLOW_CLEANUP_MILLIS, true);

        start.cancel();

        assertCleanedUpWithoutAnError();
    }

    public void testCancelOfTheStartOfAnAdapterWithoutCancelSupportWaitsForASlowCleanup() throws Exception {
        debug(PendingLaunchAdapter.CLEANUP, SLOW_CLEANUP_MILLIS, false);

        start.cancel();

        assertCleanedUpWithoutAnError();
    }

    public void testStopDuringTheStartWaitsForASlowCleanup() throws Exception {
        debug(PendingLaunchAdapter.CLEANUP, SLOW_CLEANUP_MILLIS, true);

        session.stop();

        assertCleanedUpWithoutAnError();
    }

    public void testRepeatedCancelStopAndEndOfTheProcessSendOneDisconnect() throws Exception {
        debug(PendingLaunchAdapter.CLEANUP, SLOW_CLEANUP_MILLIS, true);

        // As the exit of the IDE, which destroys the process, after a cancel and a stop
        start.cancel();
        session.stop();
        start.cancel();
        session.getDebugProcess().getProcessHandler().destroyProcess();
        session.stop();

        assertCleanedUpWithoutAnError();
    }

    public void testDisconnectAsTheIDEExitsDuringTheStartWaitsForASlowCleanup() throws Exception {
        debug(PendingLaunchAdapter.CLEANUP, SLOW_CLEANUP_MILLIS, true);

        // The 'Disconnect' of the dialog which IntelliJ shows as it exits, or as the tab of the session is closed
        session.getDebugProcess().getProcessHandler().detachProcess();

        assertCleanedUpWithoutAnError();
    }

    public void testCancelOfTheStartWithAnImmediateCleanup() throws Exception {
        debug(PendingLaunchAdapter.CLEANUP, 0, true);

        start.cancel();

        assertCleanedUpWithoutAnError();
    }

    public void testAMissingAnswerIsReportedWithTheRequestAndItsBound() throws Exception {
        debug(PendingLaunchAdapter.UNANSWERED, 0, true);

        start.cancel();

        waitForTheEnd();
        assertEquals(List.of("disconnect", "eof"), eventsOfTheStop());
        waitForConsole("DAP shutdown failed: The debug adapter did not answer 'disconnect' within 5000 ms.");
        String console = consoleText.get();
        assertFalse(console, console.contains("ExecutionException"));
        assertFalse(console, console.contains("Debug session ended."));
        assertFalse(console, console.contains("exited normally"));
    }

    public void testAnAdapterWhichExitsDuringItsStartEndsTheStart() throws Exception {
        debug(PendingLaunchAdapter.EXIT, 0, true);

        waitForTheEnd();
        String console = consoleText.get();
        assertFalse(console, console.contains("DAP shutdown"));
        assertEquals(console, 3, exitCode());
    }

    public void testARefusedLaunchIsStillReported() throws Exception {
        debug(PendingLaunchAdapter.REFUSE, 0, true);

        waitForTheEnd();
        waitForConsole(PendingLaunchAdapter.LAUNCH_ERROR);
        String console = consoleText.get();
        assertFalse(console, console.contains("DAP shutdown"));
        // The message for the user only (#3027)
        assertFalse(console, console.contains(PendingLaunchAdapter.LAUNCH_ERROR_CODE));
        assertFalse(console, console.contains("Exception"));
    }

    public void testALaunchWhichIsRefusedAfterTheConfigurationIsReportedToo() throws Exception {
        debug(PendingLaunchAdapter.REFUSE_LATE, 0, true);

        waitForConsole(PendingLaunchAdapter.LAUNCH_ERROR);
        assertTrue(events().toString(), events().contains("configurationDone"));
        waitForTheEnd();
        assertFalse(consoleText.get(), consoleText.get().contains("DAP shutdown"));
    }

    public void testRefusedBreakpointsAreReported() throws Exception {
        debug(PendingLaunchAdapter.REFUSE_BREAKPOINTS, 0, true);

        waitForConsole(PendingLaunchAdapter.LAUNCH_ERROR);
        waitForTheEnd();
    }

    public void testARefusedLaunchEndsAStartWhoseBreakpointsAreNotAnswered() throws Exception {
        debug(PendingLaunchAdapter.REFUSE_LAUNCH_ONLY, 0, true);

        waitForConsole(PendingLaunchAdapter.LAUNCH_ERROR);
        waitForTheEnd();
    }

    public void testARefusedInitializeIsReported() throws Exception {
        execute(PendingLaunchAdapter.REFUSE_INITIALIZE, 0, true);
        PlatformTestUtil.waitWithEventsDispatching("the session starts", this::findSession, BOUND_SECONDS);
        Files.createFile(PendingLaunchAdapter.seenByTheTest(trace));

        waitForConsole(PendingLaunchAdapter.LAUNCH_ERROR);
        PlatformTestUtil.waitWithEventsDispatching("the session stops", () -> session.isStopped(), BOUND_SECONDS);
        assertEquals(List.of("initialize"), events().subList(0, 1));
        assertFalse(events().contains("launch"));
    }

    private void assertCleanedUpWithoutAnError() throws Exception {
        waitForTheEnd();
        waitForConsole("Debug session ended.");
        // The input of the debug adapter closes only once it has cleaned up and answered
        assertEquals(consoleText.get(), List.of("disconnect", "cleaned up", "answered", "eof"), eventsOfTheStop());
        String console = consoleText.get();
        assertFalse(console, console.contains("DAP shutdown"));
        assertFalse(console, console.contains("forcing termination"));
        // The debug adapter fails 'launch' because of the stop: the start didn't fail
        assertFalse(console, console.contains(PendingLaunchAdapter.LAUNCH_ERROR));
        assertFalse(console, console.contains(PendingLaunchAdapter.LAUNCH_ERROR_CODE));
        assertEquals(console, 0, exitCode());
    }

    /**
     * Waits until the process of the debug adapter has ended, and the task which starts the session with it.
     */
    private void waitForTheEnd() {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the debug adapter ends, console:\n" + consoleText.get(),
                () -> session.getDebugProcess().getProcessHandler().getExitCode() != null, BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the task which starts the session ends",
                () -> !CoreProgressManager.getCurrentIndicators().contains(start), BOUND_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the session stops", () -> session.isStopped(), BOUND_SECONDS);
    }

    /**
     * Waits for a line of the console, which is printed on the EDT, possibly after the process ended.
     */
    private void waitForConsole(@NotNull String text) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows '" + text + "', after " + recorded()
                        + ":\n" + consoleText.get(),
                () -> consoleText.get().contains(text), BOUND_SECONDS);
    }

    private @NotNull String recorded() {
        try {
            return events().toString();
        } catch (IOException e) {
            return e.toString();
        }
    }

    private int exitCode() {
        return Objects.requireNonNull(session.getDebugProcess().getProcessHandler().getExitCode());
    }

    /**
     * Returns what the debug adapter recorded from the first 'disconnect' on, without the times.
     */
    private @NotNull List<String> eventsOfTheStop() throws IOException {
        var events = events();
        return events.subList(events.indexOf("disconnect"), events.size());
    }

    private @NotNull List<String> events() throws IOException {
        return Files.exists(trace)
                ? Files.readAllLines(trace).stream().map(line -> line.substring(line.indexOf(' ') + 1)).toList()
                : List.of();
    }

    /**
     * Starts debugging a file with a breakpoint, and waits until the debug adapter holds 'launch' and 'setBreakpoints'
     * back.
     */
    private void debug(@NotNull String mode, long cleanupMillis, boolean supportsCancel) throws Exception {
        execute(mode, cleanupMillis, supportsCancel);
        waitForThePendingStart();
        Files.createFile(PendingLaunchAdapter.seenByTheTest(trace));
    }

    private void execute(@NotNull String mode, long cleanupMillis, boolean supportsCancel) throws Exception {
        Path dir = Path.of(getTempDir().createDir().toString());
        trace = dir.resolve("trace.txt");
        Path program = Files.writeString(dir.resolve("program.pending"), "one\ntwo\n");
        var file = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(program));

        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("pending",
                type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setServerMappings(List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                List.of("*.pending"), null)));
        String classPath = PathManager.getJarPathForClass(PendingLaunchAdapter.class) + File.pathSeparator
                + PathManager.getJarPathForClass(JsonParser.class);
        configuration.setCommand(quote(Path.of(System.getProperty("java.home"), "bin", "java").toString())
                + " -cp " + quote(classPath) + " " + PendingLaunchAdapter.class.getName()
                + " " + quote(trace.toString()) + " " + mode + " " + cleanupMillis + " " + supportsCancel);
        configuration.setDapParameters("{}");

        WriteAction.run(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager().addLineBreakpoint(
                XDebuggerUtil.getInstance().findBreakpointType(DAPBreakpointType.class), file.getUrl(), 0,
                new DAPBreakpointProperties()));
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                .buildAndExecute();
    }

    private boolean findSession() {
        var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
        if (session == null && sessions.length == 1) {
            session = sessions[0];
            consoleText = DebugSessionConsoleText.keep(session, getTestRootDisposable());
        }
        return session != null;
    }

    private void waitForThePendingStart() {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the start is pending, console:\n"
                + (consoleText != null ? consoleText.get() : ""), () -> {
            findSession();
            if (start == null) {
                start = CoreProgressManager.getCurrentIndicators().stream()
                        .filter(indicator -> "Sending breakpoints".equals(indicator.getText2()))
                        .findFirst().orElse(null);
            }
            try {
                return session != null && start != null && events().containsAll(List.of("launch", "setBreakpoints"));
            } catch (IOException e) {
                return false;
            }
        }, BOUND_SECONDS);
    }

    private static @NotNull String quote(@NotNull String text) {
        return '"' + text + '"';
    }
}
