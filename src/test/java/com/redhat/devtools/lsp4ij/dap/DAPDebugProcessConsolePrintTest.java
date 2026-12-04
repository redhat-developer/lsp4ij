/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.DefaultExecutionResult;
import com.intellij.execution.process.NopProcessHandler;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.console.DAPConsoleView;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.List;

/**
 * Verifies what the debug console prints of the process output of a debug adapter, and of the debug session's own
 * text: once a debug adapter talks over its process's stdio, the standard output of its process is the channel of the
 * DAP messages, which the console doesn't print in any piece (#2494), while its standard error, the system output and
 * the text of the debug session itself are printed; a debug adapter that talks over a socket keeps its standard output
 * in the console.
 */
public class DAPDebugProcessConsolePrintTest extends BasePlatformTestCase {

    private static final String JSON_RESULT = "{\"name\": \"value\"}\n";

    public void testAnEvaluationResultWhichIsAJsonObjectIsPrinted() throws IOException {
        var console = stdioConsole();

        DAPDebugProcess.printOnConsole(console, JSON_RESULT, ConsoleViewContentType.NORMAL_OUTPUT);

        assertEquals(JSON_RESULT, text(console));
    }

    public void testNoPieceOfTheStandardOutputOfAStdioDebugAdapterIsPrinted() throws IOException {
        // The pieces of the process output don't follow the DAP messages: a message larger than a read of the process
        // output, or one that a read cuts, comes in pieces which neither start nor end with a message (#2494)
        var console = stdioConsole();

        for (String piece : List.of(
                "Content-Length: 46153\r\n\r\n",
                "{\"seq\": 23, \"type\": \"response\", \"request_seq\": 11, \"success\": true, \"command\": \"variables\", ",
                "\"body\": {\"variables\": [{\"name\": \"value_000\", \"value\": \"'item-xxx'\"}]}}",
                "{\"seq\": 24, \"type\": \"event\"}Content-Length: 52\r\n\r\n{\"seq\": 25, \"type\": \"event\", \"event\": \"x\"}",
                "\n",
                "text outside of a DAP message\n")) {
            // How the console prints the process output
            console.print(piece, ConsoleViewContentType.NORMAL_OUTPUT);
        }

        assertEquals("", text(console));
    }

    public void testTheStandardErrorAndTheSystemOutputOfAStdioDebugAdapterArePrinted() throws IOException {
        var console = stdioConsole();

        console.print("python -m debugpy.adapter\n", ConsoleViewContentType.SYSTEM_OUTPUT);
        console.print("an error of the adapter\n", ConsoleViewContentType.ERROR_OUTPUT);

        assertEquals("python -m debugpy.adapter\nan error of the adapter\n", text(console));
    }

    public void testTheTextOfTheDebugSessionIsPrintedWithAStdioDebugAdapter() throws IOException {
        // LSP4IJ's own messages and the output of 'output' events, whatever their content type, are no process output
        var console = stdioConsole();

        DAPDebugProcess.printOnConsole(console, "program output", ConsoleViewContentType.LOG_INFO_OUTPUT);
        DAPDebugProcess.printOnConsole(console, "\n", ConsoleViewContentType.NORMAL_OUTPUT);
        DAPDebugProcess.printOnConsole(console, "Content-Length: 12\n", ConsoleViewContentType.NORMAL_OUTPUT);

        assertEquals("program output\nContent-Length: 12\n", text(console));
    }

    public void testTheDebugAdaptersOutputIsPrintedUntilItsTransportIsChosen() {
        // The DAP client reads the standard output of a stdio debug adapter only once its transport is chosen, and
        // sends the first DAP message then: what a debug adapter writes while it starts is its own output, as the line
        // from which the wait for a socket debug adapter takes its port
        var console = console();

        console.print("Debug server listening at 127.0.0.1:55125\n", ConsoleViewContentType.NORMAL_OUTPUT);

        assertEquals("Debug server listening at 127.0.0.1:55125\n", text(console));
    }

    public void testTheProcessOutputOfASocketDebugAdapterIsPrintedAsItIs() throws IOException {
        // 'dlv dap' talks over a socket, and the program it runs writes to Delve's own output, a line at a time:
        // fmt.Println("a"), fmt.Println(), fmt.Println("b") and fmt.Println(student{1, 2})
        var console = console();
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            DAPDebugProcess.getTransportStreams(new DefaultExecutionResult(console, new NopProcessHandler()),
                    server.getInetAddress().getHostAddress(), server.getLocalPort()).close();
        }

        for (String line : List.of("a\n", "\n", "b\n", "{1 2}\n")) {
            // How the console prints the process output
            console.print(line, ConsoleViewContentType.NORMAL_OUTPUT);
        }

        assertEquals("a\n\nb\n{1 2}\n", text(console));
    }

    private DAPConsoleView stdioConsole() throws IOException {
        var console = console();
        DAPDebugProcess.getTransportStreams(new DefaultExecutionResult(console, new NopProcessHandler()), null, null);
        return console;
    }

    private DAPConsoleView console() {
        var console = new DAPConsoleView(getProject(), GlobalSearchScope.allScope(getProject()), false, false);
        Disposer.register(getTestRootDisposable(), console);
        // The console's editor exists once its component does
        console.getComponent();
        return console;
    }

    private static String text(DAPConsoleView console) {
        console.flushDeferredText();
        return console.getEditor().getDocument().getText();
    }
}
