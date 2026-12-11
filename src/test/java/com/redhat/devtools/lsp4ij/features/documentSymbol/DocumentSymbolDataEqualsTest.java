/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.documentSymbol;

import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.jetbrains.annotations.NotNull;

import java.util.HashSet;
import java.util.List;

/**
 * {@link DocumentSymbolData#equals(Object)} compares the document symbols only, so that it is symmetric and
 * consistent with {@link DocumentSymbolData#hashCode()}: a document symbol data is no longer equal to a PSI element
 * that is not a document symbol data, such as the file for a document symbol of the whole file (#2285).
 */
public class DocumentSymbolDataEqualsTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = """
            module shapes
            class Shape
              area()
              area(scale)""";

    public DocumentSymbolDataEqualsTest() {
        super("*.foo");
    }

    public void testADocumentSymbolDataIsEqualToTheOnesOfAnEqualSymbolAndHasTheirHashCode() {
        var server = open();
        var file = myFixture.getFile();
        var area = new DocumentSymbolData(area(2, "  area()"), file, server);
        var sameArea = new DocumentSymbolData(area(2, "  area()"), file, server);
        var otherArea = new DocumentSymbolData(area(3, "  area(scale)"), file, server);

        assertEquals(area, sameArea);
        assertEquals(sameArea, area);
        assertEquals(area.hashCode(), sameArea.hashCode());
        assertFalse(area.equals(otherArea));
        assertFalse(otherArea.equals(area));
        var set = new HashSet<>(List.of(area));
        assertTrue(set.contains(sameArea));
        assertFalse(set.contains(otherArea));
    }

    public void testADocumentSymbolDataOfTheWholeFileIsNotEqualToTheFile() {
        var server = open();
        var file = myFixture.getFile();
        var wholeFileRange = new Range(new Position(0, 0), new Position(3, "  area(scale)".length()));
        var wholeFile = new DocumentSymbolData(
                new DocumentSymbol("shapes", SymbolKind.Module, wholeFileRange, wholeFileRange), file, server);
        // The selection range of the symbol is the text range of the file, which made them equal before 0.31.0
        assertEquals(file.getTextRange(), wholeFile.getSelectionTextRange());

        assertFalse(wholeFile.equals(file));
        assertFalse(file.equals(wholeFile));
    }

    private @NotNull LanguageServerItem open() {
        MockLanguageServer.reset();
        var servers = awaitLanguageServers(myFixture.configureByText("main.foo", TEXT));
        assertEquals(1, servers.size());
        return servers.getFirst();
    }

    private static @NotNull DocumentSymbol area(int line, @NotNull String text) {
        return new DocumentSymbol("area", SymbolKind.Method,
                new Range(new Position(line, 2), new Position(line, text.length())),
                new Range(new Position(line, 2), new Position(line, 2 + "area".length())));
    }
}
