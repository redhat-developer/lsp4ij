/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.lang.Language;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.fileTypes.SyntaxHighlighterFactory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.source.tree.LeafElement;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenModifier;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenType;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenTypes;
import com.redhat.devtools.lsp4ij.features.semanticTokens.SemanticTokenTypeResolver;
import com.redhat.devtools.lsp4ij.features.semanticTokens.SemanticTokensColorsProvider;
import com.redhat.devtools.lsp4ij.internal.SimpleLanguageUtils;
import com.redhat.devtools.lsp4ij.server.capabilities.SemanticTokensCapabilityRegistry;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerFileAssociation;
import org.eclipse.lsp4j.SemanticTokenModifiers;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.ServerCapabilities;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * LSP semanticToken feature.
 */
@ApiStatus.Experimental
public class LSPSemanticTokensFeature extends AbstractLSPDocumentFeature implements SemanticTokensColorsProvider {

    // The language of TextMate, an optional dependency of LSP4IJ
    private static final String TEXTMATE_LANGUAGE_ID = "textmate";

    private SemanticTokensCapabilityRegistry semanticTokensCapabilityRegistry;
    private @Nullable ServerCapabilities serverCapabilities;
    // The resolver of the custom types and modifiers which getCustomSemanticTokenTypes and
    // getCustomSemanticTokenModifiers last returned
    private volatile @Nullable CustomTokens customTokens;

    /**
     * The custom types and modifiers that the language server declares, with their resolver.
     */
    private record CustomTokens(@NotNull List<LSPSemanticTokenType> types,
                                @NotNull List<LSPSemanticTokenModifier> modifiers,
                                @NotNull SemanticTokenTypeResolver resolver) {
    }

    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return isSemanticTokensSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support semanticTokenss and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support semanticToken and false otherwise.
     */
    public boolean isSemanticTokensSupported(@NotNull PsiFile file) {
        return getSemanticTokensCapabilityRegistry().isSemanticTokensSupported(file);
    }

    @ApiStatus.Internal
    public SemanticTokensCapabilityRegistry getSemanticTokensCapabilityRegistry() {
        if (semanticTokensCapabilityRegistry == null) {
            initSemanticTokensCapabilityRegistry();
        }
        return semanticTokensCapabilityRegistry;
    }

    private synchronized void initSemanticTokensCapabilityRegistry() {
        if (semanticTokensCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        semanticTokensCapabilityRegistry = new SemanticTokensCapabilityRegistry(clientFeatures);
        semanticTokensCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        this.serverCapabilities = serverCapabilities;
        if (semanticTokensCapabilityRegistry != null) {
            semanticTokensCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }

    /**
     * Returns the custom semantic token types that the language server sends besides the standard ones of
     * {@link org.eclipse.lsp4j.SemanticTokenTypes}, such as RobotCode's {@code keywordCall}, with the super type whose
     * colors and behavior each gets: an identifier, which Ctrl+hover underlines and Ctrl+click navigates from, a type,
     * a keyword, or none of them. A type of the same name as one of LSP4IJ's built-in custom types replaces it, as
     * {@code record}, which LSP4IJ colors as jdtls's records.
     * <p>
     * The default implementation returns none. The types are those of the language server: its legend, which names
     * them, is the same for all its files.
     *
     * @return the custom semantic token types that the language server sends.
     */
    public @NotNull List<LSPSemanticTokenType> getCustomSemanticTokenTypes() {
        return List.of();
    }

    /**
     * Returns the custom semantic token modifiers that the language server sends besides the standard ones of
     * {@link org.eclipse.lsp4j.SemanticTokenModifiers}, with the super modifier which a token with each modifier is
     * taken to have too.
     * <p>
     * The default implementation returns none.
     *
     * @return the custom semantic token modifiers that the language server sends.
     */
    public @NotNull List<LSPSemanticTokenModifier> getCustomSemanticTokenModifiers() {
        return List.of();
    }

    /**
     * Returns whether LSP4IJ colors the files of the language server with its semantic tokens on top of their own syntax
     * highlighting, which the client capability {@code augmentsSyntaxTokens} of {@code initialize} tells the language
     * server (#1101): {@code true} when the files have their own syntax highlighting, so that the language server can
     * leave out the tokens which add nothing to it, as keywords, strings and comments; {@code false} when the semantic
     * tokens are the only colors of the files; and null to leave the capability unset, as before LSP4IJ set it.
     * <p>
     * The default implementation returns {@code true} when each file association of the language server is to a
     * language or a file type with its own syntax highlighting, of a TextMate grammar or of a language plugin, and null
     * otherwise, as for a file name pattern, whose files can be plain text: a plain text file, which only the semantic
     * tokens color, would lose the colors of the tokens that the language server then leaves out. It is asked once, as
     * the language server starts.
     *
     * @return whether the semantic tokens of the language server augment the syntax highlighting of its files, or null.
     */
    public @Nullable Boolean getAugmentsSyntaxTokens() {
        // Those of the definition, of the IDE or of its project, rather than of its id, which both may have (#2588)
        var associations = LanguageServersRegistry.getInstance()
                .getFileAssociations(getClientFeatures().getServerDefinition());
        return !associations.isEmpty() && associations.stream().allMatch(LSPSemanticTokensFeature::hasSyntaxHighlighting)
                ? Boolean.TRUE : null;
    }

    /**
     * Returns true if the files of the given file association have their own syntax highlighting: those of a language,
     * or of a file type of a language, with a syntax highlighter other than that of plain text, and those of TextMate,
     * which IntelliJ gives a file only when a TextMate grammar matches it.
     */
    private static boolean hasSyntaxHighlighting(@NotNull LanguageServerFileAssociation association) {
        Language language = association.getLanguage();
        if (language == null && association.getFileType() instanceof LanguageFileType languageFileType) {
            language = languageFileType.getLanguage();
        }
        return language != null && hasSyntaxHighlighting(language);
    }

    /**
     * Returns true if the given language has its own syntax highlighting, and false otherwise.
     *
     * @param language the language.
     * @return true if the given language has its own syntax highlighting, and false otherwise.
     */
    @ApiStatus.Internal
    public static boolean hasSyntaxHighlighting(@NotNull Language language) {
        if (TEXTMATE_LANGUAGE_ID.equals(language.getID())) {
            return true;
        }
        return !(language instanceof PlainTextLanguage)
                && !SyntaxHighlighterFactory.getLanguageFactory().allForLanguage(language).isEmpty();
    }

    /**
     * Returns the types and modifiers of the language server: the standard ones, the custom ones that it declares,
     * and LSP4IJ's built-in custom ones.
     *
     * @return the types and modifiers of the language server.
     */
    @ApiStatus.Internal
    public @NotNull SemanticTokenTypeResolver getSemanticTokenTypeResolver() {
        var types = getCustomSemanticTokenTypes();
        var modifiers = getCustomSemanticTokenModifiers();
        if (types.isEmpty() && modifiers.isEmpty()) {
            return SemanticTokenTypeResolver.BUILT_IN;
        }
        var current = customTokens;
        if (current == null || !current.types().equals(types) || !current.modifiers().equals(modifiers)) {
            current = new CustomTokens(List.copyOf(types), List.copyOf(modifiers),
                    new SemanticTokenTypeResolver(types, modifiers));
            customTokens = current;
        }
        return current.resolver();
    }

    /**
     * Returns the {@link TextAttributesKey} to use for colorization for the given token type and modifiers.
     * <p>
     * A custom type that the language server declares ({@link #getCustomSemanticTokenTypes()}) gets the colors of its
     * text attributes key, or the colors that the colors provider of the language server gives the type itself, unless
     * LSP4IJ has the type built in, or otherwise those of the standard type that its super types lead to, as a
     * declaration if it is always one: as in VS Code, where the super type is the fallback of a theme without a rule
     * for the custom type. One which has none of them is colored as any other type. The colors provider of the language server gets the custom modifiers with
     * their super modifiers ({@link #getCustomSemanticTokenModifiers()}).
     *
     * @param tokenType      the semantic token type.
     * @param tokenModifiers the associated token modifiers.
     * @param file           the file in which the token appears.
     * @return the corresponding text attributes key, or {@code null} if none is applicable.
     */
    @Override
    public @Nullable TextAttributesKey getTextAttributesKey(@NotNull String tokenType,
                                                            @NotNull List<String> tokenModifiers,
                                                            @NotNull PsiFile file) {
        var colorsProvider = getClientFeatures()
                .getServerWrapper()
                .getServerDefinition()
                .getSemanticTokensColorsProvider();
        var resolver = getSemanticTokenTypeResolver();
        var modifiers = resolver.withSuperModifiers(tokenModifiers);
        if (resolver.isDeclared(tokenType)) {
            String textAttributesKey = resolver.getTextAttributesKey(tokenType);
            if (textAttributesKey != null) {
                return TextAttributesKey.find(textAttributesKey);
            }
            // The colors of the type itself, from a colors provider which knows the custom types of its language
            // server, and otherwise those of its super type. A type that LSP4IJ has built in, whose colors the default
            // colors provider gives, has those of the super type that the language server declares instead
            TextAttributesKey colors = LSPSemanticTokenTypes.valueOf(tokenType) == null
                    ? colorsProvider.getTextAttributesKey(tokenType, modifiers, file)
                    : null;
            String standardType = resolver.getStandardType(tokenType);
            if (colors != null || standardType == null) {
                return colors;
            }
            if (resolver.isDeclaration(tokenType) && !modifiers.contains(SemanticTokenModifiers.Declaration)
                    && !modifiers.contains(SemanticTokenModifiers.Definition)) {
                modifiers = ContainerUtil.append(modifiers, SemanticTokenModifiers.Declaration);
            }
            return colorsProvider.getTextAttributesKey(standardType, modifiers, file);
        }
        return colorsProvider.getTextAttributesKey(tokenType, modifiers, file);
    }

    /**
     * Returns the {@link SemanticTokensLegend} reported by the language server, if available.
     *
     * @return the semantic tokens legend or {@code null} if not available.
     */
    public @Nullable SemanticTokensLegend getLegend() {
        if (serverCapabilities != null &&
                serverCapabilities.getSemanticTokensProvider() != null &&
                serverCapabilities.getSemanticTokensProvider().getLegend() != null) {
            return serverCapabilities.getSemanticTokensProvider().getLegend();
        }
        if (semanticTokensCapabilityRegistry != null) {
            return semanticTokensCapabilityRegistry.getLegend();
        }
        return null;
    }

    /**
     * Determines whether the elements of the given file should be visited during semantic highlighting.
     * <p>
     * This method controls whether the semantic tokens logic should traverse PSI elements
     * using the IntelliJ {@link com.intellij.codeInsight.daemon.impl.HighlightVisitor#visit(PsiElement)} API.
     * <p>
     * The default implementation returns {@code true} for files whose language has PSI elements of its own, such as
     * the language of a plugin, whose highlights are added per PSI element, and {@code false} for TextMate and plain
     * text files, whose highlights are added for the whole file at once.
     * <p>
     * Subclasses may override this method to enable or disable traversal for specific file types.
     *
     * @param file the PSI file.
     * @return {@code true} if elements should be visited via {@link com.intellij.codeInsight.daemon.impl.HighlightVisitor#visit(PsiElement)}, {@code false} otherwise.
     */
    public boolean shouldVisitPsiElement(@NotNull PsiFile file) {
        return !SimpleLanguageUtils.isSupported(file.getLanguage());
    }

    /**
     * Determines whether the given PSI element should be highlighted using semantic tokens.
     * <p>
     * This method is invoked during the semantic highlighting phase, specifically from within
     * the {@link com.intellij.codeInsight.daemon.impl.HighlightVisitor#visit(PsiElement)} method.
     * It controls whether a particular PSI element should be processed for semantic token highlighting.
     * <p>
     * The default implementation returns {@code true} only for {@link LeafElement} instances,
     * which typically represent fine-grained syntax elements such as keywords, identifiers, or symbols.
     * This selective behavior avoids unnecessary processing of higher-level PSI structures
     * that are not directly associated with semantic tokens.
     * <p>
     * Subclasses may override this method to customize the filtering logic and support additional
     * element types as needed.
     *
     * @param element the PSI element to check.
     * @return {@code true} if the element should be highlighted, {@code false} otherwise.
     */
    public boolean isEligibleForSemanticHighlighting(@NotNull PsiElement element) {
        return element instanceof LeafElement;
    }
}
