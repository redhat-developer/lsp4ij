/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.options.ConfigurationException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerView;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.ConfigurationItem;
import org.eclipse.lsp4j.ConfigurationParams;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * The configuration of a language server for one project, merged over its configuration for all projects (#2305), is
 * what {@link LanguageClientImpl#createSettings()} returns, what <code>workspace/configuration</code> answers and what
 * <code>workspace/didChangeConfiguration</code> sends, and Apply of it tells the language server of that project, not
 * the language server of another project.
 */
public class ProjectConfigurationTest extends LSPCodeInsightFixtureTestCase {

    private static final String FILE_PATTERN = "*.projectconfig";

    private static final String GLOBAL_CONFIGURATION = """
            {
              "server": {"mode": "debug", "paths": ["a", "b"], "log": {"level": "info"}},
              "global": {"only": true}
            }""";

    private static final String PROJECT_CONFIGURATION = """
            {
              "server": {"mode": "release", "paths": ["c"], "log": {"file": "server.log"}}
            }""";

    private static final String MERGED_CONFIGURATION = """
            {
              "server": {"mode": "release", "paths": ["c"], "log": {"level": "info", "file": "server.log"}},
              "global": {"only": true}
            }""";

    private static final String OTHER_GLOBAL_CONFIGURATION = """
            {
              "server": {"mode": "debug", "paths": ["z"], "port": 1}
            }""";

    private static final String MERGED_OVER_OTHER_GLOBAL_CONFIGURATION = """
            {
              "server": {"mode": "release", "paths": ["c"], "port": 1, "log": {"file": "server.log"}}
            }""";

    // A mock language server for each project, which tells what the language server of each project receives
    private final Map<Project, MockLanguageServer> servers = new ConcurrentHashMap<>();
    private UserDefinedLanguageServerDefinition definition;
    private Disposable otherProjectLifetime;

    public ProjectConfigurationTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The working directory, the client configuration and the installer are empty, as the settings page saves
        // them: the Apply of the page then changes none of them, which would start the language servers again
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(),
                null,
                "Test server",
                null,
                null,
                "test-server",
                "",
                Map.of(),
                false,
                GLOBAL_CONFIGURATION,
                true,
                null,
                null,
                null,
                "",
                "",
                null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(servers.computeIfAbsent(project,
                        ignored -> new MockLanguageServer(MockLanguageServer::defaultServerCapabilities)));
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(FILE_PATTERN), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            servers.values().forEach(MockLanguageServer::waitBeforeTearDown);
            // The light project outlives the test: the settings of the project which it left for its removed language
            // server would apply to the next one of the same name (#2587)
            ProjectLanguageServerSettings.getInstance(myFixture.getProject()).getState().myState
                    .remove(definition.getId());
            LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            try {
                if (otherProjectLifetime != null) {
                    // Closed before the fixture's tear down, which checks that nothing of the test is left open
                    Disposer.dispose(otherProjectLifetime);
                }
            } finally {
                super.tearDown();
            }
        }
    }

    public void testTheSettingsAreTheProjectConfigurationMergedOverTheGlobalOne() {
        Project project = myFixture.getProject();
        setProjectConfiguration(project, PROJECT_CONFIGURATION);

        var client = startInThisProject().getLanguageClient();

        assertEquals(json(MERGED_CONFIGURATION), client.createSettings());
        // The user-defined language client sends its settings once its language server has started
        assertEquals(json(MERGED_CONFIGURATION), configurationChanges(project).get(0).getSettings());
        // The configuration of all projects, which LSP4IJ keeps once it is read, is not changed by the merge
        assertEquals(json(GLOBAL_CONFIGURATION), globalSettings().getLanguageServerConfiguration(project));
    }

    public void testWithoutAValidProjectConfigurationTheSettingsAreTheGlobalOnes() {
        Project project = myFixture.getProject();
        var client = startInThisProject().getLanguageClient();
        assertEquals(json(GLOBAL_CONFIGURATION), client.createSettings());
        setProjectConfiguration(project, PROJECT_CONFIGURATION);
        assertEquals("the configuration of the project is read", json(MERGED_CONFIGURATION), client.createSettings());

        for (String none : List.of("", " \n ", "// {\"server\": {}}", "/* off */", "# off")) {
            setProjectConfiguration(project, none);
            assertEquals("a configuration of the project without a JSON value is none: " + none,
                    json(GLOBAL_CONFIGURATION), client.createSettings());
        }
        // As an invalid configuration of all projects is left out, so is one of the project, as a hand edit of its
        // settings file can leave it: the language server gets no broken settings
        setProjectConfiguration(project, "{\"server\": ");
        assertEquals(json(GLOBAL_CONFIGURATION), client.createSettings());
    }

    public void testTheProjectConfigurationIsExpandedAsTheGlobalOneSays() {
        Project project = myFixture.getProject();
        var client = startInThisProject().getLanguageClient();
        setProjectConfiguration(project, "{\"server.mode\": \"release\", \"server.log.file\": \"server.log\"}");

        JsonObject expanded = json(GLOBAL_CONFIGURATION).getAsJsonObject();
        expanded.getAsJsonObject("server").addProperty("mode", "release");
        expanded.getAsJsonObject("server").getAsJsonObject("log").addProperty("file", "server.log");
        assertEquals(expanded, client.createSettings());

        // The settings of the project keep their own flag, which is true by default: the global one is used
        globalSettings().setExpandConfiguration(false);
        JsonObject notExpanded = json(GLOBAL_CONFIGURATION).getAsJsonObject();
        notExpanded.addProperty("server.mode", "release");
        notExpanded.addProperty("server.log.file", "server.log");
        assertEquals(notExpanded, client.createSettings());
    }

    public void testTheMacrosOfTheProjectConfigurationAreResolved() {
        Project project = myFixture.getProject();
        var client = startInThisProject().getLanguageClient();
        setProjectConfiguration(project, "{\"server\": {\"root\": \"$PROJECT_DIR$\"}}");

        var server = ((JsonObject) client.createSettings()).getAsJsonObject("server");
        String root = server.get("root").getAsString();
        assertFalse(root, root.contains("$"));
        assertEquals(Path.of(project.getBasePath()), Path.of(root));
        assertEquals("merged over the global configuration", new JsonPrimitive("debug"), server.get("mode"));
    }

    public void testAProjectConfigurationWhichIsNotAnObjectIsLeftOut() {
        Project project = myFixture.getProject();
        var client = startInThisProject().getLanguageClient();

        for (String value : List.of("null", "[{\"server\": {}}]", "\"text\"", "1")) {
            setProjectConfiguration(project, value);
            assertEquals("only an object is merged: " + value, json(GLOBAL_CONFIGURATION), client.createSettings());
        }
    }

    public void testAGlobalConfigurationWithoutAnObjectSendsEmptySettings() {
        Project project = myFixture.getProject();
        var wrapper = startInThisProject();
        var changes = configurationChanges(project);
        int sent = changes.size();

        for (String none : List.of("null", "// no configuration")) {
            globalSettings().setConfigurationContent(none);
            assertEquals(none, JsonNull.INSTANCE, wrapper.getLanguageClient().createSettings());
            wrapper.getLanguageClient().triggerChangeConfiguration();
        }

        JsonObject marker = awaitTheNotificationsSentSoFar(wrapper, changes);
        assertEquals("the notification must have its settings, which LSP requires",
                List.of(new JsonObject(), new JsonObject(), marker), settingsSentSince(changes, sent));
    }

    public void testAProjectConfigurationWithoutAUsableGlobalOneIsSentAlone() {
        Project project = myFixture.getProject();
        var client = startInThisProject().getLanguageClient();
        setProjectConfiguration(project, PROJECT_CONFIGURATION);

        for (String unusable : List.of("", "{invalid")) {
            globalSettings().setConfigurationContent(unusable);
            assertEquals(unusable, json(PROJECT_CONFIGURATION), client.createSettings());
        }
        // Without settings for all projects, the Expand check box is checked: the dotted keys are expanded
        var globalState = GlobalLanguageServerSettings.getInstance().getState();
        assertNotNull(globalState);
        globalState.myState.remove(definition.getId());
        setProjectConfiguration(project, "{\"server.mode\": \"release\"}");
        assertEquals(json("{\"server\": {\"mode\": \"release\"}}"), client.createSettings());
    }

    public void testEachCallOfCreateSettingsReturnsANewTree() {
        Project project = myFixture.getProject();
        var client = startInThisProject().getLanguageClient();

        for (String projectConfiguration : List.of("", PROJECT_CONFIGURATION)) {
            setProjectConfiguration(project, projectConfiguration);
            var first = (JsonObject) client.createSettings();
            JsonObject expected = first.deepCopy();
            // The caller owns the settings, as a client which overrides createSettings() and changes them
            first.getAsJsonObject("server").addProperty("mode", "changed");
            first.getAsJsonObject("server").getAsJsonArray("paths").add("changed");
            assertEquals(projectConfiguration, expected, client.createSettings());
        }
    }

    public void testApplyOfAStoredProjectConfigurationSendsItsChangesOnly() {
        Project project = myFixture.getProject();
        setProjectConfiguration(project, PROJECT_CONFIGURATION);
        var wrapper = startInThisProject();
        var changes = configurationChanges(project);
        assertEquals(json(MERGED_CONFIGURATION), changes.get(changes.size() - 1).getSettings());

        JsonObject changed = json(GLOBAL_CONFIGURATION).getAsJsonObject();
        changed.getAsJsonObject("server").addProperty("mode", "test");
        assertEquals("a change of the configuration of the project", List.of(changed),
                applyAndCollect(project, wrapper, view -> view.setProjectConfigurationContent("{\"server\": {\"mode\": \"test\"}}")));
        assertEquals("a cleared configuration of the project", List.of(json(GLOBAL_CONFIGURATION)),
                applyAndCollect(project, wrapper, view -> view.setProjectConfigurationContent("")));
        assertEquals("nothing changed", List.of(),
                applyAndCollect(project, wrapper, view -> { }));
    }

    public void testOneApplyOfBothConfigurationsSendsOneNotification() {
        Project project = myFixture.getProject();
        var wrapper = startInThisProject();

        List<Object> sent = applyAndCollect(project, wrapper, view -> {
            view.setConfigurationContent(OTHER_GLOBAL_CONFIGURATION);
            view.setProjectConfigurationContent(PROJECT_CONFIGURATION);
        });

        assertEquals(List.of(json(MERGED_OVER_OTHER_GLOBAL_CONFIGURATION)), sent);
    }

    public void testApplyOfExpandAloneSendsTheConfigurationAgain() {
        Project project = myFixture.getProject();
        setProjectConfiguration(project, "{\"server.mode\": \"release\"}");
        var wrapper = startInThisProject();

        List<Object> sent = applyAndCollect(project, wrapper, view -> view.setExpandConfiguration(false));

        JsonObject notExpanded = json(GLOBAL_CONFIGURATION).getAsJsonObject();
        notExpanded.addProperty("server.mode", "release");
        assertEquals(List.of(notExpanded), sent);
    }

    public void testALoadOfTheSharedFileTellsTheLanguageServerOfTheProject() {
        Project project = myFixture.getProject();
        var wrapper = startInThisProject();
        var changes = configurationChanges(project);
        int sent = changes.size();
        var store = ProjectLanguageServerSettings.getInstance(project);
        // The state which the storage loads after a pull from version control which changed the file
        var state = XmlSerializer.deserialize(XmlSerializer.serialize(store.getState()), LanguageServerSettings.MyState.class);
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setConfigurationContent(PROJECT_CONFIGURATION);
        state.myState.put(definition.getId(), settings);

        store.loadState(state);

        PlatformTestUtil.waitWithEventsDispatching("the language server must be told",
                () -> changes.size() > sent, IN_MEMORY_TIMEOUT_SECONDS);
        JsonObject marker = awaitTheNotificationsSentSoFar(wrapper, changes);
        assertEquals(List.of(json(MERGED_CONFIGURATION), marker), settingsSentSince(changes, sent));
    }

    public void testAChangeOfTheGlobalConfigurationTellsEveryProject() throws Exception {
        Project project = myFixture.getProject();
        setProjectConfiguration(project, PROJECT_CONFIGURATION);
        var wrapper = startInThisProject();
        var other = startInOtherProject();
        var otherChanges = configurationChanges(other.project());
        int otherSent = otherChanges.size();

        List<Object> sent = applyAndCollect(project, wrapper, view -> view.setConfigurationContent(OTHER_GLOBAL_CONFIGURATION));

        assertEquals("this project gets its own configuration merged over the new one",
                List.of(json(MERGED_OVER_OTHER_GLOBAL_CONFIGURATION)), sent);
        JsonObject otherMarker = awaitTheNotificationsSentSoFar(other.wrapper(), otherChanges);
        assertEquals("the other project gets the new one", List.of(json(OTHER_GLOBAL_CONFIGURATION), otherMarker),
                settingsSentSince(otherChanges, otherSent));
    }

    public void testAWorkspaceConfigurationRequestGetsTheMergedSection() {
        setProjectConfiguration(myFixture.getProject(), PROJECT_CONFIGURATION);
        startInThisProject();

        var reply = servers.get(myFixture.getProject()).getRemoteProxies().get(0)
                .configuration(new ConfigurationParams(List.of(item("server"), item("server.log"),
                        item("server.paths"), item("global.only"), item(null))));
        PlatformTestUtil.waitWithEventsDispatching("workspace/configuration reply", reply::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);

        JsonObject merged = json(MERGED_CONFIGURATION).getAsJsonObject();
        assertEquals(List.of(merged.get("server"),
                json("{\"level\": \"info\", \"file\": \"server.log\"}"),
                json("[\"c\"]"),
                new JsonPrimitive(true),
                merged), reply.join());
    }

    public void testApplyOfTheProjectConfigurationTellsTheLanguageServerOfThisProjectOnly() throws Exception {
        Project project = myFixture.getProject();
        var wrapper = startInThisProject();
        var other = startInOtherProject();
        Project otherProject = other.project();
        var otherWrapper = other.wrapper();
        var changes = configurationChanges(project);
        var otherChanges = configurationChanges(otherProject);
        int sent = changes.size();
        int otherSent = otherChanges.size();
        assertEquals(json(GLOBAL_CONFIGURATION), changes.get(sent - 1).getSettings());

        var view = new LanguageServerView(definition, null, false, project);
        try {
            view.reset();
            view.setProjectConfigurationContent(PROJECT_CONFIGURATION);
            view.apply();
        } finally {
            Disposer.dispose(view);
        }

        // A notification which Apply sent to a language server arrives before the one sent to it after Apply
        JsonObject marker = awaitTheNotificationsSentSoFar(wrapper, changes);
        assertEquals("the language server of this project must be told once, with the merged settings",
                List.of(json(MERGED_CONFIGURATION), marker), settingsSentSince(changes, sent));
        JsonObject otherMarker = awaitTheNotificationsSentSoFar(otherWrapper, otherChanges);
        assertEquals("the language server of the other project must not be told",
                List.of(otherMarker), settingsSentSince(otherChanges, otherSent));
        // Its start would have sent it the configuration too
        assertEquals("the language server of the other project must not have started again", 1,
                servers.get(otherProject).getRemoteProxies().size());
        assertEquals(json(GLOBAL_CONFIGURATION), otherWrapper.getLanguageClient().createSettings());
    }

    private record StartedServer(@NotNull Project project, @NotNull LanguageServerWrapper wrapper) {
    }

    /**
     * Opens another project, and starts the test server there for a file opened in it.
     */
    private @NotNull StartedServer startInOtherProject() throws Exception {
        otherProjectLifetime = Disposer.newDisposable();
        Project otherProject = PlatformTestUtil.loadAndOpenProject(
                FileUtil.createTempDirectory("otherProject", null, true).toPath(), otherProjectLifetime);
        VirtualFile otherFile = myFixture.getTempDirFixture().createFile("other" + FILE_PATTERN.substring(1), "");
        FileEditorManager.getInstance(otherProject).openFile(otherFile, true);
        return new StartedServer(otherProject, start(otherProject, otherFile));
    }

    /**
     * Applies the settings page of the test server in the given project, once the given edit has changed it, and
     * returns the settings which the given language server was sent since, the marker which follows them left out.
     */
    private @NotNull List<Object> applyAndCollect(@NotNull Project project,
                                                  @NotNull LanguageServerWrapper wrapper,
                                                  @NotNull Consumer<LanguageServerView> edit) {
        var changes = configurationChanges(project);
        int sent = changes.size();
        var view = new LanguageServerView(definition, null, false, project);
        try {
            view.reset();
            edit.accept(view);
            view.apply();
        } catch (ConfigurationException e) {
            throw new AssertionError(e);
        } finally {
            Disposer.dispose(view);
        }
        JsonObject marker = awaitTheNotificationsSentSoFar(wrapper, changes);
        List<Object> settings = settingsSentSince(changes, sent);
        assertEquals(marker, settings.get(settings.size() - 1));
        return settings.subList(0, settings.size() - 1);
    }

    private static @NotNull List<Object> settingsSentSince(@NotNull List<DidChangeConfigurationParams> changes, int sent) {
        // A copy: a late notification changes the list
        List<DidChangeConfigurationParams> received = List.copyOf(changes);
        return received.subList(sent, received.size()).stream()
                .map(DidChangeConfigurationParams::getSettings)
                .toList();
    }

    private @NotNull LanguageServerWrapper startInThisProject() {
        var file = myFixture.configureByText("main" + FILE_PATTERN.substring(1), "").getVirtualFile();
        return start(myFixture.getProject(), file);
    }

    /**
     * Starts the language server of the given file in the given project, and waits until it has received the
     * configuration which the user-defined language client sends once its language server has started.
     */
    private @NotNull LanguageServerWrapper start(@NotNull Project project, @NotNull VirtualFile file) {
        PsiFile psiFile = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(file));
        assertNotNull(psiFile);
        var wrapper = awaitLanguageServers(psiFile).stream()
                .map(LanguageServerItem::getServerWrapper)
                .filter(server -> server.getServerDefinition() == definition)
                .findFirst()
                .orElseThrow(() -> new AssertionError("The test server must start for " + file));
        var changes = configurationChanges(project);
        PlatformTestUtil.waitWithEventsDispatching("the configuration must be sent at the start",
                () -> !changes.isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        return wrapper;
    }

    /**
     * Sends a notification and waits for the language server to receive it: the notifications sent before it have
     * then arrived, since they keep their order.
     */
    private static @NotNull JsonObject awaitTheNotificationsSentSoFar(@NotNull LanguageServerWrapper wrapper,
                                                                     @NotNull List<DidChangeConfigurationParams> changes) {
        var marker = new JsonObject();
        marker.addProperty("marker", UUID.randomUUID().toString());
        wrapper.sendNotification(ls -> {
            ls.getWorkspaceService().didChangeConfiguration(new DidChangeConfigurationParams(marker));
            return ls;
        });
        PlatformTestUtil.waitWithEventsDispatching("the language server must receive the later notification",
                () -> changes.stream().anyMatch(change -> marker.equals(change.getSettings())), IN_MEMORY_TIMEOUT_SECONDS);
        return marker;
    }

    private @NotNull List<DidChangeConfigurationParams> configurationChanges(@NotNull Project project) {
        var server = servers.get(project);
        assertNotNull("The test server has started in " + project, server);
        return server.getWorkspaceService().getConfigurationChanges();
    }

    private void setProjectConfiguration(@NotNull Project project, @Nullable String content) {
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setConfigurationContent(content);
        ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(), settings, false);
    }

    private @NotNull LanguageServerSettings.LanguageServerDefinitionSettings globalSettings() {
        var settings = GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(definition.getId());
        assertNotNull(settings);
        return settings;
    }

    private static @NotNull ConfigurationItem item(@Nullable String section) {
        var item = new ConfigurationItem();
        item.setSection(section);
        return item;
    }

    private static @NotNull JsonElement json(@NotNull String content) {
        return JsonParser.parseString(content);
    }
}
