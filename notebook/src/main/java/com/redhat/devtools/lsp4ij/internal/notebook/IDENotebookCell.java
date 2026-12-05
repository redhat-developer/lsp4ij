/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook;

import org.jetbrains.annotations.NotNull;

/**
 * A cell of a notebook, as the IDE's notebook editor has it.
 *
 * @param id               identifies the cell for as long as the notebook editor keeps it, also when the cell moves.
 * @param code             true for a code cell, and false for a Markdown or raw cell.
 * @param languageId       the LSP language ID of the cell.
 * @param firstContentLine the first line of the cell's text in the editor document, after the cell marker.
 * @param lastContentLine  the last line of the cell's text, which is before the first for a cell without a line.
 */
public record IDENotebookCell(@NotNull String id,
                              boolean code,
                              @NotNull String languageId,
                              int firstContentLine,
                              int lastContentLine) {
}
