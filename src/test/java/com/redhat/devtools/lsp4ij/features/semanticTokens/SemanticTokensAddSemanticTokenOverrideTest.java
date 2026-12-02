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

import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.LightVirtualFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensSingleRootFileViewProvider;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.SemanticTokenTypes;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A plugin's file view provider which overrides {@code addSemanticToken}, as RobotCode's does to keep the types of the
 * tokens for its own features, is given the semantic tokens of each highlighting pass with it, as before #2347
 * (#2446).
 */
public class SemanticTokensAddSemanticTokenOverrideTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "aaa bbb\n";

    public SemanticTokensAddSemanticTokenOverrideTest() {
        super("*.luax");
    }

    public void testAFileViewProviderWhichOverridesAddSemanticTokenIsGivenTheTokensOfEachPass() {
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(
                new SemanticTokensLegend(List.of(SemanticTokenTypes.Function, SemanticTokenTypes.Variable), List.of()), true));
        MockLanguageServer.reset(() -> serverCapabilities);
        // "aaa" a function, "bbb" a variable
        MockLanguageServer.INSTANCE.setSemanticTokens(new SemanticTokens(List.of(0, 0, 3, 0, 0, 0, 4, 3, 1, 0)));
        var file = myFixture.configureByText("test.luax", TEXT);
        myFixture.doHighlighting();
        var shown = LSPFileSupport.getSupport(file).getSemanticTokensSupport().getShownTokens();
        assertNotNull(shown);
        var provider = new RecordingFileViewProvider("plugin.luax");
        var pluginFile = provider.getPsi();
        assertNotNull(pluginFile);

        shown.data().highlight(pluginFile, provider.getDocument(), (start, end, colorKey) -> {
        });

        assertEquals(List.of("function 0-3", "variable 4-7"), provider.added);
        assertEquals("the tokens that the override adds with super.addSemanticToken are kept",
                new TextRange(4, 7), provider.getSemanticTokenTextRange(5));

        // A second pass which shows the same answer gives the tokens again
        shown.data().highlight(pluginFile, provider.getDocument(), (start, end, colorKey) -> {
        });

        assertEquals(List.of("function 0-3", "variable 4-7", "function 0-3", "variable 4-7"), provider.added);
    }

    public void testATokenThatTheOverrideAddsHasTheTypesThatTheLanguageServerDeclares() {
        MockLanguageServer.reset();
        myFixture.configureByText("test.luax", TEXT);
        // The file view provider of a file of the language server's
        myFixture.doHighlighting();
        var provider = new RecordingFileViewProvider("plugin.luax");
        assertNotNull(provider.getPsi());
        // RobotCode's keywordName, the declaration of a keyword
        var tokenTypes = new SemanticTokenTypeResolver(List.of(
                new LSPSemanticTokenType("keywordName", SemanticTokenTypes.Function).withDeclaration(true)), List.of());

        var adder = provider.semanticTokenAdder(new Object(), tokenTypes);
        assertNotNull(adder);
        adder.add(new TextRange(0, 3), "keywordName", List.of());
        adder.addedAll();

        assertEquals(List.of("keywordName 0-3"), provider.added);
        assertEquals(new TextRange(0, 3), provider.getSemanticTokenTextRange(1));
        assertTrue("a declared declaration type is a declaration", provider.isDeclaration(1));
    }

    /**
     * A plugin's file view provider of {@link #TEXT}, which records the semantic tokens that it is given, and adds them.
     */
    private final class RecordingFileViewProvider extends LSPSemanticTokensSingleRootFileViewProvider {

        private final List<String> added = new CopyOnWriteArrayList<>();

        RecordingFileViewProvider(@NotNull String name) {
            super(PsiManager.getInstance(myFixture.getProject()), new LightVirtualFile(name, PlainTextFileType.INSTANCE, TEXT),
                    true, PlainTextLanguage.INSTANCE);
        }

        @Nullable PsiFile getPsi() {
            return getPsi(getBaseLanguage());
        }

        @Override
        public void addSemanticToken(@NotNull TextRange textRange,
                                     @Nullable String tokenType,
                                     @Nullable List<String> tokenModifiers) {
            added.add(tokenType + " " + textRange.getStartOffset() + "-" + textRange.getEndOffset());
            super.addSemanticToken(textRange, tokenType, tokenModifiers);
        }
    }
}
