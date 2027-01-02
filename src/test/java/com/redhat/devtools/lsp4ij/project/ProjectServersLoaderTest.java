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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationTypeUtil;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.ide.trustedProjects.TrustedProjectsListener;
import com.intellij.lang.Language;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationDisplayType;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.project.ex.ProjectManagerEx;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.OpenProjectTaskBuilder;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationMigration;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersion;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader.LoadState;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdates;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import kotlin.coroutines.CoroutineContext;
import kotlin.coroutines.EmptyCoroutineContext;
import org.eclipse.lsp4j.debug.ExceptionBreakpointsFilter;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.awaitOnDisk;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.cancelTheUpdateOfTheLanguages;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.conflict;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.countReloads;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.fire;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.loadTheChanges;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordLogs;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.recordStatuses;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refreshItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheLoadOfItsFolder;

/**
 * The language servers and the debug adapters which a project shares in {@code .lsp4ij/} load once the project opens,
 * if it is trusted (#2588): in projects which the tests open as the IDE opens them, with the post-startup activities, or
 * without them, to listen to the notifications of the project first, where a test loads them as the activity does, off
 * the event dispatch thread. The trust of the projects isn't the one of headless tests, where every project is trusted:
 * each test trusts its project, or doesn't, as the user does.
 */
public class ProjectServersLoaderTest extends LSPCodeInsightFixtureTestCase {

    private static final String PATTERN = "*.shared";
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    // Without it, or with true, a headless IDE trusts every project whose trust isn't stored
    private static final String TRUST_HEADLESS_DISABLED = "idea.trust.headless.disabled";
    private static final String TRUST_PROJECT_DIALOG_ACTION_ID = "ShowTrustProjectDialog";

    // The projects which a test opens, closed before the fixture's tear down
    private Disposable projectsLifetime;
    // The notifications of LSP4IJ in the projects which a test opens with openListening
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private String userHome;
    private @Nullable String trustHeadlessDisabled;

    public ProjectServersLoaderTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        userHome = System.getProperty("user.home");
        // The load of .lsp4ij of the project of the fixture, which the post-startup activity of LSP4IJ starts in the
        // background, before the trust of the tests: on a busy machine, the activity may run once a test has begun,
        // when the project, whose trust isn't stored, is no longer trusted, and log that its .lsp4ij isn't watched
        // among the logs which the test records
        waitForTheLoadOfItsFolder(myFixture.getProject());
        trustHeadlessDisabled = System.getProperty(TRUST_HEADLESS_DISABLED);
        System.setProperty(TRUST_HEADLESS_DISABLED, "false");
        projectsLifetime = Disposer.newDisposable();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            System.setProperty("user.home", userHome);
            // While the projects are open: a read of .lsp4ij in the background which ends once its project is closed
            // fails the test
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            try {
                Disposer.dispose(projectsLifetime);
            } catch (Throwable e) {
                // As a project whose processes didn't end: told with what the tear down of the fixture finds, rather
                // than lost if that fails too
                addSuppressedException(e);
            } finally {
                if (trustHeadlessDisabled == null) {
                    System.clearProperty(TRUST_HEADLESS_DISABLED);
                } else {
                    System.setProperty(TRUST_HEADLESS_DISABLED, trustHeadlessDisabled);
                }
                super.tearDown();
            }
        }
    }

    public void testAProjectWithoutTheFolderSharesNothing() throws IOException {
        Project project = open(newProjectDir());

        assertEquals(LoadState.NONE, waitLoaded(project));
    }

    public void testAnUntrustedProjectWithoutTheFolderSharesNothing() throws IOException {
        Path dir = newProjectDir();
        TrustedProjects.setProjectTrusted(dir, false);

        Project project = openAndListen(dir);

        assertEquals("only a project with .lsp4ij needs its trust", LoadState.NONE, waitLoaded(project));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of(), notifications);
    }

    public void testTheDefaultProjectSharesNothing() {
        Project project = ProjectManager.getInstance().getDefaultProject();
        assertNull(ProjectServersLoader.getFolder(project));
        assertEquals("without a load, as its activities don't run", LoadState.NONE,
                ProjectServersLoader.getInstance(project).whenLoaded().getNow(null));
    }

    public void testAProjectWhichOpensTellsOfTheLanguageServerOfItsFolderWhoseTemplateChanged() throws IOException {
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String bundled = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(bundled);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), bundled);
        var template = loaderTemplate("0.31.2", "{\n  \"lint\": true,\n  \"format\": true\n}");
        var templates = LanguageServerTemplateManager.getInstance().getTemplates();
        templates.add(template);
        Disposer.register(getTestRootDisposable(), () -> templates.remove(template));
        var oldTemplate = loaderTemplate("0.31.1", "{\n  \"lint\": true\n}");
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        // As a teammate created it from the template of an earlier LSP4IJ, which the clone of the project brings
        var model = new ProjectLanguageServerModel(serverId, "Shared server", oldTemplate.getId(), null, "server", null,
                UserDefinedTransport.STDIO, List.of(), List.of(), ServerMappingsPanel.getMappingsOf(oldTemplate),
                List.of(), true, oldTemplate.getConfiguration(), null, null, null, null, null, null,
                LanguageServerTemplateBase.of(oldTemplate), null, null);
        var content = LanguageServerFolderWriter.forProject(myFixture.getProject())
                .write(model, new LanguageServerFolderContent(Map.of()));
        Path folder = dir.resolve(".lsp4ij").resolve("lsp").resolve("server");
        for (var file : content.files().entrySet()) {
            write(folder.resolve(file.getKey()), file.getValue());
        }

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var told = PlatformTestUtil.waitForFuture(ProjectLanguageServers.getInstance(project).getTemplateCheck(),
                TimeUnit.SECONDS.toMillis(IN_MEMORY_TIMEOUT_SECONDS));
        assertEquals(1, told.size());
        var notification = told.get(0);
        assertEquals(LanguageServerBundle.message("template.update.notification.title.languageServer"),
                notification.getTitle());
        assertTrue(notification.getContent(), notification.getContent().contains(".lsp4ij/lsp/server"));
        assertTrue("in the project which opened", notifications.contains(notification));
        assertEquals(List.of(serverId), TemplateUpdates.findOutdatedLanguageServers(project).stream()
                .map(TemplateUpdate::getServerId)
                .toList());
    }

    public void testTheLanguageServerOfTheProjectStartsForItsOpenFile() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "mock", serverId, "Shared server", mockServerCommand());
        Path source = Files.writeString(dir.resolve("open.shared"), "text");

        Project project = open(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = ProjectLanguageServers.getInstance(project).getServerDefinition(serverId);
        assertNotNull("the language server of the folder must be registered", server);
        assertEquals("Shared server", server.getDisplayName());
        assertEquals(dir.resolve(".lsp4ij").resolve("lsp").resolve("mock"), server.getFolder());
        LanguageServiceAccessor.getInstance(project);
        VirtualFile file = findFile(source);
        FileEditorManager.getInstance(project).openFile(file, true);
        waitUntilConnected(project, file, server, "the language server of the project must open its file");
    }

    public void testAFolderPulledAfterTheProjectOpenedStartsItsServersAndTheirRemovalStopsThem() throws IOException {
        Path dir = newProjectDir();
        Path source = Files.writeString(dir.resolve("open.shared"), "text");
        Project project = open(dir);
        assertEquals(LoadState.NONE, waitLoaded(project));
        LanguageServiceAccessor.getInstance(project);
        VirtualFile file = findFile(source);
        FileEditorManager.getInstance(project).openFile(file, true);
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();

        // A pull which brings .lsp4ij
        writeLanguageServer(dir, "mock", serverId, "Shared server", mockServerCommand());
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        var server = serverOf(project, serverId);
        assertNotNull("the language server of the new folder must be registered", server);
        assertNotNull("the debug adapter of the new folder must be registered", adapterOf(project, adapterId));
        waitUntilConnected(project, file, server, "the language server must open the file which was open already");

        // A pull which removes the folder of the language server
        assertTrue(FileUtil.delete(dir.resolve(".lsp4ij").resolve("lsp").resolve("mock").toFile()));
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertNull("the language server of the removed folder must be unregistered", serverOf(project, serverId));
        PlatformTestUtil.waitWithEventsDispatching("the language server must stop",
                () -> getServers(project, server).isEmpty(), SERVER_START_TIMEOUT_SECONDS);
        assertNotNull(adapterOf(project, adapterId));

        // And then .lsp4ij
        assertTrue(FileUtil.delete(dir.resolve(".lsp4ij").toFile()));
        refreshItsFolder(project);

        assertEquals(LoadState.NONE, loadTheChanges(project));
        assertNull("the debug adapter of the removed folder must be unregistered", adapterOf(project, adapterId));
    }

    public void testALoadOfChangesWhichChangeNothingLeavesTheLanguageServerAsItIs() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "mock", serverId, "Shared server", mockServerCommand());
        Path source = Files.writeString(dir.resolve("open.shared"), "text");
        Project project = open(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        LanguageServiceAccessor.getInstance(project);
        VirtualFile file = findFile(source);
        FileEditorManager.getInstance(project).openFile(file, true);
        waitUntilConnected(project, file, server, "the language server of the project must open its file");
        var wrappers = getServers(project, server);
        assertEquals(1, wrappers.size());
        var model = server.getModel();
        List<String> events = new CopyOnWriteArrayList<>();
        var listener = new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                events.add("added");
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                events.add("removed");
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                events.add("changed");
            }
        };
        ProjectLanguageServers.getInstance(project).addLanguageServerDefinitionListener(listener);
        List<ServerStatus> statuses = recordStatuses(project, getTestRootDisposable());
        // Its template.json written again as it was, as by a checkout of the same commit, which the next refresh sees
        Path template = dir.resolve(".lsp4ij").resolve("lsp").resolve("mock").resolve("template.json");
        Files.writeString(template, Files.readString(template));
        Files.setLastModifiedTime(template, FileTime.fromMillis(Files.getLastModifiedTime(template).toMillis() + 2000));
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("nothing must be told", List.of(), events);
        assertSame(model, server.getModel());
        assertEquals("the same language server must serve the file", wrappers, getServers(project, server));
        assertEquals(ServerStatus.started, wrappers.get(0).getServerStatus());
        assertEquals("the language server must not stop", List.of(), statuses);
    }

    public void testAnUntrustedProjectIsNotWatchedUntilItsUserTrustsIt() throws IOException {
        Path withoutFolder = newProjectDir();
        TrustedProjects.setProjectTrusted(withoutFolder, false);
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());

        Project untrustedWithoutFolder = openAndListen(withoutFolder);
        assertEquals(LoadState.NONE, waitLoaded(untrustedWithoutFolder));
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));

        assertFalse("a project which isn't trusted must not be watched",
                ProjectServersLoader.getInstance(untrustedWithoutFolder).flushChanges());
        assertFalse(ProjectServersLoader.getInstance(project).flushChanges());
        assertEquals("that a project isn't watched must be logged", List.of(untrustedWithoutFolder.getName(),
                        project.getName()),
                logs.stream()
                        .filter(record -> record.getLevel() == Level.INFO
                                && record.getMessage().endsWith("isn't trusted: its .lsp4ij isn't watched"))
                        .map(record -> record.getMessage().substring("The project '".length(),
                                record.getMessage().indexOf("' isn't trusted")))
                        .toList());

        // Trust Project..., whose dialog of the IDE the user answers with Trust Project
        var notification = waitForNotification("the servers which aren't loaded must be told");
        answerTheTrustDialog(notification, TestDialog.YES);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        writeLanguageServer(dir, "server", serverId, "Renamed server", "server");
        refreshItsFolder(project);

        assertEquals("the project must be watched once it is trusted", LoadState.LOADED, loadTheChanges(project));
        assertSame(server, serverOf(project, serverId));
        assertEquals("Renamed server", server.getDisplayName());
    }

    public void testTheSettingsOfTheProjectRememberNoLanguageServerOfTheIdeWhoseIdALanguageServerOfTheProjectHas()
            throws IOException {
        Path dir = newProjectDir();
        String sharedId = UUID.randomUUID().toString();
        String ideOnlyId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", sharedId, "Shared server", "server");
        // Of the IDE: one of the id of the language server of the project, as the one which was copied to it, and
        // another
        addIdeServer(sharedId, "Copied server");
        addIdeServer(ideOnlyId, "IDE server");
        // Without its post-startup activities, which load its language servers
        Project project = open(dir, false, false);
        var settings = new ProjectLanguageServerSettings(project);
        var state = settings.getState();
        // By the id alone, as the shared file stores them
        state.myState.put(sharedId, new LanguageServerSettings.LanguageServerDefinitionSettings());
        state.myState.put(ideOnlyId, new LanguageServerSettings.LanguageServerDefinitionSettings());

        settings.loadState(state);

        assertNull("not before the language servers of the project are loaded",
                settings.getState().myState.get(sharedId).getServerName());
        assertNull(settings.getState().myState.get(ideOnlyId).getServerName());
        load(project);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        PlatformTestUtil.waitWithEventsDispatching("the settings must remember the language server of the IDE alone",
                () -> settings.getState().myState.get(ideOnlyId).getServerName() != null, 30);
        assertNotNull(serverOf(project, sharedId));
        assertNull("the settings of the language server of the project don't get the name of that of the IDE",
                settings.getState().myState.get(sharedId).getServerName());
        assertEquals("those of a language server of the IDE alone do, once the project has loaded", "IDE server",
                settings.getState().myState.get(ideOnlyId).getServerName());
    }

    public void testTheSettingsOfAnUntrustedProjectRememberNoLanguageServerOfTheIde() throws IOException {
        Path dir = newProjectDir();
        String sharedId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", sharedId, "Shared server", "server");
        addIdeServer(sharedId, "Copied server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var settings = new ProjectLanguageServerSettings(project);
        var state = settings.getState();
        state.myState.put(sharedId, new LanguageServerSettings.LanguageServerDefinitionSettings());

        settings.loadState(state);
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();

        assertNull("the language server which the project shares may have the id, which isn't loaded",
                settings.getState().myState.get(sharedId).getServerName());

        // Trusted later, from the notification, which loads the language server of the project
        TrustedProjects.setProjectTrusted(dir, true);
        var loader = ProjectServersLoader.getInstance(project);
        loader.trust();
        PlatformTestUtil.waitWithEventsDispatching("the language servers of the project must load once it is trusted",
                () -> serverOf(project, sharedId) != null, 30);
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
        assertNull("nor once it loaded",
                settings.getState().myState.get(sharedId).getServerName());
    }

    public void testAProjectNoLongerTrustedLoadsNoChangeOfItsFolder() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        var loader = ProjectServersLoader.getInstance(project);
        var reloads = countReloads(project, getTestRootDisposable());
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());
        TrustedProjects.setProjectTrusted(dir, false);

        writeLanguageServer(dir, "server", serverId, "Shared server", "server --pulled");
        refreshItsFolder(project);
        assertTrue(loader.flushChanges());
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("nothing must load in a project which is no longer trusted", 0, reloads.get());
        assertEquals("what loaded stays", LoadState.LOADED, waitLoaded(project));
        assertSame(server, serverOf(project, serverId));
        assertEquals("server", server.getCommandLine());
        assertEquals(List.of(Level.INFO), logs.stream()
                .filter(record -> record.getMessage().startsWith("The project '" + project.getName() + "' is no "
                        + "longer trusted: the changes of .lsp4ij aren't loaded"))
                .map(LogRecord::getLevel)
                .toList());

        // Trusted again: the next change loads, also of another folder, with the change which wasn't loaded, as each
        // load reads all of .lsp4ij
        TrustedProjects.setProjectTrusted(dir, true);
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other server", "other");
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertNotNull(serverOf(project, otherId));
        assertSame(server, serverOf(project, serverId));
        assertEquals("the change made while the project wasn't trusted must load with it", "server --pulled",
                server.getCommandLine());
    }

    public void testTrustLostDuringALoadOfChangesKeepsWhatLoadedAndTheNextChangeLoadsOnceTrustedAgain()
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        var loader = ProjectServersLoader.getInstance(project);
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());
        loader.setTestHook(step -> {
            if (ProjectServersLoader.SUBMIT_STEP.equals(step)) {
                // After the load began
                TrustedProjects.setProjectTrusted(dir, false);
            }
        });

        writeLanguageServer(dir, "server", serverId, "Shared server", "server --revoked");
        refreshItsFolder(project);

        assertEquals("what loaded stays", LoadState.LOADED, loadTheChanges(project));
        assertSame(server, serverOf(project, serverId));
        assertEquals("server", server.getCommandLine());
        assertEquals(List.of(Level.INFO), logs.stream()
                .filter(record -> record.getMessage().equals("The project '" + project.getName() + "' is no longer "
                        + "trusted: the changes of .lsp4ij which it read aren't registered"))
                .map(LogRecord::getLevel)
                .toList());

        // Trusted again
        loader.setTestHook(null);
        TrustedProjects.setProjectTrusted(dir, true);
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --trusted");
        // Of the length of the text which the revoked change wrote
        touch(dir.resolve(".lsp4ij").resolve("lsp").resolve("server").resolve("template.json"));
        refreshItsFolder(project);

        assertEquals("the next change must load", LoadState.LOADED, loadTheChanges(project));
        assertSame(server, serverOf(project, serverId));
        assertEquals("server --trusted", server.getCommandLine());
    }

    public void testALoadOfChangesWhichFailsIsToldOnceForEachReasonWithAnotherTry() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        var loader = ProjectServersLoader.getInstance(project);
        var reason = new AtomicReference<>("The load failed");
        loader.setTestHook(step -> {
            String failure = reason.get();
            if (ProjectServersLoader.RELOAD_STEP.equals(step) && failure != null) {
                throw new IllegalStateException(failure);
            }
        });
        List<Throwable> errors = recordErrors();

        writeLanguageServer(dir, "server", serverId, "Shared server", "server --first");
        refreshItsFolder(project);
        var failed = flushTheChanges(project);

        assertEquals("The load failed", causeOf(failed).getMessage());
        assertEquals(1, errors.size());
        var told = waitForNotification("the load which failed must be told");
        assertEquals(NotificationType.ERROR, told.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.reload.failed", "The load failed"),
                told.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.load.failed.retry")),
                told.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals("server", server.getCommandLine());

        // The same reason again
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --second");
        refreshItsFolder(project);
        flushTheChanges(project);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("the same reason must be told once", List.of(told), notifications);
        assertFalse(told.isExpired());

        // Another reason
        reason.set("Another failure");
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --third");
        refreshItsFolder(project);
        flushTheChanges(project);

        waitForNotifications(2);
        var other = notifications.get(1);
        assertTrue(told.isExpired());
        assertEquals(LanguageServerBundle.message("language.server.project.reload.failed", "Another failure"),
                other.getContent());

        // A load which succeeds
        reason.set(null);
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --fourth");
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertEquals("server --fourth", server.getCommandLine());
        assertTrue("the failure must expire once a load succeeds", other.isExpired());

        // Try Again, which loads all of .lsp4ij, as the load of the project
        reason.set("A third failure");
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --fifth");
        refreshItsFolder(project);
        flushTheChanges(project);
        waitForNotifications(3);
        var third = notifications.get(2);
        reason.set(null);
        fire(third, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertSame(server, serverOf(project, serverId));
        assertEquals("server --fifth", server.getCommandLine());
        assertTrue(third.isExpired());
        assertEquals(3, notifications.size());
    }

    public void testChangesDuringTheLoadOfTheProjectLoadOnceItIsDone() throws Exception {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        var reloads = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.RELOAD_STEP.equals(step)) {
                reloads.incrementAndGet();
            } else if (ProjectServersLoader.SUBMIT_STEP.equals(step) && entered.getCount() > 0) {
                // The load of the project, once it watches .lsp4ij, before it reads it
                entered.countDown();
                try {
                    assertTrue(release.await(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        // Before the project closes, which waits for the load
        Disposer.register(projectsLifetime, release::countDown);
        var started = ApplicationManager.getApplication().executeOnPooledThread(loader::load);
        PlatformTestUtil.waitWithEventsDispatching("the load must start", () -> entered.getCount() == 0,
                IN_MEMORY_TIMEOUT_SECONDS);

        // As the refreshes of a pull during the load
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --pulled");
        loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/server")));
        loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/other")));
        loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/server")));
        assertEquals("the changes must wait for the load", 0, reloads.get());
        release.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the changes must load once the load is done",
                () -> started.isDone() && reloads.get() >= 1 && loader.whenLoaded().isDone(),
                IN_MEMORY_TIMEOUT_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("the changes which came during the load must load once, together", 1, reloads.get());
        assertEquals(LoadState.LOADED, loader.whenLoaded().join());
        var server = serverOf(project, serverId);
        assertNotNull(server);
        assertEquals("server --pulled", server.getCommandLine());
    }

    public void testAFolderCreatedAsTheProjectOpensLoads() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.ABSENT_STEP.equals(step)) {
                // A pull, once the load found no .lsp4ij
                try {
                    writeLanguageServer(dir, "server", serverId, "Shared server", "server");
                } catch (IOException e) {
                    throw new UncheckedIOException(e);
                }
            }
        });

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull("the folder created as the project opened must load", serverOf(project, serverId));
    }

    public void testAProjectWhichClosesWithChangesToLoadLoadsNone() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var loader = ProjectServersLoader.getInstance(project);
        var reloads = countReloads(project, getTestRootDisposable());
        List<Throwable> errors = recordErrors();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --pulled");
        refreshItsFolder(project);
        assertTrue(loader.hasPendingChanges());

        close(project);
        loader.flushChanges();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(0, reloads.get());
        assertEquals(List.of(), errors);
    }

    public void testAProjectWhichClosesDuringALoadOfChangesEndsIt() throws Exception {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var loader = ProjectServersLoader.getInstance(project);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.SUBMIT_STEP.equals(step) && entered.getCount() > 0) {
                entered.countDown();
                try {
                    assertTrue(release.await(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        });
        // Before the project closes, which waits for the load
        Disposer.register(projectsLifetime, release::countDown);
        List<Throwable> errors = recordErrors();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --pulled");
        refreshItsFolder(project);
        var flushed = ApplicationManager.getApplication().executeOnPooledThread(loader::flushChanges);
        PlatformTestUtil.waitWithEventsDispatching("the load of the changes must start", () -> entered.getCount() == 0,
                IN_MEMORY_TIMEOUT_SECONDS);
        var loaded = loader.whenLoaded();

        close(project);
        release.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the load must end", () -> flushed.isDone() && loaded.isDone(),
                IN_MEMORY_TIMEOUT_SECONDS);
        assertInstanceOf(causeOf(loaded), CancellationException.class);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of(), errors);
    }

    public void testAFolderWithTheIdOfALanguageServerOfAPluginIsToldOnceUntilItHasAnother() throws IOException {
        // A language server of a plugin whose id is a UUID, as the id of a folder is
        var pluginServer = new MockLanguageServerDefinition(UUID.randomUUID().toString(), true);
        var registry = LanguageServersRegistry.getInstance();
        Project fixtureProject = myFixture.getProject();
        registry.addServerDefinition(fixtureProject, pluginServer, List.of());
        try {
            Path dir = newProjectDir();
            writeLanguageServer(dir, "plugin", pluginServer.getId(), "Shared server", "server");
            Project project = openAndListen(dir);
            assertEquals(LoadState.LOADED, waitLoaded(project));
            assertNull(serverOf(project, pluginServer.getId()));
            var told = waitForNotification("the refused folder must be told");
            assertEquals(ProjectServersLoader.FOLDER_NAME + "/lsp/plugin", told.getTitle());
            assertEquals(LanguageServerBundle.message("language.server.project.plugin.id.refused", "Shared server",
                    "plugin", StringUtil.escapeXmlEntities(pluginServer.getDisplayName())), told.getContent());

            // Another change of the folder, which keeps the id
            write(dir.resolve(".lsp4ij").resolve("lsp").resolve("plugin").resolve("settings.json"),
                    "{\"changed\": 1}");
            refreshItsFolder(project);
            assertEquals(LoadState.LOADED, loadTheChanges(project));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertEquals("the refused folder must be told once", List.of(told), notifications);
            assertFalse(told.isExpired());

            // An id of its own
            String ownId = UUID.randomUUID().toString();
            writeLanguageServer(dir, "plugin", ownId, "Shared server", "server");
            refreshItsFolder(project);
            assertEquals(LoadState.LOADED, loadTheChanges(project));

            assertNotNull(serverOf(project, ownId));
            assertTrue("the notification must expire once the folder has an id of its own", told.isExpired());
            assertEquals(List.of(told), notifications);
        } finally {
            registry.removeServerDefinition(fixtureProject, pluginServer);
        }
    }

    public void testAFolderWithoutATemplateIsNoServerAndOneWithFilesOfAServerIsTold() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        write(lsp.resolve("notes").resolve("README.md"), "Notes");
        write(lsp.resolve("settings-only").resolve("Settings.json"), "{}");
        // A file named as the template in another case, which isn't the template
        Path upper = lsp.resolve("upper").resolve("Template.json");
        write(upper, "{\"name\": \"Upper\"}");
        write(dir.resolve(".lsp4ij").resolve("dap").resolve("empty").resolve("launch.json"), "{}");
        write(dir.resolve(".lsp4ij").resolve("dap").resolve("notes").resolve("launch.txt"), "Notes");
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals(List.of(serverId), ProjectLanguageServers.getInstance(project).getServerDefinitions().stream()
                .map(LanguageServerDefinition::getId)
                .toList());
        assertEquals(List.of(), ProjectDebugAdapters.getInstance(project).getDebugAdapterServers().stream().toList());
        waitForNotifications(3);
        assertEquals("a folder without anything of a server is no server, which isn't told",
                List.of(".lsp4ij/lsp/settings-only", ".lsp4ij/lsp/upper", ".lsp4ij/dap/empty"),
                notifications.stream().map(Notification::getTitle).toList());
        for (var notification : notifications) {
            assertEquals("the folder may not be a server", NotificationType.WARNING, notification.getType());
        }
        var settingsOnly = notificationTitled(".lsp4ij/lsp/settings-only");
        assertEquals(LanguageServerBundle.message("language.server.project.folder.template.missing",
                ".lsp4ij/lsp/settings-only"), settingsOnly.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.folder.read.failed.show")),
                settingsOnly.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.template.missing",
                ".lsp4ij/dap/empty"), notificationTitled(".lsp4ij/dap/empty").getContent());
        var ofUpper = notificationTitled(".lsp4ij/lsp/upper");
        assertEquals(LanguageServerBundle.message("language.server.project.folder.template.case", ".lsp4ij/lsp/upper",
                "Template.json"), ofUpper.getContent());
        assertEquals("the file in another case", List.of(LanguageServerBundle.message(
                        "language.server.project.folder.read.failed.open")),
                ofUpper.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals("logged once per folder", 3, logs.stream()
                .filter(record -> record.getLevel() == Level.WARNING)
                .count());

        // Open File
        fire(ofUpper, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        assertTrue(FileEditorManager.getInstance(project).isFileOpen(findFile(upper)));
    }

    public void testAnUntrustedProjectWhoseFoldersHaveNoTemplateTellsNothing() throws IOException {
        Path dir = newProjectDir();
        // A file named as the template in another case, which the scan wouldn't load, also where the file system
        // ignores the case
        write(dir.resolve(".lsp4ij").resolve("lsp").resolve("upper").resolve("Template.json"), "{\"name\": \"Upper\"}");
        write(dir.resolve(".lsp4ij").resolve("dap").resolve("empty").resolve("launch.json"), "{}");
        TrustedProjects.setProjectTrusted(dir, false);

        Project project = openAndListen(dir);

        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("no server waits for the trust", List.of(), notifications);
    }

    public void testAnUntrustedProjectCountsAFolderWhoseFilesCantBeListed() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "a-server", UUID.randomUUID().toString(), "Shared server", "server");
        Path locked = dir.resolve(".lsp4ij").resolve("lsp").resolve("locked");
        write(locked.resolve("template.json"), "{\"name\": \"Locked\"}");
        TrustedProjects.setProjectTrusted(dir, false);
        if (!locked.toFile().setReadable(false) || Files.isReadable(locked)) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        try {
            Project project = openAndListen(dir);

            assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
            var notification = waitForNotification("the servers which aren't loaded must be told");
            assertEquals("the folder which can't be listed may be a server", LanguageServerBundle.message(
                    "language.server.project.not.trusted.lsp", 2), notification.getContent());
        } finally {
            assertTrue(locked.toFile().setReadable(true));
        }
    }

    public void testAnUntrustedProjectWhoseFolderOfAKindCantBeListedTellsItsServersWithoutACount() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "a-server", UUID.randomUUID().toString(), "Shared server", "server");
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        TrustedProjects.setProjectTrusted(dir, false);
        if (!lsp.toFile().setReadable(false) || Files.isReadable(lsp)) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        try {
            Project project = openAndListen(dir);

            assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
            var notification = waitForNotification("the servers which may be there must be told, as its action is the "
                    + "only one which would load them");
            assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.title.lsp"),
                    notification.getTitle());
            assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.lsp.uncounted"),
                    notification.getContent());
            assertEquals(List.of(LanguageServerBundle.message("language.server.project.not.trusted.trust"),
                            LanguageServerBundle.message("language.server.project.not.trusted.settings")),
                    notification.getActions().stream().map(AnAction::getTemplateText).toList());
        } finally {
            assertTrue(lsp.toFile().setReadable(true));
        }
    }

    public void testAnUntrustedProjectWithDebugAdaptersAndAFolderOfLanguageServersWhichCantBeListedTellsBoth()
            throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "a-server", UUID.randomUUID().toString(), "Shared server", "server");
        writeDebugAdapter(dir, "a-adapter", UUID.randomUUID().toString(), "Shared adapter");
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        TrustedProjects.setProjectTrusted(dir, false);
        if (!lsp.toFile().setReadable(false) || Files.isReadable(lsp)) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        try {
            Project project = openAndListen(dir);

            assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
            var notification = waitForNotification("the servers which aren't loaded must be told");
            assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.title.both"),
                    notification.getTitle());
            assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.both.uncounted"),
                    notification.getContent());
        } finally {
            assertTrue(lsp.toFile().setReadable(true));
        }
    }

    public void testAFolderWhoseFilesCantBeListedIsToldAndTheOthersLoad() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a-server", serverId, "Shared server", "server");
        Path locked = dir.resolve(".lsp4ij").resolve("lsp").resolve("locked");
        write(locked.resolve("template.json"), "{\"name\": \"Locked\"}");
        if (!locked.toFile().setReadable(false) || Files.isReadable(locked)) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        try {
            Project project = openAndListen(dir);

            assertEquals(LoadState.LOADED, waitLoaded(project));
            assertEquals(List.of(serverId), ProjectLanguageServers.getInstance(project).getServerDefinitions().stream()
                    .map(LanguageServerDefinition::getId)
                    .toList());
            var notification = waitForNotification("the folder which can't be read may be a server, which must be told");
            assertEquals(".lsp4ij/lsp/locked", notification.getTitle());
            assertEquals(NotificationType.ERROR, notification.getType());
            // As the file system tells why
            String reason = notification.getContent().substring(LanguageServerBundle.message(
                    "language.server.project.folder.unloadable", ".lsp4ij/lsp/locked", "").length());
            assertEquals(LanguageServerBundle.message("language.server.project.folder.unloadable", ".lsp4ij/lsp/locked",
                    reason), notification.getContent());
            assertTrue(reason, reason.startsWith("AccessDeniedException: ") && reason.endsWith("locked"));
            assertEquals(List.of(LanguageServerBundle.message("language.server.project.folder.read.failed.show")),
                    notification.getActions().stream().map(AnAction::getTemplateText).toList());
        } finally {
            assertTrue(locked.toFile().setReadable(true));
        }
    }

    public void testAFolderOfServersNamedInAnotherCaseIsNoFolderOfServers() throws IOException {
        Path dir = newProjectDir();
        write(dir.resolve(".lsp4ij").resolve("LSP").resolve("upper").resolve("template.json"),
                "{\"name\": \"Upper\"}");
        TrustedProjects.setProjectTrusted(dir, false);

        Project project = openAndListen(dir);

        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("no server waits for the trust, also where the file system ignores the case", List.of(),
                notifications);
    }

    public void testAFolderOfServersNamedInAnotherCaseIsTold() throws IOException {
        Path dir = newProjectDir();
        write(dir.resolve(".lsp4ij").resolve("LSP").resolve("upper").resolve("template.json"),
                "{\"name\": \"Upper\"}");
        write(dir.resolve(".lsp4ij").resolve("Dap").resolve("upper").resolve("template.json"),
                "{\"name\": \"Upper\"}");
        // A file, which is no folder of servers
        write(dir.resolve(".lsp4ij").resolve("LSP.json"), "{}");
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var servers = ProjectLanguageServers.getInstanceIfCreated(project);
        assertTrue(servers == null || servers.getServerDefinitions().isEmpty());
        waitForNotifications(2);
        var lsp = notificationTitled(".lsp4ij/LSP");
        assertEquals(NotificationType.WARNING, lsp.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.kind.case", ".lsp4ij/LSP",
                ".lsp4ij/lsp"), lsp.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.folder.read.failed.show")),
                lsp.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.kind.case", ".lsp4ij/Dap",
                ".lsp4ij/dap"), notificationTitled(".lsp4ij/Dap").getContent());
        assertEquals(List.of(".lsp4ij/LSP of the project '" + project.getName() + "': .lsp4ij/LSP isn't loaded: LSP4IJ "
                        + "reads only the folder .lsp4ij/lsp, of that exact name. Rename it to load its servers.",
                        ".lsp4ij/Dap of the project '" + project.getName() + "': .lsp4ij/Dap isn't loaded: LSP4IJ "
                        + "reads only the folder .lsp4ij/dap, of that exact name. Rename it to load its servers."),
                logs.stream()
                        .filter(record -> record.getLevel() == Level.WARNING)
                        .map(LogRecord::getMessage)
                        .toList());
    }

    public void testAFolderWhichFailsToTellItLoadedWithTheIdOfItsNameLoads() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        writeLanguageServer(dir, "c-server", serverId, "Copy", "server");
        Project project = openListening(dir);
        var failure = new IllegalStateException("The notification failed");
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if (("lsp/c-server" + ProjectServersLoader.DUPLICATE_STEP).equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, LanguageServerFolderReader.folderId("c-server")));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("the folder loaded: it isn't told as one which couldn't", List.of(), notifications);
        assertEquals(List.of(failure), errors);
    }

    public void testAProjectWhoseBaseIsTheHomeOfTheUserSharesNothing() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        // As the installers of LSP4IJ install a language server in the home of the user
        writeLanguageServer(dir, "installed", serverId, "Installed server", "server");
        Project project = openListening(dir);

        // Around the load alone, as the IDE takes paths of its own from the home of the user, once
        System.setProperty("user.home", dir.toString());
        try {
            ProjectServersLoader.getInstance(project).load();
        } finally {
            System.setProperty("user.home", userHome);
        }

        assertEquals(LoadState.NONE, waitLoaded(project));

        var servers = ProjectLanguageServers.getInstanceIfCreated(project);
        assertTrue("no language server of the home of the user must be registered",
                servers == null || servers.getServerDefinitions().isEmpty());
    }

    public void testTheCopyOfAFolderLoadsWithTheIdOfItsNameWhichItsNotificationWrites() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        // A copy made by hand, whose name comes later
        writeLanguageServer(dir, "c-server", serverId, "Copy", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var servers = ProjectLanguageServers.getInstance(project);
        var original = servers.getServerDefinition(serverId);
        assertNotNull(original);
        assertEquals("the first folder, by its name, keeps the id", "Original", original.getDisplayName());
        String copyId = LanguageServerFolderReader.folderId("c-server");
        var copy = servers.getServerDefinition(copyId);
        assertNotNull("the copy must load with the id of its name", copy);
        assertEquals("Copy", copy.getDisplayName());
        assertEquals(dir.resolve(".lsp4ij").resolve("lsp").resolve("c-server"), copy.getFolder());
        var notification = waitForNotification("the copy must be told");
        assertEquals(NotificationType.WARNING, notification.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.duplicate.id", "c-server", "b-server", "Copy"),
                notification.getContent());

        // Write New Id
        fire(notification, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        Path template = dir.resolve(".lsp4ij").resolve("lsp").resolve("c-server").resolve("template.json");
        assertEquals(copyId, idOf(awaitOnDisk(template, text -> text != null && text.contains(copyId),
                "the id must be written")));
        assertTrue("the notification must expire once the id is written", notification.isExpired());
        assertSame(copy, servers.getServerDefinition(copyId));
        assertEquals(1, notifications.size());
    }

    public void testWriteNewIdOfACopyWritesItsIdOnly() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        Path folder = dir.resolve(".lsp4ij").resolve("lsp").resolve("c-server");
        // A copy made by hand, with comments, the formatting of its author, and the id of a template, which the write
        // of its id keeps as they are
        String copy = """
                // The copy of the original, for a teammate
                {
                  "templateId" : "team-template",   /* of the template of the team */
                  "name" : "Copy",
                  "id" : "%s",
                  # the command
                  "programArgs" : {"default": "server"},
                  "fileTypeMappings" : [{"fileType": {"patterns": ["%s"]}}]
                }
                """.formatted(serverId, PATTERN);
        write(folder.resolve("template.json"), copy);
        // The settings of a base without its template.json, which the reader reads as no base, and which a write of the
        // model would delete as those of a base which the language server no longer has
        write(folder.resolve("base").resolve("settings.json"), "{\"trace\": true}");
        var read = FolderRevision.readFromDisk(folder, FolderRevision.Format.LANGUAGE_SERVER);
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        String copyId = LanguageServerFolderReader.folderId("c-server");
        var server = serverOf(project, copyId);
        assertNotNull(server);
        assertNull(server.getModel().templateBase());
        var notification = waitForNotification("the copy must be told");

        // Write New Id
        fire(notification, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        assertTrue("the notification must expire once the id is written", notification.isExpired());
        assertEquals("and only the value of its id, in its text", copy.replace(serverId, copyId),
                awaitOnDisk(folder.resolve("template.json"), text -> text != null && text.contains(copyId),
                        "the id must be written"));
        var written = FolderRevision.readFromDisk(folder, FolderRevision.Format.LANGUAGE_SERVER);
        assertEquals("only template.json changes", withoutTemplate(read), withoutTemplate(written));
        assertEquals(written, server.getRevision());
        assertEquals("team-template", server.getModel().templateId());
    }

    public void testWriteNewIdOfACopyOfADebugAdapterWritesItsIdOnly() throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "a-adapter", adapterId, "Original");
        writeDebugAdapter(dir, "b-adapter", adapterId, "Copy");
        Path folder = dir.resolve(".lsp4ij").resolve("dap").resolve("b-adapter");
        // A copy made by hand, with comments, without the id of a template, which the write of its id doesn't add
        String copy = """
                {
                    // The copy of the original
                    "name": "Copy", "id": "%s",
                    "launch": {"default": "adapter"} /* its command */
                }
                """.formatted(adapterId);
        write(folder.resolve("template.json"), copy);
        // A debug configuration of a base without its template.json, which the reader reads as no base, and which a
        // write of the model would delete as one of a base which the debug adapter no longer has
        write(folder.resolve("base").resolve("launch.json"), "{\"name\": \"Base\", \"request\": \"launch\"}");
        var read = FolderRevision.readFromDisk(folder, FolderRevision.Format.DEBUG_ADAPTER);
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        String copyId = DebugAdapterFolderReader.folderId("b-adapter");
        var adapter = adapterOf(project, copyId);
        assertNotNull(adapter);
        assertNull(adapter.getModel().templateBase());
        var notification = waitForNotification("the copy must be told");

        // Write New Id
        fire(notification, DAPBundle.message("dap.project.duplicate.id.write"));

        assertTrue("the notification must expire once the id is written", notification.isExpired());
        assertEquals("and only the value of its id, in its text", copy.replace(adapterId, copyId),
                awaitOnDisk(folder.resolve("template.json"), text -> text != null && text.contains(copyId),
                        "the id must be written"));
        var written = FolderRevision.readFromDisk(folder, FolderRevision.Format.DEBUG_ADAPTER);
        assertEquals("only template.json changes", withoutTemplate(read), withoutTemplate(written));
        assertEquals(written, adapter.getRevision());
    }

    public void testTheNotificationOfACopyWhoseIdCantBeWrittenTellsWhyAndStays() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        writeLanguageServer(dir, "c-server", serverId, "Copy", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        String copyId = LanguageServerFolderReader.folderId("c-server");
        var copy = serverOf(project, copyId);
        assertNotNull(copy);
        var notification = waitForNotification("the copy must be told");
        Path templatePath = dir.resolve(".lsp4ij").resolve("lsp").resolve("c-server").resolve("template.json");
        VirtualFile template = findFile(templatePath);
        var documents = FileDocumentManager.getInstance();
        Document document = documents.getDocument(template);
        assertNotNull(document);
        try {
            // A change which the user didn't save, which the write doesn't overwrite
            WriteCommandAction.runWriteCommandAction(project, () -> document.setText(
                    document.getText().replace("Copy", "Renamed in the editor")));

            // Write New Id
            fire(notification, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

            waitForNotifications(2);
            var failure = notifications.get(1);
            assertEquals("unsaved changes are no error", NotificationType.WARNING, failure.getType());
            assertEquals(LanguageServerBundle.message("language.server.project.write.failed.unsaved",
                    copy.getFolder(), template.getPresentableUrl()), failure.getContent());
            assertFalse("the notification must stay, for another try", notification.isExpired());
            assertEquals("the id isn't written", serverId, JsonParser.parseString(Files.readString(templatePath))
                    .getAsJsonObject().get("id").getAsString());
        } finally {
            documents.reloadFromDisk(document);
        }

        // Write New Id again, once the change is discarded
        fire(notification, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        assertTrue(notification.isExpired());
        // Written through the document of the file, which the IDE may save to disk in the background, as 2026.3 does
        ProjectServerTestSupport.assertRevisionOnDisk(copy.getRevision(), templatePath.getParent(),
                FolderRevision.Format.LANGUAGE_SERVER);
        assertEquals(copyId, JsonParser.parseString(Files.readString(templatePath)).getAsJsonObject().get("id")
                .getAsString());
        assertEquals(2, notifications.size());
    }

    public void testTheServersOfTheProjectLoadWithTheRevisionsOfTheirFolders() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        writeLanguageServer(dir, "c-server", serverId, "Copy", "server");
        Path server = dir.resolve(".lsp4ij").resolve("lsp").resolve("b-server");
        // A file of base/, line separators of Windows, and a file which isn't one of the folder
        write(server.resolve("base").resolve("template.json"), Files.readString(server.resolve("template.json")));
        write(server.resolve("settings.json"), "{\r\n  \"trace\": true\r\n}\r\n");
        write(server.resolve("README.md"), "Not read");
        writeDebugAdapter(dir, "adapter", adapterId, "Adapter");
        Path adapter = dir.resolve(".lsp4ij").resolve("dap").resolve("adapter");
        write(adapter.resolve("launch.Remote.json"), "{\"name\": \"Remote\", \"request\": \"launch\"}");
        write(adapter.resolve("README.md"), "Not read");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var serverRevision = FolderRevision.readFromDisk(server, FolderRevision.Format.LANGUAGE_SERVER);
        assertEquals(Set.of("base/template.json", "settings.json", "template.json"), serverRevision.files().keySet());
        assertEquals(serverRevision, Objects.requireNonNull(serverOf(project, serverId)).getRevision());
        // Loaded with the id of its name: the revision of its folder, with the id which the folder has
        var copy = Objects.requireNonNull(serverOf(project, LanguageServerFolderReader.folderId("c-server")));
        assertEquals(FolderRevision.readFromDisk(copy.getFolder(), FolderRevision.Format.LANGUAGE_SERVER),
                copy.getRevision());
        var adapterRevision = FolderRevision.readFromDisk(adapter, FolderRevision.Format.DEBUG_ADAPTER);
        assertEquals(Set.of("launch.Remote.json", "launch.json", "template.json"), adapterRevision.files().keySet());
        assertEquals(adapterRevision, Objects.requireNonNull(adapterOf(project, adapterId)).getRevision());
    }

    public void testAFolderChangedOnDiskAsItLoadsKeepsTheRevisionWhichItsModelWasReadFrom() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Server", "server");
        writeDebugAdapter(dir, "adapter", adapterId, "Adapter");
        Path server = dir.resolve(".lsp4ij").resolve("lsp").resolve("server");
        Path adapter = dir.resolve(".lsp4ij").resolve("dap").resolve("adapter");
        var serverRead = FolderRevision.readFromDisk(server, FolderRevision.Format.LANGUAGE_SERVER);
        var adapterRead = FolderRevision.readFromDisk(adapter, FolderRevision.Format.DEBUG_ADAPTER);
        Project project = openListening(dir);
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            // Once the folders are read, before each is registered: a change on disk, as by a git pull
            try {
                switch (step) {
                    case "lsp/server" -> writeLanguageServer(dir, "server", serverId, "Changed on disk", "server");
                    case "dap/adapter" -> writeDebugAdapter(dir, "adapter", adapterId, "Changed on disk");
                    default -> {
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var definition = Objects.requireNonNull(serverOf(project, serverId));
        assertEquals("the model is the one which was read", "Server", definition.getDisplayName());
        assertEquals("and so is its revision", serverRead, definition.getRevision());
        var debugAdapter = Objects.requireNonNull(adapterOf(project, adapterId));
        assertEquals("Adapter", debugAdapter.getDisplayName());
        assertEquals(adapterRead, debugAdapter.getRevision());

        // The first write of each, as an Apply of its settings, doesn't write over the change
        assertEquals(ProjectLanguageServers.WriteResult.FAILED,
                ProjectLanguageServers.getInstance(project).write(definition, definition.getModel()));
        assertEquals(ProjectDebugAdapters.WriteResult.FAILED,
                ProjectDebugAdapters.getInstance(project).write(debugAdapter, debugAdapter.getModel()));

        waitForNotifications(2);
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.write.failed.changed", server),
                        LanguageServerBundle.message("language.server.project.write.failed.changed", adapter)),
                notifications.stream().map(Notification::getContent).toList());
        assertTrue(notifications.stream().allMatch(notification -> notification.getType() == NotificationType.ERROR));
        assertEquals("Changed on disk", nameIn(server));
        assertEquals("Changed on disk", nameIn(adapter));
    }

    public void testWriteNewIdOfACopyChangedOnDiskSinceItLoadedTellsItChangedAndStays() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        writeLanguageServer(dir, "c-server", serverId, "Copy", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var copy = serverOf(project, LanguageServerFolderReader.folderId("c-server"));
        assertNotNull(copy);
        var notification = waitForNotification("the copy must be told");
        // Since the folder loaded, as by a git pull, which the VFS has seen
        writeLanguageServer(dir, "c-server", serverId, "Renamed on disk", "server");
        VfsUtil.markDirtyAndRefresh(false, true, true, findFile(copy.getFolder()));

        // Write New Id
        fire(notification, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        waitForNotifications(2);
        var failure = notifications.get(1);
        assertEquals(NotificationType.ERROR, failure.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.write.failed.changed", copy.getFolder()),
                failure.getContent());
        assertFalse("the notification must stay", notification.isExpired());
        assertEquals("the id isn't written", serverId, idIn(copy.getFolder()));
        assertEquals("nor is the change written over", "Renamed on disk", nameIn(copy.getFolder()));
    }

    public void testAFolderWithTheIdOfItsNameKeepsItFromACopyWhoseNameComesFirst() throws IOException {
        Path dir = newProjectDir();
        String ownId = LanguageServerFolderReader.folderId("foo2");
        // A copy whose id was written: the id of its name
        writeLanguageServer(dir, "foo2", ownId, "Written", "server");
        // A copy of that one, whose name comes first
        writeLanguageServer(dir, "foo1", ownId, "Copy of the written one", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var servers = ProjectLanguageServers.getInstance(project);
        var written = servers.getServerDefinition(ownId);
        assertNotNull(written);
        assertEquals("the folder whose id is the one of its name keeps it", "Written", written.getDisplayName());
        var copy = servers.getServerDefinition(LanguageServerFolderReader.folderId("foo1"));
        assertNotNull("the copy must load with the id of its own name", copy);
        assertEquals("Copy of the written one", copy.getDisplayName());
        var notification = waitForNotification("the copy must be told");
        assertEquals(LanguageServerBundle.message("language.server.project.duplicate.id", "foo1", "foo2",
                "Copy of the written one"), notification.getContent());
    }

    public void testAFolderOfADebugAdapterWithTheIdOfItsNameKeepsItFromACopyWhoseNameComesFirst() throws IOException {
        Path dir = newProjectDir();
        String ownId = DebugAdapterFolderReader.folderId("foo2");
        writeDebugAdapter(dir, "foo2", ownId, "Written");
        writeDebugAdapter(dir, "foo1", ownId, "Copy of the written one");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var written = adapterOf(project, ownId);
        assertNotNull(written);
        assertEquals("the folder whose id is the one of its name keeps it", "Written", written.getDisplayName());
        var copy = adapterOf(project, DebugAdapterFolderReader.folderId("foo1"));
        assertNotNull("the copy must load with the id of its own name", copy);
        assertEquals("Copy of the written one", copy.getDisplayName());
        var notification = waitForNotification("the copy must be told");
        assertEquals(DAPBundle.message("dap.project.duplicate.id", "foo1", "foo2", "Copy of the written one"),
                notification.getContent());
    }

    public void testAFolderWhichCanTakeNeitherItsIdNorTheIdOfItsNameIsTold() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a", serverId, "A", "server");
        // A folder with the id which the name of the third one gives, as one which was renamed after its id was written
        writeLanguageServer(dir, "b", LanguageServerFolderReader.folderId("c"), "B", "server");
        writeLanguageServer(dir, "c", serverId, "C", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var servers = ProjectLanguageServers.getInstance(project);
        assertEquals(List.of("A", "B"), servers.getServerDefinitions().stream()
                .map(LanguageServerDefinition::getDisplayName)
                .toList());
        var notification = waitForNotification("the folder which isn't loaded must be told");
        assertEquals(NotificationType.ERROR, notification.getType());
        assertEquals(".lsp4ij/lsp/c", notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.id.taken", ".lsp4ij/lsp/c",
                ".lsp4ij/lsp/a", ".lsp4ij/lsp/b"), notification.getContent());

        // Open File, where its id is
        fire(notification, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        assertTrue(FileEditorManager.getInstance(project).isFileOpen(
                findFile(dir.resolve(".lsp4ij").resolve("lsp").resolve("c").resolve("template.json"))));
    }

    public void testAFolderKeepsItsIdFromACopyWhoseNameGivesIt() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a", serverId, "A", "server");
        // A copy of a, whose name gives the id which c, after it, has
        writeLanguageServer(dir, "b", serverId, "B", "server");
        // As a folder which was renamed after its id was written
        String bId = LanguageServerFolderReader.folderId("b");
        writeLanguageServer(dir, "c", bId, "C", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var servers = ProjectLanguageServers.getInstance(project);
        assertEquals(List.of("A", "C"), servers.getServerDefinitions().stream()
                .map(LanguageServerDefinition::getDisplayName)
                .toList());
        var c = servers.getServerDefinition(bId);
        assertNotNull(c);
        assertEquals("the folder which has the id keeps it", "C", c.getDisplayName());
        var notification = waitForNotification("the copy which isn't loaded must be told");
        assertEquals(".lsp4ij/lsp/b", notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.id.taken", ".lsp4ij/lsp/b",
                ".lsp4ij/lsp/a", ".lsp4ij/lsp/c"), notification.getContent());
    }

    public void testAFolderOfADebugAdapterKeepsItsIdFromACopyWhoseNameGivesIt() throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "a", adapterId, "A");
        writeDebugAdapter(dir, "b", adapterId, "B");
        String bId = DebugAdapterFolderReader.folderId("b");
        writeDebugAdapter(dir, "c", bId, "C");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals("A", Objects.requireNonNull(adapterOf(project, adapterId)).getDisplayName());
        assertEquals("the folder which has the id keeps it", "C",
                Objects.requireNonNull(adapterOf(project, bId)).getDisplayName());
        assertEquals(2, ProjectDebugAdapters.getInstance(project).getDebugAdapterServers().size());
        var notification = waitForNotification("the copy which isn't loaded must be told");
        assertEquals(".lsp4ij/dap/b", notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.id.taken", ".lsp4ij/dap/b",
                ".lsp4ij/dap/a", ".lsp4ij/dap/c"), notification.getContent());
    }

    public void testAFolderWithAFileWhichIsNotJsonIsNotLoadedAndTold() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "merged", serverId, "Merged", "server");
        Path settings = dir.resolve(".lsp4ij").resolve("lsp").resolve("merged").resolve("settings.json");
        write(settings, conflict());
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var servers = ProjectLanguageServers.getInstance(project);
        assertNull("the folder which can't be read must not be registered", servers.getServerDefinition(serverId));
        assertNotNull("the other folders must load", servers.getServerDefinition(otherId));
        var notification = waitForNotification("the file which isn't JSON must be told");
        assertEquals(NotificationType.ERROR, notification.getType());
        assertTrue(notification.getContent(), notification.getContent().startsWith(unreadable(
                ".lsp4ij/lsp/merged/settings.json")));

        // Open File
        fire(notification, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        assertTrue("the file must open", FileEditorManager.getInstance(project).isFileOpen(findFile(settings)));
    }

    public void testATemplateWhichIsNotJsonIsToldWithItsFile() throws IOException {
        Path dir = newProjectDir();
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        writeLanguageServer(dir, "merged-template", UUID.randomUUID().toString(), "Merged template", "server");
        Path template = lsp.resolve("merged-template").resolve("template.json");
        write(template, conflict());
        writeLanguageServer(dir, "merged-base", UUID.randomUUID().toString(), "Merged base", "server");
        Path base = lsp.resolve("merged-base").resolve("base").resolve("template.json");
        write(base, conflict());
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals(List.of(otherId), ProjectLanguageServers.getInstance(project).getServerDefinitions().stream()
                .map(LanguageServerDefinition::getId)
                .toList());
        waitForNotifications(2);
        var ofTemplate = notificationTitled(".lsp4ij/lsp/merged-template");
        assertTrue(ofTemplate.getContent(), ofTemplate.getContent().startsWith(unreadable(
                ".lsp4ij/lsp/merged-template/template.json")));
        var ofBase = notificationTitled(".lsp4ij/lsp/merged-base");
        assertTrue(ofBase.getContent(), ofBase.getContent().startsWith(unreadable(
                ".lsp4ij/lsp/merged-base/base/template.json")));

        // Open File, of each
        fire(ofTemplate, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        fire(ofBase, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        var editors = FileEditorManager.getInstance(project);
        assertTrue(editors.isFileOpen(findFile(template)));
        assertTrue(editors.isFileOpen(findFile(base)));
    }

    public void testADebugConfigurationWhichIsNotJsonIsToldWithItsFile() throws IOException {
        Path dir = newProjectDir();
        String brokenId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "broken", brokenId, "Broken");
        Path launch = dir.resolve(".lsp4ij").resolve("dap").resolve("broken").resolve("launch.json");
        write(launch, conflict());
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "other", adapterId, "Other");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNull("the folder which can't be read must not be registered", adapterOf(project, brokenId));
        assertNotNull("the debug adapter next to it must load", adapterOf(project, adapterId));
        var notification = waitForNotification("the debug configuration which isn't JSON must be told");
        assertEquals(".lsp4ij/dap/broken", notification.getTitle());
        assertTrue(notification.getContent(), notification.getContent().startsWith(unreadable(
                ".lsp4ij/dap/broken/launch.json")));
        fire(notification, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        assertTrue(FileEditorManager.getInstance(project).isFileOpen(findFile(launch)));
    }

    public void testATemplateWhichIsJsonButNoTemplateIsToldWithItsFolder() throws IOException {
        Path dir = newProjectDir();
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        write(lsp.resolve("number").resolve("template.json"), "{\"fileTypeMappings\": 5}");
        write(lsp.resolve("empty").resolve("template.json"), "");
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other", "server");
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals(List.of(otherId), ProjectLanguageServers.getInstance(project).getServerDefinitions().stream()
                .map(LanguageServerDefinition::getId)
                .toList());
        waitForNotifications(2);
        // Which file has the value isn't known: the notification names the folder, and selects it
        var number = notificationTitled(".lsp4ij/lsp/number");
        assertTrue(number.getContent(), number.getContent().startsWith(LanguageServerBundle.message(
                "language.server.project.folder.unloadable", ".lsp4ij/lsp/number", "template.json of number is invalid")));
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.folder.read.failed.show")),
                number.getActions().stream().map(AnAction::getTemplateText).toList());
        var empty = notificationTitled(".lsp4ij/lsp/empty");
        assertEquals(LanguageServerBundle.message("language.server.project.folder.unloadable", ".lsp4ij/lsp/empty",
                "template.json of empty is empty"), empty.getContent());
        // The error of the deserializer, which the error of the template wraps, is logged with its stack
        var logged = logs.stream()
                .map(LogRecord::getThrown)
                .filter(IOException.class::isInstance)
                .toList();
        assertEquals(logged.toString(), 1, logged.size());
        assertTrue(logged.get(0).getMessage(), logged.get(0).getMessage().startsWith("template.json of number"));
        assertNotNull(logged.get(0).getCause());
    }

    public void testAFolderWhichNeedsANewerLsp4ijIsToldSo() throws IOException {
        Path dir = newProjectDir();
        write(dir.resolve(".lsp4ij").resolve("lsp").resolve("newer").resolve("template.json"), """
                {"name": "Newer", "minLsp4ijVersion": "999.0.0", "programArgs": {"default": "server"}}""");
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, otherId));
        var notification = waitForNotification("the folder which needs a newer LSP4IJ must be told");
        String refusal = MinLsp4ijVersion.check("999.0.0", "The language server of newer");
        assertNotNull(refusal);
        assertEquals(LanguageServerBundle.message("language.server.project.folder.newer.lsp4ij", ".lsp4ij/lsp/newer",
                refusal), notification.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.folder.read.failed.show")),
                notification.getActions().stream().map(AnAction::getTemplateText).toList());
    }

    public void testAFolderWhoseRegistrationFailsIsToldAndTheOthersLoad() throws IOException {
        Path dir = newProjectDir();
        String firstId = UUID.randomUUID().toString();
        String failingId = UUID.randomUUID().toString();
        String lastId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a-server", firstId, "First", "server");
        writeLanguageServer(dir, "b-server", failingId, "Failing", "server");
        writeLanguageServer(dir, "c-server", lastId, "Last", "server");
        writeDebugAdapter(dir, "adapter", adapterId, "Adapter");
        Project project = openListening(dir);
        var failure = new IllegalStateException("The registration failed");
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if ("lsp/b-server".equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, firstId));
        assertNull(serverOf(project, failingId));
        assertNotNull("the folders after it must load", serverOf(project, lastId));
        assertNotNull(adapterOf(project, adapterId));
        var notification = waitForNotification("the folder which failed must be told");
        assertEquals(NotificationType.ERROR, notification.getType());
        assertEquals(".lsp4ij/lsp/b-server", notification.getTitle());
        assertEquals("told as a bug of LSP4IJ, as its files were read",
                LanguageServerBundle.message("language.server.project.folder.load.error", ".lsp4ij/lsp/b-server",
                        "The registration failed"), notification.getContent());
        assertEquals("logged as a bug", List.of(failure), errors);
    }

    public void testAFolderWhoseReadFailsWithABugIsToldAsOneAndTheOthersLoad() throws IOException {
        Path dir = newProjectDir();
        String firstId = UUID.randomUUID().toString();
        String failingId = UUID.randomUUID().toString();
        String lastId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a-server", firstId, "First", "server");
        writeLanguageServer(dir, "b-server", failingId, "Failing", "server");
        writeLanguageServer(dir, "c-server", lastId, "Last", "server");
        Project project = openListening(dir);
        // As a bug of the reader, whose template managers give what the files have wrong as an IOException
        var failure = new IllegalStateException("The read failed");
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if (("lsp/b-server" + ProjectServersLoader.READ_STEP).equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, firstId));
        assertNull(serverOf(project, failingId));
        assertNotNull("the folders after it must load", serverOf(project, lastId));
        var notification = waitForNotification("the folder which failed must be told");
        assertEquals(NotificationType.ERROR, notification.getType());
        assertEquals(".lsp4ij/lsp/b-server", notification.getTitle());
        assertEquals("its files aren't blamed", LanguageServerBundle.message("language.server.project.folder.load.error",
                ".lsp4ij/lsp/b-server", "The read failed"), notification.getContent());
        assertEquals("logged as a bug", List.of(failure), errors);
    }

    public void testATemplateWhichLsp4ijReadsOtherwiseThanItIsWrittenLoadsAndIsTold() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        Path template = dir.resolve(".lsp4ij").resolve("lsp").resolve("typo").resolve("template.json");
        write(template, """
                {"id": "%s", "name": "Typo", "programArgs": {"default": "server"}, "socket": {"mode": "typo"}}"""
                .formatted(serverId));
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Adapter");
        Path adapterTemplate = dir.resolve(".lsp4ij").resolve("dap").resolve("adapter").resolve("template.json");
        write(adapterTemplate, """
                {"id": "%s", "name": "Adapter", "launch": {"default": "adapter"},
                 "defaultLaunchConfiguration": "launch.gone.json"}""".formatted(adapterId));

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull("it loads, as LSP4IJ reads it", serverOf(project, serverId));
        assertNotNull(adapterOf(project, adapterId));
        waitForNotifications(2);
        var typo = notificationTitled(".lsp4ij/lsp/typo");
        assertEquals(NotificationType.WARNING, typo.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.template.problems",
                ".lsp4ij/lsp/typo/template.json",
                LanguageServerBundle.messageHtmlBody("language.server.template.socket.mode", "typo")),
                typo.getContent());
        var adapter = notificationTitled(".lsp4ij/dap/adapter");
        assertEquals(NotificationType.WARNING, adapter.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.template.problems",
                ".lsp4ij/dap/adapter/template.json",
                DAPBundle.messageHtmlBody("dap.project.folder.default.configuration.missing",
                        "defaultLaunchConfiguration", "launch.gone.json")), adapter.getContent());

        // Open File, of each
        fire(typo, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        fire(adapter, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));
        var editors = FileEditorManager.getInstance(project);
        assertTrue(editors.isFileOpen(findFile(template)));
        assertTrue(editors.isFileOpen(findFile(adapterTemplate)));
    }

    public void testTheLanguageServersOfTheFoldersAreInTheRegistryBeforeTheFirstIsTold() throws IOException {
        Path dir = newProjectDir();
        String firstId = UUID.randomUUID().toString();
        String secondId = UUID.randomUUID().toString();
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        for (var server : List.of(List.of("first", firstId), List.of("second", secondId))) {
            write(lsp.resolve(server.get(0)).resolve("template.json"), """
                    {"id": "%s", "name": "%s", "programArgs": {"default": "server"},
                     "fileTypeMappings": [{"fileType": {"patterns": ["*.%s"]}}]}"""
                    .formatted(server.get(1), server.get(0), server.get(0)));
        }
        VirtualFile second = findFile(Files.writeString(dir.resolve("file.second"), "text"));
        Project project = openListening(dir);
        var registry = LanguageServersRegistry.getInstance();
        List<String> told = new CopyOnWriteArrayList<>();
        ProjectLanguageServers.getInstance(project).addLanguageServerDefinitionListener(
                new LanguageServerDefinitionListener() {
                    @Override
                    public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                        for (var definition : event.serverDefinitions) {
                            told.add(definition.getId() + (registry.isFileSupported(second, (Language) null)
                                    ? " with the second" : " without the second"));
                        }
                    }

                    @Override
                    public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                    }

                    @Override
                    public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                    }
                });

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals("in the order of their folders, once the registry has the file associations of all of them",
                List.of(firstId + " with the second", secondId + " with the second"), told);
    }

    public void testOfFoldersWithTheSameIdTheFirstByItsNameInNfcKeepsIt() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        // A decomposed name, as macOS may give, which sorts before the other one as it is, and after it in NFC
        String decomposed = "e\u0301b-server";
        String composed = "\u00e9a-server";
        writeLanguageServer(dir, decomposed, serverId, "Decomposed", "server");
        writeLanguageServer(dir, composed, serverId, "Composed", "server");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var keeper = serverOf(project, serverId);
        assertNotNull(keeper);
        assertEquals("the order of every clone of the project", "Composed", keeper.getDisplayName());
        assertNotNull(serverOf(project, LanguageServerFolderReader.folderId(decomposed)));
    }

    public void testCopiesWhoseNamesGiveTheSameIdLoadOnce() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a-server", serverId, "Original", "server");
        // Three copies of one id, which each take the id of its own name
        writeLanguageServer(dir, "b-copy", serverId, "First copy", "server");
        writeLanguageServer(dir, "c-copy", serverId, "Second copy", "server");
        // And one more, whose name differs from the last one's only in its Unicode form, and gives the same id
        String composed = "\u00e9-copy";
        String decomposed = "e\u0301-copy";
        writeLanguageServer(dir, composed, serverId, "Composed copy", "server");
        boolean twins;
        try {
            Files.createDirectory(dir.resolve(".lsp4ij").resolve("lsp").resolve(decomposed));
            writeLanguageServer(dir, decomposed, serverId, "Decomposed copy", "server");
            twins = true;
        } catch (FileAlreadyExistsException e) {
            // A file system which takes both names as one, as APFS on macOS does: a clone can't have both folders
            twins = false;
        }

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals("Original", Objects.requireNonNull(serverOf(project, serverId)).getDisplayName());
        assertEquals("First copy", Objects.requireNonNull(serverOf(project,
                LanguageServerFolderReader.folderId("b-copy"))).getDisplayName());
        assertEquals("Second copy", Objects.requireNonNull(serverOf(project,
                LanguageServerFolderReader.folderId("c-copy"))).getDisplayName());
        assertEquals(LanguageServerFolderReader.folderId(composed), LanguageServerFolderReader.folderId(decomposed));
        assertNotNull(serverOf(project, LanguageServerFolderReader.folderId(composed)));
        assertEquals("all folders but one of the twins", 4,
                ProjectLanguageServers.getInstance(project).getServerDefinitions().size());
        // The first of the twins takes the id, and the other one can't, which is told
        var notLoaded = notifications.stream()
                .filter(notification -> notification.getType() == NotificationType.ERROR)
                .map(Notification::getContent)
                .toList();
        assertEquals(notLoaded.toString(), twins ? 1 : 0, notLoaded.size());
    }

    public void testALoadWhichFailsEndsWithItsErrorAndTellsWhyWithAnotherTry() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        var failure = new IllegalStateException("The load failed");
        loader.setTestHook(step -> {
            if (ProjectServersLoader.LOAD_STEP.equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        load(project);

        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", loaded::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertSame(failure, causeOf(loaded));
        assertEquals(List.of(failure), errors);
        // As the project opens too: nothing else would load them before it opens again
        var notification = waitForNotification("the load which failed must be told");
        assertLoadFailed("The load failed", notification);

        // Try Again
        loader.setTestHook(null);
        fire(notification, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
        assertTrue(notification.isExpired());
    }

    public void testAnErrorAsTheFolderIsReadEndsTheLoadWithItAndTellsWhyWithAnotherTry() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        // In the read action, out of which the read fails with it
        var failure = new IllegalStateException("The read failed");
        loader.setTestHook(step -> {
            if (ProjectServersLoader.SCAN_STEP.equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        load(project);

        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", loaded::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertSame(failure, causeOf(loaded));
        assertEquals("logged once", List.of(failure), errors);
        var notification = waitForNotification("the load which failed must be told");
        assertLoadFailed("The read failed", notification);

        // Try Again
        loader.setTestHook(null);
        fire(notification, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
    }

    public void testAnErrorOfTheJvmAsTheFolderIsReadOnceTheUserTrustedTheProjectEndsTheLoadWithIt()
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        var loader = ProjectServersLoader.getInstance(project);
        // An error, as a class which is missing, in the read action
        var failure = new NoClassDefFoundError("The read failed");
        loader.setTestHook(step -> {
            if (ProjectServersLoader.SCAN_STEP.equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        answerTheTrustDialog(notification, TestDialog.YES);

        var failed = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", failed::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertSame(failure, causeOf(failed));
        assertEquals("logged once", List.of(failure), errors);
        waitForNotifications(2);
        var again = notifications.get(1);
        assertTrue(notification.isExpired());
        assertLoadFailed("The read failed", again);

        // Try Again
        loader.setTestHook(null);
        fire(again, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
    }

    public void testTryAgainInAProjectNoLongerTrustedTellsSoWithTheTrustDialog() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notTrusted = waitForNotification("the servers which aren't loaded must be told");
        var loader = ProjectServersLoader.getInstance(project);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.LOAD_STEP.equals(step)) {
                throw new IllegalStateException("The load failed");
            }
        });
        answerTheTrustDialog(notTrusted, TestDialog.YES);
        waitForNotifications(2);
        var failed = notifications.get(1);
        assertLoadFailed("The load failed", failed);
        // As in the trusted locations of the settings
        TrustedProjects.setProjectTrusted(project, false);
        loader.setTestHook(null);

        // Try Again
        fire(failed, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        assertNull(serverOf(project, serverId));
        waitForNotifications(3);
        var again = notifications.get(2);
        assertTrue(failed.isExpired());
        assertFalse("its action loads them", again.isExpired());
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.lsp", 1), again.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.not.trusted.trust"),
                        LanguageServerBundle.message("language.server.project.not.trusted.settings")),
                again.getActions().stream().map(AnAction::getTemplateText).toList());
    }

    public void testAProjectNoLongerTrustedAsTheServersWhichItsUserTrustedItForAreReadTellsSoAgain()
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        var loader = ProjectServersLoader.getInstance(project);
        // Once the load which the trust starts checked the trust, as its folders are read
        loader.setTestHook(step -> {
            if (ProjectServersLoader.SCAN_STEP.equals(step)) {
                TrustedProjects.setProjectTrusted(project, false);
            }
        });

        answerTheTrustDialog(notification, TestDialog.YES);

        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        assertNull(serverOf(project, serverId));
        assertTrue(notification.isExpired());
        waitForNotifications(2);
        var again = notifications.get(1);
        assertFalse("its action loads them", again.isExpired());
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.lsp", 1), again.getContent());

        // Trust Project... again
        loader.setTestHook(null);
        answerTheTrustDialog(again, TestDialog.YES);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
    }

    public void testAProjectWhichClosesAsItsServersLoadEndsTheLoad() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "server", UUID.randomUUID().toString(), "Shared server", "server");
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        List<Throwable> errors = recordErrors();
        // On the event dispatch thread, where the servers which it reads would register, which the test doesn't let it
        // reach before the project closes
        loader.load();
        var loaded = loader.whenLoaded();

        close(project);

        PlatformTestUtil.waitWithEventsDispatching("the load must end", loaded::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertInstanceOf(causeOf(loaded), CancellationException.class);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of(), errors);
    }

    public void testAProjectWhichClosesOnceItsUserTrustedItEndsTheLoad() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "server", UUID.randomUUID().toString(), "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        var loader = ProjectServersLoader.getInstance(project);
        List<Throwable> errors = recordErrors();
        // The project closes as the load which the trust starts begins, off the event dispatch thread
        loader.setTestHook(step -> {
            if (ProjectServersLoader.LOAD_STEP.equals(step)) {
                ApplicationManager.getApplication().invokeAndWait(() -> close(project));
            }
        });

        answerTheTrustDialog(notification, TestDialog.YES);

        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the project must close", project::isDisposed,
                IN_MEMORY_TIMEOUT_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the load must end", loaded::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertInstanceOf(causeOf(loaded), CancellationException.class);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of(), errors);
    }

    public void testAnUntrustedProjectLoadsNothingUntilItsUserTrustsItInTheDialogOfItsNotification()
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "mock", serverId, "Shared server", mockServerCommand());
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        Path source = Files.writeString(dir.resolve("open.shared"), "text");
        TrustedProjects.setProjectTrusted(dir, false);

        Project project = openAndListen(dir);

        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        assertNull("nothing of an untrusted project must be registered", serverOf(project, serverId));
        assertNull(adapterOf(project, adapterId));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.title.both"),
                notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.both", 1, 1),
                notification.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.not.trusted.trust"),
                        LanguageServerBundle.message("language.server.project.not.trusted.settings")),
                notification.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals("it stays until the user closes it, as its action loads them",
                NotificationDisplayType.STICKY_BALLOON, NotificationGroupManager.getInstance()
                        .getNotificationGroup(notification.getGroupId()).getDisplayType());
        LanguageServiceAccessor.getInstance(project);
        VirtualFile file = findFile(source);
        FileEditorManager.getInstance(project).openFile(file, true);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("no language server of an untrusted project must start", List.of(),
                LanguageServiceAccessor.getInstance(project).getStartedServers().stream().toList());
        List<String> performed = listenToActions();

        // Trust Project..., whose dialog of the IDE the user answers with Trust Project
        answerTheTrustDialog(notification, TestDialog.YES);

        assertEquals(List.of(TRUST_PROJECT_DIALOG_ACTION_ID), performed);
        assertTrue("the project must be trusted, as the dialog of the IDE stores it", TrustedProjects.isProjectTrusted(project));
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull("the language server must load once the project is trusted", server);
        assertNotNull(adapterOf(project, adapterId));
        assertTrue("the notification must expire once the project is trusted", notification.isExpired());
        waitUntilConnected(project, file, server, "the language server must open the file which was open already");
        assertEquals("told once per open", List.of(notification), notifications);
    }

    public void testAnUntrustedProjectWhichItsUserDoesNotTrustInTheDialogLoadsNothing() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.title.lsp"),
                notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.lsp", 1),
                notification.getContent());

        answerTheTrustDialog(notification, TestDialog.NO);

        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        assertNull(serverOf(project, serverId));
        assertFalse("the notification must stay, for another try", notification.isExpired());
    }

    public void testAProjectTrustedAnotherWayLoadsItsServersWithoutTheDialog() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        List<String> performed = listenToActions();

        // As in the banner of its editors
        TrustedProjects.setProjectTrusted(project, true);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
        assertTrue(notification.isExpired());
        assertEquals("no dialog asks for the trust again", List.of(), performed);
        assertFalse(ProjectServersLoader.getInstance(project).isWaitingForTrust());
        // The trust told again, as the action of the IDE does, loads nothing again
        int generation = ProjectServersLoader.getInstance(project).getLoadGeneration();
        tellTheTrust(project);
        assertEquals(generation, ProjectServersLoader.getInstance(project).getLoadGeneration());
    }

    public void testTheTrustOfADirectoryOutsideOfTheProjectLoadsNothing() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "server", UUID.randomUUID().toString(), "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        int generation = ProjectServersLoader.getInstance(project).getLoadGeneration();

        // As the IDE tells once the user trusts the directory of a build which is linked to the project
        tellTheTrust(project);

        assertEquals(generation, ProjectServersLoader.getInstance(project).getLoadGeneration());
        assertFalse(notification.isExpired());
        assertTrue(ProjectServersLoader.getInstance(project).isWaitingForTrust());
    }

    public void testAProjectTrustedAsItsLoadFoundItUntrustedLoadsItsServers() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.UNTRUSTED_STEP.equals(step)) {
                TrustedProjects.setProjectTrusted(project, true);
            }
        });

        load(project);

        PlatformTestUtil.waitWithEventsDispatching("the servers must load, as the project is trusted",
                () -> serverOf(project, serverId) != null, IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertFalse(loader.isWaitingForTrust());
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEmpty(notifications);
    }

    public void testAProjectTrustedAsItsServersAreCountedIsNotToldAsUntrusted() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openListening(dir);
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if (ProjectServersLoader.COUNTED_STEP.equals(step)) {
                TrustedProjects.setProjectTrusted(project, true);
            }
        });

        // Until the load which found it untrusted would have told it
        load(project);

        PlatformTestUtil.waitWithEventsDispatching("the servers must load, as the project is trusted",
                () -> serverOf(project, serverId) != null, IN_MEMORY_TIMEOUT_SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEmpty(notifications);
    }

    public void testALoadWhichFailsOnceTheProjectIsTrustedStaysToldAsTheOneBeforeItEnds() throws Exception {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        var failureTold = new CompletableFuture<Void>();
        project.getMessageBus().connect().subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                failureTold.complete(null);
            }
        });
        recordErrors();
        loader.setTestHook(step -> {
            if (ProjectServersLoader.LOAD_STEP.equals(step) && TrustedProjects.isProjectTrusted(project)) {
                throw new IllegalStateException("The load failed");
            }
            if (ProjectServersLoader.COUNTED_STEP.equals(step)) {
                TrustedProjects.setProjectTrusted(project, true);
                // The load which found the project untrusted goes on once the next one failed
                failureTold.orTimeout(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS).join();
            }
        });

        load(project);

        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        var notification = waitForNotification("the load which failed must be told");
        assertLoadFailed("The load failed", notification);

        loader.setTestHook(null);
        fire(notification, LanguageServerBundle.message("language.server.project.load.failed.retry"));
        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
        assertTrue(notification.isExpired());
    }

    public void testAProjectOfTheTrustedLocationsLoadsItsServersTheNextTimeItOpens() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        waitForNotification("the servers which aren't loaded must be told");

        // By its path, which names no project to the listeners, as the trusted locations do
        TrustedProjects.setProjectTrusted(dir, true);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));

        close(project);
        Project reopened = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(reopened));
        assertNotNull(serverOf(reopened, serverId));
    }

    private static void tellTheTrust(@NotNull Project project) {
        ApplicationManager.getApplication().getMessageBus().syncPublisher(TrustedProjectsListener.TOPIC)
                .onProjectTrusted(project);
    }

    public void testAProjectWithoutTheFolderTrustedAnotherWayLoadsTheFolderWhichAPullBrings() throws IOException {
        Path dir = newProjectDir();
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NONE, waitLoaded(project));
        assertFalse(ProjectServersLoader.getInstance(project).flushChanges());

        TrustedProjects.setProjectTrusted(project, true);
        waitLoaded(project);
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Pulled server", "server");
        refreshItsFolder(project);

        assertEquals("the project must be watched once it is trusted", LoadState.LOADED, loadTheChanges(project));
        assertNotNull(serverOf(project, serverId));
    }

    public void testALoadWhichFailsOnceTheUserTrustedTheProjectTellsWhyWithAnotherTry() throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the debug adapter which isn't loaded must be told");
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.title.dap"),
                notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.dap", 1),
                notification.getContent());
        var loader = ProjectServersLoader.getInstance(project);
        var failure = new IllegalStateException("The load failed");
        loader.setTestHook(step -> {
            if (ProjectServersLoader.LOAD_STEP.equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        answerTheTrustDialog(notification, TestDialog.YES);

        var failed = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", failed::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertSame(failure, causeOf(failed));
        assertEquals(List.of(failure), errors);
        assertNull(adapterOf(project, adapterId));
        waitForNotifications(2);
        var again = notifications.get(1);
        assertTrue(notification.isExpired());
        assertFalse(again.isExpired());
        assertEquals(NotificationType.ERROR, again.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.load.failed", "The load failed"),
                again.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.load.failed.retry")),
                again.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals("it stays, as the one which it replaces", LSPNotificationConstants.LSP4IJ_PROJECT_NOT_TRUSTED_NOTIFICATIONS_ID,
                again.getGroupId());

        // Try Again
        loader.setTestHook(null);
        fire(again, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(adapterOf(project, adapterId));
        assertTrue(again.isExpired());
    }

    public void testALoadWhichAnErrorEndsOnceTheUserTrustedTheProjectCanBeTriedAgain() throws IOException {
        Path dir = newProjectDir();
        String firstId = UUID.randomUUID().toString();
        String failingId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a-server", firstId, "First", "server");
        writeLanguageServer(dir, "b-server", failingId, "Failing", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        var loader = ProjectServersLoader.getInstance(project);
        // An error, which no folder catches, as a class which is missing
        var failure = new NoClassDefFoundError("The registration failed");
        loader.setTestHook(step -> {
            if ("lsp/b-server".equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        answerTheTrustDialog(notification, TestDialog.YES);

        var failed = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", failed::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertSame(failure, causeOf(failed));
        assertEquals(List.of(failure), errors);
        waitForNotifications(2);
        var again = notifications.get(1);
        assertEquals(LanguageServerBundle.message("language.server.project.load.failed", "The registration failed"),
                again.getContent());

        // Try Again
        loader.setTestHook(null);
        fire(again, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, firstId));
        assertNotNull(serverOf(project, failingId));
    }

    public void testTryAgainAfterALoadWhichFailedUpdatesAFolderWhichRegisteredBeforeTheFailureAndChangedSince()
            throws IOException {
        Path dir = newProjectDir();
        String firstId = UUID.randomUUID().toString();
        String failingId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "a-server", firstId, "First", "server");
        writeLanguageServer(dir, "b-server", failingId, "Failing", "server");
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        // An error, which no folder catches, as a class which is missing, once the first folder registered
        var failure = new NoClassDefFoundError("The registration failed");
        loader.setTestHook(step -> {
            if ("lsp/b-server".equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        load(project);

        var failed = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", failed::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertSame(failure, causeOf(failed));
        var first = serverOf(project, firstId);
        assertNotNull("the folder before the failure must be registered", first);
        assertNull(serverOf(project, failingId));
        var notification = waitForNotification("the load which failed must be told");
        assertLoadFailed("The registration failed", notification);

        // A pull which changes the folder which registered, before the user tries again
        writeLanguageServer(dir, "a-server", firstId, "First", "server --pulled");
        refreshItsFolder(project);
        loader.setTestHook(null);
        fire(notification, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertSame("the language server must be updated in place", first, serverOf(project, firstId));
        assertEquals("server --pulled", first.getCommandLine());
        assertEquals("server --pulled", first.getModel().command());
        assertEquals("with the revision of its folder which it was read from",
                FolderRevision.readFromDisk(dir.resolve(".lsp4ij").resolve("lsp").resolve("a-server"),
                        FolderRevision.Format.LANGUAGE_SERVER), first.getRevision());
        assertNotNull(serverOf(project, failingId));
        assertTrue(notification.isExpired());
        assertEquals(List.of(failure), errors);
    }

    public void testAnUpdateOfTheLanguagesCancelledOnceTheServersRegisteredIsMadeByTheNextLoad() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openListening(dir);
        var cancelling = new AtomicBoolean(true);
        var matches = new AtomicInteger();
        cancelTheUpdateOfTheLanguages(PATTERN, cancelling, matches, getTestRootDisposable());

        // The load of the project, once its language server registered
        load(project);
        var loader = ProjectServersLoader.getInstance(project);
        var cancelled = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the load must end", cancelled::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        assertInstanceOf(causeOf(cancelled), CancellationException.class);
        assertNotNull("the language server is registered", serverOf(project, serverId));
        var notification = waitForNotification("the load which was cancelled must be told");
        int beforeTryAgain = matches.get();

        // Try Again, which registers nothing new
        fire(notification, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertTrue("Try Again must update the languages", matches.get() > beforeTryAgain);

        // A load of the changes, whose new language server registers, once it did
        cancelling.set(true);
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other server", "other");
        refreshItsFolder(project);
        var cancelledAgain = flushTheChanges(project);
        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        assertInstanceOf(causeOf(cancelledAgain), CancellationException.class);
        assertNotNull(serverOf(project, otherId));
        int beforeTheNextChange = matches.get();

        // The next change, which registers nothing new
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --changed");
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertEquals("server --changed", Objects.requireNonNull(serverOf(project, serverId)).getCommandLine());
        int afterTheNextChange = matches.get();
        assertTrue("the next load must update the languages", afterTheNextChange > beforeTheNextChange);

        // And once they are, the next one, whose change of a command doesn't change them, doesn't
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --again");
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertEquals(afterTheNextChange, matches.get());
    }

    public void testALoadOfChangesWhoseUpdateOfTheLanguagesIsCancelledLoadsTheRestUntoldAndLoadsAgain()
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var loader = ProjectServersLoader.getInstance(project);
        var cancelling = new AtomicBoolean(true);
        var matches = new AtomicInteger();
        cancelTheUpdateOfTheLanguages(PATTERN, cancelling, matches, getTestRootDisposable());

        // A pull which adds a language server, whose registration updates the languages, and renames the debug adapter,
        // which loads after the language servers
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other server", "other");
        writeDebugAdapter(dir, "adapter", adapterId, "Renamed adapter");
        refreshItsFolder(project);
        var cancelled = flushTheChanges(project);

        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        assertInstanceOf(causeOf(cancelled), CancellationException.class);
        assertNotNull(serverOf(project, otherId));
        assertEquals("the debug adapters must load all the same", "Renamed adapter",
                Objects.requireNonNull(adapterOf(project, adapterId)).getName());
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("a load of changes which was cancelled isn't told", List.of(), notifications);
        assertTrue("its changes must wait to be loaded again", loader.hasPendingChanges());
        int beforeTheNextLoad = matches.get();

        // Loaded again, without another change
        assertEquals(LoadState.LOADED, loadTheChanges(project));

        assertTrue("the load again must update the languages", matches.get() > beforeTheNextLoad);
        assertFalse(loader.hasPendingChanges());
        assertEquals(List.of(), notifications);
    }

    public void testALoadOfChangesWhoseFoldersThrowTheSameCancellationIsCancelledAndLoadsAgain() throws IOException {
        Path dir = newProjectDir();
        String firstId = UUID.randomUUID().toString();
        String secondId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "first", firstId, "First server", "first");
        writeLanguageServer(dir, "second", secondId, "Second server", "second");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var loader = ProjectServersLoader.getInstance(project);
        var servers = ProjectLanguageServers.getInstance(project);
        // One cancellation, which the reloads of both folders throw, as steps which rethrow that of their task
        var cancellation = new ProcessCanceledException();
        var cancelling = new AtomicBoolean(true);
        servers.setReloadTestHook(() -> {
            if (cancelling.get()) {
                throw cancellation;
            }
        });
        Disposer.register(getTestRootDisposable(), () -> servers.setReloadTestHook(null));

        writeLanguageServer(dir, "first", firstId, "First server", "first --pulled");
        writeLanguageServer(dir, "second", secondId, "Second server", "second --pulled");
        refreshItsFolder(project);
        var cancelled = flushTheChanges(project);

        assertSame("the load must end with the cancellation, which can't suppress itself", cancellation,
                causeOf(cancelled));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("a load of changes which was cancelled isn't told", List.of(), notifications);
        assertTrue("its changes must wait to be loaded again", loader.hasPendingChanges());

        cancelling.set(false);
        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertEquals("first --pulled", Objects.requireNonNull(serverOf(project, firstId)).getCommandLine());
        assertEquals("second --pulled", Objects.requireNonNull(serverOf(project, secondId)).getCommandLine());
    }

    public void testALoadOfChangesWhichIsCancelledLoadsAgainAFewTimesAndThenWithTheNextChange() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        var loader = ProjectServersLoader.getInstance(project);
        var cancelling = new AtomicBoolean(true);
        var reloads = new AtomicInteger();
        loader.setTestHook(step -> {
            if (ProjectServersLoader.RELOAD_STEP.equals(step)) {
                reloads.incrementAndGet();
                if (cancelling.get()) {
                    throw new Stopped();
                }
            }
        });
        List<LogRecord> logs = recordLogs(ProjectServersWatcher.class, getTestRootDisposable());

        writeLanguageServer(dir, "server", serverId, "Shared server", "server --first");
        refreshItsFolder(project);
        // More flushes than the load and its tries again, each of which waits for the next flush
        for (int i = 0; i < ProjectServersWatcher.MAX_RETRIES + 3; i++) {
            assertTrue(loader.flushChanges());
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        }

        assertEquals("the load must be tried again a few times", ProjectServersWatcher.MAX_RETRIES + 1,
                reloads.get());
        assertEquals("server", server.getCommandLine());
        assertEquals(List.of(), notifications);
        assertEquals("that they wait for the next change must be logged", List.of(Level.WARNING), logs.stream()
                .map(LogRecord::getLevel)
                .filter(level -> level.intValue() >= Level.WARNING.intValue())
                .toList());

        // The next change, which loads them with its own
        cancelling.set(false);
        String otherId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "other", otherId, "Other server", "other");
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertEquals(ProjectServersWatcher.MAX_RETRIES + 2, reloads.get());
        assertNotNull(serverOf(project, otherId));
        assertSame(server, serverOf(project, serverId));
        assertEquals("the changes which waited must load with the next one", "server --first",
                server.getCommandLine());
    }

    public void testALoadOfChangesWhichFailsIsNoLongerToldOnceTheChangesWhichCameMeanwhileLoad() throws Exception {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        var loader = ProjectServersLoader.getInstance(project);
        var reloads = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        loader.setTestHook(step -> {
            if (!ProjectServersLoader.RELOAD_STEP.equals(step)) {
                return;
            }
            if (reloads.incrementAndGet() == 1) {
                entered.countDown();
                try {
                    assertTrue(release.await(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
                throw new IllegalStateException("The load failed");
            }
            // Then the load of the changes which came during the one which failed
        });
        // Before the project closes, which waits for the load
        Disposer.register(projectsLifetime, release::countDown);
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --first");
        refreshItsFolder(project);
        // The first load, which waits before it reads the folder, in the background
        var first = ApplicationManager.getApplication().executeOnPooledThread(loader::flushChanges);
        PlatformTestUtil.waitWithEventsDispatching("the first load must start", () -> entered.getCount() == 0,
                IN_MEMORY_TIMEOUT_SECONDS);

        // A change during that load, which loads once it is done
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --second");
        refreshItsFolder(project);
        loader.reload(new ProjectServersLoader.Changes(Set.of("lsp/server")));
        release.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the change which came during the load must load",
                () -> first.isDone() && "server --second".equals(server.getCommandLine())
                        && loader.whenLoaded().isDone(), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(LoadState.LOADED, loader.whenLoaded().join());
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        // It is told only if the load after it hasn't succeeded yet
        assertTrue("the failure must expire once the load after it succeeded",
                notifications.stream().allMatch(Notification::isExpired));
    }

    public void testALoadOfChangesWhichAnErrorEndsKeepsTheProblemsOfTheFoldersWhichItDidNotReach() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Adapter");
        // A problem which is told once the debug adapter registered, after the language servers
        write(dir.resolve(".lsp4ij").resolve("dap").resolve("adapter").resolve("template.json"), """
                {"id": "%s", "name": "Adapter", "launch": {"default": "adapter"},
                 "defaultLaunchConfiguration": "launch.gone.json"}""".formatted(adapterId));
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var told = waitForNotification("the problem of the debug adapter must be told");
        assertEquals(".lsp4ij/dap/adapter", told.getTitle());
        // As a bug of LSP4IJ, which the language servers, which load first, hit
        var error = new Error("The update failed");
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if ("lsp/server".equals(step)) {
                throw error;
            }
        });
        List<Throwable> errors = recordErrors();

        writeLanguageServer(dir, "server", serverId, "Shared server", "server --changed");
        refreshItsFolder(project);
        var failed = flushTheChanges(project);

        assertSame(error, causeOf(failed));
        waitForNotifications(2);
        assertEquals(LanguageServerBundle.message("language.server.project.reload.failed", "The update failed"),
                notifications.get(1).getContent());
        assertFalse("the problem of the folder which the load didn't reach must stay told", told.isExpired());
        assertEquals("logged as a bug", List.of(error), errors);
    }

    public void testTryAgainOnceTheFolderIsGoneUnregistersItsServers() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
        var loader = ProjectServersLoader.getInstance(project);
        loader.setTestHook(step -> {
            if (ProjectServersLoader.RELOAD_STEP.equals(step)) {
                throw new IllegalStateException("The load failed");
            }
        });
        writeLanguageServer(dir, "server", serverId, "Shared server", "server --changed");
        refreshItsFolder(project);
        flushTheChanges(project);
        var told = waitForNotification("the load which failed must be told");
        loader.setTestHook(null);

        // .lsp4ij deleted, as by a checkout, before Try Again
        assertTrue(FileUtil.delete(dir.resolve(".lsp4ij").toFile()));
        refreshItsFolder(project);
        fire(told, LanguageServerBundle.message("language.server.project.load.failed.retry"));

        assertEquals(LoadState.NONE, waitLoaded(project));
        assertNull("the language server of the folder which is gone must be unregistered",
                serverOf(project, serverId));
        assertTrue(told.isExpired());
    }

    public void testAFolderWhichIsGoneAndWhoseServerCantBeUnregisteredIsToldAsABugWithoutItsFolder()
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "gone", serverId, "Gone server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(serverOf(project, serverId));
        var failure = new IllegalStateException("The removal failed");
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if (("lsp/gone" + ProjectServersLoader.UNREGISTER_STEP).equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        assertTrue(FileUtil.delete(dir.resolve(".lsp4ij").resolve("lsp").resolve("gone").toFile()));
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        var notification = waitForNotification("the language server which couldn't be unregistered must be told");
        assertEquals(NotificationType.ERROR, notification.getType());
        assertEquals(".lsp4ij/lsp/gone", notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.unregister.error", ".lsp4ij/lsp/gone",
                "The removal failed"), notification.getContent());
        assertEquals("no action shows its folder, which is gone", List.of(), notification.getActions());
        assertEquals("logged as a bug", List.of(failure), errors);
    }

    public void testAFolderWhichIsGoneAndWhoseDebugAdapterCantBeUnregisteredIsToldAsABugWithoutItsFolder()
            throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "gone", adapterId, "Gone adapter");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertNotNull(adapterOf(project, adapterId));
        var failure = new IllegalStateException("The removal failed");
        ProjectServersLoader.getInstance(project).setTestHook(step -> {
            if (("dap/gone" + ProjectServersLoader.UNREGISTER_STEP).equals(step)) {
                throw failure;
            }
        });
        List<Throwable> errors = recordErrors();

        assertTrue(FileUtil.delete(dir.resolve(".lsp4ij").resolve("dap").resolve("gone").toFile()));
        refreshItsFolder(project);

        assertEquals(LoadState.LOADED, loadTheChanges(project));
        var notification = waitForNotification("the debug adapter which couldn't be unregistered must be told");
        assertEquals(NotificationType.ERROR, notification.getType());
        assertEquals(".lsp4ij/dap/gone", notification.getTitle());
        assertEquals(LanguageServerBundle.message("language.server.project.folder.unregister.error", ".lsp4ij/dap/gone",
                "The removal failed"), notification.getContent());
        assertEquals("no action shows its folder, which is gone", List.of(), notification.getActions());
        assertEquals("logged as a bug", List.of(failure), errors);
    }

    public void testARegisteredFolderWhoseFilesCantBeListedKeepsItsServerAndSaysSo() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        assertNotNull(server);
        var model = server.getModel();
        Path folder = dir.resolve(".lsp4ij").resolve("lsp").resolve("server");
        if (!folder.toFile().setReadable(false) || Files.isReadable(folder)) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        Notification notification;
        try {
            refreshItsFolder(project);
            assertEquals(LoadState.LOADED, loadTheChanges(project));

            assertSame("the language server whose folder can't be listed must stay", server,
                    serverOf(project, serverId));
            assertSame(model, server.getModel());
            notification = waitForNotification("the folder which can't be listed must be told");
            assertEquals(".lsp4ij/lsp/server", notification.getTitle());
            assertTrue(notification.getContent(), notification.getContent().startsWith(LanguageServerBundle.message(
                    "language.server.project.folder.unloadable.kept", ".lsp4ij/lsp/server", "")));
        } finally {
            assertTrue(folder.toFile().setReadable(true));
        }

        // Readable again
        refreshItsFolder(project);
        assertEquals(LoadState.LOADED, loadTheChanges(project));

        assertSame(server, serverOf(project, serverId));
        assertTrue("the notification must expire once the folder reads again", notification.isExpired());
    }

    public void testAFolderOfAKindWhoseFoldersCantBeListedKeepsItsServersAndSaysSo() throws IOException {
        assertAnUnlistedFolderKeepsTheServersInIt("lsp", ".lsp4ij/lsp");
    }

    public void testAFolderOfDebugAdaptersWhoseFoldersCantBeListedKeepsItsServersAndSaysSo() throws IOException {
        assertAnUnlistedFolderKeepsTheServersInIt("dap", ".lsp4ij/dap");
    }

    public void testAFolderWhichIsGoneOnDiskOnceTheVfsSawItIsNoFolderWhichCantBeRead() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        // Folders which the VFS sees empty, as a checkout creates them before it fills them
        Path lsp = dir.resolve(".lsp4ij").resolve("lsp");
        Path gone = Files.createDirectories(lsp.resolve("gone"));
        Path replaced = Files.createDirectories(lsp.resolve("replaced"));
        refreshItsFolder(project);
        // And which are gone on disk before the load reads them: one deleted, and one which is a file now
        Files.delete(gone);
        Files.delete(replaced);
        Files.writeString(replaced, "a file");

        assertEquals(LoadState.LOADED, loadTheChanges(project));

        assertNotNull(serverOf(project, serverId));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("a folder which is gone isn't one which can't be read", List.of(),
                notifications.stream().map(Notification::getTitle).toList());
        // As the next refresh of the VFS tells
        refreshItsFolder(project);
        assertEquals(LoadState.LOADED, loadTheChanges(project));
        assertNotNull(serverOf(project, serverId));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(List.of(), notifications.stream().map(Notification::getTitle).toList());
    }

    public void testAFolderLsp4ijWhoseFoldersCantBeListedKeepsItsServersAndSaysSo() throws IOException {
        assertAnUnlistedFolderKeepsTheServersInIt("", ".lsp4ij");
    }

    public void testAFolderWhoseBaseCantBeListedKeepsWhatItLoadedLastAndSaysSo() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        Path serverFolder = dir.resolve(".lsp4ij").resolve("lsp").resolve("server");
        Path adapterFolder = dir.resolve(".lsp4ij").resolve("dap").resolve("adapter");
        List<Path> folders = List.of(serverFolder, adapterFolder);
        for (Path folder : folders) {
            write(folder.resolve("base").resolve("template.json"),
                    Files.readString(folder.resolve("template.json")));
        }
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = Objects.requireNonNull(serverOf(project, serverId));
        var adapter = Objects.requireNonNull(adapterOf(project, adapterId));
        var serverModel = server.getModel();
        var adapterModel = adapter.getModel();
        var serverRevision = server.getRevision();
        var adapterRevision = adapter.getRevision();
        assertNotNull(serverModel.templateBase());
        assertNotNull(adapterModel.templateBase());
        if (!serverFolder.resolve("base").toFile().setReadable(false)
                || Files.isReadable(serverFolder.resolve("base"))) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        try {
            assertTrue(adapterFolder.resolve("base").toFile().setReadable(false));
            // And a change of their folders, as a pull which only formats their templates, which loads them again
            for (Path folder : folders) {
                Path template = folder.resolve("template.json");
                Files.writeString(template, "\n" + Files.readString(template));
            }
            refreshItsFolder(project);
            assertEquals(LoadState.LOADED, loadTheChanges(project));

            assertSame("the language server whose base can't be listed must keep what it loaded, its base included",
                    serverModel, server.getModel());
            assertEquals(serverRevision, server.getRevision());
            assertSame(adapterModel, adapter.getModel());
            assertEquals(adapterRevision, adapter.getRevision());
            PlatformTestUtil.waitWithEventsDispatching("the folders whose base can't be listed must be told",
                    () -> notifications.size() == 2, IN_MEMORY_TIMEOUT_SECONDS);
            assertEquals(Set.of(".lsp4ij/lsp/server", ".lsp4ij/dap/adapter"),
                    notifications.stream().map(Notification::getTitle).collect(Collectors.toSet()));
            for (var notification : notifications) {
                assertTrue(notification.getContent(), notification.getContent().startsWith(LanguageServerBundle.message(
                        "language.server.project.folder.unloadable.kept", notification.getTitle(), "")));
            }
        } finally {
            for (Path folder : folders) {
                folder.resolve("base").toFile().setReadable(true);
            }
        }

        // Listed again
        refreshItsFolder(project);
        assertEquals(LoadState.LOADED, loadTheChanges(project));

        assertEquals(FolderRevision.readFromDisk(serverFolder, FolderRevision.Format.LANGUAGE_SERVER),
                server.getRevision());
        assertNotNull(server.getModel().templateBase());
        assertEquals(FolderRevision.readFromDisk(adapterFolder, FolderRevision.Format.DEBUG_ADAPTER),
                adapter.getRevision());
        assertNotNull(adapter.getModel().templateBase());
        assertTrue("the notifications must expire once the bases can be listed again",
                notifications.stream().allMatch(Notification::isExpired));
    }

    /**
     * Asserts that the servers in the given folder of {@code .lsp4ij}, or in {@code .lsp4ij} itself, stay registered
     * with what they loaded once its folders can't be listed, which the VFS then gives none of, as for an empty folder,
     * and that a notification of the given title says so, which expires once it can be listed again.
     */
    private void assertAnUnlistedFolderKeepsTheServersInIt(@NotNull String path, @NotNull String title)
            throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var server = serverOf(project, serverId);
        var adapter = adapterOf(project, adapterId);
        assertNotNull(server);
        assertNotNull(adapter);
        Path folder = path.isEmpty() ? dir.resolve(".lsp4ij") : dir.resolve(".lsp4ij").resolve(path);
        if (!folder.toFile().setReadable(false) || Files.isReadable(folder)) {
            // Neither on Windows, where a folder can't be made unreadable so, nor for a user who reads every file
            return;
        }
        Notification notification;
        try {
            refreshItsFolder(project);
            assertEquals(LoadState.LOADED, loadTheChanges(project));

            assertSame("the language server in the folder which can't be listed must stay", server,
                    serverOf(project, serverId));
            assertSame("the debug adapter must stay", adapter, adapterOf(project, adapterId));
            notification = waitForNotification("the folder which can't be listed must be told");
            assertEquals(title, notification.getTitle());
            assertTrue(notification.getContent(), notification.getContent().startsWith(LanguageServerBundle.message(
                    "language.server.project.folder.unloadable.kept", title, "")));
        } finally {
            assertTrue(folder.toFile().setReadable(true));
        }

        // Listed again
        refreshItsFolder(project);
        assertEquals(LoadState.LOADED, loadTheChanges(project));

        assertSame(server, serverOf(project, serverId));
        assertSame(adapter, adapterOf(project, adapterId));
        assertTrue("the notification must expire once the folder can be listed again", notification.isExpired());
    }

    public void testACancelledLoadEndsAsCancelled() throws Exception {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "server", UUID.randomUUID().toString(), "Shared server", "server");
        Project project = openListening(dir);
        var loader = ProjectServersLoader.getInstance(project);
        var stop = new Stopped();
        loader.setTestHook(step -> {
            if (ProjectServersLoader.LOAD_STEP.equals(step)) {
                throw stop;
            }
        });
        List<LogRecord> logs = recordLogs(ProjectServersLoader.class, getTestRootDisposable());

        // As the activity does, off the event dispatch thread, in a thread of the IDE which logs no error which its
        // task throws
        var started = CompletableFuture.runAsync(loader::load, AppExecutorUtil.getAppExecutorService());
        PlatformTestUtil.waitWithEventsDispatching("the load must start", started::isDone, IN_MEMORY_TIMEOUT_SECONDS);

        try {
            started.join();
            fail("the cancellation must be rethrown");
        } catch (CompletionException e) {
            assertSame(stop, e.getCause());
        }
        var loaded = loader.whenLoaded();
        assertTrue(loaded.isDone());
        var cancellation = assertInstanceOf(causeOf(loaded), CancellationException.class);
        assertSame(stop, cancellation.getCause());
        assertEquals("logged as information, as neither the project nor its loader is closed", List.of(Level.INFO),
                logs.stream()
                        .filter(record -> record.getMessage().contains("was cancelled: " + stop))
                        .map(LogRecord::getLevel)
                        .toList());
    }

    public void testAProjectNoLongerTrustedAsItsServersAreReadRegistersNone() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "server", serverId, "Shared server", "server");
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        Project project = openListening(dir);
        // On the event dispatch thread, where what it reads registers once the test lets it
        ProjectServersLoader.getInstance(project).load();

        TrustedProjects.setProjectTrusted(project, false);

        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        assertNull(serverOf(project, serverId));
        assertNull(adapterOf(project, adapterId));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("by design, nothing is told then: the project loads them the next time it opens", List.of(),
                notifications);
    }

    public void testTheDebugAdapterOfTheProjectIsTheOneOfItsRunConfiguration() throws Exception {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");

        Project project = open(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var adapter = adapterOf(project, adapterId);
        assertNotNull("the debug adapter of the folder must be registered", adapter);
        assertEquals("Shared adapter", adapter.getDisplayName());
        assertEquals(List.of("launch.json"), adapter.getModel().launchConfigurations().stream()
                .map(LaunchConfiguration::getId)
                .toList());
        var runManager = RunManager.getInstance(project);
        var type = ConfigurationTypeUtil.findConfigurationType("DAPConfiguration");
        assertNotNull(type);
        var settings = runManager.createConfiguration("Run", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(adapterId);
        runManager.addConfiguration(settings);

        assertSame("the run configuration must start the debug adapter of the project", adapter,
                descriptorOfTheRun(project, configuration).getServerDefinition());
        runManager.removeConfiguration(settings);
    }

    public void testARunConfigurationWhichTheProjectStoresUsesItsDebugAdapterOnceItLoads() throws Exception {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "adapter", adapterId, "Shared adapter");
        String name = "Debug " + UUID.randomUUID();
        // Which the IDE reads as the project opens, before its debug adapter loads
        write(dir.resolve(".run").resolve("Debug.run.xml"), """
                <component name="ProjectRunConfigurationManager">
                  <configuration default="false" name="%s" type="DAPConfiguration" factoryName="DAPConfiguration">
                    <option name="referenceFormat" value="2" />
                    <option name="serverId" value="%s" />
                    <method v="2" />
                  </configuration>
                </component>
                """.formatted(name, adapterId));
        // The exception breakpoint filters which the settings of the IDE keep under the name of the run configuration,
        // as an LSP4IJ before 0.31.0 kept those of one without a debug adapter, and under the id of the debug adapter,
        // as those of a debug adapter of the IDE of that id
        var filterSettings = UserDefinedDebugAdapterServerSettings.getInstance();
        var underItsName = exceptionFilters("uncaught");
        var underTheIdOfTheAdapter = exceptionFilters("caught");
        filterSettings.setFilterSettings(name, underItsName);
        filterSettings.setFilterSettings(adapterId, underTheIdOfTheAdapter);
        Disposer.register(getTestRootDisposable(), () -> {
            filterSettings.removeSettings(name);
            filterSettings.removeSettings(adapterId);
        });

        // As the IDE opens a directory, whose .run it scans, before the post-startup activities
        Project project = openListening(dir, true);
        var runManager = RunManager.getInstance(project);
        PlatformTestUtil.waitWithEventsDispatching("the run configuration of .run must be read",
                () -> runManager.findConfigurationByName(name) != null, IN_MEMORY_TIMEOUT_SECONDS);

        load(project);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        var adapter = adapterOf(project, adapterId);
        assertNotNull(adapter);
        // The migration, as its post-startup activity starts it
        new DAPRunConfigurationMigration.MigrationActivity().execute(project, new Continuation<Unit>() {
            @Override
            public @NotNull CoroutineContext getContext() {
                return EmptyCoroutineContext.INSTANCE;
            }

            @Override
            public void resumeWith(@NotNull Object result) {
            }
        });
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        var settings = runManager.findConfigurationByName(name);
        assertNotNull(settings);
        assertTrue(settings.isShared());
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        assertEquals("the migration leaves a shared run configuration as it is", adapterId,
                configuration.getServerId());
        var descriptor = descriptorOfTheRun(project, configuration);
        assertSame("the run configuration must start the debug adapter of the project", adapter,
                descriptor.getServerDefinition());
        // Read before its debug adapter loaded, without one, it took a copy of those of its name, which its sessions
        // keep: the copy of those of the id of its debug adapter, once it has one of the project, is for one which has
        // none
        var filters = descriptor.getExceptionFilterSettings();
        assertNotSame(underItsName, filters);
        assertEquals(List.of("uncaught"), filters.getExceptionBreakpointsFilters().stream()
                .map(ExceptionBreakpointsFilter::getFilter)
                .toList());
        assertSame("the settings of the IDE keep them", underItsName, filterSettings.getFilterSettings(name));
        assertSame(underTheIdOfTheAdapter, filterSettings.getFilterSettings(adapterId));
    }

    public void testTheCopyOfTheFolderOfADebugAdapterLoadsWithTheIdOfItsNameWhichItsNotificationWrites()
            throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "a-adapter", adapterId, "Original");
        writeDebugAdapter(dir, "b-adapter", adapterId, "Copy");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        assertEquals("Original", Objects.requireNonNull(adapterOf(project, adapterId)).getDisplayName());
        String copyId = DebugAdapterFolderReader.folderId("b-adapter");
        var copy = adapterOf(project, copyId);
        assertNotNull("the copy must load with the id of its name", copy);
        assertEquals("Copy", copy.getDisplayName());
        var notification = waitForNotification("the copy must be told");
        assertEquals(DAPBundle.message("dap.project.duplicate.id", "b-adapter", "a-adapter", "Copy"),
                notification.getContent());

        // Write New Id
        fire(notification, DAPBundle.message("dap.project.duplicate.id.write"));

        Path template = dir.resolve(".lsp4ij").resolve("dap").resolve("b-adapter").resolve("template.json");
        assertEquals(copyId, idOf(awaitOnDisk(template, text -> text != null && text.contains(copyId),
                "the id must be written")));
        assertTrue("the notification must expire once the id is written", notification.isExpired());
        assertSame(copy, adapterOf(project, copyId));
    }

    public void testTheDefaultDebugConfigurationOfAFolderStaysTheDefaultAsItLoadsAndAsItsIdIsWritten()
            throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "a-adapter", adapterId, "Original");
        // A copy whose default debug configuration isn't the first one by name: launch.Alpha.json sorts before it
        Path folder = dir.resolve(".lsp4ij").resolve("dap").resolve("b-adapter");
        write(folder.resolve("template.json"), """
                {"id": "%s", "name": "Copy", "launch": {"default": "adapter"}, "defaultLaunchConfiguration": "launch.json"}"""
                .formatted(adapterId));
        write(folder.resolve("launch.json"), "{\"name\": \"Debug file\", \"request\": \"launch\"}");
        write(folder.resolve("launch.Alpha.json"), "{\"name\": \"Alpha\", \"request\": \"launch\"}");

        Project project = openAndListen(dir);

        assertEquals(LoadState.LOADED, waitLoaded(project));
        String copyId = DebugAdapterFolderReader.folderId("b-adapter");
        var copy = adapterOf(project, copyId);
        assertNotNull(copy);
        assertEquals("the debug configuration which a run configuration without one uses", "launch.json",
                LaunchConfiguration.findLaunchConfiguration(copy.getModel().launchConfigurations()).getId());
        var notification = waitForNotification("the copy must be told");

        // Write New Id
        fire(notification, DAPBundle.message("dap.project.duplicate.id.write"));

        var template = JsonParser.parseString(Objects.requireNonNull(awaitOnDisk(folder.resolve("template.json"),
                text -> text != null && text.contains(copyId), "the id must be written"))).getAsJsonObject();
        assertEquals(copyId, template.get("id").getAsString());
        assertEquals("launch.json", template.get("defaultLaunchConfiguration").getAsString());
        assertEquals("launch.json",
                LaunchConfiguration.findLaunchConfiguration(copy.getModel().launchConfigurations()).getId());
    }

    public void testWriteNewIdOfACopyOfADebugAdapterChangedOnDiskSinceItLoadedTellsItChangedAndStays()
            throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "a-adapter", adapterId, "Original");
        writeDebugAdapter(dir, "b-adapter", adapterId, "Copy");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var copy = adapterOf(project, DebugAdapterFolderReader.folderId("b-adapter"));
        assertNotNull(copy);
        var notification = waitForNotification("the copy must be told");
        // Since the folder loaded, as by a git pull, which the VFS has seen
        writeDebugAdapter(dir, "b-adapter", adapterId, "Renamed on disk");
        VfsUtil.markDirtyAndRefresh(false, true, true, findFile(copy.getFolder()));

        // Write New Id
        fire(notification, DAPBundle.message("dap.project.duplicate.id.write"));

        waitForNotifications(2);
        var failure = notifications.get(1);
        assertEquals(NotificationType.ERROR, failure.getType());
        assertEquals(LanguageServerBundle.message("language.server.project.write.failed.changed", copy.getFolder()),
                failure.getContent());
        assertFalse("the notification must stay", notification.isExpired());
        assertEquals("the id isn't written", adapterId, idIn(copy.getFolder()));
        assertEquals("nor is the change written over", "Renamed on disk", nameIn(copy.getFolder()));
    }

    public void testWriteNewIdOfACopyNoLongerLoadedTellsSo() throws IOException {
        Path dir = newProjectDir();
        String serverId = UUID.randomUUID().toString();
        writeLanguageServer(dir, "b-server", serverId, "Original", "server");
        writeLanguageServer(dir, "c-server", serverId, "Copy", "server");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var copy = serverOf(project, LanguageServerFolderReader.folderId("c-server"));
        assertNotNull(copy);
        var notification = waitForNotification("the copy must be told");
        // As once its folder is removed
        ProjectLanguageServers.getInstance(project).unregister(copy);

        // Write New Id
        fire(notification, LanguageServerBundle.message("language.server.project.duplicate.id.write"));

        waitForNotifications(2);
        assertEquals(LanguageServerBundle.message("language.server.project.duplicate.id.unregistered", "Copy"),
                notifications.get(1).getContent());
        assertTrue(notification.isExpired());
        Path template = dir.resolve(".lsp4ij").resolve("lsp").resolve("c-server").resolve("template.json");
        assertEquals("nothing is written", serverId,
                JsonParser.parseString(Files.readString(template)).getAsJsonObject().get("id").getAsString());
    }

    public void testWriteNewIdOfADebugAdapterNoLongerLoadedTellsSo() throws IOException {
        Path dir = newProjectDir();
        String adapterId = UUID.randomUUID().toString();
        writeDebugAdapter(dir, "a-adapter", adapterId, "Original");
        writeDebugAdapter(dir, "b-adapter", adapterId, "Copy");
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var copy = adapterOf(project, DebugAdapterFolderReader.folderId("b-adapter"));
        assertNotNull(copy);
        var notification = waitForNotification("the copy must be told");
        ProjectDebugAdapters.getInstance(project).unregister(copy);

        fire(notification, DAPBundle.message("dap.project.duplicate.id.write"));

        waitForNotifications(2);
        assertEquals(DAPBundle.message("dap.project.duplicate.id.unregistered", "Copy"),
                notifications.get(1).getContent());
        assertTrue(notification.isExpired());
    }

    public void testTrustProjectWithoutTheTrustDialogOfTheIdeSaysWhereToTrustTheProject() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "server", UUID.randomUUID().toString(), "Shared server", "server");
        TrustedProjects.setProjectTrusted(dir, false);
        Project project = openAndListen(dir);
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
        var notification = waitForNotification("the servers which aren't loaded must be told");
        var actions = ActionManager.getInstance();
        var trustAction = actions.getAction(TRUST_PROJECT_DIALOG_ACTION_ID);
        assertNotNull(trustAction);
        actions.unregisterAction(TRUST_PROJECT_DIALOG_ACTION_ID);
        try {
            clickWithoutTheTrustDialog(notification);
        } finally {
            actions.registerAction(TRUST_PROJECT_DIALOG_ACTION_ID, trustAction);
        }

        waitForNotifications(2);
        assertEquals(LanguageServerBundle.message("language.server.project.not.trusted.no.dialog"),
                notifications.get(1).getContent());
        assertFalse("the notification stays, for once the project is trusted", notification.isExpired());
        assertEquals(LoadState.NOT_TRUSTED, waitLoaded(project));
    }

    public void testTheFileOfAProblemWhichIsGoneIsToldSo() throws IOException {
        Path dir = newProjectDir();
        writeLanguageServer(dir, "merged", UUID.randomUUID().toString(), "Merged", "server");
        Path settings = dir.resolve(".lsp4ij").resolve("lsp").resolve("merged").resolve("settings.json");
        write(settings, conflict());
        Project project = openAndListen(dir);
        assertEquals(LoadState.LOADED, waitLoaded(project));
        var notification = waitForNotification("the file which isn't JSON must be told");
        Files.delete(settings);

        // Open File
        fire(notification, LanguageServerBundle.message("language.server.project.folder.read.failed.open"));

        waitForNotifications(2);
        assertEquals(LanguageServerBundle.message("language.server.project.folder.gone", settings.toString()),
                notifications.get(1).getContent());
    }

    /**
     * Opens the project of the given directory, as the IDE does, with its post-startup activities, until the end of the
     * test.
     */
    private @NotNull Project open(@NotNull Path dir) {
        return open(dir, true, false);
    }

    /**
     * Opens the project of the given directory until the end of the test.
     *
     * @param postStartupActivities true to run the post-startup activities, as the IDE does.
     * @param runConfigurators      true to make the directory the content of a module, as the IDE does for a
     *                              directory without a project, whose files the IDE then scans, as those of
     *                              {@code .run}: the tests need none, but for the run configurations of the project.
     */
    private @NotNull Project open(@NotNull Path dir, boolean postStartupActivities, boolean runConfigurators) {
        var task = new OpenProjectTaskBuilder()
                .runPostStartUpActivities(postStartupActivities)
                .runConfigurators(runConfigurators)
                .build();
        Project project = ProjectManagerEx.getInstanceEx().openProject(dir, task);
        assertNotNull(project);
        Disposer.register(projectsLifetime, () -> close(project));
        IndexingTestUtil.waitUntilIndexesAreReady(project);
        return project;
    }

    /**
     * Opens the project of the given directory without its post-startup activities, and listens to the notifications
     * of LSP4IJ in the project, which the bus of the project tells: those of a load in a post-startup activity could
     * come before a test listens to them.
     */
    private @NotNull Project openListening(@NotNull Path dir) {
        return openListening(dir, false);
    }

    private @NotNull Project openListening(@NotNull Path dir, boolean runConfigurators) {
        Project project = open(dir, false, runConfigurators);
        project.getMessageBus().connect().subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (Set.of(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                                LSPNotificationConstants.LSP4IJ_PROJECT_NOT_TRUSTED_NOTIFICATIONS_ID)
                        .contains(notification.getGroupId())) {
                    notifications.add(notification);
                }
            }
        });
        return project;
    }

    /**
     * Opens the project of the given directory as {@link #openListening} does, and loads its servers as the activity of
     * LSP4IJ does.
     */
    private @NotNull Project openAndListen(@NotNull Path dir) {
        Project project = openListening(dir);
        load(project);
        return project;
    }

    /**
     * Loads the servers of the given project as {@link ProjectServersStartupActivity} does, off the event dispatch
     * thread, and waits until the load has started.
     */
    private static void load(@NotNull Project project) {
        var started = ApplicationManager.getApplication().executeOnPooledThread(
                () -> ProjectServersLoader.getInstance(project).load());
        PlatformTestUtil.waitWithEventsDispatching("the load must start", started::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        try {
            started.get(0, TimeUnit.SECONDS);
        } catch (ExecutionException | InterruptedException | TimeoutException e) {
            throw new AssertionError("the load must start without an error", e);
        }
    }

    /**
     * Closes the given project, unless the test closed it: first its editors, which would keep the documents of their
     * files, then the project, also if the editors fail to close. The close disposes the language servers of the
     * project, which stops them, and then this waits until their processes have ended: the threads of the IDE which
     * read the output of a process end with it, which the test framework finds leaked otherwise, as the stop of a
     * closing project only asks a process to end. The language servers aren't stopped before the close: one which is
     * stopped in an open project starts again, with a new process, for a request about one of its files, as one which
     * a feature makes late; one which is disposed never starts again.
     */
    private static void close(@NotNull Project project) {
        if (project.isDisposed()) {
            return;
        }
        // Before the close, which disposes the accessor of the project
        var accessor = project.getServiceIfCreated(LanguageServiceAccessor.class);
        List<LanguageServerWrapper> servers = accessor != null ? List.copyOf(accessor.getStartedServers()) : List.of();
        try {
            FileEditorManagerEx.getInstanceEx(project).closeAllFiles();
        } finally {
            PlatformTestUtil.forceCloseProjectWithoutSaving(project);
        }
        waitUntilTheirProcessesEnded(servers);
    }

    /**
     * Waits until the processes of the given language servers have ended, once their project closed, which disposed
     * them: the last process of each, whose pid it keeps once it is stopped, also one which it started again before the
     * close.
     */
    private static void waitUntilTheirProcessesEnded(@NotNull List<LanguageServerWrapper> servers) {
        List<ProcessHandle> processes = servers.stream()
                .map(LanguageServerWrapper::getCurrentProcessId)
                .filter(Objects::nonNull)
                .flatMap(pid -> ProcessHandle.of(pid).stream())
                .toList();
        Supplier<List<Long>> alive = () -> processes.stream()
                .filter(ProcessHandle::isAlive)
                .map(ProcessHandle::pid)
                .toList();
        PlatformTestUtil.waitWithEventsDispatching(
                () -> "the processes of the language servers must end once their project is closed: " + alive.get(),
                () -> alive.get().isEmpty(), SERVER_START_TIMEOUT_SECONDS);
    }

    /**
     * Adds a user-defined language server of the IDE of the given id and name until the end of the test.
     */
    private void addIdeServer(@NotNull String serverId, @NotNull String name) {
        var definition = new UserDefinedLanguageServerDefinition(serverId, null, name, null, null, "ide-server", null,
                Map.of(), false, null, false, null, null, null, null, null, null);
        var registry = LanguageServersRegistry.getInstance();
        Project fixtureProject = myFixture.getProject();
        registry.addServerDefinition(fixtureProject, definition, List.of());
        Disposer.register(getTestRootDisposable(), () -> registry.removeServerDefinition(fixtureProject, definition));
    }

    /**
     * Returns a new directory for a project, which the user trusts, deleted after the test, once its project is
     * closed.
     */
    private @NotNull Path newProjectDir() throws IOException {
        // Its real path, which is the one of the project, whose trust the tests set by its path
        Path dir = FileUtil.createTempDirectory("sharedServers", null, true).toPath().toRealPath();
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(dir.toFile()));
        TrustedProjects.setProjectTrusted(dir, true);
        return dir;
    }

    /**
     * Waits until the current load of the servers of the given project is done.
     */
    private static @NotNull LoadState waitLoaded(@NotNull Project project) {
        CompletableFuture<LoadState> loaded = ProjectServersLoader.getInstance(project).whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the servers of .lsp4ij must load", loaded::isDone,
                SERVER_START_TIMEOUT_SECONDS);
        return loaded.join();
    }

    /**
     * Loads the changes of .lsp4ij of the given project which wait to be loaded, and waits until their load is done,
     * also if it fails.
     */
    private static @NotNull CompletableFuture<LoadState> flushTheChanges(@NotNull Project project) {
        var loader = ProjectServersLoader.getInstance(project);
        assertTrue("changes must wait to be loaded", loader.hasPendingChanges());
        assertTrue(loader.flushChanges());
        var loaded = loader.whenLoaded();
        PlatformTestUtil.waitWithEventsDispatching("the changes must load", loaded::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        return loaded;
    }

    /**
     * Returns the cause of the error of the given load, which completed exceptionally.
     */
    private static @NotNull Throwable causeOf(@NotNull CompletableFuture<LoadState> loaded) {
        assertTrue(loaded.isCompletedExceptionally());
        try {
            loaded.join();
            throw new AssertionError("the load must fail");
        } catch (CompletionException e) {
            return Objects.requireNonNull(e.getCause());
        }
    }

    private @NotNull Notification waitForNotification(@NotNull String message) {
        PlatformTestUtil.waitWithEventsDispatching(message, () -> !notifications.isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(1, notifications.size());
        return notifications.get(0);
    }

    private void waitForNotifications(int count) {
        PlatformTestUtil.waitWithEventsDispatching(count + " notifications must be told",
                () -> notifications.size() >= count, IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(count, notifications.size());
    }

    private @NotNull Notification notificationTitled(@NotNull String title) {
        return notifications.stream()
                .filter(notification -> title.equals(notification.getTitle()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("no notification " + title + " in " + notifications.stream()
                        .map(Notification::getTitle)
                        .toList()));
    }

    /**
     * Asserts that the given notification tells that a load failed for the given reason, with the action which tries
     * again, and stays until the user closes it.
     */
    private static void assertLoadFailed(@NotNull String reason, @NotNull Notification notification) {
        assertEquals(NotificationType.ERROR, notification.getType());
        assertFalse(notification.isExpired());
        assertEquals(LanguageServerBundle.message("language.server.project.load.failed", reason),
                notification.getContent());
        assertEquals(List.of(LanguageServerBundle.message("language.server.project.load.failed.retry")),
                notification.getActions().stream().map(AnAction::getTemplateText).toList());
        assertEquals(LSPNotificationConstants.LSP4IJ_PROJECT_NOT_TRUSTED_NOTIFICATIONS_ID, notification.getGroupId());
    }

    /**
     * Returns the start of the text which tells that the given file in {@code .lsp4ij} can't be read, without its
     * reason, which Gson gives.
     */
    private static @NotNull String unreadable(@NotNull String file) {
        return LanguageServerBundle.message("language.server.project.folder.read.failed", file, "");
    }

    /**
     * Returns the errors which are logged until the end of the test, by LSP4IJ, whose logger logs to the logging of
     * the JDK, and by the IDE, as for an error which a task of a thread of its pool throws.
     */
    private @NotNull List<Throwable> recordErrors() {
        List<Throwable> errors = new CopyOnWriteArrayList<>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getLevel().intValue() >= Level.SEVERE.intValue()
                        && !"#TestFramework".equals(record.getLoggerName())) {
                    errors.add(record.getThrown() != null ? record.getThrown() : new Throwable(record.getMessage()));
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        var root = Logger.getLogger("");
        root.addHandler(handler);
        Disposer.register(getTestRootDisposable(), () -> root.removeHandler(handler));
        return errors;
    }

    /**
     * Makes the given file, which a test wrote again with a text of the same length, newer on disk, as the refresh of
     * the VFS, which compares their lengths and their times, may otherwise miss the change, within the resolution of the
     * time of the file system.
     */
    private static void touch(@NotNull Path file) throws IOException {
        Files.setLastModifiedTime(file, FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis() + 2000));
    }

    /**
     * A cancellation which isn't a {@link CancellationException}.
     */
    private static final class Stopped extends RuntimeException implements ControlFlowException {
    }

    /**
     * Returns the ids of the actions of the IDE which run until the end of the test, as the trust dialog.
     */
    private @NotNull List<String> listenToActions() {
        List<String> performed = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(AnActionListener.TOPIC, new AnActionListener() {
                    @Override
                    public void beforeActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event) {
                        String id = ActionManager.getInstance().getId(action);
                        if (TRUST_PROJECT_DIALOG_ACTION_ID.equals(id)) {
                            performed.add(id);
                        }
                    }
                });
        return performed;
    }

    /**
     * Runs the action Trust Project... of the given notification, whose trust dialog of the IDE, which is modal, the
     * given answer closes.
     */
    private static void answerTheTrustDialog(@NotNull Notification notification, @NotNull TestDialog answer) {
        assertEquals("the trust dialog of the IDE must show once", 1, clickTrustProject(notification, answer));
    }

    /**
     * Runs the action Trust Project... of the given notification of a project which is trusted, which shows no dialog.
     */
    private static void clickWithoutTheTrustDialog(@NotNull Notification notification) {
        assertEquals("no dialog must show", 0, clickTrustProject(notification, TestDialog.NO));
    }

    /**
     * Runs the action Trust Project... of the given notification, whose dialogs the given answer closes, and returns
     * how many showed.
     */
    private static int clickTrustProject(@NotNull Notification notification, @NotNull TestDialog answer) {
        List<String> dialogs = new CopyOnWriteArrayList<>();
        TestDialog previous = TestDialogManager.setTestDialog(message -> {
            dialogs.add(message);
            return answer.show(message);
        });
        try {
            fire(notification, LanguageServerBundle.message("language.server.project.not.trusted.trust"));
        } finally {
            TestDialogManager.setTestDialog(previous);
        }
        return dialogs.size();
    }

    /**
     * Returns the descriptor of the debug adapter which the run of the given run configuration starts.
     */
    private static @NotNull DebugAdapterDescriptor descriptorOfTheRun(@NotNull Project project,
                                                                      @NotNull DAPRunConfiguration configuration)
            throws Exception {
        var executor = DefaultDebugExecutor.getDebugExecutorInstance();
        var environment = ExecutionEnvironmentBuilder.create(project, executor, configuration).build();
        var state = (DAPCommandLineState) configuration.getState(executor, environment);
        assertNotNull(state);
        return state.getServerDescriptor();
    }

    private static @Nullable ProjectUserDefinedLanguageServerDefinition serverOf(@NotNull Project project,
                                                                                 @NotNull String serverId) {
        var servers = ProjectLanguageServers.getInstanceIfCreated(project);
        return servers != null ? servers.getServerDefinition(serverId) : null;
    }

    private static @Nullable ProjectUserDefinedDebugAdapterServerDefinition adapterOf(@NotNull Project project,
                                                                                      @NotNull String adapterId) {
        var adapters = ProjectDebugAdapters.getInstanceIfCreated(project);
        return adapters != null ? adapters.getDebugAdapterServer(adapterId) : null;
    }

    /**
     * Waits until a language server of the given definition in the given project has opened the given file.
     */
    private static void waitUntilConnected(@NotNull Project project,
                                           @NotNull VirtualFile file,
                                           @NotNull LanguageServerDefinition definition,
                                           @NotNull String message) {
        PlatformTestUtil.waitWithEventsDispatching(message, () -> getServers(project, definition).stream()
                .anyMatch(server -> server.isConnectedTo(server.toUri(file))), SERVER_START_TIMEOUT_SECONDS);
    }

    private static @NotNull List<LanguageServerWrapper> getServers(@NotNull Project project,
                                                                     @NotNull LanguageServerDefinition definition) {
        return LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                .filter(server -> server.getServerDefinition() == definition)
                .toList();
    }

    private static @NotNull VirtualFile findFile(@NotNull Path path) {
        VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(path.toString(), file);
        return file;
    }

    /**
     * Returns the exception breakpoint filters of a debug session, of which the one of the given id is on.
     */
    private static @NotNull FilterItemSettings exceptionFilters(@NotNull String enabled) {
        var filter = new ExceptionBreakpointsFilter();
        filter.setFilter(enabled);
        filter.setLabel(enabled);
        filter.setDefault_(true);
        var settings = new FilterItemSettings();
        settings.setExceptionBreakpointsFilters(new ArrayList<>(List.of(filter)));
        return settings;
    }

    /**
     * Writes the folder of a language server of the given id and name, which serves {@link #PATTERN}, in
     * {@code .lsp4ij/lsp/} of the given project.
     */
    private static void writeLanguageServer(@NotNull Path project,
                                            @NotNull String folderName,
                                            @NotNull String serverId,
                                            @NotNull String name,
                                            @NotNull String command) throws IOException {
        var template = new JsonObject();
        template.addProperty("id", serverId);
        template.addProperty("name", name);
        var programArgs = new JsonObject();
        programArgs.addProperty("default", command);
        template.add("programArgs", programArgs);
        var patterns = new JsonArray();
        patterns.add(PATTERN);
        var fileType = new JsonObject();
        fileType.add("patterns", patterns);
        var mapping = new JsonObject();
        mapping.add("fileType", fileType);
        var mappings = new JsonArray();
        mappings.add(mapping);
        template.add("fileTypeMappings", mappings);
        write(project.resolve(".lsp4ij").resolve("lsp").resolve(folderName).resolve("template.json"),
                GSON.toJson(template));
    }

    /**
     * Writes the folder of a debug adapter of the given id and name, with a launch configuration, in
     * {@code .lsp4ij/dap/} of the given project.
     */
    private static void writeDebugAdapter(@NotNull Path project,
                                          @NotNull String folderName,
                                          @NotNull String adapterId,
                                          @NotNull String name) throws IOException {
        var template = new JsonObject();
        template.addProperty("id", adapterId);
        template.addProperty("name", name);
        var launch = new JsonObject();
        launch.addProperty("default", "adapter");
        template.add("launch", launch);
        Path folder = project.resolve(".lsp4ij").resolve("dap").resolve(folderName);
        write(folder.resolve("template.json"), GSON.toJson(template));
        write(folder.resolve("launch.json"), "{\"name\": \"Debug file\", \"request\": \"launch\"}");
    }

    /**
     * Returns the id of the given text of a {@code template.json}.
     */
    private static @NotNull String idOf(@Nullable String template) {
        assertNotNull(template);
        return JsonParser.parseString(template).getAsJsonObject().get("id").getAsString();
    }

    private static @NotNull String idIn(@NotNull Path folder) throws IOException {
        return templateIn(folder).get("id").getAsString();
    }

    private static @NotNull String nameIn(@NotNull Path folder) throws IOException {
        return templateIn(folder).get("name").getAsString();
    }

    private static @NotNull JsonObject templateIn(@NotNull Path folder) throws IOException {
        return JsonParser.parseString(Files.readString(folder.resolve("template.json"))).getAsJsonObject();
    }

    /**
     * Returns the files of the given revision of a folder but its {@code template.json}, by their paths.
     */
    private static @NotNull Map<String, String> withoutTemplate(@NotNull FolderRevision revision) {
        Map<String, String> files = new HashMap<>(revision.files());
        files.remove("template.json");
        return files;
    }

    /**
     * Returns a template of the test of the given release and configuration, whose language server serves
     * {@link #PATTERN}.
     */
    private static @NotNull LanguageServerTemplate loaderTemplate(@NotNull String lastChanged,
                                                                  @NotNull String configuration) {
        var template = new LanguageServerTemplate();
        template.setId("project-servers-loader-test-template");
        template.setName("Loader template");
        template.setLastChanged(lastChanged);
        template.setConfiguration(configuration);
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(PATTERN), null));
        return template;
    }

    private static void write(@NotNull Path file, @NotNull String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }

    /**
     * Returns the command which starts {@link MockLanguageServer} in another JVM, which talks LSP on its standard input
     * and output, with the classes which it needs: its own, those of LSP4J, and Gson.
     */
    private static @NotNull String mockServerCommand() {
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classpath = Arrays.stream(new String[]{
                        PathManager.getJarPathForClass(MockLanguageServer.class),
                        jarOfTheTests("org.eclipse.lsp4j", LanguageServer.class),
                        jarOfTheTests("org.eclipse.lsp4j.jsonrpc", Launcher.class),
                        jarOfTheTests("gson", Gson.class),
                        PathManager.getJarPathForClass(NotNull.class)})
                .filter(Objects::nonNull)
                .distinct()
                .collect(Collectors.joining(File.pathSeparator));
        return "\"" + java + "\" -cp \"" + classpath + "\" " + MockLanguageServer.class.getName();
    }

    /**
     * Returns the jar of the given library which the tests are built with, on their class path, rather than the one
     * where the tests load its classes from, which may be another version which the IDE bundles, as IntelliJ IDEA (IU)
     * bundles LSP4J, so that the language server doesn't depend on the IDE which runs the tests: the jar of the given
     * class only if the class path has no jar of the library.
     *
     * @param library the name of the jar of the library, without its version, as {@code gson}.
     * @param inJar   a class of the library.
     */
    private static @Nullable String jarOfTheTests(@NotNull String library, @NotNull Class<?> inJar) {
        var jar = Pattern.compile(Pattern.quote(library) + "-\\d[^/\\\\]*\\.jar");
        return Arrays.stream(System.getProperty("java.class.path", "").split(Pattern.quote(File.pathSeparator)))
                .filter(entry -> !entry.isEmpty())
                .filter(entry -> jar.matcher(Path.of(entry).getFileName().toString()).matches())
                .findFirst()
                .orElseGet(() -> PathManager.getJarPathForClass(inJar));
    }
}
