/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook.impl;

import com.intellij.lang.Language;
import com.intellij.notebooks.jupyter.core.jupyter.CellType;
import com.intellij.notebooks.visualization.NotebookCellLines;
import com.intellij.notebooks.visualization.NotebookCellLinesProvider;
import com.intellij.notebooks.visualization.NotebookIntervalPointer;
import com.intellij.notebooks.visualization.NotebookIntervalPointerFactory;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Key;
import com.redhat.devtools.lsp4ij.internal.notebook.IDENotebookCell;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookCellsProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * {@link NotebookCellsProvider} on the notebook API of IntelliJ 2025.3 and later.
 */
public class IDENotebookCellsProvider implements NotebookCellsProvider {

    // Kept on the interval pointer of a cell, which follows the cell when it moves
    private static final Key<String> CELL_ID = Key.create("lsp4ij.notebook.cell.id");

    private final AtomicInteger lastId = new AtomicInteger();

    @Override
    public @Nullable List<IDENotebookCell> getCells(@NotNull Project project, @NotNull Document document) {
        // The notebook editor installs the provider of the cell lines on its document, which this does too when the
        // file connects first. Null when no plugin reads the cells of the file's language
        if (NotebookCellLinesProvider.Companion.install(project, document) == null) {
            return null;
        }
        NotebookCellLines cellLines = NotebookCellLines.Companion.get(document);
        NotebookIntervalPointerFactory pointers = NotebookIntervalPointerFactory.Companion.getOrNull(project, document);
        if (pointers == null) {
            return null;
        }
        List<IDENotebookCell> cells = new ArrayList<>();
        for (NotebookCellLines.Interval interval : cellLines.getIntervals()) {
            NotebookIntervalPointer pointer = pointers.create(interval);
            String id = pointer.getUserData(CELL_ID);
            if (id == null) {
                id = "c" + lastId.incrementAndGet();
                pointer.putUserData(CELL_ID, id);
            }
            cells.add(new IDENotebookCell(id,
                    interval.getType() == CellType.CODE,
                    getLanguageId(interval),
                    interval.getType() == CellType.CODE ? interval.getLanguage() : null,
                    interval.getFirstContentLine(),
                    interval.getLastContentLine()));
        }
        return cells;
    }

    private static @NotNull String getLanguageId(@NotNull NotebookCellLines.Interval interval) {
        if (interval.getType() == CellType.MARKDOWN) {
            return "markdown";
        }
        if (interval.getType() == CellType.RAW) {
            return "raw";
        }
        Language language = interval.getLanguage();
        return language.getID().toLowerCase(Locale.ROOT);
    }
}
