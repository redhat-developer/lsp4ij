/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.workspaceSymbol;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPWorkspaceSupport;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.eclipse.lsp4j.WorkspaceSymbolLocation;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The {@code containerName} of a workspace symbol, which the specification gives "for user interface purposes (e.g.
 * to render a qualifier in the user interface if necessary)": Go to Symbol and Go to Class show it before the path of
 * the symbol's file (#2842).
 */
public class WorkspaceSymbolContainerTest extends LSPCodeInsightFixtureTestCase {

    private static final String URI = "file:///main.foo";

    public WorkspaceSymbolContainerTest() {
        super("*.foo");
    }

    public void testTheLocationOfASymbolInformationShowsItsContainerBeforeItsPath() throws Exception {
        var items = search(Either.forLeft(List.of(
                symbolInformation("put", "HashMap"),
                symbolInformation("put", "ListMap"),
                symbolInformation("put", null))));

        String path = items.get(2).getLocationString();
        assertNotNull("the path of the file of the symbols", path);
        assertEquals(List.of("put HashMap " + path, "put ListMap " + path, "put " + path), presentations(items));
        assertEquals("HashMap", items.get(0).getContainerName());
        assertNull(items.get(2).getContainerName());
    }

    public void testTheLocationOfAWorkspaceSymbolShowsItsContainerWithOrWithoutARange() throws Exception {
        var withRange = workspaceSymbol("put", "HashMap", Either.forLeft(location()));
        // Resolved when it is opened, see WorkspaceSymbolResolveTest
        var withoutRange = workspaceSymbol("put", "ListMap", Either.forRight(new WorkspaceSymbolLocation(URI)));
        var plain = workspaceSymbol("put", null, Either.forLeft(location()));
        // An empty container is none
        var empty = workspaceSymbol("put", "", Either.forLeft(location()));

        var items = search(Either.forRight(List.of(withRange, withoutRange, plain, empty)));

        String path = items.get(2).getLocationString();
        assertEquals(List.of("put HashMap " + path, "put ListMap " + path, "put " + path, "put " + path),
                presentations(items));
    }

    /**
     * Returns the items of a 'workspace/symbol' request which the language server answers with the given symbols.
     */
    private @NotNull List<WorkspaceSymbolData> search(@NotNull Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>> answer) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setWorkspaceSymbolProvider(true);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.getWorkspaceService().setWorkspaceSymbols(answer);
        awaitLanguageServers(myFixture.configureByText("main.foo", "class HashMap { put }\n"));

        var items = LSPWorkspaceSupport.getSupport(myFixture.getProject()).getWorkspaceSymbolSupport()
                .getWorkspaceSymbol(new LSPWorkspaceSymbolParams("put"));
        PlatformTestUtil.waitWithEventsDispatching("The language server must answer", items::isDone, 10);
        return items.get(1, TimeUnit.SECONDS);
    }

    /**
     * Returns the presentable text and the location string of each item, as Go to Symbol shows them.
     */
    private static @NotNull List<String> presentations(@NotNull List<WorkspaceSymbolData> items) {
        return items.stream().map(item -> item.getPresentableText() + " " + item.getLocationString()).toList();
    }

    private static @NotNull SymbolInformation symbolInformation(@NotNull String name, @Nullable String containerName) {
        var symbol = new SymbolInformation(name, SymbolKind.Method, location());
        symbol.setContainerName(containerName);
        return symbol;
    }

    private static @NotNull WorkspaceSymbol workspaceSymbol(@NotNull String name,
                                                            @Nullable String containerName,
                                                            @NotNull Either<Location, WorkspaceSymbolLocation> location) {
        var symbol = new WorkspaceSymbol(name, SymbolKind.Method, location);
        symbol.setContainerName(containerName);
        return symbol;
    }

    private static @NotNull Location location() {
        return new Location(URI, new Range(new Position(0, 16), new Position(0, 19)));
    }
}
