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

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunConfigurationOptions;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironment;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.configurations.extractors.NetworkAddressExtractor;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Assert;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Tests for {@link DebugAdapterDescriptor}.
 */
public class DebugAdapterDescriptorTest {

    // Also used by DebugAdapterInitializeArgumentsTest
    static class TestDescriptor extends DebugAdapterDescriptor {
        public TestDescriptor() {
            this(new RunConfigurationOptions());
        }

        public TestDescriptor(@NotNull RunConfigurationOptions options) {
            super(options, new ExecutionEnvironment(), null);
        }

        @Override
        public ProcessHandler startServer() {
            return null;
        }

        @Override
        public Map<String, Object> getDapParameters() {
            return Collections.emptyMap();
        }

        @Override
        public FileType getFileType() {
            return PlainTextFileType.INSTANCE;
        }

        @Override
        public boolean isDebuggableFile(VirtualFile file, Project project) {
            return true;
        }

        @Override
        public @NotNull GeneralCommandLine createStartServerCommandLine(@Nullable String workingDirectory,
                                                                        @Nullable String command,
                                                                        @NotNull Map<String, String> userEnvironmentVariables,
                                                                        boolean includeSystemEnvironmentVariables) throws ExecutionException {
            return super.createStartServerCommandLine(workingDirectory, command, userEnvironmentVariables, includeSystemEnvironmentVariables);
        }
    }

    @Test
    public void testCreateStartServerCommandLineWithValidWorkingDirectory() throws Exception {
        Path tempDir = Files.createTempDirectory("dap-test");
        try {
            TestDescriptor descriptor = new TestDescriptor();
            GeneralCommandLine cmd = descriptor.createStartServerCommandLine(
                    tempDir.toString(),
                    "node server.js",
                    Collections.emptyMap(),
                    false
            );

            Assert.assertNotNull(cmd.getWorkDirectory());
            Assert.assertEquals(tempDir.toFile().getCanonicalPath(), cmd.getWorkDirectory().getCanonicalPath());
        } finally {
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    public void testCreateStartServerCommandLineWithNonDirectoryPath() throws Exception {
        Path tempFile = Files.createTempFile("dap-test", ".tmp");
        try {
            TestDescriptor descriptor = new TestDescriptor();
            GeneralCommandLine cmd = descriptor.createStartServerCommandLine(
                    tempFile.toString(),
                    "node server.js",
                    Collections.emptyMap(),
                    false
            );

            // A file is not a directory, so no working directory is set
            Assert.assertNull(cmd.getWorkDirectory());
        } finally {
            Files.deleteIfExists(tempFile);
        }
    }

    @Test
    public void testCreateStartServerCommandLineWithNullOrBlankWorkingDirectory() throws Exception {
        TestDescriptor descriptor = new TestDescriptor();

        GeneralCommandLine cmdNull = descriptor.createStartServerCommandLine(
                null,
                "node server.js",
                Collections.emptyMap(),
                false
        );
        Assert.assertNull(cmdNull.getWorkDirectory());

        GeneralCommandLine cmdBlank = descriptor.createStartServerCommandLine(
                "   ",
                "node server.js",
                Collections.emptyMap(),
                false
        );
        Assert.assertNull(cmdBlank.getWorkDirectory());
    }

    @Test
    public void testTheCommandLineOfACommandAloneInheritsTheIdeEnvironment() throws Exception {
        // createStartServerCommandLine(command) passes no system variables, and its process inherits them, as on main
        GeneralCommandLine cmd = new TestDescriptor().createStartServerCommandLine("node server.js");

        Assert.assertEquals(GeneralCommandLine.ParentEnvironmentType.CONSOLE, cmd.getParentEnvironmentType());
        Assert.assertNotNull(cmd.getEffectiveEnvironment().get("PATH"));
    }

    @Test
    public void testCreateStartServerCommandLineReplacesPortMacro() throws Exception {
        TestDescriptor descriptor = new TestDescriptor();
        GeneralCommandLine cmd = descriptor.createStartServerCommandLine(
                null,
                "node server.js --port=${port}",
                Collections.emptyMap(),
                false
        );

        Integer port = cmd.getUserData(DebugAdapterDescriptor.SERVER_PORT);
        Assert.assertNotNull(port);
        Assert.assertTrue("Command should contain the assigned port",
                cmd.getCommandLineString().contains("--port=" + port));
    }

    @Test
    @SuppressWarnings("deprecation")
    public void testTheDeprecatedCommandLineOfACommandAndAnEnvironmentHasNoWorkingDirectory() throws Exception {
        // A descriptor built against 0.21.0 may still call it
        GeneralCommandLine cmd = new TestDescriptor().createStartServerCommandLine(
                "node server.js --port=${port}",
                Map.of("DAP_TEST_VARIABLE", "1"),
                false
        );

        Assert.assertNull(cmd.getWorkDirectory());
        Assert.assertEquals("1", cmd.getEnvironment().get("DAP_TEST_VARIABLE"));
        Integer port = cmd.getUserData(DebugAdapterDescriptor.SERVER_PORT);
        Assert.assertNotNull(port);
        Assert.assertTrue(cmd.getCommandLineString().contains("--port=" + port));
    }

    @Test(expected = ExecutionException.class)
    public void testCreateStartServerCommandLineThrowsOnBlankCommand() throws Exception {
        TestDescriptor descriptor = new TestDescriptor();
        descriptor.createStartServerCommandLine(null, "   ", Collections.emptyMap(), false);
    }

    @Test
    public void testAnAttachThatStartsTheDebugAdapterConnectsToItAsALaunchDoes() {
        var options = new DAPRunConfigurationOptions();
        options.setAttachAddress("localhost");
        options.setAttachPort("5678");
        Assert.assertFalse(new TestDescriptor(options).isServerStartedForAttach());
        Assert.assertEquals("an attach connects to the attach port", Integer.valueOf(5678),
                new TestDescriptor(options).getServerReadyConfig(DebugMode.ATTACH).getPort());

        options.setAttachStartServer(true);
        var descriptor = new TestDescriptor(options);
        Assert.assertTrue(descriptor.isServerStartedForAttach());
        Assert.assertNull("an attach that starts the debug adapter talks to it as a launch does, not at the attach port",
                descriptor.getServerReadyConfig(DebugMode.ATTACH).getPort());
    }

    @Test
    public void testAChildSessionOfALaunchConnectsWhereTheDebugAdapterRefersTo() {
        // #2947: what the fields of the run configuration keep of an earlier attach, disabled for a launch, isn't used
        var options = optionsOfDebugpy(DebugMode.LAUNCH);
        assertChildSessionAddress("127.0.0.1", 5680, options, CHILD_CONFIGURATION);

        options.setAttachAddress("10.0.0.5");
        options.setAttachPort("5678");
        assertChildSessionAddress("127.0.0.1", 5680, options, CHILD_CONFIGURATION);
        // Nor when they refer to other parameters than those of the debug adapter
        options.setAttachAddress("$host");
        options.setAttachPort("$port");
        assertChildSessionAddress("127.0.0.1", 5680, options, CHILD_CONFIGURATION);

        assertChildSessionAddress("", 5680, options, Map.of("connect", Map.of("port", 5680.0)));
        // As vscode-js-debug, whose child sessions name no address
        Assert.assertNull(new TestDescriptor(options).getChildSessionAddress(Map.of("__pendingTargetId", "1")));
    }

    @Test
    public void testAChildSessionOfAnAttachConnectsToTheHostWhichTheRunConfigurationAttachesTo() {
        var options = optionsOfDebugpy(DebugMode.ATTACH);
        assertChildSessionAddress("127.0.0.1", 5680, options, CHILD_CONFIGURATION);

        // The program runs in a container, whose host the program doesn't know
        options.setAttachAddress("10.0.0.5");
        assertChildSessionAddress("10.0.0.5", 5680, options, CHILD_CONFIGURATION);

        // With a mapped port: the child session connects as the first one, to the port which it attached to
        options.setAttachPort("15678");
        Assert.assertNull(new TestDescriptor(options).getChildSessionAddress(CHILD_CONFIGURATION));
    }

    // As LSP4J reads the configuration of 'startDebugging', whose numbers are doubles
    private static final Map<String, Object> CHILD_CONFIGURATION =
            Map.of("connect", Map.of("host", "127.0.0.1", "port", 5680.0));

    private static void assertChildSessionAddress(@NotNull String address,
                                                  int port,
                                                  @NotNull DAPRunConfigurationOptions options,
                                                  @NotNull Map<String, Object> configuration) {
        var config = new TestDescriptor(options).getChildSessionAddress(configuration);
        Assert.assertNotNull(config);
        Assert.assertEquals(address, config.getAddress());
        Assert.assertEquals(Integer.valueOf(port), config.getPort());
    }

    /**
     * Returns the options of a run configuration whose debug adapter has the attach of the debugpy template.
     */
    private static @NotNull DAPRunConfigurationOptions optionsOfDebugpy(@NotNull DebugMode debugMode) {
        var server = new UserDefinedDebugAdapterServerDefinition("dap-child-test", "Child test", "dap-server",
                List.of(), List.of());
        server.setAttachAddress("$connect.host");
        server.setAttachPort("$connect.port");
        var options = new DAPRunConfigurationOptions() {
            @Override
            public @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
                return server;
            }
        };
        options.setRefersToDebugAdapter();
        options.setDebugMode(debugMode);
        return options;
    }

    @Test
    public void testWithoutAWaitOfItsOwnARunConfigurationWaitsAsItsDebugAdapterDoesNow() {
        var server = new UserDefinedDebugAdapterServerDefinition("dap-wait-test", "Wait test", "dap-server", List.of(),
                List.of());
        // A run configuration which refers to the debug adapter, without the settings, which a plain test hasn't got
        var options = new DAPRunConfigurationOptions() {
            @Override
            public @Nullable DebugAdapterServerDefinition getDebugAdapterServer() {
                return server;
            }
        };
        // As a new run configuration, rather than options as an older LSP4IJ stored them, which the platform reads into
        // new ones
        options.setRefersToDebugAdapter();
        server.setConnectTimeout(2000);

        Assert.assertEquals(Integer.valueOf(2000),
                new TestDescriptor(options).getServerReadyConfig(DebugMode.LAUNCH).getConnectTimeout());

        // The debug adapter now waits for the address that it prints, as the go-delve template does
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern("DAP server listening at: ${address}:${port}");
        var config = new TestDescriptor(options).getServerReadyConfig(DebugMode.LAUNCH);

        Assert.assertNull(config.getConnectTimeout());
        NetworkAddressExtractor extractor = config.getDebugServerReadyPattern();
        Assert.assertNotNull(extractor);
        Assert.assertEquals("38697", extractor.extract("DAP server listening at: 127.0.0.1:38697").port());

        // A wait of the run configuration's own wins
        options.setConnectTimeout(500);
        Assert.assertEquals(Integer.valueOf(500),
                new TestDescriptor(options).getServerReadyConfig(DebugMode.LAUNCH).getConnectTimeout());
    }
}
