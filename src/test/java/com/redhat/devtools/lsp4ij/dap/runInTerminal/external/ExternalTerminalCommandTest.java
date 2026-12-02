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

import org.junit.Test;

import java.io.File;

import java.util.List;

import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.OUTPUT_FILE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.POSIX_WORDS;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.VALUE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.VALUE_VARIABLE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.newDirectory;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.request;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.run;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.writeArguments;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.written;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * The external terminals give the arguments of a 'runInTerminal' request which says argsCanBeInterpretedByShell to
 * their shell as they are, and quote them otherwise (#2170).
 */
public class ExternalTerminalCommandTest {

    // A shell command with a variable and a redirection, in one argument
    private static final String SHELL_COMMAND = "printf '%s' \"$" + VALUE_VARIABLE + "\" > " + OUTPUT_FILE;

    @Test
    public void testBashInterpretsTheArgumentsInTheLinuxTerminalWhenTheDebugAdapterSaysSo() throws Exception {
        String command = LinuxExternalTerminalService.createBashCommand(request(true, SHELL_COMMAND));

        assertEquals(VALUE, run(bash(), command, newDirectory()));
    }

    @Test
    public void testTheLinuxTerminalQuotesTheArgumentsOtherwise() throws Exception {
        for (Boolean interpreted : new Boolean[]{null, false}) {
            String command = LinuxExternalTerminalService.createBashCommand(request(interpreted, SHELL_COMMAND));

            assertNull(run(bash(), command, newDirectory()));
        }
    }

    @Test
    public void testTheProgramGetsEachArgumentAsItIsFromTheLinuxTerminalOtherwise() throws Exception {
        String command = LinuxExternalTerminalService.createBashCommand(request(null, writeArguments(POSIX_WORDS)));

        assertEquals(written(POSIX_WORDS), run(bash(), command, newDirectory()));
    }

    @Test
    public void testCmdGetsTheArgumentsAsTheyAreInTheWindowsTerminalWhenTheDebugAdapterSaysSo() {
        List<String> commands = WindowsExternalTerminalService.createCommands(request(true, "echo", "%PATH%", ">", "out.txt"));

        assertTrue(commands.toString(), commands.stream().anyMatch(c -> c.contains("echo %PATH% > out.txt & pause")));
    }

    @Test
    public void testTheWindowsTerminalQuotesTheArgumentsOtherwise() {
        List<String> commands = WindowsExternalTerminalService.createCommands(request(null, "echo", "%PATH%", ">", "out.txt"));

        assertTrue(commands.toString(), commands.stream().anyMatch(c -> c.contains("\"echo\" \"%PATH%\" \">\" \"out.txt\" & pause")));
    }

    private static String bash() {
        return new File("/bin/bash").canExecute() ? "/bin/bash" : "/usr/bin/bash";
    }
}
