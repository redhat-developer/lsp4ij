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
package com.redhat.devtools.lsp4ij.project;

import com.intellij.openapi.project.Project;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The question whether to install a language server outside LSP4IJ, of a language server of the IDE and of one which a
 * project shares, while two projects are open, as the user changes, disables and removes the language server (#2924).
 */
public class ProjectLanguageServerInstallQuestionTest extends ProjectLanguageServersTestCase {

    private InstallQuestions questions;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        questions = new InstallQuestions(getTestRootDisposable());
    }

    public void testTheQuestionOfAProjectServerGoesOnceItsProjectDisablesIt() {
        var projectServer = askingProjectServer();

        enable(projectServer, getProject(), false);
        try {
            assertFalse("The other open project hasn't this language server", questions.isOpen(1));
        } finally {
            enable(projectServer, getProject(), true);
        }
    }

    public void testTheQuestionOfAServerOfTheIdeStaysUntilNoOpenProjectNeedsIt() {
        var ideServer = addIdeServer("ide-asks", "IDE server");
        ask(ideServer);
        try {
            enable(ideServer, getProject(), false);
            assertTrue("The other project needs it", questions.isOpen(1));

            enable(ideServer, otherProject, false);
            assertFalse("No project needs it", questions.isOpen(1));
        } finally {
            enable(ideServer, getProject(), true);
            enable(ideServer, otherProject, true);
        }
    }

    public void testTheQuestionOfARemovedProjectServerGoes() {
        var projectServer = askingProjectServer();

        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);

        assertFalse(questions.isOpen(1));
    }

    public void testAChangedProjectServerIsCheckedAgain() {
        var projectServer = askingProjectServer();

        change(projectServer);

        questions.waitForQuestion(2);
        assertFalse(questions.isOpen(1));
        assertTrue(questions.isOpen(2));
    }

    public void testAnInstalledCommandStartsTheServerOnceInEachProject() throws Throwable {
        // The installer in background tasks, as outside the tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () -> {
            var starts = new CopyOnWriteArrayList<Project>();
            var servers = Map.of(getProject(), newMockServer(), otherProject, newMockServer());
            var ideServer = addCountingServer(starts, servers);
            try {
                var languageServers = List.of(
                        LanguageServiceAccessor.getInstance(getProject()).forceCreateServer(ideServer),
                        LanguageServiceAccessor.getInstance(otherProject).forceCreateServer(ideServer));
                installerOf(ideServer).checkInstallation();
                questions.waitForQuestion(1);
                assertEmpty(starts);

                // The check of the new command ends after each project heard of the change
                questions.installed = true;
                questions.checkRelease = new CompletableFuture<>();
                change(ideServer);
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                assertEmpty("The language server isn't checked yet", starts);
                questions.checkRelease.complete(null);

                PlatformTestUtil.waitWithEventsDispatching(() -> "Each project must start it: " + starts,
                        () -> languageServers.stream()
                                .allMatch(server -> server.getServerStatus() == ServerStatus.started),
                        SERVER_START_TIMEOUT_SECONDS);
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                assertSameElements(starts, getProject(), otherProject);
                assertSize(1, questions.answers);
            } finally {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
            }
        });
    }

    private @NotNull UserDefinedLanguageServerDefinition addCountingServer(
            @NotNull List<Project> starts,
            @NotNull Map<Project, MockLanguageServer> servers) {
        var ideServer = new UserDefinedLanguageServerDefinition("ide-counts", null, "IDE server", null, null,
                "ide-server", null, Map.of(), true, null, true, null, null, null, "{}", InstallQuestions.INSTALLER,
                null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                starts.add(project);
                return new MockConnectionProvider(servers.get(project));
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), ideServer, mappings(PATTERN));
        return ideServer;
    }

    private @NotNull ProjectUserDefinedLanguageServerDefinition askingProjectServer() {
        var projectServer = registerProjectServer("project-asks");
        ask(projectServer);
        return projectServer;
    }

    private void ask(@NotNull UserDefinedLanguageServerDefinition definition) {
        definition.setInstallerConfigurationContent(InstallQuestions.INSTALLER);
        installerOf(definition).checkInstallation();
        questions.waitForQuestion(1);
        assertTrue(questions.isOpen(1));
    }

    private static @NotNull ServerInstallerBase installerOf(@NotNull LanguageServerDefinition definition) {
        var installer = (ServerInstallerBase) definition.getServerInstaller();
        assertNotNull(installer);
        return installer;
    }

    private void change(@NotNull LanguageServerDefinition definition) {
        LanguageServersRegistry.getInstance().handleChangeEvent(new LanguageServerChangedEvent(
                LanguageServerDefinitionEvent.UpdatedBy.USER, getProject(), definition, false, true, false, false,
                false, false, false, false, false));
    }

    private static void enable(@NotNull LanguageServerDefinition definition,
                               @NotNull Project project,
                               boolean enabled) {
        LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, enabled, project);
    }
}
