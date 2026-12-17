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
package com.redhat.devtools.lsp4ij.features.navigation;

import com.intellij.codeInsight.TargetElementEvaluator;
import com.intellij.codeInsight.navigation.CtrlMouseData;
import com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2;
import com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2.GTDUOutcome;
import com.intellij.extapi.psi.ASTWrapperPsiElement;
import com.intellij.extapi.psi.PsiFileBase;
import com.intellij.lang.ASTNode;
import com.intellij.lang.Language;
import com.intellij.lang.LanguageExtensionPoint;
import com.intellij.lang.LanguageParserDefinitions;
import com.intellij.lang.ParserDefinition;
import com.intellij.lang.PsiBuilder;
import com.intellij.lang.PsiParser;
import com.intellij.lexer.Lexer;
import com.intellij.lexer.LexerBase;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.extensions.DefaultPluginDescriptor;
import com.intellij.openapi.extensions.ExtensionPointName;
import com.intellij.openapi.extensions.PluginId;
import com.intellij.openapi.fileTypes.ExtensionFileNameMatcher;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.fileTypes.impl.FileTypeManagerImpl;
import com.intellij.openapi.project.Project;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.TokenType;
import com.intellij.psi.tree.IElementType;
import com.intellij.psi.tree.IFileElementType;
import com.intellij.psi.tree.TokenSet;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.features.highlight.LSPTargetElementEvaluator;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * IntelliJ's own Navigate | Type Declaration and Navigate | Implementation(s) ask the language server with
 * textDocument/typeDefinition and textDocument/implementation about the word at the caret, and go to its answer, in a
 * plain text file and in a file of a language with its own PSI. IntelliJ looks up the evaluator which gives that word,
 * {@link LSPTargetElementEvaluator}, by the language of the PSI element at the caret only, so that a language with its
 * own PSI declares it for itself, as the documentation says (#2537): without it, the caret stays. Go to Declaration,
 * and Ctrl/Cmd+hover, which shows its target, go to the definition which the language server gives, and find nothing at
 * a word which the language server has no definition for, rather than the word itself (#2722).
 */
public class NativeGoToTypeDeclarationAndImplementationTest extends LSPCodeInsightFixtureTestCase {

    private static final String EXTENSION = "lsp4ijgoto";

    private static final String TEXT = """
            class Foo
            var foo: Foo
            foo
            """;
    // The class Foo, which is the type of the variable foo, and the implementation of the test
    private static final Range FOO = new Range(new Position(0, 6), new Position(0, 9));
    private static final int FOO_OFFSET = 6;
    // In the variable foo, on the last line
    private static final int CARET = TEXT.lastIndexOf("foo") + 1;

    private static final ExtensionPointName<LanguageExtensionPoint<TargetElementEvaluator>> TARGET_ELEMENT_EVALUATOR =
            new ExtensionPointName<>("com.intellij.targetElementEvaluator");

    public NativeGoToTypeDeclarationAndImplementationTest() {
        super("*.foo", "*." + EXTENSION);
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setImplementationProvider(true);
            return capabilities;
        });
    }

    public void testGoToTypeDeclarationInAPlainTextFileGoesToTheTypeWhichTheLanguageServerGives() {
        PsiFile file = open("main.foo");
        assertEquals(PlainTextLanguage.INSTANCE, file.getLanguage());

        goToTheTypeDeclaration(file);
    }

    public void testGoToTypeDeclarationInALanguageWithItsOwnPsiGoesToTheTypeWhichTheLanguageServerGives() {
        PsiFile file = open("main." + EXTENSION, registerALanguageWithItsOwnPsi());

        goToTheTypeDeclaration(file);
    }

    public void testGoToImplementationInALanguageWithItsOwnPsiGoesToTheImplementationWhichTheLanguageServerGives() {
        PsiFile file = open("main." + EXTENSION, registerALanguageWithItsOwnPsi());
        var textDocumentService = MockLanguageServer.INSTANCE.getTextDocumentService();
        textDocumentService.setMockImplementations(List.of(new Location(LSPIJUtils.toUriAsString(file), FOO)));

        myFixture.performEditorAction(IdeActions.ACTION_GOTO_IMPLEMENTATION);

        waitForTheCaretAt(FOO_OFFSET);
        var requests = textDocumentService.getImplementationRequests();
        assertSize(1, requests);
        // At the start of the word at the caret
        assertEquals(new Position(2, 0), requests.get(0).getPosition());
    }

    public void testGoToDeclarationInALanguageWithItsOwnPsiGoesToTheDefinitionWhichTheLanguageServerGives() throws Exception {
        PsiFile file = open("main." + EXTENSION, registerALanguageWithItsOwnPsi());
        MockLanguageServer.INSTANCE.setDefinition(List.of(new Location(LSPIJUtils.toUriAsString(file), FOO)));

        CtrlMouseData ctrlMouseData = ctrlMouseDataAt(file, CARET);
        assertNotNull(ctrlMouseData);
        assertTrue("Ctrl+hover underlines the word as a link", ctrlMouseData.isNavigatable());
        assertEquals(GTDUOutcome.GTD, goToDeclarationAt(file, CARET));
    }

    public void testGoToDeclarationInALanguageWithItsOwnPsiFindsNothingWhereTheLanguageServerHasNoDefinition() throws Exception {
        PsiFile file = open("main." + EXTENSION, registerALanguageWithItsOwnPsi());

        // The language server has no definition of the word class, of the name of the class at its declaration, nor of
        // the variable foo
        for (int offset : new int[]{1, FOO_OFFSET + 1, CARET}) {
            CtrlMouseData ctrlMouseData = ctrlMouseDataAt(file, offset);
            assertTrue("Ctrl+hover underlines no link at " + offset, ctrlMouseData == null || !ctrlMouseData.isNavigatable());
            assertNull("Go to Declaration finds nothing at " + offset, goToDeclarationAt(file, offset));
        }
    }

    /**
     * Computes what Ctrl/Cmd+hover shows at the given offset, as it does: in a read action off the event dispatch
     * thread.
     */
    private @Nullable CtrlMouseData ctrlMouseDataAt(@NotNull PsiFile file, int offset) throws Exception {
        Editor editor = myFixture.getEditor();
        return ReadAction.nonBlocking(() -> GotoDeclarationOrUsageHandler2.getCtrlMouseData(editor, file, offset))
                .submit(AppExecutorUtil.getAppExecutorService())
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Computes what Go to Declaration does at the given offset, in a read action off the event dispatch thread.
     *
     * @return GTD when it goes to a declaration, SU when it shows usages, and null when it finds nothing.
     */
    private @Nullable GTDUOutcome goToDeclarationAt(@NotNull PsiFile file, int offset) throws Exception {
        Editor editor = myFixture.getEditor();
        return ReadAction.nonBlocking(() -> GotoDeclarationOrUsageHandler2.testGTDUOutcome(editor, file, offset))
                .submit(AppExecutorUtil.getAppExecutorService())
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private void goToTheTypeDeclaration(@NotNull PsiFile file) {
        MockLanguageServer.INSTANCE.setTypeDefinitions(List.of(new LocationLink(LSPIJUtils.toUriAsString(file), FOO, FOO)));

        myFixture.performEditorAction(IdeActions.ACTION_GOTO_TYPE_DECLARATION);

        waitForTheCaretAt(FOO_OFFSET);
    }

    /**
     * Opens the file of the test, with the caret in the variable foo, once its language server has started, and the
     * IDE no longer indexes: while it indexes, LSPTargetElementEvaluator gives no element at the caret.
     */
    private @NotNull PsiFile open(@NotNull String fileName) {
        PsiFile file = myFixture.configureByText(fileName, TEXT);
        myFixture.getEditor().getCaretModel().moveToOffset(CARET);
        awaitLanguageServers(file);
        waitUntilIndexingEnds(file.getProject());
        return file;
    }

    private @NotNull PsiFile open(@NotNull String fileName, @NotNull Language language) {
        PsiFile file = open(fileName);
        assertEquals(language, file.getLanguage());
        assertEquals("the element at the caret is of the language", language, file.findElementAt(CARET).getLanguage());
        return file;
    }

    /**
     * Registers a language with its own PSI, as a language plugin does, whose files are one element of words without
     * reference, and declares {@link LSPTargetElementEvaluator} for it, as the documentation says.
     *
     * @return the language.
     */
    private @NotNull Language registerALanguageWithItsOwnPsi() {
        // Unregistering the file type unregisters its language, so that each test has its own
        var fileType = new TestFileType(new TestLanguage());
        ((FileTypeManagerImpl) FileTypeManager.getInstance()).registerFileType(fileType,
                List.of(new ExtensionFileNameMatcher(EXTENSION)), getTestRootDisposable(), new DefaultPluginDescriptor("plugin"));
        Language language = fileType.getLanguage();
        LanguageParserDefinitions.INSTANCE.addExplicitExtension(language, new TestParserDefinition(fileType),
                getTestRootDisposable());
        // <targetElementEvaluator language="..." implementationClass="...LSPTargetElementEvaluator"/> of the plugin
        var plugin = new DefaultPluginDescriptor(PluginId.getId("lsp4ij.goto.test"), LSPTargetElementEvaluator.class.getClassLoader());
        TARGET_ELEMENT_EVALUATOR.getPoint().registerExtension(new LanguageExtensionPoint<>(language.getID(),
                LSPTargetElementEvaluator.class.getName(), plugin), getTestRootDisposable());
        return language;
    }

    /**
     * Waits until the caret is at the given offset: the actions navigate in a later event.
     */
    private void waitForTheCaretAt(int offset) {
        var caret = myFixture.getEditor().getCaretModel();
        PlatformTestUtil.waitWithEventsDispatching(() -> "the caret goes to " + offset + ", it is at " + caret.getOffset(),
                () -> caret.getOffset() == offset, IN_MEMORY_TIMEOUT_SECONDS);
    }

    private static final class TestLanguage extends Language {

        TestLanguage() {
            super("LSP4IJ go to test language");
        }
    }

    private static final class TestFileType extends LanguageFileType {

        TestFileType(@NotNull Language language) {
            super(language);
        }

        @Override
        public @NotNull String getName() {
            return "LSP4IJ go to test file type";
        }

        @Override
        public @NotNull String getDescription() {
            return "LSP4IJ go to test file type";
        }

        @Override
        public @NotNull String getDefaultExtension() {
            return EXTENSION;
        }

        @Override
        public @Nullable Icon getIcon() {
            return null;
        }
    }

    /**
     * Parses a file as one element, with a token for each word, and no reference.
     */
    private static final class TestParserDefinition implements ParserDefinition {

        private final @NotNull LanguageFileType fileType;
        private final @NotNull IFileElementType fileElementType;
        private final @NotNull IElementType wordElementType;
        private final @NotNull IElementType otherElementType;
        private final @NotNull IElementType bodyElementType;

        TestParserDefinition(@NotNull LanguageFileType fileType) {
            this.fileType = fileType;
            Language language = fileType.getLanguage();
            fileElementType = new IFileElementType(language);
            wordElementType = new IElementType("LSP4IJ_GOTO_TEST_WORD", language);
            otherElementType = new IElementType("LSP4IJ_GOTO_TEST_OTHER", language);
            bodyElementType = new IElementType("LSP4IJ_GOTO_TEST_BODY", language);
        }

        @Override
        public @NotNull Lexer createLexer(Project project) {
            return new WordLexer(wordElementType, otherElementType);
        }

        @Override
        public @NotNull PsiParser createParser(Project project) {
            return (root, builder) -> {
                PsiBuilder.Marker file = builder.mark();
                PsiBuilder.Marker body = builder.mark();
                while (!builder.eof()) {
                    builder.advanceLexer();
                }
                body.done(bodyElementType);
                file.done(root);
                return builder.getTreeBuilt();
            };
        }

        @Override
        public @NotNull IFileElementType getFileNodeType() {
            return fileElementType;
        }

        @Override
        public @NotNull TokenSet getCommentTokens() {
            return TokenSet.EMPTY;
        }

        @Override
        public @NotNull TokenSet getStringLiteralElements() {
            return TokenSet.EMPTY;
        }

        @Override
        public @NotNull PsiElement createElement(ASTNode node) {
            return new ASTWrapperPsiElement(node);
        }

        @Override
        public @NotNull PsiFile createFile(@NotNull FileViewProvider viewProvider) {
            return new PsiFileBase(viewProvider, fileType.getLanguage()) {
                @Override
                public @NotNull FileType getFileType() {
                    return fileType;
                }
            };
        }
    }

    /**
     * Splits a file into words, white space and single other characters, as the lexer of a language does.
     */
    private static final class WordLexer extends LexerBase {

        private final @NotNull IElementType wordElementType;
        private final @NotNull IElementType otherElementType;
        private CharSequence buffer = "";
        private int endOffset;
        private int tokenStart;
        private int tokenEnd;
        private @Nullable IElementType tokenType;

        WordLexer(@NotNull IElementType wordElementType, @NotNull IElementType otherElementType) {
            this.wordElementType = wordElementType;
            this.otherElementType = otherElementType;
        }

        @Override
        public void start(@NotNull CharSequence buffer, int startOffset, int endOffset, int initialState) {
            this.buffer = buffer;
            this.endOffset = endOffset;
            tokenEnd = startOffset;
            advance();
        }

        @Override
        public void advance() {
            tokenStart = tokenEnd;
            if (tokenStart >= endOffset) {
                tokenType = null;
                return;
            }
            char first = buffer.charAt(tokenStart);
            tokenEnd = tokenStart + 1;
            if (Character.isJavaIdentifierPart(first)) {
                while (tokenEnd < endOffset && Character.isJavaIdentifierPart(buffer.charAt(tokenEnd))) {
                    tokenEnd++;
                }
                tokenType = wordElementType;
            } else if (Character.isWhitespace(first)) {
                while (tokenEnd < endOffset && Character.isWhitespace(buffer.charAt(tokenEnd))) {
                    tokenEnd++;
                }
                tokenType = TokenType.WHITE_SPACE;
            } else {
                tokenType = otherElementType;
            }
        }

        @Override
        public int getState() {
            return 0;
        }

        @Override
        public @Nullable IElementType getTokenType() {
            return tokenType;
        }

        @Override
        public int getTokenStart() {
            return tokenStart;
        }

        @Override
        public int getTokenEnd() {
            return tokenEnd;
        }

        @Override
        public @NotNull CharSequence getBufferSequence() {
            return buffer;
        }

        @Override
        public int getBufferEnd() {
            return endOffset;
        }
    }
}
