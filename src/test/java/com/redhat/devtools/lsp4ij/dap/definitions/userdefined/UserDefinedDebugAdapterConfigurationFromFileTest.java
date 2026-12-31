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
package com.redhat.devtools.lsp4ij.dap.definitions.userdefined;

import com.intellij.execution.PsiLocation;
import com.intellij.execution.RunManager;
import com.intellij.execution.actions.ConfigurationContext;
import com.intellij.execution.actions.RunConfigurationProducer;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationProvider;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.dap.DAPIJUtils.getFilePath;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_ATTACH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATION_ARRAY;

/**
 * A DAP run configuration created from a file, as "Current File" or Debug in the editor's context menu creates it, refers
 * to what a run configuration created in the dialog refers to: the first launch configuration of its debug adapter, of
 * the Launch debug mode which it is created in, as its template gives it, and the default one only when it has none
 * (#2482). It stores the debug configuration of its debug mode only (#2559), and nothing but these references, and uses
 * the current settings of its debug adapter, as its installer, when it runs (#2556). Switched to Attach, it uses the
 * first attach configuration, or the default one.
 */
public class UserDefinedDebugAdapterConfigurationFromFileTest extends HeavyPlatformTestCase {

    private static final String SERVER_ID = "dap-configuration-from-file-test";
    // The files of the debug adapter of the tests
    private static final String FILE_EXTENSION = "dapfromfile";

    // As the launch configurations of the vscode-js-debug template
    private static final LaunchConfiguration LAUNCH = new LaunchConfiguration("launch_js", "Launch JavaScript file", """
            {
              "type": "pwa-node",
              "name": "Launch JavaScript file",
              "request": "launch",
              "program": "${file}"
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

    private static final String INSTALLER = """
            {
              "name": "Configuration from file test",
              "check": {
                "exec": {
                  "name": "Check the debug adapter",
                  "command": "node --version"
                }
              }
            }""";

    private UserDefinedDebugAdapterServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The directory of the project, which isn't on disk until it is created
        getOrCreateProjectBaseDir();
        server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Configuration from file test", "node server.js",
                List.of(),
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*." + FILE_EXTENSION), null)));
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

    public void testAConfigurationCreatedFromAFileHasTheFirstLaunchConfigurationOfItsDebugAdapter() throws Exception {
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH, OTHER_LAUNCH));

        var configuration = createFromFile();

        // not the default, whose "type": "undefined" no debug adapter knows
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals(LAUNCH.getContent(), configuration.getDapParameters());
        assertEquals(LAUNCH.getId(), configuration.getDebugConfigurationId());
        // Switched to Attach, the first attach configuration
        configuration.setDebugMode(DebugMode.ATTACH);
        assertEquals("", configuration.getDebugConfigurationId());
        assertEquals(ATTACH.getContent(), configuration.getDapParameters());
    }

    public void testAConfigurationOfADebugAdapterWhichALaunchCannotStartAttaches() throws Exception {
        // As the debug adapter of the Godot editor, which runs already (#3021)
        server.setCommandLine("");
        server.setLaunchConfigurations(List.of(ATTACH));

        var configuration = createFromFile();

        assertEquals(DebugMode.ATTACH, configuration.getDebugMode());
        assertEquals(ATTACH.getId(), configuration.getDebugConfigurationId());
        assertEquals(ATTACH.getContent(), configuration.getDapParameters());
    }

    public void testAConfigurationOfADebugAdapterWithACommandLaunches() throws Exception {
        server.setLaunchConfigurations(List.of(ATTACH));

        assertEquals(DebugMode.LAUNCH, createFromFile().getDebugMode());
    }

    public void testTheFactoryOfADebugAdapterGivesItsLaunchConfigurations() {
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH));

        assertEquals(List.of(LAUNCH, ATTACH), server.getFactory().getLaunchConfigurations());
    }

    public void testADebugAdapterWithoutLaunchConfigurationsGivesTheDefaults() throws Exception {
        for (List<LaunchConfiguration> none : Arrays.asList(null, List.<LaunchConfiguration>of())) {
            server.setLaunchConfigurations(none);

            var configuration = createFromFile();

            assertEquals(DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0].getContent(), configuration.getDapParameters());
            configuration.setDebugMode(DebugMode.ATTACH);
            assertEquals(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(), configuration.getDapParameters());
        }
    }

    public void testADebugAdapterWhichOnlyLaunchesGivesTheDefaultAttachConfiguration() throws Exception {
        server.setLaunchConfigurations(List.of(LAUNCH));

        var configuration = createFromFile();

        assertEquals(LAUNCH.getContent(), configuration.getDapParameters());
        configuration.setDebugMode(DebugMode.ATTACH);
        assertEquals(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(), configuration.getDapParameters());
    }

    public void testAConfigurationCreatedFromAFileStoresNothingButItsReferences() throws Exception {
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH));
        server.setInstallerConfiguration(INSTALLER);
        server.setUserEnvironmentVariables(Map.of("DAP_FROM_FILE_TEST", "1"));
        server.setConnectTimeout(2000);
        server.setAttachAddress("localhost");
        server.setAttachPort("9229");

        var configuration = createFromFile();

        var stored = new Element("configuration");
        configuration.writeExternal(stored);
        Set<String> options = stored.getChildren("option").stream()
                .map(option -> option.getAttributeValue("name"))
                .collect(Collectors.toSet());
        // The name of the debug adapter names it if it is removed later, and isn't an own value of its name. The debug
        // configuration of its debug mode only (#2559)
        assertEquals(Set.of("referenceFormat", "serverId", "lastKnownServerName", "file", "launchConfigurationId"),
                options);
        var envs = stored.getChild("envs");
        assertTrue("no environment variables", envs == null || envs.getChildren().isEmpty());
        assertEmpty(configuration.getOwnDebugAdapterFields());
    }

    public void testAConfigurationCreatedFromAFileStoresTheTemplateOfItsDebugAdapter() throws Exception {
        server.setTemplateId("vscode-js-debug");

        var configuration = createFromFile();

        var stored = new Element("configuration");
        configuration.writeExternal(stored);
        // Which finds the debug adapter in another IDE, where its id differs, as a shared file does (#2587)
        assertEquals("vscode-js-debug", stored.getChildren("option").stream()
                .filter(option -> "serverTemplateId".equals(option.getAttributeValue("name")))
                .map(option -> option.getAttributeValue("value"))
                .findFirst()
                .orElse(null));
        assertEmpty(configuration.getOwnDebugAdapterFields());
    }

    public void testAConfigurationCreatedFromAFileUsesTheCurrentSettingsOfItsDebugAdapter() throws Exception {
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH));
        var configuration = createFromFile();

        // The debug adapter changes after the run configuration was created, as in its settings or by its installer
        server.setCommandLine("node changed-server.js");
        server.setInstallerConfiguration(INSTALLER);
        server.setUserEnvironmentVariables(Map.of("DAP_FROM_FILE_TEST", "1"));
        server.setConnectTimeout(2000);
        server.setAttachAddress("localhost");
        server.setAttachPort("9229");
        var state = state(configuration);

        assertEquals("node changed-server.js", state.getStartCommand());
        assertEquals(INSTALLER, state.getInstallerConfiguration());
        assertEquals("Configuration from file test", state.getServerName());
        assertEquals(Integer.valueOf(2000), state.getServerReadyConfig(DebugMode.LAUNCH).getConnectTimeout());
        assertEquals(EnvironmentVariablesData.create(Map.of("DAP_FROM_FILE_TEST", "1"), true),
                configuration.resolveEnvData());
        assertEquals("localhost", configuration.getAttachAddress());
        assertEquals("9229", configuration.getAttachPort());
        configuration.setDebugMode(DebugMode.ATTACH);
        assertEquals(ATTACH.getContent(), configuration.getDapParameters());
    }

    public void testAConfigurationCreatedFromAFileTakesWhetherAnAttachStartsTheDebugAdapter() throws Exception {
        server.setAttachStartServer(true);

        var configuration = createFromFile();

        // A setting of the run configuration, until the debug adapter has a transport (#2563)
        assertTrue(configuration.isAttachStartServer());
        server.setAttachStartServer(false);
        assertTrue(configuration.isAttachStartServer());
    }

    public void testDebugFromAFileCopiesTheSavedRunConfigurationOfThatFile() throws Exception {
        // Saved for two files, without mappings of their own: those of their debug adapter match both files
        var first = createFile("first." + FILE_EXTENSION);
        var second = createFile("second." + FILE_EXTENSION);
        save("first", first, "{\"request\": \"launch\", \"name\": \"first\"}");
        save("second", second, "{\"request\": \"launch\", \"name\": \"second\"}");
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject())
                .createConfiguration("test", factory()).getConfiguration();

        assertTrue(DebugAdapterManager.getInstance().prepareConfiguration(configuration, second, getProject()));

        assertEquals(getFilePath(second), configuration.getFile());
        assertEquals("its own DAP parameters", "{\"request\": \"launch\", \"name\": \"second\"}",
                configuration.getDapParameters());
    }

    public void testDebugInTheEditorReusesASavedRunConfigurationOfTheSameFileOnly() throws Exception {
        var first = createFile("first." + FILE_EXTENSION);
        var second = createFile("second." + FILE_EXTENSION);
        var saved = save("first", first, "{\"request\": \"launch\", \"name\": \"first\"}");
        var producer = RunConfigurationProducer.getInstance(DAPRunConfigurationProvider.class);

        assertTrue(producer.isConfigurationFromContext(saved, context(first)));
        assertFalse("it debugs the file which it stores, which the mappings of its debug adapter don't change",
                producer.isConfigurationFromContext(saved, context(second)));

        // Without a file, it debugs the file of the selected editor
        saved.setFile("");
        assertTrue(producer.isConfigurationFromContext(saved, context(second)));
    }

    public void testDebugInTheEditorReusesASavedRunConfigurationOfTheSameFileWrittenOtherwise() throws Exception {
        var file = createFile("first." + FILE_EXTENSION);
        var saved = save("first", file, "{\"request\": \"launch\", \"name\": \"first\"}");
        // The same file, with a "." in its path
        var path = Path.of(getFilePath(file));
        saved.setFile(path.getParent().resolve(".").resolve(path.getFileName()).toString());
        var producer = RunConfigurationProducer.getInstance(DAPRunConfigurationProvider.class);

        assertTrue(producer.isConfigurationFromContext(saved, context(file)));
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject())
                .createConfiguration("test", factory()).getConfiguration();
        assertTrue(DebugAdapterManager.getInstance().prepareConfiguration(configuration, file, getProject()));
        assertEquals("its own DAP parameters", "{\"request\": \"launch\", \"name\": \"first\"}",
                configuration.getDapParameters());
    }

    private @NotNull VirtualFile createFile(@NotNull String name) throws Exception {
        VirtualFile directory = ProjectUtil.guessProjectDir(getProject());
        assertNotNull("The project has a directory", directory);
        VirtualFile file = directory.findChild(name);
        return file != null ? file : createChildData(directory, name);
    }

    /**
     * Saves a DAP run configuration of the debug adapter of the tests for the given file, with its own DAP parameters,
     * as Debug from a file creates one which is then saved and edited.
     */
    private @NotNull DAPRunConfiguration save(@NotNull String name,
                                              @NotNull VirtualFile file,
                                              @NotNull String launchConfiguration) {
        var runManager = RunManager.getInstance(getProject());
        var settings = runManager.createConfiguration(name, factory());
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(SERVER_ID);
        configuration.setFile(getFilePath(file));
        configuration.setDapParameters(launchConfiguration);
        runManager.addConfiguration(settings);
        return configuration;
    }

    private @NotNull ConfigurationContext context(@NotNull VirtualFile file) {
        var psiFile = PsiManager.getInstance(getProject()).findFile(file);
        assertNotNull(psiFile);
        return ConfigurationContext.createEmptyContextForLocation(new PsiLocation<>(psiFile));
    }

    private static @NotNull ConfigurationFactory factory() {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        return type.getConfigurationFactories()[0];
    }

    private @NotNull DAPCommandLineState state(@NotNull DAPRunConfiguration configuration) throws Exception {
        var environment = ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(),
                configuration).build();
        return (DAPCommandLineState) environment.getState();
    }

    /**
     * Creates a DAP run configuration from a file of the debug adapter of the tests, as the run configuration producer
     * does: from the template, then prepared for the file.
     */
    private @NotNull DAPRunConfiguration createFromFile() throws Exception {
        VirtualFile directory = ProjectUtil.guessProjectDir(getProject());
        assertNotNull("The project has a directory", directory);
        VirtualFile file = directory.findChild("index." + FILE_EXTENSION);
        if (file == null) {
            file = createChildData(directory, "index." + FILE_EXTENSION);
        }
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject())
                .createConfiguration("test", type.getConfigurationFactories()[0]).getConfiguration();
        assertTrue("The debug adapter of the tests debugs " + file.getName(),
                DebugAdapterManager.getInstance().prepareConfiguration(configuration, file, getProject()));
        assertEquals(SERVER_ID, configuration.getServerId());
        return configuration;
    }
}
