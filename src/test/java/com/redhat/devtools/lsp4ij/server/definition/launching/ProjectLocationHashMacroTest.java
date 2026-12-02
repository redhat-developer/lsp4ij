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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * The macro {@code $ProjectLocationHash$}, in the command of a language server, is the name of the project with a hash
 * of its location, so that the JDT Language Server keeps the data of each project in a folder of its own, outside the
 * project (#1960).
 */
public class ProjectLocationHashMacroTest extends BasePlatformTestCase {

    public void testTheMacroIsTheLocationHashOfTheProject() {
        String locationHash = getProject().getLocationHash();

        assertEquals("data/" + locationHash, CommandUtils.resolveCommandLine("data/$ProjectLocationHash$", getProject()));
    }

    public void testTheJdtLanguageServerKeepsItsDataInAFolderOfTheProjectOutsideIt() throws IOException {
        // From the plugin's resources: the template manager leaves out a development template, as this one, outside a
        // development IDE
        JsonObject template;
        try (var json = LanguageServerTemplateManager.class.getResourceAsStream("/templates/lsp/jdt-ls/template.json")) {
            assertNotNull("The JDT Language Server template is bundled", json);
            template = JsonParser.parseString(new String(json.readAllBytes(), StandardCharsets.UTF_8)).getAsJsonObject();
        }
        for (String os : List.of("windows", "default")) {
            String command = CommandUtils.resolveCommandLine(
                    template.getAsJsonObject("programArgs").get(os).getAsString(), getProject());

            String data = command.substring(command.indexOf("-data ") + "-data ".length()).replace('\\', '/');
            assertTrue("The data folder of the project, in ~/.lsp4ij (" + os + "): " + data,
                    data.endsWith("/.lsp4ij/lsp/jdt-ls/data/" + getProject().getLocationHash() + "\""));
            assertFalse("The data folder is outside the project (" + os + "): " + data,
                    data.contains(getProject().getBasePath()));
        }
    }
}
