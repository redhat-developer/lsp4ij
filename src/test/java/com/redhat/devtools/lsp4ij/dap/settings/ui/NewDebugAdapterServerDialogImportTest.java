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
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LSPNotificationConstants;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Import template… of the New Debug Adapter Server dialog, which Import… of the settings of the debug adapters and of a
 * run configuration of a debug adapter use, imports a debug adapter template folder, as the dialog of a new language
 * server does: it fills the dialog, which the user confirms before the debug adapter is created.
 */
public class NewDebugAdapterServerDialogImportTest extends BasePlatformTestCase {

    private final List<String> errorDialogs = new CopyOnWriteArrayList<>();
    private final List<Notification> errorNotifications = new CopyOnWriteArrayList<>();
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

    public void testAFolderWithoutTemplateJsonIsRefusedWithAnError() throws IOException {
        Path dir = Files.createTempDirectory("lsp4ij-dap-import-missing");
        Files.writeString(dir.resolve("launch.json"), "{\"name\": \"Launch\"}", StandardCharsets.UTF_8);
        int countBefore = DebugAdapterManager.getInstance().getDebugAdapterServers().size();

        assertNull(NewDebugAdapterServerDialog.createImportedDialog(getProject(), refresh(dir), null));

        assertEquals(1, errorDialogs.size());
        assertTrue(errorDialogs.get(0), errorDialogs.get(0).contains("template.json"));
        assertEquals(1, errorNotifications.size());
        assertTrue(errorNotifications.get(0).getContent().contains("template.json"));
        assertEquals(countBefore, DebugAdapterManager.getInstance().getDebugAdapterServers().size());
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

    private @NotNull VirtualFile templateFolder(@NotNull String templateJson, String launchJson) throws IOException {
        Path dir = Files.createTempDirectory("lsp4ij-dap-import");
        Files.writeString(dir.resolve("template.json"), templateJson, StandardCharsets.UTF_8);
        if (launchJson != null) {
            Files.writeString(dir.resolve("launch.json"), launchJson, StandardCharsets.UTF_8);
        }
        return refresh(dir);
    }

    private @NotNull VirtualFile refresh(@NotNull Path dir) {
        dir.toFile().deleteOnExit();
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toAbsolutePath().toString());
        VirtualFile folder = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir);
        assertNotNull(folder);
        folder.refresh(false, true);
        return folder;
    }
}
