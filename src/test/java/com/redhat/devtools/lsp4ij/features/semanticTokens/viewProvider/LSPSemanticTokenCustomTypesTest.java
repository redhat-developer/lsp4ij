/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider;

import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ThreeState;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenType;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenTypes;

import java.util.Arrays;
import java.util.List;

/**
 * The semantic tokens file view provider classifies a custom token type with a super type as that super type.
 */
public class LSPSemanticTokenCustomTypesTest extends BasePlatformTestCase {

    public void testACustomTypeIsClassifiedAsItsSuperType() {
        PsiFile file = myFixture.configureByText("test.txt", "x");
        var customTypes = Arrays.stream(LSPSemanticTokenTypes.values())
                .filter(type -> type.getSuperType() != null)
                .toList();
        assertFalse(customTypes.isEmpty());
        for (LSPSemanticTokenType customType : customTypes) {
            var custom = token(file, customType.getName());
            var standard = token(file, customType.getSuperType());
            String name = customType.getName() + " as " + customType.getSuperType();
            // Where the standard type gives an answer: the provider is unsure whether the standard type keyword is
            // an identifier, as it lists keyword with none of the token types
            if (standard.isIdentifier() != ThreeState.UNSURE) {
                assertEquals(name, standard.isIdentifier(), custom.isIdentifier());
            }
            if (standard.isType() != ThreeState.UNSURE) {
                assertEquals(name, standard.isType(), custom.isType());
            }
            if (!Boolean.TRUE.equals(customType.getDeclaration())) {
                // A custom type which is always a declaration, as SourceKit's identifier, is a declaration
                assertEquals(name, standard.getElementType(), custom.getElementType());
            }
        }
    }

    public void testTheLiteralsAndOperatorsOfRustAnalyzerAreClassified() {
        PsiFile file = myFixture.configureByText("test.txt", "x");
        assertEquals(LSPSemanticTokenElementType.STRING, token(file, "character").getElementType());
        for (String operator : List.of("arithmetic", "bitwise", "comparison", "logical")) {
            assertEquals(operator, LSPSemanticTokenElementType.OPERATOR, token(file, operator).getElementType());
        }
        assertEquals(LSPSemanticTokenElementType.KEYWORD, token(file, "boolean").getElementType());
    }

    private static LSPSemanticToken token(PsiFile file, String tokenType) {
        return new LSPSemanticToken(file, TextRange.create(0, 1), tokenType, List.of());
    }
}
