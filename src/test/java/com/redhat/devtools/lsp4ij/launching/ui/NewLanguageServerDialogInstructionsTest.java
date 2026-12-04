/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.ui;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.templates.ServerTemplate;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Map;

/**
 * The New Language Server dialog has a help button, which opens the instructions of the template, its README.md, for a
 * template which has some, and only for it (#1935). A template imported from a folder can have a README.md; a bundled
 * template has none, since its instructions are its page under docs/, which the dialog links (#2449).
 */
public class NewLanguageServerDialogInstructionsTest extends BasePlatformTestCase {

    public void testTheHelpButtonShowsForATemplateWithInstructionsOnly() {
        var dialog = new NewLanguageServerDialog(getProject());
        try {
            assertFalse("Without a template, there are no instructions", dialog.isHelpButtonVisible());

            dialog.loadFromTemplate(template("With instructions", "# Install\n\nRun the installer."));
            assertTrue("A template with a README has instructions", dialog.isHelpButtonVisible());

            dialog.loadFromTemplate(template("Without instructions", null));
            assertFalse("A template without a README has no instructions", dialog.isHelpButtonVisible());
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    public void testTheHelpButtonShowsForAnImportedTemplateWithAReadmeAndNotForABundledTemplate() throws IOException {
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read when the checkout isn't in the user's home directory
        String bundledTemplates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(bundledTemplates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), bundledTemplates);
        var manager = LanguageServerTemplateManager.getInstance();
        var withReadme = manager.importServerTemplate(templateFolder("with-readme", "# Install\n\nRun the installer."));
        var withoutReadme = manager.importServerTemplate(templateFolder("without-readme", null));
        var bundled = manager.getTemplates();
        assertContainsElements(bundled.stream().map(LanguageServerTemplate::getId).toList(),
                "typescript-language-server", "zls");

        var dialog = new NewLanguageServerDialog(getProject());
        try {
            dialog.loadFromTemplate(withReadme);
            assertTrue("An imported template with a README has instructions", dialog.isHelpButtonVisible());

            dialog.loadFromTemplate(withoutReadme);
            assertFalse("An imported template without a README has no instructions", dialog.isHelpButtonVisible());

            for (var template : bundled) {
                dialog.loadFromTemplate(template);
                assertFalse("The bundled template " + template.getId() + " has its instructions on its page, not in a README",
                        dialog.isHelpButtonVisible());
            }
        } finally {
            dialog.close(DialogWrapper.CANCEL_EXIT_CODE);
        }
    }

    private static @NotNull LanguageServerTemplate template(@NotNull String name, @Nullable String instructions) {
        var template = new LanguageServerTemplate();
        template.setName(name);
        template.setProgramArgs(Map.of(ServerTemplate.DEFAULT_KEY, "server --stdio"));
        template.setDescription(instructions);
        return template;
    }

    /**
     * Returns a new template folder, as one which the user imports, with a README.md which has the given instructions,
     * and without one when they are null.
     */
    private @NotNull VirtualFile templateFolder(@NotNull String folder, @Nullable String instructions) throws IOException {
        myFixture.getTempDirFixture().createFile(folder + "/template.json", """
                {
                  "name": "Imported",
                  "programArgs": {
                    "default": "server --stdio"
                  }
                }
                """);
        if (instructions != null) {
            myFixture.getTempDirFixture().createFile(folder + "/README.md", instructions);
        }
        return myFixture.getTempDirFixture().getFile(folder);
    }
}
