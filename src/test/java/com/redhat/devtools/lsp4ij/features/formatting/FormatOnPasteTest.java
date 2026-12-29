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
package com.redhat.devtools.lsp4ij.features.formatting;

import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.DocumentRangeFormattingOptions;
import org.eclipse.lsp4j.DocumentRangeFormattingParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.jetbrains.annotations.NotNull;

import java.awt.datatransfer.StringSelection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The language server formats the text which the user pastes, when 'Reformat on paste' of the IDE is 'Reformat block'
 * (#747).
 */
public class FormatOnPasteTest extends LSPCodeInsightFixtureTestCase {

    private final List<Range> requests = new CopyOnWriteArrayList<>();
    private int reformatOnPaste;
    private boolean wholeFileFormatting = true;

    public FormatOnPasteTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        reformatOnPaste = CodeInsightSettings.getInstance().REFORMAT_ON_PASTE;
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            CodeInsightSettings.getInstance().REFORMAT_ON_PASTE = reformatOnPaste;
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testThePastedTextIsFormatted() throws Exception {
        paste(CodeInsightSettings.REFORMAT_BLOCK, true, "b=2;");

        PlatformTestUtil.waitWithEventsDispatching(() -> "The pasted line is formatted: " + text(),
                () -> text().equals("a=1;\nb = 2;\nc=3;\n"), IN_MEMORY_TIMEOUT_SECONDS);
        // The pasted text, and nothing else
        assertEquals(List.of(new Range(new Position(1, 0), new Position(1, 4))), requests);

        // The format and the paste are one step
        var fileEditor = FileEditorManager.getInstance(myFixture.getProject())
                .getSelectedEditor(myFixture.getFile().getVirtualFile());
        UndoManager.getInstance(myFixture.getProject()).undo(fileEditor);
        assertEquals("a=1;\n\nc=3;\n", text());
        UndoManager.getInstance(myFixture.getProject()).redo(fileEditor);
        assertEquals("a=1;\nb = 2;\nc=3;\n", text());
    }

    public void testATextPastedIntoAnEmptyFileIsFormatted() throws Exception {
        // As IntelliJ formats the whole file then, for a language server which only formats ranges
        wholeFileFormatting = false;
        paste(CodeInsightSettings.REFORMAT_BLOCK, true, "b=2;", "<caret>");

        PlatformTestUtil.waitWithEventsDispatching(() -> "The pasted line is formatted: " + text(),
                () -> text().equals("b = 2;"), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(List.of(new Range(new Position(0, 0), new Position(0, 4))), requests);
    }

    public void testWithAnotherSettingTheLanguageServerIsNotAsked() throws Exception {
        for (int setting : new int[]{CodeInsightSettings.NO_REFORMAT, CodeInsightSettings.INDENT_BLOCK,
                CodeInsightSettings.INDENT_EACH_LINE}) {
            assertNotFormatted(setting, true, "b=2;");
        }
    }

    public void testALanguageServerWithoutRangeFormattingIsNotAsked() throws Exception {
        assertNotFormatted(CodeInsightSettings.REFORMAT_BLOCK, false, "b=2;");
    }

    public void testPastedSpacesAreNotFormatted() throws Exception {
        assertNotFormatted(CodeInsightSettings.REFORMAT_BLOCK, true, "  ");
    }

    private void assertNotFormatted(int setting, boolean rangeFormatting, @NotNull String pasted) throws Exception {
        paste(setting, rangeFormatting, pasted);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEmpty(requests);
        assertEquals("a=1;\n" + pasted + "\nc=3;\n", text());
    }

    private @NotNull String text() {
        return myFixture.getEditor().getDocument().getText();
    }

    /**
     * Pastes the given text in the empty line of a file, whose language server puts spaces around each '=' of a range
     * which it formats.
     */
    private void paste(int setting, boolean rangeFormatting, @NotNull String pasted) throws Exception {
        paste(setting, rangeFormatting, pasted, "a=1;\n<caret>\nc=3;\n");
    }

    private void paste(int setting, boolean rangeFormatting, @NotNull String pasted, @NotNull String text)
            throws Exception {
        CodeInsightSettings.getInstance().REFORMAT_ON_PASTE = setting;
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setDocumentFormattingProvider(wholeFileFormatting);
            capabilities.setDocumentRangeFormattingProvider(rangeFormatting
                    ? new DocumentRangeFormattingOptions() : null);
            return capabilities;
        });
        var service = new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<? extends TextEdit>> rangeFormatting(DocumentRangeFormattingParams params) {
                requests.add(params.getRange());
                int line = params.getRange().getStart().getLine();
                return CompletableFuture.completedFuture(List.of(
                        new TextEdit(new Range(new Position(line, 1), new Position(line, 2)), " = ")));
            }
        };
        MockLanguageServer.INSTANCE.setTextDocumentService(service);
        var file = myFixture.configureByText("test.foo", text);
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null).get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        CopyPasteManager.getInstance().setContents(new StringSelection(pasted));
        myFixture.performEditorAction(IdeActions.ACTION_EDITOR_PASTE);
    }
}
