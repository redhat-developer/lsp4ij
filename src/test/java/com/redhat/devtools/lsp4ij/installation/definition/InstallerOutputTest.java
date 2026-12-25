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
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition;

import com.intellij.execution.ui.ConsoleViewContentType;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerOutput.PrintedText;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An installation keeps what it printed, whatever consoles it has, as Show Installer Output shows it (#2772).
 */
class InstallerOutputTest {

    @Test
    void whatTheInstallationPrintedIsKeptAsAConsoleShowsIt() {
        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);

        context.print("- Step: install", ConsoleViewContentType.LOG_INFO_OUTPUT);
        context.printProgress("50%");
        context.printError("failed");

        assertEquals(List.of(new PrintedText("- Step: install\n", ConsoleViewContentType.LOG_INFO_OUTPUT),
                new PrintedText("failed\n", ConsoleViewContentType.ERROR_OUTPUT)), context.getOutput().getPrinted());
    }

    @Test
    void clearClearsWhatWasKeptAsItClearsTheConsoles() {
        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        context.print("before");

        context.clear();
        context.print("after");

        assertEquals(List.of(new PrintedText("after\n", ConsoleViewContentType.NORMAL_OUTPUT)), context.getOutput().getPrinted());
    }

    @Test
    void onlyTheEndOfATextLongerThanAMegabyteIsKept() {
        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        context.print("before");

        context.print("x".repeat(InstallerOutput.MAX_LENGTH + 10) + "end");

        List<PrintedText> printed = context.getOutput().getPrinted();
        assertEquals(1, printed.size(), "the text before goes");
        assertEquals(InstallerOutput.MAX_LENGTH, printed.get(0).text().length());
        assertTrue(printed.get(0).text().endsWith("end\n"));
    }

    @Test
    void theOldestTextsGoFirstPastAMegabyte() {
        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        String line = "x".repeat(1023);
        int lines = InstallerOutput.MAX_LENGTH / 1024 + 10;
        for (int i = 0; i < lines; i++) {
            context.print(line);
        }
        context.print("last");

        List<PrintedText> printed = context.getOutput().getPrinted();
        int length = printed.stream().mapToInt(text -> text.text().length()).sum();
        assertTrue(length <= InstallerOutput.MAX_LENGTH, "kept " + length);
        assertEquals("last\n", printed.get(printed.size() - 1).text());
        assertTrue(printed.size() < lines, "the oldest went");
    }
}
