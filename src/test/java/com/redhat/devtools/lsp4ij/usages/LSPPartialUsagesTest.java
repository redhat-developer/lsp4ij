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
package com.redhat.devtools.lsp4ij.usages;

import com.intellij.find.findUsages.FindUsagesOptions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.usageView.UsageInfo;
import com.intellij.usages.Usage;
import com.intellij.usages.UsageInfo2UsageAdapter;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentFile;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ProgressParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.TextDocumentContentRegistrationOptions;
import org.eclipse.lsp4j.WorkspaceServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * Find Usages sends its references with a partial result token, and shows the references that a language server
 * reports as partial results as they come, before its answer, which then has the others (#2244).
 */
public class LSPPartialUsagesTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "class ArgNode {}\nArgNode node = new ArgNode();\n";
    private static final Range DECLARATION = range(0, 6, 13);
    private static final Range TYPE_REFERENCE = range(1, 0, 7);
    private static final Range CONSTRUCTOR_REFERENCE = range(1, 19, 26);
    private static final String LIBRARY = "lsp-source:///stdlib/Library.foo";
    private static final String LIBRARY_TEXT = "module stdlib;\nclass Library {}";
    // "Library" on the second line of LIBRARY_TEXT
    private static final Range LIBRARY_REFERENCE = range(1, 6, 13);

    public LSPPartialUsagesTest() {
        super("*.foo");
    }

    public void testTheReferencesReportedAsPartialResultsShowBeforeTheAnswer() throws Exception {
        var answer = new CompletableFuture<List<? extends Location>>();
        var partialResultTokens = new CopyOnWriteArrayList<String>();
        MockLanguageServer.reset();
        streamReferences(answer, partialResultTokens, uri -> List.of(new Location(uri, TYPE_REFERENCE), new Location(uri, CONSTRUCTOR_REFERENCE)));
        var usages = new CopyOnWriteArrayList<Usage>();

        var search = findUsages(usages);

        PlatformTestUtil.waitWithEventsDispatching("the partial references show before the answer",
                () -> usages.size() == 2, IN_MEMORY_TIMEOUT_SECONDS);
        assertFalse("the search goes on until the answer", search.isDone());
        assertEquals(1, partialResultTokens.size());
        assertTrue(partialResultTokens.toString(), partialResultTokens.get(0).startsWith("lsp4ij-partial-"));

        // The answer of a server which reported all its references as partial results
        answer.complete(List.of());
        search.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertSameElements(usages.stream().map(LSPPartialUsagesTest::textRangeOf).toList(),
                toTextRange(TYPE_REFERENCE), toTextRange(CONSTRUCTOR_REFERENCE));
    }

    public void testAReferenceInADocumentThatTheServerProvidesShowsBeforeTheAnswer() throws Exception {
        // A server which provides the documents of its own scheme with workspace/textDocumentContent
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var workspace = new WorkspaceServerCapabilities();
            workspace.setTextDocumentContent(new TextDocumentContentRegistrationOptions(List.of("lsp-source")));
            capabilities.setWorkspace(workspace);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getWorkspaceService().setDocumentContent(LIBRARY, LIBRARY_TEXT);
        var answer = new CompletableFuture<List<? extends Location>>();
        streamReferences(answer, new CopyOnWriteArrayList<>(), uri -> List.of(new Location(LIBRARY, LIBRARY_REFERENCE)));
        var usages = new CopyOnWriteArrayList<Usage>();

        var search = findUsages(usages);

        PlatformTestUtil.waitWithEventsDispatching("the partial reference in the document of the server shows before the answer",
                () -> usages.size() == 1, IN_MEMORY_TIMEOUT_SECONDS);
        assertFalse("the search goes on until the answer", search.isDone());
        var usage = usageOf(usages.get(0));
        var file = LSPIJUtils.getFile(usage);
        assertInstanceOf(file, DocumentContentFile.class);
        assertEquals(LIBRARY, file.getUrl());
        // "Library" in "class Library {}"
        assertEquals(new TextRange(21, 28), usage.getTextRange());

        answer.complete(List.of());
        search.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        assertEquals(1, usages.size());
    }

    public void testThePartialResultsOfARequestWhichFailsAtOnceAreNoLongerTaken() throws Exception {
        MockLanguageServer.reset();
        PsiFile file = myFixture.configureByText("main.foo", TEXT);
        var ls = LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS).get(0);
        var taken = new CopyOnWriteArrayList<Object>();
        var partial = LSPUsageSupport.PartialUsages.register(ls, usages -> {
        }, value -> {
            taken.add(value);
            return List.<Location>of();
        }, locations -> List.of());
        assertNotNull(partial);

        // As a search cancelled before its request is sent: CancellationSupport.execute throws
        assertThrows(ProcessCanceledException.class, () -> LSPUsageSupport.PartialUsages.withAnswer(partial, () -> {
            throw new ProcessCanceledException();
        }));

        var client = ls.getServerWrapper().getLanguageClient();
        assertNotNull(client);
        client.getProgressManager().notifyProgress(new ProgressParams(Either.forLeft(partial.token), Either.forRight(List.of())));
        assertEquals("the partial results of the request are unregistered", List.of(), taken);
    }

    /**
     * Answers the references with the given answer, after reporting the given references in the document, each as a
     * partial result of its own, when the request has a partial result token, which the given list then has.
     */
    private static void streamReferences(@NotNull CompletableFuture<List<? extends Location>> answer,
                                         @NotNull List<String> partialResultTokens,
                                         @NotNull Function<String, List<Location>> references) {
        MockLanguageServer.INSTANCE.setTextDocumentService(new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
                var token = params.getPartialResultToken();
                partialResultTokens.add(token != null ? token.getLeft() : "none");
                if (token != null) {
                    // A server which streams its references, and answers with none once it has reported them all
                    var client = MockLanguageServer.INSTANCE.getRemoteProxies().get(MockLanguageServer.INSTANCE.getRemoteProxies().size() - 1);
                    for (var reference : references.apply(params.getTextDocument().getUri())) {
                        client.notifyProgress(new ProgressParams(token, Either.forRight(List.of(reference))));
                    }
                }
                return answer;
            }
        });
    }

    /**
     * Opens the file and finds the usages of its class in a background thread, as Find Usages does, into the given list.
     */
    private @NotNull Future<?> findUsages(@NotNull List<Usage> usages) throws Exception {
        PsiFile file = myFixture.configureByText("main.foo", TEXT);
        LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var element = new LSPUsageTriggeredPsiElement(file, toTextRange(DECLARATION));
        var options = new FindUsagesOptions(file.getProject());
        return ApplicationManager.getApplication().executeOnPooledThread(() ->
                new LSPUsageSearcher().processElementUsages(element, usages::add, options));
    }

    private static @NotNull LSPUsagePsiElement usageOf(@NotNull Usage usage) {
        UsageInfo usageInfo = ((UsageInfo2UsageAdapter) usage).getUsageInfo();
        return ((LSPUsageViewElement) usageInfo.getElement()).getUsage();
    }

    private static @NotNull TextRange textRangeOf(@NotNull Usage usage) {
        return usageOf(usage).getTextRange();
    }

    private static @NotNull Range range(int line, int startCharacter, int endCharacter) {
        return new Range(new Position(line, startCharacter), new Position(line, endCharacter));
    }

    private @NotNull TextRange toTextRange(@NotNull Range range) {
        var document = myFixture.getEditor().getDocument();
        return new TextRange(LSPIJUtils.toOffset(range.getStart(), document), LSPIJUtils.toOffset(range.getEnd(), document));
    }
}
