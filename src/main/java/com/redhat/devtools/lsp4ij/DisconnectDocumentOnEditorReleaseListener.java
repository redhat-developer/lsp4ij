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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.editor.event.EditorFactoryEvent;
import com.intellij.openapi.editor.event.EditorFactoryListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;

/**
 * Disconnects a file from its language servers once the last editor that shows it outside a tab is released, as the
 * close of its last tab does ({@link LSPFileListener#fileClosed}), unless a tab shows it (#2341). Such editors are
 * those of the diff viewer, of the previews of Find in Files and of the usages, and of popups such as Quick Definition:
 * the features of LSP4IJ connect the file they show, and before this, it stayed connected for good.
 */
public class DisconnectDocumentOnEditorReleaseListener implements EditorFactoryListener {

    @Override
    public void editorReleased(@NotNull EditorFactoryEvent event) {
        Editor editor = event.getEditor();
        Project project = editor.getProject();
        if (project == null || project.isDisposed() || editor.getEditorKind() == EditorKind.MAIN_EDITOR) {
            // The editor of a tab is released as its tab closes, which disconnects the file
            return;
        }
        VirtualFile file = FileDocumentManager.getInstance().getFile(editor.getDocument());
        if (file == null) {
            return;
        }
        // Once the editor is released, as it may still be among the editors of its document now
        ApplicationManager.getApplication().invokeLater(() -> disconnectUnlessShown(file, project),
                ModalityState.any(), project.getDisposed());
    }

    /**
     * Disconnects the given file from the language servers of the given project, unless a tab or another editor shows
     * it. An operation that connected the file in a scope keeps it until its scope ends, as formatting does.
     */
    private static void disconnectUnlessShown(@NotNull VirtualFile file, @NotNull Project project) {
        if (!file.isValid() || FileEditorManager.getInstance(project).isFileOpen(file)
                || LSPIJUtils.editorsForFile(file, project).length > 0
                || ConnectDocumentToLanguageServerSetupParticipant.isClosingToReopen(file)) {
            return;
        }
        // Counted before the disconnection, so that a connection asked for before the release does not connect the
        // file after it
        ConnectDocumentToLanguageServerSetupParticipant.countEditorClose(file, project);
        for (var languageServer : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
            var uri = languageServer.toUri(file);
            if (uri != null && languageServer.isConnectedTo(uri)) {
                languageServer.disconnectUnlessScoped(uri, !languageServer.isDisposed());
            }
        }
        ConnectDocumentToLanguageServerSetupParticipant.disposeFileSupport(file, project);
    }
}
