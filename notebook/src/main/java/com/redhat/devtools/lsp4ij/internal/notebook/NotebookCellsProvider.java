/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Gives the cells of a notebook document. The implementation uses the notebook API of the IDE, which is public since
 * IntelliJ 2026.2, so it is registered only when the notebook plugin is there, and asked only from build 262 on.
 */
public interface NotebookCellsProvider {

    /**
     * Returns the cells of the document, in their order, or null if the IDE doesn't edit it as a notebook.
     * The caller has read access.
     */
    @Nullable List<IDENotebookCell> getCells(@NotNull Project project, @NotNull Document document);
}
