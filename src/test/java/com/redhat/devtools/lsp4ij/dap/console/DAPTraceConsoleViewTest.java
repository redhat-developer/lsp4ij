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
package com.redhat.devtools.lsp4ij.dap.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.console.actions.AutoFoldingAction;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

/**
 * The console of the tab "DAP Trace" (#2923) folds each message under its first line, and the debug console, which no
 * longer has the trace, folds nothing of what the program prints.
 */
public class DAPTraceConsoleViewTest extends BasePlatformTestCase {

    // As TracingMessageConsumer writes them, with the levels 'verbose' and 'messages'
    private static final String VERBOSE_REQUEST =
            "[Trace - 10:00:00] Sending request 'threads - (3)'.\nParams: {\n  \"a\": 1\n}\n\n\n";
    private static final String VERBOSE_RESPONSE =
            "[Trace - 10:00:01] Received response 'threads - (3)' in 5ms.\nNo response returned.\nError: {}\n\n\n";
    private static final String REQUEST = "[Trace - 10:00:00] Sending request 'threads - (3)'.\n";
    private static final String RESPONSE = "[Trace - 10:00:01] Received response 'threads - (3)' in 5ms.\n";

    public void testEachVerboseMessageFoldsUnderItsFirstLine() {
        var console = traceConsole();

        console.printTrace(VERBOSE_REQUEST, null);
        console.printTrace(VERBOSE_RESPONSE, null);

        assertEquals(VERBOSE_REQUEST + VERBOSE_RESPONSE, text(console));
        assertEquals(List.of("[Trace - 10:00:00] Sending request 'threads - (3)'.",
                "[Trace - 10:00:01] Received response 'threads - (3)' in 5ms."), collapsed(console));
    }

    public void testTheErrorOfAFailedResponseIsVisible() {
        var console = traceConsole();

        console.printTrace(VERBOSE_RESPONSE, "threads failed");
        console.printTrace(VERBOSE_REQUEST, null);

        assertEquals(VERBOSE_RESPONSE + "threads failed\n" + VERBOSE_REQUEST, text(console));
        assertVisible(console, "threads failed");
        assertEquals(2, collapsed(console).size());
    }

    public void testAMessageWithoutContentDoesNotFoldWhatFollows() {
        var console = traceConsole();

        console.printTrace(REQUEST, null);
        console.printTrace(RESPONSE, "threads failed\n");
        console.printTrace(REQUEST, null);

        assertEquals(REQUEST + RESPONSE + "threads failed\n" + REQUEST, text(console));
        assertEquals(List.of(), collapsed(console));
    }

    public void testAnErrorWithEmptyLinesIsVisible() {
        // As the one of debugpy: "Couldn't spawn debuggee: ...", an empty line, "Command line: ..."
        for (String error : List.of("first\n\nlast", "first\n\n\nlast", "first\nlast\n\n",
                "Error: first\n\n\nlast\n")) {
            for (String response : List.of(RESPONSE, VERBOSE_RESPONSE)) {
                var console = traceConsole();

                console.printTrace(response, error);

                String text = text(console);
                assertTrue(text, text.startsWith(response + error));
                assertVisible(console, "first");
                assertVisible(console, "last");
                assertEquals(text, response == RESPONSE ? 0 : 1, collapsed(console).size());
            }
        }
    }

    public void testATraceWithoutALineEndEndsItsLine() {
        var console = traceConsole();

        console.printTrace("Unknown message type: x", null);
        console.printTrace(REQUEST, null);

        assertEquals("Unknown message type: x\n" + REQUEST, text(console));
    }

    public void testMessagesStayExpandedOnceTheUserExpandedThem() {
        var console = traceConsole();
        console.printTrace(VERBOSE_REQUEST, null);
        text(console);
        var regions = console.getEditor().getFoldingModel();
        regions.runBatchFoldingOperation(() -> regions.getAllFoldRegions()[0].setExpanded(true));
        assertTrue(AutoFoldingAction.shouldLSPTracesBeExpanded(console.getEditor()));

        console.printTrace(VERBOSE_RESPONSE, null);
        text(console);

        assertEquals(2, regions.getAllFoldRegions().length);
        assertEquals(List.of(), collapsed(console));
    }

    public void testTheDebugConsoleFoldsNoOutputOfTheProgram() {
        // Before the trace had its own tab, the output after a trace without content was folded away with it
        var scope = GlobalSearchScope.allScope(getProject());
        var console = register(new DAPConsoleView(getProject(), scope, false, false));

        for (String line : List.of("[Trace - 10:00:00] a line of the program\n", "first\n", "second\n")) {
            console.printUnfiltered(line, ConsoleViewContentType.NORMAL_OUTPUT);
        }

        assertEquals("[Trace - 10:00:00] a line of the program\nfirst\nsecond\n", text(console));
        assertEquals(List.of(), collapsed(console));
    }

    private @NotNull DAPTraceConsoleView traceConsole() {
        return register(new DAPTraceConsoleView(getProject()));
    }

    private <T extends ConsoleViewImpl> @NotNull T register(@NotNull T console) {
        Disposer.register(getTestRootDisposable(), console);
        // The console's editor exists once its component does
        console.getComponent();
        return console;
    }

    private static @NotNull String text(@NotNull ConsoleViewImpl console) {
        console.flushDeferredText();
        return console.getEditor().getDocument().getText();
    }

    /**
     * Returns what the console shows in place of each of its collapsed regions.
     */
    private static @NotNull List<String> collapsed(@NotNull ConsoleViewImpl console) {
        return Arrays.stream(console.getEditor().getFoldingModel().getAllFoldRegions())
                .filter(region -> !region.isExpanded())
                .map(region -> region.getPlaceholderText())
                .toList();
    }

    private static void assertVisible(@NotNull ConsoleViewImpl console, @NotNull String line) {
        int offset = console.getEditor().getDocument().getText().indexOf(line);
        assertTrue(line, offset >= 0);
        assertFalse(line + " is folded away", console.getEditor().getFoldingModel().isOffsetCollapsed(offset));
    }
}
