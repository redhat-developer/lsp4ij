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
package com.redhat.devtools.lsp4ij.features.codeAction.intention;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.UserDataHolderEx;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionInvocation;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionIntentionAction;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * LSP {@link com.intellij.codeInsight.intention.IntentionAction} at given index.
 */
public abstract class LSPIntentionAction extends LSPLazyCodeActionIntentionAction {

    // The code actions which the intentions offer in an editor, by their index: the ones which they apply when they are
    // invoked there. IntelliJ shares an intention between all its editors, and checks it again, for the same file or
    // another one, between offering it and invoking it.
    private static final Key<Map<Integer, Offer>> OFFERS = Key.create("lsp4ij.intention.offers");

    /**
     * A code action which an intention offers in an editor.
     *
     * @param file       the file of the editor where the intention offers it.
     * @param stamp      the modification stamp of the editor's document when the intention offered it.
     * @param selection  the selection, or the caret, of the editor which the intention offered it for.
     * @param codeAction the code action.
     */
    private record Offer(@Nullable VirtualFile file,
                         long stamp,
                         @NotNull TextRange selection,
                         @NotNull CodeActionData codeAction) {
    }

    public LSPIntentionAction(int index) {
        super(index);
    }

    /**
     * Called by IntelliJ to check if this intention action should be available (show the light bulb).
     * This method is invoked frequently as the user moves the caret or edits the file.
     * <p>
     * IntelliJ also calls it on the EDT for the intention which the user chose in the list of Show Context Actions,
     * and does nothing, without a message, if it isn't available. So there the code action which the editor still
     * offers is available also while it can't be loaded: while the code actions load again, or the IDE indexes (#3036).
     *
     * @param project the current project
     * @param editor  the current editor
     * @param file    the current PSI file
     * @return true if the intention is available at the current caret position
     */
    @Override
    public boolean isAvailable(@NotNull Project project, Editor editor, PsiFile file) {
        // Don't execute LSP features during indexing
        if (ProjectIndexingManager.canExecuteLSPFeature(file) != ExecuteLSPFeatureStatus.NOW) {
            return isStillOffered(editor, file);
        }

        // Get the code action support for this file
        LSPIntentionCodeActionSupport intentionCodeActionSupport = LSPFileSupport.getSupport(file).getIntentionCodeActionSupport();

        // Create parameters for the current caret position/selection: with the trigger kind Invoked while the user
        // asks for the code actions there, with Show Context Actions (#2824)
        var invocation = CodeActionInvocation.of(editor);
        // The caret can move while the check waits for the code actions: they are those of the selection asked for
        TextRange selection = getSelection(editor);
        CodeActionParams params = createCodeActionParams(selection, file, invocation != null);
        if (!ApplicationManager.getApplication().isDispatchThread()) {
            if (getIndex() == 0) {
                // The first intention of a check, as of the intention pass after the highlighting restarts, sends
                // again a request that a language server didn't answer, as it found its content modified: the others
                // read the answer of the same check (#2825)
                intentionCodeActionSupport.forgetUnansweredCodeActions();
            }
        }
        super.setLazyCodeActions(intentionCodeActionSupport);
        // The first check made for the time the user asks sends the request again, also when the answer to the same
        // request is there: the EDT, which doesn't wait for the answer, keeps the one it has
        var requested = intentionCodeActionSupport.getCodeActions(params,
                ApplicationManager.getApplication().isDispatchThread() ? null : invocation);
        if (ProjectIndexingManager.isIndexingAll()) {
            // Asked while indexing too, as this action is DumbAware: it loads no code action then
            return isStillOffered(editor, file);
        }
        // Check if the specific code action at this index is available
        var loaded = load(intentionCodeActionSupport);
        if (loaded != null) {
            // The code actions are loaded: the editor offers the one at this index, or none. A check which ends before
            // they are, as one which gives way to a write action, or is cancelled, leaves the one it offered before,
            // which is applied only as long as the text it was offered for is unchanged.
            if (isAnswerOf(requested, intentionCodeActionSupport.isCurrentRequest(requested), getIndex(), loaded)) {
                offer(editor, file, selection, loaded);
            }
            return isValidCodeAction(loaded);
        }
        return isStillOffered(editor, file);
    }

    /**
     * Returns false if the given code action, loaded at the given index, isn't of the answer to the given request. The
     * editors of a file share its code actions: a check in another editor, for another selection, can cancel the
     * request of this one and send its own before this one loads the code action.
     */
    static boolean isAnswerOf(@NotNull CompletableFuture<List<CodeActionData>> requested,
                              boolean current,
                              int index,
                              @NotNull Either<CodeActionData, Boolean> loaded) {
        if (!requested.isDone()) {
            // The code actions of before the user asked for them, at the same caret. A request which another one
            // replaced can stay pending: the code actions can be the answer to the other one then
            return current;
        }
        if (requested.isCompletedExceptionally()) {
            return false;
        }
        var codeActions = requested.getNow(null);
        return loaded.isRight()
                || codeActions != null && index < codeActions.size() && codeActions.get(index) == loaded.getLeft();
    }

    /**
     * Returns true on the EDT, which doesn't wait for the code actions, if this intention offers a code action in the
     * given editor, for its text and its selection as they are now, and false otherwise.
     */
    private boolean isStillOffered(@Nullable Editor editor, @NotNull PsiFile file) {
        if (editor == null || !ApplicationManager.getApplication().isDispatchThread()) {
            return false;
        }
        var offer = getOffer(editor, file);
        return offer != null && offer.selection().equals(getSelection(editor))
                && !editsAnotherFile(offer.codeAction(), file);
    }

    /**
     * Returns true if the given code action has an edit which changes, creates, renames or deletes another file than
     * the given one. The offer knows only the text of its editor: another file may have changed since, which can be
     * what the IDE indexes, and the edit would change the wrong text there.
     */
    private static boolean editsAnotherFile(@NotNull CodeActionData offered, @NotNull PsiFile file) {
        var edit = offered.codeAction().isRight() ? offered.codeAction().getRight().getEdit() : null;
        if (edit == null) {
            // Its edit is resolved once it is chosen, for the files as they are then
            return false;
        }
        // Looked up as when the edit is applied
        Predicate<String> isAnotherFile = uri -> !file.getVirtualFile().equals(LSPIJUtils.findResourceFor(uri));
        if (edit.getDocumentChanges() != null) {
            return edit.getDocumentChanges().stream()
                    .anyMatch(change -> change.isRight()
                            || isAnotherFile.test(change.getLeft().getTextDocument().getUri()));
        }
        return edit.getChanges() != null && edit.getChanges().keySet().stream().anyMatch(isAnotherFile);
    }

    private static @NotNull TextRange getSelection(@NotNull Editor editor) {
        return editor.getCaretModel().getPrimaryCaret().getSelectionRange();
    }

    /**
     * Makes the given code action, which this intention loaded at its index, the one which it offers in the given
     * editor, or makes it offer none there if there is no code action at its index.
     */
    private void offer(@NotNull Editor editor,
                       @NotNull PsiFile file,
                       @NotNull TextRange selection,
                       @NotNull Either<CodeActionData, Boolean> loaded) {
        var offers = offers(editor);
        if (loaded.isLeft()) {
            offers.put(getIndex(),
                    new Offer(file.getVirtualFile(), editor.getDocument().getModificationStamp(), selection,
                            loaded.getLeft()));
        } else {
            offers.remove(getIndex());
        }
    }

    /**
     * Returns the code action that this intention offers in the given editor, for the given file, as the last check of
     * the intention in the editor which loaded the code actions found it, unless the editor's text has changed since.
     */
    @Override
    protected @Nullable CodeActionData getOfferedCodeAction(@Nullable Editor editor, @NotNull PsiFile file) {
        var offer = getOffer(editor, file);
        return offer != null ? offer.codeAction() : null;
    }

    private @Nullable Offer getOffer(@Nullable Editor editor, @NotNull PsiFile file) {
        var offers = editor != null ? editor.getUserData(OFFERS) : null;
        var offer = offers != null ? offers.get(getIndex()) : null;
        if (offer == null || !Objects.equals(offer.file(), file.getVirtualFile())) {
            return null;
        }
        // The ranges of the code action, and of its edit, are those of the text it was offered for, and a code action
        // that has its edit is applied as it is: one offered for a text which has changed since would change the
        // wrong text
        return offer.stamp() == editor.getDocument().getModificationStamp() ? offer : null;
    }

    private static @NotNull Map<Integer, Offer> offers(@NotNull Editor editor) {
        var offers = editor.getUserData(OFFERS);
        if (offers != null) {
            return offers;
        }
        var created = new ConcurrentHashMap<Integer, Offer>();
        if (editor instanceof UserDataHolderEx holder) {
            // The intention passes of the editor check its intentions at once, on threads of their own
            return holder.putUserDataIfAbsent(OFFERS, created);
        }
        editor.putUserData(OFFERS, created);
        return created;
    }

    /**
     * Create the LSP code action parameters for the given caret position or selection.
     * These parameters are used for the textDocument/codeAction request.
     *
     * @param selection the caret position or selection range of the editor
     * @param file      the PSI file being edited
     * @return the LSP code action parameters with range, context, and document identifier
     */
    private static CodeActionParams createCodeActionParams(@NotNull TextRange selection,
                                                           @NotNull PsiFile file,
                                                           boolean invoked) {
        // Get the current document
        Document document = LSPIJUtils.getDocument(file.getVirtualFile());

        Range range = LSPIJUtils.toRange(selection, document);

        // Create the context - empty diagnostics list since this is for intentions, not quick fixes
        CodeActionContext context = new CodeActionContext(Collections.emptyList());
        context.setTriggerKind(invoked ? CodeActionTriggerKind.Invoked : CodeActionTriggerKind.Automatic);

        // Create the text document identifier with the file URI
        // The URI is required for the LSP server to identify which file we're requesting code actions for
        TextDocumentIdentifier textDocument = new TextDocumentIdentifier();
        textDocument.setUri(FileUriSupport.toString(file.getVirtualFile(), null));

        return new CodeActionParams(textDocument, range, context);
    }
}
