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

import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XDebuggerUtil;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;

import java.math.BigInteger;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryServer.BUF_REFERENCE;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_ASCII_COLUMN;
import static com.redhat.devtools.lsp4ij.dap.memory.MemoryTableModel.FIRST_HEX_COLUMN;

/**
 * The Memory view stays right as the program runs and stops: it greys out while the program runs, reads again the
 * pages it shows at the next stop and marks the bytes that changed; a 'memory' or an 'invalidated' event reads them
 * again, and a read scrolled out of view is cancelled (#2112).
 */
public class DAPMemoryViewStaysCurrentSessionTest extends DAPMemorySessionTestCase {

    private static final String BUF_ROW = "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 77  6F 72 6C 64 21 00 00 00  Hello, world!...";
    private static final String BUF_ROW_AFTER_THE_STEP = "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 57  6F 72 6C 64 21 00 00 00  Hello, World!...";

    public void testAStepReadsTheShownBytesAgainAndMarksThoseThatChanged() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();
        assertEquals(List.of(BUF_ROW), rows(model, row, row));
        int reads = server.getReads().size();

        // buf[7] = 'W'
        server.step(BUF + 7, new byte[]{'W'});

        await("the bytes after the step", () -> BUF_ROW_AFTER_THE_STEP.equals(model.getRowText(row)));
        assertTrue(model.isChanged(row, FIRST_HEX_COLUMN + 7));
        assertTrue(model.isChanged(row, FIRST_ASCII_COLUMN + 7));
        assertFalse(model.isChanged(row, FIRST_HEX_COLUMN + 6));
        // Only the page that the view shows, once
        assertEquals(List.of(BUF_REFERENCE + " 0 4096"), readsAfter(reads));
    }

    public void testAMemoryReferenceWhichNoLongerReadsAtTheNextStopIsAskedForAgain() throws Exception {
        debug(true, true);
        // As vscode-js-debug, whose memory references are valid only until the program continues
        server.referencesPerStop();
        var buf = variable("buf");
        assertEquals("buf@1", buf.getVariable().getMemoryReference());
        var editor = openView("buf@1", buf.getExpression());
        var model = editor.getModel();
        int row = model.getReferenceRow();
        assertEquals(List.of(BUF_ROW), rows(model, row, row));

        server.step(BUF + 7, new byte[]{'W'});

        assertEquals("buf@2", await("the memory reference asked for again", editor.getReferenceAskedAgain()));
        await("the bytes after the step", () -> BUF_ROW_AFTER_THE_STEP.equals(model.getRowText(row)));
        assertTrue(model.isChanged(row, FIRST_HEX_COLUMN + 7));
        assertFalse(model.isChanged(row, FIRST_HEX_COLUMN + 6));
        assertEquals("", editor.getStatusText());
    }

    public void testAMemoryReferenceWhichNoLongerReadsWithoutAnExpressionSaysSo() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", null);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);

        server.step(BUF + 7, new byte[]{'W'});

        await("the lost memory", () -> DAPBundle.message("dap.memory.reference.lost").equals(editor.getStatusText()));
        assertFalse(editor.getReferenceAskedAgain().isDone());
    }

    public void testWhileTheProgramRunsTheViewGreysOutAndReadsNothing() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        int reads = server.getReads().size();

        server.run();

        await("the view greys out", model::isRunning);
        assertEquals(DAPBundle.message("dap.memory.running"), editor.getStatusText());
        // The bytes of the last stop, and no read, also of a page not read yet
        assertEquals(BUF_ROW, model.getRowText(row));
        assertEquals("", model.getValueAt(row - 1000, FIRST_HEX_COLUMN));
        assertEquals(List.of(), readsAfter(reads));

        server.stop();

        await("the bytes at the stop", () -> {
            model.getRowText(row);
            return !model.isRunning() && model.isRead(row);
        });
        assertEquals("", editor.getStatusText());
    }

    public void testAMemoryEventReadsAgainThePagesThatItNames() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();
        // And a row of the page before, which the event doesn't name
        int before = model.getRow(-MemoryPage.SIZE);
        rows(model, before, before);
        rows(model, row, row);
        int reads = server.getReads().size();
        // As after a 'setVariable' which changed buf
        server.put(BUF + 7, new byte[]{'W'});

        // The memory of another memory reference first, which the view doesn't read again
        server.sendMemoryEvent(MemoryServer.reference(BUF + 0x10000), 0, 16);
        server.sendMemoryEvent(BUF_REFERENCE, 7, 1);

        await("the bytes after the memory event", () -> BUF_ROW_AFTER_THE_STEP.equals(model.getRowText(row)));
        assertTrue(model.isChanged(row, FIRST_HEX_COLUMN + 7));
        assertTrue("the page before isn't read again", model.isRead(before));
        assertEquals(List.of(BUF_REFERENCE + " 0 4096"), readsAfter(reads));
    }

    public void testAnInvalidatedEventOfAllTheAreasReadsTheMemoryAgain() throws Exception {
        debug(true, true);
        var model = openView(BUF_REFERENCE).getModel();
        int row = model.getReferenceRow();
        int before = model.getRow(-MemoryPage.SIZE);
        rows(model, before, before);
        rows(model, row, row);
        int reads = server.getReads().size();
        server.put(BUF + 7, new byte[]{'W'});
        // The variables only first, which don't name memory, then a memory event, which the view is told after it
        server.sendInvalidated("variables");
        server.sendMemoryEvent(BUF_REFERENCE, 7, 1);
        await("the bytes after the memory event", () -> BUF_ROW_AFTER_THE_STEP.equals(model.getRowText(row)));
        assertTrue("the variables don't name memory", model.isRead(before));

        server.sendInvalidated();

        await("the page before read again", () -> {
            model.getRowText(before);
            return readsAfter(reads).contains(BUF_REFERENCE + " -4096 4096");
        });
    }

    public void testAReadScrolledOutOfViewIsCancelled() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        int row = model.getReferenceRow();
        rows(model, row, row);
        server.holdReads();
        // A row of the next page, which the debug adapter is slow to read
        int far = model.getRow(5000);
        model.getRowText(far);
        await("the read of the next page", () -> server.getReads().size() == 2);
        int readId = server.getReadIds().get(1);

        editor.showRows(row - 10, row + 10);

        await("the cancel of the read", () -> server.getCancels().contains(readId));
        assertFalse(model.isRead(far));
    }

    public void testTheViewSaysWhenTheSessionEnded() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);

        session.stop();

        await("the end of the session", () -> DAPBundle.message("dap.memory.ended").equals(editor.getStatusText()));
        assertTrue(editor.getModel().isRunning());
    }

    public void testAMemoryReferenceIsAskedForAgainInTheFunctionWhereItWasEvaluated() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());

        // The next stop is in a helper that main calls, which has a 'buf' of its own
        server.setFrames("helper", "main");
        server.step(BUF + 7, new byte[]{'W'});

        assertEquals("main's buf, not the helper's", "buf@2",
                await("the memory reference asked for again", editor.getReferenceAskedAgain()));
    }

    public void testAMemoryReferenceWhoseFunctionIsNoLongerOnTheStackIsLost() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());

        // As a stop in a function that main no longer calls, which has a 'buf' of its own
        server.setFrames("helper");
        server.step(BUF + 7, new byte[]{'W'});

        await("the lost memory", () -> DAPBundle.message("dap.memory.reference.lost").equals(editor.getStatusText()));
        assertFalse(editor.getReferenceAskedAgain().isDone());
    }

    public void testAMemoryReferenceWhoseFunctionIsOnTheStackMoreThanOnceIsLost() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());

        // A recursion: main calls itself, and the 'buf' of each call is another one
        server.setFrames("main", "main");
        server.step(BUF + 7, new byte[]{'W'});

        await("the lost memory", () -> DAPBundle.message("dap.memory.reference.lost").equals(editor.getStatusText()));
        assertFalse(editor.getReferenceAskedAgain().isDone());
    }

    public void testUntilTheMemoryReferenceAskedForAgainGivesItsAddressTheRowsShowTheOffsetsFromIt() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());
        var model = editor.getModel();
        server.moveBufTo(BUF + 0x23);
        // The page of the memory reference of the next stop, which gives its address, comes last
        server.holdReadsOf("buf@2", 0);

        server.step(BUF + 7, new byte[]{'W'});

        await("the memory reference asked for again", editor.getReferenceAskedAgain());
        await("the read of its page", () -> server.getHeldReads() > 0);
        assertNull("the address of the memory reference before isn't shown", model.getReferenceAddress());
        // A row of the page before the memory reference, which reads meanwhile
        int row = model.getReferenceRow() - 2;
        await("the page before", () -> {
            model.getRowText(row);
            return model.isRead(row);
        });
        assertTrue(model.getRowText(row), model.getRowText(row).startsWith("-0x0020 "));

        server.answerHeldReads();

        await("the address of the new memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
    }

    public void testAMemoryReferenceWhoseAddressChangesAtAStopLabelsAndAlignsTheRowsWithItsNewAddress() throws Exception {
        debug(true, true);
        // A memory reference that stays valid, but which the debug adapter reads at another address at the next stop
        var editor = openView("buf");
        var model = editor.getModel();
        assertEquals(BigInteger.valueOf(BUF), model.getReferenceAddress());

        server.moveBufTo(BUF + 0x23);
        server.step(BUF + 7, new byte[]{'W'});

        await("the new address of the memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
        int row = model.getReferenceRow();
        assertTrue(model.getRowText(row), model.getRowText(row).startsWith(String.format("%016X ", BUF + 0x20)));
        assertEquals(row, editor.getTable().getSelectedRow());
        assertEquals("the byte of the memory reference", FIRST_HEX_COLUMN + 3, editor.getTable().getSelectedColumn());
        assertEquals("the memory reference still reads", "", editor.getStatusText());
    }

    public void testAViewWhichOpensWhileTheProgramRunsReadsNothingUntilItStops() throws Exception {
        debug(true, true);
        var client = client();
        server.run();
        await("the program runs", () -> session.getSuspendContext() == null);
        int reads = server.getReads().size();

        // As Go to Address answered just before the program ran
        var file = DAPMemoryFile.open(getProject(), client, "buf", BUF_REFERENCE, null, null);
        var editor = new DAPMemoryFileEditor(getProject(), file);
        Disposer.register(getTestRootDisposable(), editor);

        assertTrue(editor.getModel().isRunning());
        assertEquals(DAPBundle.message("dap.memory.running"), editor.getStatusText());
        assertEquals(reads, server.getReads().size());

        server.stop();

        await("the row of the memory reference", editor.getReferenceShown());
        assertFalse(editor.getModel().isRunning());
    }

    public void testAViewWhichOpensOnceTheSessionEndedReadsNothing() throws Exception {
        debug(true, true);
        var client = client();
        session.stop();
        await("the end of the session", session::isStopped);
        int reads = server.getReads().size();

        var file = DAPMemoryFile.open(getProject(), client, "buf", BUF_REFERENCE, null, null);
        var editor = new DAPMemoryFileEditor(getProject(), file);
        Disposer.register(getTestRootDisposable(), editor);

        assertTrue(editor.getModel().isRunning());
        assertEquals(DAPBundle.message("dap.memory.ended"), editor.getStatusText());
        assertEquals(reads, server.getReads().size());
    }

    public void testTheAnswerOfAnEarlierStopToAskingForTheMemoryReferenceAgainIsDropped() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());
        var file = (DAPMemoryFile) editor.getFile();
        server.holdEvaluations();

        // Two stops, at each of which the view asks for 'buf' again, before the debug adapter answers
        server.step(BUF + 7, new byte[]{'W'});
        await("buf asked for at the second stop", () -> server.getHeldEvaluations() == 1);
        server.step(BUF + 8, new byte[]{'O'});
        await("buf asked for at the third stop", () -> server.getHeldEvaluations() == 2);
        server.answerEvaluation(1);
        await("the memory reference of the third stop", () -> "buf@3".equals(file.getMemoryReference()));
        server.answerEvaluation(0);

        await("the answer of the second stop", () -> editor.getReferenceAnswers() == 2);
        assertEquals("the memory reference of the second stop no longer reads", "buf@3", file.getMemoryReference());
    }

    public void testAMemoryReferenceAskedForAgainLabelsAndAlignsTheRowsWithItsAddress() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());
        var model = editor.getModel();
        assertEquals(BigInteger.valueOf(BUF), model.getReferenceAddress());

        // At the next stop, buf is 3 bytes past a row
        server.moveBufTo(BUF + 0x23);
        server.step(BUF + 7, new byte[]{'W'});

        await("the memory reference asked for again", editor.getReferenceAskedAgain());
        await("the address of the new memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
        int row = model.getReferenceRow();
        assertTrue(model.getRowText(row), model.getRowText(row).startsWith(String.format("%016X ", BUF + 0x20)));
        assertEquals(row, editor.getTable().getSelectedRow());
        assertEquals("the byte of the memory reference", FIRST_HEX_COLUMN + 3, editor.getTable().getSelectedColumn());
    }

    public void testAViewWhoseFirstReadTheProgramCancelledShowsTheMemoryReferenceAtTheNextStop() throws Exception {
        debug(true, true);
        server.holdReads();
        var editor = createView(BUF_REFERENCE, null);
        await("the read of the memory reference", () -> !server.getReads().isEmpty());

        // The program runs before the debug adapter answers, which cancels the read
        server.run();
        await("the view greys out", editor.getModel()::isRunning);
        server.answerReads();
        server.stop();

        await("the row of the memory reference", editor.getReferenceShown());
        int row = editor.getModel().getReferenceRow();
        assertEquals(row, editor.getTable().getSelectedRow());
        assertEquals(FIRST_HEX_COLUMN, editor.getTable().getSelectedColumn());
        assertEquals(BUF_ROW, editor.getModel().getRowText(row));
    }

    public void testAMemoryReferenceWhichReadsAgainOnceItWasLostIsShownWithoutAskingForItAgain() throws Exception {
        debug(true, true);
        // The same memory reference of 'buf' at each stop, whose memory the program unmaps, then maps again elsewhere
        server.opaqueBufReference();
        var editor = openView("buf", variable("buf").getExpression());
        var model = editor.getModel();
        server.unmap();
        server.step(BUF + 7, new byte[]{'W'});
        await("the lost memory", () -> DAPBundle.message("dap.memory.reference.lost").equals(editor.getStatusText()));
        assertEquals("buf was asked for again", 1, editor.getReferenceAnswers());
        server.holdEvaluations();

        server.mapAgain();
        server.moveBufTo(BUF + 0x23);
        server.step(BUF + 8, new byte[]{'O'});

        // Asking for 'buf' again, which the debug adapter doesn't answer, would leave the rows at the address before
        await("the new address of the memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
        assertEquals(0, server.getHeldEvaluations());
        assertEquals("", editor.getStatusText());
    }

    public void testScrollingAwayDuringTheReadOfTheMemoryReferenceAtAStopDoesNotCancelIt() throws Exception {
        debug(true, true);
        // A memory reference that stays valid, but which the debug adapter reads at another address at the next stop
        var editor = openView("buf");
        var model = editor.getModel();
        server.moveBufTo(BUF + 0x23);
        server.holdReadsOf("buf", 0);
        server.step(BUF + 7, new byte[]{'W'});
        await("the read of the memory reference at the stop", () -> server.getHeldReads() == 1);
        // The id of the read that the server holds, not of the last read it got, which the view can send meanwhile
        int readId = server.getHeldReadIds().get(0);

        int far = model.getRow(20 * MemoryPage.SIZE);
        editor.showRows(far, far + 20);
        server.answerHeldReads();

        await("the new address of the memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
        assertFalse(server.getCancels().contains(readId));
    }

    public void testAnInvalidatedEventDuringTheReadOfTheMemoryReferenceAtAStopReadsItAgain() throws Exception {
        debug(true, true);
        var editor = openView("buf");
        var model = editor.getModel();
        server.moveBufTo(BUF + 0x23);
        server.holdReadsOf("buf", 0);
        server.step(BUF + 7, new byte[]{'W'});
        await("the read of the memory reference at the stop", () -> server.getHeldReads() == 1);

        // Which cancels the read
        server.sendInvalidated();

        await("the read of the memory reference again", () -> server.getHeldReads() == 2);
        server.answerHeldReads();
        await("the new address of the memory reference", () -> BigInteger.valueOf(BUF + 0x23).equals(model.getReferenceAddress()));
    }

    public void testTheFirstReadOfAViewWhichIsAnsweredOnceTheProgramRanLeavesTheViewGreyedOut() throws Exception {
        debug(true, true);
        server.holdReadsOf(BUF_REFERENCE, 0);
        var editor = createView(BUF_REFERENCE, null);
        var model = editor.getModel();
        await("the read of the memory reference", () -> server.getHeldReads() == 1);
        // After the listener of the view, which is told on the EDT that the program runs
        var resumed = new CompletableFuture<Void>();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionResumed() {
                resumed.complete(null);
            }
        }, getTestRootDisposable());

        // The program runs, and the debug adapter answers the read before the view is told that it runs
        server.run();
        awaitWithoutDispatching("the run of the program", resumed::isDone);
        server.answerHeldReads();
        int row = model.getReferenceRow();
        awaitWithoutDispatching("the answer of the read", () -> model.isRead(row));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue(model.isRunning());
        assertEquals(DAPBundle.message("dap.memory.running"), editor.getStatusText());
    }

    public void testTheViewGreysOutOnceTheSessionResumesAlsoBeforeTheProgramContinues() throws Exception {
        debug(true, true);
        var editor = openView(BUF_REFERENCE);
        var model = editor.getModel();
        var path = getTempDir().createDir().resolve("main.c");
        Files.writeString(path, "int main() {\n  return 0;\n}\n");
        var source = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(source);
        // Run to Cursor resumes the session, and continues the program once the debug adapter set its breakpoint,
        // which this one doesn't
        server.holdBreakpoints();

        session.runToPosition(XDebuggerUtil.getInstance().createPosition(source, 1), false);

        await("the view greys out", model::isRunning);
        assertEquals(DAPBundle.message("dap.memory.running"), editor.getStatusText());
    }

    public void testAMemoryReferenceAskedForAgainWhichDoesNotReadIsAskedForAgainAtTheNextStop() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        var editor = openView("buf@1", variable("buf").getExpression());
        var file = (DAPMemoryFile) editor.getFile();
        var model = editor.getModel();
        // At the next stop, the memory reference of that stop doesn't read either
        server.unmap();
        server.step(BUF + 7, new byte[]{'W'});
        await("the memory reference of the stop", () -> "buf@2".equals(file.getMemoryReference()));
        await("the lost memory", () -> DAPBundle.message("dap.memory.reference.lost").equals(editor.getStatusText()));

        server.mapAgain();
        server.step(BUF + 8, new byte[]{'O'});

        await("the memory reference of the stop after", () -> "buf@3".equals(file.getMemoryReference()));
        int row = model.getReferenceRow();
        await("its bytes", () -> "00007FFEEFBFF5A0  48 65 6C 6C 6F 2C 20 57  4F 72 6C 64 21 00 00 00  Hello, WOrld!..."
                .equals(model.getRowText(row)));
        assertEquals("", editor.getStatusText());
    }

    public void testAMemoryReferenceEvaluatedWithoutAFrameIsAskedForAgainWithoutAFrame() throws Exception {
        debug(true, true);
        server.referencesPerStop();
        // As Go to Address while the session shows no frame: 'buf' is evaluated without one
        var file = DAPMemoryFile.open(getProject(), client(), "buf", "buf@1", "buf", null);
        var editor = new DAPMemoryFileEditor(getProject(), file);
        Disposer.register(getTestRootDisposable(), editor);
        await("the row of the memory reference", editor.getReferenceShown());

        // The next stop is in a helper, the frame which the session shows, with a 'buf' of its own
        server.setFrames("helper", "main");
        server.step(BUF + 7, new byte[]{'W'});

        assertEquals("not the helper's buf", "buf@2",
                await("the memory reference asked for again", editor.getReferenceAskedAgain()));
    }

    private List<String> readsAfter(int count) {
        // A snapshot: a sub-list of the server's list is a view, which a read that comes meanwhile invalidates (#2584)
        var reads = List.copyOf(server.getReads());
        return reads.subList(count, reads.size()).stream()
                .map(read -> read.getMemoryReference() + " " + read.getOffset() + " " + read.getCount())
                .toList();
    }
}
