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

import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptorFactory;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileNamePatternMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerFileTypeMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerLanguageMapping;
import com.redhat.devtools.lsp4ij.server.definition.ServerMapping;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The Mappings tab of a debug adapter that a plugin brings shows the mappings of its extension points, read only,
 * while it stayed empty (#2564).
 */
public class DebugAdapterServerViewPluginMappingsTest extends BasePlatformTestCase {

    private static final String SERVER_ID = "a-debug-adapter-of-a-plugin";

    public void testTheMappingsOfADebugAdapterOfAPluginAreShown() {
        var view = new DebugAdapterServerView(new PluginDebugAdapter(List.of(
                new ServerLanguageMapping(PlainTextLanguage.INSTANCE, SERVER_ID, "plaintext", (file, project) -> true),
                new ServerFileTypeMapping(PlainTextFileType.INSTANCE, SERVER_ID, null, (file, project) -> true),
                new ServerFileNamePatternMapping(List.of("*.foo", "*.bar"), SERVER_ID, null, (file, project) -> true))),
                null, getProject());
        Disposer.register(getTestRootDisposable(), view);

        view.reset();

        assertEquals(List.of(
                        ServerMappingSettings.createLanguageMappingSettings(PlainTextLanguage.INSTANCE.getID(), "plaintext"),
                        ServerMappingSettings.createFileTypeMappingSettings(PlainTextFileType.INSTANCE.getName(), null),
                        ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo", "*.bar"), null)),
                view.getMappings());
    }

    public void testADebugAdapterOfAPluginWithoutMappingsShowsNone() {
        var view = new DebugAdapterServerView(new PluginDebugAdapter(null), null, getProject());
        Disposer.register(getTestRootDisposable(), view);

        view.reset();

        assertEquals(List.of(), view.getMappings());
    }

    /**
     * A debug adapter that a plugin brings, as an extension point declares it: not user-defined, with its own mappings.
     */
    private static class PluginDebugAdapter extends DebugAdapterServerDefinition {

        private final List<ServerMapping> mappings;

        PluginDebugAdapter(List<ServerMapping> mappings) {
            super(SERVER_ID, "A debug adapter of a plugin");
            this.mappings = mappings;
        }

        @Override
        protected @NotNull DebugAdapterDescriptorFactory createFactory() {
            return new DebugAdapterDescriptorFactory() {
            };
        }

        @Override
        protected List<ServerMapping> getServerMappings() {
            return mappings;
        }
    }
}
