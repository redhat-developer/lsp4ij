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
package com.redhat.devtools.lsp4ij.features.codeAction.quickfix;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionInvocation;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionIntentionAction;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionProvider;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.atomic.AtomicReference;

/**
 * LSP quick fix.
 */
public class LSPQuickFixIntentionAction extends LSPLazyCodeActionIntentionAction {

    private final @NotNull LSPLazyCodeActions lazyCodeActions;

    // The last time the user asked for the code actions, with Show Context Actions, that this quick fix loaded its code
    // action for (#2824)
    private final AtomicReference<CodeActionInvocation> loadedFor = new AtomicReference<>();

    public LSPQuickFixIntentionAction(@NotNull LSPLazyCodeActions lazyCodeActions,
                                      int index) {
        super(index);
        this.lazyCodeActions = lazyCodeActions;
        super.setLazyCodeActions(lazyCodeActions);
    }

    @Override
    public boolean isAvailable(@NotNull Project project, Editor editor, PsiFile file) {
        var invocation = CodeActionInvocation.of(editor);
        var loaded = loadedFor.get();
        if (invocation != null && invocation != loaded
                && !ApplicationManager.getApplication().isDispatchThread()
                && ProjectIndexingManager.canExecuteLSPFeature(file) == ExecuteLSPFeatureStatus.NOW
                && loadedFor.compareAndSet(loaded, invocation)) {
            // The user asks for the code actions at the caret: the first check made for that time asks for the quick
            // fixes of the diagnostics again, with the trigger kind Invoked, and this quick fix loads its code action
            // from that answer. The EDT, which doesn't wait for the answer, keeps the one it has.
            lazyCodeActions.askedByTheUser(invocation);
            // Forgets the code action that this quick fix loaded, and answers from the load's own result: another
            // check of the quick fix, on another thread, can read the field meanwhile
            super.setLazyCodeActions(lazyCodeActions);
            return isValidCodeAction(load(lazyCodeActions));
        }
        return super.isAvailable(project, editor, file);
    }

    @Override
    protected @Nullable Either<CodeActionData, Boolean> load(@NotNull LSPLazyCodeActionProvider provider) {
        int answers = lazyCodeActions.answersAfterGiveWay();
        var loaded = super.load(provider);
        if (lazyCodeActions.answersAfterGiveWay() != answers) {
            // The answer came as this load kept the code action from before in its place, maybe after the answer had
            // made this quick fix forget it: load it again, from the answer
            loaded = super.load(provider);
        }
        return loaded;
    }

    /**
     * Forgets the code action that this quick fix loaded, so that its next check loads it again.
     */
    void forgetLoadedCodeAction() {
        super.setLazyCodeActions(lazyCodeActions);
    }
}
