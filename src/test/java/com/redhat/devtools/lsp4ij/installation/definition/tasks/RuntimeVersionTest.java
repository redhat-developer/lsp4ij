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

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The version which a runtime prints, and the range of the versions which a server supports, as the {@code version} of
 * a {@code checkRuntime} gives it (#3007).
 */
public class RuntimeVersionTest {

    @Test
    public void theVersionIsFoundInWhatEachRuntimeOfTheTemplatesPrints() {
        assertVersion("22.11.0", "v22.11.0\n");
        assertVersion("3.14.0", "Python 3.14.0");
        assertVersion("3.4.1", "ruby 3.4.1 (2024-12-25 revision 48d4efcb85) +PRISM [arm64-darwin24]");
        assertVersion("1.27.0", "go version go1.27.0 darwin/arm64");
        assertVersion("3.10.1", "Dart SDK version: 3.10.1 (stable) (Tue Oct 7 08:10:00 2025 +0000) on \"macos_arm64\"");
        assertVersion("16.1", "Erlang (SMP,ASYNC_THREADS) (BEAM) emulator version 16.1\n");
        assertVersion("6.2", "swift-driver version: 1.127.14.1 Apple Swift version 6.2 (swiftlang-6.2.0.19.9)");
        assertVersion("5.10", "Swift version 5.10 (swift-5.10-RELEASE)\nTarget: x86_64-unknown-linux-gnu");
    }

    @Test
    public void javaSaysItsVersionAfterItsOptions() {
        assertVersion("25.0.1", """
                Picked up JAVA_TOOL_OPTIONS: -Xmx512m -Dport=8080.1
                openjdk version "25.0.1" 2025-10-21 LTS
                OpenJDK Runtime Environment Temurin-25.0.1+8 (build 25.0.1+8-LTS)
                """);
        assertVersion("25-ea", "openjdk version \"25-ea\" 2025-09-16");
        assertVersion("8.0_402", "java version \"1.8.0_402\"");
    }

    @Test
    public void theLogOfTheJvmHasNoVersion() {
        // On its standard output, while its version is on the standard error
        assertVersion(null, "[0.001s][warning][gc] -XX:+PrintGC is deprecated. Will use -Xlog:gc instead.\n");
        assertVersion("25.0.1", """
                [0.001s][error][cds] Not a valid shared archive file (/nonexistent.jsa)
                openjdk version "25.0.1" 2025-10-21 LTS
                """);
    }

    @Test
    public void theNewestRuntimeOfDotnetCounts() {
        assertVersion("10.0.1", """
                Microsoft.AspNetCore.App 11.0.0 [/usr/share/dotnet/shared/Microsoft.AspNetCore.App]
                Microsoft.NETCore.App 8.0.20 [/usr/share/dotnet/shared/Microsoft.NETCore.App]
                Microsoft.NETCore.App 10.0.1 [/usr/share/dotnet/shared/Microsoft.NETCore.App]
                Microsoft.NETCore.App 9.0.9 [/usr/share/dotnet/shared/Microsoft.NETCore.App]
                """);
    }

    @Test
    public void anOutputWithoutAVersionHasNone() {
        assertVersion(null, "");
        assertVersion(null, "ready");
        assertVersion(null, "version 99999999999999999999");
        assertVersion(null, "/opt/bin/node: line 2: 0: not found");
    }

    @Test
    public void aRangeHasItsFirstVersionAndNotTheOneAfterIt() {
        var range = RuntimeVersionRange.parse(">=22.2 <25");
        assertNotNull(range);

        assertTrue(range.isTooOld(version("22.1.9")));
        assertFalse(range.isTooOld(version("22.2.0")));
        assertFalse("10 is after 2", range.isTooOld(version("22.10")));
        assertFalse(range.isTooNew(version("24.99.1")));
        assertTrue(range.isTooNew(version("25.0.0")));
        assertTrue(range.isTooNew(version("25-ea")));
    }

    @Test
    public void aRangeCanHaveOneEnd() {
        var from = RuntimeVersionRange.parse(">=25");
        var before = RuntimeVersionRange.parse("<25");
        assertNotNull(from);
        assertNotNull(before);

        assertFalse(from.isTooNew(version("99")));
        assertTrue(from.isTooOld(version("24.0.2")));
        assertFalse(before.isTooOld(version("1")));
        assertTrue(before.isTooNew(version("25.0.1")));
    }

    @Test
    public void nothingElseIsARange() {
        for (String text : new String[]{"", " ", "25", "=25", ">25", "<=25", "^25", "~25", "v25", ">=v25", ">= 25",
                " >=25", ">=25 ", ">=25.", ">=25.x", ">=*", ">=22<25", ">=22  <25", " <25", "<25 >=22", ">=25 <25",
                ">=26 <25", ">=22 || >=24", ">=9999999999", "latest"}) {
            assertNull("'" + text + "'", RuntimeVersionRange.parse(text));
        }
    }

    private static void assertVersion(@Nullable String expected, @NotNull String output) {
        var version = RuntimeVersion.find(output);
        assertEquals(output, expected, version != null ? version.text() : null);
    }

    private static @NotNull RuntimeVersion version(@NotNull String text) {
        var version = RuntimeVersion.find("version " + text);
        assertNotNull(text, version);
        return version;
    }
}
