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

import org.eclipse.lsp4j.SemanticTokenTypes;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Custom semantic token types.
 */
@ApiStatus.Internal
public class LSPSemanticTokenTypes {

    // https://code.visualstudio.com/api/language-extensions/semantic-highlight-guide#standard-token-types-and-modifiers
    private static final LSPSemanticTokenType Label = new LSPSemanticTokenType(
            "label",
            true,
            false,
            false,
            false,
            null,
            SemanticTokensHighlightingColors.LABEL.getExternalName()
    );

    // TypeScript "member"
    private static final LSPSemanticTokenType Member = new LSPSemanticTokenType(
            "member",
            true,
            false,
            false,
            false,
            SemanticTokenTypes.Method,
            null
    );

    // SourceKit "identifier" which should be considered a declaration
    private static final LSPSemanticTokenType Identifier = new LSPSemanticTokenType(
            "identifier",
            true,
            true,
            false,
            false,
            SemanticTokenTypes.Variable,
            null
    );

    // The custom types that the VS Code extension of a language server declares with a super type
    // (contributes.semanticTokenTypes), which VS Code's themes fall back to, and whose super types lead to a standard
    // type: they get the colors of that standard type. A custom type whose super types lead to none, such as the
    // attributes, the punctuation and the format specifiers of rust-analyzer, has no color.

    // rust-analyzer, from https://github.com/rust-lang/rust-analyzer/blob/master/editors/code/package.json
    private static final LSPSemanticTokenType BuiltinType = typeOf("builtinType", SemanticTokenTypes.Type);
    private static final LSPSemanticTokenType TypeAlias = typeOf("typeAlias", SemanticTokenTypes.Type);
    private static final LSPSemanticTokenType Union = typeOf("union", SemanticTokenTypes.Type);
    private static final LSPSemanticTokenType Const = identifierOf("const", SemanticTokenTypes.Variable);
    private static final LSPSemanticTokenType Static = identifierOf("static", SemanticTokenTypes.Variable);
    private static final LSPSemanticTokenType ProcMacro = identifierOf("procMacro", SemanticTokenTypes.Macro);
    private static final LSPSemanticTokenType ToolModule = identifierOf("toolModule", SemanticTokenTypes.Decorator);
    private static final LSPSemanticTokenType BooleanKeyword = keywordOf("boolean");
    private static final LSPSemanticTokenType SelfKeyword = keywordOf("selfKeyword");
    private static final LSPSemanticTokenType SelfTypeKeyword = keywordOf("selfTypeKeyword");
    private static final LSPSemanticTokenType CharacterLiteral = otherOf("character", SemanticTokenTypes.String);
    private static final LSPSemanticTokenType Arithmetic = otherOf("arithmetic", SemanticTokenTypes.Operator);
    private static final LSPSemanticTokenType Bitwise = otherOf("bitwise", SemanticTokenTypes.Operator);
    private static final LSPSemanticTokenType Comparison = otherOf("comparison", SemanticTokenTypes.Operator);
    private static final LSPSemanticTokenType Logical = otherOf("logical", SemanticTokenTypes.Operator);

    // jdtls, from https://github.com/redhat-developer/vscode-java/blob/main/package.json
    private static final LSPSemanticTokenType Record = typeOf("record", SemanticTokenTypes.Class);
    private static final LSPSemanticTokenType RecordComponent = identifierOf("recordComponent", SemanticTokenTypes.Parameter);
    private static final LSPSemanticTokenType AnnotationMember = identifierOf("annotationMember", SemanticTokenTypes.Method);
    // Declared with the super type "type", but colored as the decorators (semanticTokenScopes), as IntelliJ colors
    // annotations: as a type, it would color the annotations of a Java file as classes
    private static final LSPSemanticTokenType Annotation = identifierOf("annotation", SemanticTokenTypes.Decorator);

    // All custom semantic token types
    private static final LSPSemanticTokenType[] values = new LSPSemanticTokenType[]{
            Label,
            Member,
            Identifier,
            BuiltinType,
            TypeAlias,
            Union,
            Const,
            Static,
            ProcMacro,
            ToolModule,
            BooleanKeyword,
            SelfKeyword,
            SelfTypeKeyword,
            CharacterLiteral,
            Arithmetic,
            Bitwise,
            Comparison,
            Logical,
            Record,
            RecordComponent,
            AnnotationMember,
            Annotation
    };

    // An index for finding a custom semantic token type by its name
    private static final Map<String, LSPSemanticTokenType> nameIndex = new LinkedHashMap<>();

    static {
        for (LSPSemanticTokenType value : values) {
            nameIndex.put(value.getName(), value);
        }
    }

    /**
     * Returns a custom type of an identifier which names a type, with the colors of the given standard type.
     */
    private static @NotNull LSPSemanticTokenType typeOf(@NotNull String name, @NotNull String superType) {
        return new LSPSemanticTokenType(name, true, false, true, false, superType, null);
    }

    /**
     * Returns a custom type of an identifier, with the colors of the given standard type.
     */
    private static @NotNull LSPSemanticTokenType identifierOf(@NotNull String name, @NotNull String superType) {
        return new LSPSemanticTokenType(name, true, false, false, false, superType, null);
    }

    /**
     * Returns a custom type of a keyword, with the colors of the keywords.
     */
    private static @NotNull LSPSemanticTokenType keywordOf(@NotNull String name) {
        return new LSPSemanticTokenType(name, false, false, false, true, SemanticTokenTypes.Keyword, null);
    }

    /**
     * Returns a custom type of a token which is neither an identifier nor a keyword, such as a literal or an operator,
     * with the colors of the given standard type.
     */
    private static @NotNull LSPSemanticTokenType otherOf(@NotNull String name, @NotNull String superType) {
        return new LSPSemanticTokenType(name, false, false, false, false, superType, null);
    }

    /**
     * Returns all custom semantic token types.
     *
     * @return all custom semantic token types
     */
    @NotNull
    @ApiStatus.Internal
    public static LSPSemanticTokenType[] values() {
        return values;
    }

    /**
     * Returns the custom semantic token type with the specified name.
     *
     * @param name the custom semantic token type name
     * @return the custom semantic token type, or null if none exists with the specified name
     */
    @Nullable
    @ApiStatus.Internal
    public static LSPSemanticTokenType valueOf(@NotNull String name) {
        return nameIndex.get(name);
    }
}
