/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.launching;

import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.server.definition.extension.ExtensionLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.extension.ServerExtensionPointBean;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import org.jetbrains.annotations.NotNull;

import java.util.Map;

/**
 * The store of a language server (#2588): the settings of the IDE store every language server until a language server
 * can be shared with a project, and the setters of the store save what the changes in place of the settings, which
 * they replace, saved.
 */
public class UserDefinedLanguageServerStoreTest extends LightPlatformTestCase {

    private static final String THROUGH_THE_STORE = "store-test-through-the-store";
    private static final String IN_PLACE = "store-test-in-place";
    private static final String COMMAND = "server --port ${port}";
    private static final Map<String, String> INPUT_VALUES =
            Map.of("installpath", "$USER_HOME$/.lsp4ij/lsp/server/server.jar");

    private int changes;
    private final Runnable changeHandler = () -> changes++;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        UserDefinedLanguageServerSettings.getInstance().addChangeHandler(changeHandler);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var settings = UserDefinedLanguageServerSettings.getInstance();
            settings.removeChangeHandler(changeHandler);
            settings.removeServerDefinition(THROUGH_THE_STORE);
            settings.removeServerDefinition(IN_PLACE);
        } finally {
            super.tearDown();
        }
    }

    public void testALanguageServerOfTheIdeIsStoredInTheSettingsOfTheIde() {
        var settings = register(THROUGH_THE_STORE);
        var definition = new UserDefinedLanguageServerDefinition(THROUGH_THE_STORE, "Server", null, "server --stdio",
                Map.of(), true, null, null);

        var store = UserDefinedLanguageServerStore.of(definition);

        assertSame(UserDefinedLanguageServerStore.ide(), store);
        assertSame(settings, store.getItemSettings(THROUGH_THE_STORE));
        assertSame(GlobalLanguageServerSettings.getInstance(), store.getConfigurations());
    }

    public void testTheConfigurationOfALanguageServerOfAPluginIsStoredInTheSettingsOfTheIde() {
        var extension = new ServerExtensionPointBean();
        extension.id = "store-test-plugin";
        extension.name = "Store test plugin";

        var store = UserDefinedLanguageServerStore.of(new ExtensionLanguageServerDefinition(extension));

        assertSame(UserDefinedLanguageServerStore.ide(), store);
        assertSame(GlobalLanguageServerSettings.getInstance(), store.getConfigurations());
        assertNull(store.getItemSettings(extension.id));
    }

    public void testTheSettersSaveWhatTheChangesInPlaceSaved() {
        var transport = UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0);
        var base = LanguageServerTemplateBase.of(template());
        register(THROUGH_THE_STORE);
        var inPlace = register(IN_PLACE);
        // Only the changes which follow
        changes = 0;

        var store = UserDefinedLanguageServerStore.ide();
        store.setTemplateBase(THROUGH_THE_STORE, base);
        store.setIgnoredTemplateVersion(THROUGH_THE_STORE, "0.31.2");
        store.localValues().setInstallAlreadyDone(THROUGH_THE_STORE, true);
        assertEquals("a change in place tells no change handler", 0, changes);
        store.setCommandLine(THROUGH_THE_STORE, COMMAND, transport);
        store.localValues().setInputValues(THROUGH_THE_STORE, INPUT_VALUES);
        assertEquals("the command and the inputs of an installer tell the change handlers", 2, changes);

        // As the code which the store replaces changed the settings
        var settings = UserDefinedLanguageServerSettings.getInstance();
        inPlace.setTemplateBase(base);
        inPlace.setIgnoredTemplateVersion("0.31.2");
        inPlace.setInstallAlreadyDone(true);
        inPlace.setCommandLine(COMMAND);
        inPlace.setTransport(transport);
        settings.setUserDefinedLanguageServerSettings(IN_PLACE, inPlace);
        inPlace.setInputValues(INPUT_VALUES);
        settings.setUserDefinedLanguageServerSettings(IN_PLACE, inPlace);

        // Saved, and loaded again, as when the IDE starts
        var loaded = new UserDefinedLanguageServerSettings();
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(settings.getState()),
                UserDefinedLanguageServerSettings.MyState.class));
        var loadedThroughTheStore = loaded.getUserDefinedLanguageServerSettings(THROUGH_THE_STORE);
        assertEquals(xml(loaded.getUserDefinedLanguageServerSettings(IN_PLACE)), xml(loadedThroughTheStore));
        assertNotNull(loadedThroughTheStore.getTemplateBase());
        assertEquals(base.getTemplateVersion(), loadedThroughTheStore.getTemplateBase().getTemplateVersion());
        assertEquals(base.getConfiguration(), loadedThroughTheStore.getTemplateBase().getConfiguration());
        assertEquals("0.31.2", loadedThroughTheStore.getIgnoredTemplateVersion());
        assertTrue(loadedThroughTheStore.isInstallAlreadyDone());
        assertEquals(COMMAND, loadedThroughTheStore.getCommandLine());
        assertEquals(transport, loadedThroughTheStore.getTransport());
        assertEquals(INPUT_VALUES, loadedThroughTheStore.getInputValues());
    }

    public void testALanguageServerWhichTheStoreDoesNotHaveIsNeitherChangedNorAdded() {
        var store = UserDefinedLanguageServerStore.ide();

        store.setTemplateBase(THROUGH_THE_STORE, LanguageServerTemplateBase.of(template()));
        store.setIgnoredTemplateVersion(THROUGH_THE_STORE, "0.31.2");
        store.setCommandLine(THROUGH_THE_STORE, COMMAND, UserDefinedTransport.STDIO);
        store.localValues().setInputValues(THROUGH_THE_STORE, INPUT_VALUES);
        store.localValues().setInstallAlreadyDone(THROUGH_THE_STORE, true);

        assertNull(store.getItemSettings(THROUGH_THE_STORE));
        assertEquals(Map.of(), store.localValues().getInputValues(THROUGH_THE_STORE));
        assertFalse(store.localValues().isInstallAlreadyDone(THROUGH_THE_STORE));
        assertEquals(0, changes);
    }

    /**
     * Stores the settings of a language server under the given id, with the same values for any id, so that they
     * save the same.
     */
    private static @NotNull UserDefinedLanguageServerItemSettings register(@NotNull String id) {
        var settings = new UserDefinedLanguageServerItemSettings();
        settings.setServerId("server");
        settings.setTemplateId("server");
        settings.setServerName("Server");
        settings.setCommandLine("server --stdio");
        UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(id, settings);
        return settings;
    }

    private static @NotNull String xml(@NotNull UserDefinedLanguageServerItemSettings settings) {
        return JDOMUtil.write(XmlSerializer.serialize(settings, new SkipDefaultsSerializationFilter()));
    }

    private static @NotNull LanguageServerTemplate template() {
        var template = new LanguageServerTemplate();
        template.setId("server");
        template.setName("Server");
        template.setConfiguration("{\n  \"server.lint\": true\n}");
        template.setInstallerConfiguration("{\"id\": \"server\", \"run\": {\"exec\": {\"command\": \"npm i\"}}}");
        return template;
    }
}
