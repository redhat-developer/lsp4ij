/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeNotebookDocumentParams;
import org.eclipse.lsp4j.DidOpenNotebookDocumentParams;
import org.eclipse.lsp4j.NotebookCell;
import org.eclipse.lsp4j.NotebookCellKind;
import org.eclipse.lsp4j.NotebookDocumentSyncRegistrationOptions;
import org.eclipse.lsp4j.NotebookSelector;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;

import java.util.List;
import java.util.function.Consumer;

/**
 * The notebook synchronization with the cells of the IDE's notebooks: nothing replaces
 * {@code NotebookCellsProvider} here. It needs the Notebook Files and Jupyter plugins, which the testNotebook task has.
 * The language of a code cell comes from the plugin of that language: the IDE of the task has no Python plugin, and
 * gives the cells of this Python notebook the language of plain text.
 */
public class NotebookSyncNotebookPluginTest extends LSPCodeInsightFixtureTestCase {

    private static final String NOTEBOOK = """
            {
             "cells": [
              {"cell_type": "code", "execution_count": null, "metadata": {}, "outputs": [], "source": ["a = 1"]},
              {"cell_type": "code", "execution_count": null, "metadata": {}, "outputs": [], "source": ["b = a"]},
              {"cell_type": "markdown", "metadata": {}, "source": ["note"]}
             ],
             "metadata": {"language_info": {"name": "python"}},
             "nbformat": 4,
             "nbformat_minor": 5
            }
            """;

    public NotebookSyncNotebookPluginTest() {
        super("*.ipynb");
    }

    public void testTheCellsOfTheIDEFollowTheChangesOfTheNotebook() throws Exception {
        var provider = NotebookSupport.getCellsProvider();
        assertNotNull("the IDE must give a provider of the cells of its notebooks", provider);
        assertEquals("IDENotebookCellsProvider", provider.getClass().getSimpleName());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setNotebook("jupyter-notebook");
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });

        var file = myFixture.configureByText("test.ipynb", NOTEBOOK);
        awaitLanguageServers(file);
        var open = await(DidOpenNotebookDocumentParams.class);
        assertEquals(List.of("a = 1", "b = a", "note"),
                open.getCellTextDocuments().stream().map(TextDocumentItem::getText).toList());
        assertEquals(List.of(NotebookCellKind.Code, NotebookCellKind.Code, NotebookCellKind.Markup),
                open.getNotebookDocument().getCells().stream().map(NotebookCell::getKind).toList());
        // "text" for the code cells: see the class comment
        assertEquals(List.of("text", "text", "markdown"),
                open.getCellTextDocuments().stream().map(TextDocumentItem::getLanguageId).toList());
        var first = open.getCellTextDocuments().get(0).getUri();
        var second = open.getCellTextDocuments().get(1).getUri();

        // Edit
        change(document -> replace(document, "a = 1", "a = 2"));
        var edit = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getTextContent();
        assertEquals(1, edit.size());
        assertEquals(first, edit.get(0).getDocument().getUri());

        // Add a cell between the two
        change(document -> document.insertString(offset(document, "a = 2") + "a = 2".length(), "\n#%%\nc = 3"));
        var added = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertEquals(1, added.getArray().getStart());
        assertEquals(0, added.getArray().getDeleteCount());
        assertEquals(List.of("c = 3"), added.getDidOpen().stream().map(TextDocumentItem::getText).toList());
        var third = added.getDidOpen().get(0).getUri();

        // A diagnostic of the last code cell is shown at its line in the file
        MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(second,
                List.of(new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem"))));
        awaitDiagnosticLine(file, "b = a");

        // Move the last code cell above the others, as the move action of the IDE does: it inserts a copy, says that the
        // two cells changed places, and removes the original. The action itself needs the notebook editor
        var pluginClassLoader = provider.getClass().getClassLoader();
        change(document -> {
            document.insertString(0, "#%%\nb = a\n");
            swapCells(pluginClassLoader, document, 0, 3);
            String original = "\n#%%\nb = a";
            int start = document.getText().lastIndexOf(original);
            document.deleteString(start, start + original.length());
        });
        var moved = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertTrue("a cell which moves is not closed", moved.getDidClose() == null || moved.getDidClose().isEmpty());
        assertEquals(second, moved.getArray().getCells().get(0).getDocument());

        // Delete the added cell
        change(document -> {
            int start = offset(document, "\n#%%\nc = 3");
            document.deleteString(start, start + "\n#%%\nc = 3".length());
        });
        var removed = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertEquals(List.of(third), removed.getDidClose().stream().map(TextDocumentIdentifier::getUri).toList());
    }

    // NotebookIntervalPointerFactory.modifyPointers(List.of(new Swap(first, second))): the tests compile against an IDE
    // which may not have this API
    private void swapCells(ClassLoader loader, Document document, int first, int second) {
        try {
            var factoryClass = Class.forName("com.intellij.notebooks.visualization.NotebookIntervalPointerFactory",
                    true, loader);
            var companion = factoryClass.getField("Companion").get(null);
            var factory = companion.getClass().getMethod("getOrNull", Project.class, Document.class)
                    .invoke(companion, myFixture.getProject(), document);
            var swap = Class.forName(factoryClass.getName() + "$Swap", true, loader)
                    .getConstructor(int.class, int.class).newInstance(first, second);
            factoryClass.getMethod("modifyPointers", Iterable.class).invoke(factory, List.of(swap));
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static int offset(Document document, String text) {
        int offset = document.getText().indexOf(text);
        assertTrue("no " + text + " in " + document.getText(), offset >= 0);
        return offset;
    }

    private static void replace(Document document, String text, String replacement) {
        int start = offset(document, text);
        document.replaceString(start, start + text.length(), replacement);
    }

    // Forgets the notifications received so far, then changes the document
    private void change(Consumer<Document> change) {
        MockLanguageServer.INSTANCE.getNotebookNotifications().clear();
        var document = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            change.accept(document);
            PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
        });
    }

    private <T> T await(Class<T> type) {
        PlatformTestUtil.waitWithEventsDispatching(
                "the server must get a " + type.getSimpleName(),
                () -> MockLanguageServer.INSTANCE.getNotebookNotifications().stream().anyMatch(type::isInstance),
                SERVER_START_TIMEOUT_SECONDS);
        return MockLanguageServer.INSTANCE.getNotebookNotifications().stream()
                .filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private void awaitDiagnosticLine(PsiFile file, String text) {
        var document = myFixture.getEditor().getDocument();
        int line = document.getLineNumber(offset(document, text));
        PlatformTestUtil.waitWithEventsDispatching("the diagnostic must be at line " + line,
                () -> diagnosticLines(file).equals(List.of(line)), IN_MEMORY_TIMEOUT_SECONDS);
    }

    private List<Integer> diagnosticLines(PsiFile file) {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().stream()
                .flatMap(wrapper -> wrapper.getOpenedDocuments().stream())
                .filter(document -> document.getFile().equals(file.getVirtualFile()))
                .flatMap(document -> document.getDiagnostics().stream())
                .map(diagnostic -> diagnostic.getRange().getStart().getLine())
                .toList();
    }
}
