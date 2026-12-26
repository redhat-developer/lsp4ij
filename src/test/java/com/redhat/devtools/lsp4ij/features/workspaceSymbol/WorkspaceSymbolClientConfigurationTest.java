/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.workspaceSymbol;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LSPWorkspaceSupport;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * The client configuration of a user-defined language server turns its workspace symbols off with
 * {@code workspaceSymbol.enabled}, as when a plugin already lists the symbols of the language: Go to Symbol and Go to
 * Class then don't ask the language server (#2203).
 */
public class WorkspaceSymbolClientConfigurationTest extends LSPCodeInsightFixtureTestCase {

    private MockLanguageServerDefinition definition;

    public WorkspaceSymbolClientConfigurationTest() {
        super("*.foo");
        setClientConfigurable(true);
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        definition = super.createServerDefinition(clientConfigurable);
        return definition;
    }

    public void testTheWorkspaceSymbolsAreListedByDefault() throws Exception {
        configure("{}");

        assertEquals(List.of("put"), search(new LSPWorkspaceSymbolParams("put")));
        assertEquals("Go to Class needs supportsGotoClass", List.of(),
                search(new LSPWorkspaceSymbolForClassesParams("Map")));
        assertEquals(List.of("put"), queries());
    }

    public void testSupportsGotoClassListsTheWorkspaceSymbolsInGoToClassToo() throws Exception {
        configure("{\"workspaceSymbol\": {\"supportsGotoClass\": true}}");

        assertEquals(List.of("put"), search(new LSPWorkspaceSymbolParams("put")));
        assertEquals(List.of("Map"), search(new LSPWorkspaceSymbolForClassesParams("Map")));
        assertEquals(List.of("put", "Map"), queries());
    }

    public void testTheLanguageServerIsNotAskedWhenItsWorkspaceSymbolsAreTurnedOff() throws Exception {
        configure("{\"workspaceSymbol\": {\"enabled\": false, \"supportsGotoClass\": true}}");

        assertEquals(List.of(), search(new LSPWorkspaceSymbolParams("put")));
        assertEquals(List.of(), search(new LSPWorkspaceSymbolForClassesParams("Map")));
        assertEquals(List.of(), queries());
    }

    /**
     * Starts the language server with the given client configuration, as the {@code Client} tab of a user-defined
     * language server has it.
     */
    private void configure(@NotNull String clientConfiguration) throws Exception {
        var configured = JSONUtils.getLsp4jGson().fromJson(clientConfiguration, ClientConfigurationSettings.class);
        Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).workspaceSymbol =
                configured.workspaceSymbol;
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setWorkspaceSymbolProvider(true);
            return capabilities;
        });
        awaitLanguageServers(myFixture.configureByText("main.foo", "class Map { put }\n"));
    }

    /**
     * Returns the names of the symbols which a search lists: the language server answers with one of the query's name.
     */
    private @NotNull List<String> search(@NotNull LSPWorkspaceSymbolParams params) throws Exception {
        var location = new Location("file:///main.foo", new Range(new Position(0, 0), new Position(0, 1)));
        MockLanguageServer.INSTANCE.getWorkspaceService().setWorkspaceSymbols(Either.forLeft(List.of(
                new SymbolInformation(params.getQuery(), SymbolKind.Class, location))));
        var support = LSPWorkspaceSupport.getSupport(myFixture.getProject()).getWorkspaceSymbolSupport();
        // As Go to Symbol and Go to Class do before a search, which would get the answer of the previous one otherwise
        support.cancel();
        var items = support.getWorkspaceSymbol(params);
        PlatformTestUtil.waitWithEventsDispatching("The search must end", items::isDone, 10);
        var symbols = items.get(1, TimeUnit.SECONDS);
        return symbols == null ? List.of() : symbols.stream().map(WorkspaceSymbolData::getName).toList();
    }

    private static @NotNull List<String> queries() {
        return MockLanguageServer.INSTANCE.getWorkspaceService().getWorkspaceSymbolQueries();
    }
}
