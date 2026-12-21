/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.documentSymbol;

import com.intellij.psi.PsiFile;
import com.intellij.testFramework.IndexingTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.tree.TreeUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPDocumentSymbolFeature;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolStructureViewModel.LSPDocumentSymbolViewElement;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.DocumentSymbolParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

/**
 * A document symbol's location string ({@link DocumentSymbol#getDetail()} by default, or an override of
 * {@link LSPDocumentSymbolFeature#getLocationString(DocumentSymbol, PsiFile)}) is shown in the Structure view (#2786).
 */
public class DocumentSymbolLocationStringTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "struct Transport\nfield gpa\nfn init\nfn deinit\n";

    private @Nullable BiFunction<DocumentSymbol, PsiFile, String> customLocationString;

    public DocumentSymbolLocationStringTest() {
        super("*.foo");
    }

    @Override
    protected void tearDown() throws Exception {
        customLocationString = null;
        super.tearDown();
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                var features = super.createClientFeatures();
                features.setDocumentSymbolFeature(new LSPDocumentSymbolFeature() {
                    @Override
                    public @Nullable String getLocationString(@NotNull DocumentSymbol documentSymbol,
                                                              @NotNull PsiFile psiFile) {
                        var override = customLocationString;
                        if (override != null) {
                            return override.apply(documentSymbol, psiFile);
                        }
                        return super.getLocationString(documentSymbol, psiFile);
                    }
                });
                return features;
            }
        };
    }

    public void testASymbolWithDetailShowsItsLocationStringInTheStructureView() {
        var field = symbol("gpa", SymbolKind.Field, 1, "Allocator");
        var fn = symbol("init", SymbolKind.Function, 2, "(gpa: Allocator) Self");
        var plain = symbol("Transport", SymbolKind.Struct, 0, null);

        open(field, fn, plain);

        assertEquals(List.of("gpa -> Allocator", "init -> (gpa: Allocator) Self", "Transport"), structureView());
    }

    public void testAChildSymbolShowsItsDetailUnderAParent() {
        var parent = symbol("Transport", SymbolKind.Struct, 0, null);
        var childWithDetail = symbol("deinit", SymbolKind.Method, 3, "(self: *Transport) void");
        var childWithoutDetail = symbol("init", SymbolKind.Function, 2, null);
        parent.setChildren(List.of(childWithDetail, childWithoutDetail));

        open(parent);

        assertEquals(List.of("Transport", "deinit -> (self: *Transport) void", "init"), structureView());
    }

    public void testACustomLocationStringFromDocumentSymbolFeatureIsShownInTheStructureView() {
        customLocationString = (sym, file) -> sym.getDetail() != null ? "custom: " + sym.getDetail() : null;
        var field = symbol("gpa", SymbolKind.Field, 1, "Allocator");

        open(field);

        assertEquals(List.of("gpa -> custom: Allocator"), structureView());
    }

    private void open(@NotNull DocumentSymbol... symbols) {
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setDocumentSymbols(symbols);
        awaitLanguageServers(myFixture.configureByText("main.foo", TEXT));
    }

    private @NotNull List<String> structureView() {
        IndexingTestUtil.waitUntilIndexesAreReady(myFixture.getProject());
        PlatformTestUtil.waitWithEventsDispatching("the IDE must stop indexing",
                () -> !ProjectIndexingManager.isIndexingAll(), INDEXING_TIMEOUT_SECONDS);
        var symbols = LSPFileSupport.getSupport(myFixture.getFile())
                .getDocumentSymbolSupport()
                .getDocumentSymbols(new DocumentSymbolParams(new TextDocumentIdentifier()));
        PlatformTestUtil.waitWithEventsDispatching("the language server must send the document symbols",
                symbols::isDone, SERVER_START_TIMEOUT_SECONDS);
        var nodes = new ArrayList<String>();
        myFixture.testStructureView(component -> {
            var tree = component.getTree();
            PlatformTestUtil.expandAll(tree);
            for (int row = 0; row < tree.getRowCount(); row++) {
                var node = TreeUtil.getAbstractTreeNode(tree.getPathForRow(row));
                if (node != null && node.getValue() instanceof LSPDocumentSymbolViewElement) {
                    node.update();
                    var presentation = node.getPresentation();
                    var location = presentation.getLocationString();
                    nodes.add(location != null
                            ? presentation.getPresentableText() + " -> " + location
                            : presentation.getPresentableText());
                }
            }
        });
        return nodes;
    }

    private static @NotNull DocumentSymbol symbol(@NotNull String name,
                                                  @NotNull SymbolKind kind,
                                                  int line,
                                                  @Nullable String detail) {
        var sym = new DocumentSymbol(name, kind, range(line, name), range(line, name));
        sym.setDetail(detail);
        return sym;
    }

    private static @NotNull Range range(int line, @NotNull String name) {
        return new Range(new Position(line, 0), new Position(line, name.length()));
    }
}
