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
package com.redhat.devtools.lsp4ij.dap.runInTerminal.external;

import com.intellij.openapi.util.SystemInfo;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.OUTPUT_FILE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.VALUE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.VALUE_VARIABLE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.execute;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.newDirectory;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.read;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.request;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.run;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The external terminal of macOS, a window of Terminal, runs the command of a 'runInTerminal' request in the login
 * shell of the user (#1199): the shells of macOS, sh, bash and zsh, run the command that it builds, in the working
 * directory and with the environment variables of the request, with the arguments as they are, and interpret them when
 * the debug adapter says argsCanBeInterpretedByShell (#2170).
 */
public class MacExternalTerminalCommandTest {

    private static final String[] SHELLS = {"/bin/sh", "/bin/bash", "/bin/zsh"};

    @Test
    public void testTheShellGetsTheArgumentsAsTheyAreInTheWorkingDirectoryOfTheRequest() throws Exception {
        String[] words = {"a b", "it's", "$HOME", "back\\slash", "trailing\\", "", "-dash", "\"quoted\"", "*", "a;b"};
        List<String> args = new ArrayList<>(List.of("/bin/sh", "-c", "printf '%s|' \"$@\" > " + OUTPUT_FILE, "sh"));
        args.addAll(List.of(words));
        for (String shell : installedShells()) {
            var workingDirectory = newDirectory();
            var request = request(null, args.toArray(String[]::new));
            request.setCwd(workingDirectory.toString());

            // The shell of the window starts elsewhere
            execute(shell, MacExternalTerminalService.createShellCommand(request), newDirectory());

            assertEquals(shell, String.join("|", words) + "|", read(workingDirectory));
        }
    }

    @Test
    public void testTheShellRunsTheArgumentsWithTheEnvironmentVariablesOfTheRequest() throws Exception {
        Map<String, String> env = new LinkedHashMap<>();
        env.put("LSP4IJ_NEW_VALUE", "a 'new' value");
        // Removed from the environment
        env.put(VALUE_VARIABLE, null);
        for (String shell : installedShells()) {
            var request = request(null, "/bin/sh", "-c",
                    "printf '%s|%s' \"$LSP4IJ_NEW_VALUE\" \"${" + VALUE_VARIABLE + "-removed}\" > " + OUTPUT_FILE);
            request.setEnv(new HashMap<>(env));

            assertEquals(shell, "a 'new' value|removed", run(shell, MacExternalTerminalService.createShellCommand(request), newDirectory()));
        }
    }

    @Test
    public void testTheShellInterpretsTheArgumentsWhenTheDebugAdapterSaysSo() throws Exception {
        String shellCommand = "printf '%s' \"$" + VALUE_VARIABLE + "\" > " + OUTPUT_FILE;
        for (String shell : installedShells()) {
            assertEquals(shell, VALUE, run(shell, MacExternalTerminalService.createShellCommand(request(true, shellCommand)), newDirectory()));
            // Quoted otherwise: the shell looks for a program whose name is the whole argument
            assertNull(shell, run(shell, MacExternalTerminalService.createShellCommand(request(false, shellCommand)), newDirectory()));
        }
    }

    @Test
    public void testAVariableIsRemovedAlsoWhenTheRequestGivesItAfterAnAssignedOne() throws Exception {
        // An assignment first: env reads -u only before the first assignment
        Map<String, String> env = new LinkedHashMap<>();
        env.put("LSP4IJ_NEW_VALUE", "new");
        env.put(VALUE_VARIABLE, null);
        for (String shell : installedShells()) {
            var request = request(null, "/bin/sh", "-c",
                    "printf '%s|%s' \"$LSP4IJ_NEW_VALUE\" \"${" + VALUE_VARIABLE + "-removed}\" > " + OUTPUT_FILE);
            request.setEnv(new LinkedHashMap<>(env));

            assertEquals(shell, "new|removed", run(shell, MacExternalTerminalService.createShellCommand(request), newDirectory()));
        }
    }

    @Test
    public void testTheArgumentsThatTheShellInterpretsSeeTheEnvironmentVariablesOfTheRequest() throws Exception {
        // The shell of the window has the variable, whose value is VALUE
        String shellCommand = "printf '%s' \"${" + VALUE_VARIABLE + "-removed}\" > " + OUTPUT_FILE;
        for (String shell : installedShells()) {
            var changed = request(true, shellCommand);
            changed.setEnv(new HashMap<>(Map.of(VALUE_VARIABLE, "new")));
            var removed = request(true, shellCommand);
            Map<String, String> env = new HashMap<>();
            env.put(VALUE_VARIABLE, null);
            removed.setEnv(env);

            assertEquals(shell, "new", run(shell, MacExternalTerminalService.createShellCommand(changed), newDirectory()));
            assertEquals(shell, "removed", run(shell, MacExternalTerminalService.createShellCommand(removed), newDirectory()));
        }
    }

    @Test
    public void testOsascriptRunsTheScriptWithTheShellCommandAndTheTitle() {
        var request = request(null, "-program", "a b");
        request.setTitle("-title");

        List<String> commands = MacExternalTerminalService.createCommands(request);

        assertEquals("/usr/bin/osascript", commands.get(0));
        assertEquals(2 + 2 * MacExternalTerminalService.SCRIPT.size() + 1, commands.size());
        // Neither is taken for an option of osascript: the command starts with a space, and the title follows it
        assertEquals(" -program 'a b'", commands.get(commands.size() - 2));
        assertEquals("-title", commands.get(commands.size() - 1));
        assertFalse(commands.get(commands.size() - 2).startsWith("-"));
    }

    @Test
    public void testTheScriptCompiles() throws Exception {
        Assume.assumeTrue("macOS", SystemInfo.isMac);
        var compiled = newDirectory().resolve("runInTerminal.scpt");
        List<String> osacompile = new ArrayList<>(List.of("/usr/bin/osacompile", "-o", compiled.toString()));
        for (String line : MacExternalTerminalService.SCRIPT) {
            osacompile.add("-e");
            osacompile.add(line);
        }
        var process = new ProcessBuilder(osacompile).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());

        assertTrue(process.waitFor(60, TimeUnit.SECONDS));
        assertEquals(output, 0, process.exitValue());
    }

    private static List<String> installedShells() {
        Assume.assumeFalse("a POSIX shell", SystemInfo.isWindows);
        return Arrays.stream(SHELLS).filter(shell -> new File(shell).canExecute()).toList();
    }
}
