/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The installer of the TypeScript Language Server template installs TypeScript 6: TypeScript 7, which npm installs by
 * default, has no tsserver, which typescript-language-server needs, so the language server fails to start.
 */
public class TypeScriptLanguageServerTemplateTest {

    private static final String INSTALLER = "/templates/lsp/typescript-language-server/installer.json";

    @Test
    void theInstallerInstallsTypeScript6OnEveryOs() throws IOException {
        var stream = getClass().getResourceAsStream(INSTALLER);
        assertNotNull(stream, INSTALLER);
        JsonObject command;
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            command = JsonParser.parseReader(reader).getAsJsonObject()
                    .getAsJsonObject("run").getAsJsonObject("exec")
                    // After npm init
                    .getAsJsonObject("onSuccess").getAsJsonObject("exec").getAsJsonObject("command");
        }
        for (var os : command.keySet()) {
            var line = command.get(os).getAsString();
            assertTrue(line.matches(".*\\binstall\\b.* typescript@6( .*)?"), os + ": " + line);
        }
    }
}
