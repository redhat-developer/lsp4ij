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
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager.UpdateDebugAdapterServerRequest;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerView;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters.WriteResult;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;

import java.awt.Component;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changedSinceRead;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.messageOfFailed;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordFailureNotifications;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordNotifications;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;

/**
 * The folder of a debug adapter which a project shares in {@code .lsp4ij/dap/} (#2588) is written by an update of the
 * debug adapter: by its settings page, by its installer and through the model; its debug configurations take the names
 * of their files as their ids, which the run configurations that refer to them follow; and it isn't written at all
 * when a file or a directory of it can't be.
 */
public class ProjectDebugAdapterFolderWriteTest extends ProjectDebugAdaptersTestCase {

    private static final String TEMPLATE = "template.json";
    private static final String LAUNCH_FILE = "launch.json";

    public void testAnUpdateWritesTheFolderAndTellsTheListenersOfItsProjectOnly() throws IOException {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);
        // Its debug configuration takes the name of its file as its id once, which isn't a change of the update
        assertEquals(WriteResult.WRITTEN,
                ProjectDebugAdapters.getInstance(getProject()).write(projectAdapter, projectAdapter.getModel()));
        var applicationEvents = recordApplicationEvents();
        var projectEvents = recordProjectEvents(getProject());

        var event = DebugAdapterManager.getInstance().updateServerDefinition(new UpdateDebugAdapterServerRequest(
                projectAdapter, "Renamed", null, Map.of("NOT_SHARED", "1"), false, "project-adapter --renamed", 0,
                null, List.of(), mappings(PATTERN), null, null, null, false, null, UserDefinedTransport.STDIO), true);

        assertNotNull(event);
        assertTrue(event.nameChanged);
        assertTrue(event.commandChanged);
        assertTrue("the environment of this machine, which the workspace keeps (#2815)",
                event.userEnvironmentVariablesChanged);
        assertTrue(event.includeSystemEnvironmentVariablesChanged);
        assertFalse(event.mappingsChanged);
        assertFalse("a request without debug configurations keeps them", event.launchConfigurationsContentChanged);
        assertEquals("Renamed", projectAdapter.getDisplayName());
        assertEquals("project-adapter --renamed", projectAdapter.getCommandLine());
        assertEquals(Map.of("NOT_SHARED", "1"), projectAdapter.getUserEnvironmentVariables());
        assertFalse(projectAdapter.isIncludeSystemEnvironmentVariables());
        assertEquals(List.of("changed project"), projectEvents);
        assertEquals("the listeners of the manager never hear of a project adapter", List.of(), applicationEvents);

        VirtualFile folder = folderOf(projectAdapter);
        var written = new DebugAdapterFolderReader().read(folder);
        assertEquals(serverId, written.id());
        assertEquals("Renamed", written.name());
        assertEquals("project-adapter --renamed", written.command());
        assertEquals(1, written.launchConfigurations().size());
        assertFalse("the environment variables stay out of the folder",
                DebugAdapterFolderContent.read(folder).files().values().stream()
                        .anyMatch(text -> text.contains("NOT_SHARED")));
    }

    public void testTheDebugConfigurationsTakeTheNamesOfTheirFilesAsTheirIds() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        var usesAnother = addRunConfiguration(getProject(), "Uses another", ideAdapter.getId());
        usesAnother.setDebugConfigurationId("project_launch");

        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));

        assertEquals(List.of(LAUNCH_FILE), projectAdapter.getLaunchConfigurations().stream()
                .map(LaunchConfiguration::getId)
                .toList());
        assertEquals(LAUNCH_FILE, projectAdapter.getModel().launchConfigurations().get(0).getId());
        assertEquals("the run configuration which uses it follows", LAUNCH_FILE, usesIt.getDebugConfigurationId());
        assertEquals("another one keeps its id", "project_launch", usesAnother.getDebugConfigurationId());
        VirtualFile folder = folderOf(projectAdapter);
        assertEquals(List.of(LAUNCH_FILE), new DebugAdapterFolderReader().read(folder).launchConfigurations().stream()
                .map(LaunchConfiguration::getId)
                .toList());

        // The next write keeps the files, which it writes over with the same text, if at all
        List<VFileEvent> writes = recordWrites(folder);
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        assertEquals(List.of(), writes);
        assertEquals(LAUNCH_FILE, projectAdapter.getLaunchConfigurations().get(0).getId());
    }

    public void testAWriteWhichRenamesTheFileOfADebugConfigurationTakesTheRevisionOfTheDisk() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        assertNotNull(folder.findChild(LAUNCH_FILE));

        // Another debug configuration in its place, of an id which isn't the name of a file: its file is new, and the
        // file of the one before is deleted
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel().toBuilder()
                .launchConfigurations(List.of(new LaunchConfiguration("remote", "Remote", LAUNCH, DebugMode.LAUNCH)))
                .build()));

        assertEquals(List.of("Remote"), new DebugAdapterFolderReader().read(folder).launchConfigurations().stream()
                .map(LaunchConfiguration::getName)
                .toList());
    }

    public void testALaunchAndAnAttachDebugConfigurationOfOneIdKeepTheirRunConfigurations() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var launchRun = addRunConfiguration(getProject(), "Launch run", projectAdapter.getId());
        launchRun.setDebugMode(DebugMode.LAUNCH);
        launchRun.setDebugConfigurationId("same");
        var attachRun = addRunConfiguration(getProject(), "Attach run", projectAdapter.getId());
        attachRun.setDebugMode(DebugMode.ATTACH);
        attachRun.setDebugConfigurationId("same");
        // A Launch and an Attach debug configuration of the same id, the Launch one first, as a debug adapter of the
        // IDE can have them
        String attach = "{\"request\": \"attach\"}";
        var model = projectAdapter.getModel().toBuilder()
                .launchConfigurations(List.of(
                        new LaunchConfiguration("same", "Launch", LAUNCH, DebugMode.LAUNCH),
                        new LaunchConfiguration("same", "Attach", attach, DebugMode.ATTACH)))
                .build();

        assertWritten(projectAdapter, adapters.write(projectAdapter, model));

        assertEquals(LAUNCH_FILE, launchRun.getDebugConfigurationId());
        assertEquals("the Attach run configuration must refer to the Attach debug configuration", "attach.json",
                attachRun.getDebugConfigurationId());
        assertEquals(attach, attachRun.getDapParameters());
    }

    public void testTwoDebugConfigurationsOfOneIdKeepTheirFiles() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        // As two debug configurations which a debug adapter of the IDE had, of the same id
        var model = projectAdapter.getModel().toBuilder()
                .launchConfigurations(List.of(
                        new LaunchConfiguration("same", "First", LAUNCH, DebugMode.LAUNCH),
                        new LaunchConfiguration("same", "Second", LAUNCH, DebugMode.LAUNCH)))
                .build();

        assertWritten(projectAdapter, adapters.write(projectAdapter, model));

        var ids = projectAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList();
        assertEquals(2, ids.size());
        assertFalse("each one has the name of its own file", ids.get(0).equals(ids.get(1)));
        VirtualFile folder = folderOf(projectAdapter);
        // In the order of the names of their files
        assertEquals(Set.copyOf(ids), new DebugAdapterFolderReader().read(folder).launchConfigurations().stream()
                .map(LaunchConfiguration::getId)
                .collect(Collectors.toSet()));

        List<VFileEvent> writes = recordWrites(folder);
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        assertEquals("the next write keeps both files", List.of(), writes);
        assertEquals(ids, projectAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
    }

    public void testAnEditedDebugConfigurationReachesTheFolder() throws Exception {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var edited = new LaunchConfiguration("project_launch", "Project launch", """
                {
                  "request": "launch",
                  "edited": true
                }""", DebugMode.LAUNCH);

        DebugAdapterManager.getInstance().updateServerDefinition(new UpdateDebugAdapterServerRequest(projectAdapter,
                projectAdapter.getDisplayName(), null, Map.of(), true, projectAdapter.getCommandLine(), 0, null,
                List.of(), mappings(PATTERN), List.of(edited), null, null, false, null, UserDefinedTransport.STDIO),
                true);

        VirtualFile launch = folderOf(projectAdapter).findChild(LAUNCH_FILE);
        assertNotNull("the debug configuration must be written to the folder", launch);
        assertTrue(JsonParser.parseString(readString(launch.toNioPath())).getAsJsonObject().get("edited").getAsBoolean());
        assertTrue(projectAdapter.getLaunchConfigurations().get(0).getContent().contains("edited"));
    }

    public void testApplyWritesTheFolderWithoutTheLockOfTheDebugAdapter() throws Exception {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        List<Boolean> lockHeld = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            // The installer takes the lock of the debug adapter from its thread, maybe in a read
                            // action, which the write action of the command would wait for
                            lockHeld.add(Thread.holdsLock(projectAdapter));
                        }
                    }
                });
        var view = openView(projectAdapter);

        view.setCommandLine("project-adapter --applied");
        view.apply();

        assertEquals("the folder must be written once, without the lock of the debug adapter", List.of(false), lockHeld);
        VirtualFile folder = folderOf(projectAdapter);
        assertEquals("project-adapter --applied", new DebugAdapterFolderReader().read(folder).command());
        assertEquals("project-adapter --applied", projectAdapter.getCommandLine());
        assertFalse(view.isModified());
        assertEquals("the page has the debug configurations of the ids of their files", List.of(LAUNCH_FILE),
                view.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());

        // The next Apply keeps the debug configurations, rather than writing them again under other names
        List<VFileEvent> writes = recordWrites(folder);
        view.setCommandLine("project-adapter --applied-again");
        view.apply();

        assertEquals("project-adapter --applied-again", projectAdapter.getCommandLine());
        assertEquals(List.of(TEMPLATE), writes.stream().map(event -> event.getFile().getName()).toList());
        assertEquals(List.of(LAUNCH_FILE), DebugAdapterFolderContent.read(folder).files().keySet().stream()
                .filter(name -> name.startsWith("launch"))
                .toList());
    }

    public void testAnApplyWhichCantWriteTheFolderKeepsTheEditsOfThePage() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        // A new installer.json, which the folder can't take while it is read-only
        view.setInstallerConfiguration("{\"name\": \"Installer\"}");

        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        WriteAction.run(() -> folder.setWritable(false));
        try {
            // The Settings dialog stays open on OK, with the edits, and says what to do
            assertEquals(DAPBundle.message("dap.project.write.failed.apply", projectAdapter.getFolder(),
                    projectAdapter.getDisplayName(), "Can't write installer.json in " + folder.getPath()),
                    messageOfFailed(view::apply));
        } finally {
            WriteAction.run(() -> folder.setWritable(true));
        }

        assertEquals("nothing is written", "project-adapter", projectAdapter.getCommandLine());
        assertNull(projectAdapter.getInstallerConfiguration());
        assertNull(folder.findChild("installer.json"));
        assertEquals("project-adapter", new DebugAdapterFolderReader().read(folder).command());
        assertEquals("project-adapter --edited", view.getCommandLine());
        assertTrue(view.isModified());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);

        // The next Apply saves the edits which the page kept
        view.apply();

        assertEquals("project-adapter --edited", new DebugAdapterFolderReader().read(folder).command());
        assertNotNull(folder.findChild("installer.json"));
        assertEquals("project-adapter --edited", projectAdapter.getCommandLine());
        assertEquals("project-adapter --edited", view.getCommandLine());
    }

    public void testAFolderWhichCantBeWrittenChangesNeitherItsFilesNorTheirDocuments() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile template = folder.findChild(TEMPLATE);
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var document = FileDocumentManager.getInstance().getDocument(template);
        assertNotNull(document);
        String textOfDocument = document.getText();
        String textOnDisk = readString(template.toNioPath());
        var model = projectAdapter.getModel();
        WriteAction.run(() -> folder.setWritable(false));
        try {
            // template.json, which can be written, and a new attach.json, which the folder can't take
            var changed = model.toBuilder()
                    .command("project-adapter --changed")
                    .launchConfigurations(List.of(model.launchConfigurations().get(0),
                            new LaunchConfiguration("attach", "Attach", "{\"request\": \"attach\"}", DebugMode.ATTACH)))
                    .build();

            assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, changed));

            assertEquals(textOfDocument, document.getText());
            assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
            assertEquals(textOnDisk, readString(template.toNioPath()));
            assertNull(folder.findChild("attach.json"));
            assertSame(model, projectAdapter.getModel());
            assertEquals("project-adapter", projectAdapter.getCommandLine());
        } finally {
            WriteAction.run(() -> folder.setWritable(true));
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAWriteWhichFailsPartWayPutsBackWhatItChanged() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        // Without the debug configuration which the write which fails adds: it would rename the id which the run
        // configuration refers to, to the name of its file
        var model = projectAdapter.getModel().toBuilder()
                .installerConfiguration("{\"before\": true}")
                .launchConfigurations(List.of())
                .build();
        assertWritten(projectAdapter, adapters.write(projectAdapter, model));
        model = projectAdapter.getModel();
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile template = folder.findChild(TEMPLATE);
        VirtualFile installer = folder.findChild(INSTALLER_FILE_NAME);
        assertNotNull(template);
        assertNotNull(installer);
        // The document of template.json, which the write saves before it writes the files
        var document = FileDocumentManager.getInstance().getDocument(template);
        assertNotNull(document);
        String textOfDocument = document.getText();
        String templateOnDisk = readString(template.toNioPath());
        String installerOnDisk = readString(installer.toNioPath());
        // A file where the directory of the base would go, which the check of the folder doesn't look into: the write
        // of base/template.json fails, after those of the files before it
        VirtualFile notADirectory = WriteAction.compute(() -> {
            VirtualFile file = folder.createChildData(this, BASE_FOLDER);
            file.setBinaryContent("not a directory".getBytes(StandardCharsets.UTF_8));
            return file;
        });
        var namesBefore = childNames(folder);
        String prefix = folder.getPath() + "/";
        List<String> written = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        events.stream()
                                .filter(event -> event instanceof VFileCreateEvent || event instanceof VFileContentChangeEvent)
                                .map(VFileEvent::getPath)
                                .filter(path -> path.startsWith(prefix))
                                .map(path -> path.substring(prefix.length()))
                                .forEach(written::add);
                    }
                });
        var source = new DAPTemplate();
        source.setId("template");
        source.setName("Template");
        // template.json through its document, installer.json, a new launch.json and attach.json, and base/template.json
        var changed = model.toBuilder()
                .command("project-adapter --changed")
                .installerConfiguration("{\"changed\": true}")
                .launchConfigurations(List.of(
                        new LaunchConfiguration("project_launch", "Project launch", LAUNCH, DebugMode.LAUNCH),
                        new LaunchConfiguration("attach", "Attach", "{\"request\": \"attach\"}", DebugMode.ATTACH)))
                .templateBase(DAPTemplateBase.of(source))
                .build();

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, changed));

        assertContainsElements("the files before base/template.json must be written first", written,
                INSTALLER_FILE_NAME, LAUNCH_FILE, "attach.json");
        assertEquals(textOfDocument, document.getText());
        assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
        assertEquals(templateOnDisk, readString(template.toNioPath()));
        assertEquals("installer.json must be put back", installerOnDisk, readString(installer.toNioPath()));
        assertEquals("the new launch.json and attach.json must be deleted", namesBefore, childNames(folder));
        assertFalse(notADirectory.isDirectory());
        assertSame(model, projectAdapter.getModel());
        assertEquals("project-adapter", projectAdapter.getCommandLine());
        assertEquals("the run configuration keeps the id of the debug configuration", "project_launch",
                usesIt.getDebugConfigurationId());
    }

    public void testAFileSavedThroughItsDocumentIsWrittenOnce() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile template = folder.findChild(TEMPLATE);
        assertNotNull(template);
        var fileEditor = FileEditorManager.getInstance(getProject()).openFile(template, true)[0];
        try {
            List<VFileEvent> writes = recordWrites(folder);

            assertWritten(projectAdapter, adapters.write(projectAdapter,
                    projectAdapter.getModel().toBuilder().command("project-adapter --after").build()));

            assertEquals("template.json must be written once, through its document", List.of(TEMPLATE),
                    writes.stream().map(event -> event.getFile().getName()).toList());
            assertTrue("the edit of the document must be undoable",
                    UndoManager.getInstance(getProject()).isUndoAvailable(fileEditor));
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testTheCommandOfAnInstallerGoesUnderTheKeyOfThisOs() throws Exception {
        Path folderPath = writeInstalledFolder(UUID.randomUUID().toString());
        Path template = folderPath.resolve(TEMPLATE);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        assertEquals("adapter --stdio", projectAdapter.getCommandLine());
        var applicationEvents = recordApplicationEvents();
        var projectEvents = recordProjectEvents(getProject());

        // As the installer of the debug adapter sets the command which it installed
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --stdio");

        PlatformTestUtil.waitWithEventsDispatching("the folder must get the command of the installer",
                () -> readString(template).contains("installed-adapter"), IN_MEMORY_TIMEOUT_SECONDS);
        var launch = JsonParser.parseString(readString(template)).getAsJsonObject().getAsJsonObject("launch");
        assertEquals("the default of the other OSes stays", "adapter --stdio",
                launch.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertEquals("installed-adapter --stdio", launch.get(ServerTemplate.OS_KEY).getAsString());
        assertEquals("installed-adapter --stdio", projectAdapter.getModel().command());
        assertEquals(List.of("changed project"), projectEvents);
        assertEquals(List.of(), applicationEvents);
    }

    public void testAnUpdateOfADebugAdapterUnregisteredDuringItsWriteChangesNothing() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        var projectEvents = recordProjectEvents(getProject());
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            adapters.unregister(projectAdapter);
                        }
                    }
                });

        var result = adapters.update(projectAdapter, new UpdateDebugAdapterServerRequest(projectAdapter, "Renamed",
                null, Map.of(), true, "project-adapter --renamed", 0, null, List.of(), mappings(PATTERN), null, null,
                null, false, null, UserDefinedTransport.STDIO), true);

        assertEquals(WriteResult.UNREGISTERED, result.write());
        assertFalse("nothing is written", Files.exists(projectAdapter.getFolder()));
        assertNull(result.event());
        assertEquals(List.of("removed project"), projectEvents);
        assertEquals("Project adapter", projectAdapter.getDisplayName());
        assertEquals("project_launch", projectAdapter.getLaunchConfigurations().get(0).getId());
        assertEquals("project_launch", usesIt.getDebugConfigurationId());
        projectAdapters.remove(projectAdapter);
    }

    public void testAnUpdateOfADebugAdapterUnregisteredBeforeItWritesNothing() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folder(getProject(), "unregistered")));
        // As when its folder was removed while its settings were open (#2588)
        adapters.unregister(projectAdapter);
        projectAdapters.remove(projectAdapter);

        var result = adapters.update(projectAdapter, new UpdateDebugAdapterServerRequest(projectAdapter, "Renamed",
                null, Map.of(), true, "project-adapter --renamed", 0, null, List.of(), mappings(PATTERN), null, null,
                null, false, null, UserDefinedTransport.STDIO), true);

        assertEquals(WriteResult.UNREGISTERED, result.write());
        assertNull(result.event());
        assertEquals(WriteResult.UNREGISTERED, adapters.write(projectAdapter, projectAdapter.getModel()));
        assertFalse("the folder, which is no longer its own, must not be written", Files.exists(projectAdapter.getFolder()));
        assertEquals("Project adapter", projectAdapter.getDisplayName());
    }

    public void testTheCommandOfAnInstallerIsWrittenForItsDebugAdapterOnly() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);
        var replacement = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model(serverId),
                folder(getProject(), "replacement"));

        // Written later, on the event dispatch thread, which the test holds until the debug adapter is replaced
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --stdio");
        adapters.unregister(projectAdapter);
        projectAdapters.remove(projectAdapter);
        registerProjectAdapter(replacement);
        dispatchTheEventsQueuedSoFar();

        assertFalse("the folder of the debug adapter which replaced it must not be written",
                Files.exists(replacement.getFolder()));
        assertEquals("project-adapter", replacement.getCommandLine());
        assertEquals("project-adapter", replacement.getModel().command());
    }

    public void testAnInstallerWhichRunsAgainWritesTheCommandWhichTheFolderCouldNotTake() throws Exception {
        Path folderPath = writeInstalledFolder(UUID.randomUUID().toString());
        Path template = folderPath.resolve(TEMPLATE);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        VirtualFile templateFile = folder.findChild(TEMPLATE);
        assertNotNull(templateFile);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        String before = readString(template);
        var updater = new UICommandLineUpdater(projectAdapter);
        WriteAction.run(() -> templateFile.setWritable(false));
        try {
            updater.setCommandLine("installed-adapter --stdio");
            dispatchTheEventsQueuedSoFar();

            assertEquals("the read-only template.json must not change", before, readString(template));
            assertEquals("installed-adapter --stdio", projectAdapter.getCommandLine());
            assertEquals("adapter --stdio", projectAdapter.getModel().command());
        } finally {
            WriteAction.run(() -> templateFile.setWritable(true));
        }

        // The installer runs again, with the same command, once the folder can be written
        updater.setCommandLine("installed-adapter --stdio");
        dispatchTheEventsQueuedSoFar();

        String text = readString(template);
        var launch = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("launch");
        assertTrue("the folder must get the command of the installer: " + text, launch.has(ServerTemplate.OS_KEY));
        assertEquals("installed-adapter --stdio", launch.get(ServerTemplate.OS_KEY).getAsString());
        assertEquals("the default of the other OSes stays", "adapter --stdio",
                launch.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertEquals("installed-adapter --stdio", projectAdapter.getModel().command());
    }

    public void testAnApplyOverAFileWhichTheUserChangedInAnEditorAndDidNotSaveSaysSo() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var model = projectAdapter.getModel();
        VirtualFile template = folderOf(projectAdapter).findChild(TEMPLATE);
        assertNotNull(template);
        String onDisk = readString(template.toNioPath());
        var view = openView(projectAdapter);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(template);
        assertNotNull(document);
        try {
            // The user renames the debug adapter in its template.json, which isn't saved, and edits its command in its
            // settings
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replace(projectAdapter.getDisplayName(), "Renamed in the editor")));
            String typed = document.getText();
            assertTrue(typed, typed.contains("Renamed in the editor"));
            view.setCommandLine("project-adapter --changed");
            var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

            // The Settings dialog stays open on OK, with its edits, and says why
            assertEquals(DAPBundle.message("dap.project.write.unsaved.apply", template.getPresentableUrl()),
                    messageOfFailed(view::apply));
            dispatchTheEventsQueuedSoFar();
            assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);

            assertEquals("the name which the user typed must stay, unsaved", typed, document.getText());
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals("the file must not change", onDisk, readString(template.toNioPath()));
            assertSame(model, projectAdapter.getModel());
            assertEquals("project-adapter", projectAdapter.getCommandLine());
            assertEquals("project-adapter --changed", view.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAWriteOverAFileChangedOnDiskWhichTheVfsHasNotSeenChangesNothing() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var model = projectAdapter.getModel();
        Path template = projectAdapter.getFolder().resolve(TEMPLATE);
        // As a pull of the VCS outside of the IDE, which the VFS hasn't refreshed
        var external = JsonParser.parseString(readString(template)).getAsJsonObject();
        external.addProperty("changedOutsideOfTheIde", true);
        Files.writeString(template, external.toString());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        var result = adapters.write(projectAdapter, model.toBuilder().command("project-adapter --changed").build());

        assertEquals(WriteResult.FAILED, result);
        assertEquals(List.of(changedSinceRead(projectAdapter.getFolder())), failures);
        assertEquals("the file must keep what changed outside of the IDE", external.toString(), readString(template));
        assertSame(model, projectAdapter.getModel());
    }

    public void testAnApplyOfADebugAdapterRemovedDuringItsWriteSaysSo() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            adapters.unregister(projectAdapter);
                        }
                    }
                });

        // The Settings dialog stays open on OK, and says why
        assertThrows(ConfigurationException.class, DAPBundle.message("dap.project.write.unregistered.apply",
                projectAdapter.getDisplayName()), view::apply);
        projectAdapters.remove(projectAdapter);
    }

    public void testAnApplyOfADebugAdapterReplacedDuringItsWriteLeavesTheFolderOfTheOneWhichReplacedIt()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var before = DebugAdapterFolderContent.read(folderOf(projectAdapter));
        // Of the same folder, as when the folder is read again
        var replacement = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), projectAdapter.getModel(),
                projectAdapter.getFolder());
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && adapters.getDebugAdapterServer(projectAdapter.getId()) == projectAdapter) {
                            adapters.unregister(projectAdapter);
                            registerProjectAdapter(replacement);
                        }
                    }
                });

        assertThrows(ConfigurationException.class, DAPBundle.message("dap.project.write.unregistered.apply",
                projectAdapter.getDisplayName()), view::apply);

        assertSame(replacement, adapters.getDebugAdapterServer(projectAdapter.getId()));
        assertEquals("the folder of the debug adapter which replaced it must not change", before,
                DebugAdapterFolderContent.read(folderOf(projectAdapter)));
        assertEquals("project-adapter", replacement.getModel().command());
        projectAdapters.remove(projectAdapter);
    }

    public void testThePageOfAProjectAdapterEditsTheEnvironmentOfThisMachineWhichTheFolderDoesntHave()
            throws Exception {
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var view = openView(projectAdapter);

        var fields = UIUtil.findComponentsOfType(view.getComponent(), EnvironmentVariablesComponent.class);
        assertTrue("the page shows the environment variables of this machine (#2815)",
                fields.stream().anyMatch(Component::isVisible));
        view.setEnvData(EnvironmentVariablesData.create(Map.of("NOT_SHARED", "1"), false));
        assertTrue(view.isModified());
        view.apply();
        assertFalse(view.isModified());

        assertEquals(Map.of("NOT_SHARED", "1"), projectAdapter.getUserEnvironmentVariables());
        assertFalse(projectAdapter.isIncludeSystemEnvironmentVariables());
        assertFalse("the environment variables stay out of the folder",
                DebugAdapterFolderContent.read(folderOf(projectAdapter)).files().values().stream()
                        .anyMatch(text -> text.contains("NOT_SHARED")));
    }

    public void testAModelOfAnotherDebugAdapterChangesNoFile() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path template = projectAdapter.getFolder().resolve(TEMPLATE);
        String before = readString(template);
        var ofAnotherId = model(UUID.randomUUID().toString()).toBuilder().command("project-adapter --other").build();

        assertThrows(IllegalArgumentException.class, () -> adapters.write(projectAdapter, ofAnotherId));

        assertEquals("the folder must not change", before, readString(template));
        assertEquals("project-adapter", projectAdapter.getModel().command());
    }

    public void testAnApplyOfADebugAdapterRemovedSinceItsPageWasOpenedSavesNothing() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var view = openView(projectAdapter);
        adapters.unregister(projectAdapter);
        projectAdapters.remove(projectAdapter);
        view.setCommandLine("project-adapter --edited");

        assertThrows(ConfigurationException.class, DAPBundle.message("dap.project.unregistered.apply",
                projectAdapter.getDisplayName()), view::apply);

        assertFalse("the folder must not be written", Files.exists(projectAdapter.getFolder()));
        assertEquals("project-adapter", projectAdapter.getCommandLine());
    }

    public void testTheCommandOfAnInstallerWhichNeedsAnotherTransportStaysOnThisMachine() throws Exception {
        Path folderPath = writeInstalledFolder(UUID.randomUUID().toString());
        Path template = folderPath.resolve(TEMPLATE);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        assertSame(UserDefinedTransport.STDIO, projectAdapter.getTransport());
        String before = readString(template);
        String kept = DAPBundle.message("dap.project.installer.transport.kept", projectAdapter.getDisplayName(),
                folderPath.getFileName().toString());
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (kept.equals(notification.getContent())) {
                    notifications.add(notification);
                }
            }
        });
        var updater = new UICommandLineUpdater(projectAdapter);

        // A command which takes the port, which listens on a socket, twice, as when the installer runs again
        updater.setCommandLine("installed-adapter --port ${port}");
        dispatchTheEventsQueuedSoFar();
        updater.setCommandLine("installed-adapter --port ${port}");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the folder, whose transport all OSes share, must not change", before, readString(template));
        assertSame(UserDefinedTransport.STDIO, projectAdapter.getModel().transport());
        assertEquals("adapter --stdio", projectAdapter.getModel().command());
        assertEquals("the debug adapter must use the command of the installer on this machine",
                "installed-adapter --port ${port}", projectAdapter.getCommandLine());
        assertNotSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getTransport().mode());
        PlatformTestUtil.waitWithEventsDispatching("the user must be told", () -> !notifications.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        // Not a second time once the events queued since have run
        dispatchTheEventsQueuedSoFar();
        assertEquals("the user must be told once", 1, notifications.size());
    }

    public void testTheCommandOfAnInstallerWhichWouldNeedASocketInTheFolderStaysOnThisMachine() throws Exception {
        String serverId = UUID.randomUUID().toString();
        // Without a socket: the command of this OS takes the port, which gives a socket here, and the default command
        // of the other OSes talks over the standard input and output
        Path folderPath = folder(getProject(), "installed");
        Files.createDirectories(folderPath);
        Path template = folderPath.resolve(TEMPLATE);
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Installed",
                  "launch": {
                    "default": "adapter --stdio",
                    "%s": "adapter --port ${port}"
                  }
                }
                """.formatted(serverId, ServerTemplate.OS_KEY));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        assertNotSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getTransport().mode());
        String before = readString(template);
        String kept = DAPBundle.message("dap.project.installer.transport.kept", projectAdapter.getDisplayName(),
                folderPath.getFileName().toString());
        var notifications = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.WARNING);

        // A command without the port, which keeps the socket of this machine, but which the folder would need a socket
        // for, which the default command of the other OSes would then take
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        PlatformTestUtil.waitWithEventsDispatching("the user must be told", () -> notifications.contains(kept),
                IN_MEMORY_TIMEOUT_SECONDS);
        dispatchTheEventsQueuedSoFar();

        assertEquals("the folder, whose transport all OSes share, must not change", before, readString(template));
        assertEquals("the debug adapter must use the command of the installer on this machine", "installed-adapter",
                projectAdapter.getCommandLine());
        assertEquals("adapter --port ${port}", projectAdapter.getModel().command());
    }

    public void testTheModelOfADebugAdapterOfTheProjectHasTheCommandOfItsFolderRatherThanThatOfAnInstaller()
            throws Exception {
        Path folderPath = writeInstalledFolder(UUID.randomUUID().toString());
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        // A command of an installer which takes the port, over a socket, which the folder, over the standard input and
        // output, can't take: the debug adapter uses it on this machine only
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --port ${port}");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-adapter --port ${port}", projectAdapter.getCommandLine());
        assertNotSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getTransport().mode());

        var model = ProjectDebugAdapterModel.of(projectAdapter);

        assertEquals("the model must have the command of the folder, which the team shares", "adapter --stdio",
                model.command());
        assertSame(UserDefinedTransport.Mode.STDIO, model.transport().mode());
    }

    public void testTheCommandOfAnInstallerWhoseFolderTookAnotherTransportSinceStaysOnThisMachine() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path template = projectAdapter.getFolder().resolve(TEMPLATE);
        String kept = DAPBundle.message("dap.project.installer.transport.kept", projectAdapter.getDisplayName(),
                projectAdapter.getFolder().getFileName().toString());
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (kept.equals(notification.getContent())) {
                    notifications.add(notification);
                }
            }
        });
        var installer = new UICommandLineUpdater(projectAdapter);
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // The installer sets a command for the transport which the folder has still, while an Apply writes another one,
        // as while a dialog asks to check out a file of the folder: the write of the command is queued
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && !"installed-adapter --stdio".equals(projectAdapter.getCommandLine())) {
                            installer.setCommandLine("installed-adapter --stdio");
                        }
                    }
                });

        var result = adapters.update(projectAdapter, new UpdateDebugAdapterServerRequest(projectAdapter,
                projectAdapter.getDisplayName(), null, Map.of(), true, "project-adapter --port ${port}", 0, null,
                List.of(), mappings(PATTERN), null, null, null, false, null,
                UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO), true);
        assertWritten(projectAdapter, result.write());
        // The debug adapter kept the command and the transport which the installer set during the write: the update
        // changed neither, which the listeners aren't told of
        var event = result.event();
        assertFalse("the command which the installer set during the write isn't a change of the update",
                event != null && event.commandChanged);
        assertFalse("nor is its transport", event != null && event.transportChanged);
        // Once the queued write of the command has run, which tells the user that it keeps it on this machine
        PlatformTestUtil.waitWithEventsDispatching("the user must be told", () -> !notifications.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        dispatchTheEventsQueuedSoFar();

        assertFalse("the folder must not take a command which needs another transport than its own",
                readString(template).contains("installed-adapter"));
        assertNotSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getModel().transport().mode());
        assertEquals("project-adapter --port ${port}", projectAdapter.getModel().command());
        assertEquals("the debug adapter must use the command of the installer on this machine",
                "installed-adapter --stdio", projectAdapter.getCommandLine());
        assertSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getTransport().mode());
        assertEquals("the user must be told once", 1, notifications.size());
    }

    public void testTheModelOfADebugAdapterOfTheProjectKeepsTheMappingsWhichThisIdeCantResolve() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "unresolved");
        Files.createDirectories(folderPath);
        // The language of a plugin which this IDE doesn't have
        Files.writeString(folderPath.resolve(TEMPLATE), """
                {
                  "id": "%s",
                  "name": "Unresolved",
                  "launch": {
                    "default": "adapter --stdio"
                  },
                  "languageMappings": [
                    {"language": "NoSuchLanguage", "languageId": "x"}
                  ],
                  "fileTypeMappings": [
                    {"fileType": {"patterns": ["%s"]}}
                  ]
                }
                """.formatted(serverId, PATTERN));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var model = new DebugAdapterFolderReader().read(folder);
        assertEquals(1, model.mappings().size());
        assertEquals(1, model.unresolvedMappings().size());
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model, folderPath));

        var exported = ProjectDebugAdapterModel.of(projectAdapter);

        assertEquals("the mapping which this IDE resolves must stay", model.mappings(), exported.mappings());
        assertEquals("the mapping of a language which this IDE doesn't have must stay", model.unresolvedMappings(),
                exported.unresolvedMappings());
    }

    public void testAnApplyBeforeTheWriteOfTheCommandOfAnInstallerKeepsTheCommandOfTheApply() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);

        // The installer's command, whose write waits for the event dispatch thread, where the user applies another
        // command before it runs
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        assertEquals("installed-adapter", projectAdapter.getCommandLine());
        view.setCommandLine("project-adapter --applied");
        view.apply();
        dispatchTheEventsQueuedSoFar();

        assertEquals("the command of the apply must stay", "project-adapter --applied",
                projectAdapter.getCommandLine());
        assertEquals("project-adapter --applied", projectAdapter.getModel().command());
        VirtualFile folder = folderOf(projectAdapter);
        assertEquals("project-adapter --applied", new DebugAdapterFolderReader().read(folder).command());
        assertFalse("the folder must not get the command of the installer",
                readString(projectAdapter.getFolder().resolve(TEMPLATE)).contains("installed-adapter"));
    }

    public void testAnInstallerWhichSetsAnotherCommandDuringTheWriteOfItsCommandGetsTheLastOneWritten()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var installer = new UICommandLineUpdater(projectAdapter);
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder, which lets the installer, which runs again, set
        // its command
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && "installed-adapter --first".equals(projectAdapter.getCommandLine())) {
                            installer.setCommandLine("installed-adapter --second");
                        }
                    }
                });

        installer.setCommandLine("installed-adapter --first");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the last command of the installer must stay", "installed-adapter --second",
                projectAdapter.getCommandLine());
        assertEquals("installed-adapter --second", projectAdapter.getModel().command());
        assertTrue(readString(projectAdapter.getFolder().resolve(TEMPLATE)).contains("installed-adapter --second"));
    }

    public void testAnInstallerWhichSetsAnotherCommandAsTheWriteOfItsCommandBeginsGetsTheLastOneWritten() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var installer = new UICommandLineUpdater(projectAdapter);
        installer.setCommandLine("installed-adapter --first");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-adapter --first", projectAdapter.getModel().command());

        // The write of the command of the installer, as the installer queues it. Its change runs once the write found
        // that the debug adapter still uses that command, and before the write begins: there, the installer, which
        // runs again, sets another command, as it could from its thread at that moment
        adapters.writeLater(projectAdapter, model -> {
            installer.setCommandLine("installed-adapter --second");
            return model.toBuilder().command("installed-adapter --first").build();
        }, new CommandLineAndTransport("installed-adapter --first", UserDefinedTransport.STDIO));
        dispatchTheEventsQueuedSoFar();

        assertEquals("the last command of the installer must stay", "installed-adapter --second",
                projectAdapter.getCommandLine());
        assertEquals("installed-adapter --second", projectAdapter.getModel().command());
        assertTrue(readString(projectAdapter.getFolder().resolve(TEMPLATE)).contains("installed-adapter --second"));
    }

    public void testAnInstallerWhichSetsACommandOfAnotherTransportAsTheWriteOfItsCommandRunsKeepsItOnThisMachine()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var before = DebugAdapterFolderContent.read(folderOf(projectAdapter));
        var installer = new UICommandLineUpdater(projectAdapter);
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder, which lets the installer, which runs again, set a
        // command which takes the port, over a socket, which the folder, over the standard input and output, can't take
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && "installed-adapter --stdio".equals(projectAdapter.getCommandLine())) {
                            installer.setCommandLine("installed-adapter --port ${port}");
                        }
                    }
                });

        installer.setCommandLine("installed-adapter --stdio");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the folder must not take a command which the debug adapter no longer uses", before,
                DebugAdapterFolderContent.read(folderOf(projectAdapter)));
        assertEquals("project-adapter", projectAdapter.getModel().command());
        assertEquals("the debug adapter must use the last command of the installer on this machine",
                "installed-adapter --port ${port}", projectAdapter.getCommandLine());
        assertNotSame(UserDefinedTransport.Mode.STDIO, projectAdapter.getTransport().mode());
    }

    public void testACreateOfTheIdOfADebugAdapterOfTheProjectWritesNoFolder() {
        String serverId = UUID.randomUUID().toString();
        var existing = registerProjectAdapter(serverId);
        Path folders = ProjectServersLoader.getFolder(getProject()).resolve(ProjectServersLoader.DEBUG_ADAPTERS_FOLDER);

        var result = ProjectDebugAdapters.getInstance(getProject())
                .create(model(serverId).toBuilder().name("Created adapter").build());

        assertNull(result.definition());
        assertNotNull(result.failure());
        assertEquals(DAPBundle.message("dap.project.create.taken", existing.getDisplayName()),
                result.failure().detail());
        assertEquals(folders, result.folder());
        assertFalse("nothing is written", Files.exists(folders.resolve("Created adapter")));
        assertSame(existing, ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServer(serverId));
    }

    public void testAFolderCreatedDuringTheWriteOfANewOneKeepsItsFiles() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folder(getProject(), "created")));
        Path folderPath = projectAdapter.getFolder();
        assertFalse(Files.exists(folderPath));
        Path template = folderPath.resolve(TEMPLATE);
        String created = "{\"createdDuringTheWrite\": true}";
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file, which lets another write create the folder, as a pull of the VCS
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && !Files.exists(folderPath)) {
                            try {
                                Files.createDirectories(folderPath);
                                Files.writeString(template, created);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });

        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        var result = adapters.write(projectAdapter, projectAdapter.getModel());

        assertEquals("the folder created during the write must stay as it was created", created, readString(template));
        assertEquals(WriteResult.FAILED, result);
        assertEquals(List.of(changedSinceRead(folderPath)), failures);
    }

    public void testAFileSavedDuringTheWriteOfItsFolderKeepsItsChange() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile template = folderOf(projectAdapter).findChild(TEMPLATE);
        assertNotNull(template);
        var saved = JsonParser.parseString(readString(template.toNioPath())).getAsJsonObject();
        saved.addProperty("savedDuringTheWrite", true);
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder, which lets the user save a change of the file
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && !readString(template.toNioPath()).contains("savedDuringTheWrite")) {
                            try {
                                WriteAction.run(() -> VfsUtil.saveText(template, saved.toString()));
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });

        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        var result = adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --changed").build());

        assertTrue("the change saved during the write must stay",
                readString(template.toNioPath()).contains("savedDuringTheWrite"));
        assertEquals(WriteResult.FAILED, result);
        assertEquals(List.of(changedSinceRead(projectAdapter.getFolder())), failures);
        assertEquals("project-adapter", projectAdapter.getModel().command());
        assertEquals("project-adapter", projectAdapter.getCommandLine());
    }

    public void testAnApplyKeepsTheCommandOfAnInstallerWhichTheFolderCouldNotTake() throws Exception {
        Path folderPath = writeInstalledFolder(UUID.randomUUID().toString());
        Path template = folderPath.resolve(TEMPLATE);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        VirtualFile templateFile = folder.findChild(TEMPLATE);
        assertNotNull(templateFile);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        WriteAction.run(() -> templateFile.setWritable(false));
        try {
            new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --stdio");
            dispatchTheEventsQueuedSoFar();
        } finally {
            WriteAction.run(() -> templateFile.setWritable(true));
        }
        assertEquals("adapter --stdio", projectAdapter.getModel().command());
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
        assertEquals("the page must show the command which the debug adapter uses", "installed-adapter --stdio",
                view.getCommandLine());

        // An edit of another field, once the folder can be written
        view.setInstallerConfiguration("{\"name\": \"Installer\"}");
        view.apply();

        assertEquals("the debug adapter must keep the command of the installer", "installed-adapter --stdio",
                projectAdapter.getCommandLine());
        assertEquals("installed-adapter --stdio", view.getCommandLine());
        assertFalse(view.isModified());
        assertEquals("a new page must show it too", "installed-adapter --stdio", openView(projectAdapter).getCommandLine());
        assertTrue("the debug adapter must not be told of another command",
                changes.stream().noneMatch(event -> event.commandChanged));
        String text = readString(template);
        var launch = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("launch");
        assertEquals("the folder must keep its command: " + text, "adapter --stdio",
                launch.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertFalse(text, launch.has(ServerTemplate.OS_KEY));
        assertEquals("adapter --stdio", projectAdapter.getModel().command());
        assertNotNull("the edit must be written", folder.findChild(INSTALLER_FILE_NAME));
    }

    private @NotNull DebugAdapterServerView openView(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        var view = new DebugAdapterServerView(adapter, null, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        return view;
    }

    public void testARemoveOfADebugAdapterWhichAnotherOneOfItsFolderReplacedMeanwhileDeletesNothing() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path folderPath = projectAdapter.getFolder();
        String commandName = DAPBundle.message("dap.project.remove.command", projectAdapter.getDisplayName());
        List<ProjectUserDefinedDebugAdapterServerDefinition> replacedBy = new CopyOnWriteArrayList<>();
        // As a listener of the command, or an event while a dialog asked to check out a file: the debug adapter of the
        // id is another one of the same folder now
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && replacedBy.isEmpty()) {
                            adapters.unregister(projectAdapter);
                            replacedBy.add(registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(
                                    getProject(), projectAdapter.getModel(), folderPath)));
                        }
                    }
                });

        var failure = adapters.remove(projectAdapter);

        assertEquals(1, replacedBy.size());
        assertNotNull("the folder is the one of the other debug adapter", failure);
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertTrue("nothing is deleted", Files.exists(folderPath.resolve(ServerTemplate.TEMPLATE_FILE_NAME)));
        assertSame(replacedBy.get(0), adapters.getDebugAdapterServer(serverId));
    }

    public void testARemoveOfAFolderWhichAPullRenamedSaysSo() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path folderPath = projectAdapter.getFolder();
        // As a pull while the modal Settings dialog holds its load
        Files.move(folderPath, folderPath.resolveSibling("renamed-adapter"));

        var failure = adapters.remove(projectAdapter);

        assertNotNull("the debug adapter would come back from the renamed folder", failure);
        assertEquals(FolderWriteFailure.Kind.RENAMED, failure.kind());
        assertSame("the debug adapter stays", projectAdapter,
                adapters.getDebugAdapterServer(projectAdapter.getId()));
    }

    public void testARemoveOfADebugAdapterWhichIsntRegisteredDeletesNothingAndAsksNothing() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path folderPath = projectAdapter.getFolder();
        // Replaced with another one of the same folder since the caller took it, as by a load
        adapters.unregister(projectAdapter);
        var other = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                projectAdapter.getModel(), folderPath));
        // In which the user typed since, which the removal of the other one would ask about
        var template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                folderPath.resolve(ServerTemplate.TEMPLATE_FILE_NAME));
        assertNotNull(template);
        var document = FileDocumentManager.getInstance().getDocument(template);
        assertNotNull(document);
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, " "));
        FolderWriteFailure failure;
        try {
            failure = adapters.remove(projectAdapter);
        } finally {
            FileDocumentManager.getInstance().reloadFromDisk(document);
        }

        assertNotNull(failure);
        assertEquals("the folder is the one of another debug adapter", FolderWriteFailure.Kind.CHANGED,
                failure.kind());
        assertTrue("nothing is deleted", Files.exists(folderPath.resolve(ServerTemplate.TEMPLATE_FILE_NAME)));
        assertSame(other, adapters.getDebugAdapterServer(serverId));
    }

    /**
     * Writes the folder of a debug adapter of the given id, over the standard input and output, with its command under
     * default only, as a teammate on another OS shares it.
     *
     * @return the folder.
     */
    private @NotNull Path writeInstalledFolder(@NotNull String serverId) throws IOException {
        Path folderPath = folder(getProject(), "installed");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(TEMPLATE), """
                {
                  "id": "%s",
                  "name": "Installed",
                  "launch": {
                    "default": "adapter --stdio"
                  }
                }
                """.formatted(serverId));
        return folderPath;
    }

    /**
     * Records the writes of the content of the files of the given folder, until the end of the test.
     */
    private @NotNull List<VFileEvent> recordWrites(@NotNull VirtualFile folder) {
        List<VFileEvent> writes = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        events.stream()
                                .filter(event -> event instanceof VFileContentChangeEvent
                                        && folder.equals(event.getFile().getParent()))
                                .forEach(writes::add);
                    }
                });
        return writes;
    }

    private static @NotNull List<String> childNames(@NotNull VirtualFile folder) {
        return Arrays.stream(folder.getChildren()).map(VirtualFile::getName).sorted().toList();
    }

    private static @NotNull VirtualFile folderOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(adapter.getFolder());
        assertNotNull("the folder of the project adapter must be written", folder);
        return folder;
    }

    private static @NotNull String readString(@NotNull Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
