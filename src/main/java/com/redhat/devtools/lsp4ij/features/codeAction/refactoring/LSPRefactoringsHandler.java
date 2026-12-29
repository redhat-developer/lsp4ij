/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction.refactoring;

import com.intellij.codeInsight.FileModificationService;
import com.intellij.codeInsight.hint.HintManager;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.ui.popup.ListSeparator;
import com.intellij.openapi.ui.popup.PopupStep;
import com.intellij.openapi.ui.popup.util.BaseListPopupStep;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.RefactoringActionHandler;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.WorkspaceEditSnapshot;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionIntentionAction;
import com.redhat.devtools.lsp4ij.features.codeAction.refactoring.LSPRefactoringsRequest.Offer;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.stream.Collectors;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;

/**
 * Asks the language servers for the refactorings at the caret, or of the selection, in a background task which the user
 * can cancel, shows them in a popup by their kind, and applies the one which the user chooses, as an intention does.
 */
final class LSPRefactoringsHandler implements RefactoringActionHandler {

    @Override
    public void invoke(@NotNull Project project, Editor editor, PsiFile file, DataContext dataContext) {
        if (editor == null || file == null || file.getVirtualFile() == null) {
            return;
        }
        var document = editor.getDocument();
        // The code actions, and their edits, are for the text as it is now
        long stamp = document.getModificationStamp();
        Range range = LSPIJUtils.toRange(editor.getCaretModel().getPrimaryCaret().getSelectionRange(), document);
        String title = LanguageServerBundle.message("lsp.refactorings.progress.title", file.getName());
        ProgressManager.getInstance().run(new Task.Backgroundable(project, title, true) {

            // null if no language server answered
            private volatile @Nullable List<Offer> refactorings;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                refactorings = getRefactorings(file, range);
            }

            @Override
            public void onSuccess() {
                if (refactorings == null || !isValid(project, editor, file)
                        || !isShowing(editor)) {
                    return;
                }
                if (document.getModificationStamp() != stamp
                        // A code action gives no text then
                        || ProjectIndexingManager.canExecuteLSPFeature(file) != ExecuteLSPFeatureStatus.NOW) {
                    showUnavailable(editor);
                    return;
                }
                show(refactorings, project, editor, file, stamp);
            }
        });
    }

    @Override
    public void invoke(@NotNull Project project, PsiElement @NotNull [] elements, DataContext dataContext) {
        // In an editor only
    }

    private static @Nullable List<Offer> getRefactorings(@NotNull PsiFile file, @NotNull Range range) {
        var cancellationSupport = new CancellationSupport();
        var future = LSPRefactoringsRequest.send(file, range, cancellationSupport);
        try {
            awaitWithCheckCanceled(future);
        } catch (ProcessCanceledException e) {
            // The user cancels the task
            cancellationSupport.cancel();
            throw e;
        } catch (CancellationException e) {
            // Nothing to show
        }
        return isDoneNormally(future) ? future.getNow(null) : null;
    }

    private static boolean isValid(@NotNull Project project, @NotNull Editor editor, @NotNull PsiFile file) {
        return !project.isDisposed() && !editor.isDisposed() && file.isValid();
    }

    /**
     * Returns false if the user went to another tab meanwhile: a popup and a hint need an editor which shows. Without a
     * screen, as in the tests, no editor does.
     */
    private static boolean isShowing(@NotNull Editor editor) {
        return editor.getContentComponent().isShowing()
                || ApplicationManager.getApplication().isHeadlessEnvironment();
    }

    private static void showUnavailable(@NotNull Editor editor) {
        HintManager.getInstance().showErrorHint(editor,
                LanguageServerBundle.message("lsp.intention.code.action.unavailable"));
    }

    private static void show(@NotNull List<Offer> refactorings,
                             @NotNull Project project,
                             @NotNull Editor editor,
                             @NotNull PsiFile file,
                             long stamp) {
        // By their kind, in the order of the language server
        List<Refactoring> choices = refactorings.stream()
                .map(Refactoring::of)
                .filter(refactoring -> StringUtil.isNotEmpty(refactoring.text()))
                .collect(Collectors.groupingBy(Refactoring::kind, LinkedHashMap::new, Collectors.toList()))
                .values().stream()
                .flatMap(List::stream)
                .toList();
        if (choices.isEmpty()) {
            HintManager.getInstance().showErrorHint(editor, LanguageServerBundle.message("lsp.refactorings.none"));
            return;
        }
        JBPopupFactory.getInstance()
                .createListPopup(new RefactoringsStep(choices, project, editor, file, stamp))
                .showInBestPositionFor(editor);
    }

    /**
     * A refactoring of the popup.
     *
     * @param text           its text.
     * @param kind           the text of its kind, as Extract.
     * @param disabledReason why the language server disabled it, or null if it can be applied.
     * @param intention      the intention which applies it.
     * @param offer          the refactoring, as the language server gave it.
     */
    private record Refactoring(@NotNull @NlsSafe String text,
                               @NotNull @NlsContexts.Separator String kind,
                               @Nullable @NlsSafe String disabledReason,
                               @NotNull LSPLazyCodeActionIntentionAction intention,
                               @NotNull Offer offer) {

        static @NotNull Refactoring of(@NotNull Offer offer) {
            CodeActionData codeAction = offer.codeAction();
            var intention = new LSPLazyCodeActionIntentionAction(0) {
                @Override
                protected @NotNull WorkspaceEditSnapshot getSnapshot(@NotNull LanguageServerItem languageServer) {
                    // An edit which is resolved is for the documents as they were at the request, too
                    return offer.snapshot();
                }
            };
            intention.setLazyCodeActions(index -> Either.forLeft(codeAction));
            var disabled = codeAction.codeAction().isRight() ? codeAction.codeAction().getRight().getDisabled() : null;
            return new Refactoring(intention.getText(), intention.getFamilyName(),
                    disabled != null ? disabled.getReason() : null, intention, offer);
        }

        /**
         * Returns why the edit of the refactoring can't be applied, as another file which it changes has changed since
         * the request, or null if it can. To call in the write action which applies it. The edit of a code action which
         * is still to be resolved is checked by its intention, once it is.
         */
        @Nullable String getRefusal() {
            var codeAction = offer.codeAction().codeAction();
            var edit = codeAction.isRight() ? codeAction.getRight().getEdit() : null;
            return edit != null ? offer.snapshot().validate(edit) : null;
        }
    }

    private static final class RefactoringsStep extends BaseListPopupStep<Refactoring> {

        private final Project project;
        private final Editor editor;
        private final PsiFile file;
        private final long stamp;

        RefactoringsStep(@NotNull List<Refactoring> refactorings,
                         @NotNull Project project,
                         @NotNull Editor editor,
                         @NotNull PsiFile file,
                         long stamp) {
            super(LanguageServerBundle.message("lsp.refactorings.popup.title"), refactorings);
            this.project = project;
            this.editor = editor;
            this.file = file;
            this.stamp = stamp;
        }

        @Override
        public @NotNull String getTextFor(Refactoring refactoring) {
            return refactoring.disabledReason() != null
                    ? LanguageServerBundle.message("lsp.refactorings.disabled", refactoring.text())
                    : refactoring.text();
        }

        @Override
        public @Nullable ListSeparator getSeparatorAbove(Refactoring refactoring) {
            int index = getValues().indexOf(refactoring);
            return index > 0 && getValues().get(index - 1).kind().equals(refactoring.kind())
                    ? null : new ListSeparator(refactoring.kind());
        }

        @Override
        public boolean isSpeedSearchEnabled() {
            return true;
        }

        @Override
        public @Nullable PopupStep<?> onChosen(Refactoring refactoring, boolean finalChoice) {
            return doFinalStep(() -> apply(refactoring));
        }

        private void apply(@NotNull Refactoring refactoring) {
            if (!isValid(project, editor, file)) {
                return;
            }
            if (refactoring.disabledReason() != null) {
                // A hint is HTML
                HintManager.getInstance().showErrorHint(editor,
                        StringUtil.escapeXmlEntities(refactoring.disabledReason()));
                return;
            }
            if (!FileModificationService.getInstance().prepareFileForWrite(file) || !isValid(project, editor, file)) {
                return;
            }
            // Checked last, as to make the file writable can change it, as with a check-out of a version control
            if (editor.getDocument().getModificationStamp() != stamp) {
                // Its edit would change the wrong text
                showUnavailable(editor);
                return;
            }
            WriteCommandAction.runWriteCommandAction(project, refactoring.text(), null, () -> {
                String refusal = refactoring.getRefusal();
                if (refusal != null) {
                    HintManager.getInstance().showErrorHint(editor, refusal);
                    return;
                }
                refactoring.intention().invoke(project, editor, file);
            });
        }
    }
}
