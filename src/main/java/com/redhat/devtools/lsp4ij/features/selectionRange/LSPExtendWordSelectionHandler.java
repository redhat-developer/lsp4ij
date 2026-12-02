/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.selectionRange;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static com.intellij.codeInsight.editorActions.ExtendWordSelectionHandlerBase.expandToWholeLinesWithBlanks;
import static com.redhat.devtools.lsp4ij.features.selectionRange.LSPSelectionRangeSupport.isSelectionRangesAvailable;

/**
 * Implementation of the IDE's extendWordSelectionHandler EP for LSP4IJ files against textDocument/selectionRange.
 */
public class LSPExtendWordSelectionHandler extends AbstractLSPExtendWordSelectionHandler {

    private static final @NotNull LSPWordSelectioner LSP_WORD_SELECTIONER = new LSPWordSelectioner();

    @Override
    public boolean canSelect(@NotNull PsiElement element) {
        if (!super.canSelect(element)) {
            return false;
        }

        // These should all be safely non-null now
        PsiFile file = element.getContainingFile();

        // Only if textDocument/selectionRange is supported for the file
        //noinspection DataFlowIssue
        return isSelectionRangesAvailable(file);
    }

    @Override
    @Nullable
    public List<TextRange> select(@NotNull PsiElement element,
                                  @NotNull CharSequence editorText,
                                  int offset,
                                  @NotNull Editor editor) {
        PsiFile file = element.getContainingFile();
        if (file == null) {
            return null;
        }

        // Check if it exists a started language server which support LSP selectionRange
        if (!isSelectionRangesAvailable(file)) {
            return null;
        }

        // If the caret is at a line start, try to find the first non-whitespace character in the line and get the
        // selection ranges for it
        int effectiveOffset = offset;
        Document document = editor.getDocument();
        int lineNumber = document.getLineNumber(offset);
        int lineStartOffset = document.getLineStartOffset(lineNumber);
        if (offset == lineStartOffset) {
            int lineEndOffset = document.getLineEndOffset(lineNumber);
            int selectionStartOffset = offset;
            while (Character.isWhitespace(editorText.charAt(selectionStartOffset)) && selectionStartOffset <= lineEndOffset) {
                selectionStartOffset++;
            }
            if (selectionStartOffset <= lineEndOffset) {
                effectiveOffset = selectionStartOffset;
            }
        }

        // Get the selection ranges and extend them to whole lines
        @NotNull Set<TextRange> textRanges = new LinkedHashSet<>();
        List<TextRange> selectionTextRanges = LSPSelectionRangeSupport.getSelectionTextRanges(file, editor, effectiveOffset);
        for (TextRange selectionTextRange : selectionTextRanges) {
            ContainerUtil.addAllNotNull(textRanges, expandToWholeLinesWithBlanks(editorText, selectionTextRange));
        }
        textRanges.addAll(wordsInsideTheSmallestRange(element, editorText, effectiveOffset, editor, selectionTextRanges));

        // If the original offset was at line start and the effective offset was not, remove smaller text ranges
        if ((offset == lineStartOffset) && (offset != effectiveOffset)) {
            textRanges.removeIf(textRange -> textRange.getStartOffset() > lineStartOffset);
        }
        
        if (textRanges.isEmpty()) {
            // Selection ranges are empty
            // As LSP4IJ disable the standard WordSelectioner with LSPWordSelectioner
            // this select method must return the ranges from the standard WordSelectioner (if applicable)
            // to select a word instead of selecting a line or a block
            // see issue https://github.com/redhat-developer/lsp4ij/issues/1097
            if (LSP_WORD_SELECTIONER.canSelect(element)) {
                return LSP_WORD_SELECTIONER.select(element, editorText, offset, editor);
            }
            return null;
        }
        return new ArrayList<>(textRanges);
    }

    /**
     * Returns the ranges of the word at the given offset, when the smallest selection range around it is more than a
     * token: a range with whitespace, as the whole definition which Metals gives first for a keyword, as {@code def}
     * (#1179). A double-click, or the first Extend Selection, then selects the word, as in VS Code, which adds the word
     * to the selection ranges of a language server. A range without whitespace, as the symbol
     * {@code string/split-lines} of clojure-lsp, is a token, which stays the first selection.
     */
    private static @NotNull List<TextRange> wordsInsideTheSmallestRange(@NotNull PsiElement element,
                                                                       @NotNull CharSequence editorText,
                                                                       int offset,
                                                                       @NotNull Editor editor,
                                                                       @NotNull List<TextRange> selectionTextRanges) {
        TextRange smallest = selectionTextRanges.stream()
                .filter(range -> range.containsOffset(offset))
                .min(Comparator.comparingInt(TextRange::getLength))
                .orElse(null);
        if (smallest == null || !containsWhitespace(editorText, smallest) || !LSP_WORD_SELECTIONER.canSelect(element)) {
            return List.of();
        }
        List<TextRange> words = LSP_WORD_SELECTIONER.select(element, editorText, offset, editor);
        if (words == null) {
            return List.of();
        }
        return words.stream()
                .filter(word -> !word.isEmpty() && smallest.contains(word) && word.getLength() < smallest.getLength())
                .toList();
    }

    private static boolean containsWhitespace(@NotNull CharSequence text, @NotNull TextRange range) {
        for (int i = range.getStartOffset(); i < range.getEndOffset() && i < text.length(); i++) {
            if (Character.isWhitespace(text.charAt(i))) {
                return true;
            }
        }
        return false;
    }

}
