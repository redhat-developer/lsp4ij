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
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.util.ThreeState;
import org.eclipse.lsp4j.SemanticTokenTypes;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The semantic token types and modifiers of a language server: the standard ones, the custom ones that it declares
 * ({@link com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature#getCustomSemanticTokenTypes()}), and the
 * built-in custom ones of LSP4IJ ({@link LSPSemanticTokenTypes}), which a type of the same name that the language
 * server declares replaces. It follows the super types of a custom type to the standard type whose colors and behavior
 * it gets, and the super modifiers of a custom modifier.
 */
@ApiStatus.Internal
public final class SemanticTokenTypeResolver {

    /**
     * The types and modifiers of a language server which declares none: the standard ones and the built-in ones.
     */
    public static final SemanticTokenTypeResolver BUILT_IN = new SemanticTokenTypeResolver(List.of(), List.of());

    // The longest chain of super types or super modifiers which is followed: a longer one is taken to be a cycle
    private static final int MAX_SUPER_DEPTH = 16;

    private static final Set<String> STANDARD_TYPES = Set.of(
            SemanticTokenTypes.Namespace,
            SemanticTokenTypes.Type,
            SemanticTokenTypes.Class,
            SemanticTokenTypes.Enum,
            SemanticTokenTypes.Interface,
            SemanticTokenTypes.Struct,
            SemanticTokenTypes.TypeParameter,
            SemanticTokenTypes.Parameter,
            SemanticTokenTypes.Variable,
            SemanticTokenTypes.Property,
            SemanticTokenTypes.EnumMember,
            SemanticTokenTypes.Event,
            SemanticTokenTypes.Function,
            SemanticTokenTypes.Method,
            SemanticTokenTypes.Macro,
            SemanticTokenTypes.Keyword,
            SemanticTokenTypes.Modifier,
            SemanticTokenTypes.Comment,
            SemanticTokenTypes.String,
            SemanticTokenTypes.Number,
            SemanticTokenTypes.Regexp,
            SemanticTokenTypes.Operator,
            SemanticTokenTypes.Decorator);

    // The standard types of identifiers
    private static final Set<String> IDENTIFIER_TYPES = Set.of(
            SemanticTokenTypes.Namespace,
            SemanticTokenTypes.Type,
            SemanticTokenTypes.Class,
            SemanticTokenTypes.Enum,
            SemanticTokenTypes.Interface,
            SemanticTokenTypes.Struct,
            SemanticTokenTypes.TypeParameter,
            SemanticTokenTypes.Parameter,
            SemanticTokenTypes.Variable,
            SemanticTokenTypes.Property,
            SemanticTokenTypes.EnumMember,
            SemanticTokenTypes.Event,
            SemanticTokenTypes.Function,
            SemanticTokenTypes.Method,
            SemanticTokenTypes.Macro,
            SemanticTokenTypes.Decorator);

    // The standard types of identifiers which name a type
    private static final Set<String> TYPE_TYPES = Set.of(
            SemanticTokenTypes.Namespace,
            SemanticTokenTypes.Type,
            SemanticTokenTypes.Class,
            SemanticTokenTypes.Enum,
            SemanticTokenTypes.Interface,
            SemanticTokenTypes.Struct);

    // The standard types of keywords
    private static final Set<String> KEYWORD_TYPES = Set.of(
            SemanticTokenTypes.Keyword,
            SemanticTokenTypes.Modifier);

    /**
     * What a token type is.
     *
     * @param standardType      the standard type that the type is, or that its super types lead to, or null for none.
     * @param textAttributesKey the external name of the text attributes key of its colors, which it gets rather than
     *                          those of its standard type, or null.
     * @param identifier        whether it is an identifier, UNSURE for a type that is neither standard nor custom.
     * @param type              whether it names a type, UNSURE for a type that is neither standard nor custom.
     * @param keyword           whether it is a keyword.
     * @param declaration       whether it is always a declaration.
     */
    private record Kind(@Nullable String standardType,
                        @Nullable String textAttributesKey,
                        @NotNull ThreeState identifier,
                        @NotNull ThreeState type,
                        boolean keyword,
                        boolean declaration) {

        static final Kind UNKNOWN = new Kind(null, null, ThreeState.UNSURE, ThreeState.UNSURE, false, false);
    }

    private final Map<String, LSPSemanticTokenType> declaredTypes = new HashMap<>();
    private final Map<String, String> superModifiers = new HashMap<>();
    // The kinds of the types asked for so far
    private final Map<String, Kind> kinds = new ConcurrentHashMap<>();

    /**
     * Creates the types and modifiers of a language server which declares the given custom ones. A name declared
     * twice counts once, as first declared.
     *
     * @param types     the custom types which the language server declares.
     * @param modifiers the custom modifiers which the language server declares.
     */
    public SemanticTokenTypeResolver(@NotNull List<LSPSemanticTokenType> types,
                                     @NotNull List<LSPSemanticTokenModifier> modifiers) {
        types.forEach(type -> declaredTypes.putIfAbsent(type.getName(), type));
        modifiers.stream()
                .filter(modifier -> modifier.superModifier() != null)
                .forEach(modifier -> superModifiers.putIfAbsent(modifier.name(), modifier.superModifier()));
    }

    /**
     * Returns true if the language server declares the given type itself.
     */
    public boolean isDeclared(@NotNull String tokenType) {
        return declaredTypes.containsKey(tokenType);
    }

    /**
     * Returns the custom type of the given name, as the language server declares it, or as LSP4IJ has it built in, and
     * null if there is none.
     */
    public @Nullable LSPSemanticTokenType getCustomType(@NotNull String tokenType) {
        var declared = declaredTypes.get(tokenType);
        return declared != null ? declared : LSPSemanticTokenTypes.valueOf(tokenType);
    }

    /**
     * Returns the standard type that the given type is, or that its super types lead to, and null if there is none.
     */
    public @Nullable String getStandardType(@Nullable String tokenType) {
        return tokenType != null ? kind(tokenType).standardType() : null;
    }

    /**
     * Returns the external name of the text attributes key whose colors the given type gets rather than those of its
     * standard type, which it or one of its super types gives, and null if there is none.
     */
    public @Nullable String getTextAttributesKey(@NotNull String tokenType) {
        return kind(tokenType).textAttributesKey();
    }

    /**
     * Returns whether a token of the given type is an identifier: UNSURE for a type which is neither standard nor
     * custom.
     */
    public @NotNull ThreeState isIdentifier(@Nullable String tokenType) {
        return tokenType != null ? kind(tokenType).identifier() : ThreeState.UNSURE;
    }

    /**
     * Returns whether a token of the given type names a type: UNSURE for a type which is neither standard nor custom.
     */
    public @NotNull ThreeState isType(@Nullable String tokenType) {
        return tokenType != null ? kind(tokenType).type() : ThreeState.UNSURE;
    }

    /**
     * Returns whether a token of the given type is a keyword.
     */
    public boolean isKeyword(@Nullable String tokenType) {
        return tokenType != null && kind(tokenType).keyword();
    }

    /**
     * Returns whether a token of the given type is always a declaration, whatever its modifiers.
     */
    public boolean isDeclaration(@Nullable String tokenType) {
        return tokenType != null && kind(tokenType).declaration();
    }

    /**
     * Returns the given modifiers, followed by the super modifiers of their custom modifiers which they don't have,
     * and the given list itself when there are none.
     */
    public @NotNull List<String> withSuperModifiers(@NotNull List<String> tokenModifiers) {
        if (superModifiers.isEmpty() || tokenModifiers.stream().noneMatch(superModifiers::containsKey)) {
            return tokenModifiers;
        }
        var all = new LinkedHashSet<>(tokenModifiers);
        for (String modifier : tokenModifiers) {
            String superModifier = superModifiers.get(modifier);
            for (int depth = 0; superModifier != null && depth < MAX_SUPER_DEPTH; depth++) {
                all.add(superModifier);
                superModifier = superModifiers.get(superModifier);
            }
        }
        return new ArrayList<>(all);
    }

    private @NotNull Kind kind(@NotNull String tokenType) {
        // Not computeIfAbsent, which the kinds of the super types would update while it runs
        var kind = kinds.get(tokenType);
        if (kind == null) {
            kind = kind(tokenType, 0);
            kinds.put(tokenType, kind);
        }
        return kind;
    }

    private @NotNull Kind kind(@NotNull String tokenType, int depth) {
        if (STANDARD_TYPES.contains(tokenType)) {
            return new Kind(tokenType, null,
                    ThreeState.fromBoolean(IDENTIFIER_TYPES.contains(tokenType)),
                    ThreeState.fromBoolean(TYPE_TYPES.contains(tokenType)),
                    KEYWORD_TYPES.contains(tokenType),
                    false);
        }
        var customType = getCustomType(tokenType);
        if (customType == null || depth > MAX_SUPER_DEPTH) {
            return Kind.UNKNOWN;
        }
        // What the custom type doesn't say, its super type does, if it has one which is standard or custom
        String superType = customType.getSuperType();
        var superKind = superType != null ? kind(superType, depth + 1) : Kind.UNKNOWN;
        return new Kind(
                superKind.standardType(),
                customType.getTextAttributesKey() != null ? customType.getTextAttributesKey() : superKind.textAttributesKey(),
                customType.getIdentifier() != null
                        ? ThreeState.fromBoolean(customType.getIdentifier())
                        : ThreeState.fromBoolean(superKind.identifier() == ThreeState.YES),
                customType.getType() != null
                        ? ThreeState.fromBoolean(customType.getType())
                        : ThreeState.fromBoolean(superKind.type() == ThreeState.YES),
                customType.getKeyword() != null ? customType.getKeyword() : superKind.keyword(),
                customType.getDeclaration() != null ? customType.getDeclaration() : superKind.declaration());
    }
}
