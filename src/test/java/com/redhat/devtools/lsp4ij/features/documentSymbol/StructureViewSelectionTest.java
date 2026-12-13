/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.documentSymbol;

import com.intellij.ide.structureView.newStructureView.StructureViewComponent;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * The Structure view selects the innermost document symbol that contains the caret, as "Always Select Opened Element"
 * does, which compares the document symbol of the caret with the document symbols of the view. These tests pin that
 * selection, which {@link DocumentSymbolData#equals(Object)} decides, so that it stays the same now that it compares
 * document symbols only (#2285).
 */
public class StructureViewSelectionTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = """
            module shapes
            class Shape
              area()
              area(scale)
            class Circle
              area()""";

    public StructureViewSelectionTest() {
        super("*.foo");
    }

    public void testTheInnermostSymbolThatContainsTheCaretIsSelected() {
        open(shape(), circle());

        var selections = selectionsAt(Map.of(
                "the name of a symbol", new Position(1, 7),
                "a symbol, before its name", new Position(1, 0),
                "a symbol, outside of its children", new Position(2, 0),
                "the name of a child", new Position(2, 3),
                "a child, after its name", new Position(3, 8),
                "a child of the same name in another symbol", new Position(5, 3),
                "no symbol", new Position(0, 3)));

        assertEquals(Map.of(
                "the name of a symbol", "Shape:1",
                "a symbol, before its name", "Shape:1",
                "a symbol, outside of its children", "Shape:1",
                "the name of a child", "Shape:1 > area:2",
                "a child, after its name", "Shape:1 > area:3",
                "a child of the same name in another symbol", "Circle:4 > area:5",
                "no symbol", "nothing"), selections);
    }

    public void testASymbolOfTheWholeFileIsSelectedAboveTheSymbolsItContains() {
        // A module symbol whose range and selection range are the whole file, which the file matched before 0.31.0
        var wholeFile = new Range(new Position(0, 0), new Position(5, "  area()".length()));
        var module = new DocumentSymbol("shapes", SymbolKind.Module, wholeFile, wholeFile);
        module.setChildren(List.of(shape(), circle()));
        open(module);

        var selections = selectionsAt(Map.of(
                "the name of the module", new Position(0, 8),
                "the name of a symbol of the module", new Position(4, 8),
                "a child of a symbol of the module", new Position(5, 3)));

        assertEquals(Map.of(
                "the name of the module", "shapes:0",
                "the name of a symbol of the module", "shapes:0 > Circle:4",
                "a child of a symbol of the module", "shapes:0 > Circle:4 > area:5"), selections);
    }

    private void open(@NotNull DocumentSymbol... symbols) {
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setDocumentSymbols(symbols);
        var file = myFixture.configureByText("main.foo", TEXT);
        awaitLanguageServers(file);
        // The model of the Structure view shows no symbol while the IDE indexes, nor before the language server's
        // document symbols are there, which a slow machine may still wait for when the view is built
        waitUntilIndexingEnds(file.getProject());
        var documentSymbols = LSPFileSupport.getSupport(file)
                .getDocumentSymbolSupport()
                .getDocumentSymbols(new DocumentSymbolParams(new TextDocumentIdentifier()));
        PlatformTestUtil.waitWithEventsDispatching("the language server must send the document symbols",
                documentSymbols::isDone, IN_MEMORY_TIMEOUT_SECONDS);
    }

    /**
     * Returns, for each named caret position, the document symbols of the path that the Structure view selects for
     * it, from the outermost one, each as its name and the line where it starts, or "nothing" when no symbol contains
     * the caret.
     */
    private @NotNull Map<String, String> selectionsAt(@NotNull Map<String, Position> carets) {
        var selections = new LinkedHashMap<String, String>();
        myFixture.testStructureView(component -> carets.forEach(
                (name, caret) -> selections.put(name, selectionAt(component, caret))));
        return selections;
    }

    /**
     * Moves the caret to the given position and selects the element of the caret, as "Always Select Opened Element"
     * does, and returns the path that the Structure view selects.
     */
    private @NotNull String selectionAt(@NotNull StructureViewComponent component, @NotNull Position caret) {
        var editor = myFixture.getEditor();
        editor.getCaretModel().moveToOffset(
                editor.getDocument().getLineStartOffset(caret.getLine()) + caret.getCharacter());
        var element = component.getTreeModel().getCurrentEditorElement();
        if (element == null) {
            return "nothing";
        }
        PlatformTestUtil.waitForPromise(component.select(element, false));
        var path = component.getTree().getSelectionPath();
        assertNotNull("The Structure view must select the element of the caret " + caret, path);
        return Stream.of(path.getPath())
                .map(StructureViewComponent::unwrapValue)
                .filter(DocumentSymbolData.class::isInstance)
                .map(DocumentSymbolData.class::cast)
                .map(data -> data.getPresentableText() + ":" + data.getDocumentSymbol().getRange().getStart().getLine())
                .collect(Collectors.joining(" > "));
    }

    /**
     * Returns the class Shape, with two methods of the same name.
     */
    private static @NotNull DocumentSymbol shape() {
        var shape = symbol("Shape", SymbolKind.Class, 1, 3);
        shape.setChildren(List.of(symbol("area", SymbolKind.Method, 2, 2), symbol("area", SymbolKind.Method, 3, 3)));
        return shape;
    }

    /**
     * Returns the class Circle, with a method of the same name as the methods of Shape.
     */
    private static @NotNull DocumentSymbol circle() {
        var circle = symbol("Circle", SymbolKind.Class, 4, 5);
        circle.setChildren(List.of(symbol("area", SymbolKind.Method, 5, 5)));
        return circle;
    }

    /**
     * Returns a document symbol whose range goes from the first character of the given line which isn't a space to the
     * end of the given last line, and whose selection range is its name, in the given line.
     */
    private static @NotNull DocumentSymbol symbol(@NotNull String name, @NotNull SymbolKind kind,
                                                  int line, int lastLine) {
        var lines = TEXT.lines().toList();
        var text = lines.get(line);
        int start = text.length() - text.stripLeading().length();
        int nameStart = text.indexOf(name);
        return new DocumentSymbol(name, kind,
                new Range(new Position(line, start), new Position(lastLine, lines.get(lastLine).length())),
                new Range(new Position(line, nameStart), new Position(line, nameStart + name.length())));
    }
}
