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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerEnablementSupport;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement.Scope;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests how the settings of a language server switch it off, in all projects or in one (#1393): what they save, and
 * how they combine with the {@link LanguageServerEnablementSupport} of the plugin of a language server.
 */
public class LanguageServerEnablementTest extends BasePlatformTestCase {

    private static final String ID = "enablement-extension";

    @Override
    protected void tearDown() throws Exception {
        try {
            // The light project, and its settings, outlive the test
            ProjectLanguageServerSettings.getInstance(getProject()).getState().myState.remove(ID);
            WorkspaceLanguageServerSettings.getInstance(getProject()).getState().myState.remove(ID);
            GlobalLanguageServerSettings.getInstance().getState().myState.remove(ID);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheSettingsSaveALanguageServerOnlyWhenItIsSwitchedOff() {
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        assertTrue(settings.isEnabled());
        assertFalse("a language server switched on is not written",
                JDOMUtil.write(serialize(settings)).contains("enabled"));

        settings.setEnabled(false);
        var saved = serialize(settings);

        assertTrue(JDOMUtil.write(saved), JDOMUtil.write(saved).contains("<option name=\"enabled\" value=\"false\""));
        assertFalse(XmlSerializer.deserialize(saved, LanguageServerSettings.LanguageServerDefinitionSettings.class).isEnabled());
    }

    public void testSwitchingALanguageServerOffNotifiesTheListenersOnce() {
        var settings = WorkspaceLanguageServerSettings.getInstance(getProject());
        // Whether each change switched it on, as its event said
        List<Boolean> switches = new CopyOnWriteArrayList<>();
        List<String> otherChanges = new CopyOnWriteArrayList<>();
        LanguageServerSettingsListener listener = new LanguageServerSettingsListener() {

            @Override
            public void handleChanged(@NotNull LanguageServerSettingsChangedEvent event) {
                otherChanges.add(event.languageServerId());
            }

            @Override
            public void handleEnabledChanged(@NotNull LanguageServerEnabledChangedEvent event) {
                assertEquals(ID, event.languageServerId());
                switches.add(event.enabled());
            }
        };
        settings.addSettingsListener(listener);
        try {
            assertTrue(settings.setLanguageServerEnabled(ID, false));
            assertFalse("it is off already", settings.setLanguageServerEnabled(ID, false));
            assertFalse(settings.isLanguageServerEnabled(ID));
            assertTrue(settings.setLanguageServerEnabled(ID, true));
        } finally {
            settings.removeSettingsListener(listener);
        }

        assertEquals(List.of(false, true), switches);
        assertEquals("its other settings are the same", List.of(), otherChanges);
        assertTrue(settings.isLanguageServerEnabled(ID));
    }

    public void testALanguageServerDisabledInThisProjectIsTheUsersOwnNotTheProjectsSharedSetting() {
        var definition = extension().definition();
        Project project = getProject();
        // The workspace file of the project, which IntelliJ keeps out of version control, and not the
        // .idea/LanguageServersSettings.xml file, which a team may share
        assertEquals(StoragePathMacros.WORKSPACE_FILE,
                WorkspaceLanguageServerSettings.class.getAnnotation(State.class).storages()[0].value());

        LanguageServerEnablement.setEnabled(definition, Scope.PROJECT, false, project);

        assertFalse(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        assertNull("the shared settings of the project don't say so",
                ProjectLanguageServerSettings.getInstance(project).getLanguageServerSettings(ID));
        assertEquals(Scope.PROJECT, LanguageServerEnablement.getDisabledScope(ID, project));
        assertFalse(definition.isEnabled(project));
    }

    public void testThePluginEnablementSupportStillSwitchesTheLanguageServerOff() {
        var extension = extension();
        var definition = extension.definition();
        var factory = extension.factory();
        Project project = getProject();
        assertTrue(definition.isEnabled(project));

        factory.enabled = false;

        assertFalse("the plugin switches it off", definition.isEnabled(project));
        assertTrue("the settings don't", LanguageServerEnablement.isEnabled(ID, Scope.PROJECT, project));
    }

    public void testTheSettingsSwitchOffALanguageServerWhichItsPluginSwitchesOn() {
        var extension = extension();
        var definition = extension.definition();
        var factory = extension.factory();
        Project project = getProject();

        for (Scope scope : Scope.values()) {
            LanguageServerEnablement.setEnabled(definition, scope, false, project);

            assertTrue("the plugin switches it on", factory.isEnabled(project));
            assertFalse("the user switched it off " + scope, definition.isEnabled(project));
            assertTrue(definition.isDisabledInSettings(project));

            LanguageServerEnablement.setEnabled(definition, scope, true, project);

            assertTrue(definition.isEnabled(project));
        }
        assertEquals("the settings don't change the plugin's own switch", List.of(), factory.switches);
    }

    /**
     * Returns the given settings as the IDE saves them: without the values which are the default ones.
     */
    private static @NotNull Element serialize(@NotNull LanguageServerSettings.LanguageServerDefinitionSettings settings) {
        return XmlSerializer.serialize(settings, new SkipDefaultsSerializationFilter());
    }

    /**
     * Returns a language server of a plugin, with the {@code server} extension point, whose factory has a switch of
     * its own.
     */
    private static @NotNull Extension extension() {
        var extension = new ServerExtensionPointBean();
        extension.id = ID;
        extension.name = "Enablement extension";
        extension.factoryClass = EnablementFactory.class.getName();
        extension.setPluginDescriptor(Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij"))));
        // The platform creates the factory
        return new Extension(new ExtensionLanguageServerDefinition(extension), (EnablementFactory) extension.getInstance());
    }

    private record Extension(@NotNull ExtensionLanguageServerDefinition definition, @NotNull EnablementFactory factory) {
    }

    /**
     * The factory of a language server whose plugin switches it on and off with its own settings.
     */
    public static final class EnablementFactory implements LanguageServerFactory, LanguageServerEnablementSupport {

        volatile boolean enabled = true;
        final List<Boolean> switches = new CopyOnWriteArrayList<>();

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            return new MockConnectionProvider(new MockLanguageServer(MockLanguageServer::defaultServerCapabilities));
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
}
