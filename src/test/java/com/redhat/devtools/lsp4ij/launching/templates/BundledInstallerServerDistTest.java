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
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each bundled installer has the id of the folder of its template, and installs its server into the folder of that id,
 * {@code ${serverDist}}, which LSP4IJ gives it: no bundled installer names a folder of {@code ~/.lsp4ij} that a copy of
 * it would keep by mistake, but the CSS and ESLint language servers, which share the npm package of
 * {@code ~/.lsp4ij/lsp/vscode-langservers-extracted}, and the {@code templateCommand} of a {@code replaceTemplateCommand},
 * which is the command of its template as it is (#2699).
 */
public class BundledInstallerServerDistTest {

    /**
     * The version of LSP4IJ which gives an installer its default {@code ${serverDist}}: an earlier one leaves it as it is.
     */
    private static final String SERVER_DIST_SINCE = "0.31.1";

    /**
     * The bundled installers which install into a folder of {@code ~/.lsp4ij} other than the one of their id.
     */
    private static final Set<String> SHARED_FOLDERS = Set.of(
            "lsp/vscode-css-language-server/installer.json",
            "lsp/vscode-eslint-language-server/installer.json");

    @Test
    void eachBundledInstallerHasTheIdOfTheFolderOfItsTemplateAndInstallsIntoIt() throws IOException, URISyntaxException {
        var installers = new TreeMap<String, JsonObject>();
        BundledTemplateCommandsTest.bundledFiles().forEach((file, json) -> {
            if (file.endsWith("/installer.json")) {
                installers.put(file, json);
            }
        });
        assertTrue(installers.size() > 40, "the installers of the bundled templates: " + installers.keySet());

        List<String> problems = new ArrayList<>();
        installers.forEach((file, json) -> {
            // As lsp/clangd/installer.json
            String[] segments = file.split("/");
            String folder = segments[1];
            String id = json.has("id") ? json.get("id").getAsString() : null;
            if (!folder.equals(id)) {
                problems.add(file + ": the id is " + id);
            }
            String serverDist = BundledTemplateCommandsTest.installerProperties(file, json).get("serverDist");
            String expected = "$USER_HOME$/.lsp4ij/" + segments[0] + "/" + folder;
            if (!expected.equals(serverDist)) {
                problems.add(file + ": ${serverDist} is " + serverDist + ", not " + expected);
            }
            var properties = json.getAsJsonObject("properties");
            if (!SHARED_FOLDERS.contains(file)) {
                namesOfLsp4ijFolders(json).forEach(value ->
                        problems.add(file + ": names a folder of ~/.lsp4ij, use ${serverDist}: " + value));
            }
            // The installer which a language server keeps from its template, which an earlier LSP4IJ reads when the
            // IDE goes back to it, refuses to run there rather than install into a folder named ${serverDist}
            boolean declared = properties != null && properties.has("serverDist");
            if (json.toString().contains("${serverDist}") && !declared
                    && !(json.has("minLsp4ijVersion") && SERVER_DIST_SINCE.equals(json.get("minLsp4ijVersion").getAsString()))) {
                problems.add(file + ": takes the default ${serverDist} without \"minLsp4ijVersion\": \"" + SERVER_DIST_SINCE
                        + "\"");
            }
        });
        assertEquals(List.of(), problems);
    }

    /**
     * Returns the strings of the given JSON which name a folder of {@code ~/.lsp4ij}, but the {@code templateCommand}
     * of a {@code replaceTemplateCommand}, which is the command of the template as it is.
     */
    private static @NotNull List<String> namesOfLsp4ijFolders(@NotNull JsonElement json) {
        List<String> names = new ArrayList<>();
        if (json.isJsonObject()) {
            json.getAsJsonObject().entrySet().stream()
                    .filter(entry -> !"templateCommand".equals(entry.getKey()))
                    .forEach(entry -> names.addAll(namesOfLsp4ijFolders(entry.getValue())));
        } else if (json.isJsonArray()) {
            json.getAsJsonArray().forEach(element -> names.addAll(namesOfLsp4ijFolders(element)));
        } else if (json.isJsonPrimitive() && json.getAsString().contains(".lsp4ij")) {
            names.add(json.getAsString());
        }
        return names;
    }
}
