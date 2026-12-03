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
package com.redhat.devtools.lsp4ij.installation;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerEnablementSupport;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.settings.DisabledLanguageServers;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests the installation of a language server which the user switches off in its settings while it installs (#1393):
 * it ends as installed, and the start which follows it, {@link LanguageServerInstallerBase#getAfterCode}, leaves the
 * language server off, without switching on the switch of its plugin, as
 * {@link LanguageServerManager.StartOptions#isWillEnable()}, which its options have by default, would.
 */
public class DisabledLanguageServerInstallationTest extends BasePlatformTestCase {

    private static final int TIMEOUT = 30;
    private static final String ID = "disabled-installation-extension";

    private ExtensionLanguageServerDefinition definition;
    private InstallingFactory factory;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var extension = new ServerExtensionPointBean();
        extension.id = ID;
        extension.name = "Disabled installation extension";
        extension.factoryClass = InstallingFactory.class.getName();
        extension.setPluginDescriptor(Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij"))));
        // The platform creates the factory, which the definition gets from the extension
        factory = (InstallingFactory) extension.getInstance();
        definition = new ExtensionLanguageServerDefinition(extension);
        factory.definition = definition;
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.disabledinstall"), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            // The settings of the IDE outlive the test
            DisabledLanguageServers.InAllProjects.getInstance().setDisabled(ID, false);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testALanguageServerDisabledWhileItInstallsStaysOffAndItsInstallationEnds() {
        LanguageServerManager.getInstance(getProject()).install(definition, new ServerInstallationContext());

        PlatformTestUtil.waitWithEventsDispatching("The installation and the start after it must end",
                () -> factory.installed.isDone(), TIMEOUT);
        var installer = factory.installer;
        assertNotNull(installer);
        assertTrue(definition.isDisabledInSettings(getProject()));
        assertEquals(ServerInstallationStatus.INSTALLED, installer.getStatus());
        assertFalse("The start after the installation must not fail it", factory.installed.isCompletedExceptionally());
        assertEquals("The start after the installation must not switch the plugin's own switch on", List.of(),
                factory.switches);
        assertEquals("The language server must not start", List.of(), factory.servers);
    }

    /**
     * The factory of a language server whose plugin has a switch of its own, and whose installer disables it in all
     * projects as the user does while it installs.
     */
    public static final class InstallingFactory implements LanguageServerFactory, LanguageServerEnablementSupport {

        final List<Boolean> switches = new CopyOnWriteArrayList<>();
        final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
        // Completes once the code which runs after the installation, the start, has run
        final CompletableFuture<Void> installed = new CompletableFuture<>();
        volatile @Nullable LanguageServerDefinition definition;
        volatile @Nullable DisablingInstaller installer;
        private volatile boolean enabled = true;

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            var clientFeatures = new LSPClientFeatures();
            clientFeatures.setServerInstaller(new DisablingInstaller(this));
            return clientFeatures;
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
     * An installer which finds its language server not installed, and which the user disables while it installs it.
     */
    private static final class DisablingInstaller extends LanguageServerInstallerBase {

        private final @NotNull InstallingFactory factory;

        DisablingInstaller(@NotNull InstallingFactory factory) {
            this.factory = factory;
        }

        @Override
        protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) {
            return false;
        }

        @Override
        protected void install(@NotNull ProgressIndicator indicator) {
            factory.installer = this;
            LanguageServerEnablement.setEnabled(Objects.requireNonNull(factory.definition),
                    LanguageServerEnablement.Scope.ALL_PROJECTS, false, Objects.requireNonNull(getProject()));
        }

        @Override
        public @Nullable Runnable getAfterCode(@NotNull ServerInstallationContext context) {
            var afterCode = super.getAfterCode(context);
            return () -> {
                try {
                    if (afterCode != null) {
                        afterCode.run();
                    }
                    factory.installed.complete(null);
                } catch (RuntimeException e) {
                    factory.installed.completeExceptionally(e);
                    throw e;
                }
            };
        }
    }
}
