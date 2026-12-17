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

import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.ItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Tests the transport of a user-defined debug adapter in its settings (#2563): it persists with the names which the
 * settings of a language server give it, a debug adapter stored before it had one gets the one which its command and
 * its ready pattern gave it, as it loads, which is stored from then on, and the debug adapter made from the settings,
 * and the one which an update of the settings page changes, have it.
 */
public class DebugAdapterTransportSettingsTest extends LightPlatformTestCase {

    private static final UserDefinedTransport FIXED =
            new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4711);
    private static final String DELVE_PATTERN = "DAP server listening at: ${address}:${port}";
    private static final String SERVER_ID = "dap-transport-settings-test";

    public void testASocketPersists() {
        var settings = settings("node server.js ${port}");
        settings.setTransport(FIXED);

        var xml = JDOMUtil.write(XmlSerializer.serialize(settings));
        var loaded = XmlSerializer.deserialize(XmlSerializer.serialize(settings), ItemSettings.class);

        assertEquals(FIXED, loaded.getTransport());
        assertSame(UserDefinedTransport.Mode.START_AND_CONNECT, loaded.getTransportMode());
        assertEquals(4711, loaded.getSocketPort());
        assertTrue(xml, xml.contains("transportMode"));
        assertTrue(xml, xml.contains("socketPort"));
        assertFalse("the transport is no property of its own: " + xml, xml.contains("name=\"transport\""));
    }

    public void testTheStandardInputAndOutputIsStoredAsAMode() {
        // Stored, unlike the default of a language server, so that it isn't inferred again
        var settings = settings("node server.js ${port}");
        settings.setTransport(UserDefinedTransport.STDIO);

        var loaded = XmlSerializer.deserialize(XmlSerializer.serialize(settings), ItemSettings.class);

        assertSame(UserDefinedTransport.Mode.STDIO, loaded.getTransportMode());
        assertSame(UserDefinedTransport.STDIO, loaded.getTransport());
    }

    public void testASocketOfAnyModeIsOneWhichLsp4ijConnectsTo() {
        var settings = settings("dap-server");
        settings.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, "127.0.0.1", 4711));

        assertEquals("a debug adapter has no host, and LSP4IJ starts it and connects to it", FIXED,
                settings.getTransport());
    }

    public void testADebugAdapterStoredWithACommandWhichTakesThePortGetsASocketOnAnAutoPortAsItLoads() {
        var loaded = load(storedBefore2563("node server.js ${port} 127.0.0.1", 0, "Debug server listening at "));

        assertSame(UserDefinedTransport.Mode.START_AND_CONNECT, loaded.getTransportMode());
        assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, loaded.getTransport());
    }

    public void testADebugAdapterStoredWithAReadyPatternWhichFindsThePortGetsASocketOnAnAutoPortAsItLoads() {
        // As Go Delve, which prints the port it listens on
        var loaded = load(storedBefore2563("dlv dap", 0, DELVE_PATTERN));

        assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, loaded.getTransport());
    }

    public void testADebugAdapterStoredWithAReadyPatternWhichIsNotWaitedForTalksOverItsStandardInputAndOutput() {
        // The connect timeout is used instead of the pattern, whose port was never read
        var loaded = load(storedBefore2563("dlv dap", 2000, DELVE_PATTERN));

        assertSame(UserDefinedTransport.Mode.STDIO, loaded.getTransportMode());
    }

    public void testADebugAdapterStoredWithoutAPortTalksOverItsStandardInputAndOutputAsItLoads() {
        var loaded = load(storedBefore2563("python -m debugpy.adapter", 0, "Debug server listening at "));

        assertSame(UserDefinedTransport.Mode.STDIO, loaded.getTransportMode());
        assertSame(UserDefinedTransport.STDIO, loaded.getTransport());
    }

    public void testTheInferredTransportIsStoredAtTheNextSave() {
        var service = new UserDefinedDebugAdapterServerSettings();
        var state = service.getState();
        assertNotNull(state);
        state.myState.put(SERVER_ID, storedBefore2563("node server.js ${port}", 0, null));
        var before = JDOMUtil.write(XmlSerializer.serialize(state));
        assertFalse("an LSP4IJ before #2563 stored no transport: " + before,
                before.contains("<option name=\"transportMode\" value="));

        var loading = new UserDefinedDebugAdapterServerSettings();
        loading.loadState(state);

        var saved = JDOMUtil.write(XmlSerializer.serialize(loading.getState()));
        assertTrue(saved, saved.contains("<option name=\"transportMode\" value=\"START_AND_CONNECT\" />"));
    }

    public void testAStoredTransportIsKeptAsItLoads() {
        // The standard input and output, chosen for a command which still takes ${port}, isn't inferred again
        var settings = storedBefore2563("sh -c 'echo ${port}; dap-server'", 0, null);
        settings.setTransport(UserDefinedTransport.STDIO);

        assertSame(UserDefinedTransport.STDIO, load(settings).getTransport());
    }

    public void testTheDebugAdapterMadeFromTheSettingsHasTheirTransport() {
        var settings = settings("node server.js ${port}");
        settings.setTransport(FIXED);

        var definition = DebugAdapterManager.createUserDefinedServerDefinition(settings);

        assertEquals(FIXED, definition.getTransport());
    }

    public void testADebugAdapterCreatedWithoutATransportFollowsItsCommandAndIsStoredWithIt() {
        // As one created in code, as by the migration of the run configurations, which sets no transport
        var definition = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Transport test", "dap-server",
                List.of(), List.of());
        assertSame(UserDefinedTransport.STDIO, definition.getTransport());
        definition.setCommandLine("dap-server --port ${port}");
        assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, definition.getTransport());

        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(definition);
        try {
            var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(SERVER_ID);
            assertNotNull(stored);
            assertSame(UserDefinedTransport.Mode.START_AND_CONNECT, stored.getTransportMode());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(definition);
        }
    }

    public void testAnUpdateOfTheSettingsPageSavesItsTransportAndReportsTheChange() {
        var definition = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Transport test",
                "dap-server --port ${port}", List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(definition);
        try {
            var event = DebugAdapterManager.getInstance().updateServerDefinition(request(definition, FIXED), false);

            assertNotNull(event);
            assertTrue(event.transportChanged);
            assertFalse(event.commandChanged);
            assertEquals(FIXED, definition.getTransport());
            assertEquals(FIXED, UserDefinedDebugAdapterServerSettings.getInstance().getSettings(SERVER_ID).getTransport());

            // A request without a transport keeps it
            assertNull("nothing changed", DebugAdapterManager.getInstance().updateServerDefinition(
                    request(definition, null), false));
            assertEquals(FIXED, definition.getTransport());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(definition);
        }
    }

    public void testAnInstallerWhichSetsACommandThatTakesThePortSwitchesTheStandardInputAndOutputToASocket() {
        var definition = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Transport test", "", List.of(),
                List.of());
        definition.setTransport(UserDefinedTransport.STDIO);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(definition);
        List<DebugAdapterServerListener.ChangedEvent> events = new ArrayList<>();
        var listener = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
                events.add(event);
            }
        };
        DebugAdapterManager.getInstance().addDebugAdapterServerListener(listener);
        try {
            new UICommandLineUpdater(definition).setCommandLine("node dapDebugServer.js ${port} 127.0.0.1");

            assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, definition.getTransport());
            assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO,
                    UserDefinedDebugAdapterServerSettings.getInstance().getSettings(SERVER_ID).getTransport());
            assertEquals(1, events.size());
            assertTrue(events.get(0).commandChanged);
            assertTrue("the settings page shows the new transport", events.get(0).transportChanged);

            // A socket, as one on a fixed port, is kept, as is the standard input and output for a command without
            // the port
            definition.setTransport(FIXED);
            new UICommandLineUpdater(definition).setCommandLine("node dapDebugServer.js ${port}");
            assertEquals(FIXED, definition.getTransport());
            assertFalse(events.get(1).transportChanged);
            definition.setTransport(UserDefinedTransport.STDIO);
            new UICommandLineUpdater(definition).setCommandLine("python -m debugpy.adapter");
            assertSame(UserDefinedTransport.STDIO, definition.getTransport());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServerListener(listener);
            DebugAdapterManager.getInstance().removeDebugAdapterServer(definition);
        }
    }

    public void testAnUpdateFromBeforeTheTransportWithACommandThatTakesThePortSwitchesToASocket() {
        var definition = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Transport test", "x --stdio",
                List.of(), List.of());
        definition.setTransport(UserDefinedTransport.STDIO);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(definition);
        try {
            // The constructor without a transport, as a plugin built against an older LSP4IJ calls it
            DebugAdapterManager.getInstance().updateServerDefinition(new DebugAdapterManager.UpdateDebugAdapterServerRequest(
                    definition, definition.getDisplayName(), definition.getUrl(),
                    definition.getUserEnvironmentVariables(), definition.isIncludeSystemEnvironmentVariables(),
                    "x --port ${port}", definition.getConnectTimeout(), definition.getDebugServerReadyPattern(),
                    definition.getLanguageMappings(), definition.getFileTypeMappings(),
                    definition.getLaunchConfigurations(), definition.getAttachAddress(), definition.getAttachPort(),
                    definition.isAttachStartServer(), definition.getInstallerConfiguration()), false);

            assertEquals("a command with ${port} talks over a socket, as it did before the transport existed",
                    UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, definition.getTransport());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(definition);
        }
    }

    private static @NotNull DebugAdapterManager.UpdateDebugAdapterServerRequest request(
            @NotNull UserDefinedDebugAdapterServerDefinition server, @Nullable UserDefinedTransport transport) {
        return new DebugAdapterManager.UpdateDebugAdapterServerRequest(server,
                server.getDisplayName(),
                server.getUrl(),
                server.getUserEnvironmentVariables(),
                server.isIncludeSystemEnvironmentVariables(),
                server.getCommandLine(),
                server.getConnectTimeout(),
                server.getDebugServerReadyPattern(),
                server.getLanguageMappings(),
                server.getFileTypeMappings(),
                server.getLaunchConfigurations(),
                server.getAttachAddress(),
                server.getAttachPort(),
                server.isAttachStartServer(),
                server.getInstallerConfiguration(),
                transport);
    }

    /**
     * Returns the settings of a debug adapter as an LSP4IJ before #2563 stored them, read back: without a transport.
     */
    private static @NotNull ItemSettings storedBefore2563(@NotNull String command, int connectTimeout,
                                                          @Nullable String readyPattern) {
        var settings = settings(command);
        settings.setConnectTimeout(connectTimeout);
        settings.setDebugServerReadyPattern(readyPattern);
        var stored = XmlSerializer.deserialize(XmlSerializer.serialize(settings), ItemSettings.class);
        assertNull(stored.getTransportMode());
        return stored;
    }

    /**
     * Loads the given settings of a debug adapter, as the IDE loads them as it starts, and returns them.
     */
    private static @NotNull ItemSettings load(@NotNull ItemSettings settings) {
        var state = new UserDefinedDebugAdapterServerSettings().getState();
        assertNotNull(state);
        state.myState.put(SERVER_ID, settings);
        var loading = new UserDefinedDebugAdapterServerSettings();
        loading.loadState(state);
        var loaded = loading.getSettings(SERVER_ID);
        assertNotNull(loaded);
        return loaded;
    }

    private static @NotNull ItemSettings settings(@NotNull String command) {
        var settings = new ItemSettings();
        settings.setServerId(SERVER_ID);
        settings.setServerName("Transport test");
        settings.setCommandLine(command);
        settings.setUserEnvironmentVariables(Map.of());
        return settings;
    }
}
