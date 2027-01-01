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
package com.redhat.devtools.lsp4ij.installation.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.CheckRuntimeTask;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.TextMateBundleTask;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The bundled templates whose server needs a runtime which a version manager such as mise or asdf can set per
 * directory check, before each start of the server, that it runs where the server starts (#2502), with a
 * {@code checkRuntime} which names the tool for mise and for asdf (#2501), and whose commands have only the properties
 * that a start gives them. jdt-ls and Metals, whose launchers choose their Java with {@code JAVA_HOME}, don't check
 * Java.
 */
public class BundledInstallerStartChecksTest extends BasePlatformTestCase {

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^}]*)}");
    // The properties which a start gives the commands of its tasks
    private static final Set<String> SERVER_PROPERTIES = Set.of(InstallerContext.SERVER_COMMAND_PROPERTY,
            InstallerContext.SERVER_COMMAND_PROGRAM_PROPERTY, InstallerContext.SERVER_WORKING_DIR_PROPERTY);
    private static final String RUNTIME_PROGRAM_PROPERTY = "runtime.program";

    /**
     * The templates whose installer checks a runtime before each start, and that runtime.
     */
    private static final Map<String, String> RUNTIMES = Map.ofEntries(
            Map.entry("vscode-js-debug", "Node.js"),
            Map.entry("vscode-css-language-server", "Node.js"),
            Map.entry("vscode-eslint-language-server", "Node.js"),
            Map.entry("angular-language-server", "Node.js"),
            Map.entry("astro-ls", "Node.js"),
            Map.entry("biome", "Node.js"),
            Map.entry("candor-lsp", "Node.js"),
            Map.entry("eo-lsp-server", "Node.js"),
            Map.entry("stylelint-lsp", "Node.js"),
            Map.entry("svelte-language-server", "Node.js"),
            Map.entry("tailwindcss-language-server", "Node.js"),
            Map.entry("typescript-language-server", "Node.js"),
            Map.entry("vue-js-language-server", "Node.js"),
            Map.entry("camel-lsp-server", "Java"),
            Map.entry("lemminx", "Java"),
            Map.entry("sdl-lsp", "Java"),
            Map.entry("xtc-lsp", "Java"),
            Map.entry("jdt-ls", "Python"),
            Map.entry("omnisharp-roslyn", ".NET"),
            Map.entry("erlang-ls", "Erlang/OTP"),
            Map.entry("expert", "Elixir"),
            Map.entry("dart-lsp", "Dart"),
            Map.entry("gopls", "Go"),
            Map.entry("r-languageserver", "R"),
            Map.entry("ruby-lsp", "Ruby"),
            Map.entry("sourcekit-lsp", "Swift"),
            Map.entry("go-delve", "Go"),
            Map.entry("python-debugpy", "Python"),
            Map.entry("ruby-rdbg", "Ruby"));

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, outside the roots that a test may
        // read
        String templates = PathManager.getResourceRoot(DAPTemplateManager.class, "/templates");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
    }

    public void testEachTemplateWhichNeedsARuntimeChecksItBeforeEachStart() throws IOException {
        // From the folders of the templates, with those which only show in the dev mode, as jdt-ls and lemminx
        Map<String, String> installers = new TreeMap<>();
        // What each installer installs, which gives it its default ${serverDist} (#2699)
        Map<String, ServerInstallerDescriptor.ServerKind> kinds = new TreeMap<>();
        for (var kind : ServerInstallerDescriptor.ServerKind.values()) {
            VirtualFile root = (kind == ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER
                    ? LanguageServerTemplateManager.getInstance().getTemplateRoot()
                    : DAPTemplateManager.getInstance().getTemplateRoot());
            assertNotNull(root);
            for (VirtualFile folder : root.getChildren()) {
                VirtualFile installer = folder.findChild("installer.json");
                if (installer != null) {
                    installers.put(folder.getName(), VfsUtilCore.loadText(installer));
                    kinds.put(folder.getName(), kind);
                }
            }
        }

        Map<String, String> checked = new TreeMap<>();
        installers.forEach((id, json) -> {
            JsonObject start = JsonParser.parseString(json).getAsJsonObject().getAsJsonObject("start");
            // A start can also only install the colors of the files (#3050)
            if (start != null && !start.keySet().equals(Set.of("textMateBundle"))) {
                checked.put(id, assertChecksARuntime(id, json, kinds.get(id), start));
            }
        });
        assertEquals(new TreeMap<>(RUNTIMES), checked);
    }

    /**
     * The installers of the languages which IntelliJ has no colors for install their grammars, for files of their
     * template (#3050).
     */
    public void testTheGrammarsWhichTheStartsInstallAreForTheFilesOfTheirTemplate() throws IOException {
        Map<String, String> bundles = new TreeMap<>();
        VirtualFile root = LanguageServerTemplateManager.getInstance().getTemplateRoot();
        assertNotNull(root);
        for (VirtualFile folder : root.getChildren()) {
            VirtualFile file = folder.findChild("installer.json");
            InstallerTask task = file == null ? null : ServerInstallerManager.getInstance()
                    .loadInstaller(VfsUtilCore.loadText(file), ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER)
                    .getStart();
            if (task instanceof CheckRuntimeTask) {
                task = task.getOnSuccess();
            }
            if (task instanceof TextMateBundleTask bundleTask) {
                var bundle = bundleTask.getBundle();
                assertNotNull(folder.getName() + " describes a bundle", bundle);
                bundles.put(folder.getName(), bundle.name());
                String template = VfsUtilCore.loadText(Objects.requireNonNull(folder.findChild("template.json")));
                for (String pattern : bundle.files()) {
                    assertTrue(folder.getName() + " maps " + pattern, template.contains("\"" + pattern + "\""));
                }
            }
        }
        assertEquals(new TreeMap<>(Map.of(
                "astro-ls", "astro",
                "expert", "elixir",
                "metals", "scala",
                "svelte-language-server", "svelte",
                "tinymist", "typst",
                "vue-js-language-server", "vue",
                "wgsl-analyzer", "wgsl",
                "zls", "zig")), bundles);
    }

    /**
     * A path with a property which the installer doesn't have is an error (#2868).
     */
    public void testThePathsOfEachTemplateHaveOnlyPropertiesOfItsInstaller() throws IOException {
        int paths = 0;
        for (var kind : ServerInstallerDescriptor.ServerKind.values()) {
            VirtualFile root = kind == ServerInstallerDescriptor.ServerKind.LANGUAGE_SERVER
                    ? LanguageServerTemplateManager.getInstance().getTemplateRoot()
                    : DAPTemplateManager.getInstance().getTemplateRoot();
            assertNotNull(root);
            for (VirtualFile folder : root.getChildren()) {
                VirtualFile file = folder.findChild("installer.json");
                if (file == null) {
                    continue;
                }
                String json = VfsUtilCore.loadText(file);
                var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.RUN);
                ServerInstallerManager.getInstance().loadInstaller(json, kind).getProperties().forEach(context::putProperty);
                for (String path : paths(JsonParser.parseString(json))) {
                    assertNull(folder.getName() + ": " + path, context.getUnresolvedPropertyOfPath(path));
                    paths++;
                }
            }
        }
        assertTrue("the paths are found", paths > 50);
    }

    /**
     * Returns the paths of the tasks in the given JSON: {@code workingDir}, {@code file} of a {@code fileExists} and
     * {@code dir} of the {@code output} of a {@code download}.
     */
    private static @NotNull List<String> paths(@NotNull JsonElement json) {
        List<String> paths = new ArrayList<>();
        if (json.isJsonObject()) {
            json.getAsJsonObject().entrySet().forEach(entry -> {
                if (Set.of("workingDir", "dir").contains(entry.getKey())
                        || entry.getKey().equals("file") && json.getAsJsonObject().get("dir") == null) {
                    paths.addAll(strings(entry.getValue()));
                } else {
                    paths.addAll(paths(entry.getValue()));
                }
            });
        }
        return paths;
    }

    /**
     * Asserts that the given {@code start} of the installer of the given template is a {@code checkRuntime}, which
     * loads, and names the tool of its runtime for mise and for asdf, and returns its runtime.
     */
    private static @NotNull String assertChecksARuntime(@NotNull String id, @NotNull String json,
                                                        @NotNull ServerInstallerDescriptor.ServerKind kind,
                                                        @NotNull JsonObject start) {
        var installer = ServerInstallerManager.getInstance().loadInstaller(json, kind);
        assertInstanceOf(installer.getStart(), CheckRuntimeTask.class);
        JsonObject check = start.getAsJsonObject("checkRuntime");
        assertNotNull(id, check);
        assertTrue(id, check.has("command"));
        JsonObject versionManagers = check.getAsJsonObject("versionManagers");
        assertNotNull(id, versionManagers);
        assertTrue(id, versionManagers.has("mise") && versionManagers.has("asdf"));
        // Those that the installer declares, and its default ${serverDist}
        assertKnownProperties(id, start, installer.getProperties().keySet());
        return check.get("runtime").getAsString();
    }

    /**
     * Asserts that the commands of the given task, on each OS, and of the tasks of its {@code onSuccess} and
     * {@code onFail}, have only the properties that a start gives them: those of the server, those of the installer,
     * and {@code ${runtime.program}} in a task with a {@code program}. A command with another one would fail on every
     * start of its server.
     */
    private static void assertKnownProperties(@NotNull String id, @NotNull JsonObject task, @NotNull Set<String> installerProperties) {
        for (var type : task.entrySet()) {
            JsonObject body = type.getValue().getAsJsonObject();
            Set<String> known = new HashSet<>(SERVER_PROPERTIES);
            known.addAll(installerProperties);
            if (body.has("program")) {
                known.add(RUNTIME_PROGRAM_PROPERTY);
            }
            for (String argument : strings(body.get("command"))) {
                Matcher property = PROPERTY.matcher(argument);
                while (property.find()) {
                    assertTrue(id + ": " + argument + " has " + property.group() + ", which a start doesn't give",
                            known.contains(property.group(1)));
                }
            }
            for (String next : List.of("onSuccess", "onFail")) {
                if (body.has(next)) {
                    assertKnownProperties(id, body.getAsJsonObject(next), installerProperties);
                }
            }
        }
    }

    /**
     * Returns the strings of the given command: a string, an array of them, or an object of these for each OS.
     */
    private static @NotNull List<String> strings(@Nullable JsonElement command) {
        List<String> strings = new ArrayList<>();
        if (command == null || command.isJsonNull()) {
            return strings;
        }
        if (command.isJsonPrimitive()) {
            strings.add(command.getAsString());
        } else if (command.isJsonArray()) {
            command.getAsJsonArray().forEach(element -> strings.addAll(strings(element)));
        } else if (command.isJsonObject()) {
            command.getAsJsonObject().entrySet().forEach(os -> strings.addAll(strings(os.getValue())));
        }
        return strings;
    }
}
