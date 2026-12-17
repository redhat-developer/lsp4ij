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

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The debug adapter which the New Debug Adapter Server dialog adds from a template remembers the id of the template
 * (#2604), which the settings store, as the New Language Server dialog does for a language server.
 */
public class NewDebugAdapterServerDialogTemplateTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testTheAddedDebugAdapterRemembersItsTemplate() {
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template("go-delve"));

        var added = add(dialog);
        try {
            assertEquals("go-delve", added.getTemplateId());
            var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(added.getId());
            assertNotNull(stored);
            assertEquals("go-delve", stored.getTemplateId());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    public void testTheAddedDebugAdapterGetsTheTransportOfItsTemplate() {
        // Go Delve prints the port it listens on, which its ready pattern finds (#2563)
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template("go-delve"));

        var added = add(dialog);
        try {
            assertEquals(UserDefinedDebugAdapterServerDefinition.SOCKET_AUTO, added.getTransport());
            var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(added.getId());
            assertNotNull(stored);
            assertSame(UserDefinedTransport.Mode.START_AND_CONNECT, stored.getTransportMode());
            assertEquals(0, stored.getSocketPort());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    public void testADebugAdapterWhichTalksOverItsStandardInputAndOutputGetsThatTransportFromItsTemplate() {
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template("go-delve"));
        // The template loaded last gives the transport
        dialog.loadFromTemplate(template("python-debugpy"));

        var added = add(dialog);
        try {
            assertSame(UserDefinedTransport.STDIO, added.getTransport());
            var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(added.getId());
            assertNotNull(stored);
            assertSame(UserDefinedTransport.Mode.STDIO, stored.getTransportMode());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    public void testTheLastLoadedTemplateIsRemembered() {
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template("go-delve"));
        dialog.loadFromTemplate(template("vscode-js-debug"));

        var added = add(dialog);
        try {
            assertEquals("vscode-js-debug", added.getTemplateId());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    public void testTheAddedDebugAdapterStoresTheValuesOfItsTemplate() {
        var template = template("python-debugpy");
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template);

        var added = add(dialog);
        try {
            var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(added.getId());
            assertNotNull(stored);
            var base = stored.getTemplateBase();
            assertNotNull(base);
            assertSame(base, added.getTemplateBase());
            assertEquals(DAPTemplateBase.of(template).getTemplateVersion(), base.getTemplateVersion());
            assertEquals(template.getInstallerConfiguration(), base.getInstallerConfiguration());
            assertEquals(template.getAllMappings(), base.getMappings());
            assertEquals(template.getLaunchConfigurations().stream().map(LaunchConfiguration::getContent).toList(),
                    base.getLaunchConfigurations().stream().map(LaunchConfiguration::getContent).toList());
            assertEquals(List.of("attach.json", "launch.json"),
                    base.getLaunchConfigurations().stream().map(LaunchConfiguration::getId).toList());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    public void testTheBaseIsTheOneOfTheLastLoadedTemplate() {
        var dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template("go-delve"));
        dialog.loadFromTemplate(template("vscode-js-debug"));

        var added = add(dialog);
        try {
            assertNotNull(added.getTemplateBase());
            assertEquals(DAPTemplateBase.of(template("vscode-js-debug")).getTemplateVersion(),
                    added.getTemplateBase().getTemplateVersion());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
        // None, which has no id, leaves none
        dialog = new NewDebugAdapterServerDialog(getProject());
        dialog.loadFromTemplate(template("go-delve"));
        dialog.loadFromTemplate(DAPTemplate.NONE);
        added = add(dialog);
        try {
            assertNull(added.getTemplateBase());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    public void testADebugAdapterCreatedWithoutATemplateHasNone() {
        var added = add(new NewDebugAdapterServerDialog(getProject()));
        try {
            assertNull(added.getTemplateId());
            assertNull(added.getTemplateBase());
            var stored = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(added.getId());
            assertNotNull(stored);
            assertNull(stored.getTemplateId());
            assertNull(stored.getTemplateBase());
        } finally {
            DebugAdapterManager.getInstance().removeDebugAdapterServer(added);
        }
    }

    private static @NotNull DAPTemplate template(@NotNull String id) {
        var template = DAPTemplateManager.getInstance().findTemplateById(id);
        assertNotNull(id, template);
        return template;
    }

    /**
     * Presses OK, and returns the debug adapter which the dialog adds.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition add(@NotNull NewDebugAdapterServerDialog dialog) {
        dialog.doOKAction();
        var added = dialog.getCreatedServer();
        assertNotNull(added);
        assertSame("the dialog adds it to the settings", added,
                DebugAdapterManager.getInstance().getDebugAdapterServerById(added.getId()));
        return added;
    }
}
