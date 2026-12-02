/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider;

import com.intellij.psi.PsiElement;
import com.redhat.devtools.lsp4ij.fixtures.LSPSemanticTokensFileViewProviderFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Hover;
import org.eclipse.lsp4j.MarkupContent;
import org.eclipse.lsp4j.MarkupKind;

import java.util.Map;

/**
 * A token of the standard type keyword is neither an identifier nor a type for the semantic tokens file view provider,
 * as a token of the type modifier is, so Quick Documentation on it asks the language server (#2346).
 */
public class KeywordSemanticTokensFileViewProviderTest extends LSPSemanticTokensFileViewProviderFixtureTestCase {

    private static final String TEST_FILE_NAME = "test.ts";

    // language=typescript
    private static final String TEST_FILE_BODY = """
            function foo() {}
            """;

    // language=json
    private static final String MOCK_SEMANTIC_TOKENS_PROVIDER_JSON = """
            {
              "legend": {
                "tokenTypes": ["keyword", "function"],
                "tokenModifiers": []
              },
              "full": true
            }
            """;

    // "function" is a keyword and "foo" a function
    // language=json
    private static final String MOCK_SEMANTIC_TOKENS_JSON = """
            {
              "data": [0, 0, 8, 0, 0, 0, 9, 3, 1, 0]
            }
            """;

    public KeywordSemanticTokensFileViewProviderTest() {
        super("*.ts", "typescript");
    }

    public void testAKeywordIsNeitherAnIdentifierNorAType() {
        assertViewProviderEnabled(
                TEST_FILE_NAME,
                TEST_FILE_BODY,
                MOCK_SEMANTIC_TOKENS_PROVIDER_JSON,
                MOCK_SEMANTIC_TOKENS_JSON,
                Map.ofEntries(
                        Map.entry(fileBody -> fileBody.indexOf("function"), isKeyword),
                        Map.entry(fileBody -> fileBody.indexOf("foo"), isNonTypeReference)
                )
        );
    }

    public void testQuickDocumentationOfAKeywordAsksTheLanguageServer() {
        var file = initialize(TEST_FILE_NAME, TEST_FILE_BODY, MOCK_SEMANTIC_TOKENS_PROVIDER_JSON, MOCK_SEMANTIC_TOKENS_JSON, true);
        MockLanguageServer.INSTANCE.setHover(new Hover(new MarkupContent(MarkupKind.PLAINTEXT, "Declares a function.")));
        PsiElement keyword = file.findElementAt(TEST_FILE_BODY.indexOf("function"));
        assertInstanceOf(keyword, LSPSemanticTokenPsiElement.class);

        String documentation = new LSPSemanticTokenDocumentationProvider().getQuickNavigateInfo(keyword, keyword);

        assertNotNull(documentation);
        assertTrue(documentation, documentation.contains("Declares a function."));
    }
}
