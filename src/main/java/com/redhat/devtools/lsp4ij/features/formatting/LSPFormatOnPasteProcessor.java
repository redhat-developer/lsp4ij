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
package com.redhat.devtools.lsp4ij.features.formatting;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.editorActions.CopyPastePostProcessor;
import com.intellij.codeInsight.editorActions.TextBlockTransferableData;
import com.intellij.formatting.service.FormattingService;
import com.intellij.lang.LanguageFormatting;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.psi.codeStyle.CodeStyleManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.awt.datatransfer.Transferable;
import java.util.List;

/**
 * Has the language server format the text which the user pastes, when 'Reformat on paste' of the IDE is 'Reformat
 * block' (#747). In a file whose language has no formatter in the IDE, as a TextMate or a plain text file, IntelliJ
 * only indents the text then, without asking the {@link FormattingService}s. In any other file it asks them itself.
 */
@ApiStatus.Internal
public class LSPFormatOnPasteProcessor extends CopyPastePostProcessor<TextBlockTransferableData> {

    // Nothing is copied for it: IntelliJ calls a processor only with data
    private static final TextBlockTransferableData PASTED = () -> null;

    @Override
    public @NotNull List<TextBlockTransferableData> collectTransferableData(@NotNull PsiFile file,
                                                                            @NotNull Editor editor,
                                                                            int @NotNull [] startOffsets,
                                                                            int @NotNull [] endOffsets) {
        return List.of();
    }

    @Override
    public @NotNull List<TextBlockTransferableData> extractTransferableData(@NotNull Transferable content) {
        return CodeInsightSettings.getInstance().REFORMAT_ON_PASTE == CodeInsightSettings.REFORMAT_BLOCK
                ? List.of(PASTED) : List.of();
    }

    @Override
    public boolean requiresAllDocumentsToBeCommitted(@NotNull Editor editor, @NotNull Project project) {
        // Nothing is copied for it
        return false;
    }

    @Override
    public void processTransferableData(@NotNull Project project,
                                        @NotNull Editor editor,
                                        @NotNull RangeMarker bounds,
                                        int caretOffset,
                                        @NotNull Ref<? super Boolean> indented,
                                        @NotNull List<? extends TextBlockTransferableData> values) {
        PsiFile file = PsiDocumentManager.getInstance(project).getPsiFile(editor.getDocument());
        if (file == null || LanguageFormatting.INSTANCE.forContext(file) != null
                || StringUtil.isEmptyOrSpaces(editor.getDocument().getText(TextRange.create(bounds)))
                || !canFormatRange(file)) {
            return;
        }
        // Once IntelliJ indented the text, which stays so when the language server doesn't format it
        ApplicationManager.getApplication().invokeLater(() -> format(project, file, bounds), project.getDisposed());
    }

    private static boolean canFormatRange(@NotNull PsiFile file) {
        var service = FormattingService.EP_NAME.findExtension(LSPFormattingAndRangeBothService.class);
        return service != null && service.canFormat(file);
    }

    private static void format(@NotNull Project project, @NotNull PsiFile file, @NotNull RangeMarker pasted) {
        if (!pasted.isValid() || TextRange.create(pasted).isEmpty() || !file.isValid()) {
            return;
        }
        PsiDocumentManager.getInstance(project).commitDocument(pasted.getDocument());
        // Not a command of its own, which would end without a change, as IntelliJ applies the reply of the language
        // server later: Undo and Redo take the format and the paste as one step, as with a formatter of the IDE
        CommandProcessor.getInstance().runUndoTransparentAction(() -> WriteAction.run(() ->
                CodeStyleManager.getInstance(project).reformatText(file, List.of(TextRange.create(pasted)))));
    }
}
