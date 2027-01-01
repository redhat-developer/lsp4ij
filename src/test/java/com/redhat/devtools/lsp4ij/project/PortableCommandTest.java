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
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests which commands a server of the project can have with the name of their program rather than its path (#3054).
 */
class PortableCommandTest {

    // No macro has a path of the test, as the temporary directory may be in the user's home
    private static final ProjectServerPathCodec NO_MACROS = new ProjectServerPathCodec(null, null, true);

    @TempDir
    Path directory;

    private Path bin;
    private Path server;

    @BeforeEach
    void createServer() throws IOException {
        bin = Files.createDirectory(directory.resolve("bin"));
        server = program(bin, "my-server");
    }

    @Test
    void theNameTakesThePlaceOfThePathAndTheArgumentsStay() {
        assertCommand("my-server --log \"a b\"  --stdio", server + " --log \"a b\"  --stdio", bin);
        assertCommand("my-server", server.toString(), bin);
        assertCommand("my-server --stdio", "  " + server + " --stdio", bin);
    }

    @Test
    void aPathInQuotesIsReplacedWithItsQuotes() throws IOException {
        assertCommand("my-server --stdio", '"' + server.toString() + "\" --stdio", bin);
        Path spaced = Files.createDirectory(directory.resolve("my tools"));
        assertCommand("my-server --stdio", '"' + program(spaced, "my-server").toString() + "\" --stdio", spaced);
    }

    @Test
    void aNameWithASpaceKeepsItsQuotes() throws IOException {
        assertCommand("\"my tool\" --stdio", '"' + program(bin, "my tool").toString() + "\" --stdio", bin);
    }

    @Test
    void aCommandWhoseProgramThePathDoesntFindStays() {
        assertStays(server + " --stdio", directory);
        assertNull(PortableCommand.of(server + " --stdio", NO_MACROS, Map.of()), "without a PATH");
    }

    @Test
    void aCommandWhoseNameIsAnotherProgramInThePathStays() throws IOException {
        Path other = Files.createDirectory(directory.resolve("other"));
        program(other, "my-server");
        assertStays(server + " --stdio", other, bin);
        assertCommand("my-server --stdio", server + " --stdio", bin, other);
    }

    @Test
    void aCommandWithoutAnAbsolutePathStays() {
        assertStays("my-server --stdio", bin);
        assertStays("bin/my-server --stdio", bin);
        assertStays("$USER_HOME$/bin/my-server --stdio", bin);
        assertStays("", bin);
        assertStays("\"", bin);
        assertStays(directory.resolve("bin/none") + " --stdio", bin);
        assertNull(PortableCommand.of(null, NO_MACROS, environment(bin)));
    }

    @Test
    void aPathWhichTheFolderHasWithAMacroStays() {
        var home = new ProjectServerPathCodec(null, directory.toString(), true);
        var project = new ProjectServerPathCodec(directory.toString(), null, true);
        assertNull(PortableCommand.of(server + " --stdio", home, environment(bin)));
        assertNull(PortableCommand.of(server + " --stdio", project, environment(bin)));
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "a link needs a privilege there")
    void aPathWhichALinkInThePathLeadsToIsFound() throws IOException {
        // As Homebrew links /opt/homebrew/bin/my-server to the folder of its version
        Path links = Files.createDirectory(directory.resolve("links"));
        Files.createSymbolicLink(links.resolve("my-server"), server);
        assertCommand("my-server --stdio", server + " --stdio", links);
    }

    @Test
    @DisabledOnOs(value = OS.WINDOWS, disabledReason = "a link needs a privilege there")
    void thePythonOfAVirtualEnvironmentIsntTheOneWhichItLinksTo() throws IOException {
        Path python = program(bin, "python3");
        Path environment = Files.createDirectories(directory.resolve("venv/bin"));
        Path linked = Files.createSymbolicLink(environment.resolve("python3"), python);
        assertCommand("python3 -m pylsp", linked + " -m pylsp", bin);

        Files.createFile(directory.resolve("venv/pyvenv.cfg"));

        assertStays(linked + " -m pylsp", bin);
        assertCommand("python3 -m pylsp", linked + " -m pylsp", environment, bin);
        // The PATH finds the one of the environment first, which doesn't have the packages of the other
        assertStays(python + " -m pylsp", environment, bin);
        assertCommand("python3 -m pylsp", python + " -m pylsp", bin, environment);
    }

    @Test
    @EnabledOnOs(OS.WINDOWS)
    void theNameHasNoExtensionOfWindows() {
        assertTrue(server.toString().endsWith("my-server.exe"));
        assertCommand("my-server --stdio", server + " --stdio", bin);
    }

    private static void assertCommand(@NotNull String expected, @NotNull String command, @NotNull Path... path) {
        var portable = of(command, path);
        assertNotNull(portable, command);
        assertEquals(expected, portable.command());
    }

    private static void assertStays(@NotNull String command, @NotNull Path... path) {
        assertNull(of(command, path), command);
    }

    private static @Nullable PortableCommand of(@NotNull String command, @NotNull Path... path) {
        return PortableCommand.of(command, NO_MACROS, environment(path));
    }

    private static @NotNull Map<String, String> environment(@NotNull Path... path) {
        return Map.of("PATH", String.join(File.pathSeparator, Arrays.stream(path).map(Path::toString).toList()));
    }

    private static @NotNull Path program(@NotNull Path directory, @NotNull String name) throws IOException {
        Path program = Files.createFile(directory.resolve(SystemInfo.isWindows ? name + ".exe" : name));
        assertTrue(SystemInfo.isWindows || program.toFile().setExecutable(true));
        return program;
    }
}
