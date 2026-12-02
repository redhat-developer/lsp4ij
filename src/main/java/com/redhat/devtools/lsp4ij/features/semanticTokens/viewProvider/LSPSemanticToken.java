/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/

package com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider;

import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.util.ThreeState;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.features.semanticTokens.SemanticTokenTypeResolver;
import org.eclipse.lsp4j.SemanticTokenModifiers;
import org.eclipse.lsp4j.SemanticTokenTypes;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Represents a concrete semantic token in a file.
 */
class LSPSemanticToken {

    // Semantic token modifiers that should be interpreted as representing declarations
    private static final Set<String> DECLARATION_TOKEN_MODIFIERS = Set.of(
            SemanticTokenModifiers.Declaration,
            SemanticTokenModifiers.Definition
    );

    private final PsiFile file;
    private final TextRange textRange;
    private final String tokenType;
    private final List<String> tokenModifiers;
    // The types and modifiers of the language server whose token this is
    private final SemanticTokenTypeResolver tokenTypes;

    private final boolean isFileLevel;
    private final LSPSemanticTokenElementType elementType;
    private volatile LSPSemanticTokenPsiElement element = null;
    private final ThreadLocal<Integer> lastRequestedOffsetPtr = new InheritableThreadLocal<>();

    /**
     * Creates a new semantic token.
     *
     * @param file           the file
     * @param textRange      the semantic token's text range
     * @param tokenType      the token type
     * @param tokenModifiers the token modifiers
     */
    LSPSemanticToken(
            @NotNull PsiFile file,
            @NotNull TextRange textRange,
            @Nullable String tokenType,
            @Nullable List<String> tokenModifiers
    ) {
        this(file, textRange, tokenType, tokenModifiers, SemanticTokenTypeResolver.BUILT_IN);
    }

    /**
     * Creates a new semantic token of a language server, with the types and modifiers that it declares.
     *
     * @param file           the file
     * @param textRange      the semantic token's text range
     * @param tokenType      the token type
     * @param tokenModifiers the token modifiers
     * @param tokenTypes     the types and modifiers of the language server
     */
    LSPSemanticToken(
            @NotNull PsiFile file,
            @NotNull TextRange textRange,
            @Nullable String tokenType,
            @Nullable List<String> tokenModifiers,
            @NotNull SemanticTokenTypeResolver tokenTypes
    ) {
        this.file = file;
        this.textRange = textRange;
        this.tokenType = tokenType;
        this.tokenModifiers = tokenModifiers != null ? tokenModifiers : Collections.emptyList();
        this.tokenTypes = tokenTypes;
        this.isFileLevel = Objects.equals(file.getTextRange(), textRange);
        this.elementType = getElementType(this.tokenType, this.tokenModifiers, tokenTypes);
    }

    @NotNull
    PsiFile getFile() {
        return file;
    }

    @NotNull
    TextRange getTextRange() {
        return textRange;
    }

    @Nullable
    String getTokenType() {
        return tokenType;
    }

    /**
     * Returns the standard type that the token type is, or that its super types lead to, or null if there is none.
     */
    @Nullable
    String getStandardTokenType() {
        return tokenTypes.getStandardType(tokenType);
    }

    @NotNull
    ThreeState isIdentifier() {
        return tokenTypes.isIdentifier(tokenType);
    }

    @NotNull
    ThreeState isType() {
        return tokenTypes.isType(tokenType);
    }

    @NotNull
    List<String> getTokenModifiers() {
        return tokenModifiers;
    }

    boolean isFileLevel() {
        return isFileLevel;
    }

    @NotNull
    LSPSemanticTokenElementType getElementType() {
        return elementType;
    }

    @NotNull
    private static LSPSemanticTokenElementType getElementType(@Nullable String tokenType,
                                                              @NotNull List<String> tokenModifiers,
                                                              @NotNull SemanticTokenTypeResolver tokenTypes) {
        if (tokenType != null) {
            // If this is an identifier token, see if it's a declaration or a reference
            if (tokenTypes.isIdentifier(tokenType) == ThreeState.YES) {
                return tokenTypes.isDeclaration(tokenType)
                        || ContainerUtil.intersects(DECLARATION_TOKEN_MODIFIERS, tokenTypes.withSuperModifiers(tokenModifiers)) ?
                        LSPSemanticTokenElementType.DECLARATION :
                        LSPSemanticTokenElementType.REFERENCE;
            }
            // Keyword/reserved word
            else if (tokenTypes.isKeyword(tokenType)) {
                return LSPSemanticTokenElementType.KEYWORD;
            }
            // Other, e.g., string/numeric literal, comment, operator, etc., a custom type as its standard type
            else {
                String standardType = Objects.requireNonNullElse(tokenTypes.getStandardType(tokenType), tokenType);
                return switch (standardType) {
                    case SemanticTokenTypes.Comment -> LSPSemanticTokenElementType.COMMENT;
                    case SemanticTokenTypes.String -> LSPSemanticTokenElementType.STRING;
                    case SemanticTokenTypes.Number -> LSPSemanticTokenElementType.NUMBER;
                    case SemanticTokenTypes.Regexp -> LSPSemanticTokenElementType.REGEXP;
                    case SemanticTokenTypes.Operator -> LSPSemanticTokenElementType.OPERATOR;
                    default -> LSPSemanticTokenElementType.UNKNOWN;
                };
            }
        }

        // Fallback is unknown
        return LSPSemanticTokenElementType.UNKNOWN;
    }

    @NotNull
    LSPSemanticTokenPsiElement getElement() {
        // Create the element lazily so that if it's never needed, it's never created
        if (element == null) {
            synchronized (this) {
                if (element == null) {
                    element = new LSPSemanticTokenPsiElement(this);
                }
            }
        }
        return element;
    }

    /**
     * Stores the last requested offset for which a file-level semantic token was returned as a thread local.
     *
     * @param offset the last requested offset
     */
    void setLastRequestedOffset(int offset) {
        if (isFileLevel) {
            lastRequestedOffsetPtr.set(offset);
        }
    }

    /**
     * Returns the last requested offset for which a file-level semantic token was returned from a thread local.
     *
     * @return the last requested offset or -1 if none has been stored
     */
    int getLastRequestedOffset() {
        Integer lastRequestedOffset = isFileLevel ? lastRequestedOffsetPtr.get() : null;
        return lastRequestedOffset != null ? lastRequestedOffset : -1;
    }

    @Override
    public boolean equals(Object o) {
        if ((o == null) || (getClass() != o.getClass())) return false;
        LSPSemanticToken that = (LSPSemanticToken) o;
        return Objects.equals(file, that.file) &&
                Objects.equals(textRange, that.textRange) &&
                Objects.equals(tokenType, that.tokenType) &&
                Objects.equals(tokenModifiers, that.tokenModifiers);
    }

    @Override
    public int hashCode() {
        return Objects.hash(
                file,
                textRange,
                tokenType,
                tokenModifiers
        );
    }
}
