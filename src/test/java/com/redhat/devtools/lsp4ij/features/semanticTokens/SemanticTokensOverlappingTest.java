/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.openapi.util.TextRange;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProvider;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;

import java.util.List;

/**
 * Overlapping semantic tokens, which a language server sends although LSP4IJ doesn't declare
 * {@code overlappingTokenSupport}, are all highlighted, in a file with its own PSI as in one without (#2348).
 */
public class SemanticTokensOverlappingTest extends LSPCodeInsightFixtureTestCase {

    // "foo" is a function, "fo" a variable which starts where it does, and "oo" a variable inside it; "bar" a function,
    // and "ba" a variable which starts where it does, and which no other token follows
    private static final SemanticTokens OVERLAPPING = new SemanticTokens(List.of(
            0, 1, 3, 0, 0,
            0, 0, 2, 1, 0,
            0, 1, 2, 1, 0,
            0, 3, 3, 0, 0,
            0, 0, 2, 1, 0));

    private static final List<String> HIGHLIGHTS = List.of(
            "1-3:LSP_VARIABLE", "1-4:LSP_FUNCTION", "2-4:LSP_VARIABLE", "5-7:LSP_VARIABLE", "5-8:LSP_FUNCTION");

    public SemanticTokensOverlappingTest() {
        super("*.luax", "*.xml");
    }

    public void testOverlappingTokensOfAFileWithItsOwnPsiAreAllHighlighted() {
        startServer();
        myFixture.configureByText("test.xml", "<foo bar=\"x\"/>\n");

        assertEquals(HIGHLIGHTS, semanticHighlights());
    }

    public void testOverlappingTokensOfAFileWithoutItsOwnPsiAreAllHighlighted() {
        startServer();
        var file = myFixture.configureByText("test.luax", " foo bar\n");

        assertEquals(HIGHLIGHTS, semanticHighlights());
        // The file view provider gives an offset the token which starts last at or before it and covers it, as a later
        // token takes the characters that it shares with an earlier one, and the earlier one keeps the others
        var viewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);
        assertNotNull(viewProvider);
        assertEquals(new TextRange(1, 3), viewProvider.getSemanticTokenTextRange(1));
        assertEquals(new TextRange(2, 4), viewProvider.getSemanticTokenTextRange(2));
        assertEquals(new TextRange(2, 4), viewProvider.getSemanticTokenTextRange(3));
        assertNull(viewProvider.getSemanticTokenTextRange(4));
        assertEquals(new TextRange(5, 7), viewProvider.getSemanticTokenTextRange(5));
        assertEquals("the end of bar, which ba doesn't cover", new TextRange(5, 8), viewProvider.getSemanticTokenTextRange(7));
    }

    private static void startServer() {
        var legend = new SemanticTokensLegend(List.of("function", "variable"), List.of());
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(legend, true));
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.setSemanticTokens(OVERLAPPING);
    }

    /**
     * Highlights the file, and returns its semantic highlights, as "start-end:key", in the order of their offsets and
     * keys.
     */
    private List<String> semanticHighlights() {
        return myFixture.doHighlighting()
                .stream()
                .filter(info -> info.forcedTextAttributesKey != null
                        && info.forcedTextAttributesKey.getExternalName().startsWith("LSP_"))
                .map(info -> info.getStartOffset() + "-" + info.getEndOffset() + ":"
                        + info.forcedTextAttributesKey.getExternalName())
                .sorted()
                .toList();
    }
}
