/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.openapi.editor.DefaultLanguageHighlighterColors;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import org.eclipse.lsp4j.SemanticTokenModifiers;
import org.eclipse.lsp4j.SemanticTokenTypes;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The colors of the semantic tokens of the default library (the modifier defaultLibrary): IntelliJ's colors of built-in
 * names for its symbols, and the color of its functions for its methods.
 */
public class SemanticTokensDefaultLibraryTest extends BasePlatformTestCase {

    private static final List<String> DEFAULT_LIBRARY = List.of(SemanticTokenModifiers.DefaultLibrary);

    public void testTheSymbolsOfTheDefaultLibraryHaveTheColorOfBuiltInNames() {
        // As TypeScript's console and Math, Lua's math and Go's int
        for (String tokenType : List.of(SemanticTokenTypes.Variable, SemanticTokenTypes.Property,
                SemanticTokenTypes.Namespace, SemanticTokenTypes.Class, SemanticTokenTypes.Enum,
                SemanticTokenTypes.Interface, SemanticTokenTypes.Struct, SemanticTokenTypes.Type)) {
            assertColor(tokenType, DEFAULT_LIBRARY, SemanticTokensHighlightingColors.DEFAULT_LIBRARY_SYMBOL);
        }
        assertEquals(DefaultLanguageHighlighterColors.PREDEFINED_SYMBOL,
                SemanticTokensHighlightingColors.DEFAULT_LIBRARY_SYMBOL.getFallbackAttributeKey());
    }

    public void testTheMethodsOfTheDefaultLibraryHaveTheColorOfItsFunctions() {
        // As TypeScript's console.log, whose type member is a method
        assertColor(SemanticTokenTypes.Method, DEFAULT_LIBRARY, SemanticTokensHighlightingColors.DEFAULT_LIBRARY_FUNCTION);
        assertColor("member", DEFAULT_LIBRARY, SemanticTokensHighlightingColors.DEFAULT_LIBRARY_FUNCTION);
        assertColor(SemanticTokenTypes.Function, DEFAULT_LIBRARY, SemanticTokensHighlightingColors.DEFAULT_LIBRARY_FUNCTION);
    }

    public void testTheDefaultLibraryDecidesWhateverTheOtherModifiers() {
        assertColor(SemanticTokenTypes.Variable, List.of(SemanticTokenModifiers.Readonly, SemanticTokenModifiers.DefaultLibrary),
                SemanticTokensHighlightingColors.DEFAULT_LIBRARY_SYMBOL);
        assertColor(SemanticTokenTypes.Method, List.of(SemanticTokenModifiers.Static, SemanticTokenModifiers.DefaultLibrary),
                SemanticTokensHighlightingColors.DEFAULT_LIBRARY_FUNCTION);
    }

    public void testOtherTokensKeepTheirColors() {
        assertColor(SemanticTokenTypes.Variable, List.of(), SemanticTokensHighlightingColors.VARIABLE);
        assertColor(SemanticTokenTypes.Method, List.of(), SemanticTokensHighlightingColors.METHOD);
        // A type that the default library doesn't color
        assertColor(SemanticTokenTypes.Parameter, DEFAULT_LIBRARY, SemanticTokensHighlightingColors.PARAMETER);
    }

    private void assertColor(@NotNull String tokenType, @NotNull List<String> tokenModifiers,
                             @NotNull TextAttributesKey expected) {
        var file = myFixture.configureByText("test.txt", "x");
        assertEquals(tokenType + " " + tokenModifiers, expected,
                new DefaultSemanticTokensColorsProvider().getTextAttributesKey(tokenType, tokenModifiers, file));
    }
}
