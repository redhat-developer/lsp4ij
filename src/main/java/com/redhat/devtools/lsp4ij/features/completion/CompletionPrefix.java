/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.util.TextRange;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.internal.CompletionUtils;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Completion prefix provides the capability to compute the prefix where the completion has been triggered and by using the LSP {@link org.eclipse.lsp4j.TextEdit} information.
 * <p>
 * It caches the prefix compute for a given TextEdit to avoid computing the prefix for all completion items which have the same {@link org.eclipse.lsp4j.TextEdit}
 */
public class CompletionPrefix {

    private final int completionOffset;
    private final Position completionPos;
    private final Document document;

    private final Map<Range, String /* prefix */> prefixCache;

    public CompletionPrefix(int completionOffset, Document document) {
        this.document = document;
        this.completionOffset = completionOffset;
        this.completionPos = LSPIJUtils.toPosition(completionOffset, document);
        this.prefixCache = new HashMap<>();
    }

    public Document getDocument() {
        return document;
    }

    /**
     * Returns the proper prefix from the given text range and label/filterText defined in the given completion item and null otherwise.
     *
     * @param textEditRange the completion item edit range.
     * @param item          the completion item.
     * @return the proper prefix from the given text range and label/filterText defined in the given completion item and null otherwise.
     */
    public @Nullable String getPrefixFor(@NotNull Range textEditRange,
                                         @NotNull CompletionItem item) {
        // Try to get the computed prefix from the cache
        String prefix = prefixCache.get(textEditRange);
        if (prefix == null && !prefixCache.containsKey(textEditRange)) {
            // Compute the prefix which can be null
            // ex : {#ea|ch will return {#ea
            prefix = CompletionProposalTools.getCompletionPrefix(completionPos, textEditRange, document);
            prefixCache.put(textEditRange, prefix);
        }
        if (prefix == null) {
            // - null prefix
            return prefix;
        }
        String filterText = getAccurateFilterText(item);
        if (filterText == null) {
            // - no filter text defined
            return prefix;
        }
        // Filter text is defined here (ex : {#each
        // In case of Qute, completion item has the following data:
        // - label = each
        // - filterText = {#each
        // - text edit = [{#each]
        // if completion is triggered in {#ea|ch
        // prefix will be {#ea
        // Here we need to remove the '{#' defined by the filter text to return the proper prefix 'ea'
        int index = 0;
        for (int i = 0; i < Math.min(prefix.length(), filterText.length()); i++) {
            if (prefix.charAt(i) == filterText.charAt(i)) {
                index++;
            } else {
                break;
            }
        }
        if (index > 0) {
            // Remove '{#' from '{#ea' to get the proper prefix 'ea'
            prefix = prefix.substring(index);
        }
        return prefix;
    }

    /**
     * Returns the prefix of the given completion item without a text edit, when the prefix of the given matcher, which
     * IntelliJ computes from the PSI element at the completion offset, spans whitespace, or doesn't match the item, and
     * null otherwise.
     * <p>
     * The prefix that IntelliJ computes is the text of the PSI element before the completion offset, which is more than
     * the word that the item completes when a custom PSI keeps several words as one token: a whole comment, as
     * {@code disable-next-line : u} (#447), or an annotation, as {@code ---@diag} (#1220). It then matches no completion
     * item. The prefix of the item starts where {@link CompletionUtils#getPrefixStartOffsetAfterWhitespace} puts it for
     * the filter text of the item, or else its label, as the insertion of the item does for its insert text:
     * {@code undefined-g} for {@code undefined-global}, {@code u} for {@code unused}, and {@code diag} for
     * {@code diagnostic}. A prefix without whitespace that the matcher matches the item with, by any of its lookup
     * strings, its label and its filter text, is kept, as {@code logging.} for {@code com.ibm.ws.logging.max.files},
     * or for the label {@code logging.level} with the filter text {@code level}, which the item then replaces.
     *
     * @param matcher    the prefix matcher of IntelliJ, with the prefix that it computes from the PSI element.
     * @param lookupItem the lookup item of the completion item.
     * @param item       the completion item.
     * @return the prefix of the given completion item if the prefix of the matcher spans whitespace or doesn't match
     * the item, and null otherwise.
     */
    public @Nullable String getWordPrefix(@NotNull PrefixMatcher matcher,
                                          @NotNull LookupElement lookupItem,
                                          @NotNull CompletionItem item) {
        if (!CompletionUtils.containsWhitespace(matcher.getPrefix()) && matcher.prefixMatches(lookupItem)) {
            return null;
        }
        String text = Objects.requireNonNullElse(getAccurateFilterText(item), item.getLabel());
        int startOffset = CompletionUtils.getPrefixStartOffsetAfterWhitespace(document, completionOffset, text);
        return document.getText(new TextRange(startOffset, completionOffset));
    }

    private static String getAccurateFilterText(@NotNull CompletionItem item) {
        String filterText = item.getFilterText();
        if (StringUtils.isBlank(filterText)) {
            return null;
        }
        String label = item.getLabel();
        if (label.startsWith(filterText)) {
            // The label starts with filterText, ignore the filter to avoid computing a bad prefix
            return null;
        }
        return filterText;
    }

}
