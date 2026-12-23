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
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionAction0;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionAction1;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * An intention's textDocument/codeAction request that the language server doesn't answer, as it cancels it itself
 * (ServerCancelled, RequestCancelled) or finds its content modified (ContentModified), gives no code actions, and the
 * next check of the intentions, as the one after the highlighting restarts, sends it again (#2825). The other
 * intentions of a check read the answer of that check, and the EDT, which never waits for an answer, sends nothing.
 */
public class UnansweredIntentionCodeActionsTest extends LSPCodeInsightFixtureTestCase {

    // Only ends a hang: a check waits for the answer of the mock language server, which comes at once
    private static final long HANG_SECONDS = 60;

    private static final String INLINE_CONSTANT = "Inline constant";

    public UnansweredIntentionCodeActionsTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring())));
    }

    public void testARequestWhoseContentTheServerFoundModifiedIsSentAgainByTheNextCheck() throws Exception {
        assertSentAgainByTheNextCheck(ResponseErrorCode.ContentModified);
    }

    public void testARequestWhichTheServerCancelledIsSentAgainByTheNextCheck() throws Exception {
        assertSentAgainByTheNextCheck(ResponseErrorCode.ServerCancelled);
    }

    public void testARequestWhichTheServerAnsweredAsCancelledIsSentAgainByTheNextCheck() throws Exception {
        assertSentAgainByTheNextCheck(ResponseErrorCode.RequestCancelled);
    }

    public void testAnAnswerWithoutCodeActionsIsKept() throws Exception {
        MockLanguageServer.INSTANCE.setCodeActions(List.of());
        PsiFile file = configure();
        int before = requests();

        assertFalse(check(new LSPIntentionAction0(), file));
        assertFalse(check(new LSPIntentionAction0(), file));

        assertEquals("an answer of the language server is kept until the text or the caret changes", before + 1,
                requests());
    }

    public void testAnErrorAnswerIsKept() throws Exception {
        PsiFile file = configure();
        answerWith(ResponseErrorCode.InternalError);
        int before = requests();

        assertFalse(check(new LSPIntentionAction0(), file));
        assertFalse(check(new LSPIntentionAction0(), file));

        assertEquals("an error answer is kept, so that its error isn't reported again at each check", before + 1,
                requests());
    }

    public void testTheEdtSendsNoUnansweredRequestAgain() throws Exception {
        PsiFile file = configure();
        answerWith(ResponseErrorCode.ContentModified);
        int before = requests();
        assertFalse(check(new LSPIntentionAction0(), file));

        // The EDT never waits for an answer, and asking again there would send a request for each restart which the
        // answer refreshes
        assertFalse(new LSPIntentionAction0().isAvailable(myFixture.getProject(), myFixture.getEditor(), file));

        assertEquals(before + 1, requests());
    }

    public void testACheckOfAllTheIntentionsSendsAnUnansweredRequestAgainOnce() throws Exception {
        PsiFile file = configure();
        answerWith(ResponseErrorCode.ContentModified);
        int before = requests();

        assertFalse("the language server didn't answer", actionsToShow(file).contains(INLINE_CONSTANT));
        assertEquals(before + 1, requests());

        // The next check, as the one after the highlighting restarts, sends it again, once for all its intentions
        assertTrue(actionsToShow(file).contains(INLINE_CONSTANT));
        assertEquals(before + 2, requests());
    }

    private void assertSentAgainByTheNextCheck(@NotNull ResponseErrorCode code) throws Exception {
        PsiFile file = configure();
        answerWith(code);
        int before = requests();

        assertFalse("the language server didn't answer", check(new LSPIntentionAction0(), file));
        assertEquals(before + 1, requests());

        // The other intentions of the same check read the same answer
        assertFalse(check(new LSPIntentionAction1(), file));
        assertEquals("the other intentions of a check send nothing again", before + 1, requests());

        // The next check sends the request again, which the language server answers
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(before + 2, requests());

        // and its answer is kept
        assertTrue(check(new LSPIntentionAction0(), file));
        assertEquals(before + 2, requests());
    }

    /**
     * Opens a file, with the caret on a position where the language server has a code action, and waits for its
     * language server to start.
     */
    private PsiFile configure() throws Exception {
        PsiFile file = myFixture.configureByText("test.ts", "const foo = <caret>1;");
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(HANG_SECONDS, TimeUnit.SECONDS);
        return file;
    }

    /**
     * Returns true if the given intention is available at the caret, as a check of the intentions off the EDT finds it,
     * as the intention pass does.
     */
    private boolean check(@NotNull IntentionAction intention, @NotNull PsiFile file) throws Exception {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), file)))
                .get(HANG_SECONDS, TimeUnit.SECONDS);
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

    private static void answerWith(@NotNull ResponseErrorCode code) {
        MockLanguageServer.INSTANCE.getTextDocumentService()
                .answerCodeActionsWith(new ResponseError(code, code.name(), null));
    }

    private static int requests() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().codeActionRequests.get();
    }

    private static CodeAction refactoring() {
        CodeAction refactoring = new CodeAction(INLINE_CONSTANT);
        refactoring.setKind(CodeActionKind.RefactorInline);
        return refactoring;
    }
}
