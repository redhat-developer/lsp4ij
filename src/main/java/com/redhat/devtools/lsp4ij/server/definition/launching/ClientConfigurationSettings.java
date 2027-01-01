/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/

package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.redhat.devtools.lsp4ij.client.features.LSPFormattingFeature.FormattingScope;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;

/**
 * Client-side settings for a user-defined language server configuration.
 */
public class ClientConfigurationSettings {

    /**
     * Client-side code completion settings.
     */
    public static class ClientConfigurationUriSupportSettings {

        public boolean encoded = false;
    }

    /**
     * Client-side code completion settings.
     */
    public static class ClientConfigurationCompletionSettings {
        /**
         * Whether or not client-side context-aware completion sorting should be used. Defaults to false.
         */
        public boolean useContextAwareSorting = false;
        /**
         * Whether or not completion items are also matched fuzzily, as VS Code matches them: an item which contains the
         * typed characters in their order, the first one at the start of a word, is shown after the items that
         * IntelliJ matches by their prefix or their camel humps. Defaults to false.
         */
        public boolean useFuzzyMatching = false;
        /**
         * Whether or not an editor template should be used for invocation-only snippets. Defaults to true.
         */
        public boolean useTemplateForInvocationOnlySnippet = true;
    }

    /**
     * Client-side breadcrumbs settings.
     */
    public static class ClientConfigurationBreadcrumbsSettings {
        /**
         * Whether or not the document symbols-based breadcrumbs info provider is enabled. Defaults to true.
         */
        public boolean enabled = true;

        public @Nullable Boolean existingBreadcrumbsProviderOverrideable;
    }

    /**
     * Client-side code lens settings.
     */
    public static class ClientConfigurationCodeLensSettings {
        /**
         * Where the code lenses show: "top", on a line of their own above their line, or "right", at the end of their
         * line. Defaults to "top".
         */
        public @Nullable String position;
    }

    /**
     * Client-side inlay hint settings.
     */
    public static class ClientConfigurationInlayHintSettings {
        /**
         * The maximum length of the inlay hints of a line, all together, as VS Code's
         * {@code editor.inlayHints.maximumLength}: the label part which goes over it is cut with an ellipsis, and the
         * next inlay hints of the line aren't shown. 0, the default, for no limit.
         */
        public int maximumLength = 0;
    }

    /**
     * A custom semantic token type of the language server, as VS Code's {@code contributes.semanticTokenTypes} declares
     * one, with what LSP4IJ needs besides.
     */
    public static class ClientConfigurationSemanticTokenTypeSettings {
        /**
         * The name of the type, as the language server sends it.
         */
        public @Nullable String id;

        /**
         * The super type, a standard type or another custom type, whose colors and behavior the type gets. Defaults to
         * none.
         */
        public @Nullable String superType;

        /**
         * Whether a token of the type is an identifier, which Ctrl+hover underlines and Ctrl+click navigates from.
         * Defaults to whether the super type is one.
         */
        public @Nullable Boolean identifier;

        /**
         * Whether a token of the type is always a declaration. Defaults to whether the super type is one.
         */
        public @Nullable Boolean declaration;

        /**
         * Whether a token of the type names a type. Defaults to whether the super type does.
         */
        public @Nullable Boolean type;

        /**
         * Whether a token of the type is a keyword. Defaults to whether the super type is one.
         */
        public @Nullable Boolean keyword;

        /**
         * The external name of the text attributes key whose colors the type gets, as {@code DEFAULT_KEYWORD}, rather
         * than those of its super type. Defaults to none.
         */
        public @Nullable String textAttributesKey;
    }

    /**
     * A custom semantic token modifier of the language server.
     */
    public static class ClientConfigurationSemanticTokenModifierSettings {
        /**
         * The name of the modifier, as the language server sends it.
         */
        public @Nullable String id;

        /**
         * The super modifier, a standard modifier or another custom one, which a token with the modifier is taken to
         * have too. Defaults to none.
         */
        public @Nullable String superModifier;
    }

    /**
     * Client-side semantic tokens settings.
     */
    public static class ClientConfigurationSemanticTokensSettings {
        /**
         * Whether or not the semantic tokens of the language server color the files. Defaults to true.
         */
        public boolean enabled = true;

        /**
         * The custom token types of the language server. Defaults to none.
         */
        public @Nullable List<ClientConfigurationSemanticTokenTypeSettings> customTokenTypes;

        /**
         * The custom token modifiers of the language server. Defaults to none.
         */
        public @Nullable List<ClientConfigurationSemanticTokenModifierSettings> customTokenModifiers;

        /**
         * Whether the semantic tokens of the language server color the files on top of their own syntax highlighting,
         * which the client capability {@code augmentsSyntaxTokens} tells the language server. Defaults to null: true
         * when each file association of the language server is to a language or a file type with its own syntax
         * highlighting, and unset otherwise.
         */
        public @Nullable Boolean augmentsSyntaxTokens;
    }

    /**
     * The settings of {@code .vscode/settings.json} which the language server gets.
     *
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public static class ClientConfigurationVSCodeSettings {
        /**
         * The sections, as {@code basedpyright} or {@code docker.lsp}, whose settings the language server gets with the
         * names which they have in the file. Defaults to none.
         */
        public @Nullable List<String> sections;

        /**
         * The settings, or sections, which have another name in the configuration of the language server, by their name
         * in the file, as {@code run} for {@code eslint.run}. Defaults to none.
         */
        public @Nullable Map<String, String> names;
    }

    /**
     * Client-side editor behavior settings.
     */
    public static class ClientConfigurationEditorSettings {
        /**
         * Whether or not editor improvements for string literals are enabled. Defaults to true.
         */
        public boolean enableStringLiteralImprovements = true;

        /**
         * Whether or not editor improvements for statement terminators are enabled. Defaults to true. Also requires
         * {@link ClientConfigurationSettings#statementTerminatorCharacters} to be set properly for the language.
         */
        public boolean enableStatementTerminatorImprovements = true;

        /**
         * Whether or not the fix for <a href="https://youtrack.jetbrains.com/issue/IJPL-159454">IJPL-159454</a> is
         * enabled. Defaults to true.
         */
        public boolean enableEnterBetweenBracesFix = true;

        /**
         * Whether or not editor improvements for nested braces/brackets/parentheses in TextMate files are enabled.
         * Defaults to true.
         */
        public boolean enableTextMateNestedBracesImprovements = true;

        /**
         * Whether or not the semantic tokens-based file view provider is enabled. Defaults to true.
         */
        public boolean enableSemanticTokensFileViewProvider = true;
    }

    /**
     * Server-side (LSP) <code>textDocument/onTypeFormatting</code> feature settings.
     */
    public static class ServerSideOnTypeFormattingSettings {
        /**
         * Whether or not server-side on-type formatting is enabled if <code>textDocument/onTypeFormatting</code> is
         * supported by the language server. Defaults to true.
         */
        public boolean enabled = true;
    }

    /**
     * Client-side on-type formatting feature settings.
     */
    public static class ClientSideOnTypeFormattingSettings {
        /**
         * Whether or not to format on close brace using client-side on-type formatting. Defaults to false.
         */
        public boolean formatOnCloseBrace = false;

        /**
         * The specific close brace characters that should trigger client-side on-type formatting. Defaults to the
         * language's close brace characters.
         */
        public String formatOnCloseBraceCharacters = "";

        /**
         * The scope that should be formatted using client-side on-type formatting when a close brace is typed. Allowed
         * values are {@link FormattingScope#CODE_BLOCK CODE_BLOCK} and {@link FormattingScope#FILE FILE}. Defaults to
         * {@link FormattingScope#CODE_BLOCK CODE_BLOCK}.
         */
        public FormattingScope formatOnCloseBraceScope = FormattingScope.CODE_BLOCK;

        /**
         * Whether or not to format on statement terminator using client-side on-type formatting. Defaults to false.
         */
        public boolean formatOnStatementTerminator = false;

        /**
         * The specific statement terminator characters that should trigger client-side on-type formatting. Defaults to
         * the {@link ClientConfigurationSettings#statementTerminatorCharacters}.
         */
        public @NotNull String formatOnStatementTerminatorCharacters = "";

        /**
         * The scope that should be formatted using client-side on-type formatting when a statement terminator is typed.
         * Allowed values are {@link FormattingScope#STATEMENT STATEMENT}, {@link FormattingScope#CODE_BLOCK CODE_BLOCK},
         * and {@link FormattingScope#FILE FILE}. Defaults to {@link FormattingScope#STATEMENT STATEMENT}.
         */
        public FormattingScope formatOnStatementTerminatorScope = FormattingScope.STATEMENT;

        /**
         * Whether or not to format using client-side on-type formatting on completion trigger. Defaults to false.
         */
        public boolean formatOnCompletionTrigger = false;

        /**
         * The specific completion trigger characters that should trigger client-side on-type formatting. Defaults to
         * the language's completion trigger characters.
         */
        public String formatOnCompletionTriggerCharacters = "";
    }

    /**
     * On-type formatting settings
     */
    public static class OnTypeFormattingSettings {
        /**
         * Server-side (LSP) <code>textDocument/onTypeFormatting</code> feature settings.
         */
        public @NotNull ServerSideOnTypeFormattingSettings serverSide = new ServerSideOnTypeFormattingSettings();

        /**
         * Client-side on-type formatting feature settings.
         */
        public @NotNull ClientSideOnTypeFormattingSettings clientSide = new ClientSideOnTypeFormattingSettings();
    }

    /**
     * Client-side formatter settings.
     */
    public static class ClientConfigurationFormatSettings {

        public @Nullable Boolean enabled;

        public @Nullable Integer tabSize;

        public @Nullable Boolean insertSpaces;

        public @Nullable Boolean existingFormatterOverrideable;

        /**
         * On-type formatting settings
         */
        public @NotNull OnTypeFormattingSettings onTypeFormatting = new OnTypeFormattingSettings();

    }

    /**
     * Client-side references settings.
     */
    public static class ClientConfigurationReferencesSettings {
        /**
         * Whether or not client-side external references should be processed.
         */
        public boolean processExternalReferences = false;
    }

    /**
     * Client-side workspace symbol settings.
     */
    public static class ClientConfigurationWorkspaceSymbolSettings {
        /**
         * Whether or not Go to Symbol, Go to Class and Search Everywhere list the workspace symbols of the language
         * server. Defaults to true.
         */
        public boolean enabled = true;

        /**
         * Whether or not the language server can support the IDE's Go To Class action efficiently. Defaults to false.
         */
        public boolean supportsGotoClass = false;
    }

    /**
     * JSON-RPC communication settings.
     */
    public static class ClientConfigurationJsonRpcSettings {
        /**
         * Whether or not to use integer IDs instead of string IDs for JSON-RPC messages. Defaults to false.
         */
        public boolean useIntegerIds = false;
    }

    /**
     * Whether or not the language grammar is case-sensitive. Defaults to false.
     */
    public boolean caseSensitive = false;

    /**
     * The line comment prefix in the language grammar. Defaults to none.
     */
    public @Nullable String lineCommentPrefix = null;

    /**
     * The block comment prefix in the language grammar. Defaults to none.
     */
    public @Nullable String blockCommentPrefix = null;

    /**
     * The block comment suffix in the language grammar. Defaults to none.
     */
    public @Nullable String blockCommentSuffix = null;

    /**
     * The statement terminator characters in the language grammar. Defaults to none.
     */
    public @NotNull String statementTerminatorCharacters = "";

    /**
     * Client-side Uri support settings.
     */
    public @NotNull ClientConfigurationUriSupportSettings uriSupport = new ClientConfigurationUriSupportSettings();

    /**
     * Client-side code completion settings.
     */
    public @NotNull ClientConfigurationCompletionSettings completion = new ClientConfigurationCompletionSettings();

    /**
     * Client-side breadcrumbs settings.
     */
    public @NotNull ClientConfigurationBreadcrumbsSettings breadcrumbs = new ClientConfigurationBreadcrumbsSettings();

    /**
     * Client-side semantic tokens settings.
     */
    public @NotNull ClientConfigurationSemanticTokensSettings semanticTokens = new ClientConfigurationSemanticTokensSettings();

    /**
     * Client-side code lens settings.
     */
    public @NotNull ClientConfigurationCodeLensSettings codeLens = new ClientConfigurationCodeLensSettings();

    /**
     * Client-side inlay hint settings.
     */
    public @NotNull ClientConfigurationInlayHintSettings inlayHint = new ClientConfigurationInlayHintSettings();

    /**
     * Client-side editor behavior settings.
     */
    public @NotNull ClientConfigurationEditorSettings editor = new ClientConfigurationEditorSettings();

    /**
     * Client-side format settings.
     */
    public @NotNull ClientConfigurationFormatSettings format = new ClientConfigurationFormatSettings();

    /**
     * Client-side references settings.
     */
    public @NotNull ClientConfigurationReferencesSettings references = new ClientConfigurationReferencesSettings();

    /**
     * Client-side workspace symbol settings.
     */
    public @NotNull ClientConfigurationWorkspaceSymbolSettings workspaceSymbol = new ClientConfigurationWorkspaceSymbolSettings();

    /**
     * JSON-RPC communication settings.
     */
    public @NotNull ClientConfigurationJsonRpcSettings jsonRpc = new ClientConfigurationJsonRpcSettings();

    /**
     * The settings of {@code .vscode/settings.json} which the language server gets. Defaults to null: those of the
     * sections which the JSON Schema of its configuration, or one of its configurations, has.
     *
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public @Nullable ClientConfigurationVSCodeSettings vsCodeSettings;
}
