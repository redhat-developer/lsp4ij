/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.AnActionResult;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.editor.Editor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Notes, while Show Context Actions (Alt+Enter) runs, that the user asks for the code actions at the caret of its
 * editor, so that the checks of the intentions and the quick fixes that it makes ask the language servers with the
 * trigger kind {@code Invoked} (#2824). The action checks them before it ends, under a modal progress.
 */
@ApiStatus.Internal
public class ShowContextActionsListener implements AnActionListener {

    @Override
    public void beforeActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event) {
        var editor = editorOfShowContextActions(action, event);
        if (editor != null) {
            CodeActionInvocation.begin(editor);
        }
    }

    @Override
    public void afterActionPerformed(@NotNull AnAction action, @NotNull AnActionEvent event, @NotNull AnActionResult result) {
        // Also when the action failed: the checks made after it are IntelliJ's own
        var editor = editorOfShowContextActions(action, event);
        if (editor != null) {
            CodeActionInvocation.end(editor);
        }
    }

    private static @Nullable Editor editorOfShowContextActions(@NotNull AnAction action, @NotNull AnActionEvent event) {
        if (!IdeActions.ACTION_SHOW_INTENTION_ACTIONS.equals(ActionManager.getInstance().getId(action))) {
            return null;
        }
        return event.getData(CommonDataKeys.EDITOR);
    }
}
