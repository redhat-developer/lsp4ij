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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateUpdate;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.TemplateValue;
import org.jdom.Element;

import java.util.Map;
import java.util.UUID;

/**
 * A language server created from a bundled template whose installer installs into the user's home, as
 * {@code $USER_HOME$/.lsp4ij}, isn't offered an update from the same template once the IDE saved its settings and loaded
 * them again (#2589): the storage of the IDE expands the path macros of the settings when it loads them, and the update
 * compares the values of the language server with its path macros.
 */
public class LanguageServerTemplateUpdatePathMacrosTest extends BasePlatformTestCase {

    private static final String TEMPLATE_ID = "camel-lsp-server";

    private UserDefinedLanguageServerDefinition server;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (server != null) {
                LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), server);
            }
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testALanguageServerWhichInstallsIntoTheHomeIsNotOutdatedOnceItsSettingsAreLoadedAgain() {
        var template = LanguageServerTemplateManager.getInstance().findTemplateById(TEMPLATE_ID);
        assertNotNull(template);
        assertTrue(template.getInstallerConfiguration(), template.getInstallerConfiguration().contains("$USER_HOME$"));
        // As the New Language Server dialog creates it from the template
        server = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), TEMPLATE_ID, template.getName(),
                null, null, "java -jar camel-lsp-server.jar", null, Map.of(), true, template.getConfiguration(), false,
                template.getConfigurationSchema(), template.getInitializationOptions(), null,
                template.getClientConfiguration(), template.getInstallerConfiguration(), null);
        server.setTemplateBase(LanguageServerTemplateBase.of(template));
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server,
                ServerMappingsPanel.getMappingsOf(template));

        var loaded = saveAndLoadAgain().getUserDefinedLanguageServerSettings(server.getId());
        assertFalse("the storage expanded the path macros of the installer",
                loaded.getInstallerConfigurationContent().contains("$USER_HOME$"));
        // As the IDE registers the language server when it starts
        var definition = LanguageServersRegistry.createUserDefinedServerDefinition(server.getId(), loaded,
                GlobalLanguageServerSettings.getInstance().getLanguageServerSettings(server.getId()));
        var update = LanguageServerTemplateUpdate.of(definition);

        assertNotNull(update);
        assertFalse(update.isOutdated());
        assertEmpty("Show changes has nothing to show", update.getChangedValues());
        assertTrue(update.getValues().stream().allMatch(TemplateValue::isSameAsTemplate));
        assertEquals("the base has the hash of the template, which a template without lastChanged compares",
                LanguageServerTemplateBase.of(template).computeHash(), definition.getTemplateBase().computeHash());
    }

    /**
     * Saves the settings of the user-defined language servers and loads them again, as the IDE does when it exits and
     * starts again: its storage collapses the paths of the settings into their path macros when it saves them, and
     * expands the path macros when it loads them.
     */
    private static UserDefinedLanguageServerSettings saveAndLoadAgain() {
        var settings = UserDefinedLanguageServerSettings.getInstance();
        var macros = PathMacroManager.getInstance(ApplicationManager.getApplication());
        var component = XmlSerializer.serialize(settings.getState());
        component.setName("component");
        component.setAttribute("name", "UserDefinedLanguageServerSettingsState");
        var file = new Element("application").addContent(component);
        macros.collapsePaths(file);
        macros.expandPaths(file);
        settings.loadState(XmlSerializer.deserialize(file.getChild("component"),
                UserDefinedLanguageServerSettings.MyState.class));
        return settings;
    }
}
