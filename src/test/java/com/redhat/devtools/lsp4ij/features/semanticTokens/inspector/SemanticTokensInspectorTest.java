/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens.inspector;

import com.intellij.openapi.application.ApplicationListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The semantic tokens inspector shows the tokens in the text that they were computed for, also once the document has
 * changed (#399), shows nothing for a token outside that text, and a refresh of its text doesn't move its caret to the
 * end, which scrolls it to the bottom (#400).
 */
public class SemanticTokensInspectorTest extends BasePlatformTestCase {

    public void testTheTokensShowInTheTextTheyWereComputedForOnceTheDocumentHasChanged() {
        var file = myFixture.configureByText("main.txt", "abc def");
        var document = myFixture.getEditor().getDocument();
        var data = new SemanticTokensInspectorData(document, file, tokens(new SemanticTokensHighlightInfo(
                "keyword", List.of(), 4, 7, null)));

        // An edit, as by typing or an undo, before the inspector shows the tokens
        WriteCommandAction.runWriteCommandAction(getProject(), () -> document.setText("x"));

        assertEquals("abc <keyword>def</keyword>", format(data));
    }

    public void testATokenOutsideTheTextIsNotShown() {
        var file = myFixture.configureByText("main.txt", "abc def");
        var document = myFixture.getEditor().getDocument();
        var data = new SemanticTokensInspectorData(document, file, tokens(
                new SemanticTokensHighlightInfo("keyword", List.of(), 0, 3, null),
                new SemanticTokensHighlightInfo("variable", List.of(), 4, 99999, null)));

        assertEquals("<keyword>abc</keyword> def", format(data));
    }

    public void testTheTokensAreFormattedWithoutAWriteAction() {
        var file = myFixture.configureByText("main.txt", "abc def");
        var document = myFixture.getEditor().getDocument();
        var data = new SemanticTokensInspectorData(document, file, tokens(
                new SemanticTokensHighlightInfo("keyword", List.of(), 0, 3, null),
                new SemanticTokensHighlightInfo("variable", List.of(), 4, 7, null)));
        var writeActions = new AtomicInteger();
        ApplicationManager.getApplication().addApplicationListener(new ApplicationListener() {
            @Override
            public void writeActionStarted(@NotNull Object action) {
                writeActions.incrementAndGet();
            }
        }, getTestRootDisposable());

        assertEquals("<keyword>abc</keyword> <variable>def</variable>", format(data));
        assertEquals("a write action would cancel the highlighting passes that run", 0, writeActions.get());
    }

    public void testTheDataOfAnAnswerShowsALinePerTokenUpToTheLimit() {
        var data = List.of(0, 0, 3, 0, 1, 1, 4, 2, 1, 0, 0, 3, 1, 0, 0);

        assertEquals("0 0 3 0 1\n1 4 2 1 0\n0 3 1 0 0\n", SemanticTokensInspectorDetail.formatData(data, 10));
        assertEquals("0 0 3 0 1\n1 4 2 1 0\n\u2026 1 more tokens", SemanticTokensInspectorDetail.formatData(data, 2));
    }

    /**
     * A new answer whose tokens give the same text, as with one more token outside the document, which has no tag, is
     * the one whose data the inspector shows, and keeps for its file.
     */
    public void testANewAnswerWithTheSameTextShowsItsData() {
        var file = myFixture.configureByText("main.txt", "abc def");
        var document = myFixture.getEditor().getDocument();
        var panel = new SemanticTokensInspectorToolWindowPanel(getProject());
        Disposer.register(getTestRootDisposable(), panel);
        var legend = new SemanticTokensLegend(List.of("keyword", "variable"), List.of());
        var first = new SemanticTokensInspectorData(document, file,
                tokens(new SemanticTokensHighlightInfo("keyword", List.of(), 0, 3, null)),
                document.getText(), "server", legend, List.of(0, 0, 3, 0, 0));
        var second = new SemanticTokensInspectorData(document, file, tokens(
                new SemanticTokensHighlightInfo("keyword", List.of(), 0, 3, null),
                new SemanticTokensHighlightInfo("variable", List.of(), 4, 99999, null)),
                document.getText(), "server", legend, List.of(0, 0, 3, 0, 0, 0, 4, 99995, 1, 0));
        var manager = SemanticTokensInspectorManager.getInstance(getProject());

        manager.notify(first);
        PlatformTestUtil.waitWithEventsDispatching("the inspector shows the first answer",
                () -> panel.getSelectedData() == first, 10);
        manager.notify(second);

        PlatformTestUtil.waitWithEventsDispatching("the inspector shows the second answer, not:\n" + panel.getShownData(),
                () -> panel.getSelectedData() == second
                        && panel.getShownData().equals(SemanticTokensInspectorDetail.formatData(second.data(), SemanticTokensInspectorDetail.MAX_DATA_TOKENS)), 10);
    }

    public void testARefreshOfTheTextDoesNotMoveTheCaretToItsEnd() {
        var editor = SemanticTokensInspectorToolWindowPanel.createEditor();
        editor.setText("line\n".repeat(100));
        editor.setCaretPosition(10);

        String refreshed = "<keyword>line</keyword>\n".repeat(100);
        editor.setText(refreshed);

        assertTrue("A refresh must not move the caret to the end of the text, which scrolls the view to the bottom",
                editor.getCaretPosition() < refreshed.length());
    }

    private @NotNull String format(@NotNull SemanticTokensInspectorData data) {
        return SemanticTokensInspectorManager.format(data, false, true, false, getProject());
    }

    private static @NotNull List<SemanticTokensHighlightInfo> tokens(SemanticTokensHighlightInfo... infos) {
        // The inspector sorts the tokens in place
        return new ArrayList<>(List.of(infos));
    }
}
