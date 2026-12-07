/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.openapi.util.SystemInfo;
import com.intellij.testFramework.TestApplicationManager;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import org.jetbrains.annotations.NotNull;
import org.junit.BeforeClass;
import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests that {@code setInput} sets inputs of the command of the server, with the properties of the installer, and
 * leaves the command itself as it is, with the changes which the user made to it, which {@code configureServer} would
 * overwrite (#2368). And that it fails when the server has no such input, or can't have inputs.
 */
public class SetInputTaskTest {

    private static final String COMMAND = "java -Xmx2g -jar ${input:installpath}";

    @BeforeClass
    public static void initPlatform() {
        TestApplicationManager.getInstance();
    }

    @Test
    public void testTheInputsAreSetWithThePropertiesOfTheInstallerAndTheCommandStays() {
        var server = new Server(Set.of("installpath", "javahome"));
        InstallerContext context = server.context();
        context.putProperty("output.dir", "$USER_HOME$/.lsp4ij/lsp/camel-lsp-server");
        context.putProperty("output.file.name", "camel-lsp-server.jar");

        assertTrue(load("""
                {
                  "setInput": {
                    "name": "Set the path of the camel-lsp-server JAR",
                    "installpath": "${output.dir}/${output.file.name}",
                    "javahome": "/opt/jdk-21"
                  }
                }""").getRun().execute(context));

        // name is the name of the task, not an input
        assertEquals(Map.of("installpath", "$USER_HOME$/.lsp4ij/lsp/camel-lsp-server/camel-lsp-server.jar",
                "javahome", "/opt/jdk-21"), server.inputs);
        assertEquals(List.of(COMMAND), server.commands, "The command of the user should stay");
    }

    @Test
    public void testAValueByOs() {
        var server = new Server(Set.of("installpath"));

        assertTrue(load("""
                {
                  "setInput": {
                    "installpath": {
                      "windows": "C:/server/server.exe",
                      "default": "/opt/server/server"
                    }
                  }
                }""").getRun().execute(server.context()));

        assertEquals(Map.of("installpath", SystemInfo.isWindows ? "C:/server/server.exe" : "/opt/server/server"),
                server.inputs);
    }

    @Test
    public void testAnInputWithoutAValueForTheOsStays() {
        var server = new Server(Set.of("installpath"));

        assertTrue(load("""
                {
                  "setInput": {
                    "installpath": { "%s": "/opt/server/server" }
                  }
                }""".formatted(SystemInfo.isWindows ? "mac" : "windows")).getRun().execute(server.context()));

        assertEquals(Map.of(), server.inputs);
    }

    @Test
    public void testAnInputWhichTheServerDoesNotHaveFailsTheTask() {
        var server = new Server(Set.of("installpath"));
        InstallerContext context = server.context();

        assertFalse(load("""
                {
                  "setInput": {
                    "javahome": "/opt/jdk-21",
                    "installpath": "/opt/camel/camel-lsp-server.jar"
                  }
                }""").getRun().execute(context));

        // The others are set
        assertEquals(Map.of("installpath", "/opt/camel/camel-lsp-server.jar"), server.inputs);
        assertTrue(context.getStatus().stream().anyMatch(status -> status.level() == Level.SEVERE
                && status.message().contains("'javahome'")), "The error should be told: " + context.getStatus());
    }

    @Test
    public void testAServerWhichCanNotHaveInputsFailsTheTask() {
        // As a debug adapter, whose updater only sets the command
        InstallerContext context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        context.setCommandLineUpdater(new CommandLineUpdater() {
            @Override
            public String getCommandLine() {
                return COMMAND;
            }

            @Override
            public void setCommandLine(String commandLine) {
                throw new AssertionError("The command should stay");
            }
        });

        assertFalse(load("""
                {
                  "setInput": {
                    "installpath": "/opt/camel/camel-lsp-server.jar"
                  }
                }""").getRun().execute(context));

        assertTrue(context.getStatus().stream().anyMatch(status -> status.level() == Level.SEVERE
                && status.message().contains("'installpath'")), "The error should be told: " + context.getStatus());
    }

    @Test
    public void testThePluginRegistersTheTask() {
        // The registry of the plugin, from its extension point, as for an installer in the settings
        ServerInstallerDescriptor descriptor = ServerInstallerManager.getInstance().loadInstaller("""
                {
                  "name": "camel-lsp-server",
                  "run": {
                    "setInput": {
                      "installpath": "/opt/camel/camel-lsp-server.jar"
                    }
                  }
                }""");

        assertInstanceOf(SetInputTask.class, descriptor.getRun());
    }

    private static @NotNull ServerInstallerDescriptor load(@NotNull String run) {
        InstallerTaskRegistry registry = new InstallerTaskRegistry();
        registry.registerFactory("setInput", new SetInputTaskFactory());
        return registry.loadInstaller("{\"name\": \"test-server\", \"run\": " + run + "}");
    }

    /**
     * A server with the given inputs: the commands which it had, and the values of its inputs, which the installer
     * sets.
     */
    private static final class Server {

        private final Set<String> declared;
        private final List<String> commands = new ArrayList<>(List.of(COMMAND));
        private final Map<String, String> inputs = new LinkedHashMap<>();

        private Server(@NotNull Set<String> declared) {
            this.declared = declared;
        }

        private @NotNull InstallerContext context() {
            InstallerContext context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
            context.setCommandLineUpdater(new CommandLineUpdater() {
                @Override
                public String getCommandLine() {
                    return commands.get(commands.size() - 1);
                }

                @Override
                public void setCommandLine(String commandLine) {
                    commands.add(commandLine);
                }

                @Override
                public boolean setInput(@NotNull String id, @NotNull String value) {
                    if (!declared.contains(id)) {
                        return false;
                    }
                    inputs.put(id, value);
                    return true;
                }
            });
            return context;
        }
    }
}
