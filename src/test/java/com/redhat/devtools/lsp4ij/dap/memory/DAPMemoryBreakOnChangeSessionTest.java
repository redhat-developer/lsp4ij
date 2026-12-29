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

import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.xdebugger.XDebuggerManager;
import com.redhat.devtools.lsp4ij.dap.breakpoints.DAPDataBreakpointType;
import com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.ByteRange;
import org.eclipse.lsp4j.debug.DataBreakpointAccessType;
import org.jetbrains.annotations.NotNull;

import java.math.BigInteger;
import java.util.stream.IntStream;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.reference;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.ADDRESS_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_ASCII_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_HEX_COLUMN;

/**
 * 'Break on Change' of the Memory view adds a data breakpoint on the selected bytes, when the debug adapter supports
 * it (#2952).
 */
public class DAPMemoryBreakOnChangeSessionTest extends DAPMemorySessionTestCase {

    public void testADataBreakpointIsAddedOnTheSelectedBytes() throws Exception {
        debug(new MemoryServer(true, false, true));
        var editor = openView(BUF_REFERENCE);
        select(editor, editor.getModel().getReferenceRow(), FIRST_HEX_COLUMN + 7, FIRST_HEX_COLUMN + 10);

        var event = update(editor);
        assertTrue(event.getPresentation().isEnabledAndVisible());
        assertEquals("Break on Change of 4 Bytes", event.getPresentation().getText());
        editor.getBreakOnChangeAction().actionPerformed(event);

        await("the data breakpoint", () -> server.getDataBreakpoints().size() == 1);
        var info = server.getDataBreakpointInfos().get(0);
        assertEquals(reference(BUF + 7), info.getName());
        assertEquals(Boolean.TRUE, info.getAsAddress());
        assertEquals(Integer.valueOf(4), info.getBytes());
        assertNull(info.getVariablesReference());
        var sent = server.getDataBreakpoints().get(0);
        assertEquals(reference(BUF + 7) + "/4", sent.getDataId());
        assertEquals(DataBreakpointAccessType.WRITE, sent.getAccessType());
        var breakpoint = XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .getBreakpoints(DAPDataBreakpointType.class).iterator().next();
        assertEquals("4 bytes at " + reference(BUF + 7), breakpoint.getProperties().getDescription());
    }

    public void testTheActionNeedsARangeOfMemoryWhileTheProgramIsStopped() throws Exception {
        debug(new MemoryServer(true, false, true));
        var editor = openView(BUF_REFERENCE);
        int row = editor.getModel().getReferenceRow();

        select(editor, row, ADDRESS_COLUMN, ADDRESS_COLUMN);
        assertFalse("an address is no byte", update(editor).getPresentation().isEnabled());
        select(editor, row, FIRST_ASCII_COLUMN, FIRST_ASCII_COLUMN);
        assertEquals("Break on Change of 1 Byte", update(editor).getPresentation().getText());
        assertTrue(update(editor).getPresentation().isEnabled());

        server.run();
        await("the view greys out", editor.getModel()::isRunning);
        assertFalse("the program runs", update(editor).getPresentation().isEnabled());
    }

    public void testTheActionWaitsForTheAddressOfTheMemoryReferenceAtTheStop() throws Exception {
        debug(new MemoryServer(true, false, true));
        // A memory reference that stays valid, but which the debug adapter reads at another address at the next stop
        var editor = openView("buf");
        var model = editor.getModel();
        select(editor, model.getReferenceRow(), FIRST_HEX_COLUMN, FIRST_HEX_COLUMN + 1);
        assertTrue(update(editor).getPresentation().isEnabled());
        server.moveBufTo(BUF + 0x23);
        server.holdReadsOf("buf", 0);

        server.step(BUF + 7, new byte[]{'W'});

        await("the read of the memory reference at the stop", () -> server.getHeldReads() == 1);
        assertFalse("the rows have the address of the stop before", update(editor).getPresentation().isEnabled());
        server.answerHeldReads();
        await("the new address of the memory reference",
                () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
        // 'buf' starts at the 4th byte of its row now
        select(editor, model.getReferenceRow(), FIRST_HEX_COLUMN + 3, FIRST_HEX_COLUMN + 4);
        var event = update(editor);
        assertTrue(event.getPresentation().isEnabled());
        editor.getBreakOnChangeAction().actionPerformed(event);
        await("the data breakpoint", () -> server.getDataBreakpoints().size() == 1);
        assertEquals(reference(BUF + 0x23), server.getDataBreakpointInfos().get(0).getName());
    }

    public void testTheActionIsHiddenWhenTheDebugAdapterDoesNotWatchMemory() throws Exception {
        debug(true, false);
        var editor = openView(BUF_REFERENCE);
        select(editor, editor.getModel().getReferenceRow(), FIRST_HEX_COLUMN, FIRST_HEX_COLUMN);

        assertFalse(update(editor).getPresentation().isVisible());
    }

    public void testTheRangeOfTheSelectedCells() throws Exception {
        debug(true, false);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();
        int[] wholeRow = IntStream.range(ADDRESS_COLUMN, model.getColumnCount()).toArray();

        assertEquals(new ByteRange(2, 3), model.getByteRange(new int[]{row},
                new int[]{FIRST_HEX_COLUMN + 2, FIRST_HEX_COLUMN + 3, FIRST_HEX_COLUMN + 4}));
        assertEquals("the characters are the same bytes", new ByteRange(15, 1), model.getByteRange(new int[]{row},
                new int[]{FIRST_HEX_COLUMN + 15, FIRST_ASCII_COLUMN + 15}));
        assertEquals("from the last byte to the first character", new ByteRange(-16, 32),
                model.getByteRange(new int[]{row - 1, row}, wholeRow));
        assertNull("a gap", model.getByteRange(new int[]{row},
                new int[]{FIRST_HEX_COLUMN + 2, FIRST_HEX_COLUMN + 4}));
        assertNull("a part of each row", model.getByteRange(new int[]{row, row + 1},
                new int[]{FIRST_HEX_COLUMN + 2, FIRST_HEX_COLUMN + 3}));
        assertNull("rows with one between them", model.getByteRange(new int[]{row, row + 2}, wholeRow));
        assertNull("nothing", model.getByteRange(new int[0], new int[0]));
    }

    private static void select(@NotNull DAPMemoryFileEditor editor, int row, int firstColumn, int lastColumn) {
        editor.getTable().changeSelection(row, firstColumn, false, false);
        editor.getTable().changeSelection(row, lastColumn, false, true);
    }

    private static @NotNull AnActionEvent update(@NotNull DAPMemoryFileEditor editor) {
        var event = TestActionEvent.createTestEvent(editor.getBreakOnChangeAction());
        editor.getBreakOnChangeAction().update(event);
        return event;
    }
}
