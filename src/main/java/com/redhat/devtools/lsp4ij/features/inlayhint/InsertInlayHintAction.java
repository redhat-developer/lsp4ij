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
package com.redhat.devtools.lsp4ij.features.inlayhint;

import com.intellij.codeInsight.hints.declarative.InlayActionPayload;
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider;
import com.intellij.codeInsight.hints.declarative.PsiPointerInlayActionPayload;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.project.DumbAware;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Inserts the inlay hint whose context menu is open, when the language server gave it with text edits (#2951), as a
 * double-click on it does.
 */
@ApiStatus.Internal
public class InsertInlayHintAction extends AnAction implements DumbAware {

    /**
     * The name of the payload of an inlay hint which can be inserted: what inserts it.
     */
    static final String PAYLOAD_NAME = "lsp4ij.insertInlayHint";

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabledAndVisible(e.getData(CommonDataKeys.EDITOR) != null && getAction(e) != null);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        var editor = e.getData(CommonDataKeys.EDITOR);
        var action = getAction(e);
        if (editor != null && action != null) {
            action.onClick(editor);
        }
    }

    private static @Nullable LSPDeclarativeInlayActionHandler.LSPPayloadAction getAction(@NotNull AnActionEvent e) {
        var payloads = e.getData(InlayHintsProvider.getINLAY_PAYLOADS());
        InlayActionPayload payload = payloads != null ? payloads.get(PAYLOAD_NAME) : null;
        return payload instanceof PsiPointerInlayActionPayload pointer
                && pointer.getPointer() instanceof LSPDeclarativeInlayActionHandler.LSPPayloadAction action
                ? action : null;
    }
}
