/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder;
import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Comparator;
import java.util.stream.IntStream;

/**
 * The semantic highlights of a highlighting pass of a file with its own PSI, which the highlighting adds as it visits
 * the PSI elements: each one when it visits the first element that contains the start of its token.
 * <p>
 * All the highlights are kept, in the order of their start offsets, so that tokens which start at the same offset, or
 * overlap, are all highlighted, as in a file without its own PSI (#2348). A visit finds those of its element by a
 * binary search: nothing is kept per character of the document (#2347).
 */
final class PsiSemanticHighlights implements LazyHighlightInfo.Consumer {

    private static final int INITIAL_CAPACITY = 64;

    private final int documentLength;
    private int[] starts = new int[INITIAL_CAPACITY];
    private int[] ends = new int[INITIAL_CAPACITY];
    private TextAttributesKey[] keys = new TextAttributesKey[INITIAL_CAPACITY];
    private int size;
    private boolean sorted = true;
    // The highlights already added to the holder
    private BitSet added;

    /**
     * Creates the highlights of a pass over a document of the given length.
     *
     * @param documentLength the length of the document, as the pass started.
     */
    PsiSemanticHighlights(int documentLength) {
        this.documentLength = documentLength;
    }

    @Override
    public void accept(int start, int end, TextAttributesKey colorKey) {
        add(start, end, colorKey);
    }

    @Override
    public void acceptDeprecated(int start, int end) {
        // The strikethrough of a deprecated token, on top of its color
        add(start, end, CodeInsightColors.DEPRECATED_ATTRIBUTES);
    }

    private void add(int start, int end, @NotNull TextAttributesKey key) {
        // SemanticTokensData validated the range against its own snapshot of the document length: this guard covers a
        // change of the document between that snapshot and the one of this pass
        if (start < 0 || end > documentLength) {
            return;
        }
        if (size == starts.length) {
            int capacity = size * 2;
            starts = Arrays.copyOf(starts, capacity);
            ends = Arrays.copyOf(ends, capacity);
            keys = Arrays.copyOf(keys, capacity);
        }
        if (size > 0 && start < starts[size - 1]) {
            // The tokens of an answer come in the order of their positions, unless the language server sends
            // negative deltas
            sorted = false;
        }
        starts[size] = start;
        ends[size] = end;
        keys[size] = key;
        size++;
    }

    /**
     * Sorts the highlights by their start offsets, keeping the order of those which start at the same offset. Called
     * once all of them are added, before the visits.
     */
    void sortByStart() {
        added = new BitSet(size);
        if (sorted) {
            return;
        }
        int[] order = IntStream.range(0, size)
                .boxed()
                .sorted(Comparator.comparingInt(highlight -> starts[highlight]))
                .mapToInt(Integer::intValue)
                .toArray();
        int[] sortedStarts = new int[size];
        int[] sortedEnds = new int[size];
        var sortedKeys = new TextAttributesKey[size];
        for (int i = 0; i < size; i++) {
            sortedStarts[i] = starts[order[i]];
            sortedEnds[i] = ends[order[i]];
            sortedKeys[i] = keys[order[i]];
        }
        starts = sortedStarts;
        ends = sortedEnds;
        keys = sortedKeys;
        sorted = true;
    }

    /**
     * Adds to the given holder the highlights whose tokens start in the given range, which weren't added yet.
     *
     * @param holder the holder of the highlighting pass.
     * @param start  the start offset of the range.
     * @param end    the end offset of the range.
     */
    void addTo(@NotNull HighlightInfoHolder holder, int start, int end) {
        for (int highlight = firstStartingAtOrAfter(start); highlight < size && starts[highlight] < end; highlight++) {
            if (added.get(highlight)) {
                continue;
            }
            added.set(highlight);
            // resolve() returns null when the range is invalid (defensive guard for the rare race described in the
            // Javadoc of LSPSemanticTokensHighlightVisitor). Skip silently.
            var info = LazyHighlightInfo.resolve(starts[highlight], ends[highlight], keys[highlight]);
            if (info != null) {
                holder.add(info);
            }
        }
    }

    /**
     * Returns the index of the first highlight which starts at the given offset or after it, or the number of
     * highlights if none does.
     */
    private int firstStartingAtOrAfter(int offset) {
        int low = 0;
        int high = size;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (starts[middle] < offset) {
                low = middle + 1;
            } else {
                high = middle;
            }
        }
        return low;
    }

    /**
     * Returns the number of highlights.
     */
    int size() {
        return size;
    }
}
