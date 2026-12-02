/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.lang.xml.XMLLanguage;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * LSP4IJ tells a language server in {@code initialize} that its semantic tokens color the files on top of their own
 * syntax highlighting ({@code augmentsSyntaxTokens}) when each file association of the language server is to a language
 * with its own syntax highlighting, and leaves it unset otherwise, unless the client configuration says (#1101).
 */
public class AugmentsSyntaxTokensTest extends LSPCodeInsightFixtureTestCase {

    private MockLanguageServerDefinition definition;

    public AugmentsSyntaxTokensTest() {
        super("*.foo");
        setClientConfigurable(true);
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        definition = super.createServerDefinition(clientConfigurable);
        return definition;
    }

    public void testALanguageWithItsOwnSyntaxHighlightingHasSyntaxTokens() {
        assertTrue(LSPSemanticTokensFeature.hasSyntaxHighlighting(XMLLanguage.INSTANCE));
        assertFalse(LSPSemanticTokensFeature.hasSyntaxHighlighting(PlainTextLanguage.INSTANCE));
    }

    public void testTheSemanticTokensOfALanguageWithItsOwnSyntaxHighlightingAugmentIt() throws Exception {
        var xml = register("xml-server", ServerMappingSettings.createLanguageMappingSettings(XMLLanguage.INSTANCE.getID(), null));
        try {
            assertEquals(Boolean.TRUE, augmentsSyntaxTokens(xml.getServer(), myFixture.configureByText("main.xml", "<a/>")));
        } finally {
            unregister(xml);
        }
    }

    public void testTheCapabilityIsUnsetForPlainTextFiles() throws Exception {
        var text = register("text-server", ServerMappingSettings.createLanguageMappingSettings(PlainTextLanguage.INSTANCE.getID(), null));
        try {
            assertNull(augmentsSyntaxTokens(text.getServer(), myFixture.configureByText("notes.txt", "notes")));
        } finally {
            unregister(text);
        }
    }

    public void testTheCapabilityIsUnsetForAFileNamePattern() throws Exception {
        assertNull(augmentsSyntaxTokens(MockLanguageServer.INSTANCE, myFixture.configureByText("main.foo", "foo")));
    }

    public void testTheClientConfigurationSetsTheCapability() throws Exception {
        Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).semanticTokens.augmentsSyntaxTokens = false;

        assertEquals(Boolean.FALSE, augmentsSyntaxTokens(MockLanguageServer.INSTANCE, myFixture.configureByText("main.foo", "foo")));
    }

    /**
     * Starts the language servers of the given file, and returns the {@code augmentsSyntaxTokens} which the given one
     * received in {@code initialize}.
     */
    private static @Nullable Boolean augmentsSyntaxTokens(@NotNull MockLanguageServer server,
                                                          @NotNull PsiFile file) throws Exception {
        LanguageServiceAccessor.getInstance(file.getProject())
                .getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        return server.getInitializeParams().getCapabilities().getTextDocument().getSemanticTokens().getAugmentsSyntaxTokens();
    }

    /**
     * Registers a language server of its own, with the given file association.
     */
    private @NotNull MockLanguageServerDefinition register(@NotNull String serverId, @NotNull ServerMappingSettings mapping) {
        var server = new MockLanguageServerDefinition(serverId, false);
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), server, List.of(mapping));
        return server;
    }

    private void unregister(@NotNull MockLanguageServerDefinition server) {
        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), server);
    }
}
