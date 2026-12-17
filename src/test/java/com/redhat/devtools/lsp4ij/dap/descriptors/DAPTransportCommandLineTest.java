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
package com.redhat.devtools.lsp4ij.dap.descriptors;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Tests how a debug session starts the command of a user-defined debug adapter and connects to it, as its transport
 * says (#2563): over a socket to a free port for {@code ${port}} in the command, or to a fixed port, which
 * {@code ${port}} becomes, and which the client connects to also when the command doesn't take it, or over the standard
 * input and output, where {@code ${port}} stays as it is and the line of the ready pattern only says that the debug
 * adapter is ready. A run configuration with a command of its own, as a plugin sets it, keeps the rule which came
 * before the transport: {@code ${port}} is a free port.
 */
public class DAPTransportCommandLineTest extends HeavyPlatformTestCase {

    private static final String SERVER_ID = "dap-transport-command-line-test";
    private static final String PORT_COMMAND = "dap-server --port ${port}";
    private static final String READY_PATTERN = "DAP server listening at: ${address}:${port}";
    private static final UserDefinedTransport FIXED =
            new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4711);

    private UserDefinedDebugAdapterServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The directory of the project, which the debug adapter starts in, isn't on disk until it is created
        getOrCreateProjectBaseDir();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Transport test", PORT_COMMAND, List.of(),
                List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testASocketOnAnAutoPortGivesTheCommandAFreePortAndConnectsToIt() throws Exception {
        server.setTransport(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO);

        var commandLine = commandLine(create());

        Integer port = commandLine.getUserData(DebugAdapterDescriptor.SERVER_PORT);
        assertNotNull("the client connects to the port of the command", port);
        assertEquals(List.of("--port", String.valueOf(port)), commandLine.getParametersList().getList());
    }

    public void testASocketOnAFixedPortGivesTheCommandThatPortAndConnectsToIt() throws Exception {
        server.setTransport(FIXED);

        var commandLine = commandLine(create());

        assertEquals(Integer.valueOf(4711), commandLine.getUserData(DebugAdapterDescriptor.SERVER_PORT));
        assertEquals(List.of("--port", "4711"), commandLine.getParametersList().getList());
    }

    public void testASocketOnAFixedPortIsConnectedToAlsoWhenTheCommandDoesNotTakeIt() throws Exception {
        // As a debug adapter which listens on a port of its own, which the user enters as the fixed port
        server.setCommandLine("dap-server");
        server.setTransport(FIXED);

        var commandLine = commandLine(create());

        assertEquals(Integer.valueOf(4711), commandLine.getUserData(DebugAdapterDescriptor.SERVER_PORT));
        assertEquals(List.of(), commandLine.getParametersList().getList());
    }

    public void testTheStandardInputAndOutputLeaveThePortOfTheCommandAsItIs() throws Exception {
        // The command may give it to a shell of its own
        server.setTransport(UserDefinedTransport.STDIO);

        var commandLine = commandLine(create());

        assertNull("no socket", commandLine.getUserData(DebugAdapterDescriptor.SERVER_PORT));
        assertEquals(List.of("--port", "${port}"), commandLine.getParametersList().getList());
    }

    public void testTheReadyPatternOfADebugAdapterWhichTalksOverItsStandardInputAndOutputTakesNoAddress()
            throws Exception {
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern(READY_PATTERN);
        server.setTransport(UserDefinedTransport.STDIO);
        var configuration = create();
        assertSame("the client waits for the line of the pattern", DebugServerWaitStrategy.TRACE,
                options(configuration).resolveDebugServerWait().strategy());

        var config = descriptor(configuration).getServerReadyConfig(DebugMode.LAUNCH);

        assertNotNull("the client still waits for the line", config.getDebugServerReadyPattern());
        assertFalse(config.isAddressFromReadyPattern());
    }

    public void testTheReadyPatternOfADebugAdapterOnASocketGivesTheAddressAndThePort() throws Exception {
        // As Go Delve, which prints the port it listens on
        server.setCommandLine("dlv dap --listen=127.0.0.1:0");
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern(READY_PATTERN);
        server.setTransport(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO);
        var configuration = create();

        var config = descriptor(configuration).getServerReadyConfig(DebugMode.LAUNCH);

        assertTrue(config.isAddressFromReadyPattern());
        assertNull("the port comes from the line", commandLine(configuration)
                .getUserData(DebugAdapterDescriptor.SERVER_PORT));
    }

    public void testTheOwnCommandOfARunConfigurationKeepsTheRuleWhichCameBeforeTheTransport() throws Exception {
        // As a plugin sets it: the transport of the debug adapter is for its own command only
        server.setTransport(UserDefinedTransport.STDIO);
        var configuration = create();
        configuration.setCommand("plugin-dap-server --port ${port}");

        assertNull(options(configuration).resolveTransport());
        var commandLine = commandLine(configuration);
        Integer port = commandLine.getUserData(DebugAdapterDescriptor.SERVER_PORT);
        assertNotNull("${port} is a free port, as before", port);
        assertEquals(List.of("--port", String.valueOf(port)), commandLine.getParametersList().getList());
    }

    public void testTheOwnCommandOfARunConfigurationKeepsTheReadyPatternWhichGivesThePort() throws Exception {
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern(READY_PATTERN);
        server.setTransport(UserDefinedTransport.STDIO);
        var configuration = create();
        configuration.setCommand("plugin-dap-server");

        assertTrue(descriptor(configuration).getServerReadyConfig(DebugMode.LAUNCH).isAddressFromReadyPattern());
    }

    public void testTheOwnReadyPatternOfARunConfigurationStillGivesThePortOfAStdioDebugAdapter() throws Exception {
        server.setTransport(UserDefinedTransport.STDIO);
        var configuration = create();
        // As a plugin sets it on a run configuration which starts the command of its debug adapter, to connect to the
        // address which the debug adapter prints, as it did before the transport existed
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
        configuration.setConnectTimeout(0);
        configuration.setDebugServerReadyPattern(READY_PATTERN);

        assertTrue(descriptor(configuration).getServerReadyConfig(DebugMode.LAUNCH).isAddressFromReadyPattern());
    }

    public void testARunConfigurationWhichStartsTheCommandOfItsDebugAdapterHasItsTransport() throws Exception {
        server.setTransport(FIXED);

        assertEquals(FIXED, options(create()).resolveTransport());
    }

    /**
     * Creates a DAP run configuration which refers to the debug adapter of the tests, as one which the user adds.
     */
    private @NotNull DAPRunConfiguration create() {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        var factory = type.getConfigurationFactories()[0];
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject())
                .createConfiguration("test", factory).getConfiguration();
        configuration.setServerId(SERVER_ID);
        return configuration;
    }

    private @NotNull DefaultDebugAdapterDescriptor descriptor(@NotNull DAPRunConfiguration configuration)
            throws Exception {
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var state = (DAPCommandLineState) environment.getState();
        assertNotNull(state);
        return (DefaultDebugAdapterDescriptor) state.getServerDescriptor();
    }

    /**
     * Returns the options of the given configuration, as its run reads them.
     */
    private @NotNull DAPRunConfigurationOptions options(@NotNull DAPRunConfiguration configuration) throws Exception {
        return (DAPRunConfigurationOptions) descriptor(configuration).options;
    }

    /**
     * Returns the command line which starts the debug adapter of the given configuration.
     */
    private @NotNull GeneralCommandLine commandLine(@NotNull DAPRunConfiguration configuration) throws Exception {
        var descriptor = descriptor(configuration);
        return descriptor.createStartServerCommandLine(descriptor.options);
    }
}
