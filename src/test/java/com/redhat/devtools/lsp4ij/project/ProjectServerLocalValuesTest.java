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
import com.intellij.execution.configuration.EnvironmentVariablesData;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition.CommandLineAndTransport;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.dispatchTheEventsQueuedSoFar;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.loadTheChanges;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.refreshItsFolder;
import static com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport.waitForTheLoadOfItsFolder;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

/**
 * Tests that the values of this machine of the servers which a project shares in {@code .lsp4ij}, their environment
 * variables, the values of their inputs and whether their installer ran, are kept in the workspace of the project, and
 * never in their folders, and come back when the project opens again (#2815).
 */
public class ProjectServerLocalValuesTest extends ProjectLanguageServersTestCase {

    public void testTheValuesOfThisMachineComeBackWhenTheProjectOpensAgain() throws Exception {
        Path base = FileUtil.createTempDirectory("sharedProject", null, true).toPath();
        String serverId = UUID.randomUUID().toString();
        String adapterId = UUID.randomUUID().toString();

        Disposable firstLifetime = Disposer.newDisposable();
        try {
            Project first = open(base, firstLifetime);
            var created = ProjectLanguageServers.getInstance(first).create(model(serverId, PATTERN).toBuilder()
                            .name("Shared server")
                            .command("project-server " + UserDefinedInput.reference("home"))
                            .inputs(List.of(new UserDefinedInput("home", "Home", true, false)))
                            .build(),
                    Map.of("home", "/machine/home"),
                    EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false));
            var server = created.definition();
            assertNotNull(String.valueOf(created.failure()), server);
            UserDefinedLanguageServerStore.of(server).localValues().setInstallAlreadyDone(serverId, true);
            var adapterCreated = ProjectDebugAdapters.getInstance(first).create(
                    ProjectDebugAdaptersTestCase.model(adapterId).toBuilder().name("Shared adapter").build(),
                    EnvironmentVariablesData.create(Map.of("ADAPTER_TOKEN", "adapter-secret"), true));
            assertNotNull(String.valueOf(adapterCreated.failure()), adapterCreated.definition());

            PlatformTestUtil.saveProject(first, true);

            var workspace = first.getWorkspaceFile();
            assertNotNull("the project must have a workspace", workspace);
            String saved = Files.readString(workspace.toNioPath());
            assertTrue(saved, saved.contains("LSP4IJProjectServers"));
            assertTrue(saved, saved.contains("TOKEN") && saved.contains("secret"));
            assertTrue(saved, saved.contains("/machine/home"));
            assertTrue(saved, saved.contains("adapter-secret"));
            assertNoValueOfThisMachineIn(base.resolve(".lsp4ij"), "secret", "/machine/home", "TOKEN");
        } finally {
            Disposer.dispose(firstLifetime);
        }

        Disposable secondLifetime = Disposer.newDisposable();
        try {
            Project second = open(base, secondLifetime);

            var server = ProjectLanguageServers.getInstance(second).getServerDefinition(serverId);
            assertNotNull("the language server of the project must load again", server);
            assertEquals("project-server " + UserDefinedInput.reference("home"), server.getCommandLine());
            assertEquals(Map.of("TOKEN", "secret"), server.getUserEnvironmentVariables());
            assertFalse(server.isIncludeSystemEnvironmentVariables());
            var localValues = UserDefinedLanguageServerStore.of(server).localValues();
            assertEquals(Map.of("home", "/machine/home"), localValues.getInputValues(serverId));
            assertTrue(localValues.isInstallAlreadyDone(serverId));

            var adapter = ProjectDebugAdapters.getInstance(second).getDebugAdapterServer(adapterId);
            assertNotNull("the debug adapter of the project must load again", adapter);
            assertEquals(Map.of("ADAPTER_TOKEN", "adapter-secret"), adapter.getUserEnvironmentVariables());
            assertTrue(adapter.isIncludeSystemEnvironmentVariables());
        } finally {
            Disposer.dispose(secondLifetime);
        }
    }

    public void testTheCommandOfAnInstallerComesBackWithItsFlagUnlessAPullChangedTheCommandOfTheFolder()
            throws Exception {
        Path base = FileUtil.createTempDirectory("sharedProject", null, true).toPath();
        String serverId = UUID.randomUUID().toString();
        Path template;

        Disposable firstLifetime = Disposer.newDisposable();
        try {
            Project first = open(base, firstLifetime);
            var created = ProjectLanguageServers.getInstance(first).create(model(serverId, PATTERN).toBuilder()
                            .name("Installed server")
                            .command("project-server --port ${port}")
                            .transport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0))
                            .build(),
                    Map.of(), EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), true));
            var server = created.definition();
            assertNotNull(String.valueOf(created.failure()), server);
            // An installer which set a command over the standard input and output, which the folder, over a socket,
            // can't take: the language server uses it on this machine only
            new UICommandLineUpdater(server, first).setCommandLine("installed-server --stdio");
            dispatchTheEventsQueuedSoFar();
            UserDefinedLanguageServerStore.of(server).localValues().setInstallAlreadyDone(serverId, true);
            template = server.getFolder().resolve(TEMPLATE_FILE_NAME);

            PlatformTestUtil.saveProject(first, true);
        } finally {
            Disposer.dispose(firstLifetime);
        }

        Disposable secondLifetime = Disposer.newDisposable();
        try {
            Project second = open(base, secondLifetime);

            var server = ProjectLanguageServers.getInstance(second).getServerDefinition(serverId);
            assertNotNull(server);
            assertEquals("project-server --port ${port}", server.getModel().command());
            assertEquals("the command of the installer must come back with its installed flag", "installed-server --stdio",
                    server.getCommandLine());
            assertSame(UserDefinedTransport.Mode.STDIO, server.getTransport().mode());
            assertTrue(UserDefinedLanguageServerStore.of(server).localValues().isInstallAlreadyDone(serverId));
        } finally {
            Disposer.dispose(secondLifetime);
        }

        // A pull while the project is closed, which changes the command of the folder: the installer must run again
        var json = JsonParser.parseString(Files.readString(template)).getAsJsonObject();
        var programArgs = new JsonObject();
        programArgs.addProperty("default", "project-server --other --port ${port}");
        json.add("programArgs", programArgs);
        Files.writeString(template, json.toString());

        Disposable thirdLifetime = Disposer.newDisposable();
        try {
            Project third = open(base, thirdLifetime);

            var server = ProjectLanguageServers.getInstance(third).getServerDefinition(serverId);
            assertNotNull(server);
            assertEquals("project-server --other --port ${port}", server.getCommandLine());
            assertFalse("the installed flag must not come back without its command",
                    UserDefinedLanguageServerStore.of(server).localValues().isInstallAlreadyDone(serverId));
            assertEquals("the environment comes back all the same", Map.of("TOKEN", "secret"),
                    server.getUserEnvironmentVariables());
        } finally {
            Disposer.dispose(thirdLifetime);
        }
    }

    public void testTheValuesOfAServerWhoseFolderIsGoneAsTheProjectOpensStayForItsReturn() throws Exception {
        Path base = FileUtil.createTempDirectory("sharedProject", null, true).toPath();
        String serverId = UUID.randomUUID().toString();
        Path folder;

        Disposable firstLifetime = Disposer.newDisposable();
        try {
            Project first = open(base, firstLifetime);
            var created = ProjectLanguageServers.getInstance(first).create(model(serverId, PATTERN).toBuilder()
                            .name("Shared server")
                            .command("project-server " + UserDefinedInput.reference("home"))
                            .inputs(List.of(new UserDefinedInput("home", "Home", true, false)))
                            .build(),
                    Map.of("home", "/machine/home"),
                    EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false));
            var server = created.definition();
            assertNotNull(String.valueOf(created.failure()), server);
            UserDefinedLanguageServerStore.of(server).localValues().setInstallAlreadyDone(serverId, true);
            folder = server.getFolder();

            PlatformTestUtil.saveProject(first, true);
        } finally {
            Disposer.dispose(firstLifetime);
        }

        // A checkout of a branch without the folder, while the project is closed
        Path parked = base.resolve("parked-server");
        Files.move(folder, parked);

        Disposable secondLifetime = Disposer.newDisposable();
        try {
            Project second = open(base, secondLifetime);
            var servers = ProjectLanguageServers.getInstance(second);
            assertNull(servers.getServerDefinition(serverId));

            PlatformTestUtil.saveProject(second, true);
            var workspace = second.getWorkspaceFile();
            assertNotNull(workspace);
            String saved = Files.readString(workspace.toNioPath());
            assertTrue("the values of a server whose folder is gone must stay: " + saved,
                    saved.contains("secret") && saved.contains("/machine/home"));

            // And back
            Files.move(parked, folder);
            refreshItsFolder(second);
            loadTheChanges(second);

            var server = servers.getServerDefinition(serverId);
            assertNotNull("the folder which came back must load", server);
            assertEquals(Map.of("TOKEN", "secret"), server.getUserEnvironmentVariables());
            assertFalse(server.isIncludeSystemEnvironmentVariables());
            var localValues = UserDefinedLanguageServerStore.of(server).localValues();
            assertEquals(Map.of("home", "/machine/home"), localValues.getInputValues(serverId));
            assertTrue(localValues.isInstallAlreadyDone(serverId));
        } finally {
            Disposer.dispose(secondLifetime);
        }
    }

    public void testAKindWhoseStoreDoesntAttachKeepsTheValuesWhichWereLoaded() {
        var component = new ProjectServerLocalValues();
        var state = new ProjectServerLocalValues.LocalState();
        state.languageServers = new ArrayList<>(List.of(values("lsp", "LOADED")));
        state.debugAdapters = new ArrayList<>(List.of(values("dap", "LOADED")));
        component.loadState(state);

        List<ProjectServerLocalValues.ServerValues> loaded = new ArrayList<>();
        component.attach(ProjectServerLocalValues.Kind.LANGUAGE_SERVER, () -> List.of(values("lsp", "STORE")),
                loaded::addAll);

        assertEquals(List.of("LOADED"), names(loaded));
        var saved = component.getState();
        assertEquals("the language servers give the values of their store", List.of("STORE"),
                names(saved.languageServers));
        assertEquals("the debug adapters, whose store didn't attach, as in a session which doesn't use them, keep "
                + "the values which were loaded", List.of("LOADED"), names(saved.debugAdapters));
    }

    public void testADetachedStoreLeavesItsLastValuesAndALateDetachIsIgnored() {
        var component = new ProjectServerLocalValues();
        ProjectServerLocalValues.Source closed = () -> {
            throw new AssertionError("a detached store isn't asked for its values");
        };
        component.attach(ProjectServerLocalValues.Kind.DEBUG_ADAPTER, closed, values -> {
        });
        component.detach(ProjectServerLocalValues.Kind.DEBUG_ADAPTER, closed, List.of(values("dap", "LAST")));

        assertEquals(List.of("LAST"), names(component.getState().debugAdapters));

        // The project opens again, and the store of the session before detaches late
        ProjectServerLocalValues.Source reopened = () -> List.of(values("dap", "NEW"));
        List<ProjectServerLocalValues.ServerValues> loaded = new ArrayList<>();
        component.attach(ProjectServerLocalValues.Kind.DEBUG_ADAPTER, reopened, loaded::addAll);
        assertEquals(List.of("LAST"), names(loaded));
        component.detach(ProjectServerLocalValues.Kind.DEBUG_ADAPTER, closed, List.of());

        assertEquals(List.of("NEW"), names(component.getState().debugAdapters));
    }

    public void testALoadOfTheWorkspaceAfterTheStoreAttachedKeepsTheValuesOfTheStore() {
        var component = new ProjectServerLocalValues();
        component.attach(ProjectServerLocalValues.Kind.LANGUAGE_SERVER, () -> List.of(values("lsp", "STORE")),
                values -> {
                });
        var state = new ProjectServerLocalValues.LocalState();
        state.languageServers = new ArrayList<>(List.of(values("lsp", "CHANGED")));
        // As a reload of a workspace.xml which changed on disk
        component.loadState(state);

        assertEquals(List.of("STORE"), names(component.getState().languageServers));
    }

    public void testTheValuesKeepAllTheirFieldsInTheirXml() {
        var installed = new CommandLineAndTransport("installed-server --port 5007",
                new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, "build-host", 5007));
        var ofFolder = new CommandLineAndTransport("project-server --stdio", UserDefinedTransport.STDIO);
        var state = new ProjectServerLocalValues.LocalState();
        state.languageServers = new ArrayList<>(List.of(ProjectServerLocalValues.ServerValues.of("lsp", "Shared server")
                .withEnvironment(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false))
                .withInputs(Map.of("home", "/machine/home"))
                .withInstalled(installed, ofFolder)));
        state.debugAdapters = new ArrayList<>(List.of(values("dap", "ADAPTER")));

        Element element = XmlSerializer.serialize(state);
        var read = XmlSerializer.deserialize(element, ProjectServerLocalValues.LocalState.class);

        assertEquals(1, read.languageServers.size());
        var values = read.languageServers.get(0);
        assertEquals("lsp", values.id);
        assertEquals("Shared server", values.folder);
        assertEquals(EnvironmentVariablesData.create(Map.of("TOKEN", "secret"), false), values.environment());
        assertEquals(Map.of("home", "/machine/home"), values.inputs());
        assertEquals(installed, values.installed());
        assertEquals(ofFolder, values.ofFolderWhenInstalled());
        assertEquals(List.of("ADAPTER"), names(read.debugAdapters));
        assertEquals(JDOMUtil.write(element), JDOMUtil.write(XmlSerializer.serialize(read)));
    }

    /**
     * Returns the values of a server whose environment has one variable of the given name.
     */
    private static @NotNull ProjectServerLocalValues.ServerValues values(@NotNull String id, @NotNull String name) {
        return ProjectServerLocalValues.ServerValues.of(id, id + "-folder")
                .withEnvironment(EnvironmentVariablesData.create(Map.of(name, "value"), true));
    }

    /**
     * Returns the names of the environment variables of the given values, one each.
     */
    private static @NotNull List<String> names(@NotNull List<ProjectServerLocalValues.ServerValues> values) {
        return values.stream()
                .flatMap(value -> value.environment().getEnvs().keySet().stream())
                .toList();
    }

    private static @NotNull Project open(@NotNull Path base, @NotNull Disposable lifetime) {
        Project project = PlatformTestUtil.loadAndOpenProject(base, lifetime);
        waitForTheLoadOfItsFolder(project);
        return project;
    }

    /**
     * Asserts that no file of the given folder has any of the given values of this machine.
     */
    private static void assertNoValueOfThisMachineIn(@NotNull Path folder, @NotNull String... values)
            throws IOException {
        try (var files = Files.walk(folder)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String content = Files.readString(file);
                for (String value : values) {
                    assertFalse(file + " has " + value + ", a value of this machine",
                            content.contains(Objects.requireNonNull(value)));
                }
            }
        }
    }
}
