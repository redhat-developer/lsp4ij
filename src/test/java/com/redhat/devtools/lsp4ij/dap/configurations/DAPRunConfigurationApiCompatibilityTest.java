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

import com.google.gson.JsonParser;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The API of the DAP run configuration which plugins of LSP4IJ 0.30 use keeps working now that a run configuration
 * refers to its debug adapter (#2556): the getters which are deprecated give the values of the debug adapter, what a
 * preset sets with the setters stays as an override, a subclass which overrides {@code copyTo} still copies, and a
 * subclass which overrides {@code readExternal} and {@code writeExternal} sees the same options. Its calls of the
 * deprecated API are on purpose: they are the API which these plugins call.
 */
public class DAPRunConfigurationApiCompatibilityTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "dap-run-configuration-api-test";
    private static final String COMMAND = "dap-server --port ${port}";
    private static final LaunchConfiguration LAUNCH = new LaunchConfiguration("launch", "Launch", """
            {"type": "api-test", "request": "launch", "program": "${file}"}""", DebugMode.LAUNCH);
    private static final LaunchConfiguration ATTACH = new LaunchConfiguration("attach", "Attach", """
            {"type": "api-test", "request": "attach", "port": 4711}""", DebugMode.ATTACH);

    private UserDefinedDebugAdapterServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "API test", COMMAND, List.of(),
                List.of(fileNamePatterns("*.api")));
        server.setUserEnvironmentVariables(Map.of("DAP_API_TEST", "1"));
        server.setDebugServerReadyPattern("listening on ${port}");
        server.setUrl("https://example.org/api-test");
        server.setInstallerConfiguration("{\"name\": \"API test\"}");
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH));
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

    public void testTheDeprecatedGettersGiveTheValuesOfTheDebugAdapter() {
        var configuration = new PresetRunConfiguration(getProject(), factory());
        configuration.setServerId(SERVER_ID);
        var options = configuration.getOptions();

        assertEquals(COMMAND, configuration.getCommand());
        assertEquals(COMMAND, options.getCommand());
        assertEquals(COMMAND, options.getCommandLine());
        assertEquals("API test", configuration.getServerName());
        assertEquals("API test", options.getServerName());
        assertEquals("https://example.org/api-test", configuration.getServerUrl());
        assertEquals("https://example.org/api-test", options.getServerUrl());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_API_TEST", "1"), true), configuration.getEnvData());
        assertEquals(DebugServerWaitStrategy.TRACE, configuration.getDebugServerWaitStrategy());
        assertEquals(DebugServerWaitStrategy.TRACE, options.getDebugServerWaitStrategy());
        assertEquals(0, configuration.getConnectTimeout());
        assertEquals(0, options.getConnectTimeout());
        assertEquals("listening on ${port}", configuration.getDebugServerReadyPattern());
        assertEquals("listening on ${port}", options.getDebugServerReadyPattern());
        assertEquals(List.of(fileNamePatterns("*.api")), configuration.getServerMappings());
        assertEquals(List.of(fileNamePatterns("*.api")), options.getServerMappings());
        assertEquals("{\"name\": \"API test\"}", configuration.getInstallerConfiguration());
        assertEquals("{\"name\": \"API test\"}", options.getInstallerConfiguration());
    }

    public void testWhatAPresetSetsStaysAsAnOverride() {
        // As the presets of vaderlang, spec-lang, mq and machine-toolchains fill a run configuration
        var configuration = new PresetRunConfiguration(getProject(), factory());
        configuration.setServerId(SERVER_ID);
        configuration.setServerName("Preset");
        configuration.setCommand("preset-dap-server");
        configuration.setDebugMode(DebugMode.LAUNCH);
        configuration.setLaunchConfigurationId(LAUNCH.getId());
        configuration.setLaunchConfiguration("{\"request\": \"launch\", \"preset\": true}");
        configuration.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.preset"))));
        configuration.setFile("main.preset");
        configuration.setWorkingDirectory("$PROJECT_DIR$");

        assertEquals("Preset", configuration.getServerName());
        assertEquals("preset-dap-server", configuration.getCommand());
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals(LAUNCH.getId(), configuration.getLaunchConfigurationId());
        assertEquals("{\"request\": \"launch\", \"preset\": true}", configuration.getLaunchConfiguration());
        assertEquals("{\"request\": \"launch\", \"preset\": true}", configuration.getOptions().getDapParameters());
        assertEquals(List.of(fileNamePatterns("*.preset")), configuration.getServerMappings());
        assertEquals("main.preset", configuration.getFile());
        assertEquals("$PROJECT_DIR$", configuration.getWorkingDirectory());
        // What it doesn't set comes from the debug adapter
        assertEquals("https://example.org/api-test", configuration.getServerUrl());
    }

    public void testASubclassWhichOverridesCopyToStillCopies() {
        // As the C/C++ plugin of Ant-ON copies its own settings after those of LSP4IJ
        var original = new PresetRunConfiguration(getProject(), factory());
        original.setServerId(SERVER_ID);
        original.setFile("main.preset");
        original.setCommand("preset-dap-server");
        original.setLaunchConfigurationId(LAUNCH.getId());
        original.compiler = "clang";
        var copy = new PresetRunConfiguration(getProject(), factory());

        original.copyTo(copy);

        assertEquals("clang", copy.compiler);
        assertEquals(SERVER_ID, copy.getServerId());
        assertEquals("main.preset", copy.getFile());
        assertEquals("preset-dap-server", copy.getCommand());
        assertEquals(LAUNCH.getId(), copy.getLaunchConfigurationId());
        assertEquals(LAUNCH.getContent(), copy.getLaunchConfiguration());
    }

    public void testASubclassWhichOverridesReadAndWriteExternalSeesTheSameOptions() throws Exception {
        // As the Localcord plugin stores its own settings next to those of LSP4IJ
        var original = new PresetRunConfiguration(getProject(), factory());
        original.setServerId(SERVER_ID);
        original.setCommand("preset-dap-server");
        original.setServerMappings(new ArrayList<>(List.of(fileNamePatterns("*.preset"))));
        original.setEnvData(EnvironmentVariablesData.create(Map.of("DAP_API_TEST", "preset"), true));
        original.compiler = "gcc";
        var element = new Element("configuration");
        original.writeExternal(element);

        var read = new PresetRunConfiguration(getProject(), factory());
        read.readExternal(element);

        assertEquals("gcc", read.compiler);
        assertEquals(SERVER_ID, read.getServerId());
        assertEquals("preset-dap-server", read.getCommand());
        assertEquals(List.of(fileNamePatterns("*.preset")), read.getServerMappings());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_API_TEST", "preset"), true), read.getEnvData());
        var written = new Element("configuration");
        read.writeExternal(written);
        assertEquals(JDOMUtil.write(element), JDOMUtil.write(written));
    }

    public void testTheDapParametersOfARunConfigurationWhichRefersToItsDebugAdapterAreJson() {
        // As the uwvm2-ros plugin reads them
        var configuration = new PresetRunConfiguration(getProject(), factory());
        configuration.setServerId(SERVER_ID);
        configuration.setLaunchConfigurationId(LAUNCH.getId());
        configuration.setAttachConfigurationId(ATTACH.getId());

        assertEquals(4711, JsonParser.parseString(configuration.getAttachConfiguration()).getAsJsonObject()
                .get("port").getAsInt());
        assertEquals("launch", JsonParser.parseString(configuration.getLaunchConfiguration()).getAsJsonObject()
                .get("request").getAsString());

        // and without a debug adapter, the default one
        configuration.setServerId("");
        configuration.setAttachConfigurationId("");
        assertEquals("attach", JsonParser.parseString(configuration.getAttachConfiguration()).getAsJsonObject()
                .get("request").getAsString());
    }

    private static @NotNull ServerMappingSettings fileNamePatterns(@NotNull String pattern) {
        return ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), null);
    }

    private static @NotNull ConfigurationFactory factory() {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        return type.getConfigurationFactories()[0];
    }

    /**
     * The run configuration of a plugin's preset, which adds a setting of its own to the generic DAP run
     * configuration.
     */
    private static class PresetRunConfiguration extends DAPRunConfiguration {

        private static final String COMPILER = "compiler";

        private String compiler;

        PresetRunConfiguration(@NotNull Project project, @NotNull ConfigurationFactory factory) {
            super(project, factory, "Preset");
        }

        @Override
        public void copyTo(@NotNull DAPRunConfiguration configuration) {
            super.copyTo(configuration);
            if (configuration instanceof PresetRunConfiguration preset) {
                preset.compiler = compiler;
            }
        }

        @Override
        public void writeExternal(@NotNull Element element) {
            super.writeExternal(element);
            if (compiler != null) {
                element.setAttribute(COMPILER, compiler);
            }
        }

        @Override
        public void readExternal(@NotNull Element element) throws InvalidDataException {
            super.readExternal(element);
            compiler = element.getAttributeValue(COMPILER);
        }
    }
}
