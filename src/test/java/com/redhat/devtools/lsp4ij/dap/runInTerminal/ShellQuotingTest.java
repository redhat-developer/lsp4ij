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
package com.redhat.devtools.lsp4ij.dap.runInTerminal;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.util.SystemInfo;
import org.junit.Assume;
import org.junit.Test;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.UnaryOperator;

import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.OUTPUT_FILE;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.POSIX_WORDS;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.newDirectory;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.run;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.runAsInput;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.writeArguments;
import static com.redhat.devtools.lsp4ij.dap.runInTerminal.ShellCommands.written;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;

/**
 * The shell of a terminal gives the program each argument of a 'runInTerminal' request as it is, once quoted, as in
 * VS Code: sh, bash and zsh, cmd.exe and PowerShell.
 */
public class ShellQuotingTest {

    private static final String[] POSIX_SHELLS = {"/bin/sh", "/bin/bash", "/bin/zsh"};

    // Words which cmd.exe would interpret, or which the program would split
    private static final List<String> CMD_WORDS = List.of("a b", "it's", "say \"hi\"", "\"", "a&b", "a & b", "a|b", "x>y",
            "^caret", "(paren)", "trailing\\", "C:\\my dir\\", "a\\\"b", "", "-dash", "$HOME", "semi;colon");

    // Words which PowerShell would interpret; Windows PowerShell 5.1 passes neither a quote, a final backslash with a
    // space nor an empty word to a program as it is
    private static final List<String> POWERSHELL_WORDS = List.of("a b", "it's", "$HOME", "$(cmd)", "a;b", "a&b",
            "x>y", "(paren)", "@at", "-dash", "{brace}", "a|b", "`tick", "#hash");

    @Test
    public void testThePosixShellsGiveTheProgramEachArgumentAsItIs() throws Exception {
        Assume.assumeFalse("a POSIX shell", SystemInfo.isWindows);
        String command = ShellQuoting.join(writeArguments(POSIX_WORDS), ShellQuoting::posix);
        for (String shell : POSIX_SHELLS) {
            if (new File(shell).canExecute()) {
                assertEquals(shell + " " + command, written(POSIX_WORDS), run(shell, command, newDirectory()));
            }
        }
    }

    @Test
    public void testAProgramGetsEachArgumentAsItIsFromAPosixShell() throws Exception {
        Assume.assumeFalse("a POSIX shell", SystemInfo.isWindows);
        // As the tests of cmd.exe and PowerShell, with a Java program which writes its arguments
        String command = argsWriter(POSIX_WORDS, ShellQuoting::posix);

        var output = runAsInput(List.of("/bin/sh"), command, newDirectory());

        assertEquals(command + "\n" + output.shellOutput(), written(POSIX_WORDS), output.written());
    }

    @Test
    public void testARedirectionAloneStaysOne() throws Exception {
        String command = ShellQuoting.join(new String[]{"printf", "%s", "a b", ">", OUTPUT_FILE}, ShellQuoting::posix);

        assertEquals("a b", run("/bin/sh", command, newDirectory()));
    }

    @Test
    public void testCmdGivesTheProgramEachArgumentAsItIs() throws Exception {
        Assume.assumeTrue("Windows", SystemInfo.isWindows);
        String command = argsWriter(CMD_WORDS, ShellQuoting::cmd);

        var output = runAsInput(List.of("cmd.exe", "/d", "/q"), command, newDirectory());

        assertEquals(command + "\n" + output.shellOutput(), written(CMD_WORDS), output.written());
    }

    @Test
    public void testPowerShellGivesTheProgramEachArgumentAsItIs() throws Exception {
        Assume.assumeTrue("Windows", SystemInfo.isWindows);
        // As the integrated terminal, with the call operator
        String command = "& " + argsWriter(POWERSHELL_WORDS, ShellQuoting::powerShell);

        var output = runAsInput(List.of("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "-"),
                command, newDirectory());

        assertEquals(command + "\n" + output.shellOutput(), written(POWERSHELL_WORDS), output.written());
    }

    @Test
    public void testTheWordsAreQuotedForCmd() {
        assertEquals("a^&b^|c", ShellQuoting.cmd("a&b|c"));
        assertEquals("\"a & b\"", ShellQuoting.cmd("a & b"));
        assertEquals("\"say \"\"hi\"\"\"", ShellQuoting.cmd("say \"hi\""));
        // The backslashes before the closing quote are doubled, and those before another stay
        assertEquals("\"C:\\my dir\\\\\"", ShellQuoting.cmd("C:\\my dir\\"));
        assertEquals("\"\"", ShellQuoting.cmd(""));
    }

    @Test
    public void testTheWordsAreQuotedForPowerShell() {
        assertEquals("'it''s'", ShellQuoting.powerShell("it's"));
        // PowerShell also reads the typographic single quotes as quotes
        assertEquals("'it\u2019\u2019s'", ShellQuoting.powerShell("it\u2019s"));
        assertEquals("'$HOME'", ShellQuoting.powerShell("$HOME"));
    }

    /**
     * Returns the command which runs {@link ArgsWriter} with the given words, quoted with the given function.
     */
    private static String argsWriter(List<String> words, UnaryOperator<String> quote) {
        // The directory of the test classes; the test class loader gives ArgsWriter no code source location
        String classes = PathManager.getJarPathForClass(ArgsWriter.class);
        assertNotNull("the directory of " + ArgsWriter.class.getName(), classes);
        List<String> args = new ArrayList<>(Arrays.asList(
                Path.of(System.getProperty("java.home"), "bin", SystemInfo.isWindows ? "java.exe" : "java").toString(),
                "-cp", classes,
                ArgsWriter.class.getName()));
        args.addAll(words);
        return ShellQuoting.join(args.toArray(String[]::new), quote);
    }
}
