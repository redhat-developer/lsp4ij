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
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonParser;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.CheckRuntimeTask;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.ConfigureServerTask;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.ExecTask;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;

import java.util.List;

/**
 * The basedpyright template gives the Python cells of Jupyter notebooks the diagnostics of basedpyright, as the
 * notebooks section of the user guide did by hand: it maps the notebooks, which a mapping of the Python files doesn't
 * match, and has basedpyright push its diagnostics, as LSP4IJ doesn't pull the diagnostics of the cells of a notebook.
 * It maps no Python file, which the Python plugin that notebooks need serves already, and the banner doesn't suggest
 * it, as it would only for a notebook that the IDE doesn't open as one. Its installer keeps a basedpyright that the
 * command starts, as one that pip installed on the PATH, and otherwise installs the npm package, once Node.js runs
 * (#2701).
 */
public class BasedpyrightTemplateTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testTheTemplateStartsTheBasedpyrightOnThePathForNotebooks() {
        LanguageServerTemplate template = template();
        assertEquals("basedpyright", template.getName());
        assertEquals("basedpyright-langserver --stdio", template.getProgramArgs());
        assertTrue(template.getUrl(), template.getUrl().endsWith("/docs/user-defined-ls/basedpyright.md"));

        List<ServerMappingSettings> mappings = template.getFileTypeMappings();
        assertEquals(1, mappings.size());
        assertNull(mappings.get(0).getFileType());
        assertEquals(List.of("*.ipynb"), mappings.get(0).getFileNamePatterns());
        assertEquals("python", mappings.get(0).getLanguageId());
        assertEquals(List.of(), template.getLanguageMappings());
        assertFalse("an .ipynb file which the banner sees is one that the IDE doesn't open as a notebook",
                template.isPromotable());

        var initializationOptions = JsonParser.parseString(template.getInitializationOptions()).getAsJsonObject();
        assertTrue(initializationOptions.get("disablePullDiagnostics").getAsBoolean());
    }

    public void testTheInstallerChecksTheCommandAndOtherwiseInstallsTheNpmPackageOnceNodeJsRuns() {
        var installer = ServerInstallerManager.getInstance().loadInstaller(template().getInstallerConfiguration());
        assertFalse("each task is known", installer.hasUnresolvedTask());
        // Into ~/.lsp4ij, without asking
        assertEquals(ServerInstallerDescriptor.Scope.LSP4IJ, installer.getScope());

        // The command of the server, as basedpyright-langserver on the PATH, which pip installs, and then whether it
        // answers initialize
        assertInstanceOf(installer.getCheck(), ExecTask.class);
        assertNotNull(installer.getCheck().getOnSuccess());

        // Node.js first, which says how to install it, then npm install, then the command of the npm package
        assertInstanceOf(installer.getRun(), CheckRuntimeTask.class);
        var npmInstall = installer.getRun().getOnSuccess();
        assertInstanceOf(npmInstall, ExecTask.class);
        assertInstanceOf(npmInstall.getOnSuccess(), ConfigureServerTask.class);
    }

    private static LanguageServerTemplate template() {
        LanguageServerTemplate template = LanguageServerTemplateManager.getInstance().findTemplateById("basedpyright");
        assertNotNull("The basedpyright template is bundled", template);
        return template;
    }
}
