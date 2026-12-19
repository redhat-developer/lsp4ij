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
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.components.JBList;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager.UpdateDebugAdapterServerRequest;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPFragmentedEditorFixture;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterServerListener;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterStore;
import com.redhat.devtools.lsp4ij.project.ProjectDebugAdapters.WriteResult;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.eclipse.lsp4j.debug.ExceptionBreakpointsFilter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.ListCellRenderer;
import java.awt.Component;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The debug adapters which a project shares in {@code .lsp4ij/dap/} (#2588) are those of that project only: its run
 * configurations and Debug from a file use them, where one replaces the debug adapter of the IDE of its id, while the
 * other projects, and the code which asks without a project, keep the debug adapters of the IDE.
 */
public class ProjectDebugAdaptersTest extends ProjectDebugAdaptersTestCase {

    public void testTheStartTakesTheCommandAndTheTransportOfOneRead() throws Exception {
        // What one read of the start gives, which differs from the command and the transport of the model: a start
        // which overlaps a write of the folder never takes the command of one with the transport of the other. Over
        // the standard input and output, ${port} stays as it is, which a socket replaces by a port
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        var read = new CommandLineAndTransport("\"" + java + "\" -Dport=${port} -version", UserDefinedTransport.STDIO);
        var projectAdapter = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()).toBuilder()
                        .command("model-adapter --port ${port}")
                        .transport(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO)
                        .build(),
                folder(getProject(), "read")) {
            @Override
            public @NotNull CommandLineAndTransport getCommandLineAndTransport() {
                return read;
            }
        };
        var provider = assertInstanceOf(projectAdapter.getServerStarter().createConnectionProvider(getProject()),
                DebugAdapterStreamConnectionProvider.class);
        try {
            // Off the event dispatch thread, as a debug session starts it
            var commands = ApplicationManager.getApplication().executeOnPooledThread(() -> {
                provider.start();
                return provider.getCommands();
            }).get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);

            assertEquals(List.of(java, "-Dport=${port}", "-version"), commands);
        } finally {
            provider.stop();
        }
    }

    public void testARunTakesTheTransportOfTheCommandWhichItStartsFromOneRead() throws Exception {
        String serverId = UUID.randomUUID().toString();
        // The command and the transport of one read, as an installer sets them together, which the separate getters,
        // which give those of the model, don't follow
        var read = new AtomicReference<>(new CommandLineAndTransport("project-adapter", UserDefinedTransport.STDIO));
        registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model(serverId),
                folder(getProject(), "read")) {
            @Override
            public @NotNull CommandLineAndTransport getCommandLineAndTransport() {
                return read.get();
            }
        });
        var run = stateOfARun(addRunConfiguration(getProject(), "Run", serverId));

        // An installer set another command, with its transport, once the run read the command which it starts
        read.set(new CommandLineAndTransport("installed-adapter --port ${port}",
                UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO));
        assertNull("the run must not take the transport of another command than the one which it starts",
                run.getStartTransport());

        // The command which the run starts, whose transport one read gives
        read.set(new CommandLineAndTransport("project-adapter", UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO));
        assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, run.getStartTransport());
    }

    public void testTheProjectAdaptersAreThoseOfTheirProjectOnly() {
        String serverId = UUID.randomUUID().toString();

        var projectAdapter = registerProjectAdapter(serverId);

        var manager = DebugAdapterManager.getInstance();
        assertSame(projectAdapter, manager.getDebugAdapterServerById(getProject(), serverId));
        assertTrue(manager.getDebugAdapterServers(getProject()).contains(projectAdapter));
        assertNull("the other project doesn't have it", manager.getDebugAdapterServerById(otherProject, serverId));
        assertFalse(manager.getDebugAdapterServers(otherProject).contains(projectAdapter));
        assertNull("the code which asks without a project doesn't have it", manager.getDebugAdapterServerById(serverId));
        assertFalse(manager.getDebugAdapterServers().contains(projectAdapter));
        assertTrue("the debug adapters of the IDE and of the plugins are those of each project too",
                manager.getDebugAdapterServers(getProject()).containsAll(manager.getDebugAdapterServers()));
        assertEquals(List.copyOf(manager.getDebugAdapterServers()),
                List.copyOf(manager.getDebugAdapterServers(otherProject)));
    }

    public void testARunConfigurationUsesTheDebugAdapterOfItsProjectOnly() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);

        var ofA = addRunConfiguration(getProject(), "Run of A", serverId);
        var ofB = addRunConfiguration(otherProject, "Run of B", serverId);

        assertSame(projectAdapter, debugAdapterOfARun(ofA));
        assertNull("the run configuration of the other project finds no debug adapter of the id",
                debugAdapterOfARun(ofB));
    }

    public void testTheSameIdInTwoProjectsGivesEachProjectItsOwnDebugAdapter() throws Exception {
        // As when a project is cloned, with its folder .lsp4ij/dap/
        String serverId = UUID.randomUUID().toString();

        var adapterOfA = registerProjectAdapter(getProject(), serverId);
        var adapterOfB = registerProjectAdapter(otherProject, serverId);

        var manager = DebugAdapterManager.getInstance();
        assertSame(adapterOfA, manager.getDebugAdapterServerById(getProject(), serverId));
        assertSame(adapterOfB, manager.getDebugAdapterServerById(otherProject, serverId));
        assertNull(manager.getDebugAdapterServerById(serverId));
        assertSame(adapterOfA, debugAdapterOfARun(addRunConfiguration(getProject(), "Run of A", serverId)));
        assertSame(adapterOfB, debugAdapterOfARun(addRunConfiguration(otherProject, "Run of B", serverId)));
    }

    public void testAProjectAdapterReplacesTheIdeAdapterOfItsIdInItsProjectOnly() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        var ofA = addRunConfiguration(getProject(), "Run of A", serverId);
        var ofB = addRunConfiguration(otherProject, "Run of B", serverId);
        assertSame(ideAdapter, debugAdapterOfARun(ofA));

        var projectAdapter = registerProjectAdapter(serverId);

        var manager = DebugAdapterManager.getInstance();
        assertSame(projectAdapter, debugAdapterOfARun(ofA));
        assertSame("the other project keeps the IDE adapter", ideAdapter, debugAdapterOfARun(ofB));
        assertSame(projectAdapter, manager.getDebugAdapterServerById(getProject(), serverId));
        assertSame(ideAdapter, manager.getDebugAdapterServerById(otherProject, serverId));
        assertSame(ideAdapter, manager.getDebugAdapterServerById(serverId));
        assertFalse("never both of one id", manager.getDebugAdapterServers(getProject()).contains(ideAdapter));
        assertTrue(manager.getDebugAdapterServers(otherProject).contains(ideAdapter));
        assertTrue(manager.getDebugAdapterServers().contains(ideAdapter));

        // Through the manager, which gives it to its project
        manager.removeDebugAdapterServer(projectAdapter);
        projectAdapters.remove(projectAdapter);

        assertSame("the IDE adapter comes back once the project adapter goes", ideAdapter, debugAdapterOfARun(ofA));
        assertSame(ideAdapter, manager.getDebugAdapterServerById(getProject(), serverId));
        assertNotNull("the IDE adapter keeps its settings",
                UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId));
    }

    public void testDebugFromAFilePrefersTheDebugAdapterOfTheProject() throws Exception {
        // An IDE adapter of another id which debugs the same files, added first
        var ideAdapter = addIdeAdapter(UUID.randomUUID().toString(), "IDE adapter");
        VirtualFile file = myFixture.getTempDirFixture().createFile("main." + EXTENSION, "");
        assertEquals(ideAdapter.getId(), debugFromAFile(getProject(), file).getServerId());

        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());

        assertEquals(projectAdapter.getId(), debugFromAFile(getProject(), file).getServerId());
        assertEquals("the other project keeps the IDE adapter", ideAdapter.getId(),
                debugFromAFile(otherProject, file).getServerId());
    }

    public void testTheIdeAdapterWhichAProjectAdapterShadowsDebugsNoFileOfItsProject() throws Exception {
        String serverId = UUID.randomUUID().toString();
        // Of other mappings than the project adapter, so that only the IDE adapter would debug main.bar
        var ideAdapter = addIdeAdapter(new UserDefinedDebugAdapterServerDefinition(serverId, "IDE adapter",
                "ide-adapter", List.of(), mappings("*.bar")));
        var projectAdapter = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(serverId).toBuilder().mappings(mappings("*.foo")).build(), folder(getProject(), "shadows")));
        VirtualFile foo = myFixture.getTempDirFixture().createFile("main.foo", "");
        VirtualFile bar = myFixture.getTempDirFixture().createFile("main.bar", "");
        var manager = DebugAdapterManager.getInstance();

        assertEquals(projectAdapter.getId(), debugFromAFile(getProject(), foo).getServerId());
        var configuration = (DAPRunConfiguration) RunManager.getInstance(getProject()).createConfiguration("test",
                dapFactory()).getConfiguration();
        assertFalse("the IDE adapter which the project adapter shadows doesn't debug main.bar in its project",
                manager.prepareConfiguration(configuration, bar, getProject()));
        assertFalse(manager.isDebuggableFile(bar, getProject()));
        assertTrue(manager.isDebuggableFile(bar, otherProject));
        assertEquals(ideAdapter.getId(), debugFromAFile(otherProject, bar).getServerId());
    }

    public void testOnlyItsProjectDebugsTheFilesOfAProjectAdapter() throws Exception {
        VirtualFile file = myFixture.getTempDirFixture().createFile("main." + EXTENSION, "");
        var manager = DebugAdapterManager.getInstance();
        assertFalse(manager.isDebuggableFile(file, getProject()));

        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());

        assertTrue(manager.isDebuggableFile(file, getProject()));
        assertEquals(projectAdapter.getId(), debugFromAFile(getProject(), file).getServerId());
        assertFalse("no debug adapter debugs it in the other project", manager.isDebuggableFile(file, otherProject));
    }

    public void testTheExceptionFiltersOfARunConfigurationOfAProjectAdapterStayInIt() throws Exception {
        String serverId = UUID.randomUUID().toString();
        addIdeAdapter(serverId, "IDE adapter");
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        var ofTheIde = filterSettings("uncaught", "IllegalArgument");
        settings.setFilterSettings(serverId, ofTheIde);
        registerProjectAdapter(serverId);
        var ofA = addRunConfiguration(getProject(), "Run of A", serverId);
        var ofB = addRunConfiguration(otherProject, "Run of B", serverId);

        var filtersOfA = exceptionFiltersOfARun(ofA);

        assertNotSame("a copy of those of the IDE adapter of its id", ofTheIde, filtersOfA);
        assertEquals(ofTheIde.getExceptionBreakpointsFilterConditions(),
                filtersOfA.getExceptionBreakpointsFilterConditions());
        assertSame("the settings of the IDE keep theirs, for the other projects", ofTheIde,
                settings.getFilterSettings(serverId));
        assertSame("the run configuration of the other project uses those of the IDE adapter", ofTheIde,
                exceptionFiltersOfARun(ofB));

        // A session changes those of the run configuration only, which copies those of the IDE once
        filtersOfA.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of("uncaught", "OutOfBounds")));
        ofTheIde.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of("uncaught", "Changed")));

        assertSame(filtersOfA, exceptionFiltersOfARun(ofA));
        assertEquals(Map.of("uncaught", "OutOfBounds"), filtersOfA.getExceptionBreakpointsFilterConditions());
        assertEquals(Map.of("uncaught", "Changed"), ofTheIde.getExceptionBreakpointsFilterConditions());
    }

    public void testARunConfigurationOfAProjectAdapterWithoutAnIdeAdapterHasFiltersOfItsOwn() throws Exception {
        String serverId = UUID.randomUUID().toString();
        registerProjectAdapter(serverId);
        var configuration = addRunConfiguration(getProject(), "Run of A", serverId);

        var filters = exceptionFiltersOfARun(configuration);

        assertSame(filters, exceptionFiltersOfARun(configuration));
        assertNull("the settings of the IDE get no entry of a project adapter",
                UserDefinedDebugAdapterServerSettings.getInstance().getFilterSettings(serverId));
    }

    public void testTheListenersOfTheManagerHearNothingOfTheProjectAdapters() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        var applicationEvents = recordApplicationEvents();
        var eventsOfA = recordProjectEvents(getProject());
        var eventsOfB = recordProjectEvents(otherProject);

        var projectAdapter = registerProjectAdapter(serverId);
        DebugAdapterManager.getInstance().updateServerDefinition(request(projectAdapter, "Renamed", "project-adapter"),
                true);
        ProjectDebugAdapters.getInstance(getProject()).unregister(projectAdapter);
        projectAdapters.remove(projectAdapter);

        assertEquals("the listeners of the manager never hear of a project adapter", List.of(), applicationEvents);
        assertEquals("the project replaces the IDE adapter by the project adapter, and back",
                List.of("removed IDE", "added project", "changed project", "removed project", "added IDE"), eventsOfA);
        assertEquals(List.of(), eventsOfB);
        assertSame(ideAdapter, DebugAdapterManager.getInstance().getDebugAdapterServerById(getProject(), serverId));
    }

    public void testTheIdeAdaptersAreUnchangedWithoutProjectAdapters() {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        var applicationEvents = recordApplicationEvents();
        var eventsOfA = recordProjectEvents(getProject());

        var event = DebugAdapterManager.getInstance().updateServerDefinition(
                request(ideAdapter, "Renamed", "ide-adapter --renamed"), true);

        assertNotNull(event);
        assertTrue(event.nameChanged);
        assertTrue(event.commandChanged);
        assertEquals("Renamed", ideAdapter.getDisplayName());
        var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId);
        assertEquals("ide-adapter --renamed", stored.getCommandLine());
        assertEquals(List.of("changed IDE"), applicationEvents);
        assertEquals("a project hears only of its own debug adapters", List.of(), eventsOfA);
        assertSame(UserDefinedDebugAdapterStore.ide(), UserDefinedDebugAdapterStore.of(ideAdapter));
        assertSame(ideAdapter, DebugAdapterManager.getInstance().getDebugAdapterServerById(getProject(), serverId));
        assertFalse("no project folder is written", Files.exists(folder(getProject(), "project-adapter")));
    }

    public void testAProjectAdapterWithTheIdOfAPluginAdapterIsRefused() {
        var pluginAdapter = addIdeAdapter(new PluginAdapter());
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });

        var refused = ProjectDebugAdapters.getInstance(getProject())
                .register(model(pluginAdapter.getId()), folder(getProject(), "refused"));

        assertNull(refused);
        assertSame(pluginAdapter, DebugAdapterManager.getInstance().getDebugAdapterServerById(getProject(),
                pluginAdapter.getId()));
        assertEquals(List.of(), List.copyOf(ProjectDebugAdapters.getInstance(getProject()).getDebugAdapterServers()));
        PlatformTestUtil.waitWithEventsDispatching("the refusal must be told",
                () -> notifications.stream().anyMatch(notification -> "Project adapter".equals(notification.getTitle())
                        && notification.getContent().contains("plugin")), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testTheStoreOfAProjectAdapterIsItsProject() {
        String serverId = UUID.randomUUID().toString();
        var projectAdapter = registerProjectAdapter(serverId);

        var store = UserDefinedDebugAdapterStore.of(projectAdapter);

        assertSame(ProjectDebugAdapters.getInstance(getProject()).getStore(), store);
        var itemSettings = store.getItemSettings(serverId);
        assertNotNull(itemSettings);
        assertEquals("project-adapter", itemSettings.getCommandLine());
        assertEquals(Map.of(), itemSettings.getUserEnvironmentVariables());
        assertNull("the run configurations keep the exception filters", store.getFilterSettings(serverId));
        assertNull("the settings of the IDE have no entry of the project adapter",
                UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId));
    }

    public void testTheRunConfigurationEditorListsTheDebugAdaptersOfItsProject() throws Exception {
        String serverId = UUID.randomUUID().toString();
        var ideAdapter = addIdeAdapter(serverId, "IDE adapter");
        var editorOfA = new DAPFragmentedEditorFixture(getProject(), viewsLifetime);
        var editorOfB = new DAPFragmentedEditorFixture(otherProject, viewsLifetime);
        assertTrue(debugAdapterEntries(editorOfA).contains(ideAdapter.getDisplayName()));

        // Told to the open editor by the project
        var projectAdapter = registerProjectAdapter(serverId);

        var entriesOfA = debugAdapterEntries(editorOfA);
        assertTrue(entriesOfA.contains(projectAdapter.getDisplayName()));
        assertFalse("the IDE adapter which it replaces isn't listed", entriesOfA.contains(ideAdapter.getDisplayName()));
        var entriesOfB = debugAdapterEntries(editorOfB);
        assertFalse(entriesOfB.contains(projectAdapter.getDisplayName()));
        assertTrue(entriesOfB.contains(ideAdapter.getDisplayName()));
    }

    public void testTheOpenEditorOfARunConfigurationFollowsTheNewIdOfItsDebugConfiguration() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = registerProjectAdapter(UUID.randomUUID().toString());
        var run = addRunConfiguration(getProject(), "Project run", projectAdapter.getId());
        run.setDebugConfigurationId("project_launch");
        // The Run/Debug Configurations dialog edits a copy of the run configuration
        var copy = (DAPRunConfiguration) run.clone();
        var editor = new DAPFragmentedEditorFixture(copy, viewsLifetime);
        editor.resetFrom(copy);

        // The first write of the folder, as by an Apply of the settings which Edit... opens over the editor, gives the
        // debug configuration the name of its file as its id
        assertEquals(WriteResult.WRITTEN, adapters.write(projectAdapter, projectAdapter.getModel()));
        String renamed = projectAdapter.getLaunchConfigurations().get(0).getId();
        assertFalse("project_launch".equals(renamed));
        assertEquals("the project renames it in its run configurations", renamed, run.getDebugConfigurationId());

        editor.applyTo(copy);
        assertEquals("the copy which the editor applies keeps the new id", renamed, copy.getDebugConfigurationId());
    }

    public void testNothingChangesOnceTheProjectIsClosed() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(otherProject);
        var registered = registerProjectAdapter(otherProject, UUID.randomUUID().toString());
        var notRegistered = new ProjectUserDefinedDebugAdapterServerDefinition(otherProject,
                model(UUID.randomUUID().toString()), folder(otherProject, "not-registered"));

        Disposer.dispose(otherProjectLifetime);

        assertTrue(otherProject.isDisposed());
        assertFalse(adapters.register(notRegistered));
        assertTrue(adapters.getDebugAdapterServers().isEmpty());
        adapters.unregister(registered);
        assertEquals(WriteResult.FAILED,
                adapters.write(registered, registered.getModel().toBuilder().command("other-adapter").build()));
        var update = adapters.update(registered, request(registered, "Renamed", "other-adapter"), true);
        assertEquals(WriteResult.FAILED, update.write());
        assertNull(update.event());
        assertFalse("the folder of a closed project isn't written", Files.exists(registered.getFolder()));
        assertEquals("Project adapter", registered.getDisplayName());
    }

    public void testTheDebugAdaptersOfAProjectChangeOnTheEventDispatchThreadOnly() throws Exception {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        var projectAdapter = new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(UUID.randomUUID().toString()), folder(getProject(), "project-adapter"));

        var registration = ApplicationManager.getApplication().executeOnPooledThread(() -> adapters.register(projectAdapter));

        PlatformTestUtil.waitWithEventsDispatching("the registration must end", registration::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        try {
            registration.get();
            fail("a registration from another thread than the event dispatch thread must fail");
        } catch (ExecutionException e) {
            assertTrue(String.valueOf(e.getCause().getMessage()), e.getCause().getMessage().contains("Event Dispatch Thread"));
        }
        assertNull(adapters.getDebugAdapterServer(projectAdapter.getId()));
    }

    public void testAnIdeAdapterWithoutAnIdDebugsItsFilesAsBefore() throws Exception {
        var manager = DebugAdapterManager.getInstance();
        // As the settings of the IDE, edited by hand, load one without an id: the manager has it, though the settings,
        // which can't store it, fail
        var ideAdapter = new UserDefinedDebugAdapterServerDefinition(null, "Without an id", "ide-adapter", List.of(),
                mappings(PATTERN));
        assertThrows(NullPointerException.class, () -> manager.addDebugAdapterServerWithoutNotification(ideAdapter));
        try {
            VirtualFile file = myFixture.getTempDirFixture().createFile("main." + EXTENSION, "");
            // In a project which has debug adapters of its own, and in one which has none
            registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                    model(UUID.randomUUID().toString()).toBuilder().mappings(mappings("*.foo")).build(),
                    folder(getProject(), "foo")));
            for (var project : List.of(getProject(), otherProject)) {
                assertTrue(project.getName(), manager.isDebuggableFile(file, project));
                var configuration = (DAPRunConfiguration) RunManager.getInstance(project).createConfiguration("test",
                        dapFactory()).getConfiguration();
                assertTrue(project.getName(), manager.prepareConfiguration(configuration, file, project));
            }
        } finally {
            // The manager forgets it before the settings fail again
            assertThrows(NullPointerException.class, () -> manager.removeDebugAdapterServer(ideAdapter));
            assertFalse("the manager must no longer have it", manager.getDebugAdapterServers().contains(ideAdapter));
        }
    }

    public void testAStaleUnregisterRemoveOrChangeLeavesTheDebugAdapterWhichReplacedIt() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var replaced = registerProjectAdapter(serverId);
        adapters.unregister(replaced);
        var replacement = registerProjectAdapter(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(),
                model(serverId), folder(getProject(), "replacement")));
        var projectEvents = recordProjectEvents(getProject());

        // As from a page, or an installer, of the debug adapter which was replaced
        adapters.unregister(replaced);
        DebugAdapterManager.getInstance().removeDebugAdapterServer(replaced);
        DebugAdapterManager.getInstance().handleChangeEvent(new DebugAdapterServerListener.ChangedEvent(replaced,
                true, true, false, false, false, false, false, false, false, false, false));

        assertSame(replacement, adapters.getDebugAdapterServer(serverId));
        assertEquals("the listeners hear nothing of the debug adapter which was replaced", List.of(), projectEvents);
    }

    public void testASecondDebugAdapterOfAnIdIsRefused() {
        var adapters = ProjectDebugAdapters.getInstance(getProject());
        String serverId = UUID.randomUUID().toString();
        var registered = registerProjectAdapter(serverId);
        var projectEvents = recordProjectEvents(getProject());

        assertFalse(adapters.register(new ProjectUserDefinedDebugAdapterServerDefinition(getProject(), model(serverId),
                folder(getProject(), "second"))));

        assertSame(registered, adapters.getDebugAdapterServer(serverId));
        assertEquals(List.of(), projectEvents);
    }

    /**
     * Returns the debug adapter which a debug session of the given run configuration starts.
     */
    private static @Nullable DebugAdapterServerDefinition debugAdapterOfARun(@NotNull DAPRunConfiguration configuration)
            throws Exception {
        return descriptorOfARun(configuration).getServerDefinition();
    }

    /**
     * Returns the exception breakpoint filters which a debug session of the given run configuration uses.
     */
    private static @NotNull FilterItemSettings exceptionFiltersOfARun(@NotNull DAPRunConfiguration configuration)
            throws Exception {
        return descriptorOfARun(configuration).getExceptionFilterSettings();
    }

    private static @NotNull DebugAdapterDescriptor descriptorOfARun(@NotNull DAPRunConfiguration configuration)
            throws Exception {
        return stateOfARun(configuration).getServerDescriptor();
    }

    /**
     * Returns the state of a debug session of the given run configuration.
     */
    private static @NotNull DAPCommandLineState stateOfARun(@NotNull DAPRunConfiguration configuration)
            throws Exception {
        var executor = DefaultDebugExecutor.getDebugExecutorInstance();
        var environment = ExecutionEnvironmentBuilder.create(configuration.getProject(), executor, configuration).build();
        var state = (DAPCommandLineState) configuration.getState(executor, environment);
        assertNotNull(state);
        return state;
    }

    /**
     * Returns the run configuration which Debug from a file makes for the given file in the given project.
     */
    private static @NotNull DAPRunConfiguration debugFromAFile(@NotNull Project project,
                                                               @NotNull VirtualFile file) {
        var configuration = (DAPRunConfiguration) RunManager.getInstance(project).createConfiguration("test",
                dapFactory()).getConfiguration();
        assertTrue("a debug adapter debugs " + file.getName(),
                DebugAdapterManager.getInstance().prepareConfiguration(configuration, file, project));
        return configuration;
    }

    private static @NotNull UpdateDebugAdapterServerRequest request(
            @NotNull UserDefinedDebugAdapterServerDefinition adapter,
            @NotNull String name,
            @NotNull String command) {
        return new UpdateDebugAdapterServerRequest(adapter, name, adapter.getUrl(), Map.of("NOT_SHARED", "1"), true,
                command, adapter.getConnectTimeout(), adapter.getDebugServerReadyPattern(),
                adapter.getLanguageMappings(), adapter.getFileTypeMappings(), adapter.getLaunchConfigurations(),
                adapter.getAttachAddress(), adapter.getAttachPort(), adapter.isAttachStartServer(),
                adapter.getInstallerConfiguration(), UserDefinedTransport.STDIO);
    }

    /**
     * Returns the settings of the given enabled filter, with the given condition.
     */
    private static @NotNull FilterItemSettings filterSettings(@NotNull String id, @NotNull String condition) {
        var filter = new ExceptionBreakpointsFilter();
        filter.setFilter(id);
        filter.setLabel(id);
        filter.setDefault_(true);
        filter.setSupportsCondition(true);
        var settings = new FilterItemSettings();
        settings.setExceptionBreakpointsFilters(new ArrayList<>(List.of(filter)));
        settings.setExceptionBreakpointsFilterConditions(new TreeMap<>(Map.of(id, condition)));
        return settings;
    }

    /**
     * Returns the names of the debug adapters which the drop-down of the given editor lists.
     */
    @SuppressWarnings("unchecked")
    private static @NotNull List<String> debugAdapterEntries(@NotNull DAPFragmentedEditorFixture editor) {
        String label = DAPBundle.message("dap.settings.editor.server.field");
        var combo = (JComboBox<Object>) UIUtil.findComponentsOfType(editor.getComponent(), JLabel.class).stream()
                .filter(candidate -> label.equals(candidate.getText()) && candidate.getLabelFor() instanceof JComboBox)
                .map(JLabel::getLabelFor)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No drop-down of the debug adapters"));
        var renderer = (ListCellRenderer<Object>) combo.getRenderer();
        return IntStream.range(0, combo.getItemCount())
                .mapToObj(i -> textOf(renderer.getListCellRendererComponent(new JBList<>(), combo.getItemAt(i), i,
                        false, false)))
                .toList();
    }

    private static @NotNull String textOf(@NotNull Component rendered) {
        if (rendered instanceof JLabel label) {
            return label.getText();
        }
        var labels = UIUtil.findComponentsOfType((JComponent) rendered, JLabel.class);
        return !labels.isEmpty()
                ? labels.stream().map(JLabel::getText).collect(Collectors.joining())
                : rendered.getAccessibleContext().getAccessibleName();
    }
}
