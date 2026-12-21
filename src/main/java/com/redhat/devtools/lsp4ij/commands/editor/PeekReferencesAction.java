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
package com.redhat.devtools.lsp4ij.commands.editor;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.commands.LSPCommand;
import com.redhat.devtools.lsp4ij.commands.LSPCommandAction;
import com.redhat.devtools.lsp4ij.features.references.LSPGoToReferenceAction;
import org.eclipse.lsp4j.Position;
import org.jetbrains.annotations.NotNull;

/**
 * Emulates the {@code roslyn.client.peekReferences} command of the C# extension of Visual Studio Code, which the C#
 * Language Server (Roslyn) gives the reference count of its code lenses (#2779). Its arguments are the URI of the
 * document and the position of the symbol, without the references: the action asks the language servers of the file
 * for them, as the C# extension does, and shows them as LSP Reference(s) does.
 */
public class PeekReferencesAction extends LSPCommandAction {

    // The action which shows the references at the caret, which this one shows at the position of the command
    private static final String GO_TO_REFERENCE_ACTION_ID = "LSP.GotoReference";

    @Override
    protected void commandPerformed(@NotNull LSPCommand command, @NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) {
            return;
        }

        // "roslyn.client.peekReferences" command which have 2 arguments:
        // - URI
        // - Position

        // Here a sample of "roslyn.client.peekReferences" command, as the codeLens/resolve of Roslyn gives it:
        /*
          "command": {
            "title": "2 references",
            "command": "roslyn.client.peekReferences",
            "arguments": [
              "file:///c:/.../Program.cs",
              {
                "line": 4,
                "character": 15
              }
            ]
          }
         */
        String uri = command.getArgumentAt(0, String.class);
        Position position = command.getArgumentAt(1, Position.class);
        if (uri == null || position == null) {
            return;
        }

        LanguageServerItem languageServer = getLanguageServer(e);
        VirtualFile file = FileUriSupport.findFileByUri(uri,
                languageServer != null ? languageServer.getClientFeatures() : null);
        Editor editor = e.getData(CommonDataKeys.EDITOR);
        if (file == null || editor == null) {
            return;
        }
        PsiFile psiFile = PsiManager.getInstance(project).findFile(file);
        Document document = LSPIJUtils.getDocument(file);
        if (psiFile == null || document == null) {
            return;
        }
        int offset = LSPIJUtils.toOffset(position, document);
        if (ActionManager.getInstance().getAction(GO_TO_REFERENCE_ACTION_ID) instanceof LSPGoToReferenceAction goToReference) {
            goToReference.goTo(project, psiFile, document, editor, offset, e.getDataContext());
        }
    }

    @Override
    protected @NotNull ActionUpdateThread getCommandPerformedThread() {
        // Reads the file and its document, and shows the references from the event dispatch thread
        return ActionUpdateThread.EDT;
    }
}
