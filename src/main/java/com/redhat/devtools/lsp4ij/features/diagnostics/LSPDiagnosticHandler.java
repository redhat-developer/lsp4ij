/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.features.diagnostics;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPDocumentBase;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSynchronization;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.jetbrains.annotations.NotNull;

import java.net.URI;
import java.util.function.Consumer;

/**
 * Utility class which receive LSP {@link PublishDiagnosticsParams}
 * from a language server and refresh the Annotation of the Intellij editor.
 *
 * @author Angelo ZERR
 */
public class LSPDiagnosticHandler implements Consumer<PublishDiagnosticsParams> {

    private final @NotNull LanguageServerWrapper languageServerWrapper;

    public LSPDiagnosticHandler(@NotNull LanguageServerWrapper languageServerWrapper) {
        this.languageServerWrapper = languageServerWrapper;
    }

    @Override
    public void accept(@NotNull PublishDiagnosticsParams params) {
        Project project = languageServerWrapper.getProject();
        if (project.isDisposed()) {
            return;
        }
        if (params.getUri() != null && params.getUri().startsWith(NotebookSynchronization.CELL_URI_PREFIX)) {
            // A cell is no file: its diagnostics are those of a part of its notebook
            languageServerWrapper.publishNotebookCellDiagnostics(params);
            return;
        }
        updateDiagnostics(params, project);
    }

    private void updateDiagnostics(@NotNull PublishDiagnosticsParams params, @NotNull Project project) {
        if (project.isDisposed()) {
            return;
        }
        var clientFeatures = languageServerWrapper.getClientFeatures();
        // The file of the URI and its URI in one read action, which the move of a file, a write action, can't come
        // into: the URI is then the one that the diagnostics were published for. A move between the two would give the
        // URI of the file's new place, and the diagnostics that the language server published for its earlier place
        // would go to a document there, as of a language server which may not have the file at its new place
        FileOfUri fileOfUri = ApplicationManager.getApplication().runReadAction((Computable<FileOfUri>) () -> {
            VirtualFile file = FileUriSupport.findFileByUri(params.getUri(), clientFeatures);
            URI fileUri = file != null ? FileUriSupport.getFileUri(file, clientFeatures) : null;
            return fileUri != null ? new FileOfUri(file, fileUri) : null;
        });
        if (fileOfUri == null) {
            return;
        }

        // Update LSP diagnostic reported by the language server id
        languageServerWrapper.updateDiagnostics(fileOfUri.file(),
                fileOfUri.uri(),
                LSPDocumentBase.PUBLISH_DIAGNOSTIC_IDENTIFIER,
                params.getDiagnostics(),
                params.getVersion());
    }

    private record FileOfUri(@NotNull VirtualFile file, @NotNull URI uri) {
    }

}
