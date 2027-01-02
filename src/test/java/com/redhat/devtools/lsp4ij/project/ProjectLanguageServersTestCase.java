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

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheLoadOfItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheWritesOfSavedDocuments;

/**
 * Two open projects, this one, A, and another one, B, for the language servers which a project shares in
 * {@code .lsp4ij/lsp/} (#2588), with the language servers of the projects and of the IDE which a test registers, which
 * are removed after it.
 */
public abstract class ProjectLanguageServersTestCase extends LSPCodeInsightFixtureTestCase {

    protected static final String PATTERN = "*.pls";

    protected Disposable otherProjectLifetime;
    protected Project otherProject;
    private final List<MockLanguageServer> mockServers = new ArrayList<>();
    private final List<LanguageServerDefinition> ideServers = new ArrayList<>();
    protected final List<ProjectUserDefinedLanguageServerDefinition> projectServers = new ArrayList<>();

    protected ProjectLanguageServersTestCase() {
        // The language server of the fixture, a language server of a plugin, serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        otherProjectLifetime = Disposer.newDisposable();
        otherProject = PlatformTestUtil.loadAndOpenProject(
                FileUtil.createTempDirectory("otherProject", null, true).toPath(), otherProjectLifetime);
        LanguageServiceAccessor.getInstance(getProject());
        LanguageServiceAccessor.getInstance(otherProject);
        waitForTheLoadOfItsFolder(getProject());
        waitForTheLoadOfItsFolder(otherProject);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            mockServers.forEach(MockLanguageServer::waitBeforeTearDown);
            for (var projectServer : projectServers) {
                // None for a project which a test closed
                var servers = ProjectLanguageServers.getInstanceIfCreated(projectServer.getProject());
                if (servers != null) {
                    servers.unregister(projectServer);
                }
            }
            for (var ideServer : ideServers) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), ideServer);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            try {
                Disposer.dispose(otherProjectLifetime);
            } finally {
                try {
                    // The fixture deletes the folder of the project then, whose files the IDE may still be writing
                    waitForTheWritesOfSavedDocuments(getProject());
                } catch (Throwable e) {
                    addSuppressedException(e);
                }
                super.tearDown();
            }
        }
    }

    protected @NotNull Project getProject() {
        return myFixture.getProject();
    }

    protected @NotNull MockLanguageServer newMockServer() {
        var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
        mockServers.add(server);
        return server;
    }

    protected @NotNull ProjectUserDefinedLanguageServerDefinition registerProjectServer(@NotNull String serverId) {
        return registerProjectServer(getProject(), serverId, newMockServer());
    }

    /**
     * Registers a language server of the given project with the given id, whose connection is the given mock, with the
     * mapping of {@link #PATTERN}, through the registry, which gives it to its project.
     */
    protected @NotNull ProjectUserDefinedLanguageServerDefinition registerProjectServer(@NotNull Project project,
                                                                                       @NotNull String serverId,
                                                                                       @NotNull MockLanguageServer server) {
        return registerProjectServer(newProjectServer(project, model(serverId, PATTERN), folder(project, "project-server"), server));
    }

    protected @NotNull ProjectUserDefinedLanguageServerDefinition registerProjectServer(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        LanguageServersRegistry.getInstance().addServerDefinition(projectServer.getProject(), projectServer, null);
        assertSame(projectServer, ProjectLanguageServers.getInstance(projectServer.getProject())
                .getServerDefinition(projectServer.getId()));
        projectServers.add(projectServer);
        return projectServer;
    }

    /**
     * Returns a language server of the given project, of the given model and folder, whose connection is the given
     * mock, without registering it.
     */
    protected static @NotNull ProjectUserDefinedLanguageServerDefinition newProjectServer(@NotNull Project project,
                                                                                         @NotNull ProjectLanguageServerModel model,
                                                                                         @NotNull Path folder,
                                                                                         @NotNull MockLanguageServer server) {
        return new ProjectUserDefinedLanguageServerDefinition(project, model, folder) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(server);
            }
        };
    }

    protected @NotNull UserDefinedLanguageServerDefinition addIdeServer(@NotNull String serverId, @NotNull String name) {
        return addIdeServer(serverId, name, PATTERN, newMockServer());
    }

    /**
     * Adds a user-defined language server of the IDE with the given id and name, whose connection is the given mock,
     * with the mapping of the given pattern.
     */
    protected @NotNull UserDefinedLanguageServerDefinition addIdeServer(@NotNull String serverId,
                                                                        @NotNull String name,
                                                                        @NotNull String pattern,
                                                                        @NotNull MockLanguageServer server) {
        return addIdeServer(serverId, name, mappings(pattern), server);
    }

    /**
     * Adds a user-defined language server of the IDE with the given id and name, whose connection is the given mock,
     * with the given mappings.
     */
    protected @NotNull UserDefinedLanguageServerDefinition addIdeServer(@NotNull String serverId,
                                                                        @NotNull String name,
                                                                        @NotNull List<ServerMappingSettings> mappings,
                                                                        @NotNull MockLanguageServer server) {
        var ideServer = new UserDefinedLanguageServerDefinition(serverId, null, name, null, null, "ide-server", null,
                Map.of(), true, null, true, null, null, null, "{}", null, null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(server);
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), ideServer, mappings);
        ideServers.add(ideServer);
        return ideServer;
    }

    protected static @NotNull Path folder(@NotNull Project project, @NotNull String name) {
        return Path.of(project.getBasePath(), ".lsp4ij", "lsp", name);
    }

    protected static @NotNull ProjectLanguageServerModel model(@NotNull String serverId, @NotNull String pattern) {
        return new ProjectLanguageServerModel(serverId, "Project server", null, null, "project-server", null,
                UserDefinedTransport.STDIO, List.of(), List.of(), mappings(pattern), List.of(), true, null, null, null,
                null, "{}", null, null, null, null, null);
    }

    protected static @NotNull List<ServerMappingSettings> mappings(@NotNull String pattern) {
        return List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), null));
    }

    /**
     * Asserts that the given write wrote the folder of the given language server, which then has the revision of its
     * folder which is on disk.
     */
    protected static void assertWritten(@NotNull ProjectUserDefinedLanguageServerDefinition definition,
                                        @NotNull ProjectLanguageServers.WriteResult write) {
        assertEquals(ProjectLanguageServers.WriteResult.WRITTEN, write);
        ProjectServerTestSupport.assertRevisionOnDisk(definition.getRevision(), definition.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    protected static @NotNull String kindOf(@NotNull LanguageServerDefinition server) {
        return server instanceof ProjectUserDefinedLanguageServerDefinition ? "project" : "IDE";
    }

    /**
     * Records the events which the listeners of the registry hear, until the end of the test.
     */
    protected @NotNull List<String> recordApplicationEvents() {
        List<String> events = new CopyOnWriteArrayList<>();
        var listener = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                events.add("added " + event.serverDefinitions);
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                events.add("removed " + event.serverDefinitions);
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                events.add("changed " + event.serverDefinition);
            }
        };
        LanguageServersRegistry.getInstance().addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(),
                () -> LanguageServersRegistry.getInstance().removeLanguageServerDefinitionListener(listener));
        return events;
    }

    /**
     * Waits until a language server of the given definition in the given project has opened the given file.
     */
    protected static void waitUntilConnected(@NotNull Project project,
                                             @NotNull VirtualFile file,
                                             @NotNull LanguageServerDefinition definition,
                                             @NotNull String message) {
        PlatformTestUtil.waitWithEventsDispatching(message, () -> getServers(project, definition).stream()
                .anyMatch(server -> server.isConnectedTo(server.toUri(file))), SERVER_START_TIMEOUT_SECONDS);
    }

    protected static @NotNull List<LanguageServerWrapper> getServers(@NotNull Project project,
                                                                     @NotNull LanguageServerDefinition definition) {
        return LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                .filter(server -> server.getServerDefinition() == definition)
                .toList();
    }

    /**
     * A listener which hears nothing unless a test overrides it.
     */
    protected static class RecordingListener implements LanguageServerDefinitionListener {
        @Override
        public void handleAdded(@NotNull LanguageServerAddedEvent event) {
        }

        @Override
        public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
        }

        @Override
        public void handleChanged(@NotNull LanguageServerChangedEvent event) {
        }
    }
}
