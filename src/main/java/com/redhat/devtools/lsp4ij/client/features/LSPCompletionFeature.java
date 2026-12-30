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

import com.intellij.codeInsight.completion.CompletionParameters;
import com.intellij.codeInsight.completion.CompletionResultSet;
import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.completion.PrioritizedLookupElement;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.features.completion.CompletionPrefix;
import com.redhat.devtools.lsp4ij.features.completion.LSPFuzzyPrefixMatcher;
import com.redhat.devtools.lsp4ij.internal.CompletionUtils;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.capabilities.CompletionCapabilityRegistry;
import com.redhat.devtools.lsp4ij.ui.IconMapper;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionItemKind;
import org.eclipse.lsp4j.CompletionItemTag;
import org.eclipse.lsp4j.ServerCapabilities;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.util.List;

/**
 * LSP completion feature.
 */
public class LSPCompletionFeature extends AbstractLSPDocumentFeature {

    private CompletionCapabilityRegistry completionCapabilityRegistry;

    public static class LSPCompletionContext {

        private final @NotNull CompletionParameters parameters;
        private final @NotNull LanguageServerItem languageServer;
        private Boolean signatureHelpSupported;
        private Boolean resolveCompletionSupported;

        public LSPCompletionContext(@NotNull CompletionParameters parameters, @NotNull LanguageServerItem languageServer) {
            this.parameters = parameters;
            this.languageServer = languageServer;
        }

        public @NotNull CompletionParameters getParameters() {
            return parameters;
        }

        public boolean isSignatureHelpSupported() {
            if (signatureHelpSupported == null) {
                signatureHelpSupported = languageServer.getClientFeatures().getSignatureHelpFeature().isSupported(parameters.getOriginalFile());
            }
            return signatureHelpSupported;
        }

        public boolean isResolveCompletionSupported() {
            if (resolveCompletionSupported == null) {
                resolveCompletionSupported = languageServer.getClientFeatures().getCompletionFeature().isResolveCompletionSupported(parameters.getOriginalFile());
            }
            return resolveCompletionSupported;
        }

        @NotNull
        @ApiStatus.Internal
        LanguageServerItem getLanguageServer() {
            return languageServer;
        }
    }

    /**
     * Returns true if the language server is also asked for its completion items while the IDE indexes, and false
     * otherwise.
     * <p>
     * As for {@link LSPHoverFeature#isEnabledWhileIndexing(PsiFile)}, only a language server which runs already is
     * asked then, and none is while the plugin of a language server of the file needs the indexes to tell whether its
     * language server is for the file. Return true for a language server which answers by itself. One which asks the
     * IDE for its answer, as for the classes of the project, needs the indexes, and must wait for them. What the
     * plugin overrides for the completion, as {@link #isEnabled(PsiFile)}, which must be true too, the lookup elements
     * and {@link LSPClientFeatures#isCaseSensitive(PsiFile)}, must need no index either.
     *
     * @param file the file.
     * @return true if the language server is also asked for its completion items while the IDE indexes, and false
     * otherwise.
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
        return false;
    }

    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return isCompletionSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support completion and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support completion and false otherwise.
     */
    public boolean isCompletionSupported(@NotNull PsiFile file) {
        return getCompletionCapabilityRegistry().isCompletionSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support resolve completion and false otherwise.
     *
     * @param file the file.
     * @return true the file associated with a language server can support resolve completion and false otherwise.
     */
    public boolean isResolveCompletionSupported(@NotNull PsiFile file) {
        return getCompletionCapabilityRegistry().isResolveCompletionSupported(file);
    }

    /**
     * Returns true if the given character is defined as "completion trigger" in the server capability of the language server and false otherwise.
     *
     * @param file      the file.
     * @param charTyped the current typed character.
     * @return true if the given character is defined as "completion trigger" in the server capability of the language server and false otherwise.
     */
    public boolean isCompletionTriggerCharactersSupported(@NotNull PsiFile file, String charTyped) {
        return getCompletionCapabilityRegistry().isCompletionTriggerCharactersSupported(file, charTyped);
    }

    /**
     * Create a completion lookup element from the given LSP completion item and context and null otherwise.
     *
     * @param item    the LSP completion item.
     * @param context the LSP completion context.
     * @return a completion lookup element from the given LSP completion item and context and null otherwise.
     */
    @Nullable
    public LookupElement createLookupElement(@NotNull CompletionItem item,
                                             @NotNull LSPCompletionContext context) {
        if (StringUtils.isBlank(item.getLabel())) {
            // Invalid completion Item, ignore it
            return null;
        }
        // Update text edit range, commitCharacters, ... with item defaults if needed
        return new LSPCompletionProposal(item, context, this);
    }

    /**
     * Update the given IntelliJ lookup element presentation with the given LSP completion item.
     *
     * @param presentation the lookup element presentation to update.
     * @param item         the LSP completion .
     */
    public void renderLookupElement(@NotNull LookupElementPresentation presentation,
                                    @NotNull CompletionItem item) {
        presentation.setItemText(this.getItemText(item));
        presentation.setTypeText(this.getTypeText(item));
        presentation.setIcon(this.getIcon(item));
        presentation.setStrikeout(this.isStrikeout(item));
        presentation.setTailText(this.getTailText(item));
        presentation.setItemTextBold(this.isItemTextBold(item));
    }

    /**
     * Returns the IntelliJ lookup item text from the given LSP completion item and null otherwise.
     *
     * @param item the LSP completion item.
     * @return the IntelliJ lookup item text from the given LSP completion item and null otherwise.
     */
    @Nullable
    public String getItemText(@NotNull CompletionItem item) {
        return item.getLabel();
    }

    /**
     * Returns the IntelliJ lookup type text from the given LSP completion item and null otherwise.
     *
     * @param item the LSP completion item.
     * @return the IntelliJ lookup type text from the given LSP completion item and null otherwise.
     */
    @Nullable
    public String getTypeText(CompletionItem item) {
        var labelDetails = item.getLabelDetails();
        return labelDetails != null ? labelDetails.getDescription() : item.getDetail();
    }

    /**
     * Returns the IntelliJ lookup icon from the given LSP completion item and null otherwise.
     *
     * @param item the LSP completion item.
     * @return the IntelliJ lookup icon from the given LSP completion item and null otherwise.
     */
    @Nullable
    public Icon getIcon(@NotNull CompletionItem item) {
        return IconMapper.getIcon(item);
    }

    /**
     * Returns true if the IntelliJ lookup is strike out and false otherwise.
     *
     * @param item the completion item
     * @return true if the IntelliJ lookup is strike out and false otherwise.
     */
    public boolean isStrikeout(@NotNull CompletionItem item) {
        return (item.getTags() != null && item.getTags().contains(CompletionItemTag.Deprecated))
                || (item.getDeprecated() != null && item.getDeprecated().booleanValue());
    }

    /**
     * Returns the IntelliJ lookup tail text from the given LSP completion item and null otherwise.
     *
     * @param item the LSP completion item.
     * @return the IntelliJ lookup tail text from the given LSP completion item and null otherwise.
     */
    @Nullable
    public String getTailText(@NotNull CompletionItem item) {
        var labelDetails = item.getLabelDetails();
        return labelDetails != null ? labelDetails.getDetail() : null;
    }

    /**
     * Returns the IntelliJ lookup item text bold from the given LSP completion item and null otherwise.
     *
     * @param item the LSP completion item.
     * @return the IntelliJ lookup item text bold from the given LSP completion item and null otherwise.
     */
    public boolean isItemTextBold(@NotNull CompletionItem item) {
        return item.getKind() != null && item.getKind() == CompletionItemKind.Keyword;
    }

    /**
     * Don't override this method, we need to revisit the API and the prefix computation (to customize it).
     *
     * @param context the completion context
     * @param completionPrefix the completion prefix
     * @param result the completion result set
     * @param lookupItem the lookup item
     * @param priority the completion priority
     * @param item the completion item
     */
    @ApiStatus.Internal
    public void addLookupItem(@NotNull LSPCompletionContext context,
                              @NotNull CompletionPrefix completionPrefix,
                              @NotNull CompletionResultSet result,
                              @NotNull LookupElement lookupItem,
                              int priority,
                              @NotNull CompletionItem item) {
        // Determine whether or not completions in this language should be case-sensitive
        boolean caseSensitive = getClientFeatures().isCaseSensitive(context.getParameters().getOriginalFile());

        var prioritizedLookupItem = PrioritizedLookupElement.withPriority(lookupItem, priority);

        // Compute the prefix
        var proposal = (LSPCompletionProposal) lookupItem;
        var textEditRange = proposal.getTextEditRange();
        String prefix;
        if (textEditRange != null) {
            prefix = completionPrefix.getPrefixFor(textEditRange, item);
        } else {
            // An item without a text edit completes the text before the caret that it starts with, which the prefix
            // that IntelliJ computes from the PSI isn't when it spans a whole comment that a custom PSI keeps as one
            // token (#447), or an annotation, as ---@diag (#1220)
            // The matcher which the item is otherwise added with, which respects the case-sensitivity of the language
            PrefixMatcher matcher = caseSensitive ? result.getPrefixMatcher() : result.caseInsensitive().getPrefixMatcher();
            prefix = completionPrefix.getWordPrefix(matcher, lookupItem, item);
            if (prefix != null && !CompletionUtils.containsWhitespace(matcher.getPrefix())) {
                // The item replaces the word that it was matched against, as diag of ---@diag, rather than the PSI
                // element, which its insertion replaces otherwise
                proposal.setPrefixStartOffset(context.getParameters().getOffset() - prefix.length());
            }
        }
        if (useFuzzyMatching(context.getParameters().getOriginalFile())) {
            // Matched as IntelliJ matches, and also fuzzily, as VS Code does (#834)
            String matchedPrefix = prefix != null ? prefix : result.getPrefixMatcher().getPrefix();
            result.withPrefixMatcher(new LSPFuzzyPrefixMatcher(matchedPrefix, caseSensitive))
                    .addElement(prioritizedLookupItem);
        } else if (prefix != null) {
            // Add the IJ completion item (lookup item) by using the computed prefix respecting the language's case-sensitivity
            if (caseSensitive) {
                result.withPrefixMatcher(prefix)
                        .addElement(prioritizedLookupItem);
            } else {
                result.withPrefixMatcher(prefix)
                        .caseInsensitive()
                        .addElement(prioritizedLookupItem);
            }
        } else {
            // Add the IJ completion item (lookup item) by using the prefix matcher respecting the language's case-sensitivity
            if (caseSensitive) {
                result.withPrefixMatcher(result.getPrefixMatcher())
                        .addElement(prioritizedLookupItem);
            } else {
                result.withPrefixMatcher(result.getPrefixMatcher())
                        .caseInsensitive()
                        .addElement(prioritizedLookupItem);
            }
        }
    }

    /**
     * Returns true if completion item must be resolved and false otherwise when completion item is applied.
     * <p>
     * When true, the insertion waits briefly for the 'completionItem/resolve' of the item, and uses its insert text and
     * additional text edits, and applies the additional text edits of a later answer once it comes. When false, the
     * item is inserted as the completion gave it, without its resolve: for a language server whose resolve brings only
     * documentation, as the accepted item then needs nothing of it (#2434).
     *
     * @param item the completion item which is applied.
     * @param file the file.
     * @return true if completion item must be resolved and false otherwise when completion item is applied.
     */
    public boolean shouldResolveOnApply(@NotNull CompletionItem item,
                                        @NotNull PsiFile file) {
        return true;
    }

    @ApiStatus.Internal
    public CompletionCapabilityRegistry getCompletionCapabilityRegistry() {
        if (completionCapabilityRegistry == null) {
            initCompletionCapabilityRegistry();
        }
        return completionCapabilityRegistry;
    }

    private synchronized void initCompletionCapabilityRegistry() {
        if (completionCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        completionCapabilityRegistry = new CompletionCapabilityRegistry(clientFeatures);
        completionCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        if (completionCapabilityRegistry != null) {
            completionCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }

    /**
     * Determines whether or not client-side context-aware completion sorting should be used for the specified file.
     *
     * @param file the file
     * @return true if client-side context-aware completion sorting should be used; otherwise false
     */
    public boolean useContextAwareSorting(@NotNull PsiFile file) {
        // Default to disabled
        return false;
    }

    /**
     * Returns true if the completion items of the language server are matched fuzzily, as VS Code matches them, besides
     * as IntelliJ matches them, by their prefix or their camel humps: an item which contains the typed characters in
     * their order, the first one at the start of a word, as {@code toString} for {@code tsg}, is shown after the items
     * which IntelliJ matches. A language server which filters fuzzily returns such items, which IntelliJ would leave out
     * (#834).
     *
     * @param file the file.
     * @return true if the completion items are matched fuzzily too, and false otherwise, by default, as a JetBrains IDE
     * matches completions.
     */
    public boolean useFuzzyMatching(@NotNull PsiFile file) {
        // Default to disabled
        return false;
    }

    /**
     * Returns true if the lookup must select the given LSP completion item when the language server preselects it
     * ({@link CompletionItem#getPreselect()}) and false otherwise.
     *
     * <p>
     * The list is not reordered: the items of the same completion result which are not preselected are only skipped
     * when the lookup chooses the item to select.
     * </p>
     *
     * @param item the LSP completion item.
     * @return true if the lookup must select the given item when the language server preselects it.
     */
    public boolean isPreselect(@NotNull CompletionItem item) {
        return Boolean.TRUE.equals(item.getPreselect());
    }

    /**
     * Returns true if typing the given character accepts the given LSP completion item, when it is selected in a
     * focused lookup, and false otherwise.
     *
     * <p>
     * The commit characters are those of the item ({@link CompletionItem#getCommitCharacters()}, which holds
     * {@code itemDefaults.commitCharacters} for an item without its own), or else, when it has none, the
     * {@code allCommitCharacters} of the language server. IntelliJ's own commit characters, such as {@code .}, accept
     * the item whatever this method returns. The character which accepts an item is typed after it, except in a snippet
     * which starts a template or moves the caret to a tab stop, and a {@code (} which this method rejects, after an
     * item whose text already has one.
     * </p>
     *
     * @param item      the LSP completion item.
     * @param character the typed character.
     * @param file      the file.
     * @return true if typing the given character accepts the item and false otherwise.
     */
    public boolean isCommitCharacter(@NotNull CompletionItem item,
                                     char character,
                                     @NotNull PsiFile file) {
        String typed = String.valueOf(character);
        List<String> commitCharacters = item.getCommitCharacters();
        // An empty list is a list of its own: the item has no commit character
        return commitCharacters != null
                ? commitCharacters.contains(typed)
                : getCompletionCapabilityRegistry().isAllCommitCharacter(file, typed);
    }

    /**
     * Whether or not an editor template should be used for invocation-only snippets.
     *
     * @param file the file
     * @return true an editor template should be used for invocation-only snippets; otherwise false
     */
    public boolean useTemplateForInvocationOnlySnippet(@NotNull PsiFile file) {
        // Default to enabled
        return true;
    }
}
