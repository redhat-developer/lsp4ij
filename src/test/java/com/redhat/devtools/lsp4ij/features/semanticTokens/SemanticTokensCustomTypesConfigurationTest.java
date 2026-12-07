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

import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.util.ThreeState;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProvider;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;

/**
 * The client configuration of a user-defined language server declares its custom semantic token types and modifiers
 * (#871), as VS Code's contributes.semanticTokenTypes does: a custom type gets the colors and the behavior of its super
 * type, unless it says otherwise.
 */
public class SemanticTokensCustomTypesConfigurationTest extends LSPCodeInsightFixtureTestCase {

    private static final String CLIENT_CONFIGURATION = """
            {
              "semanticTokens": {
                "customTokenTypes": [
                  {"id": "keywordCall", "description": "A call of a keyword", "superType": "function"},
                  {"id": "keywordName", "superType": "function", "declaration": true},
                  {"id": "record", "superType": "struct"},
                  {"id": "controlFlow", "keyword": true, "textAttributesKey": "DEFAULT_KEYWORD"},
                  {"id": ""}
                ],
                "customTokenModifiers": [
                  {"id": "constant", "superModifier": "readonly"}
                ]
              }
            }
            """;

    // The custom types, an undeclared one, a standard one, and a custom modifier
    private static final SemanticTokensLegend LEGEND = new SemanticTokensLegend(
            List.of("keywordCall", "keywordName", "record", "controlFlow", "undeclared", "variable"),
            List.of("constant"));

    private static final String TEXT = "call name rec if what var\n";

    private MockLanguageServerDefinition definition;

    public SemanticTokensCustomTypesConfigurationTest() {
        super("*.robotx");
        setClientConfigurable(true);
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        definition = super.createServerDefinition(clientConfigurable);
        return definition;
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var configured = JSONUtils.getLsp4jGson().fromJson(CLIENT_CONFIGURATION, ClientConfigurationSettings.class);
        Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).semanticTokens = configured.semanticTokens;
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(LEGEND, true));
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.setSemanticTokens(new SemanticTokens(List.of(
                0, 0, 4, 0, 0,   // call: keywordCall
                0, 5, 4, 1, 0,   // name: keywordName
                0, 5, 3, 2, 0,   // rec: record
                0, 4, 2, 3, 0,   // if: controlFlow
                0, 3, 4, 4, 0,   // what: undeclared
                0, 5, 3, 5, 1))); // var: variable, constant
    }

    public void testACustomTypeHasTheColorsOfItsSuperTypeOrOfItsTextAttributesKey() {
        myFixture.configureByText("test.robotx", TEXT);

        assertEquals(List.of(
                "0-4:LSP_FUNCTION",
                "10-13:LSP_STRUCT",
                "14-16:DEFAULT_KEYWORD",
                "22-25:LSP_READONLY_VARIABLE",
                "5-9:LSP_FUNCTION_DECLARATION"), semanticHighlights());
    }

    public void testACustomTypeHasTheColorsThatTheColorsProviderGivesItBeforeThoseOfItsSuperType() {
        // A plugin's colors provider which colors the keywords of its language server, as RobotCode's does
        var keywordCall = TextAttributesKey.createTextAttributesKey("TEST_KEYWORD_CALL");
        var keywordName = TextAttributesKey.createTextAttributesKey("TEST_KEYWORD_NAME");
        definition.setSemanticTokensColorsProvider((tokenType, tokenModifiers, file) -> switch (tokenType) {
            case "keywordCall" -> keywordCall;
            case "keywordName" -> keywordName;
            default -> LanguageServerDefinition.DEFAULT_SEMANTIC_TOKENS_COLORS_PROVIDER
                    .getTextAttributesKey(tokenType, tokenModifiers, file);
        });
        myFixture.configureByText("test.robotx", TEXT);

        // The other custom types, which the colors provider doesn't color, have the colors of their super type
        assertEquals(List.of(
                "0-4:TEST_KEYWORD_CALL",
                "10-13:LSP_STRUCT",
                "14-16:DEFAULT_KEYWORD",
                "22-25:LSP_READONLY_VARIABLE",
                "5-9:TEST_KEYWORD_NAME"), semanticHighlights());
    }

    public void testACustomTypeBehavesAsItsSuperTypeUnlessItSaysOtherwise() {
        var file = myFixture.configureByText("test.robotx", TEXT);
        semanticHighlights();
        var viewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);
        assertNotNull(viewProvider);

        // As a function, keywordCall is an identifier, which Ctrl+hover underlines
        assertEquals(ThreeState.YES, viewProvider.isIdentifier(1));
        assertTrue(viewProvider.isReference(1));
        // keywordName is always a declaration
        assertTrue(viewProvider.isDeclaration(6));
        // As a struct, record names a type
        assertEquals(ThreeState.YES, viewProvider.isType(11));
        // controlFlow is a keyword
        assertTrue(viewProvider.isKeyword(15));
        assertEquals(ThreeState.NO, viewProvider.isIdentifier(15));
        // A type that the language server doesn't declare is unknown
        assertEquals(ThreeState.UNSURE, viewProvider.isIdentifier(18));
    }

    /**
     * Highlights the file, and returns its semantic highlights, as "start-end:key", sorted.
     */
    private List<String> semanticHighlights() {
        return myFixture.doHighlighting()
                .stream()
                .filter(info -> info.forcedTextAttributesKey != null)
                .map(info -> info.getStartOffset() + "-" + info.getEndOffset() + ":"
                        + info.forcedTextAttributesKey.getExternalName())
                .sorted()
                .toList();
    }
}
