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

import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.DebugServerWaitStrategy;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugAdapterField;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions.DebugServerWait;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.io.InputStream;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * A DAP run configuration which LSP4IJ 0.30.3 stored, with its copy of the debug adapter, still loads, runs with the
 * values it stored, which are now its own values, and is stored again as it was (#2556), whether its debug adapter is
 * still in the settings or not. It stored the debug configurations of both debug modes: it keeps those of its debug
 * mode, which the run uses (#2559).
 */
public class DAPRunConfigurationStoredBy0303Test extends LightPlatformTestCase {

    private static final String FIXTURE = "/dap/run-configuration-0.30.3.xml";
    private static final String SERVER_ID = "5c1e2bd2-6f5e-4bb4-9e83-0b1e1d6d6a10";

    public void testARunConfigurationOf0303KeepsWhatItStored() throws Exception {
        assertKeepsWhatItStored(load());
    }

    public void testARunConfigurationOf0303KeepsWhatItStoredOverItsDebugAdapter() throws Exception {
        // Its debug adapter is still in the settings, and changed since: its copy wins until it is migrated
        var server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "VSCode JS Debug (changed)",
                "node changed.js ${port}", List.of(), List.of());
        server.setConnectTimeout(1000);
        server.setUrl("https://example.org/changed");
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);
        try {
            var configuration = load();
            assertSame(server, configuration.getOptions().getDebugAdapterServer());
            assertKeepsWhatItStored(configuration);
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(server);
        }
    }

    public void testARunConfigurationOf0303KeepsTheDebugConfigurationOfItsDebugMode() throws Exception {
        var configuration = load();

        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals("launch_js", configuration.getDebugConfigurationId());
        assertTrue(configuration.getDapParameters().contains("\"program\": \"${file}\""));
        assertTrue("it may store the debug configurations of both debug modes",
                configuration.getOptions().mayStoreBothDebugConfigurations());

        // Switched to Attach, as a plugin may do, it has the attach configuration which it stored
        configuration.setDebugMode(DebugMode.ATTACH);
        assertEquals("attach_js", configuration.getDebugConfigurationId());
        assertTrue(configuration.getDapParameters().contains("\"port\": 9229"));
    }

    public void testARunConfigurationOf0303IsStoredAgainAsItWas() throws Exception {
        assertStoredAgainAsItWas(fixture());
    }

    public void testAnEmptyIdOfADebugConfigurationIsStoredAgainAsItWas() throws Exception {
        // As an LSP4IJ before 0.31.0 wrote a blank id: its options stored it as none, which they wrote as an empty
        // value, as the default was an empty id
        Element stored = withLaunchConfigurationId(option -> option.setAttribute("value", ""));

        assertEquals("the first launch configuration", "", load(stored).getDebugConfigurationId());
        assertStoredAgainAsItWas(stored);
    }

    public void testAnIdOfADebugConfigurationWithoutAValueIsReadAsAnEmptyOne() throws Exception {
        // As no LSP4IJ wrote it, but a file edited by hand may have it: the options read it as none, which they write
        // with an empty value, as LSP4IJ 0.30 did
        Element stored = withLaunchConfigurationId(option -> option.removeAttribute("value"));

        var configuration = load(stored);

        assertEquals("the first launch configuration", "", configuration.getDebugConfigurationId());
        assertStoredAgainAsItWas(withLaunchConfigurationId(option -> option.setAttribute("value", "")), configuration);
    }

    /**
     * Returns the fixture, with its option {@code launchConfigurationId} changed by the given action.
     */
    private static @NotNull Element withLaunchConfigurationId(@NotNull Consumer<Element> change) throws Exception {
        Element stored = fixture();
        var option = stored.getChildren("option").stream()
                .filter(candidate -> "launchConfigurationId".equals(candidate.getAttributeValue("name")))
                .findFirst()
                .orElseThrow(() -> new AssertionError("The fixture has launchConfigurationId"));
        change.accept(option);
        return stored;
    }

    /**
     * Checks that the given stored run configuration is written again as it was stored, once it is read.
     */
    private void assertStoredAgainAsItWas(@NotNull Element stored) throws Exception {
        assertStoredAgainAsItWas(stored, load(stored));
    }

    /**
     * Checks that the given run configuration is written as the given stored one.
     */
    private static void assertStoredAgainAsItWas(@NotNull Element stored, @NotNull DAPRunConfiguration configuration) {
        var written = new Element("configuration");
        configuration.writeExternal(written);

        // What the run configuration itself reads and writes, without what RunManager adds to it
        Element expected = stored.clone();
        expected.getAttributes().clear();
        expected.removeChildren("method");
        assertEquals(JDOMUtil.write(expected), JDOMUtil.write(written));
    }

    private static void assertKeepsWhatItStored(@NotNull DAPRunConfiguration configuration) {
        var options = configuration.getOptions();
        assertEquals(EnumSet.allOf(DebugAdapterField.class), configuration.getOwnDebugAdapterFields());
        assertEquals(SERVER_ID, configuration.getServerId());
        assertEquals("node $USER_HOME$/.lsp4ij/dap/js-debug/src/dapDebugServer.js ${port} 127.0.0.1",
                options.resolveCommand());
        assertEquals(EnvironmentVariablesData.create(Map.of("NODE_OPTIONS", "--max-old-space-size=4096"), true),
                configuration.resolveEnvData());
        assertEquals(new DebugServerWait(DebugServerWaitStrategy.TRACE, 0, "Debug server listening at (.*):([0-9]+)"),
                options.resolveDebugServerWait());
        assertEquals(List.of(ServerMappingSettings.createLanguageMappingSettings("JavaScript", null),
                        ServerMappingSettings.createFileTypeMappingSettings("JavaScript", "javascript"),
                        ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.js", "*.mjs"), null)),
                options.resolveServerMappings());
        assertEquals("VSCode JS Debug", options.resolveServerName());
        assertEquals("https://github.com/microsoft/vscode-js-debug", options.resolveServerUrl());
        assertTrue(options.resolveInstallerConfiguration().contains("\"name\": \"VSCode JS Debug\""));
        assertEquals("$PROJECT_DIR$/src/index.js", configuration.getFile());
        assertEquals("$PROJECT_DIR$", configuration.getWorkingDirectory());
        assertEquals(DebugMode.LAUNCH, configuration.getDebugMode());
        assertEquals("launch_js", configuration.getLaunchConfigurationId());
        assertEquals("attach_js", configuration.getAttachConfigurationId());
        assertTrue(configuration.getLaunchConfiguration().contains("\"program\": \"${file}\""));
        assertTrue(configuration.getAttachConfiguration().contains("\"port\": 9229"));
        assertEquals("localhost", configuration.getAttachAddress());
        assertEquals("$port", configuration.getAttachPort());
        assertFalse(configuration.isAttachStartServer());
        assertEquals(ServerTrace.verbose, configuration.getServerTrace());
    }

    private @NotNull DAPRunConfiguration load() throws Exception {
        return load(fixture());
    }

    private @NotNull DAPRunConfiguration load(@NotNull Element stored) {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("The DAP run configuration type is registered", type);
        var configuration = (DAPRunConfiguration) type.getConfigurationFactories()[0]
                .createTemplateConfiguration(getProject());
        // A copy: reading it may change the element
        configuration.readExternal(stored.clone());
        return configuration;
    }

    private static @NotNull Element fixture() throws Exception {
        try (InputStream stream = DAPRunConfigurationStoredBy0303Test.class.getResourceAsStream(FIXTURE)) {
            assertNotNull("The fixture " + FIXTURE + " is on the class path", stream);
            return JDOMUtil.load(stream);
        }
    }
}
