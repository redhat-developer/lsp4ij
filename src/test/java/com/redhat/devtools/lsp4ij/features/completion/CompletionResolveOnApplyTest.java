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
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionProposal;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionOptions;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * The insertion of a completion item, on the EDT, waits for its 'completionItem/resolve' only briefly: a slow resolve
 * doesn't freeze the IDE, the item is inserted as it is, and the additional text edits that its resolve brings, as an
 * auto-import, are applied once they come, if the text before the item hasn't changed since (#2434).
 */
public class CompletionResolveOnApplyTest extends LSPCompletionFixtureTestCase {

    private static final String TEXT = "// header\nf<caret>";
    // How long the server holds its answer when the insertion waits for it, which the insertion then waits for
    private static final long HELD_ANSWER_SECONDS = 20;

    // The completion item that the test accepted
    private LSPCompletionProposal proposal;
    // What the completion feature of the language server says for shouldResolveOnApply
    private volatile boolean resolveOnApply = true;

    public CompletionResolveOnApplyTest() {
        super("*.ts");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setCompletionFeature(new LSPCompletionFeature() {
                    @Override
                    public boolean shouldResolveOnApply(@NotNull CompletionItem item, @NotNull PsiFile file) {
                        return resolveOnApply;
                    }
                });
            }
        };
    }

    public void testASlowResolveDoesNotHoldTheInsertionAndItsAdditionalTextEditsComeLater() {
        var resolve = new CompletableFuture<CompletionItem>();
        complete(resolve);

        long waitedMs = select("foo", resolve);

        assertTrue("the insertion waited " + waitedMs + " ms for the resolve", waitedMs < 5_000);
        assertEquals("the item is inserted as it is", "// header\nfoo", text());
        // The resolve answers: its auto-import is applied
        resolve.complete(withImport());
        awaitLateAdditionalTextEdits();
        assertEquals("import x;\n// header\nfoo", text());
    }

    public void testTheLateAdditionalTextEditsAreDroppedWhenTheTextBeforeTheItemChanged() {
        var resolve = new CompletableFuture<CompletionItem>();
        complete(resolve);
        select("foo", resolve);
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                () -> myFixture.getEditor().getDocument().insertString(0, "// first\n"));

        resolve.complete(withImport());
        awaitLateAdditionalTextEdits();

        assertEquals("the auto-import, whose position is no longer right, is dropped",
                "// first\n// header\nfoo", text());
    }

    public void testAClientWhichDoesNotResolveOnApplyInsertsTheItemWithoutItsResolve() {
        // As a client whose language server resolves only documentation
        resolveOnApply = false;
        var resolve = new CompletableFuture<CompletionItem>();
        complete(resolve);

        long waitedMs = select("foo", resolve);

        assertTrue("the insertion waited " + waitedMs + " ms for the resolve", waitedMs < 5_000);
        assertNull("no additional text edits of the resolve are to come", proposal.getLateAdditionalTextEditsDone());
        assertEquals("the item is inserted as the completion gave it", "// header\nfoo", text());
    }

    public void testAResolveWhichAnswersInTimeIsInsertedWithTheItem() {
        complete(CompletableFuture.completedFuture(withImport()));

        select("foo", null);

        assertEquals("import x;\n// header\nfoo", text());
    }

    /**
     * Opens the file and completes at its caret, with a language server which resolves each item with the given
     * answer.
     */
    private void complete(@NotNull CompletableFuture<CompletionItem> resolve) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCompletionProvider(new CompletionOptions(true, null));
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getTextDocumentService().setResolveCompletionItemProcessor(unresolved -> resolve);
        assertCompletion("test.ts", TEXT, "[{\"label\": \"foo\"}, {\"label\": \"foobar\"}]", "foo", "foobar");
    }

    /**
     * Accepts the item of the given lookup string, and returns how long its insertion took, in milliseconds. A held
     * resolve is answered after a while, so that an insertion which waits for it fails the test rather than hangs.
     */
    /**
     * Waits until the additional text edits of the resolve, which answered after the insertion, are applied or dropped.
     */
    private void awaitLateAdditionalTextEdits() {
        var done = proposal.getLateAdditionalTextEditsDone();
        assertNotNull("the additional text edits of the resolve are to come", done);
        PlatformTestUtil.waitWithEventsDispatching("the additional text edits of the resolve are applied or dropped",
                done::isDone, 10);
    }

    private long select(@NotNull String lookupString, CompletableFuture<CompletionItem> heldResolve) {
        var answerLater = heldResolve == null ? null : AppExecutorUtil.getAppScheduledExecutorService()
                .schedule(() -> heldResolve.complete(withImport()), HELD_ANSWER_SECONDS, TimeUnit.SECONDS);
        try {
            var element = lookupElement(lookupString);
            proposal = (LSPCompletionProposal) element.getObject();
            long start = System.nanoTime();
            myFixture.selectItem(element);
            return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        } finally {
            if (answerLater != null) {
                answerLater.cancel(false);
            }
        }
    }

    /**
     * Returns the resolved item foo, with an auto-import at the start of the file.
     */
    private static @NotNull CompletionItem withImport() {
        var resolved = new CompletionItem("foo");
        resolved.setAdditionalTextEdits(List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), "import x;\n")));
        return resolved;
    }

    private @NotNull String text() {
        return myFixture.getEditor().getDocument().getText();
    }

    private LookupElement lookupElement(@NotNull String lookupString) {
        return Stream.of(myFixture.getLookupElements())
                .filter(element -> lookupString.equals(element.getLookupString()))
                .findFirst()
                .orElseThrow();
    }
}
