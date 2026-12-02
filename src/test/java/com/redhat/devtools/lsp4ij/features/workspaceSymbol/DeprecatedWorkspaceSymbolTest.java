/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.workspaceSymbol;

import com.intellij.navigation.ColoredItemPresentation;
import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPWorkspaceSupport;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.SymbolTag;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.WorkspaceSymbolLocation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A workspace symbol which is deprecated, by the tag {@link SymbolTag#Deprecated} or by the boolean
 * {@code deprecated} of a {@link SymbolInformation}, is struck out in Go to Symbol: its presentation has the
 * attributes of a deprecated symbol, which the list of Search Everywhere applies (#2238).
 */
public class DeprecatedWorkspaceSymbolTest extends LSPCodeInsightFixtureTestCase {

    private static final String URI = "file:///main.foo";

    public DeprecatedWorkspaceSymbolTest() {
        super("*.foo");
    }

    public void testASymbolInformationDeprecatedByItsTagOrByTheBooleanIsStruckOut() throws Exception {
        var byTag = symbolInformation("Old");
        byTag.setTags(List.of(SymbolTag.Deprecated));
        var byBoolean = symbolInformation("Older");
        // The boolean of a server which doesn't use the tags, deprecated since LSP 3.16
        byBoolean.setDeprecated(true);

        assertEquals(List.of("Old struck out", "Older struck out", "New"),
                search(Either.forLeft(List.of(byTag, byBoolean, symbolInformation("New")))));
    }

    public void testAWorkspaceSymbolDeprecatedByItsTagIsStruckOutWithOrWithoutARange() throws Exception {
        var withRange = new WorkspaceSymbol("Old", SymbolKind.Class, Either.forLeft(location()));
        withRange.setTags(List.of(SymbolTag.Deprecated));
        // Resolved when it is opened, see WorkspaceSymbolResolveTest
        var withoutRange = new WorkspaceSymbol("Older", SymbolKind.Class, Either.forRight(new WorkspaceSymbolLocation(URI)));
        withoutRange.setTags(List.of(SymbolTag.Deprecated));
        var plain = new WorkspaceSymbol("New", SymbolKind.Class, Either.forLeft(location()));

        assertEquals(List.of("Old struck out", "Older struck out", "New"),
                search(Either.forRight(List.of(withRange, withoutRange, plain))));
    }

    /**
     * Returns the items of a 'workspace/symbol' request which the language server answers with the given symbols, in
     * order, each followed by "struck out" if its presentation has the attributes of a deprecated symbol.
     */
    private @NotNull List<String> search(@NotNull Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>> answer) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setWorkspaceSymbolProvider(true);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getWorkspaceService().setWorkspaceSymbols(answer);
        awaitLanguageServers(myFixture.configureByText("main.foo", "class Old\n"));

        var items = LSPWorkspaceSupport.getSupport(myFixture.getProject()).getWorkspaceSymbolSupport()
                .getWorkspaceSymbol(new LSPWorkspaceSymbolParams("Old"));
        PlatformTestUtil.waitWithEventsDispatching("The language server must answer", items::isDone, 10);
        return items.get(1, TimeUnit.SECONDS).stream()
                .map(item -> item.getPresentation() instanceof ColoredItemPresentation presentation
                        && CodeInsightColors.DEPRECATED_ATTRIBUTES.equals(presentation.getTextAttributesKey())
                        ? item.getPresentableText() + " struck out"
                        : item.getPresentableText())
                .toList();
    }

    private static @NotNull SymbolInformation symbolInformation(@NotNull String name) {
        return new SymbolInformation(name, SymbolKind.Class, location());
    }

    private static @NotNull Location location() {
        return new Location(URI, new Range(new Position(0, 6), new Position(0, 9)));
    }
}
