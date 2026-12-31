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
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.AnAction;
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
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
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
import org.eclipse.lsp4j.DidChangeConfigurationParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JLabel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A user-defined language server gets the settings which the {@code .vscode/settings.json} of its trusted project has
 * for it, and gets them again once the file changes, unless the user turned the file off for the project (#2920): in a
 * project on disk, which each test opens.
 */
public class VSCodeSettingsTest extends LSPCodeInsightFixtureTestCase {

    private static final String CONFIGURATION = "{\"server\": {\"mode\": \"debug\", \"level\": 1}}";
    private static final String FILE = """
            {
              // Of the server
              "server.mode": "file",
              "other.key": 1,
            }""";
    private static final String WITH_FILE = "{\"server\": {\"mode\": \"file\", \"level\": 1}}";

    private final MockLanguageServer server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();
    private UserDefinedLanguageServerDefinition definition;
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
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test <server>", null,
                null, "test-server", "", Map.of(), false, CONFIGURATION, true, null, null, null, "", "", null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(server);
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(
                        List.of("*.vscodesettings"), null)));
        projectLifetime = Disposer.newDisposable();
        base = FileUtil.createTempDirectory("vscodeSettings", null, true).toPath();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            server.waitBeforeTearDown();
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
            LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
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
    }

    public void testABrokenFileKeepsTheLastSettings() throws Exception {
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
            settings().projectTrusted();
            assertSent("another folder is trusted", wrapper, 1);
            assertEquals(List.of(), notifications);
            sent = changes().size();
        }
        // As the listener of the trust, which the IDE tells
        settings().projectTrusted();
        awaitChange(sent);
        assertSent("it is trusted", wrapper, sent, WITH_FILE);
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
                FileEditorManager.getInstance(project).getOpenFiles()).contains(findFile()), IN_MEMORY_TIMEOUT_SECONDS);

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
                    IN_MEMORY_TIMEOUT_SECONDS);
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
        var wrapper = awaitLanguageServers(psiFile).stream()
                .map(LanguageServerItem::getServerWrapper)
                .filter(candidate -> candidate.getServerDefinition() == definition)
                .findFirst()
                .orElseThrow(() -> new AssertionError("the test server must start"));
        awaitChange(0);
        return wrapper;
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
        VfsUtil.markDirtyAndRefresh(false, true, true, folder);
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
                IN_MEMORY_TIMEOUT_SECONDS);
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        ProjectServerTestSupport.dispatchTheEventsQueuedSoFar();
    }

    private void setProjectConfiguration(@NotNull String content) {
        setProjectConfiguration(definition, content);
    }

    private void setProjectConfiguration(@NotNull LanguageServerDefinition server, @NotNull String content) {
        var settings = new LanguageServerSettings.LanguageServerDefinitionSettings();
        settings.setConfigurationContent(content);
        ProjectLanguageServerSettings.getInstance(project).updateSettings(server.getId(), settings, false);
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
        return server.getWorkspaceService().getConfigurationChanges();
    }

    private void awaitChange(int sent) {
        PlatformTestUtil.waitWithEventsDispatching("the configuration must be sent", () -> changes().size() > sent,
                IN_MEMORY_TIMEOUT_SECONDS);
    }

    /**
     * Asserts that the language server was sent the given configurations since it had received the given number of
     * them: a marker which is sent now arrives after them.
     */
    private void assertSent(@NotNull String message, @NotNull LanguageServerWrapper wrapper, int since,
                            @NotNull String... expected) {
        var marker = new JsonObject();
        marker.addProperty("marker", UUID.randomUUID().toString());
        wrapper.sendNotification(languageServer -> {
            languageServer.getWorkspaceService().didChangeConfiguration(new DidChangeConfigurationParams(marker));
            return languageServer;
        });
        PlatformTestUtil.waitWithEventsDispatching("the language server must receive the later notification",
                () -> changes().stream().anyMatch(change -> marker.equals(change.getSettings())),
                IN_MEMORY_TIMEOUT_SECONDS);
        List<Object> received = List.copyOf(changes()).stream()
                .skip(since)
                .map(DidChangeConfigurationParams::getSettings)
                .filter(settings -> !(settings instanceof JsonObject object && object.has("marker")))
                .toList();
        assertEquals(message, List.of(expected).stream().map(VSCodeSettingsTest::json).toList(), received);
    }

    private static @NotNull JsonElement json(@NotNull String content) {
        return JsonParser.parseString(content);
    }
}
