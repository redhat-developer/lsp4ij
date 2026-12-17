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

import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The settings of a user-defined language server store its base, the values of the template which it was created from
 * and the version of the template (#2604), and the language server made from them, as when the IDE starts, has it.
 */
public class LanguageServerTemplateBaseSettingsTest extends LightPlatformTestCase {

    public void testTheBaseIsStoredAndLoadedAgain() {
        var base = LanguageServerTemplateBase.of(template());
        var settings = settings();
        settings.setTemplateBase(base);

        // As the settings of the IDE write it, and read it when the IDE starts
        var element = XmlSerializer.serialize(settings, new SkipDefaultsSerializationFilter());
        String xml = JDOMUtil.write(element);
        assertTrue(xml, xml.contains("templateBase"));
        var loaded = XmlSerializer.deserialize(element, UserDefinedLanguageServerItemSettings.class);

        assertSameBase(base, loaded.getTemplateBase());
        var definition = LanguageServersRegistry.createUserDefinedServerDefinition("server", loaded, null);
        assertSameBase(base, definition.getTemplateBase());
    }

    public void testTheBaseIsStoredWithTheSettingsOfAllLanguageServers() {
        var base = LanguageServerTemplateBase.of(template());
        var settings = settings();
        settings.setTemplateBase(base);
        var stored = new UserDefinedLanguageServerSettings();
        stored.setUserDefinedLanguageServerSettings("server", settings);

        var loaded = new UserDefinedLanguageServerSettings();
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(stored.getState()),
                UserDefinedLanguageServerSettings.MyState.class));

        assertSameBase(base, loaded.getUserDefinedLanguageServerSettings("server").getTemplateBase());
    }

    public void testTheIgnoredVersionOfTheTemplateIsStoredAndLoadedAgain() {
        // As Ignore this version of the notification of an update from the template stores it (#2589)
        var settings = settings();
        settings.setIgnoredTemplateVersion("0.31.2");

        var element = XmlSerializer.serialize(settings, new SkipDefaultsSerializationFilter());
        var loaded = XmlSerializer.deserialize(element, UserDefinedLanguageServerItemSettings.class);

        assertEquals("0.31.2", loaded.getIgnoredTemplateVersion());
        assertEquals("0.31.2", LanguageServersRegistry.createUserDefinedServerDefinition("server", loaded, null)
                .getIgnoredTemplateVersion());
    }

    public void testSettingsWithoutABaseStoreNone() {
        // As those of a language server created without a template, or by an LSP4IJ before 0.31.0
        var element = XmlSerializer.serialize(settings(), new SkipDefaultsSerializationFilter());

        assertFalse(JDOMUtil.write(element), JDOMUtil.write(element).contains("templateBase"));
        var loaded = XmlSerializer.deserialize(element, UserDefinedLanguageServerItemSettings.class);
        assertNull(loaded.getTemplateBase());
        assertNull(LanguageServersRegistry.createUserDefinedServerDefinition("server", loaded, null).getTemplateBase());
    }

    /**
     * Asserts that the given base has the values and the version of the expected one.
     */
    static void assertSameBase(@NotNull LanguageServerTemplateBase expected, LanguageServerTemplateBase actual) {
        assertNotNull(actual);
        assertEquals(expected.getTemplateVersion(), actual.getTemplateVersion());
        assertEquals(expected.getClientConfiguration(), actual.getClientConfiguration());
        assertEquals(expected.getConfiguration(), actual.getConfiguration());
        assertEquals(expected.getConfigurationSchema(), actual.getConfigurationSchema());
        assertEquals(expected.getInitializationOptions(), actual.getInitializationOptions());
        assertEquals(expected.getInstallerConfiguration(), actual.getInstallerConfiguration());
        assertEquals(expected.getMappings(), actual.getMappings());
    }

    private static @NotNull LanguageServerTemplate template() {
        var template = new LanguageServerTemplate();
        template.setId("server");
        template.setName("Server");
        // Several lines and quotes, as the files of a template have
        template.setClientConfiguration("{\n  \"format\": {\n    \"enabled\": true\n  }\n}\n");
        template.setConfiguration("{\n  \"server.lint\": \"<all>\"\n}");
        template.setConfigurationSchema("{\"type\": \"object\"}");
        template.setInitializationOptions("{}");
        template.setInstallerConfiguration("{\"id\": \"server\", \"run\": {\"exec\": {\"command\": \"npm i\"}}}");
        template.addLanguageMapping(ServerMappingSettings.createLanguageMappingSettings("TEXT", "text"));
        template.addFileTypeMapping(ServerMappingSettings.createFileNamePatternsMappingSettings(
                List.of("*.srv", "server.json"), "server"));
        return template;
    }

    private static @NotNull UserDefinedLanguageServerItemSettings settings() {
        var settings = new UserDefinedLanguageServerItemSettings();
        settings.setServerId("server");
        settings.setTemplateId("server");
        settings.setServerName("Server");
        settings.setCommandLine("server --stdio");
        return settings;
    }
}
