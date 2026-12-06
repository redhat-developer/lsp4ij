/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v. 2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionGroup;
import com.intellij.openapi.actionSystem.ActionToolbar;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.actionSystem.Separator;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.MasterDetailsComponent;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.components.JBTextField;
import com.intellij.ui.treeStructure.Tree;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.CopyStartServerCommandAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ExportServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.InstallServerAction;
import com.redhat.devtools.lsp4ij.installation.ConsoleProvider;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationContext;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.ui.CommandLineWidget;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.awt.Component;
import java.awt.datatransfer.DataFlavor;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.zip.ZipFile;

/**
 * Tests the setup actions on {@link LanguageServerListConfigurable}.
 */
public class LanguageServerListConfigurableTest extends BasePlatformTestCase {

    private static final String TEST_INSTALLER_TASK = "settingsConfigurableTestTask";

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
        assertEquals(expectedActionTexts(), nonSeparatorTexts(popupActions));

        // Actions that read myTree selection in update() must run on EDT
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "language.server.action.remove").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.export.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text").getActionUpdateThread());
        assertEquals(ActionUpdateThread.EDT, actionByText(toolbarActions, "action.lsp.console.explorer.copy.command.text").getActionUpdateThread());

        // Actions that do not touch Swing components in update() stay on BGT
        assertEquals(ActionUpdateThread.BGT, actionByText(toolbarActions, "language.server.action.add").getActionUpdateThread());
        assertEquals(ActionUpdateThread.BGT, actionByText(toolbarActions, "language.server.action.import").getActionUpdateThread());
        assertEquals(ActionUpdateThread.BGT, actionByText(toolbarActions, "language.server.action.export.all").getActionUpdateThread());
    }

    public void testExportSingleAndMultipleSelectedAndExportAllUsingActionSuppliers() throws Exception {
        List<Notification> notifications = captureNotifications();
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

        // Built-in only: Export Server disabled, Export All enabled, and action supplier yields 0 exportable entries
        selectDefinitions(builtIn);
        assertFalse(update(exportSelected).isEnabled());
        assertTrue(update(exportAll).isEnabled());
        assertExportActionZipEntries(exportSelected, 0, Set.of());
        assertEquals(NotificationType.ERROR, lastNotification(notifications).getType());

        // Single user-defined: Export Server enabled with singular text and exports via its own supplier
        selectDefinitions(user1);
        Presentation singlePresentation = update(exportSelected);
        assertTrue(singlePresentation.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"),
                singlePresentation.getText());
        assertExportActionZipEntries(exportSelected, 1, Set.of("Export User 1/template.json"));
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.single"),
                lastNotification(notifications).getContent());

        // Multiple user-defined: same action instance dynamically switches to plural text and exports both
        selectDefinitions(user1, user2);
        Presentation multiPresentation = update(exportSelected);
        assertTrue(multiPresentation.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.text"),
                multiPresentation.getText());
        assertExportActionZipEntries(exportSelected, 2,
                Set.of("Export User 1/template.json", "Export User 2/template.json"));
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.notification.message.multi", 2),
                lastNotification(notifications).getContent());

        // Mixed selection (1 user-defined + 1 built-in): Export Server enabled, built-in excluded
        selectDefinitions(user1, builtIn);
        Presentation mixedPresentation = update(exportSelected);
        assertTrue(mixedPresentation.isEnabled());
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"),
                mixedPresentation.getText());
        Set<String> mixedZipEntries = assertExportActionZipEntries(exportSelected, 1, Set.of("Export User 1/template.json"));
        assertFalse(mixedZipEntries.stream().anyMatch(name -> name.startsWith(builtIn.getDisplayName() + "/")));

        // Export All: exports all eligible user-defined servers via its own supplier and skips built-in definitions
        Set<String> allZipEntries = assertExportActionZipEntries(exportAll, 2,
                Set.of("Export User 1/template.json", "Export User 2/template.json"));
        assertFalse(allZipEntries.stream().anyMatch(name -> name.startsWith(builtIn.getDisplayName() + "/")));
    }

    public void testExportAllDisabledWhenNoUserDefinedServersExist() throws Exception {
        List<Notification> notifications = captureNotifications();
        var builtIn = addBuiltIn("Only Built-in", false);
        configurable.reset();
        configurable.setServerDefinitionsSupplier(() -> List.of(builtIn));

        ExportServerAction exportAll = (ExportServerAction) actionByText(toolbarActions, "language.server.action.export.all");
        selectDefinitions(builtIn);
        assertFalse(update(exportAll).isEnabled());
        assertExportActionZipEntries(exportAll, 0, Set.of());
        assertEquals(NotificationType.ERROR, lastNotification(notifications).getType());
    }

    public void testImportChooserCancellationReturnsQuietlyWithoutDialogOrNotification() {
        List<Notification> notifications = captureNotifications();
        int countBefore = LanguageServersRegistry.getInstance().getServerDefinitions().size();

        configurable.setTemplateFolderChooser(() -> null);
        AnAction importAction = actionByText(toolbarActions, "language.server.action.import");
        assertTrue(update(importAction).isEnabled());
        perform(importAction);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertNull(configurable.createImportedServerDialog(null));
        assertTrue("Cancelling chooser must not notify an error", notifications.isEmpty());
        assertEquals(countBefore, LanguageServersRegistry.getInstance().getServerDefinitions().size());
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
            if (!Disposer.isDisposed(confirmedDialog.getDisposable())) {
                confirmedDialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
        }
    }

    public void testImportInvalidAndUnsupportedVersionTemplatesShowErrorNotification() throws Exception {
        List<Notification> notifications = captureNotifications();
        int countBefore = LanguageServersRegistry.getInstance().getServerDefinitions().size();

        // Invalid template.json
        File invalidTemplateDir = new File("src/test/resources/templates/test_template4");
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), invalidTemplateDir.getAbsolutePath());
        VirtualFile invalidVf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(invalidTemplateDir);
        assertNotNull(invalidVf);

        assertNull(configurable.createImportedServerDialog(invalidVf));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(1, notifications.size());
        assertEquals(NotificationType.ERROR, notifications.get(0).getType());
        assertEquals(LanguageServerBundle.message("new.language.server.dialog.import.template.error.title"),
                notifications.get(0).getTitle());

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
        assertEquals(2, notifications.size());
        assertEquals(NotificationType.ERROR, notifications.get(1).getType());
        assertEquals(LanguageServerBundle.message("new.language.server.dialog.import.template.error.title"),
                notifications.get(1).getTitle());
        assertEquals(countBefore, LanguageServersRegistry.getInstance().getServerDefinitions().size());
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

        String installName = "Install Test Installer";
        String reinstallName = "Reinstall Test Installer";
        var userWithInstaller = addUserDefined("User With Installer", "user-ls3 --stdio",
                validInstallerJson(installName));
        var userWithReinstaller = addUserDefined("User With Reinstaller", "user-ls4 --stdio",
                validInstallerJson(reinstallName));
        configurable.reset();

        AnAction installAction = actionByText(toolbarActions, "action.lsp.console.explorer.install.server.text");
        AnAction reinstallAction = actionByText(toolbarActions, "action.lsp.console.explorer.reinstall.server.text");

        // Empty selection -> disabled
        clearSelection();
        assertFalse(update(installAction).isEnabled());
        assertFalse(update(reinstallAction).isEnabled());

        // Built-in without installer -> disabled and no-op
        selectDefinitions(builtInWithoutInstaller);
        assertFalse(update(installAction).isEnabled());
        assertFalse(update(reinstallAction).isEnabled());
        perform(installAction);
        perform(reinstallAction);
        assertTrue(recordingInstaller.contexts.isEmpty());

        // User-defined without installer / empty "{}" / invalid JSON -> disabled
        selectDefinitions(userWithoutInstaller);
        assertFalse(update(installAction).isEnabled());
        assertFalse(update(reinstallAction).isEnabled());

        selectDefinitions(userEmptyJsonInstaller);
        assertFalse(update(installAction).isEnabled());
        assertFalse(update(reinstallAction).isEnabled());

        selectDefinitions(userInvalidInstaller);
        assertFalse(update(installAction).isEnabled());
        assertFalse(update(reinstallAction).isEnabled());
        assertFalse(update(installAction).isEnabled());
        assertNull(userInvalidInstaller.getServerInstallerDescriptor());
        assertNull(userInvalidInstaller.getServerInstallerDescriptor());

        // Verify invalid descriptor cache resets when installer content changes
        userInvalidInstaller.setInstallerConfigurationContent(VALID_INSTALLER);
        assertTrue(update(installAction).isEnabled());
        assertTrue(update(reinstallAction).isEnabled());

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
        assertTrue(recordingInstaller.contexts.get(1).isForceInstall());
        assertFalse(recordingInstaller.contexts.get(1).isStartServerAfterInstallation());

        // User-defined with valid installer -> enabled and executes install & reinstall tasks
        // Use independent user-defined server definitions so each action drives its own ServerInstallerBase
        // lifecycle without racing on a shared installer future in synchronous test execution.
        selectDefinitions(userWithInstaller);
        assertTrue(update(installAction).isEnabled());
        assertTrue(update(reinstallAction).isEnabled());

        perform(installAction);
        PlatformTestUtil.waitWithEventsDispatching("User-defined Install if Needed must execute check then run",
                () -> List.of("check", "run").equals(tasksByInstaller.get(installName))
                        && userWithInstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                10);

        selectDefinitions(userWithReinstaller);
        assertTrue(update(installAction).isEnabled());
        assertTrue(update(reinstallAction).isEnabled());

        perform(reinstallAction);
        PlatformTestUtil.waitWithEventsDispatching("User-defined Reinstall must skip check and execute run",
                () -> List.of("run").equals(tasksByInstaller.get(reinstallName))
                        && userWithReinstaller.getServerInstaller().getStatus() == ServerInstallationStatus.INSTALLED,
                10);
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
        var userMacroCmd = addUserDefined("Macro Command",
                "  \"$PROJECT_DIR$/bin/server\" --root=${instanceRoot}  ", null);
        var userAutoPortCmd = addUserDefined("Auto Port Command",
                "node server.js --socket=${port}", null);
        userAutoPortCmd.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var userFixedPortCmd = addUserDefined("Fixed Port Command",
                "node server.js --port=${port}", null);
        userFixedPortCmd.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, 4389));
        configurable.reset();

        AnAction copyAction = actionByText(toolbarActions, "action.lsp.console.explorer.copy.command.text");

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

        selectDefinitions(userMacroCmd, userAutoPortCmd);
        assertFalse(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("sentinel-clipboard", clipboardText());

        // Configured macros preserved without resolution
        selectDefinitions(userMacroCmd);
        assertTrue(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("\"$PROJECT_DIR$/bin/server\" --root=${instanceRoot}", clipboardText());

        // Auto port preserved without substituting 0 or ephemeral port
        selectDefinitions(userAutoPortCmd);
        assertTrue(update(copyAction).isEnabled());
        perform(copyAction);
        assertEquals("node server.js --socket=${port}", clipboardText());

        // Fixed port configured command copied as configured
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
                dataId -> com.intellij.openapi.actionSystem.PlatformDataKeys.CONTEXT_COMPONENT.is(dataId) ? tree : null));

        assertEquals("node \"/path with spaces/server.js\" --socket=54321", clipboardText());
    }

    public void testExistingAddAndRemoveBehaviorUnchanged() {
        var user1 = addUserDefined("Remove User 1", "ls1 --stdio", null);
        var user2 = addUserDefined("Remove User 2", "ls2 --stdio", null);
        var builtIn = addBuiltIn("Keep Built-in", false);
        configurable.reset();

        AnAction addAction = actionByText(toolbarActions, "language.server.action.add");
        AnAction removeAction = actionByText(toolbarActions, "language.server.action.remove");

        // Add is enabled regardless of selection
        clearSelection();
        assertTrue(update(addAction).isEnabled());

        // Remove disabled for empty or built-in-only selection
        assertFalse(update(removeAction).isEnabled());
        selectDefinitions(builtIn);
        assertFalse(update(removeAction).isEnabled());

        // Remove enabled for mixed multi-selection and removes all selected user-defined servers while keeping built-in
        selectDefinitions(user1, user2, builtIn);
        assertTrue(update(removeAction).isEnabled());
        perform(removeAction);

        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(user1.getId()));
        assertNull(LanguageServersRegistry.getInstance().getServerDefinition(user2.getId()));
        assertNotNull(LanguageServersRegistry.getInstance().getServerDefinition(builtIn.getId()));
    }

    private @NotNull List<Notification> captureNotifications() {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
        return notifications;
    }

    private static @NotNull Notification lastNotification(@NotNull List<Notification> notifications) {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertFalse("Expected at least one notification", notifications.isEmpty());
        return notifications.get(notifications.size() - 1);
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
                LanguageServerBundle.message("language.server.action.add"),
                LanguageServerBundle.message("language.server.action.remove"),
                LanguageServerBundle.message("language.server.action.import"),
                LanguageServerBundle.message("action.lsp.console.explorer.export.server.text"),
                LanguageServerBundle.message("language.server.action.export.all"),
                LanguageServerBundle.message("action.lsp.console.explorer.install.server.text"),
                LanguageServerBundle.message("action.lsp.console.explorer.reinstall.server.text"),
                LanguageServerBundle.message("action.lsp.console.explorer.copy.command.text")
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
