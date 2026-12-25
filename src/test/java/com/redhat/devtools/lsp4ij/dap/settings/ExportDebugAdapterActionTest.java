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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.notification.NotificationType;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.LightPlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;

/**
 * Export and Export All of the settings of the debug adapters tell how many debug adapters they exported, or why the
 * export failed, and suggest a zip named after the date (#2858).
 */
public class ExportDebugAdapterActionTest extends LightPlatformTestCase {

    private Path dir;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (dir != null) {
                FileUtil.delete(dir.toFile());
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheNotificationTellsHowManyDebugAdaptersWereExported() throws IOException {
        var first = new UserDefinedDebugAdapterServerDefinition("export-first", "First", "first", List.of(),
                List.of());
        var second = new UserDefinedDebugAdapterServerDefinition("export-second", "Second", "second", List.of(),
                List.of());

        var one = ExportDebugAdapterAction.export(zipFile("one.zip"), List.of(first));
        var two = ExportDebugAdapterAction.export(zipFile("two.zip"), List.of(first, second));

        assertEquals(NotificationType.INFORMATION, one.getType());
        assertEquals("Successfully exported 1 debug adapter.", one.getContent());
        assertEquals(NotificationType.INFORMATION, two.getType());
        assertEquals("Successfully exported 2 debug adapters.", two.getContent());
    }

    public void testAnExportWhichFailsIsAnErrorWhichSaysWhy() throws IOException {
        var broken = new UserDefinedDebugAdapterServerDefinition("export-broken", "Broken", "broken", List.of(),
                List.of());
        broken.setLaunchConfigurations(List.of(new LaunchConfiguration("launch.json", "Launch", "[]",
                DebugMode.LAUNCH)));

        var notification = ExportDebugAdapterAction.export(zipFile("broken.zip"), List.of(broken));

        assertEquals(NotificationType.ERROR, notification.getType());
        assertTrue(notification.getContent(),
                notification.getContent().startsWith("Debug adapter export failed: Broken: "));
    }

    public void testTheSaveDialogSuggestsAZipNamedAfterTheDate() {
        assertEquals("lsp4ij-dap-export-2026-12-25.zip",
                ExportDebugAdapterAction.getSuggestedFileName(LocalDate.of(2026, 12, 25)));
    }

    private @NotNull VirtualFile zipFile(@NotNull String name) throws IOException {
        if (dir == null) {
            dir = Files.createTempDirectory("lsp4ij-dap-export-action");
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toString());
        }
        VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(
                Files.createFile(dir.resolve(name)));
        assertNotNull(file);
        return file;
    }
}
