/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.console;

import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.editor.FoldRegion;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The groups of DAP output fold in a console which has no editor yet as they come, as one whose component wasn't
 * created: the console creates its editor for them (#2167). A disposed console creates none.
 */
public class DAPConsoleViewOutputGroupTest extends BasePlatformTestCase {

    public void testAGroupThatComesBeforeTheConsoleHasAnEditorIsFolded() {
        var console = new DAPConsoleView(getProject(), GlobalSearchScope.allScope(getProject()), false, false);
        Disposer.register(getTestRootDisposable(), console);
        assertNull("the console has no editor before its component is created", console.getEditor());
        var session = new Object();

        console.print("Group\n", ConsoleViewContentType.NORMAL_OUTPUT);
        console.startOutputGroup(session, true);
        console.print("  line\n", ConsoleViewContentType.NORMAL_OUTPUT);
        console.endOutputGroup(session);
        console.print("after\n", ConsoleViewContentType.NORMAL_OUTPUT);

        // As when the console is shown
        console.getComponent();
        console.flushDeferredText();
        var editor = console.getEditor();
        assertNotNull(editor);
        assertEquals("Group\n  line\nafter\n", editor.getDocument().getText());
        List<String> regions = Arrays.stream(editor.getFoldingModel().getAllFoldRegions())
                .filter(region -> "...".equals(region.getPlaceholderText()))
                .sorted(Comparator.comparingInt(FoldRegion::getStartOffset))
                .map(region -> (region.isExpanded() ? "expanded:" : "collapsed:")
                        + editor.getDocument().getText(region.getTextRange()))
                .toList();
        assertEquals(List.of("collapsed:\n  line"), regions);
    }

    public void testAGroupThatComesOnceTheConsoleIsDisposedDoesNotCreateItsEditor() {
        var console = new DAPConsoleView(getProject(), GlobalSearchScope.allScope(getProject()), false, false);
        Disposer.register(getTestRootDisposable(), console);
        var session = new Object();
        // As once the tab of the debug session's console is closed
        Disposer.dispose(console);

        console.startOutputGroup(session, true);
        console.endOutputGroup(session);

        assertNull("a disposed console must not create its editor again", console.getEditor());
    }
}
