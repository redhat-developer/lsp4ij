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
package com.redhat.devtools.lsp4ij.features;

import com.intellij.codeInsight.completion.CompletionContributor;
import com.intellij.codeInsight.completion.CompletionContributorEP;
import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.completion.CompletionService;
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.ide.plugins.PluginManagerCore;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionAction0;
import com.redhat.devtools.lsp4ij.features.documentLink.LSPDocumentLinkCollector;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokensHighlightVisitor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionParams;
import org.eclipse.lsp4j.DocumentLink;
import org.eclipse.lsp4j.DocumentLinkParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensParams;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

/**
 * Tests that the features which wait for the language server in a read action give way to a write action that waits
 * for the lock when IntelliJ doesn't cancel them for it, instead of keeping the write action, and the UI with it,
 * waiting for as long as the server takes: the semantic tokens, the document links and the intentions of the
 * highlighting (#2017), and the completion (#2018). Each test waits for the server in a plain read action, which a
 * write action doesn't cancel.
 */
public class WaitGivesWayToAWriteActionTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "class Foo\nnew F<caret>oo()";
    // "Foo" of "class Foo" is a class
    private static final SemanticTokens TOKENS = new SemanticTokens(List.of(0, 6, 3, 0, 0));
    // How long the server holds its answer when the wait doesn't give way, which the write action then waits for
    private static final long HELD_ANSWER_SECONDS = 20;

    private final CompletableFuture<SemanticTokens> semanticTokensAnswer = new CompletableFuture<>();
    private final AtomicInteger semanticTokensRequests = new AtomicInteger();
    private final CompletableFuture<List<DocumentLink>> documentLinksAnswer = new CompletableFuture<>();
    private final AtomicInteger documentLinkRequests = new AtomicInteger();
    private final CompletableFuture<Either<List<CompletionItem>, CompletionList>> completionAnswer = new CompletableFuture<>();
    private final AtomicInteger completionRequests = new AtomicInteger();
    private MockTextDocumentService textDocumentService;

    public WaitGivesWayToAWriteActionTest() {
        super("*.foo");
    }

    public void testTheSemanticTokensGiveWayToAWriteAction() throws Exception {
        PsiFile file = open();

        int highlights = giveWay("the semantic tokens", semanticTokensAnswer, () -> semanticTokensRequests.get() > 0,
                () -> semanticTokensAnswer.complete(TOKENS), () -> highlight(file));

        assertEquals("the highlighting gave way without semantic tokens", 0, highlights);
        // The request went on: once the server answers, the highlighting shows its semantic tokens
        semanticTokensAnswer.complete(TOKENS);
        PlatformTestUtil.waitWithEventsDispatching("the semantic tokens come",
                () -> ReadAction.compute(() -> highlight(file)) > 0, 30);
        assertEquals("the answer of the first request is used", 1, semanticTokensRequests.get());
    }

    public void testTheDocumentLinksGiveWayToAWriteAction() throws Exception {
        PsiFile file = open();
        var document = myFixture.getEditor().getDocument();
        var collector = new LSPDocumentLinkCollector(file, document);
        var link = new DocumentLink(new Range(new Position(0, 6), new Position(0, 9)), "file:///Foo");

        var highlights = giveWay("the document links", documentLinksAnswer, () -> documentLinkRequests.get() > 0,
                () -> documentLinksAnswer.complete(List.of(link)), collector::collect);

        assertNull("the highlighting gave way without document links", highlights);
        assertTrue("the document links are still to come", collector.isPending());
        // The request went on: the pass is told when the server answers, and the next one shows the document link
        var ready = new CompletableFuture<Void>();
        collector.whenReady(() -> ready.complete(null));
        documentLinksAnswer.complete(List.of(link));
        ready.get(30, TimeUnit.SECONDS);
        assertSize(1, Objects.requireNonNull(ReadAction.compute(() -> new LSPDocumentLinkCollector(file, document).collect())));
        assertEquals("the answer of the first request is used", 1, documentLinkRequests.get());
    }

    public void testTheIntentionsGiveWayToAWriteAction() throws Exception {
        PsiFile file = open();
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring())));
        var intention = new LSPIntentionAction0();
        CompletableFuture<Void> release = MockLanguageServer.INSTANCE.holdCodeActions();

        boolean available = giveWay("the intentions", release, () -> textDocumentService.codeActionRequests.get() > 0,
                () -> release.complete(null),
                () -> intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), file));

        assertFalse("the intention pass gave way without the intention", available);
        // The request went on: once the server answers, the intention is there, from the same request
        release.complete(null);
        PlatformTestUtil.waitWithEventsDispatching("the code actions come",
                () -> intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), file), 30);
        assertEquals("Inline constant", intention.getText());
        assertEquals("the answer of the first request is used", 1, textDocumentService.codeActionRequests.get());
    }

    public void testTheCompletionGivesWayToAWriteAction() throws Exception {
        CompletionContributor.EP.getPoint().registerExtension(new CompletionContributorEP("any",
                ParametersOfTheCompletion.class.getName(),
                Objects.requireNonNull(PluginManagerCore.getPlugin(PluginId.getId("com.redhat.devtools.lsp4ij")))),
                getTestRootDisposable());
        PsiFile file = open();
        // A first completion, which the server answers at once, gives the parameters of a completion at the caret
        myFixture.completeBasic();
        LookupManager.hideActiveLookup(myFixture.getProject());
        CompletionParameters parameters = Objects.requireNonNull(ParametersOfTheCompletion.parameters);
        // The next completion asks the server again
        ReadAction.run(() -> LSPFileSupport.getSupport(file).getCompletionSupport().cancel());

        List<String> items = giveWay("the completion", completionAnswer, () -> completionRequests.get() > 1,
                () -> completionAnswer.complete(Either.forLeft(List.of(new CompletionItem("Foobar")))),
                () -> complete(parameters));

        assertFalse("the completion gave way without the items of the server: " + items, items.contains("Foobar"));
    }

    /**
     * Waits for the language server with the given wait, in a read action on a pooled thread, and asserts that a write
     * action, which waits for the lock once the server has the request, doesn't wait for its answer.
     *
     * @param feature   the feature that waits, for the messages.
     * @param answer    the server's answer, held until the test completes it.
     * @param requested whether the server has the request.
     * @param answerNow completes the server's answer, when the wait didn't give way: the write action then waits for it,
     *                  and the test fails, rather than hangs.
     * @param wait      the wait for the server, which returns what the feature has.
     * @return what the feature has once it gave way.
     */
    private static <T> T giveWay(@NotNull String feature,
                                 @NotNull CompletableFuture<?> answer,
                                 @NotNull BooleanSupplier requested,
                                 @NotNull Runnable answerNow,
                                 @NotNull ThrowableComputable<T, Exception> wait) throws Exception {
        var answerLater = AppExecutorUtil.getAppScheduledExecutorService()
                .schedule(answerNow, HELD_ANSWER_SECONDS, TimeUnit.SECONDS);
        try {
            Future<T> result = ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.compute(wait));
            // The server has the request once the wait, which asks for it in its read action, is in that read action
            PlatformTestUtil.waitWithEventsDispatching(feature + " ask the language server", requested::getAsBoolean, 30);

            long start = System.nanoTime();
            WriteAction.run(() -> {
            });
            long waitedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            assertTrue("the write action waited " + waitedMs + " ms for the language server to answer " + feature,
                    waitedMs < 5_000);
            assertFalse("the language server answered " + feature + " before the write action ran", answer.isDone());
            return result.get(30, TimeUnit.SECONDS);
        } finally {
            answerLater.cancel(false);
        }
    }

    /**
     * Opens the file, with a language server which has semantic tokens, and whose answers to semantic tokens, document
     * links and the completions after the first one are held until the test completes them.
     */
    private @NotNull PsiFile open() throws Exception {
        var capabilities = MockLanguageServer.defaultServerCapabilities();
        capabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(
                new SemanticTokensLegend(List.of("class"), List.of()), true));
        MockLanguageServer.reset(() -> capabilities);
        textDocumentService = new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<SemanticTokens> semanticTokensFull(SemanticTokensParams params) {
                semanticTokensRequests.incrementAndGet();
                return semanticTokensAnswer;
            }

            @Override
            public CompletableFuture<List<DocumentLink>> documentLink(DocumentLinkParams params) {
                documentLinkRequests.incrementAndGet();
                return documentLinksAnswer;
            }

            @Override
            public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams params) {
                if (completionRequests.incrementAndGet() == 1) {
                    return CompletableFuture.completedFuture(
                            Either.forLeft(List.of(new CompletionItem("Foo"), new CompletionItem("Foobar"))));
                }
                return completionAnswer;
            }
        };
        MockLanguageServer.INSTANCE.setTextDocumentService(textDocumentService);
        PsiFile file = myFixture.configureByText("main.foo", TEXT);
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS);
        return file;
    }

    /**
     * Highlights the given file with its semantic tokens, and returns the number of highlights.
     */
    private static int highlight(@NotNull PsiFile file) {
        var holder = new HighlightInfoHolder(file);
        new LSPSemanticTokensHighlightVisitor().analyze(file, true, holder, () -> {
        });
        return holder.size();
    }

    /**
     * Completes with the given parameters, and returns the lookup strings of the items.
     */
    private static @NotNull List<String> complete(@NotNull CompletionParameters parameters) {
        var items = new ArrayList<String>();
        CompletionService.getCompletionService().performCompletion(parameters,
                result -> items.add(result.getLookupElement().getLookupString()));
        return items;
    }

    private static @NotNull CodeAction refactoring() {
        var refactoring = new CodeAction("Inline constant");
        refactoring.setKind(CodeActionKind.RefactorInline);
        return refactoring;
    }

    /**
     * A completion contributor which keeps the parameters of the last completion.
     */
    public static final class ParametersOfTheCompletion extends CompletionContributor {

        static volatile CompletionParameters parameters;

        @Override
        public void fillCompletionVariants(@NotNull CompletionParameters parameters, @NotNull CompletionResultSet result) {
            ParametersOfTheCompletion.parameters = parameters;
        }
    }
}
