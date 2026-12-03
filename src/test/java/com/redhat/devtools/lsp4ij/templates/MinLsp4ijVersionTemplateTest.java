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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.JsonObject;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;

import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.above;
import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.below;
import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.equal;
import static com.redhat.devtools.lsp4ij.internal.MinLsp4ijVersions.running;

/**
 * A template whose template.json or installer.json needs a newer LSP4IJ is refused when it is imported, or loaded to
 * create a language server or a debug adapter; a template without a minimum is read as before (#2090).
 */
public class MinLsp4ijVersionTemplateTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read when the checkout isn't in the user's home directory
        for (String templates : new String[]{
                PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp"),
                PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap")}) {
            assertNotNull(templates);
            VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        }
    }

    public void testALanguageServerTemplateWithoutAMinimumOrWhoseMinimumIsThisVersionOrOlderIsImported() throws IOException {
        for (String minimum : new String[]{null, below(), equal()}) {
            var template = LanguageServerTemplateManager.getInstance().importServerTemplate(templateFolder(minimum, null));

            assertNotNull(minimum, template);
            assertEquals(minimum, template.getMinLsp4ijVersion());
            assertNull(minimum, template.checkMinLsp4ijVersion());
        }
    }

    public void testALanguageServerTemplateWhichNeedsANewerLsp4ijIsRefused() throws IOException {
        var folder = templateFolder(above(), null);

        var refused = assertRefused(() -> LanguageServerTemplateManager.getInstance().importServerTemplate(folder));

        assertEquals("The template \"Test\" needs LSP4IJ " + above() + " or later, and this is " + running() + ".", refused);
    }

    public void testALanguageServerTemplateWhoseInstallerNeedsANewerLsp4ijIsRefused() throws IOException {
        var folder = templateFolder(null, above());

        var refused = assertRefused(() -> LanguageServerTemplateManager.getInstance().importServerTemplate(folder));

        assertEquals("The installer of the template \"Test\" needs LSP4IJ " + above() + " or later, and this is " + running() + ".", refused);
    }

    public void testADebugAdapterTemplateIsImportedOrRefusedAlike() throws IOException {
        for (String minimum : new String[]{null, below(), equal()}) {
            var template = DAPTemplateManager.getInstance().importServerTemplate(templateFolder(minimum, minimum));

            assertNotNull(minimum, template);
            assertEquals(minimum, template.getMinLsp4ijVersion());
        }
        var newerTemplate = templateFolder(above(), null);
        var newerInstaller = templateFolder(null, above());

        var refused = assertRefused(() -> DAPTemplateManager.getInstance().importServerTemplate(newerTemplate));
        assertEquals("The template \"Test\" needs LSP4IJ " + above() + " or later, and this is " + running() + ".", refused);
        assertRefused(() -> DAPTemplateManager.getInstance().importServerTemplate(newerInstaller));
    }

    public void testATemplateWhichNeedsANewerLsp4ijIsNotLoadedToCreateAServer() {
        // What the dialogs which create a language server or a debug adapter check, also for a template of a plugin
        var template = new LanguageServerTemplate();
        template.setName("Test");
        assertNull(template.checkMinLsp4ijVersion());

        template.setMinLsp4ijVersion(above());

        assertEquals("The template \"Test\" needs LSP4IJ " + above() + " or later, and this is " + running() + ".",
                template.checkMinLsp4ijVersion());
    }

    public void testNoBundledTemplateNeedsANewerLsp4ij() {
        for (var template : LanguageServerTemplateManager.getInstance().getTemplates()) {
            assertNull(template.getName(), template.checkMinLsp4ijVersion());
        }
        for (var template : DAPTemplateManager.getInstance().getTemplates()) {
            assertNull(template.getName(), template.checkMinLsp4ijVersion());
        }
    }

    private interface Import {
        void run() throws IOException;
    }

    /**
     * Returns the message of the IOException which refuses the import.
     */
    private static @NotNull String assertRefused(@NotNull Import importTemplate) {
        try {
            importTemplate.run();
        } catch (IOException e) {
            return e.getMessage();
        }
        throw new AssertionError("The template must be refused");
    }

    private int folders;

    /**
     * Returns a new template folder, whose template.json and installer.json say the given minimum versions of LSP4IJ,
     * and which has no installer.json when its minimum is null.
     */
    private @NotNull VirtualFile templateFolder(@Nullable String templateMinimum, @Nullable String installerMinimum) throws IOException {
        String folder = "template" + folders++;
        var template = new JsonObject();
        template.addProperty("id", "test");
        template.addProperty("name", "Test");
        var programArgs = new JsonObject();
        programArgs.addProperty("default", "test-server");
        template.add("programArgs", programArgs);
        if (templateMinimum != null) {
            template.addProperty("minLsp4ijVersion", templateMinimum);
        }
        myFixture.getTempDirFixture().createFile(folder + "/template.json", template.toString());
        if (installerMinimum != null) {
            var installer = new JsonObject();
            installer.addProperty("name", "Test installer");
            installer.addProperty("minLsp4ijVersion", installerMinimum);
            myFixture.getTempDirFixture().createFile(folder + "/installer.json", installer.toString());
        }
        return myFixture.getTempDirFixture().getFile(folder);
    }
}
