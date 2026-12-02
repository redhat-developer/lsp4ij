/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens.inspector;

import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * The Semantic Tokens Inspector gets, with the tokens of a file, the answer of the language server that they come
 * from: its name, its legend and the data of the answer (#2349).
 */
public class SemanticTokensInspectorAnswerTest extends LSPCodeInsightFixtureTestCase {

    public SemanticTokensInspectorAnswerTest() {
        super("*.luax");
    }

    public void testTheInspectorGetsTheLanguageServerItsLegendAndTheDataOfTheAnswer() {
        var legend = new SemanticTokensLegend(List.of("function", "variable"), List.of("readonly", "deprecated"));
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(legend, true));
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.setSemanticTokens(new SemanticTokens(List.of(0, 0, 3, 0, 2, 0, 4, 3, 1, 0)));
        var received = new CopyOnWriteArrayList<SemanticTokensInspectorData>();
        SemanticTokensInspectorListener listener = received::add;
        var manager = SemanticTokensInspectorManager.getInstance(myFixture.getProject());
        manager.addSemanticTokensInspectorListener(listener);
        try {
            var file = myFixture.configureByText("test.luax", "foo bar\n");
            myFixture.doHighlighting();

            assertFalse("the inspector gets the tokens of the highlighting", received.isEmpty());
            var data = received.get(received.size() - 1);
            assertEquals(awaitLanguageServers(file).get(0).getServerDefinition().getDisplayName(), data.languageServer());
            assertNotNull(data.legend());
            assertEquals(legend.getTokenTypes(), data.legend().getTokenTypes());
            assertEquals(legend.getTokenModifiers(), data.legend().getTokenModifiers());
            assertEquals(List.of(0, 0, 3, 0, 2, 0, 4, 3, 1, 0), data.data());
            assertEquals(2, data.highlightInfos().size());
        } finally {
            manager.removeSemanticTokensInspectorListener(listener);
        }
    }
}
