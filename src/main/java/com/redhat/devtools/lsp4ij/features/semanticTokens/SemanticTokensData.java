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
import java.util.BitSet;
import java.util.Collections;
import java.util.List;

/**
 * Semantic data.
 */
public class SemanticTokensData {

    private static final Logger LOGGER = LoggerFactory.getLogger(SemanticTokensData.class);

    private final @NotNull SemanticTokens semanticTokens;
    private final @NotNull SemanticTokensLegend semanticTokensLegend;
    private final @NotNull SemanticTokensColorsProvider semanticTokensColorsProvider;
    private final @NotNull LSPSemanticTokensFeature semanticTokensFeature;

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
        highlight(file, document, document, null, addInfo);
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
        CharSequence text = document.getImmutableCharSequence();
        if (tokensText == text) {
            highlight(file, document, document, null, addInfo);
            return;
        }
        UnchangedText unchangedText = UnchangedText.between(tokensText, text);
        if (unchangedText.prefixLength() == tokensText.length() && tokensText.length() == text.length()) {
            // The same text
            highlight(file, document, document, null, addInfo);
            return;
        }
        highlight(file, document, EditorFactory.getInstance().createDocument(tokensText), unchangedText, addInfo);
    }

    /**
     * Highlight the given document with the current semanticTokens, which the language server computed for the given
     * tokens document.
     *
     * @param file           the file.
     * @param document       the document.
     * @param tokensDocument the document that the semantic tokens were computed for: the given document, or an
     *                       earlier version of it.
     * @param unchangedText  the text that the tokens document and the document have in common, or null when they are
     *                       the same.
     * @param addInfo        callback to collect {@link HighlightInfo} created from the semantic-tokens data.
     */
    private void highlight(@NotNull PsiFile file,
                           @NotNull Document document,
                           @NotNull Document tokensDocument,
                           @Nullable UnchangedText unchangedText,
                           @NotNull LazyHighlightInfo.Consumer addInfo) {
        LSPSemanticTokensFileViewProvider semanticTokensFileViewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);

        var inspector = SemanticTokensInspectorManager.getInstance(file.getProject());
        boolean notifyInspector = inspector.hasSemanticTokensInspectorListener();
        List<SemanticTokensHighlightInfo> highlightInfos = notifyInspector ? new ArrayList<>() : null;

        try {
            var dataStream = semanticTokens.getData();
            if (dataStream == null || dataStream.isEmpty()) {
                return;
            }

            // Snapshot the document length once at the start of the highlight pass.
            //
            // Semantic tokens were computed against the document as it was when the LSP
            // request was sent. Even though LSPSemanticTokensHighlightVisitor performs a
            // stamp check before calling this method, a write action can still arrive in
            // the narrow window between that check and this point. Using a single snapshot
            // here ensures all token ranges are validated against a consistent length and
            // prevents any single token from causing an out-of-bounds HighlightInfo.
            int docLength = document.getTextLength();
            int tokensDocLength = tokensDocument.getTextLength();
            int tokensDocLineCount = tokensDocument.getLineCount();

            int idx = 0;
            int prevLine = 0;
            int line = 0;
            // The position of a token is its line and its character on that line, the character relative to the one of
            // the previous token on the same line
            int character = 0;
            int lineStart = -1;
            int lineLength = 0;
            int lineOfStart = -1;
            int length = 0;
            String tokenType = null;
            int cancelCounter = 0;
            // The tokens that the language server placed outside the lines of the text they were computed for
            int misplaced = 0;
            for (Integer data : dataStream) {
                // Cancel LSP semantic tokens support as soon as possible.
                cancelCounter++;
                if (cancelCounter >= 100) {
                    cancelCounter = 0;
                    ProgressManager.checkCanceled();
                }

                switch (idx % 5) {
                    case 0: // line
                        line += data;
                        break;
                    case 1: // character
                        character = line == prevLine ? character + data : data;
                        break;
                    case 2: // length
                        length = data;
                        break;
                    case 3: // token type
                        tokenType = tokenType(data, semanticTokensLegend.getTokenTypes());
                        break;
                    case 4: // token modifier
                        prevLine = line;
                        List<String> tokenModifiers = tokenModifiers(data, semanticTokensLegend.getTokenModifiers());
                        if (line != lineOfStart) {
                            lineOfStart = line;
                            boolean inDocument = line >= 0 && line < tokensDocLineCount;
                            lineStart = inDocument ? tokensDocument.getLineStartOffset(line) : -1;
                            lineLength = inDocument ? tokensDocument.getLineEndOffset(line) - lineStart : 0;
                        }
                        // A token on a line past the end of the document, or which starts at the end of its line or
                        // past it, is skipped: it would start with the line break, or on a next line, and color the
                        // text of the next lines
                        int start = lineStart >= 0 && character >= 0 && character < lineLength ? lineStart + character : -1;
                        if (start < 0) {
                            misplaced++;
                        }
                        int end = start + length;
                        if (unchangedText != null) {
                            // A token of an earlier version of the document: at its offset in the document, if its
                            // text hasn't changed, and skipped otherwise
                            start = start >= 0 && start < end && end <= tokensDocLength ? unchangedText.map(start, end) : -1;
                            end = start + length;
                        }

                        // Guard: skip tokens whose computed range is invalid or extends
                        // beyond the current document length.
                        //
                        // - start >= end  : should never happen per the LSP spec, but
                        //                   defended against for robustness.
                        // - end > docLength: the token extends beyond the document, which
                        //                   would cause HighlightInfo to throw
                        //                   IllegalArgumentException. This can happen when
                        //                   a write action arrives between the stamp check
                        //                   in LSPSemanticTokensHighlightVisitor and this
                        //                   method being called.
                        // In both cases, skip the token silently. The next highlighting
                        // pass will fetch fresh tokens for the updated document content.
                        if (start < 0 || start >= end || end > docLength) {
                            break;
                        }

                        TextAttributesKey colorKey = tokenType != null ? semanticTokensColorsProvider.getTextAttributesKey(tokenType, tokenModifiers, file) : null;
                        if (colorKey != null) {
                            addInfo.accept(start, end, colorKey);
                        }
                        if (tokenModifiers.contains(SemanticTokenModifiers.Deprecated)) {
                            // A deprecated token is struck through, as IntelliJ shows a deprecated symbol, whatever
                            // its color
                            addInfo.acceptDeprecated(start, end);
                        }

                        if (semanticTokensFileViewProvider != null) {
                            semanticTokensFileViewProvider.addSemanticToken(TextRange.create(start, end), tokenType, tokenModifiers);
                        }

                        if (notifyInspector) {
                            highlightInfos.add(new SemanticTokensHighlightInfo(tokenType, tokenModifiers, start, end, colorKey));
                        }
                        break;
                }
                idx++;
            }
            if (misplaced > 0) {
                // Of use to the developers of a language server only: a user can do nothing about it
                LOGGER.debug("Skipped {} of the {} semantic tokens of '{}', which start outside the lines of the text",
                        misplaced, dataStream.size() / 5, file.getName());
            }
        } finally {
            if (notifyInspector) {
                inspector.notify(new SemanticTokensInspectorData(document, file, highlightInfos));
            }
        }
    }

    private List<String> tokenModifiers(Integer data, List<String> legend) {
        if (data == 0) {
            return Collections.emptyList();
        }
        final var bitSet = BitSet.valueOf(new long[]{data});
        final var tokenModifiers = new ArrayList<String>();
        for (int i = bitSet.nextSetBit(0); i >= 0; i = bitSet.nextSetBit(i + 1)) {
            try {
                tokenModifiers.add(legend.get(i));
            } catch (IndexOutOfBoundsException e) {
                // no match
            }
        }
        return tokenModifiers;
    }

    private @Nullable String tokenType(Integer index, List<String> tokenTypes) {
        if (index == null || index >= tokenTypes.size()) {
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
