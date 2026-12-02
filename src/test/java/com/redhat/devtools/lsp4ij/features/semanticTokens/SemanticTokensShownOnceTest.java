/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.lang.Language;
import com.intellij.lang.LanguageParserDefinitions;
import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.lang.injection.MultiHostInjector;
import com.intellij.lang.injection.MultiHostRegistrar;
import com.intellij.lang.xml.XMLLanguage;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.FileViewProviderFactory;
import com.intellij.psi.LanguageFileViewProviders;
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiManager;
import com.intellij.psi.xml.XmlAttributeValue;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensWithRegistrationOptions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The semantic tokens of a file are those of its whole document, which its highlighting shows once (#2348): neither an
 * injected fragment nor another root of a file with several roots, as a template language's file has, shows them
 * again.
 */
public class SemanticTokensShownOnceTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "<foo bar=\"xyz\"/>\n";
    // "foo" and "bar" are functions, and "xyz" a variable
    private static final SemanticTokens TOKENS = new SemanticTokens(List.of(
            0, 1, 3, 0, 0,
            0, 4, 3, 0, 0,
            0, 5, 3, 1, 0));
    private static final List<String> HIGHLIGHTS = List.of("1-4:LSP_FUNCTION", "10-13:LSP_VARIABLE", "5-8:LSP_FUNCTION");

    public SemanticTokensShownOnceTest() {
        super("*.xml");
    }

    public void testAnInjectedFragmentDoesNotShowTheSemanticTokensOfItsFile() {
        // Plain text in the value of the attribute "bar"
        InjectedLanguageManager.getInstance(myFixture.getProject()).registerMultiHostInjector(new MultiHostInjector() {
            @Override
            public void getLanguagesToInject(@NotNull MultiHostRegistrar registrar, @NotNull PsiElement context) {
                if (context instanceof XmlAttributeValue value && "xyz".equals(value.getValue())) {
                    registrar.startInjecting(PlainTextLanguage.INSTANCE)
                            .addPlace(null, null, (PsiLanguageInjectionHost) value,
                                    TextRange.create(1, value.getTextLength() - 1))
                            .doneInjecting();
                }
            }

            @Override
            public @NotNull List<? extends Class<? extends PsiElement>> elementsToInjectIn() {
                return List.of(XmlAttributeValue.class);
            }
        }, getTestRootDisposable());
        startServer();
        var file = myFixture.configureByText("test.xml", TEXT);
        var injectedElement = InjectedLanguageManager.getInstance(myFixture.getProject())
                .findInjectedElementAt(file, TEXT.indexOf("xyz"));
        assertNotNull("the test injects a fragment", injectedElement);

        assertEquals(HIGHLIGHTS, semanticHighlights());
        assertFalse("the semantic tokens don't highlight the injected fragment",
                new LSPSemanticTokensHighlightVisitor().suitableForFile(injectedElement.getContainingFile()));
    }

    public void testTheOtherRootsOfAFileWithSeveralDoNotShowItsSemanticTokensAgain() {
        // XML files with a second root, of plain text, as a template language's file has the root of its template data
        LanguageFileViewProviders.INSTANCE.addExplicitExtension(XMLLanguage.INSTANCE,
                (FileViewProviderFactory) (file, language, manager, eventSystemEnabled) ->
                        new XmlAndTextFileViewProvider(manager, file, eventSystemEnabled),
                getTestRootDisposable());
        startServer();
        var file = myFixture.configureByText("test.xml", TEXT);
        assertEquals("the file has two roots", 2, file.getViewProvider().getAllFiles().size());

        assertEquals(HIGHLIGHTS, semanticHighlights());
        assertEquals("the file asks for its semantic tokens once", 1,
                MockLanguageServer.INSTANCE.getTextDocumentService().getSemanticTokensRequests().size());
    }

    private static void startServer() {
        var legend = new SemanticTokensLegend(List.of("function", "variable"), List.of());
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setSemanticTokensProvider(new SemanticTokensWithRegistrationOptions(legend, true));
        MockLanguageServer.reset(() -> serverCapabilities);
        MockLanguageServer.INSTANCE.setSemanticTokens(TOKENS);
    }

    /**
     * Highlights the file, and returns its semantic highlights, as "start-end:key", in the order of their offsets and
     * keys, the duplicates included.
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

    /**
     * The view provider of an XML file with a second root, of plain text.
     */
    private static final class XmlAndTextFileViewProvider extends MultiplePsiFilesPerDocumentFileViewProvider {

        XmlAndTextFileViewProvider(@NotNull PsiManager manager, @NotNull VirtualFile file, boolean eventSystemEnabled) {
            super(manager, file, eventSystemEnabled);
        }

        @Override
        public @NotNull Language getBaseLanguage() {
            return XMLLanguage.INSTANCE;
        }

        @Override
        public @NotNull Set<Language> getLanguages() {
            return new LinkedHashSet<>(List.of(XMLLanguage.INSTANCE, PlainTextLanguage.INSTANCE));
        }

        @Override
        protected @Nullable PsiFile createFile(@NotNull Language lang) {
            var parserDefinition = LanguageParserDefinitions.INSTANCE.forLanguage(lang);
            return parserDefinition != null ? parserDefinition.createFile(this) : null;
        }

        @Override
        protected @NotNull MultiplePsiFilesPerDocumentFileViewProvider cloneInner(@NotNull VirtualFile fileCopy) {
            return new XmlAndTextFileViewProvider(getManager(), fileCopy, false);
        }
    }
}
