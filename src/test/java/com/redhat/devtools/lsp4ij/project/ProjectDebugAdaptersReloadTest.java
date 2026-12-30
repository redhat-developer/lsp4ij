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

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener.ChangedEvent;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters.WriteResult;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader.LoadState;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Level;

import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertNoReload;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertRevisionOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.conflict;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.countReloads;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.loadTheChanges;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordLogs;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refreshItsFolder;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

/**
 * The debug adapters of the folder {@code .lsp4ij} of a project load again once their files change (G16 of #2588), as
 * after a pull, which the tests make with the files on disk and a refresh of the VFS, or after the undo of a write: each
 * one is updated in place, so that the run configurations which use it keep it, and those which refer to a debug
 * configuration whose file has another name now follow it, as they do after a write.
 */
public class ProjectDebugAdaptersReloadTest extends ProjectDebugAdaptersTestCase {

    private static final String LAUNCH_FILE = "launch.json";

    public void testAPulledDebugAdapterIsUpdatedInPlaceForItsRunConfigurations() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String adapterId = UUID.randomUUID().toString();
        Path folderPath = writeFolder(adapterId);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        // As the load of the project registers it
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        var usesIt = addRunConfiguration(getProject(), "Uses it", adapterId);
        usesIt.setDebugConfigurationId(LAUNCH_FILE);
        var untouched = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folder(getProject(), "untouched-adapter")));
        assertEquals(WriteResult.WRITTEN, adapters.write(untouched, untouched.getModel()));
        waitForTheDisk(untouched);
        var untouchedModel = untouched.getModel();
        var changes = recordChanges();
        var projectEvents = recordProjectEvents(getProject());
        var applicationEvents = recordApplicationEvents();
        var reloads = countReloads(getProject(), getTestRootDisposable());

        setCommand(folderPath.resolve(TEMPLATE_FILE_NAME), "project-adapter --pulled");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals(1, reloads.get());
        assertSame("the debug adapter must be updated in place", projectAdapter, adapters.getDebugAdapterServer(adapterId));
        assertEquals("project-adapter --pulled", projectAdapter.getCommandLine());
        assertEquals("project-adapter --pulled", projectAdapter.getModel().command());
        assertEquals("one change, and no removal, which a debug session would hear of", List.of("changed project"),
                projectEvents);
        assertEquals(1, changes.size());
        assertSame("the untouched debug adapter must not be told", projectAdapter, changes.get(0).serverDefinition);
        assertSame(untouchedModel, untouched.getModel());
        assertTrue(changes.get(0).commandChanged);
        assertFalse("the debug configurations didn't change", changes.get(0).launchConfigurationsContentChanged);
        assertFalse(changes.get(0).nameChanged);
        assertEquals("the listeners of the manager never hear of a debug adapter of the project", List.of(),
                applicationEvents);
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        assertSame("the run configuration must start the debug adapter which loaded again", projectAdapter,
                serverOfTheRun(usesIt));
    }

    public void testADebugConfigurationWhoseFileWasRenamedKeepsItsRunConfigurations() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        var projectEvents = recordProjectEvents(getProject());

        // A teammate renamed the file of the debug configuration, whose name stays
        String renamed = "launch.Project launch.json";
        Files.move(projectAdapter.getFolder().resolve(LAUNCH_FILE), projectAdapter.getFolder().resolve(renamed));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals(List.of(renamed), idsOf(projectAdapter));
        assertEquals("the run configuration must follow the file of its debug configuration", renamed,
                usesIt.getDebugConfigurationId());
        assertEquals(List.of("changed project"), projectEvents);
    }

    public void testARunConfigurationWhichARenameFailedForFollowsTheRenamesWhichCameSince() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var other = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folder(getProject(), "other-adapter")));
        assertEquals(WriteResult.WRITTEN, adapters.write(other, other.getModel()));
        waitForTheDisk(other);
        // A run configuration which can't be renamed while it fails, as one which a plugin keeps, which still refers to
        // the debug configuration by its id
        var failing = new AtomicBoolean(true);
        var usesIt = addRunConfiguration(failingRename("Uses it", failing), projectAdapter.getId());
        usesIt.setDebugConfigurationId(LAUNCH_FILE);
        Path folder = projectAdapter.getFolder();

        // A teammate renamed the file of the debug configuration, whose rename fails for the run configuration
        Files.move(folder.resolve(LAUNCH_FILE), folder.resolve("launch.Renamed.json"));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        // And again, which renames nothing that the run configuration refers to
        Files.move(folder.resolve("launch.Renamed.json"), folder.resolve("launch.Renamed again.json"));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        // A change of another folder, which only formats it, once the rename can succeed: the step runs again
        failing.set(false);
        Path otherTemplate = other.getFolder().resolve(TEMPLATE_FILE_NAME);
        Files.writeString(otherTemplate, "\n" + Files.readString(otherTemplate));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals(List.of("launch.Renamed again.json"), idsOf(projectAdapter));
        assertEquals("the run configuration must follow the file of its debug configuration to its last name",
                "launch.Renamed again.json", usesIt.getDebugConfigurationId());
    }

    public void testARunConfigurationWhichARenameFailedForFollowsTheRenameOfAWrite() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        Path folder = projectAdapter.getFolder();
        // Neither on Windows, which refuses the name of the file
        if (!folder.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            return;
        }
        var failing = new AtomicBoolean(true);
        var usesIt = addRunConfiguration(failingRename("Uses it", failing), projectAdapter.getId());
        usesIt.setDebugConfigurationId(LAUNCH_FILE);
        // A teammate gave the file of the debug configuration a name which another OS refuses, whose rename fails for
        // the run configuration
        Files.move(folder.resolve(LAUNCH_FILE), folder.resolve("launch.a:b.json"));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());

        // A save, which gives the file a name which every OS takes, the one it had
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        assertEquals(List.of(LAUNCH_FILE), idsOf(projectAdapter));
        // A change which only formats the folder, once the rename can succeed: the step runs again
        failing.set(false);
        Path template = folder.resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals(List.of(LAUNCH_FILE), idsOf(projectAdapter));
        assertEquals("the run configuration must refer to the name which the save gave the file", LAUNCH_FILE,
                usesIt.getDebugConfigurationId());
    }

    public void testARunConfigurationWhichARenameRenamedIsNotRenamedAgainWhenTheStepRunsForAnother() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        Path folder = projectAdapter.getFolder();
        var renamed = addRunConfiguration(getProject(), "Renamed", projectAdapter.getId());
        renamed.setDebugConfigurationId(LAUNCH_FILE);
        var failing = new AtomicBoolean(true);
        var usesIt = addRunConfiguration(failingRename("Uses it", failing), projectAdapter.getId());
        usesIt.setDebugConfigurationId(LAUNCH_FILE);
        // A teammate renamed the file of the debug configuration, whose rename fails for one run configuration
        Files.move(folder.resolve(LAUNCH_FILE), folder.resolve("launch.Renamed.json"));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals("launch.Renamed.json", renamed.getDebugConfigurationId());
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        // And added another debug configuration, in a file of the name which the renamed one had, which the user then
        // chose for the run configuration which the rename renamed
        var other = JsonParser.parseString(Files.readString(folder.resolve("launch.Renamed.json"))).getAsJsonObject();
        other.addProperty("name", "Another");
        Files.writeString(folder.resolve(LAUNCH_FILE), other.toString());
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(List.of("launch.Renamed.json", LAUNCH_FILE), idsOf(projectAdapter).stream().sorted().toList());
        renamed.setDebugConfigurationId(LAUNCH_FILE);

        // A change which only formats the folder, once the rename can succeed: the step runs again
        failing.set(false);
        Path template = folder.resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals("the run configuration which the rename failed for must follow the renamed file",
                "launch.Renamed.json", usesIt.getDebugConfigurationId());
        assertEquals("the run configuration which the rename renamed must keep the debug configuration of its choice",
                LAUNCH_FILE, renamed.getDebugConfigurationId());
    }

    public void testAWriteWhichARenameOfARunConfigurationFailsForIsWrittenAndRenamesItAtTheNextReload()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var failing = new AtomicBoolean(true);
        var usesIt = addRunConfiguration(failingRename("Uses it", failing), projectAdapter.getId());
        usesIt.setDebugConfigurationId(LAUNCH_FILE);
        Path folder = projectAdapter.getFolder();
        // A teammate renamed the file of the debug configuration, whose rename fails for the run configuration
        Files.move(folder.resolve(LAUNCH_FILE), folder.resolve("launch.Renamed.json"));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        var logs = recordLogs(ProjectDebugAdapters.class, getTestRootDisposable());

        // Apply, whose write runs the step again, which still fails once the debug adapter took what it wrote
        assertWritten(projectAdapter, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --applied").build()));

        assertEquals("project-adapter --applied", projectAdapter.getCommandLine());
        var errors = logs.stream().filter(log -> log.getLevel() == Level.SEVERE).toList();
        assertEquals("the failure must be logged as a bug", 1, errors.size());
        assertEquals("The rename failed", errors.get(0).getThrown().getMessage());
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        // A change which only formats the folder, once the rename can succeed: the step runs again
        failing.set(false);
        Path template = folder.resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals("the run configuration must follow the renamed file once the step runs again",
                "launch.Renamed.json", usesIt.getDebugConfigurationId());
    }

    public void testARunConfigurationWhichARenameFailedForKeepsTheDebugConfigurationWhichTheUserChoseForItSince()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path folder = projectAdapter.getFolder();
        Files.writeString(folder.resolve("launch.Other.json"), "{\"name\": \"Other\", \"request\": \"launch\"}");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(List.of("launch.Other.json", LAUNCH_FILE), idsOf(projectAdapter).stream().sorted().toList());
        var failing = new AtomicBoolean(true);
        var usesIt = addRunConfiguration(failingRename("Uses it", failing), projectAdapter.getId());
        usesIt.setDebugConfigurationId(LAUNCH_FILE);
        // A teammate renamed the files of both debug configurations, whose rename fails for the run configuration
        Files.move(folder.resolve(LAUNCH_FILE), folder.resolve("launch.Renamed.json"));
        Files.move(folder.resolve("launch.Other.json"), folder.resolve("launch.Other renamed.json"));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        // And added another debug configuration, in a file of the name which the other one had, which the user then
        // chose for the run configuration
        Files.writeString(folder.resolve("launch.Other.json"), "{\"name\": \"Another\", \"request\": \"launch\"}");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals(List.of("launch.Other renamed.json", "launch.Other.json", "launch.Renamed.json"),
                idsOf(projectAdapter).stream().sorted().toList());
        usesIt.setDebugConfigurationId("launch.Other.json");

        // A change which only formats the folder, once the rename can succeed: the step runs again
        failing.set(false);
        Path template = folder.resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals("the run configuration must keep the debug configuration which the user chose for it",
                "launch.Other.json", usesIt.getDebugConfigurationId());
    }

    /**
     * Returns a run configuration of the given name whose rename fails while the given flag is set, if it renames the
     * launch debug configuration which it refers to, as one which a plugin keeps.
     */
    private @NotNull DAPRunConfiguration failingRename(@NotNull String name, @NotNull AtomicBoolean failing) {
        return new DAPRunConfiguration(getProject(), dapFactory(), name) {
            @Override
            public void renameDebugConfigurationIds(@NotNull DebugAdapterServerDefinition debugAdapter,
                                                    @NotNull Map<DebugMode, Map<String, String>> configurationIds) {
                if (failing.get() && configurationIds.getOrDefault(DebugMode.LAUNCH, Map.of())
                        .containsKey(getDebugConfigurationId())) {
                    throw new IllegalStateException("The rename failed");
                }
                super.renameDebugConfigurationIds(debugAdapter, configurationIds);
            }
        };
    }

    public void testAListenerWhichCancelsWhatItDoesLetsTheOthersHearOfTheChange() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
                if (cancelling.get()) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
                if (cancelling.get()) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
            }
        };
        // The one which cancels first
        adapters.addDebugAdapterServerListener(cancels);
        try {
            var events = recordProjectEvents(getProject());
            var projectAdapter = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                    model(UUID.randomUUID().toString()), folder(getProject(), "project-adapter"));
            projectAdapters.add(projectAdapter);

            assertThrows(ProcessCanceledException.class, () -> adapters.register(projectAdapter));
            assertSame(projectAdapter, adapters.getDebugAdapterServer(projectAdapter.getId()));
            assertThrows(ProcessCanceledException.class, () -> adapters.unregister(projectAdapter));

            assertEquals("the other listeners must hear of each change", List.of("added project", "removed project"),
                    events);
            assertNull(adapters.getDebugAdapterServer(projectAdapter.getId()));
        } finally {
            cancelling.set(false);
            adapters.removeDebugAdapterServerListener(cancels);
        }
    }

    public void testTheDefaultDebugConfigurationWhoseFileWasRenamedStaysTheDefaultWithItsRunConfigurations()
            throws Exception {
        String adapterId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "project-adapter");
        Files.createDirectories(folderPath);
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        String templateText = """
                {
                  "id": "%s",
                  "name": "Project adapter",
                  "launch": {
                    "default": "project-adapter"
                  },
                  "defaultLaunchConfiguration": "%s"
                }
                """;
        Files.writeString(template, templateText.formatted(adapterId, "launch.Second.json"));
        Files.writeString(folderPath.resolve("launch.First.json"), """
                {
                  "name": "First",
                  "request": "launch"
                }
                """);
        Files.writeString(folderPath.resolve("launch.Second.json"), """
                {
                  "name": "Second",
                  "request": "launch"
                }
                """);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        // As the load of the project registers it
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        assertEquals("the default comes first", List.of("launch.Second.json", "launch.First.json"),
                idsOf(projectAdapter));
        var usesIt = addRunConfiguration(getProject(), "Uses it", adapterId);
        usesIt.setDebugConfigurationId("launch.Second.json");

        // A teammate renamed the file of the default debug configuration, and template.json with it
        Files.move(folderPath.resolve("launch.Second.json"), folderPath.resolve("launch.Renamed.json"));
        Files.writeString(template, templateText.formatted(adapterId, "launch.Renamed.json"));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the renamed debug configuration must stay the default",
                List.of("launch.Renamed.json", "launch.First.json"), idsOf(projectAdapter));
        assertEquals("the run configuration must follow the file of its debug configuration", "launch.Renamed.json",
                usesIt.getDebugConfigurationId());
    }

    public void testTheUndoOfAWriteWhichGaveADebugConfigurationAFileTakesItsRunConfigurationsBack() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String adapterId = UUID.randomUUID().toString();
        // A folder with a launch.json, of a debug adapter whose debug configuration of the same name has no file yet, as
        // one which the migration of the DAP run configurations gave
        Path folderPath = writeFolder(adapterId);
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath));
        var projectAdapter = registerProjectAdapter(
                new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model(adapterId), folderPath));
        var usesIt = addRunConfiguration(getProject(), "Uses it", adapterId);
        usesIt.setDebugConfigurationId("project_launch");
        String written = "launch.Project launch.json";
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        assertEquals("the write gives the debug configuration a file of its own", List.of(written),
                idsOf(projectAdapter));
        assertEquals(written, usesIt.getDebugConfigurationId());
        assertFalse(Files.exists(folderPath.resolve(LAUNCH_FILE)));
        var undoManager = UndoManager.getInstance(getProject());
        assertTrue("the write must be undoable", undoManager.isUndoAvailable(null));

        undoManager.undo(null);
        loadTheChanges(getProject());
        // The folder as the undo left it, which the debug adapter took from the VFS
        waitForTheDisk(projectAdapter);

        assertTrue("the undo must put launch.json back", Files.exists(folderPath.resolve(LAUNCH_FILE)));
        assertFalse(Files.exists(folderPath.resolve(written)));
        assertSame(projectAdapter, adapters.getDebugAdapterServer(adapterId));
        assertEquals(List.of(LAUNCH_FILE), idsOf(projectAdapter));
        assertEquals("the run configuration must follow its debug configuration back", LAUNCH_FILE,
                usesIt.getDebugConfigurationId());
    }

    public void testAStepWhichFailsOnceTheDebugAdapterTookItsModelIsHeardOfAndTold() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var changes = recordChanges();
        var notifications = recordNotifications();
        adapters.setReloadTestHook(() -> {
            throw new IllegalStateException("The step failed");
        });
        Disposer.register(getTestRootDisposable(), () -> adapters.setReloadTestHook(null));

        setCommand(projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME), "project-adapter --pulled");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame(projectAdapter, adapters.getDebugAdapterServer(projectAdapter.getId()));
        assertEquals("project-adapter --pulled", projectAdapter.getCommandLine());
        assertEquals("the listeners must hear of the change all the same", 1, changes.size());
        assertTrue(changes.get(0).commandChanged);
        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(ProjectServersLoader.FOLDER_NAME + "/dap/project-adapter", told.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                ProjectServersLoader.FOLDER_NAME + "/dap/project-adapter", "The step failed"), told.getContent());
        assertFalse("the problem must stay told", told.isExpired());
    }

    public void testABugOfAStepOfALoadIsToldRatherThanTheCancellationOfAListenerOfTheChange() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var notifications = recordNotifications();
        // A step which fails, as by a bug, and a listener which cancels what it does as it hears of the change, once
        var cancelling = new AtomicBoolean(true);
        var cancels = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
                if (cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }
        };
        adapters.addDebugAdapterServerListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> adapters.removeDebugAdapterServerListener(cancels));
        var failing = new AtomicBoolean(true);
        adapters.setReloadTestHook(() -> {
            if (failing.getAndSet(false)) {
                throw new IllegalStateException("The step failed");
            }
        });
        Disposer.register(getTestRootDisposable(), () -> adapters.setReloadTestHook(null));

        setCommand(projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME), "project-adapter --pulled");
        refreshItsFolder(getProject());

        assertEquals("the load must end with the bug, rather than as cancelled", LoadState.LOADED,
                loadTheChanges(getProject()));
        assertFalse("the listener must have cancelled what it does", cancelling.get());
        assertEquals("project-adapter --pulled", projectAdapter.getCommandLine());
        assertEquals(1, notifications.size());
        assertEquals("the bug, which the cancellation of the listener must not hide",
                LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                        ProjectServersLoader.FOLDER_NAME + "/dap/project-adapter", "The step failed"),
                notifications.get(0).getContent());
    }

    public void testADebugAdapterUnregisteredAsItLoadsAgainIsNotHeardOfAsChangedAfterItsRemoval() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var projectEvents = recordProjectEvents(getProject());
        // Once it took its new model, as a listener of a step of the load could
        adapters.setReloadTestHook(() -> adapters.unregister(projectAdapter));
        Disposer.register(getTestRootDisposable(), () -> adapters.setReloadTestHook(null));

        setCommand(projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME), "project-adapter --pulled");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertNull(adapters.getDebugAdapterServer(projectAdapter.getId()));
        assertEquals("a debug session must not hear of it after its removal", List.of("removed project"),
                projectEvents);
    }

    public void testTheWritesOfTheProjectAreNotLoadedAgain() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var reloads = countReloads(getProject(), getTestRootDisposable());

        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --written").build()));
        assertNoReload(getProject());

        assertEquals("a write of LSP4IJ must not load the folder again", 0, reloads.get());
        assertEquals("project-adapter --written", projectAdapter.getCommandLine());
    }

    public void testTheCommandOfAnInstallerOnThisMachineStaysWhenAPullChangesAnotherFile() throws Exception {
        String adapterId = UUID.randomUUID().toString();
        Path folderPath = writeFolder(adapterId);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        // A command over a socket, which the folder, over the standard input and output, can't take: the debug adapter
        // uses it on this machine only
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --port ${port}");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-adapter --port ${port}", projectAdapter.getCommandLine());

        Files.writeString(folderPath.resolve(LAUNCH_FILE), """
                {
                  "name": "Project launch",
                  "request": "launch",
                  "pulled": 1
                }
                """);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertTrue(projectAdapter.getModel().launchConfigurations().get(0).getContent().contains("pulled"));
        assertEquals("the command of the installer must stay on this machine", "installed-adapter --port ${port}",
                projectAdapter.getCommandLine());
        assertNotSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getTransport().mode());
    }

    public void testAConflictKeepsTheDebugAdapterAndItsRunConfigurations() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        var model = projectAdapter.getModel();
        var notifications = recordNotifications();
        var projectEvents = recordProjectEvents(getProject());

        // A pull which a merge left with its conflict markers
        Files.writeString(projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME), conflict());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame("the debug adapter must stay", projectAdapter,
                adapters.getDebugAdapterServer(projectAdapter.getId()));
        assertSame("with what it loaded last", model, projectAdapter.getModel());
        assertEquals(List.of(), projectEvents);
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        assertSame(projectAdapter, serverOfTheRun(usesIt));
        assertEquals(1, notifications.size());
        assertEquals(ProjectServersLoader.FOLDER_NAME + "/dap/project-adapter", notifications.get(0).getTitle());
    }

    public void testAPullOfAnotherFileOfAWrittenDebugAdapterLeavesItsDebugConfigurations() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        // A write of this project, which adds the name of each debug configuration to its file
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var configurations = projectAdapter.getModel().launchConfigurations();
        var changes = recordChanges();

        setCommand(projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME), "project-adapter --pulled");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("project-adapter --pulled", projectAdapter.getCommandLine());
        assertEquals(1, changes.size());
        assertTrue(changes.get(0).commandChanged);
        assertFalse("the debug configurations, which the pull didn't change, must stay as they are",
                changes.get(0).launchConfigurationsContentChanged);
        assertEquals("the debug configuration must keep the text which it had", configurations.get(0).getContent(),
                projectAdapter.getModel().launchConfigurations().get(0).getContent());
    }

    public void testAPullOfOnlyTheUrlTellsThePagesWhichShowTheDebugAdapter() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var changes = recordChanges();

        Path file = projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME);
        var template = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        template.addProperty("url", "https://pulled.example");
        Files.writeString(file, template.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("https://pulled.example", projectAdapter.getModel().url());
        assertEquals(1, changes.size());
        var change = changes.get(0);
        assertSame(projectAdapter, change.serverDefinition);
        assertFalse(change.nameChanged || change.commandChanged || change.transportChanged || change.mappingsChanged
                || change.launchConfigurationsContentChanged || change.changesInstallation());
    }

    public void testAWriteAfterAPullKeepsWhatThePullChanged() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        Path launch = projectAdapter.getFolder().resolve(LAUNCH_FILE);
        var pulled = JsonParser.parseString(Files.readString(launch)).getAsJsonObject();
        pulled.addProperty("pulled", 1);
        Files.writeString(launch, pulled.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEquals("the debug adapter must take the revision of the folder which the pull left",
                onDisk(projectAdapter), projectAdapter.getRevision());

        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --written").build()));

        assertEquals("project-adapter --written", projectAdapter.getCommandLine());
        waitForTheDisk(projectAdapter);
        assertTrue("the write must keep what the pull changed", Files.readString(launch).contains("pulled"));
    }

    public void testAFolderWhichThisProjectWroteLoadsAgainSilentlyWithTheRevisionOnDisk() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        // A write of this project, which adds the name of each debug configuration to its file
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        assertNoReload(getProject());
        // The revision of a write is the folder as it wrote it
        waitForTheDisk(projectAdapter);
        var model = projectAdapter.getModel();
        var changes = recordChanges();
        var projectEvents = recordProjectEvents(getProject());

        // Its folder loaded again all the same, as once its files were written again as they were
        Path template = projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, Files.readString(template));
        Files.setLastModifiedTime(template, FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("nothing must be told", List.of(), changes);
        assertEquals(List.of(), projectEvents);
        assertSame(model, projectAdapter.getModel());
        assertEquals(onDisk(projectAdapter), projectAdapter.getRevision());
    }

    public void testAPullBetweenTheWritesOfInstallersIsNotTakenForOneOfTheirs() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        // The revision of a page loaded before the installers which run from its Installer tab
        FolderRevision before = projectAdapter.getRevision();
        assertNotNull(before);
        var installer = new UICommandLineUpdater(projectAdapter);
        installer.setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();
        waitForTheDisk(projectAdapter);
        FolderRevision installed = projectAdapter.getRevision();
        assertSame(installed, projectAdapter.getRevisionWrittenByInstallersOver(before));

        // A load which finds the folder as the installer wrote it, as once its files were written again as they were,
        // keeps what the installer wrote
        Path template = projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, Files.readString(template));
        Files.setLastModifiedTime(template, FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertSame(installed, projectAdapter.getRevisionWrittenByInstallersOver(before));

        // A pull, and another installer after it, whose writes a page loaded before them doesn't take for those of the
        // installers
        Path launch = projectAdapter.getFolder().resolve(LAUNCH_FILE);
        var pulled = JsonParser.parseString(Files.readString(launch)).getAsJsonObject();
        pulled.addProperty("pulled", 1);
        Files.writeString(launch, pulled.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertTrue(projectAdapter.getModel().launchConfigurations().get(0).getContent().contains("pulled"));
        installer.setCommandLine("installed-adapter --again");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-adapter --again", projectAdapter.getModel().command());
        waitForTheDisk(projectAdapter);

        assertNull("a load is not a write of an installer", projectAdapter.getRevisionWrittenByInstallersOver(before));
    }

    public void testARenamedFolderKeepsItsDebugAdapterWhichWritesItThere() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var reloads = countReloads(getProject(), getTestRootDisposable());
        Path renamed = folder(getProject(), "renamed-adapter");

        Files.move(projectAdapter.getFolder(), renamed);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals(1, reloads.get());
        assertSame(projectAdapter, adapters.getDebugAdapterServer(projectAdapter.getId()));
        assertEquals(renamed, projectAdapter.getFolder());
        assertEquals(onDisk(projectAdapter), projectAdapter.getRevision());
        assertSame(projectAdapter, serverOfTheRun(usesIt));
        // Its next write goes to the folder of its new name
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --written").build()));
        waitForTheDisk(projectAdapter);
        assertTrue(Files.readString(renamed.resolve(TEMPLATE_FILE_NAME)).contains("project-adapter --written"));
    }

    public void testAPulledFolderWithTheIdOfADebugAdapterOfAPluginIsToldUntilItHasAnother() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        // Whose id is a UUID, as the id of a folder is
        var pluginAdapter = addIdeAdapter(new PluginAdapter(UUID.randomUUID().toString()));
        var notifications = recordNotifications();

        // A pull which brings a folder with the id of a debug adapter of a plugin
        Path pulled = folder(getProject(), "pulled-adapter");
        Files.createDirectories(pulled);
        Path template = pulled.resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, """
                {"id": "%s", "name": "Pulled adapter", "launch": {"default": "pulled-adapter"}}"""
                .formatted(pluginAdapter.getId()));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertNull(adapters.getDebugAdapterServer(pluginAdapter.getId()));
        assertSame(pluginAdapter, DebugAdapterManager.getInstance().getDebugAdapterServerById(getProject(),
                pluginAdapter.getId()));
        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(ProjectServersLoader.FOLDER_NAME + "/dap/pulled-adapter", told.getTitle());
        assertEquals(DAPBundle.message("dap.project.plugin.id.refused", "Pulled adapter", "pulled-adapter",
                "Plugin adapter"), told.getContent());

        // An id of its own
        String ownId = UUID.randomUUID().toString();
        Files.writeString(template, """
                {"id": "%s", "name": "Pulled adapter", "launch": {"default": "pulled-adapter"}}""".formatted(ownId));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        var loaded = adapters.getDebugAdapterServer(ownId);
        assertNotNull(loaded);
        projectAdapters.add(loaded);
        assertTrue("the notification must expire once the folder has an id of its own", told.isExpired());
        assertEquals(List.of(told), notifications);
    }

    public void testAStepWhichFailedRunsAgainAtTheNextLoadsUntilItSucceedsAndItsProblemStaysUntilThen()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        var other = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folder(getProject(), "other-adapter")));
        assertEquals(WriteResult.WRITTEN, adapters.write(other, other.getModel()));
        waitForTheDisk(other);
        var notifications = recordNotifications();
        var failures = new AtomicInteger(2);
        var runs = new AtomicInteger();
        adapters.setReloadTestHook(() -> {
            runs.incrementAndGet();
            if (failures.getAndDecrement() > 0) {
                throw new IllegalStateException("The step failed");
            }
        });
        Disposer.register(getTestRootDisposable(), () -> adapters.setReloadTestHook(null));

        setCommand(projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME), "project-adapter --pulled");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                ProjectServersLoader.FOLDER_NAME + "/dap/project-adapter", "The step failed"), told.getContent());

        // A change of another folder, which only formats it: the step runs again, and fails again
        Path otherTemplate = other.getFolder().resolve(TEMPLATE_FILE_NAME);
        Files.writeString(otherTemplate, "\n" + Files.readString(otherTemplate));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals("the step must run again", 2, runs.get());
        assertFalse("its problem must stay told while it fails", told.isExpired());
        assertEquals(List.of(told), notifications);

        // Another, at which it succeeds
        Files.writeString(otherTemplate, "\n" + Files.readString(otherTemplate));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals(3, runs.get());
        assertTrue("its problem must expire once it succeeded", told.isExpired());
    }

    public void testAFolderWithABaseWhoseTemplateIsOnlyFormattedKeepsItsModel() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var source = new DAPTemplate();
        source.setId("template");
        source.setName("Template");
        var withBase = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()).toBuilder().templateBase(DAPTemplateBase.of(source)).build(),
                folder(getProject(), "with-base")));
        assertEquals(WriteResult.WRITTEN, adapters.write(withBase, withBase.getModel()));
        waitForTheDisk(withBase);
        assertTrue(Files.isDirectory(withBase.getFolder().resolve(BASE_FOLDER)));
        // The model which its folder gives, as the load of the project reads it, with a base of its own
        Path template = withBase.getFolder().resolve(TEMPLATE_FILE_NAME);
        setCommand(template, "project-adapter --read");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        var model = withBase.getModel();
        assertNotNull(model.templateBase());
        var revision = withBase.getRevision();
        var changes = recordChanges();

        // Its template.json formatted otherwise: the folder has another revision, whose base is read again
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertFalse("the folder must have been read again", Objects.equals(revision, withBase.getRevision()));
        assertSame("the folder whose base is read again must keep its model", model, withBase.getModel());
        assertEquals("nothing must be told", List.of(), changes);
    }

    public void testAWriteOfTheProjectWhichARefreshSeesOnDiskIsNotLoadedAgain() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);

        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --written").build()));
        waitForTheDisk(projectAdapter);
        refreshItsFolder(getProject());

        assertNoReload(getProject());
        assertEquals("project-adapter --written", projectAdapter.getCommandLine());
    }

    public void testAPulledChangeOfADebugAdapterWithAnEnvironmentOfThisMachineDoesntChangeIt() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        // The environment of this machine, which the workspace of the project keeps and the folder never has (#2815)
        projectAdapter.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        projectAdapter.setIncludeSystemEnvironmentVariables(false);
        var changes = recordChanges();

        Path template = projectAdapter.getFolder().resolve(TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.addProperty("name", "Pulled adapter");
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals("Pulled adapter", projectAdapter.getDisplayName());
        assertEquals(1, changes.size());
        assertTrue(changes.get(0).nameChanged);
        assertFalse("the folder, which has no environment, doesn't change the one of this machine",
                changes.get(0).userEnvironmentVariablesChanged);
        assertFalse(changes.get(0).includeSystemEnvironmentVariablesChanged);
        assertEquals(Map.of("TOKEN", "secret"), projectAdapter.getUserEnvironmentVariables());
        assertFalse(projectAdapter.isIncludeSystemEnvironmentVariables());
    }

    public void testADebugAdapterWhoseFolderComesBackGetsItsEnvironmentBackUnlessItWasRemoved() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        waitForTheDisk(projectAdapter);
        // The environment of this machine, which the workspace of the project keeps, and never the folder (#2815)
        projectAdapter.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        projectAdapter.setIncludeSystemEnvironmentVariables(false);
        Path folder = projectAdapter.getFolder();
        Path parked = Path.of(Objects.requireNonNull(getProject().getBasePath())).resolve("parked-adapter");

        // A checkout of a branch without the folder
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertNull(adapters.getDebugAdapterServer(serverId));
        projectAdapters.remove(projectAdapter);

        // And back
        Files.move(parked, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var back = adapters.getDebugAdapterServer(serverId);
        assertNotNull("the folder which came back must load", back);
        projectAdapters.add(back);
        assertNotSame(projectAdapter, back);
        assertEquals("the environment of this machine must come back with it", Map.of("TOKEN", "secret"),
                back.getUserEnvironmentVariables());
        assertFalse(back.isIncludeSystemEnvironmentVariables());

        // Removed in the settings, which forgets it, and loaded again, as by another change of its folder
        adapters.unregister(back);
        projectAdapters.remove(back);
        Path template = folder.resolve(TEMPLATE_FILE_NAME);
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var again = adapters.getDebugAdapterServer(serverId);
        assertNotNull(again);
        projectAdapters.add(again);
        assertEquals("a debug adapter removed in the settings must forget it", Map.of(),
                again.getUserEnvironmentVariables());
        assertTrue(again.isIncludeSystemEnvironmentVariables());
    }

    /**
     * Waits until the folder of the given debug adapter has on disk the revision which the last write of LSP4IJ gave it:
     * since 2026.3, the IDE writes the files of a write in the background, once the VFS has them, and a read of the
     * disk, or a pull which a test makes there, would race with it
     * ({@link ProjectServerTestSupport#assertRevisionOnDisk}).
     */
    private static void waitForTheDisk(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        assertRevisionOnDisk(adapter.getRevision(), adapter.getFolder(), FolderRevision.Format.DEBUG_ADAPTER);
    }

    /**
     * Returns the revision of the folder of the given debug adapter, as it is on disk.
     */
    private static @NotNull FolderRevision onDisk(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter)
            throws IOException {
        return FolderRevision.readFromDisk(adapter.getFolder(), FolderRevision.Format.DEBUG_ADAPTER);
    }

    /**
     * Writes the folder of a debug adapter of the given id on disk, with a launch.json named as the debug configuration
     * of {@link #model}.
     */
    private @NotNull Path writeFolder(@NotNull String adapterId) throws IOException {
        Path folderPath = folder(getProject(), "project-adapter");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(TEMPLATE_FILE_NAME), """
                {
                  "id": "%s",
                  "name": "Project adapter",
                  "launch": {
                    "default": "project-adapter"
                  }
                }
                """.formatted(adapterId));
        Files.writeString(folderPath.resolve(LAUNCH_FILE), """
                {
                  "name": "Project launch",
                  "request": "launch"
                }
                """);
        return folderPath;
    }

    /**
     * Records the changes of the debug adapters of the project which its listeners hear of.
     */
    private @NotNull List<ChangedEvent> recordChanges() {
        List<ChangedEvent> events = new CopyOnWriteArrayList<>();
        var listener = new DebugAdapterServerListener() {
            @Override
            public void handleAdded(@NotNull AddedEvent event) {
            }

            @Override
            public void handleRemoved(@NotNull RemovedEvent event) {
            }

            @Override
            public void handleChanged(@NotNull ChangedEvent event) {
                events.add(event);
            }
        };
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        adapters.addDebugAdapterServerListener(listener);
        Disposer.register(getTestRootDisposable(), () -> adapters.removeDebugAdapterServerListener(listener));
        return events;
    }

    /**
     * Records the notifications of LSP4IJ in the project, as those of the folders which don't load.
     */
    private @NotNull List<Notification> recordNotifications() {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID.equals(notification.getGroupId())) {
                    notifications.add(notification);
                }
            }
        });
        return notifications;
    }

    private static @NotNull List<String> idsOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        return adapter.getModel().launchConfigurations().stream().map(LaunchConfiguration::getId).toList();
    }

    /**
     * Returns the debug adapter which the run of the given run configuration starts.
     */
    private @NotNull DebugAdapterServerDefinition serverOfTheRun(@NotNull DAPRunConfiguration configuration)
            throws Exception {
        var executor = DefaultDebugExecutor.getDebugExecutorInstance();
        var environment = ExecutionEnvironmentBuilder.create(getProject(), executor, configuration).build();
        var state = (DAPCommandLineState) configuration.getState(executor, environment);
        assertNotNull(state);
        return state.getServerDescriptor().getServerDefinition();
    }

    /**
     * Sets the command of the given template.json for every OS, on disk, as a pull does.
     */
    private static void setCommand(@NotNull Path template, @NotNull String command) throws IOException {
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        var launch = new JsonObject();
        launch.addProperty("default", command);
        json.add("launch", launch);
        Files.writeString(template, json.toString());
    }
}
