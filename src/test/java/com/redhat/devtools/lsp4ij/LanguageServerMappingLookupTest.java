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

import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A file's language servers are those mapped to its language, to its file type, and to its name: the lookup of the
 * mappings of its language and of its file type.
 */
public class LanguageServerMappingLookupTest extends LSPCodeInsightFixtureTestCase {

    public LanguageServerMappingLookupTest() {
        super("*.foo");
    }

    public void testAServerMappedToTheLanguageOfAFileIsFound() throws Exception {
        var mapped = register("mapped-to-the-language",
                ServerMappingSettings.createLanguageMappingSettings(PlainTextLanguage.INSTANCE.getID(), null));
        try {
            assertEquals(List.of(mapped.getId()), serversOfAPlainTextFile());
        } finally {
            unregister(mapped);
        }
    }

    public void testAServerMappedToTheFileTypeOfAFileIsFound() throws Exception {
        var mapped = register("mapped-to-the-file-type",
                ServerMappingSettings.createFileTypeMappingSettings(PlainTextFileType.INSTANCE.getName(), null));
        try {
            assertEquals(List.of(mapped.getId()), serversOfAPlainTextFile());
        } finally {
            unregister(mapped);
        }
    }

    public void testAServerMappedToTheLanguageAndTheFileTypeOfAFileIsFoundOnce() throws Exception {
        var mapped = register("mapped-to-both",
                ServerMappingSettings.createLanguageMappingSettings(PlainTextLanguage.INSTANCE.getID(), null),
                ServerMappingSettings.createFileTypeMappingSettings(PlainTextFileType.INSTANCE.getName(), null));
        try {
            assertEquals(List.of(mapped.getId()), serversOfAPlainTextFile());
        } finally {
            unregister(mapped);
        }
    }

    private MockLanguageServerDefinition register(@NotNull String serverId, ServerMappingSettings... mappings) {
        var definition = new MockLanguageServerDefinition(serverId, false);
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), definition, List.of(mappings));
        return definition;
    }

    private void unregister(@NotNull MockLanguageServerDefinition definition) {
        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
    }

    /**
     * Returns the ids of the language servers of a plain text file, which the test's own *.foo server isn't mapped to.
     * The bound only ends a hang.
     */
    private List<String> serversOfAPlainTextFile() throws Exception {
        var file = myFixture.configureByText("notes.txt", "notes");
        assertEquals(PlainTextFileType.INSTANCE, file.getFileType());
        return LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null).get(1, TimeUnit.HOURS).stream()
                .map(server -> server.getServerWrapper().getServerDefinition().getId())
                .toList();
    }
}
