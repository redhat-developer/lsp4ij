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
package com.redhat.devtools.lsp4ij.dap.descriptors.templates;

import com.google.gson.JsonParser;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The templates of the debug adapters that attach to the program themselves, over their standard input and output,
 * start the debug adapter for an attach (#2337), and the templates of the debug adapters which an attach connects to
 * don't.
 */
public class AttachStartServerTemplatesTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testTheEdbTemplateStartsEdbToAttachToANode() {
        DAPTemplate template = template("erlang-edb");
        assertTrue("an attach starts edb", template.isAttachStartServer());

        var attaches = attaches(template);
        assertEquals(List.of("Attach to node mynode@localhost"), attaches.stream().map(LaunchConfiguration::getName).toList());
        var config = JsonParser.parseString(attaches.get(0).getContent()).getAsJsonObject().getAsJsonObject("config");
        assertEquals("mynode@localhost", config.get("node").getAsString());
        assertEquals("${workspaceFolder}", config.get("cwd").getAsString());
    }

    public void testThePerlDapTemplateStartsPerlDapToAttachByPidOrTcp() {
        DAPTemplate template = template("perl-dap");
        assertTrue("an attach starts perl-dap", template.isAttachStartServer());

        var tcp = attaches(template).stream().filter(attach -> attach.getName().equals("Attach by TCP")).findFirst()
                .orElseThrow();
        // perl-dap 0.17.0 refuses a host name: "invalid socket address syntax"
        assertEquals("127.0.0.1", JsonParser.parseString(tcp.getContent()).getAsJsonObject().get("host").getAsString());
    }

    public void testTheTemplatesOfDebugAdaptersThatAnAttachConnectsToDoNotStartThem() {
        List.of("go-delve", "python-debugpy", "vscode-js-debug").forEach(id ->
                assertFalse(id + ": an attach connects to the debug adapter", template(id).isAttachStartServer()));
    }

    private static @NotNull DAPTemplate template(@NotNull String id) {
        DAPTemplate template = DAPTemplateManager.getInstance().findTemplateById(id);
        assertNotNull("The " + id + " template is bundled", template);
        return template;
    }

    private static @NotNull List<LaunchConfiguration> attaches(@NotNull DAPTemplate template) {
        return template.getLaunchConfigurations().stream()
                .filter(configuration -> configuration.getType() == DebugMode.ATTACH)
                .toList();
    }
}
