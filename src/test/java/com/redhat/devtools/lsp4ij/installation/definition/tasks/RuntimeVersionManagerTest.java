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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.ThreeState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a {@code checkRuntime} task tells that the program which failed is a shim of mise or asdf, and which version of
 * the tool it sets for the project (#2501): the shims are in the {@code shims} directory of the data directory of
 * their version manager, the installed versions are read from the version manager's output, and the newest one is
 * set, with {@code asdf set} since asdf 0.16 and {@code asdf local} before.
 */
public class RuntimeVersionManagerTest {

    @TempDir
    Path home;

    @Test
    public void aShimOfMiseOrAsdfIsInTheShimsDirectoryOfItsDataDirectory() {
        assertEquals(RuntimeVersionManager.MISE,
                RuntimeVersionManager.ofShim(home.resolve(".local/share/mise/shims/node"), Map.of()));
        assertEquals(RuntimeVersionManager.ASDF,
                RuntimeVersionManager.ofShim(home.resolve(".asdf/shims/node"), Map.of()));
        // A data directory of another name, which the environment variable of the version manager gives
        assertEquals(RuntimeVersionManager.MISE, RuntimeVersionManager.ofShim(home.resolve("tools/shims/node"),
                Map.of("MISE_DATA_DIR", home.resolve("tools").toString())));
        assertEquals(RuntimeVersionManager.ASDF, RuntimeVersionManager.ofShim(home.resolve("tools/shims/node"),
                Map.of("ASDF_DATA_DIR", home.resolve("tools").toString())));
    }

    @Test
    public void aProgramOutsideTheShimsOfAVersionManagerIsNoShim() {
        assertNull(RuntimeVersionManager.ofShim(home.resolve("bin/node"), Map.of()));
        assertNull(RuntimeVersionManager.ofShim(home.resolve(".local/share/mise/installs/node/22.11.0/bin/node"), Map.of()));
        // The shims of another tool
        assertNull(RuntimeVersionManager.ofShim(home.resolve(".volta/shims/node"), Map.of()));
        assertNull(RuntimeVersionManager.ofShim(home.resolve("tools/shims/node"), Map.of()));
    }

    @Test
    public void theProgramIsTheFileWhichThePathFindsFirst() throws IOException {
        Path first = Files.createDirectories(home.resolve("first"));
        Path second = Files.createDirectories(home.resolve("second"));
        Path node = executable(Files.createFile(second.resolve(windowsName("node"))));
        String path = first + File.pathSeparator + second;

        assertEquals(node, RuntimeVersionManager.findProgram("node", Map.of("PATH", path)));
        assertNull(RuntimeVersionManager.findProgram("java", Map.of("PATH", path)));
        assertNull(RuntimeVersionManager.findProgram("node", Map.of()));
        // A path is the program itself
        assertEquals(node, RuntimeVersionManager.findProgram(node.toString(), Map.of()));
        assertNull(RuntimeVersionManager.findProgram(first.resolve("node").toString(), Map.of("PATH", path)));
        // A file which can't run isn't the program, as for the lookup of a command
        if (!SystemInfo.isWindows) {
            Path notExecutable = Files.createFile(first.resolve("node"));
            assertTrue(notExecutable.toFile().setExecutable(false));
            assertEquals(node, RuntimeVersionManager.findProgram("node", Map.of("PATH", path)));
        }
    }

    @Test
    public void aProgramOfWindowsComesBeforeTheScriptForGitBashNextToIt() throws IOException {
        if (SystemInfo.isWindows) {
            // As the shims of mise without its mise-shim.exe
            Files.createFile(home.resolve("rdbg"));
            Path program = Files.createFile(home.resolve("rdbg.cmd"));
            assertEquals(program, RuntimeVersionManager.findProgram("rdbg", Map.of("PATH", home.toString())));
        }
    }

    @Test
    public void theNameOfThePathIsTheOneOfTheOsWhichWindowsSpellsPath() throws IOException {
        // The environment of a process on Windows keeps the case of the name of a variable, as Path
        Path bin = Files.createDirectories(home.resolve("bin"));
        Path node = executable(Files.createFile(bin.resolve(windowsName("node"))));

        assertEquals(SystemInfo.isWindows ? node : null, RuntimeVersionManager.findProgram("node", Map.of("Path", bin.toString())));
        assertEquals(SystemInfo.isWindows ? RuntimeVersionManager.MISE : null,
                RuntimeVersionManager.ofShim(home.resolve("data/shims/node"), Map.of("Mise_Data_Dir", home.resolve("data").toString())));
    }

    @Test
    public void theVersionsOfMiseAreThoseOfItsJsonOutput() {
        String installed = """
                [
                  {"version": "20.18.0", "install_path": "/mise/installs/node/20.18.0", "installed": true},
                  {"version": "22.11.0", "install_path": "/mise/installs/node/22.11.0", "installed": true}
                ]""";
        assertEquals(List.of("20.18.0", "22.11.0"), RuntimeVersionManager.parseMiseVersions(installed, "node"));
        // Without the name of the tool, mise gives the versions of each tool
        assertEquals(List.of("20.18.0", "22.11.0"),
                RuntimeVersionManager.parseMiseVersions("{\"node\": " + installed + "}", "node"));
        assertEquals(List.of(), RuntimeVersionManager.parseMiseVersions("[]", "node"));
        assertEquals(List.of(), RuntimeVersionManager.parseMiseVersions("mise ERROR no tool", "node"));
        assertEquals(List.of(), RuntimeVersionManager.parseMiseVersions("{\"go\": []}", "node"));
    }

    @Test
    public void theVersionsOfAsdfAreItsLinesWithTheCurrentOneMarked() {
        assertEquals(List.of("20.18.0", "22.11.0"), RuntimeVersionManager.parseAsdfVersions("  20.18.0\n *22.11.0\n"));
        assertEquals(List.of(), RuntimeVersionManager.parseAsdfVersions("No versions installed\n"));
        // asdf-java names a version after its distribution
        assertEquals(List.of("openjdk-17", "temurin-21.0.1+12.0.LTS"),
                RuntimeVersionManager.parseAsdfVersions("  openjdk-17\n *temurin-21.0.1+12.0.LTS\n  system\n"));
    }

    @Test
    public void aShimWithoutASetVersionNamesTheVersionToSet() {
        // As mise 2026.12 says it, in one line, and as it did before, in one line per version
        assertEquals("4.0.9", RuntimeVersionManager.MISE.versionToSet("mise ERROR No version is set for shim: rdbg. "
                + "Run `mise use -g ruby@4.0.9` to set a default, or `mise x ruby@4.0.9 -- rdbg` to run it once.",
                "ruby"));
        assertEquals("4.0.9", RuntimeVersionManager.MISE.versionToSet("""
                mise ERROR No version is set for shim: rdbg
                Set a global default version with one of the following:
                mise use -g ruby@3.4.1
                mise use -g ruby@4.0.9
                """, "ruby"));
        assertEquals("4.0.9", RuntimeVersionManager.ASDF.versionToSet("""
                No version is set for command rdbg
                Consider adding one of the following versions in your config file at /project/.tool-versions
                ruby 3.4.1
                ruby 4.0.9
                """, "ruby"));
    }

    @Test
    public void theVersionManagerSaysWhetherAVersionIsSet() {
        assertEquals(ThreeState.YES, RuntimeVersionManager.MISE.saysNoVersion("[]\n", "ruby"));
        assertEquals(ThreeState.NO, RuntimeVersionManager.MISE.saysNoVersion("""
                [
                  {
                    "version": "3.3.0",
                    "installed": false
                  }
                ]
                """, "ruby"));
        assertEquals(ThreeState.UNSURE, RuntimeVersionManager.MISE.saysNoVersion("", "ruby"));

        // asdf before 0.16, and since, with a header
        assertEquals(ThreeState.YES, RuntimeVersionManager.ASDF.saysNoVersion(
                "ruby            ______          No version is set. Run \"asdf local ruby <version>\"\n", "ruby"));
        assertEquals(ThreeState.YES, RuntimeVersionManager.ASDF.saysNoVersion("""
                Name            Version         Source          Installed
                ruby            ______          ______
                """, "ruby"));
        assertEquals(ThreeState.NO, RuntimeVersionManager.ASDF.saysNoVersion("""
                Name            Version         Source                          Installed
                ruby            3.3.0           /project/.tool-versions         false
                """, "ruby"));
        assertEquals(ThreeState.UNSURE, RuntimeVersionManager.ASDF.saysNoVersion("No such plugin: ruby\n", "ruby"));
    }

    @Test
    public void aShimWhichFailsForAnotherReasonNamesNoVersionToSet() {
        // A version is set, which doesn't have the program: to install it is right then
        assertNull(RuntimeVersionManager.MISE.versionToSet("mise ERROR rdbg is not provided by ruby@4.0.9", "ruby"));
        // No version is installed, or only one of another tool
        assertNull(RuntimeVersionManager.MISE.versionToSet("mise ERROR No version is set for shim: rdbg", "ruby"));
        assertNull(RuntimeVersionManager.MISE.versionToSet(
                "No version is set for shim: rg. Run `mise use -g ripgrep@14.1.0` to set a default", "ruby"));
        assertNull(RuntimeVersionManager.ASDF.versionToSet("""
                No preset version installed for command rdbg
                asdf install ruby 4.0.9
                """, "ruby"));
    }

    @Test
    public void theNewestVersionIsSet() {
        assertEquals("22.11.0", RuntimeVersionManager.newest(List.of("20.18.0", "22.11.0", "22.2.0")));
        assertEquals("1.10.0", RuntimeVersionManager.newest(List.of("1.9.2", "1.10.0")));
        // By the version after the name of its distribution, as asdf-java names them
        assertEquals("temurin-21.0.1+12.0.LTS",
                RuntimeVersionManager.newest(List.of("zulu-8.78.0.19", "temurin-21.0.1+12.0.LTS", "openjdk-17")));
        assertEquals("temurin-jre-21.0.1", RuntimeVersionManager.newest(List.of("temurin-jre-21.0.1", "zulu-17.0.9")));
        assertNull(RuntimeVersionManager.newest(List.of()));
    }

    @Test
    public void asdfSetsAVersionWithSetSince016AndWithLocalBefore() {
        assertTrue(RuntimeVersionManager.hasAsdfSet("asdf version 0.16.7 (revision 9ad1a2d)"));
        assertTrue(RuntimeVersionManager.hasAsdfSet("asdf version 1.0.0"));
        assertFalse(RuntimeVersionManager.hasAsdfSet("v0.14.1-f00f759"));
        // Without a version, a newer asdf
        assertTrue(RuntimeVersionManager.hasAsdfSet(""));
    }

    private static Path executable(Path file) {
        assertTrue(file.toFile().setExecutable(true));
        return file;
    }

    private static String windowsName(String name) {
        return System.getProperty("os.name").toLowerCase().contains("win") ? name + ".exe" : name;
    }
}
