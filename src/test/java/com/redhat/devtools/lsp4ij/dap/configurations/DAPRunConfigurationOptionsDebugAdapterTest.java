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
package com.redhat.devtools.lsp4ij.dap.configurations;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.RunConfiguration;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.components.BaseState;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager.UpdateDebugAdapterServerRequest;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.client.LaunchUtils;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugServerWait;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DefaultDebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.settings.ServerReferenceChoices;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_ATTACH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATION_ARRAY;

/**
 * A DAP run configuration refers to its debug adapter instead of copying it (#2556): what it doesn't set itself comes
 * from the debug adapter as it is when it is read, so that a change of the debug adapter in the settings reaches the
 * run configurations which use it, and what it sets itself, as the preset of a plugin does, overrides the debug
 * adapter.
 */
public class DAPRunConfigurationOptionsDebugAdapterTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "dap-run-configuration-refers-test";
    private static final String PLUGIN_SERVER_ID = "dap-run-configuration-refers-plugin-test";
    private static final String COMMAND = "node dapDebugServer.js ${port}";
    private static final String URL = "https://github.com/microsoft/vscode-js-debug";
    private static final String INSTALLER = "{\"name\": \"Refers test\"}";

    // The ids of user-defined debug adapters: the one which another IDE stored in a shared run configuration, and those
    // of this IDE
    private static final String OTHER_IDE_ID = "0d9c3f4e-2b1a-4c5d-8e7f-6a5b4c3d2e1f";
    private static final String FIRST_ID = "1a2b3c4d-5e6f-4a1b-9c2d-3e4f5a6b7c8d";
    private static final String SECOND_ID = "2b3c4d5e-6f7a-4b2c-8d3e-4f5a6b7c8d9e";

    // As the launch and attach configurations of the vscode-js-debug template
    private static final LaunchConfiguration LAUNCH = new LaunchConfiguration("launch_js", "Launch JavaScript file", """
            {
              "type": "pwa-node",
              "name": "Launch JavaScript file",
              "request": "launch",
              "program": "${file}",
              "cwd": "${workspaceFolder}"
            }""", DebugMode.LAUNCH);
    private static final LaunchConfiguration OTHER_LAUNCH = new LaunchConfiguration("launch_ts", "Launch TypeScript file", """
            {
              "type": "pwa-node",
              "name": "Launch TypeScript file",
              "request": "launch",
              "program": "${file}",
              "runtimeArgs": ["--experimental-strip-types"]
            }""", DebugMode.LAUNCH);
    private static final LaunchConfiguration ATTACH = new LaunchConfiguration("attach_js", "Attach to Node.js", """
            {
              "type": "pwa-node",
              "name": "Attach to Node.js",
              "request": "attach",
              "port": 9229
            }""", DebugMode.ATTACH);

    private final List<DebugAdapterServerDefinition> servers = new ArrayList<>();
    private UserDefinedDebugAdapterServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Refers test", COMMAND,
                List.of(ServerMappingSettings.createLanguageMappingSettings("JavaScript", "javascript")),
                List.of(fileNamePatterns("*.js")));
        server.setUserEnvironmentVariables(Map.of("DAP_REFERS_TEST", "adapter"));
        server.setIncludeSystemEnvironmentVariables(false);
        server.setConnectTimeout(3000);
        server.setUrl(URL);
        server.setInstallerConfiguration(INSTALLER);
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH, OTHER_LAUNCH));
        server.setAttachAddress("localhost");
        server.setAttachPort("$port");
        register(server);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            servers.forEach(DebugAdapterManager.getInstance()::removeDebugAdapterServer);
            // The choices of the user, which the workspace of the project of the tests keeps
            ServerReferenceChoices.getInstance(getProject()).loadState(new ServerReferenceChoices.ChoicesState());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testWithoutOwnValuesARunConfigurationUsesThoseOfItsDebugAdapter() {
        var configuration = create(SERVER_ID);
        var options = configuration.getOptions();

        assertEmpty(configuration.getOwnDebugAdapterFields());
        assertSame(server, options.getDebugAdapterServer());
        assertEquals(COMMAND, options.resolveCommand());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "adapter"), false),
                configuration.resolveEnvData());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, 3000, ""), options.resolveDebugServerWait());
        assertEquals("the language mappings, then the file type mappings",
                List.of(ServerMappingSettings.createLanguageMappingSettings("JavaScript", "javascript"),
                        fileNamePatterns("*.js")),
                options.resolveServerMappings());
        assertTrue(options.isDebuggableFile(new LightVirtualFile("index.js"), getProject()));
        assertEquals("Refers test", options.resolveServerName());
        assertEquals(URL, options.resolveServerUrl());
        assertEquals(INSTALLER, options.resolveInstallerConfiguration());
        assertEquals("localhost", options.getAttachAddress());
        assertEquals("$port", options.getAttachPort());
        assertEquals(LAUNCH.getContent(), options.getLaunchConfiguration());
        assertEquals(ATTACH.getContent(), options.getAttachConfiguration());
    }

    public void testTheWaitOfADebugAdapterWithAReadyPatternIsItsTrace() {
        // As the go-delve template waits
        server.setConnectTimeout(0);
        server.setDebugServerReadyPattern("DAP server listening at: ${address}:${port}");
        var options = create(SERVER_ID).getOptions();

        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, "DAP server listening at: ${address}:${port}"),
                options.resolveDebugServerWait());
        var extractor = options.getNetworkAddressExtractor();
        assertNotNull(extractor);
        assertSame("the extractor of the same pattern is kept", extractor, options.getNetworkAddressExtractor());
        assertEquals("38697", extractor.extract("DAP server listening at: 127.0.0.1:38697").port());

        // A pattern which the debug adapter changes later is the one which the run waits for
        server.setDebugServerReadyPattern("Listening on port ${port}");
        var changed = options.getNetworkAddressExtractor();
        assertNotNull(changed);
        assertEquals("4711", changed.extract("Listening on port 4711").port());
        assertFalse(changed.extract("DAP server listening at: 127.0.0.1:38697").matches());
    }

    public void testALaterChangeOfTheDebugAdapterReachesTheRunConfiguration() {
        var configuration = create(SERVER_ID);
        var options = configuration.getOptions();

        // As the settings page of the debug adapter saves it
        DebugAdapterManager.getInstance().updateServerDefinition(new UpdateDebugAdapterServerRequest(server,
                "Renamed", "https://example.org/changed", Map.of("DAP_REFERS_TEST", "changed"), true,
                "node changed.js", 0, "ready at (.*):([0-9]+)", List.of(), List.of(fileNamePatterns("*.mjs")),
                List.of(OTHER_LAUNCH), "127.0.0.1", "5678", true, "{\"name\": \"Changed\"}"), false);

        assertEquals("node changed.js", options.resolveCommand());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "changed"), true),
                configuration.resolveEnvData());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, "ready at (.*):([0-9]+)"),
                options.resolveDebugServerWait());
        assertEquals(List.of(fileNamePatterns("*.mjs")), options.resolveServerMappings());
        assertEquals("Renamed", options.resolveServerName());
        assertEquals("https://example.org/changed", options.resolveServerUrl());
        assertEquals("{\"name\": \"Changed\"}", options.resolveInstallerConfiguration());
        assertEquals("127.0.0.1", options.getAttachAddress());
        assertEquals("5678", options.getAttachPort());
        assertEquals(OTHER_LAUNCH.getContent(), options.getLaunchConfiguration());
        assertEquals("the default attach configuration stands in for a mode which the debug adapter has none for",
                DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(), options.getAttachConfiguration());
        assertFalse("whether an attach starts the debug adapter stays a setting of the run configuration (#2563)",
                configuration.isAttachStartServer());
        assertEmpty(configuration.getOwnDebugAdapterFields());
    }

    public void testOwnValuesOverrideTheDebugAdapter() {
        var configuration = create(SERVER_ID);
        var options = configuration.getOptions();
        var ownEnvironment = EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "own"), true);
        configuration.setCommand("own-dap-server");
        configuration.setEnvData(ownEnvironment);
        configuration.setDebugServerWaitStrategy(DebugServerWaitStrategy.TRACE);
        configuration.setDebugServerReadyPattern("own (.*):([0-9]+)");
        configuration.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.own"))));
        configuration.setServerName("Own name");
        configuration.setServerUrl("https://example.org/own");
        configuration.setInstallerConfiguration("{\"name\": \"Own\"}");
        configuration.setAttachAddress("own-host");
        configuration.setAttachPort("1234");
        configuration.setLaunchConfiguration("{\"request\": \"launch\", \"own\": true}");
        configuration.setAttachConfiguration("{\"request\": \"attach\", \"own\": true}");

        assertEquals(EnumSet.allOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals("own-dap-server", options.resolveCommand());
        assertEquals(ownEnvironment, configuration.resolveEnvData());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, "own (.*):([0-9]+)"),
                options.resolveDebugServerWait());
        assertEquals(List.of(fileNamePatterns("*.own")), options.resolveServerMappings());
        assertEquals("Own name", options.resolveServerName());
        assertEquals("https://example.org/own", options.resolveServerUrl());
        assertEquals("{\"name\": \"Own\"}", options.resolveInstallerConfiguration());
        assertEquals("own-host", options.getAttachAddress());
        assertEquals("1234", options.getAttachPort());
        assertEquals("{\"request\": \"launch\", \"own\": true}", options.getLaunchConfiguration());
        assertEquals("{\"request\": \"attach\", \"own\": true}", options.getAttachConfiguration());

        configuration.clearOwnDebugAdapterFields();

        assertEmpty(configuration.getOwnDebugAdapterFields());
        assertEquals(COMMAND, options.resolveCommand());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "adapter"), false),
                configuration.resolveEnvData());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, 3000, ""), options.resolveDebugServerWait());
        assertEquals("Refers test", options.resolveServerName());
        assertEquals(URL, options.resolveServerUrl());
        assertEquals(INSTALLER, options.resolveInstallerConfiguration());
        assertEquals("the DAP parameters and the attach address and port aren't settings of the debug adapter",
                "own-host", options.getAttachAddress());
        assertEquals("{\"request\": \"launch\", \"own\": true}", options.getLaunchConfiguration());
    }

    public void testARunConfigurationStoresOnlyItsOwnValuesNeverThoseOfItsDebugAdapter() throws Exception {
        var configuration = create(SERVER_ID);
        String referring = serialize(configuration);
        // The serializer writes a value which isn't the default through its getter, which gives the value of the debug
        // adapter without an own value: own values which are removed, or blank, as the settings editor sets an empty
        // field, must be the default again
        configuration.setCommand("own-dap-server");
        configuration.setDebugServerReadyPattern("own (.*)");
        configuration.setServerName("Own name");
        configuration.setInstallerConfiguration("{\"name\": \"Own\"}");
        configuration.clearOwnDebugAdapterFields();
        configuration.setServerUrl("");
        configuration.setAttachAddress("");
        configuration.setAttachPort(" ");
        configuration.setLaunchConfiguration("");
        configuration.setAttachConfiguration(null);

        String stored = serialize(configuration);

        assertEquals(referring, stored);
        assertFalse(stored, stored.contains(COMMAND));
        assertFalse(stored, stored.contains("localhost"));
        // and it reads back without own values
        var read = create(null);
        read.readExternal(JDOMUtil.load(stored));
        assertEquals(SERVER_ID, read.getServerId());
        assertEmpty(read.getOwnDebugAdapterFields());

        // An own value is stored as it is
        configuration.setCommand("own-dap-server");
        assertTrue(serialize(configuration).contains("\"own-dap-server\""));
    }

    public void testAConnectTimeoutAloneIsAnOwnWait() {
        var configuration = create(SERVER_ID);
        configuration.setConnectTimeout(500);

        assertEquals(EnumSet.of(DebugAdapterField.DEBUG_SERVER_WAIT), configuration.getOwnDebugAdapterFields());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, 500, ""),
                configuration.getOptions().resolveDebugServerWait());
    }

    public void testADebugAdapterOfAPluginGivesItsNameMappingsAndDebugConfigurations() {
        var pluginServer = new PluginDebugAdapterServer();
        register(pluginServer);
        var configuration = create(PLUGIN_SERVER_ID);
        var options = configuration.getOptions();

        assertSame(pluginServer, options.getDebugAdapterServer());
        assertEquals("Plugin debug adapter", options.resolveServerName());
        assertEquals(pluginServer.getMappingSettings(), options.resolveServerMappings());
        assertTrue(options.isDebuggableFile(new LightVirtualFile("main.plugin"), getProject()));
        assertFalse(options.isDebuggableFile(new LightVirtualFile("main.other"), getProject()));
        assertEquals(LAUNCH.getContent(), options.getLaunchConfiguration());
        assertEquals("the default attach configuration stands in for a mode which the debug adapter has none for",
                DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(), options.getAttachConfiguration());
        // What a plugin's debug adapter doesn't have, as its descriptor starts it
        assertEquals("", options.resolveCommand());
        assertEquals(EnvironmentVariablesData.DEFAULT, configuration.resolveEnvData());
        assertEquals(DebugServerWait.NONE, options.resolveDebugServerWait());
        assertEquals("", options.resolveServerUrl());
        assertEquals("", options.resolveInstallerConfiguration());
        assertEquals("", options.getAttachAddress());
    }

    public void testWithoutADebugAdapterARunConfigurationHasTheDefaults() {
        // "none" is the id of NONE, which the settings editor stores for none
        for (String serverId : Arrays.asList(null, "", UserDefinedDebugAdapterServerDefinition.NONE.getId())) {
            var configuration = create(serverId);
            var options = configuration.getOptions();

            assertFalse("for " + serverId, options.hasDebugAdapterId());
            assertNull("for " + serverId, options.getDebugAdapterServer());
            assertEquals("for " + serverId, "", options.resolveCommand());
            assertEquals("for " + serverId, EnvironmentVariablesData.DEFAULT, configuration.resolveEnvData());
            assertEquals("for " + serverId, DebugServerWait.NONE, options.resolveDebugServerWait());
            assertEmpty("for " + serverId, options.resolveServerMappings());
            assertEquals("for " + serverId, "", options.resolveServerName());
            assertEquals("for " + serverId, DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0].getContent(),
                    options.getLaunchConfiguration());
            assertEquals("for " + serverId, DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(),
                    options.getAttachConfiguration());
        }
    }

    public void testADebugAdapterWhichIsNotFoundIsNoDebugAdapter() {
        var options = create("a-debug-adapter-which-was-removed").getOptions();

        assertTrue(options.hasDebugAdapterId());
        assertNull(options.getDebugAdapterServer());
        assertEquals("", options.resolveCommand());
        assertEquals(DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0].getContent(), options.getLaunchConfiguration());
    }

    public void testTheDapParametersAreThoseOfTheDebugConfigurationOfItsIdAsTheyAreWritten() {
        var options = create(SERVER_ID).getOptions();
        options.setDebugConfigurationId(OTHER_LAUNCH.getId());

        assertSame(OTHER_LAUNCH, options.findDebugConfiguration(DebugMode.LAUNCH));
        // with ${file} not filled in: the run fills it, and takes the file of the selected editor without a File
        assertEquals(OTHER_LAUNCH.getContent(), options.getDapParameters());
        assertTrue(options.getDapParameters().contains("${file}"));
        options.setDebugMode(DebugMode.ATTACH);
        options.setDebugConfigurationId(ATTACH.getId());
        assertEquals(ATTACH.getContent(), options.getDapParameters());
    }

    public void testWithoutAnIdTheDebugConfigurationIsTheFirstOfItsMode() {
        var options = create(SERVER_ID).getOptions();

        assertSame(LAUNCH, options.findDebugConfiguration(DebugMode.LAUNCH));
        assertSame(ATTACH, options.findDebugConfiguration(DebugMode.ATTACH));
    }

    public void testADebugConfigurationIdWhichIsNotFoundGivesNoDapParameters() {
        var options = create(SERVER_ID).getOptions();
        options.setDebugConfigurationId("a-launch-configuration-which-was-removed");

        assertNull(options.findDebugConfiguration(DebugMode.LAUNCH));
        assertEquals("", options.getDapParameters());

        // Own DAP parameters don't need it
        options.setDapParameters("{\"request\": \"launch\"}");
        assertEquals("{\"request\": \"launch\"}", options.getDapParameters());
    }

    public void testTheIdOfADefaultDebugConfigurationStillFindsItOnceTheDebugAdapterHasOneOfItsMode() {
        // As a run configuration created from a file of a debug adapter which had no attach configuration (#2482)
        server.setLaunchConfigurations(List.of(LAUNCH));
        var options = create(SERVER_ID).getOptions();
        options.setDebugMode(DebugMode.ATTACH);
        options.setDebugConfigurationId(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getId());

        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH));

        assertSame(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0], options.findDebugConfiguration(DebugMode.ATTACH));
    }

    public void testCopyToCopiesTheReferencesAndTheOwnValuesAsTheyAreStored() {
        var original = create(SERVER_ID);
        original.setDebugMode(DebugMode.ATTACH);
        original.setFile("src/index.js");
        original.setWorkingDirectory("$PROJECT_DIR$");
        original.setDebugConfigurationId(ATTACH.getId());
        original.setAttachStartServer(true);
        original.setServerTrace(ServerTrace.verbose);
        // Own values, as a plugin sets them
        original.setCommand("own-dap-server");
        original.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.own"))));
        original.setEnvData(EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "own"), true));
        // What finds the debug adapter in another IDE (#2587)
        original.getOptions().setLastKnownServerName("Refers test");
        original.getOptions().setServerTemplateId("vscode-js-debug");
        var copy = create(null);

        original.copyTo(copy);

        assertEquals(serialize(original), serialize(copy));
        assertEquals("Refers test", copy.getOptions().getLastKnownServerName());
        assertEquals("vscode-js-debug", copy.getOptions().getServerTemplateId());
        assertEquals(EnumSet.of(DebugAdapterField.COMMAND, DebugAdapterField.SERVER_MAPPINGS,
                DebugAdapterField.ENVIRONMENT_VARIABLES), copy.getOwnDebugAdapterFields());
        assertEquals("no copy of the DAP parameters of the debug configuration", "",
                copy.getOptions().getOwnDapParameters());
        assertNotSame("the copy has its own mappings", original.getOptions().resolveServerMappings().get(0),
                copy.getOptions().resolveServerMappings().get(0));
        // The copy refers to the debug adapter: a later change reaches it
        server.setUrl("https://example.org/changed");
        assertEquals("https://example.org/changed", copy.getOptions().resolveServerUrl());
        assertEquals(ATTACH.getContent(), copy.getOptions().getDapParameters());
    }

    public void testTheDebugConfigurationOfTheDebugModeIsStoredOnce() throws Exception {
        var configuration = create(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setDebugConfigurationId(ATTACH.getId());
        configuration.setDapParameters("{\"request\": \"attach\", \"own\": true}");

        Element stored = JDOMUtil.load(serialize(configuration));

        // Under the names of an attach, which an earlier LSP4IJ and the plugins read, and none of a launch (#2559)
        assertEquals(ATTACH.getId(), option(stored, "attachConfigurationId"));
        assertEquals("{\"request\": \"attach\", \"own\": true}", option(stored, "attachConfiguration"));
        assertNull(option(stored, "launchConfigurationId"));
        assertNull(option(stored, "launchConfiguration"));
        // The accessors of the one debug configuration aren't stored options of their own
        assertNull(option(stored, "debugConfigurationId"));
        assertNull(option(stored, "dapParameters"));
        var read = create(null);
        read.readExternal(stored);
        assertEquals(DebugMode.ATTACH, read.getDebugMode());
        assertEquals(ATTACH.getId(), read.getDebugConfigurationId());
        assertEquals("{\"request\": \"attach\", \"own\": true}", read.getDapParameters());
        assertEquals(serialize(configuration), serialize(read));
    }

    public void testABlankDebugConfigurationIdIsStoredAsNone() throws Exception {
        var configuration = create(SERVER_ID);
        String referring = serialize(configuration);

        configuration.setDebugConfigurationId(LAUNCH.getId());
        configuration.setDebugConfigurationId("");
        configuration.setDapParameters(" ");

        assertEquals("the first debug configuration of the debug mode", "", configuration.getDebugConfigurationId());
        assertSame(LAUNCH, configuration.getOptions().findDebugConfiguration(DebugMode.LAUNCH));
        assertEquals(referring, serialize(configuration));
    }

    public void testKeepingTheDebugConfigurationOfTheDebugModeDropsTheOneOfTheOtherDebugMode() throws Exception {
        // As an LSP4IJ before 0.31.0, a nightly build of 0.31.0, or a preset of a plugin, set them
        var configuration = create(SERVER_ID);
        var options = configuration.getOptions();
        options.setStoredByANightlyBuild();
        options.setDebugMode(DebugMode.ATTACH);
        options.setDebugConfigurationId(ATTACH.getId());
        options.setDapParameters("{\"request\": \"attach\", \"own\": true}");
        options.setDebugMode(DebugMode.LAUNCH);
        options.setDebugConfigurationId(OTHER_LAUNCH.getId());
        options.setDapParameters("{\"request\": \"launch\", \"own\": true}");
        options.setDebugMode(DebugMode.ATTACH);
        assertTrue(options.mayStoreBothDebugConfigurations());

        options.keepDebugConfigurationOfDebugModeOnly();

        assertEquals(ATTACH.getId(), options.getDebugConfigurationId());
        assertEquals("{\"request\": \"attach\", \"own\": true}", options.getDapParameters());
        assertEquals("", options.getDebugConfigurationId(DebugMode.LAUNCH));
        assertEquals("", options.getOwnDapParameters(DebugMode.LAUNCH));
        assertFalse("it is stored once from now on", options.mayStoreBothDebugConfigurations());
        Element stored = JDOMUtil.load(serialize(configuration));
        assertNull(option(stored, "launchConfigurationId"));
        assertNull(option(stored, "launchConfiguration"));
    }

    public void testACopyOfAnOlderLsp4ijKeepsBothDebugConfigurationsUntilItIsConverted() {
        // Its environment variables and its wait are those of its copy, and a debug configuration of the other debug
        // mode, which it never sends, is dropped when it is converted, and not before: marking it as one which refers
        // to its debug adapter keeps it, as a preset of a plugin may set it before LSP4IJ marks a new one
        var configuration = create(SERVER_ID);
        var options = configuration.getOptions();
        options.setCopyOfDebugAdapter();
        options.setDebugMode(DebugMode.ATTACH);
        options.setDebugConfigurationId(ATTACH.getId());
        options.setDebugMode(DebugMode.LAUNCH);
        options.setDebugConfigurationId(OTHER_LAUNCH.getId());

        options.keepDebugConfigurationOfDebugModeOnly();
        assertTrue("still a copy", options.isCopyOfDebugAdapter());
        assertTrue(options.mayStoreBothDebugConfigurations());
        assertEquals("", options.getDebugConfigurationId(DebugMode.ATTACH));

        options.setDebugMode(DebugMode.ATTACH);
        options.setDebugConfigurationId(ATTACH.getId());
        options.setDebugMode(DebugMode.LAUNCH);
        options.setRefersToDebugAdapter();
        assertFalse(options.isCopyOfDebugAdapter());
        assertFalse(options.mayStoreBothDebugConfigurations());
        assertEquals(OTHER_LAUNCH.getId(), options.getDebugConfigurationId());
        assertEquals("kept", ATTACH.getId(), options.getDebugConfigurationId(DebugMode.ATTACH));

        // As the migration and the editor drop it once they convert or change it
        options.keepDebugConfigurationOfDebugModeOnly();
        assertEquals(OTHER_LAUNCH.getId(), options.getDebugConfigurationId());
        assertEquals("", options.getDebugConfigurationId(DebugMode.ATTACH));
    }

    public void testANewRunConfigurationIsStoredAsOneWhichRefersToItsDebugAdapter() throws Exception {
        var configuration = create(SERVER_ID);
        var read = create(null);
        // As the platform reads stored options: into new ones
        read.getOptions().setCopyOfDebugAdapter();

        read.readExternal(JDOMUtil.load(serialize(configuration)));

        assertFalse(configuration.getOptions().isCopyOfDebugAdapter());
        assertFalse("it is stored as one which refers to its debug adapter: " + serialize(configuration),
                read.getOptions().isCopyOfDebugAdapter());
    }

    public void testACopyOfAnOlderLsp4ijRunsWithoutTheWaitButWithTheEnvironmentVariablesOfItsDebugAdapter() {
        // As an LSP4IJ before 0.31.0 stored it, which it isn't migrated from, being shared: with no wait, which it
        // copied from its debug adapter, and with no environment variables, which Debug from a file didn't copy
        var configuration = create(SERVER_ID);
        configuration.setCommand(COMMAND);
        configuration.getOptions().setCopyOfDebugAdapter();

        assertEquals(DebugServerWait.NONE, configuration.getOptions().resolveDebugServerWait());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "adapter"), false),
                configuration.resolveEnvData());

        // Once it refers to its debug adapter, it gets its wait too
        configuration.getOptions().setRefersToDebugAdapter();
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, 3000, ""),
                configuration.getOptions().resolveDebugServerWait());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_REFERS_TEST", "adapter"), false),
                configuration.resolveEnvData());
    }

    public void testACopyOfAnOlderLsp4ijWithoutAnAddressConnectsToTheLoopbackAddressesAsBefore() {
        // As an LSP4IJ before 0.31.0 stored it, which it isn't migrated from, being shared: an empty address connected
        // to the loopback addresses, and not to the one which its debug adapter has since
        var configuration = create(SERVER_ID);
        configuration.getOptions().setCopyOfDebugAdapter();
        server.setAttachAddress("debug.example.org");

        assertEquals("", configuration.getOptions().resolveAttachAddress());
        assertEquals("its port is the one of its debug adapter, without which it didn't connect",
                "$port", configuration.getOptions().resolveAttachPort());

        // Once it refers to its debug adapter, it gets its address too
        configuration.getOptions().setRefersToDebugAdapter();
        assertEquals("debug.example.org", configuration.getOptions().resolveAttachAddress());
    }

    public void testARunConfigurationMadeToReferToADebugAdapterIsNoCopy() {
        // As one created from a file, from a template which an older LSP4IJ stored as a copy
        var configuration = create(null);
        configuration.getOptions().setCopyOfDebugAdapter();

        configuration.referTo(server);

        assertFalse(configuration.getOptions().isCopyOfDebugAdapter());
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TIMEOUT, 3000, ""),
                configuration.getOptions().resolveDebugServerWait());
    }

    public void testCopyToCopiesThatARunConfigurationIsACopy() {
        // As the editor converts a copy which an older LSP4IJ stored: on a copy of it, which must be a copy too
        var original = create(SERVER_ID);
        original.getOptions().setCopyOfDebugAdapter();
        var copy = create(null);
        assertFalse(copy.getOptions().isCopyOfDebugAdapter());

        original.copyTo(copy);

        assertTrue(copy.getOptions().isCopyOfDebugAdapter());
        assertEquals(DebugServerWait.NONE, copy.getOptions().resolveDebugServerWait());
    }

    public void testALaunchAndAnAttachWithTheSameIdAreFoundByTheirDebugMode() {
        var launch = new LaunchConfiguration("local", "Local launch", "{\"request\": \"launch\"}", DebugMode.LAUNCH);
        var attach = new LaunchConfiguration("local", "Local attach", "{\"request\": \"attach\"}", DebugMode.ATTACH);
        server.setLaunchConfigurations(List.of(launch, attach));

        assertSame(attach, DAPRunConfigurationOptions.findDebugConfiguration(server, DebugMode.ATTACH, "local"));
        assertSame(launch, DAPRunConfigurationOptions.findDebugConfiguration(server, DebugMode.LAUNCH, "local"));
    }

    public void testTheDapParametersComeThroughTheGettersWhichAPluginOverrides() {
        var options = new DAPRunConfigurationOptions() {
            @Override
            public String getLaunchConfiguration() {
                return "{\"plugin\": true}";
            }
        };

        assertEquals("{\"plugin\": true}", options.getDapParameters());
    }

    public void testOwnMappingsCanBeChangedThroughTheirGetterAsBefore() {
        var configuration = create(SERVER_ID);
        configuration.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.own"))));

        configuration.getServerMappings().add(fileNamePatterns("*.more"));

        assertEquals(List.of(fileNamePatterns("*.own"), fileNamePatterns("*.more")),
                configuration.getOptions().getOwnServerMappings());
        // Without a debug adapter with mappings, a run configuration without own ones gets them through its getter too
        var withoutDebugAdapter = create(null);
        withoutDebugAdapter.getServerMappings().add(fileNamePatterns("*.added"));
        assertEquals(List.of(fileNamePatterns("*.added")), withoutDebugAdapter.getOptions().getOwnServerMappings());
    }

    public void testOwnMappingsOverrideThoseOfTheDebugAdapterForBreakpoints() throws Exception {
        var configuration = create(SERVER_ID);
        configuration.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.ts"))));
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var descriptor = new DefaultDebugAdapterDescriptor(configuration.getOptions(), environment, server);

        assertTrue(descriptor.isDebuggableFile(new LightVirtualFile("main.ts"), getProject()));
        assertFalse("not a file of the debug adapter's mappings",
                descriptor.isDebuggableFile(new LightVirtualFile("index.js"), getProject()));

        // A copy which an older LSP4IJ stored adds them to those of its debug adapter, as it did
        configuration.getOptions().setCopyOfDebugAdapter();
        assertTrue(descriptor.isDebuggableFile(new LightVirtualFile("index.js"), getProject()));
    }

    public void testOwnMappingsAddToThoseOfADebugAdapterOfAPluginForBreakpoints() throws Exception {
        // As a preset of the plugin sets them in a new run configuration, as before 0.31.0
        var pluginServer = new PluginDebugAdapterServer();
        register(pluginServer);
        var configuration = create(PLUGIN_SERVER_ID);
        configuration.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.own"))));
        assertFalse(configuration.getOptions().isCopyOfDebugAdapter());
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var descriptor = new DefaultDebugAdapterDescriptor(configuration.getOptions(), environment, pluginServer);

        assertTrue(descriptor.isDebuggableFile(new LightVirtualFile("main.own"), getProject()));
        assertTrue("a file of the mappings of the plugin's debug adapter",
                descriptor.isDebuggableFile(new LightVirtualFile("main.plugin"), getProject()));
        assertFalse(descriptor.isDebuggableFile(new LightVirtualFile("main.other"), getProject()));
    }

    public void testWithoutOwnMappingsItsDebugAdapterDecidesWhichFilesItDebugs() {
        // As a plugin whose factory rejects a file which the mappings of its debug adapter match
        var pluginServer = new PluginDebugAdapterServer() {
            @Override
            protected @NotNull DebugAdapterDescriptorFactory createFactory() {
                return new DebugAdapterDescriptorFactory() {
                    @Override
                    public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
                        return !"generated.plugin".equals(file.getName()) && super.isDebuggableFile(file, project);
                    }
                };
            }
        };
        register(pluginServer);
        var configuration = create(PLUGIN_SERVER_ID);

        assertTrue(configuration.isDebuggableFile(new LightVirtualFile("main.plugin"), getProject()));
        assertFalse("the factory of the debug adapter rejects it",
                configuration.isDebuggableFile(new LightVirtualFile("generated.plugin"), getProject()));

        // Its own mappings decide it themselves
        configuration.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.plugin"))));
        assertTrue(configuration.isDebuggableFile(new LightVirtualFile("generated.plugin"), getProject()));
        // And without a debug adapter, nothing does
        var withoutDebugAdapter = create("");
        assertFalse(withoutDebugAdapter.isDebuggableFile(new LightVirtualFile("main.plugin"), getProject()));
    }

    public void testTheEnvironmentComesThroughTheGetterWhichAPluginOverrides() throws Exception {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull(type);
        var configuration = new DAPRunConfiguration(getProject(), type.getConfigurationFactories()[0], "Plugin") {
            @Override
            public @NotNull EnvironmentVariablesData getEnvData() {
                return EnvironmentVariablesData.create(Map.of("PATH", "/plugin/toolchain"), true);
            }
        };
        configuration.setServerId(SERVER_ID);
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var descriptor = new DefaultDebugAdapterDescriptor(configuration.getOptions(), environment, server) {
            EnvironmentVariablesData envData() {
                return getEnvData();
            }
        };

        assertEquals(EnvironmentVariablesData.create(Map.of("PATH", "/plugin/toolchain"), true), descriptor.envData());
    }

    public void testTheCheckAcceptsDapParametersWhichTheOptionsOfAPluginGive() throws Exception {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull(type);
        var factory = new ConfigurationFactory(type) {
            @Override
            public @NotNull String getId() {
                return "DAPPluginOptionsTest";
            }

            @Override
            public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
                return new DAPRunConfiguration(project, this, "Plugin");
            }

            @Override
            public @NotNull Class<? extends BaseState> getOptionsClass() {
                return PluginOptions.class;
            }
        };
        var configuration = (DAPRunConfiguration) factory.createTemplateConfiguration(getProject());
        configuration.setServerId(SERVER_ID);
        // An id which the debug adapter doesn't have, with DAP parameters which the options of the plugin give
        configuration.setLaunchConfigurationId("plugin_launch");

        configuration.checkConfiguration();

        assertEquals("{\"plugin\": true}", configuration.getOptions().getDapParameters());
    }

    public void testTheCheckAcceptsDapParametersWhichTheOptionsOfAPluginGiveForTheDebugMode() throws Exception {
        var configuration = createWithOptions(PluginDapParametersOptions.class);
        configuration.setServerId(SERVER_ID);
        // An id which the debug adapter doesn't have, with DAP parameters which the options of the plugin give for
        // the debug mode, as the run reads them
        configuration.setLaunchConfigurationId("plugin_launch");

        configuration.checkConfiguration();

        assertEquals("what the run sends", Map.of("plugin", true),
                LaunchUtils.getDapParameters(configuration.getOptions()));
    }

    public void testTheCheckAndTheRunUseTheCommandWhichTheOptionsOfAPluginGive() throws Exception {
        // Without a debug adapter and without a command of its own, as the options of the plugin give it
        var configuration = createWithOptions(PluginCommandOptions.class);

        configuration.checkConfiguration();

        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var state = (DAPCommandLineState) environment.getState();
        assertNotNull(state);
        assertEquals(PluginCommandOptions.COMMAND, state.getStartCommand());
        var descriptor = new DefaultDebugAdapterDescriptor(configuration.getOptions(), environment, "Plugin") {
            GeneralCommandLine commandLine() throws ExecutionException {
                return createStartServerCommandLine(configuration.getOptions());
            }
        };
        var commandLine = descriptor.commandLine();
        assertNotNull(commandLine);
        assertEquals(List.of("--stdio"), commandLine.getParametersList().getList());
        assertTrue(commandLine.getExePath(), commandLine.getExePath().endsWith("plugin-dap-server"));

        // Nor is a user-defined debug adapter without a command a warning then
        var withoutCommand = new UserDefinedDebugAdapterServerDefinition("dap-run-configuration-no-command-test",
                "No command", "", List.of(), List.of());
        register(withoutCommand);
        configuration.setServerId(withoutCommand.getId());
        configuration.checkConfiguration();
    }

    /**
     * Creates a DAP run configuration whose options are of the given class, as the factory of a plugin gives them.
     */
    private @NotNull DAPRunConfiguration createWithOptions(
            @NotNull Class<? extends DAPRunConfigurationOptions> options) {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull(type);
        var factory = new ConfigurationFactory(type) {
            @Override
            public @NotNull String getId() {
                return "DAPPluginOptionsTest";
            }

            @Override
            public @NotNull RunConfiguration createTemplateConfiguration(@NotNull Project project) {
                return new DAPRunConfiguration(project, this, "Plugin");
            }

            @Override
            public @NotNull Class<? extends BaseState> getOptionsClass() {
                return options;
            }
        };
        return (DAPRunConfiguration) factory.createTemplateConfiguration(getProject());
    }

    /**
     * Options of a plugin, which give the DAP parameters of a launch themselves.
     */
    public static class PluginOptions extends DAPRunConfigurationOptions {
        @Override
        public String getLaunchConfiguration() {
            return "{\"plugin\": true}";
        }
    }

    /**
     * Options of a plugin, which give the DAP parameters of the debug mode themselves.
     */
    public static class PluginDapParametersOptions extends DAPRunConfigurationOptions {
        @Override
        public String getDapParameters() {
            return "{\"plugin\": true}";
        }
    }

    /**
     * Options of a plugin, which give the command of the debug adapter themselves, through the getter which LSP4IJ
     * before 0.31.0 read: an override of the deprecated getter, on purpose.
     */
    public static class PluginCommandOptions extends DAPRunConfigurationOptions {

        static final String COMMAND = "plugin-dap-server --stdio";

        @Override
        public String getCommand() {
            return COMMAND;
        }
    }

    // A run configuration of a shared file in another IDE, where its user-defined debug adapter has another id (#2587)

    public void testReferringToADebugAdapterStoresItsTemplateWhichIsNoOwnValue() throws Exception {
        server.setTemplateId("vscode-js-debug");
        var configuration = create(null);

        // As a run configuration created from a file
        configuration.referTo(server);

        var options = configuration.getOptions();
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("vscode-js-debug", options.getServerTemplateId());
        assertEquals("Refers test", options.getLastKnownServerName());
        assertEmpty(configuration.getOwnDebugAdapterFields());
        String stored = serialize(configuration);
        assertTrue(stored, stored.contains("<option name=\"serverTemplateId\" value=\"vscode-js-debug\" />"));
        var read = create(null);
        read.readExternal(JDOMUtil.load(stored));
        assertEquals("vscode-js-debug", read.getOptions().getServerTemplateId());

        // One without a template, as the debug adapter of a plugin, stores none
        configuration.referTo(new PluginDebugAdapterServer());
        assertNull(options.getServerTemplateId());
        assertFalse(serialize(configuration).contains("serverTemplateId"));
    }

    public void testTheDebugAdapterOfItsIdIsUsedWhateverOthersMatch() {
        server.setTemplateId("vscode-js-debug");
        register(userDefined(FIRST_ID, "Refers test", "vscode-js-debug"));
        var configuration = create(SERVER_ID);
        configuration.getOptions().rememberDebugAdapter(server);

        var resolution = configuration.getOptions().resolveDebugAdapter();

        assertSame(server, resolution.server());
        assertEmpty(resolution.candidates());
    }

    public void testInAnotherIdeTheOnlyDebugAdapterOfItsTemplateIsUsed() throws Exception {
        var local = userDefined(FIRST_ID, "My JS Debug", "vscode-js-debug");
        local.setCommandLine("node my-js-debug.js ${port}");
        register(local);
        var configuration = sharedByAnotherIde("vscode-js-debug", "VSCode JS Debug");
        String stored = serialize(configuration);

        var options = configuration.getOptions();
        assertSame(local, options.getDebugAdapterServer());
        assertEquals("its settings", "node my-js-debug.js ${port}", options.resolveCommand());
        assertEquals("My JS Debug", options.resolveServerName());
        // The shared file keeps the id of the other IDE
        assertEquals(OTHER_IDE_ID, configuration.getServerId());
        assertEquals(stored, serialize(configuration));
        assertFalse(stored.contains(FIRST_ID));
    }

    public void testSeveralDebugAdaptersOfItsTemplateAreNoneUntilTheUserChoosesOne() throws Exception {
        var first = userDefined(FIRST_ID, "VSCode JS Debug", "vscode-js-debug");
        var second = userDefined(SECOND_ID, "VSCode JS Debug (Insiders)", "vscode-js-debug");
        register(second);
        register(first);
        // And one of its name, which the template comes before
        register(userDefined("3c4d5e6f-7a8b-4c3d-9e4f-5a6b7c8d9e0f", "VSCode JS Debug", null));
        var configuration = sharedByAnotherIde("vscode-js-debug", "VSCode JS Debug");
        String stored = serialize(configuration);
        var options = configuration.getOptions();

        assertNull("never one of them silently", options.getDebugAdapterServer());
        var resolution = options.resolveDebugAdapter();
        assertTrue(resolution.isAmbiguous());
        assertEquals("in the order of their names", List.of(first, second), resolution.candidates());

        // As the fix of the check, or the editor, keeps the choice of the user
        ServerReferenceChoices.getInstance(getProject()).choose(ServerReferenceChoices.Kind.DEBUG_ADAPTER,
                OTHER_IDE_ID, SECOND_ID);

        assertSame(second, options.getDebugAdapterServer());
        assertEquals("the other candidates stay known", List.of(first, second),
                options.resolveDebugAdapter().candidates());
        // In the workspace of the project, and not in the shared file
        assertEquals(stored, serialize(configuration));
        String workspace = JDOMUtil.write(XmlSerializer.serialize(
                ServerReferenceChoices.getInstance(getProject()).getState()));
        assertTrue(workspace, workspace.contains(OTHER_IDE_ID) && workspace.contains(SECOND_ID));
    }

    public void testWithoutADebugAdapterOfItsTemplateTheOnlyOneOfItsNameIsUsed() {
        var local = userDefined(FIRST_ID, "VSCode JS Debug", null);
        register(local);
        // Created from a template which none of this IDE was created from, or from none
        var fromTemplate = sharedByAnotherIde("vscode-js-debug", "VSCode JS Debug");
        var withoutTemplate = sharedByAnotherIde(null, " VSCode JS Debug ");

        assertSame(local, fromTemplate.getOptions().getDebugAdapterServer());
        assertSame(local, withoutTemplate.getOptions().getDebugAdapterServer());

        // Two of its name: none
        var second = userDefined(SECOND_ID, "VSCode JS Debug", null);
        register(second);
        var resolution = withoutTemplate.getOptions().resolveDebugAdapter();
        assertNull(resolution.server());
        assertEquals(List.of(local, second), resolution.candidates());
    }

    public void testTheNameWhichAnOlderLsp4ijCopiedFindsItToo() {
        var local = userDefined(FIRST_ID, "VSCode JS Debug", null);
        register(local);
        var configuration = create(OTHER_IDE_ID);
        // As an LSP4IJ before 0.31.0 copied the name of the debug adapter
        configuration.setServerName("VSCode JS Debug");

        assertSame(local, configuration.getOptions().getDebugAdapterServer());
    }

    public void testNoUserDefinedDebugAdapterStandsInForOneOfAPlugin() {
        register(userDefined(FIRST_ID, "Plugin debug adapter", null));
        var configuration = create("com.example.plugin.notInstalled");
        configuration.getOptions().setLastKnownServerName("Plugin debug adapter");

        assertNull(configuration.getOptions().getDebugAdapterServer());
        assertFalse(configuration.getOptions().resolveDebugAdapter().isAmbiguous());
    }

    public void testWithoutATemplateOrANameNothingStandsIn() {
        register(userDefined(FIRST_ID, "VSCode JS Debug", "vscode-js-debug"));
        var configuration = create(OTHER_IDE_ID);

        assertNull(configuration.getOptions().getDebugAdapterServer());
        assertEmpty(configuration.getOptions().resolveDebugAdapter().candidates());
    }

    /**
     * Returns a run configuration which another IDE stored in a shared file, which refers to a debug adapter of its
     * settings, with the given template and name.
     */
    private @NotNull DAPRunConfiguration sharedByAnotherIde(@Nullable String templateId, @NotNull String name) {
        var configuration = create(OTHER_IDE_ID);
        configuration.getOptions().setLastKnownServerName(name);
        configuration.getOptions().setServerTemplateId(templateId);
        configuration.setLaunchConfigurationId(LAUNCH.getId());
        return configuration;
    }

    private static @NotNull UserDefinedDebugAdapterServerDefinition userDefined(@NotNull String id,
                                                                                @NotNull String name,
                                                                                @Nullable String templateId) {
        var debugAdapter = new UserDefinedDebugAdapterServerDefinition(id, name, COMMAND, List.of(), List.of());
        debugAdapter.setTemplateId(templateId);
        debugAdapter.setLaunchConfigurations(List.of(LAUNCH, ATTACH));
        return debugAdapter;
    }

    private void register(@NotNull DebugAdapterServerDefinition serverDefinition) {
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(serverDefinition);
        servers.add(serverDefinition);
    }

    private @NotNull DAPRunConfiguration create(@Nullable String serverId) {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        var configuration = (DAPRunConfiguration) type.getConfigurationFactories()[0].createTemplateConfiguration(getProject());
        configuration.setServerId(serverId);
        return configuration;
    }

    /**
     * Returns the value of the stored option of the given name, an empty string for one without a value, or null if it
     * isn't stored.
     */
    private static @Nullable String option(@NotNull Element stored, @NotNull String name) {
        return stored.getChildren("option").stream()
                .filter(option -> name.equals(option.getAttributeValue("name")))
                .map(option -> Objects.requireNonNullElse(option.getAttributeValue("value"), ""))
                .findFirst()
                .orElse(null);
    }

    private static @NotNull String serialize(@NotNull DAPRunConfiguration configuration) {
        var element = new Element("configuration");
        configuration.writeExternal(element);
        return JDOMUtil.write(element);
    }

    private static @NotNull ServerMappingSettings fileNamePatterns(@NotNull String pattern) {
        return ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), null);
    }

    /**
     * A debug adapter of a plugin, which its extension point brings.
     */
    private static class PluginDebugAdapterServer extends DebugAdapterServerDefinition {

        PluginDebugAdapterServer() {
            super(PLUGIN_SERVER_ID, "Plugin debug adapter");
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            return new DebugAdapterDescriptorFactory() {
                @Override
                public @NotNull List<LaunchConfiguration> getLaunchConfigurations() {
                    return List.of(LAUNCH);
                }
            };
        }

        @Override
        protected List<ServerMapping> getServerMappings() {
            return ServerMappingSettings.toServerMappings(PLUGIN_SERVER_ID, List.of(fileNamePatterns("*.plugin")));
        }
    }
}
