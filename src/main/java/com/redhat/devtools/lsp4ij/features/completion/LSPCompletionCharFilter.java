/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.lookup.CharFilter;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionProposal;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Accepts the selected LSP completion item when a character which the language server gives to commit it is typed:
 * {@code CompletionItem.commitCharacters}, {@code CompletionList.itemDefaults.commitCharacters} or
 * {@code CompletionOptions.allCommitCharacters}. The character is then typed after the item.
 *
 * <p>
 * It only adds commit characters, and only to a focused lookup, whose item the user has selected. For any other
 * character, it lets the other filters decide, so that the characters on which IntelliJ accepts an item keep doing so.
 * </p>
 */
public class LSPCompletionCharFilter extends CharFilter {

    @Override
    public @Nullable Result acceptChar(char c, int prefixLength, @NotNull Lookup lookup) {
        if (!lookup.isFocused()) {
            return null;
        }
        LookupElement element = lookup.getCurrentItem();
        if (element != null
                && element.getObject() instanceof LSPCompletionProposal proposal
                && proposal.isCommitCharacter(c)) {
            return Result.SELECT_ITEM_AND_FINISH_LOOKUP;
        }
        return null;
    }
}
