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
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerEnablementSupport;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement.Scope;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tests how the settings of a language server switch it off, in all projects or in one (#1393): what they save, where,
 * what they tell, and how they combine with the {@link LanguageServerEnablementSupport} of the plugin of a language
 * server.
 */
public class LanguageServerEnablementTest extends BasePlatformTestCase {

    private static final String ID = "enablement-extension";

    @Override
    protected void tearDown() throws Exception {
        try {
            // The light project, and the settings of the IDE, outlive the test
            DisabledLanguageServers.InProject.getInstance(getProject()).setDisabled(ID, false);
            DisabledLanguageServers.InAllProjects.getInstance().setDisabled(ID, false);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheStoreSavesTheIdsSortedAndLoadsThem() throws Exception {
        var store = new DisabledLanguageServers.InProject();
        assertTrue(store.setDisabled("b-server", true));
        assertTrue(store.setDisabled("a-server", true));
        assertFalse("it is disabled already", store.setDisabled("a-server", true));
        assertTrue(store.setDisabled("c-server", true));
        assertTrue(store.setDisabled("c-server", false));
        assertFalse("it is enabled already", store.setDisabled("c-server", false));

        String saved = JDOMUtil.write(XmlSerializer.serialize(store.getState()));
        assertTrue(saved, saved.indexOf("a-server") >= 0 && saved.indexOf("a-server") < saved.indexOf("b-server"));
        assertFalse(saved, saved.contains("c-server"));

        // As after a restart of the IDE
        var loaded = new DisabledLanguageServers.InProject();
        loaded.loadState(XmlSerializer.deserialize(JDOMUtil.load(saved), DisabledLanguageServers.IdsState.class));
        assertTrue(loaded.isDisabled("a-server"));
        assertTrue(loaded.isDisabled("b-server"));
        assertFalse(loaded.isDisabled("c-server"));
    }

    public void testEachSwitchTellsTheListenersOnceWithItsScope() {
        var definition = extension().definition();
        Project project = getProject();
        List<Change> changes = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(LanguageServerEnablementListener.TOPIC,
                        (languageServerId, scopeProject, enabled) -> changes.add(new Change(languageServerId, scopeProject, enabled)));

        LanguageServerEnablement.setEnabled(definition, Scope.PROJECT, false, project);
        LanguageServerEnablement.setEnabled(definition, Scope.PROJECT, false, project);
        LanguageServerEnablement.setEnabled(definition, Scope.ALL_PROJECTS, false, project);
        LanguageServerEnablement.setEnabled(definition, Scope.ALL_PROJECTS, true, project);
        LanguageServerEnablement.setEnabled(definition, Scope.ALL_PROJECTS, false, project);
        LanguageServerEnablement.enableInAllScopes(definition, project);
        LanguageServerEnablement.enableInAllScopes(definition, project);

        assertEquals(List.of(new Change(ID, project, false),
                new Change(ID, null, false),
                new Change(ID, null, true),
                new Change(ID, null, false),
                new Change(ID, project, true),
                new Change(ID, null, true)), changes);
        assertNull(LanguageServerEnablement.getDisabledScope(ID, project));
    }

    public void testALanguageServerDisabledInThisProjectIsTheUsersOwnNotTheProjectsSharedSetting() {
        var definition = extension().definition();
        Project project = getProject();
        // The workspace file of the project, which IntelliJ keeps out of version control, and not the
        // .idea/LanguageServersSettings.xml file, which a team may share
        assertEquals(StoragePathMacros.WORKSPACE_FILE, storageOf(DisabledLanguageServers.InProject.class).value());

        LanguageServerEnablement.setEnabled(definition, Scope.PROJECT, false, project);

        assertTrue(DisabledLanguageServers.InProject.getInstance(project).isDisabled(ID));
        assertFalse(DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
        assertFalse(LanguageServerEnablement.isEnabled(ID, Scope.PROJECT, project));
        assertTrue(LanguageServerEnablement.isEnabled(ID, Scope.ALL_PROJECTS, project));
        assertEquals(Scope.PROJECT, LanguageServerEnablement.getDisabledScope(ID, project));
        assertFalse(definition.isEnabled(project));
    }

    public void testALanguageServerDisabledInAllProjectsIsSavedInAFileOfThisIdeWhichDoesNotRoam() {
        var storage = storageOf(DisabledLanguageServers.InAllProjects.class);
        assertEquals("DisabledLanguageServers.xml", storage.value());
        assertEquals(RoamingType.DISABLED, storage.roamingType());

        LanguageServerEnablement.setEnabled(extension().definition(), Scope.ALL_PROJECTS, false, getProject());

        assertTrue(DisabledLanguageServers.InAllProjects.getInstance().isDisabled(ID));
        assertEquals(Scope.ALL_PROJECTS, LanguageServerEnablement.getDisabledScope(ID, getProject()));
        assertEquals("all projects first, without a project", Scope.ALL_PROJECTS,
                LanguageServerEnablement.getDisabledScope(ID, null));
    }

    public void testASaveWritesALanguageServerDisabledInThisProjectInTheWorkspaceFileOnly() throws Exception {
        Disposable projectLifetime = Disposer.newDisposable();
        try {
            Path projectDir = FileUtil.createTempDirectory("disabledServers", null, true).toPath();
            Project project = PlatformTestUtil.loadAndOpenProject(projectDir, projectLifetime);
            // The shared settings of the project, which are written for another language server
            var sharedSettings = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
            sharedSettings.setServerTrace(ServerTrace.verbose);
            ProjectLanguageServerSettings.getInstance(project).updateSettings("another-server", sharedSettings, false);

            LanguageServerEnablement.setEnabled(extension().definition(), Scope.PROJECT, false, project);
            PlatformTestUtil.saveProject(project, true);

            Path workspaceFile = projectDir.resolve(".idea/workspace.xml");
            assertTrue(workspaceFile.toString(), Files.isRegularFile(workspaceFile));
            var component = JDOMUtil.load(workspaceFile).getChildren("component").stream()
                    .filter(element -> "DisabledLanguageServers".equals(element.getAttributeValue("name")))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("The workspace file must have the disabled language servers"));
            assertTrue(JDOMUtil.write(component), JDOMUtil.write(component).contains("\"" + ID + "\""));
            Path sharedFile = projectDir.resolve(".idea/LanguageServersSettings.xml");
            assertTrue(sharedFile.toString(), Files.isRegularFile(sharedFile));
            String shared = Files.readString(sharedFile);
            assertTrue(shared, shared.contains("another-server"));
            assertFalse("The shared settings of the project must not disable it: " + shared, shared.contains(ID));
        } finally {
            Disposer.dispose(projectLifetime);
        }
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
        assertFalse(definition.isDisabledInSettings(project));
    }

    public void testTheSettingsSwitchOffALanguageServerWhichItsPluginSwitchesOn() {
        var extension = extension();
        var definition = extension.definition();
        var factory = extension.factory();
        Project project = getProject();

        for (Scope scope : Scope.values()) {
            factory.switches.clear();
            LanguageServerEnablement.setEnabled(definition, scope, false, project);

            assertTrue("the plugin switches it on", factory.isEnabled(project));
            assertFalse("the user switched it off " + scope, definition.isEnabled(project));
            assertTrue(definition.isDisabledInSettings(project));
            assertEquals("switching it off doesn't change the plugin's own switch", List.of(), factory.switches);

            LanguageServerEnablement.setEnabled(definition, scope, true, project);

            assertTrue(definition.isEnabled(project));
            // As Enable and Start: the user switched it on, which undoes a stop
            assertEquals(List.of(true), factory.switches);
        }
    }

    public void testSwitchingOnInOneScopeLeavesThePluginSwitchAloneWhereTheOtherScopeKeepsItOff() {
        var extension = extension();
        var definition = extension.definition();
        Project project = getProject();
        LanguageServerEnablement.setEnabled(definition, Scope.PROJECT, false, project);
        LanguageServerEnablement.setEnabled(definition, Scope.ALL_PROJECTS, false, project);

        LanguageServerEnablement.setEnabled(definition, Scope.ALL_PROJECTS, true, project);

        assertFalse(definition.isEnabled(project));
        assertEquals("this project keeps it off", List.of(), extension.factory().switches);
    }

    private static @NotNull Storage storageOf(@NotNull Class<? extends DisabledLanguageServers> store) {
        return store.getAnnotation(State.class).storages()[0];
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
     * What a listener of {@link LanguageServerEnablementListener#TOPIC} is told.
     */
    private record Change(@NotNull String languageServerId, @Nullable Project project, boolean enabled) {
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
