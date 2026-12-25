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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileSaverDescriptor;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.console.explorer.actions.ExportServerAction;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.settings.ui.NewDebugAdapterServerDialog;
import com.redhat.devtools.lsp4ij.launching.ui.NewLanguageServerDialog;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The Import... and Export of the language servers open IntelliJ's own file chooser, as those of the debug adapters
 * do, rather than the native dialog of macOS and Windows (#2771).
 */
public class IdeFileChoosersTest extends BasePlatformTestCase {

    private RecordingFileChoosers choosers;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        choosers = RecordingFileChoosers.install(getTestRootDisposable());
    }

    public void testTheImportOfALanguageServerTemplateChoosesAFolderInIntelliJsChooser() {
        assertNull("cancelled", NewLanguageServerDialog.chooseTemplateFolder(getProject()));

        assertTemplateFolder(choosers.theOneOpenedInTheIdeChooser(),
                LanguageServerBundle.message("new.language.server.dialog.export.template.title"),
                LanguageServerBundle.message("new.language.server.dialog.export.template.description"));
    }

    public void testTheImportOfADebugAdapterTemplateChoosesAFolderInIntelliJsChooser() {
        assertNull("cancelled", NewDebugAdapterServerDialog.chooseTemplateFolder(getProject()));

        assertTemplateFolder(choosers.theOneOpenedInTheIdeChooser(),
                DAPBundle.message("new.debug.adapter.dialog.import.template.title"),
                DAPBundle.message("new.debug.adapter.dialog.import.template.description"));
    }

    public void testTheExportOfALanguageServerSavesTheZipInIntelliJsSaveDialog() {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server",
                null, null, "node server.js --stdio", null, Map.of(), false, null, false, null, null, null, null,
                null, null);
        var export = new ExportServerAction(List.of(definition));

        export.actionPerformed(TestActionEvent.createTestEvent(export, DataContext.EMPTY_CONTEXT));

        var descriptor = choosers.theOneOpenedInTheIdeChooser();
        assertInstanceOf(descriptor, FileSaverDescriptor.class);
        assertEquals(LanguageServerBundle.message("action.lsp.console.explorer.export.servers.zip.save.title"),
                descriptor.getTitle());
    }

    private static void assertTemplateFolder(@NotNull FileChooserDescriptor descriptor,
                                             @NotNull String title,
                                             @NotNull String description) {
        assertTrue("a folder", descriptor.isChooseFolders());
        assertFalse("no file", descriptor.isChooseFiles());
        assertEquals(title, descriptor.getTitle());
        assertEquals(description, descriptor.getDescription());
    }
}
