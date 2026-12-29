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

import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.RefactoringActionHandler;
import com.intellij.refactoring.actions.BaseRefactoringAction;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * The entry of the Refactor menu, and of 'Refactor This', which shows the refactorings that the language servers of the
 * file offer at the caret, or for the selection (#196). It asks them only once the user chooses it, so that the menu
 * never waits for a language server.
 * <p>
 * It is a {@link BaseRefactoringAction}, as 'Refactor This' lists no other actions.
 */
@ApiStatus.Internal
public class LSPRefactoringsAction extends BaseRefactoringAction {

    @Override
    protected boolean isAvailableInEditorOnly() {
        return true;
    }

    @Override
    protected boolean isEnabledOnElements(PsiElement @NotNull [] elements) {
        return false;
    }

    /**
     * Returns false, which hides this action, for a file whose language servers offer no refactorings, as any file
     * without a language server.
     */
    @Override
    protected boolean isAvailableForFile(PsiFile file) {
        return ProjectIndexingManager.canExecuteLSPFeature(file) == ExecuteLSPFeatureStatus.NOW
                && LanguageServiceAccessor.getInstance(file.getProject())
                .hasAny(file, server -> LSPRefactoringsRequest.mayHaveRefactorings(server.getClientFeatures(), file));
    }

    @Override
    protected @NotNull RefactoringActionHandler getHandler(@NotNull DataContext dataContext) {
        return new LSPRefactoringsHandler();
    }
}
