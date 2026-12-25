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
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.ui.FormPanelBuilder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.function.BiFunction;

/**
 * The installer of the "Installer" tab of a debug session, as the one which runs when a debug session starts: its
 * {@code ${server.command}} is the command of the debug adapter which the debug session starts, and its
 * {@code configureServer} updates that command, of the debug adapter, and of the run configuration if it has its own
 * one: otherwise the run configuration uses the one of the debug adapter, and stores none (#2556). Its JSON is the
 * installer which ran at the start of the session, the current one of the debug adapter, not the copy which the run
 * configuration took when it was created, and without any installer the tab says so, without the links which check or
 * run one (#2480).
 */
public class DAPDebugProcessInstallerTabTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "dap-installer-tab-test";

    // As the installer of go-delve, whose check runs "${server.command}" and whose run configures the installed command
    private static final String INSTALLER = """
            {
              "name": "Installer tab test",
              "run": {
                "configureServer": {
                  "name": "Configure the server command",
                  "command": "${server.command} --log",
                  "update": true
                }
              }
            }""";

    private UserDefinedDebugAdapterServerDefinition server;
    private DAPRunConfigurationOptions runConfiguration;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Installer tab test", "dlv dap", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        runConfiguration = new DAPRunConfigurationOptions();
        runConfiguration.setServerId(SERVER_ID);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        } finally {
            super.tearDown();
        }
    }

    public void testTheServerCommandIsTheCommandOfTheDebugSession() throws Exception {
        runConfiguration.setCommand("/opt/go/bin/dlv dap");

        var context = runInstaller((options, environment) -> server.getFactory().createDebugAdapterDescriptor(options, environment));

        assertEquals("/opt/go/bin/dlv dap", context.getProperty("server.command"));
    }

    public void testConfigureServerUpdatesTheCommandOfTheDebugAdapterAndOfTheRunConfiguration() throws Exception {
        runConfiguration.setCommand("/opt/go/bin/dlv dap");

        runInstaller((options, environment) -> server.getFactory().createDebugAdapterDescriptor(options, environment));

        assertEquals("/opt/go/bin/dlv dap --log", runConfiguration.resolveCommand());
        assertEquals("/opt/go/bin/dlv dap --log", server.getCommandLine());
        var settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(SERVER_ID);
        assertNotNull(settings);
        assertEquals("/opt/go/bin/dlv dap --log", settings.getCommandLine());
    }

    public void testWithoutACommandInItsRunConfigurationTheDebugSessionHasTheCommandOfTheDebugAdapter() throws Exception {
        runConfiguration.setCommand("");

        var context = runInstaller((options, environment) -> server.getFactory().createDebugAdapterDescriptor(options, environment));

        assertEquals("dlv dap", context.getProperty("server.command"));
        assertEquals("dlv dap --log", server.getCommandLine());
        assertEquals("dlv dap --log", runConfiguration.resolveCommand());
        assertEquals("the run configuration doesn't copy the command of its debug adapter", "",
                runConfiguration.getOwnCommand());
    }

    public void testWithoutAUserDefinedDebugAdapterConfigureServerUpdatesTheRunConfiguration() throws Exception {
        runConfiguration.setServerId("");
        runConfiguration.setCommand("node dapDebugServer.js");

        var context = runInstaller((options, environment) -> new DefaultDebugAdapterDescriptor(options, environment, "Run configuration"));

        assertEquals("node dapDebugServer.js", context.getProperty("server.command"));
        assertEquals("node dapDebugServer.js --log", runConfiguration.resolveCommand());
        assertEquals("dlv dap", server.getCommandLine());
    }

    public void testTheInstallerTabOfARunConfigurationWithoutAnInstallerHasTheInstallerOfItsDebugAdapter() throws Exception {
        // As a run configuration created from a file before it got the installer of its debug adapter (#2482)
        server.setInstallerConfiguration(INSTALLER);
        runConfiguration.setInstallerConfiguration("");

        assertEquals(INSTALLER, DAPDebugProcess.getInstallerTabConfiguration(userDefinedDapState()));
    }

    public void testTheInstallerTabHasTheInstallerWhichTheSessionRanNotTheOlderCopyOfItsRunConfiguration() throws Exception {
        // The run configuration copied the installer of the debug adapter when it was created, in the dialog or from a
        // file, and the installer of the debug adapter changed since
        runConfiguration.setInstallerConfiguration("{\"name\": \"Installer when the run configuration was created\"}");
        server.setInstallerConfiguration(INSTALLER);

        String installerTab = DAPDebugProcess.getInstallerTabConfiguration(userDefinedDapState());

        assertEquals(INSTALLER, installerTab);
        // The installer which the debug runner runs at the start of the session
        var started = server.getServerInstallerDescriptor();
        assertNotNull(started);
        assertEquals(started.getName(), ServerInstallerManager.getInstance().loadInstaller(installerTab).getName());
    }

    public void testADebugAdapterWithoutAnInstallerHasNoneInTheInstallerTabWhateverItsRunConfigurationHolds() throws Exception {
        // The debug runner runs no installer at the start of the session
        runConfiguration.setInstallerConfiguration("{\"name\": \"Installer when the run configuration was created\"}");
        server.setInstallerConfiguration(null);

        assertNull(DAPDebugProcess.getInstallerTabConfiguration(userDefinedDapState()));
    }

    public void testWithoutAnyInstallerTheInstallerTabHasNone() throws Exception {
        runConfiguration.setInstallerConfiguration(null);

        assertNull(DAPDebugProcess.getInstallerTabConfiguration(userDefinedDapState()));
    }

    public void testWithoutAUserDefinedDebugAdapterTheInstallerTabHasTheInstallerOfTheRunConfiguration() throws Exception {
        String runConfigurationInstaller = "{\"name\": \"Installer of the run configuration\"}";
        runConfiguration.setServerId("");
        runConfiguration.setInstallerConfiguration(runConfigurationInstaller);

        var dapState = dapState((options, environment) -> new DefaultDebugAdapterDescriptor(options, environment, "Run configuration"));

        assertEquals(runConfigurationInstaller, DAPDebugProcess.getInstallerTabConfiguration(dapState));
    }

    public void testWithoutAnInstallerTheInstallerTabSaysSoWithoutItsLinks() {
        FormPanelBuilder builder = new FormPanelBuilder();

        var installerPanel = DAPDebugProcess.createInstallerTabPanel(builder, null, NO_COMMAND, getProject(), null);

        assertNull(installerPanel);
        var panel = builder.getPanel();
        assertTrue(UIUtil.findComponentsOfType(panel, JBLabel.class).stream()
                .anyMatch(label -> label.getText().equals(DAPBundle.message("dap.installer.tab.no.installer"))));
        assertEmpty(UIUtil.findComponentsOfType(panel, HyperlinkLabel.class));
        assertNull(UIUtil.findComponentOfType(panel, ConsoleViewImpl.class));
    }

    public void testWithAnInstallerTheInstallerTabHasItsLinksAndItsConsole() {
        FormPanelBuilder builder = new FormPanelBuilder();

        var installerPanel = DAPDebugProcess.createInstallerTabPanel(builder, INSTALLER, NO_COMMAND, getProject(), null);

        assertNotNull(installerPanel);
        try {
            var panel = builder.getPanel();
            // Check Installation, Run Installation, Check / Run Installation, and Reinstall, which shows once a newer
            // release is available (#2835)
            var links = UIUtil.findComponentsOfType(panel, HyperlinkLabel.class);
            assertSize(3, links.stream().filter(HyperlinkLabel::isVisible).toList());
            assertSize(4, links);
            assertNotNull(UIUtil.findComponentOfType(panel, ConsoleViewImpl.class));
        } finally {
            // Releases the editor of its console before the test checks that every editor is released
            Disposer.dispose(installerPanel);
        }
    }

    private static final CommandLineUpdater NO_COMMAND = new CommandLineUpdater() {
        @Override
        public @Nullable String getCommandLine() {
            return null;
        }

        @Override
        public void setCommandLine(String commandLine) {
        }
    };

    /**
     * Returns the state of a debug session of the run configuration with the user-defined debug adapter of the tests.
     */
    private @NotNull DAPCommandLineState userDefinedDapState() throws ExecutionException {
        return dapState((options, environment) -> server.getFactory().createDebugAdapterDescriptor(options, environment));
    }

    /**
     * Returns the state of a debug session of the run configuration, with the given descriptor.
     */
    private @NotNull DAPCommandLineState dapState(@NotNull BiFunction<DAPRunConfigurationOptions, ExecutionEnvironment, DebugAdapterDescriptor> descriptor)
            throws ExecutionException {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var config = type.getConfigurationFactories()[0].createTemplateConfiguration(getProject());
        var environment = ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), config).build();
        return new DAPCommandLineState(descriptor.apply(runConfiguration, environment), runConfiguration, environment);
    }

    /**
     * Runs the installer as the "Installer" tab of a debug session of the run configuration does, with its descriptor.
     */
    private @NotNull InstallerContext runInstaller(@NotNull BiFunction<DAPRunConfigurationOptions, ExecutionEnvironment, DebugAdapterDescriptor> descriptor)
            throws ExecutionException {
        var dapState = dapState(descriptor);

        var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.RUN);
        context.setShowNotification(false);
        context.setCommandLineUpdater(DAPDebugProcess.createInstallerCommandLineUpdater(dapState));
        var installer = ServerInstallerManager.getInstance().loadInstaller(INSTALLER);
        assertTrue(ServerInstallerManager.getInstance().install(installer, context));
        return context;
    }
}
