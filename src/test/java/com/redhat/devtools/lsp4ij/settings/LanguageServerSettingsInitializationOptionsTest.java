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

import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers.WriteResult;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServersTestCase;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings.LanguageServerDefinitionSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener.LanguageServerSettingsChangedEvent;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A language server gets its initialization options in its initialize request only, so a change of them alone restarts
 * it, as a change of its experimental capabilities does: through Apply of its settings, and through a write of the
 * folder of a language server which the project shares (#2588). An update which changes nothing still tells nobody.
 */
public class LanguageServerSettingsInitializationOptionsTest extends ProjectLanguageServersTestCase {

    public void testAChangeOfTheInitializationOptionsAloneRestartsTheLanguageServer() {
        var server = newMockServer();
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server", PATTERN, server);
        VirtualFile file = startFor(ideServer, server);

        // As Apply saves the settings of all projects, with the initialization options as the only edit
        var configurations = GlobalLanguageServerSettings.getInstance();
        var stored = configurations.getLanguageServerSettings(ideServer.getId());
        assertNotNull("the IDE server must have settings of all projects", stored);
        var applied = asApplied(stored);
        applied.setInitializationOptionsContent("{\"changed\": true}");
        configurations.updateSettings(ideServer.getId(), applied);

        waitUntilRestarted(ideServer, server, file);
    }

    public void testAWriteOfTheFolderWhichChangesOnlyTheInitializationOptionsRestartsTheLanguageServerOfTheProject() {
        var server = newMockServer();
        var projectServer = registerProjectServer(getProject(), UUID.randomUUID().toString(), server);
        VirtualFile file = startFor(projectServer, server);

        var written = ProjectLanguageServers.getInstance(getProject()).write(projectServer,
                projectServer.getModel().toBuilder().initializationOptions("{\"changed\": true}").build());

        assertEquals(WriteResult.WRITTEN, written);
        waitUntilRestarted(projectServer, server, file);
    }

    public void testTheSettingsOfALanguageServerWhichHasNoneYetWithInitializationOptionsOnlyTellTheirChange() {
        var configurations = new GlobalLanguageServerSettings();
        var events = recordEvents(configurations);
        var settings = new LanguageServerDefinitionSettings();
        settings.setInitializationOptionsContent("{\"new\": true}");

        configurations.updateSettings("no-settings-yet", settings);

        assertEquals("the event must tell the change of the initialization options alone",
                List.of(new LanguageServerSettingsChangedEvent("no-settings-yet", settings,
                        false, false, false, true, false, false, false, false, false, false)),
                events);
    }

    public void testAnUpdateWhichChangesNothingTellsNoListener() {
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "IDE server");
        var configurations = GlobalLanguageServerSettings.getInstance();
        var stored = configurations.getLanguageServerSettings(ideServer.getId());
        assertNotNull("the IDE server must have settings of all projects", stored);
        var withOptions = asApplied(stored);
        withOptions.setInitializationOptionsContent("{\"same\": true}");
        configurations.updateSettings(ideServer.getId(), withOptions, false);
        var events = recordEvents(configurations);

        // As Apply of a page without an edit saves the settings
        var current = configurations.getLanguageServerSettings(ideServer.getId());
        assertNotNull(current);
        var event = configurations.updateSettings(ideServer.getId(), asApplied(current), true);

        assertNull("nothing changed", event);
        assertEquals(List.of(), events);
    }

    /**
     * Opens a file of the given language server, whose connection is the given mock, and waits until it is connected
     * to it, once started.
     */
    private @NotNull VirtualFile startFor(@NotNull LanguageServerDefinition definition,
                                          @NotNull MockLanguageServer server) {
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, definition, "the language server must open its file");
        assertEquals("the language server must have started once", 1, startsOf(server));
        return file;
    }

    /**
     * Waits until the given language server, whose connection is the given mock, starts a second time, and opens the
     * given file again.
     */
    private void waitUntilRestarted(@NotNull LanguageServerDefinition definition,
                                    @NotNull MockLanguageServer server,
                                    @NotNull VirtualFile file) {
        PlatformTestUtil.waitWithEventsDispatching("the language server must restart", () -> startsOf(server) == 2,
                SERVER_START_TIMEOUT_SECONDS);
        waitUntilConnected(getProject(), file, definition, "the restarted language server must open its file again");
    }

    /**
     * Returns how many times the given mock was asked to initialize, once for each start of its language server.
     */
    private static long startsOf(@NotNull MockLanguageServer server) {
        return server.getNotifications().stream().filter("initialize"::equals).count();
    }

    /**
     * Returns the settings of all projects which Apply saves for the given stored ones when the page has no edit: its
     * configuration, the JSON Schema of it, the initialization options and the experimental capabilities.
     */
    private static @NotNull LanguageServerDefinitionSettings asApplied(@NotNull LanguageServerDefinitionSettings stored) {
        var applied = new LanguageServerDefinitionSettings();
        applied.setConfigurationContent(stored.getConfigurationContent());
        applied.setExpandConfiguration(stored.isExpandConfiguration());
        applied.setConfigurationSchemaContent(stored.getConfigurationSchemaContent());
        applied.setInitializationOptionsContent(stored.getInitializationOptionsContent());
        applied.setExperimentalContent(stored.getExperimentalContent());
        return applied;
    }

    /**
     * Records the events which the listeners of the given settings hear, until the end of the test.
     */
    private @NotNull List<LanguageServerSettingsChangedEvent> recordEvents(@NotNull LanguageServerSettings settings) {
        List<LanguageServerSettingsChangedEvent> events = new CopyOnWriteArrayList<>();
        LanguageServerSettingsListener listener = events::add;
        settings.addSettingsListener(listener);
        Disposer.register(getTestRootDisposable(), () -> settings.removeSettingsListener(listener));
        return events;
    }
}
