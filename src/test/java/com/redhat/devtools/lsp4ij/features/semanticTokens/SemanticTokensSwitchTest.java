/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.definition.ClientConfigurableLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerChangedEvent;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener.LanguageServerDefinitionEvent;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The client configuration of a user-defined language server turns its semantic tokens off with
 * {@code semanticTokens.enabled}.
 */
public class SemanticTokensSwitchTest extends LSPCodeInsightFixtureTestCase {

    public SemanticTokensSwitchTest() {
        super("*.luax");
        setClientConfigurable(true);
    }

    public void testTheClientConfigurationTurnsTheSemanticTokensOff() {
        var legend = new SemanticTokensLegend(List.of("function", "keyword"), List.of());
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(legend, true));
        MockLanguageServer.reset(() -> serverCapabilities);
        // "foo" is a function and "bar" a keyword
        MockLanguageServer.INSTANCE.setSemanticTokens(new SemanticTokens(List.of(0, 0, 3, 0, 0, 0, 4, 3, 1, 0)));
        var file = myFixture.configureByText("test.luax", "foo bar\n");
        assertEquals("On by default", List.of("0-3:LSP_FUNCTION", "4-7:LSP_KEYWORD"), semanticHighlights());

        var languageServer = awaitLanguageServers(file).get(0);
        var clientConfiguration = ((ClientConfigurableLanguageServerDefinition) languageServer.getServerDefinition())
                .getLanguageServerClientConfiguration();
        assertNotNull(clientConfiguration);
        clientConfiguration.semanticTokens.enabled = false;
        // The refresh of the semantic tokens ends with a restart of the highlighting of the file, which the test waits
        // for, rather than highlight the file again and again meanwhile
        var support = LSPFileSupport.getSupport(file);
        support.setRestartDebounce(Duration.ofMillis(10));
        var restarts = new AtomicInteger();
        support.setRestartTakenHook(restarts::incrementAndGet);
        try {
            // As the settings page does when the client configuration changes
            LanguageServersRegistry.getInstance().handleChangeEvent(new LanguageServerChangedEvent(
                    LanguageServerDefinitionEvent.UpdatedBy.USER, myFixture.getProject(), languageServer.getServerDefinition(),
                    false, false, false, false, false, false, true, false, false));

            // The open file asks again, without an edit, and shows only the colors of its own highlighting
            int[] seen = {0};
            PlatformTestUtil.waitWithEventsDispatching("the semantic colors must go once the client configuration turns them off",
                    () -> {
                        int now = restarts.get();
                        if (now == seen[0]) {
                            return false;
                        }
                        seen[0] = now;
                        return semanticHighlights().isEmpty();
                    }, IN_MEMORY_TIMEOUT_SECONDS);
        } finally {
            support.setRestartTakenHook(null);
        }
        assertEquals("No request is sent once they are off", 1,
                MockLanguageServer.INSTANCE.getTextDocumentService().getSemanticTokensRequests().size());
    }

    /**
     * Highlights the file, and returns its semantic highlights, as "start-end:key", in the order of their offsets.
     */
    private List<String> semanticHighlights() {
        return myFixture.doHighlighting()
                .stream()
                .filter(info -> info.forcedTextAttributesKey != null
                        && info.forcedTextAttributesKey.getExternalName().startsWith("LSP_"))
                .map(info -> info.getStartOffset() + "-" + info.getEndOffset() + ":"
                        + info.forcedTextAttributesKey.getExternalName())
                .sorted()
                .toList();
    }
}
