/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.inlayhint;

import com.intellij.codeInsight.hints.settings.InlayProviderSettingsModel;
import com.intellij.codeInsight.hints.settings.InlaySettingsProvider;
import com.intellij.lang.Language;
import com.intellij.lang.xml.XMLLanguage;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LSPIJEditorUtils;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.features.color.LSPColorProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The entries of the language servers in Settings | Editor | Inlay Hints (#1132).
 */
public class InlayHintsSettingsEntriesTest extends BasePlatformTestCase {

    private static final String HINTS = "Language Server Hints (LSP4IJ)";
    private static final String COLORS = "Language Server Colors (LSP4IJ)";

    public void testTheEntriesOfPlainTextSayWhichFilesTheyAreFor() {
        String files = "for plain text files and for files whose type has no language of its own in the IDE.";
        assertEntry(PlainTextLanguage.INSTANCE, HINTS, "Inlay hints from the language servers that are connected through LSP4IJ, " + files);
        assertEntry(PlainTextLanguage.INSTANCE, COLORS, "Color previews from the language servers that are connected through LSP4IJ, " + files);
    }

    public void testTheEntriesOfTextMateSayWhichFilesTheyAreFor() {
        Language textMate = LSPIJEditorUtils.getTextMateLanguage();
        assertNotNull("The TextMate plugin is needed for this test", textMate);
        String files = "for all files that are highlighted by a TextMate bundle.";
        assertEntry(textMate, HINTS, "Inlay hints from the language servers that are connected through LSP4IJ, " + files);
        assertEntry(textMate, COLORS, "Color previews from the language servers that are connected through LSP4IJ, " + files);
    }

    public void testTheEntriesOfALanguageWithAServerAreForItsFiles() {
        var server = new MockLanguageServerDefinition("inlay-hints-settings-xml", false);
        LanguageServersRegistry.getInstance().addServerDefinition(getProject(), server,
                List.of(ServerMappingSettings.createLanguageMappingSettings(XMLLanguage.INSTANCE.getID(), null)));
        try {
            String files = "for files of this language.";
            assertEntry(XMLLanguage.INSTANCE, HINTS, "Inlay hints from the language servers that are connected through LSP4IJ, " + files);
            assertEntry(XMLLanguage.INSTANCE, COLORS, "Color previews from the language servers that are connected through LSP4IJ, " + files);
        } finally {
            LanguageServersRegistry.getInstance().removeServerDefinition(getProject(), server);
        }
    }

    public void testAColorProviderWithoutALanguageHasNoDescription() {
        assertNull(new LSPColorProvider().getDescription());
    }

    private void assertEntry(@NotNull Language language, @NotNull String name, @NotNull String description) {
        // The models which IntelliJ shows in the settings page
        List<InlayProviderSettingsModel> entries = InlaySettingsProvider.EP.INSTANCE.getExtensions().stream()
                .filter(provider -> provider.getSupportedLanguages(getProject()).contains(language))
                .flatMap(provider -> provider.createModels(getProject(), language).stream())
                .filter(model -> name.equals(model.getName()))
                .toList();
        assertEquals("Entries named " + name + " of " + language.getID(), 1, entries.size());
        var entry = entries.get(0);
        // IntelliJ stores the checkbox under these ids: with another one, a checkbox which was turned off is on again
        assertEquals(HINTS.equals(name) ? "LSPInlayHintsProvider." + language.getID() : "LSP.hints", entry.getId());
        assertEquals(language, entry.getLanguage());
        assertEquals(description, entry.getDescription());
        assertNull(entry.getPreviewText());
        assertNull(entry.getCasePreview(null));
    }
}
