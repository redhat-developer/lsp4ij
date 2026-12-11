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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * A user-defined debug adapter remembers the template which it was created from (#2604), as a user-defined language
 * server does: the settings store its id, and one which an earlier LSP4IJ stored without it gets the one which its
 * installer names, which the installers of the templates of LSP4IJ have as their id, or had another id for before
 * 0.30.3.
 */
public class DebugAdapterTemplateIdTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "6a0f3c2e-8f5d-4b8e-9d2b-7c1e0a9f4d31";

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates/dap");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var registered = DebugAdapterManager.getInstance().getDebugAdapterServerById(SERVER_ID);
            if (registered != null) {
                DebugAdapterManager.getInstance().removeDebugAdapterServer(registered);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTemplateOfADebugAdapterIsStoredAndLoadedAgain() {
        var server = goDelve();

        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        var stored = settings();
        assertEquals("go-delve", stored.getTemplateId());
        // As the settings write it, and read it when the IDE starts
        var element = XmlSerializer.serialize(stored);
        assertTrue(JDOMUtil.write(element), JDOMUtil.write(element).contains("\"templateId\" value=\"go-delve\""));
        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(
                XmlSerializer.deserialize(element, UserDefinedDebugAdapterServerSettings.ItemSettings.class));
        assertEquals("go-delve", loaded.getTemplateId());
        assertEquals("Go Delve", loaded.getDisplayName());
    }

    public void testADebugAdapterWithoutATemplateStoresNone() {
        var server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Own", "own-dap", List.of(), List.of());

        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        assertNull(settings().getTemplateId());
        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(XmlSerializer.deserialize(
                XmlSerializer.serialize(settings()), UserDefinedDebugAdapterServerSettings.ItemSettings.class));
        assertNull(loaded.getTemplateId());
    }

    public void testAnUpdateOfTheDebugAdapterKeepsItsTemplate() {
        var server = goDelve();
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        // As the settings page of the debug adapter saves it
        DebugAdapterManager.getInstance().updateServerDefinition(
                new DebugAdapterManager.UpdateDebugAdapterServerRequest(server, "Renamed", null, null, true,
                        "dlv dap --log", 0, null, List.of(), List.of(), null, null, null, null), false);

        assertEquals("go-delve", server.getTemplateId());
        assertEquals("go-delve", settings().getTemplateId());
    }

    public void testADebugAdapterStoredWithoutItsTemplateGetsTheOneWhichItsInstallerNames() {
        // As an LSP4IJ before 0.31.0 stored a debug adapter created from the Python - Debugpy template
        var setting = setting(null, """
                {
                  "id": "python-debugpy",
                  "name": "Python - Debugpy",
                  "check": {}
                }""");

        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(setting);

        assertEquals("python-debugpy", loaded.getTemplateId());
        // Which the settings then store
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(loaded);
        assertEquals("python-debugpy", settings().getTemplateId());
    }

    public void testTheIdWhichTheInstallerOfATemplateHadBefore0303GivesTheTemplate() {
        // As the installers of these templates were copied into the debug adapters created from them before 0.30.3
        assertEquals("python-debugpy", loadedTemplateId(null, "{\"id\": \"debugpy\", \"name\": \"debugpy\"}"));
        assertEquals("vscode-js-debug", loadedTemplateId(null, "{\"id\": \"vscode-js-debug-installer\"}"));
        assertEquals("erlang-edb", loadedTemplateId(null, "{\"id\": \"erlang-edb-installer\"}"));
        assertEquals("perl-dap", loadedTemplateId(null, "{\"id\": \"perl-dap-installer\"}"));
        // The installer of ruby-rdbg always had its id. ruby-lsp is the one of a language server
        assertEquals("ruby-rdbg", loadedTemplateId(null, "{\"id\": \"ruby-rdbg\"}"));
        assertNull(loadedTemplateId(null, "{\"id\": \"ruby-lsp\"}"));
        // Which the settings then store
        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(setting(null, "{\"id\": \"debugpy\"}"));
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(loaded);
        assertEquals("python-debugpy", settings().getTemplateId());
    }

    public void testOnlyTheIdOfATemplateOfLsp4ijIsTaken() {
        // One of the user's own, and ids which are none exactly
        assertNull(loadedTemplateId(null, "{\"id\": \"my-debug-adapter\"}"));
        assertNull(loadedTemplateId(null, "{\"id\": \"Python-Debugpy\"}"));
        assertNull(loadedTemplateId(null, "{\"id\": \"Debugpy\"}"));
        assertNull("an installer without an id", loadedTemplateId(null, "{\"name\": \"Python - Debugpy\"}"));
        assertNull("an id which isn't a text", loadedTemplateId(null, "{\"id\": {\"name\": \"python-debugpy\"}}"));
        assertNull("an installer which isn't JSON", loadedTemplateId(null, "{\"id\": \"python-debugpy\""));
        assertNull("no installer", loadedTemplateId(null, null));
    }

    public void testAStoredTemplateIsKeptWhateverTheInstallerNames() {
        assertEquals("go-delve", loadedTemplateId("go-delve", "{\"id\": \"python-debugpy\"}"));
    }

    /**
     * Returns a debug adapter created from the Go Delve template.
     */
    private static @NotNull UserDefinedDebugAdapterServerDefinition goDelve() {
        var server = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Go Delve", "dlv dap", List.of(),
                List.of());
        server.setTemplateId("go-delve");
        return server;
    }

    private static @Nullable String loadedTemplateId(@Nullable String templateId,
                                                     @Nullable String installerConfiguration) {
        return DebugAdapterManager.createUserDefinedServerDefinition(setting(templateId, installerConfiguration))
                .getTemplateId();
    }

    private static @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings setting(
            @Nullable String templateId,
            @Nullable String installerConfiguration) {
        var setting = new UserDefinedDebugAdapterServerSettings.ItemSettings();
        setting.setServerId(SERVER_ID);
        setting.setServerName("Python - Debugpy");
        setting.setCommandLine("python -m debugpy.adapter");
        setting.setInstallerConfiguration(installerConfiguration);
        setting.setTemplateId(templateId);
        return setting;
    }

    private static @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings settings() {
        var settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(SERVER_ID);
        assertNotNull(settings);
        return settings;
    }
}
