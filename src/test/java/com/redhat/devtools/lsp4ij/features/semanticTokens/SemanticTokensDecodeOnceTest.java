/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.psi.PsiFile;
import com.intellij.openapi.util.TextRange;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProvider;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.sun.management.ThreadMXBean;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.jetbrains.annotations.NotNull;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * The semantic tokens of an answer are decoded once, for all the highlighting passes that show them, and a pass
 * keeps nothing per character of the document (#2347).
 */
public class SemanticTokensDecodeOnceTest extends LSPCodeInsightFixtureTestCase {

    // Five tokens a line: 50,000 tokens
    private static final int LINES = 10_000;
    private static final int TOKENS = 5 * LINES;
    private static final SemanticTokensLegend LEGEND = new SemanticTokensLegend(List.of("function", "variable"),
            List.of("readonly", "deprecated"));

    public SemanticTokensDecodeOnceTest() {
        super("*.luax", "*.xml");
    }

    public void testAnAnswerIsDecodedOnceForThePassesThatShowIt() {
        var file = open("test.luax", "aaa bbb ccc ddd eee\n");
        assertEquals(TOKENS, countSemanticHighlights());
        var shown = LSPFileSupport.getSupport(file).getSemanticTokensSupport().getShownTokens();
        assertNotNull(shown);
        var decoded = shown.data().getDecodedTokens();
        assertNotNull("the highlighting decodes the answer", decoded);
        assertEquals(TOKENS, decoded.count());

        // A second pass over the unchanged file, which shows the same answer
        DaemonCodeAnalyzer.getInstance(myFixture.getProject()).restart(file, "test: highlight again");
        assertEquals(TOKENS, countSemanticHighlights());

        var shownAgain = LSPFileSupport.getSupport(file).getSemanticTokensSupport().getShownTokens();
        assertNotNull(shownAgain);
        assertSame("the second pass shows the same answer", shown.data(), shownAgain.data());
        assertSame("the second pass doesn't decode the answer again", decoded, shownAgain.data().getDecodedTokens());
        // The file view provider of a file without its own language has the tokens of the answer, which the second
        // pass doesn't add again
        var viewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);
        assertNotNull(viewProvider);
        assertNull("the file view provider has the tokens of the answer", viewProvider.semanticTokenAdder(decoded,
                SemanticTokenTypeResolver.BUILT_IN));
        int lastLine = (LINES - 1) * "aaa bbb ccc ddd eee\n".length();
        assertEquals(new TextRange(lastLine + 16, lastLine + 19), viewProvider.getSemanticTokenTextRange(lastLine + 17));
    }

    public void testAPassWhichShowsADecodedAnswerAllocatesLittle() {
        var file = open("test.xml", "<aaa bbb='1' ccc='2' ddd='3' eee='4'/>\n");
        var shown = LSPFileSupport.getSupport(file).getSemanticTokensSupport().getShownTokens();
        assertNotNull(shown);
        // An answer that no pass has decoded yet, with the same tokens
        var data = new SemanticTokensData(shown.data().getSemanticTokens(), LEGEND,
                new DefaultSemanticTokensColorsProvider(),
                awaitLanguageServers(file).get(0).getClientFeatures().getSemanticTokensFeature());
        var document = myFixture.getEditor().getDocument();
        var highlights = new ArrayList<TextAttributesKey>(TOKENS);
        LazyHighlightInfo.Consumer collect = (start, end, colorKey) -> highlights.add(colorKey);

        long first = allocatedBytes(() -> data.highlight(file, document, collect));
        assertEquals(TOKENS, highlights.size());
        highlights.clear();
        long second = allocatedBytes(() -> data.highlight(file, document, collect));
        assertEquals(TOKENS, highlights.size());

        // The first pass decodes the answer: four integers per token. The second one uses them again, and allocates
        // less than half of them
        assertTrue("the first pass allocates the decoded tokens, but allocated " + first + " bytes",
                first >= 16L * TOKENS);
        assertTrue("the second pass doesn't decode the answer again, but allocated " + second + " bytes",
                second < 8L * TOKENS);
    }

    /**
     * Opens a file of {@value #LINES} lines with the given line, whose semantic tokens are five of length 3 on each
     * line, as the language server answers, and highlights it.
     */
    private @NotNull PsiFile open(@NotNull String name, @NotNull String line) {
        var data = new ArrayList<Integer>(5 * TOKENS);
        int[] starts = starts(line);
        for (int i = 0; i < LINES; i++) {
            for (int token = 0; token < 5; token++) {
                int delta = token == 0 ? starts[0] : starts[token] - starts[token - 1];
                data.addAll(List.of(token == 0 && i > 0 ? 1 : 0, delta, 3, token % 2, 0));
            }
        }
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(LEGEND, true));
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.setSemanticTokens(new SemanticTokens(data));
        var file = myFixture.configureByText(name, line.repeat(LINES));
        myFixture.doHighlighting();
        return file;
    }

    /**
     * Returns the start offsets of the five words of three letters of the given line.
     */
    private static int @NotNull [] starts(@NotNull String line) {
        int[] starts = new int[5];
        int found = 0;
        for (int i = 0; found < 5; i++) {
            if (Character.isLetter(line.charAt(i)) && line.charAt(i) == line.charAt(i + 1)
                    && line.charAt(i) == line.charAt(i + 2)) {
                starts[found++] = i;
                i += 2;
            }
        }
        return starts;
    }

    private int countSemanticHighlights() {
        return (int) myFixture.doHighlighting()
                .stream()
                .filter(info -> info.forcedTextAttributesKey != null
                        && info.forcedTextAttributesKey.getExternalName().startsWith("LSP_"))
                .count();
    }

    /**
     * Returns the number of bytes that the current thread allocates to run the given action.
     */
    private static long allocatedBytes(@NotNull Runnable action) {
        var threads = (ThreadMXBean) ManagementFactory.getThreadMXBean();
        long before = threads.getCurrentThreadAllocatedBytes();
        action.run();
        return threads.getCurrentThreadAllocatedBytes() - before;
    }
}
