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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplate;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateDeserializer;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateDeserializer;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that the link of each bundled template to a page of this repository, as the New Language Server and the New
 * Debug Adapter Server dialogs show it, names an existing file: the link that LSP4IJ builds from the id of a template
 * without a {@code url}, and the {@code url} of the others.
 */
public class BundledTemplateDocsLinkTest {

    private static final Path TEMPLATES = Path.of("src/main/resources/templates");

    /**
     * A link to a file of the main branch of this repository, without its anchor.
     */
    private static final Pattern REPOSITORY_FILE =
            Pattern.compile("https://github\\.com/redhat-developer/lsp4ij/(?:tree|blob)/main/([^#?]+).*");

    @Test
    public void theLinkOfALanguageServerTemplateNamesAnExistingPage() throws IOException {
        assertLinksNameExistingPages("lsp", LanguageServerTemplate.class);
    }

    @Test
    public void theLinkOfADebugAdapterTemplateNamesAnExistingPage() throws IOException {
        assertLinksNameExistingPages("dap", DAPTemplate.class);
    }

    private static void assertLinksNameExistingPages(@NotNull String kind,
                                                     @NotNull Class<? extends ServerTemplate> type) throws IOException {
        Gson gson = new GsonBuilder()
                .registerTypeAdapter(LanguageServerTemplate.class, new LanguageServerTemplateDeserializer())
                .registerTypeAdapter(DAPTemplate.class, new DAPTemplateDeserializer())
                .create();
        int links = 0;
        List<String> problems = new ArrayList<>();
        for (Path file : templateFiles(kind)) {
            String url = gson.fromJson(Files.readString(file), type).getUrl();
            // "url": null gives no link, and a link to another site isn't checked
            var page = REPOSITORY_FILE.matcher(url != null ? url : "");
            if (page.matches()) {
                links++;
                if (!Files.isRegularFile(Path.of(page.group(1)))) {
                    problems.add(file.getParent().getFileName() + ": " + url);
                }
            }
        }
        assertTrue(links > 10, "the links of the " + kind + " templates to this repository: " + links);
        assertEquals(List.of(), problems,
                "name the page after the id of the template, or set the url of its template.json to the page");
    }

    private static @NotNull List<Path> templateFiles(@NotNull String kind) throws IOException {
        try (Stream<Path> folders = Files.list(TEMPLATES.resolve(kind))) {
            return folders.map(folder -> folder.resolve("template.json"))
                    .filter(Files::isRegularFile)
                    .sorted()
                    .toList();
        }
    }
}
