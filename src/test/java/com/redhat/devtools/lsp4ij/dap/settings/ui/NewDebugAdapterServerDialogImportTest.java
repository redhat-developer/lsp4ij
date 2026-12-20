/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.settings.ui;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.ui.Messages;
import com.intellij.openapi.ui.TestDialog;
import com.intellij.openapi.ui.TestDialogManager;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.ui.HyperlinkLabel;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import javax.swing.JComponent;
import java.awt.Component;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Import template… of the New Debug Adapter Server dialog, which Import… of the settings of the debug adapters and of a
 * run configuration of a debug adapter use, imports a debug adapter template folder, as the dialog of a new language
 * server does: it fills the dialog, which the user confirms before the debug adapter is created.
 */
public class NewDebugAdapterServerDialogImportTest extends BasePlatformTestCase {

    private final List<String> errorDialogs = new CopyOnWriteArrayList<>();
    private final List<Notification> errorNotifications = new CopyOnWriteArrayList<>();
    // The template folders which a test writes, which are deleted after it
    private final List<Path> folders = new ArrayList<>();
    private TestDialog previousTestDialog;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        previousTestDialog = TestDialogManager.setTestDialog(message -> {
            errorDialogs.add(message);
            return Messages.OK;
        });
        String errorTitle = DAPBundle.message("new.debug.adapter.dialog.import.template.error.title");
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if (LSPNotificationConstants.LSP4IJ_GENERAL_NOTIFICATIONS_ID.equals(notification.getGroupId())
                        && errorTitle.equals(notification.getTitle())) {
                    errorNotifications.add(notification);
                }
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            TestDialogManager.setTestDialog(previousTestDialog);
            folders.forEach(folder -> FileUtil.delete(folder.toFile()));
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheImportedTemplateFillsTheDialogAndIsCreatedOnlyOnOk() throws IOException {
        VirtualFile folder = templateFolder("""
                {
                  "id": "imported-dap",
                  "name": "Imported DAP",
                  "launch": {"default": "imported-dap --listen"},
                  "fileTypeMappings": [{"fileType": {"name": "Imported", "patterns": ["*.imp"]}}]
                }""", """
                {"type": "imported", "name": "Launch imported file", "request": "launch", "program": "${file}"}""");
        int countBefore = DebugAdapterManager.getInstance().getDebugAdapterServers().size();

        var cancelled = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null);
        assertNotNull(cancelled);
        try {
            assertEquals("Imported DAP", cancelled.getDebugAdapterServerPanel().getServerName());
            assertEquals("imported-dap --listen", cancelled.getDebugAdapterServerPanel().getCommandLine());
            assertEquals(List.of("Launch imported file"), cancelled.getDebugAdapterServerPanel()
                    .getLaunchConfigurations().stream().map(LaunchConfiguration::getName).toList());
        } finally {
            cancelled.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
        assertEquals("cancelling creates no debug adapter",
                countBefore, DebugAdapterManager.getInstance().getDebugAdapterServers().size());

        var confirmed = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null);
        assertNotNull(confirmed);
        confirmed.doOKAction();
        UserDefinedDebugAdapterServerDefinition created = confirmed.getCreatedServer();
        assertNotNull(created);
        try {
            assertSame(created, DebugAdapterManager.getInstance().getDebugAdapterServerById(created.getId()));
            assertEquals("Imported DAP", created.getDisplayName());
            assertEquals("imported-dap", created.getTemplateId());

            // Imported once more: a name which no other user-defined debug adapter has
            var again = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null);
            assertNotNull(again);
            try {
                assertEquals("Imported DAP (2)", again.getDebugAdapterServerPanel().getServerName());
            } finally {
                again.close(DialogWrapper.CANCEL_EXIT_CODE);
            }

            // Also with Import template... of a dialog which is open already
            var open = new NewDebugAdapterServerDialog(getProject());
            try {
                var template = NewDebugAdapterServerDialog.importTemplate(folder, null, getProject());
                assertNotNull(template);
                assertTrue(open.loadImportedTemplate(template));
                assertEquals("Imported DAP (2)", open.getDebugAdapterServerPanel().getServerName());
                assertEquals("imported-dap --listen", open.getDebugAdapterServerPanel().getCommandLine());
            } finally {
                open.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(created);
        }
        assertTrue(errorDialogs.isEmpty());
        assertTrue(errorNotifications.isEmpty());
    }

    public void testTheTemplateFolderIsChosenInIntelliJsOwnChooser() {
        var descriptor = NewDebugAdapterServerDialog.createTemplateFolderDescriptor();
        assertTrue("as the File and Working directory of a DAP run configuration",
                descriptor.isForcedToUseIdeaFileChooser());
        assertTrue(descriptor.isChooseFolders());
        assertFalse(descriptor.isChooseFiles());
        assertFalse(descriptor.isChooseMultiple());
    }

    public void testNoChosenFolderShowsNoError() {
        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), null, null));
        assertTrue(errorDialogs.isEmpty());
        assertTrue(errorNotifications.isEmpty());
    }

    public void testImportTemplateOfTheDialogFillsItFromTheChosenFolder() throws IOException {
        VirtualFile folder = templateFolder("""
                {
                  "id": "linked-dap",
                  "name": "Linked DAP",
                  "launch": {"default": "linked-dap --listen"}
                }""", """
                {"type": "linked", "name": "Launch linked file", "request": "launch", "program": "${file}"}""");
        var taken = new UserDefinedDebugAdapterServerDefinition("dap-import-link-taken", "Linked DAP", "taken-dap",
                List.of(), List.of());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(taken);
        var dialog = new NewDebugAdapterServerDialog(getProject());
        try {
            var chosen = NewDebugAdapterServerDialogs.chooseFolder(folder, getTestRootDisposable());

            importTemplateLink(dialog).doClick();

            assertEquals(1, chosen.size());
            assertTrue("IntelliJ's own chooser", chosen.get(0).isForcedToUseIdeaFileChooser());
            var panel = dialog.getDebugAdapterServerPanel();
            assertEquals("a name which no other debug adapter has", "Linked DAP (2)", panel.getServerName());
            assertEquals("linked-dap --listen", panel.getCommandLine());
            assertEquals(List.of("Launch linked file"),
                    panel.getLaunchConfigurations().stream().map(LaunchConfiguration::getName).toList());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            DebugAdapterManager.getInstance().removeDebugAdapterServer(taken);
        }
        assertTrue(errorDialogs.isEmpty());
        assertTrue(errorNotifications.isEmpty());
    }

    public void testImportTemplateOfTheDialogWhoseChooserIsCancelledChangesNothing() {
        var dialog = new NewDebugAdapterServerDialog(getProject());
        try {
            var chosen = NewDebugAdapterServerDialogs.chooseFolder(null, getTestRootDisposable());

            importTemplateLink(dialog).doClick();

            assertEquals(1, chosen.size());
            assertEquals("", dialog.getDebugAdapterServerPanel().getServerName());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
        assertTrue(errorDialogs.isEmpty());
        assertTrue(errorNotifications.isEmpty());
    }

    public void testANameWhoseNumberIsTakenTooGetsTheNextNumber() throws IOException {
        VirtualFile folder = templateFolder("""
                {"id": "numbered-dap", "name": "Numbered DAP", "launch": {"default": "numbered-dap"}}""", null);
        var manager = DebugAdapterManager.getInstance();
        var first = new UserDefinedDebugAdapterServerDefinition("dap-import-numbered", "Numbered DAP", "numbered-dap",
                List.of(), List.of());
        var second = new UserDefinedDebugAdapterServerDefinition("dap-import-numbered-2", "Numbered DAP (2)",
                "numbered-dap", List.of(), List.of());
        manager.addDebugAdapterServerWithoutNotification(first);
        manager.addDebugAdapterServerWithoutNotification(second);
        try {
            var dialog = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null);
            assertNotNull(dialog);
            try {
                assertEquals("Numbered DAP (3)", dialog.getDebugAdapterServerPanel().getServerName());
            } finally {
                dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
            }
        } finally {
            manager.removeDebugAdapterServer(first);
            manager.removeDebugAdapterServer(second);
        }
    }

    public void testAFolderWithoutTemplateJsonIsRefusedWithAnError() throws IOException {
        VirtualFile folder = folder(Map.of("launch.json", "{\"name\": \"Launch\"}"));
        int countBefore = DebugAdapterManager.getInstance().getDebugAdapterServers().size();

        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null));

        // What is wrong, rather than the text which the import shows when it doesn't know
        assertRefusedWith(DAPBundle.message("new.debug.adapter.dialog.import.folder.missing.template"));
        assertEquals(countBefore, DebugAdapterManager.getInstance().getDebugAdapterServers().size());
    }

    public void testAMalformedDebugConfigurationIsRefusedWithAnErrorWhichNamesItsFile() throws IOException {
        // With a trailing comma
        VirtualFile folder = templateFolder("""
                {"id": "malformed-dap", "name": "Malformed DAP", "launch": {"default": "malformed-dap"}}""", """
                {
                  "name": "Launch",
                }""");

        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null));

        String error = assertRefused();
        assertTrue(error, error.startsWith("launch.json is invalid: "));
        assertTrue("the place in the file: " + error, error.contains("line 3"));
    }

    public void testADebugConfigurationWhichIsntAJsonObjectIsRefusedWithAnErrorWhichNamesItsFile() throws IOException {
        VirtualFile folder = folder(Map.of("template.json", """
                {"id": "array-dap", "name": "Array DAP", "launch": {"default": "array-dap"}}""",
                "attach.json", "[]"));

        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null));

        assertRefusedWith("attach.json is invalid: "
                + DAPBundle.message("dap.project.folder.configuration.not.object"));
    }

    public void testAnInvalidInstallerIsRefusedWithAnErrorWhichNamesItsFile() throws IOException {
        // Which the folder of a debug adapter of the project would be refused for at its next read
        VirtualFile folder = folder(Map.of("template.json", """
                {"id": "installer-dap", "name": "Installer DAP", "launch": {"default": "installer-dap"}}""",
                "installer.json", "{\"id\": \"installer-dap\", \"exec\": }"));

        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null));

        String error = assertRefused();
        assertTrue(error, error.startsWith("installer.json is invalid: "));
    }

    public void testTheSocketOfATemplateGivesTheTransport() throws IOException {
        // As the folder of a debug adapter of a project has it, when the command and the ready pattern don't give it
        VirtualFile folder = templateFolder("""
                {
                  "id": "socket-dap",
                  "name": "Socket DAP",
                  "launch": {"default": "socket-dap --listen 4711"},
                  "socket": {"mode": "startAndConnect", "port": 4711}
                }""", null);
        var socket = UserDefinedDebugAdapterServerDefinition.toDebugAdapterTransport(
                UserDefinedTransport.Mode.START_AND_CONNECT, 4711);
        assertSame("the command alone gives another transport", UserDefinedTransport.STDIO,
                UserDefinedDebugAdapterServerDefinition.inferTransport("socket-dap --listen 4711", 0, null));

        var dialog = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null);
        assertNotNull(dialog);
        assertEquals(socket, dialog.getDebugAdapterServerPanel().getTransport());
        assertEquals(List.of(), dialog.doValidateAll());
        dialog.doOKAction();
        var created = dialog.getCreatedServer();
        assertNotNull(created);
        try {
            assertEquals(socket, created.getTransport());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(created);
        }
    }

    public void testWhatLsp4ijCantUseInATemplateIsAWarningWhichKeepsOkEnabled() throws IOException {
        VirtualFile folder = templateFolder("""
                {
                  "id": "unknown-socket-dap",
                  "name": "Unknown socket DAP",
                  "launch": {"default": "unknown-socket-dap"},
                  "socket": {"mode": "pipe"}
                }""", null);

        var dialog = NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null);
        assertNotNull(dialog);
        try {
            assertSame(UserDefinedTransport.STDIO, dialog.getDebugAdapterServerPanel().getTransport());
            var validations = dialog.doValidateAll();
            assertEquals(1, validations.size());
            assertEquals(LanguageServerBundle.messageHtmlBody("language.server.template.socket.mode", "pipe"),
                    validations.get(0).message);
            assertTrue(validations.get(0).warning);
            assertTrue(validations.get(0).okEnabled);

            // A template which LSP4IJ reads whole, loaded after it, has none
            dialog.loadFromTemplate(DAPTemplate.NONE);
            assertEquals(List.of(), dialog.doValidateAll().stream().map(validation -> validation.message).toList());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testATemplateWhichNeedsANewerLsp4ijIsRefusedWithAnError() throws IOException {
        VirtualFile folder = templateFolder("""
                {
                  "id": "newer-dap",
                  "name": "Newer DAP",
                  "minLsp4ijVersion": "999.0.0",
                  "launch": {"default": "newer-dap"}
                }""", null);

        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), folder, null));

        assertEquals(1, errorDialogs.size());
        assertTrue(errorDialogs.get(0), errorDialogs.get(0).contains("999.0.0"));
        assertEquals(1, errorNotifications.size());
        assertTrue(errorNotifications.get(0).getContent().contains("999.0.0"));
    }

    /**
     * Returns the Import template... link of the given dialog, which the user clicks.
     */
    private static @NotNull HyperlinkLabel importTemplateLink(@NotNull NewDebugAdapterServerDialog dialog) {
        String text = DAPBundle.message("new.debug.adapter.dialog.import.template");
        Component root = dialog.getPreferredFocusedComponent();
        assertNotNull(root);
        while (root.getParent() != null) {
            root = root.getParent();
        }
        return UIUtil.findComponentsOfType((JComponent) root, HyperlinkLabel.class).stream()
                .filter(link -> text.equals(link.getText()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No link " + text));
    }

    /**
     * Asserts that the import was refused with one error dialog and one notification, which say the same, and returns
     * what they say.
     */
    private @NotNull String assertRefused() {
        assertEquals(errorDialogs.toString(), 1, errorDialogs.size());
        assertEquals(1, errorNotifications.size());
        assertEquals(errorDialogs.get(0), errorNotifications.get(0).getContent());
        return errorDialogs.get(0);
    }

    private void assertRefusedWith(@NotNull String error) {
        assertEquals(error, assertRefused());
    }

    private @NotNull VirtualFile templateFolder(@NotNull String templateJson, String launchJson) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("template.json", templateJson);
        if (launchJson != null) {
            files.put("launch.json", launchJson);
        }
        return folder(files);
    }

    /**
     * Writes a template folder with the given files, by their names, which is deleted after the test.
     */
    private @NotNull VirtualFile folder(@NotNull Map<String, String> files) throws IOException {
        Path dir = Files.createTempDirectory("lsp4ij-dap-import");
        folders.add(dir);
        for (var file : files.entrySet()) {
            Files.writeString(dir.resolve(file.getKey()), file.getValue(), StandardCharsets.UTF_8);
        }
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toAbsolutePath().toString());
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir);
        assertNotNull(folder);
        folder.refresh(false, true);
        return folder;
    }
}
