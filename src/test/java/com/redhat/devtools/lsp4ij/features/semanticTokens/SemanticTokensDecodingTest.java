/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.redhat.devtools.lsp4ij.fixtures.LSPSemanticTokensFixtureTestCase;
import org.jetbrains.annotations.NotNull;

/**
 * The decoding of the semantic tokens of a language server into the ranges of a file, for answers that a language
 * server can get wrong: characters outside the BMP, tokens of length 0, tokens outside the file or past the end of their
 * line, and types and modifiers outside the legend.
 */
public class SemanticTokensDecodingTest extends LSPSemanticTokensFixtureTestCase {

    private static final String LEGEND = """
            {
              "legend": {
                "tokenTypes": ["variable", "function", "comment"],
                "tokenModifiers": ["readonly", "deprecated"]
              },
              "full": true
            }""";

    public SemanticTokensDecodingTest() {
        super("*.luax");
    }

    public void testATokenAfterACharacterOutsideTheBmpIsAtItsUtf16Position() {
        // The emoji is two UTF-16 code units, as in the positions of LSP and in the offsets of IntelliJ
        assertDecoded("😀 x = f(1)",
                tokens(0, 3, 1, 0, 0,
                        0, 4, 1, 1, 0),
                "😀 <LSP_VARIABLE>x</LSP_VARIABLE> = <LSP_FUNCTION>f</LSP_FUNCTION>(1)");
    }

    public void testATokenOfLengthZeroIsSkipped() {
        // The next token on its line is still relative to the skipped one
        assertDecoded("x = f(1)",
                tokens(0, 0, 0, 0, 0,
                        0, 4, 1, 1, 0),
                "x = <LSP_FUNCTION>f</LSP_FUNCTION>(1)");
    }

    public void testATokenOnALinePastTheEndOfTheFileIsSkipped() {
        assertDecoded("x = 1",
                tokens(0, 0, 1, 0, 0,
                        5, 0, 1, 1, 0),
                "<LSP_VARIABLE>x</LSP_VARIABLE> = 1");
    }

    public void testATokenThatEndsPastTheEndOfTheFileIsSkipped() {
        assertDecoded("x = f",
                tokens(0, 0, 1, 0, 0,
                        0, 4, 3, 1, 0),
                "<LSP_VARIABLE>x</LSP_VARIABLE> = f");
    }

    public void testATokenWithATypeOutsideTheLegendHasNoColor() {
        // The inspector shows a token without a color as null. The next token on its line is still relative to it
        assertDecoded("x = f(1)",
                tokens(0, 0, 1, 9, 0,
                        0, 4, 1, 1, 0),
                "<null>x</null> = <LSP_FUNCTION>f</LSP_FUNCTION>(1)");
    }

    public void testTheModifiersOutsideTheLegendAreIgnored() {
        // readonly, and two bits that the legend doesn't have
        assertDecoded("x = 1",
                tokens(0, 0, 1, 0, 1 | 1 << 5 | 1 << 30),
                "<LSP_READONLY_VARIABLE>x</LSP_READONLY_VARIABLE> = 1");
    }

    public void testAMultilineTokenIsColoredOnAllItsLines() {
        // The client capabilities declare multilineTokenSupport
        assertDecoded("--[[ a\nb ]] x = 1",
                tokens(0, 0, 11, 2, 0,
                        1, 5, 1, 0, 0),
                "<LSP_COMMENT>--[[ a\nb ]]</LSP_COMMENT> <LSP_VARIABLE>x</LSP_VARIABLE> = 1");
    }

    public void testATokenThatStartsPastTheEndOfItsLineIsSkipped() {
        // The first line has 5 characters: a token at character 7 is not on the next line
        assertDecoded("x = 1\nfoo = 2",
                tokens(0, 7, 2, 0, 0),
                "x = 1\nfoo = 2");
    }

    public void testATokenThatStartsAtTheEndOfItsLineIsSkipped() {
        // The first line has 5 characters: a token at character 5 starts with the line break
        assertDecoded("x = 1\nfoo = 2",
                tokens(0, 5, 2, 0, 0),
                "x = 1\nfoo = 2");
    }

    public void testATokenAfterAnotherOnItsLineThatStartsPastTheEndOfTheLineIsSkipped() {
        // On the second line, which has 7 characters, a token at character 0 and one at 0 + 9
        assertDecoded("x = 1\nfoo = 2\nbar = 3",
                tokens(1, 0, 3, 0, 0,
                        0, 9, 1, 0, 0,
                        1, 0, 3, 1, 0),
                "x = 1\n<LSP_VARIABLE>foo</LSP_VARIABLE> = 2\n<LSP_FUNCTION>bar</LSP_FUNCTION> = 3");
    }

    private void assertDecoded(@NotNull String text, @NotNull String tokens, @NotNull String expected) {
        assertSemanticTokens("test.luax", text, LEGEND, tokens, expected);
    }

    /**
     * Returns the JSON of semantic tokens with the given data, five integers per token: the line delta, the start
     * character delta, the length, the token type index and the token modifier bits.
     */
    private static @NotNull String tokens(int... data) {
        var json = new StringBuilder("{\"data\": [");
        for (int i = 0; i < data.length; i++) {
            json.append(i > 0 ? ", " : "").append(data[i]);
        }
        return json.append("]}").toString();
    }
}
