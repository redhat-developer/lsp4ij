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

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * Tests "Enabled in all projects" and "Enabled in this project" of the settings of a language server (#1393), which the
 * settings page and the LSP console show: Apply saves them, and stops the language server, or starts it again for the
 * files that it serves.
 */
public class LanguageServerViewEnablementTest extends LSPCodeInsightFixtureTestCase {

    private static final String ID = "view-enablement-server";

    private final List<LanguageServerView> views = new ArrayList<>();
    private final List<LanguageServerDefinition> definitions = new ArrayList<>();
    private Project project;
    private MockLanguageServerDefinition definition;

    public LanguageServerViewEnablementTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new MockLanguageServerDefinition(ID, false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                // No code vision asks for the language server of the open file, which would start it on its own: only
                // switching it on starts it again
                return super.createClientFeatures().setCodeLensFeature(new LSPCodeLensFeature() {
                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return false;
                    }
                });
            }
        };
        addDefinition(definition, List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.view"), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            views.forEach(Disposer::dispose);
            definition.getServer().waitBeforeTearDown();
            for (var languageServerDefinition : definitions) {
                LanguageServersRegistry.getInstance().removeServerDefinition(project, languageServerDefinition);
                GlobalLanguageServerSettings.getInstance().getState().myState.remove(languageServerDefinition.getId());
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            views.clear();
            definitions.clear();
            super.tearDown();
        }
    }

    public void testThePageShowsBothCheckBoxesAboveTheTabs() {
        for (var languageServerDefinition : List.of(definition, addDefinition(userDefinedServer(), List.of()))) {
            var view = createView(languageServerDefinition);

            var texts = UIUtil.findComponentsOfType(view.getComponent(), JBCheckBox.class).stream()
                    .map(JBCheckBox::getText)
                    .toList();
            assertContainsElements(texts, LanguageServerBundle.message("language.server.enabled.in.all.projects"),
                    LanguageServerBundle.message("language.server.enabled.in.this.project"));
            assertTrue(view.isEnabledInAllProjects());
            assertTrue(view.isEnabledInThisProject());
            assertFalse(view.isModified());
        }
    }

    public void testApplySwitchesTheLanguageServerOffInThisProjectAndOnAgain() throws Exception {
        var file = myFixture.configureByText("this.view", "text");
        var languageServer = awaitServer(file);
        var view = createView(definition);

        view.setEnabledInThisProject(false);
        assertTrue(view.isModified());
        view.apply();

        assertFalse(view.isModified());
        assertFalse(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        assertTrue(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        waitUntilStatus(languageServer, ServerStatus.stopped);
        assertFalse(definition.isEnabled(project));
        // A page opened later shows it, and Reset brings it back
        assertFalse(createView(definition).isEnabledInThisProject());
        view.setEnabledInThisProject(true);
        assertTrue(view.isModified());
        view.reset();
        assertFalse(view.isEnabledInThisProject());
        assertFalse(view.isModified());
        assertStaysStopped(languageServer);

        view.setEnabledInThisProject(true);
        view.apply();

        assertFalse(view.isModified());
        assertTrue(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        // It starts again for the open file that it serves
        waitUntilStatus(languageServer, ServerStatus.started);
    }

    public void testApplySwitchesTheLanguageServerOffInAllProjectsAndOnAgain() throws Exception {
        var file = myFixture.configureByText("all.view", "text");
        var languageServer = awaitServer(file);
        var view = createView(definition);

        view.setEnabledInAllProjects(false);
        assertTrue(view.isModified());
        view.apply();

        assertFalse(view.isModified());
        assertFalse(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        assertTrue(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        waitUntilStatus(languageServer, ServerStatus.stopped);
        assertFalse(createView(definition).isEnabledInAllProjects());
        assertStaysStopped(languageServer);

        view.setEnabledInAllProjects(true);
        view.apply();

        assertTrue(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        waitUntilStatus(languageServer, ServerStatus.started);
    }

    public void testALanguageServerSwitchedOffInOneScopeAndOnInTheOtherDoesNotStart() throws Exception {
        var file = myFixture.configureByText("swap.view", "text");
        var languageServer = awaitServer(file);
        var view = createView(definition);
        view.setEnabledInAllProjects(false);
        view.apply();
        waitUntilStatus(languageServer, ServerStatus.stopped);

        // Off in this project, on in all projects: off here all the same
        view.setEnabledInAllProjects(true);
        view.setEnabledInThisProject(false);
        view.apply();

        assertTrue(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(ID));
        assertFalse(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(ID));
        assertFalse(definition.isEnabled(project));
        assertStaysStopped(languageServer);
    }

    public void testThePageOfAUserDefinedLanguageServerSwitchesItOff() throws ConfigurationException {
        var userDefined = addDefinition(userDefinedServer(), List.of());
        var view = createView(userDefined);

        view.setEnabledInThisProject(false);
        view.setEnabledInAllProjects(false);
        view.apply();

        assertFalse(view.isModified());
        assertFalse(WorkspaceLanguageServerSettings.getInstance(project).isLanguageServerEnabled(userDefined.getId()));
        assertFalse(GlobalLanguageServerSettings.getInstance().isLanguageServerEnabled(userDefined.getId()));
        assertFalse(userDefined.isEnabled(project));
    }

    private @NotNull LanguageServerDefinition addDefinition(@NotNull LanguageServerDefinition languageServerDefinition,
                                                            @NotNull List<ServerMappingSettings> mappings) {
        LanguageServersRegistry.getInstance().addServerDefinition(project, languageServerDefinition, mappings);
        definitions.add(languageServerDefinition);
        return languageServerDefinition;
    }

    /**
     * Creates the page of the given language server, as the settings page creates it, and fills it from the settings.
     */
    private @NotNull LanguageServerView createView(@NotNull LanguageServerDefinition languageServerDefinition) {
        var view = new LanguageServerView(languageServerDefinition, null, false, project);
        views.add(view);
        view.reset();
        return view;
    }

    private @NotNull LanguageServerWrapper awaitServer(@NotNull PsiFile file) throws Exception {
        var servers = LanguageServiceAccessor.getInstance(project).getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return servers.stream()
                .map(LanguageServerItem::getServerWrapper)
                .filter(server -> server.getServerDefinition() == definition)
                .findFirst()
                .orElseThrow(() -> new AssertionError("the language server must start for " + file.getName()));
    }

    /**
     * Asserts that the given language server stays stopped once the work that its stop started is done, as the refresh
     * of the editor features of its open file, which asks for it: only switching it on again starts it then.
     */
    private static void assertStaysStopped(@NotNull LanguageServerWrapper languageServer) {
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        assertEquals(ServerStatus.stopped, languageServer.getServerStatus());
    }

    private static void waitUntilStatus(@NotNull LanguageServerWrapper languageServer, @NotNull ServerStatus status) {
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the language server must be " + status + ", but it is " + languageServer.getServerStatus(),
                () -> languageServer.getServerStatus() == status, SERVER_START_TIMEOUT_SECONDS);
    }

    private static @NotNull UserDefinedLanguageServerDefinition userDefinedServer() {
        return new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "node server.js --stdio", null, Map.of(), false, null, false, null, null, null, null,
                null, null);
    }
}
