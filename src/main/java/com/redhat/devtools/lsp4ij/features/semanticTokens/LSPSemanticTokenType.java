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

package com.redhat.devtools.lsp4ij.features.semanticTokens;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * A custom semantic token type, which a language server sends besides the standard ones of
 * {@link org.eclipse.lsp4j.SemanticTokenTypes}, such as rust-analyzer's {@code builtinType}.
 * <p>
 * As VS Code's {@code contributes.semanticTokenTypes}, a custom type may have a super type, a standard type or another
 * custom type, whose colors it gets, as do the custom types of the VS Code extensions of rust-analyzer and jdtls. It
 * also behaves as its super type: an identifier, which Ctrl+hover underlines and Ctrl+click navigates from, a type, a
 * keyword, or none of them, as a comment or an operator. Each of these can be given explicitly instead, as can a text
 * attributes key, whose colors the type then gets rather than those of its super type.
 * <p>
 * Instances are immutable: the {@code with} methods return a copy.
 *
 * @see com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature#getCustomSemanticTokenTypes()
 */
public final class LSPSemanticTokenType {

    private final @NotNull String name;
    private final @Nullable String superType;
    private final @Nullable Boolean identifier;
    private final @Nullable Boolean declaration;
    private final @Nullable Boolean type;
    private final @Nullable Boolean keyword;
    private final @Nullable String textAttributesKey;

    /**
     * Creates a custom semantic token type with the colors and the behavior of the given super type.
     *
     * @param name      the name of the type, as the language server sends it.
     * @param superType the super type, a standard type or another custom type, or null for none: the type then has
     *                  no color, unless it is given a text attributes key, and is neither an identifier, a type nor a
     *                  keyword, unless it is said to be.
     */
    public LSPSemanticTokenType(@NotNull String name, @Nullable String superType) {
        this(name, superType, null, null, null, null, null);
    }

    /**
     * Creates a custom semantic token type with the given behavior.
     *
     * @param name              the name.
     * @param identifier        whether the token is an identifier.
     * @param declaration       whether the token is a declaration.
     * @param type              whether the token is a type.
     * @param keyword           whether the token is a keyword.
     * @param superType         the super type, whose colors the type gets, or null.
     * @param textAttributesKey the external name of the text attributes key of its colors, or null.
     */
    LSPSemanticTokenType(@NotNull String name,
                         boolean identifier,
                         boolean declaration,
                         boolean type,
                         boolean keyword,
                         @Nullable String superType,
                         @Nullable String textAttributesKey) {
        this(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    private LSPSemanticTokenType(@NotNull String name,
                                 @Nullable String superType,
                                 @Nullable Boolean identifier,
                                 @Nullable Boolean declaration,
                                 @Nullable Boolean type,
                                 @Nullable Boolean keyword,
                                 @Nullable String textAttributesKey) {
        this.name = name;
        this.superType = superType;
        this.identifier = identifier;
        this.declaration = declaration;
        this.type = type;
        this.keyword = keyword;
        this.textAttributesKey = textAttributesKey;
    }

    /**
     * Returns a copy of this type which is an identifier or not, whatever its super type is.
     *
     * @param identifier whether the token is an identifier, which Ctrl+hover underlines and Ctrl+click navigates from.
     * @return the copy.
     */
    public @NotNull LSPSemanticTokenType withIdentifier(boolean identifier) {
        return new LSPSemanticTokenType(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    /**
     * Returns a copy of this type which is always a declaration or not, whatever its super type is. A token of a type
     * which is not always a declaration is one when it has the modifier {@code declaration} or {@code definition}.
     *
     * @param declaration whether the token is always the declaration of an identifier.
     * @return the copy.
     */
    public @NotNull LSPSemanticTokenType withDeclaration(boolean declaration) {
        return new LSPSemanticTokenType(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    /**
     * Returns a copy of this type which is a type or not, whatever its super type is.
     *
     * @param type whether the token names a type.
     * @return the copy.
     */
    public @NotNull LSPSemanticTokenType withType(boolean type) {
        return new LSPSemanticTokenType(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    /**
     * Returns a copy of this type which is a keyword or not, whatever its super type is.
     *
     * @param keyword whether the token is a keyword of the language.
     * @return the copy.
     */
    public @NotNull LSPSemanticTokenType withKeyword(boolean keyword) {
        return new LSPSemanticTokenType(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    /**
     * Returns a copy of this type which has the colors of the given text attributes key, rather than those of its
     * super type.
     *
     * @param textAttributesKey the external name of a text attributes key, as {@code DEFAULT_KEYWORD}, or null for
     *                          the colors of the super type.
     * @return the copy.
     */
    public @NotNull LSPSemanticTokenType withTextAttributesKey(@Nullable String textAttributesKey) {
        return new LSPSemanticTokenType(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    /**
     * Returns the name of the type, as the language server sends it.
     */
    public @NotNull String getName() {
        return name;
    }

    /**
     * Returns the super type, a standard type or another custom type, or null if the type has none.
     */
    public @Nullable String getSuperType() {
        return superType;
    }

    /**
     * Returns whether the token is an identifier, or null if it is one as its super type is.
     */
    public @Nullable Boolean getIdentifier() {
        return identifier;
    }

    /**
     * Returns whether the token is always a declaration, or null if it is one as its super type is.
     */
    public @Nullable Boolean getDeclaration() {
        return declaration;
    }

    /**
     * Returns whether the token names a type, or null if it does as its super type does.
     */
    public @Nullable Boolean getType() {
        return type;
    }

    /**
     * Returns whether the token is a keyword, or null if it is one as its super type is.
     */
    public @Nullable Boolean getKeyword() {
        return keyword;
    }

    /**
     * Returns the external name of the text attributes key whose colors the type gets, or null if it gets those of
     * its super type.
     */
    public @Nullable String getTextAttributesKey() {
        return textAttributesKey;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof LSPSemanticTokenType other
                && name.equals(other.name)
                && Objects.equals(superType, other.superType)
                && Objects.equals(identifier, other.identifier)
                && Objects.equals(declaration, other.declaration)
                && Objects.equals(type, other.type)
                && Objects.equals(keyword, other.keyword)
                && Objects.equals(textAttributesKey, other.textAttributesKey);
    }

    @Override
    public int hashCode() {
        return Objects.hash(name, superType, identifier, declaration, type, keyword, textAttributesKey);
    }

    @Override
    public String toString() {
        return name + (superType != null ? " : " + superType : "");
    }
}
