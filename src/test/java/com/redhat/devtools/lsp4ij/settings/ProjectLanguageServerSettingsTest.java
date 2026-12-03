/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.PathMacros;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The settings of a project hold its configuration of each language server (#2305): they keep the path macros which
 * the storage of the project expands when it loads them, and only those; a load after a change of the shared file
 * tells the language servers whose configuration changed; an update of other fields keeps the configuration; and the
 * configuration of a project is read only as a JSON object, a broken one being told once.
 */
public class ProjectLanguageServerSettingsTest extends BasePlatformTestCase {

    private static final String ID = "project-settings-test-server";
    private static final String PATH_VARIABLE = "LSP4IJ_PROJECT_SETTINGS_TEST_TOOLS";

    // Path macro round trips: what the user typed, which the storage expanded, is shown and saved as typed

    public void testTheDirectoryOfTheProjectIsWrittenBackAsItsMacro() {
        assertLoadedAsTyped("{\"root\": \"$PROJECT_DIR$\"}");
        assertLoadedAsTyped("{\"lib\": \"$PROJECT_DIR$/lib\", \"modules\": [\"$PROJECT_DIR$/a\", \"$PROJECT_DIR$/b\"]}");
    }

    public void testTheDirectoryOfTheProjectIsWrittenBackBeforeABackslash() {
        // A Windows path in JSON, whose backslash is escaped
        assertLoadedAsTyped("{\"lib\": \"$PROJECT_DIR$\\\\lib\"}");
    }

    public void testTheDirectoriesOfTheProjectInAListOfPathsAreWrittenBack() {
        assertLoadedAsTyped("{\"path\": \"$PROJECT_DIR$;$PROJECT_DIR$/b\"}");
        assertLoadedAsTyped("{\"path\": \"$PROJECT_DIR$:$PROJECT_DIR$/lib\"}");
        assertLoadedAsTyped("{\"command\": \"--root=$PROJECT_DIR$ --lib $PROJECT_DIR$/lib\"}");
    }

    public void testTheHomeOfTheUserIsWrittenBackAsItsMacro() {
        assertLoadedAsTyped("{\"cache\": \"$USER_HOME$/cache\", \"root\": \"$PROJECT_DIR$\"}");
    }

    public void testADirectoryAboveTheProjectIsNotWrittenBackAsTheProject() {
        String parent = Path.of(projectDir()).getParent().toString().replace('\\', '/');

        String loaded = loadedAfterExpansion("{\"lib\": \"" + parent + "/lib\"}");

        assertFalse(loaded, loaded.contains("$PROJECT_DIR$"));
        assertEquals("{\"lib\": \"" + withUserHome(parent + "/lib") + "\"}", loaded);
    }

    public void testADirectoryWhoseNameStartsWithTheNameOfTheProjectIsNotWrittenBackAsTheProject() {
        String projectDir = projectDir();

        String loaded = loadedAfterExpansion("{\"other\": \"" + projectDir + "2/lib\", \"backup\": \"" + projectDir + ".old\"}");

        assertFalse(loaded, loaded.contains("$PROJECT_DIR$"));
        assertEquals("{\"other\": \"" + withUserHome(projectDir + "2/lib") + "\", \"backup\": \""
                + withUserHome(projectDir + ".old") + "\"}", loaded);
    }

    public void testAPathOfAPathVariableIsNotWrittenBackAsTheVariable() {
        String root = Path.of(projectDir()).getRoot().toString().replace('\\', '/');
        // Paths which needn't exist, wherever the temporary directory is: one in the user's home, which is written back
        // as $USER_HOME$, and one at the root of the disk, which stays as typed
        for (String tools : List.of(userHome() + "/lsp4ij-test-tools", root + "lsp4ij-test-tools")) {
            PathMacros.getInstance().setMacro(PATH_VARIABLE, tools);
            try {
                // Another member of the team may not have the variable
                String loaded = loadedAfterExpansion("{\"tool\": \"" + tools + "/bin/tool\"}");

                assertFalse(loaded, loaded.contains("$" + PATH_VARIABLE + "$"));
                assertEquals("{\"tool\": \"" + withUserHome(tools + "/bin/tool") + "\"}", loaded);
            } finally {
                PathMacros.getInstance().setMacro(PATH_VARIABLE, null);
            }
        }
    }

    // Loads of the shared file

    public void testTheFirstLoadTellsNothing() {
        var settings = new ProjectLanguageServerSettings(getProject());
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        settings.loadState(state(Map.of(ID, "{\"a\": 1}")));
        settings.initializeComponent();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        assertEmpty(events);
    }

    public void testALaterLoadTellsTheLanguageServersWhoseConfigurationChanged() {
        var settings = new ProjectLanguageServerSettings(getProject());
        settings.loadState(state(Map.of("same", "{\"a\": 1}", "changed", "{\"a\": 1}", "removed", "{\"a\": 1}")));
        settings.initializeComponent();
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        // As after a pull from version control
        settings.loadState(state(Map.of("same", "{\"a\": 1}", "changed", "{\"a\": 2}", "added", "{\"a\": 3}")));

        PlatformTestUtil.waitWithEventsDispatching("the changed configurations must be told", () -> events.size() >= 3, 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertSameElements(events.stream().map(LanguageServerSettingsListener.LanguageServerSettingsChangedEvent::languageServerId).toList(),
                "changed", "removed", "added");
        assertTrue(events.stream().allMatch(LanguageServerSettingsListener.LanguageServerSettingsChangedEvent::configurationContentChanged));
        assertEquals("{\"a\": 2}", settings.getLanguageServerSettings("changed").getConfigurationContent());
    }

    // Updates

    public void testACopyHasEverySavedField() {
        var settings = allFields();

        var copy = settings.copy();

        assertNotSame(settings, copy);
        assertSameFields(settings, copy);
        copy.setConfigurationContent("{}");
        assertEquals("{\"a\": 1}", settings.getConfigurationContent());
    }

    public void testAnUpdateOfOtherFieldsKeepsTheConfiguration() {
        var settings = new ProjectLanguageServerSettings(getProject());
        settings.updateSettings(ID, allFields(), false);

        // As a plugin which sets the trace only
        settings.updateSettings(ID, new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.messages), false);

        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(ID).getConfigurationContent());
        assertEquals(ServerTrace.messages, settings.getLanguageServerSettings(ID).getServerTrace());
    }

    public void testAnEmptyConfigurationClearsTheStoredOne() {
        var settings = new ProjectLanguageServerSettings(getProject());
        settings.updateSettings(ID, allFields(), false);
        var cleared = settings.getLanguageServerSettings(ID).copy();
        cleared.setConfigurationContent("");

        settings.updateSettings(ID, cleared, false);

        assertNull("nothing is saved for an empty configuration", settings.getLanguageServerSettings(ID).getConfigurationContent());
        var created = new LanguageServerSettings.LanguageServerDefinitionSettings();
        created.setConfigurationContent("");
        settings.updateSettings("created", created, false);
        assertNull(settings.getLanguageServerSettings("created").getConfigurationContent());
    }

    // Reads of the configuration of a project

    public void testAConfigurationWithoutAJsonValueIsNone() {
        for (String none : List.of("", " \n ", "// {\"a\": 1}", "/* {\"a\": 1} */", "# off")) {
            assertFalse(none, ProjectLanguageServerSettings.hasJsonValue(none));
            assertFalse(none, ProjectLanguageServerSettings.isNotAJsonObject(none));
        }
        assertFalse(ProjectLanguageServerSettings.hasJsonValue(null));
    }

    public void testAValueOtherThanAnObjectIsTold() {
        for (String value : List.of("null", "[1]", "1", "\"text\"", "foo", "// comment\nnull")) {
            assertTrue(value, ProjectLanguageServerSettings.hasJsonValue(value));
            assertTrue(value, ProjectLanguageServerSettings.isNotAJsonObject(value));
        }
        for (String object : List.of("{}", "// comment\n{\"a\": 1}", "{\"a\": ")) {
            assertTrue(object, ProjectLanguageServerSettings.hasJsonValue(object));
            assertFalse(object, ProjectLanguageServerSettings.isNotAJsonObject(object));
        }
    }

    public void testTheConfigurationOfAProjectIsReadOnlyAsAJsonObject() {
        var settings = new ProjectLanguageServerSettings(getProject());
        List<Notification> notifications = listenToNotifications();

        store(settings, "{\"server.mode\": \"release\"}");
        assertEquals(json("{\"server\": {\"mode\": \"release\"}}"), settings.getLanguageServerConfiguration(ID, getProject(), true));
        assertEquals(json("{\"server.mode\": \"release\"}"), settings.getLanguageServerConfiguration(ID, getProject(), false));
        store(settings, "// {\"server\": {}}");
        assertNull("comments only are no configuration", settings.getLanguageServerConfiguration(ID, getProject(), true));
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEmpty(notifications);

        for (String value : List.of("null", "[1]", "foo")) {
            store(settings, value);
            assertNull(value, settings.getLanguageServerConfiguration(ID, getProject(), true));
        }
    }

    public void testEachReadReturnsANewTree() {
        var settings = new ProjectLanguageServerSettings(getProject());
        store(settings, "{\"server\": {\"mode\": \"release\"}}");

        JsonElement first = settings.getLanguageServerConfiguration(ID, getProject(), true);
        first.getAsJsonObject().getAsJsonObject("server").addProperty("mode", "changed");

        assertEquals(json("{\"server\": {\"mode\": \"release\"}}"), settings.getLanguageServerConfiguration(ID, getProject(), true));
    }

    public void testABrokenConfigurationIsToldOnce() {
        var settings = new ProjectLanguageServerSettings(getProject());
        List<Notification> notifications = listenToNotifications();
        store(settings, "{\"server\": ");

        assertNull(settings.getLanguageServerConfiguration(ID, getProject(), true));
        assertNull(settings.getLanguageServerConfiguration(ID, getProject(), true));

        PlatformTestUtil.waitWithEventsDispatching("the broken configuration must be told", () -> !notifications.isEmpty(), 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertSize(1, notifications);
        String prefix = LanguageServerBundle.message("language.server.project.configuration.invalid.notification", ID, "");
        String content = notifications.get(0).getContent();
        assertTrue(content, content.startsWith(prefix.substring(0, prefix.indexOf('('))));
        assertSize(1, notifications.get(0).getActions());

        // Told again once it was read, and broken again
        store(settings, "{\"server\": {}}");
        assertNotNull(settings.getLanguageServerConfiguration(ID, getProject(), true));
        store(settings, "null");
        assertNull(settings.getLanguageServerConfiguration(ID, getProject(), true));
        PlatformTestUtil.waitWithEventsDispatching("the configuration which isn't an object must be told",
                () -> notifications.size() == 2, 10);
        assertEquals(LanguageServerBundle.message("language.server.project.configuration.not.object.notification", ID),
                notifications.get(1).getContent());
    }

    private @NotNull List<Notification> listenToNotifications() {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        return notifications;
    }

    private static @NotNull List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> listen(
            @NotNull ProjectLanguageServerSettings settings) {
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = new CopyOnWriteArrayList<>();
        settings.addSettingsListener(events::add);
        return events;
    }

    /**
     * Asserts that the given configuration, once the storage of the project has expanded its macros and the settings
     * have loaded it, is as it was typed.
     */
    private void assertLoadedAsTyped(@NotNull String typed) {
        String expanded = PathMacroManager.getInstance(getProject()).expandPath(typed);
        assertFalse("the storage expands the macros: " + expanded, expanded.contains("$"));
        assertEquals(typed, loadedAfterExpansion(typed));
    }

    /**
     * Returns the configuration which the settings of the project hold once they have loaded the given one, which the
     * storage of the project has expanded, as when the project opens.
     */
    private @NotNull String loadedAfterExpansion(@NotNull String typed) {
        var settings = new ProjectLanguageServerSettings(getProject());
        settings.loadState(state(Map.of(ID, PathMacroManager.getInstance(getProject()).expandPath(typed))));
        return settings.getLanguageServerSettings(ID).getConfigurationContent();
    }

    private @NotNull String projectDir() {
        String projectDir = PathMacroManager.getInstance(getProject()).expandPath("$PROJECT_DIR$");
        assertFalse(projectDir, projectDir.contains("$") || projectDir.endsWith("/"));
        return projectDir;
    }

    /**
     * Returns the given absolute path as the settings write it back when it is neither in the project nor the project
     * itself: as typed, but with the user's home as {@code $USER_HOME$} when the path is in it, as the temporary
     * directory, and so the project of the test, is on Windows.
     */
    private @NotNull String withUserHome(@NotNull String path) {
        String userHome = userHome();
        return path.startsWith(userHome + "/") ? "$USER_HOME$" + path.substring(userHome.length()) : path;
    }

    private @NotNull String userHome() {
        String userHome = PathMacroManager.getInstance(getProject()).expandPath("$USER_HOME$");
        assertFalse(userHome, userHome.contains("$") || userHome.endsWith("/"));
        return userHome;
    }

    private static @NotNull LanguageServerSettings.MyState state(@NotNull Map<String, String> configurations) {
        var state = new LanguageServerSettings.MyState();
        configurations.forEach((id, content) -> {
            var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
            settings.setConfigurationContent(content);
            state.myState.put(id, settings);
        });
        return state;
    }

    private static void store(@NotNull ProjectLanguageServerSettings settings, @Nullable String content) {
        var update = new LanguageServerSettings.LanguageServerDefinitionSettings();
        update.setConfigurationContent(content);
        settings.updateSettings(ID, update, false);
    }

    private static @NotNull LanguageServerSettings.LanguageServerDefinitionSettings allFields() {
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setConfigurationContent("{\"a\": 1}");
        settings.setExpandConfiguration(false);
        settings.setConfigurationSchemaContent("{\"type\": \"object\"}");
        settings.setInitializationOptionsContent("{\"b\": 2}");
        settings.setExperimentalContent("{\"c\": 3}");
        settings.setDebugPort("5005");
        settings.setDebugSuspend(true);
        settings.setServerTrace(ServerTrace.verbose);
        settings.setErrorReportingKind(ErrorReportingKind.in_log);
        settings.setWorkspaceFolderStrategyConfiguration("{\"rootType\": \"SOURCE_ROOTS\"}");
        return settings;
    }

    static void assertSameFields(@NotNull LanguageServerSettings.LanguageServerDefinitionSettings expected,
                                 @NotNull LanguageServerSettings.LanguageServerDefinitionSettings actual) {
        assertEquals(expected.getConfigurationContent(), actual.getConfigurationContent());
        assertEquals(expected.isExpandConfiguration(), actual.isExpandConfiguration());
        assertEquals(expected.getConfigurationSchemaContent(), actual.getConfigurationSchemaContent());
        assertEquals(expected.getInitializationOptionsContent(), actual.getInitializationOptionsContent());
        assertEquals(expected.getExperimentalContent(), actual.getExperimentalContent());
        assertEquals(expected.getDebugPort(), actual.getDebugPort());
        assertEquals(expected.isDebugSuspend(), actual.isDebugSuspend());
        assertEquals(expected.getServerTrace(), actual.getServerTrace());
        assertEquals(expected.getErrorReportingKind(), actual.getErrorReportingKind());
        assertEquals(expected.getWorkspaceFolderStrategyConfiguration(), actual.getWorkspaceFolderStrategyConfiguration());
    }

    private static @NotNull JsonElement json(@NotNull String content) {
        return JsonParser.parseString(content);
    }
}
