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
import com.intellij.openapi.command.CommandEvent;
import com.intellij.openapi.command.CommandListener;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.ReadOnlyModificationException;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.ReadonlyStatusHandler;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.DebugAdapterServerConfigurable;
import com.redhat.devtools.lsp4ij.dap.settings.ui.DebugAdapterServerView;
import com.redhat.devtools.lsp4ij.dap.settings.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters.WriteResult;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.logging.Level;

import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.changedSinceRead;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.keepFromBeingPutBack;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.messageOfFailed;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.messageOfFailedBeforeItsRefresh;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordFailureNotifications;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordLogs;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordNotifications;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;

/**
 * A write of the folder of a debug adapter which a project shares (#2588) which fails says why, in its own words: on
 * Apply in the dialog of the settings page, which no notification repeats, and in a notification otherwise. It puts
 * back what it changed, or names the files which it couldn't.
 */
public class ProjectDebugAdapterWriteFailureTest extends ProjectDebugAdaptersTestCase {

    private static final String TEMPLATE = "template.json";
    private static final String LAUNCH_FILE = "launch.json";
    // A debug configuration whose id is the name of its file, which no model of these tests has
    private static final String ATTACH = "attach.json";
    private static final String ATTACH_TEXT = "{\"name\": \"Attach\", \"request\": \"attach\"}";

    public void testAnApplyWhoseCheckoutIsRefusedSaysToMakeTheFilesWritableWithWhatTheVcsSaid() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        refuseCheckouts();
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(DAPBundle.message("dap.project.write.failed.apply", projectAdapter.getFolder(),
                projectAdapter.getDisplayName(), "Not checked out"), messageOfFailed(view::apply));

        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
        assertEquals("project-adapter", projectAdapter.getCommandLine());
    }

    public void testAnApplyOverAFolderChangedOnDiskSaysToApplyAgainWhichThenWritesIt() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile templateFile = folderOf(projectAdapter).findChild(TEMPLATE);
        assertNotNull(templateFile);
        Path template = templateFile.toNioPath();
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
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

        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertEquals("the file must keep what changed outside of the IDE", external.toString(),
                Files.readString(template));
        assertEquals("project-adapter", projectAdapter.getCommandLine());
        // Once the VFS has seen the change, which the write asked it to refresh, the next Apply writes the edits of the
        // page, and keeps the change, which LSP4IJ doesn't know
        PlatformTestUtil.waitWithEventsDispatching("the VFS must see the change", refreshed::get,
                IN_MEMORY_TIMEOUT_SECONDS);
        view.apply();
        var written = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        assertTrue(written.toString(), written.has("changedOutsideOfTheIde"));
        assertEquals("project-adapter --edited", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
        assertEquals("project-adapter --edited", projectAdapter.getCommandLine());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAnApplyOfAPageLoadedBeforeADebugConfigurationWasAddedKeepsItUntilTheNextApply() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var name = new AtomicReference<>("Renamed once");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        VirtualFile folder = folderOf(projectAdapter);
        // Each Apply writes against the folder as the one before wrote it
        view.apply();
        name.set("Renamed twice");
        view.apply();
        assertEquals("Renamed twice", new DebugAdapterFolderReader().read(folder).name());
        // Added once the page was loaded, as by a pull of the VCS, which the VFS has seen
        String attach = "{\"name\": \"Attach\", \"request\": \"attach\"}";
        WriteAction.run(() -> folder.createChildData(this, "attach.json")
                .setBinaryContent(attach.getBytes(StandardCharsets.UTF_8)));
        Path attachPath = projectAdapter.getFolder().resolve("attach.json");
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Only the name changes, but the page has the debug configurations which the folder had
        name.set("Renamed");
        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertEquals("the debug configuration which the page doesn't show must stay", attach,
                Files.readString(attachPath));
        assertEquals("Renamed twice", projectAdapter.getDisplayName());
        // The user, who was told, applies the page over the change
        view.apply();
        assertFalse("the page, which has no such debug configuration, deletes it", Files.exists(attachPath));
        assertEquals("Renamed", new DebugAdapterFolderReader().read(folder).name());
        assertEquals("Renamed", projectAdapter.getDisplayName());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAnApplyOfAPageLoadedBeforeItsFolderWasDeletedSaysItWasDeleted() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        // Deleted once the page was loaded, as by a pull of the VCS
        VirtualFile folder = folderOf(projectAdapter);
        WriteAction.run(() -> folder.delete(this));

        assertEquals(DAPBundle.message("dap.project.write.deleted.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertFalse("the folder isn't written again from what the page was loaded with",
                Files.exists(projectAdapter.getFolder()));
        // The user, who was told, applies the page again, which writes the folder again
        view.apply();
        assertEquals("project-adapter --edited",
                new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
    }

    public void testAnApplyOfAPageOpenedAfterADebugConfigurationWasSavedToTheFolderKeepsIt() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        // Saved once the model of the debug adapter was made, as by a pull of the VCS, which the VFS has seen, before
        // the page is opened: the page shows the model, which doesn't have it
        VirtualFile folder = folderOf(projectAdapter);
        WriteAction.run(() -> folder.createChildData(this, ATTACH)
                .setBinaryContent(ATTACH_TEXT.getBytes(StandardCharsets.UTF_8)));
        var name = new AtomicReference<>("Renamed");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();

        // Only the name changes, but the page has the debug configurations of the model
        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertEquals("the debug configuration which the page doesn't show must stay", ATTACH_TEXT,
                Files.readString(projectAdapter.getFolder().resolve(ATTACH)));
        assertEquals("Project adapter", projectAdapter.getDisplayName());
    }

    public void testAnApplyAgainAfterAChangeOfTheFolderWritesOverThatChangeAndNoOther() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        VirtualFile folder = folderOf(projectAdapter);
        WriteAction.run(() -> folder.createChildData(this, ATTACH)
                .setBinaryContent(ATTACH_TEXT.getBytes(StandardCharsets.UTF_8)));
        Path attach = projectAdapter.getFolder().resolve(ATTACH);
        String changed = DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder());
        assertEquals(changed, messageOfFailed(view::apply));
        // Changed again before the user applies the page over the change which the user was told of
        String edited = "{\"name\": \"Attach\", \"request\": \"attach\", \"port\": 5005}";
        VirtualFile attachFile = folder.findChild(ATTACH);
        assertNotNull(attachFile);
        WriteAction.run(() -> attachFile.setBinaryContent(edited.getBytes(StandardCharsets.UTF_8)));

        assertEquals("a change which the user wasn't told of stops the Apply too", changed,
                messageOfFailed(view::apply));

        assertEquals(edited, Files.readString(attach));
        assertEquals("project-adapter", projectAdapter.getCommandLine());
        // Told of this one too, the user applies the page over it
        view.apply();
        assertFalse("the page, which has no such debug configuration, deletes it", Files.exists(attach));
        assertEquals("project-adapter --edited", new DebugAdapterFolderReader().read(folder).command());
        assertEquals("project-adapter --edited", projectAdapter.getCommandLine());
    }

    public void testAnApplyAgainAfterTheFolderWasDeletedDoesntWriteOverAFolderCreatedSince() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        VirtualFile parent = folderOf(projectAdapter).getParent();
        WriteAction.run(() -> folderOf(projectAdapter).delete(this));
        assertEquals(DAPBundle.message("dap.project.write.deleted.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));
        // Created again before the user applies the page over the deletion, as by a pull of the VCS of the folder of a
        // teammate
        WriteAction.run(() -> parent.createChildDirectory(this, projectAdapter.getFolder().getFileName().toString())
                .createChildData(this, ATTACH).setBinaryContent(ATTACH_TEXT.getBytes(StandardCharsets.UTF_8)));
        Path attach = projectAdapter.getFolder().resolve(ATTACH);

        assertEquals("the folder which the user wasn't told of stops the Apply",
                DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertEquals(ATTACH_TEXT, Files.readString(attach));
        assertNull(folderOf(projectAdapter).findChild(TEMPLATE));
        // Told of it, the user applies the page over it
        view.apply();
        assertFalse(Files.exists(attach));
        assertEquals("project-adapter --edited",
                new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
    }

    public void testAnApplyAfterOneWhichWroteTheFolderWritesAgainstWhatItWroteRatherThanAChangeMadeSince()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        VirtualFile folder = folderOf(projectAdapter);
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        var added = new AtomicBoolean();
        // As by a pull of the VCS as soon as the Apply wrote the folder, before the page takes what it wrote
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandFinished(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && added.compareAndSet(false, true)) {
                            try {
                                WriteAction.run(() -> folder.createChildData(this, ATTACH)
                                        .setBinaryContent(ATTACH_TEXT.getBytes(StandardCharsets.UTF_8)));
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        view.apply();
        assertTrue(added.get());
        assertEquals("project-adapter --edited", projectAdapter.getCommandLine());
        view.setCommandLine("project-adapter --edited twice");

        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertEquals("the debug configuration which the page doesn't show must stay", ATTACH_TEXT,
                Files.readString(projectAdapter.getFolder().resolve(ATTACH)));
        assertEquals("project-adapter --edited", projectAdapter.getCommandLine());
    }

    public void testADeferredWriteOverADebugConfigurationAddedToTheFolderKeepsItAndSaysSo() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var model = projectAdapter.getModel();
        // As by a pull of the VCS, which the VFS has seen: the model of the debug adapter doesn't have it
        VirtualFile folder = folderOf(projectAdapter);
        WriteAction.run(() -> folder.createChildData(this, ATTACH)
                .setBinaryContent(ATTACH_TEXT.getBytes(StandardCharsets.UTF_8)));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // As when the user ignores a new version of the template of the debug adapter
        adapters.getStore().setIgnoredTemplateVersion(projectAdapter.getId(), "2.0.0");
        dispatchTheEventsQueuedSoFar();

        assertEquals("the debug configuration which the model doesn't have must stay", ATTACH_TEXT,
                Files.readString(projectAdapter.getFolder().resolve(ATTACH)));
        assertSame(model, projectAdapter.getModel());
        assertEquals(List.of(changedSinceRead(projectAdapter.getFolder())), failures);
    }

    public void testTheCommandOfAnInstallerOverADebugConfigurationAddedToTheFolderIsUsedOnThisMachineOnly()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        // As by a pull of the VCS, which the VFS has seen: the model of the debug adapter doesn't have it
        VirtualFile folder = folderOf(projectAdapter);
        WriteAction.run(() -> folder.createChildData(this, ATTACH)
                .setBinaryContent(ATTACH_TEXT.getBytes(StandardCharsets.UTF_8)));
        var errors = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.ERROR);

        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();

        assertEquals(List.of(LanguageServerBundle.message("language.server.project.installer.write.changed",
                projectAdapter.getDisplayName(), projectAdapter.getFolder()) + " "
                + LanguageServerBundle.message("language.server.project.installer.write.next",
                projectAdapter.getDisplayName())), errors);
        assertEquals("the debug adapter uses the command of the installer on this machine", "installed-adapter",
                projectAdapter.getCommandLine());
        assertEquals("the debug configuration which the model doesn't have must stay", ATTACH_TEXT,
                Files.readString(projectAdapter.getFolder().resolve(ATTACH)));
        assertEquals("project-adapter", new DebugAdapterFolderReader().read(folder).command());
    }

    public void testAnApplyWhichWouldCreateADebugConfigurationBesideAFileOfItsNameInAnotherCaseSaysSo()
            throws Exception {
        // The folder of a teammate whose launch configuration LSP4IJ doesn't read, as it isn't named launch.json, where
        // the file system may ignore the case
        Path folderPath = folder(getProject(), "project-adapter");
        Files.createDirectories(folderPath);
        String teammates = "{\"name\": \"Teammate's\", \"request\": \"launch\"}";
        Files.writeString(folderPath.resolve("Launch.json"), teammates);
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath));
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var name = new AtomicReference<>("Renamed");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();

        String message = messageOfFailed(view::apply);

        assertTrue(message, message.contains("Rename or delete Launch.json in " + folderPath));
        assertTrue(message, message.contains("it is the same file as launch.json, which LSP4IJ writes"));
        assertEquals("the file of the teammate must keep its content", teammates,
                Files.readString(folderPath.resolve("Launch.json")));
        try (var children = Files.list(folderPath)) {
            assertEquals("nothing is written", List.of("Launch.json"),
                    children.map(child -> child.getFileName().toString()).toList());
        }
        assertEquals("Project adapter", projectAdapter.getDisplayName());
    }

    public void testAWriteOfADebugConfigurationWhoseFileAPullAddedInAnotherCaseSaysTheFolderChanged()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        // A pull adds the debug configuration Remote of a teammate, which the model, read before, doesn't have
        Path teammates = projectAdapter.getFolder().resolve("launch.Remote.json");
        String teammatesText = "{\"request\": \"launch\", \"program\": \"remote\"}";
        Files.writeString(teammates, teammatesText);
        assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(teammates));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // The debug configuration remote, whose file, launch.remote.json, differs from that of the teammate only by
        // case
        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, projectAdapter.getModel().toBuilder()
                .launchConfigurations(List.of(new LaunchConfiguration("remote", "remote", "{}", DebugMode.LAUNCH)))
                .build()));

        // A change of the folder, which an Apply again writes over, rather than a file which the user renames
        dispatchTheEventsQueuedSoFar();
        assertEquals(List.of(changedSinceRead(projectAdapter.getFolder())), failures);
        assertEquals(teammatesText, Files.readString(teammates));
    }

    public void testAnApplyOfAFolderWhichCantBeReadOnceItChangedSaysWhyRatherThanThatItWasDeleted() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        Path folderPath = projectAdapter.getFolder();
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        // The dialog which asks to check out a file lets other events run, as a tool which puts a file where the folder
        // was, which the write can't read as a folder
        ServiceContainerUtil.replaceService(getProject(), ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                if (folder.isValid()) {
                    try {
                        WriteAction.run(() -> folder.delete(this));
                        Files.writeString(folderPath, "not a folder");
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                return checkedOut();
            }
        }, getTestRootDisposable());
        try {
            String message = messageOfFailed(view::apply);

            assertFalse("the folder wasn't deleted: " + message, message.equals(
                    DAPBundle.message("dap.project.write.deleted.apply", folderPath)));
            assertTrue(message, message.contains("couldn't be read again: NotDirectoryException"));
            assertEquals("not a folder", Files.readString(folderPath));
            assertEquals("project-adapter", projectAdapter.getCommandLine());
        } finally {
            Files.deleteIfExists(folderPath);
        }
    }

    public void testAnApplyAgainBeforeTheIdeHasSeenTheChangeOnDiskSaysSoRatherThanThatTheFolderChangedAgain()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile templateFile = folderOf(projectAdapter).findChild(TEMPLATE);
        assertNotNull(templateFile);
        Path template = templateFile.toNioPath();
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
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
        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailedBeforeItsRefresh(view::apply));

        // Applied again at once, before the VFS has seen the change, which the write asked it to refresh: the folder
        // on disk is the one which the user was told of
        assertFalse(refreshed.get());
        String message = messageOfFailed(view::apply);

        assertEquals(DAPBundle.message("dap.project.write.refreshing.apply", projectAdapter.getFolder(), TEMPLATE),
                message);
        assertEquals(external.toString(), Files.readString(template));
        PlatformTestUtil.waitWithEventsDispatching("the VFS must see the change", refreshed::get,
                IN_MEMORY_TIMEOUT_SECONDS);
        view.apply();
        assertEquals("project-adapter --edited",
                new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
    }

    public void testAnApplyAfterAnInstallerWroteItsCommandWhichThePageShowsWritesThePage() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var name = new AtomicReference<>("Project adapter");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        // As an installer which runs from the Installer tab of the page, which writes its command to the folder, and
        // which the Command field shows then, as DebugAdapterServerConfigurable.resetCommandLine sets it
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();
        assertEquals("installed-adapter", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
        view.setCommandLine(projectAdapter.getCommandLine());

        // A write of LSP4IJ, not a change of the folder which the page doesn't show
        name.set("Renamed");
        view.apply();

        var written = new DebugAdapterFolderReader().read(folderOf(projectAdapter));
        assertEquals("Renamed", written.name());
        assertEquals("installed-adapter", written.command());
        assertEquals("Renamed", projectAdapter.getDisplayName());
        ProjectServerTestSupport.assertRevisionOnDisk(projectAdapter.getRevision(), projectAdapter.getFolder(),
                FolderRevision.Format.DEBUG_ADAPTER);
    }

    public void testAnApplyAfterTheFirstWriteOfAnInstallerKeepsTheDebugConfigurationWhichARunConfigurationSelects()
            throws Exception {
        // A debug adapter whose folder isn't written yet, whose debug configuration has an id which isn't the name of
        // a file, which a run configuration selects
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        var name = new AtomicReference<>("Project adapter");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        // The first write of the folder, by an installer which runs from the Installer tab, which names the file of the
        // debug configuration, and selects it by that name in the run configuration
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        view.setCommandLine(projectAdapter.getCommandLine());

        name.set("Renamed");
        view.apply();

        assertEquals("the debug configuration keeps its file", List.of(LAUNCH_FILE),
                projectAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        assertEquals("the run configuration selects it still", LAUNCH_FILE, usesIt.getDebugConfigurationId());
        assertNotNull(folderOf(projectAdapter).findChild(LAUNCH_FILE));
        assertEquals("Renamed", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).name());
    }

    public void testAnApplyAgainAfterOneWhichFailedKeepsTheDebugConfigurationWhichTheFirstWriteOfAnInstallerNamed()
            throws Exception {
        // As testAnApplyAfterTheFirstWriteOfAnInstallerKeepsTheDebugConfigurationWhichARunConfigurationSelects, but the
        // first Apply fails, as when the user cancels the checkout of a file: the next one keeps the file of the debug
        // configuration which the run configuration selects, rather than delete it (#2742)
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var usesIt = addRunConfiguration(getProject(), "Uses it", projectAdapter.getId());
        usesIt.setDebugConfigurationId("project_launch");
        var name = new AtomicReference<>("Project adapter");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();
        assertEquals(LAUNCH_FILE, usesIt.getDebugConfigurationId());
        view.setCommandLine(projectAdapter.getCommandLine());
        name.set("Renamed");
        var refused = new AtomicBoolean(true);
        refuseCheckouts(refused::get);

        assertEquals(DAPBundle.message("dap.project.write.failed.apply", projectAdapter.getFolder(),
                projectAdapter.getDisplayName(), "Not checked out"), messageOfFailed(view::apply));
        refused.set(false);
        view.apply();

        assertEquals("the debug configuration keeps its file", List.of(LAUNCH_FILE),
                projectAdapter.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        assertEquals("the run configuration selects it still", LAUNCH_FILE, usesIt.getDebugConfigurationId());
        assertNotNull(folderOf(projectAdapter).findChild(LAUNCH_FILE));
        assertEquals("Renamed", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).name());
    }

    public void testAnApplyChecksTheCommandWhichItTakesFromAnInstallerWithTheTransportWhichThePageShows()
            throws Exception {
        // A socket on an Auto port, for a command which takes ${port}: an installer sets a command which doesn't take
        // it, while the page shows the command which it took. The Apply takes the command of the installer, and
        // checks it, as the settings page checked the fields before the Apply: nothing would give the debug adapter
        // the port, so nothing is written, and the page shows the command, for the user to change (#2742)
        var model = model(UUID.randomUUID().toString()).toBuilder()
                .command("project-adapter --port ${port}")
                .transport(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO)
                .build();
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model, folder(getProject(), "project-adapter")));
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var view = openView(projectAdapter);
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();
        assertEquals("a socket stays a socket", UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO,
                projectAdapter.getTransport());
        var revision = projectAdapter.getRevision();
        view.setAttachAddress("edited.example.org");

        assertEquals(DAPBundle.message("dap.settings.editor.server.validation.socket.port.macro",
                UserDefinedTransport.PORT_MACRO), messageOfFailed(view::apply));

        assertEquals("the page shows the command of the installer", "installed-adapter", view.getCommandLine());
        assertEquals("nothing is written", revision, projectAdapter.getRevision());
        assertNull(new DebugAdapterFolderReader().read(folderOf(projectAdapter)).attachAddress());
    }

    public void testAnApplyWhoseCommandFieldDoesntShowTheCommandWhichAnInstallerJustSetKeepsIt() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var name = new AtomicReference<>("Project adapter");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        // As an installer which sets its command as the user applies the page, before the Command field shows it, and
        // before its own write of the folder, which comes next
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");

        name.set("Renamed");
        view.apply();
        dispatchTheEventsQueuedSoFar();

        assertEquals("the installer's command stays", "installed-adapter", projectAdapter.getCommandLine());
        assertEquals("installed-adapter", view.getCommandLine());
        var written = new DebugAdapterFolderReader().read(folderOf(projectAdapter));
        assertEquals("installed-adapter", written.command());
        assertEquals("Renamed", written.name());
    }

    public void testAnApplyAfterAnApplyOfATypedCommandKeepsTheCommandWhichAnInstallerSetSince() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var name = new AtomicReference<>("Project adapter");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        view.setCommandLine("project-adapter --typed");
        view.apply();
        // Which the Command field doesn't show yet
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");

        name.set("Renamed");
        view.apply();
        dispatchTheEventsQueuedSoFar();

        assertEquals("installed-adapter", projectAdapter.getCommandLine());
        var written = new DebugAdapterFolderReader().read(folderOf(projectAdapter));
        assertEquals("installed-adapter", written.command());
        assertEquals("Renamed", written.name());
    }

    public void testAnApplyAfterAnotherInstallerSetItsCommandKeepsIt() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var configurable = new DebugAdapterServerConfigurable(projectAdapter, () -> {}, getProject());
        configurable.createOptionsPanel();
        try {
            configurable.reset();
            new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
            dispatchTheEventsQueuedSoFar();
            // As the list of the debug adapters does once an installer set the command
            configurable.resetCommandLine();
            var view = viewOf(configurable);
            assertEquals("installed-adapter", view.getCommandLine());
            // Another one, whose command the Command field doesn't show yet
            new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter --again");

            configurable.apply();
            dispatchTheEventsQueuedSoFar();

            assertEquals("installed-adapter --again", projectAdapter.getCommandLine());
            assertEquals("installed-adapter --again",
                    new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
        } finally {
            configurable.disposeUIResources();
        }
    }

    public void testThePageOfAFolderWithoutANameIsntModifiedAndItsApplyWritesNoName() throws Exception {
        String serverId = UUID.randomUUID().toString();
        Path folderPath = folder(getProject(), "unnamed");
        Files.createDirectories(folderPath);
        Path template = folderPath.resolve(TEMPLATE);
        Files.writeString(template, """
                {
                  "id": "%s",
                  "launch": {
                    "default": "adapter --stdio"
                  }
                }
                """.formatted(serverId));
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folderPath);
        assertNotNull(folder);
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                new DebugAdapterFolderReader().read(folder), folderPath));
        assertEquals("unnamed", projectAdapter.getDisplayName());

        var view = openView(projectAdapter);

        assertFalse("the page shows the debug adapter as it is", view.isModified());
        view.setCommandLine("adapter --stdio --verbose");
        view.apply();
        var written = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        assertFalse("the name which the page shows, of the folder, stays out of it: " + written, written.has("name"));
        assertEquals("adapter --stdio --verbose", new DebugAdapterFolderReader().read(folder).command());
    }

    public void testANameWhichTheNameFieldOfTheSettingsPageSetsIsWritten() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var configurable = new DebugAdapterServerConfigurable(projectAdapter, () -> {}, getProject());
        configurable.createOptionsPanel();
        try {
            configurable.reset();
            assertFalse(configurable.isModified());

            // As the name field does, as the name is typed, which sets the name which the debug adapter shows
            configurable.setDisplayName("Renamed");

            assertTrue("a rename is an edit of the page", configurable.isModified());
            configurable.apply();
            dispatchTheEventsQueuedSoFar();
            assertEquals("Renamed", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).name());
        } finally {
            configurable.disposeUIResources();
        }
    }

    public void testAWriteWhichWouldDeleteAFileWhichAListenerMovedOutOfTheFolderLeavesIt() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile launch = folder.findChild(LAUNCH_FILE);
        assertNotNull(launch);
        byte[] launchContent = launch.contentsToByteArray();
        VirtualFile outside = folder.getParent();
        var moved = new AtomicBoolean();
        // As a listener of the first change which the write makes, which moves the file which it would delete out of
        // the folder: the same file, with the same content
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event.getPath().startsWith(folder.getPath() + "/")
                                && !event.getPath().equals(launch.getPath()))
                                && moved.compareAndSet(false, true)) {
                            try {
                                launch.move(this, outside);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // Another debug configuration in its place, whose file is new, and the file of the one before is deleted
        var result = adapters.write(projectAdapter, projectAdapter.getModel().toBuilder()
                .launchConfigurations(List.of(new LaunchConfiguration("remote", "Remote", LAUNCH, DebugMode.LAUNCH)))
                .build());

        assertTrue(moved.get());
        assertEquals(WriteResult.FAILED, result);
        dispatchTheEventsQueuedSoFar();
        assertEquals(List.of(changedSinceRead(projectAdapter.getFolder())), failures);
        assertTrue("the file which was moved out of the folder must stay", launch.isValid());
        assertEquals(outside, launch.getParent());
        assertTrue(Arrays.equals(launchContent, launch.contentsToByteArray()));
    }

    public void testAnApplyAfterAnInstallerWroteACommandWhichThePageDoesntShowSaysTheFolderChanged() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var name = new AtomicReference<>("Project adapter");
        var view = new DebugAdapterServerView(projectAdapter, name::get, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        view.setCommandLine("project-adapter --typed");
        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();

        // The Command field shows a command which the user typed, which the Apply would write over that of the
        // installer
        name.set("Renamed");
        assertEquals(DAPBundle.message("dap.project.write.changed.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertEquals("installed-adapter", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
        // Which the next Apply writes, as the user's choice
        view.apply();
        assertEquals("project-adapter --typed",
                new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
    }

    public void testADebugAdapterWhoseFolderCantBeReadIsntRegistered() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        Path folderPath = folder(getProject(), "unreadable");
        Files.createDirectories(folderPath.getParent());
        Files.writeString(folderPath, "not a folder");
        var logs = recordLogs(ProjectDebugAdapters.class, getTestRootDisposable());
        var notifications = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.WARNING);
        String serverId = UUID.randomUUID().toString();
        try {
            assertFalse("its model would be paired with a revision which the folder may not have",
                    adapters.register(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model(serverId),
                            folderPath)));
            // As the callers of the IDE don't tell
            assertEquals(1, notifications.size());
            String told = DAPBundle.message("dap.project.folder.unreadable", model(serverId).name(), "unreadable",
                    "\u0000");
            assertTrue(notifications.get(0), notifications.get(0).startsWith(told.substring(0, told.indexOf('\u0000'))
                    + "NotDirectoryException"));

            assertNull(adapters.getDebugAdapterServer(serverId));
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

    public void testAWriteWhichFailsKeepsTheBaseDirectoryWhichItCreatedWithTheFileWhichAListenerAddedToIt()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path base = projectAdapter.getFolder().resolve(BASE_FOLDER);
        // As soon as the write created base/, a file of the listener in it, and a directory where base/template.json
        // would go, which the write then fails on
        String created = base.toString().replace('\\', '/');
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileCreateEvent
                                && created.equals(event.getPath()))) {
                            try {
                                Files.writeString(base.resolve("README.md"), "the listener's");
                                Files.createDirectory(base.resolve(TEMPLATE));
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, withBase(projectAdapter.getModel())));

        assertEquals("the file of the listener must stay", "the listener's",
                Files.readString(base.resolve("README.md")));
        dispatchTheEventsQueuedSoFar();
        assertEquals(failures.toString(), 1, failures.size());
        assertTrue("base/ isn't as it was: " + failures.get(0), failures.get(0).contains(LanguageServerBundle.message(
                "language.server.project.write.notPutBack", base, projectAdapter.getFolder())));
    }

    public void testAWriteOfAFileReplacedWhileItsCheckoutIsAskedFailsRatherThanLoseTheUnsavedChangesOfItsNewDocument()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile template = folder.findChild(TEMPLATE);
        assertNotNull(template);
        byte[] content = template.contentsToByteArray();
        var documents = FileDocumentManager.getInstance();
        assertNotNull(documents.getDocument(template));
        String typed = "{\"typed\": \"in the editor of the new file\"}";
        var replaced = new ArrayList<Document>();
        // The dialog which asks to check out the file lets other events run, as a tool which replaces the file with one
        // of the same content, whose new document the user types into
        ServiceContainerUtil.replaceService(getProject(), ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                if (template.isValid()) {
                    WriteCommandAction.runWriteCommandAction(getProject(), () -> {
                        try {
                            template.delete(this);
                            VirtualFile replacement = folder.createChildData(this, TEMPLATE);
                            replacement.setBinaryContent(content);
                            Document document = documents.getDocument(replacement);
                            assertNotNull(document);
                            document.setText(typed);
                            replaced.add(document);
                        } catch (IOException e) {
                            throw new UncheckedIOException(e);
                        }
                    });
                }
                return checkedOut();
            }
        }, getTestRootDisposable());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --changed").build()));

        assertEquals(1, replaced.size());
        Document document = replaced.get(0);
        try {
            assertEquals("the unsaved changes of the new document must stay", typed, document.getText());
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals("project-adapter", new DebugAdapterFolderReader().read(folder).command());
            dispatchTheEventsQueuedSoFar();
            assertEquals(List.of(changedSinceRead(projectAdapter.getFolder())), failures);
        } finally {
            documents.reloadFromDisk(document);
        }
    }

    public void testAnApplyOfAFolderDeletedWhileItsCheckoutIsAskedSaysItWasDeleted() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile folder = folderOf(projectAdapter);
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        // The dialog which asks to check out a file lets other events run, as a pull of the VCS which deletes the folder
        ServiceContainerUtil.replaceService(getProject(), ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                if (folder.isValid()) {
                    try {
                        WriteAction.run(() -> folder.delete(this));
                    } catch (IOException e) {
                        throw new UncheckedIOException(e);
                    }
                }
                return checkedOut();
            }
        }, getTestRootDisposable());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(DAPBundle.message("dap.project.write.deleted.apply", projectAdapter.getFolder()),
                messageOfFailed(view::apply));

        assertFalse(Files.exists(projectAdapter.getFolder()));
        assertEquals("project-adapter", projectAdapter.getCommandLine());
        // The next Apply writes the folder again
        view.apply();
        assertEquals("project-adapter --edited", new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAnApplyWhichFailsPartWaySaysWhy() throws Exception {
        // A file where the directory of the base would go, which the check of the folder doesn't look into: the write
        // of base/template.json fails, after those of the files before it
        Path folderPath = folder(getProject(), "fails");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(BASE_FOLDER), "not a directory");
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                withBase(model(UUID.randomUUID().toString())), folderPath));
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        String message = messageOfFailed(view::apply);

        // Neither the read-only folder nor a change since it was read: the cause, as the file system gives it
        String start = DAPBundle.message("dap.project.write.error.apply", folderPath, "");
        assertTrue(message, message.startsWith(start) && message.length() > start.length());
        assertFalse("what the write wrote before it failed must be deleted", Files.exists(folderPath.resolve(TEMPLATE)));
        assertEquals("project-adapter --edited", view.getCommandLine());
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testADebugConfigurationWhichIsntAJsonObjectIsRefusedByThePageAndByTheFolder() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        // As one which the page gives, which a folder can't keep
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()).toBuilder()
                        .launchConfigurations(List.of(new LaunchConfiguration("list", "A list", "[1, 2]",
                                DebugMode.LAUNCH)))
                        .build(),
                folder(getProject(), "not-an-object")));
        var view = openView(projectAdapter);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        // The settings page checks it before its Apply
        assertEquals(DAPBundle.message("dap.project.debug.configuration.not.object", "A list"),
                messageOfFailed(view::checkFields));

        // An Apply without the check says why the folder isn't written
        String cause = "The debug configuration \"A list\" (list) of a folder must be a JSON object";
        assertEquals(DAPBundle.message("dap.project.write.error.apply", projectAdapter.getFolder(), cause),
                messageOfFailed(view::apply));
        assertFalse(Files.exists(projectAdapter.getFolder()));
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
        // And a write in the background in a notification
        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, projectAdapter.getModel()));
        dispatchTheEventsQueuedSoFar();
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.write.failed",
                projectAdapter.getFolder(), StringUtil.escapeXmlEntities(cause)) + "."), failures);
        assertFalse(Files.exists(projectAdapter.getFolder()));
    }

    public void testAnApplyWhichCantPutBackAFileSaysWhichOne() throws Exception {
        // The folder of a base, which the write of base/template.json, where a file is, fails to write once it wrote
        // installer.json, which it then can't put back
        Path folderPath = folder(getProject(), "not-put-back");
        Files.createDirectories(folderPath);
        Files.writeString(folderPath.resolve(BASE_FOLDER), "not a directory");
        Path installer = folderPath.resolve(INSTALLER_FILE_NAME);
        Files.writeString(installer, "{\"before\": true}");
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                withBase(model(UUID.randomUUID().toString())).toBuilder()
                        .installerConfiguration("{\"before\": true}")
                        .build(),
                folderPath));
        var view = openView(projectAdapter);
        view.setInstallerConfiguration("{\"after\": true}");
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        keepFromBeingPutBack(installer, getTestRootDisposable());
        try {
            String message = messageOfFailed(view::apply);

            String notPutBack = DAPBundle.message("dap.project.write.notPutBack", installerUrl(installer), folderPath);
            assertTrue(message, message.startsWith(DAPBundle.message("dap.project.write.error.apply", folderPath, "")));
            assertTrue("the list follows a sentence: " + message, message.endsWith(". " + notPutBack));
        } finally {
            assertTrue(installer.toFile().setWritable(true));
        }
        dispatchTheEventsQueuedSoFar();
        assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);
    }

    public void testAWriteWhichCantPutBackAFileSaysWhichOneInItsNotification() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var model = withBase(projectAdapter.getModel()).toBuilder().installerConfiguration("{\"before\": true}").build();
        assertWritten(projectAdapter, adapters.write(projectAdapter, model.toBuilder().templateBase(null).build()));
        Path folderPath = projectAdapter.getFolder();
        VirtualFile folder = folderOf(projectAdapter);
        WriteAction.run(() -> folder.createChildData(this, BASE_FOLDER));
        Path installer = folderPath.resolve(INSTALLER_FILE_NAME);
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        keepFromBeingPutBack(installer, getTestRootDisposable());
        try {
            assertEquals(WriteResult.FAILED, adapters.write(projectAdapter,
                    model.toBuilder().installerConfiguration("{\"after\": true}").build()));
        } finally {
            assertTrue(installer.toFile().setWritable(true));
        }

        dispatchTheEventsQueuedSoFar();
        assertEquals(failures.toString(), 1, failures.size());
        String folderText = StringUtil.escapeXmlEntities(folderPath.toString());
        assertTrue("the list follows a sentence: " + failures.get(0), failures.get(0).endsWith(". "
                + LanguageServerBundle.message("language.server.project.write.notPutBack", installerUrl(installer),
                folderText)));
    }

    public void testAWriteWhichARuntimeErrorStopsPutsBackWhatItChangedAndSaysWhy() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var model = projectAdapter.getModel().toBuilder().installerConfiguration("{\"before\": true}").build();
        assertWritten(projectAdapter, adapters.write(projectAdapter, model));
        model = projectAdapter.getModel();
        Path folderPath = projectAdapter.getFolder();
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile template = folder.findChild(TEMPLATE);
        VirtualFile installer = folder.findChild(INSTALLER_FILE_NAME);
        assertNotNull(template);
        assertNotNull(installer);
        String templateOnDisk = Files.readString(template.toNioPath());
        var documents = FileDocumentManager.getInstance();
        // Both through their documents, template.json first, which the write changes and saves before it changes
        // installer.json, whose document a plugin made read-only: its change fails with a runtime error
        Document templateDocument = documents.getDocument(template);
        Document installerDocument = documents.getDocument(installer);
        assertNotNull(templateDocument);
        assertNotNull(installerDocument);
        String templateText = templateDocument.getText();
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --changed");
        view.setInstallerConfiguration("{\"after\": true}");
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var logs = recordLogs(ProjectDebugAdapters.class, getTestRootDisposable());
        installerDocument.setReadOnly(true);
        try {
            // On Apply, the dialog says why, as for an error of the file system, rather than the error escaping
            String message = messageOfFailed(view::apply);

            String start = DAPBundle.message("dap.project.write.error.apply", folderPath, "");
            assertTrue(message, message.startsWith(start) && message.length() > start.length());
            assertEquals("the document must be put back", templateText, templateDocument.getText());
            assertFalse(documents.isDocumentUnsaved(templateDocument));
            assertEquals("and so must its file", templateOnDisk, Files.readString(template.toNioPath()));
            assertSame(model, projectAdapter.getModel());
            assertEquals("the page keeps the edits", "project-adapter --changed", view.getCommandLine());
            dispatchTheEventsQueuedSoFar();
            assertEquals("the dialog tells it, not a notification behind it", List.of(), failures);

            // In the background, a notification
            assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, model.toBuilder()
                    .command("project-adapter --changed")
                    .installerConfiguration("{\"after\": true}")
                    .build()));

            assertEquals(templateText, templateDocument.getText());
            assertEquals(templateOnDisk, Files.readString(template.toNioPath()));
            assertSame(model, projectAdapter.getModel());
        } finally {
            installerDocument.setReadOnly(false);
        }
        dispatchTheEventsQueuedSoFar();
        assertEquals(failures.toString(), 1, failures.size());
        assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                "language.server.project.write.failed", StringUtil.escapeXmlEntities(folderPath.toString()), "")));
        // A warning, with its stack trace, as a file which can't be written: no bug of LSP4IJ
        var logged = logs.stream().filter(record -> record.getLevel().intValue() >= Level.WARNING.intValue()).toList();
        assertEquals(logged.toString(), 2, logged.size());
        for (var record : logged) {
            assertEquals(Level.WARNING, record.getLevel());
            assertTrue(String.valueOf(record.getThrown()), record.getThrown() instanceof ReadOnlyModificationException);
        }
    }

    public void testAWriteWhichABugStopsLogsAnError() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        // An id which isn't a UUID, which a folder can't keep, and which no caller of LSP4IJ gives: a bug, unlike a
        // debug configuration which isn't a JSON object, which the user can type
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model("not-a-uuid"), folder(getProject(), "not-a-uuid")));
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var logs = recordLogs(ProjectDebugAdapters.class, getTestRootDisposable());

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, projectAdapter.getModel()));

        assertFalse(Files.exists(projectAdapter.getFolder()));
        var errors = logs.stream().filter(record -> record.getLevel() == Level.SEVERE).toList();
        assertEquals(logs.toString(), 1, errors.size());
        assertTrue(String.valueOf(errors.get(0).getThrown()),
                errors.get(0).getThrown() instanceof IllegalArgumentException
                        && !(errors.get(0).getThrown() instanceof DebugAdapterFolderWriter.NotAJsonObjectException));
        dispatchTheEventsQueuedSoFar();
        assertEquals(failures.toString(), 1, failures.size());
    }

    public void testADebugConfigurationWhichIsntAJsonObjectIsLoggedAsAWarning() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()).toBuilder()
                        .launchConfigurations(List.of(new LaunchConfiguration("list", "A list", "[1, 2]",
                                DebugMode.LAUNCH)))
                        .build(),
                folder(getProject(), "not-an-object-logged")));
        var logs = recordLogs(ProjectDebugAdapters.class, getTestRootDisposable());

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, projectAdapter.getModel()));

        var logged = logs.stream().filter(record -> record.getLevel().intValue() >= Level.WARNING.intValue()).toList();
        assertEquals(logged.toString(), 1, logged.size());
        assertEquals(Level.WARNING, logged.get(0).getLevel());
    }

    public void testAWriteOfAProjectClosedWhileItsCheckoutIsAskedFailsWithoutAnError() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(otherProject);
        var projectAdapter = registerProjectAdapter(otherProject, UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path template = projectAdapter.getFolder().resolve(TEMPLATE);
        String onDisk = Files.readString(template);
        // The dialog which asks to check out a file lets other events run, as the close of the project: its command,
        // which the platform no longer runs then, would report an error
        ServiceContainerUtil.replaceService(otherProject, ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                Disposer.dispose(otherProjectLifetime);
                return checkedOut();
            }
        }, otherProjectLifetime);

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter,
                projectAdapter.getModel().toBuilder().command("project-adapter --changed").build()));

        assertTrue(otherProject.isDisposed());
        assertEquals("nothing is written", onDisk, Files.readString(template));
        assertEquals("project-adapter", projectAdapter.getCommandLine());
    }

    public void testAWriteOfANewFolderWhichAnotherProcessCreatesMeanwhileLeavesItsFiles() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        // A folder below a directory which doesn't exist yet: the write creates the directory, then the folder
        Path parent = folder(getProject(), "parent-" + UUID.randomUUID());
        Path folderPath = parent.resolve("adapter");
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folderPath));
        String external = "{\"external\": true}";
        // As another process, which creates the folder with a file of its own once the directory above it exists, where
        // the VFS doesn't see it
        String created = parent.toString().replace('\\', '/');
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileCreateEvent
                                && created.equals(event.getPath()))) {
                            try {
                                Files.createDirectories(folderPath);
                                Files.writeString(folderPath.resolve(TEMPLATE), external);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, projectAdapter.getModel()));

        assertEquals("the file of the other process must stay as it is", external,
                Files.readString(folderPath.resolve(TEMPLATE)));
        dispatchTheEventsQueuedSoFar();
        assertEquals(List.of(changedSinceRead(folderPath)), failures);
    }

    public void testAWriteOfANewFolderWhichFailsDeletesItOnceItIsEmpty() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        Path folderPath = folder(getProject(), "new");
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                withBase(model(UUID.randomUUID().toString())), folderPath));
        Path lsp4ij = Path.of(getProject().getBasePath(), ".lsp4ij");
        boolean lsp4ijExisted = Files.exists(lsp4ij);
        // A file where the directory of the base would go, as soon as the write created the folder, which is gone once
        // the write deletes the files which it created: the folder is empty then
        String created = folderPath.toString().replace('\\', '/');
        Path obstacle = folderPath.resolve(BASE_FOLDER);
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
                    @Override
                    public void before(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileDeleteEvent)) {
                            try {
                                Files.deleteIfExists(obstacle);
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }

                    @Override
                    public void after(@NotNull List<? extends VFileEvent> events) {
                        if (events.stream().anyMatch(event -> event instanceof VFileCreateEvent
                                && created.equals(event.getPath()))) {
                            try {
                                Files.writeString(obstacle, "not a directory");
                            } catch (IOException e) {
                                throw new UncheckedIOException(e);
                            }
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertEquals(WriteResult.FAILED, adapters.write(projectAdapter, projectAdapter.getModel()));

        assertFalse("the folder which the write created must be deleted", Files.exists(folderPath));
        assertEquals("and so must the directories which it created above it", lsp4ijExisted, Files.exists(lsp4ij));
        assertNull(LocalFileSystem.getInstance().findFileByNioFile(folderPath));
        dispatchTheEventsQueuedSoFar();
        assertEquals(failures.toString(), 1, failures.size());
        assertTrue(failures.get(0), failures.get(0).startsWith(LanguageServerBundle.message(
                "language.server.project.write.failed", folderPath, "")));
    }

    public void testTheCommandOfAnInstallerWhichAFileWithUnsavedChangesKeepsFromTheFolderSaysWhatToDo()
            throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        VirtualFile template = folderOf(projectAdapter).findChild(TEMPLATE);
        assertNotNull(template);
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        Document document = documents.getDocument(template);
        assertNotNull(document);
        try {
            WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText(
                    document.getText().replace(projectAdapter.getDisplayName(), "Renamed in the editor")));
            var warnings = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.WARNING);

            new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
            dispatchTheEventsQueuedSoFar();

            // A warning, as the changes are the user's own
            assertEquals(List.of(LanguageServerBundle.message("language.server.project.installer.write.unsaved",
                    projectAdapter.getDisplayName(), projectAdapter.getFolder(), template.getPresentableUrl()) + " "
                    + LanguageServerBundle.message("language.server.project.installer.write.next",
                    projectAdapter.getDisplayName())), warnings);
            assertEquals("the debug adapter uses the command of the installer on this machine", "installed-adapter",
                    projectAdapter.getCommandLine());
            assertTrue(documents.isDocumentUnsaved(document));
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testTheCommandOfAnInstallerWhichAFolderChangedOnDiskKeepsOutIsUsedOnThisMachineOnly() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        Path template = projectAdapter.getFolder().resolve(TEMPLATE);
        // As a pull of the VCS outside of the IDE, which the VFS hasn't refreshed
        var external = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        external.addProperty("changedOutsideOfTheIde", true);
        Files.writeString(template, external.toString());
        var errors = recordNotifications(getProject(), getTestRootDisposable(), NotificationType.ERROR);

        new UICommandLineUpdater(projectAdapter).setCommandLine("installed-adapter");
        dispatchTheEventsQueuedSoFar();

        assertEquals(List.of(LanguageServerBundle.message("language.server.project.installer.write.changed",
                projectAdapter.getDisplayName(), projectAdapter.getFolder()) + " "
                + LanguageServerBundle.message("language.server.project.installer.write.next",
                projectAdapter.getDisplayName())), errors);
        assertEquals("the debug adapter uses the command of the installer on this machine", "installed-adapter",
                projectAdapter.getCommandLine());
        assertEquals("the file keeps what changed outside of the IDE", external.toString(), Files.readString(template));
    }

    public void testAWriteOverATextWhichTheUserTypesAsItsCommandBeginsChangesNothing() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var model = projectAdapter.getModel();
        VirtualFile template = folderOf(projectAdapter).findChild(TEMPLATE);
        assertNotNull(template);
        String onDisk = Files.readString(template.toNioPath());
        FileEditorManager.getInstance(getProject()).openFile(template, true);
        var documents = FileDocumentManager.getInstance();
        Document document = documents.getDocument(template);
        assertNotNull(document);
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As while a dialog asks to check out a file of the folder, which lets the user type in its editor
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandStarted(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName()) && !document.getText().contains("Typed")) {
                            WriteAction.run(() -> document.setText(
                                    document.getText().replace(projectAdapter.getDisplayName(), "Typed")));
                        }
                    }
                });
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());
        var logs = recordLogs(ProjectDebugAdapters.class, getTestRootDisposable());
        try {
            assertEquals(WriteResult.FAILED, adapters.write(projectAdapter,
                    model.toBuilder().command("project-adapter --changed").build()));

            // As common as a file which the user is editing: no warning, nor a stack trace
            var logged = logs.stream().filter(record -> record.getLevel().intValue() >= Level.INFO.intValue()).toList();
            assertEquals(logged.toString(), 1, logged.size());
            assertEquals(Level.INFO, logged.get(0).getLevel());
            assertNull(logged.get(0).getThrown());
            assertTrue("what the user typed must stay", document.getText().contains("Typed"));
            assertTrue(documents.isDocumentUnsaved(document));
            assertEquals(onDisk, Files.readString(template.toNioPath()));
            assertSame(model, projectAdapter.getModel());
            dispatchTheEventsQueuedSoFar();
            assertEquals(List.of(LanguageServerBundle.message("language.server.project.write.failed.unsaved",
                    projectAdapter.getFolder(), template.getPresentableUrl())), failures);
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAnUndoInTheEditorOfAFileWhichAWriteChangedPutsItsTextBack() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var model = projectAdapter.getModel().toBuilder().installerConfiguration("{\"before\": true}").build();
        assertWritten(projectAdapter, adapters.write(projectAdapter, model));
        VirtualFile folder = folderOf(projectAdapter);
        VirtualFile template = folder.findChild(TEMPLATE);
        assertNotNull(template);
        Path installer = folder.toNioPath().resolve(INSTALLER_FILE_NAME);
        var documents = FileDocumentManager.getInstance();
        var fileEditor = FileEditorManager.getInstance(getProject()).openFile(template, true)[0];
        Document document = documents.getDocument(template);
        assertNotNull(document);
        try {
            String before = document.getText();
            assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel().toBuilder()
                    .command("project-adapter --changed")
                    .installerConfiguration("{\"after\": true}")
                    .build()));
            assertFalse(before.equals(document.getText()));
            var undoManager = UndoManager.getInstance(getProject());
            String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
            // Edit | Undo names the write, rather than an edit of the user's
            assertTrue("the undo is the one of the write: " + undoManager.getUndoActionNameAndDescription(fileEditor),
                    undoManager.getUndoActionNameAndDescription(fileEditor).second.endsWith(commandName));

            undoManager.undo(fileEditor);

            assertEquals("the undo puts the text of template.json back", before, document.getText());
            assertTrue("installer.json, which no editor has open, keeps the write",
                    Files.readString(installer).contains("after"));
        } finally {
            FileEditorManager.getInstance(getProject()).closeFile(template);
            documents.reloadFromDisk(document);
        }
    }

    public void testAnApplyOfADebugAdapterRemovedOnceItsFolderWasWrittenSaysItWasWritten() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var view = openView(projectAdapter);
        view.setCommandLine("project-adapter --edited");
        String commandName = DAPBundle.message("dap.project.write.command", projectAdapter.getDisplayName());
        // As a listener of the command of the write
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(CommandListener.TOPIC, new CommandListener() {
                    @Override
                    public void commandFinished(@NotNull CommandEvent event) {
                        if (commandName.equals(event.getCommandName())) {
                            adapters.unregister(projectAdapter);
                        }
                    }
                });

        assertEquals(DAPBundle.message("dap.project.write.unregistered.written.apply", projectAdapter.getDisplayName()),
                messageOfFailed(view::apply));

        assertEquals("the folder is written", "project-adapter --edited",
                new DebugAdapterFolderReader().read(folderOf(projectAdapter)).command());
        assertEquals("the debug adapter, which is gone, doesn't take it", "project-adapter",
                projectAdapter.getCommandLine());
        projectAdapters.remove(projectAdapter);
    }

    public void testACancelledWriteGoesOnUpRatherThanFailing() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        assertWritten(projectAdapter, adapters.write(projectAdapter, projectAdapter.getModel()));
        var model = projectAdapter.getModel();
        Path template = projectAdapter.getFolder().resolve(TEMPLATE);
        String onDisk = Files.readString(template);
        // As the progress of the checkout, which the user cancelled
        ServiceContainerUtil.replaceService(getProject(), ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                throw new ProcessCanceledException();
            }
        }, getTestRootDisposable());
        var failures = recordFailureNotifications(getProject(), getTestRootDisposable());

        assertThrows(ProcessCanceledException.class, () -> adapters.write(projectAdapter,
                model.toBuilder().command("project-adapter --changed").build()));

        assertEquals("nothing is written", onDisk, Files.readString(template));
        assertSame(model, projectAdapter.getModel());
        dispatchTheEventsQueuedSoFar();
        assertEquals("a cancellation isn't a failure", List.of(), failures);
    }

    public void testACancelledUndoGoesOnUpOnceTheOtherChangesAreUndone() {
        var failure = new IOException("The write failed");
        List<String> undone = new ArrayList<>();
        var cannotBePutBack = new IOException("The disk is full");
        // Undone the last one first
        var undos = List.of(new LanguageServerFolderContent.Undo("first", () -> undone.add("first")),
                new LanguageServerFolderContent.Undo("second", () -> {
                    throw new ProcessCanceledException();
                }),
                new LanguageServerFolderContent.Undo("third", () -> {
                    throw cannotBePutBack;
                }));
        var logs = recordLogs(LanguageServerFolderContent.class, getTestRootDisposable());

        assertThrows(ProcessCanceledException.class, () -> LanguageServerFolderContent.undo(undos, failure));

        assertEquals("the change before the cancelled one must be undone", List.of("first"), undone);
        var suppressed = failure.getSuppressed();
        assertEquals("the cancellation isn't told as a file not put back, the other failure is", 1, suppressed.length);
        var notPutBack = assertInstanceOf(suppressed[0], LanguageServerFolderContent.NotPutBackException.class);
        assertEquals("third", notPutBack.getPath());
        assertSame(cannotBePutBack, notPutBack.getCause());
        // Which the cancellation takes the place of: the log names what may not be put back, the change whose undo was
        // cancelled too
        assertEquals(1, logs.size());
        assertEquals(Level.WARNING, logs.get(0).getLevel());
        assertSame(failure, logs.get(0).getThrown());
        String logged = logs.get(0).getMessage() + Arrays.toString(logs.get(0).getParameters());
        assertTrue(logged, logged.contains("second"));
    }

    public void testTheCauseOfAnErrorOfTheFileSystemNamesTheError() {
        // Whose message is only the path of the file
        assertEquals("AccessDeniedException: /folder/template.json",
                FolderWriteFailure.describe(new AccessDeniedException("/folder/template.json")));
        assertEquals("No space left on device", FolderWriteFailure.describe(new IOException("No space left on device")));
    }

    /**
     * Returns the settings page of the given configurable, which it creates in createOptionsPanel() and keeps to
     * itself.
     */
    private static @NotNull DebugAdapterServerView viewOf(@NotNull DebugAdapterServerConfigurable configurable) {
        try {
            var field = DebugAdapterServerConfigurable.class.getDeclaredField("myView");
            field.setAccessible(true);
            return (DebugAdapterServerView) field.get(configurable);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private @NotNull DebugAdapterServerView openView(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        var view = new DebugAdapterServerView(adapter, null, getProject());
        Disposer.register(viewsLifetime, view);
        view.reset();
        return view;
    }

    /**
     * Returns the given model with a base, which the folder writes into its directory {@code base}.
     */
    private static @NotNull ProjectDebugAdapterModel withBase(@NotNull ProjectDebugAdapterModel model) {
        var source = new DAPTemplate();
        source.setId("template");
        source.setName("Template");
        return model.toBuilder().templateBase(DAPTemplateBase.of(source)).build();
    }

    /**
     * Refuses to check out the files of the VCS for the rest of the test, as when the user cancels the dialog.
     */
    private void refuseCheckouts() {
        refuseCheckouts(() -> true);
    }

    /**
     * Refuses to check out the files of the VCS for the rest of the test while the given condition holds, as when the
     * user cancels the dialog of one Apply, and accepts that of the next.
     */
    private void refuseCheckouts(@NotNull BooleanSupplier refused) {
        ServiceContainerUtil.replaceService(getProject(), ReadonlyStatusHandler.class, new ReadonlyStatusHandler() {
            @Override
            public @NotNull OperationStatus ensureFilesWritable(@NotNull Collection<? extends VirtualFile> files) {
                if (!refused.getAsBoolean()) {
                    return checkedOut();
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

    private static @NotNull ReadonlyStatusHandler.OperationStatus checkedOut() {
        return new ReadonlyStatusHandler.OperationStatus() {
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

    private static @NotNull String installerUrl(@NotNull Path installer) {
        VirtualFile file = LocalFileSystem.getInstance().findFileByNioFile(installer);
        assertNotNull(file);
        return file.getPresentableUrl();
    }

    private static @NotNull VirtualFile folderOf(@NotNull ProjectUserDefinedDebugAdapterServerDefinition adapter) {
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(adapter.getFolder());
        assertNotNull("the folder of the project adapter must be written", folder);
        return folder;
    }
}
