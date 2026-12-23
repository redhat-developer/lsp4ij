/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionAction0;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionAction1;
import com.redhat.devtools.lsp4ij.features.codeAction.quickfix.LSPLazyCodeActions;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.CodeActionTriggerKind;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DiagnosticSeverity;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * The textDocument/codeAction requests that Show Context Actions (Alt+Enter) makes, for the intentions and the quick
 * fixes at the caret, have the trigger kind Invoked, and are sent also when the answer to an automatic request is
 * there, once each time the user asks, while the action runs; the checks made as the caret moves, or after the action,
 * have Automatic (#2824). The EDT, which never waits for an answer, keeps the one it has.
 */
public class InvokedCodeActionsTest extends LSPCodeInsightFixtureTestCase {

    // Only ends a hang: a check waits for the answer of the mock language server, which comes at once
    private static final long HANG_SECONDS = 60;

    private static final String INLINE_CONSTANT = "Inline constant";
    private static final String EXTRACT_CONSTANT = "Extract constant";
    private static final String REMOVE_FOO = "Remove unused declaration for: 'foo'";

    public InvokedCodeActionsTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring()), Either.forRight(quickFix())));
    }

    // Intentions

    public void testTheChecksAsTheCaretMovesAskWithTheTriggerKindAutomatic() throws Exception {
        PsiFile file = configure();

        assertTrue(check(new LSPIntentionAction0(), file));

        assertEquals(1, requests());
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());
    }

    public void testShowContextActionsAsksAgainWithTheTriggerKindInvoked() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(1, requests());

        showContextActions();

        assertTrue("The answer to the request that the user asks for shows its code action",
                check(new LSPIntentionAction0(), file));
        assertEquals("The answer to the automatic request is there, and the request is sent again", 2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
        assertFalse(check(new LSPIntentionAction1(), file));
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals("The other checks made for the same time read its answer", 2, requests());

        contextActionsShown();

        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals("The checks after it, at the same caret, keep its answer", 2, requests());
    }

    public void testEachTimeTheUserAsksTheRequestIsSentAgain() throws Exception {
        PsiFile file = configure();
        showContextActions();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(1, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
        contextActionsShown();

        showContextActions();

        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals("The server may have more to say the next time", 2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testAWholeCheckOfTheIntentionsSendsTheRequestThatTheUserAsksForOnce() throws Exception {
        PsiFile file = configure();
        assertContainsElements(actionsToShow(file), INLINE_CONSTANT);
        assertEquals(1, requests());

        showContextActions();

        assertContainsElements(actionsToShow(file), INLINE_CONSTANT);
        assertEquals("The twenty intentions of a check send one request", 2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testTheChecksAfterShowContextActionsAskWithTheTriggerKindAutomatic() throws Exception {
        PsiFile file = configure();
        showContextActions();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());

        contextActionsShown();
        moveCaretTo(myFixture.getEditor().getCaretModel().getOffset() + 1);

        check(new LSPIntentionAction0(), file);
        assertEquals(2, requests());
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());
    }

    public void testAChangeOfTheTextOrTheCaretWhileShowContextActionsRunsAsksWithTheTriggerKindInvoked() throws Exception {
        PsiFile file = configure();
        showContextActions();

        // As when the action imports the reference at the caret, or ends the live template there, before it checks
        // the intentions
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            var document = myFixture.getEditor().getDocument();
            document.insertString(document.getTextLength(), " ");
            PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
        });
        moveCaretTo(myFixture.getEditor().getCaretModel().getOffset() + 1);

        check(new LSPIntentionAction0(), file);
        assertEquals(1, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testShowContextActionsAsksAgainAndEndsItsInvocation() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(1, requests());

        myFixture.performEditorAction(IdeActions.ACTION_SHOW_INTENTION_ACTIONS);

        // The action's check of the intentions sends the request, whose answer it waits for off the EDT only
        PlatformTestUtil.waitWithEventsDispatching("The action must ask for the code actions again",
                () -> requests() == 2 && lastTriggerKind() == CodeActionTriggerKind.Invoked, (int) HANG_SECONDS);
        assertNull("The checks after the action are IntelliJ's own", CodeActionInvocation.of(myFixture.getEditor()));
    }

    public void testOtherActionsAreNoTimeTheUserAsksForTheCodeActions() throws Exception {
        PsiFile file = configure();

        performed(IdeActions.ACTION_EDITOR_COPY);

        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(1, requests());
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());
    }

    public void testTheEdtKeepsTheAnswerOfTheIntentionsThatItHas() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(1, requests());

        showContextActions();

        assertTrue("The trigger kind doesn't make the request a new one",
                new LSPIntentionAction0().isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
        assertEquals(1, requests());

        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals("The check of the EDT doesn't use up the time the user asks", 2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testShowContextActionsShowsWhatTheLanguageServerAnswersWhenTheUserAsks() throws Exception {
        PsiFile file = configure();
        assertDoesntContain(actionsToShow(file), EXTRACT_CONSTANT);
        // As a language server whose code actions need a build, which it makes for a request that the user asks for
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring()),
                Either.forRight(extraction()), Either.forRight(quickFix())));

        showContextActions();

        assertContainsElements(actionsToShow(file), INLINE_CONSTANT, EXTRACT_CONSTANT);
        assertEquals(2, requests());
    }

    public void testARequestPendingWhenTheUserAsksGivesWayToTheOneTheUserAsksFor() throws Exception {
        PsiFile file = configure();
        var reply = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        var automatic = checkLater(new LSPIntentionAction0(), file);
        PlatformTestUtil.waitWithEventsDispatching("The automatic request must be sent", () -> requests() == 1,
                (int) HANG_SECONDS);

        showContextActions();
        var invoked = checkLater(new LSPIntentionAction0(), file);
        PlatformTestUtil.waitWithEventsDispatching("The request that the user asks for must be sent",
                () -> requests() == 2 && lastTriggerKind() == CodeActionTriggerKind.Invoked, (int) HANG_SECONDS);
        reply.complete(null);

        assertTrue("The answer to the request that the user asks for shows its code action",
                invoked.get(HANG_SECONDS, TimeUnit.SECONDS));
        try {
            automatic.get(HANG_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            // Its request was cancelled, as for the intention pass, which IntelliJ restarts
        }
        assertEquals(2, requests());
    }

    public void testALanguageServerWhichAnswersTheUserWithAnErrorKeepsItsCodeActionsFromBefore() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        answerWith(ResponseErrorCode.InternalError);

        showContextActions();

        assertTrue("The code actions from before stay", check(new LSPIntentionAction0(), file));
        assertEquals(2, requests());
        contextActionsShown();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals("An error isn't asked for again", 2, requests());
    }

    public void testALanguageServerWhichDoesNotAnswerTheUserKeepsItsCodeActionsFromBefore() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        answerWith(ResponseErrorCode.ContentModified);

        showContextActions();

        assertTrue("The code actions from before stay", check(new LSPIntentionAction0(), file));
        assertEquals(2, requests());
        contextActionsShown();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals("The next check asks again (#2825)", 3, requests());
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());
    }

    public void testTheCodeActionsFromBeforeStayOnlyAtTheirCaret() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        showContextActions();
        assertTrue(check(new LSPIntentionAction0(), file));
        contextActionsShown();

        moveCaretTo(myFixture.getEditor().getCaretModel().getOffset() + 1);
        answerWith(ResponseErrorCode.InternalError);

        assertFalse(check(new LSPIntentionAction0(), file));
        assertEquals(3, requests());
    }

    public void testAnAnswerWithoutCodeActionsToTheUserIsTheAnswer() throws Exception {
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        MockLanguageServer.INSTANCE.setCodeActions(null);

        showContextActions();

        assertFalse("A null answer says that there are no code actions", check(new LSPIntentionAction0(), file));
        assertEquals(2, requests());
    }

    public void testALanguageServerWhichListsItsKindsIsAskedWithTheTriggerKindInvoked() throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCodeActionProvider(new CodeActionOptions(List.of(CodeActionKind.RefactorInline)));
            return capabilities;
        });
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring()), Either.forRight(quickFix())));
        PsiFile file = configure();
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());

        showContextActions();

        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(2, requests());
        assertEquals(List.of(CodeActionKind.RefactorInline), lastParams().getContext().getOnly());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    // Quick fixes

    public void testShowContextActionsAsksForTheQuickFixesAgainWithTheTriggerKindInvoked() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        var first = quickFixes.getCodeActions().get(0);
        assertTrue(check(first, file));
        assertEquals(REMOVE_FOO, first.getText());
        assertEquals(1, requests());
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());

        showContextActions();

        assertTrue(check(first, file));
        assertEquals(REMOVE_FOO, first.getText());
        assertEquals("The answer to the automatic request is there, and the request is sent again", 2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
        assertEquals(List.of(CodeActionKind.QuickFix), lastParams().getContext().getOnly());
        assertFalse(check(quickFixes.getCodeActions().get(1), file));
        assertTrue(check(first, file));
        assertEquals("The other checks made for the same time read its answer", 2, requests());
        contextActionsShown();

        showContextActions();

        assertTrue(check(first, file));
        assertEquals("Each time the user asks", 3, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testTheQuickFixesCheckedAfterShowContextActionsAskWithTheTriggerKindAutomatic() throws Exception {
        PsiFile file = configure();
        showContextActions();
        contextActionsShown();

        // As for the tooltip of another diagnostic, or the quick fixes of diagnostics published again
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        assertTrue(check(quickFixes.getCodeActions().get(0), file));

        assertEquals(1, requests());
        assertEquals(CodeActionTriggerKind.Automatic, lastTriggerKind());
    }

    public void testTheEdtKeepsTheQuickFixesThatItHas() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        var first = quickFixes.getCodeActions().get(0);
        assertTrue(check(first, file));
        assertEquals(1, requests());

        showContextActions();

        assertTrue(first.isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
        assertEquals(1, requests());

        assertTrue(check(first, file));
        assertEquals("The check of the EDT doesn't use up the time the user asks", 2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testQuickFixesWhichTheLanguageServerAnswersTheUserWithAnErrorStay() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        var first = quickFixes.getCodeActions().get(0);
        assertTrue(check(first, file));
        answerWith(ResponseErrorCode.InternalError);

        showContextActions();

        assertTrue("The quick fix from before stays", check(first, file));
        assertEquals(REMOVE_FOO, first.getText());
        assertEquals(2, requests());
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());
    }

    public void testTheQuickFixesFromBeforeStayOnlyForTheirText() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        var first = quickFixes.getCodeActions().get(0);
        assertTrue(check(first, file));
        // An edit which keeps the diagnostics, and so their quick fixes
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            var document = myFixture.getEditor().getDocument();
            document.insertString(document.getTextLength(), " ");
            PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
        });
        answerWith(ResponseErrorCode.InternalError);

        showContextActions();

        assertFalse("The quick fix from before was for another text", check(first, file));
        assertEquals(2, requests());
    }

    public void testTheQuickFixesFromBeforeGoWhenTheTextChangesBeforeTheRequestFails() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        var first = quickFixes.getCodeActions().get(0);
        assertTrue(check(first, file));
        var reply = MockLanguageServer.INSTANCE.getTextDocumentService().holdCodeActions();
        answerWith(ResponseErrorCode.InternalError);
        showContextActions();
        var invoked = checkLater(first, file);
        PlatformTestUtil.waitWithEventsDispatching("The request that the user asks for must be sent",
                () -> requests() == 2 && lastTriggerKind() == CodeActionTriggerKind.Invoked, (int) HANG_SECONDS);

        // An edit which keeps the diagnostics, and so their quick fixes. The check gives way to it.
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            var document = myFixture.getEditor().getDocument();
            document.insertString(document.getTextLength(), " ");
            PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
        });
        assertTrue("The check which gives way shows the quick fix from before until the answer comes",
                invoked.get(HANG_SECONDS, TimeUnit.SECONDS));
        reply.complete(null);

        PlatformTestUtil.waitWithEventsDispatching("The answer, an error for another text, must replace the quick fix from before",
                () -> !isAvailableNow(first, file), (int) HANG_SECONDS);
        assertEquals(2, requests());
    }

    public void testAnAnswerWithoutQuickFixesToTheUserIsTheAnswer() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        var first = quickFixes.getCodeActions().get(0);
        assertTrue(check(first, file));
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring())));

        showContextActions();

        assertFalse(check(first, file));
        assertEquals(2, requests());
    }

    public void testQuickFixesLoadedAgainAfterTheirCancellationAskWithTheTriggerKindAutomatic() throws Exception {
        PsiFile file = configure();
        var quickFixes = new LSPLazyCodeActions(List.of(diagnostic()), file.getVirtualFile(), languageServer(file));
        showContextActions();
        assertTrue(check(quickFixes.getCodeActions().get(0), file));
        assertEquals(CodeActionTriggerKind.Invoked, lastTriggerKind());

        // As when the language server publishes the same diagnostics again
        quickFixes.cancel();
        var loaded = ApplicationManager.getApplication()
                .executeOnPooledThread(() -> quickFixes.getCodeActionAt(0))
                .get(HANG_SECONDS, TimeUnit.SECONDS);

        assertNotNull(loaded);
        assertTrue(loaded.isLeft());
        assertEquals(2, requests());
        assertEquals("The highlighting asks for them", CodeActionTriggerKind.Automatic, lastTriggerKind());
    }

    /**
     * Opens a file, with the caret on a position where the language server has a code action, and waits for its
     * language server to start.
     */
    private PsiFile configure() throws Exception {
        PsiFile file = myFixture.configureByText("test.ts", "const foo = <caret>1;");
        languageServer(file);
        return file;
    }

    private LanguageServerItem languageServer(@NotNull PsiFile file) throws Exception {
        var languageServers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(HANG_SECONDS, TimeUnit.SECONDS);
        assertSize(1, languageServers);
        return languageServers.get(0);
    }

    /**
     * Starts Show Context Actions in the editor as the action system does, for the listeners it has: the checks made
     * until {@link #contextActionsShown()} are those of the action.
     */
    private void showContextActions() {
        performed(IdeActions.ACTION_SHOW_INTENTION_ACTIONS);
        assertNotNull("The listener must mark the editor", CodeActionInvocation.of(myFixture.getEditor()));
    }

    /**
     * Ends Show Context Actions in the editor, as the listener does when the action system tells it that the action
     * has run, which a test can't tell it: the results of an action are made by IntelliJ only.
     */
    private void contextActionsShown() {
        CodeActionInvocation.end(myFixture.getEditor());
    }

    private void performed(@NotNull String actionId) {
        var action = ActionManager.getInstance().getAction(actionId);
        assertNotNull(actionId, action);
        var event = AnActionEvent.createEvent(action,
                SimpleDataContext.getSimpleContext(CommonDataKeys.EDITOR, myFixture.getEditor()),
                null, ActionPlaces.KEYBOARD_SHORTCUT, ActionUiKind.NONE, null);
        ApplicationManager.getApplication().getMessageBus().syncPublisher(AnActionListener.TOPIC)
                .beforeActionPerformed(action, event);
    }

    private static void answerWith(@NotNull ResponseErrorCode code) {
        MockLanguageServer.INSTANCE.getTextDocumentService()
                .answerCodeActionsWith(new ResponseError(code, code.name(), null));
    }

    private void moveCaretTo(int offset) {
        myFixture.getEditor().getCaretModel().moveToOffset(offset);
    }

    /**
     * Returns true if the given intention is available at the caret, as a check of the intentions off the EDT finds it,
     * as the intention pass and Show Context Actions do.
     */
    private boolean check(@NotNull IntentionAction intention, @NotNull PsiFile file) throws Exception {
        return checkLater(intention, file).get(HANG_SECONDS, TimeUnit.SECONDS);
    }

    private boolean isAvailableNow(@NotNull IntentionAction intention, @NotNull PsiFile file) {
        try {
            return check(intention, file);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private Future<Boolean> checkLater(@NotNull IntentionAction intention, @NotNull PsiFile file) {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), file)));
    }

    /**
     * Returns the texts of the intentions which IntelliJ shows at the caret, from a check of all of them off the EDT.
     */
    private List<String> actionsToShow(@NotNull PsiFile file) throws Exception {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        ShowIntentionsPass.getActionsToShow(myFixture.getEditor(), file)
                                .intentionsToShow
                                .stream()
                                .map(descriptor -> descriptor.getAction().getText())
                                .toList()))
                .get(HANG_SECONDS, TimeUnit.SECONDS);
    }

    private static int requests() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().codeActionRequests.get();
    }

    private static CodeActionParams lastParams() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().lastCodeActionParams;
    }

    private static CodeActionTriggerKind lastTriggerKind() {
        return lastParams().getContext().getTriggerKind();
    }

    private static CodeAction refactoring() {
        CodeAction refactoring = new CodeAction(INLINE_CONSTANT);
        refactoring.setKind(CodeActionKind.RefactorInline);
        return refactoring;
    }

    private static CodeAction extraction() {
        CodeAction extraction = new CodeAction(EXTRACT_CONSTANT);
        extraction.setKind(CodeActionKind.RefactorExtract);
        return extraction;
    }

    private static CodeAction quickFix() {
        CodeAction quickFix = new CodeAction(REMOVE_FOO);
        quickFix.setKind(CodeActionKind.QuickFix);
        return quickFix;
    }

    private static Diagnostic diagnostic() {
        Diagnostic diagnostic = new Diagnostic(new Range(new Position(0, 6), new Position(0, 9)),
                "'foo' is declared but its value is never read.");
        diagnostic.setSeverity(DiagnosticSeverity.Hint);
        return diagnostic;
    }
}
