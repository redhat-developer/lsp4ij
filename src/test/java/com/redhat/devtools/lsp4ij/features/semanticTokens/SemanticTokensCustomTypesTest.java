/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import org.eclipse.lsp4j.SemanticTokenModifiers;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * The colors of the custom semantic token types that the VS Code extensions of rust-analyzer and jdtls declare with a
 * super type.
 */
public class SemanticTokensCustomTypesTest extends BasePlatformTestCase {

    public void testACustomTypeWithASuperTypeHasTheColorsOfItsSuperType() {
        // rust-analyzer
        assertColor("builtinType", SemanticTokensHighlightingColors.TYPE);
        assertColor("typeAlias", SemanticTokensHighlightingColors.TYPE);
        assertColor("union", SemanticTokensHighlightingColors.TYPE);
        assertColor("const", SemanticTokensHighlightingColors.VARIABLE);
        assertColor("static", SemanticTokensHighlightingColors.VARIABLE);
        assertColor("procMacro", SemanticTokensHighlightingColors.MACRO);
        assertColor("toolModule", SemanticTokensHighlightingColors.DECORATOR);
        assertColor("boolean", SemanticTokensHighlightingColors.KEYWORD);
        assertColor("selfKeyword", SemanticTokensHighlightingColors.KEYWORD);
        assertColor("selfTypeKeyword", SemanticTokensHighlightingColors.KEYWORD);
        assertColor("character", SemanticTokensHighlightingColors.STRING);
        assertColor("arithmetic", SemanticTokensHighlightingColors.OPERATOR);
        assertColor("bitwise", SemanticTokensHighlightingColors.OPERATOR);
        assertColor("comparison", SemanticTokensHighlightingColors.OPERATOR);
        assertColor("logical", SemanticTokensHighlightingColors.OPERATOR);
        // jdtls
        assertColor("record", SemanticTokensHighlightingColors.CLASS);
        assertColor("recordComponent", SemanticTokensHighlightingColors.PARAMETER);
        assertColor("annotationMember", SemanticTokensHighlightingColors.METHOD);
        // Colored as decorators, as IntelliJ colors annotations, and as vscode-java colors them
        assertColor("annotation", SemanticTokensHighlightingColors.DECORATOR);
    }

    public void testTheModifiersOfACustomTypeApplyAsToItsSuperType() {
        assertColor("const", List.of(SemanticTokenModifiers.Readonly), SemanticTokensHighlightingColors.READONLY_VARIABLE);
        assertColor("static", List.of(SemanticTokenModifiers.Static), SemanticTokensHighlightingColors.STATIC_VARIABLE);
        assertColor("record", List.of(SemanticTokenModifiers.Declaration), SemanticTokensHighlightingColors.CLASS_DECLARATION);
    }

    public void testACustomTypeWhoseSuperTypesLeadToNoStandardTypeHasNoColor() {
        // rust-analyzer's attributes, format specifiers, lifetimes and punctuation, and zls's builtins
        for (String tokenType : List.of("attribute", "builtinAttribute", "attributeBracket", "formatSpecifier",
                "lifetime", "punctuation", "brace", "builtin")) {
            assertColor(tokenType, null);
        }
    }

    private void assertColor(@NotNull String tokenType, @Nullable TextAttributesKey expected) {
        assertColor(tokenType, List.of(), expected);
    }

    private void assertColor(@NotNull String tokenType, @NotNull List<String> tokenModifiers,
                             @Nullable TextAttributesKey expected) {
        PsiFile file = myFixture.configureByText("test.txt", "x");
        var actual = new DefaultSemanticTokensColorsProvider().getTextAttributesKey(tokenType, tokenModifiers, file);
        assertEquals(tokenType + " " + tokenModifiers, expected, actual);
    }
}
