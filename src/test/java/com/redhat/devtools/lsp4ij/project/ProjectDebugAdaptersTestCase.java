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

import com.intellij.execution.RunManager;
import com.intellij.execution.RunnerAndConfigurationSettings;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheLoadOfItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheWritesOfSavedDocuments;

/**
 * Two open projects, this one, A, and another one, B, for the debug adapters which a project shares in
 * {@code .lsp4ij/dap/} (#2588), with the debug adapters of the projects and of the IDE, and the run configurations,
 * which a test registers, which are removed after it.
 */
public abstract class ProjectDebugAdaptersTestCase extends LSPCodeInsightFixtureTestCase {

    protected static final String EXTENSION = "pdap";
    protected static final String PATTERN = "*." + EXTENSION;
    protected static final String LAUNCH = """
            {
              "request": "launch",
              "program": "${file}"
            }""";

    protected Disposable otherProjectLifetime;
    protected Project otherProject;
    // The pages and editors which a test opens, which are disposed while the projects are open
    protected Disposable viewsLifetime;
    private final List<DebugAdapterServerDefinition> ideAdapters = new ArrayList<>();
    protected final List<ProjectUserDefinedDebugAdapterServerDefinition> projectAdapters = new ArrayList<>();
    private final List<RunnerAndConfigurationSettings> runConfigurations = new ArrayList<>();

    protected ProjectDebugAdaptersTestCase() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        viewsLifetime = Disposer.newDisposable();
        otherProjectLifetime = Disposer.newDisposable();
        otherProject = PlatformTestUtil.loadAndOpenProject(
                FileUtil.createTempDirectory("otherProject", null, true).toPath(), otherProjectLifetime);
        waitForTheLoadOfItsFolder(getProject());
        waitForTheLoadOfItsFolder(otherProject);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // While the projects are open: a computation of a page in the background which ends once its project is
            // closed fails the test
            Disposer.dispose(viewsLifetime);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        }
        try {
            for (var settings : runConfigurations) {
                var project = settings.getConfiguration().getProject();
                if (!project.isDisposed()) {
                    RunManager.getInstance(project).removeConfiguration(settings);
                }
            }
            for (var projectAdapter : projectAdapters) {
                // None for a project which a test closed
                var adapters = ProjectDebugAdapters.getInstanceIfCreated(projectAdapter.getProject());
                if (adapters != null) {
                    adapters.unregister(projectAdapter);
                }
            }
            for (var ideAdapter : ideAdapters) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(ideAdapter);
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

    protected @NotNull ProjectUserDefinedDebugAdapterServerDefinition registerProjectAdapter(@NotNull String serverId) {
        return registerProjectAdapter(getProject(), serverId);
    }

    /**
     * Registers a debug adapter of the given project with the given id, with the mapping of {@link #PATTERN}, through
     * the manager, which gives it to its project.
     */
    protected @NotNull ProjectUserDefinedDebugAdapterServerDefinition registerProjectAdapter(@NotNull Project project,
                                                                                            @NotNull String serverId) {
        return registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(project, model(serverId),
                folder(project, "project-adapter")));
    }

    protected @NotNull ProjectUserDefinedDebugAdapterServerDefinition registerProjectAdapter(
            @NotNull ProjectUserDefinedDebugAdapterServerDefinition projectAdapter) {
        DebugAdapterManager.getInstance().addDebugAdapterServer(projectAdapter);
        assertSame(projectAdapter, ProjectDebugAdapters.getInstance(projectAdapter.getProject())
                .getDebugAdapterServer(projectAdapter.getId()));
        projectAdapters.add(projectAdapter);
        return projectAdapter;
    }

    /**
     * Adds a user-defined debug adapter of the IDE with the given id and name, with the mapping of {@link #PATTERN}.
     */
    protected @NotNull UserDefinedDebugAdapterServerDefinition addIdeAdapter(@NotNull String serverId,
                                                                            @NotNull String name) {
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(serverId, name, "ide-adapter", List.of(),
                mappings(PATTERN));
        ideAdapter.setLaunchConfigurations(List.of(
                new LaunchConfiguration("ide_launch", "IDE launch", LAUNCH, DebugMode.LAUNCH)));
        return addIdeAdapter(ideAdapter);
    }

    protected <T extends DebugAdapterServerDefinition> @NotNull T addIdeAdapter(@NotNull T ideAdapter) {
        DebugAdapterManager.getInstance().addDebugAdapterServer(ideAdapter);
        ideAdapters.add(ideAdapter);
        return ideAdapter;
    }

    /**
     * Adds a DAP run configuration of the given project, which refers to the debug adapter of the given id, to its
     * run configurations.
     */
    protected @NotNull DAPRunConfiguration addRunConfiguration(@NotNull Project project,
                                                               @NotNull String name,
                                                               @NotNull String serverId) {
        var runManager = RunManager.getInstance(project);
        var settings = runManager.createConfiguration(name, dapFactory());
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(serverId);
        runManager.addConfiguration(settings);
        runConfigurations.add(settings);
        return configuration;
    }

    /**
     * Adds the given DAP run configuration of its project, which refers to the debug adapter of the given id, to its
     * run configurations, as a subclass which a test makes fail.
     */
    protected <T extends DAPRunConfiguration> @NotNull T addRunConfiguration(@NotNull T configuration,
                                                                            @NotNull String serverId) {
        var runManager = RunManager.getInstance(configuration.getProject());
        var settings = runManager.createConfiguration(configuration, dapFactory());
        configuration.setServerId(serverId);
        runManager.addConfiguration(settings);
        runConfigurations.add(settings);
        return configuration;
    }

    /**
     * Returns the factory of the DAP run configurations.
     */
    protected static @NotNull ConfigurationFactory dapFactory() {
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull("the DAP run configurations are registered", type);
        return type.getConfigurationFactories()[0];
    }

    protected static @NotNull Path folder(@NotNull Project project, @NotNull String name) {
        return Path.of(project.getBasePath(), ".lsp4ij", "dap", name);
    }

    /**
     * Returns the model of a debug adapter with the given id, the mapping of {@link #PATTERN} and one launch
     * configuration, whose id, as one of a debug adapter of the IDE, isn't the name of its file in a folder.
     */
    protected static @NotNull ProjectDebugAdapterModel model(@NotNull String serverId) {
        return new ProjectDebugAdapterModel(serverId, "Project adapter", null, null, "project-adapter",
                UserDefinedTransport.STDIO, 0, null, mappings(PATTERN), List.of(),
                List.of(new LaunchConfiguration("project_launch", "Project launch", LAUNCH, DebugMode.LAUNCH)),
                null, null, false, null, null, null);
    }

    protected static @NotNull List<ServerMappingSettings> mappings(@NotNull String pattern) {
        return List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), null));
    }

    /**
     * Asserts that the given write wrote the folder of the given debug adapter, which then has the revision of its
     * folder which is on disk.
     */
    protected static void assertWritten(@NotNull ProjectUserDefinedDebugAdapterServerDefinition definition,
                                        @NotNull ProjectDebugAdapters.WriteResult write) {
        assertEquals(ProjectDebugAdapters.WriteResult.WRITTEN, write);
        ProjectServerTestSupport.assertRevisionOnDisk(definition.getRevision(), definition.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
    }

    protected static @NotNull String kindOf(@NotNull DebugAdapterServerDefinition adapter) {
        return adapter instanceof ProjectUserDefinedDebugAdapterServerDefinition ? "project" : "IDE";
    }

    /**
     * Records the events which the listeners of the manager hear, until the end of the test.
     */
    protected @NotNull List<String> recordApplicationEvents() {
        List<String> events = new CopyOnWriteArrayList<>();
        var listener = new RecordingListener(events);
        DebugAdapterManager.getInstance().addDebugAdapterServerListener(listener);
        Disposer.register(getTestRootDisposable(),
                () -> DebugAdapterManager.getInstance().removeDebugAdapterServerListener(listener));
        return events;
    }

    /**
     * Records the events which the listeners of the debug adapters of the given project hear.
     */
    protected static @NotNull List<String> recordProjectEvents(@NotNull Project project) {
        List<String> events = new CopyOnWriteArrayList<>();
        ProjectDebugAdapters.getInstance(project).addDebugAdapterServerListener(new RecordingListener(events));
        return events;
    }

    /**
     * A listener which records each debug adapter of an event, by its kind.
     */
    private record RecordingListener(@NotNull List<String> events) implements DebugAdapterServerListener {
        @Override
        public void handleAdded(@NotNull AddedEvent event) {
            event.serverDefinitions.forEach(adapter -> events.add("added " + kindOf(adapter)));
        }

        @Override
        public void handleRemoved(@NotNull RemovedEvent event) {
            event.serverDefinitions.forEach(adapter -> events.add("removed " + kindOf(adapter)));
        }

        @Override
        public void handleChanged(@NotNull ChangedEvent event) {
            events.add("changed " + kindOf(event.serverDefinition));
        }
    }

    /**
     * A debug adapter of a plugin, which its extension point brings, whose id a debug adapter of a project can't have.
     */
    protected static final class PluginAdapter extends DebugAdapterServerDefinition {

        PluginAdapter() {
            this("com.example.plugin.projectAdaptersTest");
        }

        PluginAdapter(@NotNull String id) {
            super(id, "Plugin adapter");
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            return new DebugAdapterDescriptorFactory() {
            };
        }

        @Override
        protected @Nullable List<ServerMapping> getServerMappings() {
            return List.of();
        }
    }
}
