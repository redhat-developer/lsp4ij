/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * The Mappings tab of the settings page of a user-defined language server shows each stored mapping in exactly one
 * table, as the one of a debug adapter does (#2552): a mapping with a file type name and patterns, which a settings file
 * written by hand or by another tool can have, is one row, so that the page is not modified as it opens, and Apply
 * keeps the mappings as they are (#2626).
 */
public class LanguageServerViewMappingsTest extends BasePlatformTestCase {

    private UserDefinedLanguageServerDefinition definition;
    private @Nullable LanguageServerView view;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), null, "Test server", null,
                null, "node server.js --stdio", null, Map.of(), false, null, false, null, null, null, null,
                null, null);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), definition, List.of());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (view != null) {
                Disposer.dispose(view);
            }
            // The light project outlives the test: the settings of the project which Apply left for its removed language
            // server would apply to the next one of the same name (#2587), and take the settings stored for it
            ProjectLanguageServerSettings.getInstance(getProject()).getState().myState.remove(definition.getId());
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAMappingWithAFileTypeNameAndPatternsIsOneRow_andApplyKeepsTheMappings() throws Exception {
        // As a settings file written by hand: a known file type with its patterns, and one which this IDE doesn't know
        var language = ServerMappingSettings.createLanguageMappingSettings(PlainTextLanguage.INSTANCE.getID(), "plaintext");
        var knownWithPatterns = fileType(PlainTextFileType.INSTANCE.getName(), "*.txt");
        var unknownWithPatterns = fileType("Not installed", "*.notinstalled");
        List<ServerMappingSettings> stored = List.of(language, knownWithPatterns, unknownWithPatterns);
        settings().setMappings(stored.stream().map(ServerMappingSettings::copy).toList());
        view = new LanguageServerView(definition, null, false, getProject());

        for (int round = 1; round <= 3; round++) {
            view.reset();

            assertFalse("round " + round + ": the page is not modified as it opens", view.isModified());
            assertEquals("round " + round + ": each mapping is one row, in exactly one table", stored,
                    view.getMappings());
            view.apply();
            assertEquals("round " + round + ": Apply keeps the mappings", stored, settings().getMappings());
        }
    }

    /**
     * Returns a mapping with a file type name and patterns, as a settings file written by hand has it (#2626): LSP4IJ
     * makes none itself, and only reads it.
     */
    private static @NotNull ServerMappingSettings fileType(@NotNull String name, @NotNull String pattern)
            throws Exception {
        var mapping = XmlSerializer.deserialize(JDOMUtil.load("""
                <ServerMappingSettings>
                  <fileType>
                    <FileTypeSettings name="%s">
                      <option name="patterns">
                        <option value="%s" />
                      </option>
                    </FileTypeSettings>
                  </fileType>
                </ServerMappingSettings>""".formatted(name, pattern)), ServerMappingSettings.class);
        assertEquals(name, mapping.getFileType());
        assertEquals(List.of(pattern), mapping.getFileNamePatterns());
        return mapping;
    }

    private @NotNull UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings settings() {
        return Objects.requireNonNull(UserDefinedLanguageServerSettings.getInstance()
                .getUserDefinedLanguageServerSettings(definition.getId()));
    }
}
