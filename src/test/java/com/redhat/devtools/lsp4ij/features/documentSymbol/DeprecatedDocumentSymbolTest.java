/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.documentSymbol;

import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.tree.TreeUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolStructureViewModel.LSPDocumentSymbolViewElement;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.SymbolTag;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * A document symbol which is deprecated, by the tag {@link SymbolTag#Deprecated} or by the boolean {@code deprecated},
 * is struck out in the Structure view, as a deprecated Java member is (#2238).
 */
public class DeprecatedDocumentSymbolTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "class Old\nclass Older\nclass New\n";

    public DeprecatedDocumentSymbolTest() {
        super("*.foo");
    }

    public void testTheClientDeclaresTheDeprecatedTagOfDocumentAndWorkspaceSymbols() {
        open();
        var capabilities = MockLanguageServer.INSTANCE.getInitializeParams().getCapabilities();
        assertEquals(List.of(SymbolTag.Deprecated),
                capabilities.getTextDocument().getDocumentSymbol().getTagSupport().getValueSet());
        assertEquals(List.of(SymbolTag.Deprecated),
                capabilities.getWorkspace().getSymbol().getTagSupport().getValueSet());
    }

    public void testASymbolDeprecatedByItsTagOrByTheBooleanIsStruckOutInTheStructureView() {
        var byTag = symbol("Old", 0);
        byTag.setTags(List.of(SymbolTag.Deprecated));
        var byBoolean = symbol("Older", 1);
        // The boolean of a server which doesn't use the tags, deprecated since LSP 3.16
        byBoolean.setDeprecated(true);

        open(byTag, byBoolean, symbol("New", 2));

        assertEquals(List.of("Old struck out", "Older struck out", "New"), structureView());
    }

    public void testAChildSymbolIsStruckOutUnderAParentWhichIsNot() {
        var parent = symbol("Old", 0);
        var child = symbol("Older", 1);
        child.setTags(List.of(SymbolTag.Deprecated));
        parent.setChildren(List.of(child));

        open(parent);

        assertEquals(List.of("Old", "Older struck out"), structureView());
    }

    public void testAFlatSymbolKeepsItsDeprecationAsADocumentSymbol() {
        var byTag = symbolInformation("Old", 0);
        byTag.setTags(List.of(SymbolTag.Deprecated));
        var byBoolean = symbolInformation("Older", 1);
        byBoolean.setDeprecated(true);

        assertEquals(List.of(SymbolTag.Deprecated), LSPDocumentSymbolSupport.convertToDocumentSymbol(byTag).getTags());
        assertEquals(Boolean.TRUE, LSPDocumentSymbolSupport.convertToDocumentSymbol(byBoolean).getDeprecated());
        var plain = LSPDocumentSymbolSupport.convertToDocumentSymbol(symbolInformation("New", 2));
        assertNull(plain.getTags());
        assertNull(plain.getDeprecated());
    }

    private void open(@NotNull DocumentSymbol... symbols) {
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setDocumentSymbols(symbols);
        awaitLanguageServers(myFixture.configureByText("main.foo", TEXT));
    }

    /**
     * Returns the document symbols which the Structure view shows, in order, each followed by "struck out" if its
     * presentation has the attributes of a deprecated symbol. The view is built once the language server's document
     * symbols are there: its model shows none while the IDE indexes, nor before the symbols arrive, which a slow machine
     * may still wait for when the view is built.
     */
    private @NotNull List<String> structureView() {
        IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
        PlatformTestUtil.waitWithEventsDispatching("the IDE must stop indexing",
                () -> !ProjectIndexingManager.isIndexingAll(), 30);
        var symbols = LSPFileSupport.getSupport(myFixture.getFile())
                .getDocumentSymbolSupport()
                .getDocumentSymbols(new DocumentSymbolParams(new TextDocumentIdentifier()));
        PlatformTestUtil.waitWithEventsDispatching("the language server must send the document symbols",
                symbols::isDone, 30);
        var nodes = new ArrayList<String>();
        myFixture.testStructureView(component -> {
            var tree = component.getTree();
            PlatformTestUtil.expandAll(tree);
            for (int row = 0; row < tree.getRowCount(); row++) {
                var node = TreeUtil.getAbstractTreeNode(tree.getPathForRow(row));
                if (node != null && node.getValue() instanceof LSPDocumentSymbolViewElement) {
                    node.update();
                    var presentation = node.getPresentation();
                    nodes.add(CodeInsightColors.DEPRECATED_ATTRIBUTES.equals(presentation.getTextAttributesKey())
                            ? presentation.getPresentableText() + " struck out"
                            : presentation.getPresentableText());
                }
            }
        });
        return nodes;
    }

    private static @NotNull DocumentSymbol symbol(@NotNull String name, int line) {
        return new DocumentSymbol(name, SymbolKind.Class, range(line, 0, name), range(line, 6, name));
    }

    private static @NotNull SymbolInformation symbolInformation(@NotNull String name, int line) {
        return new SymbolInformation(name, SymbolKind.Class, new Location("file:///main.foo", range(line, 0, name)));
    }

    private static @NotNull Range range(int line, int start, @NotNull String name) {
        return new Range(new Position(line, start), new Position(line, "class ".length() + name.length()));
    }
}
