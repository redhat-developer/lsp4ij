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
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bundled installers which install their server into the user's environment outside LSP4IJ, with
 * {@code go install}, {@code gem install} or {@code pip install}, say {@code "scope": "global"}, so that LSP4IJ asks the
 * user before it installs the server by itself; no other bundled installer says it, as they install their server into
 * {@code ~/.lsp4ij} (#1958).
 */
public class BundledInstallerScopeTest {

    /**
     * The bundled installers which install their server into the user's environment: the Go bin directory, the Ruby
     * installation, and the first Python on the PATH.
     */
    private static final Set<String> GLOBAL_INSTALLERS = Set.of(
            "lsp/gopls/installer.json",
            "lsp/jq-lsp/installer.json",
            "lsp/ruby-lsp/installer.json",
            "dap/go-delve/installer.json",
            "dap/ruby-rdbg/installer.json",
            "dap/python-debugpy/installer.json");

    /**
     * A command which installs into the user's environment outside LSP4IJ, wherever it runs: a global install of a
     * package manager.
     */
    private static final Pattern GLOBAL_INSTALL = Pattern.compile(
            "\\b(go install|gem install|pip3? install|pipx install|uv tool install|cargo install|brew install)\\b"
                    + "|\\bnpm(\\.cmd)? (install|i|add)\\b.*\\s(-g|--global)\\b"
                    + "|\\bdotnet tool install\\b.*\\s(-g|--global)\\b");

    @Test
    void theInstallersWhichInstallIntoTheUsersEnvironmentAndOnlyThemHaveTheGlobalScope()
            throws IOException, URISyntaxException {
        var installers = new TreeMap<String, JsonObject>();
        BundledTemplateCommandsTest.bundledFiles().forEach((file, json) -> {
            if (file.endsWith("/installer.json")) {
                installers.put(file, json);
            }
        });
        assertTrue(installers.size() > 30, "the installers of the bundled templates: " + installers.keySet());

        var global = new TreeSet<String>();
        var installingGlobally = new TreeSet<String>();
        List<String> commands = new ArrayList<>();
        installers.forEach((file, json) -> {
            if (json.has("scope") && "global".equals(json.get("scope").getAsString())) {
                global.add(file);
            }
            List<String> runCommands = new ArrayList<>();
            collectExecCommands(json.get("run"), runCommands);
            if (runCommands.stream().anyMatch(command -> GLOBAL_INSTALL.matcher(command).find())) {
                installingGlobally.add(file);
                commands.add(file + ": " + runCommands);
            }
        });

        assertEquals(new TreeSet<>(GLOBAL_INSTALLERS), installingGlobally,
                "the installers whose run installs into the user's environment: " + commands);
        assertEquals(new TreeSet<>(GLOBAL_INSTALLERS), global,
                "the installers with \"scope\": \"global\"");
    }

    /**
     * Collects the commands of the {@code exec} tasks of the given task and of the tasks after it, for every OS, each
     * as one string.
     */
    private static void collectExecCommands(@Nullable JsonElement element, @NotNull List<String> commands) {
        if (element == null) {
            return;
        }
        if (element.isJsonArray()) {
            element.getAsJsonArray().forEach(item -> collectExecCommands(item, commands));
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        element.getAsJsonObject().entrySet().forEach(entry -> {
            if ("exec".equals(entry.getKey()) && entry.getValue().isJsonObject()) {
                collectCommands(entry.getValue().getAsJsonObject().get("command"), commands);
            }
            collectExecCommands(entry.getValue(), commands);
        });
    }

    /**
     * Collects the given command of an {@code exec}, a string or an array of its arguments, or such a command by OS.
     */
    private static void collectCommands(@Nullable JsonElement command, @NotNull List<String> commands) {
        if (command == null) {
            return;
        }
        if (command.isJsonPrimitive()) {
            commands.add(command.getAsString());
        } else if (command.isJsonArray()) {
            commands.add(String.join(" ", StreamSupport.stream(command.getAsJsonArray().spliterator(), false)
                    .map(JsonElement::getAsString)
                    .toList()));
        } else if (command.isJsonObject()) {
            command.getAsJsonObject().entrySet().forEach(byOs -> collectCommands(byOs.getValue(), commands));
        }
    }
}
