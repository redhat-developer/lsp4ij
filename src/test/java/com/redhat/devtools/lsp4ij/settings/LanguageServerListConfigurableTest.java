/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v. 2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.actionSystem.ex.ActionUtil;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDialog;
import com.intellij.openapi.fileChooser.FileChooserFactory;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDialog;
import com.intellij.openapi.fileChooser.impl.FileChooserFactoryImpl;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.ui.popup.Balloon;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileWrapper;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.tree.ui.DefaultTreeUI;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.CopyStartServerCommandAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ExportServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.InstallServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ReinstallServerAction;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.ServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.ShowMessageTask;
import com.redhat.devtools.lsp4ij.internal.NotificationLinks;
import com.redhat.devtools.lsp4ij.internal.RecordingBrowserLauncher;
import com.redhat.devtools.lsp4ij.launching.UserDefinedInputSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import com.redhat.devtools.lsp4ij.launching.ui.UICommandLineUpdater;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedInput;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JEditorPane;
import javax.swing.JPanel;
import javax.swing.JRootPane;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreeNode;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.datatransfer.DataFlavor;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.zip.ZipFile;

/**
 * Tests the setup actions on {@link LanguageServerListConfigurable}.
 */
public class LanguageServerListConfigurableTest extends BasePlatformTestCase {

    private static final String TEST_INSTALLER_TASK = "settingsConfigurableTestTask";
    private static final String TEST_INSTALLER_PCE_TASK = "settingsConfigurablePceTestTask";

    private static final String VALID_INSTALLER = validInstallerJson("Test Installer");

    private static @NotNull String validInstallerJson(@NotNull String installerName) {
        return """
                {
                  "name": "%s",
                  "check": {
                    "settingsConfigurableTestTask": {
                      "name": "check"
                    }
                  },
                  "run": {
                    "settingsConfigurableTestTask": {
                      "name": "run"
                    }
                  }
                }""".formatted(installerName);
    }

    private final List<LanguageServerDefinition> addedDefinitions = new ArrayList<>();
    private LanguageServerListConfigurable configurable;
    private List<AnAction> toolbarActions;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        configurable = new LanguageServerListConfigurable(getProject());
        configurable.createComponent();
        configurable.reset();
        ActionToolbar toolbar = UIUtil.uiTraverser(configurable.getMaster())
                .filter(ActionToolbar.class)
                .first();
        assertNotNull("Expected settings tree toolbar", toolbar);
        List<AnAction> collected = new ArrayList<>();
        collectActions(toolbar.getActionGroup(), collected);
        toolbarActions = List.copyOf(collected);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (configurable != null) {
                configurable.disposeUIResources();
            }
            for (LanguageServerDefinition definition : new ArrayList<>(addedDefinitions)) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
            }
            addedDefinitions.clear();
            ServerInstallerManager.getInstance().unregisterFactory(TEST_INSTALLER_TASK);
            ServerInstallerManager.getInstance().unregisterFactory(TEST_INSTALLER_PCE_TASK);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testToolbarAndPopupExposeSetupActionsWithExpectedUpdateThreads() {
        List<AnAction> popupActions = configurable.createActions(true);
        assertNotNull(popupActions);

        assertEquals(expectedActionTexts(), nonSeparatorTexts(toolbarActions));
        // The popup adds the actions which move and copy a language server between the IDE and the project (#2588)
        List<String> popupTexts = new ArrayList<>(expectedActionTexts());
        popupTexts.addAll(List.of(LanguageServerBundle.message("language.server.action.copy.to.project"),
                LanguageServerBundle.message("language.server.action.move.to.project"),
                LanguageServerBundle.message("language.server.action.move.to.ide")));
        assertEquals(popupTexts, nonSeparatorTexts(popupActions));

        // Actions that read myTree selection or configurable modified state in update() must run on EDT
        assertEquals(ActionUpdateThread.EDT,
                actionByText(toolbarActions, "action.lsp.console.explorer.delete.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.export.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "language.server.action.export.all").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "language.server.action.copy.command.text").getActionUpdateThread());

        // Distinct labels/descriptions for configured vs running copy command actions
        AnAction settingsCopy = actionByText(toolbarActions, "language.server.action.copy.command.text");
        AnAction consoleCopy = ActionManager.getInstance().getAction(CopyStartServerCommandAction.ACTION_ID);
        assertNotNull(consoleCopy);
        assertEquals("Copy Configured Start Command", settingsCopy.getTemplatePresentation().getText());
        assertEquals("Copy Start Command", consoleCopy.getTemplatePresentation().getText());
        assertFalse(consoleCopy.getTemplatePresentation().getText().equals(settingsCopy.getTemplatePresentation().getText()));
        assertFalse(consoleCopy.getTemplatePresentation().getDescription().equals(settingsCopy.getTemplatePresentation().getDescription()));

        // Actions that do not touch Swing components in update() stay on BGT
        assertEquals(ActionUpdateThread.BGT,
                actionByText(toolbarActions, "action.lsp.console.new.language.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.BGT, actionByText(toolbarActions, "language.server.action.import").getActionUpdateThread());
    }

    public void testARowIsMeasuredWithoutAnErrorOnceTheSettingsClosed() {
        // As the tree does when it loses the focus after the settings closed: it still has the row, whose node has no
        // page anymore (#2878)
        var user = addUserDefined("Closed", "closed-ls --stdio", null);
        Tree tree = configurable.getTree();
        // The UI of the trees in the IDE, which the look and feel of the tests may not have
        tree.setUI(new DefaultTreeUI());
        configurable.reset();
        selectDefinitions(user);
        TreePath path = tree.getSelectionPath();
        assertNotNull(path);
        // The tree forgets the size of the row, as Swing makes it do when the tree leaves its window
        ((DefaultTreeModel) tree.getModel()).nodeChanged((TreeNode) path.getLastPathComponent());

        configurable.disposeUIResources();
        configurable = null;

        var node = (MasterDetailsComponent.MyNode) path.getLastPathComponent();
        assertNull(node.getConfigurable());
        assertNull(node.getLocationString());
        // The renderer logs an exception rather than throwing it, and a logged error fails the test
        assertNotNull(tree.getPathBounds(path));
    }

    public void testExportSingleAndMultipleSelectedAndExportAllUsingActionSuppliers() throws Exception {
        String exportTitle = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.title");
        List<Notification> notifications = captureNotifications(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, exportTitle);
        var user1 = addUserDefined("Export User 1", "node server1.js --stdio", null);
        var user2 = addUserDefined("Export User 2", "node server2.js --stdio", null);
        var builtIn = addBuiltIn("Built-in Server", false);
        configurable.reset();

        ExportServerAction exportSelected = (ExportServerAction) actionByText(toolbarActions, "action.lsp.console.explorer.export.server.text");
        ExportServerAction exportAll = (ExportServerAction) actionByText(toolbarActions, "language.server.action.export.all");

        // Empty selection: Export Server disabled, Export All enabled
        clearSelection();
        assertFalse(update(exportSelected).isEnabled());
        assertTrue(update(exportAll).isEnabled());

        // Built-in only: Export Server disabled, Export All enabled, and actionPerformed is a no-op
        selectDefinitions(builtIn);
        assertFalse(update(exportSelected).isEnabled());
        assertTrue(update(exportAll).isEnabled());
        assertEquals(0, notifications.size());
        perform(exportSelected);
        assertEquals(0, notifications.size());
        assertExportActionZipEntries(exportSelected, 0, Set.of());

        // Single user-defined: Export Server enabled with singular text and exports via actionPerformed & supplier
        selectDefinitions(user1);
        Presentation singlePresentation = update(exportSelected);
        assertTrue(singlePresentation.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"),
                singlePresentation.getText());
        Path singleZipPath = Files.createTempFile("lsp4ij-single-action", ".zip");
        singleZipPath.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), singleZipPath.getParent().toAbsolutePath().toString());
        replaceFileChooserFactory(new FakeChooserConfig() {
            @Override
            VirtualFileWrapper save(@NotNull FileSaverDescriptor descriptor) {
                return new VirtualFileWrapper(singleZipPath.toFile());
            }
        });
        int countBeforeSingle = notifications.size();
        perform(exportSelected);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(countBeforeSingle + 1, notifications.size());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.single"),
                lastNotification(notifications).getContent());
        try (ZipFile zipFile = new ZipFile(singleZipPath.toFile())) {
            assertNotNull(zipFile.getEntry("Export User 1/template.json"));
        }

        // Multiple user-defined: same action instance dynamically switches to plural text and exports both
        selectDefinitions(user1, user2);
        Presentation multiPresentation = update(exportSelected);
        assertTrue(multiPresentation.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.text"),
                multiPresentation.getText());
        assertExportActionZipEntries(exportSelected, 2,
                Set.of("Export User 1/template.json", "Export User 2/template.json"));

        // Mixed selection (1 user-defined + 1 built-in): Export Server enabled, built-in excluded
        selectDefinitions(user1, builtIn);
        Presentation mixedPresentation = update(exportSelected);
        assertTrue(mixedPresentation.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"),
                mixedPresentation.getText());
        Set<String> mixedZipEntries = assertExportActionZipEntries(exportSelected, 1, Set.of("Export User 1/template.json"));
        assertFalse(mixedZipEntries.stream().anyMatch(name -> name.startsWith(builtIn.getDisplayName() + "/")));

        // Export All: exports all user-defined servers currently in registry without assuming exact count 2
        int expectedUserCount = (int) LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                .filter(UserDefinedLanguageServerDefinition.class::isInstance)
                .count();
        assertTrue(expectedUserCount >= 2);
        Set<String> allZipEntries = assertExportActionZipEntries(exportAll, expectedUserCount,
                Set.of("Export User 1/template.json", "Export User 2/template.json"));
        assertFalse(allZipEntries.stream().anyMatch(name -> name.startsWith(builtIn.getDisplayName() + "/")));
    }

    public void testTheSaveDialogOfAnExportStartsInTheFolderOfTheProjectWithTheDateOfTheExportInTheName() {
        // Rather than where the save dialog of the system was last, as in another project (#2764)
        var user = addUserDefined("Export Folder", "export-folder-ls --stdio", null);
        configurable.reset();
        selectDefinitions(user);
        ExportServerAction exportAll = (ExportServerAction) actionByText(toolbarActions, "language.server.action.export.all");
        List<VirtualFile> baseDirs = new CopyOnWriteArrayList<>();
        List<String> filenames = new CopyOnWriteArrayList<>();
        replaceFileChooserFactory(new FakeChooserConfig() {
            @Override
            @Nullable VirtualFileWrapper save(@NotNull FileSaverDescriptor descriptor, @Nullable VirtualFile baseDir,
                                              @Nullable String filename) {
                baseDirs.add(baseDir);
                filenames.add(filename);
                // Cancelled
                return null;
            }
        });
        LocalDate before = LocalDate.now();
        var anchor = new JButton("Export");
        // The Settings of a project, whose dialog gives its project, and then those of the Welcome screen, without one
        var inProject = SimpleDataContext.builder()
                .add(PlatformDataKeys.CONTEXT_COMPONENT, anchor)
                .add(CommonDataKeys.PROJECT, getProject())
                .build();

        exportAll.actionPerformed(TestActionEvent.createTestEvent(exportAll, inProject,
                new MouseEvent(anchor, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 1, 1, 1, false)));
        performWithComponent(exportAll, anchor);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        VirtualFile projectDir = ProjectUtil.guessProjectDir(getProject());
        assertNotNull(projectDir);
        assertEquals(Arrays.asList(projectDir, null), baseDirs);
        // The date as ISO 8601 writes it, also if the day changed during the export
        assertEquals(2, filenames.size());
        var names = new HashSet<>(List.of("lsp4ij-export-" + before + ".zip", "lsp4ij-export-" + LocalDate.now() + ".zip"));
        assertTrue(filenames.toString(), names.containsAll(filenames));
        assertEquals("lsp4ij-export-2026-12-17.zip", ExportServerAction.getSuggestedFileName(LocalDate.of(2026, 12, 17)));
    }

    public void testExportHandlesDuplicateNamesNullFileCreationAndFailureCleanupViaActionPerformed() throws Exception {
        String exportTitle = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.title");
        List<Notification> notifications = captureNotifications(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, exportTitle);
        List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));

        addUserDefined("Duplicate Server", "dup-ls-1 --stdio", null);
        addUserDefined("Duplicate Server", "dup-ls-2 --stdio", null);
        var userSingle = addUserDefined("Unique Export", "unique-ls --stdio", null);
        configurable.reset();
        selectDefinitions(userSingle);

        ExportServerAction exportAll = (ExportServerAction) actionByText(toolbarActions, "language.server.action.export.all");
        ExportServerAction exportSelected = (ExportServerAction) actionByText(toolbarActions, "action.lsp.console.explorer.export.server.text");

        JButton anchorButton = new JButton("Export");
        Path tempDir = Files.createTempDirectory("lsp4ij-export-action-test");
        tempDir.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), tempDir.toAbsolutePath().toString());

        Path dupZipPath = tempDir.resolve("dup-export.zip");
        dupZipPath.toFile().deleteOnExit();
        Path blockingFile = tempDir.resolve("blocking-file");
        Files.writeString(blockingFile, "not a directory", StandardCharsets.UTF_8);
        blockingFile.toFile().deleteOnExit();
        Path uncreatableZipPath = blockingFile.resolve("cannot-create.zip");
        Path failZipPath = tempDir.resolve("failed-export.zip");
        failZipPath.toFile().deleteOnExit();

        List<String> shownErrorDialogs = new CopyOnWriteArrayList<>();
        TestDialog previousDialog = TestDialogManager.setTestDialog(message -> {
            shownErrorDialogs.add(message);
            return Messages.OK;
        });
        AtomicInteger scenario = new AtomicInteger(0);
        replaceFileChooserFactory(new FakeChooserConfig() {
            @Override
            VirtualFileWrapper save(@NotNull FileSaverDescriptor descriptor) {
                return switch (scenario.get()) {
                    case 0 -> null;
                    case 1 -> new VirtualFileWrapper(dupZipPath.toFile());
                    case 2 -> new VirtualFileWrapper(uncreatableZipPath.toFile());
                    case 3 -> new VirtualFileWrapper(failZipPath.toFile());
                    default -> null;
                };
            }
        });

        try {
            // 0. Cancelled save chooser -> no feedback or file
            scenario.set(0);
            performWithComponent(exportSelected, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertTrue(notifications.isEmpty());
            assertTrue(settingsFeedback.isEmpty());

            // 1. Duplicate server display names -> deterministic unique ZIP folders while preserving template displayName
            scenario.set(1);
            configurable.setServerDefinitionsSupplier(() -> LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                    .filter(d -> "Duplicate Server".equals(d.getDisplayName()))
                    .toList());
            performWithComponent(exportAll, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(1, settingsFeedback.size());
            assertNull("Non-showing test button without tree window resolves to null anchor", settingsFeedback.get(0).anchor());
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(0).notification().getType());
            assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.multi", 2),
                    settingsFeedback.get(0).notification().getContent());
            try (ZipFile zipFile = new ZipFile(dupZipPath.toFile())) {
                assertNotNull(zipFile.getEntry("Duplicate Server/template.json"));
                assertNotNull(zipFile.getEntry("Duplicate Server (2)/template.json"));
                String firstTemplate = new String(zipFile.getInputStream(zipFile.getEntry("Duplicate Server/template.json")).readAllBytes(), StandardCharsets.UTF_8);
                String secondTemplate = new String(zipFile.getInputStream(zipFile.getEntry("Duplicate Server (2)/template.json")).readAllBytes(), StandardCharsets.UTF_8);
                assertEquals("Duplicate Server", JsonParser.parseString(firstTemplate).getAsJsonObject().get("name").getAsString());
                assertEquals("Duplicate Server", JsonParser.parseString(secondTemplate).getAsJsonObject().get("name").getAsString());
            }

            // 2. VirtualFileWrapper.getVirtualFile(true) returns null -> visible error feedback
            scenario.set(2);
            performWithComponent(exportSelected, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(2, settingsFeedback.size());
            assertEquals(NotificationType.ERROR, settingsFeedback.get(1).notification().getType());
            assertTrue(settingsFeedback.get(1).notification().getContent().contains("cannot-create.zip"));

            // 3. Narrow exception handling in LanguageServerTemplateManager (D5):
            //    IOException becomes ExportResult(0, error); unexpected RuntimeException and ControlFlowException propagate
            LightVirtualFile ioFailingZip = new LightVirtualFile("io-fail.zip") {
                @Override
                public void setBinaryContent(byte @NotNull [] content,
                                             long newModificationStamp,
                                             long newTimeStamp,
                                             Object requestor) throws IOException {
                    throw new IOException("Simulated I/O write error");
                }
            };
            var ioFailure = LanguageServerTemplateManager.getInstance()
                    .exportLsTemplatesWithResult(ioFailingZip, List.of(userSingle));
            assertEquals(0, ioFailure.exportedCount());
            assertEquals("Simulated I/O write error", ioFailure.errorMessage());

            var bugDef = new UserDefinedLanguageServerDefinition(
                    UUID.randomUUID().toString(), null, "Bug Export", null, null,
                    "bug-ls --stdio", null, Map.of(), false, null, false, null, null, null, null, null, null) {
                @Override
                public String getDefaultInitializationOptionsContent() {
                    throw new IllegalStateException("Unexpected runtime bug");
                }
            };
            LightVirtualFile dummyZip = new LightVirtualFile("bug-export.zip");
            assertThrows(IllegalStateException.class, () ->
                    LanguageServerTemplateManager.getInstance().exportLsTemplatesWithResult(dummyZip, List.of(bugDef)));

            var cancelDef = new UserDefinedLanguageServerDefinition(
                    UUID.randomUUID().toString(), null, "Cancel Export", null, null,
                    "cancel-ls --stdio", null, Map.of(), false, null, false, null, null, null, null, null, null) {
                @Override
                public String getDefaultInitializationOptionsContent() {
                    throw new TestControlFlowException();
                }
            };
            assertThrows(TestControlFlowException.class, () ->
                    LanguageServerTemplateManager.getInstance().exportLsTemplatesWithResult(dummyZip, List.of(cancelDef)));

            // 4. Partial non-zero file created during failed export is deleted when !existedBefore (D4)
            scenario.set(3);
            var failingPartialManager = new LanguageServerTemplateManager(true) {
                @Override
                public @NotNull ExportResult exportLsTemplatesWithResult(@NotNull VirtualFile exportZip,
                                                                         @NotNull List<LanguageServerDefinition> lsDefinitions) {
                    WriteCommandAction.runWriteCommandAction(getProject(), (Runnable) () -> {
                        try {
                            exportZip.setBinaryContent(new byte[]{1, 2, 3, 4});
                        } catch (IOException ignored) {
                        }
                    });
                    return new ExportResult(0, "Simulated export I/O error");
                }
            };
            ServiceContainerUtil.replaceService(ApplicationManager.getApplication(),
                    LanguageServerTemplateManager.class, failingPartialManager, getTestRootDisposable());
            performWithComponent(exportAll, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(3, settingsFeedback.size());
            assertEquals(NotificationType.ERROR, settingsFeedback.get(2).notification().getType());
            assertTrue(settingsFeedback.get(2).notification().getContent().contains("Simulated export I/O error"));
            assertFalse("Partial newly created zip must be deleted after failed export", Files.exists(failZipPath));
            assertEquals(2, shownErrorDialogs.size());
        } finally {
            TestDialogManager.setTestDialog(previousDialog);
        }
    }

    public void testExportZipCaseInsensitiveDuplicatesLengthLimitsAndAtomicCleanup() throws Exception {
        List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));

        // 1 & 2. Case-insensitive duplicates + spaces/punctuation/Unicode + multiple duplicates
        String longAsciiName = "A".repeat(66000);
        String longUnicodeName = "🚀".repeat(16500); // 16500 * 4 UTF-8 bytes = 66,000 bytes (surrogate pairs!)
        var case1 = addUserDefined("Java LS", "java-ls-1 --stdio", null);
        var case2 = addUserDefined("java ls", "java-ls-2 --stdio", null);
        var case3 = addUserDefined("JAVA LS", "java-ls-3 --stdio", null);
        var unicode1 = addUserDefined("Café 🚀 - v1!", "cafe-1 --stdio", null);
        var unicode2 = addUserDefined("CAFÉ 🚀 - v1!", "cafe-2 --stdio", null);
        var longAscii1 = addUserDefined(longAsciiName, "long-ascii-1 --stdio", null);
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), longAscii1);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), longAscii1,
                List.of(com.redhat.devtools.lsp4ij.templates.ServerMappingSettings
                        .createFileNamePatternsMappingSettings(List.of("*.longascii"), null)));
        var longAscii2 = addUserDefined(longAsciiName, "long-ascii-2 --stdio", null);
        LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), longAscii2);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), longAscii2,
                List.of(com.redhat.devtools.lsp4ij.templates.ServerMappingSettings
                        .createFileNamePatternsMappingSettings(List.of("*.longascii2"), null)));
        var longUnicode = addUserDefined(longUnicodeName, "long-unicode --stdio", null);
        var windowsUnsafeChars = addUserDefined("C/C++: clangd", "clangd --stdio", null);
        var reservedCon = addUserDefined("CON", "con-ls --stdio", null);
        var reservedNulExt = addUserDefined("NUL.txt", "nul-ls --stdio", null);
        var reservedCom1 = addUserDefined("com1", "com1-ls --stdio", null);
        var trailingDotsSpaces = addUserDefined("dots-and-spaces . . ", "dots-ls --stdio", null);
        var sanitizedDup1 = addUserDefined("A:B", "ab1 --stdio", null);
        var sanitizedDup2 = addUserDefined("A*B", "ab2 --stdio", null);
        String longCollisionPrefix = "TruncPrefix_".repeat(17); // 204 bytes -> collides after 200-byte truncation
        var truncDup1 = addUserDefined(longCollisionPrefix + "_one", "trunc1 --stdio", null);
        var truncDup2 = addUserDefined(longCollisionPrefix + "_two", "trunc2 --stdio", null);
        // The same name with a decomposed and a precomposed \u00e9, which APFS takes for the same folder
        var decomposed = addUserDefined("Cafe\u0301 NFD", "nfd-1 --stdio", null);
        var precomposed = addUserDefined("Caf\u00e9 NFD", "nfd-2 --stdio", null);
        var loneSurrogate = addUserDefined("Lone \uD800 surrogate", "lone --stdio", null);

        List<LanguageServerDefinition> exportDefs = List.of(
                case1, case2, case3, unicode1, unicode2, longAscii1, longAscii2, longUnicode,
                windowsUnsafeChars, reservedCon, reservedNulExt, reservedCom1, trailingDotsSpaces,
                sanitizedDup1, sanitizedDup2, truncDup1, truncDup2, decomposed, precomposed, loneSurrogate);
        configurable.reset();
        configurable.setServerDefinitionsSupplier(() -> exportDefs);

        ExportServerAction exportAll = (ExportServerAction) actionByText(toolbarActions, "language.server.action.export.all");
        JButton anchorButton = new JButton("Export");
        Path tempDir = Files.createTempDirectory("lsp4ij-export-safety-test");
        tempDir.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), tempDir.toAbsolutePath().toString());

        Path allZipPath = tempDir.resolve("all-export.zip");
        Path overwriteZipPath = tempDir.resolve("overwrite-export.zip");
        Path concurrentZipPath = tempDir.resolve("concurrent-export.zip");
        allZipPath.toFile().deleteOnExit();
        overwriteZipPath.toFile().deleteOnExit();
        concurrentZipPath.toFile().deleteOnExit();

        List<String> shownErrorDialogs = new CopyOnWriteArrayList<>();
        TestDialog previousDialog = TestDialogManager.setTestDialog(message -> {
            shownErrorDialogs.add(message);
            return Messages.OK;
        });

        AtomicInteger scenario = new AtomicInteger(0);
        replaceFileChooserFactory(new FakeChooserConfig() {
            @Override
            VirtualFileWrapper save(@NotNull FileSaverDescriptor descriptor) {
                return switch (scenario.get()) {
                    case 0 -> new VirtualFileWrapper(allZipPath.toFile());
                    case 1 -> new VirtualFileWrapper(overwriteZipPath.toFile());
                    case 2 -> new VirtualFileWrapper(concurrentZipPath.toFile());
                    default -> null;
                };
            }
        });

        try {
            // Scenario 0: Successful export with case-insensitive duplicates, long ASCII, duplicate long ASCII, and long Unicode
            scenario.set(0);
            performWithComponent(exportAll, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(1, settingsFeedback.size());
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(0).notification().getType());
            assertNotNull("VFS must be refreshed after successful export",
                    LocalFileSystem.getInstance().findFileByIoFile(allZipPath.toFile()));

            try (ZipFile zipFile = new ZipFile(allZipPath.toFile())) {
                Set<String> entryNames = new HashSet<>();
                Set<String> lowerEntryNames = new HashSet<>();
                zipFile.entries().asIterator().forEachRemaining(entry -> {
                    String name = entry.getName();
                    assertTrue("ZIP entry UTF-8 length must be <= 65535: " + name.getBytes(StandardCharsets.UTF_8).length,
                            name.getBytes(StandardCharsets.UTF_8).length <= 65535);
                    int slash = name.indexOf('/');
                    String folderComponent = slash >= 0 ? name.substring(0, slash) : name;
                    assertTrue("ZIP folder component UTF-8 length must be <= 200: " + folderComponent.getBytes(StandardCharsets.UTF_8).length,
                            folderComponent.getBytes(StandardCharsets.UTF_8).length <= 200);
                    entryNames.add(name);
                    assertTrue("Case-insensitive duplicate ZIP entry detected: " + name,
                            lowerEntryNames.add(name.toLowerCase(java.util.Locale.ROOT)));
                });

                assertTrue(entryNames.contains("Java LS/template.json"));
                assertTrue(entryNames.contains("java ls (2)/template.json"));
                assertTrue(entryNames.contains("JAVA LS (3)/template.json"));
                assertTrue(entryNames.contains("Café 🚀 - v1!/template.json"));
                assertTrue(entryNames.contains("CAFÉ 🚀 - v1! (2)/template.json"));
                assertTrue(entryNames.contains("C_C++_ clangd/template.json"));
                assertTrue(entryNames.contains("_CON/template.json"));
                assertTrue(entryNames.contains("_NUL.txt/template.json"));
                assertTrue(entryNames.contains("_com1/template.json"));
                assertTrue(entryNames.contains("dots-and-spaces/template.json"));
                assertTrue(entryNames.contains("A_B/template.json"));
                assertTrue(entryNames.contains("A_B (2)/template.json"));
                assertTrue(entryNames.contains("Caf\u00e9 NFD/template.json"));
                assertTrue(entryNames.contains("Caf\u00e9 NFD (2)/template.json"));
                assertTrue(entryNames.contains("Lone _ surrogate/template.json"));

                // Verify full original display names are preserved inside template.json
                List<String> templateJsonNames = entryNames.stream()
                        .filter(name -> name.endsWith("/template.json"))
                        .map(name -> {
                            try {
                                String json = new String(zipFile.getInputStream(zipFile.getEntry(name)).readAllBytes(), StandardCharsets.UTF_8);
                                return JsonParser.parseString(json).getAsJsonObject().get("name").getAsString();
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        })
                        .toList();
                assertEquals(2, templateJsonNames.stream().filter(longAsciiName::equals).count());
                assertEquals(1, templateJsonNames.stream().filter(longUnicodeName::equals).count());

                // Verify no broken surrogate pairs in any entry folder name
                for (String name : entryNames) {
                    for (int i = 0; i < name.length(); i++) {
                        char ch = name.charAt(i);
                        if (Character.isHighSurrogate(ch)) {
                            assertTrue("Broken high surrogate in ZIP entry: " + name,
                                    i + 1 < name.length() && Character.isLowSurrogate(name.charAt(i + 1)));
                            i++;
                        } else {
                            assertFalse("Broken lone low surrogate in ZIP entry: " + name, Character.isLowSurrogate(ch));
                        }
                    }
                }
            }

            // Extract the exported ZIP into a real temporary directory and re-import templates from extracted folders
            Path extractDir = tempDir.resolve("extracted");
            Files.createDirectories(extractDir);
            List<Path> extractedServerDirs = new ArrayList<>();
            try (var zis = new java.util.zip.ZipInputStream(Files.newInputStream(allZipPath))) {
                java.util.zip.ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    Path outPath = extractDir.resolve(entry.getName()).normalize();
                    assertTrue("Zip entry must stay inside extractDir: " + entry.getName(), outPath.startsWith(extractDir));
                    if (entry.isDirectory()) {
                        Files.createDirectories(outPath);
                    } else {
                        Files.createDirectories(outPath.getParent());
                        Files.copy(zis, outPath, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        if ("template.json".equals(outPath.getFileName().toString())) {
                            extractedServerDirs.add(outPath.getParent());
                        }
                    }
                    zis.closeEntry();
                }
            }
            assertEquals(exportDefs.size(), extractedServerDirs.size());

            List<String> extractedFolderNames = new ArrayList<>();
            List<String> extractedDiskNames = new ArrayList<>();
            List<String> reimportedNames = new ArrayList<>();
            Path longAsciiExtractedDir = null;
            for (Path serverDir : extractedServerDirs) {
                extractedFolderNames.add(serverDir.getFileName().toString());
                String diskJson = Files.readString(serverDir.resolve("template.json"), StandardCharsets.UTF_8);
                String diskName = JsonParser.parseString(diskJson).getAsJsonObject().get("name").getAsString();
                extractedDiskNames.add(diskName);
                if (longAsciiName.equals(diskName) && longAsciiExtractedDir == null) {
                    longAsciiExtractedDir = serverDir;
                }
                VirtualFile dirVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(serverDir.toFile());
                assertNotNull("Extracted server directory must be visible in VFS: " + serverDir, dirVf);
                var reimported = LanguageServerTemplateManager.getInstance().importServerTemplate(dirVf);
                assertNotNull("Re-imported template must not be null: " + serverDir, reimported);
                reimportedNames.add(reimported.getName());
            }
            assertTrue("Normal short ASCII folder name must remain unchanged on disk",
                    extractedFolderNames.contains("Java LS"));
            assertEquals(2, extractedDiskNames.stream().filter(longAsciiName::equals).count());
            assertEquals(1, extractedDiskNames.stream().filter(longUnicodeName::equals).count());
            assertEquals(2, reimportedNames.stream().filter(longAsciiName::equals).count());
            assertEquals(1, reimportedNames.stream().filter(longUnicodeName::equals).count());
            assertTrue(reimportedNames.contains("Java LS"));
            assertTrue(reimportedNames.contains("java ls"));
            assertTrue(reimportedNames.contains("JAVA LS"));
            assertTrue(reimportedNames.contains("C/C++: clangd"));
            assertTrue(reimportedNames.contains("CON"));
            assertTrue(reimportedNames.contains("NUL.txt"));
            assertTrue(reimportedNames.contains("com1"));
            assertTrue(reimportedNames.contains("dots-and-spaces . . "));
            assertTrue(reimportedNames.contains("A:B"));
            assertTrue(reimportedNames.contains("A*B"));
            assertTrue(reimportedNames.contains(longCollisionPrefix + "_one"));
            assertTrue(reimportedNames.contains(longCollisionPrefix + "_two"));

            // Import an extracted long-name template through the existing Settings import path
            assertNotNull(longAsciiExtractedDir);
            for (var def : exportDefs) {
                if (longAsciiName.equals(def.getDisplayName())) {
                    LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), def);
                }
            }
            configurable.setServerDefinitionsSupplier(() -> LanguageServersRegistry.getInstance().getServerDefinitions());
            configurable.reset();
            VirtualFile longAsciiVf = LocalFileSystem.getInstance()
                    .refreshAndFindFileByIoFile(longAsciiExtractedDir.toFile());
            assertNotNull(longAsciiVf);
            NewLanguageServerDialog importedLongDialog = configurable.createImportedServerDialog(longAsciiVf);
            assertNotNull("Extracted long-name template must open in import dialog", importedLongDialog);
            try {
                importedLongDialog.performOKAction();
                var importedLongDef = importedLongDialog.getCreatedDefinition();
                assertNotNull("Imported long-name server must be created", importedLongDef);
                assertEquals("Imported long-name server must retain its full display name",
                        longAsciiName, importedLongDef.getDisplayName());
                addedDefinitions.add(importedLongDef);
            } finally {
                if (!importedLongDialog.isDisposed()) {
                    importedLongDialog.close(DialogWrapper.CANCEL_EXIT_CODE);
                }
            }
            configurable.setServerDefinitionsSupplier(() -> exportDefs);

            // Scenario 1a: Explicit overwrite destination + export failure -> existing file preserved & temp cleaned up
            Files.writeString(overwriteZipPath, "existing-user-content", StandardCharsets.UTF_8);
            var originalManager = LanguageServerTemplateManager.getInstance();
            var failingManager = new LanguageServerTemplateManager(true) {
                @Override
                public @NotNull ExportResult exportLsTemplatesWithResult(@NotNull VirtualFile exportZip,
                                                                         @NotNull List<LanguageServerDefinition> lsDefinitions) {
                    return new ExportResult(0, "Simulated overwrite failure");
                }
            };
            ServiceContainerUtil.replaceService(ApplicationManager.getApplication(),
                    LanguageServerTemplateManager.class, failingManager, getTestRootDisposable());
            scenario.set(1);
            performWithComponent(exportAll, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(NotificationType.ERROR, settingsFeedback.get(1).notification().getType());
            assertEquals("existing-user-content", Files.readString(overwriteZipPath, StandardCharsets.UTF_8));
            try (var files = Files.list(tempDir)) {
                assertTrue("No temporary export files should remain after failed export",
                        files.noneMatch(p -> p.getFileName().toString().endsWith(".zip.tmp")));
            }

            // Scenario 1b: Explicit overwrite destination + export success -> overwrites with valid ZIP & refreshes VFS
            ServiceContainerUtil.replaceService(ApplicationManager.getApplication(),
                    LanguageServerTemplateManager.class, originalManager, getTestRootDisposable());
            performWithComponent(exportAll, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(2).notification().getType());
            try (ZipFile overwrittenZip = new ZipFile(overwriteZipPath.toFile())) {
                assertNotNull(overwrittenZip.getEntry("Java LS/template.json"));
            }
            VirtualFile overwrittenVf = LocalFileSystem.getInstance().findFileByIoFile(overwriteZipPath.toFile());
            assertNotNull(overwrittenVf);
            assertTrue(overwrittenVf.getLength() > "existing-user-content".length());

            // Scenario 2: Destination absent at save() time, created concurrently before publish -> preserved & error reported
            var concurrentCreatingManager = new LanguageServerTemplateManager(true) {
                @Override
                public @NotNull ExportResult exportLsTemplatesWithResult(@NotNull VirtualFile exportZip,
                                                                         @NotNull List<LanguageServerDefinition> lsDefinitions) {
                    try {
                        Files.writeString(concurrentZipPath, "concurrent-process-content", StandardCharsets.UTF_8);
                    } catch (IOException ex) {
                        throw new java.io.UncheckedIOException(ex);
                    }
                    return originalManager.exportLsTemplatesWithResult(exportZip, lsDefinitions);
                }
            };
            ServiceContainerUtil.replaceService(ApplicationManager.getApplication(),
                    LanguageServerTemplateManager.class, concurrentCreatingManager, getTestRootDisposable());
            scenario.set(2);
            performWithComponent(exportAll, anchorButton);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(NotificationType.ERROR, settingsFeedback.get(3).notification().getType());
            assertEquals("concurrent-process-content", Files.readString(concurrentZipPath, StandardCharsets.UTF_8));
            try (var files = Files.list(tempDir)) {
                assertTrue("No temporary export files should remain after concurrent collision",
                        files.noneMatch(p -> p.getFileName().toString().endsWith(".zip.tmp")));
            }
            assertEquals(2, shownErrorDialogs.size());
        } finally {
            TestDialogManager.setTestDialog(previousDialog);
        }
    }

    public void testExportAllDisabledWhenNoUserDefinedServersExist() throws Exception {
        String exportTitle = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.title");
        List<Notification> notifications = captureNotifications(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, exportTitle);
        var builtIn = addBuiltIn("Only Built-in", false);
        configurable.reset();
        configurable.setServerDefinitionsSupplier(() -> List.of(builtIn));

        ExportServerAction exportAll = (ExportServerAction) actionByText(toolbarActions, "language.server.action.export.all");
        selectDefinitions(builtIn);
        assertFalse(update(exportAll).isEnabled());
        perform(exportAll);
        assertEquals(0, notifications.size());
        assertEquals(0, exportAll.exportToZip(new LightVirtualFile("empty-export.zip")));
    }

    public void testImportChooserCancellationReturnsQuietlyWithoutDialogOrNotification() {
        String importErrorTitle = LanguageServerBundle.message("new.language.server.dialog.import.template.error.title");
        List<Notification> notifications = captureNotifications(
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                importErrorTitle);
        List<String> shownDialogs = new CopyOnWriteArrayList<>();
        TestDialog previous = TestDialogManager.setTestDialog(message -> {
            shownDialogs.add(message);
            return Messages.OK;
        });
        try {
            int countBefore = LanguageServersRegistry.getInstance().getServerDefinitions().size();
            AtomicBoolean chooserCalled = new AtomicBoolean();

            // Real chooser path on importAction when cancelled (via fake FileChooserFactory)
            replaceFileChooserFactory(new FakeChooserConfig() {
                @Override
                VirtualFile[] choose(@NotNull FileChooserDescriptor descriptor) {
                    chooserCalled.set(true);
                    return VirtualFile.EMPTY_ARRAY;
                }
            });
            AnAction importAction = actionByText(toolbarActions, "language.server.action.import");
            assertTrue(update(importAction).isEnabled());
            perform(importAction);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            assertTrue("Fake file chooser must be called", chooserCalled.get());
            assertTrue("Cancelling chooser must not show an error dialog", shownDialogs.isEmpty());
            assertTrue("Cancelling chooser must not notify an error", notifications.isEmpty());
            assertEquals(countBefore, LanguageServersRegistry.getInstance().getServerDefinitions().size());
        } finally {
            TestDialogManager.setTestDialog(previous);
        }
    }

    public void testImportPopulatesDialogAndRequiresConfirmationBeforeCreatingDefinition() {
        File templateDir = new File("src/test/resources/templates/test_template1");
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templateDir.getAbsolutePath());
        VirtualFile templateVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(templateDir);
        assertNotNull(templateVf);

        int countBefore = LanguageServersRegistry.getInstance().getServerDefinitions().size();

        // Cancelling the dialog after import must not modify LanguageServersRegistry
        var cancelledDialog = configurable.createImportedServerDialog(templateVf);
        assertNotNull(cancelledDialog);
        try {
            JComponent root = rootComponent(cancelledDialog);
            JBTextField nameField = UIUtil.findComponentOfType(root, JBTextField.class);
            CommandLineWidget commandField = UIUtil.findComponentOfType(root, CommandLineWidget.class);
            assertNotNull(nameField);
            assertNotNull(commandField);
            assertEquals("Rust Language Server", nameField.getText());
            assertTrue(commandField.getText().contains("rust-analyzer"));
            assertEquals(countBefore, LanguageServersRegistry.getInstance().getServerDefinitions().size());
        } finally {
            cancelledDialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
        assertEquals(countBefore, LanguageServersRegistry.getInstance().getServerDefinitions().size());

        // Confirming creation creates the definition
        var confirmedDialog = configurable.createImportedServerDialog(templateVf);
        assertNotNull(confirmedDialog);
        try {
            confirmedDialog.performOKAction();
            var created = LanguageServersRegistry.getInstance().getServerDefinitions().stream()
                    .filter(def -> def instanceof UserDefinedLanguageServerDefinition
                            && "Rust Language Server".equals(def.getDisplayName()))
                    .findFirst()
                    .orElse(null);
            assertNotNull(created);
            addedDefinitions.add(created);
        } finally {
            if (!confirmedDialog.isDisposed()) {
                confirmedDialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
        }
    }

    public void testImportInvalidAndUnsupportedVersionTemplatesShowErrorNotification() throws Exception {
        String importErrorTitle = LanguageServerBundle.message("new.language.server.dialog.import.template.error.title");
        List<Notification> importNotifications = captureNotifications(
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                importErrorTitle);
        List<String> errorDialogs = new CopyOnWriteArrayList<>();
        TestDialog previous = TestDialogManager.setTestDialog(message -> {
            errorDialogs.add(message);
            return Messages.OK;
        });
        try {
            int countBefore = LanguageServersRegistry.getInstance().getServerDefinitions().size();

            // Directory missing template.json -> visible error dialog + notification history entry
            File missingTemplateDir = new File("src/test/resources/templates/test_template2");
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), missingTemplateDir.getAbsolutePath());
            VirtualFile missingTemplateVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(missingTemplateDir);
            assertNotNull(missingTemplateVf);

            assertNull(configurable.createImportedServerDialog(missingTemplateVf));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(1, errorDialogs.size());
            assertTrue(errorDialogs.get(0).contains("template.json"));
            assertTrue(errorDialogs.get(0).contains(".zip"));
            assertEquals(1, importNotifications.size());
            assertEquals(NotificationType.ERROR, importNotifications.get(0).getType());
            assertTrue(importNotifications.get(0).getContent().contains("template.json"));
            assertTrue(importNotifications.get(0).getContent().contains(".zip"));

            // Invalid template.json
            File invalidTemplateDir = new File("src/test/resources/templates/test_template4");
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), invalidTemplateDir.getAbsolutePath());
            VirtualFile invalidVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(invalidTemplateDir);
            assertNotNull(invalidVf);

            assertNull(configurable.createImportedServerDialog(invalidVf));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(2, errorDialogs.size());
            assertTrue(errorDialogs.get(1).contains("template.json"));
            assertEquals(2, importNotifications.size());
            assertEquals(NotificationType.ERROR, importNotifications.get(1).getType());
            assertTrue(importNotifications.get(1).getContent().contains("template.json"));

            // Unsupported minLsp4ijVersion
            Path newerDir = Files.createTempDirectory("lsp4ij-newer-template");
            newerDir.toFile().deleteOnExit();
            Path templateJson = newerDir.resolve("template.json");
            Files.writeString(templateJson, """
                    {
                      "id": "newer-template",
                      "name": "Newer Server",
                      "minLsp4ijVersion": "999.0.0",
                      "programArgs": {"default": "newer-ls --stdio"}
                    }""", StandardCharsets.UTF_8);
            templateJson.toFile().deleteOnExit();
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), newerDir.toAbsolutePath().toString());
            VirtualFile newerVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(newerDir.toFile());
            assertNotNull(newerVf);

            assertNull(configurable.createImportedServerDialog(newerVf));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(3, errorDialogs.size());
            assertTrue(errorDialogs.get(2).contains("999.0.0"));
            assertEquals(3, importNotifications.size());
            assertEquals(NotificationType.ERROR, importNotifications.get(2).getType());
            assertTrue(importNotifications.get(2).getContent().contains("999.0.0"));
            assertEquals(countBefore, LanguageServersRegistry.getInstance().getServerDefinitions().size());
        } finally {
            TestDialogManager.setTestDialog(previous);
        }
    }

    public void testAnEditWhichAnInstallerSavedTooKeepsThePageModifiedUntilItIsApplied() throws Exception {
        var server = addUserDefined("Kept Edit Server", "cmd-A --stdio", VALID_INSTALLER);
        configurable.reset();
        configurable.selectNodeAndInitializeDetails(server);
        AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
        assertTrue(update(reinstallAction).isEnabled());
        CommandLineWidget commandWidget = UIUtil.findComponentOfType(configurable.getDetails().getComponent(),
                CommandLineWidget.class);
        assertNotNull(commandWidget);
        commandWidget.setText("cmd-B --stdio");

        // An installer saves the same command, which the page keeps as an edit over the next updates of installers
        var updater = new UICommandLineUpdater(server, getProject());
        updater.setCommandLine("cmd-B --stdio");
        PlatformTestUtil.waitWithEventsDispatching("the installer update reaches the page",
                () -> !configurable.hasPendingInstallerUpdates(), 10);
        assertEquals("cmd-B --stdio", commandWidget.getText());
        assertTrue("the page keeps the edit, so it is modified until it is applied (#2657)", configurable.isModified());
        Presentation reinstall = update(reinstallAction);
        assertFalse("Reinstall, which could save a command that a later Apply of the edit would write over, waits",
                reinstall.isEnabled());
        assertEquals(LanguageServerBundle.message("language.server.action.apply.changes.first"),
                reinstall.getDescription());

        configurable.apply();
        assertFalse(configurable.isModified());
        assertTrue(update(reinstallAction).isEnabled());
        // The applied command is no longer an edit: the next update of an installer reaches the page
        updater.setCommandLine("cmd-C --stdio");
        PlatformTestUtil.waitWithEventsDispatching("the next installer update reaches the page",
                () -> !configurable.hasPendingInstallerUpdates(), 10);
        assertEquals("cmd-C --stdio", commandWidget.getText());
        assertFalse(configurable.isModified());
    }

    public void testANotificationWhichIntelliJKeepsInItsHistoryDoesNotKeepTheClosedSettingsPage() {
        JButton showingAnchor = new JButton("History Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);
        var event = TestActionEvent.createTestEvent(
                actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text"),
                SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor));
        // As the result of an export, which IntelliJ keeps in its history once its balloon closes
        Notification exported = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Exported", "Message", NotificationType.INFORMATION);
        Notification prompt = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Prompt", "Message", NotificationType.ERROR);
        prompt.addAction(NotificationAction.createSimple("Fix", () -> {}));
        LanguageServerListConfigurable closedConfigurable = new LanguageServerListConfigurable(getProject());
        closedConfigurable.createComponent();
        closedConfigurable.reset();
        closedConfigurable.prepareSettingsFeedback(prompt);
        closedConfigurable.showSettingsFeedback(event, prompt);
        closedConfigurable.showSettingsFeedback(event, exported);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertNotNull(closedConfigurable.getLastFeedbackBalloon());

        closedConfigurable.disposeUIResources();

        // Neither the handler of a prepared notification nor the one of a notification which the page showed keeps it
        LeakHunter.checkLeak(prompt, LanguageServerListConfigurable.class);
        LeakHunter.checkLeak(exported, LanguageServerListConfigurable.class);
        prompt.expire();
        exported.expire();
    }

    public void testPerServerAndExportAllActionsDisabledWhileModifiedAndUpdateOnApplyOrReset() throws Exception {
        CopyStartServerCommandAction.copyToClipboard("sentinel-before-edit");
        var userEdited = addUserDefined("Modified Test 1", "initial-cmd --stdio", VALID_INSTALLER);
        var userOther = addUserDefined("Modified Test 2", "other-cmd --stdio", null);
        configurable.reset();
        configurable.selectNodeAndInitializeDetails(userEdited);

        AnAction exportSelected = actionByText(toolbarActions, "action.lsp.console.explorer.export.server.text");
        AnAction exportAll = actionByText(toolbarActions, "language.server.action.export.all");
        AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
        AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
        AnAction copyAction = actionByText(toolbarActions, "language.server.action.copy.command.text");

        // Initially unmodified -> all 5 actions enabled
        assertTrue(update(exportSelected).isEnabled());
        assertTrue(update(exportAll).isEnabled());
        assertTrue(update(installAction).isEnabled());
        assertTrue(update(reinstallAction).isEnabled());
        assertTrue(update(copyAction).isEnabled());

        // Edit the CommandLineWidget in the selected details panel without applying
        CommandLineWidget commandWidget = UIUtil.findComponentOfType(configurable.getDetails().getComponent(), CommandLineWidget.class);
        assertNotNull(commandWidget);
        commandWidget.setText("edited-cmd --stdio");
        assertTrue(configurable.isModified());

        String applyFirstText = LanguageServerBundle.message("language.server.action.apply.changes.first");
        for (AnAction action : List.of(exportSelected, exportAll, installAction, reinstallAction, copyAction)) {
            Presentation presentation = update(action);
            assertFalse("Action must be disabled while modified: " + action.getTemplatePresentation().getText(),
                    presentation.isEnabled());
            assertEquals(applyFirstText, presentation.getDescription());
        }
        perform(copyAction);
        assertEquals("sentinel-before-edit", clipboardText());

        // Switching to another unmodified user-defined node keeps Export All disabled because node 1 has pending edits
        configurable.selectNodeAndInitializeDetails(userOther);
        assertTrue(update(exportSelected).isEnabled());
        Presentation exportAllWithOtherSelected = update(exportAll);
        assertFalse(exportAllWithOtherSelected.isEnabled());
        assertEquals(applyFirstText, exportAllWithOtherSelected.getDescription());

        // Apply changes -> actions re-enable, normal descriptions return, and Copy copies the new command
        configurable.selectNodeAndInitializeDetails(userEdited);
        configurable.apply();
        assertFalse(configurable.isModified());
        assertTrue(update(exportSelected).isEnabled());
        assertTrue(update(exportAll).isEnabled());
        assertTrue(update(installAction).isEnabled());
        assertTrue(update(reinstallAction).isEnabled());
        Presentation afterApplyCopy = update(copyAction);
        assertTrue(afterApplyCopy.isEnabled());
        assertEquals(LanguageServerBundle.message("language.server.action.copy.command.description"),
                afterApplyCopy.getDescription());
        perform(copyAction);
        assertEquals("edited-cmd --stdio", clipboardText());

        // Edit again then reset -> re-enables and uses the applied value
        commandWidget.setText("abandoned-edit --stdio");
        assertFalse(update(copyAction).isEnabled());
        configurable.reset();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        configurable.selectNodeAndInitializeDetails(userEdited);
        assertTrue(update(copyAction).isEnabled());
        assertTrue(update(exportAll).isEnabled());
        perform(copyAction);
        assertEquals("edited-cmd --stdio", clipboardText());
    }

    public void testInstallerActionsAvailabilityCachingAndExecution() {
        Map<String, List<String>> tasksByInstaller = new ConcurrentHashMap<>();
        ServerInstallerManager.getInstance().registerFactory(TEST_INSTALLER_TASK, (json, descriptor) -> {
            String name = json.get("name").getAsString();
            String installerName = descriptor.getName();
            return new InstallerTask(null, name, null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    tasksByInstaller.computeIfAbsent(installerName, k -> new CopyOnWriteArrayList<>()).add(name);
                    return !"check".equals(name);
                }
            };
        });

        var builtInWithoutInstaller = addBuiltIn("Built-in No Installer", false);
        var recordingInstaller = new RecordingServerInstaller();
        var builtInWithInstaller = addBuiltIn("Built-in With Installer", recordingInstaller);
        var clientFeaturesInstaller = new RecordingServerInstaller();
        var builtInClientFeaturesInstaller = addBuiltInWithClientFeaturesInstaller("Built-in ClientFeatures Installer", clientFeaturesInstaller);
        var userWithoutInstaller = addUserDefined("User No Installer", "user-ls --stdio", null);
        var userEmptyJsonInstaller = addUserDefined("User Empty Installer", "user-ls2 --stdio", "{}");

        var userInvalidInstaller = addUserDefined("User Invalid Installer", "user-ls-invalid --stdio", "{invalid");
        var userUnsupportedTaskInstaller = addUserDefined("User Unsupported Installer", "user-ls-unknown --stdio",
                """
                {
                  "name": "Unsupported Task Installer",
                  "check": { "unknownTask": {} },
                  "run": { "unknownTask": {} }
                }""");
        var userNewerLsp4ijInstaller = addUserDefined("User Newer LSP4IJ Installer", "user-ls-newer --stdio",
                """
                {
                  "name": "Newer LSP4IJ Installer",
                  "minLsp4ijVersion": "999.0.0",
                  "check": { "unknownTask": {} },
                  "run": { "unknownTask": {} }
                }""");

        String installName = "Install Test Installer";
        String reinstallName = "Reinstall Test Installer";
        var userWithInstaller = addUserDefined("User With Installer", "user-ls3 --stdio",
                validInstallerJson(installName));
        var userWithReinstaller = addUserDefined("User With Reinstaller", "user-ls4 --stdio",
                validInstallerJson(reinstallName));
        configurable.reset();

        List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));
        JButton installButton = new JButton("Install");

        AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
        AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");

        TestDialog previous = TestDialogManager.setTestDialog(message -> Messages.OK);
        try {
            // Empty selection -> disabled
            clearSelection();
            assertFalse(update(installAction).isEnabled());
            assertFalse(update(reinstallAction).isEnabled());

            // Built-in without installer -> disabled
            selectDefinitions(builtInWithoutInstaller);
            assertFalse(update(installAction).isEnabled());
            assertFalse(update(reinstallAction).isEnabled());

            // User-defined without installer or empty "{}" -> disabled
            selectDefinitions(userWithoutInstaller);
            assertFalse(update(installAction).isEnabled());
            assertFalse(update(reinstallAction).isEnabled());

            selectDefinitions(userEmptyJsonInstaller);
            assertFalse(update(installAction).isEnabled());
            assertFalse(update(reinstallAction).isEnabled());

            // Non-blank invalid JSON stays enabled and reports "Install error" via both Install and Reinstall
            selectDefinitions(userInvalidInstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());
            assertNull(userInvalidInstaller.getServerInstallerDescriptor());
            performWithComponent(installAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("Invalid installer Install must report Install error feedback and finish INSTALLED",
                    () -> settingsFeedback.size() == 1
                            && userInvalidInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(NotificationType.ERROR, settingsFeedback.get(0).notification().getType());
            assertEquals("Install error", settingsFeedback.get(0).notification().getTitle());
            performWithComponent(reinstallAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("Invalid installer Reinstall must report Install error feedback and finish INSTALLED",
                    () -> settingsFeedback.size() == 2
                            && userInvalidInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(NotificationType.ERROR, settingsFeedback.get(1).notification().getType());
            assertEquals("Install error", settingsFeedback.get(1).notification().getTitle());

            // Unsupported task type stays enabled and reports "Nothing to install" via both Reinstall and Install
            selectDefinitions(userUnsupportedTaskInstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());
            performWithComponent(reinstallAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("Unsupported task installer Reinstall must report Nothing to install",
                    () -> settingsFeedback.size() == 3
                            && userUnsupportedTaskInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(NotificationType.WARNING, settingsFeedback.get(2).notification().getType());
            assertTrue(settingsFeedback.get(2).notification().getTitle().contains("Nothing to install"));
            performWithComponent(installAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("Unsupported task installer Install must report Nothing to install",
                    () -> settingsFeedback.size() == 4
                            && userUnsupportedTaskInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(NotificationType.WARNING, settingsFeedback.get(3).notification().getType());
            assertTrue(settingsFeedback.get(3).notification().getTitle().contains("Nothing to install"));

            // Unsupported minLsp4ijVersion stays enabled and reports version incompatibility visibly
            selectDefinitions(userNewerLsp4ijInstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());
            performWithComponent(installAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("Newer minLsp4ijVersion installer must report incompatibility",
                    () -> settingsFeedback.size() == 5
                            && userNewerLsp4ijInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(NotificationType.ERROR, settingsFeedback.get(4).notification().getType());
            assertTrue(settingsFeedback.get(4).notification().getTitle().contains("needs a newer LSP4IJ"));

            // Multiple selection -> disabled
            selectDefinitions(builtInWithInstaller, userWithInstaller);
            assertFalse(update(installAction).isEnabled());
            assertFalse(update(reinstallAction).isEnabled());

            // Built-in via LSPClientFeatures.getServerInstaller() -> enabled
            selectDefinitions(builtInClientFeaturesInstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());

            // Built-in with createServerInstaller() -> enabled and forwards expected contexts
            selectDefinitions(builtInWithInstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());

            perform(installAction);
            PlatformTestUtil.waitWithEventsDispatching("Install context must be recorded",
                    () -> recordingInstaller.contexts.size() == 1, 10);
            perform(reinstallAction);
            PlatformTestUtil.waitWithEventsDispatching("Reinstall context must be recorded",
                    () -> recordingInstaller.contexts.size() == 2, 10);

            assertFalse(recordingInstaller.contexts.get(0).isForceInstall());
            assertFalse(recordingInstaller.contexts.get(0).isStartServerAfterInstallation());
            assertTrue(recordingInstaller.contexts.get(0).isUserInitiated());
            assertTrue(recordingInstaller.contexts.get(1).isForceInstall());
            assertFalse(recordingInstaller.contexts.get(1).isStartServerAfterInstallation());
            assertTrue(recordingInstaller.contexts.get(1).isUserInitiated());

            // User-defined with valid installer -> enabled, executes install/reinstall, and delivers visible settings feedback
            selectDefinitions(userWithInstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());

            performWithComponent(installAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("User-defined Install if Needed must execute check then run",
                    () -> List.of("check", "run").equals(tasksByInstaller.get(installName))
                            && userWithInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                            && settingsFeedback.size() == 6,
                    10);
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(5).notification().getType());

            selectDefinitions(userWithReinstaller);
            assertTrue(update(installAction).isEnabled());
            assertTrue(update(reinstallAction).isEnabled());

            performWithComponent(reinstallAction, installButton);
            PlatformTestUtil.waitWithEventsDispatching("User-defined Reinstall must skip check and execute run",
                    () -> List.of("run").equals(tasksByInstaller.get(reinstallName))
                            && userWithReinstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                            && settingsFeedback.size() == 7,
                    10);
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(6).notification().getType());
        } finally {
            TestDialogManager.setTestDialog(previous);
        }
    }

    public void testInstallerDescriptorCacheTransitionsAndControlFlowCancellation() {
        String countingTask = "settingsCountingParseTask";
        AtomicInteger parseCount = new AtomicInteger(0);
        ServerInstallerManager.getInstance().registerFactory(countingTask, (json, descriptor) -> {
            parseCount.incrementAndGet();
            return new InstallerTask(null, "counted", null, null, descriptor) {
                @Override
                public boolean run(@NotNull InstallerContext context) {
                    return true;
                }
            };
        });
        try {
            String validCountedJson = """
                    {
                      "name": "Parse Once Valid",
                      "run": {
                        "settingsCountingParseTask": {}
                      }
                    }""";
            String invalidAfterTaskJson = """
                    {
                      "name": "Parse Once Invalid",
                      "check": {
                        "settingsCountingParseTask": {}
                      },
                      "run": {
                        "exec": ["not-an-object"]
                      }
                    }""";
            var userDef = addUserDefined("Installer Cache Test", "cache-ls --stdio", invalidAfterTaskJson);

            // Invalid descriptor parses once and caches failure across repeated calls
            assertNull(userDef.getServerInstallerDescriptor());
            assertNull(userDef.getServerInstallerDescriptor());
            assertNull(userDef.getServerInstallerDescriptor());
            assertEquals("Invalid installer configuration must parse once until changed", 1, parseCount.get());

            // Changing content invalidates cache; valid descriptor parses once and caches instance
            userDef.setInstallerConfigurationContent(validCountedJson);
            var parsedValid1 = userDef.getServerInstallerDescriptor();
            var parsedValid2 = userDef.getServerInstallerDescriptor();
            var parsedValid3 = userDef.getServerInstallerDescriptor();
            assertNotNull(parsedValid1);
            assertSame(parsedValid1, parsedValid2);
            assertSame(parsedValid1, parsedValid3);
            assertEquals("Valid installer configuration must parse once until changed", 2, parseCount.get());

            // valid -> blank -> valid -> invalid transitions invalidate cache properly
            userDef.setInstallerConfigurationContent("   ");
            assertNull(userDef.getServerInstallerDescriptor());
            assertEquals(2, parseCount.get());

            userDef.setInstallerConfigurationContent(validCountedJson);
            assertNotNull(userDef.getServerInstallerDescriptor());
            assertEquals(3, parseCount.get());

            userDef.setInstallerConfigurationContent(invalidAfterTaskJson);
            assertNull(userDef.getServerInstallerDescriptor());
            assertNull(userDef.getServerInstallerDescriptor());
            assertEquals(4, parseCount.get());

            // ProcessCanceledException / ControlFlowException must be rethrown and must NOT poison the cache
            AtomicInteger attempts = new AtomicInteger(0);
            ServerInstallerManager.getInstance().registerFactory(TEST_INSTALLER_PCE_TASK, (json, descriptor) -> {
                int attempt = attempts.incrementAndGet();
                if (attempt == 1) {
                    throw new ProcessCanceledException();
                }
                if (attempt == 2) {
                    throw new TestControlFlowException();
                }
                return new InstallerTask(null, "recovered", null, null, descriptor) {
                    @Override
                    public boolean run(@NotNull InstallerContext context) {
                        return true;
                    }
                };
            });
            String retryableJson = """
                    {
                      "name": "Retryable Installer",
                      "run": {
                        "settingsConfigurablePceTestTask": {}
                      }
                    }""";
            userDef.setInstallerConfigurationContent(retryableJson);

            assertThrows(ProcessCanceledException.class, userDef::getServerInstallerDescriptor);
            assertThrows(TestControlFlowException.class, userDef::getServerInstallerDescriptor);
            var recovered = userDef.getServerInstallerDescriptor();
            var recoveredCached = userDef.getServerInstallerDescriptor();
            assertNotNull("Cache must remain retryable after cancellation/control-flow exceptions", recovered);
            assertSame(recovered, recoveredCached);
            assertEquals("Retryable Installer", recovered.getName());
            assertEquals(3, attempts.get());
        } finally {
            ServerInstallerManager.getInstance().unregisterFactory(countingTask);
        }
    }

    public void testConsoleActionConstructorsMixedEmptyAndReinstallForceInstall() throws Exception {
        String exportTitle = LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.title");
        List<Notification> notifications = captureNotifications(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID, exportTitle);
        var userDef = addUserDefined("Console Ctor User", "console-ls --stdio", null);
        var builtInWithoutInstaller = addBuiltIn("Console BuiltIn NoInstaller", false);
        var recordingInstaller = new RecordingServerInstaller();
        var builtInWithInstaller = addBuiltIn("Console BuiltIn Installer", recordingInstaller);

        // ExportServerAction(List): empty & built-in-only disabled
        ExportServerAction emptyExport = new ExportServerAction(List.of());
        assertFalse(update(emptyExport).isEnabled());
        Path emptyZipPath = Files.createTempFile("lsp4ij-empty-console", ".zip");
        try {
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), emptyZipPath.getParent().toAbsolutePath().toString());
            VirtualFile emptyZipVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(emptyZipPath.toFile());
            assertNotNull(emptyZipVf);
            assertEquals(0, emptyExport.exportToZip(emptyZipVf));
        } finally {
            Files.deleteIfExists(emptyZipPath);
        }

        ExportServerAction builtInExport = new ExportServerAction(List.of(builtInWithoutInstaller));
        assertFalse(update(builtInExport).isEnabled());

        // ExportServerAction(List): mixed selection exports user-defined only and keeps plural label for size 2
        ExportServerAction mixedExport = new ExportServerAction(List.of(userDef, builtInWithoutInstaller));
        assertTrue(update(mixedExport).isEnabled());
        Set<String> mixedEntries = assertExportActionZipEntries(mixedExport, 1, Set.of("Console Ctor User/template.json"));
        assertFalse(mixedEntries.stream().anyMatch(n -> n.startsWith(builtInWithoutInstaller.getDisplayName() + "/")));
        assertEquals(NotificationType.INFORMATION, lastNotification(notifications).getType());

        // InstallServerAction(def, project) & ReinstallServerAction(def, project)
        InstallServerAction consoleInstallDisabled = new InstallServerAction(builtInWithoutInstaller, getProject());
        ReinstallServerAction consoleReinstallDisabled = new ReinstallServerAction(builtInWithoutInstaller, getProject());
        assertFalse(update(consoleInstallDisabled).isEnabled());
        assertFalse(update(consoleReinstallDisabled).isEnabled());

        InstallServerAction consoleInstall = new InstallServerAction(builtInWithInstaller, getProject());
        ReinstallServerAction consoleReinstall = new ReinstallServerAction(builtInWithInstaller, getProject());
        assertTrue(update(consoleInstall).isEnabled());
        assertTrue(update(consoleReinstall).isEnabled());

        perform(consoleInstall);
        PlatformTestUtil.waitWithEventsDispatching("Console InstallServerAction context expected",
                () -> recordingInstaller.contexts.size() == 1, 10);
        perform(consoleReinstall);
        PlatformTestUtil.waitWithEventsDispatching("Console ReinstallServerAction context expected",
                () -> recordingInstaller.contexts.size() == 2, 10);

        assertFalse(recordingInstaller.contexts.get(0).isForceInstall());
        assertFalse(recordingInstaller.contexts.get(0).isStartServerAfterInstallation());
        assertTrue(recordingInstaller.contexts.get(1).isForceInstall());
        assertFalse(recordingInstaller.contexts.get(1).isStartServerAfterInstallation());
    }

    public void testSettingsActionsRespectDisposedProject() {
        var recordingInstaller = new RecordingServerInstaller();
        var builtInWithInstaller = addBuiltIn("Disposed Built-in", recordingInstaller);
        var userDef = addUserDefined("Disposed User", "user-ls --stdio", VALID_INSTALLER);
        Project disposedProject = createDisposedProjectProxy();

        LanguageServerListConfigurable disposedConfigurable = new LanguageServerListConfigurable(disposedProject);
        try {
            List<AnAction> actions = disposedConfigurable.createActions(false);
            assertNotNull(actions);
            for (AnAction action : actions) {
                if (action instanceof Separator) {
                    continue;
                }
                assertFalse("Action must be disabled when project is disposed: " + action.getTemplatePresentation().getText(),
                        update(action).isEnabled());
                perform(action);
            }
            // Standalone supplier-based install/reinstall with non-null definition also stay disabled on disposed project
            InstallServerAction install = new InstallServerAction(() -> builtInWithInstaller,
                    LanguageServerListConfigurable::hasInstaller, ActionUpdateThread.EDT, disposedProject);
            assertFalse(update(install).isEnabled());
            perform(install);
            assertTrue(recordingInstaller.contexts.isEmpty());
            assertNotNull(LanguageServersRegistry.getInstance().getServerDefinition(userDef.getId()));
        } finally {
            disposedConfigurable.disposeUIResources();
        }
    }

    public void testCopyStartCommandCopiesConfiguredCommandSafely() throws Exception {
        CopyStartServerCommandAction.copyToClipboard("sentinel-clipboard");

        var builtIn = addBuiltIn("Built-in Copy", false);
        var userNullCmd = new UserDefinedLanguageServerDefinition(
                UUID.randomUUID().toString(), null, "Null Command", null, null, "", null,
                Map.of(), false, null, false, null, null, null, null, null, null);
        userNullCmd.setCommandLine(null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), userNullCmd, List.of());
        addedDefinitions.add(userNullCmd);

        var userEmptyCmd = addUserDefined("Empty Command", "   ", null);
        var userAttach = addUserDefined("Attach Server", "hidden-stale-cmd", null);
        userAttach.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.ATTACH, "127.0.0.1", 6005));
        var userMacroAndInputCmd = addUserDefined("Macro And Input Command",
                "  \"$PROJECT_DIR$/bin/${input:binary}\" --root=${instanceRoot}  ", null);
        userMacroAndInputCmd.setInputs(List.of(new UserDefinedInput("binary", "Binary", false, false)));
        userMacroAndInputCmd.setInputValues(Map.of("binary", "my-ls"));
        var userAutoPortCmd = addUserDefined("Auto Port Command",
                "node server.js --socket=${port}", null);
        userAutoPortCmd.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var userFixedPortCmd = addUserDefined("Fixed Port Command",
                "node server.js --port=${port}", null);
        userFixedPortCmd.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4389));
        configurable.reset();

        AnAction copyAction = actionByText(toolbarActions, "language.server.action.copy.command.text");

        // Disabled selections must not modify clipboard
        clearSelection();
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        selectDefinitions(builtIn);
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        selectDefinitions(userNullCmd);
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        selectDefinitions(userEmptyCmd);
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        selectDefinitions(userAttach);
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        selectDefinitions(userMacroAndInputCmd, userAutoPortCmd);
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        // Configured path macros and inputs are resolved cleanly while keeping runtime placeholders unresolved
        selectDefinitions(userMacroAndInputCmd);
        assertTrue(update(copyAction).isEnabled());
        perform(copyAction);
        String expectedBasePath = Objects.requireNonNull(getProject().getBasePath());
        assertEquals("\"" + expectedBasePath + "/bin/my-ls\" --root=${instanceRoot}", clipboardText());

        // Auto port preserved without substituting 0 or ephemeral port
        selectDefinitions(userAutoPortCmd);
        assertTrue(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("node server.js --socket=${port}", clipboardText());

        // Fixed port configured command keeps ${port}
        selectDefinitions(userFixedPortCmd);
        assertTrue(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("node server.js --port=${port}", clipboardText());
    }

    public void testConsoleCopyStartCommandActionStillCopiesProcessCommand() throws Exception {
        var wrapper = new com.redhat.devtools.lsp4ij.LanguageServerWrapper(getProject(),
                addBuiltIn("Console Copy", false)) {
            @Override
            public List<String> getCurrentProcessCommandLine() {
                return List.of("node", "/path with spaces/server.js", "--socket=54321");
            }
        };
        Disposer.register(getTestRootDisposable(), wrapper);

        var processNode = new LanguageServerProcessTreeNode(wrapper,
                new DefaultTreeModel(new DefaultMutableTreeNode()));
        Tree tree = new Tree(processNode);
        tree.setSelectionPath(new TreePath(processNode.getPath()));

        var action = new CopyStartServerCommandAction();
        action.actionPerformed(TestActionEvent.createTestEvent(action,
                SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, tree)));

        assertEquals("node \"/path with spaces/server.js\" --socket=54321", clipboardText());
    }

    public void testExistingAddAndRemoveBehaviorUnchanged() {
        var user1 = addUserDefined("Remove User 1", "ls1 --stdio", null);
        var user2 = addUserDefined("Remove User 2", "ls2 --stdio", null);
        var builtIn = addBuiltIn("Keep Built-in", false);
        configurable.reset();

        AnAction addAction = actionByText(toolbarActions, "action.lsp.console.new.language.server.text");
        AnAction removeAction = actionByText(toolbarActions, "action.lsp.console.explorer.delete.server.text");

        // Add is enabled regardless of selection
        clearSelection();
        assertTrue(update(addAction).isEnabled());

        // Remove disabled for empty or built-in-only selection
        assertFalse(update(removeAction).isEnabled());
        selectDefinitions(builtIn);
        assertFalse(update(removeAction).isEnabled());

        // Remove enabled for mixed multi-selection and removes all selected user-defined servers while keeping
        // built-in, once the user confirmed it (#2765)
        selectDefinitions(user1, user2, builtIn);
        assertTrue(update(removeAction).isEnabled());
        List<String> confirmations = new ArrayList<>();
        TestDialog previous = TestDialogManager.setTestDialog(message -> {
            confirmations.add(message);
            return Messages.OK;
        });
        try {
            perform(removeAction);
        } finally {
            TestDialogManager.setTestDialog(previous);
        }
        assertEquals(1, confirmations.size());

        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(user1.getId()));
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(user2.getId()));
        assertNotNull(LanguageServersRegistry.getInstance().getServerDefinition(builtIn.getId()));
    }

    public void testBrokenInstallerOnRunningServerKeepsInstalledAndRestarts() throws Exception {
        String brokenInstallerJson = "{broken";
        List<Notification> autoNotifications = captureNotifications(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, null);
        List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));

        // 1. Fresh broken installer stays silent on automatic check and still allows the server to start
        AtomicInteger freshStarts = new AtomicInteger();
        var freshBrokenServer = createMockUserDefined("Fresh Broken Server", "broken-fresh --stdio", brokenInstallerJson,
                freshStarts, new AtomicInteger());
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), freshBrokenServer, List.of());
        addedDefinitions.add(freshBrokenServer);
        assertEquals(ServerInstallationStatus.INSTALLED,
                freshBrokenServer.getServerInstaller().checkInstallation().get(10, TimeUnit.SECONDS));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue("Automatic startup on broken installer must not emit Install error", autoNotifications.isEmpty());
        try {
            LanguageServerManager.getInstance(getProject()).start(freshBrokenServer,
                    new LanguageServerManager.StartOptions().setForceStart(true));
            PlatformTestUtil.waitWithEventsDispatching("Server with broken installer must still start with configured command",
                    () -> freshStarts.get() == 1
                            && LanguageServerManager.getInstance(getProject()).getServerStatus(freshBrokenServer.getId()) == ServerStatus.started,
                    10);
        } finally {
            LanguageServerManager.getInstance(getProject()).stop(freshBrokenServer,
                    new LanguageServerManager.StopOptions().setWillDisable(false));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        }

        // 2. Genuinely running user-defined server stopped/restarted across Reinstall and Install when installer is broken
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger stops = new AtomicInteger();
        var brokenServer = createMockUserDefined("Broken Running Server", "broken-ls --stdio", null, starts, stops);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), brokenServer, List.of());
        addedDefinitions.add(brokenServer);

        TestDialog previous = TestDialogManager.setTestDialog(message -> Messages.OK);
        try {
            LanguageServerManager.getInstance(getProject()).start(brokenServer,
                    new LanguageServerManager.StartOptions().setForceStart(true));
            PlatformTestUtil.waitWithEventsDispatching("Mock running server must reach started state",
                    () -> starts.get() == 1
                            && LanguageServerManager.getInstance(getProject()).getServerStatus(brokenServer.getId()) == ServerStatus.started,
                    10);

            brokenServer.setInstallerConfigurationContent(brokenInstallerJson);
            var itemSettings = UserDefinedLanguageServerSettings.getInstance()
                    .getUserDefinedLanguageServerSettings(brokenServer.getId());
            assertNotNull(itemSettings);
            itemSettings.setInstallerConfigurationContent(brokenInstallerJson);
            itemSettings.setInstallAlreadyDone(false);

            configurable.reset();
            selectDefinitions(brokenServer);

            AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
            AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");

            perform(reinstallAction);
            PlatformTestUtil.waitWithEventsDispatching("Broken Reinstall must report error, finish INSTALLED, and restart running server",
                    () -> settingsFeedback.size() == 1
                            && brokenServer.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                            && stops.get() >= 1
                            && starts.get() >= 2
                            && LanguageServerManager.getInstance(getProject()).getServerStatus(brokenServer.getId()) == ServerStatus.started,
                    10);
            assertEquals("Install error", settingsFeedback.get(0).notification().getTitle());
            assertEquals(NotificationType.ERROR, settingsFeedback.get(0).notification().getType());

            int stopsAfterReinstall = stops.get();
            int startsAfterReinstall = starts.get();
            perform(installAction);
            PlatformTestUtil.waitWithEventsDispatching("Broken Install must report error, finish INSTALLED, and restart running server",
                    () -> settingsFeedback.size() == 2
                            && brokenServer.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                            && stops.get() > stopsAfterReinstall
                            && starts.get() > startsAfterReinstall
                            && LanguageServerManager.getInstance(getProject()).getServerStatus(brokenServer.getId()) == ServerStatus.started,
                    10);
            assertEquals("Install error", settingsFeedback.get(1).notification().getTitle());
            assertEquals(NotificationType.ERROR, settingsFeedback.get(1).notification().getType());
        } finally {
            LanguageServerManager.getInstance(getProject()).stop(brokenServer,
                    new LanguageServerManager.StopOptions().setWillDisable(false));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            TestDialogManager.setTestDialog(previous);
        }
    }

    public void testASecondInstallWhileAnInstallationRunsDoesNotLeaveTheRunningServerStopped() throws Exception {
        // The installation runs in the background while the test performs the actions on the UI thread, as in the IDE:
        // in a headless test, IntelliJ runs a background task synchronously, and the first Reinstall would wait for
        // an installation which only the test releases
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true",
                this::aSecondInstallWhileAnInstallationRunsDoesNotLeaveTheRunningServerStopped);
    }

    private void aSecondInstallWhileAnInstallationRunsDoesNotLeaveTheRunningServerStopped() throws Exception {
        // An installation which runs until the test releases it, or until a reset of the installer cancels it
        var release = new CountDownLatch(1);
        var runs = new AtomicInteger();
        String blockingTask = "settingsConfigurableBlockingTask";
        ServerInstallerManager.getInstance().registerFactory(blockingTask, (json, descriptor) ->
                new InstallerTask(null, "run", null, null, descriptor) {
                    @Override
                    public boolean run(@NotNull InstallerContext context) {
                        runs.incrementAndGet();
                        try {
                            while (!release.await(10, TimeUnit.MILLISECONDS)) {
                                ProgressManager.checkCanceled();
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return true;
                    }
                });
        AtomicInteger starts = new AtomicInteger();
        AtomicInteger stops = new AtomicInteger();
        var server = createMockUserDefined("Slowly Installed Server", "slow-ls --stdio",
                "{\"run\": {\"" + blockingTask + "\": {}}}", starts, stops);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server, List.of());
        addedDefinitions.add(server);
        TestDialog previous = TestDialogManager.setTestDialog(message -> Messages.OK);
        var manager = LanguageServerManager.getInstance(getProject());
        try {
            manager.start(server, new LanguageServerManager.StartOptions().setForceStart(true));
            PlatformTestUtil.waitWithEventsDispatching("the server must start",
                    () -> starts.get() == 1 && manager.getServerStatus(server.getId()) == ServerStatus.started, 10);
            configurable.reset();
            selectDefinitions(server);
            AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
            AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
            var installer = (ServerInstallerBase) server.getServerInstaller();
            assertNotNull(installer);

            perform(reinstallAction);
            PlatformTestUtil.waitWithEventsDispatching("the reinstallation, which stopped the server, must run its task",
                    () -> runs.get() == 1 && installer.isInstalling() && stops.get() >= 1, 10);
            assertFalse("a second Reinstall would end the running one, and the restart of the server with it (#2657)",
                    update(reinstallAction).isEnabled());
            assertFalse(update(installAction).isEnabled());

            // As an action that runs before its update, as a double click can
            perform(reinstallAction);
            perform(installAction);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertTrue("the running installation must go on", installer.isInstalling());

            release.countDown();
            PlatformTestUtil.waitWithEventsDispatching("the installation must start again the server which it stopped",
                    () -> !installer.isInstalling() && starts.get() == 2
                            && manager.getServerStatus(server.getId()) == ServerStatus.started, 10);
            assertEquals("the task must have run once, without a second installation", 1, runs.get());
            assertTrue(update(reinstallAction).isEnabled());
        } finally {
            release.countDown();
            ServerInstallerManager.getInstance().unregisterFactory(blockingTask);
            manager.stop(server, new LanguageServerManager.StopOptions().setWillDisable(false));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            TestDialogManager.setTestDialog(previous);
        }
    }

    public void testStartOnlyInstallerSilentOnStartupButNotifiesOnExplicitUserAction() throws Exception {
        String startOnlyInstallerJson = """
                {
                  "name": "Start-Only Installer",
                  "start": {
                    "exec": {
                      "command": "echo ready"
                    }
                  }
                }""";
        var startOnlyServer = addUserDefined("Start Only Server", "start-only --stdio", startOnlyInstallerJson);
        configurable.reset();
        selectDefinitions(startOnlyServer);

        List<Notification> busNotifications = captureNotifications(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, null);
        List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));

        // Automatic startup must silently succeed without "Nothing to install" and mark installAlreadyDone
        ServerInstallationStatus startupStatus = startOnlyServer.getServerInstaller()
                .checkInstallation()
                .get(10, TimeUnit.SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(ServerInstallationStatus.INSTALLED, startupStatus);
        assertTrue("Automatic startup on start-only installer must not notify", busNotifications.isEmpty());
        var itemSettings = UserDefinedLanguageServerSettings.getInstance()
                .getUserDefinedLanguageServerSettings(startOnlyServer.getId());
        assertNotNull(itemSettings);
        assertTrue("Automatic startup must persist installAlreadyDone", itemSettings.isInstallAlreadyDone());

        // Explicit Install if Needed & Reinstall in Settings still report "Nothing to install"
        AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
        AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");

        perform(installAction);
        PlatformTestUtil.waitWithEventsDispatching("Explicit Install on start-only must notify Nothing to install",
                () -> settingsFeedback.size() == 1, 10);
        assertEquals(NotificationType.WARNING, settingsFeedback.get(0).notification().getType());
        assertEquals("Nothing to install for Start-Only Installer (language server).",
                settingsFeedback.get(0).notification().getTitle());

        perform(reinstallAction);
        PlatformTestUtil.waitWithEventsDispatching("Explicit Reinstall on start-only must notify Nothing to install",
                () -> settingsFeedback.size() == 2, 10);
        assertEquals(NotificationType.WARNING, settingsFeedback.get(1).notification().getType());
        assertEquals("Nothing to install for Start-Only Installer (language server).",
                settingsFeedback.get(1).notification().getTitle());
    }

    public void testOpenSettingsSyncsInstallerUpdatesPreservingUserEdits() throws Exception {
        String syncTaskName = "settingsSyncReinstallTask";
        ServerInstallerManager.getInstance().registerFactory(syncTaskName, (json, descriptor) ->
                new InstallerTask(null, "syncReinstall", null, null, descriptor) {
                    @Override
                    public boolean run(@NotNull InstallerContext context) {
                        var taskUpdater = context.getCommandLineUpdater();
                        if (taskUpdater == null) {
                            return false;
                        }
                        taskUpdater.setInput("tool", "reinstalled-tool");
                        taskUpdater.setCommandLine("reinstalled-cmd --stdio ${input:tool}");
                        return true;
                    }
                });
        try {
            String reinstallInstallerJson = """
                    {
                      "name": "Sync Reinstall Installer",
                      "run": { "settingsSyncReinstallTask": {} }
                    }""";
            var userDef = addUserDefined("Sync Server", "initial-cmd --socket=${port} ${input:tool}", reinstallInstallerJson);
            userDef.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
            userDef.setInputs(List.of(
                    new UserDefinedInput("tool", "Tool Path", false, false),
                    new UserDefinedInput("extra", "Extra", false, false)));
            userDef.setInputValues(Map.of("tool", "old-tool", "extra", "old-extra"));
            UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings itemSettings =
                    UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(userDef.getId());
            assertNotNull(itemSettings);
            itemSettings.setCommandLine(userDef.getCommandLine());
            itemSettings.setTransport(userDef.getTransport());
            itemSettings.setInputs(UserDefinedInputSettings.toInputSettings(userDef.getInputs()));
            itemSettings.setInputValues(userDef.getInputValues());

            configurable.reset();
            configurable.selectNodeAndInitializeDetails(userDef);
            var node = MasterDetailsComponent.findNodeByObject(
                    (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), userDef);
            assertNotNull(node);
            var lsConfigurable = (LanguageServerConfigurable) node.getConfigurable();
            lsConfigurable.createOptionsPanel();
            lsConfigurable.reset();
            LanguageServerView view = lsConfigurable.getView();
            assertNotNull(view);
            assertFalse(configurable.isModified());

            List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
            configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));

            // 1. End-to-end Reinstall on clean open form: background installer updates commandLine & inputValues -> form syncs cleanly
            AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
            perform(reinstallAction);
            PlatformTestUtil.waitWithEventsDispatching("Reinstall must sync open clean form",
                    () -> settingsFeedback.size() == 1
                            && userDef.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                            && "reinstalled-cmd --stdio ${input:tool}".equals(view.getCommandLine()),
                    10);

            assertEquals("reinstalled-cmd --stdio ${input:tool}", view.getCommandLine());
            assertEquals(UserDefinedTransport.Mode.STDIO, view.getTransport().mode());
            assertEquals("reinstalled-tool", view.getInputValues().get("tool"));
            assertFalse("Clean form synced from installer must remain unmodified", configurable.isModified());
            assertTrue("Actions must stay enabled after installer sync on clean form", update(reinstallAction).isEnabled());

            // 2. Synchronous race guard: if isModified()/apply() runs BEFORE invokeLater drains EDT queue, Settings OK must NOT save stale form values
            UICommandLineUpdater updater = new UICommandLineUpdater(userDef, getProject());
            updater.setInput("tool", "race-tool");
            updater.setCommandLine("pending-race-cmd --stdio ${input:tool}");
            // Intentionally do NOT dispatchAllEventsInIdeEventQueue() before checking isModified() and apply()
            assertFalse("Pending installer update must not look modified", configurable.isModified());
            configurable.apply();
            assertEquals("Pending installer command must not be overwritten by stale form",
                    "pending-race-cmd --stdio ${input:tool}", itemSettings.getCommandLine());
            assertEquals("race-tool", itemSettings.getInputValues().get("tool"));
            assertEquals("pending-race-cmd --stdio ${input:tool}", view.getCommandLine());
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            // 3. User edits workingDir, commandLine, and input "extra", while leaving "tool" unmodified
            view.setWorkingDir("/user/custom/workdir");
            view.setCommandLine("user-edited-cmd ${input:tool}");
            Map<String, String> editedInputs = new java.util.LinkedHashMap<>(view.getInputValues());
            editedInputs.put("extra", "user-extra");
            view.setInputsAndValues(userDef.getInputs(), editedInputs);
            assertTrue(configurable.isModified());

            updater.setInput("tool", "newer-tool");
            updater.setInput("extra", "installer-extra-ignored");
            updater.setCommandLine("installer-cmd-ignored --stdio");
            PlatformTestUtil.waitWithEventsDispatching(
                    "Installer updates must sync unmodified input while preserving user edits",
                    () -> !configurable.hasPendingInstallerUpdates()
                            && "newer-tool".equals(view.getInputValues().get("tool")),
                    10);

            assertFalse(configurable.hasPendingInstallerUpdates());
            assertTrue(configurable.isModified());
            assertEquals("/user/custom/workdir", view.getWorkingDir());
            assertEquals("user-edited-cmd ${input:tool}", view.getCommandLine());
            assertEquals("newer-tool", view.getInputValues().get("tool"));
            assertEquals("user-extra", view.getInputValues().get("extra"));
        } finally {
            ServerInstallerManager.getInstance().unregisterFactory(syncTaskName);
        }
    }

    public void testInstallerSyncKeepsCommandAndTransportCompatible() {
        // Case A: Clean form accepts installer STDIO command + derived STDIO transport together
        var cleanDef = addUserDefined("Compat Clean Server", "custom-server --port ${port}", null);
        cleanDef.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var cleanSettings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(cleanDef.getId());
        assertNotNull(cleanSettings);
        cleanSettings.setCommandLine(cleanDef.getCommandLine());
        cleanSettings.setTransport(cleanDef.getTransport());

        configurable.reset();
        configurable.selectNodeAndInitializeDetails(cleanDef);
        var cleanNode = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), cleanDef);
        assertNotNull(cleanNode);
        var cleanConfigurable = (LanguageServerConfigurable) cleanNode.getConfigurable();
        cleanConfigurable.createOptionsPanel();
        cleanConfigurable.reset();
        LanguageServerView cleanView = cleanConfigurable.getView();
        assertNotNull(cleanView);
        assertFalse(configurable.isModified());

        UICommandLineUpdater cleanUpdater = new UICommandLineUpdater(cleanDef, getProject());
        cleanUpdater.setCommandLine("stdio-server --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Clean form must accept installer STDIO command and derived STDIO transport together",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "stdio-server --stdio".equals(cleanView.getCommandLine())
                        && cleanView.getTransport().mode() == UserDefinedTransport.Mode.STDIO,
                10);
        assertFalse(configurable.isModified());
        assertEmpty(cleanView.validateFields());

        // Case B: User edits socket command while retaining socket transport; installer updates command + transport to STDIO
        var socketDef = addUserDefined("Compat Socket Server", "custom-server --port ${port}", null);
        socketDef.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        socketDef.setInputs(List.of(
                new UserDefinedInput("tool", "Tool Path", false, false),
                new UserDefinedInput("extra", "Extra", false, false)));
        socketDef.setInputValues(Map.of("tool", "old-tool", "extra", "old-extra"));
        var socketSettings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(socketDef.getId());
        assertNotNull(socketSettings);
        socketSettings.setCommandLine(socketDef.getCommandLine());
        socketSettings.setTransport(socketDef.getTransport());
        socketSettings.setInputs(UserDefinedInputSettings.toInputSettings(socketDef.getInputs()));
        socketSettings.setInputValues(socketDef.getInputValues());

        configurable.reset();
        configurable.selectNodeAndInitializeDetails(socketDef);
        var socketNode = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), socketDef);
        assertNotNull(socketNode);
        var socketConfigurable = (LanguageServerConfigurable) socketNode.getConfigurable();
        socketConfigurable.createOptionsPanel();
        socketConfigurable.reset();
        LanguageServerView socketView = socketConfigurable.getView();
        assertNotNull(socketView);
        assertFalse(configurable.isModified());

        // User edits socket command and "extra" input, leaving transport (START_AND_ACCEPT) and "tool" input untouched
        socketView.setCommandLine("user-socket-server --port ${port} ${input:tool}");
        Map<String, String> editedInputs = new java.util.LinkedHashMap<>(socketView.getInputValues());
        editedInputs.put("extra", "user-extra");
        socketView.setInputsAndValues(socketDef.getInputs(), editedInputs);
        assertTrue(configurable.isModified());

        UICommandLineUpdater socketUpdater = new UICommandLineUpdater(socketDef, getProject());
        socketUpdater.setInput("tool", "installer-tool-1");
        socketUpdater.setInput("extra", "installer-extra-ignored");
        socketUpdater.setCommandLine("installer-stdio-1 --stdio ${input:tool}");
        PlatformTestUtil.waitWithEventsDispatching(
                "Installer update 1 must sync unmodified input while preserving user socket command and socket transport",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installer-tool-1".equals(socketView.getInputValues().get("tool")),
                10);
        assertEquals("user-socket-server --port ${port} ${input:tool}", socketView.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, socketView.getTransport().mode());
        assertEquals("installer-tool-1", socketView.getInputValues().get("tool"));
        assertEquals("user-extra", socketView.getInputValues().get("extra"));
        assertEmpty(socketView.validateFields());

        // Case D & E: Repeated installer updates preserve user-edited socket command, socket transport, and user-edited input
        socketUpdater.setInput("tool", "installer-tool-2");
        socketUpdater.setInput("extra", "installer-extra-ignored-2");
        socketUpdater.setCommandLine("installer-stdio-2 --stdio ${input:tool}");
        PlatformTestUtil.waitWithEventsDispatching(
                "Repeated installer update 2 must preserve user socket command, transport, and edited input",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installer-tool-2".equals(socketView.getInputValues().get("tool")),
                10);
        assertEquals("user-socket-server --port ${port} ${input:tool}", socketView.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, socketView.getTransport().mode());
        assertEquals("installer-tool-2", socketView.getInputValues().get("tool"));
        assertEquals("user-extra", socketView.getInputValues().get("extra"));
        assertEmpty(socketView.validateFields());
        assertTrue(configurable.isModified());

        // Case C: Transport edited only -> preserve BOTH current command and user-selected transport, and validate
        configurable.selectNodeAndInitializeDetails(cleanDef);
        var cleanNode2 = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), cleanDef);
        assertNotNull(cleanNode2);
        var cleanConfigurable2 = (LanguageServerConfigurable) cleanNode2.getConfigurable();
        cleanConfigurable2.createOptionsPanel();
        cleanConfigurable2.reset();
        LanguageServerView cleanView2 = cleanConfigurable2.getView();
        assertNotNull(cleanView2);
        assertFalse(cleanConfigurable2.isModified());
        cleanView2.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        cleanUpdater.setCommandLine("installer-stdio-3 --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Transport-only edit must preserve both current command and user-selected transport",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installer-stdio-3 --stdio".equals(cleanDef.getCommandLine()),
                10);
        assertEquals("stdio-server --stdio", cleanView2.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, cleanView2.getTransport().mode());
        var socketPortErrors = cleanView2.validateFields();
        assertTrue("Expected socket ${port} validation error for incompatible command/transport",
                socketPortErrors.stream().anyMatch(info ->
                        LanguageServerBundle.message("language.server.validation.socket.port.macro",
                                UserDefinedTransport.PORT_MACRO).equals(info.message)));

        // Repeated installer update after Case C still preserves both form command and transport
        cleanUpdater.setCommandLine("installer-stdio-3b --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Repeated installer update after transport-only edit must preserve both command and transport",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installer-stdio-3b --stdio".equals(cleanDef.getCommandLine()),
                10);
        assertEquals("stdio-server --stdio", cleanView2.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, cleanView2.getTransport().mode());

        // Case D: Both command and transport edited -> preserve BOTH across initial and repeated installer updates
        cleanView2.setCommandLine("user-socket-explicit --port ${port}");
        cleanView2.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.STDIO, null, 0));
        cleanUpdater.setCommandLine("installer-stdio-4 --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Explicit user command and STDIO transport must both be preserved",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installer-stdio-4 --stdio".equals(cleanDef.getCommandLine()),
                10);
        assertEquals("user-socket-explicit --port ${port}", cleanView2.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.STDIO, cleanView2.getTransport().mode());
        var stdioPortWarnings = cleanView2.validateFields();
        assertTrue("Expected STDIO ${port} validation warning for incompatible command/transport",
                stdioPortWarnings.stream().anyMatch(info ->
                        LanguageServerBundle.message("language.server.validation.stdio.port.macro",
                                UserDefinedTransport.PORT_MACRO).equals(info.message)));

        cleanUpdater.setCommandLine("installer-stdio-5 --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Repeated installer update after editing both fields must preserve both command and transport",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installer-stdio-5 --stdio".equals(cleanDef.getCommandLine()),
                10);
        assertEquals("user-socket-explicit --port ${port}", cleanView2.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.STDIO, cleanView2.getTransport().mode());
    }

    public void testApplyBeforeInstallerEventQueuedPreservesPersistedCommandAndTransport() throws Exception {
        var def = addUserDefined("Apply Race Server", "initial-cmd --stdio", null);
        configurable.reset();
        configurable.selectNodeAndInitializeDetails(def);
        var node = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), def);
        assertNotNull(node);
        var lsConfigurable = (LanguageServerConfigurable) node.getConfigurable();
        lsConfigurable.createOptionsPanel();
        lsConfigurable.reset();
        LanguageServerView view = lsConfigurable.getView();
        assertNotNull(view);
        assertEquals("initial-cmd --stdio", view.getCommandLine());
        assertFalse(configurable.isModified());

        // User makes an unrelated edit without touching command or transport
        view.setWorkingDir("C:/temp/unrelated");
        assertTrue(configurable.isModified());

        // Installer persists command B and socket transport BEFORE publishing the UpdatedBy.INSTALLER event
        var socketTransport = new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0);
        def.setCommandLine("installed-cmd --port ${port}");
        def.setTransport(socketTransport);
        var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(def.getId());
        assertNotNull(settings);
        settings.setCommandLine("installed-cmd --port ${port}");
        settings.setTransport(socketTransport);
        UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(def.getId(), settings);

        // Pending event set is still empty when Apply runs
        assertFalse(configurable.hasPendingInstallerUpdates());
        configurable.apply();

        assertEquals("installed-cmd --port ${port}", def.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, def.getTransport().mode());
        assertEquals("installed-cmd --port ${port}", settings.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, settings.getTransport().mode());
        assertEquals("C:/temp/unrelated", settings.getWorkingDir());
        assertEquals("installed-cmd --port ${port}", view.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, view.getTransport().mode());

        // Publish the delayed UpdatedBy.INSTALLER event; Settings must remain synchronized
        LanguageServersRegistry.getInstance().handleChangeEvent(
                new com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent(
                        com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.INSTALLER,
                        getProject(),
                        def,
                        false, true, false, false, false, false, false, false, false));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("installed-cmd --port ${port}", view.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, view.getTransport().mode());
        assertFalse(configurable.isModified());
    }

    public void testApplyCommitRaceWithConcurrentInstallerUpdate() throws Exception {
        var def = addUserDefined("Apply Commit Race Server", "initial-cmd --port ${port}", null);
        def.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var initialSettings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(def.getId());
        assertNotNull(initialSettings);
        initialSettings.setTransport(def.getTransport());
        configurable.reset();
        configurable.selectNodeAndInitializeDetails(def);
        var node = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), def);
        assertNotNull(node);
        var lsConfigurable = (LanguageServerConfigurable) node.getConfigurable();
        lsConfigurable.createOptionsPanel();
        lsConfigurable.reset();
        LanguageServerView view = lsConfigurable.getView();
        assertNotNull(view);

        // User edits only workingDir
        view.setWorkingDir("C:/temp/race-workdir");
        assertTrue(configurable.isModified());

        // Simulate UICommandLineUpdater saving command B + STDIO transport after apply's initial sync
        // and right before apply() acquires synchronized(def) to commit.
        var updaterReady = new CountDownLatch(1);
        var updaterDone = new CountDownLatch(1);
        view.setBeforeApplyServerDefinitionCommit(() -> {
            Thread installerThread = new Thread(() -> {
                updaterReady.countDown();
                new UICommandLineUpdater(def, getProject()).setCommandLine("race-installed-cmd --stdio");
                updaterDone.countDown();
            }, "test-installer-commit-race");
            installerThread.start();
            try {
                assertTrue(updaterReady.await(5, TimeUnit.SECONDS));
                assertTrue(updaterDone.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeException(e);
            }
        });

        configurable.apply();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(def.getId());
        assertNotNull(settings);
        assertEquals("race-installed-cmd --stdio", def.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.STDIO, def.getTransport().mode());
        assertEquals("race-installed-cmd --stdio", settings.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.STDIO, settings.getTransport().mode());
        assertEquals("C:/temp/race-workdir", settings.getWorkingDir());
        assertEquals("race-installed-cmd --stdio", view.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.STDIO, view.getTransport().mode());
        assertFalse(configurable.isModified());
    }

    public void testCrossProjectInstallerUpdateSyncsOpenSettingsInAnotherProject() throws Exception {
        Project projectB = com.intellij.openapi.project.ProjectManager.getInstance().getDefaultProject();
        assertNotSame(getProject(), projectB);

        var sharedDef = addUserDefined("Cross Project Server", "initial-shared --stdio", null);
        configurable.reset();
        configurable.selectNodeAndInitializeDetails(sharedDef);
        var node = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), sharedDef);
        assertNotNull(node);
        var lsConfigurable = (LanguageServerConfigurable) node.getConfigurable();
        lsConfigurable.createOptionsPanel();
        lsConfigurable.reset();
        LanguageServerView viewA = lsConfigurable.getView();
        assertNotNull(viewA);
        assertFalse(configurable.isModified());

        // 1 & 2 & 3. Project B updates shared server via UICommandLineUpdater; Project A refreshes unedited fields
        UICommandLineUpdater updaterB = new UICommandLineUpdater(sharedDef, projectB);
        updaterB.setCommandLine("installed-from-project-b --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Project A Settings must synchronize installer update originated from Project B",
                () -> !configurable.hasPendingInstallerUpdates()
                        && "installed-from-project-b --stdio".equals(viewA.getCommandLine()),
                10);
        assertFalse(configurable.isModified());

        // 4 & 5. Unrelated edit in Project A applies cleanly without overwriting installed command
        viewA.setWorkingDir("C:/temp/project-a");
        assertTrue(configurable.isModified());
        configurable.apply();
        assertEquals("installed-from-project-b --stdio", sharedDef.getCommandLine());
        var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(sharedDef.getId());
        assertNotNull(settings);
        assertEquals("installed-from-project-b --stdio", settings.getCommandLine());
        assertEquals("C:/temp/project-a", settings.getWorkingDir());

        // 6. Genuine command and transport edits in Project A stay protected against subsequent Project B updates
        viewA.setCommandLine("user-a-socket --port ${port}");
        viewA.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        assertTrue(configurable.isModified());

        updaterB.setCommandLine("installed-from-project-b-2 --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Project A genuine command/transport edits must remain protected after second Project B update",
                () -> !configurable.hasPendingInstallerUpdates(),
                10);
        assertEquals("user-a-socket --port ${port}", viewA.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, viewA.getTransport().mode());
    }

    public void testConsecutiveInstallerUpdatesDoNotAdvanceBaselineForUserEditedFields() {
        var def = addUserDefined("Consecutive Baseline Server", "cmd-A --stdio", null);
        def.setInputs(List.of(new UserDefinedInput("tool", "Tool", false, false)));
        def.setInputValues(Map.of("tool", "val-A"));
        var settings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(def.getId());
        assertNotNull(settings);
        settings.setInputs(UserDefinedInputSettings.toInputSettings(def.getInputs()));
        settings.setInputValues(def.getInputValues());

        configurable.reset();
        configurable.selectNodeAndInitializeDetails(def);
        var node = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), def);
        assertNotNull(node);
        var lsConfigurable = (LanguageServerConfigurable) node.getConfigurable();
        lsConfigurable.createOptionsPanel();
        lsConfigurable.reset();
        LanguageServerView view = lsConfigurable.getView();
        assertNotNull(view);

        // User edits command to cmd-B and input "tool" to val-B without applying
        view.setCommandLine("cmd-B --stdio");
        view.setInputsAndValues(def.getInputs(), Map.of("tool", "val-B"));

        // Installer update 1 persists the same values cmd-B and val-B (must NOT advance user-edited baselines)
        UICommandLineUpdater updater = new UICommandLineUpdater(def, getProject());
        updater.setInput("tool", "val-B");
        updater.setCommandLine("cmd-B --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "First installer update must preserve user-edited command and input",
                () -> !configurable.hasPendingInstallerUpdates(),
                10);
        assertEquals("cmd-B --stdio", view.getCommandLine());
        assertEquals("val-B", view.getInputValues().get("tool"));

        // Installer update 2 persists cmd-C and val-C -> user-edited cmd-B and val-B must still survive
        updater.setInput("tool", "val-C");
        updater.setCommandLine("cmd-C --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Second installer update must still preserve user-edited command and input",
                () -> !configurable.hasPendingInstallerUpdates(),
                10);
        assertEquals("cmd-B --stdio", view.getCommandLine());
        assertEquals("val-B", view.getInputValues().get("tool"));

        // Command + transport pair: user edits transport only to START_AND_ACCEPT,
        // installer 1 persists START_AND_ACCEPT + pair-B, installer 2 persists STDIO + pair-C -> both user values survive
        var cleanDef = addUserDefined("Consecutive Pair Server", "pair-A --stdio", null);
        cleanDef.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.STDIO, null, 0));
        var cleanSettings = UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(cleanDef.getId());
        assertNotNull(cleanSettings);
        cleanSettings.setTransport(cleanDef.getTransport());

        configurable.reset();
        configurable.selectNodeAndInitializeDetails(cleanDef);
        var pairNode = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), cleanDef);
        assertNotNull(pairNode);
        var pairConfigurable = (LanguageServerConfigurable) pairNode.getConfigurable();
        pairConfigurable.createOptionsPanel();
        pairConfigurable.reset();
        LanguageServerView pairView = pairConfigurable.getView();
        assertNotNull(pairView);

        pairView.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var startAndAccept = new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0);
        cleanDef.setCommandLine("pair-B --port ${port}");
        cleanDef.setTransport(startAndAccept);
        cleanSettings.setCommandLine("pair-B --port ${port}");
        cleanSettings.setTransport(startAndAccept);
        UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(cleanDef.getId(), cleanSettings);
        LanguageServersRegistry.getInstance().handleChangeEvent(
                new com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent(
                        com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.INSTALLER,
                        getProject(),
                        cleanDef,
                        false, true, false, false, false, false, false, false, false));
        PlatformTestUtil.waitWithEventsDispatching(
                "Pair update 1 must keep user transport and original command",
                () -> !configurable.hasPendingInstallerUpdates(),
                10);
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, cleanDef.getTransport().mode());
        assertEquals("pair-A --stdio", pairView.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, pairView.getTransport().mode());

        UICommandLineUpdater pairUpdater = new UICommandLineUpdater(cleanDef, getProject());
        pairUpdater.setCommandLine("pair-C --stdio");
        PlatformTestUtil.waitWithEventsDispatching(
                "Pair update 2 must still keep user transport and original command",
                () -> !configurable.hasPendingInstallerUpdates(),
                10);
        assertEquals(UserDefinedTransport.Mode.STDIO, cleanDef.getTransport().mode());
        assertEquals("pair-A --stdio", pairView.getCommandLine());
        assertEquals(UserDefinedTransport.Mode.START_AND_ACCEPT, pairView.getTransport().mode());
    }

    public void testExplicitInstallIfNeededShowsAlreadyInstalledFeedback() throws Exception {
        String checkPassTask = "settingsCheckPassTask";
        AtomicInteger checkRuns = new AtomicInteger();
        AtomicInteger installRuns = new AtomicInteger();
        ServerInstallerManager.getInstance().registerFactory(checkPassTask, (json, descriptor) ->
                new InstallerTask(null, "checkPass", null, null, descriptor) {
            @Override
            public boolean run(@NotNull InstallerContext context) {
                if (context.getAction() == InstallerContext.InstallerAction.CHECK) {
                    checkRuns.incrementAndGet();
                } else {
                    installRuns.incrementAndGet();
                }
                return true;
            }
        });
        try {
            String installerJson = """
                    {
                      "name": "Already Installed Server",
                      "check": { "settingsCheckPassTask": {} },
                      "run": { "settingsCheckPassTask": {} }
                    }""";
            var userDef = addUserDefined("Already Installed User", "already-ls --stdio", installerJson);
            configurable.reset();
            selectDefinitions(userDef);

            List<FeedbackRecord> settingsFeedback = new CopyOnWriteArrayList<>();
            configurable.setFeedbackObserver((anchor, notification) -> settingsFeedback.add(new FeedbackRecord(anchor, notification)));

            // 1. Explicit Install if Needed when check passes (initial NOT_INSTALLED -> INSTALLED)
            AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
            perform(installAction);
            PlatformTestUtil.waitWithEventsDispatching("Explicit Install when check passes must show Already installed",
                    () -> settingsFeedback.size() == 1
                            && userDef.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(1, checkRuns.get());
            assertEquals(0, installRuns.get());
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(0).notification().getType());
            assertTrue(settingsFeedback.get(0).notification().getTitle().contains("Already installed"));

            // 2. Explicit Install if Needed again (LanguageServerWrapper.install resets installer, runs check again without run)
            perform(installAction);
            PlatformTestUtil.waitWithEventsDispatching("Explicit Install on INSTALLED server must show Already installed",
                    () -> settingsFeedback.size() == 2
                            && userDef.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(2, checkRuns.get());
            assertEquals(0, installRuns.get());
            assertEquals(NotificationType.INFORMATION, settingsFeedback.get(1).notification().getType());
            assertTrue(settingsFeedback.get(1).notification().getTitle().contains("Already installed"));

            // Fast-path check directly on ServerInstaller when already INSTALLED does not re-run check
            List<Notification> fastPathNotifications = new CopyOnWriteArrayList<>();
            assertEquals(ServerInstallationStatus.INSTALLED, userDef.getServerInstaller()
                    .checkInstallation(new ServerInstallationContext()
                            .setUserInitiated(true)
                            .setStartServerAfterInstallation(false)
                            .setNotificationListener(fastPathNotifications::add))
                    .get(10, TimeUnit.SECONDS));
            assertEquals(2, checkRuns.get());
            assertEquals(0, installRuns.get());
            assertEquals(1, fastPathNotifications.size());
            assertTrue(fastPathNotifications.get(0).getTitle().contains("Already installed"));

            // 3. Automatic startup after reset() stays silent (no Already installed notification)
            userDef.getServerInstaller().reset();
            List<Notification> autoNotifications = captureNotifications(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, "Already installed");
            assertEquals(ServerInstallationStatus.INSTALLED, userDef.getServerInstaller().checkInstallation().get(10, TimeUnit.SECONDS));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertTrue("Automatic startup must not emit Already installed notification", autoNotifications.isEmpty());
        } finally {
            ServerInstallerManager.getInstance().unregisterFactory(checkPassTask);
        }
    }

    public void testHtmlSanitizerTagStackAndUnmatchedClosingTags() {
        // Nested identical tags + extra unmatched closing tag
        assertEquals("<b>outer <b>inner</b> end</b>&lt;/b&gt;",
                LanguageServerListConfigurable.escapePreservingTrustedHtml("<b>outer <b>inner</b> end</b></b>"));

        // Nested different tags
        assertEquals("<ul><li><code>x</code> and <a href=\"https://example.com\">link</a></li></ul>",
                LanguageServerListConfigurable.escapePreservingTrustedHtml(
                        "<ul><li><code>x</code> and <a href=\"https://example.com\">link</a></li></ul>"));

        // Unmatched closing tags
        assertEquals("&lt;/b&gt;&lt;/i&gt;&lt;/a&gt;text&lt;/code&gt;",
                LanguageServerListConfigurable.escapePreservingTrustedHtml("</b></i></a>text</code>"));

        // Mismatched closing tags
        assertEquals("<b><i>text</i></b>",
                LanguageServerListConfigurable.escapePreservingTrustedHtml("<b><i>text</b>"));
        assertEquals("<b><i>text</i></b>&lt;/i&gt;",
                LanguageServerListConfigurable.escapePreservingTrustedHtml("<b><i>text</b></i>"));

        // Large sequence of open tags followed by unmatched closing tags (must stay O(n), not O(n^2))
        int count = 5000;
        String largeInput = "<b>".repeat(count) + "</i>".repeat(count);
        String expectedLargeOutput = "<b>".repeat(count) + "&lt;/i&gt;".repeat(count) + "</b>".repeat(count);
        assertEquals(expectedLargeOutput, LanguageServerListConfigurable.escapePreservingTrustedHtml(largeInput));
    }

    public void testExpiredNotificationDoesNotShowActionableSettingsBalloon() {
        JButton showingAnchor = new JButton("Showing Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);

        List<FeedbackRecord> records = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> records.add(new FeedbackRecord(anchor, notification)));

        AnAction dummyAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
        DataContext context = SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor);
        var event = TestActionEvent.createTestEvent(dummyAction, context);

        // 1. Notification already expired before showSettingsFeedback() -> no balloon, no action links
        AtomicBoolean expiredActionRan = new AtomicBoolean();
        Notification expiredNotification = new Notification(
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Expired Prompt",
                "Should not appear",
                NotificationType.ERROR);
        expiredNotification.addAction(NotificationAction.createSimple("Run Fix",
                () -> expiredActionRan.set(true)));
        expiredNotification.expire();

        configurable.showSettingsFeedback(event, expiredNotification);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue("Already-expired notification must not trigger Settings feedback", records.isEmpty());
        assertNull("Already-expired notification must not create a balloon", configurable.getLastFeedbackBalloon());
        assertNull("Already-expired notification must not create a feedback panel", configurable.getLastFeedbackPanel());
        assertTrue(expiredNotification.isExpired());
        assertFalse(expiredActionRan.get());

        // 1b. Notification expires during balloon creation (between initial check and balloon.show) -> never shown
        AtomicBoolean midExpiredActionRan = new AtomicBoolean();
        Notification midExpiredNotification = new Notification(
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Mid-Creation Expired Prompt",
                "Should never be displayed",
                NotificationType.ERROR);
        midExpiredNotification.addAction(NotificationAction.createSimple("Mid Fix",
                () -> midExpiredActionRan.set(true)));
        configurable.setFeedbackObserver((anchor, notification) -> {
            records.add(new FeedbackRecord(anchor, notification));
            notification.expire();
        });
        configurable.showSettingsFeedback(event, midExpiredNotification);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("Observer must have seen the mid-creation notification", 1, records.size());
        assertNull("Notification expired during balloon creation must not leave a visible balloon",
                configurable.getLastFeedbackBalloon());
        assertNull("Notification expired during balloon creation must not expose a feedback panel",
                configurable.getLastFeedbackPanel());
        assertTrue(midExpiredNotification.isExpired());
        assertFalse(midExpiredActionRan.get());

        configurable.setFeedbackObserver((anchor, notification) -> records.add(new FeedbackRecord(anchor, notification)));

        // 2. Live notification displays its action link in a balloon
        AtomicBoolean liveActionRan = new AtomicBoolean();
        Notification liveNotification = new Notification(
                LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Live Prompt",
                "Click action below",
                NotificationType.ERROR);
        liveNotification.addAction(NotificationAction.createSimple("Live Fix",
                () -> liveActionRan.set(true)));

        configurable.showSettingsFeedback(event, liveNotification);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(2, records.size());
        Balloon liveBalloon = configurable.getLastFeedbackBalloon();
        assertNotNull(liveBalloon);
        assertFalse(liveBalloon.isDisposed());
        JPanel livePanel = configurable.getLastFeedbackPanel();
        assertNotNull(livePanel);
        List<ActionLink> links = UIUtil.findComponentsOfType(livePanel, ActionLink.class);
        assertTrue("Live notification must display its action link",
                links.stream().anyMatch(link -> "Live Fix".equals(link.getText())));

        // 3. Expiring after display prevents action invocation and hides/disposes the balloon
        liveNotification.expire();
        links.stream().filter(link -> "Live Fix".equals(link.getText())).findFirst().orElseThrow().doClick();
        assertFalse("Action must not execute after its notification has expired", liveActionRan.get());
        PlatformTestUtil.waitWithEventsDispatching(
                "Expiring displayed notification must dispose its balloon",
                liveBalloon::isDisposed,
                10);
    }

    /**
     * The links of a message are actions of its notification (#2655), which wait for no answer, as the link of its text
     * didn't: an information whose only actions are links fades as it did, and one with another action stays.
     */
    public void testASettingsBalloonWhoseOnlyActionsAreLinksFades() {
        JButton showingAnchor = new JButton("Showing Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);
        AnAction dummyAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
        DataContext context = SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor);
        var event = TestActionEvent.createTestEvent(dummyAction, context);

        Notification withLinks = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Installed", "See the docs.", NotificationType.INFORMATION);
        withLinks.addAction(new NotificationLinks.LinkAction("the docs", "https://example.com/docs"));
        configurable.showSettingsFeedback(event, withLinks);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertNotNull(configurable.getLastFeedbackBalloon());
        assertEquals(7000L, configurable.getLastFeedbackFadeoutTime());
        configurable.getLastFeedbackBalloon().hide();

        Notification withAnAction = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Installed", "See the docs.", NotificationType.INFORMATION);
        withAnAction.addAction(new NotificationLinks.LinkAction("the docs", "https://example.com/docs"));
        withAnAction.addAction(NotificationAction.createSimple("Restart", () -> {}));
        configurable.showSettingsFeedback(event, withAnAction);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertNotNull(configurable.getLastFeedbackBalloon());
        assertEquals(0L, configurable.getLastFeedbackFadeoutTime());
        configurable.getLastFeedbackBalloon().hide();
        withLinks.expire();
        withAnAction.expire();
    }

    public void testSettingsFeedbackConcurrentExpiryBeforeAndDuringRegistration() throws Exception {
        JButton showingAnchor = new JButton("Concurrent Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);

        AnAction dummyAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
        DataContext context = SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor);
        var event = TestActionEvent.createTestEvent(dummyAction, context);

        List<Throwable> errors = new CopyOnWriteArrayList<>();
        for (int i = 0; i < 20; i++) {
            Notification notification = new Notification(
                    LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                    "Concurrent Prompt " + i,
                    "Message " + i,
                    NotificationType.ERROR);
            notification.addAction(NotificationAction.createSimple("Fix", () -> {}));

            // Pre-publication registration runs on installer thread before expire() can happen
            configurable.prepareSettingsFeedback(notification);

            CountDownLatch startLatch = new CountDownLatch(1);
            Thread expireThread = new Thread(() -> {
                try {
                    startLatch.await();
                    notification.expire();
                } catch (Throwable t) {
                    errors.add(t);
                }
            }, "test-concurrent-expire-" + i);
            expireThread.start();

            startLatch.countDown();
            configurable.showSettingsFeedback(event, notification);
            expireThread.join(5000);
            assertFalse("Expiry thread must finish", expireThread.isAlive());
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

            Balloon balloon = configurable.getLastFeedbackBalloon();
            if (balloon != null) {
                PlatformTestUtil.waitWithEventsDispatching(
                        "Expired concurrent notification must dispose its balloon",
                        balloon::isDisposed,
                        10);
            }
        }
        assertTrue("No concurrency errors expected: " + errors, errors.isEmpty());
    }

    public void testAPreparedNotificationWhichExpiresWhileTheSettingsShowIt_getsNoSecondExpiryHandler() {
        JButton showingAnchor = new JButton("Expiring Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);
        var event = TestActionEvent.createTestEvent(
                actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text"),
                SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor));
        AtomicInteger expiryHandlers = new AtomicInteger();
        Notification notification = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Expiring Prompt", "Message", NotificationType.ERROR) {
            @Override
            public @NotNull Notification whenExpired(@NotNull Runnable whenExpired) {
                expiryHandlers.incrementAndGet();
                return super.whenExpired(whenExpired);
            }
        };
        notification.addAction(NotificationAction.createSimple("Fix", () -> {}));
        configurable.prepareSettingsFeedback(notification);
        assertEquals(1, expiryHandlers.get());
        // The installer thread expires the prompt while the page shows it: after its first check, before its balloon
        configurable.setFeedbackObserver((anchor, shown) -> shown.expire());

        configurable.showSettingsFeedback(event, notification);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("a second whenExpired, while expire() runs the handlers on the installer thread, would throw "
                + "ConcurrentModificationException", 1, expiryHandlers.get());
        Balloon balloon = configurable.getLastFeedbackBalloon();
        assertTrue("the balloon of the expired prompt must not stay", balloon == null || balloon.isDisposed());
    }

    public void testNotificationHistoryPreservedAcrossBalloonCloseAndSettingsDisposal() throws Exception {
        JButton showingAnchor = new JButton("Showing Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);
        var event = TestActionEvent.createTestEvent(
                actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text"),
                SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor),
                new MouseEvent(showingAnchor, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 1, 1, 1, false));

        // 1 & 8. Ordinary "Installation failed" notification with action stays unexpired after balloon close and action click
        AtomicInteger showLogCount = new AtomicInteger();
        Notification installFailed = new Notification(
                ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                "Installation failed",
                "Check log",
                NotificationType.ERROR);
        installFailed.addAction(NotificationAction.createSimple("Show Log",
                showLogCount::incrementAndGet));
        assertFalse("Ordinary notification with actions must not be classified as waiting installer prompt",
                ShowMessageTask.isWaitingInstallerPrompt(installFailed));

        configurable.showSettingsFeedback(event, installFailed);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        Balloon failedBalloon = configurable.getLastFeedbackBalloon();
        assertNotNull(failedBalloon);
        failedBalloon.hide();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("Closing ordinary Settings balloon must not expire Installation failed notification",
                installFailed.isExpired());

        configurable.showSettingsFeedback(event, installFailed);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        JPanel failedPanel = configurable.getLastFeedbackPanel();
        assertNotNull(failedPanel);
        ActionLink showLogLink = UIUtil.findComponentsOfType(failedPanel, ActionLink.class).stream()
                .filter(link -> "Show Log".equals(link.getText()))
                .findFirst()
                .orElseThrow();
        showLogLink.doClick();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("Ordinary notification action must run", 1, showLogCount.get());
        assertFalse("Clicking ordinary notification action must not expire notification history",
                installFailed.isExpired());

        // 2 & 3. "Install error" with Show Log is not a waiting prompt and stays unexpired after disposeUIResources()
        Notification installError = new Notification(
                ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                "Install error",
                "Malformed installer",
                NotificationType.ERROR);
        installError.addAction(NotificationAction.createSimple("Show Log",
                showLogCount::incrementAndGet));
        assertFalse("Install error with Show Log must not be classified as waiting installer prompt",
                ShowMessageTask.isWaitingInstallerPrompt(installError));

        LanguageServerListConfigurable disposableConfigurable = new LanguageServerListConfigurable(getProject());
        disposableConfigurable.createComponent();
        disposableConfigurable.reset();
        disposableConfigurable.showSettingsFeedback(event, installError);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        Balloon errorBalloon = disposableConfigurable.getLastFeedbackBalloon();
        assertNotNull(errorBalloon);

        disposableConfigurable.disposeUIResources();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertTrue("Disposing Settings must dispose its balloon", errorBalloon.isDisposed());
        assertFalse("Disposing Settings must not expire Install error notification", installError.isExpired());
        assertFalse("Disposing Settings must not expire Installation failed notification", installFailed.isExpired());

        // 5. Genuine ShowMessageTask prompt arriving after Settings has closed stays active and answerable via IDE notification
        String postCloseTask = "postClosePromptTask";
        AtomicInteger postCloseTaskRuns = new AtomicInteger();
        ServerInstallerManager.getInstance().registerFactory(postCloseTask, (json, descriptor) ->
                new InstallerTask(null, "Fix After Close", null, null, descriptor) {
            @Override
            public boolean run(@NotNull InstallerContext context) {
                postCloseTaskRuns.incrementAndGet();
                return true;
            }
        });
        try {
            var server = addUserDefined("Post Close Prompt Server", "post-close --stdio", """
                    {
                      "name": "Post Close Prompt Server",
                      "run": {
                        "showMessage": {
                          "name": "Missing tool",
                          "content": "Install missing tool",
                          "actions": [
                            { "postClosePromptTask": { "name": "Fix Now" } }
                          ]
                        }
                      }
                    }""");
            List<Notification> busPrompts = captureNotifications(
                    ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, "Missing tool");
            PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () -> {
                var installContext = new ServerInstallationContext()
                        .setForceInstall(true)
                        .setUserInitiated(true)
                        .setNotificationListener(n -> disposableConfigurable.showSettingsFeedback(event, n));
                var installFuture = CompletableFuture.supplyAsync(
                                () -> server.getServerInstaller().checkInstallation(installContext),
                                AppExecutorUtil.getAppExecutorService())
                        .thenCompose(Function.identity());
                PlatformTestUtil.waitWithEventsDispatching("Waiting for genuine ShowMessageTask prompt",
                        () -> !busPrompts.isEmpty(), 10);
                Notification prompt = busPrompts.get(0);
                assertTrue("ShowMessageTask prompt with actions must be identified as waiting prompt",
                        ShowMessageTask.isWaitingInstallerPrompt(prompt));
                assertFalse("Prompt arriving after Settings closed must stay active", prompt.isExpired());
                assertEquals(ServerInstallationStatus.INSTALLING, server.getServerInstaller().getStatus());

                ActionUtil.performAction(
                        prompt.getActions().get(0),
                        TestActionEvent.createTestEvent(prompt.getActions().get(0)));
                PlatformTestUtil.waitWithEventsDispatching("Answering prompt via IDE notification must finish install",
                        () -> installFuture.isDone()
                                && postCloseTaskRuns.get() == 1
                                && server.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                        10);
                assertFalse("Answered prompt must remain in notification history", prompt.isExpired());
            });
        } finally {
            ServerInstallerManager.getInstance().unregisterFactory(postCloseTask);
        }
    }

    public void testModalSettingsFeedbackPreservesActionsHtmlEscapingFadeoutAndFallbacks() throws Exception {
        var browser = RecordingBrowserLauncher.install(getTestRootDisposable());
        // D6: HTML escaping preserves trusted tags & escapes untrusted / plain-text characters
        Notification htmlCheck = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Install <server> & \"tools\"",
                "<b>Bold</b> <i>italic</i> <code>A &lt; B</code><ul><li>item</li></ul><p>para</p><br><a href=\"https://example.com\">Docs</a> <script>bad()</script> raw & text",
                NotificationType.INFORMATION);
        String formatted = LanguageServerListConfigurable.formatNotificationHtml(htmlCheck);
        assertTrue(formatted.contains("<b>Install &lt;server&gt; &amp; &quot;tools&quot;</b>"));
        assertTrue(formatted.contains("<code>A &lt; B</code>"));
        assertTrue(formatted.contains("<ul><li>item</li></ul>"));
        assertTrue(formatted.contains("<a href=\"https://example.com\">Docs</a>"));
        assertTrue(formatted.contains("&lt;script&gt;bad()&lt;/script&gt;"));
        assertTrue(formatted.contains("raw &amp; text"));

        Notification unbalanced = new Notification(LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID,
                "Unclosed <b>bold",
                "Orphan </b> tag <a href=\"https://example.com\">open",
                NotificationType.INFORMATION);
        assertEquals("<b>Unclosed <b>bold</b></b><br/>Orphan &lt;/b&gt; tag <a href=\"https://example.com\">open</a>",
                LanguageServerListConfigurable.formatNotificationHtml(unbalanced));

        // B1/B2/B3: Modal balloon preserves Notification actions, error fadeout = 0, hidden anchor falls back to myTree & Messages
        Object modalToken = new Object();
        JButton showingAnchor = new JButton("Showing Anchor") {
            @Override
            public boolean isShowing() {
                return true;
            }
        };
        showingAnchor.setSize(100, 24);
        JRootPane rootPane = new JRootPane();
        rootPane.getContentPane().add(showingAnchor);

        JButton hiddenContextMenuAnchor = new JButton("Hidden Menu Item") {
            @Override
            public boolean isShowing() {
                return false;
            }
        };

        String modalFixTask = "modalActionExecTask";
        AtomicInteger fixTaskRunCount = new AtomicInteger();
        ServerInstallerManager.getInstance().registerFactory(modalFixTask, (json, descriptor) ->
                new InstallerTask(null, "Fix Now", null, null, descriptor) {
            @Override
            public boolean run(@NotNull InstallerContext context) {
                fixTaskRunCount.incrementAndGet();
                return true;
            }
        });

        var userWithActionTask = addUserDefined("Modal Action Server", "modal-ls --stdio", """
                {
                  "name": "Modal Action Server",
                  "run": {
                    "showMessage": {
                      "name": "Runtime <missing> & required",
                      "content": "<p>Install <code>tool</code> or click <a href=\\"https://example.com\\">help</a>.</p>",
                      "actions": [
                        {
                          "modalActionExecTask": {
                            "name": "Fix Now"
                          }
                        }
                      ]
                    }
                  }
                }""");
        configurable.reset();
        selectDefinitions(userWithActionTask);

        List<FeedbackRecord> records = new CopyOnWriteArrayList<>();
        AtomicBoolean inModal = new AtomicBoolean();
        Runnable enterModalIfNeeded = () -> {
            if (inModal.compareAndSet(false, true)) {
                LaterInvocator.enterModal(modalToken);
            }
        };
        Runnable leaveModalIfActive = () -> {
            if (inModal.compareAndSet(true, false)) {
                LaterInvocator.leaveModal(modalToken);
            }
        };
        configurable.setFeedbackObserver((anchor, notification) -> {
            enterModalIfNeeded.run();
            records.add(new FeedbackRecord(anchor, notification));
        });

        AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");
        try {
            PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () -> {
            performWithComponent(reinstallAction, showingAnchor);
            PlatformTestUtil.waitWithEventsDispatching("Expected showMessage error feedback in modal state",
                    () -> records.size() == 1, 10);

            Notification shownNotification = records.get(0).notification();
            assertEquals(NotificationType.ERROR, shownNotification.getType());
            assertEquals(0L, configurable.getLastFeedbackFadeoutTime());
            Balloon balloon = configurable.getLastFeedbackBalloon();
            assertNotNull("Modal state with showing component must create a real Balloon", balloon);
            assertFalse(balloon.isDisposed());

            // Outside click and outside key press must not dismiss an actionable prompt
            showingAnchor.dispatchEvent(new MouseEvent(showingAnchor, MouseEvent.MOUSE_PRESSED,
                    System.currentTimeMillis(), 0, 1, 1, 1, false));
            showingAnchor.dispatchEvent(new KeyEvent(showingAnchor, KeyEvent.KEY_PRESSED,
                    System.currentTimeMillis(), 0, KeyEvent.VK_ESCAPE, KeyEvent.CHAR_UNDEFINED));
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertFalse("Outside click/key must not dispose actionable balloon", balloon.isDisposed());
            assertFalse("Outside click/key must not expire actionable notification", shownNotification.isExpired());

            JPanel panel = configurable.getLastFeedbackPanel();
            assertNotNull(panel);
            List<ActionLink> links = UIUtil.findComponentsOfType(panel, ActionLink.class);
            assertTrue("Balloon must preserve notification ActionLink(s)",
                    links.stream().anyMatch(link -> "Fix Now".equals(link.getText())));
            // The link of the message is an action after the one of the installer, and text in the message (#2655)
            assertEquals(List.of("Fix Now", "help"), links.stream().map(ActionLink::getText).toList());
            JEditorPane pane = UIUtil.findComponentOfType(panel, JEditorPane.class);
            assertNotNull(pane);
            assertTrue(pane.getText().contains("&lt;missing&gt;"));
            assertFalse(pane.getText(), pane.getText().contains("<a "));

            ActionLink fixLink = links.stream()
                    .filter(link -> "Fix Now".equals(link.getText()))
                    .findFirst()
                    .orElseThrow();
            // Opening the link of the message is no choice (#2655): the balloon stays, with the action of the installer
            ActionLink helpLink = links.stream()
                    .filter(link -> "help".equals(link.getText()))
                    .findFirst()
                    .orElseThrow();
            helpLink.doClick();
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertEquals(List.of("https://example.com"), browser.getUrls());
            assertFalse("Opening a link must not close the balloon", balloon.isDisposed());
            assertTrue("Opening a link must leave the action of the installer enabled", fixLink.isEnabled());
            assertTrue(helpLink.isEnabled());
            assertFalse("Opening a link must not close the notification", shownNotification.isExpired());
            assertEquals(0, fixTaskRunCount.get());

            // Clicking the action link must invoke the notification action exactly once so showMessage finishes cleanly,
            // while retaining the bus notification in notification history
            fixLink.doClick();
            fixLink.doClick();
            assertFalse("ActionLink must be disabled after click to prevent duplicate invocation", fixLink.isEnabled());
            PlatformTestUtil.waitWithEventsDispatching("Waiting for showMessage installer to finish after clicking Fix Now",
                    () -> records.size() >= 2
                            && fixTaskRunCount.get() == 1
                            && balloon.isDisposed()
                            && userWithActionTask.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                    10);
            assertEquals(1, fixTaskRunCount.get());
            assertFalse("Actioned notification must remain in notification history", shownNotification.isExpired());
            assertEquals(7000L, configurable.getLastFeedbackFadeoutTime());
            Notification nonActionableSuccess = records.get(1).notification();
            Balloon successBalloon = configurable.getLastFeedbackBalloon();
            if (successBalloon != null && !successBalloon.isDisposed()) {
                successBalloon.hide();
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            }
            assertFalse("Ordinary non-actionable notification must stay in notification history after balloon closes",
                    nonActionableSuccess.isExpired());

            // Closing the Settings balloon without clicking an action must expire the notification, unblock ShowMessageTask,
            // mark installation as failed (not left in INSTALLING), and never execute the unchosen action
            int beforeDismissRecords = records.size();
            leaveModalIfActive.run();
            performWithComponent(reinstallAction, showingAnchor);
            PlatformTestUtil.waitWithEventsDispatching("Expected second modal showMessage feedback before closing balloon",
                    () -> records.size() > beforeDismissRecords
                            && configurable.getLastFeedbackBalloon() != null
                            && !configurable.getLastFeedbackBalloon().isDisposed(),
                    10);
            Notification dismissNotification = records.get(beforeDismissRecords).notification();
            Balloon dismissBalloon = configurable.getLastFeedbackBalloon();
            assertNotNull(dismissBalloon);
            assertEquals(ServerInstallationStatus.INSTALLING, userWithActionTask.getServerInstaller().getStatus());
            assertFalse(dismissNotification.isExpired());

            JPanel dismissPanel = configurable.getLastFeedbackPanel();
            assertNotNull(dismissPanel);
            JButton closeButton = UIUtil.findComponentsOfType(dismissPanel, JButton.class).stream()
                    .filter(btn -> LanguageServerBundle.message("language.server.feedback.close")
                            .equals(btn.getAccessibleContext().getAccessibleName()))
                    .findFirst()
                    .orElseThrow();
            closeButton.doClick();
            PlatformTestUtil.waitWithEventsDispatching(
                    "Explicitly closing Settings prompt must expire notification and finish installer cleanly",
                    () -> dismissNotification.isExpired()
                            && dismissBalloon.isDisposed()
                            && records.size() >= beforeDismissRecords + 2
                            && userWithActionTask.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                            && userWithActionTask.getServerInstaller().checkInstallation().isDone(),
                    10);
            assertEquals("Closing without choosing an action must not run Fix Now", 1, fixTaskRunCount.get());
            assertEquals(ServerInstallationStatus.INSTALLED, userWithActionTask.getServerInstaller().getStatus());
            assertTrue("Installer future must complete after balloon dismissal",
                    userWithActionTask.getServerInstaller().checkInstallation().isDone());
            assertEquals(NotificationType.ERROR, records.get(beforeDismissRecords + 1).notification().getType());
            assertTrue(records.get(beforeDismissRecords + 1).notification().getTitle().contains("failed"));
            var actionTaskSettings = UserDefinedLanguageServerSettings.getInstance()
                    .getUserDefinedLanguageServerSettings(userWithActionTask.getId());
            assertNotNull(actionTaskSettings);
            assertFalse("Failed dismissal must leave installAlreadyDone false", actionTaskSettings.isInstallAlreadyDone());

            // Cancelling installation while waiting in ShowMessageTask must expire the notification and close the Settings balloon
            int beforeCancelRecords = records.size();
            leaveModalIfActive.run();
            performWithComponent(reinstallAction, showingAnchor);
            PlatformTestUtil.waitWithEventsDispatching("Expected modal showMessage feedback before cancelling installer",
                    () -> records.size() > beforeCancelRecords
                            && configurable.getLastFeedbackBalloon() != null
                            && !configurable.getLastFeedbackBalloon().isDisposed(),
                    10);
            Notification cancelNotification = records.get(beforeCancelRecords).notification();
            Balloon cancelBalloon = configurable.getLastFeedbackBalloon();
            assertNotNull(cancelBalloon);
            assertEquals(ServerInstallationStatus.INSTALLING, userWithActionTask.getServerInstaller().getStatus());

            userWithActionTask.getServerInstaller().reset();
            PlatformTestUtil.waitWithEventsDispatching(
                    "Cancelling installer must expire notification, hide Settings balloon, and leave status NOT_INSTALLED",
                    () -> cancelNotification.isExpired()
                            && cancelBalloon.isDisposed()
                            && userWithActionTask.getServerInstaller().getStatus() == ServerInstallationStatus.NOT_INSTALLED,
                    10);
            assertEquals(1, fixTaskRunCount.get());

            // Disposing the Settings dialog while ShowMessageTask is waiting must also expire the notification and unblock installation
            leaveModalIfActive.run();
            LanguageServerListConfigurable disposableConfigurable = new LanguageServerListConfigurable(getProject());
            try {
                disposableConfigurable.createComponent();
                disposableConfigurable.reset();
                disposableConfigurable.selectNodeAndInitializeDetails(userWithActionTask);
                List<FeedbackRecord> disposeRecords = new CopyOnWriteArrayList<>();
                disposableConfigurable.setFeedbackObserver(
                        (anchor, notification) -> {
                            enterModalIfNeeded.run();
                            disposeRecords.add(new FeedbackRecord(anchor, notification));
                        });
                ActionToolbar disposableToolbar = UIUtil.uiTraverser(disposableConfigurable.getMaster())
                        .filter(ActionToolbar.class)
                        .first();
                assertNotNull(disposableToolbar);
                List<AnAction> disposableActions = new ArrayList<>();
                collectActions(disposableToolbar.getActionGroup(), disposableActions);
                AnAction disposeReinstallAction = actionByText(
                        disposableActions, "action.lsp.console.explorer.reinstall.server.text");

                List<Notification> failureBusNotifications = captureNotifications(
                        ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, null);
                int beforeBusCount = failureBusNotifications.size();

                performWithComponent(disposeReinstallAction, showingAnchor);
                PlatformTestUtil.waitWithEventsDispatching("Expected showMessage balloon before Settings disposal",
                        () -> disposeRecords.size() == 1
                                && disposableConfigurable.getLastFeedbackBalloon() != null
                                && !disposableConfigurable.getLastFeedbackBalloon().isDisposed(),
                        10);
                Notification disposeNotification = disposeRecords.get(0).notification();
                Balloon disposeBalloon = disposableConfigurable.getLastFeedbackBalloon();
                assertNotNull(disposeBalloon);
                assertEquals(ServerInstallationStatus.INSTALLING, userWithActionTask.getServerInstaller().getStatus());

                disposableConfigurable.disposeUIResources();
                PlatformTestUtil.waitWithEventsDispatching(
                        "Disposing Settings must dispose balloon while leaving genuine prompt active in notification history",
                        () -> disposeBalloon.isDisposed(),
                        10);
                assertFalse("Disposing Settings must NOT expire genuine ShowMessageTask prompt",
                        disposeNotification.isExpired());
                assertEquals(ServerInstallationStatus.INSTALLING, userWithActionTask.getServerInstaller().getStatus());
                assertEquals("Disposing Settings without action click must not run Fix Now", 1, fixTaskRunCount.get());

                // Answer the active prompt through the IDE notification after Settings closed
                ActionUtil.performAction(
                        disposeNotification.getActions().get(0),
                        TestActionEvent.createTestEvent(disposeNotification.getActions().get(0)));
                PlatformTestUtil.waitWithEventsDispatching(
                        "Answering prompt via IDE notification after Settings disposal must complete installation",
                        () -> fixTaskRunCount.get() == 2
                                && userWithActionTask.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED
                                && userWithActionTask.getServerInstaller().checkInstallation().isDone(),
                        10);
                assertFalse("Answered prompt must remain in notification history", disposeNotification.isExpired());
            } finally {
                disposableConfigurable.disposeUIResources();
            }

            // Hidden input event component with showing CONTEXT_COMPONENT resolves showing context component
            DataContext showingContext = SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, showingAnchor);
            var hiddenMouseEvent = new MouseEvent(hiddenContextMenuAnchor, MouseEvent.MOUSE_CLICKED,
                    System.currentTimeMillis(), 0, 1, 1, 1, false);
            var mixedEvent = TestActionEvent.createTestEvent(reinstallAction, showingContext, hiddenMouseEvent);
            int beforeMixed = records.size();
            leaveModalIfActive.run();
            reinstallAction.actionPerformed(mixedEvent);
            PlatformTestUtil.waitWithEventsDispatching("Showing CONTEXT_COMPONENT fallback expected",
                    () -> records.size() > beforeMixed, 10);
            assertSame(showingAnchor, records.get(beforeMixed).anchor());
            ActionLink fixLink2 = UIUtil.findComponentsOfType(configurable.getLastFeedbackPanel(), ActionLink.class)
                    .stream().filter(link -> "Fix Now".equals(link.getText())).findFirst().orElseThrow();
            fixLink2.doClick();
            PlatformTestUtil.waitWithEventsDispatching("Waiting for second showMessage completion",
                    () -> records.size() > beforeMixed + 1, 10);

            // Hidden context-menu component + non-showing myTree falls back to null anchor and error dialog for ERROR notifications
            List<String> dialogMessages = new CopyOnWriteArrayList<>();
            TestDialog previous = TestDialogManager.setTestDialog(msg -> {
                dialogMessages.add(msg);
                return Messages.OK;
            });
            try {
                leaveModalIfActive.run();
                var broken = addUserDefined("Modal Broken", "modal-broken --stdio", "{bad");
                configurable.reset();
                selectDefinitions(broken);
                AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
                int beforeSize = records.size();
                performWithComponent(installAction, hiddenContextMenuAnchor);
                PlatformTestUtil.waitWithEventsDispatching("Hidden anchor must fall back cleanly",
                        () -> records.size() > beforeSize, 10);
                assertNull(records.get(beforeSize).anchor());
                assertFalse("Missing showing anchor on ERROR must fall back to error dialog", dialogMessages.isEmpty());
                assertFalse("Error-dialog fallback must not expire notification history",
                        records.get(beforeSize).notification().isExpired());
            } finally {
                TestDialogManager.setTestDialog(previous);
            }
            });
        } finally {
            leaveModalIfActive.run();
            ServerInstallerManager.getInstance().unregisterFactory(modalFixTask);
        }
    }

    public void testMalformedInstallerSecretsExcludedFromErrorCacheAndNotifications() throws Exception {
        String fakeSecret = "super-secret-token-987654";
        List<String> capturedLogs = new CopyOnWriteArrayList<>();
        Handler logHandler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record.getMessage() != null) {
                    capturedLogs.add(record.getMessage());
                }
                if (record.getThrown() != null && record.getThrown().getMessage() != null) {
                    capturedLogs.add(record.getThrown().getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        java.util.logging.Logger julRoot = java.util.logging.Logger.getLogger("");
        julRoot.addHandler(logHandler);

        try {
            LoggedErrorProcessor.executeWith(new LoggedErrorProcessor() {
                @Override
                public @NotNull Set<Action> processError(@NotNull String category, @NotNull String message,
                                                         String @NotNull [] details, @Nullable Throwable t) {
                    capturedLogs.add(message);
                    if (t != null && t.getMessage() != null) {
                        capturedLogs.add(t.getMessage());
                    }
                    return EnumSet.of(Action.LOG, Action.STDERR);
                }
            }, () -> {
                var badSyntax = addUserDefined("Secret Bad Syntax", "sec1 --stdio",
                        "{ \"Authorization\": \"Bearer " + fakeSecret + "\", ");
                var badShape = addUserDefined("Secret Bad Shape", "sec2 --stdio",
                        "{ \"run\": { \"exec\": [ \"Authorization: Bearer " + fakeSecret + "\" ] } }");
                configurable.reset();

                List<FeedbackRecord> feedback = new CopyOnWriteArrayList<>();
                configurable.setFeedbackObserver((anchor, notification) -> feedback.add(new FeedbackRecord(anchor, notification)));
                List<Notification> notifications = captureNotifications(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID, "Install error");

                TestDialog previous = TestDialogManager.setTestDialog(msg -> Messages.OK);
                try {
                    AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");

                    selectDefinitions(badSyntax);
                    perform(installAction);
                    PlatformTestUtil.waitWithEventsDispatching("Bad syntax feedback expected",
                            () -> feedback.size() == 1
                                    && badSyntax.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                            10);

                    selectDefinitions(badShape);
                    perform(installAction);
                    PlatformTestUtil.waitWithEventsDispatching("Bad shape feedback expected",
                            () -> feedback.size() == 2
                                    && badShape.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                            10);

                    // Cached error on repeat explicit install still emits non-blank Install error feedback without secret
                    selectDefinitions(badSyntax);
                    perform(installAction);
                    PlatformTestUtil.waitWithEventsDispatching("Cached bad syntax feedback expected",
                            () -> feedback.size() == 3
                                    && badSyntax.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                            10);

                    assertNull(badSyntax.getServerInstallerDescriptor());
                    assertNull(badShape.getServerInstallerDescriptor());
                    assertEquals(3, feedback.size());
                    for (FeedbackRecord rec : feedback) {
                        assertEquals("Install error", rec.notification().getTitle());
                        assertFalse(rec.notification().getContent().isBlank());
                        assertFalse(rec.notification().getContent().contains(fakeSecret));
                        assertFalse(rec.notification().getTitle().contains(fakeSecret));
                    }
                    assertTrue("Expected Install error notifications on bus", notifications.size() >= 3);
                    for (Notification n : notifications) {
                        assertFalse(n.getContent().isBlank());
                        assertFalse(n.getContent().contains(fakeSecret));
                        assertFalse(n.getTitle().contains(fakeSecret));
                    }
                    for (String logEntry : capturedLogs) {
                        assertFalse("Log must not contain secret: " + logEntry, logEntry.contains(fakeSecret));
                    }
                } finally {
                    TestDialogManager.setTestDialog(previous);
                }
            });
        } finally {
            julRoot.removeHandler(logHandler);
        }
    }

    public void testImportRefusedTemplateUniqueNamingSelectionAndSuccessFeedback() throws Exception {
        // D1: Refused template must return false from loadFromTemplate and null from createImportedServerDialog
        Path newerDir = Files.createTempDirectory("lsp4ij-refused-import-template");
        newerDir.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), newerDir.toAbsolutePath().toString());
        Files.writeString(newerDir.resolve("template.json"), """
                {
                  "id": "newer-refused-template",
                  "name": "Refused Template",
                  "minLsp4ijVersion": "999.0.0",
                  "programArgs": {
                    "default": "refused --stdio"
                  }
                }""", StandardCharsets.UTF_8);
        VirtualFile newerVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(newerDir.toFile());
        assertNotNull(newerVf);
        TestDialog previous = TestDialogManager.setTestDialog(message -> Messages.OK);
        try {
            NewLanguageServerDialog emptyCheck = new NewLanguageServerDialog(getProject());
            try {
                // Made with its setters, as the deserializer of a template makes it, rather than by Gson from the
                // names of its fields
                var refusedTemplate = new LanguageServerTemplate();
                refusedTemplate.setId("newer-refused");
                refusedTemplate.setName("Refused Template");
                refusedTemplate.setMinLsp4ijVersion("999.0.0");
                assertFalse("Refused template must return false from tryLoadFromTemplate",
                        emptyCheck.tryLoadFromTemplate(refusedTemplate));
                assertNull("Refused template must not create/show an empty import dialog",
                        configurable.createImportedServerDialog(refusedTemplate));
            } finally {
                Disposer.dispose(emptyCheck.getDisposable());
            }
            assertNull("Version-refused template folder must return null without showing dialog",
                    configurable.createImportedServerDialog(newerVf));
        } finally {
            TestDialogManager.setTestDialog(previous);
        }

        // D3: Duplicate import allocates "Name", "Name (2)", "Name (3)" without overwriting existing servers
        Path templateDir = Files.createTempDirectory("lsp4ij-unique-import");
        templateDir.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templateDir.toAbsolutePath().toString());
        Files.writeString(templateDir.resolve("template.json"), """
                {
                  "id": "dup-import-tpl",
                  "name": "Duplicate Import",
                  "programArgs": {
                    "default": "dup-import --stdio"
                  }
                }""", StandardCharsets.UTF_8);
        VirtualFile templateVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(templateDir.toFile());
        assertNotNull(templateVf);

        NewLanguageServerDialog firstDialog = configurable.createImportedServerDialog(templateVf);
        assertNotNull(firstDialog);
        try {
            assertEquals("Duplicate Import", firstDialog.getPreferredFocusedComponent() instanceof JBTextField f ? f.getText() : null);
        } finally {
            Disposer.dispose(firstDialog.getDisposable());
        }

        var existing1 = addUserDefined("Duplicate Import", "existing-1 --stdio", null);
        NewLanguageServerDialog secondDialog = configurable.createImportedServerDialog(templateVf);
        assertNotNull(secondDialog);
        try {
            assertEquals("Duplicate Import (2)", secondDialog.getPreferredFocusedComponent() instanceof JBTextField f ? f.getText() : null);
        } finally {
            Disposer.dispose(secondDialog.getDisposable());
        }

        addUserDefined("Duplicate Import (2)", "existing-2 --stdio", null);
        NewLanguageServerDialog thirdDialog = configurable.createImportedServerDialog(templateVf);
        assertNotNull(thirdDialog);
        try {
            assertEquals("Duplicate Import (3)", thirdDialog.getPreferredFocusedComponent() instanceof JBTextField f ? f.getText() : null);
        } finally {
            Disposer.dispose(thirdDialog.getDisposable());
        }

        // D2: Confirming imported server refreshes/selects new server in tree and shows visible success feedback
        var newlyImported = new UserDefinedLanguageServerDefinition(
                UUID.randomUUID().toString(), null, "Duplicate Import (3)", null, null,
                "dup-import --stdio", null, Map.of(), false, null, false, null, null, null, null, null, null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), newlyImported, List.of());
        addedDefinitions.add(newlyImported);
        List<FeedbackRecord> feedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> feedback.add(new FeedbackRecord(anchor, notification)));

        configurable.onImportedServerConfirmed(null, newlyImported);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(NotificationType.INFORMATION, feedback.get(0).notification().getType());
        assertTrue(feedback.get(0).notification().getContent().contains("Duplicate Import (3)"));
        assertEquals("Existing server must remain intact", "existing-1 --stdio", existing1.getCommandLine());
        var selectedPath = configurable.getTree().getSelectionPath();
        assertNotNull(selectedPath);
        var selectedNode = (MasterDetailsComponent.MyNode) selectedPath.getLastPathComponent();
        assertSame(newlyImported, ((LanguageServerConfigurable) selectedNode.getConfigurable()).getEditableObject());
    }

    public void testImportPreservesUnappliedEditsOnOtherServers() throws Exception {
        var serverA = addUserDefined("Server A", "server-a --socket=${port} ${input:tool}", null);
        serverA.setWorkingDir("/old/dir");
        serverA.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        serverA.setInputs(List.of(
                new UserDefinedInput("tool", "Tool", false, false),
                new UserDefinedInput("extra", "Extra", false, false)));
        serverA.setInputValues(Map.of("tool", "old-tool", "extra", "old-extra"));
        var itemSettingsA = UserDefinedLanguageServerSettings.getInstance()
                .getUserDefinedLanguageServerSettings(serverA.getId());
        assertNotNull(itemSettingsA);
        itemSettingsA.setWorkingDir("/old/dir");
        itemSettingsA.setTransport(serverA.getTransport());
        itemSettingsA.setInputs(UserDefinedInputSettings.toInputSettings(serverA.getInputs()));
        itemSettingsA.setInputValues(serverA.getInputValues());

        configurable.reset();
        configurable.selectNodeAndInitializeDetails(serverA);
        var nodeA = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), serverA);
        assertNotNull(nodeA);
        var lsConfigurableA = (LanguageServerConfigurable) nodeA.getConfigurable();
        lsConfigurableA.createOptionsPanel();
        lsConfigurableA.reset();
        LanguageServerView viewA = lsConfigurableA.getView();
        assertNotNull(viewA);

        // Edit server A without applying
        viewA.setCommandLine("edited-a --stdio ${input:tool}");
        viewA.setWorkingDir("/edited/workdir");
        viewA.setTransport(UserDefinedTransport.STDIO);
        viewA.setInputsAndValues(serverA.getInputs(), Map.of("tool", "edited-tool", "extra", "edited-extra"));
        assertTrue(configurable.isModified());

        Path templateDir = Files.createTempDirectory("lsp4ij-import-preserves-edits");
        templateDir.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templateDir.toAbsolutePath().toString());
        Files.writeString(templateDir.resolve("template.json"), """
                {
                  "id": "imported-b-tpl",
                  "name": "Imported Server B",
                  "programArgs": {
                    "default": "server-b --stdio"
                  }
                }""", StandardCharsets.UTF_8);
        VirtualFile templateVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(templateDir.toFile());
        assertNotNull(templateVf);

        List<FeedbackRecord> feedback = new CopyOnWriteArrayList<>();
        configurable.setFeedbackObserver((anchor, notification) -> feedback.add(new FeedbackRecord(anchor, notification)));

        NewLanguageServerDialog dialogB = configurable.createImportedServerDialog(templateVf);
        assertNotNull(dialogB);
        UserDefinedLanguageServerDefinition serverB;
        try {
            dialogB.performOKAction();
            serverB = dialogB.getCreatedDefinition();
            assertNotNull(serverB);
            addedDefinitions.add(serverB);
        } finally {
            Disposer.dispose(dialogB.getDisposable());
        }

        configurable.onImportedServerConfirmed(null, serverB);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        // Server A node/configurable/view must be preserved with all unapplied edits intact
        var nodeAAfter = MasterDetailsComponent.findNodeByObject(
                (MasterDetailsComponent.MyNode) configurable.getTree().getModel().getRoot(), serverA);
        assertNotNull(nodeAAfter);
        assertSame("Existing server A configurable must not be recreated on import", lsConfigurableA, nodeAAfter.getConfigurable());
        assertSame(viewA, lsConfigurableA.getView());
        assertEquals("edited-a --stdio ${input:tool}", viewA.getCommandLine());
        assertEquals("/edited/workdir", viewA.getWorkingDir());
        assertEquals(UserDefinedTransport.STDIO, viewA.getTransport());
        assertEquals("edited-tool", viewA.getInputValues().get("tool"));
        assertEquals("edited-extra", viewA.getInputValues().get("extra"));
        assertTrue("Unapplied edits on server A must remain dirty after import", configurable.isModified());

        // Imported server B is selected and success feedback is displayed
        var selectedPath = configurable.getTree().getSelectionPath();
        assertNotNull(selectedPath);
        var selectedNode = (MasterDetailsComponent.MyNode) selectedPath.getLastPathComponent();
        assertSame(serverB, ((LanguageServerConfigurable) selectedNode.getConfigurable()).getEditableObject());
        assertEquals(1, feedback.size());
        assertEquals(NotificationType.INFORMATION, feedback.get(0).notification().getType());
        assertTrue(feedback.get(0).notification().getContent().contains("Imported Server B"));

        // Applying Settings persists server A's edits alongside imported server B
        configurable.apply();
        assertFalse(configurable.isModified());
        assertEquals("edited-a --stdio ${input:tool}", serverA.getCommandLine());
        assertEquals("/edited/workdir", serverA.getWorkingDir());
        assertEquals(UserDefinedTransport.STDIO, serverA.getTransport());
        assertEquals("edited-tool", serverA.getInputValues().get("tool"));
        assertEquals("edited-extra", serverA.getInputValues().get("extra"));
        assertEquals("edited-a --stdio ${input:tool}", itemSettingsA.getCommandLine());
        assertEquals("/edited/workdir", itemSettingsA.getWorkingDir());
        assertEquals("server-b --stdio", serverB.getCommandLine());
    }

    private @NotNull List<Notification> captureNotifications(@Nullable String expectedGroupId,
                                                           @Nullable String expectedTitle) {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        Set<Notification> seen = ConcurrentHashMap.newKeySet();
        Notifications listener = new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (expectedGroupId != null && !expectedGroupId.equals(notification.getGroupId())) {
                    return;
                }
                if (expectedTitle != null && !expectedTitle.equals(notification.getTitle())) {
                    return;
                }
                if (seen.add(notification)) {
                    notifications.add(notification);
                }
            }
        };
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, listener);
        getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, listener);
        return notifications;
    }

    private static @NotNull Notification lastNotification(@NotNull List<Notification> notifications) {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("Expected at least one notification", notifications.isEmpty());
        return notifications.get(notifications.size() - 1);
    }

    private @NotNull UserDefinedLanguageServerDefinition createMockUserDefined(@NotNull String name,
                                                                               @NotNull String commandLine,
                                                                               @Nullable String installerJson,
                                                                               @NotNull AtomicInteger starts,
                                                                               @NotNull AtomicInteger stops) {
        return new UserDefinedLanguageServerDefinition(
                UUID.randomUUID().toString(),
                null,
                name,
                null,
                null,
                commandLine,
                null,
                Map.of(),
                false,
                null,
                false,
                null,
                null,
                null,
                null,
                installerJson,
                null) {
            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(new com.redhat.devtools.lsp4ij.mock.MockLanguageServer(
                        com.redhat.devtools.lsp4ij.mock.MockLanguageServer::defaultServerCapabilities)) {
                    @Override
                    public synchronized void start() throws com.redhat.devtools.lsp4ij.server.CannotStartProcessException {
                        super.start();
                        starts.incrementAndGet();
                    }

                    @Override
                    public synchronized void stop() {
                        stops.incrementAndGet();
                        super.stop();
                    }
                };
            }
        };
    }

    private UserDefinedLanguageServerDefinition addUserDefined(@NotNull String name,
                                                              @NotNull String commandLine,
                                                              @Nullable String installerJson) {
        UserDefinedLanguageServerDefinition definition = new UserDefinedLanguageServerDefinition(
                UUID.randomUUID().toString(),
                null,
                name,
                null,
                null,
                commandLine,
                null,
                Map.of(),
                false,
                null,
                false,
                null,
                null,
                null,
                null,
                installerJson,
                null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        addedDefinitions.add(definition);
        return definition;
    }

    private MockLanguageServerDefinition addBuiltIn(@NotNull String id, boolean withInstaller) {
        return addBuiltIn(id, withInstaller ? new RecordingServerInstaller() : null);
    }

    private MockLanguageServerDefinition addBuiltIn(@NotNull String id, @Nullable ServerInstaller installer) {
        MockLanguageServerDefinition definition = new MockLanguageServerDefinition(id, false) {
            @Override
            public @NotNull String getDisplayName() {
                return id;
            }

            @Override
            public @Nullable ServerInstaller createServerInstaller() {
                return installer;
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        addedDefinitions.add(definition);
        return definition;
    }

    private MockLanguageServerDefinition addBuiltInWithClientFeaturesInstaller(@NotNull String id,
                                                                               @NotNull ServerInstaller installer) {
        MockLanguageServerDefinition definition = new MockLanguageServerDefinition(id, false) {
            @Override
            public @NotNull String getDisplayName() {
                return id;
            }

            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures() {
                    @Override
                    public @Nullable ServerInstaller getServerInstaller() {
                        return installer;
                    }
                };
            }
        };
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
        addedDefinitions.add(definition);
        return definition;
    }

    private void selectDefinitions(LanguageServerDefinition... definitions) {
        Tree tree = configurable.getTree();
        var root = (MasterDetailsComponent.MyNode) tree.getModel().getRoot();
        List<TreePath> paths = new ArrayList<>();
        for (LanguageServerDefinition definition : definitions) {
            MasterDetailsComponent.MyNode node = MasterDetailsComponent.findNodeByObject(root, definition);
            assertNotNull("Expected tree node for " + definition.getDisplayName(), node);
            paths.add(new TreePath(node.getPath()));
        }
        tree.setSelectionPaths(paths.toArray(TreePath[]::new));
    }

    private void clearSelection() {
        configurable.getTree().clearSelection();
    }

    private static void collectActions(@NotNull ActionGroup group, @NotNull List<AnAction> result) {
        for (AnAction child : group.getChildren(null)) {
            if (child instanceof ActionGroup subGroup) {
                collectActions(subGroup, result);
            } else {
                result.add(child);
            }
        }
    }

    private static @NotNull AnAction actionByText(@NotNull List<AnAction> actions, @NotNull String bundleKey) {
        String text = LanguageServerBundle.message(bundleKey);
        return actions.stream()
                .filter(action -> !(action instanceof Separator))
                .filter(action -> text.equals(action.getTemplatePresentation().getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Action not found: " + text));
    }

    private @NotNull Presentation update(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT);
        action.update(event);
        return event.getPresentation();
    }

    private void perform(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT);
        action.actionPerformed(event);
    }

    private void performWithComponent(@NotNull AnAction action, @NotNull Component component) {
        DataContext context = SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, component);
        var inputEvent = new MouseEvent(component, MouseEvent.MOUSE_CLICKED, System.currentTimeMillis(), 0, 1, 1, 1, false);
        var event = TestActionEvent.createTestEvent(action, context, inputEvent);
        action.actionPerformed(event);
    }

    private void replaceFileChooserFactory(@NotNull FakeChooserConfig config) {
        FileChooserFactory fakeFactory = new FileChooserFactoryImpl() {
            @Override
            public @NotNull FileSaverDialog createSaveFileDialog(@NotNull FileSaverDescriptor descriptor, @Nullable Project project) {
                return new FileSaverDialog() {
                    @Override
                    public @Nullable VirtualFileWrapper save(@Nullable VirtualFile baseDir, @Nullable String filename) {
                        return config.save(descriptor, baseDir, filename);
                    }

                    @Override
                    public @Nullable VirtualFileWrapper save(@Nullable Path baseDir, @Nullable String filename) {
                        return config.save(descriptor);
                    }
                };
            }

            @Override
            public @NotNull FileChooserDialog createFileChooser(@NotNull FileChooserDescriptor descriptor, @Nullable Project project, @Nullable Component parent) {
                return new FileChooserDialog() {
                    @Override
                    public VirtualFile @NotNull [] choose(@Nullable Project p, VirtualFile @NotNull ... toSelect) {
                        return config.choose(descriptor);
                    }
                };
            }
        };
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), FileChooserFactory.class, fakeFactory, getTestRootDisposable());
    }

    private @NotNull Set<String> assertExportActionZipEntries(@NotNull ExportServerAction exportAction,
                                                              int expectedCount,
                                                              @NotNull Set<String> expectedEntries) throws IOException {
        File zipFileIo = Files.createTempFile("lsp4ij-export-test", ".zip").toFile();
        zipFileIo.deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), zipFileIo.getParent());
        VirtualFile zipVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(zipFileIo);
        assertNotNull(zipVf);

        int[] count = {0};
        WriteCommandAction.runWriteCommandAction(getProject(), (Runnable) () ->
                count[0] = exportAction.exportToZip(zipVf));
        assertEquals(expectedCount, count[0]);

        Set<String> names = new HashSet<>();
        if (expectedCount == 0) {
            return names;
        }
        try (ZipFile zipFile = new ZipFile(zipFileIo)) {
            zipFile.entries().asIterator().forEachRemaining(entry -> names.add(entry.getName()));
            for (String expected : expectedEntries) {
                assertTrue("Expected zip entry " + expected + " in " + names, names.contains(expected));
            }
        }
        return names;
    }

    private static @NotNull List<String> expectedActionTexts() {
        return List.of(
                LanguageServerBundle.message("action.lsp.console.new.language.server.text"),
                LanguageServerBundle.message("action.lsp.console.explorer.delete.server.text"),
                LanguageServerBundle.message("language.server.action.import"),
                LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"),
                LanguageServerBundle.message("language.server.action.export.all"),
                LanguageServerBundle.message("action.lsp.console.explorer.install.server.text"),
                LanguageServerBundle.message("action.lsp.console.explorer.reinstall.server.text"),
                LanguageServerBundle.message("language.server.action.copy.command.text")
        );
    }

    private static @NotNull List<String> nonSeparatorTexts(@NotNull List<AnAction> actions) {
        return actions.stream()
                .filter(action -> !(action instanceof Separator))
                .map(action -> action.getTemplatePresentation().getText())
                .toList();
    }

    private static @NotNull JComponent rootComponent(@NotNull DialogWrapper dialog) {
        Component comp = dialog.getPreferredFocusedComponent();
        while (comp != null && comp.getParent() != null) {
            comp = comp.getParent();
        }
        assertNotNull(comp);
        return (JComponent) comp;
    }

    private static @Nullable String clipboardText() throws Exception {
        return CopyPasteManager.getInstance().getContents(DataFlavor.stringFlavor);
    }

    private static @NotNull Project createDisposedProjectProxy() {
        return (Project) Proxy.newProxyInstance(
                Project.class.getClassLoader(),
                new Class<?>[]{Project.class},
                (proxy, method, args) -> {
                    if ("isDisposed".equals(method.getName())) {
                        return true;
                    }
                    if ("hashCode".equals(method.getName())) {
                        return 0;
                    }
                    if ("equals".equals(method.getName())) {
                        return proxy == args[0];
                    }
                    if ("toString".equals(method.getName())) {
                        return "DisposedProjectProxy";
                    }
                    return null;
                });
    }

    private record FeedbackRecord(@Nullable Component anchor, @NotNull Notification notification) {
    }

    private static class FakeChooserConfig {
        @Nullable VirtualFileWrapper save(@NotNull FileSaverDescriptor descriptor) {
            return null;
        }

        // The folder which the save dialog starts in, and the name which it suggests
        @Nullable VirtualFileWrapper save(@NotNull FileSaverDescriptor descriptor, @Nullable VirtualFile baseDir,
                                          @Nullable String filename) {
            return save(descriptor);
        }

        VirtualFile @NotNull [] choose(@NotNull FileChooserDescriptor descriptor) {
            return VirtualFile.EMPTY_ARRAY;
        }
    }

    private static final class TestControlFlowException extends RuntimeException implements ControlFlowException {
    }

    private static final class RecordingServerInstaller implements ServerInstaller {
        final List<ServerInstallationContext> contexts = new CopyOnWriteArrayList<>();

        @Override
        public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation() {
            return checkInstallation(new ServerInstallationContext());
        }

        @Override
        public @NotNull CompletableFuture<ServerInstallationStatus> checkInstallation(@NotNull ServerInstallationContext context) {
            contexts.add(context);
            return CompletableFuture.completedFuture(ServerInstallationStatus.INSTALLED);
        }

        @Override
        public @NotNull ServerInstallationStatus getStatus() {
            return ServerInstallationStatus.INSTALLED;
        }

        @Override
        public void reset() {
        }

        @Override
        public void registerConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        }

        @Override
        public void unregisterConsoleProvider(@NotNull ConsoleProvider consoleProvider) {
        }
    }
}
