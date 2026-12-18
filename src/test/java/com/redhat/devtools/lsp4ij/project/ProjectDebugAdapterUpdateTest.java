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

import com.google.gson.JsonParser;
import com.intellij.execution.RunManager;
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager.UpdateDebugAdapterServerRequest;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerView;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters.WriteResult;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;

/**
 * An update of a debug adapter which a project shares (#2588) reaches its folder, its own getters, the run
 * configurations and Debug from a file of its project, with one change which the listeners of its project hear of; and
 * the page and the installer of a debug adapter of the IDE work as they did.
 */
public class ProjectDebugAdapterUpdateTest extends ProjectDebugAdaptersTestCase {

    public void testAnUpdateOfEachSettingReachesTheFolderAndTheRunConfigurations() throws Exception {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var attachRun = addRunConfiguration(getProject(), "Attach run", projectAdapter.getId());
        attachRun.setDebugMode(DebugMode.ATTACH);
        var mappings = mappings("*.other");

        var event = DebugAdapterManager.getInstance().updateServerDefinition(new UpdateDebugAdapterServerRequest(
                projectAdapter, "Renamed", "https://example.org/adapter", Map.of(), true, "project-adapter --renamed",
                5000, "listening", List.of(), mappings, null, "192.0.2.1", "5005", true, "{\"name\": \"Installer\"}",
                UserDefinedTransport.STDIO), true);

        assertNotNull(event);
        assertTrue(event.nameChanged);
        assertTrue(event.commandChanged);
        assertTrue(event.waitForTimeoutChanged);
        assertTrue(event.debugServerReadyPatternChanged);
        assertTrue(event.mappingsChanged);
        assertEquals("Renamed", projectAdapter.getDisplayName());
        assertEquals("https://example.org/adapter", projectAdapter.getUrl());
        assertEquals("project-adapter --renamed", projectAdapter.getCommandLine());
        assertEquals(5000, projectAdapter.getConnectTimeout());
        assertEquals("listening", projectAdapter.getDebugServerReadyPattern());
        assertEquals("192.0.2.1", projectAdapter.getAttachAddress());
        assertEquals("5005", projectAdapter.getAttachPort());
        assertTrue(projectAdapter.isAttachStartServer());
        var installer = JsonParser.parseString("{\"name\": \"Installer\"}");
        assertEquals(installer, JsonParser.parseString(projectAdapter.getInstallerConfiguration()));
        assertEquals(mappings, projectAdapter.getModel().mappings());
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectAdapter.getFolder());
        assertNotNull(folder);
        var read = new DebugAdapterFolderReader().read(folder);
        assertEquals("Renamed", read.name());
        assertEquals("https://example.org/adapter", read.url());
        assertEquals("project-adapter --renamed", read.command());
        assertEquals(5000, read.connectTimeout());
        assertEquals("listening", read.debugServerReadyPattern());
        assertEquals(mappings, read.mappings());
        assertEquals("192.0.2.1", read.attachAddress());
        assertEquals("5005", read.attachPort());
        assertTrue(read.attachStartServer());
        assertEquals(installer, JsonParser.parseString(read.installerConfiguration()));
        assertEquals("the run configuration attaches to the new address", "192.0.2.1", attachRun.getAttachAddress());
        assertEquals("5005", attachRun.getAttachPort());
    }

    public void testAnApplyTellsTheListenersOfItsProjectOnceAndThoseOfTheManagerNothing() throws Exception {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var applicationEvents = recordApplicationEvents();
        List<DebugAdapterServerListener.ChangedEvent> changes = new CopyOnWriteArrayList<>();
        ProjectDebugAdapters.getInstance(getProject()).addDebugAdapterServerListener(new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
                changes.add(event);
            }
        });
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        view.setInstallerConfiguration("{\"name\": \"Installer\"}");

        view.apply();
        dispatchTheEventsQueuedSoFar();

        assertEquals(changes.toString(), 1, changes.size());
        assertSame(projectAdapter, changes.get(0).serverDefinition);
        assertTrue(changes.get(0).commandChanged);
        assertEquals(List.of(), applicationEvents);
    }

    public void testThePageOfAnIdeAdapterStillSavesItsEnvironmentVariables() throws Exception {
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        var view = new DebugAdapterServerView(ideAdapter, null, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        var fields = UIUtil.findComponentsOfType(view.getComponent(), EnvironmentVariablesComponent.class);
        assertEquals(1, fields.size());
        assertTrue("the page shows the environment variables of a debug adapter of the IDE", fields.get(0).isVisible());

        view.setEnvData(EnvironmentVariablesData.create(Map.of("IDE_ONLY", "1"), false));
        assertTrue(view.isModified());
        view.apply();

        assertEquals(Map.of("IDE_ONLY", "1"), ideAdapter.getUserEnvironmentVariables());
        assertFalse(ideAdapter.isIncludeSystemEnvironmentVariables());
        var settings = UserDefinedDebugAdapterStore.of(ideAdapter).getItemSettings(ideAdapter.getId());
        assertNotNull(settings);
        assertEquals(Map.of("IDE_ONLY", "1"), settings.getUserEnvironmentVariables());
        assertFalse(view.isModified());
    }

    public void testTwoDebugConfigurationsOfOneIdKeepTheRunConfigurationOnTheFirstOne() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("same");
        // As two debug configurations which a debug adapter of the IDE had, of the same id and of different content:
        // the run configuration used the first one
        String first = "{\"request\": \"launch\", \"first\": true}";
        String second = "{\"request\": \"launch\", \"second\": true}";
        var model = projectAdapter.getModel().toBuilder()
                .launchConfigurations(List.of(
                        new LaunchConfiguration("same", "First", first, DebugMode.LAUNCH),
                        new LaunchConfiguration("same", "Second", second, DebugMode.LAUNCH)))
                .build();

        assertWritten(projectAdapter, adapters.write(projectAdapter, model));

        String firstFile = projectAdapter.getLaunchConfigurations().get(0).getId();
        assertFalse(firstFile.equals(projectAdapter.getLaunchConfigurations().get(1).getId()));
        assertEquals("the run configuration refers to the file of the first one", firstFile,
                usesIt.getDebugConfigurationId());
        assertEquals(first, usesIt.getDapParameters());
    }

    public void testARunConfigurationWithAnIdInEachDebugModeFollowsEachOne() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String attach = "{\"request\": \"attach\"}";
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()).toBuilder()
                        .launchConfigurations(List.of(
                                new LaunchConfiguration("project_launch", "Project launch", LAUNCH, DebugMode.LAUNCH),
                                new LaunchConfiguration("project_attach", "Project attach", attach,
                                        DebugMode.ATTACH)))
                        .build(),
                folder(getProject(), "both-modes")));
        // As a preset of a plugin, or a run configuration of an earlier LSP4IJ, stores both
        var both = addRunConfiguration(getProject(), "Both", projectAdapter.getId());
        both.setDebugMode(DebugMode.LAUNCH);
        both.setDebugConfigurationId("project_launch");
        both.setDebugMode(DebugMode.ATTACH);
        both.setDebugConfigurationId("project_attach");
        // One which refers to the first debug configuration of its debug mode
        var first = addRunConfiguration(getProject(), "First", projectAdapter.getId());

        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));

        assertEquals("attach.json", both.getDebugConfigurationId());
        both.setDebugMode(DebugMode.LAUNCH);
        assertEquals("launch.json", both.getDebugConfigurationId());
        assertEquals("an empty id stays empty", "", first.getDebugConfigurationId());
        first.setDebugMode(DebugMode.ATTACH);
        assertEquals("", first.getDebugConfigurationId());
    }

    public void testMappingsChangedByAnUpdateDebugTheirFilesInTheProjectOnly() throws Exception {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        VirtualFile other = myFixture.getTempDirFixture().createFile("main.other", "");
        VirtualFile before = myFixture.getTempDirFixture().createFile("main." + EXTENSION, "");
        var manager = DebugAdapterManager.getInstance();
        assertFalse(manager.isDebuggableFile(other, getProject()));

        assertNotNull(manager.updateServerDefinition(new UpdateDebugAdapterServerRequest(projectAdapter,
                projectAdapter.getDisplayName(), null, Map.of(), true, projectAdapter.getCommandLine(), 0, null,
                List.of(), mappings("*.other"), null, null, null, false, null, UserDefinedTransport.STDIO), true));

        assertTrue(manager.isDebuggableFile(other, getProject()));
        assertEquals(projectAdapter.getId(), debugFromAFile(getProject(), other).getServerId());
        assertFalse("nor do the files of its mappings before", manager.isDebuggableFile(before, getProject()));
        assertFalse("nor in the other project", manager.isDebuggableFile(other, otherProject));
    }

    public void testTheSameCommandOfAnInstallerOfAnIdeAdapterIsStillStoredAndTold() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        var events = recordApplicationEvents();
        var updater = new UICommandLineUpdater(ideAdapter);

        // As when the installer runs again
        updater.setCommandLine("installed-adapter");
        updater.setCommandLine("installed-adapter");

        assertEquals("the IDE tells each one, as it did", List.of("changed IDE", "changed IDE"), events);
        var settings = UserDefinedDebugAdapterStore.of(ideAdapter).getItemSettings(serverId);
        assertNotNull(settings);
        assertEquals("installed-adapter", settings.getCommandLine());
        assertEquals("installed-adapter", ideAdapter.getCommandLine());
    }

    private @NotNull DebugAdapterServerView openView(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        var view = new DebugAdapterServerView(adapter, null, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        return view;
    }

    /**
     * Returns the run configuration which Debug from a file makes for the given file in the given project.
     */
    private static @NotNull DAPRunConfiguration debugFromAFile(@NotNull Project project, @NotNull VirtualFile file) {
        var configuration = (DAPRunConfiguration) RunManager.getInstance(project).createConfiguration("test",
                dapFactory()).getConfiguration();
        assertTrue("a debug adapter debugs " + file.getName(),
                DebugAdapterManager.getInstance().prepareConfiguration(configuration, file, project));
        return configuration;
    }

    public void testAFailedResultAndOnlyItHasAFailure() {
        var failure = new FolderWriteFailure(FolderWriteFailure.Kind.OTHER, "Disk full", List.of());

        assertThrows(IllegalArgumentException.class, () -> new ProjectDebugAdapters.UpdateResult(
                ProjectDebugAdapters.WriteResult.FAILED, null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectDebugAdapters.UpdateResult(
                ProjectDebugAdapters.WriteResult.WRITTEN, null, failure));
        assertSame(failure, new ProjectDebugAdapters.UpdateResult(ProjectDebugAdapters.WriteResult.FAILED, null,
                failure).failure());
    }

    public void testAWrittenResultAndOnlyItHasARevision() {
        var revision = new FolderRevision(true, Map.of());

        assertThrows(IllegalArgumentException.class, () -> new ProjectDebugAdapters.UpdateResult(
                ProjectDebugAdapters.WriteResult.WRITTEN, null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectDebugAdapters.UpdateResult(
                ProjectDebugAdapters.WriteResult.UNREGISTERED_AFTER_WRITE, null, null, revision));
        assertSame(revision, new ProjectDebugAdapters.UpdateResult(ProjectDebugAdapters.WriteResult.WRITTEN, null,
                null, revision).revision());
    }
}
