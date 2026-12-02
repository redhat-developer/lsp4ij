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
package com.redhat.devtools.lsp4ij.dap.runInTerminal.integrated;

import org.junit.Test;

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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;

/**
 * The integrated terminal gives the arguments of a 'runInTerminal' request which says argsCanBeInterpretedByShell to
 * its shell as they are, and quotes them otherwise (#2170).
 */
public class RunInIntegratedTerminalCommandTest {

    // A shell command with a variable and a redirection, in one argument
    private static final String SHELL_COMMAND = "printf '%s' \"$" + VALUE_VARIABLE + "\" > " + OUTPUT_FILE;

    @Test
    public void testTheShellInterpretsTheArgumentsWhenTheDebugAdapterSaysSo() throws Exception {
        String command = new RunInIntegratedTerminalService().prepareCommandWithEnv(request(true, SHELL_COMMAND));

        assertEquals(VALUE, run("/bin/sh", command, newDirectory()));
    }

    @Test
    public void testTheProgramGetsEachArgumentAsItIsOtherwise() throws Exception {
        String command = new RunInIntegratedTerminalService().prepareCommandWithEnv(request(null, writeArguments(POSIX_WORDS)));

        assertEquals(written(POSIX_WORDS), run("/bin/sh", command, newDirectory()));
    }

    @Test
    public void testTheArgumentsAreQuotedForTheShellOfTheTerminal() {
        String[] args = {"my program", "it's"};

        assertEquals("'my program' 'it'\\''s'", RunInIntegratedTerminalService.formatCommandArguments(args, false, false));
        assertEquals("\"my program\" it's", RunInIntegratedTerminalService.formatCommandArguments(args, true, false));
        assertEquals("& 'my program' 'it''s'", RunInIntegratedTerminalService.formatCommandArguments(args, true, true));
    }

    @Test
    public void testTheArgumentsAreQuotedOtherwise() throws Exception {
        for (Boolean interpreted : new Boolean[]{null, false}) {
            String command = new RunInIntegratedTerminalService().prepareCommandWithEnv(request(interpreted, SHELL_COMMAND));

            assertNotEquals(SHELL_COMMAND, command);
            // The shell looks for a program whose name is the whole argument
            assertNull(run("/bin/sh", command, newDirectory()));
        }
    }
}
