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

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterProcessEnd;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugSessionConsoleText;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static com.redhat.devtools.lsp4ij.dap.client.DAPAttachStartsTheDebugAdapterSessionTest.adapterCommand;
import static com.redhat.devtools.lsp4ij.dap.client.DAPAttachStartsTheDebugAdapterSessionTest.holdsALine;
import static com.redhat.devtools.lsp4ij.dap.client.DAPAttachStartsTheDebugAdapterSessionTest.isConnectionClosed;

/**
 * A launch whose DAP parameters can't be resolved, as ones which aren't valid JSON, ends its debug session before it
 * sends the launch request, and says why in the console (#2499): it sent the launch request with no parameters, and
 * nothing said that the run configuration was wrong. The debug adapter that the run started ends with the session.
 */
public class DAPUnresolvedParametersSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the debug adapter, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    private final AtomicReference<XDebugSession> session = new AtomicReference<>();
    // What the console of the session prints, also once IntelliJ disposed it as the session stopped (#2543)
    private DebugSessionConsoleText consoleText;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The session can end before a test sees it among the sessions of the project
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(XDebuggerManager.TOPIC,
                new XDebuggerManagerListener() {
                    @Override
                    public void processStarted(@NotNull XDebugProcess debugProcess) {
                        session.compareAndSet(null, debugProcess.getSession());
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
                    () -> isConnectionClosed(), BOUND_SECONDS);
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

    public void testDapParametersWhichAreNotValidJsonEndTheSessionBeforeTheLaunchRequestAndSayWhy() throws Exception {
        Path record = getTempDir().createDir().resolve("requests.txt");

        launch(record, "{\"program\": ");

        PlatformTestUtil.waitWithEventsDispatching(() -> "the session ends, with the error in its console, not:\n"
                        + getConsoleText(),
                () -> session.get() != null && session.get().isStopped()
                        && getConsoleText().contains(DAPBundle.message("dap.session.parameters.unresolved", "")),
                BOUND_SECONDS);
        String console = getConsoleText();
        assertTrue("the console gives the message of the JSON parser: " + console, console.contains("line 1"));

        var process = session.get().getDebugProcess().getProcessHandler();
        PlatformTestUtil.waitWithEventsDispatching("the debug adapter that the run started ends with the session",
                process::isProcessTerminated, BOUND_SECONDS);
        assertFalse("no launch request reaches the debug adapter",
                Files.exists(record) && Files.readString(record).contains("launch"));
    }

    public void testValidDapParametersAreSentWithTheLaunchRequest() throws Exception {
        Path record = getTempDir().createDir().resolve("requests.txt");

        launch(record, "{\"program\": \"app.js\"}");

        PlatformTestUtil.waitWithEventsDispatching("the debug adapter gets the launch request",
                () -> holdsALine(record), BOUND_SECONDS);
        String requests = Files.readString(record);
        assertTrue("the launch request has the DAP parameters: " + requests,
                requests.startsWith("launch {noDebug=false, program=app.js}"));
        assertFalse("the session goes on: " + getConsoleText(),
                getConsoleText().contains(DAPBundle.message("dap.session.parameters.unresolved", "")));
    }

    /**
     * Debugs a launch configuration whose debug adapter is {@link StdioAttachAdapter}, which records the requests that
     * start its session in the given file, with the given DAP parameters.
     */
    private void launch(@NotNull Path record, @NotNull String dapParameters) throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("parameters", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setCommand(adapterCommand(record));
        configuration.setDapParameters(dapParameters);

        // the debug process connects to the debug adapter in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        // The run has started the session, which can stop only once the events of the EDT are dispatched
        assertNotNull("the run starts its debug session", session.get());
        consoleText = DebugSessionConsoleText.keep(session.get(), getTestRootDisposable());
    }

    private @NotNull String getConsoleText() {
        return consoleText != null ? consoleText.get() : "";
    }
}
