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

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.Inlay;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.eclipse.lsp4j.InlayHint;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * The inlay hints of an editor which a language server gave with the text edits that insert them, as the type of a
 * variable, and which a double-click inserts (#2951): those which are alone at their offset, as which one of several is
 * meant is unknown. The context menu of a hint inserts any.
 *
 * @param modificationStamp the modification stamp of the document which the hints are for: once the document changes,
 *                          their text edits may no longer fit, until the hints are asked for again.
 * @param hints             the hints, by their offset.
 */
record InsertableInlayHints(long modificationStamp,
                            @NotNull Map<Integer, InlayHint> hints) {

    private static final Key<InsertableInlayHints> KEY = Key.create("lsp4ij.insertableInlayHints");

    /**
     * Returns true if the given hint has text edits which insert it.
     */
    static boolean isInsertable(@NotNull InlayHint hint) {
        return hint.getTextEdits() != null && !hint.getTextEdits().isEmpty();
    }

    /**
     * Keeps the given hints with the editor which shows them, in place of the ones which it showed before.
     */
    static void keep(@NotNull Editor editor, @NotNull InsertableInlayHints hints) {
        editor.putUserData(KEY, hints);
    }

    /**
     * Returns what inserts the hint which the given inlay of the editor shows, or null if the inlay is none of a hint
     * which a double-click inserts, or if another one, as of another provider of inlay hints, is at its offset too.
     */
    static @Nullable Runnable findInsertion(@NotNull Project project, @NotNull Editor editor, @NotNull Inlay<?> inlay) {
        var shown = editor.getUserData(KEY);
        int offset = inlay.getOffset();
        var hint = shown != null ? shown.hints().get(offset) : null;
        if (hint == null || editor.isViewer() || !isUpToDate(editor, shown.modificationStamp())
                || inlay.getPlacement() != Inlay.Placement.INLINE
                || editor.getInlayModel().getInlineElementsInRange(offset, offset).size() != 1) {
            return null;
        }
        return () -> insert(project, editor, hint, shown.modificationStamp());
    }

    private static boolean isUpToDate(@NotNull Editor editor, long modificationStamp) {
        return editor.getDocument().getModificationStamp() == modificationStamp;
    }

    /**
     * Inserts the given hint with its text edits, as one step for Undo, unless the document has changed since the given
     * modification stamp.
     */
    static void insert(@NotNull Project project,
                       @NotNull Editor editor,
                       @NotNull InlayHint hint,
                       long modificationStamp) {
        Document document = editor.getDocument();
        // The check after the request, which can check a read-only file out in another revision
        if (editor.isDisposed() || editor.isViewer()
                || !FileDocumentManager.getInstance().requestWriting(document, project)
                || !isUpToDate(editor, modificationStamp)) {
            return;
        }
        WriteCommandAction.runWriteCommandAction(project, LanguageServerBundle.message("lsp.hints.insert.command"),
                null, () -> LSPIJUtils.applyEdits(editor, document, hint.getTextEdits()));
    }

    /**
     * Returns the given tooltip, in HTML, with a line which says that a double-click inserts the hint.
     */
    static @NotNull String withTooltip(@Nullable String tooltip) {
        String line = LanguageServerBundle.message("lsp.hints.insert.tooltip");
        return tooltip != null ? tooltip + "<br>" + line : line;
    }
}
