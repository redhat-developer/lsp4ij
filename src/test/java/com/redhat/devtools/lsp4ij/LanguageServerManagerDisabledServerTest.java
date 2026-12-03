/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.settings.DisabledLanguageServers;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement.Scope;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Tests that a language server which the user switched off in its settings (#1393) doesn't start, whatever asks for
 * it: {@link LanguageServerManager#start}, which returns without doing anything and doesn't throw, with
 * {@link LanguageServerManager.StartOptions#isWillEnable()}, which its default options have, without switching on the
 * plugin's own switch, and the files that it serves, also for a definition whose {@code isEnabled} doesn't ask the
 * settings.
 */
public class LanguageServerManagerDisabledServerTest extends LSPCodeInsightFixtureTestCase {

    private static final String EXTENSION_ID = "manager-disabled-extension";
    private static final String OVERRIDING_ID = "manager-disabled-overriding";

    private final List<LanguageServerDefinition> definitions = new ArrayList<>();
    private final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
    private Project project;

    public LanguageServerManagerDisabledServerTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var definition : definitions) {
                LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
                // The settings of the IDE outlive the test
                DisabledLanguageServers.InAllProjects.getInstance().setDisabled(definition.getId(), false);
            }
            for (var server : servers) {
                server.waitBeforeTearDown();
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            servers.clear();
            definitions.clear();
            super.tearDown();
        }
    }

    public void testStartDoesNothingForALanguageServerDisabledInItsSettings() throws Exception {
        var extension = new ServerExtensionPointBean();
        extension.id = EXTENSION_ID;
        extension.name = "Manager disabled extension";
        extension.factoryClass = SwitchedFactory.class.getName();
        extension.setPluginDescriptor(Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij"))));
        // The platform creates the factory, which the definition gets from the extension
        var factory = (SwitchedFactory) extension.getInstance();
        factory.servers = servers;
        var definition = register(new ExtensionLanguageServerDefinition(extension), "*.managerdisabled");
        var languageServer = awaitServer(myFixture.configureByText("main.managerdisabled", "text"), definition);

        for (Scope scope : Scope.values()) {
            LanguageServerEnablement.setEnabled(definition, scope, false, project);
            waitUntilStatus(languageServer, ServerStatus.stopped);
            settle();
            int starts = servers.size();
            factory.switches.clear();
            var manager = LanguageServerManager.getInstance(project);

            // The default options switch it on, as willEnable does, which the settings forbid
            manager.start(definition);
            manager.start(EXTENSION_ID);
            manager.start(definition, new LanguageServerManager.StartOptions().setWillEnable(true).setForceStart(true));
            manager.start(EXTENSION_ID, new LanguageServerManager.StartOptions().setWillEnable(true).setForceRestart(true));
            // Without willEnable, a definition which is switched off throws, but not one which the user switched off
            manager.start(definition, new LanguageServerManager.StartOptions().setWillEnable(false));
            settle();

            assertEquals("the language server must not start", starts, servers.size());
            assertEquals(ServerStatus.stopped, languageServer.getServerStatus());
            assertEquals("the plugin's own switch must stay as it is", List.of(), factory.switches);
            assertTrue(definition.isDisabledInSettings(project));

            LanguageServerEnablement.setEnabled(definition, scope, true, project);
            waitUntilStatus(languageServer, ServerStatus.started);
        }
    }

    public void testADefinitionWhoseIsEnabledIgnoresTheSettingsStillDoesNotStartOnceDisabled() throws Exception {
        var definition = register(new IgnoringDefinition(servers), "*.ignoring");
        var file = myFixture.configureByText("main.ignoring", "text");
        var languageServer = awaitServer(file, definition);

        for (Scope scope : Scope.values()) {
            LanguageServerEnablement.setEnabled(definition, scope, false, project);
            waitUntilStatus(languageServer, ServerStatus.stopped);
            int starts = servers.size();
            assertTrue("its own isEnabled says yes", definition.isEnabled(project));

            // Its open file, another file, and the start of the plugin
            assertEmpty(serversOf(file, definition));
            assertEmpty(serversOf(myFixture.configureByText("other" + scope + ".ignoring", "text"), definition));
            LanguageServerManager.getInstance(project).start(definition,
                    new LanguageServerManager.StartOptions().setForceStart(true));
            settle();

            assertEquals("the language server must not start", starts, servers.size());
            assertEquals(ServerStatus.stopped, languageServer.getServerStatus());
            assertFalse(languageServer.isEnabled());

            LanguageServerEnablement.setEnabled(definition, scope, true, project);
            waitUntilStatus(languageServer, ServerStatus.started);
        }
    }

    private <T extends LanguageServerDefinition> @NotNull T register(@NotNull T definition, @NotNull String pattern) {
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), null)));
        definitions.add(definition);
        return definition;
    }

    private @NotNull LanguageServerWrapper awaitServer(@NotNull PsiFile file,
                                                       @NotNull LanguageServerDefinition definition) throws Exception {
        return serversOf(file, definition, SERVER_START_TIMEOUT_SECONDS).stream()
                .findFirst()
                .orElseThrow(() -> new AssertionError("the language server must start for " + file.getName()));
    }

    private @NotNull List<LanguageServerWrapper> serversOf(@NotNull PsiFile file,
                                                           @NotNull LanguageServerDefinition definition) throws Exception {
        return serversOf(file, definition, IN_MEMORY_TIMEOUT_SECONDS);
    }

    private @NotNull List<LanguageServerWrapper> serversOf(@NotNull PsiFile file,
                                                           @NotNull LanguageServerDefinition definition,
                                                           int timeoutSeconds) throws Exception {
        return LanguageServiceAccessor.getInstance(project).getLanguageServers(file, null, null)
                .get(timeoutSeconds, TimeUnit.SECONDS)
                .stream()
                .map(LanguageServerItem::getServerWrapper)
                .filter(server -> server.getServerDefinition() == definition)
                .toList();
    }

    /**
     * Waits for the work that the starts and stops of the test started, as the connection of the open files.
     */
    private static void settle() {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    }

    private static void waitUntilStatus(@NotNull LanguageServerWrapper languageServer, @NotNull ServerStatus status) {
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the language server must be " + status + ", but it is " + languageServer.getServerStatus(),
                () -> languageServer.getServerStatus() == status, SERVER_START_TIMEOUT_SECONDS);
    }

    /**
     * Client features whose code vision doesn't ask for the language server of an open file, which would start it on
     * its own: only switching it on starts it again.
     */
    private static @NotNull LSPClientFeatures withoutCodeVision(@NotNull LSPClientFeatures clientFeatures) {
        return clientFeatures.setCodeLensFeature(new LSPCodeLensFeature() {
            @Override
            public boolean isEnabled(@NotNull PsiFile file) {
                return false;
            }
        });
    }

    /**
     * The factory of a language server whose plugin switches it on and off with its own switch, which counts its
     * starts.
     */
    public static final class SwitchedFactory implements LanguageServerFactory, LanguageServerEnablementSupport {

        final List<Boolean> switches = new CopyOnWriteArrayList<>();
        volatile List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
        private volatile boolean enabled = true;

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            return withoutCodeVision(new LSPClientFeatures());
        }

        @Override
        public boolean isEnabled(@NotNull Project project) {
            return enabled;
        }

        @Override
        public void setEnabled(boolean enabled, @NotNull Project project) {
            switches.add(enabled);
            this.enabled = enabled;
        }
    }

    /**
     * A definition whose {@code isEnabled} doesn't call super, and so doesn't ask the settings, which counts its
     * starts.
     */
    private static final class IgnoringDefinition extends MockLanguageServerDefinition {

        private final List<MockLanguageServer> servers;

        IgnoringDefinition(@NotNull List<MockLanguageServer> servers) {
            super(OVERRIDING_ID, false);
            this.servers = servers;
        }

        @Override
        public boolean isEnabled(@NotNull Project project) {
            return true;
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            return withoutCodeVision(super.createClientFeatures());
        }
    }
}
