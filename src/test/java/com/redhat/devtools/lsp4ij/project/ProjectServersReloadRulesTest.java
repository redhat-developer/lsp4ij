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

import com.intellij.openapi.util.SystemInfo;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.LaunchConfiguration;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The rules by which a load of the changes of {@code .lsp4ij} (G16 of #2588) finds what changed: the changes which load,
 * the folder of a server in {@code .lsp4ij}, the debug configurations whose files were renamed, and the bases of
 * templates, which each read of a folder makes anew.
 */
public class ProjectServersReloadRulesTest {

    private static final Path ROOT = Path.of("project", ".lsp4ij");
    private static final Path FOLDER = Path.of("project", ".lsp4ij", "lsp", "server");

    @Test
    public void aFailureWhichTwoStepsThrowIsNotSuppressedInItself() {
        var failure = new IllegalStateException("The step failed");
        var cancellation = new CancellationException();

        assertSame(failure, ProjectServersLoader.withFailure(failure, failure));
        assertSame(cancellation, ProjectServersLoader.withFailure(cancellation, cancellation));
        assertEquals(0, failure.getSuppressed().length);
        assertEquals(0, cancellation.getSuppressed().length);
        assertSame("a bug goes before a cancellation", failure,
                ProjectServersLoader.withFailure(cancellation, failure));
        assertArrayEquals(new Throwable[]{cancellation}, failure.getSuppressed());
    }

    @Test
    public void eachActionRunsAlsoAfterOneWhichFailsWhoseFailureGoesOnUpOnceTheyAllRan() {
        List<String> ran = new ArrayList<>();
        var cancellation = new CancellationException();

        var thrown = assertThrows(CancellationException.class, () -> ProjectServersLoader.runEach(
                () -> {
                    ran.add("first");
                    throw cancellation;
                },
                () -> {
                    ran.add("second");
                    throw cancellation;
                },
                () -> ran.add("third")));

        assertSame(cancellation, thrown);
        assertEquals(List.of("first", "second", "third"), ran);
    }

    @Test
    public void aFolderOfServersIsFoundByItsPathInTheFolder() {
        assertEquals("lsp/server", ProjectServersLoader.keyOf(ROOT, "lsp", FOLDER));
        assertNull("a folder of the other kind", ProjectServersLoader.keyOf(ROOT, "dap", FOLDER));
        assertNull("a folder elsewhere", ProjectServersLoader.keyOf(ROOT, "lsp", Path.of("project", "lsp", "server")));
    }

    @Test
    public void aFolderOfServersIsFoundInTheCaseOfTheFileSystem() {
        // As the base of a project whose path has another case than the VFS gives the folder, on macOS and Windows,
        // whose file systems ignore the case, as they do by default, unlike those of the other systems
        String key = ProjectServersLoader.keyOf(Path.of("Project", ".lsp4ij"), "lsp", FOLDER);

        assertEquals(SystemInfo.isMac || SystemInfo.isWindows ? "lsp/server" : null, key);
    }

    @Test
    public void theChangesWhichLoadAreThoseOfTheFoldersOfServersAndOfTheFilesOfTheirFormat() {
        assertTrue(".lsp4ij itself", ProjectServersLoader.isRead("", true));
        assertTrue(ProjectServersLoader.isRead("lsp", true));
        assertTrue("the folder of a kind in another case, which is told", ProjectServersLoader.isRead("LSP", true));
        assertTrue(ProjectServersLoader.isRead("lsp/server", true));
        assertTrue(ProjectServersLoader.isRead("lsp/server/template.json", false));
        assertTrue("a file in another case, which is told", ProjectServersLoader.isRead("lsp/server/Template.json",
                false));
        assertTrue(ProjectServersLoader.isRead("lsp/server/settings.json", false));
        assertTrue(ProjectServersLoader.isRead("lsp/server/base", true));
        assertTrue(ProjectServersLoader.isRead("lsp/server/base/settings.json", false));
        assertTrue(ProjectServersLoader.isRead("dap/adapter/template.json", false));
        assertTrue(ProjectServersLoader.isRead("dap/adapter/launch.json", false));
        assertTrue(ProjectServersLoader.isRead("dap/adapter/attach.Remote.json", false));
        assertTrue(ProjectServersLoader.isRead("dap/adapter/base/launch.json", false));

        assertFalse("of the file manager", ProjectServersLoader.isRead(".DS_Store", false));
        assertFalse("notes", ProjectServersLoader.isRead("README.md", false));
        assertFalse("a file which is no folder of a server", ProjectServersLoader.isRead("lsp/.DS_Store", false));
        assertFalse(ProjectServersLoader.isRead("lsp/server/.DS_Store", false));
        assertFalse("a log", ProjectServersLoader.isRead("lsp/server/server.log", false));
        assertFalse("a debug configuration is no file of a language server",
                ProjectServersLoader.isRead("lsp/server/launch.json", false));
        assertFalse("nor a file of a language server one of a debug adapter",
                ProjectServersLoader.isRead("dap/adapter/settings.json", false));
        assertFalse("the modules of a language server", ProjectServersLoader.isRead("lsp/server/node_modules", true));
        assertFalse(ProjectServersLoader.isRead("lsp/server/node_modules/package.json", false));
        assertFalse(ProjectServersLoader.isRead("lsp/server/node_modules/a-module/template.json", false));
        assertFalse(ProjectServersLoader.isRead("lsp/server/base/notes.txt", false));
        assertFalse("a folder of another kind", ProjectServersLoader.isRead("other/server/template.json", false));
    }

    @Test
    public void aDebugConfigurationWhoseFileWasRenamedIsFoundByItsName() {
        var renamed = ProjectDebugAdapters.renamedDebugConfigurations(
                List.of(launch("launch.json", "Debug"), launch("other.json", "Other")),
                List.of(launch("launch.Debug.json", "Debug"), launch("other.json", "Other")));

        assertEquals(Map.of(DebugMode.LAUNCH, Map.of("launch.json", "launch.Debug.json")), renamed);
    }

    @Test
    public void aDebugConfigurationWhoseNameSeveralNewOnesHaveHasNoSuccessor() {
        assertEquals(Map.of(), ProjectDebugAdapters.renamedDebugConfigurations(
                List.of(launch("launch.json", "Debug")),
                List.of(launch("launch.First.json", "Debug"), launch("launch.Second.json", "Debug"))));
        assertEquals("nor two which are gone with one name", Map.of(), ProjectDebugAdapters.renamedDebugConfigurations(
                List.of(launch("launch.json", "Debug"), launch("debug.json", "Debug")),
                List.of(launch("launch.Debug.json", "Debug"))));
    }

    @Test
    public void aDebugConfigurationIsFoundInItsDebugModeOnly() {
        assertEquals("an attach configuration of the name isn't the successor of a launch configuration", Map.of(),
                ProjectDebugAdapters.renamedDebugConfigurations(
                        List.of(launch("launch.json", "Debug")),
                        List.of(new LaunchConfiguration("attach.json", "Debug", "{}", DebugMode.ATTACH))));
        assertEquals(Map.of(DebugMode.ATTACH, Map.of("attach.json", "attach.Debug.json")),
                ProjectDebugAdapters.renamedDebugConfigurations(
                        List.of(new LaunchConfiguration("attach.json", "Debug", "{}", DebugMode.ATTACH)),
                        List.of(new LaunchConfiguration("attach.Debug.json", "Debug", "{}", DebugMode.ATTACH))));
    }

    @Test
    public void aDebugConfigurationWithoutANameIsFoundAsOneWithAnEmptyName() {
        assertEquals(Map.of(DebugMode.LAUNCH, Map.of("launch.json", "launch.Renamed.json")),
                ProjectDebugAdapters.renamedDebugConfigurations(
                        List.of(launch("launch.json", null)),
                        List.of(launch("launch.Renamed.json", ""))));
    }

    @Test
    public void aDebugConfigurationWithoutASuccessorHasNoNewId() {
        assertEquals(Map.of(), ProjectDebugAdapters.renamedDebugConfigurations(
                List.of(launch("launch.json", "Debug")),
                List.of(launch("launch.Other.json", "Other"))));
        assertEquals(Map.of(), ProjectDebugAdapters.renamedDebugConfigurations(List.of(launch("launch.json", "Debug")),
                List.of()));
    }

    @Test
    public void theBasesOfTemplatesAreEqualByTheirValues() {
        assertEquals(languageServerBase("{\"a\": 1}"), languageServerBase("{\"a\": 1}"));
        assertEquals(languageServerBase("{\"a\": 1}").hashCode(), languageServerBase("{\"a\": 1}").hashCode());
        assertNotEquals(languageServerBase("{\"a\": 1}"), languageServerBase("{\"a\": 2}"));
        var otherVersion = languageServerBase("{\"a\": 1}");
        otherVersion.setTemplateVersion("0.31.2");
        assertNotEquals(languageServerBase("{\"a\": 1}"), otherVersion);

        assertEquals("debug configurations are compared by their values, which have no equality of their own",
                debugAdapterBase("{}"), debugAdapterBase("{}"));
        assertNotEquals(debugAdapterBase("{}"), debugAdapterBase("{\"changed\": 1}"));
        var empty = new LanguageServerTemplateBase();
        empty.setTemplateVersion("0.31.1");
        var emptyOfADebugAdapter = new DAPTemplateBase();
        emptyOfADebugAdapter.setTemplateVersion("0.31.1");
        assertNotEquals("bases of other kinds", empty, emptyOfADebugAdapter);
    }

    private static @NotNull LaunchConfiguration launch(@NotNull String id, @Nullable String name) {
        var configuration = new LaunchConfiguration(id, "", "{}", DebugMode.LAUNCH);
        configuration.setName(name);
        return configuration;
    }

    private static @NotNull LanguageServerTemplateBase languageServerBase(@NotNull String configuration) {
        var base = new LanguageServerTemplateBase();
        base.setTemplateVersion("0.31.1");
        base.setConfiguration(configuration);
        return base;
    }

    private static @NotNull DAPTemplateBase debugAdapterBase(@NotNull String content) {
        var base = new DAPTemplateBase();
        base.setTemplateVersion("0.31.1");
        base.setLaunchConfigurations(
                List.of(new LaunchConfiguration("launch.json", "Debug", content, DebugMode.LAUNCH)));
        return base;
    }
}
