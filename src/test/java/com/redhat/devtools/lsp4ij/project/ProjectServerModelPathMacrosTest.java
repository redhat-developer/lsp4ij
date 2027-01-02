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
package com.redhat.devtools.lsp4ij.project;

import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.junit.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;

/**
 * The paths of the project and of the home in the JSON values of a language server and of a debug adapter which Copy
 * to Project and Move to Project write with their macros (#2588), with fixed paths, so that the forms of Windows are
 * tested on every OS: a path of Windows which a user typed in JSON has its backslashes escaped, and a path beside the
 * home, whose name only starts with that of the home, stays as it is.
 */
public class ProjectServerModelPathMacrosTest {

    private static final ProjectServerPathCodec WINDOWS = new ProjectServerPathCodec("C:/Users/me/proj", "C:\\Users\\me", false);
    private static final ProjectServerPathCodec UNIX = new ProjectServerPathCodec("/home/me/proj", "/home/me", true);

    // In the text of the JSON, each backslash of a path of Windows is escaped: C:\\Users\\me
    private static final String WINDOWS_JSON = """
            {
              "program": "C:\\\\Users\\\\me\\\\tools\\\\adapter.exe",
              "cwd": "c:\\\\users\\\\ME\\\\proj\\\\src",
              "home": "C:\\\\Users\\\\me",
              "storage": "C:/Users/me/.lsp4ij/x",
              "beside": "C:\\\\Users\\\\me old\\\\cache"
            }""";
    private static final String WINDOWS_JSON_WITH_MACROS = """
            {
              "program": "$USER_HOME$\\\\tools\\\\adapter.exe",
              "cwd": "$PROJECT_DIR$\\\\src",
              "home": "$USER_HOME$",
              "storage": "$USER_HOME$/.lsp4ij/x",
              "beside": "C:\\\\Users\\\\me old\\\\cache"
            }""";

    private static final String UNIX_JSON = """
            {
              "cache": "/home/me old/cache",
              "beside": "/home/me-old/cache",
              "home": "/home/me",
              "args": "--x=/home/me/a b",
              "command": "\\"/home/me/bin/server\\" -data \\"/home/me/proj/data\\""
            }""";
    private static final String UNIX_JSON_WITH_MACROS = """
            {
              "cache": "/home/me old/cache",
              "beside": "/home/me-old/cache",
              "home": "$USER_HOME$",
              "args": "--x=$USER_HOME$/a b",
              "command": "\\"$USER_HOME$/bin/server\\" -data \\"$PROJECT_DIR$/data\\""
            }""";

    @Test
    public void aJsonEscapedWindowsPathIsAMacroInEachJsonValueOfALanguageServer() {
        var model = languageServer(WINDOWS_JSON).withPathMacros(WINDOWS);

        assertEquals(Collections.nCopies(4, WINDOWS_JSON_WITH_MACROS), jsonValuesOf(model));
        assertEquals("the JSON stays valid, with the macro in place of the home", "$USER_HOME$\\tools\\adapter.exe",
                JsonParser.parseString(model.configuration()).getAsJsonObject().get("program").getAsString());
        assertEquals("the client settings, which LSP4IJ reads as they are, stay", WINDOWS_JSON, model.clientConfiguration());
    }

    @Test
    public void aJsonEscapedWindowsPathIsAMacroInTheInstallerAndTheDebugConfigurationsOfADebugAdapter() {
        var model = debugAdapter(WINDOWS_JSON).withPathMacros(WINDOWS);

        assertEquals(Collections.nCopies(2, WINDOWS_JSON_WITH_MACROS), jsonValuesOf(model));
    }

    @Test
    public void aPathBesideTheHomeStaysInEachJsonValueOfALanguageServer() {
        var model = languageServer(UNIX_JSON).withPathMacros(UNIX);

        assertEquals(Collections.nCopies(4, UNIX_JSON_WITH_MACROS), jsonValuesOf(model));
    }

    @Test
    public void aPathBesideTheHomeStaysInTheInstallerAndTheDebugConfigurationsOfADebugAdapter() {
        var model = debugAdapter(UNIX_JSON).withPathMacros(UNIX);

        assertEquals(Collections.nCopies(2, UNIX_JSON_WITH_MACROS), jsonValuesOf(model));
    }

    @Test
    public void theNameOfAMemberIsAMacroInTheJsonOfALanguageServerButNotInADebugConfiguration() {
        // As the schemas of yaml-language-server, whose names are paths, and the source map of CodeLLDB, whose names
        // are the paths which the debug information has: LSP4IJ expands the macros of the whole configuration of a
        // language server, but only those of the values of a debug configuration
        String json = """
                {"/home/me/schemas/a.json": "/home/me/a.yaml"}""";

        assertEquals("""
                {"$USER_HOME$/schemas/a.json": "$USER_HOME$/a.yaml"}""", languageServer(json).withPathMacros(UNIX).configuration());
        assertEquals("""
                {"/home/me/schemas/a.json": "$USER_HOME$/a.yaml"}""", debugAdapter(json).withPathMacros(UNIX)
                .launchConfigurations().getFirst().getContent());
    }

    private static @NotNull ProjectLanguageServerModel languageServer(@NotNull String json) {
        return new ProjectLanguageServerModel("id", "Server", null, null, "server --stdio", null,
                UserDefinedTransport.STDIO, List.of(), List.of(), List.of(), List.of(), true, json, null, json, json,
                json, json, null, null, null, null);
    }

    private static @NotNull ProjectDebugAdapterModel debugAdapter(@NotNull String json) {
        return new ProjectDebugAdapterModel("id", "Adapter", null, null, "adapter", UserDefinedTransport.STDIO, 0,
                null, List.of(), List.of(), List.of(new LaunchConfiguration("launch", "Launch", json, DebugMode.LAUNCH)),
                null, null, false, json, null, null);
    }

    private static @NotNull List<String> jsonValuesOf(@NotNull ProjectLanguageServerModel model) {
        return List.of(model.configuration(), model.initializationOptions(), model.experimental(),
                model.installerConfiguration());
    }

    private static @NotNull List<String> jsonValuesOf(@NotNull ProjectDebugAdapterModel model) {
        return List.of(model.installerConfiguration(), model.launchConfigurations().getFirst().getContent());
    }
}
