/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.progress.ProgressManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.WeakReference;
import java.util.List;

/**
 * The semantic tokens of an answer, decoded once for the text that they were computed for (#2347): the start and end
 * offsets of each token in that text, and its type and modifiers as an index and bits of the legend, in the order of
 * the answer. Each highlighting pass of the answer uses them again, instead of decoding the relative positions of the
 * answer each time.
 * <p>
 * A token which starts outside the lines of the text, at the end of its line or past it, or whose range is empty or
 * ends past the text, is left out: it would start with a line break, or color the text of the next lines.
 */
final class DecodedSemanticTokens {

    // How many tokens are decoded between two checks of the cancellation
    private static final int TOKENS_BETWEEN_CHECKS = 1 << 10;

    private final @NotNull CharSequence text;
    private final int @NotNull [] starts;
    private final int @NotNull [] ends;
    private final int @NotNull [] types;
    private final int @NotNull [] modifiers;
    private final int count;
    private final int misplaced;

    // The text of the document that the tokens were last highlighted in, and what it has in common with the text that
    // they were computed for: the passes of an unchanged document compare the two texts once
    private volatile @Nullable Unchanged unchanged;

    private record Unchanged(@NotNull WeakReference<CharSequence> documentText, @NotNull UnchangedText unchangedText) {
    }

    private DecodedSemanticTokens(@NotNull CharSequence text, int @NotNull [] starts, int @NotNull [] ends,
                                  int @NotNull [] types, int @NotNull [] modifiers, int count, int misplaced) {
        this.text = text;
        this.starts = starts;
        this.ends = ends;
        this.types = types;
        this.modifiers = modifiers;
        this.count = count;
        this.misplaced = misplaced;
    }

    /**
     * Decodes the given data of a semantic tokens answer, five integers per token, for the given document, whose text
     * the tokens were computed for.
     *
     * @param data     the data of the answer.
     * @param document the document whose text the tokens were computed for.
     * @param text     the text of that document.
     * @return the decoded tokens.
     */
    static @NotNull DecodedSemanticTokens decode(@NotNull List<Integer> data,
                                                 @NotNull Document document,
                                                 @NotNull CharSequence text) {
        // A last token with fewer than five integers is left out
        int size = data.size() / 5;
        int[] starts = new int[size];
        int[] ends = new int[size];
        int[] types = new int[size];
        int[] modifiers = new int[size];
        int count = 0;
        // The tokens that the language server placed outside the lines of the text
        int misplaced = 0;

        int textLength = document.getTextLength();
        int lineCount = document.getLineCount();
        int line = 0;
        // The position of a token is its line and its character on that line, the character relative to the one of the
        // previous token on the same line
        int character = 0;
        int lineOfStart = -1;
        int lineStart = -1;
        int lineLength = 0;
        var values = data.iterator();
        for (int token = 0; token < size; token++) {
            if (token % TOKENS_BETWEEN_CHECKS == 0) {
                ProgressManager.checkCanceled();
            }
            int deltaLine = valueOf(values.next());
            int deltaCharacter = valueOf(values.next());
            int length = valueOf(values.next());
            int type = valueOf(values.next());
            int tokenModifiers = valueOf(values.next());

            character = deltaLine == 0 ? character + deltaCharacter : deltaCharacter;
            line += deltaLine;
            if (line != lineOfStart) {
                lineOfStart = line;
                boolean inDocument = line >= 0 && line < lineCount;
                lineStart = inDocument ? document.getLineStartOffset(line) : -1;
                lineLength = inDocument ? document.getLineEndOffset(line) - lineStart : 0;
            }
            int start = lineStart >= 0 && character >= 0 && character < lineLength ? lineStart + character : -1;
            if (start < 0) {
                misplaced++;
                continue;
            }
            int end = start + length;
            if (length <= 0 || end > textLength) {
                // Should never happen per the LSP specification, but defended against
                continue;
            }
            starts[count] = start;
            ends[count] = end;
            types[count] = type;
            modifiers[count] = tokenModifiers;
            count++;
        }
        return new DecodedSemanticTokens(text, starts, ends, types, modifiers, count, misplaced);
    }

    private static int valueOf(@Nullable Integer value) {
        return value != null ? value : 0;
    }

    /**
     * Returns the text that the tokens were computed for.
     */
    @NotNull CharSequence text() {
        return text;
    }

    /**
     * Returns the number of tokens.
     */
    int count() {
        return count;
    }

    /**
     * Returns the number of tokens which start outside the lines of the text, which are left out.
     */
    int misplaced() {
        return misplaced;
    }

    int start(int token) {
        return starts[token];
    }

    int end(int token) {
        return ends[token];
    }

    /**
     * Returns the index of the type of the given token in the legend.
     */
    int type(int token) {
        return types[token];
    }

    /**
     * Returns the bits of the modifiers of the given token, as indexes in the legend.
     */
    int modifiers(int token) {
        return modifiers[token];
    }

    /**
     * Returns what the given text of the document has in common with the text that the tokens were computed for, at
     * their start and at their end.
     *
     * @param documentText the text of the document.
     * @return what the given text of the document has in common with the text that the tokens were computed for.
     */
    @NotNull UnchangedText unchangedText(@NotNull CharSequence documentText) {
        var last = unchanged;
        if (last != null && last.documentText().get() == documentText) {
            return last.unchangedText();
        }
        var unchangedText = UnchangedText.between(text, documentText);
        unchanged = new Unchanged(new WeakReference<>(documentText), unchangedText);
        return unchangedText;
    }
}
