/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.codeInsight.hint.HintUtil;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.codeInsight.intention.impl.ShowIntentionActionsHandler;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.util.FileContentUtilCore;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeActionFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeActionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.DeleteFile;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentEdit;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JComponent;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * IntelliJ shares an intention between all its editors, and its intention pass checks it again, in the same file or
 * in another one, between showing it and invoking it. An intention applies the code action that it offered in the
 * editor where it is invoked: a check which is cancelled, or which gives way, before the code actions are loaded again,
 * doesn't make it apply nothing, and a check in another file doesn't make it apply that file's code action. It doesn't
 * apply a code action that it offered for a text which has changed since. When it no longer offers one there, it says
 * so.
 */
public class CodeActionOfferedInItsEditorTest extends LSPCodeActionFixtureTestCase {

    private static final String GREETING = "Insert a greeting";
    private static final String FAREWELL = "Insert a farewell";
    private static final String REPLACEMENT = "Replace foo with baz";

    /** The texts of the hints shown in the editors since the test started. */
    private final List<String> hints = new CopyOnWriteArrayList<>();

    public CodeActionOfferedInItsEditorTest() {
        super("*.greeting");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(EditorHintListener.TOPIC, new EditorHintListener() {
                    @Override
                    public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags,
                                          @NotNull HintHint hintInfo) {
                        hints.add(textOf(hint.getComponent()));
                    }
                });
    }

    public void testACheckWhichIsCancelledBeforeTheCodeActionsAreLoadedDoesNotKeepTheIntentionFromApplying()
            throws Exception {
        var intention = greetingIntention();
        resolveTo("hello ");
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            // The intention pass checks the intention again, for a new highlighting, and is cancelled, as for a write
            // action, while the language server computes the code actions
            int requests = codeActionRequests();
            reloadCodeActions();
            var progress = new EmptyProgressIndicator();
            var cancelled = new AtomicBoolean();
            var check = ApplicationManager.getApplication().executeOnPooledThread(() -> {
                try {
                    ProgressManager.getInstance().runProcess(() -> {
                        try {
                            ReadAction.run(() -> intention.isAvailable(myFixture.getProject(), myFixture.getEditor(),
                                    myFixture.getFile()));
                        } catch (ProcessCanceledException e) {
                            cancelled.set(true);
                            throw e;
                        }
                    }, progress);
                } catch (ProcessCanceledException e) {
                    // The check ended
                }
            });
            PlatformTestUtil.waitWithEventsDispatching("the check must ask the language server for its code actions",
                    () -> codeActionRequests() > requests, IN_MEMORY_TIMEOUT_SECONDS);
            progress.cancel();
            check.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            assertTrue("The check must be cancelled while it waits for the code actions", cancelled.get());

            invoke(intention);
        } finally {
            replies.complete(null);
        }
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertResolved(GREETING);
        assertEquals("hello world", document().getText());
    }

    public void testACheckWhichGivesWayBeforeTheCodeActionsAreLoadedDoesNotKeepTheIntentionFromApplying()
            throws Exception {
        var intention = greetingIntention();
        resolveTo("hello ");
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            // The EDT checks the intention again, for a new highlighting, and doesn't wait for the code actions
            reloadCodeActions();
            assertTrue("The intention still offers its code action, as the text is unchanged",
                    intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));

            invoke(intention);
        } finally {
            replies.complete(null);
        }
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertResolved(GREETING);
        assertEquals("hello world", document().getText());
    }

    public void testACheckInAnotherFileDoesNotMakeTheIntentionApplyTheCodeActionOfThatFile() throws Exception {
        var intention = greetingIntention();
        resolveTo("hello ");
        // Another file, in an editor of its own, for which the language server gives another code action first
        PsiFile other = myFixture.addFileToProject("other.greeting", "world");
        Editor otherEditor = FileEditorManager.getInstance(myFixture.getProject())
                .openTextEditor(new OpenFileDescriptor(myFixture.getProject(), other.getVirtualFile()), false);
        assertNotNull(otherEditor);
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(unresolved(FAREWELL, 2))));

        // The intention pass checks the intention in the other editor: it offers the code action of the other file
        // there, and shows it
        assertTrue(isAvailable(intention, otherEditor, other));
        assertEquals(FAREWELL, IntentionActionDelegate.unwrap(intention).getText());

        // and the intention is invoked where it offered the code action of its file
        invoke(intention);
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertResolved(GREETING);
        assertEquals("hello world", document().getText());
    }

    public void testACodeActionOfferedBeforeTheTextChangedIsNotApplied() throws Exception {
        var intention = replacementIntention();
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            // Text is inserted before the code action's range, and the EDT checks the intention again, without waiting
            // for the code actions of the new text
            WriteCommandAction.runWriteCommandAction(myFixture.getProject(), "Typing", null,
                    () -> document().insertString(0, "x "));
            PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document());
            assertFalse("The code actions of the new text are not loaded yet",
                    intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));

            invoke(intention);
        } finally {
            replies.complete(null);
        }

        assertEquals("The edit made for the old text must not be applied to the new one", "x foo bar",
                document().getText());
        assertEquals("The intention says that its code action is gone",
                List.of(LanguageServerBundle.message("lsp.intention.code.action.unavailable")), hints);
    }

    public void testAnIntentionWhoseCodeActionIsGoneSaysSo() throws Exception {
        var intention = greetingIntention();
        resolveTo("hello ");
        // The language server no longer gives the code action, when the intention pass checks the intention again
        MockLanguageServer.INSTANCE.setCodeActions(List.of());
        reloadCodeActions();
        assertFalse(isAvailable(intention, myFixture.getEditor(), myFixture.getFile()));

        invoke(intention);
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertEquals("The intention says that its code action is gone",
                List.of(LanguageServerBundle.message("lsp.intention.code.action.unavailable")), hints);
        assertEmpty("No code action is resolved",
                MockLanguageServer.INSTANCE.getTextDocumentService().codeActionsToResolve);
        assertEquals("world", document().getText());
    }

    public void testAChosenCodeActionIsAppliedWhileTheCodeActionsLoadAgain() {
        var intention = greetingIntention();
        resolveTo("hello ");
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            // As when the IDE indexed a new file while the list of Show Context Actions is open (#3036)
            reloadCodeActions();

            choose(intention);
        } finally {
            replies.complete(null);
        }
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertResolved(GREETING);
        assertEquals("hello world", document().getText());
    }

    public void testAChosenCodeActionIsAppliedAfterTheFileIsParsedAgain() {
        var intention = greetingIntention();
        resolveTo("hello ");
        var file = myFixture.getFile();
        long fileStamp = file.getModificationStamp();
        long textStamp = document().getModificationStamp();
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            // The answer is no longer valid, as after IntelliJ indexed, though the text is the same
            FileContentUtilCore.reparseFiles(file.getVirtualFile());
            assertTrue("The file must be parsed again",
                    myFixture.getFile() != file || myFixture.getFile().getModificationStamp() != fileStamp);
            assertEquals("The text must be the same", textStamp, document().getModificationStamp());

            choose(intention);
        } finally {
            replies.complete(null);
        }
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertResolved(GREETING);
        assertEquals("hello world", document().getText());
    }

    public void testAChosenCodeActionIsAppliedWhileTheIdeIndexes() {
        var intention = greetingIntention();
        resolveTo("hello ");
        int requests = codeActionRequests();

        whileIndexing(() -> {
            choose(intention);
            waitUntilTheResolvedEditIsAppliedOrRefused();

            assertResolved(GREETING);
            assertEquals("hello world", document().getText());
            assertEquals("No code actions are asked for while indexing", requests, codeActionRequests());
        });
    }

    public void testACodeActionOfAnotherCaretOrTextIsNotAvailableWhileTheCodeActionsLoadAgain() {
        var intention = greetingIntention();
        var editor = myFixture.getEditor();
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            int offered = editor.getCaretModel().getOffset();
            editor.getCaretModel().moveToOffset(1);
            assertFalse("offered at another caret", isAvailableOnTheEdt(intention));
            editor.getCaretModel().moveToOffset(offered);
            reloadCodeActions();
            assertTrue("offered here", isAvailableOnTheEdt(intention));
            editor.getSelectionModel().setSelection(0, offered);
            assertFalse("offered for the caret, not for a selection", isAvailableOnTheEdt(intention));
            editor.getSelectionModel().removeSelection();

            WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                    () -> document().insertString(document().getTextLength(), "\n"));
            PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
            assertFalse("offered for another text", isAvailableOnTheEdt(intention));
        } finally {
            replies.complete(null);
        }
    }

    public void testACodeActionWithItsEditIsAppliedWhileTheCodeActionsLoadAgain() throws Exception {
        var intention = replacementIntention();
        var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        try {
            reloadCodeActions();

            choose(intention);
        } finally {
            replies.complete(null);
        }

        assertEquals("baz bar", document().getText());
    }

    public void testACodeActionWhichEditsAnotherFileTooIsNotAvailableWhileTheCodeActionsLoadAgain() throws Exception {
        String other = LSPIJUtils.toUriAsString(myFixture.addFileToProject("other.greeting", "foo").getVirtualFile());
        var text = new TextEdit(new Range(new Position(0, 0), new Position(0, 3)), "baz");
        var ofChanges = new WorkspaceEdit(Map.of(other, List.of(text)));
        var ofDocumentChanges = new WorkspaceEdit(List.of(Either.forLeft(new TextDocumentEdit(
                new VersionedTextDocumentIdentifier(other, null), List.of(Either.forLeft(text))))));
        var ofADeletedFile = new WorkspaceEdit(List.of(Either.forRight(new DeleteFile(other))));
        for (var edit : List.of(ofChanges, ofDocumentChanges, ofADeletedFile)) {
            myFixture.configureByText("test.greeting", "foo bar");
            var intention = replacementIntention(edit);
            var replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
            try {
                reloadCodeActions();

                assertFalse("The other file may have changed since: " + edit, isAvailableOnTheEdt(intention));
            } finally {
                replies.complete(null);
            }
        }
    }

    public void testACodeActionIsOfferedForTheCaretItWasAskedForAlsoIfTheCaretMovesMeanwhile() throws Exception {
        var intention = greetingIntention();
        waitUntilEditorsAreRefreshed(myFixture.getProject());
        var editor = myFixture.getEditor();
        var features = awaitLanguageServers(myFixture.getFile()).get(0).getClientFeatures();
        var original = features.getCodeActionFeature();
        var loading = new CountDownLatch(1);
        var moved = new CountDownLatch(1);
        // Holds the check between the answer of the language server and the offer of its code action
        features.setCodeActionFeature(new LSPCodeActionFeature() {
            @Override
            public @Nullable String getText(@NotNull CodeAction codeAction) {
                if (!ApplicationManager.getApplication().isDispatchThread()) {
                    loading.countDown();
                    try {
                        assertTrue(moved.await(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                return super.getText(codeAction);
            }
        });
        CompletableFuture<Void> replies = null;
        try {
            reloadCodeActions();
            var check = CompletableFuture.supplyAsync(() -> ReadAction.compute(() ->
                            intention.isAvailable(myFixture.getProject(), editor, myFixture.getFile())),
                    AppExecutorUtil.getAppExecutorService());
            PlatformTestUtil.waitWithEventsDispatching("the check must load the code action",
                    () -> loading.getCount() == 0, IN_MEMORY_TIMEOUT_SECONDS);
            editor.getCaretModel().moveToOffset(1);
            moved.countDown();
            assertTrue(check.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));

            replies = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
            assertFalse("It is the code action of the caret before", isAvailableOnTheEdt(intention));
        } finally {
            moved.countDown();
            if (replies != null) {
                replies.complete(null);
            }
            features.setCodeActionFeature(original);
        }
    }

    public void testACheckInAnotherEditorWhileTheIntentionLoadsItsCodeActionDoesNotFailTheCheck() throws Exception {
        var intention = greetingIntention();
        var shared = (LSPLazyCodeActionIntentionAction) IntentionActionDelegate.unwrap(intention);
        var support = LSPFileSupport.getSupport(myFixture.getFile()).getIntentionCodeActionSupport();
        var features = awaitLanguageServers(myFixture.getFile()).get(0).getClientFeatures();
        var original = features.getCodeActionFeature();
        // The intention pass checks the intention in another editor, on another thread, which clears the code action
        // that the intention holds, while this check asks for the text of the code action that it loaded
        features.setCodeActionFeature(new LSPCodeActionFeature() {
            @Override
            public @Nullable String getText(@NotNull CodeAction codeAction) {
                shared.setLazyCodeActions(support);
                return super.getText(codeAction);
            }
        });
        try {
            reloadCodeActions();
            assertTrue(isAvailable(intention, myFixture.getEditor(), myFixture.getFile()));
            assertEquals(GREETING, IntentionActionDelegate.unwrap(intention).getText());
        } finally {
            features.setCodeActionFeature(original);
        }
    }

    /** Returns the intention of the code action which inserts a greeting in test.greeting, once it is resolved. */
    private IntentionAction greetingIntention() {
        var actions = assertCodeActions("test.greeting", IntentionActionKind.INTENTION_ONLY, "world<caret>",
                List.of(unresolved(GREETING, 1)), GREETING);
        return assertFindIntentionByText(GREETING, actions);
    }

    /**
     * Returns the intention of a code action, with its edit, which replaces "foo" with "baz" in the text "foo bar" of
     * test.greeting.
     */
    private IntentionAction replacementIntention() throws Exception {
        myFixture.configureByText("test.greeting", "foo bar");
        return replacementIntention(
                new WorkspaceEdit(Map.of(LSPIJUtils.toUriAsString(myFixture.getFile().getVirtualFile()),
                        List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 3)), "baz")))));
    }

    /** Returns the intention of a code action with the given edit in the file of the editor. */
    private IntentionAction replacementIntention(@NotNull WorkspaceEdit edit) throws Exception {
        var replacement = new CodeAction(REPLACEMENT);
        replacement.setKind("refactor");
        replacement.setEdit(edit);
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(replacement)));
        var intention = assertFindIntentionByText(REPLACEMENT, myFixture.getAvailableIntentions());
        assertTrue(isAvailable(intention, myFixture.getEditor(), myFixture.getFile()));
        return intention;
    }

    /** Returns a code action without its edit, which the language server gives when it is resolved. */
    private static @NotNull CodeAction unresolved(@NotNull String title, int id) {
        var codeAction = new CodeAction(title);
        codeAction.setKind("refactor");
        codeAction.setData(Map.of("id", id));
        return codeAction;
    }

    /**
     * Makes the language server resolve a code action to an edit which inserts the given text at the start of
     * test.greeting.
     */
    private void resolveTo(@NotNull String insertion) {
        var resolved = new CodeAction(GREETING);
        resolved.setEdit(new WorkspaceEdit(Map.of(LSPIJUtils.toUriAsString(myFixture.getFile().getVirtualFile()),
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), insertion)))));
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolved);
    }

    /** Makes the next check of the intentions of test.greeting ask the language server for its code actions again. */
    private void reloadCodeActions() {
        LSPFileSupport.getSupport(myFixture.getFile()).getIntentionCodeActionSupport().cancel();
    }

    /**
     * Returns whether the intention is available in the given editor, asked as the intention pass asks, in a read
     * action off the EDT, where it waits for the code actions.
     */
    private boolean isAvailable(@NotNull IntentionAction intention, @NotNull Editor editor, @NotNull PsiFile file)
            throws Exception {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        intention.isAvailable(myFixture.getProject(), editor, file)))
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /** Chooses the intention in the list of Show Context Actions: IntelliJ checks it on the EDT, and invokes it. */
    private void choose(@NotNull IntentionAction intention) {
        ShowIntentionActionsHandler.chooseActionAndInvoke(myFixture.getFile(), myFixture.getEditor(), intention,
                GREETING);
    }

    private boolean isAvailableOnTheEdt(@NotNull IntentionAction intention) {
        return intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile());
    }

    /** Invokes the intention in test.greeting, as IntelliJ does for one that starts in a write action, in a command. */
    private void invoke(@NotNull IntentionAction intention) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), GREETING, null,
                () -> intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
    }

    /**
     * Waits until the resolved edit of the intention invoked last has been applied, or refused, as
     * ResolvedCodeActionTest does: once a runnable queued after it, in the same modality, has run.
     */
    private void waitUntilTheResolvedEditIsAppliedOrRefused() {
        var queuedAfterTheEdit = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> queuedAfterTheEdit.set(true));
        PlatformTestUtil.waitWithEventsDispatching("the resolved edit must be applied or refused",
                queuedAfterTheEdit::get, IN_MEMORY_TIMEOUT_SECONDS);
    }

    /** Asserts that the language server was asked to resolve the code action of the given title, and no other. */
    private static void assertResolved(@NotNull String title) {
        assertEquals("The code actions which the language server was asked to resolve", List.of(title),
                MockLanguageServer.INSTANCE.getTextDocumentService().codeActionsToResolve.stream()
                        .map(CodeAction::getTitle)
                        .toList());
    }

    private static int codeActionRequests() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().codeActionRequests.get();
    }

    private Document document() {
        return myFixture.getEditor().getDocument();
    }

    /** Returns the text of a hint, without its HTML. */
    private static @NotNull String textOf(@NotNull JComponent component) {
        String text = component instanceof HintUtil.HintLabel label ? label.getText() : component.toString();
        return StringUtil.removeHtmlTags(text, true).replaceAll("\\s+", " ").trim();
    }
}
