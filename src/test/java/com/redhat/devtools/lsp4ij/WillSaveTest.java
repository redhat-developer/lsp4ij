/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.TransactionGuard;
import com.intellij.openapi.application.TransactionGuardImpl;
import com.intellij.openapi.application.WriteIntentReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SaveOptions;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.TextDocumentSyncOptions;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

import javax.swing.SwingUtilities;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A save sends textDocument/willSave and textDocument/willSaveWaitUntil to a server that asks for them, before the
 * document is saved, and saves the edits that willSaveWaitUntil returns in time with the document.
 */
public class WillSaveTest extends LSPCodeInsightFixtureTestCase {

    public WillSaveTest() {
        super("*.foo");
    }

    public void testWillSaveIsSentBeforeTheSave() throws Exception {
        serverAsks(true, false);
        open("text");
        type("more ");

        save();

        PlatformTestUtil.waitWithEventsDispatching("the server must be told of the save",
                () -> received().contains("didSave"), 10);
        assertEquals(List.of("didChange", "willSave:Manual", "didSave"), received());
    }

    public void testTheEditsOfWillSaveWaitUntilAreSavedWithTheDocument() throws Exception {
        serverAsks(false, true);
        MockLanguageServer.INSTANCE.getTextDocumentService().setWillSaveWaitUntilCallback(
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), "formatted ")));
        // The save waits for the answer as long as a slow CI runner takes to give it: once the 1.5 s for a user are up,
        // the document is saved without the edits. The tests that let the budget run out keep those 1.5 s, which each
        // of their timeouts uses up.
        LSPDocumentSaveListener.setWillSaveWaitUntilTimeout(Duration.ofSeconds(30), getTestRootDisposable());
        var file = open("text");
        type("more ");

        save();

        assertEquals("formatted more text", VfsUtilCore.loadText(file.getVirtualFile()));
        PlatformTestUtil.waitWithEventsDispatching("the server must be told of the save",
                () -> received().contains("didSave"), 10);
        // the server has the typed text when it is asked, and learns of its own edits before the save
        assertEquals(List.of("didChange", "willSaveWaitUntil", "didChange", "didSave"), received());
    }

    public void testEditsThatComeTooLateAreDroppedAndTheRequestStopsAfterThreeTimeouts() throws Exception {
        serverAsks(false, true);
        MockLanguageServer.INSTANCE.getTextDocumentService().setWillSaveWaitUntilCallback(
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), "late ")));
        var answers = holdAnswers();
        var file = open("text");

        try {
            for (int save = 1; save <= 4; save++) {
                type(" " + save);
                save();
                assertFalse("the save must stop waiting for the server when the willSaveWaitUntil budget ends",
                        answers.isDone());
                // ends the UI event, as between two saves by the user
                PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
                assertFalse("edits that come too late must be dropped", VfsUtilCore.loadText(file.getVirtualFile()).startsWith("late"));
            }
        } finally {
            answers.complete(null);
        }
        PlatformTestUtil.waitWithEventsDispatching("the server must be told of the saves",
                () -> received().stream().filter("didSave"::equals).count() == 4, 10);
        assertEquals("after three timeouts, willSaveWaitUntil is no longer sent for the document",
                3, received().stream().filter("willSaveWaitUntil"::equals).count());
    }

    public void testASaveQueuedWhileAnotherWaitsGetsABudgetOfItsOwn() throws Exception {
        serverAsks(false, true);
        var answers = holdAnswers();
        open("text");
        var queuedSave = new CompletableFuture<Void>();

        try {
            type("first ");
            // A save in a UI event of its own, queued while the first save waits for the server, as a second Ctrl+S is:
            // it runs before whatever the first save queues. As a user's key press, it may change the document.
            SwingUtilities.invokeLater(() -> WriteIntentReadAction.run((Runnable) () ->
                    ((TransactionGuardImpl) TransactionGuard.getInstance()).performUserActivity(() -> {
                        try {
                            type("second ");
                            save();
                            queuedSave.complete(null);
                        } catch (Throwable e) {
                            queuedSave.completeExceptionally(e);
                        }
                    })));
            save();
            assertFalse("the save must stop waiting for the server when the willSaveWaitUntil budget ends",
                    answers.isDone());
            PlatformTestUtil.waitWithEventsDispatching("the queued save must run", queuedSave::isDone, 30);
            // rethrows what failed in the queued save
            queuedSave.get();
            assertFalse("the queued save must stop waiting for the server when its willSaveWaitUntil budget ends",
                    answers.isDone());
        } finally {
            answers.complete(null);
        }
        PlatformTestUtil.waitWithEventsDispatching("the server must be told of both saves",
                () -> received().stream().filter("didSave"::equals).count() == 2, 10);
        assertEquals("a save in a UI event of its own must not find the budget that an earlier event used up",
                2, received().stream().filter("willSaveWaitUntil"::equals).count());
    }

    public void testTheDocumentsSavedTogetherShareTheBudget() throws Exception {
        serverAsks(true, true);
        var answers = holdAnswers();
        open("text");
        var other = myFixture.addFileToProject("other.foo", "other");
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(other, null, null).get(30, TimeUnit.SECONDS);
        MockLanguageServer.INSTANCE.getNotifications().clear();
        var otherDocument = FileDocumentManager.getInstance().getDocument(other.getVirtualFile());
        type("more ");
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> otherDocument.insertString(0, "more "));

        try {
            FileDocumentManager.getInstance().saveAllDocuments();
            assertFalse("Save All must stop waiting for the server when the willSaveWaitUntil budget ends",
                    answers.isDone());
        } finally {
            answers.complete(null);
        }
        PlatformTestUtil.waitWithEventsDispatching("the server must be told of both saves",
                () -> received().stream().filter("didSave"::equals).count() == 2, 10);
        assertEquals(2, received().stream().filter("willSave:Manual"::equals).count());
        // a save waits only for the willSaveWaitUntil it sends, and the second document finds the budget used up
        assertEquals("Save All must wait once for a slow server, not once per document", 1,
                received().stream().filter("willSaveWaitUntil"::equals).count());
    }

    public void testAServerThatDoesNotAskGetsNeither() throws Exception {
        serverAsks(false, false);
        open("text");
        type("more ");

        save();

        PlatformTestUtil.waitWithEventsDispatching("the server must be told of the save",
                () -> received().contains("didSave"), 10);
        assertFalse(received().contains("willSave:Manual"));
        assertFalse(received().contains("willSaveWaitUntil"));
    }

    public void testARequestWhichWaitsForAnotherNotificationIsNoTimeoutOfTheServer() throws Exception {
        serverAsks(false, true);
        open("text");
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().iterator().next();
        var goOn = new CompletableFuture<Void>();
        // As the didSave of a file which a slow disk doesn't have yet
        var before = wrapper.sendNotification(ls -> {
            goOn.completeOnTimeout(null, 1, TimeUnit.MINUTES).join();
            return ls;
        });
        for (int i = 0; i < DocumentContentSynchronizer.WILL_SAVE_WAIT_UNTIL_MAX_TIMEOUTS; i++) {
            type("a");
            save();
            // ends the UI event, as between two saves by the user
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        }
        assertFalse(received().contains("willSaveWaitUntil"));
        goOn.complete(null);
        before.get(30, TimeUnit.SECONDS);

        type("a");
        save();

        assertEquals("The server is still asked, once", 1,
                received().stream().filter("willSaveWaitUntil"::equals).count());
    }

    private static void serverAsks(boolean willSave, boolean willSaveWaitUntil) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var sync = new TextDocumentSyncOptions();
            sync.setOpenClose(true);
            sync.setChange(TextDocumentSyncKind.Full);
            sync.setSave(Either.forRight(new SaveOptions(false)));
            sync.setWillSave(willSave);
            sync.setWillSaveWaitUntil(willSaveWaitUntil);
            capabilities.setTextDocumentSync(sync);
            return capabilities;
        });
    }

    // the server answers willSaveWaitUntil only once the returned future is completed; the minute only bounds a save
    // that would wait for the answer, which then fails the test instead of hanging it
    private static CompletableFuture<Void> holdAnswers() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().holdWillSaveWaitUntil()
                .completeOnTimeout(null, 1, TimeUnit.MINUTES);
    }

    private PsiFile open(String text) throws Exception {
        var file = myFixture.configureByText("main.foo", text);
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null).get(30, TimeUnit.SECONDS);
        // only what happens from here on
        MockLanguageServer.INSTANCE.getNotifications().clear();
        return file;
    }

    private void type(String text) {
        var document = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.insertString(0, text));
    }

    private void save() {
        FileDocumentManager.getInstance().saveDocument(myFixture.getEditor().getDocument());
    }

    private static List<String> received() {
        var wanted = List.of("didChange", "willSave:Manual", "willSaveWaitUntil", "didSave");
        return MockLanguageServer.INSTANCE.getNotifications().stream().filter(wanted::contains).toList();
    }
}
