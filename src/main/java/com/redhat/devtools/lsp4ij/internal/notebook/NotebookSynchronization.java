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
import com.intellij.openapi.util.TextRange;
import org.eclipse.lsp4j.*;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.util.*;

/**
 * The cells of one notebook as one language server knows them: builds the notebookDocument/* notifications, and maps
 * the diagnostics of the cells to the lines of the editor document, which holds all cells.
 */
public class NotebookSynchronization {

    public static final String CELL_URI_PREFIX = "vscode-notebook-cell:";

    /**
     * A cell as it was last sent.
     */
    private static final class Cell {
        private final String uri;
        private final NotebookCellKind kind;
        private final String languageId;
        private String text;
        private int version = 1;
        private int firstLine;

        private Cell(String uri, NotebookCellKind kind, String languageId, String text, int firstLine) {
            this.uri = uri;
            this.kind = kind;
            this.languageId = languageId;
            this.text = text;
            this.firstLine = firstLine;
        }

        private org.eclipse.lsp4j.NotebookCell toNotebookCell() {
            return new org.eclipse.lsp4j.NotebookCell(kind, uri);
        }

        private TextDocumentItem toTextDocument() {
            return new TextDocumentItem(uri, languageId, version, text);
        }
    }

    private final NotebookCellsProvider provider;
    private final String notebookUri;
    // The languages of the cells that the server selects, and null for all of them
    private final @Nullable Set<String> languages;
    private final boolean save;
    private List<Cell> cells = new ArrayList<>();
    // Whether the last change() found a cell at another line of the document
    private boolean cellsMoved;
    private final Map<String /* cell URI */, List<Diagnostic>> diagnostics = new HashMap<>();

    NotebookSynchronization(@NotNull NotebookCellsProvider provider,
                            @NotNull String notebookUri,
                            @Nullable Set<String> languages,
                            boolean save) {
        this.provider = provider;
        this.notebookUri = notebookUri;
        this.languages = languages;
        this.save = save;
    }

    public boolean isSaveSupported() {
        return save;
    }

    /**
     * Returns the notebookDocument/didOpen of the notebook, or null if the IDE gives no cells for the document. The
     * caller has read access.
     */
    public synchronized @Nullable DidOpenNotebookDocumentParams open(@NotNull Project project,
                                                                     @NotNull Document document,
                                                                     int version) {
        List<Cell> current = readCells(project, document);
        if (current == null) {
            return null;
        }
        cells = current;
        diagnostics.clear();
        var notebook = new NotebookDocument(notebookUri, NotebookSupport.JUPYTER_NOTEBOOK_TYPE, version,
                cells.stream().map(Cell::toNotebookCell).toList());
        return new DidOpenNotebookDocumentParams(notebook, cells.stream().map(Cell::toTextDocument).toList());
    }

    /**
     * Returns the notebookDocument/didChange which brings the server from the cells sent last to those of the
     * document, or null if there is nothing to send. The caller has read access.
     */
    public synchronized @Nullable DidChangeNotebookDocumentParams change(@NotNull Project project,
                                                                         @NotNull Document document,
                                                                         int version) {
        cellsMoved = false;
        List<Cell> current = readCells(project, document);
        if (current == null) {
            return null;
        }
        Map<String, Cell> previous = new LinkedHashMap<>();
        cells.forEach(cell -> previous.put(cell.uri, cell));

        List<NotebookDocumentChangeEventCellTextContent> textContent = new ArrayList<>();
        List<TextDocumentItem> opened = new ArrayList<>();
        for (int i = 0; i < current.size(); i++) {
            Cell cell = current.get(i);
            Cell old = previous.remove(cell.uri);
            if (old == null) {
                opened.add(cell.toTextDocument());
                continue;
            }
            if (!old.text.equals(cell.text)) {
                old.text = cell.text;
                old.version++;
                // The whole text of the cell: a change without a range
                textContent.add(new NotebookDocumentChangeEventCellTextContent(
                        new VersionedTextDocumentIdentifier(old.uri, old.version),
                        List.of(new TextDocumentContentChangeEvent(old.text))));
            }
            cellsMoved |= old.firstLine != cell.firstLine;
            old.firstLine = cell.firstLine;
            current.set(i, old);
        }
        // What is left was removed
        List<TextDocumentIdentifier> closed = previous.keySet().stream().map(TextDocumentIdentifier::new).toList();
        closed.forEach(identifier -> diagnostics.remove(identifier.getUri()));

        NotebookDocumentChangeEventCellStructure structure = getStructureChange(cells, current, opened, closed);
        cells = current;
        if (structure == null && textContent.isEmpty()) {
            return null;
        }
        var changes = new NotebookDocumentChangeEventCells();
        changes.setStructure(structure);
        if (!textContent.isEmpty()) {
            changes.setTextContent(textContent);
        }
        var event = new NotebookDocumentChangeEvent();
        event.setCells(changes);
        return new DidChangeNotebookDocumentParams(new VersionedNotebookDocumentIdentifier(version, notebookUri), event);
    }

    /**
     * Returns whether the last {@link #change} found a cell at another line of the document, whose diagnostics then
     * move with it, also when there is nothing to send: as below a Markdown cell which the server doesn't get.
     */
    public synchronized boolean hasMovedCells() {
        return cellsMoved;
    }

    /**
     * Returns the one splice of the cell array which turns the old cells into the new ones, or null if the cells and
     * their order are the same.
     */
    private static @Nullable NotebookDocumentChangeEventCellStructure getStructureChange(
            List<Cell> oldCells, List<Cell> newCells,
            List<TextDocumentItem> opened, List<TextDocumentIdentifier> closed) {
        int oldSize = oldCells.size();
        int newSize = newCells.size();
        int start = 0;
        while (start < oldSize && start < newSize && oldCells.get(start).uri.equals(newCells.get(start).uri)) {
            start++;
        }
        if (start == oldSize && start == newSize) {
            return null;
        }
        int end = 0;
        while (end < oldSize - start && end < newSize - start
                && oldCells.get(oldSize - 1 - end).uri.equals(newCells.get(newSize - 1 - end).uri)) {
            end++;
        }
        var structure = new NotebookDocumentChangeEventCellStructure(new NotebookCellArrayChange(start,
                oldSize - start - end,
                newCells.subList(start, newSize - end).stream().map(Cell::toNotebookCell).toList()));
        structure.setDidOpen(opened);
        structure.setDidClose(closed);
        return structure;
    }

    public synchronized @NotNull DidSaveNotebookDocumentParams save() {
        return new DidSaveNotebookDocumentParams(new NotebookDocumentIdentifier(notebookUri));
    }

    public synchronized @NotNull DidCloseNotebookDocumentParams close() {
        return new DidCloseNotebookDocumentParams(new NotebookDocumentIdentifier(notebookUri),
                cells.stream().map(cell -> new TextDocumentIdentifier(cell.uri)).toList());
    }

    /**
     * Records the diagnostics that the server published for a cell, and returns true if the cell is of this notebook.
     * The last publication wins, whatever its version: basedpyright 1.40.2 gives the diagnostics of a cell the version
     * of another one once cells were added or removed, so a check of the version would drop current diagnostics.
     */
    public synchronized boolean setCellDiagnostics(@NotNull PublishDiagnosticsParams params) {
        Cell cell = findCell(params.getUri());
        if (cell == null) {
            return false;
        }
        diagnostics.put(cell.uri, List.copyOf(params.getDiagnostics()));
        return true;
    }

    /**
     * Returns the diagnostics of all cells, with their ranges in the editor document.
     */
    public synchronized @NotNull List<Diagnostic> getDocumentDiagnostics() {
        List<Diagnostic> result = new ArrayList<>();
        for (Cell cell : cells) {
            for (Diagnostic diagnostic : diagnostics.getOrDefault(cell.uri, List.of())) {
                if (diagnostic.getRange() != null) {
                    result.add(shift(diagnostic, cell.firstLine));
                }
            }
        }
        return result;
    }

    private @Nullable Cell findCell(@NotNull String uri) {
        for (Cell cell : cells) {
            if (cell.uri.equals(uri)) {
                return cell;
            }
        }
        // A server may encode the URI in its own way, as C%3A for C:
        URI other = parse(uri);
        if (other == null || other.getSchemeSpecificPart() == null) {
            return null;
        }
        for (Cell cell : cells) {
            URI own = parse(cell.uri);
            if (own != null && Objects.equals(own.getFragment(), other.getFragment())
                    && withoutEmptyAuthority(own).equalsIgnoreCase(withoutEmptyAuthority(other))) {
                return cell;
            }
        }
        return null;
    }

    // The decoded path of an opaque or hierarchical URI, written with one or three slashes
    private static String withoutEmptyAuthority(URI uri) {
        String part = uri.getSchemeSpecificPart();
        return part.startsWith("///") ? part.substring(2) : part;
    }

    private static @Nullable URI parse(@NotNull String uri) {
        try {
            return URI.create(uri);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static @NotNull Diagnostic shift(@NotNull Diagnostic source, int lines) {
        var range = source.getRange();
        var shifted = new Diagnostic();
        shifted.setRange(new Range(
                new Position(range.getStart().getLine() + lines, range.getStart().getCharacter()),
                new Position(range.getEnd().getLine() + lines, range.getEnd().getCharacter())));
        shifted.setSeverity(source.getSeverity());
        shifted.setCode(source.getCode());
        shifted.setCodeDescription(source.getCodeDescription());
        shifted.setSource(source.getSource());
        shifted.setMessage(source.getMessage());
        shifted.setTags(source.getTags());
        shifted.setRelatedInformation(source.getRelatedInformation());
        shifted.setData(source.getData());
        return shifted;
    }

    private @Nullable List<Cell> readCells(@NotNull Project project, @NotNull Document document) {
        List<IDENotebookCell> ideCells = provider.getCells(project, document);
        if (ideCells == null) {
            return null;
        }
        List<Cell> result = new ArrayList<>(ideCells.size());
        for (IDENotebookCell cell : ideCells) {
            if (languages != null && !languages.contains(cell.languageId())) {
                continue;
            }
            // A cell whose kind or language changes is another cell for the server
            String fragment = cell.id() + "-" + cell.languageId();
            result.add(new Cell(toCellUri(notebookUri, fragment),
                    cell.code() ? NotebookCellKind.Code : NotebookCellKind.Markup,
                    cell.languageId(),
                    getText(document, cell),
                    cell.firstContentLine()));
        }
        return result;
    }

    static @NotNull String toCellUri(@NotNull String notebookUri, @NotNull String fragment) {
        URI uri = URI.create(notebookUri);
        String authority = uri.getRawAuthority() != null ? "//" + uri.getRawAuthority() : "";
        return CELL_URI_PREFIX + authority + uri.getRawPath() + "#" + fragment;
    }

    private static @NotNull String getText(@NotNull Document document, @NotNull IDENotebookCell cell) {
        int first = cell.firstContentLine();
        int last = Math.min(cell.lastContentLine(), document.getLineCount() - 1);
        if (first < 0 || first > last) {
            return "";
        }
        return document.getText(new TextRange(document.getLineStartOffset(first), document.getLineEndOffset(last)));
    }
}
