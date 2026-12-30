/*******************************************************************************
 * Copyright (c) 2020 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.completion;

import com.google.gson.JsonObject;
import com.intellij.codeInsight.completion.*;
import com.intellij.codeInsight.lookup.*;
import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.UserDataHolder;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.patterns.StandardPatterns;
import com.intellij.psi.PsiFile;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionProposal;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitUnlessWriteActionPending;

/**
 * LSP completion contributor.
 */
public class LSPCompletionContributor extends CompletionContributor implements DumbAware {
    private static final Logger LOGGER = LoggerFactory.getLogger(LSPCompletionContributor.class);

    @Override
    public void fillCompletionVariants(@NotNull CompletionParameters parameters, @NotNull CompletionResultSet result) {
        PsiFile psiFile = parameters.getOriginalFile();
        VirtualFile file = psiFile.getVirtualFile();
        if (file == null) {
            return;
        }

        if (ProjectIndexingManager.canExecuteLSPFeature(psiFile) == ExecuteLSPFeatureStatus.NOT) {
            return;
        }
        if (ProjectIndexingManager.isWaitingForIndexing(psiFile.getProject())) {
            if (!LSPCompletionSupport.canCompleteWhileIndexing(psiFile)) {
                return;
            }
            // The next letter typed asks again, as the other language servers of the file may answer by then: IntelliJ
            // closes the popup only at the end of its dumb mode, not once it has scanned the files
            result.restartCompletionOnAnyPrefixChange();
        }

        Editor editor = parameters.getEditor();
        Document document = editor.getDocument();
        int offset = parameters.getOffset();

        // Get LSP completion items from cache or create them
        boolean autoPopup = parameters.isAutoPopup();
        LSPCompletionParams params = new LSPCompletionParams(new TextDocumentIdentifier(),
                LSPIJUtils.toPosition(offset, document),
                offset,
                autoPopup ? getCompletionChar(offset, document) : null,
                autoPopup);
        var completionSupport = LSPFileSupport.getSupport(psiFile)
                .getCompletionSupport();
        CompletableFuture<List<CompletionData>> future = completionSupport.getCompletions(params);
        try {
            if (!awaitUnlessWriteActionPending(future)) {
                // A write action waits for the read lock of the completion, which the IDE didn't cancel (#2018): give
                // way without the items of the language servers, so that the completion ends with those of the other
                // contributors. The next letter typed restarts it, as for an incomplete list: an auto popup without
                // items would otherwise skip the auto popup of that letter (see addCompletionItems)
                result.restartCompletionOnAnyPrefixChange();
                return;
            }
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return;
        }

        ProgressManager.checkCanceled();
        if (isDoneNormally(future)) {
            List<CompletionData> data = future.getNow(Collections.emptyList());
            if (!data.isEmpty()) {
                CompletionPrefix completionPrefix = new CompletionPrefix(offset, document);
                for (var item : data) {
                    ProgressManager.checkCanceled();
                    try {
                        addCompletionItems(
                                parameters,
                                completionPrefix,
                                item.completion(),
                                item.languageServer(),
                                item.triggerKind(),
                                result);
                    } catch (IndexNotReadyException e) {
                        // The items of the other language servers don't go with those of a plugin which asks an index
                        LOGGER.debug("The completion items of the language server '{}' need the indexes",
                                item.languageServer().getServerDefinition().getId());
                    }
                }
            }
        }
    }

    private void addCompletionItems(@NotNull CompletionParameters parameters,
                                    @NotNull CompletionPrefix completionPrefix,
                                    @NotNull Either<List<CompletionItem>, CompletionList> completion,
                                    @NotNull LanguageServerItem languageServer,
                                    @NotNull CompletionTriggerKind triggerKind,
                                    @NotNull CompletionResultSet result) {
        CompletionItemDefaults itemDefaults = null;
        CompletionApplyKind applyKind = null;
        List<CompletionItem> items = new ArrayList<>();
        boolean incomplete = false;
        if (completion.isLeft()) {
            items.addAll(completion.getLeft());
        } else {
            CompletionList completionList = completion.getRight();
            itemDefaults = completionList.getItemDefaults();
            applyKind = completionList.getApplyKind();
            items.addAll(completionList.getItems());
            incomplete = completionList.isIncomplete();
        }

        // Restart the completion when the prefix changes, which asks all language servers again instead of filtering
        // their items, if this language server returned:
        // - an incomplete list: further typing must recompute it
        // - no items for the trigger character which opened the auto popup: IntelliJ would otherwise skip the auto
        //   popup for the next letter typed (see CompletionPhase.EmptyAutoPopup), so the language server would never
        //   be asked for the word which follows
        if (incomplete || (items.isEmpty() && triggerKind == CompletionTriggerKind.TriggerCharacter)) {
            result.restartCompletionOnAnyPrefixChange();
        }

        PsiFile originalFile = parameters.getOriginalFile();
        LSPClientFeatures clientFeatures = languageServer.getClientFeatures();

        // Sort the completions as appropriate based on client configuration
        boolean useContextAwareSorting = clientFeatures.getCompletionFeature().useContextAwareSorting(originalFile);
        if (useContextAwareSorting) {
            // Cache-buster for prefix changes since that can affect ordering
            result.restartCompletionOnPrefixChange(StandardPatterns.string().longerThan(0));
        }
        PrefixMatcher prefixMatcher = useContextAwareSorting ? result.getPrefixMatcher() : null;
        String currentWord = useContextAwareSorting ? getCurrentWord(parameters) : null;
        boolean caseSensitive = clientFeatures.isCaseSensitive(originalFile);
        items.sort(new LSPCompletionItemComparator(prefixMatcher, currentWord, caseSensitive));
        int size = items.size();

        Set<String> addedLookupStrings = new HashSet<>();
        var completionFeature = clientFeatures.getCompletionFeature();
        LSPCompletionFeature.LSPCompletionContext context = new LSPCompletionFeature.LSPCompletionContext(parameters, languageServer);
        // When the language server preselects an item, the other items of this result are skipped when the lookup
        // chooses the item to select (the order is kept), see LSPCompletionPreselectSkipper
        boolean hasPreselect = items.stream().anyMatch(completionFeature::isPreselect);
        if (hasPreselect) {
            // and so are the items of the other completion contributors, which run after this one
            LSPCompletionPreselectSkipper.preselectIn(parameters);
        }
        // Items now sorted by priority, low index == high priority
        for (int i = 0; i < size; i++) {
            var item = items.get(i);
            ProgressManager.checkCanceled();
            // Update text edit range, commitCharacters, ... with item defaults if needed
            updateWithItemDefaults(item, itemDefaults, applyKind);
            // Create lookup item
            LookupElement lookupItem = completionFeature.createLookupElement(item, context);
            if (lookupItem != null) {
                if (hasPreselect && lookupItem instanceof LSPCompletionProposal proposal
                        && !completionFeature.isPreselect(item)) {
                    proposal.setPreselectSkipped(true);
                }
                completionFeature.addLookupItem(context, completionPrefix, result, lookupItem, size - i, item);
                ContainerUtil.addIfNotNull(addedLookupStrings, lookupItem.getLookupString());
            }
        }

        // If completions were added from LSP and this is auto-completion or the explicit completion was triggered an
        // odd number of times (acts as a toggle), add completions from other all other contributors except for the
        // word completion contributor.
        // Note that the word completion contributor only really kicks in when LSP completions are added in the context
        // of a TextMate file (see TextMateCompletionContributor), but that's going to be very common for LSP usage
        // since it's often adding (pseudo-)language support when not already present in the host JetBrains IDE.
        if ((size > 0) && ((parameters.getInvocationCount() == 0) || ((parameters.getInvocationCount() % 2) > 0))) {
            // Don't allow automatic execution of the remaining completion contributors; we'll execute them ourselves below
            result.stopHere();

            // Try to disable word completion by temporarily setting FORBID_WORD_COMPLETION=true on the completion process.
            CompletionProcess completionProcess = parameters.getProcess();
            UserDataHolder userDataHolder = completionProcess instanceof UserDataHolder ? (UserDataHolder) completionProcess : null;
            boolean originalForbidWordCompletion = false;
            if (userDataHolder != null) {
                originalForbidWordCompletion = userDataHolder.getUserData(BaseCompletionService.FORBID_WORD_COMPLETION) == Boolean.TRUE;
                userDataHolder.putUserData(BaseCompletionService.FORBID_WORD_COMPLETION, true);
            }
            try {
                if (userDataHolder != null) {
                    // If we disabled word completion, just run all remaining contributors
                    result.runRemainingContributors(parameters, true);
                } else {
                    // If not, run all remaining contributors and only add results with distinct lookup strings
                    result.runRemainingContributors(parameters, completionResult -> {
                        LookupElement lookupElement = completionResult.getLookupElement();
                        if (lookupElement != null) {
                            String lookupString = lookupElement.getLookupString();
                            if (!addedLookupStrings.contains(lookupString)) {
                                result.consume(lookupElement);
                                addedLookupStrings.add(lookupString);
                            }
                        }
                    });
                }
            } finally {
                // If appropriate, re-enable word completion
                if (userDataHolder != null) {
                    userDataHolder.putUserData(BaseCompletionService.FORBID_WORD_COMPLETION, originalForbidWordCompletion);
                }
            }
        }
    }

    @Nullable
    public static String getCurrentWord(@NotNull CompletionParameters parameters) {
        PsiFile originalFile = parameters.getOriginalFile();
        VirtualFile virtualFile = originalFile.getVirtualFile();
        Document document = virtualFile != null ? LSPIJUtils.getDocument(virtualFile) : null;
        if (document != null) {
            int offset = parameters.getOffset();
            TextRange wordTextRange = LSPIJUtils.getWordRangeAt(document, originalFile, offset);
            if (wordTextRange != null) {
                CharSequence documentChars = document.getCharsSequence();
                CharSequence wordChars = documentChars.subSequence(wordTextRange.getStartOffset(), wordTextRange.getEndOffset());
                return wordChars.toString();
            }
        }
        return null;
    }

    /**
     * Returns the text with which the given item edits the default edit range of its completion list
     * ({@code itemDefaults.editRange}): its {@link CompletionItem#getTextEditText() textEditText}, or else its
     * {@link CompletionItem#getLabel() label}, as the LSP 3.17 specification says: "If not provided and a list's
     * default range is provided the label property is used as a text."
     *
     * @param item the completion item.
     * @return the text edit text of the item, or else its label.
     */
    private static String getItemText(@NotNull CompletionItem item) {
        String textEditText = item.getTextEditText();
        return textEditText != null ? textEditText : item.getLabel();
    }

    protected void updateWithItemDefaults(@NotNull CompletionItem item,
                                          @Nullable CompletionItemDefaults itemDefaults) {
        updateWithItemDefaults(item, itemDefaults, null);
    }

    /**
     * Updates the given item with the defaults of its completion list, which apply to a value that the item doesn't
     * have. The data and the commit characters of the item replace the defaults, unless the {@code applyKind} of the
     * list (LSP 3.18) asks to merge them with the defaults.
     *
     * @param item         the completion item.
     * @param itemDefaults the item defaults of its completion list.
     * @param applyKind    how the data and the commit characters of the item combine with the defaults, and null to
     *                     replace them.
     */
    protected void updateWithItemDefaults(@NotNull CompletionItem item,
                                          @Nullable CompletionItemDefaults itemDefaults,
                                          @Nullable CompletionApplyKind applyKind) {
        if (itemDefaults == null) {
            return;
        }
        // Update TextEdit with CompletionItemDefaults if needed
        if (item.getTextEdit() == null && itemDefaults.getEditRange() != null) {
            String itemText = getItemText(item);
            if (itemText != null) {
                if (itemDefaults.getEditRange().isLeft()) {
                    Range defaultRange = itemDefaults.getEditRange().getLeft();
                    if (defaultRange != null) {
                        item.setTextEdit(Either.forLeft(new TextEdit(defaultRange, itemText)));
                    }
                } else {
                    InsertReplaceRange defaultInsertReplaceRange = itemDefaults.getEditRange().getRight();
                    if (defaultInsertReplaceRange != null) {
                        item.setTextEdit(Either.forRight(new InsertReplaceEdit(itemText, defaultInsertReplaceRange.getInsert(), defaultInsertReplaceRange.getReplace())));
                    }
                }
            }
        }
        // Update data with CompletionItemDefaults if needed
        item.setData(applyData(item.getData(), itemDefaults.getData(), applyKind != null ? applyKind.getData() : null));
        // Update InsertTextFormat with CompletionItemDefaults if needed
        if (item.getInsertTextFormat() == null) {
            item.setInsertTextFormat(itemDefaults.getInsertTextFormat());
        }
        // Update InsertTextMode with CompletionItemDefaults if needed
        if (item.getInsertTextMode() == null) {
            item.setInsertTextMode(itemDefaults.getInsertTextMode());
        }
        // Update CommitCharacters with CompletionItemDefaults if needed
        item.setCommitCharacters(applyCommitCharacters(item.getCommitCharacters(), itemDefaults.getCommitCharacters(),
                applyKind != null ? applyKind.getCommitCharacters() : null));
    }

    /**
     * Returns the data of an item with the given data, from a completion list with the given default data: the default
     * data for an item without data, the shallow merge of both, whose fields of the item replace those of the default,
     * when both are objects and the apply kind is {@link ApplyKind#Merge}, and else the data of the item.
     */
    static @Nullable Object applyData(@Nullable Object itemData,
                                      @Nullable Object defaultData,
                                      @Nullable ApplyKind applyKind) {
        if (itemData == null) {
            return defaultData;
        }
        if (applyKind == ApplyKind.Merge && defaultData instanceof JsonObject defaults && itemData instanceof JsonObject own) {
            JsonObject merged = new JsonObject();
            defaults.entrySet().forEach(field -> merged.add(field.getKey(), field.getValue()));
            own.entrySet().forEach(field -> merged.add(field.getKey(), field.getValue()));
            return merged;
        }
        return itemData;
    }

    /**
     * Returns the commit characters of an item with the given commit characters, from a completion list with the given
     * default commit characters: the defaults for an item without commit characters, the union of both when the apply
     * kind is {@link ApplyKind#Merge}, and else the commit characters of the item.
     */
    static @Nullable List<String> applyCommitCharacters(@Nullable List<String> itemCommitCharacters,
                                                        @Nullable List<String> defaultCommitCharacters,
                                                        @Nullable ApplyKind applyKind) {
        if (itemCommitCharacters == null) {
            return defaultCommitCharacters;
        }
        if (applyKind == ApplyKind.Merge && defaultCommitCharacters != null) {
            Set<String> union = new LinkedHashSet<>(defaultCommitCharacters);
            union.addAll(itemCommitCharacters);
            return new ArrayList<>(union);
        }
        return itemCommitCharacters;
    }

    /**
     * LSP lookup listener to track the selected completion item
     * and resolve if needed the LSP completionItem to get the detail
     * only for the selected completion item.
     */
    public static class LSPLookupManagerListener implements LookupManagerListener {

        @Override
        public void activeLookupChanged(@Nullable Lookup oldLookup, @Nullable Lookup newLookup) {
            if (newLookup == null) {
                return;
            }
            newLookup.addLookupListener(new LookupListener() {
                @Override
                public void currentItemChanged(@NotNull LookupEvent event) {
                    var item = event.getItem();
                    if (item == null) {
                        return;
                    }
                    if (item.getObject() instanceof LSPCompletionProposal lspCompletionProposal) {
                        // It is an LSP completion proposal
                        if (newLookup instanceof LookupImpl lookupImpl && lspCompletionProposal.needToResolveCompletionDetail()) {
                            // The LSP completion item requires to resolve completionItem to get the detail
                            // Refresh the lookup item
                            lookupImpl.scheduleItemUpdate(item);
                        }
                    }
                }
            });
        }
    }

    private static @Nullable String getCompletionChar(int offset, Document document) {
        if (offset > 0 && offset <= document.getTextLength()) {
            return String.valueOf(document.getCharsSequence().charAt(offset - 1));
        }
        return null;
    }
}
