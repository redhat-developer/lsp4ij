/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Swift debug adapter starts {@code lldb-dap} with {@code xcrun} on macOS, where Xcode and its Command Line Tools
 * don't put it in the {@code PATH}, and its installer gives a debug adapter which still has the command of the template
 * before LSP4IJ 0.31.1, {@code lldb-dap}, the command which {@code xcrun} starts (issue 2760).
 */
class SwiftLldbTemplateTest {

    private static final Path TEMPLATE = Path.of("src/main/resources/templates/dap/swift-lldb");

    @Test
    void onMacOsTheTemplateStartsLldbDapWithXcrun() throws IOException {
        JsonObject launch = read("template.json").getAsJsonObject("launch");
        assertEquals("xcrun lldb-dap", launch.get("mac").getAsString());
        assertEquals("lldb-dap", launch.get("default").getAsString(), "lldb-dap in the PATH elsewhere");
    }

    @Test
    void theCheckGivesTheCommandOfTheEarlierTemplateTheCommandWithXcrunOnMacOs() throws IOException {
        JsonObject launch = read("template.json").getAsJsonObject("launch");
        JsonObject xcrun = read("installer.json").getAsJsonObject("check").getAsJsonObject("exec")
                .getAsJsonObject("onFail").getAsJsonObject("exec");
        assertEquals("xcrun lldb-dap --help", xcrun.get("command").getAsString());

        JsonObject replace = xcrun.getAsJsonObject("onSuccess").getAsJsonObject("replaceTemplateCommand");
        assertEquals(launch.get("default").getAsString(),
                replace.getAsJsonObject("templateCommand").get("mac").getAsString(),
                "the command which the template had on macOS before");
        assertEquals(launch.get("mac").getAsString(), replace.getAsJsonObject("command").get("mac").getAsString());
        assertEquals(1, replace.getAsJsonObject("templateCommand").size(), "the command elsewhere stays as it is");

        // A command which the user typed stays as it is: the check starts the command which the debug adapter has
        // then, which may still not start, rather than passing as xcrun found lldb-dap
        assertEquals(Set.of("initialize"), replace.getAsJsonObject("onSuccess").keySet());
    }

    @Test
    void theRunGivesTheCommandOfTheTemplate() throws IOException {
        JsonObject launch = read("template.json").getAsJsonObject("launch");
        JsonObject command = read("installer.json").getAsJsonObject("run").getAsJsonObject("configureServer")
                .getAsJsonObject("command");
        assertEquals(launch, command);
    }

    private static @NotNull JsonObject read(@NotNull String file) throws IOException {
        return JsonParser.parseString(Files.readString(TEMPLATE.resolve(file))).getAsJsonObject();
    }
}
