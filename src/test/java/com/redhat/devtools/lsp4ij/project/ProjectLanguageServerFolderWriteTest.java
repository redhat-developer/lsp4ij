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
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileDocumentManagerListener;
import com.intellij.openapi.fileEditor.FileDocumentSynchronizationVetoer;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileOperationsHandler;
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
import com.intellij.util.ThrowableConsumer;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers.WriteResult;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettingsListener;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings.LanguageServerDefinitionSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.ui.InputsTablePanel;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipInputStream;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changedSinceRead;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.messageOfFailed;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordFailureNotifications;

/**
 * The folder of a language server which a project shares in {@code .lsp4ij/lsp/} (#2588) is written by an update of
 * the language server: by its settings, by its installer and through the model, which the language client gets the
 * configuration of; and it isn't written at all when a file or a directory of it can't be.
 */
public class ProjectLanguageServerFolderWriteTest extends ProjectLanguageServersTestCase {

    private final List<LanguageServerView> views = new ArrayList<>();

    @Override
    protected void tearDown() throws Exception {
        try {
            // While the project is open: a page computes the preview of its workspace folders in the background, from
            // the services of the project, and a computation which ends once the project is closed fails the test
            views.forEach(Disposer::dispose);
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            views.clear();
            super.tearDown();
        }
    }

    public void testAnUpdateWritesTheFolderAndTellsTheListenersOfItsProjectOnly() throws IOException {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var applicationEvents = recordApplicationEvents();
        List<LanguageServerChangedEvent> projectEvents = new CopyOnWriteArrayList<>();
        ProjectLanguageServers.getInstance(getProject()).addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                projectEvents.add(event);
            }
        });

        var event = LanguageServersRegistry.getInstance().updateServerDefinition(new UpdateServerDefinitionRequest(
                getProject(), projectServer, "Renamed", null, "project-server --renamed", null,
                Map.of("NOT_SHARED", "1"), false, mappings(PATTERN), "{}", null, null, UserDefinedTransport.STDIO,
                Map.of("path", "/machine/path")), true);

        assertNotNull(event);
        assertTrue(event.nameChanged);
        assertTrue(event.commandChanged);
        assertTrue("the environment of this machine, which the workspace keeps, restarts the language server (#2815)",
                event.userEnvironmentVariablesChanged);
        assertTrue(event.includeSystemEnvironmentVariablesChanged);
        assertFalse(event.mappingsChanged);
        assertEquals("Renamed", projectServer.getDisplayName());
        assertEquals("project-server --renamed", projectServer.getCommandLine());
        assertEquals(Map.of("NOT_SHARED", "1"), projectServer.getUserEnvironmentVariables());
        assertFalse(projectServer.isIncludeSystemEnvironmentVariables());
        assertEquals(List.of(event), projectEvents);
        assertEquals("the listeners of the registry never hear of a project server", List.of(), applicationEvents);

        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull("the folder of the project server must be written", folder);
        var written = new LanguageServerFolderReader().read(folder);
        assertEquals(serverId, written.id());
        assertEquals("Renamed", written.name());
        assertEquals("project-server --renamed", written.command());
        assertFalse("the values of the inputs and the environment stay on this machine",
                LanguageServerFolderContent.read(folder).files().values().stream()
                        .anyMatch(text -> text.contains("/machine/path") || text.contains("NOT_SHARED")));
    }

    public void testAChangeOfTheConfigurationsOfTheProjectServersSendsDidChangeConfiguration() {
        String serverId = UUID.randomUUID().toString();
        var server = newMockServer();
        var projectServer = registerProjectServer(getProject(), serverId, server);
        awaitLanguageServers(myFixture.configureByText("a.pls", ""));

        var configurations = UserDefinedLanguageServerStore.of(projectServer).getConfigurations();
        assertSame(ProjectLanguageServers.getInstance(getProject()).getConfigurations(), configurations);
        var updated = new LanguageServerDefinitionSettings();
        updated.setConfigurationContent("{\"fromTheFolder\": 1}");
        configurations.updateSettings(serverId, updated, true);

        var expected = JsonParser.parseString("{\"fromTheFolder\": 1}");
        PlatformTestUtil.waitWithEventsDispatching("the new configuration must be sent",
                () -> server.getWorkspaceService().getConfigurationChanges().stream()
                        .anyMatch(change -> expected.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAWriteOfTheFolderSendsTheNewConfiguration() {
        var server = newMockServer();
        var projectServer = registerProjectServer(getProject(), UUID.randomUUID().toString(), server);
        awaitLanguageServers(myFixture.configureByText("a.pls", ""));

        var written = ProjectLanguageServers.getInstance(getProject()).write(projectServer,
                projectServer.getModel().toBuilder().configuration("{\"written\": 2}").build());

        assertWritten(projectServer, written);
        var expected = JsonParser.parseString("{\"written\": 2}");
        PlatformTestUtil.waitWithEventsDispatching("the configuration of the folder must be sent",
                () -> server.getWorkspaceService().getConfigurationChanges().stream()
                        .anyMatch(change -> expected.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAFolderWhichCantBeWrittenChangesNeitherItsFilesNorTheirDocuments() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var withConfiguration = projectServer.getModel().toBuilder().configuration("{\"before\": 1}").build();
        assertWritten(projectServer, servers.write(projectServer, withConfiguration));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile settings = folder.findChild(SETTINGS_FILE_NAME);
        assertNotNull(settings);
        FileEditorManager.getInstance(getProject()).openFile(settings, true);
        var document = FileDocumentManager.getInstance().getDocument(settings);
        assertNotNull(document);
        String textOfDocument = document.getText();
        String textOnDisk = Files.readString(settings.toNioPath());
        WriteAction.run(() -> folder.setWritable(false));
        try {
            // settings.json, which can be written, and a new initializationOptions.json, which the folder can't take
            var changed = withConfiguration.toBuilder()
                    .configuration("{\"after\": 2}")
                    .initializationOptions("{\"new\": true}")
                    .build();

            assertEquals(WriteResult.FAILED, servers.write(projectServer, changed));

            assertEquals(textOfDocument, document.getText());
            assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
            assertEquals(textOnDisk, Files.readString(settings.toNioPath()));
            assertNull(folder.findChild(INITIALIZATION_OPTIONS_FILE_NAME));
            assertSame(withConfiguration, projectServer.getModel());
        } finally {
            WriteAction.run(() -> folder.setWritable(true));
            FileEditorManager.getInstance(getProject()).closeFile(settings);
        }
    }

    public void testAWriteWhichFailsPartWayPutsBackWhatItChanged() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var model = projectServer.getModel().toBuilder().clientConfiguration("{\"before\": true}").build();
        assertWritten(projectServer, servers.write(projectServer, model));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        VirtualFile clientSettings = folder.findChild(CLIENT_SETTINGS_FILE_NAME);
        assertNotNull(template);
        assertNotNull(clientSettings);
        // The document of template.json, which the write saves before it writes the files
        var document = FileDocumentManager.getInstance().getDocument(template);
        assertNotNull(document);
        String textOfDocument = document.getText();
        String templateOnDisk = Files.readString(template.toNioPath());
        String clientSettingsOnDisk = Files.readString(clientSettings.toNioPath());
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
                    public void after(@NotNull List<? extends @NotNull VFileEvent> events) {
                        events.stream()
                                .filter(event -> event instanceof VFileCreateEvent || event instanceof VFileContentChangeEvent)
                                .map(VFileEvent::getPath)
                                .filter(path -> path.startsWith(prefix))
                                .map(path -> path.substring(prefix.length()))
                                .forEach(written::add);
                    }
                });
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        // template.json through its document, a new settings.json, clientSettings.json, and base/template.json
        var changed = model.toBuilder()
                .command("project-server --changed")
                .configuration("{\"new\": true}")
                .clientConfiguration("{\"changed\": true}")
                .templateBase(LanguageServerTemplateBase.of(source))
                .build();

        assertEquals(WriteResult.FAILED, servers.write(projectServer, changed));

        assertContainsElements("the files before base/template.json must be written first", written,
                SETTINGS_FILE_NAME, CLIENT_SETTINGS_FILE_NAME);
        assertEquals(textOfDocument, document.getText());
        assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(document));
        assertEquals(templateOnDisk, Files.readString(template.toNioPath()));
        assertEquals("clientSettings.json must be put back", clientSettingsOnDisk,
                Files.readString(clientSettings.toNioPath()));
        assertEquals("the new settings.json must be deleted", namesBefore, childNames(folder));
        assertFalse(Files.exists(projectServer.getFolder().resolve(SETTINGS_FILE_NAME)));
        assertFalse(notADirectory.isDirectory());
        assertSame(model, projectServer.getModel());
        assertNull(servers.getConfigurations().getLanguageServerSettings(projectServer.getId()).getConfigurationContent());
    }

    public void testApplyWritesTheFolderWithoutTheLockOfTheLanguageServer() throws Exception {
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        List<Boolean> lockHeld = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            // The installer takes the lock of the language server from its thread, maybe in a read
                            // action, which the write action of the command would wait for
                            lockHeld.add(Thread.holdsLock(projectServer));
                        }
                    }
                });
        var view = newView(projectServer);

        view.setCommandLine("project-server --applied");
        view.apply();

        assertEquals("the folder must be written once, without the lock of the language server", List.of(false), lockHeld);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        assertEquals("project-server --applied", new LanguageServerFolderReader().read(folder).command());
        assertEquals("project-server --applied", projectServer.getCommandLine());
    }

    public void testTheCommandOfAnInstallerGoesUnderTheKeyOfThisOs() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "installed");
        Path template = folderPath.resolve("template.json");
        // The command under default only, as a teammate on another OS shares it
        Files.createDirectories(folderPath);
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Installed",
                  "programArgs": {
                    "default": "server --stdio"
                  }
                }
                """.formatted(serverId));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(folder), folderPath, newMockServer()));
        assertEquals("server --stdio", projectServer.getCommandLine());

        // As an installer does: the language server takes the command, which the store then writes
        synchronized (projectServer) {
            projectServer.setCommandLine("installed-server --stdio");
            UserDefinedLanguageServerStore.of(projectServer)
                    .setCommandLine(serverId, "installed-server --stdio", UserDefinedTransport.STDIO);
        }

        PlatformTestUtil.waitWithEventsDispatching("the folder must get the command of the installer",
                () -> readString(template).contains("installed-server"), IN_MEMORY_TIMEOUT_SECONDS);
        var programArgs = JsonParser.parseString(readString(template)).getAsJsonObject().getAsJsonObject("programArgs");
        assertEquals("the default of the other OSes stays", "server --stdio",
                programArgs.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertEquals("installed-server --stdio", programArgs.get(ServerTemplate.OS_KEY).getAsString());
    }

    public void testApplyWritesAnEditedConfigurationToTheFolder() throws Exception {
        var server = newMockServer();
        var projectServer = registerProjectServer(getProject(), UUID.randomUUID().toString(), server);
        awaitLanguageServers(myFixture.configureByText("a.pls", ""));
        var view = newView(projectServer);

        view.setConfigurationContent("{\"edited\": 3}");
        view.apply();

        var expected = JsonParser.parseString("{\"edited\": 3}");
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile settings = folder.findChild(SETTINGS_FILE_NAME);
        assertNotNull("the configuration must be written to the folder", settings);
        assertEquals(expected, JsonParser.parseString(readString(settings.toNioPath())));
        PlatformTestUtil.waitWithEventsDispatching("the language server must get the edited configuration",
                () -> server.getWorkspaceService().getConfigurationChanges().stream()
                        .anyMatch(change -> expected.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
        view.reset();
        assertEquals("the page must show the edited configuration", "{\"edited\": 3}", view.getConfigurationContent());
    }

    public void testAnApplyWhichCantWriteTheFolderKeepsTheEditsOfThePage() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        // A new settings.json, which the folder can't take while it is read-only
        view.setConfigurationContent("{\"new\": true}");

        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        WriteAction.run(() -> folder.setWritable(false));
        try {
            // The Settings dialog stays open on OK, with the edits, and says what to do
            assertEquals(LanguageServerBundle.message("language.server.project.write.failed.apply",
                    projectServer.getFolder(), projectServer.getDisplayName(),
                    "Can't write " + SETTINGS_FILE_NAME + " in " + folder.getPath()), messageOfFailed(view::apply));
        } finally {
            WriteAction.run(() -> folder.setWritable(true));
        }

        assertEquals("nothing is written", "project-server", projectServer.getCommandLine());
        assertNull(folder.findChild(SETTINGS_FILE_NAME));
        assertEquals("project-server --edited", view.getCommandLine());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);

        // The next Apply saves the edits which the page kept, rather than taking the command of the folder, which
        // differs from them, for one which an installer set
        view.apply();

        assertEquals("project-server --edited", new LanguageServerFolderReader().read(folder).command());
        assertEquals("project-server --edited", projectServer.getCommandLine());
        assertEquals("project-server --edited", view.getCommandLine());
    }

    public void testAFileSavedThroughItsDocumentIsWrittenOnce() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var withConfiguration = projectServer.getModel().toBuilder().configuration("{\"before\": 1}").build();
        assertWritten(projectServer, servers.write(projectServer, withConfiguration));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile settings = folder.findChild(SETTINGS_FILE_NAME);
        assertNotNull(settings);
        var fileEditor = FileEditorManager.getInstance(getProject()).openFile(settings, true)[0];
        try {
            List<VFileEvent> writes = new CopyOnWriteArrayList<>();
            ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                    .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                        @Override
                        public void after(@NotNull List<? extends VFileEvent> events) {
                            events.stream()
                                    .filter(event -> event instanceof VFileContentChangeEvent && settings.equals(event.getFile()))
                                    .forEach(writes::add);
                        }
                    });

            assertEquals(WriteResult.WRITTEN,
                    servers.write(projectServer, withConfiguration.toBuilder().configuration("{\"after\": 2}").build()));

            assertEquals("settings.json must be written once, through its document", 1, writes.size());
            assertTrue("the edit of the document must be undoable",
                    UndoManager.getInstance(getProject()).isUndoAvailable(fileEditor));
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(settings);
        }
    }

    public void testAnUpdateOfALanguageServerUnregisteredDuringItsWriteChangesNothing() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        List<LanguageServerChangedEvent> projectEvents = new CopyOnWriteArrayList<>();
        servers.addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                projectEvents.add(event);
            }
        });
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // As while a dialog asks to check out a file of the folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            servers.unregister(projectServer);
                        }
                    }
                });

        var result = servers.update(projectServer, new UpdateServerDefinitionRequest(getProject(), projectServer,
                "Renamed", null, "project-server --renamed", null, Map.of(), true, mappings(PATTERN), "{}", null, null,
                UserDefinedTransport.STDIO, Map.of("path", "/machine/path")), true);

        assertEquals(WriteResult.UNREGISTERED, result.write());
        assertNull(result.event());
        assertEquals(List.of(), projectEvents);
        assertEquals("Project server", projectServer.getDisplayName());
        assertEquals(Map.of(), projectServer.getInputValues());
        projectServers.remove(projectServer);
    }

    public void testAnUpdateOfALanguageServerUnregisteredBeforeItWritesNothing() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "unregistered"), newMockServer()));
        // As when its folder was removed while its settings were open (#2588)
        servers.unregister(projectServer);
        projectServers.remove(projectServer);

        var result = servers.update(projectServer, new UpdateServerDefinitionRequest(getProject(), projectServer,
                "Renamed", null, "project-server --renamed", null, Map.of(), true, mappings(PATTERN), "{}", null, null,
                UserDefinedTransport.STDIO, Map.of()), true);

        assertEquals(WriteResult.UNREGISTERED, result.write());
        assertNull(result.event());
        assertEquals(WriteResult.UNREGISTERED, servers.write(projectServer, projectServer.getModel()));
        assertFalse("the folder, which is no longer its own, must not be written", Files.exists(projectServer.getFolder()));
        assertEquals("Project server", projectServer.getDisplayName());
    }

    public void testAFailedUpdateOfALanguageServerReplacedDuringItsWriteKeepsTheConfigurationsOfTheOtherOne() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var replacement = newProjectServer(getProject(),
                model(serverId, PATTERN).toBuilder().configuration("{\"replacement\": true}").build(),
                folder(getProject(), "replacement"), newMockServer());
        replaceWhileItsCheckoutFails(projectServer, replacement);

        var result = servers.update(projectServer, new UpdateServerDefinitionRequest(getProject(), projectServer,
                "Renamed", null, "project-server --renamed", null, Map.of(), true, mappings(PATTERN), "{}", null, null,
                UserDefinedTransport.STDIO, Map.of()), true);

        assertEquals(WriteResult.FAILED, result.write());
        assertSame(replacement, servers.getServerDefinition(serverId));
        assertEquals("the configuration of the language server which replaced it must stay", "{\"replacement\": true}",
                servers.getConfigurations().getLanguageServerSettings(serverId).getConfigurationContent());
        projectServers.remove(projectServer);
    }

    public void testAnUpdateOfALanguageServerReplacedByAListenerOfItsConfigurationsKeepsTheValuesOfTheOtherOne() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN),
                folder(getProject(), "listened"), newMockServer()));
        var replacement = newProjectServer(getProject(), model(serverId, PATTERN), folder(getProject(), "replacement"),
                newMockServer());
        var configurations = servers.getConfigurations();
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // Another configuration, set during the write, which the end of the write then sets back to that of the model:
        // the configurations tell their listeners of it then
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            var other = configurations.getLanguageServerSettings(serverId).copy();
                            other.setConfigurationContent("{\"other\": true}");
                            configurations.updateSettings(serverId, other, false);
                        }
                    }
                });
        // A listener of the configurations which replaces the language server, as a plugin can
        LanguageServerSettingsListener replacing = event -> {
            if (serverId.equals(event.languageServerId()) && servers.getServerDefinition(serverId) == projectServer) {
                servers.unregister(projectServer);
                registerProjectServer(replacement);
            }
        };
        configurations.addSettingsListener(replacing);
        try {
            var result = servers.update(projectServer, new UpdateServerDefinitionRequest(getProject(), projectServer,
                    "Renamed", null, "project-server --renamed", null, Map.of(), true, mappings(PATTERN), "{}", null,
                    null, UserDefinedTransport.STDIO, Map.of("path", "/machine/path")), true);

            assertSame(replacement, servers.getServerDefinition(serverId));
            assertEquals("the values of this machine must not go to the language server which replaced it", Map.of(),
                    UserDefinedLanguageServerStore.of(replacement).localValues().getInputValues(serverId));
            // Replaced once the folder was written
            assertEquals(WriteResult.UNREGISTERED_AFTER_WRITE, result.write());
            assertNull(result.event());
        } finally {
            configurations.removeSettingsListener(replacing);
        }
        projectServers.remove(projectServer);
    }

    public void testAFolderCreatedDuringTheWriteOfANewOneKeepsItsFiles() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(UUID.randomUUID().toString(), PATTERN), folder(getProject(), "created"), newMockServer()));
        Path folderPath = projectServer.getFolder();
        assertFalse(Files.exists(folderPath));
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        String created = "{\"createdDuringTheWrite\": true}";
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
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

        var result = servers.write(projectServer, projectServer.getModel());

        assertEquals("the folder created during the write must stay as it was created", created, readString(template));
        assertEquals(WriteResult.FAILED, result);
        assertEquals(List.of(changedSinceRead(folderPath)), failures);
    }

    public void testACreateOfTheIdOfALanguageServerOfTheProjectWritesNoFolder() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var existing = registerProjectServer(serverId);
        Path folders = ProjectServersLoader.getFolder(getProject()).resolve(ProjectServersLoader.LANGUAGE_SERVERS_FOLDER);

        var result = ProjectLanguageServers.getInstance(getProject())
                .create(model(serverId, PATTERN).toBuilder().name("Created server").build(), Map.of());

        assertNull(result.definition());
        assertNotNull(result.failure());
        assertEquals(LanguageServerBundle.message("language.server.project.create.taken", existing.getDisplayName()),
                result.failure().detail());
        assertEquals(folders, result.folder());
        assertFalse("nothing is written", Files.exists(folders.resolve("Created server")));
        assertSame(existing, ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
    }

    public void testACreateWhoseLanguageServerCantBeRegisteredDeletesItsFolder() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folders = ProjectServersLoader.getFolder(getProject()).resolve(ProjectServersLoader.LANGUAGE_SERVERS_FOLDER);
        Path created = folders.resolve("Created server");
        String commandName = LanguageServerBundle.message("language.server.project.write.command", "Created server");
        List<ProjectUserDefinedLanguageServerDefinition> registeredMeanwhile = new ArrayList<>();
        // As a load of a pull, while the folder is written, which registered a language server of the id
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && registeredMeanwhile.isEmpty()) {
                            registeredMeanwhile.add(registerProjectServer(serverId));
                        }
                    }
                });

        var result = ProjectLanguageServers.getInstance(getProject())
                .create(model(serverId, PATTERN).toBuilder().name("Created server").build(), Map.of());

        assertEquals(1, registeredMeanwhile.size());
        assertNull(result.definition());
        assertNotNull(result.failure());
        assertEquals(LanguageServerBundle.message("language.server.project.create.taken",
                registeredMeanwhile.get(0).getDisplayName()), result.failure().detail());
        assertEquals(created, result.folder());
        assertFalse("the folder of a language server which isn't registered is deleted, which the next try takes again",
                Files.exists(created));
        assertSame(registeredMeanwhile.get(0),
                ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
    }

    public void testARemoveOfAFolderWhichGotAFileWithUnsavedChangesMeanwhileDeletesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        var added = addAFileOnceTheRemoveStarts(projectServer, true);

        FolderWriteFailure failure;
        try {
            failure = servers.remove(projectServer);

            assertEquals(1, added.size());
            // Before the reload, which drops it
            var document = FileDocumentManager.getInstance().getCachedDocument(added.get(0));
            assertNotNull(document);
            assertEquals("the document keeps what the user typed", "{\"typed\": 1}", document.getText());
            assertTrue("unsaved", FileDocumentManager.getInstance().isDocumentUnsaved(document));
        } finally {
            for (var file : added) {
                var document = FileDocumentManager.getInstance().getCachedDocument(file);
                if (document != null && file.isValid()) {
                    FileDocumentManager.getInstance().reloadFromDisk(document);
                }
            }
        }

        assertNotNull("the deletion would lose what the user typed", failure);
        assertEquals(FolderWriteFailure.Kind.UNSAVED, failure.kind());
        assertTrue("nothing is deleted", Files.exists(folderPath.resolve(TEMPLATE_FILE_NAME)));
        assertTrue(Files.exists(folderPath.resolve("notes.json")));
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    public void testARemoveOfAFolderWhichGotAFileMeanwhileDeletesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        var added = addAFileOnceTheRemoveStarts(projectServer, false);

        var failure = servers.remove(projectServer);

        assertEquals(1, added.size());
        assertNotNull("the folder changed since the deletion checked its files", failure);
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertTrue("nothing is deleted", Files.exists(folderPath.resolve(TEMPLATE_FILE_NAME)));
        assertTrue(Files.exists(folderPath.resolve("notes.json")));
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    public void testAFileWhichIsNotInUtf8KeepsItsCharacters() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var model = model(UUID.randomUUID().toString(), PATTERN);
        Path folderPath = folder(getProject(), "project-server");
        var written = LanguageServerFolderWriter.forProject(getProject())
                .write(model, new LanguageServerFolderContent(Map.of()));
        for (var file : written.files().entrySet()) {
            Path path = folderPath.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
        // As a teammate saved it in Windows-1252
        byte[] settings = "{\"greeting\": \"d\u00e9j\u00e0 vu\"}".getBytes(StandardCharsets.ISO_8859_1);
        Path settingsPath = folderPath.resolve(SETTINGS_FILE_NAME);
        Files.write(settingsPath, settings);
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(folder), folderPath, newMockServer()));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // A change of another file
        assertWritten(projectServer, servers.write(projectServer,
                projectServer.getModel().toBuilder().command("project-server --changed").build()));
        assertTrue(readString(folderPath.resolve(TEMPLATE_FILE_NAME)).contains("--changed"));
        assertTrue("the file keeps its bytes", Arrays.equals(settings, Files.readAllBytes(settingsPath)));

        // A change of the file itself, and of another one with it
        var before = projectServer.getModel();
        assertEquals(WriteResult.FAILED, servers.write(projectServer, before.toBuilder()
                .command("project-server --changed --again")
                .configuration("{\"greeting\": \"hello\"}")
                .build()));
        assertTrue("the file keeps its bytes", Arrays.equals(settings, Files.readAllBytes(settingsPath)));
        assertFalse("nothing else is written", readString(folderPath.resolve(TEMPLATE_FILE_NAME)).contains("--again"));
        assertSame(before, projectServer.getModel());
        assertSize(1, failures);
        assertTrue(failures.get(0), failures.get(0).contains(SETTINGS_FILE_NAME) && failures.get(0).contains("UTF-8"));

        // Nor is it deleted for the IDE, as by Move to IDE, which would keep the text without its characters
        var failure = servers.remove(projectServer, projectServer.getRevision());
        assertNotNull(failure);
        assertTrue(failure.detail(), failure.detail().contains(SETTINGS_FILE_NAME));
        assertTrue("nothing is deleted", Arrays.equals(settings, Files.readAllBytes(settingsPath)));
    }

    public void testARemoveOfAFolderWhichAPullRenamedSaysSo() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        Path renamed = folderPath.resolveSibling("renamed-server");
        // As a pull while the modal Settings dialog holds its load
        Files.move(folderPath, renamed);

        var failure = servers.remove(projectServer);

        assertNotNull("the language server would come back from the renamed folder", failure);
        assertEquals(FolderWriteFailure.Kind.RENAMED, failure.kind());
        assertTrue(failure.detail(), failure.detail().contains("renamed-server"));
        assertTrue(Files.exists(renamed.resolve(TEMPLATE_FILE_NAME)));
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));

        // Which the pull deleted, rather, beside a folder whose template.json isn't in UTF-8
        try (var files = Files.walk(renamed)) {
            for (Path path : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
        Path other = Files.createDirectories(folderPath.resolveSibling("other-server"));
        Files.write(other.resolve(TEMPLATE_FILE_NAME),
                "{\"id\": \"other\", \"name\": \"d\u00e9j\u00e0 vu\"}".getBytes(StandardCharsets.ISO_8859_1));
        assertNull(servers.remove(projectServer));
        assertNull(servers.getServerDefinition(projectServer.getId()));
    }

    public void testARemoveOfAFolderWhichAPullRenamesAsItStartsSaysSo() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        String commandName = LanguageServerBundle.message("language.server.project.remove.command",
                projectServer.getDisplayName());
        var renamed = new AtomicBoolean();
        // As a pull outside of the IDE, which the VFS hasn't seen, while a dialog asked to check out a file
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && !renamed.getAndSet(true)) {
                            try {
                                Files.move(folderPath, folderPath.resolveSibling("renamed-server"));
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });

        var failure = servers.remove(projectServer);

        assertTrue(renamed.get());
        assertNotNull("the language server would come back from the renamed folder", failure);
        assertEquals(FolderWriteFailure.Kind.RENAMED, failure.kind());
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    public void testARemoveOfAFolderWhichARenameMovedMeanwhileDeletesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        Path backup = folderPath.resolveSibling(folderPath.getFileName() + ".backup");
        String commandName = LanguageServerBundle.message("language.server.project.remove.command",
                projectServer.getDisplayName());
        var renamed = new AtomicBoolean();
        // As an event while a dialog asked to check out a file of the folder: its folder of the VFS, which the
        // deletion found, follows the rename
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && !renamed.getAndSet(true)) {
                            var folder = LocalFileSystem.getInstance().findFileByNioFile(folderPath);
                            assertNotNull(folder);
                            WriteAction.run(() -> {
                                try {
                                    folder.rename(this, backup.getFileName().toString());
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            });
                        }
                    }
                });

        var failure = servers.remove(projectServer);

        assertTrue(renamed.get());
        assertNotNull("the folder moved since the deletion found it", failure);
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertTrue("the folder which moved isn't deleted", Files.exists(backup.resolve(TEMPLATE_FILE_NAME)));
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    public void testARemoveOfALanguageServerWhichAnotherOneOfItsFolderReplacedMeanwhileDeletesNothing()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        String commandName = LanguageServerBundle.message("language.server.project.remove.command",
                projectServer.getDisplayName());
        List<ProjectUserDefinedLanguageServerDefinition> replacedBy = new ArrayList<>();
        // As a listener of the command, or an event while a dialog asked to check out a file: the language server of
        // the id is another one of the same folder now
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && replacedBy.isEmpty()) {
                            servers.unregister(projectServer);
                            replacedBy.add(registerProjectServer(newProjectServer(getProject(),
                                    projectServer.getModel(), folderPath, newMockServer())));
                        }
                    }
                });

        var failure = servers.remove(projectServer);

        assertEquals(1, replacedBy.size());
        assertNotNull("the folder is the one of the other language server", failure);
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertTrue("nothing is deleted", Files.exists(folderPath.resolve(TEMPLATE_FILE_NAME)));
        assertSame(replacedBy.get(0), servers.getServerDefinition(serverId));
    }

    public void testARemoveOfALanguageServerWhichIsntRegisteredDeletesNothingAndAsksNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        // Replaced with another one of the same folder since the caller took it, as by a load
        servers.unregister(projectServer);
        var other = registerProjectServer(newProjectServer(getProject(), projectServer.getModel(), folderPath,
                newMockServer()));
        // In which the user typed since, which the removal of the other one would ask about
        var template = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                folderPath.resolve(TEMPLATE_FILE_NAME));
        assertNotNull(template);
        var document = FileDocumentManager.getInstance().getDocument(template);
        assertNotNull(document);
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.insertString(0, " "));
        FolderWriteFailure failure;
        try {
            failure = servers.remove(projectServer);
        } finally {
            FileDocumentManager.getInstance().reloadFromDisk(document);
        }

        assertNotNull(failure);
        assertEquals("the folder is the one of another language server", FolderWriteFailure.Kind.CHANGED,
                failure.kind());
        assertTrue("nothing is deleted", Files.exists(folderPath.resolve(TEMPLATE_FILE_NAME)));
        assertSame(other, servers.getServerDefinition(serverId));
    }

    public void testARemoveWithoutARevisionOfAFolderWhichAnotherFolderReplacedMeanwhileDeletesNothing()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path folderPath = projectServer.getFolder();
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        String text = Files.readString(template);
        String commandName = LanguageServerBundle.message("language.server.project.remove.command",
                projectServer.getDisplayName());
        var replaced = new AtomicBoolean();
        // As an event while a dialog asked to check out a file of the folder: the folder which the deletion found is
        // gone, and another one is at its path
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && !replaced.getAndSet(true)) {
                            var folder = LocalFileSystem.getInstance().findFileByNioFile(folderPath);
                            assertNotNull(folder);
                            WriteAction.run(() -> {
                                try {
                                    folder.delete(this);
                                    Files.createDirectories(folderPath);
                                    Files.writeString(template, text);
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                            });
                        }
                    }
                });

        var failure = servers.remove(projectServer, null);

        assertTrue(replaced.get());
        assertNotNull("the folder at its path is another one", failure);
        assertEquals(FolderWriteFailure.Kind.CHANGED, failure.kind());
        assertTrue("which isn't deleted", Files.exists(template));
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    /**
     * Adds a file which the folder of the given language server didn't have to it once the command of its Remove
     * starts, as an event while a dialog asked to check out a file of the folder, in which the user typed, without
     * saving, if typed, and returns the files which it added.
     */
    private @NotNull List<VirtualFile> addAFileOnceTheRemoveStarts(
            @NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
            boolean typed) {
        Path folderPath = projectServer.getFolder();
        String commandName = LanguageServerBundle.message("language.server.project.remove.command",
                projectServer.getDisplayName());
        List<VirtualFile> added = new ArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && added.isEmpty()) {
                            var folder = LocalFileSystem.getInstance().findFileByNioFile(folderPath);
                            assertNotNull(folder);
                            WriteAction.run(() -> {
                                VirtualFile file;
                                try {
                                    file = folder.createChildData(this, "notes.json");
                                } catch (IOException e) {
                                    throw new UncheckedIOException(e);
                                }
                                if (typed) {
                                    var document = FileDocumentManager.getInstance().getDocument(file);
                                    assertNotNull(document);
                                    document.setText("{\"typed\": 1}");
                                }
                                added.add(file);
                            });
                        }
                    }
                });
        return added;
    }

    public void testARemoveWhichStopsPartWayTellsTheFilesWhichItDeleted() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel().toBuilder()
                .configuration("{\"shared\": 1}")
                .build()));
        Path folderPath = projectServer.getFolder();
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        // As on Windows, where another process holds a file of the folder open: the deletion stops once it deleted some
        var handler = new LocalFileOperationsHandler() {
            @Override
            public boolean delete(@NotNull VirtualFile file) throws IOException {
                if (file.toNioPath().equals(folderPath)) {
                    Files.delete(template);
                    throw new IOException("settings.json is used by another process");
                }
                return false;
            }

            @Override
            public boolean move(@NotNull VirtualFile file, @NotNull VirtualFile toDir) {
                return false;
            }

            @Override
            public @Nullable File copy(@NotNull VirtualFile file, @NotNull VirtualFile toDir, @NotNull String copyName) {
                return null;
            }

            @Override
            public boolean rename(@NotNull VirtualFile file, @NotNull String newName) {
                return false;
            }

            @Override
            public boolean createFile(@NotNull VirtualFile dir, @NotNull String name) {
                return false;
            }

            @Override
            public boolean createDirectory(@NotNull VirtualFile dir, @NotNull String name) {
                return false;
            }

            @Override
            public void afterDone(@NotNull ThrowableConsumer<? super LocalFileOperationsHandler, ? extends IOException> invoker) {
            }
        };
        LocalFileSystem.getInstance().registerAuxiliaryFileOperationsHandler(handler);
        FolderWriteFailure failure;
        try {
            failure = servers.remove(projectServer);
        } finally {
            LocalFileSystem.getInstance().unregisterAuxiliaryFileOperationsHandler(handler);
        }

        assertNotNull(failure);
        var templateFile = LocalFileSystem.getInstance().findFileByNioFile(template);
        String templatePath = templateFile != null ? templateFile.getPresentableUrl() : template.toString();
        assertEquals("the user is told of the file which is gone", List.of(templatePath), failure.notPutBack());
        assertTrue(failure.reason("folder"), failure.reason("folder").contains(templatePath));
        assertSame("the language server stays", projectServer, servers.getServerDefinition(projectServer.getId()));
    }

    public void testTheExportOfALanguageServerOfTheProjectHasTheConfigurationsOfItsLastWrite() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel().toBuilder()
                .configuration("{\"changed\": true}")
                .initializationOptions("{\"changedOption\": true}")
                .build()));
        VirtualFile zip = myFixture.getTempDirFixture().createFile("export.zip");

        var result = LanguageServerTemplateManager.getInstance()
                .exportLsTemplatesWithResult(zip, List.of(projectServer));

        assertEquals(1, result.exportedCount());
        var files = filesOfTheExport(zip.contentsToByteArray());
        assertTrue("the export must have the configuration which the write gave the language server, " + files,
                String.valueOf(files.get(SETTINGS_FILE_NAME)).contains("\"changed\""));
        assertTrue(String.valueOf(files.get(INITIALIZATION_OPTIONS_FILE_NAME)).contains("\"changedOption\""));
    }

    public void testTheExportOfALanguageServerOfTheProjectKeepsTheMappingsWhichThisIdeCantResolve() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "unresolved");
        Files.createDirectories(folderPath);
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        // The language of a plugin which this IDE doesn't have
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Unresolved",
                  "programArgs": {
                    "default": "server"
                  },
                  "languageMappings": [
                    {"language": "NoSuchLanguage", "languageId": "x"}
                  ],
                  "fileTypeMappings": [
                    {"fileType": {"patterns": ["%s"]}}
                  ]
                }
                """.formatted(serverId, PATTERN));
        var model = new LanguageServerFolderReader().read(findFolder(template));
        assertEquals(1, model.unresolvedMappings().size());
        var projectServer = registerProjectServer(newProjectServer(getProject(), model, folderPath, newMockServer()));
        VirtualFile zip = myFixture.getTempDirFixture().createFile("export.zip");

        var result = LanguageServerTemplateManager.getInstance()
                .exportLsTemplatesWithResult(zip, List.of(projectServer));

        assertEquals(1, result.exportedCount());
        String exported = filesOfTheExport(zip.contentsToByteArray()).get(TEMPLATE_FILE_NAME);
        assertTrue("the mapping of a language which this IDE doesn't have must stay: " + exported,
                exported.contains("NoSuchLanguage"));
        assertTrue(exported, exported.contains(PATTERN));
    }

    public void testTheExportOfALanguageServerOfTheProjectHasTheCommandsOfItsFolderRatherThanThoseOfAnInstaller()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "shared");
        Files.createDirectories(folderPath);
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        // A command for each OS, over a socket
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Shared",
                  "programArgs": {
                    "default": "folder-server --port ${port}",
                    "windows": "folder-server.cmd --port ${port}"
                  },
                  "socket": {
                    "mode": "startAndConnect"
                  }
                }
                """.formatted(serverId));
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(findFolder(template)), folderPath, newMockServer()));
        // A command of an installer without the port, which runs over the standard input and output, which the folder
        // can't take: the language server uses it on this machine only
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-server --stdio", projectServer.getCommandLine());
        assertSame(UserDefinedTransport.STDIO, projectServer.getTransport());
        VirtualFile zip = myFixture.getTempDirFixture().createFile("export.zip");

        var result = LanguageServerTemplateManager.getInstance()
                .exportLsTemplatesWithResult(zip, List.of(projectServer));

        assertEquals(1, result.exportedCount());
        var exported = JsonParser.parseString(filesOfTheExport(zip.contentsToByteArray()).get(TEMPLATE_FILE_NAME))
                .getAsJsonObject();
        var programArgs = exported.getAsJsonObject("programArgs");
        assertEquals("the export must have the commands of the folder, which the team shares: " + exported,
                "folder-server --port ${port}", programArgs.get("default").getAsString());
        assertEquals("folder-server.cmd --port ${port}", programArgs.get("windows").getAsString());
        assertFalse(exported.toString(), exported.toString().contains("installed-server"));
        assertEquals("startAndConnect", exported.getAsJsonObject("socket").get("mode").getAsString());
    }

    public void testTheCommandOfAnInstallerIsWrittenForItsLanguageServerOnly() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var replacement = newProjectServer(getProject(), model(serverId, PATTERN), folder(getProject(), "replacement"),
                newMockServer());

        // Written later, on the event dispatch thread, which the test holds until the language server is replaced
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --stdio");
        servers.unregister(projectServer);
        projectServers.remove(projectServer);
        registerProjectServer(replacement);
        dispatchTheEventsQueuedSoFar();

        assertFalse("the folder of the language server which replaced it must not be written",
                Files.exists(replacement.getFolder()));
        assertEquals("project-server", replacement.getCommandLine());
        assertEquals("project-server", replacement.getModel().command());
    }

    public void testAnInstallerWhichRunsAgainWritesTheCommandWhichTheFolderCouldNotTake() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "installed");
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        // The command under default only, as a teammate on another OS shares it
        Files.createDirectories(folderPath);
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Installed",
                  "programArgs": {
                    "default": "server --stdio"
                  }
                }
                """.formatted(serverId));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        VirtualFile templateFile = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(templateFile);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(folder), folderPath, newMockServer()));
        String before = readString(template);
        var updater = new UICommandLineUpdater(projectServer, getProject());
        WriteAction.run(() -> templateFile.setWritable(false));
        try {
            updater.setCommandLine("installed-server --stdio");
            dispatchTheEventsQueuedSoFar();

            assertEquals("the read-only template.json must not change", before, readString(template));
            assertEquals("installed-server --stdio", projectServer.getCommandLine());
            assertEquals("server --stdio", projectServer.getModel().command());
        } finally {
            WriteAction.run(() -> templateFile.setWritable(true));
        }

        // The installer runs again, with the same command, once the folder can be written
        updater.setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();

        String text = readString(template);
        var programArgs = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("programArgs");
        assertTrue("the folder must get the command of the installer: " + text, programArgs.has(ServerTemplate.OS_KEY));
        assertEquals("installed-server --stdio", programArgs.get(ServerTemplate.OS_KEY).getAsString());
        assertEquals("the default of the other OSes stays", "server --stdio",
                programArgs.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertEquals("installed-server --stdio", projectServer.getModel().command());
    }

    public void testAWriteOfAFileWhichTheUserChangedInAnEditorAndDidNotSaveChangesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var model = projectServer.getModel();
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        String onDisk = readString(template.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(template);
        assertNotNull(document);
        try {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replaceFirst("\\{", "{\n  \"typed\": \"by the user\",")));
            String typed = document.getText();
            assertTrue(documents.isDocumentUnsaved(document));

            var result = servers.write(projectServer, model.toBuilder().command("project-server --changed").build());

            assertEquals(WriteResult.FAILED, result);
            assertEquals("what the user typed must stay, unsaved", typed, document.getText());
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals("the file must not change", onDisk, readString(template.toNioPath()));
            assertSame(model, projectServer.getModel());
            assertEquals("project-server", projectServer.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAnApplyOverAFileWhichTheUserChangedInAnEditorAndDidNotSaveSaysSo() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var model = projectServer.getModel();
        VirtualFile template = findFolder(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME))
                .findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        String onDisk = readString(template.toNioPath());
        var view = newView(projectServer);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(template);
        assertNotNull(document);
        try {
            // The user renames the language server in its template.json, which isn't saved, and edits its command in
            // its settings
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replace(projectServer.getDisplayName(), "Renamed in the editor")));
            String typed = document.getText();
            assertTrue(typed, typed.contains("Renamed in the editor"));
            view.setCommandLine("project-server --edited");
            var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

            // The Settings dialog stays open on OK, with its edits, and says why
            assertEquals(LanguageServerBundle.message("language.server.project.write.unsaved.apply",
                    template.getPresentableUrl()), messageOfFailed(view::apply));
            dispatchTheEventsQueuedSoFar();
            assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);

            assertEquals("the name which the user typed must stay, unsaved", typed, document.getText());
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals("the file must not change", onDisk, readString(template.toNioPath()));
            assertSame(model, projectServer.getModel());
            assertEquals("project-server --edited", view.getCommandLine());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAWriteOverAFileChangedOnDiskWhichTheVfsHasNotSeenChangesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var model = projectServer.getModel();
        Path template = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        // As a pull of the VCS outside of the IDE, which the VFS hasn't refreshed
        var external = JsonParser.parseString(readString(template)).getAsJsonObject();
        external.addProperty("changedOutsideOfTheIde", true);
        Files.writeString(template, external.toString());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        var result = servers.write(projectServer, model.toBuilder().command("project-server --changed").build());

        assertEquals(WriteResult.FAILED, result);
        assertEquals(List.of(changedSinceRead(projectServer.getFolder())), failures);
        assertEquals("the file must keep what changed outside of the IDE", external.toString(), readString(template));
        assertSame(model, projectServer.getModel());
    }

    public void testAWriteThroughTheDocumentOfAFileOfWindowsLineSeparatorsTakesTheRevisionOfTheDisk() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var model = model(UUID.randomUUID().toString(), PATTERN);
        // The folder as a teammate on Windows wrote it, before the language server is registered
        Path folderPath = folder(getProject(), "project-server");
        var written = LanguageServerFolderWriter.forProject(getProject())
                .write(model, new LanguageServerFolderContent(Map.of()));
        for (var file : written.files().entrySet()) {
            Path path = folderPath.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue().replace("\r\n", "\n").replace("\n", "\r\n"));
        }
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectServer = registerProjectServer(newProjectServer(getProject(), model, folderPath, newMockServer()));
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        try {
            assertNotNull(FileDocumentManager.getInstance().getDocument(template));

            // Through the document, whose text has no line separators of Windows
            assertWritten(projectServer, servers.write(projectServer,
                    model.toBuilder().command("project-server --changed").build()));

            assertTrue("the file keeps the line separators of Windows",
                    readString(template.toNioPath()).contains("\r\n"));
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAWriteWhichClearsTheBaseTakesTheRevisionOfTheDisk() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        assertWritten(projectServer, servers.write(projectServer,
                projectServer.getModel().toBuilder().templateBase(LanguageServerTemplateBase.of(source)).build()));
        assertTrue(Files.isDirectory(projectServer.getFolder().resolve(BASE_FOLDER)));

        assertWritten(projectServer, servers.write(projectServer,
                projectServer.getModel().toBuilder().templateBase(null).build()));

        assertFalse(Files.exists(projectServer.getFolder().resolve(BASE_FOLDER)));
    }

    public void testAWriteWhichWouldDeleteAFileOfTheBaseWithUnsavedChangesChangesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        assertWritten(projectServer, servers.write(projectServer,
                projectServer.getModel().toBuilder().templateBase(LanguageServerTemplateBase.of(source)).build()));
        var model = projectServer.getModel();
        VirtualFile baseTemplate = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                projectServer.getFolder().resolve(BASE_FOLDER).resolve(TEMPLATE_FILE_NAME));
        assertNotNull(baseTemplate);
        String onDisk = readString(baseTemplate.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(baseTemplate, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(baseTemplate);
        assertNotNull(document);
        try {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replaceFirst("\\{", "{\n  \"typed\": \"by the user\",")));
            String typed = document.getText();
            assertTrue(documents.isDocumentUnsaved(document));

            // Without the base, whose files the write would delete
            var result = servers.write(projectServer, model.toBuilder().templateBase(null).build());

            assertTrue("the file of the base must stay", baseTemplate.isValid());
            assertEquals(onDisk, readString(baseTemplate.toNioPath()));
            assertEquals("what the user typed must stay", typed, document.getText());
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals(WriteResult.FAILED, result);
            assertSame(model, projectServer.getModel());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(baseTemplate);
            if (baseTemplate.isValid()) {
                WriteAction.run(() -> documents.saveDocument(document));
            }
        }
    }

    public void testAWriteWhoseSaveIsVetoedChangesNothing() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        String onDisk = readString(template.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(template);
        assertNotNull(document);
        String textOfDocument = document.getText();
        long stampOfFile = template.getModificationStamp();
        var veto = Disposer.newDisposable("veto of " + TEMPLATE_FILE_NAME);
        try {
            FileDocumentSynchronizationVetoer.EP_NAME.getPoint().registerExtension(new FileDocumentSynchronizationVetoer() {
                @Override
                public boolean maySaveDocument(@NotNull Document saved, boolean isSaveExplicit) {
                    return saved != document;
                }
            }, veto);

            assertEquals(WriteResult.FAILED, servers.write(projectServer,
                    projectServer.getModel().toBuilder().command("project-server --changed").build()));

            assertEquals("the file must not be written beside its document", onDisk, readString(template.toNioPath()));
            assertEquals(textOfDocument, document.getText());
            assertEquals("project-server", projectServer.getModel().command());
            assertEquals("project-server", projectServer.getCommandLine());
            // Nor is the file written back, as the save which the veto refused didn't write it: a write under the
            // unsaved document would be a memory-disk conflict, which keeps the document from being saved, and asks
            // the user whether to reload it
            long stampAfterTheWrite = template.getModificationStamp();
            Disposer.dispose(veto);
            documents.saveDocument(document);
            assertFalse("the document must be saved once its save is no longer vetoed",
                    documents.isDocumentUnsaved(document));
            assertEquals("the file must not be written back", stampOfFile, stampAfterTheWrite);
        } finally {
            Disposer.dispose(veto);
            documents.saveDocument(document);
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAWriteOnceTheVetoOfASaveIsLiftedWritesWithoutTheDocumentBeingSavedFirst() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(projectServer.getFolder());
        assertNotNull(folder);
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        var document = documents.getDocument(template);
        assertNotNull(document);
        var veto = Disposer.newDisposable("veto of " + TEMPLATE_FILE_NAME);
        try {
            var vetoer = new FileDocumentSynchronizationVetoer() {
                @Override
                public boolean maySaveDocument(@NotNull Document saved, boolean isSaveExplicit) {
                    return saved != document;
                }
            };
            FileDocumentSynchronizationVetoer.EP_NAME.getPoint().registerExtension(vetoer, veto);
            var changed = projectServer.getModel().toBuilder().command("project-server --changed").build();
            assertEquals(WriteResult.FAILED, servers.write(projectServer, changed));

            // The document has the text of its file again, which the user didn't change: not unsaved changes, which
            // the next write would refuse
            assertFalse(documents.isDocumentUnsaved(document));
            Disposer.dispose(veto);
            assertWritten(projectServer, servers.write(projectServer, changed));
            assertEquals("project-server --changed", projectServer.getCommandLine());
        } finally {
            Disposer.dispose(veto);
            documents.saveDocument(document);
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAWriteThroughADocumentWhichItsSaveChangesFurtherTakesTheRevisionOfTheDisk() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var model = model(UUID.randomUUID().toString(), PATTERN);
        // template.json without a final newline, as a hand-written one, which the write keeps
        Path folderPath = folder(getProject(), "project-server");
        var written = LanguageServerFolderWriter.forProject(getProject())
                .write(model, new LanguageServerFolderContent(Map.of()));
        for (var file : written.files().entrySet()) {
            Path path = folderPath.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue().stripTrailing());
        }
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectServer = registerProjectServer(newProjectServer(getProject(), model, folderPath, newMockServer()));
        VirtualFile template = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        Document document = documents.getDocument(template);
        assertNotNull(document);
        var changedOnSave = new AtomicBoolean();
        // As the insert_final_newline of an .editorconfig, or the setting of the editor, which a save applies
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(FileDocumentManagerListener.TOPIC, new FileDocumentManagerListener() {
                    @Override
                    public void beforeDocumentSaving(@NotNull Document saved) {
                        if (saved == document && !saved.getText().endsWith("\n")) {
                            saved.insertString(saved.getTextLength(), "\n");
                            changedOnSave.set(true);
                        }
                    }
                });
        try {
            assertWritten(projectServer, servers.write(projectServer,
                    model.toBuilder().command("project-server --changed").build()));

            assertTrue("the save must have changed the text which the write saved", changedOnSave.get());
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
        }
    }

    public void testAModelOfAnotherLanguageServerChangesNoFile() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path template = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        String before = readString(template);
        var ofAnotherId = model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                .command("project-server --other")
                .build();

        assertThrows(IllegalArgumentException.class, () -> servers.write(projectServer, ofAnotherId));

        assertEquals("the folder must not change", before, readString(template));
        assertEquals("project-server", projectServer.getModel().command());
    }

    public void testAnApplyOfALanguageServerRemovedDuringItsWriteSaysSo() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // As while a dialog asks to check out a file of the folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            servers.unregister(projectServer);
                        }
                    }
                });

        // The Settings dialog stays open on OK, and says why
        assertThrows(ConfigurationException.class, LanguageServerBundle.message(
                "language.server.project.write.unregistered.apply", projectServer.getDisplayName()), view::apply);
        projectServers.remove(projectServer);
    }

    public void testAnApplyKeepsTheCommandOfAnInstallerWhichTheFolderCouldNotTake() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "installed");
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        // The command under default only, as a teammate on another OS shares it
        Files.createDirectories(folderPath);
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Installed",
                  "programArgs": {
                    "default": "server --stdio"
                  }
                }
                """.formatted(serverId));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        VirtualFile templateFile = folder.findChild(TEMPLATE_FILE_NAME);
        assertNotNull(templateFile);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(folder), folderPath, newMockServer()));
        var view = newView(projectServer);
        WriteAction.run(() -> templateFile.setWritable(false));
        try {
            new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --stdio");
            dispatchTheEventsQueuedSoFar();
        } finally {
            WriteAction.run(() -> templateFile.setWritable(true));
        }
        List<LanguageServerChangedEvent> projectEvents = new CopyOnWriteArrayList<>();
        ProjectLanguageServers.getInstance(getProject()).addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                projectEvents.add(event);
            }
        });

        // An edit of another field, once the folder can be written
        view.setConfigurationContent("{\"unrelated\": 1}");
        view.apply();

        assertEquals("the language server must keep the command of the installer", "installed-server --stdio",
                projectServer.getCommandLine());
        assertEquals("the page must show it", "installed-server --stdio", view.getCommandLine());
        assertFalse(view.isModified());
        assertEquals("a new page must show it too", "installed-server --stdio", newView(projectServer).getCommandLine());
        assertTrue("the language server must not restart", projectEvents.stream().noneMatch(event -> event.commandChanged));
        String text = readString(template);
        var programArgs = JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("programArgs");
        assertEquals("the folder must keep its command: " + text, "server --stdio",
                programArgs.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertFalse(text, programArgs.has(ServerTemplate.OS_KEY));
        assertEquals("server --stdio", projectServer.getModel().command());
        VirtualFile settings = folder.findChild(SETTINGS_FILE_NAME);
        assertNotNull("the edit must be written", settings);
        assertEquals(JsonParser.parseString("{\"unrelated\": 1}"), JsonParser.parseString(readString(settings.toNioPath())));
    }

    public void testTheCommandOfAnInstallerWhichNeedsAnotherTransportStaysOnThisMachine() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path template = writeSocketServerFolder(serverId);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(findFolder(template)), template.getParent(), newMockServer()));
        var transport = projectServer.getTransport();
        assertEquals(UserDefinedTransport.Mode.START_AND_CONNECT, transport.mode());
        String before = readString(template);
        String kept = LanguageServerBundle.message("language.server.project.installer.transport.kept",
                projectServer.getDisplayName(), template.getParent().getFileName().toString());
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (kept.equals(notification.getContent())) {
                    notifications.add(notification);
                }
            }
        });
        var updater = new UICommandLineUpdater(projectServer, getProject());

        // A command without the port, which runs over the standard input and output, twice, as when the installer runs
        // again
        updater.setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();
        updater.setCommandLine("installed-server --stdio");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the folder, whose transport all OSes share, must not change", before, readString(template));
        assertEquals(transport, projectServer.getModel().transport());
        assertEquals("server --port ${port}", projectServer.getModel().command());
        assertEquals("the language server must use the command of the installer on this machine",
                "installed-server --stdio", projectServer.getCommandLine());
        assertSame(UserDefinedTransport.STDIO, projectServer.getTransport());
        PlatformTestUtil.waitWithEventsDispatching("the user must be told", () -> !notifications.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        // Not a second time once the events queued since have run
        dispatchTheEventsQueuedSoFar();
        assertEquals("the user must be told once", 1, notifications.size());
    }

    public void testTheCommandOfAnInstallerWhoseFolderTookAnotherTransportSinceStaysOnThisMachine() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        Path template = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        String kept = LanguageServerBundle.message("language.server.project.installer.transport.kept",
                projectServer.getDisplayName(), projectServer.getFolder().getFileName().toString());
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        if (kept.equals(notification.getContent())) {
                            notifications.add(notification);
                        }
                    }
                });
        var installer = new UICommandLineUpdater(projectServer, getProject());
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // The installer sets a command for the transport which the folder has still, while an Apply writes another one,
        // as while a dialog asks to check out a file of the folder: the write of the command is queued
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && !"installed-server --stdio".equals(projectServer.getCommandLine())) {
                            installer.setCommandLine("installed-server --stdio");
                        }
                    }
                });

        var socket = new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4389);
        var result = servers.update(projectServer, new UpdateServerDefinitionRequest(getProject(), projectServer,
                "Project server", null, "project-server --port ${port}", null, Map.of(), true, mappings(PATTERN), "{}",
                null, null, socket, Map.of()), true);
        assertWritten(projectServer, result.write());
        // The language server kept the command and the transport which the installer set during the write: the update
        // changed neither, which the listeners aren't told of
        var event = result.event();
        assertFalse("the command which the installer set during the write isn't a change of the update",
                event != null && event.commandChanged);
        // Once the queued write of the command has run, which tells the user that it keeps it on this machine
        PlatformTestUtil.waitWithEventsDispatching("the user must be told", () -> !notifications.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        dispatchTheEventsQueuedSoFar();

        assertFalse("the folder must not take a command which needs another transport than its own",
                readString(template).contains("installed-server"));
        assertEquals(UserDefinedTransport.Mode.START_AND_CONNECT, projectServer.getModel().transport().mode());
        assertEquals("project-server --port ${port}", projectServer.getModel().command());
        assertEquals("the language server must use the command of the installer on this machine",
                "installed-server --stdio", projectServer.getCommandLine());
        assertSame(UserDefinedTransport.STDIO, projectServer.getTransport());
        assertEquals("the user must be told once", 1, notifications.size());
    }

    public void testTheCommandOfAnInstallerWithTheTransportOfTheFolderGoesUnderTheKeyOfThisOs() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path template = writeSocketServerFolder(serverId);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(findFolder(template)), template.getParent(), newMockServer()));
        var transport = projectServer.getTransport();

        // A command which takes the port, which keeps the socket
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server --port ${port}");
        dispatchTheEventsQueuedSoFar();

        String text = readString(template);
        var json = JsonParser.parseString(text).getAsJsonObject();
        var programArgs = json.getAsJsonObject("programArgs");
        assertEquals("the default of the other OSes stays: " + text, "server --port ${port}",
                programArgs.get(ServerTemplate.DEFAULT_KEY).getAsString());
        assertEquals(text, "installed-server --port ${port}", programArgs.get(ServerTemplate.OS_KEY).getAsString());
        assertEquals("the transport of the folder must stay: " + text, "startAndConnect",
                json.getAsJsonObject("socket").get("mode").getAsString());
        assertEquals(transport, projectServer.getModel().transport());
        assertEquals(transport, projectServer.getTransport());
        assertEquals("installed-server --port ${port}", projectServer.getCommandLine());
    }

    public void testAnApplyBeforeTheWriteOfTheCommandOfAnInstallerKeepsTheCommandOfTheApply() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var view = newView(projectServer);

        // The installer's command, whose write waits for the event dispatch thread, where the user applies another
        // command before it runs
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");
        assertEquals("installed-server", projectServer.getCommandLine());
        view.setCommandLine("project-server --applied");
        view.apply();
        dispatchTheEventsQueuedSoFar();

        assertEquals("the command of the apply must stay", "project-server --applied", projectServer.getCommandLine());
        assertEquals("project-server --applied", projectServer.getModel().command());
        Path template = projectServer.getFolder().resolve(TEMPLATE_FILE_NAME);
        assertEquals("project-server --applied", new LanguageServerFolderReader().read(findFolder(template)).command());
        assertFalse("the folder must not get the command of the installer",
                readString(template).contains("installed-server"));
    }

    public void testAnUpdateWhichLeftTheCommandAsItWasKeepsTheCommandWhichAnInstallerSetSince() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        // The page of a user who renames the language server takes its values under its lock, with its command
        var request = new UpdateServerDefinitionRequest(getProject(), projectServer, "Renamed", null, "project-server",
                null, Map.of(), true, mappings(PATTERN), "{}", null, null, UserDefinedTransport.STDIO, Map.of());
        Map<String, String> inputValues;
        boolean keepsCommandLine;
        synchronized (projectServer) {
            inputValues = projectServer.getInputValues();
            keepsCommandLine = ProjectLanguageServers.keepsCommandLine(projectServer, request);
        }
        var folderBaseline = projectServer.getRevision();
        // The installer sets its command once the page left the lock, before the update writes the folder
        new UICommandLineUpdater(projectServer, getProject()).setCommandLine("installed-server");

        var result = servers.updateFromPage(projectServer, request, inputValues, keepsCommandLine, folderBaseline);
        dispatchTheEventsQueuedSoFar();

        assertWritten(projectServer, result.write());
        assertEquals("Renamed", projectServer.getDisplayName());
        assertEquals("the command of the installer must stay", "installed-server", projectServer.getCommandLine());
        assertEquals("installed-server", projectServer.getModel().command());
        assertTrue(readString(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME)).contains("installed-server"));
    }

    public void testAnInstallerWhichSetsAnotherCommandDuringTheWriteOfItsCommandGetsTheLastOneWritten()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var installer = new UICommandLineUpdater(projectServer, getProject());
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // As while a dialog asks to check out a file of the folder, which lets the installer, which runs again, set
        // its command
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && "installed-server --first".equals(projectServer.getCommandLine())) {
                            installer.setCommandLine("installed-server --second");
                        }
                    }
                });

        installer.setCommandLine("installed-server --first");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the last command of the installer must stay", "installed-server --second",
                projectServer.getCommandLine());
        assertEquals("installed-server --second", projectServer.getModel().command());
        assertTrue(readString(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME))
                .contains("installed-server --second"));
    }

    public void testAnInstallerWhichSetsAnotherCommandAsTheWriteOfItsCommandBeginsGetsTheLastOneWritten() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        var installer = new UICommandLineUpdater(projectServer, getProject());
        installer.setCommandLine("installed-server --first");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-server --first", projectServer.getModel().command());

        // The write of the command of the installer, as the installer queues it. Its change runs once the write found
        // that the language server still uses that command, and before the write begins: there, the installer, which
        // runs again, sets another command, as it could from its thread at that moment
        servers.writeLater(projectServer, model -> {
            installer.setCommandLine("installed-server --second");
            return model.toBuilder().command("installed-server --first").build();
        }, new CommandLineAndTransport("installed-server --first", UserDefinedTransport.STDIO));
        dispatchTheEventsQueuedSoFar();

        assertEquals("the last command of the installer must stay", "installed-server --second",
                projectServer.getCommandLine());
        assertEquals("installed-server --second", projectServer.getModel().command());
        assertTrue(readString(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME))
                .contains("installed-server --second"));
    }

    public void testAnInstallerWhichSetsACommandOfAnotherTransportAsTheWriteOfItsCommandRunsKeepsItOnThisMachine()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path template = writeSocketServerFolder(serverId);
        VirtualFile folder = findFolder(template);
        var projectServer = registerProjectServer(newProjectServer(getProject(),
                new LanguageServerFolderReader().read(folder), template.getParent(), newMockServer()));
        var transport = projectServer.getTransport();
        var before = LanguageServerFolderContent.read(folder);
        var installer = new UICommandLineUpdater(projectServer, getProject());
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // As while a dialog asks to check out a file of the folder, which lets the installer, which runs again, set a
        // command without the port, over the standard input and output, which the folder, over a socket, can't take
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && "installed-server --port ${port}".equals(projectServer.getCommandLine())) {
                            installer.setCommandLine("installed-server --stdio");
                        }
                    }
                });

        installer.setCommandLine("installed-server --port ${port}");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the folder must not take a command which the language server no longer uses", before,
                LanguageServerFolderContent.read(folder));
        assertEquals("server --port ${port}", projectServer.getModel().command());
        assertEquals(transport, projectServer.getModel().transport());
        assertEquals("the language server must use the last command of the installer on this machine",
                "installed-server --stdio", projectServer.getCommandLine());
        assertSame(UserDefinedTransport.STDIO, projectServer.getTransport());
    }

    public void testAFileSavedDuringTheWriteOfItsFolderKeepsItsChange() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = registerProjectServer(UUID.randomUUID().toString());
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile template = findFolder(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME))
                .findChild(TEMPLATE_FILE_NAME);
        assertNotNull(template);
        var saved = JsonParser.parseString(readString(template.toNioPath())).getAsJsonObject();
        saved.addProperty("savedDuringTheWrite", true);
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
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

        var result = servers.write(projectServer,
                projectServer.getModel().toBuilder().command("project-server --changed").build());

        assertTrue("the change saved during the write must stay",
                readString(template.toNioPath()).contains("savedDuringTheWrite"));
        assertEquals(WriteResult.FAILED, result);
        assertEquals(List.of(changedSinceRead(projectServer.getFolder())), failures);
        assertEquals("project-server", projectServer.getModel().command());
        assertEquals("project-server", projectServer.getCommandLine());
    }

    public void testAnApplyOfALanguageServerRemovedSinceItsPageWasOpenedSavesNothing() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var view = newView(projectServer);
        servers.unregister(projectServer);
        projectServers.remove(projectServer);
        view.setCommandLine("project-server --edited");
        view.setServerTrace(ServerTrace.verbose);
        view.setEnabledInThisProject(false);

        assertThrows(ConfigurationException.class, LanguageServerBundle.message(
                "language.server.project.unregistered.apply", projectServer.getDisplayName()), view::apply);

        assertFalse("the folder must not be written", Files.exists(projectServer.getFolder()));
        assertNull("the settings of the project must not be saved",
                ProjectLanguageServerSettings.getInstance(getProject()).getLanguageServerSettings(serverId));
        assertNull("nor its enablement", LanguageServerEnablement.getDisabledScope(projectServer, getProject()));
        assertEquals("project-server", projectServer.getCommandLine());
    }

    public void testAnApplyOfALanguageServerReplacedDuringItsWriteLeavesTheNewOneSwitchedOn() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var replacement = newProjectServer(getProject(), model(serverId, PATTERN), folder(getProject(), "replacement"),
                newMockServer());
        replaceDuringItsWrite(projectServer, replacement);
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        view.setEnabledInThisProject(false);

        assertThrows(ConfigurationException.class, LanguageServerBundle.message(
                "language.server.project.write.unregistered.apply", projectServer.getDisplayName()), view::apply);

        assertSame(replacement, servers.getServerDefinition(serverId));
        assertNull("the page must not switch off the language server which replaced its own",
                LanguageServerEnablement.getDisabledScope(replacement, getProject()));
        projectServers.remove(projectServer);
    }

    public void testAnApplyOfALanguageServerReplacedDuringItsWriteLeavesTheFolderOfTheOneWhichReplacedIt()
            throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        VirtualFile folder = findFolder(projectServer.getFolder().resolve(TEMPLATE_FILE_NAME));
        var before = LanguageServerFolderContent.read(folder);
        // Of the same folder, as when the folder is read again
        var replacement = newProjectServer(getProject(), projectServer.getModel(), projectServer.getFolder(),
                newMockServer());
        replaceDuringItsWrite(projectServer, replacement);
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");

        assertThrows(ConfigurationException.class, LanguageServerBundle.message(
                "language.server.project.write.unregistered.apply", projectServer.getDisplayName()), view::apply);

        assertSame(replacement, servers.getServerDefinition(serverId));
        assertEquals("the folder of the language server which replaced it must not change", before,
                LanguageServerFolderContent.read(folder));
        assertEquals("project-server", replacement.getModel().command());
        projectServers.remove(projectServer);
    }

    public void testAFailedApplyOfALanguageServerReplacedDuringItsWriteLeavesTheNewOneSwitchedOn() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        assertWritten(projectServer, servers.write(projectServer, projectServer.getModel()));
        var replacement = newProjectServer(getProject(), model(serverId, PATTERN), folder(getProject(), "replacement"),
                newMockServer());
        replaceWhileItsCheckoutFails(projectServer, replacement);
        var view = newView(projectServer);
        view.setCommandLine("project-server --edited");
        view.setEnabledInThisProject(false);

        assertThrows(ConfigurationException.class, LanguageServerBundle.message(
                "language.server.project.write.failed.apply", projectServer.getFolder(),
                projectServer.getDisplayName(), "Not checked out"), view::apply);

        assertSame(replacement, servers.getServerDefinition(serverId));
        assertNull("the page must not switch off the language server which replaced its own",
                LanguageServerEnablement.getDisabledScope(replacement, getProject()));
        projectServers.remove(projectServer);
    }

    public void testAnInputWhichAnInstallerSetsDuringAnApplyKeepsTheValueOfTheInstaller() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                .inputs(List.of(new UserDefinedInput("tool", "Tool", false, false),
                        new UserDefinedInput("extra", "Extra", false, false)))
                .build(), folder(getProject(), "inputs"), newMockServer()));
        var installer = new UICommandLineUpdater(projectServer, getProject());
        installer.setInput("tool", "/stored/tool");
        installer.setInput("extra", "stored-extra");
        var view = newView(projectServer);
        var inputs = UIUtil.findComponentOfType(view.getComponent(), InputsTablePanel.class);
        assertNotNull(inputs);
        assertTrue(inputs.setValue("tool", "/page/tool"));
        assertTrue(inputs.setValue("extra", "page-extra"));
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // The installer sets the tool once the page took its values, while a dialog asks to check out a file of the folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            installer.setInput("tool", "/installed/tool");
                        }
                    }
                });

        view.apply();

        var expected = Map.of("tool", "/installed/tool", "extra", "page-extra");
        assertEquals("the value of the installer must win over the one of the page, which it set later", expected,
                projectServer.getInputValues());
        assertEquals(expected, UserDefinedLanguageServerStore.of(projectServer).localValues().getInputValues(serverId));
    }

    public void testAnInputWhichAnInstallerSetsDuringAnUpdateIsntAChangeOfTheUpdate() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                .inputs(List.of(new UserDefinedInput("tool", "Tool", false, false)))
                .build(), folder(getProject(), "inputs-event"), newMockServer()));
        var installer = new UICommandLineUpdater(projectServer, getProject());
        installer.setInput("tool", "/stored/tool");
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // The installer sets the tool while a dialog asks to check out a file of the folder, during an update which
        // leaves it as it was
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            installer.setInput("tool", "/installed/tool");
                        }
                    }
                });

        var result = ProjectLanguageServers.getInstance(getProject()).update(projectServer,
                new UpdateServerDefinitionRequest(getProject(), projectServer, "Renamed", null,
                        projectServer.getCommandLine(), null, Map.of(), true, mappings(PATTERN), "{}", null, null,
                        projectServer.getTransport(), Map.of("tool", "/stored/tool")), true);

        assertWritten(projectServer, result.write());
        assertEquals(Map.of("tool", "/installed/tool"), projectServer.getInputValues());
        var event = result.event();
        assertNotNull(event);
        assertTrue(event.nameChanged);
        assertFalse("the value which the installer set during the write isn't a change of the update",
                event.commandChanged);
    }

    public void testAnInputWhichAnInstallerSetsDuringAFailedApplyKeepsTheValueOfTheInstallerOnTheNextApply()
            throws Exception {
        String serverId = UUID.randomUUID().toString();
        var source = new LanguageServerTemplate();
        source.setId("template");
        source.setName("Template");
        // A file where the directory of the base would go, which the check of the folder doesn't look into: the write
        // fails once its command started
        Path folderPath = folder(getProject(), "inputs");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(BASE_FOLDER), "not a directory");
        var projectServer = registerProjectServer(newProjectServer(getProject(), model(serverId, PATTERN).toBuilder()
                .inputs(List.of(new UserDefinedInput("tool", "Tool", false, false),
                        new UserDefinedInput("extra", "Extra", false, false)))
                .templateBase(LanguageServerTemplateBase.of(source))
                .build(), folderPath, newMockServer()));
        var installer = new UICommandLineUpdater(projectServer, getProject());
        installer.setInput("tool", "/stored/tool");
        installer.setInput("extra", "stored-extra");
        var view = newView(projectServer);
        var inputs = UIUtil.findComponentOfType(view.getComponent(), InputsTablePanel.class);
        assertNotNull(inputs);
        // The page edits the other input only
        assertTrue(inputs.setValue("extra", "page-extra"));
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        // The installer sets the tool once the page took its values, while a dialog asks to check out a file of the
        // folder
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && !"/installed/tool".equals(projectServer.getInputValues().get("tool"))) {
                            installer.setInput("tool", "/installed/tool");
                        }
                    }
                });

        // Not a file which can't be written, but a write which fails: the dialog says its cause
        assertThrows(ConfigurationException.class, LanguageServerBundle.message(
                "language.server.project.write.error.apply", folderPath, ""), view::apply);

        assertEquals("the page must take the value of the installer for the input which it didn't edit",
                Map.of("tool", "/installed/tool", "extra", "page-extra"), view.getInputValues());
        // The folder can take the next Apply
        VirtualFile base = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath.resolve(BASE_FOLDER));
        assertNotNull(base);
        WriteAction.run(() -> base.delete(this));

        view.apply();

        var expected = Map.of("tool", "/installed/tool", "extra", "page-extra");
        assertEquals("the next Apply must keep the value of the installer, which the page didn't edit", expected,
                projectServer.getInputValues());
        assertEquals(expected, UserDefinedLanguageServerStore.of(projectServer).localValues().getInputValues(serverId));
    }

    /**
     * Replaces the given language server with the other given one once the write of its folder started, as while a
     * dialog asks to check out a file of the folder.
     */
    private void replaceDuringItsWrite(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                       @NotNull ProjectUserDefinedLanguageServerDefinition replacement) {
        String commandName = LanguageServerBundle.message("language.server.project.write.command",
                projectServer.getDisplayName());
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())
                                && ProjectLanguageServers.getInstance(getProject()).getServerDefinition(projectServer.getId()) == projectServer) {
                            ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
                            registerProjectServer(replacement);
                        }
                    }
                });
    }

    /**
     * Replaces the given language server with the other given one while a dialog asks to check out a file of its
     * folder, whose check out then fails, as when the user cancels it: the write fails, rather than finding the language
     * server replaced as its command runs.
     */
    private void replaceWhileItsCheckoutFails(@NotNull ProjectUserDefinedLanguageServerDefinition projectServer,
                                              @NotNull ProjectUserDefinedLanguageServerDefinition replacement) {
        ServiceContainerUtil.replaceService(getProject(), ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                var servers = ProjectLanguageServers.getInstance(getProject());
                if (servers.getServerDefinition(projectServer.getId()) == projectServer) {
                    servers.unregister(projectServer);
                    registerProjectServer(replacement);
                }
                VirtualFile[] notCheckedOut = files.toArray(VirtualFile.EMPTY_ARRAY);
                return new OperationStatus() {
                    @Override
                    public VirtualFile @NotNull [] getReadonlyFiles() {
                        return notCheckedOut;
                    }

                    @Override
                    public boolean hasReadonlyFiles() {
                        return true;
                    }

                    @Override
                    public @NotNull String getReadonlyFilesMessage() {
                        return "Not checked out";
                    }
                };
            }
        }, getTestRootDisposable());
    }

    /**
     * Writes the folder of a language server which LSP4IJ starts and connects to over a socket, whose command takes the
     * port, under default only, as a teammate on another OS shares it.
     *
     * @return its template.json.
     */
    private @NotNull Path writeSocketServerFolder(@NotNull String serverId) throws IOException {
        Path folderPath = folder(getProject(), "socket");
        Path template = folderPath.resolve(TEMPLATE_FILE_NAME);
        Files.createDirectories(folderPath);
        Files.writeString(template, """
                {
                  "id": "%s",
                  "name": "Socket",
                  "programArgs": {
                    "default": "server --port ${port}"
                  },
                  "socket": {
                    "mode": "startAndConnect"
                  }
                }
                """.formatted(serverId));
        return template;
    }

    private static @NotNull VirtualFile findFolder(@NotNull Path file) {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file.getParent());
        assertNotNull(folder);
        return folder;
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

    /**
     * Returns the files of the one language server of the given export, by their names in its folder.
     */
    private static @NotNull Map<String, String> filesOfTheExport(byte @NotNull [] zip) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        try (var entries = new ZipInputStream(new ByteArrayInputStream(zip))) {
            for (var entry = entries.getNextEntry(); entry != null; entry = entries.getNextEntry()) {
                String name = entry.getName();
                files.put(name.substring(name.indexOf('/') + 1),
                        new String(entries.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return files;
    }

    private static @NotNull List<String> childNames(@NotNull VirtualFile folder) {
        return Arrays.stream(folder.getChildren()).map(VirtualFile::getName).sorted().toList();
    }

    private static @NotNull String readString(@NotNull Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
