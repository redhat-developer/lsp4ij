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
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.PathMacros;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.project.FolderRevision;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServerModel;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.project.ProjectServersLoader.LoadState;
import com.redhat.devtools.lsp4ij.project.ProjectUserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.Collectors;

/**
 * The settings of a project hold its configuration of each language server (#2305): they keep the path macros which
 * the storage of the project expands when it loads them, and only those; a load after a change of the shared file
 * tells the language servers whose configuration changed; an update of other fields keeps the configuration; and the
 * configuration of a project is read only as a JSON object, a broken one being told once. The settings of a
 * user-defined language server store its template and its name, which find it in another IDE, where its id differs
 * (#2587): they apply there to the only one which matches, never to one of several, until the user chooses one, and
 * keep the id which they are stored with.
 */
public class ProjectLanguageServerSettingsTest extends BasePlatformTestCase {

    private static final String ID = "project-settings-test-server";
    private static final String PATH_VARIABLE = "LSP4IJ_PROJECT_SETTINGS_TEST_TOOLS";
    // The id of a user-defined language server of another IDE, which the shared file stores
    private static final String OTHER_IDE_ID = "6f5e4d3c-2b1a-4f0e-9d8c-7b6a5f4e3d2c";

    @Override
    protected void tearDown() throws Exception {
        try {
            // The choices of the user, which the workspace of the project of the tests keeps
            ServerReferenceChoices.getInstance(getProject()).loadState(new ServerReferenceChoices.ChoicesState());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    // Path macro round trips: what the user typed, which the storage expanded, is shown and saved as typed

    public void testTheDirectoryOfTheProjectIsWrittenBackAsItsMacro() {
        assertLoadedAsTyped("{\"root\": \"$PROJECT_DIR$\"}");
        assertLoadedAsTyped("{\"lib\": \"$PROJECT_DIR$/lib\", \"modules\": [\"$PROJECT_DIR$/a\", \"$PROJECT_DIR$/b\"]}");
    }

    public void testTheDirectoryOfTheProjectIsWrittenBackBeforeABackslash() {
        // A Windows path in JSON, whose backslash is escaped
        assertLoadedAsTyped("{\"lib\": \"$PROJECT_DIR$\\\\lib\"}");
    }

    public void testTheDirectoryOfTheProjectIsWrittenBackBeforeAnEscapedSlashOrSpace() {
        // The JSON escapes of a slash and of a space, which stand for them (#2776)
        assertLoadedAsTyped("{\"lib\": \"$PROJECT_DIR$\\/lib/a\"}");
        assertLoadedAsTyped("{\"command\": \"--root $PROJECT_DIR$\\u0020/lib\"}");
    }

    public void testADirectoryBesideTheProjectWhoseNameGoesOnAfterAnEscapedSpaceIsNotWrittenBackAsTheProject() {
        // As "app copy", with the space as a JSON escape (#2776)
        String projectDir = projectDir();

        String loaded = loadedAfterExpansion("{\"copy\": \"" + projectDir + "\\u0020copy/lib\"}");

        assertFalse(loaded, loaded.contains("$PROJECT_DIR$"));
        assertEquals("{\"copy\": \"" + withUserHome(projectDir + "\\u0020copy/lib") + "\"}", loaded);
    }

    public void testADirectoryWhoseNameGoesOnFromTheProjectWithAnEscapedLetterIsNotWrittenBackAsTheProject() {
        // As /x/appA, with the A as a JSON escape (#2776)
        String projectDir = projectDir();

        String loaded = loadedAfterExpansion("{\"lib\": \"" + projectDir + "\\u0041/lib\", \"dir\": \"" + projectDir
                + "\\u0041\"}");

        assertFalse(loaded, loaded.contains("$PROJECT_DIR$"));
        assertEquals("{\"lib\": \"" + withUserHome(projectDir + "\\u0041/lib") + "\", \"dir\": \""
                + withUserHome(projectDir + "\\u0041") + "\"}", loaded);
    }

    public void testTheDirectoryOfTheProjectIsWrittenBackAfterAnEscapedSpaceOrTab() {
        // The JSON escapes of a space and of a tab before the path, which stand for them (#2776)
        assertLoadedAsTyped("{\"command\": \"--root\\u0020$PROJECT_DIR$/lib\"}");
        assertLoadedAsTyped("{\"command\": \"--root\\t$PROJECT_DIR$/lib\"}");
    }

    public void testADirectoryWhichStartsWithAnEscapedLetterOrSlashBeforeTheProjectIsNotWrittenBackAsTheProject() {
        // A project at /x/app, whatever the system of the test. A/x/app/lib, with the A as a JSON escape, is not in the
        // project; and the macro can't follow the backslash of an escaped slash, as \/x/app/lib, which would make the
        // JSON invalid (#2776)
        ServiceContainerUtil.replaceService(getProject(), PathMacroManager.class, new PathMacroManager(null) {
            @Override
            public String expandPath(String text) {
                return text == null ? null : text.replace("$PROJECT_DIR$", "/x/app").replace("$USER_HOME$", "/home/me");
            }
        }, getTestRootDisposable());
        var settings = new ProjectLanguageServerSettings(getProject());
        String typed = "{\"lib\": \"\\u0041/x/app/lib\", \"escaped\": \"\\/x/app/lib\", \"spaced\": \"--root\\u0020/x/app/lib\"}";

        settings.loadState(state(Map.of(ID, typed)));

        assertEquals("{\"lib\": \"\\u0041/x/app/lib\", \"escaped\": \"\\/x/app/lib\", "
                        + "\"spaced\": \"--root\\u0020$PROJECT_DIR$/lib\"}",
                settings.getLanguageServerSettings(ID).getConfigurationContent());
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

    public void testADirectoryBesideTheHomeOfTheUserWhoseNameGoesOnFromItIsNotWrittenBackAsTheHome() {
        // As /Users/me old/cache: the name of another directory, which goes on after a space, an apostrophe, a quote,
        // which JSON escapes, or =, and which a separator follows (#2776)
        String userHome = userHome();
        String typed = "{\"old\": \"" + userHome + " old/cache\", \"apostrophe\": \"" + userHome + "'s/cache\", "
                + "\"quote\": \"" + userHome + "\\\"x/cache\", \"equals\": \"" + userHome + "=x/cache\", "
                + "\"in\": \"" + userHome + "/cache\"}";

        String loaded = loadedAfterExpansion(typed);

        assertEquals("the home itself is written back", typed.replace(userHome + "/cache", "$USER_HOME$/cache"), loaded);
    }

    public void testADirectoryBesideTheProjectWhoseNameGoesOnFromItIsNotWrittenBackAsTheProject() {
        // As macOS Finder names a copy of the project, "app copy" or "app (1)" (#2776)
        String projectDir = projectDir();

        String loaded = loadedAfterExpansion("{\"copy\": \"" + projectDir + " copy/lib\", \"numbered\": \"" + projectDir
                + " (1)/lib\"}");

        assertFalse(loaded, loaded.contains("$PROJECT_DIR$"));
        assertEquals("{\"copy\": \"" + withUserHome(projectDir + " copy/lib") + "\", \"numbered\": \""
                + withUserHome(projectDir + " (1)/lib") + "\"}", loaded);
    }

    public void testAWindowsPathTypedWithEscapedBackslashesIsWrittenBackAsItsMacro() {
        // The macros as IntelliJ expands them on Windows, whatever the system of the test: a path which the user typed
        // with escaped backslashes is as portable as one with slashes (#2776)
        ServiceContainerUtil.replaceService(getProject(), PathMacroManager.class, new PathMacroManager(null) {
            @Override
            public String expandPath(String text) {
                return text == null ? null
                        : text.replace("$PROJECT_DIR$", "C:/Users/me/app").replace("$USER_HOME$", "C:/Users/me");
            }
        }, getTestRootDisposable());
        var settings = new ProjectLanguageServerSettings(getProject());

        settings.loadState(state(Map.of(ID, "{\"tools\": \"C:\\\\Users\\\\me\\\\tools\", "
                + "\"lib\": \"C:\\\\Users\\\\me\\\\app\\\\lib\", \"slash\": \"C:/Users/me/tools\", "
                + "\"other\": \"C:\\\\Users\\\\meta\\\\x\", \"beside\": \"C:\\\\Users\\\\me old\\\\x\"}")));

        assertEquals("{\"tools\": \"$USER_HOME$\\\\tools\", \"lib\": \"$PROJECT_DIR$\\\\lib\", "
                        + "\"slash\": \"$USER_HOME$/tools\", \"other\": \"C:\\\\Users\\\\meta\\\\x\", "
                        + "\"beside\": \"C:\\\\Users\\\\me old\\\\x\"}",
                settings.getLanguageServerSettings(ID).getConfigurationContent());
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
        initialize(settings);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();

        assertEmpty(events);
    }

    public void testALaterLoadTellsTheLanguageServersWhoseConfigurationChanged() {
        var settings = new ProjectLanguageServerSettings(getProject());
        settings.loadState(state(Map.of("same", "{\"a\": 1}", "changed", "{\"a\": 1}", "removed", "{\"a\": 1}")));
        initialize(settings);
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

    // Settings which another IDE stored for a user-defined language server, which has another id here (#2587)

    public void testTheSettingsOfAUserDefinedLanguageServerStoreItsTemplateAndItsName() {
        var server = addUserDefined("Luau Language Server", "luau-lsp");
        var settings = new ProjectLanguageServerSettings(getProject());

        settings.updateSettings(server.getId(), trace(ServerTrace.messages), false);

        var stored = settings.getState().myState.get(server.getId());
        assertEquals("luau-lsp", stored.getServerTemplateId());
        assertEquals("Luau Language Server", stored.getServerName());
        String xml = JDOMUtil.write(XmlSerializer.serialize(settings.getState()));
        assertTrue(xml, xml.contains("\"serverTemplateId\" value=\"luau-lsp\""));
        assertTrue(xml, xml.contains("\"serverName\" value=\"Luau Language Server\""));
        // Without a template, the name only
        var withoutTemplate = addUserDefined("My server", null);
        settings.updateSettings(withoutTemplate.getId(), trace(ServerTrace.messages), false);
        assertNull(settings.getState().myState.get(withoutTemplate.getId()).getServerTemplateId());
        assertEquals("My server", settings.getState().myState.get(withoutTemplate.getId()).getServerName());
    }

    public void testTheSettingsWhichAnEarlierLsp4ijSavedGetTheTemplateAndTheNameOfTheirLanguageServerAsTheyLoad() {
        var server = addUserDefined("Luau Language Server", "luau-lsp");
        var withoutTemplate = addUserDefined("My server", null);
        var settings = new ProjectLanguageServerSettings(getProject(),
                () -> CompletableFuture.completedFuture(LoadState.NONE));

        // As an LSP4IJ before 0.31.0 saved them, by the id of the language server alone, with those of another IDE
        settings.loadState(state(Map.of(server.getId(), "{\"a\": 1}", withoutTemplate.getId(), "{\"b\": 2}",
                OTHER_IDE_ID, "{\"c\": 3}")));

        var loaded = settings.getState().myState;
        assertEquals("luau-lsp", loaded.get(server.getId()).getServerTemplateId());
        assertEquals("Luau Language Server", loaded.get(server.getId()).getServerName());
        assertNull(loaded.get(withoutTemplate.getId()).getServerTemplateId());
        assertEquals("My server", loaded.get(withoutTemplate.getId()).getServerName());
        assertNull("not the settings of another IDE", loaded.get(OTHER_IDE_ID).getServerTemplateId());
        assertNull(loaded.get(OTHER_IDE_ID).getServerName());
        // Which the next save of the project writes
        String xml = JDOMUtil.write(XmlSerializer.serialize(settings.getState()));
        assertTrue(xml, xml.contains("\"serverTemplateId\" value=\"luau-lsp\""));
        assertTrue(xml, xml.contains("\"serverName\" value=\"Luau Language Server\""));
        assertTrue(xml, xml.contains("\"serverName\" value=\"My server\""));

        // And a later load, as after a pull
        initialize(settings);
        settings.loadState(state(Map.of(server.getId(), "{\"a\": 2}")));
        assertEquals("luau-lsp", settings.getState().myState.get(server.getId()).getServerTemplateId());
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }

    public void testTheSettingsGetTheTemplateOfTheirLanguageServerOnceTheLanguageServersOfTheProjectAreLoaded() {
        var server = addUserDefined("Luau Language Server", "luau-lsp");
        var load = new CompletableFuture<LoadState>();
        var settings = new ProjectLanguageServerSettings(getProject(), () -> load);

        settings.loadState(state(Map.of(server.getId(), "{\"a\": 1}")));
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertNull("not before the load ends", settings.getState().myState.get(server.getId()).getServerTemplateId());

        load.complete(LoadState.LOADED);
        PlatformTestUtil.waitWithEventsDispatching("the settings must get the template of their language server",
                () -> "luau-lsp".equals(settings.getState().myState.get(server.getId()).getServerTemplateId()), 30);
    }

    public void testTheSettingsGetNoTemplateFromALoadWhichWasCancelledOrFoundTheProjectUntrusted() {
        var server = addUserDefined("Luau Language Server", "luau-lsp");
        for (var load : List.of(CompletableFuture.<LoadState>failedFuture(new CancellationException()),
                CompletableFuture.completedFuture(LoadState.NOT_TRUSTED))) {
            var settings = new ProjectLanguageServerSettings(getProject(), () -> load);

            settings.loadState(state(Map.of(server.getId(), "{\"a\": 1}")));

            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            assertNull(settings.getState().myState.get(server.getId()).getServerTemplateId());
        }
    }

    public void testSettingsWhichStoreANameKeepItAsTheyLoad() {
        var server = addUserDefined("Luau Language Server", "luau-lsp");
        var stored = state(Map.of(server.getId(), "{\"a\": 1}"));
        // As it was named when the settings were saved: Apply in this IDE updates it
        stored.myState.get(server.getId()).setServerName("Luau");
        var settings = new ProjectLanguageServerSettings(getProject());

        settings.loadState(stored);

        assertEquals("Luau", settings.getState().myState.get(server.getId()).getServerName());
        assertNull(settings.getState().myState.get(server.getId()).getServerTemplateId());
    }

    public void testTheSettingsOfAnotherIdeApplyToTheOnlyLanguageServerOfTheirTemplate() {
        var server = addUserDefined("My Luau", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");

        var applied = settings.getLanguageServerSettings(server.getId());
        assertNotNull(applied);
        assertEquals("{\"a\": 1}", applied.getConfigurationContent());
        assertEquals(json("{\"a\": 1}"), settings.getLanguageServerConfiguration(server.getId(), getProject(), true));

        // An update keeps the id of the other IDE, and the template and the name which it stored
        settings.updateSettings(server.getId(), trace(ServerTrace.verbose), false);
        assertEquals(Set.of(OTHER_IDE_ID), settings.getState().myState.keySet());
        var stored = settings.getState().myState.get(OTHER_IDE_ID);
        assertEquals(ServerTrace.verbose, stored.getServerTrace());
        assertEquals("{\"a\": 1}", stored.getConfigurationContent());
        assertEquals("Luau Language Server", stored.getServerName());
    }

    public void testWithoutALanguageServerOfTheirTemplateTheSettingsApplyToTheOnlyOneOfTheirName() {
        var server = addUserDefined("Luau Language Server", null);

        assertNotNull(loadedFromAnotherIde(null, "Luau Language Server").getLanguageServerSettings(server.getId()));
        assertNotNull("no language server of their template",
                loadedFromAnotherIde("luau-lsp", "Luau Language Server").getLanguageServerSettings(server.getId()));
        assertNull("another name", loadedFromAnotherIde(null, "Luau").getLanguageServerSettings(server.getId()));
    }

    public void testTheSettingsOfItsOwnIdComeFirst() {
        var server = addUserDefined("Luau Language Server", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        var own = new LanguageServerSettings.LanguageServerDefinitionSettings();
        own.setConfigurationContent("{\"own\": true}");
        // Stored with its id, as the settings of a language server which matches none
        settings.getState().myState.put(server.getId(), own);

        assertEquals("{\"own\": true}", settings.getLanguageServerSettings(server.getId()).getConfigurationContent());
    }

    public void testSettingsWhichSeveralLanguageServersMatchApplyToNoneUntilTheUserChoosesOne() {
        var first = addUserDefined("Luau Language Server", "luau-lsp");
        var second = addUserDefined("Luau Language Server (nightly)", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        List<Notification> notifications = listenToNotifications();
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        assertNull("never one of them silently", settings.getLanguageServerSettings(first.getId()));
        assertNull(settings.getLanguageServerSettings(second.getId()));
        assertNull(settings.getLanguageServerSettings(first.getId()));

        PlatformTestUtil.waitWithEventsDispatching("the settings which several language servers match must be told",
                () -> !notifications.isEmpty(), 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertSize(1, notifications);
        var notification = notifications.get(0);
        assertEquals(LanguageServerBundle.message("language.server.project.settings.ambiguous.notification",
                "Luau Language Server", "'Luau Language Server' and 'Luau Language Server (nightly)'"),
                notification.getContent());
        assertEquals(List.of(
                        LanguageServerBundle.message("language.server.project.settings.ambiguous.choose",
                                "Luau Language Server"),
                        LanguageServerBundle.message("language.server.project.settings.ambiguous.choose",
                                "Luau Language Server (nightly)")),
                notification.getActions().stream().map(AnAction::getTemplateText).toList());

        // As the action of the notification
        settings.choose(OTHER_IDE_ID, second);

        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(second.getId()).getConfigurationContent());
        assertNull(settings.getLanguageServerSettings(first.getId()));
        assertEquals(second.getId(), ServerReferenceChoices.getInstance(getProject())
                .getChosenId(ServerReferenceChoices.Kind.LANGUAGE_SERVER, OTHER_IDE_ID));
        assertEquals("the shared file keeps its id", Set.of(OTHER_IDE_ID), settings.getState().myState.keySet());
        assertEquals("told as after Apply", List.of(second.getId()), events.stream()
                .map(LanguageServerSettingsListener.LanguageServerSettingsChangedEvent::languageServerId)
                .toList());
    }

    public void testTheSettingsStoredWithTheIdOfALanguageServerOfTheProjectApplyToItAsTheyAreStored() {
        // A language server of the IDE of the template of the language server of the project
        var ideServer = addUserDefined("My Luau", "luau-lsp");
        String serverId = UUID.randomUUID().toString();
        var settings = new ProjectLanguageServerSettings(getProject());
        // By the id alone, as the shared file stores those of a language server of the project in every clone, which
        // load before the language servers which the project shares in .lsp4ij, once the project has opened (#2588)
        settings.loadState(state(Map.of(serverId, "{\"a\": 1}")));
        initialize(settings);
        assertNull("they apply to no language server of the IDE", settings.getLanguageServerSettings(ideServer.getId()));
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        registerProjectServer(serverId, "Luau Language Server", "luau-lsp");

        PlatformTestUtil.waitWithEventsDispatching("the language server of the project must be told",
                () -> !events.isEmpty(), 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("the language server of the IDE of its template isn't told", Set.of(serverId),
                languageServerIds(events));
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(serverId).getConfigurationContent());
        assertNull(settings.getLanguageServerSettings(ideServer.getId()));
        var stored = settings.getState().myState.get(serverId);
        assertNull("the shared file doesn't change", stored.getServerTemplateId());
        assertNull(stored.getServerName());

        // Nor once the user applies them, or once they load again, as after a pull
        settings.updateSettings(serverId, trace(ServerTrace.verbose), false);
        var applied = settings.getState().myState.get(serverId);
        assertNull(applied.getServerTemplateId());
        assertNull(applied.getServerName());
        settings.loadState(state(Map.of(serverId, "{\"a\": 2}")));
        var reloaded = settings.getState().myState.get(serverId);
        assertNull(reloaded.getServerTemplateId());
        assertNull(reloaded.getServerName());
    }

    public void testTheSettingsWhichSeveralLanguageServersMatchApplyToTheLanguageServerOfTheProjectOfTheirIdOnceItLoads() {
        var first = addUserDefined("Luau Language Server", "luau-lsp");
        addUserDefined("Luau Language Server (nightly)", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        List<Notification> notifications = listenToNotifications();
        assertNull(settings.getLanguageServerSettings(first.getId()));
        PlatformTestUtil.waitWithEventsDispatching("the settings which several language servers match must be told",
                () -> !notifications.isEmpty(), 10);
        var notification = notifications.get(0);

        // The language server which the project shares with their id loads, as once the project has opened (#2588)
        registerProjectServer(OTHER_IDE_ID, "Luau Language Server", "luau-lsp");

        assertTrue("the notification must expire, as they apply to the language server of their id",
                notification.isExpired());
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(OTHER_IDE_ID).getConfigurationContent());
        assertNull(settings.getLanguageServerSettings(first.getId()));
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertSize(1, notifications);
    }

    public void testTheSettingsWhichSeveralLanguageServersMatchAreToldAgainOnceTheLanguageServerOfTheProjectOfTheirIdIsRemoved() {
        var first = addUserDefined("Luau Language Server", "luau-lsp");
        addUserDefined("Luau Language Server (nightly)", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        List<Notification> notifications = listenToNotifications();
        assertNull(settings.getLanguageServerSettings(first.getId()));
        PlatformTestUtil.waitWithEventsDispatching("the settings which several language servers match must be told",
                () -> !notifications.isEmpty(), 10);
        var notification = notifications.get(0);
        var server = registerProjectServer(OTHER_IDE_ID, "Luau Language Server", "luau-lsp");
        assertTrue(notification.isExpired());

        // As once its folder is deleted, by a pull
        ProjectLanguageServers.getInstance(getProject()).unregister(server);

        assertNull("they match several language servers again", settings.getLanguageServerSettings(first.getId()));
        PlatformTestUtil.waitWithEventsDispatching("they must be told again", () -> notifications.size() > 1, 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertSize(2, notifications);
        var again = notifications.get(1);
        assertFalse(again.isExpired());
        assertEquals(notification.getContent(), again.getContent());
    }

    public void testALaterLoadTellsTheLanguageServerWhichTheChangedSettingsApplyTo() {
        var server = addUserDefined("My Luau", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        // As after a pull from version control
        settings.loadState(fromAnotherIde("luau-lsp", "Luau Language Server", "{\"a\": 2}"));

        PlatformTestUtil.waitWithEventsDispatching("the changed configuration must be told", () -> !events.isEmpty(),
                10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(List.of(server.getId()), events.stream()
                .map(LanguageServerSettingsListener.LanguageServerSettingsChangedEvent::languageServerId)
                .toList());
        assertEquals("{\"a\": 2}", settings.getLanguageServerSettings(server.getId()).getConfigurationContent());
    }

    public void testALaterLoadWhichChangesOnlyTheTemplateOfTheSettingsTellsTheLanguageServerTheyLeaveAndTheOneTheyGoTo() {
        var luau = addUserDefined("My Luau", "luau-lsp");
        var other = addUserDefined("My Other", "other-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        // As after a pull from version control which changed the language server which the settings are for, and not
        // their configuration
        settings.loadState(fromAnotherIde("other-lsp", "Other Language Server", "{\"a\": 1}"));

        PlatformTestUtil.waitWithEventsDispatching("both language servers must be told", () -> events.size() >= 2, 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(Set.of(luau.getId(), other.getId()), events.stream()
                .map(LanguageServerSettingsListener.LanguageServerSettingsChangedEvent::languageServerId)
                .collect(Collectors.toSet()));
        assertNull("the settings no longer apply to the language server which they were for",
                settings.getLanguageServerSettings(luau.getId()));
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(other.getId()).getConfigurationContent());
    }

    public void testAnotherLanguageServerOfTheTemplateTellsTheOneWhichTheSettingsOfAnotherIdeApplyToUntilItIsRemoved() {
        var luau = addUserDefined("My Luau", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        // Two match now, which the settings apply to neither of
        var second = addUserDefined("My other Luau", "luau-lsp");

        PlatformTestUtil.waitWithEventsDispatching("both language servers must be told", () -> events.size() >= 2, 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(Set.of(luau.getId(), second.getId()), languageServerIds(events));
        assertNull(settings.getLanguageServerSettings(luau.getId()));
        assertNull(settings.getLanguageServerSettings(second.getId()));

        // One again, which they apply to again
        events.clear();
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), second);

        PlatformTestUtil.waitWithEventsDispatching("the language server must be told", () -> !events.isEmpty(), 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(Set.of(luau.getId()), languageServerIds(events));
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(luau.getId()).getConfigurationContent());
    }

    public void testALanguageServerOfTheirTemplateTellsTheOneWhichTheSettingsOfAnotherIdeAppliedToByItsName() {
        // Without a template, the settings apply to it by its name
        var byName = addUserDefined("Luau Language Server", null);
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(byName.getId()).getConfigurationContent());
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        // One of their template, which they apply to instead
        var ofTemplate = addUserDefined("My Luau", "luau-lsp");

        PlatformTestUtil.waitWithEventsDispatching("both language servers must be told", () -> events.size() >= 2, 10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(Set.of(byName.getId(), ofTemplate.getId()), languageServerIds(events));
        assertNull(settings.getLanguageServerSettings(byName.getId()));
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(ofTemplate.getId()).getConfigurationContent());
    }

    public void testRemovingTheChosenLanguageServerTellsTheOneWhichTheSettingsOfAnotherIdeApplyToThen() {
        var chosen = addUserDefined("Luau Language Server", null);
        var other = addUserDefined("Luau Language Server", null);
        var settings = loadedFromAnotherIde(null, "Luau Language Server");
        initialize(settings);
        // The user chose one of the two which have their name, and renamed it since, which they still apply to
        settings.choose(OTHER_IDE_ID, chosen);
        chosen.setName("My Luau");
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(chosen.getId()).getConfigurationContent());
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        // The other one of their name, which they apply to then
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), chosen);

        PlatformTestUtil.waitWithEventsDispatching("the other language server must be told", () -> !events.isEmpty(),
                10);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(Set.of(other.getId()), languageServerIds(events));
        assertEquals("{\"a\": 1}", settings.getLanguageServerSettings(other.getId()).getConfigurationContent());
    }

    public void testALanguageServerOfAnotherTemplateTellsNone() {
        addUserDefined("My Luau", "luau-lsp");
        var settings = loadedFromAnotherIde("luau-lsp", "Luau Language Server");
        initialize(settings);
        List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events = listen(settings);

        addUserDefined("My Other", "other-lsp");

        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEmpty(events);
    }

    /**
     * Initializes the given settings as IntelliJ does once it loaded them, until the test ends.
     */
    private void initialize(@NotNull ProjectLanguageServerSettings settings) {
        settings.initializeComponent();
        Disposer.register(getTestRootDisposable(), settings);
    }

    private static @NotNull Set<String> languageServerIds(
            @NotNull List<LanguageServerSettingsListener.LanguageServerSettingsChangedEvent> events) {
        return events.stream()
                .map(LanguageServerSettingsListener.LanguageServerSettingsChangedEvent::languageServerId)
                .collect(Collectors.toSet());
    }

    /**
     * Adds a user-defined language server, created from the template of the given id, or from none, until the test
     * ends.
     */
    private @NotNull UserDefinedLanguageServerDefinition addUserDefined(@NotNull String name,
                                                                        @Nullable String templateId) {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), templateId, name,
                null, null, "luau-lsp lsp", null, Map.of(), false, null, false, null, null, null, null, null, null);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), definition, List.of());
        Disposer.register(getTestRootDisposable(), () -> registry.removeServerDefinition(getProject(), definition));
        return definition;
    }

    /**
     * Registers a language server which the project shares in {@code .lsp4ij}, of the given id, name and template, until
     * the test ends.
     */
    private @NotNull ProjectUserDefinedLanguageServerDefinition registerProjectServer(@NotNull String serverId,
                                                                                     @NotNull String name,
                                                                                     @NotNull String templateId) {
        var servers = ProjectLanguageServers.getInstance(getProject());
        var model = new ProjectLanguageServerModel(serverId, name, templateId, null, "luau-lsp lsp", null,
                UserDefinedTransport.STDIO, List.of(), List.of(), List.of(), List.of(), true, null, null, null, null,
                "{}", null, null, null, null, null);
        // Read from no folder, which the test doesn't write
        var server = servers.register(model, Path.of(FileUtil.getTempDirectory(), ".lsp4ij", "lsp", "luau"),
                FolderRevision.MISSING);
        assertNotNull(server);
        Disposer.register(getTestRootDisposable(), () -> servers.unregister(server));
        return server;
    }

    /**
     * Returns the settings of the project, as another IDE stored them for a user-defined language server of the given
     * template and name, whose id is none of this IDE.
     */
    private @NotNull ProjectLanguageServerSettings loadedFromAnotherIde(@Nullable String templateId,
                                                                        @NotNull String name) {
        var settings = new ProjectLanguageServerSettings(getProject());
        settings.loadState(fromAnotherIde(templateId, name, "{\"a\": 1}"));
        return settings;
    }

    /**
     * Returns the update of the trace alone, as the console sets it.
     */
    private static @NotNull LanguageServerSettings.LanguageServerDefinitionSettings trace(@NotNull ServerTrace trace) {
        return new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(trace);
    }

    private static @NotNull LanguageServerSettings.MyState fromAnotherIde(@Nullable String templateId,
                                                                          @NotNull String name,
                                                                          @NotNull String configuration) {
        var state = state(Map.of(OTHER_IDE_ID, configuration));
        var stored = state.myState.get(OTHER_IDE_ID);
        stored.setServerTemplateId(templateId);
        stored.setServerName(name);
        return state;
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
        settings.setServerTemplateId("luau-lsp");
        settings.setServerName("Luau Language Server");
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
        assertEquals(expected.getServerTemplateId(), actual.getServerTemplateId());
        assertEquals(expected.getServerName(), actual.getServerName());
    }

    private static @NotNull JsonElement json(@NotNull String content) {
        return JsonParser.parseString(content);
    }
}
