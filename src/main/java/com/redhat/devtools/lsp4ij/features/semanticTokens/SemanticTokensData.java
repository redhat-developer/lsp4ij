/*******************************************************************************
 * Copyright (c) 2024-2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 * FalsePattern - Performance improvements for huge files
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature;
import com.redhat.devtools.lsp4ij.features.semanticTokens.inspector.SemanticTokensHighlightInfo;
import com.redhat.devtools.lsp4ij.features.semanticTokens.inspector.SemanticTokensInspectorData;
import com.redhat.devtools.lsp4ij.features.semanticTokens.inspector.SemanticTokensInspectorManager;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProvider;
import org.eclipse.lsp4j.SemanticTokenModifiers;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Semantic data.
 */
public class SemanticTokensData {

    private static final Logger LOGGER = LoggerFactory.getLogger(SemanticTokensData.class);

    // How many tokens are highlighted between two checks of the cancellation
    private static final int TOKENS_BETWEEN_CHECKS = 64;

    private final @NotNull SemanticTokens semanticTokens;
    private final @NotNull SemanticTokensLegend semanticTokensLegend;
    private final @NotNull SemanticTokensColorsProvider semanticTokensColorsProvider;
    private final @NotNull LSPSemanticTokensFeature semanticTokensFeature;
    // The tokens of the answer, decoded once for the text that they were computed for
    private volatile @Nullable DecodedSemanticTokens decodedTokens;

    public SemanticTokensData(@NotNull SemanticTokens semanticTokens,
                              @NotNull SemanticTokensLegend semanticTokensLegend,
                              @NotNull SemanticTokensColorsProvider semanticTokensColorsProvider,
                              @NotNull LSPSemanticTokensFeature semanticTokensFeature) {
        this.semanticTokens = semanticTokens;
        this.semanticTokensLegend = semanticTokensLegend;
        this.semanticTokensColorsProvider = semanticTokensColorsProvider;
        this.semanticTokensFeature = semanticTokensFeature;
    }

    public @NotNull SemanticTokens getSemanticTokens() {
        return semanticTokens;
    }

    /**
     * Highlight the given file / document with the current semanticTokens.
     *
     * @param file     the file.
     * @param document the document.
     * @param addInfo  callback to collect {@link HighlightInfo} created from the semantic-tokens data.
     */
    public void highlight(@NotNull PsiFile file,
                          @NotNull Document document,
                          @NotNull LazyHighlightInfo.Consumer addInfo) {
        highlight(file, document, document.getImmutableCharSequence(), addInfo);
    }

    /**
     * Highlight the given file / document with the current semanticTokens, which the language server computed for the
     * given text of the document: an earlier version of it, when the highlighting shows again the semantic tokens of an
     * earlier version. A token is highlighted only if its text is the same in the document, before its first change
     * or after its last one, at its offset in the document.
     *
     * @param file       the file.
     * @param document   the document.
     * @param tokensText the text of the document that the semantic tokens were computed for.
     * @param addInfo    callback to collect {@link HighlightInfo} created from the semantic-tokens data.
     */
    @ApiStatus.Internal
    public void highlight(@NotNull PsiFile file,
                          @NotNull Document document,
                          @NotNull CharSequence tokensText,
                          @NotNull LazyHighlightInfo.Consumer addInfo) {
        var inspector = SemanticTokensInspectorManager.getInstance(file.getProject());
        boolean notifyInspector = inspector.hasSemanticTokensInspectorListener();
        List<SemanticTokensHighlightInfo> highlightInfos = notifyInspector ? new ArrayList<>() : null;
        try {
            var data = semanticTokens.getData();
            if (data == null || data.isEmpty()) {
                return;
            }
            CharSequence text = document.getImmutableCharSequence();
            DecodedSemanticTokens tokens = getDecodedTokens(file, data, document, text, tokensText);
            UnchangedText unchangedText = null;
            if (tokensText != text) {
                unchangedText = tokens.unchangedText(text);
                if (unchangedText.prefixLength() == tokensText.length() && tokensText.length() == text.length()) {
                    // The same text
                    unchangedText = null;
                }
            }
            highlight(file, document, tokens, unchangedText, addInfo, highlightInfos);
        } finally {
            if (notifyInspector) {
                inspector.notify(new SemanticTokensInspectorData(document, file, highlightInfos, document.getText(),
                        getLanguageServerName(), semanticTokensLegend, semanticTokens.getData()));
            }
        }
    }

    /**
     * Returns the name of the language server that the semantic tokens come from, which the Semantic Tokens Inspector
     * shows (#2349), or null when the feature has no client features, as in some tests.
     */
    private @Nullable String getLanguageServerName() {
        try {
            return semanticTokensFeature.getClientFeatures().getServerDefinition().getDisplayName();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * Returns the tokens of the answer, decoded for the given text that they were computed for: once, for all the
     * highlighting passes which show them (#2347).
     *
     * @param file       the file.
     * @param data       the data of the answer.
     * @param document   the document.
     * @param text       the text of the document.
     * @param tokensText the text of the document that the semantic tokens were computed for.
     * @return the decoded tokens.
     */
    private @NotNull DecodedSemanticTokens getDecodedTokens(@NotNull PsiFile file,
                                                            @NotNull List<Integer> data,
                                                            @NotNull Document document,
                                                            @NotNull CharSequence text,
                                                            @NotNull CharSequence tokensText) {
        var tokens = decodedTokens;
        if (tokens != null && tokens.text() == tokensText) {
            return tokens;
        }
        Document tokensDocument = tokensText == text ? document : EditorFactory.getInstance().createDocument(tokensText);
        tokens = DecodedSemanticTokens.decode(data, tokensDocument, tokensText);
        decodedTokens = tokens;
        if (tokens.misplaced() > 0) {
            // Of use to the developers of a language server only: a user can do nothing about it
            LOGGER.debug("Skipped {} of the {} semantic tokens of '{}', which start outside the lines of the text",
                    tokens.misplaced(), data.size() / 5, file.getName());
        }
        return tokens;
    }

    /**
     * Returns the tokens of the answer as they were last decoded, or null if they weren't yet.
     */
    @Nullable DecodedSemanticTokens getDecodedTokens() {
        return decodedTokens;
    }

    /**
     * Highlights the given document with the given decoded tokens.
     *
     * @param file           the file.
     * @param document       the document.
     * @param tokens         the tokens, decoded for the text that they were computed for.
     * @param unchangedText  the text that the text of the tokens and the document have in common, or null when they are
     *                       the same.
     * @param addInfo        callback to collect {@link HighlightInfo} created from the semantic-tokens data.
     * @param highlightInfos the list which collects the highlights for the Semantic Tokens Inspector, or null.
     */
    private void highlight(@NotNull PsiFile file,
                           @NotNull Document document,
                           @NotNull DecodedSemanticTokens tokens,
                           @Nullable UnchangedText unchangedText,
                           @NotNull LazyHighlightInfo.Consumer addInfo,
                           @Nullable List<SemanticTokensHighlightInfo> highlightInfos) {
        LSPSemanticTokensFileViewProvider semanticTokensFileViewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);
        // The standard, built-in and declared types and modifiers of the language server
        var tokenTypes = semanticTokensFeature.getSemanticTokenTypeResolver();
        // Null when the file view provider has the tokens of this answer for this version of the file already
        var semanticTokenAdder = semanticTokensFileViewProvider != null
                ? semanticTokensFileViewProvider.semanticTokenAdder(tokens, tokenTypes)
                : null;

        // Snapshot the document length once at the start of the highlight pass.
        //
        // Semantic tokens were computed against the document as it was when the LSP
        // request was sent. Even though LSPSemanticTokensHighlightVisitor performs a
        // stamp check before calling this method, a write action can still arrive in
        // the narrow window between that check and this point. Using a single snapshot
        // here ensures all token ranges are validated against a consistent length and
        // prevents any single token from causing an out-of-bounds HighlightInfo.
        int docLength = document.getTextLength();
        // The color and modifiers of each combination of a type and modifiers, which most tokens share
        var kinds = new TokenKinds(tokenTypes);
        for (int token = 0; token < tokens.count(); token++) {
            // Cancel LSP semantic tokens support as soon as possible.
            if (token % TOKENS_BETWEEN_CHECKS == 0) {
                ProgressManager.checkCanceled();
            }
            int start = tokens.start(token);
            int end = tokens.end(token);
            if (unchangedText != null) {
                // A token of an earlier version of the document: at its offset in the document, if its text hasn't
                // changed, and skipped otherwise
                int length = end - start;
                start = unchangedText.map(start, end);
                end = start + length;
            }

            // Guard: skip tokens whose range is invalid or extends beyond the current document length: the token
            // extends beyond the document, which would cause HighlightInfo to throw IllegalArgumentException. This can
            // happen when a write action arrives between the stamp check in LSPSemanticTokensHighlightVisitor and this
            // method being called. The next highlighting pass will fetch fresh tokens for the updated document content.
            if (start < 0 || start >= end || end > docLength) {
                continue;
            }

            TokenKind kind = kinds.get(tokens.type(token), tokens.modifiers(token), file);
            if (kind.colorKey() != null) {
                addInfo.accept(start, end, kind.colorKey());
            }
            if (kind.deprecated()) {
                // A deprecated token is struck through, as IntelliJ shows a deprecated symbol, whatever its color
                addInfo.acceptDeprecated(start, end);
            }

            if (semanticTokenAdder != null) {
                semanticTokenAdder.add(TextRange.create(start, end), kind.type(), kind.modifiers());
            }

            if (highlightInfos != null) {
                highlightInfos.add(new SemanticTokensHighlightInfo(kind.type(), kind.modifiers(), start, end, kind.colorKey()));
            }
        }
        if (semanticTokenAdder != null) {
            semanticTokenAdder.addedAll();
        }
    }

    /**
     * The type, modifiers and color of the tokens of a combination of a type and modifiers.
     *
     * @param type       the type, or null if the legend has none of that index.
     * @param modifiers  the modifiers in the legend.
     * @param colorKey   the color, or null.
     * @param deprecated whether the modifiers have {@link SemanticTokenModifiers#Deprecated}.
     */
    private record TokenKind(@Nullable String type, @NotNull List<String> modifiers, @Nullable TextAttributesKey colorKey,
                             boolean deprecated) {
    }

    /**
     * The kinds of the tokens of a highlighting pass, by their type and modifiers: a hash table of the two indexes in
     * one long, without boxing.
     */
    private final class TokenKinds {

        private final @NotNull SemanticTokenTypeResolver tokenTypes;
        private long[] keys = new long[16];
        private TokenKind[] kinds = new TokenKind[16];
        private int size;

        TokenKinds(@NotNull SemanticTokenTypeResolver tokenTypes) {
            this.tokenTypes = tokenTypes;
        }

        @NotNull TokenKind get(int type, int modifiers, @NotNull PsiFile file) {
            long key = ((long) type << 32) | (modifiers & 0xFFFFFFFFL);
            int mask = keys.length - 1;
            int slot = Long.hashCode(key * 0x9E3779B97F4A7C15L) & mask;
            while (kinds[slot] != null) {
                if (keys[slot] == key) {
                    return kinds[slot];
                }
                slot = (slot + 1) & mask;
            }
            String tokenType = tokenType(type, semanticTokensLegend.getTokenTypes());
            List<String> tokenModifiers = tokenModifiers(modifiers, semanticTokensLegend.getTokenModifiers());
            TextAttributesKey colorKey = tokenType != null
                    ? semanticTokensColorsProvider.getTextAttributesKey(tokenType, tokenModifiers, file)
                    : null;
            var kind = new TokenKind(tokenType, tokenModifiers, colorKey,
                    tokenTypes.withSuperModifiers(tokenModifiers).contains(SemanticTokenModifiers.Deprecated));
            keys[slot] = key;
            kinds[slot] = kind;
            if (++size * 2 > keys.length) {
                grow();
            }
            return kind;
        }

        private void grow() {
            var oldKeys = keys;
            var oldKinds = kinds;
            keys = new long[oldKeys.length * 2];
            kinds = new TokenKind[oldKinds.length * 2];
            int mask = keys.length - 1;
            for (int i = 0; i < oldKeys.length; i++) {
                if (oldKinds[i] != null) {
                    int slot = Long.hashCode(oldKeys[i] * 0x9E3779B97F4A7C15L) & mask;
                    while (kinds[slot] != null) {
                        slot = (slot + 1) & mask;
                    }
                    keys[slot] = oldKeys[i];
                    kinds[slot] = oldKinds[i];
                }
            }
        }
    }

    private static @NotNull List<String> tokenModifiers(int data, @NotNull List<String> legend) {
        if (data == 0) {
            return Collections.emptyList();
        }
        final var tokenModifiers = new ArrayList<String>();
        for (int i = 0; i < Integer.SIZE && i < legend.size(); i++) {
            if ((data & (1 << i)) != 0) {
                tokenModifiers.add(legend.get(i));
            }
        }
        // Shared by the tokens of the same kind
        return Collections.unmodifiableList(tokenModifiers);
    }

    private static @Nullable String tokenType(int index, @NotNull List<String> tokenTypes) {
        if (index < 0 || index >= tokenTypes.size()) {
            return null;
        }
        return tokenTypes.get(index);
    }

    /**
     * Determines whether the given file should be visited for semantic token processing.
     *
     * @param file the PSI file.
     * return {@code true} if elements should be visited via {@code HighlightVisitor}, {@code false} otherwise.
     */
    public boolean shouldVisitPsiElement(@NotNull PsiFile file) {
        return semanticTokensFeature.shouldVisitPsiElement(file);
    }

    /**
     * Determines whether the given PSI element should be highlighted using semantic tokens.
     *
     * @param element the PSI element to check.
     * @return {@code true} if the element should be highlighted, {@code false} otherwise.
     */
    public boolean isEligibleForSemanticHighlighting(@NotNull PsiElement element) {
        return semanticTokensFeature.isEligibleForSemanticHighlighting(element);
    }
}
