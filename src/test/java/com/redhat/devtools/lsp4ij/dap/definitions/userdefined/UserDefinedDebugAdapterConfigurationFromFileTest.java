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

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_ATTACH_CONFIGURATION_ARRAY;
import static com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory.DEFAULT_LAUNCH_CONFIGURATION_ARRAY;

/**
 * A DAP run configuration created from a file, as "Current File" or Debug in the editor's context menu creates it, gets
 * what a run configuration created in the dialog gets from its debug adapter: the first launch and attach configurations
 * of the debug adapter, as its template gives them, and the defaults only for a mode it has none for, and its installer
 * (#2482).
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

    public void testAConfigurationCreatedFromAFileHasTheFirstLaunchAndAttachConfigurationsOfItsDebugAdapter() throws Exception {
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH, OTHER_LAUNCH));

        var configuration = createFromFile();

        // not the default, whose "type": "undefined" no debug adapter knows
        assertEquals(LAUNCH.getContent(), configuration.getLaunchConfiguration());
        assertEquals(LAUNCH.getId(), configuration.getLaunchConfigurationId());
        assertEquals(ATTACH.getContent(), configuration.getAttachConfiguration());
        assertEquals(ATTACH.getId(), configuration.getAttachConfigurationId());
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
    }

    public void testTheFactoryOfADebugAdapterGivesItsLaunchConfigurations() {
        server.setLaunchConfigurations(List.of(LAUNCH, ATTACH));

        assertEquals(List.of(LAUNCH, ATTACH), server.getFactory().getLaunchConfigurations());
    }

    public void testADebugAdapterWithoutLaunchConfigurationsGivesTheDefaults() throws Exception {
        for (List<LaunchConfiguration> none : Arrays.asList(null, List.<LaunchConfiguration>of())) {
            server.setLaunchConfigurations(none);

            var configuration = createFromFile();

            assertEquals(DEFAULT_LAUNCH_CONFIGURATION_ARRAY[0].getContent(), configuration.getLaunchConfiguration());
            assertEquals(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(), configuration.getAttachConfiguration());
        }
    }

    public void testADebugAdapterWhichOnlyLaunchesGivesTheDefaultAttachConfiguration() throws Exception {
        server.setLaunchConfigurations(List.of(LAUNCH));

        var configuration = createFromFile();

        assertEquals(LAUNCH.getContent(), configuration.getLaunchConfiguration());
        assertEquals(DEFAULT_ATTACH_CONFIGURATION_ARRAY[0].getContent(), configuration.getAttachConfiguration());
    }

    public void testAConfigurationCreatedFromAFileHasTheInstallerOfItsDebugAdapter() throws Exception {
        server.setInstallerConfiguration(INSTALLER);

        var configuration = createFromFile();

        assertEquals(INSTALLER, configuration.getInstallerConfiguration());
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
