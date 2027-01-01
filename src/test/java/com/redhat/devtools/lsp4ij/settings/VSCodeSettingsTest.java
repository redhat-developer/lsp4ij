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
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.ide.trustedProjects.TrustedProjectsListener;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.project.ProjectServerTestSupport;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.Use;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings.UseState;
import com.redhat.devtools.lsp4ij.settings.ui.VSCodeSettingsHint;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.ConfigurationItem;
import org.eclipse.lsp4j.ConfigurationParams;
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JLabel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A user-defined language server gets the settings which the {@code .vscode/settings.json} of its trusted project has
 * for it, and gets them again once the file changes, unless the user turned the file off for the project (#2920): in a
 * project on disk, which each test opens.
 */
public class VSCodeSettingsTest extends LSPCodeInsightFixtureTestCase {

    // As a refresh of the disk can take on a busy machine
    private static final int TIMEOUT_SECONDS = 30;
    private static final String CONFIGURATION = "{\"server\": {\"mode\": \"debug\", \"level\": 1}}";
    private static final String FILE = """
            {
              // Of the server
              "server.mode": "file",
              "other.key": 1,
            }""";
    private static final String WITH_FILE = "{\"server\": {\"mode\": \"file\", \"level\": 1}}";

    private final MockLanguageServer server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
    private final MockLanguageServer otherServer =
            new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private UserDefinedLanguageServerDefinition definition;
    // Of the language servers of the test, in all projects
    private final List<UserDefinedLanguageServerDefinition> definitions = new ArrayList<>();
    // Whether each folder has its own instance of the language server: the one of the folder "b" is the other server
    private volatile boolean perFolder;
    // Runs once, while the event dispatch thread looks up the settings of the file which a language server gets
    private volatile @Nullable Runnable duringLookup;
    // Whether the notification fails
    private volatile boolean fails;
    private Disposable projectLifetime;
    private Path base;
    private Project project;

    public VSCodeSettingsTest() {
        // The language server of the fixture serves none of the files of the tests
        super("*.unused");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = addServer(server, CONFIGURATION);
        projectLifetime = Disposer.newDisposable();
        base = FileUtil.createTempDirectory("vscodeSettings", null, true).toPath();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            server.waitBeforeTearDown();
            otherServer.waitBeforeTearDown();
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
            definitions.forEach(added -> LanguageServersRegistry.getInstance()
                    .removeServerDefinition(myFixture.getProject(), added));
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            try {
                Disposer.dispose(projectLifetime);
            } finally {
                super.tearDown();
            }
        }
    }

    private @NotNull UserDefinedLanguageServerDefinition addServer(@NotNull MockLanguageServer mock,
                                                                   @NotNull String configuration) {
        var added = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test <server>", null,
                null, "test-server", "", Map.of(), false, configuration, true, null, null, null, "", "", null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(mock);
            }

            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project,
                                                                              @NotNull WorkspaceFolder instanceRoot) {
                return new MockConnectionProvider("b".equals(instanceRoot.getName()) ? otherServer : mock);
            }

            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                var features = super.createClientFeatures();
                return perFolder ? features.setWorkspaceFolderFeature(new LSPWorkspaceFolderFeature() {
                    @Override
                    protected @NotNull WorkspaceFolderStrategy createStrategy() {
                        return new PerFolderStrategy();
                    }
                }) : features;
            }

            @Override
            public @NotNull String getId() {
                var run = duringLookup;
                if (run != null && ApplicationManager.getApplication().isDispatchThread()) {
                    duringLookup = null;
                    run.run();
                }
                return super.getId();
            }

            @Override
            public @NotNull String getDisplayName() {
                if (fails && StackWalker.getInstance().walk(frames -> frames
                        .anyMatch(frame -> frame.getClassName().equals(VSCodeSettings.class.getName())))) {
                    throw new IllegalStateException("The notification fails");
                }
                return super.getDisplayName();
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), added,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                        List.of("*.vscodesettings"), null)));
        definitions.add(added);
        return added;
    }

    public void testAChangeOfTheFileIsSentToTheServerWhoseConfigurationItChanges() throws Exception {
        writeFile(FILE);
        open();
        var wrapper = start();
        assertSent("the start", wrapper, 0, WITH_FILE);

        int sent = changes().size();
        writeInTheIde(FILE.replace("\"other.key\": 1", "\"other.key\": 2"));
        assertSent("a key of another section", wrapper, sent);

        sent = changes().size();
        writeInTheIde("{\"server\": {\"mode\": \"nested\", \"level\": 1}}");
        assertSent("a nested object", wrapper, sent, "{\"server\": {\"mode\": \"nested\", \"level\": 1}}");

        setProjectConfiguration("{\"server\": {\"mode\": \"project\"}}");
        sent = changes().size();
        writeInTheIde("{\"server.mode\": \"replaced\"}");
        assertSent("a setting which the configuration of the project replaces", wrapper, sent);
        writeInTheIde("{\"server.mode\": \"replaced\", \"server.level\": 5}");
        assertSent("the configuration of the project wins", wrapper, sent,
                "{\"server\": {\"mode\": \"project\", \"level\": 5}}");

        setProjectConfiguration("");
        sent = changes().size();
        WriteAction.runAndWait(() -> Objects.requireNonNull(findFile()).getParent().delete(this));
        awaitReads();
        assertSent("the folder is deleted", wrapper, sent, CONFIGURATION);
    }

    public void testAFileCreatedLaterOutsideOfTheIdeIsSent() throws Exception {
        open();
        var wrapper = start();
        assertSent("no file", wrapper, 0, CONFIGURATION);

        int sent = changes().size();
        writeFile(FILE);
        refreshBase();
        awaitChange(sent);
        assertSent("the folder is created", wrapper, sent, WITH_FILE);

        sent = changes().size();
        writeFile("{\"server.mode\": \"changed outside\"}");
        refreshBase();
        awaitChange(sent);
        assertSent("the file is changed", wrapper, sent, "{\"server\": {\"mode\": \"changed outside\", \"level\": 1}}");

        sent = changes().size();
        Files.delete(file());
        refreshBase();
        awaitChange(sent);
        assertSent("the file is deleted", wrapper, sent, CONFIGURATION);
    }

    public void testAFileCreatedLaterInAFolderWithoutItIsSent() throws Exception {
        Files.createDirectories(file().getParent());
        open();
        var wrapper = start();
        assertSent("no file", wrapper, 0, CONFIGURATION);

        int sent = changes().size();
        writeFile(FILE);
        refreshBase();
        awaitChange(sent);
        assertSent("the file is created", wrapper, sent, WITH_FILE);
    }

    public void testABrokenFileGivesWhatCanBeRead() throws Exception {
        writeFile("{\"server.mode\": \"file\", \"server.level\": ");
        open();
        var wrapper = start();
        awaitReads();
        PlatformTestUtil.waitWithEventsDispatching("a file which is broken from the start gives what can be read",
                () -> json(WITH_FILE).equals(changes().get(changes().size() - 1).getSettings()), TIMEOUT_SECONDS);

        int sent = changes().size();
        writeInTheIde("{\"server.mode\": \"changed\", <<<<<<<");
        assertSent("it is changed", wrapper, sent, "{\"server\": {\"mode\": \"changed\", \"level\": 1}}");

        sent = changes().size();
        writeInTheIde("{\"server.mode\": \"unfinished\", \"server.level\": tru}");
        assertSent("an unfinished word is no text", wrapper, sent,
                "{\"server\": {\"mode\": \"unfinished\", \"level\": 1}}");

        sent = changes().size();
        writeInTheIde("<<<<<<<");
        assertSent("nothing of it is an object", wrapper, sent);
    }

    public void testABrokenFileOfWhichNothingCanBeReadKeepsTheLastSettings() throws Exception {
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), VSCodeSettingsRecovery.class,
                (project, content) -> null, getTestRootDisposable());
        writeFile("{\"server.mode\": ");
        open();
        var wrapper = start();
        assertSent("a file which is broken from the start gives none", wrapper, 0, CONFIGURATION);

        int sent = changes().size();
        writeInTheIde(FILE);
        assertSent("it is repaired", wrapper, sent, WITH_FILE);

        sent = changes().size();
        writeInTheIde("{\"server.mode\": \"file\", <<<<<<<");
        assertSent("it is broken again", wrapper, sent);
        assertEquals(Use.USED, settings().getUse(definition));
        assertEquals(json("{\"server.mode\": \"file\"}"), settings().getSettingsToSend(definition));
    }

    public void testAnUntrustedProjectGetsTheSettingsOnceItIsTrusted() throws Exception {
        writeFile(FILE);
        open();
        LanguageServerWrapper wrapper;
        int sent;
        try (var ignored = ProjectServerTestSupport.distrust(project)) {
            wrapper = start();
            assertSent("the project isn't trusted", wrapper, 0, CONFIGURATION);
            assertEquals(Use.NONE, settings().getUse(definition));
            tellTheTrust();
            assertSent("another folder is trusted", wrapper, 1);
            assertEquals(List.of(), notifications);
            sent = changes().size();
        }
        tellTheTrust();
        awaitChange(sent);
        assertSent("it is trusted", wrapper, sent, WITH_FILE);
    }

    public void testAProjectTrustedWithoutAnEventGetsTheSettings() throws Exception {
        writeFile(FILE);
        open();
        LanguageServerWrapper wrapper;
        int sent;
        try (var ignored = ProjectServerTestSupport.distrust(project)) {
            wrapper = start();
            sent = changes().size();
        }
        // As a folder which is added to the trusted locations, which names no project: once the settings page opens
        settings().getUse(definition);
        awaitChange(sent);
        assertSent("it is trusted", wrapper, sent, WITH_FILE);
        assertEquals(Use.USED, settings().getUse(definition));
    }

    public void testARequestOfOneSectionDoesNotCountAsTheConfiguration() throws Exception {
        writeFile(FILE);
        open();
        LanguageServerWrapper wrapper;
        int sent;
        try (var ignored = ProjectServerTestSupport.distrust(project)) {
            wrapper = start();
            sent = changes().size();
        }
        // The request finds that the project is trusted, and is answered before the event dispatch thread, which waits
        // here, compares the settings with those which the language server has
        var section = new ConfigurationItem();
        section.setSection("server.level");
        var client = wrapper.getLanguageClient();
        assertNotNull(client);
        assertEquals(List.of(json("1")), client.configuration(new ConfigurationParams(List.of(section)))
                .get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
        awaitChange(sent);
        assertSent("the request had one section only", wrapper, sent, WITH_FILE);
    }

    public void testAChangeWhileTheProjectIsNotTrustedIsReadOnceItIs() throws Exception {
        writeFile(FILE);
        open();
        var wrapper = start();
        awaitReads();
        int sent = changes().size();
        try (var ignored = ProjectServerTestSupport.distrust(project)) {
            assertEquals(Use.NONE, settings().getUse(definition));
            writeFile("{\"server.mode\": \"while untrusted\"}");
        }
        tellTheTrust();
        awaitChange(sent);
        assertSent("it is trusted again", wrapper, sent, "{\"server\": {\"mode\": \"while untrusted\", \"level\": 1}}");
    }

    public void testANewSectionOfTheSchemaOrOfTheConfigurationIsSent() throws Exception {
        writeFile("{\"tool.x\": 1, \"other.y\": 2}");
        open();
        var wrapper = start();
        assertSent("neither has a section of the file", wrapper, 0, CONFIGURATION);

        int sent = changes().size();
        setSchema("{\"properties\": {\"none\": {}}}");
        assertSent("a section which the file doesn't have", wrapper, sent);
        setSchema("{\"properties\": {\"tool.x\": {}}}");
        assertSent("a section of the JSON Schema alone", wrapper, sent,
                "{\"server\": {\"mode\": \"debug\", \"level\": 1}, \"tool\": {\"x\": 1}}");
        assertEquals(Use.USED, settings().getUse(definition));

        sent = changes().size();
        setSchema("");
        assertSent("the section is gone", wrapper, sent, CONFIGURATION);

        sent = changes().size();
        setProjectConfiguration(definition, "{\"other\": {}}", true);
        assertSent("a section of the configuration of the project", wrapper, sent,
                "{\"server\": {\"mode\": \"debug\", \"level\": 1}, \"other\": {\"y\": 2}}");
    }

    public void testSettingsWhichTheClientConfigurationDeclaresAreSent() throws Exception {
        writeFile("{\"server.mode\": \"file\", \"lint.run\": \"onSave\", \"tool\": {\"a.b\": 1, \"x\": 2}}");
        open();
        var wrapper = start();
        assertSent("without a declaration", wrapper, 0, WITH_FILE);

        int sent = changes().size();
        setClientConfiguration("""
                {"vsCodeSettings": {"sections": ["tool"], "names": {"lint.run": "server.mode"}}}""");
        assertSent("the declared settings alone", wrapper, sent,
                "{\"server\": {\"mode\": \"onSave\", \"level\": 1}, \"tool\": {\"a.b\": 1, \"x\": 2}}");

        sent = changes().size();
        setClientConfiguration("{\"caseSensitive\": true}");
        assertSent("the sections of the configuration again", wrapper, sent, WITH_FILE);

        sent = changes().size();
        setClientConfiguration("{\"caseSensitive\": false}");
        assertSent("a change of something else", wrapper, sent);
    }

    public void testANewSectionOfTheSchemaIsSentToEachInstance() throws Exception {
        perFolder = true;
        writeFile("{\"tool.x\": 1}");
        open();
        var a = startInstance("a", server);
        var b = startInstance("b", otherServer);
        assertNotSame(a, b);
        int sentToA = changes().size();
        int sentToB = changesOf(otherServer).size();

        setSchema("{\"properties\": {\"tool.x\": {}}}");

        String expected = "{\"server\": {\"mode\": \"debug\", \"level\": 1}, \"tool\": {\"x\": 1}}";
        assertSent("the instance of a", a, server, sentToA, expected);
        assertSent("the instance of b", b, otherServer, sentToB, expected);
    }

    public void testAnInstanceStartedWhileTheProjectWasNotTrustedGetsTheSettingsAfterAnotherOne() throws Exception {
        perFolder = true;
        writeFile(FILE);
        open();
        LanguageServerWrapper a;
        try (var ignored = ProjectServerTestSupport.distrust(project)) {
            a = startInstance("a", server);
            assertSent("the project isn't trusted", a, server, 0, CONFIGURATION);
        }
        int sentToA = changes().size();

        // Its start finds that the project is trusted, and it gets the settings before the event dispatch thread, which
        // waits for the start, compares those of the instances
        startInstance("b", otherServer);
        assertEquals(json(WITH_FILE), changesOf(otherServer).get(0).getSettings());

        awaitChange(sentToA);
        assertSent("the instance of a", a, server, sentToA, WITH_FILE);
    }

    public void testAFileTurnedOffWhileAServerStartsIsSentOnceItIsOnAgain() throws Exception {
        writeFile(FILE);
        open();
        var wrapper = start();
        var client = wrapper.getLanguageClient();
        assertNotNull(client);
        // As at its start
        settings().forget(client);
        duringLookup = () -> settings().setUsed(false);
        settings().beforeConfigurationSent(client);
        assertNull("the file must be turned off during the lookup", duringLookup);

        int sent = changes().size();
        settings().setUsed(true);
        assertSent("the language server doesn't have the settings", wrapper, sent, WITH_FILE);
    }

    public void testAStoppedInstanceIsForgotten() throws Exception {
        writeFile(FILE);
        open();
        var wrapper = start();
        var client = wrapper.getLanguageClient();
        assertNotNull(client);
        assertFalse(settings().isOutdated(client));

        wrapper.stop();

        PlatformTestUtil.waitWithEventsDispatching("the client must be forgotten",
                () -> settings().isOutdated(client), TIMEOUT_SECONDS);
    }

    public void testOnlyTheServerOfTheSectionIsTold() throws Exception {
        writeFile("{\"server.mode\": \"file\", \"tool.x\": 1}");
        var other = addServer(otherServer, "{\"tool\": {}}");
        open();
        var wrapper = start();
        var otherWrapper = getWrapper(other);
        PlatformTestUtil.waitWithEventsDispatching("the other language server must get its configuration",
                () -> !changesOf(otherServer).isEmpty(), TIMEOUT_SECONDS);
        assertSent("its own section", otherWrapper, otherServer, 0, "{\"tool\": {\"x\": 1}}");
        int sent = changes().size();
        int otherSent = changesOf(otherServer).size();

        writeInTheIde("{\"server.mode\": \"file\", \"tool.x\": 2}");

        assertSent("the other one", otherWrapper, otherServer, otherSent, "{\"tool\": {\"x\": 2}}");
        assertSent("this one", wrapper, sent);
    }

    public void testWithExpandOffTheFormOfTheConfigurationIsSent() throws Exception {
        var global = Objects.requireNonNull(
                GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(definition.getId()));
        global.setExpandConfiguration(false);
        global.setConfigurationContent("{\"server.mode\": \"debug\"}");
        writeFile("{\"server\": {\"mode\": \"file\", \"level\": 2}}");
        open();
        assertSent("the start", start(), 0, "{\"server.mode\": \"file\", \"server.level\": 2}");
    }

    public void testARenameOfTheFileIsSent() throws Exception {
        writeFile(FILE);
        open();
        var wrapper = start();
        awaitReads();
        int sent = changes().size();
        VirtualFile file = Objects.requireNonNull(findFile());

        WriteAction.runAndWait(() -> file.rename(this, "settings.bak"));
        awaitReads();
        assertSent("renamed away", wrapper, sent, CONFIGURATION);

        sent = changes().size();
        WriteAction.runAndWait(() -> file.rename(this, "settings.json"));
        awaitReads();
        assertSent("renamed back", wrapper, sent, WITH_FILE);
    }

    public void testSettingsWhichTheConfigurationOfTheProjectReplacesAreNotTold() throws Exception {
        writeFile(FILE);
        open();
        setProjectConfiguration("{\"server\": {\"mode\": \"project\"}}");
        assertSent("the project wins", start(), 0, "{\"server\": {\"mode\": \"project\", \"level\": 1}}");
        assertEquals(Use.NONE, settings().getUse(definition));
        assertEquals(List.of(), notifications);
    }

    public void testAFailureLeavesTheServerItsConfiguration() throws Exception {
        writeFile(FILE);
        open();
        fails = true;
        assertSent("without the file", start(), 0, CONFIGURATION);
    }

    public void testTheUserIsToldOnceAndTurnsTheFileOff() throws Exception {
        writeFile("{\"other.key\": 1}");
        open();
        var wrapper = start();
        assertEquals("a file without a setting for the server isn't told", List.of(), notifications);

        int sent = changes().size();
        writeInTheIde(FILE);
        assertSent("the file has one", wrapper, sent, WITH_FILE);
        writeInTheIde("{\"server.mode\": \"again\"}");
        awaitReads();
        assertEquals("told once", 1, notifications.size());
        var notification = notifications.get(0);
        assertEquals(LanguageServerBundle.message("language.server.vscode.settings.notification",
                "Test &lt;server&gt;"), notification.getContent());

        fire(notification, "language.server.vscode.settings.notification.open");
        PlatformTestUtil.waitWithEventsDispatching("the file must open", () -> List.of(
                FileEditorManager.getInstance(project).getOpenFiles()).contains(findFile()), TIMEOUT_SECONDS);

        sent = changes().size();
        fire(notification, "language.server.vscode.settings.notification.turn.off");
        assertTrue(notification.isExpired());
        assertSent("it is turned off", wrapper, sent, CONFIGURATION);
        assertEquals(Use.TURNED_OFF, settings().getUse(definition));

        sent = changes().size();
        writeInTheIde("{\"server.mode\": \"while off\"}");
        assertSent("a change while it is turned off", wrapper, sent);

        settings().setUsed(true);
        assertSent("it is used again", wrapper, sent, "{\"server\": {\"mode\": \"while off\", \"level\": 1}}");
        assertEquals("not told again", 1, notifications.size());

        settings().setUsed(false);
        var reopened = new VSCodeSettings(project);
        try {
            reopened.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(settings().getState()),
                    UseState.class));
            assertTrue(reopened.getState().turnedOff);
            assertTrue(reopened.getState().notified);
        } finally {
            Disposer.dispose(reopened);
        }
    }

    public void testAFileTurnedOffBeforeItIsReadIsReadOnceItIsUsedAgain() throws Exception {
        writeFile(FILE);
        open();
        var state = new UseState();
        state.turnedOff = true;
        settings().loadState(XmlSerializer.deserialize(XmlSerializer.serialize(state), UseState.class));
        var wrapper = start();
        assertSent("turned off", wrapper, 0, CONFIGURATION);

        int sent = changes().size();
        settings().setUsed(true);
        awaitChange(sent);
        assertSent("used again", wrapper, sent, WITH_FILE);
    }

    public void testTheHintOfTheConfigurationTab() throws Exception {
        writeFile("{\"other.key\": 1}");
        open();
        var view = new LanguageServerView(definition, null, false, project);
        try {
            view.reset();
            var hint = UIUtil.findComponentOfType(view.getComponent(), VSCodeSettingsHint.class);
            assertNotNull(hint);
            var link = Objects.requireNonNull(UIUtil.findComponentOfType(hint, ActionLink.class));
            var label = Objects.requireNonNull(UIUtil.findComponentOfType(hint, JLabel.class));
            var told = new AtomicInteger();
            settings().addChangeListener(told::incrementAndGet, projectLifetime);
            PlatformTestUtil.waitWithEventsDispatching("the file must be read",
                    () -> settings().getSettingsToSend(definition) == null && told.get() > 0,
                    TIMEOUT_SECONDS);
            assertFalse("the file has no setting for the server", hint.isVisible());

            writeInTheIde(FILE);
            assertTrue("the file has one now", hint.isVisible());
            assertEquals(LanguageServerBundle.message("language.server.vscode.settings.hint.used"), label.getText());

            link.doClick();
            assertTrue(hint.isVisible());
            assertEquals(LanguageServerBundle.message("language.server.vscode.settings.hint.turned.off"),
                    label.getText());
            assertNull(settings().getSettingsToSend(definition));
            assertFalse("the click needs no Apply", view.isModified());

            link.doClick();
            assertEquals(LanguageServerBundle.message("language.server.vscode.settings.hint.used"), label.getText());
            assertNotNull(settings().getSettingsToSend(definition));

            writeInTheIde("{}");
            assertFalse("the file has none again", hint.isVisible());
        } finally {
            Disposer.dispose(view);
        }
    }

    public void testTheConfigurationOfASharedServerWinsOverTheFile() throws Exception {
        String id = UUID.randomUUID().toString();
        Path folder = Files.createDirectories(base.resolve(".lsp4ij").resolve("lsp").resolve("shared"));
        Files.writeString(folder.resolve("template.json"), """
                {
                  "id": "%s",
                  "name": "Shared",
                  "programArgs": {"default": "server"},
                  "fileTypeMappings": [{"fileType": {"patterns": ["*.sharedsettings"]}, "languageId": "shared"}]
                }""".formatted(id));
        Files.writeString(folder.resolve("settings.json"), "{\"server\": {\"mode\": \"folder\", \"level\": 1}}");
        writeFile("{\"server.mode\": \"file\", \"server.level\": 2, \"server.log\": true}");
        open();
        ProjectServerTestSupport.waitForTheLoadOfItsFolder(project);
        LanguageServerDefinition shared = LanguageServersRegistry.getInstance().getServerDefinition(project, id);
        assertNotNull(shared);
        setProjectConfiguration(shared, "{\"server\": {\"level\": 3}}");

        assertEquals(json("{\"server\": {\"mode\": \"folder\", \"level\": 3, \"log\": true}}"),
                LanguageServerConfigurations.merge(shared, project, settings().getSettingsToSend(shared)));
    }

    public void testTheServerOfAPluginGetsNothingOfTheFile() throws Exception {
        writeFile(FILE);
        open();
        var plugin = LanguageServersRegistry.getInstance().getServerDefinitions(project).stream()
                .filter(candidate -> !(candidate instanceof UserDefinedLanguageServerDefinition))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the fixture registers the language server of a plugin"));
        setProjectConfiguration(plugin, "{\"server\": {\"mode\": \"project\"}}");

        assertNotNull(settings().getSettingsToSend(definition));
        assertNull(settings().getSettingsToSend(plugin));
        assertEquals(Use.NONE, settings().getUse(plugin));
    }

    private void tellTheTrust() {
        ApplicationManager.getApplication().getMessageBus().syncPublisher(TrustedProjectsListener.TOPIC)
                .onProjectTrusted(project);
    }

    private void open() {
        project = PlatformTestUtil.loadAndOpenProject(base, projectLifetime);
        project.getMessageBus().connect(projectLifetime).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID.equals(notification.getGroupId())) {
                    notifications.add(notification);
                }
            }
        });
    }

    private @NotNull LanguageServerWrapper start() throws IOException {
        VirtualFile file = myFixture.getTempDirFixture().createFile("main.vscodesettings", "");
        FileEditorManager.getInstance(project).openFile(file, true);
        var psiFile = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(file));
        assertNotNull(psiFile);
        awaitLanguageServers(psiFile);
        awaitChange(0);
        return getWrapper(definition);
    }

    private @NotNull LanguageServerWrapper startInstance(@NotNull String folder, @NotNull MockLanguageServer mock)
            throws IOException {
        VirtualFile file = myFixture.getTempDirFixture().createFile(folder + "/main.vscodesettings", "");
        FileEditorManager.getInstance(project).openFile(file, true);
        var psiFile = ReadAction.compute(() -> PsiManager.getInstance(project).findFile(file));
        assertNotNull(psiFile);
        var servers = awaitLanguageServers(psiFile);
        assertSize(1, servers);
        PlatformTestUtil.waitWithEventsDispatching("the instance must get its configuration",
                () -> !changesOf(mock).isEmpty(), TIMEOUT_SECONDS);
        return servers.get(0).getServerWrapper();
    }

    private @NotNull LanguageServerWrapper getWrapper(@NotNull LanguageServerDefinition started) {
        return LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                .filter(candidate -> candidate.getServerDefinition() == started)
                .findFirst()
                .orElseThrow(() -> new AssertionError("the test server must start"));
    }

    private @NotNull VSCodeSettings settings() {
        return VSCodeSettings.getInstance(project);
    }

    private @NotNull Path file() {
        return base.resolve(".vscode").resolve("settings.json");
    }

    private @Nullable VirtualFile findFile() {
        return LocalFileSystem.getInstance().findFileByNioFile(file());
    }

    /**
     * Writes the file on disk, as another program does.
     */
    private void writeFile(@NotNull String content) throws IOException {
        Files.createDirectories(file().getParent());
        Files.writeString(file(), content);
    }

    private void refreshBase() {
        // Only the files which the IDE knows are compared with the disk: the first read has told it the folder
        awaitReads();
        VirtualFile folder = Objects.requireNonNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(base));
        // Without the load of the files which the IDE doesn't know yet
        VfsUtil.markDirtyAndRefresh(false, true, false, folder);
    }

    /**
     * Saves the file as the IDE does, and waits until LSP4IJ has read it again.
     */
    private void writeInTheIde(@NotNull String content) throws IOException {
        WriteAction.runAndWait(() -> {
            VirtualFile folder = VfsUtil.createDirectoryIfMissing(file().getParent().toString());
            VfsUtil.saveText(folder.findOrCreateChildData(this, "settings.json"), content);
        });
        awaitReads();
    }

    /**
     * Waits until the reads of the file which started so far have ended: a write or a refresh on this thread has
     * started its own, and the first read refreshes the file in the background, and reads it again.
     */
    private void awaitReads() {
        PlatformTestUtil.waitWithEventsDispatching("the IDE must know the file", () -> settings().isRefreshed(),
                TIMEOUT_SECONDS);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
    }

    private void setProjectConfiguration(@NotNull String content) {
        setProjectConfiguration(definition, content);
    }

    private void setProjectConfiguration(@NotNull LanguageServerDefinition server, @NotNull String content) {
        setProjectConfiguration(server, content, false);
    }

    private void setProjectConfiguration(@NotNull LanguageServerDefinition server, @NotNull String content,
                                         boolean notify) {
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setConfigurationContent(content);
        ProjectLanguageServerSettings.getInstance(project).updateSettings(server.getId(), settings, notify);
    }

    /**
     * Applies the JSON Schema alone, as the settings page and the update of a template do.
     */
    private void setSchema(@NotNull String schema) {
        var global = GlobalLanguageServerSettings.getInstance();
        var changed = Objects.requireNonNull(global.getLanguageServerSettings(definition.getId())).copy();
        changed.setConfigurationSchemaContent(schema);
        global.updateSettings(definition.getId(), changed, true);
    }

    private void setClientConfiguration(@NotNull String content) {
        LanguageServersRegistry.getInstance().updateServerDefinition(
                new LanguageServersRegistry.UpdateServerDefinitionRequest(myFixture.getProject(), definition,
                        definition.getDisplayName(), null, definition.getCommandLine(),
                        definition.getWorkingDir(), Map.of(), false,
                        List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                                List.of("*.vscodesettings"), null)),
                        content, null, null, definition.getTransport()), true);
    }

    private static void fire(@NotNull Notification notification, @NotNull String key) {
        AnAction action = notification.getActions().stream()
                .filter(candidate -> LanguageServerBundle.message(key)
                        .equals(candidate.getTemplatePresentation().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("the notification must have " + key));
        Notification.fire(notification, action, null);
    }

    private @NotNull List<DidChangeConfigurationParams> changes() {
        return changesOf(server);
    }

    private static @NotNull List<DidChangeConfigurationParams> changesOf(@NotNull MockLanguageServer mock) {
        return mock.getWorkspaceService().getConfigurationChanges();
    }

    private void awaitChange(int sent) {
        PlatformTestUtil.waitWithEventsDispatching("the configuration must be sent", () -> changes().size() > sent,
                TIMEOUT_SECONDS);
    }

    /**
     * Asserts that the language server was sent the given configurations since it had received the given number of
     * them: a marker which is sent now arrives after them.
     */
    private void assertSent(@NotNull String message, @NotNull LanguageServerWrapper wrapper, int since,
                            @NotNull String... expected) {
        assertSent(message, wrapper, server, since, expected);
    }

    private void assertSent(@NotNull String message, @NotNull LanguageServerWrapper wrapper,
                            @NotNull MockLanguageServer mock, int since, @NotNull String... expected) {
        var marker = new JsonObject();
        marker.addProperty("marker", UUID.randomUUID().toString());
        wrapper.sendNotification(languageServer -> {
            languageServer.getWorkspaceService().didChangeConfiguration(new DidChangeConfigurationParams(marker));
            return languageServer;
        });
        PlatformTestUtil.waitWithEventsDispatching("the language server must receive the later notification",
                () -> changesOf(mock).stream().anyMatch(change -> marker.equals(change.getSettings())),
                TIMEOUT_SECONDS);
        List<Object> received = List.copyOf(changesOf(mock)).stream()
                .skip(since)
                .map(DidChangeConfigurationParams::getSettings)
                .filter(settings -> !(settings instanceof JsonObject object && object.has("marker")))
                .toList();
        assertEquals(message, List.of(expected).stream().map(VSCodeSettingsTest::json).toList(), received);
    }

    private static @NotNull JsonElement json(@NotNull String content) {
        return JsonParser.parseString(content);
    }

    /**
     * Each folder is the root of its own instance of the language server.
     */
    private static final class PerFolderStrategy implements WorkspaceFolderStrategy {

        @Override
        public boolean hasServerInstances() {
            return true;
        }

        @Override
        public boolean sendAllFoldersOnInitialization() {
            return true;
        }

        @Override
        public @NotNull List<WorkspaceFolder> getWorkspaceFolders(@NotNull Project project,
                                                                  @NotNull FileUriSupport fileUriSupport) {
            return List.of();
        }

        @Override
        public @NotNull WorkspaceFolder getWorkspaceFolderForFile(@NotNull VirtualFile file,
                                                                  @NotNull Project project,
                                                                  @NotNull FileUriSupport fileUriSupport) {
            var folder = file.getParent();
            return new WorkspaceFolder(FileUriSupport.toString(folder, fileUriSupport), folder.getName());
        }
    }
}
