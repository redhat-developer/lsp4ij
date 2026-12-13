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
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl;
import com.intellij.codeInsight.daemon.impl.EditorTracker;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.openapi.editor.Editor;
import com.intellij.testFramework.EditorTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService.SemanticTokensRequest;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.IntStream;

/**
 * The first highlighting of a file that is not visible whole, when the semantic tokens of the whole file are slow,
 * shows the semantic tokens of its visible range, until those of the whole file come and replace them (#2240).
 */
public class SemanticTokensVisibleRangeTest extends LSPCodeInsightFixtureTestCase {

    private static final String FILE_NAME = "test.luax";

    private static final int LINES = 40;

    // 40 lines of "foo"
    private static final String TEXT = "foo\n".repeat(LINES);

    // "foo" of each line is a function
    private static final SemanticTokens FULL_TOKENS = tokensOfLines(LINES, 0);

    // "foo" of the first 3 lines is a keyword, so that the colors tell which answer shows
    private static final SemanticTokens VISIBLE_RANGE_TOKENS = tokensOfLines(3, 1);

    // Longer than the 100 ms that the first highlighting waits for the semantic tokens of the whole file
    private static final long SLOW_MILLIS = 500;

    private static final List<String> FUNCTIONS = IntStream.range(0, LINES)
            .mapToObj(line -> (line * 4) + "-" + (line * 4 + 3) + ":LSP_FUNCTION")
            .sorted()
            .toList();

    public SemanticTokensVisibleRangeTest() {
        super("*.luax");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LSPSemanticTokensHighlightVisitor.setVisibleRangeDelayMillis(-1);
        } finally {
            super.tearDown();
        }
    }

    public void testTheFirstHighlightingShowsTheVisibleRangeUntilTheWholeFileComes() throws Exception {
        var full = new CompletableFuture<SemanticTokens>();
        startServer(true, request -> request.method().equals("range")
                ? CompletableFuture.completedFuture(VISIBLE_RANGE_TOKENS)
                : full);
        configureWithFirstLinesVisible();

        assertEquals(List.of("0-3:LSP_KEYWORD", "4-7:LSP_KEYWORD", "8-11:LSP_KEYWORD"), semanticHighlights(myFixture.doHighlighting()));
        var requests = requests();
        // The highlighting asks for the whole file, then for the visible range, but each request is sent once the
        // language servers of the file are known, which a slow runner can delay, so they can come the other way round
        assertSameElements(requests.stream().map(SemanticTokensRequest::method).toList(), "full", "range");
        var range = requests.stream().filter(request -> request.method().equals("range")).findFirst().orElseThrow().range();
        assertEquals(0, range.getStart().getLine());
        assertTrue("The range is the visible one, not the whole file: " + range, range.getEnd().getLine() < LINES - 1);

        // The semantic tokens of the whole file replace those of the visible range, without an edit
        whileTheDaemonRuns(() -> {
            full.complete(FULL_TOKENS);
            PlatformTestUtil.waitWithEventsDispatching("the semantic tokens of the whole file must replace those of the visible range",
                    () -> FUNCTIONS.equals(currentSemanticHighlights()), IN_MEMORY_TIMEOUT_SECONDS);
        });
        assertEquals(2, requests().size());
    }

    public void testAQuickServerIsAskedForTheWholeFileOnly() {
        // A server that answers before the highlighting asks for the visible range, also on a slow runner
        LSPSemanticTokensHighlightVisitor.setVisibleRangeDelayMillis(TimeUnit.SECONDS.toMillis(IN_MEMORY_TIMEOUT_SECONDS));
        startServer(true, request -> CompletableFuture.completedFuture(FULL_TOKENS));
        configureWithFirstLinesVisible();

        assertEquals(FUNCTIONS, semanticHighlights(myFixture.doHighlighting()));
        assertEquals(List.of(new SemanticTokensRequest("full", 1, null)), requests());
    }

    public void testALaterHighlightingKeepsTheColorsShownLastWithoutAskingForTheVisibleRange() {
        // The first highlighting waits for the semantic tokens of the whole file, also on a slow runner. Had it asked
        // for those of the visible range, the answer for the whole file would restart the daemon once it came after the
        // highlighting, and the restart could run in the later highlighting, which this test is about, and which the
        // test framework forbids: "PSI/document/model changes are not allowed during highlighting"
        LSPSemanticTokensHighlightVisitor.setVisibleRangeDelayMillis(TimeUnit.SECONDS.toMillis(IN_MEMORY_TIMEOUT_SECONDS));
        startServer(true, request -> CompletableFuture.completedFuture(FULL_TOKENS));
        configureWithFirstLinesVisible();
        assertEquals(FUNCTIONS, semanticHighlights(myFixture.doHighlighting()));
        assertEquals(List.of(new SemanticTokensRequest("full", 1, null)), requests());

        // The later highlighting waits as long as outside tests, which the slow answer takes longer than
        LSPSemanticTokensHighlightVisitor.setVisibleRangeDelayMillis(-1);
        MockLanguageServer.INSTANCE.getTextDocumentService().setSemanticTokensProcessor(request -> request.method().equals("range")
                ? CompletableFuture.completedFuture(VISIBLE_RANGE_TOKENS)
                : slowly(FULL_TOKENS));
        myFixture.type("x");
        myFixture.doHighlighting();
        var requests = requests();
        assertEquals(List.of("full"), requests.subList(1, requests.size()).stream()
                .map(SemanticTokensRequest::method).toList());
    }

    public void testAServerWithoutRangeIsAskedForTheWholeFileOnly() {
        startServer(false, request -> slowly(FULL_TOKENS));
        configureWithFirstLinesVisible();

        assertEquals(FUNCTIONS, semanticHighlights(myFixture.doHighlighting()));
        assertEquals(List.of(new SemanticTokensRequest("full", 1, null)), requests());
    }

    public void testAFileVisibleWholeIsAskedForTheWholeFileOnly() {
        startServer(true, request -> slowly(FULL_TOKENS));
        myFixture.configureByText(FILE_NAME, TEXT);
        EditorTestUtil.setEditorVisibleSize(myFixture.getEditor(), 80, LINES + 10);

        assertEquals(FUNCTIONS, semanticHighlights(myFixture.doHighlighting()));
        assertEquals(List.of(new SemanticTokensRequest("full", 1, null)), requests());
    }

    public void testAVisibleRangeWithoutTokensWaitsForTheWholeFile() {
        startServer(true, request -> request.method().equals("range")
                ? CompletableFuture.completedFuture(new SemanticTokens(List.of()))
                : slowly(FULL_TOKENS));
        configureWithFirstLinesVisible();

        assertEquals(FUNCTIONS, semanticHighlights(myFixture.doHighlighting()));
        // In either order, as in testTheFirstHighlightingShowsTheVisibleRangeUntilTheWholeFileComes
        assertSameElements(requests().stream().map(SemanticTokensRequest::method).toList(), "full", "range");
    }

    private void configureWithFirstLinesVisible() {
        myFixture.configureByText(FILE_NAME, TEXT);
        // 5 lines of the 40 are visible
        EditorTestUtil.setEditorVisibleSize(myFixture.getEditor(), 80, 5);
    }

    /**
     * Returns the semantic tokens of the "foo" of the first given lines, with the given token type.
     */
    private static SemanticTokens tokensOfLines(int lines, int tokenType) {
        var data = new ArrayList<Integer>();
        IntStream.range(0, lines).forEach(line -> data.addAll(List.of(line == 0 ? 0 : 1, 0, 3, tokenType, 0)));
        return new SemanticTokens(data);
    }

    /**
     * Returns the given answer of a slow language server: after {@value #SLOW_MILLIS} ms.
     */
    private static CompletableFuture<SemanticTokens> slowly(SemanticTokens tokens) {
        var answer = new CompletableFuture<SemanticTokens>();
        AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> answer.complete(tokens), SLOW_MILLIS, TimeUnit.MILLISECONDS);
        return answer;
    }

    private static void startServer(boolean range, Function<SemanticTokensRequest, CompletableFuture<SemanticTokens>> answers) {
        var options = new SemanticTokensWithRegistrationOptions(new SemanticTokensLegend(List.of("function", "keyword"), List.of()), true, range);
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(options);
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.getTextDocumentService().setSemanticTokensProcessor(answers);
    }

    /**
     * Returns the semantic tokens requests that the language server has read so far, in order, as a snapshot: the list
     * of the server is appended to as it reads a request, which a sub-list of it, a view, doesn't survive.
     */
    private static List<SemanticTokensRequest> requests() {
        return List.copyOf(MockLanguageServer.INSTANCE.getTextDocumentService().getSemanticTokensRequests());
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    /**
     * Runs the given test while the daemon highlights the editor by its timer, as when the editor is shown.
     */
    private void whileTheDaemonRuns(ThrowingRunnable test) throws Exception {
        var daemon = (DaemonCodeAnalyzerImpl) DaemonCodeAnalyzer.getInstance(myFixture.getProject());
        var editors = EditorTracker.getInstance(myFixture.getProject());
        setActiveEditors(editors, List.of(myFixture.getEditor()));
        daemon.setUpdateByTimerEnabled(true);
        try {
            test.run();
        } finally {
            daemon.setUpdateByTimerEnabled(false);
            setActiveEditors(editors, List.of());
            waitForDaemonCodeAnalyzerFinished();
        }
    }

    /**
     * Sets the active editors, which recent IntelliJ versions, such as 2026.2.3 and 2026.3, do with
     * {@code setActiveEditorsInTests}, and earlier ones, such as 2025.3, with {@code setActiveEditors}.
     */
    private static void setActiveEditors(EditorTracker editors, List<Editor> active) throws Exception {
        Method setter;
        try {
            setter = EditorTracker.class.getMethod("setActiveEditorsInTests", List.class);
        } catch (NoSuchMethodException earlierVersion) {
            setter = EditorTracker.class.getMethod("setActiveEditors", List.class);
        }
        setter.invoke(editors, active);
    }

    /**
     * Returns the semantic highlights that the editor shows.
     */
    private List<String> currentSemanticHighlights() {
        var document = myFixture.getEditor().getDocument();
        return semanticHighlights(DaemonCodeAnalyzerImpl.getHighlights(document, null, myFixture.getProject()));
    }

    /**
     * Returns the semantic highlights among the given ones, as "start-end:key", in the order of their offsets.
     */
    private static List<String> semanticHighlights(List<HighlightInfo> highlights) {
        return highlights
                .stream()
                .filter(info -> info.forcedTextAttributesKey != null
                        && info.forcedTextAttributesKey.getExternalName().startsWith("LSP_"))
                .map(info -> info.getStartOffset() + "-" + info.getEndOffset() + ":"
                        + info.forcedTextAttributesKey.getExternalName())
                .sorted()
                .toList();
    }
}
