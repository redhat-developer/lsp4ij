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
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The settings of a user-defined debug adapter store its base, the values of the template which it was created from
 * and the version of the template (#2604): it is kept when the IDE starts, which registers the debug adapters of the
 * settings again, and when the debug adapter is changed.
 */
public class DebugAdapterTemplateBaseTest extends LightPlatformTestCase {

    private static final String SERVER_ID = "0b8f6f0e-3c1d-4c55-9a3e-5d2f1e7a9c42";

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

    public void testTheBaseIsStoredAndLoadedAgain() {
        var base = DAPTemplateBase.of(template("python-debugpy"));
        var server = server();
        server.setTemplateBase(base);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        // As the settings write it, and read it when the IDE starts, which registers the debug adapter again
        var element = XmlSerializer.serialize(settings(), new SkipDefaultsSerializationFilter());
        String xml = JDOMUtil.write(element);
        assertTrue(xml, xml.contains("templateBase"));
        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(
                XmlSerializer.deserialize(element, UserDefinedDebugAdapterServerSettings.ItemSettings.class));
        assertSameBase(base, loaded.getTemplateBase());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(loaded);
        assertSameBase(base, settings().getTemplateBase());
    }

    public void testAnUpdateOfTheDebugAdapterKeepsItsBase() {
        var base = DAPTemplateBase.of(template("go-delve"));
        var server = server();
        server.setTemplateBase(base);
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        // As the settings page of the debug adapter saves it, with the user's own installer
        DebugAdapterManager.getInstance().updateServerDefinition(
                new DebugAdapterManager.UpdateDebugAdapterServerRequest(server, "Renamed", null, null, true,
                        "dlv dap --log", 0, null, List.of(), List.of(), null, null, null, "{\"id\": \"own\"}"),
                false);

        assertSame(base, server.getTemplateBase());
        assertSame(base, settings().getTemplateBase());
        assertEquals(template("go-delve").getInstallerConfiguration(), base.getInstallerConfiguration());
    }

    public void testTheIgnoredVersionOfTheTemplateIsStoredAndLoadedAgain() {
        // As Ignore this version of the notification of an update from the template stores it (#2589)
        var server = server();
        server.setIgnoredTemplateVersion("0.31.2");
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        var element = XmlSerializer.serialize(settings(), new SkipDefaultsSerializationFilter());
        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(
                XmlSerializer.deserialize(element, UserDefinedDebugAdapterServerSettings.ItemSettings.class));

        assertEquals("0.31.2", loaded.getIgnoredTemplateVersion());
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(loaded);
        assertEquals("0.31.2", settings().getIgnoredTemplateVersion());
    }

    public void testADebugAdapterWithoutABaseStoresNone() {
        // As one created without a template, or by an LSP4IJ before 0.31.0, which gets its template from its installer
        var server = server();
        server.setInstallerConfiguration("{\"id\": \"go-delve\"}");
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(server);

        var element = XmlSerializer.serialize(settings(), new SkipDefaultsSerializationFilter());
        assertFalse(JDOMUtil.write(element), JDOMUtil.write(element).contains("templateBase"));
        var loaded = DebugAdapterManager.createUserDefinedServerDefinition(
                XmlSerializer.deserialize(element, UserDefinedDebugAdapterServerSettings.ItemSettings.class));
        assertEquals("go-delve", loaded.getTemplateId());
        assertNull(loaded.getTemplateBase());
    }

    private static void assertSameBase(@NotNull DAPTemplateBase expected, DAPTemplateBase actual) {
        assertNotNull(actual);
        assertEquals(expected.getTemplateVersion(), actual.getTemplateVersion());
        assertEquals(expected.getInstallerConfiguration(), actual.getInstallerConfiguration());
        assertEquals(expected.getMappings(), actual.getMappings());
        assertEquals(expected.getLaunchConfigurations().size(), actual.getLaunchConfigurations().size());
        for (int i = 0; i < expected.getLaunchConfigurations().size(); i++) {
            var expectedConfiguration = expected.getLaunchConfigurations().get(i);
            var actualConfiguration = actual.getLaunchConfigurations().get(i);
            assertEquals(expectedConfiguration.getId(), actualConfiguration.getId());
            assertEquals(expectedConfiguration.getName(), actualConfiguration.getName());
            assertEquals(expectedConfiguration.getContent(), actualConfiguration.getContent());
            assertSame(expectedConfiguration.getType(), actualConfiguration.getType());
        }
    }

    private static @NotNull UserDefinedDebugAdapterServerDefinition server() {
        return new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Debug adapter", "adapter --port ${port}",
                List.of(), List.of());
    }

    private static @NotNull DAPTemplate template(@NotNull String id) {
        var template = DAPTemplateManager.getInstance().findTemplateById(id);
        assertNotNull(id, template);
        return template;
    }

    private static @NotNull UserDefinedDebugAdapterServerSettings.ItemSettings settings() {
        var settings = UserDefinedDebugAdapterServerSettings.getInstance().getSettings(SERVER_ID);
        assertNotNull(settings);
        return settings;
    }
}
