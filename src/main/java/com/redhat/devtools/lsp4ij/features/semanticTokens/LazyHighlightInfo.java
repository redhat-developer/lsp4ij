/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * FalsePattern - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import static com.intellij.codeHighlighting.RainbowHighlighter.RAINBOW_ELEMENT;

/**
 * A semantic token highlight to create, from its start offset, which the highlighting gives when it visits the PSI
 * element of that offset.
 *
 * @param end      the end offset (exclusive)
 * @param colorKey the text attributes key to apply
 * @param next     another highlight from the same start offset, which this one is shown on top of, such as the color of a
 *                 deprecated token under its strikethrough, or null
 */
public record LazyHighlightInfo(int end, TextAttributesKey colorKey, @Nullable LazyHighlightInfo next) {

    public LazyHighlightInfo(int end, TextAttributesKey colorKey) {
        this(end, colorKey, null);
    }

    @FunctionalInterface
    public interface Consumer {
        void accept(int start, int end, TextAttributesKey colorKey);

        /**
         * Accepts the strikethrough of a deprecated token, after its color, if any. It does nothing by default, so that
         * a consumer which keeps one highlight per start offset keeps the color of a deprecated token: a consumer which
         * shows the strikethrough, as with {@link CodeInsightColors#DEPRECATED_ATTRIBUTES}, overrides it.
         *
         * @param start the start offset (inclusive)
         * @param end   the end offset (exclusive)
         */
        default void acceptDeprecated(int start, int end) {
        }
    }

    public @Nullable HighlightInfo resolve(int start) {
        return resolve(start, end, colorKey);
    }

    /**
     * Creates a {@link HighlightInfo} for the given range and color key.
     *
     * <p>Returns {@code null} (instead of throwing {@link IllegalArgumentException}) when the
     * range is invalid. This can happen when the document is mutated between the moment semantic
     * tokens are received from the LSP server and the moment IntelliJ applies the highlights:
     * a concurrent edit may shift or invalidate offsets, producing a start ≥ end situation.
     * Returning {@code null} is safe here — the highlight is simply skipped for this pass, and
     * the next highlighting pass will request fresh tokens with correct offsets.</p>
     *
     * @param start    the start offset (inclusive)
     * @param end      the end offset (exclusive)
     * @param colorKey the text attributes key to apply
     * @return a {@link HighlightInfo}, or {@code null} if the range is invalid
     */
    public static @Nullable HighlightInfo resolve(int start, int end, @NotNull TextAttributesKey colorKey) {
        // Guard against inverted or zero-length ranges caused by stale/desynchronised
        // semantic token offsets (document edited while LSP response was in flight).
        if (start < 0 || start >= end) {
            return null;
        }
        return HighlightInfo
                .newHighlightInfo(RAINBOW_ELEMENT)
                .range(start, end)
                .textAttributes(colorKey)
                .create();
    }
}
