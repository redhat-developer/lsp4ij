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

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * IntelliJ's own Navigate | Implementation(s) in a plain text file whose language server gives no semantic tokens asks
 * the language server at the word at the caret, not at the start of the file, which the element of LSP4IJ's file view
 * provider then covers (#2541). Ctrl+hover still finds no reference there, which CtrlHoverRangeTest checks.
 */
public class GoToImplementationInAPlainTextFileTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = """
            class Foo
            var foo: Foo
            foo
            """;
    // The class Foo, the implementation of the test
    private static final Range FOO = new Range(new Position(0, 6), new Position(0, 9));
    private static final int FOO_OFFSET = 6;
    // The variable foo, on the last line
    private static final int VARIABLE = TEXT.lastIndexOf("foo");
    private static final int CARET = VARIABLE + 1;

    public GoToImplementationInAPlainTextFileTest() {
        super("*.foo");
    }

    public void testGoToImplementationAsksAtTheWordAtTheCaret() {
        PsiFile file = open();
        var textDocumentService = MockLanguageServer.INSTANCE.getTextDocumentService();
        textDocumentService.setMockImplementations(List.of(new Location(LSPIJUtils.toUriAsString(file), FOO)));

        myFixture.performEditorAction(IdeActions.ACTION_GOTO_IMPLEMENTATION);

        var caret = myFixture.getEditor().getCaretModel();
        PlatformTestUtil.waitWithEventsDispatching(() -> "the caret goes to the implementation, it is at " + caret.getOffset(),
                () -> caret.getOffset() == FOO_OFFSET, IN_MEMORY_TIMEOUT_SECONDS);
        var requests = textDocumentService.getImplementationRequests();
        assertFalse("textDocument/implementation is requested", requests.isEmpty());
        // At the start of the word at the caret, as for a language with its own PSI
        assertEquals(new Position(2, 0), requests.get(0).getPosition());
    }

    public void testTheElementNamedAtTheCaretIsTheWordAndTheReferencedOneIsTheWholeFile() {
        PsiFile file = open();
        var editor = myFixture.getEditor();

        var named = TargetElementUtil.getInstance().findTargetElement(editor,
                TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED | TargetElementUtil.ELEMENT_NAME_ACCEPTED, CARET);
        var referenced = TargetElementUtil.getInstance().findTargetElement(editor,
                TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED, CARET);

        assertNotNull(named);
        assertEquals(new TextRange(VARIABLE, VARIABLE + "foo".length()), named.getTextRange());
        // As Ctrl+hover asks: the element for the whole file, which it doesn't underline as a link
        assertNotNull(referenced);
        assertEquals(file.getTextRange(), referenced.getTextRange());
    }

    public void testGoToImplementationLeavesOutTheWordAtTheCaret() {
        PsiFile file = open();
        var named = TargetElementUtil.getInstance().findTargetElement(myFixture.getEditor(),
                TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED | TargetElementUtil.ELEMENT_NAME_ACCEPTED, CARET);
        assertNotNull(named);
        // IntelliJ asks LSP4IJ's evaluator, which is registered for any language, the language of the element of the
        // word, also in a file of a language with its own PSI, where Go to Implementation then showed a chooser of the
        // word and the single implementation (#2596)
        assertFalse("the word at the caret isn't an implementation of itself",
                TargetElementUtil.getInstance().includeSelfInGotoImplementation(named));
    }

    /**
     * Opens the file of the test, with the caret in the variable foo, once its language server, which supports
     * textDocument/implementation and gives no semantic tokens, has started, and the IDE no longer indexes: while it
     * indexes, LSPTargetElementEvaluator gives no element at the caret.
     */
    private @NotNull PsiFile open() {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setImplementationProvider(true);
            return capabilities;
        });
        PsiFile file = myFixture.configureByText("main.foo", TEXT);
        assertEquals(PlainTextLanguage.INSTANCE, file.getLanguage());
        myFixture.getEditor().getCaretModel().moveToOffset(CARET);
        awaitLanguageServers(file);
        waitUntilIndexingEnds(file.getProject());
        return file;
    }
}
