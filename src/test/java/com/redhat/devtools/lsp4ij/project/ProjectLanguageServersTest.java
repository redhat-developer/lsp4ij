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
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry.UpdateServerDefinitionRequest;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers.WriteResult;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionServerInstancesTest;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings.LanguageServerDefinitionSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;

/**
 * The language servers which a project shares in {@code .lsp4ij/lsp/} (#2588) serve the files of that project only,
 * with two open projects: this one, A, which shares them, and another one, B. The methods of the registry without a
 * project, and its listeners, never see them; a language server of the project replaces the one of the IDE with its id
 * in this project only; and the values which belong to this machine stay in memory.
 */
public class ProjectLanguageServersTest extends ProjectLanguageServersTestCase {

    public void testAProjectServerStartsForAFileOfItsProjectAndNeverInAnother() throws Exception {
        VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();
        VirtualFile fileOfB = myFixture.getTempDirFixture().createFile("b.pls", "");
        FileEditorManager.getInstance(otherProject).openFile(fileOfB, true);

        var projectServer = registerProjectServer(UUID.randomUUID().toString());

        waitUntilConnected(getProject(), fileOfA, projectServer, "the project server must open the file of its project");
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        var psiFileOfB = PsiManager.getInstance(otherProject).findFile(fileOfB);
        assertNotNull(psiFileOfB);
        List<LanguageServerItem> serversOfB = LanguageServiceAccessor.getInstance(otherProject)
                .getLanguageServers(psiFileOfB, null, null).get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertTrue("the file of the other project must get no language server of this project",
                serversOfB.stream().noneMatch(server -> server.getServerDefinition() == projectServer));
        assertEquals("the other project must never start the project server", List.of(),
                getServers(otherProject, projectServer));
        assertTrue(LanguageServersRegistry.getInstance().isFileSupported(fileOfA, getProject()));
        assertFalse(LanguageServersRegistry.getInstance().isFileSupported(fileOfB, otherProject));
    }

    public void testTheStartTakesTheCommandAndTheTransportOfOneRead() {
        // What one read of the start gives, which differs from the command and the transport of the model: a start
        // which overlaps a write of the folder never takes the command of one with the transport of the other
        var read = new CommandLineAndTransport("read-server --stdio", UserDefinedTransport.STDIO);
        var projectServer = new ProjectUserDefinedLanguageServerDefinition(getProject(),
                model(UUID.randomUUID().toString(), PATTERN).toBuilder()
                        .command("model-server --port ${port}")
                        .transport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0))
                        .build(),
                folder(getProject(), "read")) {
            @Override
            protected @NotNull CommandLineAndTransport getCommandLineAndTransport() {
                return read;
            }
        };

        var provider = assertInstanceOf(projectServer.createConnectionProvider(getProject()),
                UserDefinedStreamConnectionProvider.class);

        assertEquals(List.of("read-server", "--stdio"), provider.getCommands());
    }

    public void testTheProjectServersAreThoseOfTheirProjectOnly() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var registry = LanguageServersRegistry.getInstance();

        assertTrue(registry.getServerDefinitions(getProject()).contains(projectServer));
        assertSame(projectServer, registry.getServerDefinition(getProject(), serverId));

        assertFalse("the methods without a project give the servers of the IDE and of the plugins only",
                registry.getServerDefinitions().contains(projectServer));
        assertNull(registry.getServerDefinition(serverId));
        assertFalse(registry.getServerDefinitions(otherProject).contains(projectServer));
        assertNull(registry.getServerDefinition(otherProject, serverId));
        assertTrue("the language servers of the IDE and of the plugins are those of each project too",
                registry.getServerDefinitions(getProject()).containsAll(registry.getServerDefinitions()));
    }

    public void testTheSameIdInTwoProjectsGivesEachProjectItsOwnLanguageServer() throws IOException {
        // As when a project is cloned, with its folder .lsp4ij/lsp/
        String serverId = UUID.randomUUID().toString();
        VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();
        VirtualFile fileOfB = myFixture.getTempDirFixture().createFile("b.pls", "");
        FileEditorManager.getInstance(otherProject).openFile(fileOfB, true);

        var serverOfA = registerProjectServer(getProject(), serverId, newMockServer());
        var serverOfB = registerProjectServer(otherProject, serverId, newMockServer());

        waitUntilConnected(getProject(), fileOfA, serverOfA, "this project must start its own language server");
        waitUntilConnected(otherProject, fileOfB, serverOfB, "the other project must start its own language server");
        var registry = LanguageServersRegistry.getInstance();
        assertSame(serverOfA, registry.getServerDefinition(getProject(), serverId));
        assertSame(serverOfB, registry.getServerDefinition(otherProject, serverId));
        assertEquals(List.of(), getServers(getProject(), serverOfB));
        assertEquals(List.of(), getServers(otherProject, serverOfA));
        assertNull(registry.getServerDefinition(serverId));
    }

    public void testAProjectServerReplacesTheIdeServerOfItsIdInItsProjectOnly() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        VirtualFile fileOfA = myFixture.configureByText("a.pls", "").getVirtualFile();
        VirtualFile fileOfB = myFixture.getTempDirFixture().createFile("b.pls", "");
        FileEditorManager.getInstance(otherProject).openFile(fileOfB, true);
        waitUntilConnected(getProject(), fileOfA, ideServer, "the IDE server must open the file of this project");
        waitUntilConnected(otherProject, fileOfB, ideServer, "the IDE server must open the file of the other project");

        var projectServer = registerProjectServer(serverId);

        waitUntilConnected(getProject(), fileOfA, projectServer, "the project server must replace the IDE server");
        assertEquals("the IDE server must stop in the project which replaces it", List.of(),
                getServers(getProject(), ideServer));
        assertFalse("the other project must keep the IDE server", getServers(otherProject, ideServer).isEmpty());
        var registry = LanguageServersRegistry.getInstance();
        assertSame(projectServer, registry.getServerDefinition(getProject(), serverId));
        assertSame(ideServer, registry.getServerDefinition(otherProject, serverId));
        assertSame(ideServer, registry.getServerDefinition(serverId));
        assertFalse(registry.getServerDefinitions(getProject()).contains(ideServer));
        assertTrue(registry.getServerDefinitions(otherProject).contains(ideServer));

        // Through the registry, which gives it to its project
        registry.removeServerDefinition(getProject(), projectServer);
        projectServers.remove(projectServer);

        waitUntilConnected(getProject(), fileOfA, ideServer, "the IDE server must come back once the project server goes");
        assertEquals(List.of(), getServers(getProject(), projectServer));
        assertSame(ideServer, registry.getServerDefinition(getProject(), serverId));
    }

    public void testAProjectServerTellsNoLanguageServerWhichItDoesNotConcern() throws Exception {
        // An IDE server which a project server replaces, and another one, which runs for a file of this project
        String shadowedId = UUID.randomUUID().toString();
        addIdeServer(shadowedId, "Shadowed");
        var unrelatedMock = newMockServer();
        var unrelated = addIdeServer(UUID.randomUUID().toString(), "Unrelated", "*.unrelated", unrelatedMock);
        VirtualFile file = myFixture.configureByText("u.unrelated", "").getVirtualFile();
        waitUntilConnected(getProject(), file, unrelated, "the unrelated IDE server must open its file");
        var wrapper = getServers(getProject(), unrelated).get(0);
        var languageServer = wrapper.getLanguageServer();
        var changes = unrelatedMock.getWorkspaceService().getConfigurationChanges();
        int changesBefore = awaitStartupConfiguration(wrapper, changes);

        registerProjectServer(shadowedId);

        // The language servers are told later, on the event dispatch thread, and through the notifications of their
        // wrapper, which keep their order: a marker sent once they are told arrives after what they are told
        dispatchTheEventsQueuedSoFar();
        var marker = sendMarker(wrapper, changes, "after");
        var received = List.copyOf(changes);
        assertEquals("the unrelated language server must get no configuration", List.of(marker),
                received.subList(changesBefore, received.size()).stream().map(DidChangeConfigurationParams::getSettings).toList());
        assertSame("the unrelated language server must not restart", languageServer, wrapper.getLanguageServer());
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
    }

    public void testAProjectServerTellsNoLanguageServerWhoseSettingsItDoesNotChange() throws Exception {
        // Settings which another IDE stored for a language server named Shared, which two language servers of the IDE
        // have, so that they apply to none: a language server of the project named Shared too, which replaces one of
        // them, and then no longer does, changes nothing for the other one
        String shadowedId = UUID.randomUUID().toString();
        addIdeServer(shadowedId, "Shared");
        var otherMock = newMockServer();
        var other = addIdeServer(UUID.randomUUID().toString(), "Shared", "*.other", otherMock);
        var stored = new LanguageServerDefinitionSettings();
        stored.setConfigurationContent("{\"stored\": true}");
        stored.setServerName("Shared");
        ProjectLanguageServerSettings.getInstance(getProject()).updateSettings(UUID.randomUUID().toString(), stored, false);
        VirtualFile file = myFixture.configureByText("o.other", "").getVirtualFile();
        waitUntilConnected(getProject(), file, other, "the other IDE server must open its file");
        var wrapper = getServers(getProject(), other).get(0);
        var changes = otherMock.getWorkspaceService().getConfigurationChanges();
        int changesBefore = awaitStartupConfiguration(wrapper, changes);

        var projectServer = registerProjectServer(newProjectServer(getProject(),
                model(shadowedId, PATTERN).toBuilder().name("Shared").build(), folder(getProject(), "shared"),
                newMockServer()));
        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
        projectServers.remove(projectServer);

        dispatchTheEventsQueuedSoFar();
        var marker = sendMarker(wrapper, changes, "after");
        var received = List.copyOf(changes);
        assertEquals("the settings of the other language server never changed", List.of(marker),
                received.subList(changesBefore, received.size()).stream().map(DidChangeConfigurationParams::getSettings).toList());
    }

    public void testAProjectServerWithTheIdOfAPluginServerIsRefused() {
        var pluginServer = LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                .filter(server -> !(server instanceof UserDefinedLanguageServerDefinition))
                .findFirst()
                .orElseThrow();
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });

        var refused = ProjectLanguageServers.getInstance(getProject())
                .register(model(pluginServer.getId(), PATTERN), folder(getProject(), "refused"));

        assertNull(refused);
        assertSame(pluginServer, LanguageServersRegistry.getInstance().getServerDefinition(getProject(), pluginServer.getId()));
        assertEquals(List.of(), List.copyOf(ProjectLanguageServers.getInstance(getProject()).getServerDefinitions()));
        PlatformTestUtil.waitWithEventsDispatching("the refusal must be told",
                () -> notifications.stream().anyMatch(notification -> "Project server".equals(notification.getTitle())
                        && notification.getContent().contains("plugin")), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAPluginInstalledWithoutARestartRemovesTheProjectServerOfItsId() {
        String serverId = UUID.randomUUID().toString();
        VirtualFile file = myFixture.configureByText("a.pls", "").getVirtualFile();
        var projectServer = registerProjectServer(serverId);
        waitUntilConnected(getProject(), file, projectServer, "the project server must open the file of its project");
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        var plugin = new ServerExtensionPointBean();
        plugin.id = serverId;
        plugin.name = "Plugin server";
        plugin.factoryClass = ExtensionServerInstancesTest.FactoryWithoutRoot.class.getName();
        plugin.setPluginDescriptor(Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij"))));
        var unload = Disposer.newDisposable("plugin of " + serverId);
        try {
            ServerExtensionPointBean.EP_NAME.getPoint().registerExtension(plugin, unload);

            var registry = LanguageServersRegistry.getInstance();
            var pluginServer = registry.getServerDefinition(serverId);
            assertInstanceOf(pluginServer, ExtensionLanguageServerDefinition.class);
            assertSame("the project must resolve the language server of the plugin", pluginServer,
                    registry.getServerDefinition(getProject(), serverId));
            assertNull("the project server must be unregistered",
                    ProjectLanguageServers.getInstance(getProject()).getServerDefinition(serverId));
            assertEquals("the project server must stop", List.of(), getServers(getProject(), projectServer));
            PlatformTestUtil.waitWithEventsDispatching("the removal must be told",
                    () -> notifications.stream().anyMatch(notification -> "Project server".equals(notification.getTitle())
                            && notification.getContent().contains("Plugin server")), IN_MEMORY_TIMEOUT_SECONDS);
        } finally {
            Disposer.dispose(unload);
        }
    }

    public void testTheManagerOfItsProjectStartsAProjectServerById() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);

        // Without an open file of the project server, which would start it anyway
        var forceStart = new LanguageServerManager.StartOptions().setForceStart(true);
        LanguageServerManager.getInstance(getProject()).start(serverId, forceStart);

        PlatformTestUtil.waitWithEventsDispatching("the project server must start",
                () -> LanguageServerManager.getInstance(getProject()).getServerStatus(serverId) == ServerStatus.started,
                SERVER_START_TIMEOUT_SECONDS);
        assertFalse(getServers(getProject(), projectServer).isEmpty());
        assertNull("the other project has no language server of that id",
                LanguageServerManager.getInstance(otherProject).getServerStatus(serverId));
        LanguageServerManager.getInstance(otherProject).start(serverId, forceStart);
        assertEquals(List.of(), getServers(otherProject, projectServer));
    }

    public void testTheSettingsOfTheProjectResolveTheIdOfAProjectServer() {
        String projectServerId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(UUID.randomUUID().toString(), "Shared");
        var projectSettings = ProjectLanguageServerSettings.getInstance(getProject());
        // Settings stored with the id of the project server, and the name of the IDE server, as another IDE can
        var stored = new LanguageServerDefinitionSettings();
        stored.setConfigurationContent("{\"shared\": true}");
        stored.setServerName("Shared");
        projectSettings.updateSettings(projectServerId, stored, false);
        assertNotNull("without a language server of their id, the settings find the IDE server by its name",
                projectSettings.getLanguageServerSettings(ideServer.getId()));

        registerProjectServer(projectServerId);

        var settings = projectSettings.getLanguageServerSettings(projectServerId);
        assertNotNull(settings);
        assertEquals("{\"shared\": true}", settings.getConfigurationContent());
        assertNull("the settings are those of the project server, whose id they are stored with",
                projectSettings.getLanguageServerSettings(ideServer.getId()));
    }

    public void testTheLanguagesOfAProjectServerAreThoseOfAllProjectsUntilItsProjectCloses() throws Exception {
        var registry = LanguageServersRegistry.getInstance();
        var fileTypes = FileTypeManager.getInstance();
        // A language which no language server has, as the registry finds it for a pattern
        var fileType = Arrays.stream(fileTypes.getRegisteredFileTypes())
                .filter(LanguageFileType.class::isInstance)
                .map(LanguageFileType.class::cast)
                .filter(type -> !registry.getSupportedLanguages().contains(type.getLanguage()))
                .filter(type -> extensionOf(type) != null)
                .min(Comparator.comparing(FileType::getName))
                .orElseThrow();
        var language = fileType.getLanguage();
        String extension = extensionOf(fileType);
        VirtualFile file = myFixture.getTempDirFixture().createFile("supported." + extension, "");
        assertFalse(registry.isFileSupported(file, language));

        // A language server of the other project, which the IDE registers its providers for, as for all projects
        registerProjectServer(newProjectServer(otherProject, model(UUID.randomUUID().toString(), "*." + extension),
                folder(otherProject, "languages"), newMockServer()));

        assertTrue(registry.getSupportedLanguages().contains(language));
        assertTrue(registry.isFileSupported(file, language));

        Disposer.dispose(otherProjectLifetime);

        assertTrue(otherProject.isDisposed());
        assertFalse("the language of a closed project is no longer one of a language server",
                registry.getSupportedLanguages().contains(language));
        assertFalse(registry.isFileSupported(file, language));
    }

    public void testAChangeOfAnInstallerIsHeardOnceByTheProjectOfTheServerOnly() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var applicationEvents = recordApplicationEvents();
        List<LanguageServerChangedEvent> eventsOfA = new CopyOnWriteArrayList<>();
        List<LanguageServerChangedEvent> eventsOfB = new CopyOnWriteArrayList<>();
        ProjectLanguageServers.getInstance(getProject()).addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                eventsOfA.add(event);
            }
        });
        ProjectLanguageServers.getInstance(otherProject).addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                eventsOfB.add(event);
            }
        });

        // An installer without a project tells each open project, as UICommandLineUpdater does
        new UICommandLineUpdater(projectServer, null).setCommandLine("installed-server --stdio");
        // Its write of the folder comes later
        dispatchTheEventsQueuedSoFar();

        assertEquals(1, eventsOfA.size());
        assertSame(UpdatedBy.INSTALLER, eventsOfA.get(0).getUpdatedBy());
        assertTrue(eventsOfA.get(0).commandChanged);
        assertSame(getProject(), eventsOfA.get(0).getProject());
        assertEquals(List.of(), eventsOfB);
        assertEquals(List.of(), applicationEvents);
    }

    public void testNothingChangesOnceTheProjectIsClosed() throws Exception {
        var servers = ProjectLanguageServers.getInstance(otherProject);
        var registered = registerProjectServer(newProjectServer(otherProject,
                model(UUID.randomUUID().toString(), PATTERN), folder(otherProject, "registered"), newMockServer()));
        var notRegistered = newProjectServer(otherProject, model(UUID.randomUUID().toString(), PATTERN),
                folder(otherProject, "not-registered"), newMockServer());

        Disposer.dispose(otherProjectLifetime);

        assertTrue(otherProject.isDisposed());
        assertFalse(servers.register(notRegistered));
        assertTrue(servers.getServerDefinitions().isEmpty());
        servers.unregister(registered);
        assertEquals(WriteResult.FAILED,
                servers.write(registered, registered.getModel().toBuilder().command("other-server").build()));
        var update = servers.update(registered, new UpdateServerDefinitionRequest(otherProject, registered, "Renamed",
                null, "other-server", null, Map.of(), true, mappings(PATTERN), "{}", null, null,
                UserDefinedTransport.STDIO, null), true);
        assertEquals(WriteResult.FAILED, update.write());
        assertNull(update.event());
        assertFalse("the folder of a closed project isn't written", Files.exists(registered.getFolder()));
        assertEquals("Project server", registered.getDisplayName());
    }

    public void testTheLanguageServersOfAProjectChangeOnTheEventDispatchThreadOnly() throws Exception {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "project-server"), newMockServer());

        var registration = ApplicationManager.getApplication().executeOnPooledThread(() -> servers.register(projectServer));

        PlatformTestUtil.waitWithEventsDispatching("the registration must end", registration::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        try {
            registration.get();
            fail("a registration from another thread than the event dispatch thread must fail");
        } catch (ExecutionException e) {
            assertTrue(String.valueOf(e.getCause().getMessage()), e.getCause().getMessage().contains("Event Dispatch Thread"));
        }
        assertNull(servers.getServerDefinition(projectServer.getId()));
    }

    public void testTheValuesOfThisMachineStayInMemoryAndNeverReachTheSettingsOfTheIde() {
        String serverId = UUID.randomUUID().toString();
        var projectServer = registerProjectServer(serverId);
        var store = UserDefinedLanguageServerStore.of(projectServer);
        assertNotSame(UserDefinedLanguageServerStore.ide(), store);
        assertNotNull("the installer needs the settings of the project server to set its flag",
                store.getItemSettings(serverId));

        store.localValues().setInputValues(serverId, Map.of("path", "/machine/path"));
        store.localValues().setInstallAlreadyDone(serverId, true);

        assertEquals(Map.of("path", "/machine/path"), store.localValues().getInputValues(serverId));
        assertTrue(store.localValues().isInstallAlreadyDone(serverId));
        assertNull("the settings of the IDE have no entry of the project server",
                UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(serverId));
        assertEquals(Map.of(), UserDefinedLanguageServerStore.ide().localValues().getInputValues(serverId));
        assertFalse(UserDefinedLanguageServerStore.ide().localValues().isInstallAlreadyDone(serverId));

        // Forgotten with the project server, as the settings of the IDE forget those of a removed language server
        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
        projectServers.remove(projectServer);
        assertEquals(Map.of(), store.localValues().getInputValues(serverId));
        assertFalse(store.localValues().isInstallAlreadyDone(serverId));
    }

    public void testTheFileExtensionsOfALanguageIdAreThoseOfTheIdeOnly() {
        var registry = LanguageServersRegistry.getInstance();
        // A language id which no language server has, whose file extensions choose the TextMate grammar of a code block
        // of Markdown, and are those of the IDE and of the plugins
        String languageId = "language-" + UUID.randomUUID();
        var mappings = List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(PATTERN), languageId));
        var model = model(UUID.randomUUID().toString(), PATTERN).toBuilder().mappings(mappings).build();
        Path folder = folder(otherProject, "extensions");

        var projectServer = registerProjectServer(newProjectServer(otherProject, model, folder, newMockServer()));
        assertNull("a language server of a project gives no file extension to the IDE",
                registry.getFileExtensions(languageId));

        ProjectLanguageServers.getInstance(otherProject).unregister(projectServer);
        projectServers.remove(projectServer);
        registerProjectServer(newProjectServer(otherProject, model, folder, newMockServer()));
        Disposer.dispose(otherProjectLifetime);

        assertNull("nor when it is registered again, or its project closes", registry.getFileExtensions(languageId));
        addIdeServer(UUID.randomUUID().toString(), "IDE server", mappings, newMockServer());
        assertEquals(List.of("pls"), registry.getFileExtensions(languageId));
    }

    public void testTheListenersOfTheRegistryHearNothingOfTheProjectServers() {
        String serverId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(serverId, "IDE server");
        var applicationEvents = recordApplicationEvents();
        List<String> projectEvents = new CopyOnWriteArrayList<>();
        ProjectLanguageServers.getInstance(getProject()).addLanguageServerDefinitionListener(new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                event.serverDefinitions.forEach(server -> projectEvents.add("added " + kindOf(server)));
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                event.serverDefinitions.forEach(server -> projectEvents.add("removed " + kindOf(server)));
            }
        });

        var projectServer = registerProjectServer(serverId);
        ProjectLanguageServers.getInstance(getProject()).unregister(projectServer);
        projectServers.remove(projectServer);

        assertEquals("the listeners of the registry never hear of a project server", List.of(), applicationEvents);
        assertEquals("the project replaces the IDE server by the project server, and back",
                List.of("removed IDE", "added project", "removed project", "added IDE"), projectEvents);
        assertSame(ideServer, LanguageServersRegistry.getInstance().getServerDefinition(getProject(), serverId));
    }

    public void testALanguageServerWhichAListenerUnregistersBeforeItIsToldIsntToldAsAdded() {
        String shadowedId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(shadowedId, "IDE server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        var first = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "first"), newMockServer());
        var second = newProjectServer(getProject(), model(shadowedId, PATTERN), folder(getProject(), "second"),
                newMockServer());
        projectServers.addAll(List.of(first, second));
        Map<LanguageServerDefinition, String> names = Map.of(first, "first", second, "second", ideServer, "IDE");
        List<String> events = new CopyOnWriteArrayList<>();
        // As the explorer would show the second one, which isn't registered, after its removal
        listen(servers, new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                event.serverDefinitions.forEach(server -> events.add("added " + names.get(server)));
                if (event.serverDefinitions.contains(first)) {
                    servers.unregister(second);
                }
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                event.serverDefinitions.forEach(server -> events.add("removed " + names.get(server)));
            }
        });

        // Of the language servers registered together, as the load of the folders of the project does
        servers.registerTogether(() -> {
            assertTrue(servers.register(first));
            assertTrue(servers.register(second));
        });

        assertEquals(List.of("added first", "removed second", "added IDE"), events);
        assertSame(first, servers.getServerDefinition(first.getId()));
        assertNull(servers.getServerDefinition(shadowedId));
        assertSame(ideServer, LanguageServersRegistry.getInstance().getServerDefinition(getProject(), shadowedId));
    }

    public void testALanguageServerWhichAListenerOfTheRemovalOfTheOneItShadowsUnregistersIsntToldAsAdded() {
        String shadowedId = UUID.randomUUID().toString();
        var ideServer = addIdeServer(shadowedId, "IDE server");
        var servers = ProjectLanguageServers.getInstance(getProject());
        var projectServer = newProjectServer(getProject(), model(shadowedId, PATTERN), folder(getProject(), "project"),
                newMockServer());
        projectServers.add(projectServer);
        Map<LanguageServerDefinition, String> names = Map.of(projectServer, "project", ideServer, "IDE");
        List<String> events = new CopyOnWriteArrayList<>();
        listen(servers, new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                event.serverDefinitions.forEach(server -> events.add("added " + names.get(server)));
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                event.serverDefinitions.forEach(server -> events.add("removed " + names.get(server)));
                if (event.serverDefinitions.contains(ideServer)) {
                    servers.unregister(projectServer);
                }
            }
        });

        assertFalse("a listener unregistered it as it was added", servers.register(projectServer));

        assertEquals(List.of("removed IDE", "removed project", "added IDE"), events);
        assertNull(servers.getServerDefinition(shadowedId));
        assertSame(ideServer, LanguageServersRegistry.getInstance().getServerDefinition(getProject(), shadowedId));
    }

    public void testTheListenersAreToldOfTheLanguageServersRegisteredAlsoIfTheUpdateOfTheLanguagesIsCancelled() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var first = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "first"), newMockServer());
        var second = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "second"), newMockServer());
        var alone = newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "alone"), newMockServer());
        projectServers.addAll(List.of(first, second, alone));
        Map<LanguageServerDefinition, String> names = Map.of(first, "first", second, "second", alone, "alone");
        List<String> events = new CopyOnWriteArrayList<>();
        listen(servers, new RecordingListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                event.serverDefinitions.forEach(server -> events.add("added " + names.get(server)));
            }
        });
        // The update of the languages matches the pattern of the language servers with those of the file types, once
        // each of them is registered: the first match of the pattern itself cancels it
        var cancelling = new AtomicBoolean();
        FileNameMatcher cancellingMatcher = new FileNameMatcher() {
            @Override
            public boolean acceptsCharSequence(@NotNull CharSequence fileName) {
                if (PATTERN.contentEquals(fileName) && cancelling.compareAndSet(true, false)) {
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
        WriteAction.run(() -> fileTypes.associate(PlainTextFileType.INSTANCE, cancellingMatcher));
        Disposer.register(getTestRootDisposable(),
                () -> WriteAction.run(() -> fileTypes.removeAssociation(PlainTextFileType.INSTANCE, cancellingMatcher)));

        cancelling.set(true);
        assertThrows(ProcessCanceledException.class, () -> servers.registerTogether(() -> {
            assertTrue(servers.register(first));
            assertTrue(servers.register(second));
        }));
        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        cancelling.set(true);
        assertThrows(ProcessCanceledException.class, () -> servers.register(alone));
        assertFalse("the update of the languages must have been cancelled", cancelling.get());

        assertEquals("they are registered", List.of("added first", "added second", "added alone"), events);
        assertSame(alone, servers.getServerDefinition(alone.getId()));
    }

    public void testTheListenersAreToldOfALanguageServerUnregisteredAlsoIfTheUpdateOfTheLanguagesIsCancelled() {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var removed = registerProjectServer(newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "removed"), newMockServer()));
        registerProjectServer(newProjectServer(getProject(), model(UUID.randomUUID().toString(), PATTERN),
                folder(getProject(), "staying"), newMockServer()));
        List<String> events = new CopyOnWriteArrayList<>();
        listen(servers, new RecordingListener() {
            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                event.serverDefinitions.forEach(server -> events.add("removed " + server.getId()));
            }
        });
        // The update of the languages matches the pattern of the language server which stays with those of the file
        // types: each match of the pattern itself is counted, and the first one once it is armed cancels the update
        var cancelling = new AtomicBoolean();
        var matches = new AtomicInteger();
        FileNameMatcher cancellingMatcher = new FileNameMatcher() {
            @Override
            public boolean acceptsCharSequence(@NotNull CharSequence fileName) {
                if (PATTERN.contentEquals(fileName)) {
                    matches.incrementAndGet();
                    if (cancelling.compareAndSet(true, false)) {
                        throw new ProcessCanceledException();
                    }
                }
                return false;
            }

            @Override
            public @NotNull String getPresentableString() {
                return "cancels the update of the languages";
            }
        };
        var fileTypes = FileTypeManager.getInstance();
        WriteAction.run(() -> fileTypes.associate(PlainTextFileType.INSTANCE, cancellingMatcher));
        Disposer.register(getTestRootDisposable(),
                () -> WriteAction.run(() -> fileTypes.removeAssociation(PlainTextFileType.INSTANCE, cancellingMatcher)));

        cancelling.set(true);
        assertThrows(ProcessCanceledException.class, () -> servers.unregister(removed));

        assertFalse("the update of the languages must have been cancelled", cancelling.get());
        assertNull(servers.getServerDefinition(removed.getId()));
        assertEquals("the listeners must stop its language servers all the same", List.of("removed " + removed.getId()),
                events);

        // The next registrations, which register nothing, update the languages which weren't, as a load does
        int cancelled = matches.get();
        servers.registerTogether(() -> {
        });
        int updated = matches.get();
        assertTrue("the languages must be updated again", updated > cancelled);
        servers.registerTogether(() -> {
        });
        assertEquals("once they are, they aren't updated again", updated, matches.get());
    }

    /**
     * Adds the given listener of the given language servers of a project until the end of the test.
     */
    private void listen(@NotNull ProjectLanguageServers servers, @NotNull LanguageServerDefinitionListener listener) {
        servers.addLanguageServerDefinitionListener(listener);
        Disposer.register(getTestRootDisposable(), () -> servers.removeLanguageServerDefinitionListener(listener));
    }

    /**
     * Waits until the given language server of the IDE has got the configuration which it is sent once it is started,
     * which can come after it opened its file, and then until a marker sent after it has arrived, as anything sent
     * before it.
     *
     * @return the number of configurations which the language server got until then, the marker included.
     */
    private static int awaitStartupConfiguration(@NotNull LanguageServerWrapper wrapper,
                                                 @NotNull List<DidChangeConfigurationParams> changes) {
        PlatformTestUtil.waitWithEventsDispatching("the language server must get its configuration once it is started",
                () -> !changes.isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        var marker = sendMarker(wrapper, changes, "before");
        return List.copyOf(changes).indexOf(new DidChangeConfigurationParams(marker)) + 1;
    }

    /**
     * Sends the given language server a configuration which marks the given moment, through the notifications of its
     * wrapper, which keep their order, and waits until it arrives: what was sent to it before has arrived too.
     *
     * @return the marker.
     */
    private static @NotNull JsonObject sendMarker(@NotNull LanguageServerWrapper wrapper,
                                                  @NotNull List<DidChangeConfigurationParams> changes,
                                                  @NotNull String moment) {
        var marker = new JsonObject();
        marker.addProperty("marker", moment);
        wrapper.sendNotification(server -> {
            server.getWorkspaceService().didChangeConfiguration(new DidChangeConfigurationParams(marker));
            return server;
        });
        PlatformTestUtil.waitWithEventsDispatching("the marker " + moment + " must arrive",
                () -> changes.stream().anyMatch(change -> marker.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
        return marker;
    }

    /**
     * Returns an extension which the given file type is registered for, or null.
     */
    private static @Nullable String extensionOf(@NotNull FileType fileType) {
        return FileTypeManager.getInstance().getAssociations(fileType).stream()
                .filter(ExtensionFileNameMatcher.class::isInstance)
                .map(matcher -> ((ExtensionFileNameMatcher) matcher).getExtension())
                .filter(extension -> extension.chars().allMatch(Character::isLetterOrDigit))
                .findFirst()
                .orElse(null);
    }
}
