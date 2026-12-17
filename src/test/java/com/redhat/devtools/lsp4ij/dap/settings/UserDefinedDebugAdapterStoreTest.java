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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.LightPlatformTestCase;
import com.intellij.util.xmlb.SkipDefaultsSerializationFilter;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.ItemSettings;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The store of a debug adapter (#2588): the settings of the IDE store every debug adapter until a debug adapter can be
 * shared with a project, and the setters of the store save what the changes in place of the settings, which they
 * replace, saved.
 */
public class UserDefinedDebugAdapterStoreTest extends LightPlatformTestCase {

    private static final String THROUGH_THE_STORE = "dap-store-test-through-the-store";
    private static final String IN_PLACE = "dap-store-test-in-place";
    private static final String RUN_CONFIGURATION = "dap-store-test-run-configuration";
    private static final String COMMAND = "adapter --port ${port}";

    private int changes;
    private final Runnable changeHandler = () -> changes++;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        UserDefinedDebugAdapterServerSettings.getInstance().addChangeHandler(changeHandler);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var settings = UserDefinedDebugAdapterServerSettings.getInstance();
            settings.removeChangeHandler(changeHandler);
            settings.removeSettings(THROUGH_THE_STORE);
            settings.removeSettings(IN_PLACE);
            settings.removeSettings(RUN_CONFIGURATION);
        } finally {
            super.tearDown();
        }
    }

    public void testADebugAdapterOfTheIdeIsStoredInTheSettingsOfTheIde() {
        var settings = register(THROUGH_THE_STORE);
        var definition = new UserDefinedDebugAdapterServerDefinition(THROUGH_THE_STORE, "Adapter", COMMAND, List.of(),
                List.of());

        var store = UserDefinedDebugAdapterStore.of(definition);

        assertSame(UserDefinedDebugAdapterStore.ide(), store);
        assertSame(settings, store.getItemSettings(THROUGH_THE_STORE));
    }

    public void testADebugAdapterOfAPluginIsStoredInTheSettingsOfTheIde() {
        var definition = new DebugAdapterServerDefinition("dap-store-test-plugin", "Plugin") {

            @Override
            protected @NotNull DebugAdapterDescriptorFactory createFactory() {
                throw new UnsupportedOperationException();
            }

            @Override
            protected List<ServerMapping> getServerMappings() {
                return List.of();
            }
        };

        var store = UserDefinedDebugAdapterStore.of(definition);

        assertSame(UserDefinedDebugAdapterStore.ide(), store);
        assertNull(store.getItemSettings(definition.getId()));
    }

    public void testTheSettersSaveWhatTheChangesInPlaceSaved() {
        var transport = UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0);
        var base = DAPTemplateBase.of(template());
        register(THROUGH_THE_STORE);
        var inPlace = register(IN_PLACE);
        // Only the changes which follow
        changes = 0;

        var store = UserDefinedDebugAdapterStore.ide();
        store.setTemplateBase(THROUGH_THE_STORE, base);
        store.setIgnoredTemplateVersion(THROUGH_THE_STORE, "0.31.2");
        assertEquals("a change in place tells no change handler", 0, changes);
        store.setCommandLine(THROUGH_THE_STORE, COMMAND, transport);
        assertEquals("the command of an installer tells the change handlers", 1, changes);

        // As the code which the store replaces changed the settings
        var settings = UserDefinedDebugAdapterServerSettings.getInstance();
        inPlace.setTemplateBase(base);
        inPlace.setIgnoredTemplateVersion("0.31.2");
        inPlace.setCommandLine(COMMAND);
        inPlace.setTransport(transport);
        settings.setSettings(IN_PLACE, inPlace);

        // Saved, and loaded again, as when the IDE starts
        var loaded = new UserDefinedDebugAdapterServerSettings();
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(settings.getState()),
                UserDefinedDebugAdapterServerSettings.MyState.class));
        var loadedThroughTheStore = loaded.getSettings(THROUGH_THE_STORE);
        assertNotNull(loadedThroughTheStore);
        assertEquals(xml(loaded.getSettings(IN_PLACE)), xml(loadedThroughTheStore));
        assertNotNull(loadedThroughTheStore.getTemplateBase());
        assertEquals(base.getTemplateVersion(), loadedThroughTheStore.getTemplateBase().getTemplateVersion());
        assertEquals("0.31.2", loadedThroughTheStore.getIgnoredTemplateVersion());
        assertEquals(COMMAND, loadedThroughTheStore.getCommandLine());
        assertEquals(transport.mode(), loadedThroughTheStore.getTransport().mode());
    }

    public void testADebugAdapterWhichTheStoreDoesNotHaveIsNeitherChangedNorAdded() {
        var store = UserDefinedDebugAdapterStore.ide();

        store.setTemplateBase(THROUGH_THE_STORE, DAPTemplateBase.of(template()));
        store.setIgnoredTemplateVersion(THROUGH_THE_STORE, "0.31.2");
        store.setCommandLine(THROUGH_THE_STORE, COMMAND, UserDefinedTransport.STDIO);

        assertNull(store.getItemSettings(THROUGH_THE_STORE));
        assertEquals(0, changes);
    }

    public void testTheExceptionFiltersAreThoseWhichTheSettingsOfTheIdeKeep() {
        // As an LSP4IJ before 0.31.0 kept those of a run configuration without a debug adapter, under its name (#2603)
        var filters = new FilterItemSettings();
        filters.setExceptionBreakpointsFilterConditions(Map.of("uncaught", "x > 1"));
        UserDefinedDebugAdapterServerSettings.getInstance().setFilterSettings(RUN_CONFIGURATION, filters);

        assertSame(filters, UserDefinedDebugAdapterStore.ide().getFilterSettings(RUN_CONFIGURATION));
        assertNull(UserDefinedDebugAdapterStore.ide().getFilterSettings(IN_PLACE));
    }

    /**
     * Stores the settings of a debug adapter under the given id, with the same values for any id, so that they save
     * the same.
     */
    private static @NotNull ItemSettings register(@NotNull String id) {
        var settings = new ItemSettings();
        settings.setServerId("adapter");
        settings.setTemplateId("adapter");
        settings.setServerName("Adapter");
        settings.setCommandLine("adapter --stdio");
        settings.setTransport(UserDefinedTransport.STDIO);
        UserDefinedDebugAdapterServerSettings.getInstance().setSettings(id, settings);
        return settings;
    }

    private static @NotNull String xml(@NotNull ItemSettings settings) {
        return JDOMUtil.write(XmlSerializer.serialize(settings, new SkipDefaultsSerializationFilter()));
    }

    private static @NotNull DAPTemplate template() {
        var template = new DAPTemplate();
        template.setId("adapter");
        template.setName("Adapter");
        template.setLastChanged("0.31.1");
        template.setLaunchConfigurations(new ArrayList<>(List.of(new LaunchConfiguration("launch.json", "Launch file",
                "{\"request\": \"launch\"}", DebugMode.LAUNCH))));
        return template;
    }
}
