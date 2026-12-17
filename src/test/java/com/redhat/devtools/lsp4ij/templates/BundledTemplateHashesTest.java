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

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * Each template of LSP4IJ has a {@code lastChanged}, and the hash of its values which
 * {@code src/test/resources/templates/template-hashes.properties} keeps (#2589): a template whose values change without
 * {@code ./gradlew updateTemplateVersions} fails here, with a message which names the template and the task.
 * <p>
 * {@code updateTemplateVersions} runs this test only, with {@value TemplateHashes#UPDATE_PROPERTY}: it then sets the
 * {@code lastChanged} of each changed {@code template.json} in the sources, and writes the new hashes, instead of
 * failing.
 */
public class BundledTemplateHashesTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testEachTemplateHasALastChangedAndTheHashOfItsValues() throws IOException {
        var lsp = LanguageServerTemplateManager.getInstance().getTemplateRoot();
        var dap = DAPTemplateManager.getInstance().getTemplateRoot();
        assertNotNull(lsp);
        assertNotNull(dap);
        List<TemplateHashes.HashedTemplate> templates = TemplateHashes.read(lsp, dap);
        assertFalse(templates.isEmpty());

        if (Boolean.getBoolean(TemplateHashes.UPDATE_PROPERTY)) {
            update(templates);
            return;
        }

        Map<String, String> hashes;
        var resource = BundledTemplateHashesTest.class.getResourceAsStream(TemplateHashes.HASHES_RESOURCE);
        assertNotNull(TemplateHashes.HASHES_RESOURCE + " is missing: run " + TemplateHashes.UPDATE_TASK, resource);
        try (var reader = new InputStreamReader(resource, StandardCharsets.UTF_8)) {
            hashes = TemplateHashes.readHashes(reader);
        }
        List<String> problems = TemplateHashes.check(templates, hashes);
        assertTrue(String.join("\n", problems), problems.isEmpty());
    }

    /**
     * Sets the {@code lastChanged} of each changed template in the sources, and writes the new hashes, as
     * {@code updateTemplateVersions} asks.
     */
    private static void update(List<TemplateHashes.HashedTemplate> templates) throws IOException {
        String sourceRoot = System.getProperty("lsp4ij.sourceRoot");
        String version = System.getProperty(TemplateHashes.VERSION_PROPERTY);
        assertNotNull("The build gives -Dlsp4ij.sourceRoot=<project>/src/main", sourceRoot);
        assertNotNull("updateTemplateVersions gives -D" + TemplateHashes.VERSION_PROPERTY, version);
        boolean notifies = !"false".equals(System.getProperty(TemplateHashes.NOTIFIES_PROPERTY));
        Path main = Path.of(sourceRoot);
        Path hashFile = main.resolveSibling("test").resolve("resources")
                .resolve(TemplateHashes.HASHES_RESOURCE.substring(1));
        List<String> report = TemplateHashes.update(templates, TemplateHashes.readHashes(hashFile),
                main.resolve("resources").resolve("templates"), hashFile, version, notifies);
        String reportFile = System.getProperty(TemplateHashes.REPORT_PROPERTY);
        if (reportFile != null) {
            Path path = Path.of(reportFile);
            Files.createDirectories(path.getParent());
            Files.writeString(path, report.isEmpty()
                    ? "No template changed\n"
                    : String.join("\n", report) + "\n", StandardCharsets.UTF_8);
        }
    }
}
