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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.xdebugger.impl.actions.XDebuggerActions;
import com.intellij.xdebugger.impl.ui.tree.XDebuggerTree;
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeImpl;
import com.redhat.devtools.lsp4ij.dap.DAPDebuggerEditorsProvider;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import org.jetbrains.annotations.NotNull;

import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.END_REFERENCE;

/**
 * "View Memory" opens the Memory view of a value with a memory reference, which shows the bytes around it, a page of
 * 4 KiB read at a time as it shows them, and the unreadable ones as ?? (#2112).
 */
public class DAPMemoryViewSessionTest extends DAPMemorySessionTestCase {

    public void testViewMemoryShowsForAValueWithAMemoryReference() throws Exception {
        debug(true, true);

        assertTrue("buf has a memory reference", viewMemory(variable("buf")).getPresentation().isEnabledAndVisible());
        assertFalse("len has none", viewMemory(variable("len")).getPresentation().isEnabledAndVisible());
        assertTrue("an evaluated expression", viewMemory(evaluate("buf")).getPresentation().isEnabledAndVisible());
    }

    public void testViewMemoryIsHiddenWhenTheDebugAdapterDoesNotReadMemory() throws Exception {
        debug(false, false);

        assertFalse(viewMemory(variable("buf")).getPresentation().isEnabledAndVisible());
    }

    public void testViewMemoryOpensOneTabPerMemoryReference() throws Exception {
        debug(true, true);
        var action = ActionManager.getInstance().getAction("DAP.ViewMemory");

        action.actionPerformed(viewMemory(variable("buf")));
        action.actionPerformed(viewMemory(variable("buf")));

        var files = Arrays.stream(FileEditorManager.getInstance(getProject()).getOpenFiles())
                .filter(DAPMemoryFile.class::isInstance)
                .map(DAPMemoryFile.class::cast)
                .toList();
        assertSize(1, files);
        assertEquals(BUF_REFERENCE, files.get(0).getMemoryReference());
        assertEquals("buf · " + BUF_REFERENCE, files.get(0).getName());
    }

    public void testTheViewShowsTheBytesAroundTheMemoryReference() throws Exception {
        debug(true, true);
        var model = open(BUF_REFERENCE);
        int row = model.getReferenceRow();

        assertEquals(List.of(
                        "00007FFEEFBFF590  0D 00 00 00 00 00 00 00  A0 F5 BF EF FE 7F 00 00  ................",
                        "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 77  6F 72 6C 64 21 00 00 00  Hello, world!...",
                        "00007FFEEFBFF5B0  00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00  ................"),
                rows(model, row - 1, row + 1));
    }

    public void testThePagesAreReadAsTheViewShowsThem() throws Exception {
        debug(true, true);
        var model = open(BUF_REFERENCE);
        int row = model.getReferenceRow();

        // The row before that of buf is in the page before its own
        rows(model, row - 1, row + 1);

        assertEquals(List.of(BUF_REFERENCE + " 0 4096", BUF_REFERENCE + " -4096 4096"), server.getReads().stream()
                .map(read -> read.getMemoryReference() + " " + read.getOffset() + " " + read.getCount())
                .toList());
    }

    public void testTheBytesPastTheReadableMemoryAreUnreadable() throws Exception {
        debug(true, true);
        var model = open(END_REFERENCE);
        int row = model.getReferenceRow();

        assertEquals(List.of(
                        "00007FFEEFBFFFF0  00 00 00 00 00 00 00 00  00 00 00 00 00 00 00 00  ................",
                        "00007FFEEFC00000  ?? ?? ?? ?? ?? ?? ?? ??  ?? ?? ?? ?? ?? ?? ?? ??  ????????????????"),
                rows(model, row - 1, row));
    }

    public void testTheBytesBeforeAnAddressOfZeroShowTheirOffset() throws Exception {
        debug(true, true);
        // As vscode-js-debug numbers the bytes of a buffer from 0
        var model = open(MemoryServer.reference(MemoryServer.BASE));
        model.setReferenceAddress(BigInteger.ZERO);
        int row = model.getReferenceRow();

        assertTrue(model.getRowText(row - 1), model.getRowText(row - 1).startsWith("-0x0010 "));
        assertTrue(model.getRowText(row), model.getRowText(row).startsWith("0000000000000000 "));
    }

    /**
     * Opens the Memory view of the given memory reference, and returns its rows once it shows the memory reference.
     */
    private @NotNull MemoryTableModel open(@NotNull String memoryReference) {
        var file = DAPMemoryFile.open(getProject(), client(), "buf", memoryReference);
        var editor = new DAPMemoryFileEditor(file);
        Disposer.register(getTestRootDisposable(), editor);
        await("the row of the memory reference", editor.getReferenceShown());
        return editor.getModel();
    }

    /**
     * Returns the given rows as text, once their bytes are read.
     */
    private @NotNull List<String> rows(@NotNull MemoryTableModel model, int first, int last) {
        for (int row = first; row <= last; row++) {
            int read = row;
            await("the bytes of the row " + row, () -> model.isRead(read));
        }
        return IntStream.rangeClosed(first, last).mapToObj(model::getRowText).toList();
    }

    /**
     * Updates "View Memory" with the given value selected in the Variables view, and returns its event.
     */
    private @NotNull AnActionEvent viewMemory(@NotNull DAPValue value) {
        var tree = new XDebuggerTree(getProject(), new DAPDebuggerEditorsProvider(null, null), null,
                XDebuggerActions.VARIABLES_TREE_POPUP_GROUP, null);
        Disposer.register(getTestRootDisposable(), tree);
        var node = new XValueNodeImpl(tree, null, value.getName(), value);
        var action = ActionManager.getInstance().getAction("DAP.ViewMemory");
        var event = TestActionEvent.createTestEvent(action, SimpleDataContext.builder()
                .add(XDebuggerTree.SELECTED_NODES, List.of(node))
                .add(CommonDataKeys.PROJECT, getProject())
                .build());
        action.update(event);
        return event;
    }
}
