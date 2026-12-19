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
import com.intellij.notification.NotificationType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers.WriteResult;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertRevisionOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changedSinceRead;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.keepFromBeingPutBack;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.messageOfFailed;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordFailureNotifications;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordLogs;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordNotifications;

/**
 * A write of the folder of a language server which a project shares (#2588) which fails says why, in its own words: on
 * Apply in the dialog of the settings page, which no notification repeats, and in a notification otherwise. It puts
 * back what it changed, or names the files which it couldn't.
 */
public class ProjectLanguageServerWriteFailureTest extends ProjectLanguageServersTestCase {

    private final List<LanguageServerView> views = new ArrayList<>();

    @Override
    protected void tearDown() throws Exception {
        try {
            // While the project is open: a page computes the preview of its workspace folders in the background
            views.forEach(Disposer::dispose);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            views.clear();
            super.tearDown();
        }
    }

    public void testAnApplyOverAFolderChangedOnDiskSaysToApplyAgainWhichThenWritesIt() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile templateFile = folderOf(projectServer).findChild(TEMPLATE_FILE_NAME);
        assertNotNull(templateFile);
        Path template = templateFile.toNioPath();
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        // As a pull of the VCS outside of the IDE, which the VFS hasn't refreshed
        var external = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        external.addProperty("changedOutsideOfTheIde", true);
        Files.writeString(template, external.toString());
        var refreshed = new AtomicBoolean();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileContentChangeEvent
                                && templateFile.equals(event.getFile()))) {
                            refreshed.set(true);
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), messageOfFailed(view::apply));

        assertEquals("the file must keep what changed outside of the IDE", external.toString(),
                Files.readString(template));
        assertEquals("project-server", projectServer.getCommandLine());
        // Once the VFS has seen the change, which the write asked it to refresh, the next Apply writes the edits of the
        // page
        PlatformTestUtil.waitWithEventsDispatching("the VFS must see the change", refreshed::get,
                IN_MEMORY_TIMEOUT_SECONDS);
        view.apply();
        assertEquals("project-server --edited",
                new LanguageServerFolderReader().read(folderOf(projectServer)).command());
        assertEquals("project-server --edited", projectServer.getCommandLine());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAnApplyOfAPageLoadedBeforeAFileOfTheFolderWasAddedKeepsItUntilTheNextApply() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var name = new AtomicReference<>("Renamed once");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();
        VirtualFile folder = folderOf(projectServer);
        // Each Apply writes against the folder as the one before wrote it
        view.apply();
        name.set("Renamed twice");
        view.apply();
        assertEquals("Renamed twice", new LanguageServerFolderReader().read(folder).name());
        // Added once the page was loaded, as by a pull of the VCS, which the VFS has seen
        assertNull(folder.findChild(CLIENT_SETTINGS_FILE_NAME));
        String clientSettings = "{\"external\": true}";
        WriteAction.run(() -> folder.createChildData(this, CLIENT_SETTINGS_FILE_NAME)
                .setBinaryContent(clientSettings.getBytes(StandardCharsets.UTF_8)));
        Path clientSettingsPath = projectServer.getFolder().resolve(CLIENT_SETTINGS_FILE_NAME);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Only the name changes, but the page has the client settings which the folder had
        name.set("Renamed");
        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), messageOfFailed(view::apply));

        assertEquals("the file which the page doesn't show must stay", clientSettings,
                Files.readString(clientSettingsPath));
        assertEquals("Renamed twice", projectServer.getDisplayName());
        // The user, who was told, applies the page over the change
        view.apply();
        assertFalse("the page writes its client settings over it",
                Files.readString(clientSettingsPath).contains("external"));
        assertEquals("Renamed", new LanguageServerFolderReader().read(folder).name());
        assertEquals("Renamed", projectServer.getDisplayName());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAnApplyOfAPageOpenedAfterTheSettingsWereSavedToTheFolderKeepsThem() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer,
                projectServer.getModel().toBuilder().configuration("{\"shared\": 1}").build()));
        // Saved once the model of the language server was made, as by a pull of the VCS, which the VFS has seen, before
        // the page is opened: the page shows the model, which doesn't have them
        VirtualFile settings = folderOf(projectServer).findChild(SETTINGS_FILE_NAME);
        assertNotNull(settings);
        String external = "{\"shared\": 2}";
        WriteAction.run(() -> settings.setBinaryContent(external.getBytes(StandardCharsets.UTF_8)));
        var name = new AtomicReference<>("Renamed");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();

        // Only the name changes, but the page has the settings of the model
        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), messageOfFailed(view::apply));

        assertEquals("the settings which the page doesn't show must stay", external,
                Files.readString(settings.toNioPath()));
        assertEquals("Project server", projectServer.getDisplayName());
    }

    public void testAnApplyAgainAfterAChangeOfTheFolderWritesOverThatChangeAndNoOther() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        VirtualFile folder = folderOf(projectServer);
        WriteAction.run(() -> folder.createChildData(this, CLIENT_SETTINGS_FILE_NAME)
                .setBinaryContent("{\"external\": 1}".getBytes(StandardCharsets.UTF_8)));
        Path clientSettings = projectServer.getFolder().resolve(CLIENT_SETTINGS_FILE_NAME);
        String changed = LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder());
        assertEquals(changed, messageOfFailed(view::apply));
        // Changed again before the user applies the page over the change which the user was told of
        String edited = "{\"external\": 2}";
        VirtualFile clientSettingsFile = folder.findChild(CLIENT_SETTINGS_FILE_NAME);
        assertNotNull(clientSettingsFile);
        WriteAction.run(() -> clientSettingsFile.setBinaryContent(edited.getBytes(StandardCharsets.UTF_8)));

        assertEquals("a change which the user wasn't told of stops the Apply too", changed,
                messageOfFailed(view::apply));

        assertEquals(edited, Files.readString(clientSettings));
        assertEquals("project-server", projectServer.getCommandLine());
        // Told of this one too, the user applies the page over it
        view.apply();
        assertFalse("the page writes its client settings over it",
                Files.readString(clientSettings).contains("external"));
        assertEquals("project-server --edited", new LanguageServerFolderReader().read(folder).command());
        assertEquals("project-server --edited", projectServer.getCommandLine());
    }

    public void testAnApplyOverAFileAddedOnDiskWhichTheVfsHasNotSeenAndWhichTheWriteLeavesOutChangesNothing()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var name = new AtomicReference<>("Renamed");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();
        assertNull("the write leaves out client settings without values",
                folderOf(projectServer).findChild(CLIENT_SETTINGS_FILE_NAME));
        // As a pull of the VCS outside of the IDE, which the VFS hasn't refreshed
        Path clientSettings = projectServer.getFolder().resolve(CLIENT_SETTINGS_FILE_NAME);
        String external = "{\"external\": true}";
        Files.writeString(clientSettings, external);

        // Only the name changes: the write has nothing to do with the client settings
        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), messageOfFailed(view::apply));

        assertEquals(external, Files.readString(clientSettings));
        assertEquals("Project server", projectServer.getDisplayName());
    }

    public void testAnApplyAfterOneWhichWroteTheFolderWritesAgainstWhatItWroteRatherThanAChangeMadeSince()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        VirtualFile folder = folderOf(projectServer);
        String external = "{\"external\": true}";
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        var added = new AtomicBoolean();
        // As by a pull of the VCS as soon as the Apply wrote the folder, before the page takes what it wrote
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandFinished(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && added.compareAndSet(false, true)) {
                            try {
                                WriteAction.run(() -> folder.createChildData(this, CLIENT_SETTINGS_FILE_NAME)
                                        .setBinaryContent(external.getBytes(StandardCharsets.UTF_8)));
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        view.apply();
        assertTrue(added.get());
        assertEquals("project-server --edited", projectServer.getCommandLine());
        view.setCommandLine("project-server --edited twice");

        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), messageOfFailed(view::apply));

        assertEquals("the client settings which the page doesn't show must stay", external,
                Files.readString(projectServer.getFolder().resolve(CLIENT_SETTINGS_FILE_NAME)));
        assertEquals("project-server --edited", projectServer.getCommandLine());
    }

    public void testAnApplyWhichWouldCreateTheSettingsBesideAFileOfTheirNameInAnotherCaseSaysSo() throws Exception {
        // The folder of a teammate whose settings LSP4IJ doesn't read, as they aren't named settings.json, where the
        // file system may ignore the case
        Path folderPath = folder(getProject(), "project-server");
        Files.createDirectories(folderPath);
        String teammates = "{\"teammate\": true}";
        Files.writeString(folderPath.resolve("Settings.json"), teammates);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        VirtualFile teammatesFile = LanguageServerFolderContent.child(folder, "Settings.json");
        assertNotNull(teammatesFile);
        // Open in an editor, with changes which the user didn't save, which the write doesn't touch
        FileEditorManager.getInstance(getProject()).openFile(teammatesFile, true);
        var documents = FileDocumentManager.getInstance();
        Document document = documents.getDocument(teammatesFile);
        assertNotNull(document);
        String typed = "{\"typed\": true}";
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(typed));
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folderPath, newMockServer()));
        var name = new AtomicReference<>("Renamed");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();
        try {
            String message = messageOfFailed(view::apply);

            // Not that Settings.json has unsaved changes, which the write doesn't touch
            assertTrue(message, message.contains("Rename or delete Settings.json in " + folderPath));
            assertTrue(message, message.contains("it is the same file as settings.json, which LSP4IJ writes"));
            assertEquals(typed, document.getText());
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals("the file of the teammate must keep its content", teammates,
                    Files.readString(folderPath.resolve("Settings.json")));
            try (var children = Files.list(folderPath)) {
                assertEquals("nothing is written", List.of("Settings.json"),
                        children.map(child -> child.getFileName().toString()).toList());
            }
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(teammatesFile);
            documents.reloadFromDisk(document);
        }
    }

    public void testANewFileWhichAFileOfItsNameInAnotherCaseTakesDuringTheWriteLeavesThatFile() throws Exception {
        aNewFileWhichAFileOfItsNameInAnotherCaseTakesDuringTheWriteLeavesThatFile(false);
    }

    public void testANewBaseWhichADirectoryOfItsNameInAnotherCaseTakesDuringTheWriteLeavesThatDirectory()
            throws Exception {
        aNewFileWhichAFileOfItsNameInAnotherCaseTakesDuringTheWriteLeavesThatFile(true);
    }

    /**
     * Writes settings.json, or base/template.json, where a tool creates Settings.json, or the directory Base, as the
     * command of the write begins, once the files of the write were checked.
     */
    private void aNewFileWhichAFileOfItsNameInAnotherCaseTakesDuringTheWriteLeavesThatFile(boolean base)
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        String teammates = "{\"teammate\": true}";
        String clash = base ? "Base" : "Settings.json";
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        var created = new AtomicBoolean();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && created.compareAndSet(false, true)) {
                            try {
                                WriteAction.run(() -> {
                                    VirtualFile teammatesFile = base
                                            ? folder.createChildDirectory(this, clash)
                                            .createChildData(this, "notes.json")
                                            : folder.createChildData(this, clash);
                                    teammatesFile.setBinaryContent(teammates.getBytes(StandardCharsets.UTF_8));
                                });
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        // The file, or directory, which the write would create beside the one of the other case, where the file system
        // tells the case apart
        String wouldCreate = base ? BASE_FOLDER : SETTINGS_FILE_NAME;
        List<String> creations = new ArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        events.stream()
                                .filter(event -> event instanceof VFileCreateEvent create
                                        && folder.equals(create.getParent())
                                        && create.getChildName().equalsIgnoreCase(wouldCreate))
                                .forEach(event -> creations.add(((VFileCreateEvent) event).getChildName()));
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var model = base
                ? projectServer.getModel().toBuilder().templateBase(LanguageServerTemplateBase.of(source)).build()
                : projectServer.getModel().toBuilder().configuration("{\"shared\": 1}").build();

        var result = servers.write(projectServer, model);

        assertTrue(created.get());
        assertEquals("the write creates nothing of that name", List.of(clash), creations);
        // On every OS: where the file system ignores the case, the write would write over it, and delete it as it put
        // back what it changed; elsewhere, the folder would have both, which a teammate on another OS can't check out
        assertEquals(WriteResult.FAILED, result);
        dispatchTheEventsQueuedSoFar();
        assertEquals(1, failures.size());
        assertTrue(failures.get(0), failures.get(0).contains("Rename or delete " + clash + " in "));
        Path teammatesPath = base
                ? projectServer.getFolder().resolve(clash).resolve("notes.json")
                : projectServer.getFolder().resolve(clash);
        assertEquals("the file of the teammate must keep its content", teammates, Files.readString(teammatesPath));
        try (var children = Files.list(projectServer.getFolder())) {
            List<String> names = children.map(child -> child.getFileName().toString()).toList();
            assertTrue(names.toString(), names.contains(clash));
            assertFalse("nothing is created beside it: " + names,
                    names.contains(base ? BASE_FOLDER : SETTINGS_FILE_NAME));
        }
    }

    public void testAnApplyAfterAnInstallerWroteItsCommandWritesThePage() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var name = new AtomicReference<>("Project server");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();
        // As an installer which runs from the Installer tab of the page, which writes its command to the folder
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-server", projectServer.getCommandLine());

        // A write of LSP4IJ, not a change of the folder which the page doesn't show
        name.set("Renamed");
        view.apply();

        assertEquals("Renamed", new LanguageServerFolderReader().read(folderOf(projectServer)).name());
        assertEquals("Renamed", projectServer.getDisplayName());
        assertEquals("installed-server", projectServer.getCommandLine());
        ProjectServerTestSupport.assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    public void testABackgroundWriteWhileTheIdeIsStillReadingTheFolderWritesOnceItHasReadIt() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile template = folderOf(projectServer).findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        byte[] written = template.contentsToByteArray();
        // A change which the VFS saw, and which was undone on disk since, as by a tool outside of the IDE, which the
        // VFS hasn't seen yet: the folder on disk has the revision of the model
        WriteAction.run(() -> template.setBinaryContent("{\"changed\": true}".getBytes(StandardCharsets.UTF_8)));
        Files.write(template.toNioPath(), written);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        Path settings = projectServer.getFolder().resolve(SETTINGS_FILE_NAME);

        // As a template update, in the background
        servers.writeLater(projectServer, model -> model.toBuilder().configuration("{\"later\": 1}").build(),
                ProjectLanguageServers.CommandLine.KEPT);

        PlatformTestUtil.waitWithEventsDispatching("the write must be made again once the VFS has read the folder",
                () -> Files.exists(settings), IN_MEMORY_TIMEOUT_SECONDS);
        dispatchTheEventsQueuedSoFar();
        assertEquals("the user isn't told of a write which is made", List.of(), failures);
        assertEquals(JsonParser.parseString("{\"later\": 1}"), JsonParser.parseString(Files.readString(settings)));
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    public void testAnApplyWhichKeepsItsCommandOverThatOfAnInstallerSaysTheFolderChanged() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var view = new LanguageServerView(projectServer, () -> "Project server", false, getProject());
        views.add(view);
        view.reset();
        // The user types a command, which the page keeps over that of an installer which runs from its Installer tab
        view.setCommandLine("user-server");
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-server", new LanguageServerFolderReader().read(folderOf(projectServer)).command());

        // Rather than write the command of the user over that of the installer without a word
        assertEquals(LanguageServerBundle.message("language.server.project.write.changed.apply",
                projectServer.getFolder()), messageOfFailed(view::apply));
        assertEquals("installed-server", new LanguageServerFolderReader().read(folderOf(projectServer)).command());

        // Which the next Apply does, as the user's choice
        view.apply();
        assertEquals("user-server", new LanguageServerFolderReader().read(folderOf(projectServer)).command());
    }

    public void testAFailedApplyOfACommandWhichAnInstallerSetTooKeepsItOverAnInstallerDuringTheWrite()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        var name = new AtomicReference<>("Project server");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();
        // The user types a command, which an installer stores too, exactly, and edits both files of the folder
        view.setCommandLine("user-server");
        name.set("Renamed");
        view.setConfigurationContent("{\"edited\": true}");
        var installer = new UICommandLineUpdater(projectServer, getProject());
        installer.setCommandLine("user-server");
        dispatchTheEventsQueuedSoFar();
        // And another installer during the write of the page, which a change of the folder by a listener of its
        // first change then fails
        var changed = new AtomicBoolean();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        for (var event : events) {
                            if (event instanceof VFileContentChangeEvent && folder.equals(event.getFile().getParent())
                                    && changed.compareAndSet(false, true)) {
                                installer.setCommandLine("installed-server");
                                String other = TEMPLATE_FILE_NAME.equals(event.getFile().getName())
                                        ? SETTINGS_FILE_NAME
                                        : TEMPLATE_FILE_NAME;
                                try {
                                    folder.findChild(other).setBinaryContent(
                                            "{\"teammate\": true}".getBytes(StandardCharsets.UTF_8));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            }
                        }
                    }
                });
        recordFailureNotifications(getProject(), getTestRootDisposable());

        messageOfFailed(view::apply);

        assertTrue("a listener must have changed the folder", changed.get());
        assertEquals("installed-server", projectServer.getCommandLine());
        assertEquals("the page keeps the command which the user typed, rather than take it for one of the installers",
                "user-server", view.getCommandLine());
        assertTrue(view.isModified());
    }

    public void testAnApplyAfterInstallersWroteBeforeAndAfterAResetOfThePageWritesThePage() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var name = new AtomicReference<>("Project server");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        views.add(view);
        view.reset();
        var installer = new UICommandLineUpdater(projectServer, getProject());
        installer.setCommandLine("installed-server");
        dispatchTheEventsQueuedSoFar();
        // The page takes the revision which the first installer wrote, which the second one writes over
        view.reset();
        installer.setCommandLine("installed-server --again");
        dispatchTheEventsQueuedSoFar();

        name.set("Renamed");
        view.apply();

        var written = new LanguageServerFolderReader().read(folderOf(projectServer));
        assertEquals("Renamed", written.name());
        assertEquals("installed-server --again", written.command());
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    public void testTheRevisionWhichInstallersWroteIsntTakenOnceTheLanguageServerHasAnother() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        FolderRevision before = projectServer.getRevision();
        assertNotNull(before);
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");
        dispatchTheEventsQueuedSoFar();
        FolderRevision installed = projectServer.getRevision();
        assertSame(installed, projectServer.getRevisionWrittenByInstallersOver(before));

        // A revision which no write of an installer set, as the folder was read again
        projectServer.setRevision(FolderRevision.readFromDisk(projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER));

        assertNull(projectServer.getRevisionWrittenByInstallersOver(before));
    }

    public void testAWriteWhoseFolderIsMovedAndCopiedBackAsItsCommandBeginsWritesNeither() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        String folderName = folder.getName();
        byte[] template = folder.findChild(TEMPLATE_FILE_NAME).contentsToByteArray();
        FolderRevision written = projectServer.getRevision();
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        var moved = new AtomicBoolean();
        // As a listener of the command which moves the folder away, and puts a copy of the same files in its place
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && moved.compareAndSet(false, true)) {
                            try {
                                WriteAction.run(() -> {
                                    VirtualFile parent = folder.getParent();
                                    folder.rename(this, folderName + "-moved");
                                    VfsUtil.copyDirectory(this, folder, parent.createChildDirectory(this, folderName),
                                            null);
                                });
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });

        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var result = servers.write(projectServer,
                projectServer.getModel().toBuilder().command("project-server --changed").build());

        assertTrue(moved.get());
        assertEquals("the copy must have the files of the folder", written, FolderRevision.readFromDisk(
                projectServer.getFolder(), FolderRevision.Format.LANGUAGE_SERVER));
        assertEquals("the write must not go to the folder which was moved away", WriteResult.FAILED, result);
        dispatchTheEventsQueuedSoFar();
        assertEquals(List.of(changedSinceRead(projectServer.getFolder())), failures);
        assertEquals(new String(template, StandardCharsets.UTF_8), Files.readString(
                projectServer.getFolder().resolveSibling(folderName + "-moved").resolve(TEMPLATE_FILE_NAME)));
        assertEquals(new String(template, StandardCharsets.UTF_8),
                Files.readString(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME)));
    }

    public void testAFileWhichAListenerChangesDuringTheWriteBeforeTheWriteGetsToItKeepsThatChange() throws Exception {
        aFileWhichAListenerChangesDuringTheWriteKeepsThatChange(false);
    }

    public void testAFileOfADocumentWhichAListenerChangesDuringTheWriteBeforeTheWriteGetsToItKeepsThatChange()
            throws Exception {
        aFileWhichAListenerChangesDuringTheWriteKeepsThatChange(true);
    }

    /**
     * Writes template.json and settings.json, where a listener of the change of the first of them changes the other,
     * as their editors have them open or not.
     */
    private void aFileWhichAListenerChangesDuringTheWriteKeepsThatChange(boolean open) throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        Map<String, byte[]> before = new HashMap<>();
        for (String name : List.of(TEMPLATE_FILE_NAME, SETTINGS_FILE_NAME)) {
            before.put(name, folder.findChild(name).contentsToByteArray());
            if (open) {
                FileEditorManager.getInstance(getProject()).openFile(folder.findChild(name), true);
            }
        }
        String teammates = "{\"teammate\": true}";
        var changedBy = new AtomicReference<String>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        for (var event : events) {
                            if (event instanceof VFileContentChangeEvent && folder.equals(event.getFile().getParent())
                                    && before.containsKey(event.getFile().getName())
                                    && changedBy.compareAndSet(null, event.getFile().getName())) {
                                String other = TEMPLATE_FILE_NAME.equals(event.getFile().getName())
                                        ? SETTINGS_FILE_NAME
                                        : TEMPLATE_FILE_NAME;
                                try {
                                    folder.findChild(other).setBinaryContent(
                                            teammates.getBytes(StandardCharsets.UTF_8));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        try {
            var result = servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --changed").configuration("{\"shared\": 2}").build());

            assertNotNull("a listener must have changed the other file", changedBy.get());
            assertEquals(WriteResult.FAILED, result);
            dispatchTheEventsQueuedSoFar();
            assertEquals(List.of(changedSinceRead(projectServer.getFolder())), failures);
            String first = changedBy.get();
            String other = TEMPLATE_FILE_NAME.equals(first) ? SETTINGS_FILE_NAME : TEMPLATE_FILE_NAME;
            assertEquals("the change of the listener must stay", teammates,
                    Files.readString(projectServer.getFolder().resolve(other)));
            assertEquals("what the write changed must be put back", new String(before.get(first),
                    StandardCharsets.UTF_8), Files.readString(projectServer.getFolder().resolve(first)));
        } finally {
            for (String name : before.keySet()) {
                FileEditorManager.getInstance(getProject()).closeFile(folder.findChild(name));
            }
        }
    }

    public void testAWriteWhichAChangeDuringItStopsAndWhichCantPutBackAFileSaysWhichOne() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        List<String> names = List.of(TEMPLATE_FILE_NAME, SETTINGS_FILE_NAME);
        var changedBy = new AtomicReference<VirtualFile>();
        // As a listener of the change of the first file which the write writes, which changes the other one and
        // makes the first one read-only, so that the undo of the write can't put it back
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        for (var event : events) {
                            if (event instanceof VFileContentChangeEvent && folder.equals(event.getFile().getParent())
                                    && names.contains(event.getFile().getName())
                                    && changedBy.compareAndSet(null, event.getFile())) {
                                String other = TEMPLATE_FILE_NAME.equals(event.getFile().getName())
                                        ? SETTINGS_FILE_NAME
                                        : TEMPLATE_FILE_NAME;
                                try {
                                    folder.findChild(other).setBinaryContent(
                                            "{\"teammate\": true}".getBytes(StandardCharsets.UTF_8));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                                if (!event.getFile().toNioPath().toFile().setWritable(false)) {
                                    throw new AssertionError(event.getFile() + " must be made read-only");
                                }
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        try {
            var result = servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --changed").configuration("{\"shared\": 2}").build());

            assertNotNull("a listener must have changed the other file", changedBy.get());
            assertEquals(WriteResult.FAILED, result);
            dispatchTheEventsQueuedSoFar();
            assertEquals(failures.toString(), 1, failures.size());
            assertTrue(failures.get(0), failures.get(0).startsWith(changedSinceRead(projectServer.getFolder())));
            assertTrue("the file which the write couldn't put back must be told: " + failures.get(0),
                    failures.get(0).endsWith(" " + LanguageServerBundle.message(
                            "language.server.project.write.notPutBack", changedBy.get().getPresentableUrl(),
                            projectServer.getFolder())));
        } finally {
            if (changedBy.get() != null) {
                assertTrue(changedBy.get().toNioPath().toFile().setWritable(true));
            }
        }
    }

    public void testAFileWhoseDocumentAListenerTypesInDuringTheWriteBeforeTheWriteGetsToItKeepsTheText()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        var documents = FileDocumentManager.getInstance();
        List<VirtualFile> files = List.of(folder.findChild(TEMPLATE_FILE_NAME), folder.findChild(SETTINGS_FILE_NAME));
        String typed = "{\"typed\": true}";
        var typedIn = new AtomicReference<Document>();
        // As a listener of the change of the first file, which the write writes without a document, which loads the
        // document of the other one, and types in it
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        for (var event : events) {
                            if (event instanceof VFileContentChangeEvent && files.contains(event.getFile())
                                    && typedIn.get() == null) {
                                VirtualFile other = files.get(1 - files.indexOf(event.getFile()));
                                Document document = documents.getDocument(other);
                                typedIn.set(document);
                                document.setText(typed);
                            }
                        }
                    }
                });
        try {
            var result = servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --changed").configuration("{\"shared\": 2}").build());

            assertNotNull("a listener must have typed in the other document", typedIn.get());
            assertEquals(WriteResult.FAILED, result);
            assertEquals("the text which was typed must stay", typed, typedIn.get().getText());
            assertTrue(documents.isDocumentUnsaved(typedIn.get()));
        } finally {
            if (typedIn.get() != null) {
                documents.reloadFromDisk(typedIn.get());
            }
        }
    }

    public void testADocumentWhichAListenerTypesInAfterTheWriteSavedItKeepsItsText() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .configuration("{\"shared\": 1}")
                        .initializationOptions("{\"options\": 1}")
                        .build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        var documents = FileDocumentManager.getInstance();
        Map<Document, VirtualFile> files = new HashMap<>();
        for (String name : List.of(TEMPLATE_FILE_NAME, SETTINGS_FILE_NAME)) {
            FileEditorManager.getInstance(getProject()).openFile(folder.findChild(name), true);
            files.put(documents.getDocument(folder.findChild(name)), folder.findChild(name));
        }
        String typed = "{\"typed\": true}";
        VirtualFile options = folder.findChild(INITIALIZATION_OPTIONS_FILE_NAME);
        assertNotNull(options);
        List<Document> saved = new ArrayList<>();
        // As a listener of the save of the second document which the write saves, which types in the first one, which
        // the write saved before, and changes a file which the write writes without a document next, which fails it
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
                    @Override
                    public void beforeDocumentSaving(@NotNull Document document) {
                        if (files.containsKey(document) && !saved.contains(document)) {
                            saved.add(document);
                            if (saved.size() == 2) {
                                saved.get(0).setText(typed);
                                try {
                                    options.setBinaryContent("{\"teammate\": true}".getBytes(StandardCharsets.UTF_8));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        try {
            var result = servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --changed")
                    .configuration("{\"shared\": 2}")
                    .initializationOptions("{\"options\": 2}")
                    .build());

            assertEquals(2, saved.size());
            assertEquals(WriteResult.FAILED, result);
            Document typedIn = saved.get(0);
            assertEquals("the text which was typed must stay", typed, typedIn.getText());
            assertTrue(documents.isDocumentUnsaved(typedIn));
            dispatchTheEventsQueuedSoFar();
            assertEquals(1, failures.size());
            assertTrue(failures.get(0), failures.get(0).startsWith(changedSinceRead(projectServer.getFolder())));
            assertTrue("the write, which can't put its own change back, says so: " + failures.get(0),
                    failures.get(0).contains(files.get(typedIn).getPresentableUrl()));
        } finally {
            for (var file : files.entrySet()) {
                FileEditorManager.getInstance(getProject()).closeFile(file.getValue());
                documents.reloadFromDisk(file.getKey());
            }
        }
    }

    public void testAFileWhichAListenerChangesAfterTheWriteSavedItsDocumentKeepsThatChange() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        var documents = FileDocumentManager.getInstance();
        Map<Document, VirtualFile> files = new HashMap<>();
        for (String name : List.of(TEMPLATE_FILE_NAME, SETTINGS_FILE_NAME)) {
            FileEditorManager.getInstance(getProject()).openFile(folder.findChild(name), true);
            files.put(documents.getDocument(folder.findChild(name)), folder.findChild(name));
        }
        String teammates = "{\"teammate\": true}";
        List<Document> saved = new ArrayList<>();
        // As a listener of the save of the second document which the write saves, which writes the file of the first
        // one, which the write saved before
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
                    @Override
                    public void beforeDocumentSaving(@NotNull Document document) {
                        if (files.containsKey(document) && !saved.contains(document)) {
                            saved.add(document);
                            if (saved.size() == 2) {
                                try {
                                    files.get(saved.get(0)).setBinaryContent(
                                            teammates.getBytes(StandardCharsets.UTF_8));
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        try {
            var result = servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --changed").configuration("{\"shared\": 2}").build());

            assertEquals(2, saved.size());
            assertEquals(WriteResult.FAILED, result);
            assertEquals("the change of the listener must stay", teammates,
                    Files.readString(files.get(saved.get(0)).toNioPath()));
            dispatchTheEventsQueuedSoFar();
            assertEquals(1, failures.size());
            assertTrue(failures.get(0), failures.get(0).startsWith(changedSinceRead(projectServer.getFolder())));
        } finally {
            for (var file : files.entrySet()) {
                FileEditorManager.getInstance(getProject()).closeFile(file.getValue());
                documents.reloadFromDisk(file.getKey());
            }
        }
    }

    public void testADocumentWhichAListenerTypesInDuringTheWriteBeforeTheWriteGetsToItKeepsItsText() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"shared\": 1}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        var documents = FileDocumentManager.getInstance();
        Map<Document, VirtualFile> files = new HashMap<>();
        for (String name : List.of(TEMPLATE_FILE_NAME, SETTINGS_FILE_NAME)) {
            FileEditorManager.getInstance(getProject()).openFile(folder.findChild(name), true);
            files.put(documents.getDocument(folder.findChild(name)), folder.findChild(name));
        }
        String typed = "{\"typed\": true}";
        var typedIn = new AtomicReference<Document>();
        // As a listener of the save of the first document which the write saves, which types in the other one
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
                    @Override
                    public void beforeDocumentSaving(@NotNull Document saved) {
                        if (files.containsKey(saved) && typedIn.get() == null) {
                            Document other = files.keySet().stream().filter(document -> document != saved)
                                    .findFirst().orElseThrow();
                            typedIn.set(other);
                            other.setText(typed);
                        }
                    }
                });
        try {
            var result = servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --changed").configuration("{\"shared\": 2}").build());

            assertNotNull("a listener must have typed in the other document", typedIn.get());
            assertEquals(WriteResult.FAILED, result);
            assertEquals("the text which was typed must stay", typed, typedIn.get().getText());
            assertTrue(documents.isDocumentUnsaved(typedIn.get()));
        } finally {
            for (var file : files.entrySet()) {
                FileEditorManager.getInstance(getProject()).closeFile(file.getValue());
                documents.reloadFromDisk(file.getKey());
            }
        }
    }

    public void testALanguageServerWhoseFolderCantBeReadIsntRegistered() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        Path folderPath = folder(getProject(), "unreadable");
        Files.createDirectories(folderPath.getParent());
        Files.writeString(folderPath, "not a folder");
        var logs = recordLogs(ProjectLanguageServers.class, getTestRootDisposable());
        var notifications = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.WARNING);
        String serverId = UUID.randomUUID().toString();
        try {
            assertFalse("its model would be paired with a revision which the folder may not have",
                    servers.register(newProjectServer(getProject(), model(serverId, PATTERN), folderPath,
                            newMockServer())));
            // As the callers of the IDE don't tell
            assertEquals(1, notifications.size());
            String told = LanguageServerBundle.message("language.server.project.folder.unreadable",
                    model(serverId, PATTERN).name(), "unreadable", "\u0000");
            assertTrue(notifications.get(0), notifications.get(0).startsWith(told.substring(0, told.indexOf('\u0000'))
                    + "NotDirectoryException"));

            assertNull(servers.getServerDefinition(serverId));
            // The message, formatted or with its parameters, as the binding of the log gives it
            assertTrue(logs.stream()
                    .filter(record -> record.getLevel() == Level.WARNING)
                    .map(record -> record.getMessage() + Arrays.toString(record.getParameters()))
                    .anyMatch(text -> text.contains("isn't registered") && text.contains(serverId)
                            && text.contains(folderPath.toString())));
        } finally {
            Files.deleteIfExists(folderPath);
        }
    }

    public void testAWrittenResultAndOnlyItHasARevision() {
        var revision = new FolderRevision(true, Map.of());

        assertThrows(IllegalArgumentException.class, () -> new ProjectLanguageServers.UpdateResult(WriteResult.WRITTEN,
                null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectLanguageServers.UpdateResult(
                WriteResult.UNREGISTERED_AFTER_WRITE, null, null, revision));
        assertSame(revision, new ProjectLanguageServers.UpdateResult(WriteResult.WRITTEN, null, null, revision)
                .revision());
    }

    public void testAFailureFoundARevisionOfTheFolderOnlyIfItChangedOrWasDeleted() {
        assertThrows(IllegalArgumentException.class, () -> new FolderWriteFailure(FolderWriteFailure.Kind.OTHER,
                "Disk full", List.of(), FolderRevision.MISSING));
        assertSame(FolderRevision.MISSING, new FolderWriteFailure(FolderWriteFailure.Kind.DELETED, "Deleted",
                List.of(), FolderRevision.MISSING).found());
    }

    public void testAnApplyWhichWouldCreateTheBaseBesideADirectoryOfItsNameInAnotherCaseSaysSo() throws Exception {
        // The folder of a teammate, with a directory which LSP4IJ doesn't read, as it isn't named base
        Path folderPath = folder(getProject(), "project-server");
        Path teammates = Files.createDirectories(folderPath.resolve("Base")).resolve("notes.txt");
        Files.writeString(teammates, "teammate");
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath));
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .templateBase(LanguageServerTemplateBase.of(source))
                        .build(),
                folderPath, newMockServer()));
        var view = newView(projectServer);

        String message = messageOfFailed(view::apply);

        assertTrue(message, message.contains("Rename or delete Base in " + folderPath));
        assertTrue(message, message.contains("it is the same directory as base, which LSP4IJ writes"));
        assertEquals("teammate", Files.readString(teammates));
    }

    public void testAnApplyWhichCantPutBackAFileSaysWhichOne() throws Exception {
        // The folder of a base, which the write of base/template.json, where a file is, fails to write once it wrote
        // settings.json, which it then can't put back
        Path folderPath = folder(getProject(), "not-put-back");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(BASE_FOLDER), "not a directory");
        Path settings = folderPath.resolve(SETTINGS_FILE_NAME);
        Files.writeString(settings, "{\"before\": true}");
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .configuration("{\"before\": true}")
                        .templateBase(LanguageServerTemplateBase.of(source))
                        .build(),
                folderPath, newMockServer()));
        var view = newView(projectServer);
        view.setConfigurationContent("{\"after\": true}");
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        keepFromBeingPutBack(settings, getTestRootDisposable());
        try {
            String message = messageOfFailed(view::apply);

            VirtualFile settingsFile = LocalFileSystem.getInstance().findFileByNioFile(settings);
            assertNotNull(settingsFile);
            String notPutBack = LanguageServerBundle.message("language.server.project.write.notPutBack",
                    settingsFile.getPresentableUrl(), folderPath);
            assertTrue(message, message.startsWith(LanguageServerBundle.message(
                    "language.server.project.write.error.apply", folderPath, "")));
            assertTrue("the list follows a sentence: " + message, message.endsWith(". " + notPutBack));
        } finally {
            assertTrue(settings.toFile().setWritable(true));
        }
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAWriteOfANewFolderWhichFailsKeepsItWithTheFileWhichAListenerAddedToIt() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        Path folderPath = folder(getProject(), "new");
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .templateBase(LanguageServerTemplateBase.of(source))
                        .build(),
                folderPath, newMockServer()));
        // A file where the directory of the base would go, as soon as the write created the folder
        String created = folderPath.toString().replace('\\', '/');
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileCreateEvent
                                && created.equals(event.getPath()))) {
                            try {
                                Files.writeString(folderPath.resolve(BASE_FOLDER), "not a directory");
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(WriteResult.FAILED, servers.write(projectServer, projectServer.getModel()));

        assertEquals("the file of the listener must stay", "not a directory",
                Files.readString(folderPath.resolve(BASE_FOLDER)));
        try (var children = Files.list(folderPath)) {
            assertEquals("the files which the write created must be deleted", List.of(BASE_FOLDER),
                    children.map(child -> child.getFileName().toString()).toList());
        }
        dispatchTheEventsQueuedSoFar();
        assertEquals(failures.toString(), 1, failures.size());
        assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                "language.server.project.write.failed", folderPath, "")));
        // The folder, which the write created, isn't as it was, but the directories above it, which have it
        assertTrue(failures.get(0), failures.get(0).endsWith(LanguageServerBundle.message(
                "language.server.project.write.notPutBack", folderPath, folderPath)));
    }

    public void testTheCommandOfAnInstallerWhichAFileWithUnsavedChangesKeepsFromTheFolderSaysWhatToDo()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile template = folderOf(projectServer).findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        Document document = documents.getDocument(template);
        assertNotNull(document);
        try {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replace(projectServer.getDisplayName(), "Renamed in the editor")));
            var warnings = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.WARNING);

            new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");
            dispatchTheEventsQueuedSoFar();

            // A warning, as the changes are the user's own
            assertEquals(List.of(LanguageServerBundle.message("language.server.project.installer.write.unsaved",
                    projectServer.getDisplayName(), projectServer.getFolder(), template.getPresentableUrl()) + " "
                    + LanguageServerBundle.message("language.server.project.installer.write.next",
                    projectServer.getDisplayName())), warnings);
            assertEquals("the language server uses the command of the installer on this machine", "installed-server",
                    projectServer.getCommandLine());
            assertTrue(documents.isDocumentUnsaved(document));
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAnApplyOfALanguageServerRemovedOnceItsFolderWasWrittenSaysItWasWritten() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // As a listener of the command of the write
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandFinished(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            servers.unregister(projectServer);
                        }
                    }
                });

        assertEquals(LanguageServerBundle.message("language.server.project.write.unregistered.written.apply",
                projectServer.getDisplayName()), messageOfFailed(view::apply));

        assertEquals("the folder is written", "project-server --edited",
                new LanguageServerFolderReader().read(folderOf(projectServer)).command());
        assertEquals("the language server, which is gone, doesn't take it", "project-server",
                projectServer.getCommandLine());
        projectServers.remove(projectServer);
    }

    public void testAnApplyWhichARuntimeErrorStopsPutsTheConfigurationsBackAndSaysWhy() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(serverId, PATTERN).toBuilder().configuration("{\"before\": true}").build(),
                folder(getProject(), "runtime-error"), newMockServer()));
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = folderOf(projectServer);
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        VirtualFile settings = folder.findChild(SETTINGS_FILE_NAME);
        assertNotNull(template);
        assertNotNull(settings);
        var documents = FileDocumentManager.getInstance();
        // Both through their documents, template.json first, which the write changes before settings.json, whose
        // document a plugin made read-only: its change fails with a runtime error
        Document templateDocument = documents.getDocument(template);
        Document settingsDocument = documents.getDocument(settings);
        assertNotNull(templateDocument);
        assertNotNull(settingsDocument);
        String templateText = templateDocument.getText();
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        view.setConfigurationContent("{\"after\": true}");
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        settingsDocument.setReadOnly(true);
        try {
            String message = messageOfFailed(view::apply);

            String start = LanguageServerBundle.message("language.server.project.write.error.apply",
                    projectServer.getFolder(), "");
            assertTrue(message, message.startsWith(start) && message.length() > start.length());
        } finally {
            settingsDocument.setReadOnly(false);
        }
        assertEquals("the document must be put back", templateText, templateDocument.getText());
        assertEquals("project-server", projectServer.getCommandLine());
        // The configuration which the page staged goes back to the one of the folder, as for an error of the file
        // system
        assertEquals("{\"before\": true}",
                servers.getConfigurations().getLanguageServerSettings(serverId).getConfigurationContent());
        assertEquals("the page keeps the edits", "{\"after\": true}", view.getConfigurationContent());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAWriteOfAProjectClosedWhileItsCheckoutIsAskedFailsWithoutAnError() throws Exception {
        var servers = ProjectLanguageServers.getInstance(otherProject);
        var projectServer = registerProjectServer(otherProject, UUID.randomUUID().toString(), newMockServer());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path template = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        String onDisk = Files.readString(template);
        // The dialog which asks to check out a file lets other events run, as the close of the project: its command,
        // which the platform no longer runs then, would report an error
        ServiceContainerUtil.replaceService(otherProject, ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                Disposer.dispose(otherProjectLifetime);
                return new OperationStatus() {
                    @Override
                    public VirtualFile @NotNull [] getReadonlyFiles() {
                        return VirtualFile.EMPTY_ARRAY;
                    }

                    @Override
                    public boolean hasReadonlyFiles() {
                        return false;
                    }

                    @Override
                    public @NotNull String getReadonlyFilesMessage() {
                        return "";
                    }
                };
            }
        }, otherProjectLifetime);

        assertEquals(WriteResult.FAILED, servers.write(projectServer,
                projectServer.getModel().toBuilder().command("project-server --changed").build()));

        assertTrue(otherProject.isDisposed());
        assertEquals("nothing is written", onDisk, Files.readString(template));
        projectServers.remove(projectServer);
    }

    public void testAFailedResultAndOnlyItHasAFailure() {
        var failure = new FolderWriteFailure(FolderWriteFailure.Kind.OTHER, "Disk full", List.of());

        assertThrows(IllegalArgumentException.class, () -> new ProjectLanguageServers.UpdateResult(WriteResult.FAILED,
                null));
        assertThrows(IllegalArgumentException.class, () -> new ProjectLanguageServers.UpdateResult(WriteResult.WRITTEN,
                null, failure));
        assertSame(failure, new ProjectLanguageServers.UpdateResult(WriteResult.FAILED, null, failure).failure());
    }

    /**
     * Returns the page of the settings of the given language server, with its values, which is disposed at the end of
     * the test.
     */
    private @NotNull LanguageServerView newView(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        var view = new LanguageServerView(projectServer, null, false, getProject());
        views.add(view);
        view.reset();
        return view;
    }

    private static @NotNull VirtualFile folderOf(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull("the folder of the language server must be written", folder);
        return folder;
    }
}
