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

import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import org.jetbrains.annotations.NotNull;

import javax.swing.JTextField;
import java.math.BigInteger;
import java.util.Base64;
import java.util.List;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_ASCII_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_HEX_COLUMN;

/**
 * A byte typed in the Memory view, in hexadecimal or in ASCII, is written with 'writeMemory', all of it or nothing;
 * the view then reads it again, and a byte that the debug adapter refuses shows its error. The view is read-only when
 * the debug adapter doesn't write memory, and while the program runs (#2112).
 */
public class DAPMemoryEditingSessionTest extends DAPMemorySessionTestCase {

    private static final String BUF_ROW = "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 77  6F 72 6C 64 21 00 00 00  Hello, world!...";
    private static final String BUF_ROW_WRITTEN = "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 57  6F 72 6C 64 21 00 00 00  Hello, World!...";

    public void testAByteTypedInHexadecimalIsWritten() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        assertTrue(model.isCellEditable(row, FIRST_HEX_COLUMN + 7));

        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);

        await("the byte read again after its write", () -> BUF_ROW_WRITTEN.equals(model.getRowText(row)));
        assertTrue(model.isChanged(row, FIRST_HEX_COLUMN + 7));
        var write = server.getWrites().get(0);
        assertEquals(BUF_REFERENCE, write.getMemoryReference());
        assertEquals(Integer.valueOf(7), write.getOffset());
        assertEquals(Base64.getEncoder().encodeToString(new byte[]{'W'}), write.getData());
        assertEquals(Boolean.FALSE, write.getAllowPartial());
        // As the Variables view shows it, which asks for it again
        assertEquals("\"Hello, World!\"", variable("buf").getVariable().getValue());
    }

    public void testABytesWriteIsSentOnceTheDebugAdapterAnsweredTheOneBefore() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        server.holdWrites();

        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);
        model.setValueAt("4A", row, FIRST_HEX_COLUMN);
        await("the first write", () -> server.getHeldWrites() == 1);
        server.answerHeldWrites();

        await("both writes", () -> editor.getWritten().size() == 2);
        assertEquals("the second write came once the first was answered", 0, server.getWritesWhileHeld());
        assertEquals(List.of(7, 0), server.getWrites().stream().map(write -> write.getOffset()).toList());
        await("the bytes read again", () -> "00007FFEEFBFF5A0  4A 65 6C 6C 6F 2C 20 57  6F 72 6C 64 21 00 00 00  Jello, World!..."
                .equals(model.getRowText(row)));
    }

    public void testAByteTypedBeforeTheProgramRunsIsNotWrittenOnceItRuns() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        server.holdWrites();
        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);
        // Queued after the first write, which the debug adapter answers only once the program runs
        model.setValueAt("4A", row, FIRST_HEX_COLUMN);
        await("the first write", () -> server.getHeldWrites() == 1);

        server.run();
        await("the view greys out", model::isRunning);
        server.answerHeldWrites();

        await("both writes done", () -> editor.getWritten().size() == 2);
        assertEquals("the program may have freed or reused the memory since", 1, server.getWrites().size());
        assertTrue(editor.getStatusText(), editor.getStatusText().contains(DAPBundle.message("dap.memory.write.stale")));
    }

    public void testACharacterTypedInAsciiIsWritten() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);

        model.setValueAt("W", row, FIRST_ASCII_COLUMN + 7);

        await("the byte read again after its write", () -> BUF_ROW_WRITTEN.equals(model.getRowText(row)));
        assertSize(1, server.getWrites());
    }

    public void testWhatIsNotAByteIsNotWritten() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);

        model.setValueAt("ZZ", row, FIRST_HEX_COLUMN + 7);
        model.setValueAt("123", row, FIRST_HEX_COLUMN + 7);
        model.setValueAt("WW", row, FIRST_ASCII_COLUMN + 7);
        model.setValueAt("é", row, FIRST_ASCII_COLUMN + 7);
        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);

        await("the write of the byte", () -> editor.getWritten().contains(7));
        assertSize(1, server.getWrites());
        // The cell editor refuses it, and stays, once the bytes are read again after the write
        assertEquals(List.of(BUF_ROW_WRITTEN), rows(model, row, row));
        var table = editor.getTable();
        assertTrue(table.editCellAt(row, FIRST_HEX_COLUMN + 6));
        ((JTextField) table.getEditorComponent()).setText("ZZ");
        assertFalse(table.getCellEditor().stopCellEditing());
        assertTrue(table.isEditing());
        table.getCellEditor().cancelCellEditing();
    }

    public void testAByteThatTheDebugAdapterRefusesShowsItsError() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        server.refuseWrites();

        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);

        await("the refused write", () -> editor.getWritten().contains(7));
        assertEquals(DAPBundle.message("dap.memory.write.failed", "Cannot access memory at address " + MemoryServer.reference(BUF + 7)),
                editor.getStatusText());
        assertEquals(List.of(BUF_ROW), rows(model, row, row));
    }

    public void testTheViewIsReadOnlyWhenTheDebugAdapterDoesNotWriteMemory() throws Exception {
        debug(true, false);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);

        assertFalse(model.isCellEditable(row, FIRST_HEX_COLUMN + 7));
        assertEquals(DAPBundle.message("dap.memory.read.only"), editor.getReadOnlyText());
        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);
        assertEmpty(server.getWrites());
    }

    public void testNothingCanBeTypedWhileTheProgramRuns() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        assertEquals("", editor.getReadOnlyText());

        server.run();

        await("the view greys out", model::isRunning);
        assertFalse(model.isCellEditable(row, FIRST_HEX_COLUMN + 7));

        server.stop();

        await("the bytes at the stop", () -> editable(model, row));
    }

    public void testAByteTypedOnceTheProgramResumedIsNotWrittenAlsoBeforeTheViewIsTold() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        var client = client();
        int epoch = client.getExecutionEpoch();

        // The debug adapter resumes the program, which the view is told on the EDT, after the byte is typed
        server.run();
        awaitWithoutDispatching("the run of the program", () -> client.getExecutionEpoch() != epoch);
        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);

        // Refused, as stale: the view then says so, or that the program runs, as it is told after
        await("the refused write", () -> editor.getWritten().contains(7));
        assertEmpty("the program may have freed or reused the memory since", server.getWrites());
    }

    public void testNothingCanBeTypedAtAStopUntilTheRowsHaveTheAddressOfTheMemoryReferenceAtTheStop() throws Exception {
        debug(true, true);
        // A memory reference that stays valid, but which the debug adapter reads at another address at the next stop
        var editor = openView("buf");
        var model = editor.getModel();
        // A row of the page before the memory reference
        int row = model.getReferenceRow() - 2;
        await("the row read", () -> editable(model, row));
        server.moveBufTo(BUF + 0x23);
        server.holdReadsOf("buf", 0);

        server.step(BUF + 7, new byte[]{'W'});

        await("the read of the memory reference at the stop", () -> server.getHeldReads() == 1);
        await("the row read at the stop", () -> {
            model.getRowText(row);
            return model.isRead(row);
        });
        assertFalse("the rows have the address of the stop before", model.isCellEditable(row, FIRST_HEX_COLUMN + 7));
        server.answerHeldReads();
        await("the new address of the memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
        await("the bytes can be typed", () -> editable(model, row));
        // The row, 3 bytes earlier with the new address, which is 3 bytes past a row
        assertEquals(String.format("%016X ", BUF), model.getRowText(row).substring(0, 17));
    }

    public void testTheTypingOfAByteIsCancelledWhenTheProgramRuns() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        var table = editor.getTable();
        int row = model.getReferenceRow();
        await("the row read", () -> editable(model, row));
        assertTrue(table.editCellAt(row, FIRST_HEX_COLUMN + 7));
        ((JTextField) table.getEditorComponent()).setText("57");

        server.run();

        await("the view greys out", model::isRunning);
        assertFalse("the byte would be written at another stop, or not at all", table.isEditing());
        server.stop();
        await("the bytes at the stop", () -> editable(model, row));
        assertEmpty(server.getWrites());
    }

    public void testAWriteAnsweredOnceTheProgramRanLeavesTheViewGreyedOut() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        await("the row read", () -> editable(model, row));
        server.holdWrites();
        model.setValueAt("57", row, FIRST_HEX_COLUMN + 7);
        await("the write", () -> server.getHeldWrites() == 1);

        server.run();
        await("the view greys out", model::isRunning);
        server.answerHeldWrites();

        await("the write done", () -> editor.getWritten().contains(7));
        assertEquals(DAPBundle.message("dap.memory.running"), editor.getStatusText());
    }

    public void testACellLeftAsItIsIsNotWrittenButWhatIsTypedIs() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        var table = editor.getTable();
        int row = model.getReferenceRow();
        await("the row read", () -> editable(model, row));
        // buf[13] is 0, which its ASCII cell shows as '.'
        assertEquals(".", model.getValueAt(row, FIRST_ASCII_COLUMN + 13));

        assertTrue(table.editCellAt(row, FIRST_ASCII_COLUMN + 13));
        assertTrue(table.getCellEditor().stopCellEditing());
        assertTrue(table.editCellAt(row, FIRST_ASCII_COLUMN + 13));
        // As typing does, over the text which the cell editor selects: JBTextField.setText ignores the same text
        ((JTextField) table.getEditorComponent()).replaceSelection(".");
        assertTrue(table.getCellEditor().stopCellEditing());

        await("the write of the '.' typed", () -> editor.getWritten().contains(13));
        assertEquals("the cell left as it was isn't written", 1, server.getWrites().size());
        assertEquals(Base64.getEncoder().encodeToString(new byte[]{'.'}), server.getWrites().get(0).getData());
    }

    private static boolean editable(@NotNull MemoryTableModel model, int row) {
        model.getRowText(row);
        return model.isCellEditable(row, FIRST_HEX_COLUMN + 7);
    }
}
