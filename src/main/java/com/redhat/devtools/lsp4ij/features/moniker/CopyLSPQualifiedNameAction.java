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
package com.redhat.devtools.lsp4ij.features.moniker;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.codeInsight.hint.HintManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.awt.datatransfer.StringSelection;

/**
 * Copies the qualified name which the language server gives the symbol at the caret. It is an action of its own, as
 * IntelliJ asks for the text of {@code Copy Reference} on the UI thread, which must not wait for a language server.
 */
@ApiStatus.Internal
public class CopyLSPQualifiedNameAction extends AnAction {

    @Override
    public void update(@NotNull AnActionEvent e) {
        PsiFile file = e.getData(CommonDataKeys.PSI_FILE);
        e.getPresentation().setEnabledAndVisible(e.getProject() != null && file != null
                && e.getData(CommonDataKeys.EDITOR) != null
                && ProjectIndexingManager.canExecuteLSPFeature(file) == ExecuteLSPFeatureStatus.NOW
                && LanguageServiceAccessor.getInstance(e.getProject())
                .hasAny(file, server -> LSPQualifiedNames.isSupported(server.getClientFeatures(), file)));
    }

    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        PsiFile file = e.getData(CommonDataKeys.PSI_FILE);
        Editor editor = e.getData(CommonDataKeys.EDITOR);
        if (project == null || file == null || file.getVirtualFile() == null || editor == null) {
            return;
        }
        var document = editor.getDocument();
        // Also with the caret right after the name
        int offset = TargetElementUtil.adjustOffset(file, document, editor.getCaretModel().getOffset());
        // Of the text as it is now, whatever the user types while the language servers are asked
        var position = LSPIJUtils.toPosition(offset, document);
        String title = LanguageServerBundle.message("lsp.qualified.name.progress.title", file.getName());
        ProgressManager.getInstance().run(new Task.Backgroundable(project, title, true) {

            private volatile @Nullable String name;
            private volatile boolean failed;

            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                var cancellationSupport = new CancellationSupport();
                var names = new LSPQualifiedNames(file, cancellationSupport);
                try {
                    name = names.find(position);
                    failed = names.isFailed();
                } catch (ProcessCanceledException e) {
                    cancellationSupport.cancel();
                    throw e;
                }
            }

            @Override
            public void onSuccess() {
                if (name != null) {
                    CopyPasteManager.getInstance().setContents(new StringSelection(name));
                }
                if (!isShowing(editor)) {
                    return;
                }
                if (name != null) {
                    // It comes a moment later than the choice of the action: say when it is there. A hint is HTML
                    HintManager.getInstance().showInformationHint(editor, LanguageServerBundle.message(
                            "lsp.qualified.name.copied", StringUtil.escapeXmlEntities(name)));
                } else if (!failed) {
                    // The error of a language server is reported already
                    HintManager.getInstance().showErrorHint(editor,
                            LanguageServerBundle.message("lsp.qualified.name.none"));
                }
            }
        });
    }

    /**
     * Returns true if a hint can show in the given editor, which the user can have left, or closed, meanwhile.
     */
    private static boolean isShowing(@NotNull Editor editor) {
        return !editor.isDisposed() && (editor.getContentComponent().isShowing()
                || ApplicationManager.getApplication().isHeadlessEnvironment());
    }
}
