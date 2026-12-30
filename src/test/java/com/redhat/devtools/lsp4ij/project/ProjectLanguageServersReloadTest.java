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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers.WriteResult;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader.LoadState;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.stream.IntStream;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_SCHEMA_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKSPACE_FOLDER_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertNoReload;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.assertRevisionOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.awaitOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.cancelTheUpdateOfTheLanguages;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changedSinceRead;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.conflict;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.countReloads;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.fire;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.loadTheChanges;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.messageOfFailed;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordLogs;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordStatuses;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refreshItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheRefreshesOfLsp4ij;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheWritesOfSavedDocuments;

/**
 * The language servers of the folder {@code .lsp4ij} of a project load again once their files change (G16 of #2588),
 * as after a pull, which the tests make with the files on disk and a refresh of the VFS, or once an edit is saved in
 * the IDE: each one is updated in place, with the change which an update of its settings would make. The changes wait
 * until a test loads them, rather than for their time, which a test can't tell, but in the one test which waits for
 * it. The language servers are those of the tests of the project servers, with a mock connection, whose folders their
 * store writes first.
 */
public class ProjectLanguageServersReloadTest extends ProjectLanguageServersTestCase {

    public void testAPulledCommandRestartsTheLanguageServerWhichStaysRegistered() throws Exception {
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        var events = recordChanges();
        var reloads = countReloads(getProject(), getTestRootDisposable());

        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertSame("the language server must be updated in place", projectServer,
                ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()));
        assertEquals("project-server --pulled", projectServer.getCommandLine());
        assertEquals("project-server --pulled", projectServer.getModel().command());
        assertEquals(1, reloads.get());
        assertEquals("one change must be told", 1, events.size());
        assertTrue(events.get(0).commandChanged);
        assertFalse(events.get(0).mappingsChanged);
        assertFalse(events.get(0).nameChanged);
        PlatformTestUtil.waitWithEventsDispatching("the language server must start again",
                () -> initializations(server) == 2, SERVER_START_TIMEOUT_SECONDS);
        waitUntilConnected(getProject(), file, projectServer, "the language server must open its file again");
    }

    public void testAPullWhileAModalDialogShowsLoadsOnceItCloses() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var loader = ProjectServersLoader.getInstance(getProject());
        String folderName = projectServer.getFolder().getFileName().toString();
        String read = "lsp/" + folderName + ProjectServersLoader.READ_STEP;
        List<String> steps = new CopyOnWriteArrayList<>();
        // The thread which reads the pull in the background, which queues its registration once it has read it
        AtomicReference<Thread> reader = new AtomicReference<>();
        loader.setTestHook(step -> {
            if (step.equals(read)) {
                reader.set(Thread.currentThread());
            }
            steps.add(step);
        });
        Disposer.register(getTestRootDisposable(), () -> loader.setTestHook(null));
        // The Settings dialog, which is modal, whose pages a load would change under the user otherwise
        var modal = new Object();
        LaterInvocator.enterModal(modal);
        try {
            setCommand(templateOf(projectServer), "project-server --pulled");
            refreshItsFolder(getProject());
            assertTrue(loader.flushChanges());
            PlatformTestUtil.waitWithEventsDispatching("the pull must be read in the background, and its registration queued",
                    () -> steps.contains(read) && !isRunningANonBlockingReadAction(reader.get()), 30);
            dispatchTheEventsQueuedSoFar();

            assertFalse("the pull isn't registered while the dialog shows: " + steps,
                    steps.contains("lsp/" + folderName));
            assertEquals("project-server", projectServer.getCommandLine());
        } finally {
            LaterInvocator.leaveModal(modal);
        }
        PlatformTestUtil.waitWithEventsDispatching("the pull must load once the dialog closed",
                () -> "project-server --pulled".equals(projectServer.getCommandLine()), 30);
    }

    /**
     * Tells whether the given thread runs a non-blocking read action, as the read of a load, which queues the
     * registration of what it read on the event dispatch thread once it has read it, before it returns.
     */
    private static boolean isRunningANonBlockingReadAction(@NotNull Thread thread) {
        return Arrays.stream(thread.getStackTrace())
                .anyMatch(frame -> frame.getClassName().startsWith(NonBlockingReadActionImpl.class.getName()));
    }

    public void testAPulledSettingsJsonIsSentToTheLanguageServerWithoutARestart() throws Exception {
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        var wrappers = getServers(getProject(), projectServer);
        var events = recordChanges();
        var statuses = recordStatuses(getProject(), getTestRootDisposable());

        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var expected = JsonParser.parseString("{\"pulled\": 1}");
        PlatformTestUtil.waitWithEventsDispatching("the configuration of the folder must be sent",
                () -> server.getWorkspaceService().getConfigurationChanges().stream()
                        .anyMatch(change -> expected.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());
        assertEquals("nothing which the listeners of the language servers hear of changed", List.of(), events);
        dispatchTheEventsQueuedSoFar();
        assertEquals("the language server must not start again", 1, initializations(server));
        assertEquals("the language server must not stop", List.of(), statuses);
        assertEquals("the same language server must serve the file", wrappers, getServers(getProject(), projectServer));
        assertTrue(wrappers.get(0).isConnectedTo(wrappers.get(0).toUri(file)));
    }

    public void testAPulledSettingsJsonOfALanguageServerWithAnEnvironmentOfThisMachineDoesntRestartIt()
            throws Exception {
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        // The environment of this machine, which the workspace of the project keeps and the folder never has (#2815)
        projectServer.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        projectServer.setIncludeSystemEnvironmentVariables(false);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        var wrappers = getServers(getProject(), projectServer);
        var events = recordChanges();
        var statuses = recordStatuses(getProject(), getTestRootDisposable());

        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var expected = JsonParser.parseString("{\"pulled\": 1}");
        PlatformTestUtil.waitWithEventsDispatching("the configuration of the folder must be sent",
                () -> server.getWorkspaceService().getConfigurationChanges().stream()
                        .anyMatch(change -> expected.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals("the folder, which has no environment, doesn't change the one of this machine", List.of(), events);
        assertEquals(Map.of("TOKEN", "secret"), projectServer.getUserEnvironmentVariables());
        assertFalse(projectServer.isIncludeSystemEnvironmentVariables());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the language server must not start again", 1, initializations(server));
        assertEquals("the language server must not stop", List.of(), statuses);
        assertEquals("the same language server must serve the file", wrappers, getServers(getProject(), projectServer));
    }

    public void testPulledInitializationOptionsRestartTheLanguageServerWithThem() throws Exception {
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");

        Files.writeString(projectServer.getFolder().resolve(INITIALIZATION_OPTIONS_FILE_NAME), "{\"pulled\": 2}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        // Those which the connection of a language server of the folder sends when it starts, which the mock doesn't
        var settings = ProjectLanguageServers.getInstance(getProject()).getConfigurations()
                .getLanguageServerSettings(projectServer.getId());
        assertNotNull(settings);
        assertEquals("{\"pulled\": 2}", settings.getInitializationOptionsContent());
        PlatformTestUtil.waitWithEventsDispatching("the language server must start again with the options of the folder",
                () -> initializations(server) == 2, SERVER_START_TIMEOUT_SECONDS);
        waitUntilConnected(getProject(), file, projectServer, "the language server must open its file again");
    }

    public void testAPulledFileWithAnEmptyObjectGivesItsValueAsTheLoadOfTheProjectReadsIt() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        // A file which the folder reads no value for without it, unlike settings.json, which it reads as {} then
        Path schema = projectServer.getFolder().resolve(SETTINGS_SCHEMA_FILE_NAME);
        assertFalse("the folder has no schema", Files.exists(schema));
        assertNull(projectServer.getModel().configurationSchema());

        Files.writeString(schema, "{}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the schema must be the one which the load of the project reads", "{}",
                projectServer.getModel().configurationSchema());
    }

    public void testEachPulledFileWithAnEmptyObjectGivesTheModelWhichALoadOfTheFolderReads() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        // .lsp4ij/lsp, where a pull adds a folder with its template only, which loads as at the open of the project
        registerWrittenServer(newMockServer());
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "pulled-server");
        Files.createDirectories(folderPath);
        var template = new JsonObject();
        template.addProperty("id", serverId);
        template.addProperty("name", "Pulled server");
        var programArgs = new JsonObject();
        programArgs.addProperty("default", "pulled-server");
        template.add("programArgs", programArgs);
        Files.writeString(folderPath.resolve(TEMPLATE_FILE_NAME), template.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        var projectServer = (ProjectUserDefinedLanguageServerDefinition) servers.getServerDefinition(serverId);
        assertNotNull(projectServer);
        VirtualFile folder = LocalFileSystem.getInstance().findFileByNioFile(folderPath);
        assertNotNull(folder);
        assertEquals(new LanguageServerFolderReader().read(folder), projectServer.getModel());

        for (String fileName : List.of(INITIALIZATION_OPTIONS_FILE_NAME, EXPERIMENTAL_FILE_NAME, SETTINGS_FILE_NAME,
                SETTINGS_SCHEMA_FILE_NAME, CLIENT_SETTINGS_FILE_NAME, INSTALLER_FILE_NAME,
                WORKSPACE_FOLDER_SETTINGS_FILE_NAME)) {
            // Where the folder had none, and once it had a value
            Path file = folderPath.resolve(fileName);
            Files.writeString(file, "{}");
            refreshItsFolder(getProject());
            loadTheChanges(getProject());
            assertEquals(fileName + " with {} must give what a load of the folder reads",
                    new LanguageServerFolderReader().read(folder), projectServer.getModel());
            Files.writeString(file, "{\"pulled\": 1}");
            refreshItsFolder(getProject());
            loadTheChanges(getProject());
            Files.writeString(file, "{}");
            refreshItsFolder(getProject());
            loadTheChanges(getProject());

            assertEquals(fileName + " with {} once it had a value must give what a load of the folder reads",
                    new LanguageServerFolderReader().read(folder), projectServer.getModel());
        }
    }

    public void testAPulledTransportAloneIsToldAsAChangeOfTheCommand() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var events = recordChanges();
        // A teammate made the language server listen on a socket, with the same command
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        var socket = new JsonObject();
        socket.addProperty("mode", "startAndConnect");
        json.add("socket", socket);
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("project-server", projectServer.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_CONNECT, projectServer.getTransport().mode());
        assertEquals(1, events.size());
        assertTrue("a language server reached another way must start again", events.get(0).commandChanged);
    }

    public void testAFileWhichAWriteGaveAnEmptyObjectKeepsItsEmptyValueOnceAnotherFileIsPulled() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        Path options = projectServer.getFolder().resolve(INITIALIZATION_OPTIONS_FILE_NAME);
        Files.writeString(options, "{\"pulled\": 2}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEquals("{\"pulled\": 2}", projectServer.getModel().initializationOptions());
        // The settings page clears them, which writes {} into the file which the folder has
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer,
                projectServer.getModel().toBuilder().initializationOptions(null).build()));
        waitForTheDisk(projectServer);
        assertEquals("{}", Files.readString(options).strip());
        assertNull(projectServer.getModel().initializationOptions());

        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());
        assertNull("the written {} must not be taken for a change", projectServer.getModel().initializationOptions());
    }

    public void testTheChangesOfOnePullLoadOnce() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var first = registerWrittenServer(newMockServer());
        var second = registerProjectServer(newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "second-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(second, second.getModel()));
        waitForTheDisk(second);
        var untouched = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN), folder(getProject(), "untouched-server"),
                newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(untouched, untouched.getModel()));
        waitForTheDisk(untouched);
        var untouchedModel = untouched.getModel();
        var events = recordChanges();
        var reloads = countReloads(getProject(), getTestRootDisposable());

        // One pull, which the VFS sees in two refreshes: two files of one folder in the first, and one of another
        // folder in the second
        setCommand(templateOf(first), "project-server --first");
        Files.writeString(first.getFolder().resolve(SETTINGS_FILE_NAME), "{\"first\": 1}");
        refreshItsFolder(getProject());
        setCommand(templateOf(second), "project-server --second");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the changes of one pull must load once", 1, reloads.get());
        assertEquals("project-server --first", first.getCommandLine());
        assertEquals("{\"first\": 1}", first.getModel().configuration());
        assertEquals("project-server --second", second.getCommandLine());
        assertEquals("each language server which changed must be told once, and the untouched one not",
                List.of(first, second), events.stream().map(event -> event.serverDefinition).toList());
        assertSame("the untouched language server must keep its model", untouchedModel, untouched.getModel());
    }

    public void testAChangeDuringALoadLoadsOnceThatLoadIsDone() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var loader = ProjectServersLoader.getInstance(getProject());
        var reloads = new AtomicInteger();
        var registrations = new AtomicInteger();
        loader.setTestHook(step -> {
            if (ProjectServersLoader.RELOAD_STEP.equals(step)) {
                reloads.incrementAndGet();
            } else if ("lsp/project-server".equals(step) && registrations.incrementAndGet() == 1) {
                // A pull once the first load read the folder, before it updates its language server, which the VFS
                // sees: as the refreshes of a pull during the load, several
                try {
                    setCommand(templateOf(projectServer), "project-server --second");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
                refreshItsFolder(getProject());
                loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/project-server")));
                loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/other-server")));
                loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/project-server")));
            }
        });
        Disposer.register(getTestRootDisposable(), () -> loader.setTestHook(null));
        setCommand(templateOf(projectServer), "project-server --first");
        refreshItsFolder(getProject());

        assertTrue(loader.flushChanges());
        PlatformTestUtil.waitWithEventsDispatching("the second load must run once the first one is done",
                () -> reloads.get() >= 2 && registrations.get() >= 2 && loader.whenLoaded().isDone(),
                IN_MEMORY_TIMEOUT_SECONDS);
        dispatchTheEventsQueuedSoFar();

        assertEquals("the changes which came during a load must load once, together", 2, reloads.get());
        assertEquals(LoadState.LOADED, loader.whenLoaded().join());
        assertEquals("the load after the first one must have the change which it didn't read",
                "project-server --second", projectServer.getCommandLine());
    }

    public void testTheWritesOfTheProjectAreNotLoadedAgain() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        // Open in an editor, as the settings page writes it through its document, whose save the VFS tells with
        // the manager of the documents as its requestor
        VirtualFile template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateOf(projectServer));
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        try {
            var reloads = countReloads(getProject(), getTestRootDisposable());
            var events = recordChanges();

            assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --written")
                    .configuration("{\"written\": 1}")
                    .build()));
            assertNoReload(getProject());

            assertEquals("a write of LSP4IJ must not load the folder again", 0, reloads.get());
            assertEquals(List.of(), events);
            assertEquals("project-server --written", projectServer.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAnotherFolderWhoseDocumentAListenerSavesDuringAWriteIsLoadedAgain() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var other = registerProjectServer(newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "other-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(other, other.getModel()));
        waitForTheDisk(other);
        VirtualFile template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateOf(projectServer));
        VirtualFile otherTemplate = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateOf(other));
        assertNotNull(template);
        assertNotNull(otherTemplate);
        var documents = FileDocumentManager.getInstance();
        // The template of the other language server, which the user typed in, without saving it
        Document otherDocument = documents.getDocument(otherTemplate);
        assertNotNull(otherDocument);
        WriteCommandAction.runWriteCommandAction(getProject(),
                () -> otherDocument.setText(withCommand(otherDocument.getText(), "project-server --typed")));
        assertTrue(documents.isDocumentUnsaved(otherDocument));
        // A plugin which saves the documents once one is saved, as in the write of the first language server
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
                    @Override
                    public void afterDocumentSaved(@NotNull Document document) {
                        if (otherTemplate.equals(documents.getFile(document))) {
                            return;
                        }
                        documents.saveDocument(otherDocument);
                    }
                });
        // Open in an editor, as the settings page writes it through its document
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        try {
            assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --written")
                    .build()));
            assertFalse("the listener must have saved the other document", documents.isDocumentUnsaved(otherDocument));

            assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

            assertEquals("the change of the other folder must load", "project-server --typed",
                    other.getCommandLine());
            assertEquals("project-server --written", projectServer.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAnotherFileOfTheFolderWhoseDocumentAListenerSavesDuringAWriteIsLoadedAgain() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().configuration("{\"written\": true}").build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        VirtualFile template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateOf(projectServer));
        VirtualFile settings = LocalFileSystem.getInstance()
                .refreshAndFindFileByNioFile(projectServer.getFolder().resolve(SETTINGS_FILE_NAME));
        assertNotNull(template);
        assertNotNull(settings);
        var documents = FileDocumentManager.getInstance();
        // The settings of the same language server, which the user typed in, without saving them, which the write
        // doesn't change
        Document settingsDocument = documents.getDocument(settings);
        assertNotNull(settingsDocument);
        WriteCommandAction.runWriteCommandAction(getProject(), () -> settingsDocument.setText("{\"typed\": true}"));
        assertTrue(documents.isDocumentUnsaved(settingsDocument));
        // A plugin which saves the documents once one is saved, as in the write of the template
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
                    @Override
                    public void afterDocumentSaved(@NotNull Document document) {
                        if (settings.equals(documents.getFile(document))) {
                            return;
                        }
                        documents.saveDocument(settingsDocument);
                    }
                });
        // Open in an editor, as the settings page writes it through its document
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        try {
            assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel().toBuilder()
                    .command("project-server --written")
                    .build()));
            assertFalse("the listener must have saved the settings", documents.isDocumentUnsaved(settingsDocument));

            assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

            assertEquals("the change of the file which the write didn't change must load", "{\"typed\": true}",
                    projectServer.getModel().configuration());
            assertEquals("project-server --written", projectServer.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAWriteWhoseUpdateOfTheLanguagesIsCancelledTellsTheListenersAndTheNextLoadUpdatesThem()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var events = recordChanges();
        String pattern = "*.written";
        var updates = new AtomicInteger();
        // The first update of the languages is cancelled, which matches the patterns of the mappings with those of the
        // file types
        FileNameMatcher cancelling = new FileNameMatcher() {
            @Override
            public boolean acceptsCharSequence(@NotNull CharSequence fileName) {
                if (pattern.contentEquals(fileName) && updates.incrementAndGet() == 1) {
                    throw new ProcessCanceledException();
                }
                return false;
            }

            @Override
            public @NotNull String getPresentableString() {
                return "cancels the update of the languages";
            }
        };
        var fileTypes = FileTypeManager.getInstance();
        WriteAction.run(() -> fileTypes.associate(PlainTextFileType.INSTANCE, cancelling));
        Disposer.register(getTestRootDisposable(),
                () -> WriteAction.run(() -> fileTypes.removeAssociation(PlainTextFileType.INSTANCE, cancelling)));

        try {
            servers.write(projectServer, projectServer.getModel().toBuilder()
                    .mappings(mappings(pattern))
                    .configuration("{\"written\": 1}")
                    .build());
            fail("the cancellation must go on up");
        } catch (ProcessCanceledException e) {
            // As expected
        }

        assertEquals(mappings(pattern), projectServer.getModel().mappings());
        assertEquals("the listeners hear of the change, as the language server took it", 1, events.size());
        assertTrue(events.get(0).mappingsChanged);
        int cancelled = updates.get();
        // Of the same revision, as the write wrote it
        ProjectServersLoader.getInstance(getProject())
                .reload(new ProjectServersLoader.Changes(Set.of("lsp/project-server")));
        PlatformTestUtil.waitWithEventsDispatching("the next load must update the languages",
                () -> updates.get() > cancelled, IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAWriteWhoseUpdateOfTheLanguagesFailsIsWrittenWithTheConfigurationsOfItsModel() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        // The update of the languages matches the patterns of the mappings with those of the file types: the first
        // match of the pattern of the write fails, as a bug of a plugin
        String pattern = "*.written";
        var failing = new AtomicBoolean(true);
        FileNameMatcher failingMatcher = new FileNameMatcher() {
            @Override
            public boolean acceptsCharSequence(@NotNull CharSequence fileName) {
                if (pattern.contentEquals(fileName) && failing.compareAndSet(true, false)) {
                    throw new IllegalStateException("The update failed");
                }
                return false;
            }

            @Override
            public @NotNull String getPresentableString() {
                return "fails the update of the languages";
            }
        };
        var fileTypes = FileTypeManager.getInstance();
        WriteAction.run(() -> fileTypes.associate(PlainTextFileType.INSTANCE, failingMatcher));
        Disposer.register(getTestRootDisposable(),
                () -> WriteAction.run(() -> fileTypes.removeAssociation(PlainTextFileType.INSTANCE, failingMatcher)));
        var logs = recordLogs(ProjectLanguageServers.class, getTestRootDisposable());

        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel().toBuilder()
                .mappings(mappings(pattern))
                .configuration("{\"written\": 1}")
                .build()));

        assertFalse("the update of the languages must have failed", failing.get());
        assertEquals(mappings(pattern), projectServer.getModel().mappings());
        var configurations = servers.getConfigurations().getLanguageServerSettings(projectServer.getId());
        assertNotNull(configurations);
        assertEquals("the configurations must be those of the model which the write wrote", "{\"written\": 1}",
                configurations.getConfigurationContent());
        var errors = logs.stream().filter(log -> log.getLevel() == Level.SEVERE).toList();
        assertEquals("the failure must be logged as a bug", 1, errors.size());
        assertEquals("The update failed", errors.get(0).getThrown().getMessage());
    }

    public void testAWriteWhichFailsAndPutsBackWhatItChangedIsNotLoadedAgain() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        // The folder of a base, which the write of base/template.json, where a file is, fails to write once it wrote
        // settings.json, which it then puts back
        Path folderPath = folder(getProject(), "put-back");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(BASE_FOLDER), "not a directory");
        Path settings = folderPath.resolve(SETTINGS_FILE_NAME);
        Files.writeString(settings, "{\"before\": true}");
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath));
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .configuration("{\"before\": true}")
                        .templateBase(LanguageServerTemplateBase.of(source))
                        .build(),
                folderPath, newMockServer()));
        var reloads = countReloads(getProject(), getTestRootDisposable());

        assertEquals(WriteResult.FAILED, servers.write(projectServer, projectServer.getModel().toBuilder()
                .configuration("{\"after\": true}")
                .build()));
        awaitOnDisk(settings, "{\"before\": true}"::equals, "the write must put back what it wrote");
        VirtualFile settingsFile = LocalFileSystem.getInstance().findFileByNioFile(settings);
        assertNotNull(settingsFile);
        assertEquals("the VFS must have what the write put back", "{\"before\": true}",
                LanguageServerFolderContent.text(settingsFile.contentsToByteArray()));
        // And the document which the write wrote through, while the IDE keeps it
        var settingsDocument = FileDocumentManager.getInstance().getCachedDocument(settingsFile);
        if (settingsDocument != null) {
            assertEquals("{\"before\": true}", settingsDocument.getText());
        }
        assertNoReload(getProject());

        assertEquals("a write of LSP4IJ which fails, and what it put back, must not load the folder again", 0,
                reloads.get());
    }

    public void testAnApplyOfAPageOpenDuringAPullWritesTheEditAndKeepsThePull() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var view = new LanguageServerView(projectServer, null, false, getProject());
        try {
            view.reset();
            view.setCommandLine("project-server --edited");
            var reloads = countReloads(getProject(), getTestRootDisposable());

            Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
            refreshItsFolder(getProject());
            loadTheChanges(getProject());
            assertEquals(1, reloads.get());
            assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());

            // The page, loaded before the pull, takes what the pull changed and the page didn't edit
            view.syncInstallerUpdates();
            assertEquals("{\"pulled\": 1}", view.getConfigurationContent());
            assertEquals("project-server --edited", view.getCommandLine());
            view.apply();
            assertNoReload(getProject());

            assertEquals("project-server --edited", projectServer.getCommandLine());
            assertEquals("project-server --edited",
                    new LanguageServerFolderReader().read(folderOf(projectServer)).command());
            waitForTheDisk(projectServer);
            assertEquals("the pull must stay", "{\"pulled\": 1}",
                    Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
            assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());
            assertEquals("the writes of the page must not load the folder again", 1, reloads.get());
        } finally {
            // While the project is open: a page computes the preview of its workspace folders in the background
            Disposer.dispose(view);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        }
    }

    public void testAnApplyOfAnEditWhichAPullChangedTooSaysToApplyAgainWhichThenWritesIt() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var view = new LanguageServerView(projectServer, null, false, getProject());
        try {
            view.reset();
            view.setConfigurationContent("{\"edited\": 1}");
            var reloads = countReloads(getProject(), getTestRootDisposable());

            Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
            refreshItsFolder(getProject());
            loadTheChanges(getProject());
            assertEquals(1, reloads.get());

            assertEquals("the pull changed what the page edited",
                    LanguageServerBundle.message("language.server.project.write.changed.apply",
                            projectServer.getFolder()), messageOfFailed(view::apply));
            assertEquals("{\"edited\": 1}", view.getConfigurationContent());
            assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());
            view.apply();
            assertNoReload(getProject());

            // As the failure said: the edit of the page is written over the pull
            waitForTheDisk(projectServer);
            assertEquals("{\"edited\": 1}", Files.readString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
            assertEquals("{\"edited\": 1}", projectServer.getModel().configuration());
            assertEquals("the writes of the page must not load the folder again", 1, reloads.get());
        } finally {
            Disposer.dispose(view);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        }
    }

    public void testTheWaitForTheRefreshesOfLsp4ijWaitsForWhatRunsAfterThem() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var ran = new AtomicBoolean();

        ProjectServerFolders.refreshThen(projectServer.getFolder(), () -> ran.set(true));
        waitForTheRefreshesOfLsp4ij();

        assertTrue("what runs after the refresh must have run", ran.get());
        assertFalse(ProjectServerFolders.isRefreshing());
    }

    public void testAnEditSavedInTheIdeLoadsTheFolderAgain() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        VirtualFile template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateOf(projectServer));
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        try {
            var document = FileDocumentManager.getInstance().getDocument(template);
            assertNotNull(document);
            var reloads = countReloads(getProject(), getTestRootDisposable());

            WriteCommandAction.runWriteCommandAction(getProject(),
                    () -> document.setText(withCommand(document.getText(), "project-server --typed")));
            assertNoReload(getProject());
            assertEquals("an edit which isn't saved isn't loaded", 0, reloads.get());
            assertEquals("project-server", projectServer.getCommandLine());

            WriteCommandAction.runWriteCommandAction(getProject(),
                    () -> FileDocumentManager.getInstance().saveDocument(document));
            loadTheChanges(getProject());

            assertEquals(1, reloads.get());
            assertEquals("project-server --typed", projectServer.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testTheUndoOfAWriteLoadsTheFolderAsItWasBefore() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        VirtualFile template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(templateOf(projectServer));
        assertNotNull(template);
        var fileEditor = FileEditorManager.getInstance(getProject()).openFile(template, true)[0];
        try {
            assertEquals(WriteResult.WRITTEN, servers.write(projectServer,
                    projectServer.getModel().toBuilder().command("project-server --written").build()));
            assertEquals("project-server --written", projectServer.getCommandLine());
            var undoManager = UndoManager.getInstance(getProject());
            assertTrue(undoManager.isUndoAvailable(fileEditor));

            undoManager.undo(fileEditor);
            // As the IDE saves its documents
            var document = FileDocumentManager.getInstance().getDocument(template);
            assertNotNull(document);
            WriteCommandAction.runWriteCommandAction(getProject(),
                    () -> FileDocumentManager.getInstance().saveDocument(document));
            loadTheChanges(getProject());

            assertEquals("the language server must take the folder as the undo left it", "project-server",
                    projectServer.getCommandLine());
            assertEquals("project-server", projectServer.getModel().command());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAConflictKeepsTheLanguageServerAndIsToldOnceUntilItIsResolved() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var model = projectServer.getModel();
        var notifications = recordNotifications();
        Path template = templateOf(projectServer);
        String resolved = withCommand(Files.readString(template), "project-server --resolved");

        // A pull which a merge left with its conflict markers
        Files.writeString(template, conflict());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame("the language server must stay", projectServer, servers.getServerDefinition(projectServer.getId()));
        assertSame("with what it loaded last", model, projectServer.getModel());
        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", told.getTitle());
        assertTrue("told as a folder which keeps what it loaded: " + told.getContent(),
                told.getContent().startsWith(LanguageServerBundle.message(
                        "language.server.project.folder.read.failed.kept",
                        ProjectServersLoader.FOLDER_NAME + "/lsp/project-server/" + TEMPLATE_FILE_NAME, "")));

        // Another change of the folder, as the conflict stays
        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"other\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertSame(model, projectServer.getModel());
        assertEquals("the conflict must be told once", List.of(told), notifications);
        assertFalse(told.isExpired());

        // Resolved
        Files.writeString(template, resolved);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals("project-server --resolved", projectServer.getCommandLine());
        assertEquals("{\"other\": 1}", projectServer.getModel().configuration());
        assertTrue("the notification must expire once the folder reads again", told.isExpired());
        assertEquals(List.of(told), notifications);
    }

    public void testACopyDoesNotTakeTheIdOfAFolderWithAConflict() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull(copy);

        Files.writeString(templateOf(projectServer), conflict());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame("the language server of the folder with the conflict must keep its id", projectServer,
                servers.getServerDefinition(projectServer.getId()));
        assertEquals(folder(getProject(), "project-server"), projectServer.getFolder());
        assertSame("the copy must keep the id of its name", copy, servers.getServerDefinition(copyId));
        assertEquals(copyFolder, copy.getFolder());
    }

    public void testACopyKeepsTheIdOfItsNameFromAFolderWhichAPullAddsWithIt() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull(copy);

        // A folder whose name comes first, with the id which the copy is loaded with
        Path added = folder(getProject(), "added-server");
        Files.createDirectories(added);
        var template = new JsonObject();
        template.addProperty("id", copyId);
        template.addProperty("name", "Added server");
        var programArgs = new JsonObject();
        programArgs.addProperty("default", "added-server");
        template.add("programArgs", programArgs);
        Files.writeString(added.resolve(TEMPLATE_FILE_NAME), template.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame("the copy must keep the id of its name", copy, servers.getServerDefinition(copyId));
        assertEquals(copyFolder, copy.getFolder());
        var addedServer = servers.getServerDefinition(LanguageServerFolderReader.folderId("added-server"));
        assertNotNull("the added folder must load with the id of its name", addedServer);
        projectServers.add(addedServer);
        assertEquals(added, addedServer.getFolder());
        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    public void testARenamedFolderKeepsItsLanguageServer() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var reloads = countReloads(getProject(), getTestRootDisposable());
        var events = recordChanges();
        Path renamed = folder(getProject(), "renamed-server");

        Files.move(projectServer.getFolder(), renamed);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals(1, reloads.get());
        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals(renamed, projectServer.getFolder());
        assertEquals("the pages which show it must hear of its new folder", 1, events.size());
        assertChangesNothingWhichRuns(events.get(0));
    }

    public void testAPullOfOnlyTheUrlTellsThePagesWhichShowTheLanguageServer() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var events = recordChanges();

        Path file = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        var template = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        template.addProperty("url", "https://pulled.example");
        Files.writeString(file, template.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("https://pulled.example", projectServer.getModel().url());
        assertEquals(1, events.size());
        assertSame(projectServer, events.get(0).serverDefinition);
        assertChangesNothingWhichRuns(events.get(0));
    }

    /**
     * Checks that the given change starts no language server again, nor its installer.
     */
    private static void assertChangesNothingWhichRuns(@NotNull LanguageServerChangedEvent event) {
        assertFalse(event.nameChanged || event.commandChanged || event.workingDirChanged
                || event.userEnvironmentVariablesChanged || event.includeSystemEnvironmentVariablesChanged
                || event.mappingsChanged || event.clientConfigurationContentChanged
                || event.installerConfigurationContentChanged || event.workspaceFolderStrategyConfigurationChanged
                || event.templateIdChanged || event.changesInstallation());
    }

    public void testARenamedFolderOfALanguageServerWithoutANameGivesItItsNewName() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().name(null).build(),
                folder(getProject(), "unnamed-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        assertEquals("unnamed-server", projectServer.getDisplayName());
        var events = recordChanges();

        Files.move(projectServer.getFolder(), folder(getProject(), "renamed-server"));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals("renamed-server", projectServer.getDisplayName());
        assertEquals(1, events.size());
        assertTrue("the listeners must hear of the name which the language server shows now", events.get(0).nameChanged);
        assertFalse(events.get(0).commandChanged);
    }

    public void testWriteNewIdOfACopyLoadedAgainSinceWritesWhatItLoaded() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        // A copy made by hand, whose name comes first, which a pull brings
        Path copyFolder = folder(getProject(), "a-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the folder which is loaded keeps its id", projectServer.getFolder(),
                servers.getServerDefinition(projectServer.getId()).getFolder());
        String copyId = LanguageServerFolderReader.folderId("a-copy");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull("the copy must load with the id of its name", copy);
        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(LanguageServerBundle.message("language.server.project.duplicate.id", "a-copy", "project-server",
                copy.getDisplayName()), told.getContent());

        // A pull which changes the copy, whose id is still the one of the other folder
        setCommand(copyFolder.resolve(TEMPLATE_FILE_NAME), "project-server --copy");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame(copy, servers.getServerDefinition(copyId));
        assertEquals("project-server --copy", copy.getCommandLine());
        assertEquals("the copy must be told once", List.of(told), notifications);
        assertFalse(told.isExpired());

        fire(told, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        var written = JsonParser.parseString(Objects.requireNonNull(awaitOnDisk(copyFolder.resolve(TEMPLATE_FILE_NAME),
                text -> text != null && text.contains(copyId), "the copy must have the id of its name")))
                .getAsJsonObject();
        assertEquals(copyId, written.get("id").getAsString());
        assertEquals("the write must have what the copy loaded last", "project-server --copy",
                written.getAsJsonObject("programArgs").get("default").getAsString());
        assertTrue(told.isExpired());
        assertEquals(List.of(told), notifications);
        assertNoReload(getProject());
    }

    public void testTheNotificationOfACopyExpiresOnceItHasAnIdOfItsOwn() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        assertNotNull(servers.getServerDefinition(copyId));
        assertEquals(1, notifications.size());
        var told = notifications.get(0);

        // A teammate gave the copy an id of its own
        String ownId = UUID.randomUUID().toString();
        Path copyTemplate = copyFolder.resolve(TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(copyTemplate)).getAsJsonObject();
        json.addProperty("id", ownId);
        Files.writeString(copyTemplate, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertNull(servers.getServerDefinition(copyId));
        assertNotNull(servers.getServerDefinition(ownId));
        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertTrue("the notification must expire once the copy has an id of its own", told.isExpired());
        assertEquals(List.of(told), notifications);
    }

    public void testTheCommandOfAnInstallerIsWrittenWithTheTransportOfAPull() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        assertSame(UserDefinedTransport.STDIO, projectServer.getTransport());
        // A teammate made the language server listen on a socket
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(withCommand(Files.readString(template), "project-server --port ${port}"))
                .getAsJsonObject();
        var socket = new JsonObject();
        socket.addProperty("mode", "startAndConnect");
        json.add("socket", socket);
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEquals(UserDefinedTransport.Mode.START_AND_CONNECT, projectServer.getTransport().mode());

        // As the installer of the language server sets the command which it installed
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --port ${port}");

        PlatformTestUtil.waitWithEventsDispatching("the folder must get the command of the installer",
                () -> readString(template).contains("installed-server"), IN_MEMORY_TIMEOUT_SECONDS);
        var written = JsonParser.parseString(readString(template)).getAsJsonObject();
        assertEquals("the folder must keep the transport of the pull", "startAndConnect",
                written.getAsJsonObject("socket").get("mode").getAsString());
        assertEquals(UserDefinedTransport.Mode.START_AND_CONNECT, projectServer.getModel().transport().mode());
        assertEquals("installed-server --port ${port}", projectServer.getModel().command());
        assertNoReload(getProject());
    }

    public void testAPulledCommandTurnsTheInstalledFlagOffAsTheInstallerMustInstallIt() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        String serverId = projectServer.getId();
        var localValues = UserDefinedLanguageServerStore.of(projectServer).localValues();
        localValues.setInstallAlreadyDone(serverId, true);

        // A teammate gave the folder the command of another version
        setCommand(templateOf(projectServer), "project-server --version 2");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("project-server --version 2", projectServer.getCommandLine());
        assertFalse("the installer must run again for another command", localValues.isInstallAlreadyDone(serverId));
    }

    public void testAPulledCommandWhichAnInstallerSetOnThisMachineKeepsTheInstalledFlag() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .command("project-server --port ${port}")
                        .transport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0))
                        .build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        String serverId = projectServer.getId();
        // A command over the standard input and output, which the folder, over a socket, can't take: the language
        // server uses it on this machine only
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-server --stdio", projectServer.getCommandLine());
        var localValues = UserDefinedLanguageServerStore.of(projectServer).localValues();
        localValues.setInstallAlreadyDone(serverId, true);

        // A teammate shared that command, over the standard input and output, in the folder
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(withCommand(Files.readString(template), "installed-server --stdio"))
                .getAsJsonObject();
        assertNotNull(json.remove("socket"));
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("installed-server --stdio", projectServer.getModel().command());
        assertEquals(UserDefinedTransport.STDIO, projectServer.getModel().transport());
        assertEquals("installed-server --stdio", projectServer.getCommandLine());
        assertTrue("the command which was installed must keep its flag", localValues.isInstallAlreadyDone(serverId));
    }

    public void testTheCommandOfAnInstallerOnThisMachineStaysWhenAPullChangesAnotherFile() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .command("project-server --port ${port}")
                        .transport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0))
                        .build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        // A command over the standard input and output, which the folder, over a socket, can't take: the language server
        // uses it on this machine only
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-server --stdio", projectServer.getCommandLine());
        assertEquals("project-server --port ${port}", projectServer.getModel().command());

        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());
        assertEquals("the command of the installer must stay on this machine", "installed-server --stdio",
                projectServer.getCommandLine());
        assertSame(UserDefinedTransport.Mode.STDIO, projectServer.getTransport().mode());
    }

    public void testAFolderMovedIntoTheFolderInTheIdeLoads() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        // .lsp4ij/lsp, which the folder is moved into
        registerWrittenServer(newMockServer());
        String serverId = UUID.randomUUID().toString();
        Path outside = Path.of(getProject().getBasePath(), "moved-server");
        Files.createDirectories(outside);
        var template = new JsonObject();
        template.addProperty("id", serverId);
        template.addProperty("name", "Moved server");
        var programArgs = new JsonObject();
        programArgs.addProperty("default", "moved-server");
        template.add("programArgs", programArgs);
        Files.writeString(outside.resolve(TEMPLATE_FILE_NAME), template.toString());
        VirtualFile moved = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outside);
        VirtualFile lsp = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder(getProject(), "project-server")
                .getParent());
        assertNotNull(moved);
        assertNotNull(lsp);
        assertNoReload(getProject());
        assertNull(servers.getServerDefinition(serverId));

        // As the Project view moves it
        WriteCommandAction.writeCommandAction(getProject()).run(() -> moved.move(this, lsp));
        loadTheChanges(getProject());

        var server = servers.getServerDefinition(serverId);
        assertNotNull("the folder moved into .lsp4ij must load", server);
        assertEquals(folder(getProject(), "moved-server"), server.getFolder());
    }

    public void testTheChangesLoadOnTheirOwnOnceTheirTimePassed() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var reloads = countReloads(getProject(), getTestRootDisposable());
        var loader = ProjectServersLoader.getInstance(getProject());
        loader.loadChangesOnTheirOwn();

        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());

        PlatformTestUtil.waitWithEventsDispatching("the changes must load once their time passed",
                () -> "project-server --pulled".equals(projectServer.getCommandLine()), IN_MEMORY_TIMEOUT_SECONDS);
        assertTrue(loader.whenLoaded().isDone());
        assertEquals(1, reloads.get());
    }

    public void testAStepWhichFailsOnceTheLanguageServerTookItsModelStillStartsItAgainAndIsTold() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        var events = recordChanges();
        var notifications = recordNotifications();
        // As the update of the languages of the language servers, once the language server took its model
        servers.setReloadTestHook(() -> {
            throw new IllegalStateException("The step failed");
        });
        Disposer.register(getTestRootDisposable(), () -> servers.setReloadTestHook(null));

        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals("project-server --pulled", projectServer.getCommandLine());
        assertEquals("the listeners must hear of the change all the same", 1, events.size());
        assertTrue(events.get(0).commandChanged);
        PlatformTestUtil.waitWithEventsDispatching("the language server must start again with its new command",
                () -> initializations(server) == 2, SERVER_START_TIMEOUT_SECONDS);
        waitUntilConnected(getProject(), file, projectServer, "the language server must open its file again");
        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", told.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", "The step failed"), told.getContent());
        assertFalse("the problem must stay told", told.isExpired());
    }

    public void testALanguageServerUnregisteredAsItLoadsAgainIsNotToldChangedAfterItsRemoval() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        List<String> events = new CopyOnWriteArrayList<>();
        var listener = new RecordingListener() {
            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                events.add("removed");
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                events.add("changed");
            }
        };
        servers.addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(listener));
        // Once it took its new model, as a listener of a step of the load could
        servers.setReloadTestHook(() -> servers.unregister(projectServer));
        Disposer.register(getTestRootDisposable(), () -> servers.setReloadTestHook(null));

        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertNull(servers.getServerDefinition(projectServer.getId()));
        assertEquals("the listeners, which stopped its language servers, must not hear of it after its removal",
                List.of("removed"), events);
    }

    public void testAFolderWithABaseWhoseTemplateIsOnlyFormattedKeepsItsModel() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var withBase = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .templateBase(LanguageServerTemplateBase.of(source))
                        .build(),
                folder(getProject(), "with-base"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(withBase, withBase.getModel()));
        waitForTheDisk(withBase);
        assertTrue(Files.isDirectory(withBase.getFolder().resolve(BASE_FOLDER)));
        // The model which its folder gives, as the load of the project reads it, with a base of its own
        Files.writeString(withBase.getFolder().resolve(SETTINGS_FILE_NAME), "{\"read\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        var model = withBase.getModel();
        assertNotNull(model.templateBase());
        var revision = withBase.getRevision();
        var events = recordChanges();

        // Its template.json formatted otherwise: the folder has another revision, whose base is read again
        Path template = templateOf(withBase);
        Files.writeString(template, "\n" + Files.readString(template));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertFalse("the folder must have been read again", Objects.equals(revision, withBase.getRevision()));
        assertSame("the folder whose base is read again must keep its model", model, withBase.getModel());
        assertEquals("nothing must be told", List.of(), events);
    }

    public void testAPulledTemplateIdIsTheOneOfTheLanguageServer() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        assertNull(projectServer.getTemplateId());
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.addProperty(LanguageServerFolderReader.TEMPLATE_ID_JSON_PROPERTY, "pulled-template");
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("pulled-template", projectServer.getModel().templateId());
        assertEquals("pulled-template", projectServer.getTemplateId());
    }

    public void testAPulledTemplateIdTellsTheLanguageServerWhichTheSettingsOfAnotherIdeApplyToThen() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        // The settings which another IDE stored for a language server of a template which it doesn't have yet, and of
        // another name
        var stored = new LanguageServerSettings.LanguageServerDefinitionSettings();
        stored.setConfigurationContent("{\"a\": 1}");
        stored.setServerTemplateId("pulled-template");
        stored.setServerName("Another name");
        var settings = new ProjectLanguageServerSettings(getProject());
        var state = Objects.requireNonNull(settings.getState());
        state.myState.put(UUID.randomUUID().toString(), stored);
        settings.loadState(state);
        settings.initializeComponent();
        Disposer.register(getTestRootDisposable(), settings);
        assertNull(settings.getLanguageServerSettings(projectServer.getId()));
        List<String> told = new CopyOnWriteArrayList<>();
        settings.addSettingsListener(event -> told.add(event.languageServerId()));

        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.addProperty(LanguageServerFolderReader.TEMPLATE_ID_JSON_PROPERTY, "pulled-template");
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        PlatformTestUtil.waitWithEventsDispatching("the language server which the settings apply to must be told",
                () -> told.contains(projectServer.getId()), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(projectServer.getId()).getConfigurationContent());
    }

    public void testAPulledTemplateIdWhichLeavesTheSettingsOfAnotherIdeOneLanguageServerExpiresTheChoiceOfSeveral()
            throws Exception {
        var first = registerWrittenServer("first-server", "First server");
        var second = registerWrittenServer("second-server", "Second server");
        writeTemplateId(first, "shared-template");
        writeTemplateId(second, "shared-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        // The settings which another IDE stored for a language server of the template of both
        String storedId = UUID.randomUUID().toString();
        var settings = settingsOfAnotherIde(storedId, "shared-template", "Another name");
        List<Notification> choices = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        if (ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID.equals(notification.getGroupId())) {
                            choices.add(notification);
                        }
                    }
                });
        assertNull("they match both language servers", settings.getLanguageServerSettings(first.getId()));
        PlatformTestUtil.waitWithEventsDispatching("the settings which both language servers match must be told",
                () -> !choices.isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        var notification = choices.get(0);
        List<String> told = new CopyOnWriteArrayList<>();
        settings.addSettingsListener(event -> told.add(event.languageServerId()));

        // A pull which gives the second one another template: they match the first one only
        writeTemplateId(second, "other-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        PlatformTestUtil.waitWithEventsDispatching("the language server which the settings apply to must be told",
                () -> told.contains(first.getId()), IN_MEMORY_TIMEOUT_SECONDS);

        assertTrue("the choice among several must expire once they match one", notification.isExpired());
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(first.getId()).getConfigurationContent());

        // The second one chosen in it all the same, as clicked before it expired
        var chooseSecond = notification.getActions().stream()
                .filter(action -> LanguageServerBundle.message("language.server.project.settings.ambiguous.choose",
                        second.getDisplayName()).equals(action.getTemplateText()))
                .findFirst()
                .orElseThrow();
        ((NotificationAction) chooseSecond).actionPerformed(TestActionEvent.createTestEvent(), notification);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        var firstSettings = settings.getLanguageServerSettings(first.getId());
        assertNotNull("the settings must stay with the language server which they match", firstSettings);
        assertEquals("{\"a\": 1}", firstSettings.getConfigurationContent());
        assertNull(settings.getLanguageServerSettings(second.getId()));
        assertEquals("nothing must be told again", 1, choices.size());
    }

    public void testAPulledTemplateIdWhichMakesTheSettingsOfAnotherIdeMatchSeveralLanguageServersToldTheChoiceAtOnce()
            throws Exception {
        var pulled = registerWrittenServer("pulled-server", "Pulled server");
        var first = registerWrittenServer("first-server", "Shared name");
        var second = registerWrittenServer("second-server", "Shared name");
        writeTemplateId(pulled, "shared-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        // The settings which another IDE stored for a language server of the template of the first one, and of the name
        // of both others
        var settings = settingsOfAnotherIde(UUID.randomUUID().toString(), "shared-template", "Shared name");
        List<Notification> choices = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        if (ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID.equals(notification.getGroupId())) {
                            choices.add(notification);
                        }
                    }
                });
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(pulled.getId()).getConfigurationContent());
        List<String> told = new CopyOnWriteArrayList<>();
        settings.addSettingsListener(event -> told.add(event.languageServerId()));

        // A pull which gives it another template: they match the two others, by their name
        writeTemplateId(pulled, "other-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        PlatformTestUtil.waitWithEventsDispatching("the choice among the language servers which the settings match "
                + "must be told", () -> !choices.isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the language server which the settings no longer apply to must be "
                + "told", () -> told.contains(pulled.getId()), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(1, choices.size());
        String choose = LanguageServerBundle.message("language.server.project.settings.ambiguous.choose",
                "Shared name");
        assertEquals("the choice must be among the two which they match", List.of(choose, choose),
                choices.get(0).getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals("only the language server which they no longer apply to must be told", List.of(pulled.getId()),
                told);
        assertNull(settings.getLanguageServerSettings(first.getId()));
        assertNull(settings.getLanguageServerSettings(second.getId()));
        assertEquals("the choice must be told once", 1, choices.size());
    }

    public void testAPulledTemplateIdTellsNoLanguageServerWhichTheSettingsOfAnotherIdeApplyToBeforeAndAfter()
            throws Exception {
        var pulled = registerWrittenServer("pulled-server", "Pulled server");
        var other = registerWrittenServer("other-server", "Other server");
        writeTemplateId(other, "other-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        // The settings which another IDE stored for a language server of the template of the other one
        var settings = settingsOfAnotherIde(UUID.randomUUID().toString(), "other-template", "Another name");
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(other.getId()).getConfigurationContent());
        List<String> told = new CopyOnWriteArrayList<>();
        settings.addSettingsListener(event -> told.add(event.languageServerId()));
        var events = recordChanges();

        // A pull which gives the first one a template which the settings don't match
        writeTemplateId(pulled, "pulled-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        dispatchTheEventsQueuedSoFar();

        assertEquals(1, events.size());
        assertTrue(events.get(0).templateIdChanged);
        assertEquals("the settings apply to the same language server as before: none must be told, as one which is "
                + "told sends its configuration again, or restarts", List.of(), told);
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(other.getId()).getConfigurationContent());
        assertNull(settings.getLanguageServerSettings(pulled.getId()));
        // Which the listener would hear of: a pull which gives the other one another template, which they no longer
        // apply to
        writeTemplateId(other, "another-template");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        PlatformTestUtil.waitWithEventsDispatching("the language server which the settings no longer apply to must be "
                + "told", () -> told.contains(other.getId()), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(List.of(other.getId()), told);
    }

    public void testFolderDeletedAndCreatedAgainDuringALoadKeepsItsLanguageServers() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        String serverId = projectServer.getId();
        var store = UserDefinedLanguageServerStore.of(projectServer);
        store.localValues().setInputValues(serverId, Map.of("home", "/machine/home"));
        store.localValues().setInstallAlreadyDone(serverId, true);
        Path root = Objects.requireNonNull(ProjectServersLoader.getFolder(getProject()));
        Path aside = root.resolveSibling(".lsp4ij-checkout");
        var loader = ProjectServersLoader.getInstance(getProject());
        var checkedOut = new AtomicBoolean();
        loader.setTestHook(step -> {
            if (ProjectServersLoader.SUBMIT_STEP.equals(step) && checkedOut.compareAndSet(false, true)) {
                // As a checkout, which deletes .lsp4ij and creates it again, after the load began and before it reads
                try {
                    Files.move(root, aside);
                    refreshItsFolder(getProject());
                    Files.move(aside, root);
                    refreshItsFolder(getProject());
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        });
        Disposer.register(getTestRootDisposable(), () -> loader.setTestHook(null));

        // A change which keeps the command, which the installed flag goes with
        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"checked out\": 1}");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertTrue(checkedOut.get());
        assertSame("the language server must stay", projectServer, servers.getServerDefinition(serverId));
        assertEquals("{\"checked out\": 1}", projectServer.getModel().configuration());
        assertEquals(Map.of("home", "/machine/home"), store.localValues().getInputValues(serverId));
        assertTrue(store.localValues().isInstallAlreadyDone(serverId));
        // And the changes of the checkout, which loads nothing else
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertSame(projectServer, servers.getServerDefinition(serverId));
    }

    public void testAChangeWhichATestDidntExpectIsToldWithTheEventsItCameFrom() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var loader = ProjectServersLoader.getInstance(getProject());
        // Since 2026.3, the IDE sets the time of a file which it wrote once it wrote it, in the background, which a
        // synchronous refresh waits for: it would otherwise set it over the one which this test sets
        waitForTheWritesOfSavedDocuments(getProject());
        // Only the time of a file which LSP4IJ wrote, as the IDE sets it
        Path template = templateOf(projectServer);
        long length = Files.size(template);
        Files.setLastModifiedTime(template, FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));
        refreshItsFolder(getProject());

        String pending = loader.describePendingChanges();
        String folder = ProjectServersLoader.FOLDER_NAME + "/lsp/" + projectServer.getFolder().getFileName();
        assertTrue(pending, pending.startsWith(folder + ", of the events VFileContentChangeEvent lsp/"
                + projectServer.getFolder().getFileName() + "/" + TEMPLATE_FILE_NAME + " (length " + length + " -> "
                + length + ", time "));
        assertTrue(pending, pending.contains(", from a refresh, told on "));
        assertFalse(pending, pending.contains("during a write of LSP4IJ"));

        try {
            assertNoReload(getProject());
            fail("the change must load");
        } catch (AssertionError failure) {
            assertTrue(failure.getMessage(), failure.getMessage().endsWith(" must load: it loaded " + pending));
        }
        assertEquals("none", loader.describePendingChanges());
        assertEquals(pending, loader.describeTakenChanges());
        // The load which the check started, which registers on the event dispatch thread, before the tear down
        PlatformTestUtil.waitWithEventsDispatching("the load of the change must end",
                () -> loader.whenLoaded().isDone(), 30);
    }

    public void testFilesWrittenAgainAsTheyWereLoadSilently() throws Exception {
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        var wrappers = getServers(getProject(), projectServer);
        assertEquals(1, wrappers.size());
        var model = projectServer.getModel();
        var events = recordChanges();
        var statuses = recordStatuses(getProject(), getTestRootDisposable());
        // Its files written again as they were, as by a checkout of the same commit
        Path template = templateOf(projectServer);
        Files.writeString(template, Files.readString(template));
        Files.setLastModifiedTime(template, FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));

        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        dispatchTheEventsQueuedSoFar();

        assertEquals("nothing must be told", List.of(), events);
        assertSame(model, projectServer.getModel());
        assertEquals("the same language server must serve the file", wrappers, getServers(getProject(), projectServer));
        assertTrue(wrappers.get(0).isConnectedTo(wrappers.get(0).toUri(file)));
        assertEquals("the language server must not start again", 1, initializations(server));
        assertEquals("the language server must not stop", List.of(), statuses);
    }

    public void testAProblemOfAFolderIsToldAgainWhenItChangesAndExpiresOnceTheFolderIsDeleted() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path template = templateOf(projectServer);

        Files.writeString(template, conflict());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEquals(1, notifications.size());
        var first = notifications.get(0);

        // Another problem of the same folder
        Files.writeString(template, "[]");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the other problem must be told", 2, notifications.size());
        var second = notifications.get(1);
        assertFalse(first.getContent().equals(second.getContent()));
        assertTrue("the problem before it must expire", first.isExpired());
        assertFalse(second.isExpired());
        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));

        assertTrue(FileUtil.delete(projectServer.getFolder().toFile()));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertTrue("the problem of a folder which is gone must expire", second.isExpired());
        assertNull(servers.getServerDefinition(projectServer.getId()));
        assertEquals(2, notifications.size());
        projectServers.remove(projectServer);
    }

    public void testAFailedUpdateKeepsTheLastModelIsToldAndTheOtherFoldersUpdate() throws Exception {
        var failing = registerWrittenServer(newMockServer());
        var servers = ProjectLanguageServers.getInstance(getProject());
        var other = registerProjectServer(newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "other-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(other, other.getModel()));
        waitForTheDisk(other);
        var model = failing.getModel();
        var notifications = recordNotifications();
        var loader = ProjectServersLoader.getInstance(getProject());
        loader.setTestHook(step -> {
            if ("lsp/project-server".equals(step)) {
                throw new IllegalStateException("The update failed");
            }
        });
        Disposer.register(getTestRootDisposable(), () -> loader.setTestHook(null));

        setCommand(templateOf(failing), "project-server --failing");
        setCommand(templateOf(other), "project-server --other");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertSame(failing, servers.getServerDefinition(failing.getId()));
        assertSame("the language server whose update failed must keep what it loaded last", model, failing.getModel());
        assertEquals("project-server", failing.getCommandLine());
        assertEquals("the other folders must update", "project-server --other", other.getCommandLine());
        assertEquals(1, notifications.size());
        assertEquals(ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", notifications.get(0).getTitle());
        assertEquals("told as a bug of LSP4IJ, as its files were read",
                LanguageServerBundle.message("language.server.project.folder.load.error",
                        ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", "The update failed"),
                notifications.get(0).getContent());
    }

    public void testTheOriginalFolderDeletedWhileItsCopyStaysGivesItsIdToTheCopy() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        assertNotNull(servers.getServerDefinition(copyId));
        assertEquals(1, notifications.size());
        var told = notifications.get(0);

        assertTrue(FileUtil.delete(projectServer.getFolder().toFile()));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame("the copy, which has the id in its template.json, must take the language server of the id",
                projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals(copyFolder, projectServer.getFolder());
        assertNull("the copy must no longer load with the id of its name", servers.getServerDefinition(copyId));
        assertTrue("the notification of the copy must expire once it has the id", told.isExpired());
        assertEquals(List.of(told), notifications);
    }

    public void testTheOriginalFolderDeletedWhileTwoCopiesStayGivesItsIdToTheFirstCopy() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path firstCopy = folder(getProject(), "y-copy");
        Path secondCopy = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), firstCopy);
        copyFolder(projectServer.getFolder(), secondCopy);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String firstCopyId = LanguageServerFolderReader.folderId("y-copy");
        String secondCopyId = LanguageServerFolderReader.folderId("z-copy");
        assertNotNull(servers.getServerDefinition(firstCopyId));
        var secondCopyServer = servers.getServerDefinition(secondCopyId);
        assertNotNull(secondCopyServer);
        assertEquals(2, notifications.size());

        assertTrue(FileUtil.delete(projectServer.getFolder().toFile()));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertSame("the first copy must take the language server of the id, which no folder would have otherwise",
                projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals(firstCopy, projectServer.getFolder());
        assertNull("the first copy must no longer load with the id of its name",
                servers.getServerDefinition(firstCopyId));
        assertSame("the other copy must keep the id of its name", secondCopyServer,
                servers.getServerDefinition(secondCopyId));
        assertEquals(secondCopy, secondCopyServer.getFolder());
        assertEquals("the other copy must be told again, as a copy of the first one", 3, notifications.size());
        assertTrue(notifications.get(0).isExpired());
        assertTrue(notifications.get(1).isExpired());
        assertEquals(LanguageServerBundle.message("language.server.project.duplicate.id", "z-copy", "y-copy",
                secondCopyServer.getDisplayName()), notifications.get(2).getContent());
    }

    public void testTheCopyOfAFolderIsToldAgainWhenItsTextChanges() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEquals(1, notifications.size());
        var told = notifications.get(0);

        // A teammate renamed the copy, whose notification names it
        Path copyTemplate = copyFolder.resolve(TEMPLATE_FILE_NAME);
        var json = JsonParser.parseString(Files.readString(copyTemplate)).getAsJsonObject();
        json.addProperty("name", "Renamed copy");
        Files.writeString(copyTemplate, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the copy must be told again with its new name", 2, notifications.size());
        assertTrue(told.isExpired());
        assertEquals(LanguageServerBundle.message("language.server.project.duplicate.id", "z-copy", "project-server",
                "Renamed copy"), notifications.get(1).getContent());
    }

    public void testWriteNewIdWhichFailedAsTheCopyChangedSinceItLoadedWritesOnceThatChangeLoaded() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull(copy);
        assertEquals(1, notifications.size());
        var told = notifications.get(0);

        // A pull which changed the copy, which isn't loaded yet as the user clicks: nothing is written over it, and the
        // notification stays, for another try
        Path copyTemplate = copyFolder.resolve(TEMPLATE_FILE_NAME);
        setCommand(copyTemplate, "project-server --pulled");
        refreshItsFolder(getProject());
        fire(told, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        assertEquals(2, notifications.size());
        assertEquals(changedSinceRead(copyFolder), notifications.get(1).getContent());
        assertFalse(told.isExpired());

        // Once the pull loads, the copy has the revision of its folder, which the next try writes against
        loadTheChanges(getProject());
        assertSame(copy, servers.getServerDefinition(copyId));
        assertEquals("project-server --pulled", copy.getCommandLine());
        assertEquals("the copy, whose notification stays, must not be told again", 2, notifications.size());
        fire(told, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        assertTrue(told.isExpired());
        assertEquals("nothing else must be told", 2, notifications.size());
        var written = JsonParser.parseString(Objects.requireNonNull(awaitOnDisk(copyTemplate,
                text -> text != null && text.contains(copyId), "the copy must have the id of its name")))
                .getAsJsonObject();
        assertEquals(copyId, written.get("id").getAsString());
        assertEquals("the write must keep the pull", "project-server --pulled",
                written.getAsJsonObject("programArgs").get("default").getAsString());
    }

    public void testACopyRemovedInTheSettingsWhichLoadsAgainIsToldAgainWithAWriteOfItsNewLanguageServer()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull(copy);
        assertEquals(1, notifications.size());
        var told = notifications.get(0);

        // Removed in the settings, which keep its folder: the next change of the folder loads it again, as another
        // language server, which the notification of the one before can't write
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), copy);
        assertNull(servers.getServerDefinition(copyId));
        Path copyTemplate = copyFolder.resolve(TEMPLATE_FILE_NAME);
        setCommand(copyTemplate, "project-server --again");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var again = servers.getServerDefinition(copyId);
        assertNotNull("the copy must load again", again);
        assertNotSame(copy, again);
        projectServers.add(again);
        assertTrue("the notification of the language server which was removed must expire", told.isExpired());
        assertEquals("the copy must be told again", 2, notifications.size());
        var toldAgain = notifications.get(1);
        assertEquals(told.getContent(), toldAgain.getContent());

        fire(toldAgain, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        assertTrue(toldAgain.isExpired());
        assertEquals("the write must succeed, without a word", 2, notifications.size());
        var written = JsonParser.parseString(Objects.requireNonNull(awaitOnDisk(copyTemplate,
                text -> text != null && text.contains(copyId), "the copy must have the id of its name")))
                .getAsJsonObject();
        assertEquals(copyId, written.get("id").getAsString());
        assertEquals("project-server --again", written.getAsJsonObject("programArgs").get("default").getAsString());
    }

    public void testTheUndoOfWriteNewIdTellsTheCopyAgainOnceItLoads() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path copyFolder = folder(getProject(), "z-copy");
        copyFolder(projectServer.getFolder(), copyFolder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        String copyId = LanguageServerFolderReader.folderId("z-copy");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull(copy);
        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        VirtualFile copyTemplate = LocalFileSystem.getInstance()
                .refreshAndFindFileByNioFile(copyFolder.resolve(TEMPLATE_FILE_NAME));
        assertNotNull(copyTemplate);
        var fileEditor = FileEditorManager.getInstance(getProject()).openFile(copyTemplate, true)[0];
        try {
            fire(told, LanguageServerBundle.message("language.server.project.duplicate.id.write"));
            assertTrue(told.isExpired());
            var undoManager = UndoManager.getInstance(getProject());
            assertTrue(undoManager.isUndoAvailable(fileEditor));

            // The copy has the id of the other folder again, which loads once the IDE saves it
            undoManager.undo(fileEditor);
            var document = FileDocumentManager.getInstance().getDocument(copyTemplate);
            assertNotNull(document);
            WriteCommandAction.runWriteCommandAction(getProject(),
                    () -> FileDocumentManager.getInstance().saveDocument(document));
            loadTheChanges(getProject());

            assertSame("the copy must keep its language server", copy, servers.getServerDefinition(copyId));
            assertEquals("the copy must be told again", 2, notifications.size());
            var toldAgain = notifications.get(1);
            assertEquals(told.getContent(), toldAgain.getContent());
            assertFalse(toldAgain.isExpired());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(copyTemplate);
        }
    }

    public void testAPulledMappingServesItsFilesAndNoLongerTheOthers() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        VirtualFile served = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), served, projectServer, "the project server must open its file");
        var events = recordChanges();

        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        var patterns = new JsonArray();
        patterns.add("*.other");
        var fileType = new JsonObject();
        fileType.add("patterns", patterns);
        var mapping = new JsonObject();
        mapping.add("fileType", fileType);
        var mappings = new JsonArray();
        mappings.add(mapping);
        json.add("fileTypeMappings", mappings);
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals(1, events.size());
        assertTrue(events.get(0).mappingsChanged);
        VirtualFile other = myFixture.configureByText("b.other", "").getVirtualFile();
        waitUntilConnected(getProject(), other, projectServer,
                "the language server must open a file of its new mapping");
        PlatformTestUtil.waitWithEventsDispatching("the language server must no longer serve a.pls",
                () -> getServers(getProject(), projectServer).stream()
                        .noneMatch(server -> server.isConnectedTo(server.toUri(served))), SERVER_START_TIMEOUT_SECONDS);
    }

    public void testAPulledMappingGivesItsFilesItsLanguageId() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        assertNull(projectServer.getLanguageId("b.other"));

        writeMapping(projectServer, "*.other", "other-language");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("the language server must send the language id of its new mapping", "other-language",
                projectServer.getLanguageId("b.other"));
    }

    public void testPulledInputsRestartTheLanguageServerWhichKeepsTheValuesOfThisMachine() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var server = newMockServer();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                        .command("project-server " + UserDefinedInput.reference("home"))
                        .inputs(List.of(new UserDefinedInput("home", "Home", true, false)))
                        .build(),
                folder(getProject(), "project-server"), server));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        var store = UserDefinedLanguageServerStore.of(projectServer);
        store.localValues().setInputValues(serverId, Map.of("home", "/machine/home"));
        store.localValues().setInstallAlreadyDone(serverId, true);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        var events = recordChanges();

        // A teammate declared another input, which the command doesn't take yet
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        var input = new JsonObject();
        input.addProperty("id", "jdk");
        input.addProperty("description", "JDK");
        input.addProperty(LanguageServerTemplate.INPUT_OPTIONAL_JSON_PROPERTY, true);
        json.getAsJsonArray(LanguageServerTemplate.INPUTS_JSON_PROPERTY).add(input);
        Files.writeString(template, json.toString());
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals(List.of("home", "jdk"),
                projectServer.getModel().inputs().stream().map(UserDefinedInput::id).toList());
        assertEquals(1, events.size());
        assertTrue("the command takes other inputs", events.get(0).commandChanged);
        PlatformTestUtil.waitWithEventsDispatching("the language server must start again",
                () -> initializations(server) == 2, SERVER_START_TIMEOUT_SECONDS);
        assertEquals("the values of this machine must stay", Map.of("home", "/machine/home"),
                store.localValues().getInputValues(serverId));
        assertTrue(store.localValues().isInstallAlreadyDone(serverId));
    }

    public void testPulledExperimentalCapabilitiesRestartTheLanguageServerWithThem() throws Exception {
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");

        Files.writeString(projectServer.getFolder().resolve(EXPERIMENTAL_FILE_NAME), "{\"pulled\": 3}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("{\"pulled\": 3}", projectServer.getModel().experimental());
        PlatformTestUtil.waitWithEventsDispatching(
                "the language server must start again with the experimental capabilities of the folder",
                () -> initializations(server) == 2, SERVER_START_TIMEOUT_SECONDS);
        waitUntilConnected(getProject(), file, projectServer, "the language server must open its file again");
    }

    public void testAPulledFolderWhichNeedsANewerLsp4ijKeepsItsLanguageServerAndSaysSo() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var model = projectServer.getModel();
        var notifications = recordNotifications();
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.addProperty("minLsp4ijVersion", "999.0.0");
        Files.writeString(template, json.toString());

        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertSame("the language server must keep what it loaded last", model, projectServer.getModel());
        assertEquals(1, notifications.size());
        String refusal = MinLsp4ijVersion.check("999.0.0", "The language server of project-server");
        assertNotNull(refusal);
        assertEquals(LanguageServerBundle.message("language.server.project.folder.newer.lsp4ij.kept",
                ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", refusal), notifications.get(0).getContent());
    }

    public void testAStepWhichFailedRunsAgainAtTheNextLoadsUntilItSucceedsAndItsProblemStaysUntilThen()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var other = registerProjectServer(newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "other-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(other, other.getModel()));
        waitForTheDisk(other);
        var notifications = recordNotifications();
        var failures = new AtomicInteger(2);
        var runs = new AtomicInteger();
        servers.setReloadTestHook(() -> {
            runs.incrementAndGet();
            if (failures.getAndDecrement() > 0) {
                throw new IllegalStateException("The step failed");
            }
        });
        Disposer.register(getTestRootDisposable(), () -> servers.setReloadTestHook(null));

        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals(1, notifications.size());
        var told = notifications.get(0);
        assertEquals(LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", "The step failed"), told.getContent());

        // A change of another folder, which only formats it: the step runs again, and fails again
        Path otherTemplate = templateOf(other);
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

        // And one more, which doesn't run it again
        Files.writeString(otherTemplate, "\n" + Files.readString(otherTemplate));
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        assertEquals("a step which succeeded must not run again", 3, runs.get());
        assertEquals(List.of(told), notifications);
    }

    public void testABugOfAStepOfALoadIsToldRatherThanTheCancellationOfAnotherStep() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        // The update of the languages for the pulled mapping is cancelled, and the step after it fails, as by a bug
        var cancelling = new AtomicBoolean(true);
        cancelTheUpdateOfTheLanguages("*.other", cancelling, new AtomicInteger(), getTestRootDisposable());
        servers.setReloadTestHook(() -> {
            throw new IllegalStateException("The step failed");
        });
        Disposer.register(getTestRootDisposable(), () -> servers.setReloadTestHook(null));

        writeMapping(projectServer, "*.other", null);
        refreshItsFolder(getProject());

        assertEquals("the load isn't cancelled by the update of the languages, which the end of the load makes",
                LoadState.LOADED, loadTheChanges(getProject()));
        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        assertEquals(1, notifications.size());
        assertEquals("the bug, which the cancellation must not hide",
                LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                        ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", "The step failed"),
                notifications.get(0).getContent());
    }

    public void testABugOfAStepOfALoadIsToldRatherThanTheCancellationOfAListenerOfTheChange() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        // A step which fails, as by a bug, and a listener which cancels what it does as it hears of the change, once
        var cancelling = new AtomicBoolean(true);
        var cancels = new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                if (cancelling.getAndSet(false)) {
                    throw new ProcessCanceledException();
                }
            }
        };
        servers.addLanguageServerDefinitionListener(cancels);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(cancels));
        var failing = new AtomicBoolean(true);
        servers.setReloadTestHook(() -> {
            if (failing.getAndSet(false)) {
                throw new IllegalStateException("The step failed");
            }
        });
        Disposer.register(getTestRootDisposable(), () -> servers.setReloadTestHook(null));

        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());

        assertEquals("the load must end with the bug, rather than as cancelled", LoadState.LOADED,
                loadTheChanges(getProject()));
        assertFalse("the listener must have cancelled what it does", cancelling.get());
        assertEquals("project-server --pulled", projectServer.getCommandLine());
        assertEquals(1, notifications.size());
        assertEquals("the bug, which the cancellation of the listener must not hide",
                LanguageServerBundle.message("language.server.project.folder.partly.loaded",
                        ProjectServersLoader.FOLDER_NAME + "/lsp/project-server", "The step failed"),
                notifications.get(0).getContent());
    }

    public void testABugOfTheRegistrationsTogetherIsNotHiddenByTheCancellationOfTheUpdateOfTheLanguages() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        cancelTheUpdateOfTheLanguages(PATTERN, cancelling, new AtomicInteger(), getTestRootDisposable());
        var projectServer = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "together-server"), newMockServer());
        projectServers.add(projectServer);
        var told = new AtomicBoolean();
        var listener = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                told.set(true);
            }
        };
        servers.addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(listener));
        var bug = new IllegalStateException("A bug of the registrations");

        try {
            servers.registerTogether(() -> {
                assertTrue(servers.register(projectServer));
                throw bug;
            });
            fail("the bug must be thrown");
        } catch (IllegalStateException e) {
            assertSame(bug, e);
            assertEquals("with the cancellation, which it mustn't hide", List.of(ProcessCanceledException.class),
                    Arrays.stream(e.getSuppressed()).map(Object::getClass).toList());
        }

        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertTrue("the listeners must be told of the language server which registered", told.get());
    }

    public void testAListenerWhichCancelsWhatItDoesCancelsTheChangeWhichItHearsOfWithoutAnError() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var listener = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                throw new ProcessCanceledException();
            }
        };
        servers.addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(listener));
        List<LogRecord> logs = recordLogs(ProjectLanguageServers.class, getTestRootDisposable());
        var projectServer = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "cancelled-server"), newMockServer());
        projectServers.add(projectServer);

        assertThrows(ProcessCanceledException.class, () -> servers.register(projectServer));

        assertSame("it is registered", projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals("a cancellation is no bug", List.of(), logs.stream()
                .filter(record -> record.getLevel().intValue() >= Level.SEVERE.intValue())
                .toList());
    }

    public void testAListenerWhichCancelsWhatItDoesLetsTheOthersHearOfTheChange() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var cancelling = new AtomicBoolean(true);
        var cancels = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                if (cancelling.get()) {
                    throw new ProcessCanceledException();
                }
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                if (cancelling.get()) {
                    throw new ProcessCanceledException();
                }
            }
        };
        List<String> heard = new CopyOnWriteArrayList<>();
        var hears = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                event.serverDefinitions.forEach(server -> heard.add("added " + server.getId()));
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                event.serverDefinitions.forEach(server -> heard.add("removed " + server.getId()));
            }
        };
        // The one which cancels first
        servers.addLanguageServerDefinitionListener(cancels);
        servers.addLanguageServerDefinitionListener(hears);
        try {
            var first = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                    folder(getProject(), "first-server"), newMockServer());
            projectServers.add(first);
            var second = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                    folder(getProject(), "second-server"), newMockServer());
            projectServers.add(second);

            assertThrows(ProcessCanceledException.class, () -> servers.registerTogether(() -> {
                assertTrue(servers.register(first));
                assertTrue(servers.register(second));
            }));
            assertThrows(ProcessCanceledException.class, () -> servers.unregister(first));

            assertEquals("the other listeners must hear of each change",
                    List.of("added " + first.getId(), "added " + second.getId(), "removed " + first.getId()), heard);
            assertNull(servers.getServerDefinition(first.getId()));
            assertSame(second, servers.getServerDefinition(second.getId()));
        } finally {
            cancelling.set(false);
            servers.removeLanguageServerDefinitionListener(cancels);
            servers.removeLanguageServerDefinitionListener(hears);
        }
    }

    public void testTheListenersAreToldOfAChangeMadeInACancelledTask() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var told = new AtomicBoolean();
        var listener = new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                // As a listener which checks whether what it does is cancelled
                ProgressManager.checkCanceled();
                told.set(true);
            }
        };
        servers.addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(listener));
        var projectServer = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "cancelled-server"), newMockServer());
        projectServers.add(projectServer);
        var indicator = new EmptyProgressIndicator();

        ProgressManager.getInstance().runProcess(() -> servers.registerTogether(() -> {
            assertTrue(servers.register(projectServer));
            // Once it registered, as the load of the changes, whose registrations are made, is cancelled
            indicator.cancel();
        }), indicator);

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertTrue("the listeners must be told of the change, which is made", told.get());
    }

    public void testALanguageServerWhoseFolderComesBackGetsTheValuesOfThisMachineBackUnlessItWasRemoved()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                        .command("project-server " + UserDefinedInput.reference("home"))
                        .inputs(List.of(new UserDefinedInput("home", "Home", true, false)))
                        .build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        var localValues = UserDefinedLanguageServerStore.of(projectServer).localValues();
        localValues.setInputValues(serverId, Map.of("home", "/machine/home"));
        localValues.setInstallAlreadyDone(serverId, true);
        // And its environment, which the workspace of the project keeps too (#2815)
        projectServer.setUserEnvironmentVariables(Map.of("TOKEN", "secret"));
        projectServer.setIncludeSystemEnvironmentVariables(false);
        Path folder = projectServer.getFolder();
        Path parked = Path.of(Objects.requireNonNull(getProject().getBasePath())).resolve("parked-server");

        // A checkout of a branch without the folder
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertNull(servers.getServerDefinition(serverId));
        projectServers.remove(projectServer);
        assertEquals(Map.of(), localValues.getInputValues(serverId));
        assertFalse(localValues.isInstallAlreadyDone(serverId));

        // And back
        Files.move(parked, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var back = servers.getServerDefinition(serverId);
        assertNotNull("the folder which came back must load", back);
        projectServers.add(back);
        assertNotSame(projectServer, back);
        assertEquals("the values of this machine must come back with it", Map.of("home", "/machine/home"),
                localValues.getInputValues(serverId));
        assertTrue(localValues.isInstallAlreadyDone(serverId));
        assertEquals(Map.of("TOKEN", "secret"), back.getUserEnvironmentVariables());
        assertFalse(back.isIncludeSystemEnvironmentVariables());

        // Removed in the settings, which forgets them, and loaded again, as by another change of its folder
        servers.unregister(back);
        Files.writeString(folder.resolve(SETTINGS_FILE_NAME), "{\"changed\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var again = servers.getServerDefinition(serverId);
        assertNotNull(again);
        projectServers.add(again);
        assertEquals("a language server removed in the settings must forget them", Map.of(),
                localValues.getInputValues(serverId));
        assertFalse(localValues.isInstallAlreadyDone(serverId));
        assertEquals(Map.of(), again.getUserEnvironmentVariables());
        assertTrue(again.isIncludeSystemEnvironmentVariables());
    }

    public void testAFolderRenamedBackInPlaceSavesTheEnvironmentOfItsLanguageServerRatherThanTheOneKeptForItsName()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "a-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        projectServer.setUserEnvironmentVariables(Map.of("TOKEN", "old"));
        Path folder = projectServer.getFolder();
        Path parked = Path.of(Objects.requireNonNull(getProject().getBasePath())).resolve("parked-server");
        Path renamed = folder(getProject(), "c-server");

        // Gone, which keeps its environment for a-server, and back under another name, which has none
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        projectServers.remove(projectServer);
        Files.move(parked, renamed);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        var underItsNewName = servers.getServerDefinition(serverId);
        assertNotNull(underItsNewName);
        projectServers.add(underItsNewName);
        assertEquals(Map.of(), underItsNewName.getUserEnvironmentVariables());
        underItsNewName.setUserEnvironmentVariables(Map.of("TOKEN", "new"));

        // Renamed back in one load, which the language server follows in place, without taking what was kept
        Files.move(renamed, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertSame(underItsNewName, servers.getServerDefinition(serverId));
        assertEquals(folder, underItsNewName.getFolder());

        var saved = ProjectServerLocalValues.getInstance(getProject()).getState().languageServers.stream()
                .filter(values -> serverId.equals(values.id))
                .toList();
        assertEquals("one entry for the id and the folder, which the next load gives the language server", 1,
                saved.size());
        assertEquals(Map.of("TOKEN", "new"), saved.get(0).environment().getEnvs());
    }

    public void testALanguageServerWhoseOnlyValueOfThisMachineIsItsEnvironmentGetsItBackWithItsFolder()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        // No variables, but without those of the system: an environment which isn't the default one either (#2815)
        projectServer.setIncludeSystemEnvironmentVariables(false);
        Path folder = projectServer.getFolder();
        Path parked = Path.of(Objects.requireNonNull(getProject().getBasePath())).resolve("parked-server");

        // A checkout of a branch without the folder, and back
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertNull(servers.getServerDefinition(serverId));
        projectServers.remove(projectServer);
        Files.move(parked, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var back = servers.getServerDefinition(serverId);
        assertNotNull("the folder which came back must load", back);
        projectServers.add(back);
        assertEquals(Map.of(), back.getUserEnvironmentVariables());
        assertFalse("the environment must come back, though the language server has no other value of this machine",
                back.isIncludeSystemEnvironmentVariables());
    }

    public void testALanguageServerWhoseFolderComesBackGetsTheCommandOfItsInstallerOnThisMachineWithItsInstalledFlag()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                        .command("project-server --port ${port}")
                        .transport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0))
                        .build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        // An installer which set a command over the standard input and output, which the folder, over a socket, can't
        // take: the language server uses it on this machine only
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();
        var localValues = UserDefinedLanguageServerStore.of(projectServer).localValues();
        localValues.setInstallAlreadyDone(serverId, true);
        Path folder = projectServer.getFolder();
        Path parked = Path.of(Objects.requireNonNull(getProject().getBasePath())).resolve("parked-server");

        // A checkout of a branch without the folder, and back
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertNull(servers.getServerDefinition(serverId));
        projectServers.remove(projectServer);
        Files.move(parked, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var back = servers.getServerDefinition(serverId);
        assertNotNull("the folder which came back must load", back);
        projectServers.add(back);
        assertEquals("project-server --port ${port}", back.getModel().command());
        assertEquals("the command of the installer must come back with its installed flag", "installed-server --stdio",
                back.getCommandLine());
        assertSame(UserDefinedTransport.Mode.STDIO, back.getTransport().mode());
        assertTrue(localValues.isInstallAlreadyDone(serverId));

        // And once more, back with another command, as from another branch: the installer must run again
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertNull(servers.getServerDefinition(serverId));
        projectServers.remove(back);
        setCommand(parked.resolve(TEMPLATE_FILE_NAME), "project-server --other --port ${port}");
        Files.move(parked, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var other = servers.getServerDefinition(serverId);
        assertNotNull(other);
        projectServers.add(other);
        assertEquals("project-server --other --port ${port}", other.getCommandLine());
        assertFalse("the installed flag must not come back without its command",
                localValues.isInstallAlreadyDone(serverId));
    }

    public void testAFolderWhichComesBackWithAnotherCommandThanItWasInstalledWithRunsItsInstallerAgain()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        // The command which the folder has, as one which its installer wrote there
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                        .command("project-server " + UserDefinedInput.reference("home"))
                        .inputs(List.of(new UserDefinedInput("home", "Home", true, false)))
                        .build(),
                folder(getProject(), "project-server"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        var localValues = UserDefinedLanguageServerStore.of(projectServer).localValues();
        localValues.setInputValues(serverId, Map.of("home", "/machine/home"));
        localValues.setInstallAlreadyDone(serverId, true);
        Path folder = projectServer.getFolder();
        Path parked = Path.of(Objects.requireNonNull(getProject().getBasePath())).resolve("parked-server");

        // A checkout of a branch without the folder, and of another branch, whose folder has another command
        Files.move(folder, parked);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertNull(servers.getServerDefinition(serverId));
        projectServers.remove(projectServer);
        setCommand(parked.resolve(TEMPLATE_FILE_NAME), "other-server " + UserDefinedInput.reference("home"));
        Files.move(parked, folder);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var other = servers.getServerDefinition(serverId);
        assertNotNull("the folder which came back must load", other);
        projectServers.add(other);
        assertEquals("other-server " + UserDefinedInput.reference("home"), other.getCommandLine());
        assertEquals("the values of the inputs must come back all the same", Map.of("home", "/machine/home"),
                localValues.getInputValues(serverId));
        assertFalse("the installed flag must not come back with another command than the one it was installed with",
                localValues.isInstallAlreadyDone(serverId));
    }

    public void testFilesWhichNoServerReadsAreNotLoaded() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        Path root = Objects.requireNonNull(ProjectServersLoader.getFolder(getProject()));

        // Those of the file manager, of logs, of the modules of a language server, and notes
        Files.writeString(root.resolve(".DS_Store"), "finder");
        Files.writeString(root.resolve("README.md"), "# The servers of the project");
        Files.writeString(root.resolve("lsp").resolve(".DS_Store"), "finder");
        Files.writeString(projectServer.getFolder().resolve(".DS_Store"), "finder");
        Files.writeString(projectServer.getFolder().resolve("server.log"), "started");
        Path module = projectServer.getFolder().resolve("node_modules").resolve("a-module");
        Files.createDirectories(module);
        Files.writeString(module.resolve("package.json"), "{}");
        refreshItsFolder(getProject());

        assertNoReload(getProject());

        // A file of its format loads
        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));
        assertEquals("project-server --pulled", projectServer.getCommandLine());
    }

    public void testChangesLoadOnceTheFirstOfThemWasPostponedForLongestWithoutAnotherChangeAfterIt() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        var loader = ProjectServersLoader.getInstance(getProject());
        // A time without a change longer than the test waits, and a short postponement
        long maxPostponementMs = 2_000;
        loader.loadChangesOnTheirOwn(60_000, maxPostponementMs);

        long first = System.nanoTime();
        setCommand(templateOf(projectServer), "project-server --first");
        refreshItsFolder(getProject());
        // Another change, before the first one was postponed for longest, and none after it
        setCommand(templateOf(projectServer), "project-server --second");
        refreshItsFolder(getProject());
        if (System.nanoTime() - first < TimeUnit.MILLISECONDS.toNanos(maxPostponementMs)) {
            // Unless the test was slower than the postponement, after which they load
            assertEquals("a change waits for a time without a change", "project-server",
                    projectServer.getCommandLine());
        }

        PlatformTestUtil.waitWithEventsDispatching("the changes must load once the first one was postponed for longest",
                () -> "project-server --second".equals(projectServer.getCommandLine())
                        && loader.whenLoaded().isDone(), IN_MEMORY_TIMEOUT_SECONDS);
        assertTrue("the changes must not load before the first one was postponed for longest",
                System.nanoTime() - first >= TimeUnit.MILLISECONDS.toNanos(maxPostponementMs));
    }

    public void testAWatcherWhoseParentIsDisposedAlreadyWatchesNothing() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        Disposable parent = Disposer.newDisposable();
        Disposer.dispose(parent);

        // As the loader would create it as the project closes on another thread
        var watcher = new ProjectServersWatcher(getProject(), ProjectServersLoader.getInstance(getProject()),
                Objects.requireNonNull(ProjectServersLoader.getFolder(getProject())), parent);

        Disposable child = Disposer.newDisposable();
        Disposer.register(getTestRootDisposable(), child);
        assertFalse("the watcher must be disposed", Disposer.tryRegister(watcher, child));
        setCommand(templateOf(projectServer), "project-server --pulled");
        refreshItsFolder(getProject());
        assertFalse("it must not hear of the changes", watcher.hasPendingChanges());
        // Those of the watcher of the project
        loadTheChanges(getProject());
    }

    public void testTheEventsOfACheckoutOfManyFoldersAreTakenInLinearTime() {
        Disposable parent = Disposer.newDisposable();
        Path root = Objects.requireNonNull(ProjectServersLoader.getFolder(getProject()));
        var watcher = new ProjectServersWatcher(getProject(), ProjectServersLoader.getInstance(getProject()), root,
                parent);
        try {
            assertTheEventsOfManyFoldersAreTakenInLinearTime(watcher, root);
        } finally {
            Disposer.dispose(parent);
        }
    }

    private static void assertTheEventsOfManyFoldersAreTakenInLinearTime(@NotNull ProjectServersWatcher watcher,
                                                                        @NotNull Path root) {
        String rootPath = FileUtil.toSystemIndependentName(root.toString());
        // The events of the files of many folders, which a checkout sends in one batch
        int folders = 20_000;
        List<VFileEvent> events = IntStream.range(0, folders)
                .<VFileEvent>mapToObj(i -> new PathEvent(rootPath + "/lsp/server-" + i + "/" + TEMPLATE_FILE_NAME))
                .toList();

        long start = System.nanoTime();
        var applier = watcher.prepareChange(events);
        long elapsed = System.nanoTime() - start;

        assertNotNull(applier);
        applier.afterVfsChange();
        assertEquals(folders, watcher.takePending().paths().size());
        // A set copied for each event takes more than a minute
        assertTrue("the events must be taken in linear time, not in " + TimeUnit.NANOSECONDS.toMillis(elapsed) + " ms",
                elapsed < TimeUnit.SECONDS.toNanos(30));
    }

    /**
     * An event of the VFS of the given path, as one of the events of a checkout, which the watcher of {@code .lsp4ij}
     * takes by their paths.
     */
    private static final class PathEvent extends VFileEvent {

        private final @NotNull String path;

        PathEvent(@NotNull String path) {
            super(null);
            this.path = path;
        }

        @Override
        protected @NotNull String computePath() {
            return path;
        }

        @Override
        public @Nullable VirtualFile getFile() {
            return null;
        }

        @Override
        public @NotNull VirtualFileSystem getFileSystem() {
            return LocalFileSystem.getInstance();
        }

        @Override
        public boolean isValid() {
            return true;
        }

        @Override
        public int hashCode() {
            return path.hashCode();
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof PathEvent other && other.path.equals(path);
        }
    }

    public void testAWriteOfTheProjectWhichARefreshSeesOnDiskIsNotLoadedAgain() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());

        assertEquals(WriteResult.WRITTEN, servers.write(projectServer,
                projectServer.getModel().toBuilder().command("project-server --written").build()));
        waitForTheDisk(projectServer);
        refreshItsFolder(getProject());

        assertNoReload(getProject());
        assertEquals("project-server --written", projectServer.getCommandLine());
    }

    public void testAWriteWhichDeletesTheBaseOfAFolderLeavesNoneInTheVfs() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        var withBase = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .templateBase(LanguageServerTemplateBase.of(source))
                        .build(),
                folder(getProject(), "with-base"), newMockServer()));
        assertEquals(WriteResult.WRITTEN, servers.write(withBase, withBase.getModel()));
        waitForTheDisk(withBase);
        Path base = withBase.getFolder().resolve(BASE_FOLDER);
        assertTrue(Files.isDirectory(base));
        assertNotNull(LocalFileSystem.getInstance().findFileByNioFile(base));

        // A write of the model without its base, which deletes it
        assertEquals(WriteResult.WRITTEN, servers.write(withBase,
                withBase.getModel().toBuilder().templateBase(null).build()));
        waitForTheDisk(withBase);

        assertFalse(Files.exists(base));
        assertNull("the VFS must not keep the base which the write deleted",
                LocalFileSystem.getInstance().findFileByNioFile(base));
        assertNoReload(getProject());
    }

    public void testARenameInTheIdeKeepsTheLanguageServer() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        VirtualFile folder = folderOf(projectServer);

        // As the Project view renames it
        WriteCommandAction.writeCommandAction(getProject()).run(() -> folder.rename(this, "renamed-server"));
        loadTheChanges(getProject());

        assertSame(projectServer, servers.getServerDefinition(projectServer.getId()));
        assertEquals(folder(getProject(), "renamed-server"), projectServer.getFolder());
    }

    public void testAMoveOutOfTheFolderInTheIdeUnregistersTheLanguageServer() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        VirtualFile folder = folderOf(projectServer);
        VirtualFile base = LocalFileSystem.getInstance().refreshAndFindFileByPath(getProject().getBasePath());
        assertNotNull(base);

        // As the Project view moves it
        WriteCommandAction.writeCommandAction(getProject()).run(() -> folder.move(this, base));
        loadTheChanges(getProject());

        assertNull("the language server of the folder which moved out must be unregistered",
                servers.getServerDefinition(projectServer.getId()));
        projectServers.remove(projectServer);
        WriteCommandAction.writeCommandAction(getProject()).run(() -> folder.delete(this));
    }

    public void testADirectoryRenamedToTheFolderInTheIdeLoadsAndASiblingDoesNot() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        String serverId = projectServer.getId();
        Path root = Objects.requireNonNull(ProjectServersLoader.getFolder(getProject()));
        VirtualFile rootFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root);
        assertNotNull(rootFile);

        WriteCommandAction.writeCommandAction(getProject()).run(() -> rootFile.rename(this, ".lsp4ij-old"));
        assertEquals(LoadState.NONE, loadTheChanges(getProject()));
        assertNull(servers.getServerDefinition(serverId));
        projectServers.remove(projectServer);

        // A change of a sibling, whose name begins as the one of the folder
        Path old = root.resolveSibling(".lsp4ij-old").resolve("lsp").resolve("project-server");
        setCommand(old.resolve(TEMPLATE_FILE_NAME), "project-server --old");
        refreshItsFolder(getProject());
        assertNoReload(getProject());

        WriteCommandAction.writeCommandAction(getProject()).run(() -> rootFile.rename(this, ".lsp4ij"));
        assertEquals(LoadState.LOADED, loadTheChanges(getProject()));

        var loaded = servers.getServerDefinition(serverId);
        assertNotNull("the folder must load once a directory has its name", loaded);
        assertEquals("project-server --old", loaded.getCommandLine());
        projectServers.add(loaded);
    }

    public void testADirectoryWhichAWriteFindsOnDiskIsNotTakenForOneOfItsOwn() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var loader = ProjectServersLoader.getInstance(getProject());
        Path root = Objects.requireNonNull(ProjectServersLoader.getFolder(getProject()));
        Files.createDirectories(root);
        refreshItsFolder(getProject());
        if (loader.hasPendingChanges()) {
            loadTheChanges(getProject());
        }
        assertNull(LocalFileSystem.getInstance().findFileByNioFile(root.resolve("lsp")));
        // A pull which the VFS hasn't seen yet
        String pulledId = UUID.randomUUID().toString();
        var pulled = new JsonObject();
        pulled.addProperty("id", pulledId);
        pulled.addProperty("name", "Pulled server");
        Path pulledFolder = folder(getProject(), "pulled-server");
        Files.createDirectories(pulledFolder);
        Files.writeString(pulledFolder.resolve(TEMPLATE_FILE_NAME), pulled.toString());

        // A write which finds .lsp4ij/lsp, which the pull created, as it creates its folder there
        registerWrittenServer(newMockServer());

        assertTrue("the directory which the write found must be taken for a change of another process",
                loader.hasPendingChanges());
        loadTheChanges(getProject());
        // And the files of the pull, once the VFS sees them
        refreshItsFolder(getProject());
        if (loader.hasPendingChanges()) {
            loadTheChanges(getProject());
        }
        var server = servers.getServerDefinition(pulledId);
        assertNotNull("the folder of the pull must load", server);
        projectServers.add(server);
    }

    public void testAnUpdateAfterAPullKeepsWhatThePullChanged() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var notifications = recordNotifications();
        Path settings = projectServer.getFolder().resolve(SETTINGS_FILE_NAME);
        Files.writeString(settings, "{\"pulled\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        assertEquals("the language server must take the revision of the folder which the pull left",
                onDisk(projectServer), projectServer.getRevision());

        // A write which no page makes, against the revision of the language server
        var result = servers.update(projectServer, renamed(projectServer), true);
        dispatchTheEventsQueuedSoFar();

        assertEquals(WriteResult.WRITTEN, result.write());
        assertEquals("Renamed", projectServer.getDisplayName());
        assertRevisionOnDisk(result.revision(), projectServer.getFolder(), FolderRevision.Format.LANGUAGE_SERVER);
        assertTrue("the write must keep what the pull changed", Files.readString(settings).contains("pulled"));
        assertEquals(result.revision(), projectServer.getRevision());
        assertEquals("no failure must be told", List.of(), notifications);
    }

    public void testAnApplyOfAPageLoadedBeforeALoadFailsWithWhatTheLoadReadAndThenWrites() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        // A page loaded with the folder as it was before the pull
        var request = renamed(projectServer);
        Map<String, String> inputValues;
        boolean keepsCommandLine;
        synchronized (projectServer) {
            inputValues = projectServer.getInputValues();
            keepsCommandLine = ProjectLanguageServers.keepsCommandLine(projectServer, request);
        }
        var baseline = projectServer.getRevision();
        Files.writeString(projectServer.getFolder().resolve(SETTINGS_FILE_NAME), "{\"pulled\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        var failed = servers.updateFromPage(projectServer, request, inputValues, keepsCommandLine, baseline);

        assertEquals(WriteResult.FAILED, failed.write());
        var failure = Objects.requireNonNull(failed.failure());
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertEquals("the failure must give what the load read, which the language server has",
                projectServer.getRevision(), failure.found());
        assertEquals(onDisk(projectServer), failure.found());
        assertFalse("Renamed".equals(projectServer.getDisplayName()));

        // Apply again, against what the failure found, as the page does once it told it
        var applied = servers.updateFromPage(projectServer, request, inputValues, keepsCommandLine, failure.found());
        dispatchTheEventsQueuedSoFar();

        assertEquals(WriteResult.WRITTEN, applied.write());
        assertEquals("Renamed", projectServer.getDisplayName());
        assertRevisionOnDisk(applied.revision(), projectServer.getFolder(), FolderRevision.Format.LANGUAGE_SERVER);
    }

    public void testAPullDuringALoadIsNotWrittenOverByTheNextWrite() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var loader = ProjectServersLoader.getInstance(getProject());
        Path settings = projectServer.getFolder().resolve(SETTINGS_FILE_NAME);
        String key = ProjectServersLoader.LANGUAGE_SERVERS_FOLDER + "/" + projectServer.getFolder().getFileName();
        var pulledAgain = new AtomicBoolean();
        loader.setTestHook(step -> {
            if (key.equals(step) && pulledAgain.compareAndSet(false, true)) {
                // Another pull, once the load read the folder, before the language server takes what it read
                try {
                    Files.writeString(settings, "{\"second\": 2}");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        });
        Disposer.register(getTestRootDisposable(), () -> loader.setTestHook(null));
        var notifications = recordNotifications();

        Files.writeString(settings, "{\"first\": 1}");
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertTrue(pulledAgain.get());
        assertEquals("{\"first\": 1}", projectServer.getModel().configuration());
        assertEquals("the revision must be the one which the model was read from", "{\"first\": 1}",
                Objects.requireNonNull(projectServer.getRevision()).files().get(SETTINGS_FILE_NAME));

        var result = servers.update(projectServer, renamed(projectServer), true);
        dispatchTheEventsQueuedSoFar();

        assertEquals("the write must not write over the second pull", WriteResult.FAILED, result.write());
        var failure = Objects.requireNonNull(result.failure());
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertEquals(onDisk(projectServer), failure.found());
        assertEquals("{\"second\": 2}", Files.readString(settings));
        assertEquals(1, notifications.size());

        // Which loads once the VFS sees it: the write which failed refreshes the folder in the background, whose
        // events may come after the refresh of the test
        refreshItsFolder(getProject());
        PlatformTestUtil.waitWithEventsDispatching("the VFS must see the second pull", loader::hasPendingChanges,
                IN_MEMORY_TIMEOUT_SECONDS);
        loadTheChanges(getProject());
        assertEquals("{\"second\": 2}", projectServer.getModel().configuration());
        assertEquals(onDisk(projectServer), projectServer.getRevision());
    }

    public void testAPullDuringTheLoadOfANewFolderIsNotWrittenOverByItsFirstWrite() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var loader = ProjectServersLoader.getInstance(getProject());
        // A folder which the VFS has listed, where it sees the new one once it refreshes
        registerWrittenServer(newMockServer());
        String pulledId = UUID.randomUUID().toString();
        var pulled = new JsonObject();
        pulled.addProperty("id", pulledId);
        pulled.addProperty("name", "Pulled server");
        Path pulledFolder = folder(getProject(), "pulled-server");
        Files.createDirectories(pulledFolder);
        Files.writeString(pulledFolder.resolve(TEMPLATE_FILE_NAME), pulled.toString());
        Path settings = pulledFolder.resolve(SETTINGS_FILE_NAME);
        Files.writeString(settings, "{\"first\": 1}");
        String key = ProjectServersLoader.LANGUAGE_SERVERS_FOLDER + "/" + pulledFolder.getFileName();
        var pulledAgain = new AtomicBoolean();
        loader.setTestHook(step -> {
            if (key.equals(step) && pulledAgain.compareAndSet(false, true)) {
                // Another pull, once the load read the new folder, before its language server is registered
                try {
                    Files.writeString(settings, "{\"second\": 2}");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        });
        Disposer.register(getTestRootDisposable(), () -> loader.setTestHook(null));

        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertTrue(pulledAgain.get());
        var projectServer = servers.getServerDefinition(pulledId);
        assertNotNull("the new folder must load", projectServer);
        projectServers.add(projectServer);
        assertEquals("{\"first\": 1}", projectServer.getModel().configuration());
        assertEquals("the revision must be the one which the model was read from", "{\"first\": 1}",
                Objects.requireNonNull(projectServer.getRevision()).files().get(SETTINGS_FILE_NAME));
        var result = servers.update(projectServer, renamed(projectServer), true);
        dispatchTheEventsQueuedSoFar();
        assertEquals("the write must not write over the second pull", WriteResult.FAILED, result.write());
        assertEquals(FolderWriteFailure.Kind.CHANGED, Objects.requireNonNull(result.failure()).kind());
        assertEquals("{\"second\": 2}", Files.readString(settings));

        // Which loads once the VFS sees it, as the write which failed refreshes the folder in the background
        refreshItsFolder(getProject());
        PlatformTestUtil.waitWithEventsDispatching("the VFS must see the second pull", loader::hasPendingChanges,
                IN_MEMORY_TIMEOUT_SECONDS);
        loadTheChanges(getProject());
        assertEquals("{\"second\": 2}", projectServer.getModel().configuration());
    }

    public void testAFolderWhichThisProjectWroteLoadsAgainSilentlyWithTheRevisionOnDisk() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var server = newMockServer();
        var projectServer = registerWrittenServer(server);
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        waitUntilConnected(getProject(), file, projectServer, "the project server must open its file");
        // A write of this project, whose texts the folder formats as it writes them
        assertEquals(WriteResult.WRITTEN, servers.write(projectServer,
                projectServer.getModel().toBuilder().configuration("{\"own\":1}").build()));
        assertNoReload(getProject());
        var wrappers = getServers(getProject(), projectServer);
        var model = projectServer.getModel();
        var events = recordChanges();
        var statuses = recordStatuses(getProject(), getTestRootDisposable());
        // The revision of a write is the folder as it wrote it
        waitForTheDisk(projectServer);

        // Its folder loaded again all the same, as once its files were written again as they were
        Path template = templateOf(projectServer);
        Files.writeString(template, Files.readString(template));
        Files.setLastModifiedTime(template, FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));
        refreshItsFolder(getProject());
        loadTheChanges(getProject());
        dispatchTheEventsQueuedSoFar();

        assertEquals("nothing must be told", List.of(), events);
        assertSame(model, projectServer.getModel());
        assertEquals(onDisk(projectServer), projectServer.getRevision());
        assertEquals("the same language server must serve the file", wrappers, getServers(getProject(), projectServer));
        assertEquals("the language server must not start again", 1, initializations(server));
        assertEquals("the language server must not stop", List.of(), statuses);
    }

    public void testAFileWhichAPullOnlyFormattedGivesTheLanguageServerItsRevision() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerWrittenServer(newMockServer());
        var model = projectServer.getModel();
        var events = recordChanges();
        Path template = templateOf(projectServer);
        String written = Files.readString(template);
        // The same values, formatted otherwise
        String formatted = JsonParser.parseString(written).toString();
        assertFalse(written.equals(formatted));
        Files.writeString(template, formatted);
        refreshItsFolder(getProject());
        loadTheChanges(getProject());

        assertEquals("nothing must be told", List.of(), events);
        assertSame(model, projectServer.getModel());
        assertEquals("the language server must take the revision of the folder", onDisk(projectServer),
                projectServer.getRevision());
        var result = servers.update(projectServer, renamed(projectServer), true);
        dispatchTheEventsQueuedSoFar();
        assertEquals(WriteResult.WRITTEN, result.write());
    }

    public void testAPullBetweenTheWritesOfInstallersIsKeptByTheApplyOfAPageLoadedBeforeThem() throws Exception {
        var projectServer = registerWrittenServer(newMockServer());
        Path settings = projectServer.getFolder().resolve(SETTINGS_FILE_NAME);
        var name = new AtomicReference<>("Project server");
        var view = new LanguageServerView(projectServer, name::get, false, getProject());
        try {
            // A page loaded before the installers which run from its Installer tab
            view.reset();
            FolderRevision before = Objects.requireNonNull(projectServer.getRevision());
            var installer = new UICommandLineUpdater(projectServer, getProject());
            installer.setCommandLine("installed-server");
            dispatchTheEventsQueuedSoFar();
            waitForTheDisk(projectServer);
            FolderRevision installed = projectServer.getRevision();
            assertSame(installed, projectServer.getRevisionWrittenByInstallersOver(before));

            // A load which finds the folder as the installer wrote it, as once its files were written again as they
            // were, keeps what the installer wrote
            Path template = templateOf(projectServer);
            Files.writeString(template, Files.readString(template));
            Files.setLastModifiedTime(template,
                    FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));
            refreshItsFolder(getProject());
            loadTheChanges(getProject());
            assertSame(installed, projectServer.getRevisionWrittenByInstallersOver(before));

            // A pull, and another installer after it, whose writes the page doesn't take for those of the installers
            Files.writeString(settings, "{\"pulled\": 1}");
            refreshItsFolder(getProject());
            loadTheChanges(getProject());
            assertEquals("{\"pulled\": 1}", projectServer.getModel().configuration());
            installer.setCommandLine("installed-server --again");
            dispatchTheEventsQueuedSoFar();
            waitForTheDisk(projectServer);
            assertEquals("installed-server --again",
                    new LanguageServerFolderReader().read(folderOf(projectServer)).command());
            assertNull("a load is not a write of an installer",
                    projectServer.getRevisionWrittenByInstallersOver(before));

            // Rather than write the page over the pull, the Apply of a rename keeps the pull and the command of the
            // installer, which the page didn't edit
            name.set("Renamed");
            view.apply();
            waitForTheDisk(projectServer);
            assertEquals("{\"pulled\": 1}", Files.readString(settings));
            var written = new LanguageServerFolderReader().read(folderOf(projectServer));
            assertEquals("Renamed", written.name());
            assertEquals("installed-server --again", written.command());
            assertEquals("installed-server --again", projectServer.getModel().command());
        } finally {
            // While the project is open: a page computes the preview of its workspace folders in the background
            Disposer.dispose(view);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        }
    }

    /**
     * Returns the revision of the folder of the given language server, as it is on disk.
     */
    private static @NotNull FolderRevision onDisk(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer)
            throws IOException {
        return FolderRevision.readFromDisk(projectServer.getFolder(), FolderRevision.Format.LANGUAGE_SERVER);
    }

    /**
     * Returns a request which renames the given language server, and keeps the rest of its settings.
     */
    private @NotNull UpdateServerDefinitionRequest renamed(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        var model = projectServer.getModel();
        return new UpdateServerDefinitionRequest(getProject(), projectServer, "Renamed", model.url(),
                projectServer.getCommandLine(), model.workingDir(), Map.of(), true, model.mappings(),
                model.clientConfiguration(), model.installerConfiguration(),
                model.workspaceFolderStrategyConfiguration(), projectServer.getTransport(), null);
    }

    /**
     * Registers a language server of the project with the given mock, whose folder its store writes, once the disk has
     * it ({@link #waitForTheDisk}).
     */
    private @NotNull ProjectUserDefinedLanguageServerDefinition registerWrittenServer(@NotNull MockLanguageServer server) {
        var projectServer = registerProjectServer(getProject(), UUID.randomUUID().toString(), server);
        assertEquals(WriteResult.WRITTEN,
                ProjectLanguageServers.getInstance(getProject()).write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        return projectServer;
    }

    /**
     * Registers a language server of the project of the given name, in the folder of the given name, which its store
     * writes, once the disk has it ({@link #waitForTheDisk}).
     */
    private @NotNull ProjectUserDefinedLanguageServerDefinition registerWrittenServer(@NotNull String folderName,
                                                                                     @NotNull String name) {
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder().name(name).build(),
                folder(getProject(), folderName), newMockServer()));
        assertEquals(WriteResult.WRITTEN,
                ProjectLanguageServers.getInstance(getProject()).write(projectServer, projectServer.getModel()));
        waitForTheDisk(projectServer);
        return projectServer;
    }

    /**
     * Returns settings of the project, initialized until the test ends, which have those which another IDE stored with
     * the given id, which is none of this IDE, for a language server of the given template and name.
     */
    private @NotNull ProjectLanguageServerSettings settingsOfAnotherIde(@NotNull String storedId,
                                                                        @NotNull String templateId,
                                                                        @NotNull String name) {
        var stored = new LanguageServerSettings.LanguageServerDefinitionSettings();
        stored.setConfigurationContent("{\"a\": 1}");
        stored.setServerTemplateId(templateId);
        stored.setServerName(name);
        var settings = new ProjectLanguageServerSettings(getProject());
        var state = Objects.requireNonNull(settings.getState());
        state.myState.put(storedId, stored);
        settings.loadState(state);
        settings.initializeComponent();
        Disposer.register(getTestRootDisposable(), settings);
        return settings;
    }

    /**
     * Gives the given language server, on disk, as a pull does, the given template id.
     */
    private static void writeTemplateId(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                        @NotNull String templateId) throws IOException {
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        json.addProperty(LanguageServerFolderReader.TEMPLATE_ID_JSON_PROPERTY, templateId);
        Files.writeString(template, json.toString());
    }

    /**
     * Waits until the folder of the given language server has on disk the revision which the last write of LSP4IJ gave
     * it: since 2026.3, the IDE writes the files of a write in the background, once the VFS has them, and a read of the
     * disk, or a pull which a test makes there, would race with it
     * ({@link ProjectServerTestSupport#assertRevisionOnDisk}).
     */
    private static void waitForTheDisk(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        assertRevisionOnDisk(projectServer.getRevision(), projectServer.getFolder(),
                FolderRevision.Format.LANGUAGE_SERVER);
    }

    private static @NotNull VirtualFile folderOf(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull("the folder of the language server must be written", folder);
        return folder;
    }

    private static @NotNull Path templateOf(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer) {
        return projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
    }

    /**
     * Records the changes of the language servers of the project which its listeners hear of.
     */
    private @NotNull List<LanguageServerChangedEvent> recordChanges() {
        List<LanguageServerChangedEvent> events = new CopyOnWriteArrayList<>();
        var listener = new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                events.add(event);
            }
        };
        var servers = ProjectLanguageServers.getInstance(getProject());
        servers.addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(),
                () -> servers.removeLanguageServerDefinitionListener(listener));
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

    private static long initializations(@NotNull MockLanguageServer server) {
        return server.getNotifications().stream().filter("initialize"::equals).count();
    }

    /**
     * Sets the command of the given template.json for every OS, on disk, as a pull does.
     */
    private static void setCommand(@NotNull Path template, @NotNull String command) throws IOException {
        Files.writeString(template, withCommand(Files.readString(template), command));
    }

    private static @NotNull String withCommand(@NotNull String template, @NotNull String command) {
        var json = JsonParser.parseString(template).getAsJsonObject();
        var programArgs = new JsonObject();
        programArgs.addProperty("default", command);
        json.add("programArgs", programArgs);
        return json.toString();
    }

    /**
     * Gives the given language server, on disk, as a pull does, one mapping of the files of the given pattern, with the
     * given language id, if any, in place of its mappings.
     */
    private static void writeMapping(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                     @NotNull String pattern,
                                     @Nullable String languageId) throws IOException {
        Path template = templateOf(projectServer);
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        var patterns = new JsonArray();
        patterns.add(pattern);
        var fileType = new JsonObject();
        fileType.add("patterns", patterns);
        var mapping = new JsonObject();
        mapping.add("fileType", fileType);
        if (languageId != null) {
            mapping.addProperty("languageId", languageId);
        }
        var mappings = new JsonArray();
        mappings.add(mapping);
        json.add("fileTypeMappings", mappings);
        Files.writeString(template, json.toString());
    }

    private static void copyFolder(@NotNull Path from, @NotNull Path to) throws IOException {
        Files.createDirectories(to);
        try (var files = Files.list(from)) {
            for (Path file : files.toList()) {
                Files.copy(file, to.resolve(file.getFileName().toString()));
            }
        }
    }

    private static @NotNull String readString(@NotNull Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
