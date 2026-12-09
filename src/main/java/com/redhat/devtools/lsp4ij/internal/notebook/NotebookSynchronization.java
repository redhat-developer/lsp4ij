/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook;

import com.intellij.lang.Language;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPDiagnosticUtils;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeNotebookDocumentParams;
import org.eclipse.lsp4j.DidCloseNotebookDocumentParams;
import org.eclipse.lsp4j.DidOpenNotebookDocumentParams;
import org.eclipse.lsp4j.DidSaveNotebookDocumentParams;
import org.eclipse.lsp4j.NotebookCell;
import org.eclipse.lsp4j.NotebookCellArrayChange;
import org.eclipse.lsp4j.NotebookCellKind;
import org.eclipse.lsp4j.NotebookDocument;
import org.eclipse.lsp4j.NotebookDocumentChangeEvent;
import org.eclipse.lsp4j.NotebookDocumentChangeEventCellStructure;
import org.eclipse.lsp4j.NotebookDocumentChangeEventCellTextContent;
import org.eclipse.lsp4j.NotebookDocumentChangeEventCells;
import org.eclipse.lsp4j.NotebookDocumentIdentifier;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentContentChangeEvent;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.VersionedNotebookDocumentIdentifier;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * The cells of one notebook as one language server knows them: builds the notebookDocument/* notifications, and maps
 * the diagnostics of the cells to the lines of the editor document, which holds all cells.
 */
public class NotebookSynchronization {

    public static final String CELL_URI_PREFIX = "vscode-notebook-cell:";

    private static final Logger LOGGER = Logger.getInstance(NotebookSynchronization.class);

    /**
     * A cell as it was last sent.
     */
    private static final class Cell {
        private final String uri;
        private final NotebookCellKind kind;
        private final String languageId;
        private String text;
        private int version;
        private int firstLine;
        // The lines that the cell has in the editor document: none for a cell without a line
        private int lineCount;

        private Cell(String uri, NotebookCellKind kind, String languageId, String text, int firstLine, int lineCount) {
            this.uri = uri;
            this.kind = kind;
            this.languageId = languageId;
            this.text = text;
            this.firstLine = firstLine;
            this.lineCount = lineCount;
        }

        private NotebookCell toNotebookCell() {
            return new NotebookCell(kind, uri);
        }

        private TextDocumentItem toTextDocument() {
            return new TextDocumentItem(uri, languageId, version, text);
        }
    }

    private final NotebookCellsProvider provider;
    private final String notebookUri;
    // The languages of the cells that the server selects, and null for all of them
    private final @Nullable Set<String> languages;
    // Whether the server selects the notebook only if it has a cell of the selected languages
    private final boolean needsCell;
    private final boolean save;
    // So that cells with the same ID are logged once, not at each change
    private boolean duplicateIdLogged;
    private final IntSupplier versions;
    private final Function<Language, String> languageIds;
    private List<Cell> cells = new ArrayList<>();
    // Whether the last change() found a cell at another line of the document
    private boolean cellsMoved;
    // Whether the last open() or change() gave nothing only for the lack of a cell of the selected languages
    private boolean awaitsSelectedCell;
    // Whether the last change() got no cells from the IDE
    private boolean cellsUnreadable;
    private final Map<String /* cell URI */, List<Diagnostic>> diagnostics = new HashMap<>();

    NotebookSynchronization(@NotNull NotebookCellsProvider provider,
                            @NotNull String notebookUri,
                            @Nullable Set<String> languages,
                            boolean needsCell,
                            boolean save,
                            @NotNull IntSupplier versions,
                            @NotNull Function<Language, String> languageIds) {
        this.provider = provider;
        this.notebookUri = notebookUri;
        this.languages = languages;
        this.needsCell = needsCell;
        this.save = save;
        this.versions = versions;
        this.languageIds = languageIds;
    }

    public boolean isSaveSupported() {
        return save;
    }

    /**
     * Returns the notebookDocument/didOpen of the notebook, or null if the document is not to be opened as a notebook:
     * the IDE gives no cells for it, or the server selects it only for cells of languages that none of them has. The
     * caller has read access.
     */
    public synchronized @Nullable DidOpenNotebookDocumentParams open(@NotNull Project project,
                                                                     @NotNull Document document,
                                                                     int version) {
        List<Cell> current = readCells(project, document);
        awaitsSelectedCell = current != null && needsCell && current.isEmpty();
        if (current == null || awaitsSelectedCell) {
            return null;
        }
        current.forEach(cell -> cell.version = versions.getAsInt());
        cells = current;
        diagnostics.clear();
        var notebook = new NotebookDocument(notebookUri, NotebookSupport.JUPYTER_NOTEBOOK_TYPE, version,
                cells.stream().map(Cell::toNotebookCell).toList());
        return new DidOpenNotebookDocumentParams(notebook, cells.stream().map(Cell::toTextDocument).toList());
    }

    /**
     * Returns whether the last {@link #open} or {@link #change} returned null only because the server selects the
     * notebook for its cells, and none had a selected language: a later change of the document can select it.
     */
    public synchronized boolean awaitsSelectedCell() {
        return awaitsSelectedCell;
    }

    /**
     * Returns whether the document has a cell of the selected languages. The caller has read access.
     */
    public synchronized boolean hasSelectedCell(@NotNull Project project, @NotNull Document document) {
        List<Cell> current = readCells(project, document);
        return current != null && !current.isEmpty();
    }

    /**
     * Returns the notebookDocument/didChange which brings the server from the cells sent last to those of the
     * document, or null if there is nothing to send, or if the document is not to be synchronized as a notebook
     * anymore (see {@link #hasUnreadableCells} and {@link #awaitsSelectedCell}). The caller has read access.
     */
    public synchronized @Nullable DidChangeNotebookDocumentParams change(@NotNull Project project,
                                                                         @NotNull Document document,
                                                                         int version) {
        cellsMoved = false;
        List<Cell> current = readCells(project, document);
        cellsUnreadable = current == null;
        awaitsSelectedCell = current != null && needsCell && current.isEmpty();
        if (current == null || awaitsSelectedCell) {
            // The cells sent last are kept: they are those which the didClose of the notebook names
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
                cell.version = versions.getAsInt();
                opened.add(cell.toTextDocument());
                continue;
            }
            if (!old.text.equals(cell.text)) {
                old.text = cell.text;
                old.version = versions.getAsInt();
                // The whole text of the cell: a change without a range
                textContent.add(new NotebookDocumentChangeEventCellTextContent(
                        new VersionedTextDocumentIdentifier(old.uri, old.version),
                        List.of(new TextDocumentContentChangeEvent(old.text))));
            }
            cellsMoved |= old.firstLine != cell.firstLine;
            old.firstLine = cell.firstLine;
            old.lineCount = cell.lineCount;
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
     * Returns whether the last {@link #change} got no cells from the IDE, as once its notebook API turned out to be
     * another one than the expected one, or once nothing reads the cells of the file anymore: the server can't be sent
     * the changes of the notebook.
     */
    public synchronized boolean hasUnreadableCells() {
        return cellsUnreadable;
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
        // Without those which can't be placed, as for a text document: a null diagnostic would fail the copy, and one
        // without a start or an end the mapping to the lines of the document
        var published = params.getDiagnostics();
        diagnostics.put(cell.uri, published != null ? List.copyOf(LSPDiagnosticUtils.withRange(published)) : List.of());
        return true;
    }

    /**
     * Returns the diagnostics of all cells, with their ranges in the editor document.
     */
    public synchronized @NotNull List<Diagnostic> getDocumentDiagnostics() {
        List<Diagnostic> result = new ArrayList<>();
        for (Cell cell : cells) {
            for (Diagnostic diagnostic : diagnostics.getOrDefault(cell.uri, List.of())) {
                // One which starts after the cell was computed for an older text: it would be shown on the next cell
                var range = diagnostic.getRange();
                if (range != null && range.getStart().getLine() < cell.lineCount) {
                    result.add(withRange(diagnostic, toDocumentRange(range, cell)));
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

    // The range of a cell in the editor document, ending at the latest at the end of the cell
    private static @NotNull Range toDocumentRange(@NotNull Range range, @NotNull Cell cell) {
        Position end = range.getEnd();
        if (end.getLine() >= cell.lineCount) {
            int lastLineStart = cell.text.lastIndexOf('\n') + 1;
            end = new Position(cell.lineCount - 1, cell.text.length() - lastLineStart);
        }
        return new Range(
                new Position(range.getStart().getLine() + cell.firstLine, range.getStart().getCharacter()),
                new Position(end.getLine() + cell.firstLine, end.getCharacter()));
    }

    private static @NotNull Diagnostic withRange(@NotNull Diagnostic source, @NotNull Range range) {
        var shifted = new Diagnostic();
        shifted.setRange(range);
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
        List<IDENotebookCell> ideCells = NotebookSupport.getCells(provider, project, document, notebookUri);
        if (ideCells == null) {
            return null;
        }
        List<Cell> result = new ArrayList<>(ideCells.size());
        Set<String> ids = new HashSet<>();
        for (IDENotebookCell cell : ideCells) {
            String mapped = cell.language() != null ? languageIds.apply(cell.language()) : null;
            String languageId = mapped != null ? mapped : cell.languageId();
            if (languages != null && !languages.contains(languageId)) {
                continue;
            }
            if (!ids.add(cell.id())) {
                if (!duplicateIdLogged) {
                    duplicateIdLogged = true;
                    LOGGER.warn("A cell of " + notebookUri + " is left out, as another one has its ID " + cell.id());
                }
                continue;
            }
            // A cell whose language changes is another cell for the server. Percent-encoded in the URI fragment, which
            // can't hold the # of a language ID such as c#, and so that two language IDs, as c# and c_, give two URIs.
            // A space is %20, not the + of a form, which a server decodes as a +
            String fragment = cell.id() + "-"
                    + URLEncoder.encode(languageId, StandardCharsets.UTF_8).replace("+", "%20");
            result.add(new Cell(Objects.requireNonNull(toCellUri(notebookUri, fragment)),
                    cell.code() ? NotebookCellKind.Code : NotebookCellKind.Markup,
                    languageId,
                    getText(document, cell),
                    cell.firstContentLine(),
                    Math.max(0, cell.lastContentLine() - cell.firstContentLine() + 1)));
        }
        return result;
    }

    /**
     * Returns the URI of a cell of a notebook, or null for a notebook URI without a path, as an opaque one.
     */
    static @Nullable String toCellUri(@NotNull String notebookUri, @NotNull String fragment) {
        URI uri = URI.create(notebookUri);
        if (uri.getRawPath() == null) {
            return null;
        }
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
