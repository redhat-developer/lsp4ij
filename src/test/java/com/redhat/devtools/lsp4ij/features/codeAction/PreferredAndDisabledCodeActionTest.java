/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass;
import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.codeInsight.hint.HintUtil;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.codeInsight.intention.PriorityAction;
import com.intellij.codeInsight.intention.impl.CachedIntentions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeActionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JComponent;

/**
 * A code action which the language server marks as preferred is listed before the others, and a disabled one
 * stays in the list: invoking it shows the reason, and applies nothing.
 */
public class PreferredAndDisabledCodeActionTest extends LSPCodeActionFixtureTestCase {

    // The preferred titles sort last by name, and their actions are last in the server's response, so that
    // neither order can list them first
    private static final String FIRST_BY_NAME = "Alpha";
    private static final String SECOND_BY_NAME = "Beta";
    private static final String PREFERRED = "Zeta";

    private static final String DISABLED = "Extract function";
    private static final String DISABLED_REASON = "Cannot extract this selection";
    private static final String COMMAND = "Run command";

    /** The texts of the hints shown in the editors since the test started, such as why a code action is disabled. */
    private final List<String> hints = new CopyOnWriteArrayList<>();

    public PreferredAndDisabledCodeActionTest() {
        super("*.preferred");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(EditorHintListener.TOPIC, new EditorHintListener() {
                    @Override
                    public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags,
                                          @NotNull HintHint hintInfo) {
                        hints.add(textOf(hint.getComponent()));
                    }
                });
    }

    public void testThePreferredQuickFixIsListedFirst() {
        // The same diagnostic for every quick fix: they fix the same problem
        String diagnostic = """
                {
                  "range": { "start": { "line": 0, "character": 0 }, "end": { "line": 0, "character": 6 } },
                  "severity": 1,
                  "message": "Cannot find name 'consle'"
                }""";
        assertCodeActions("test.preferred", IntentionActionKind.QUICK_FIX_ONLY, "cons<caret>le.log()",
                // language=JSON
                """
                        [
                          { "title": "%2$s", "kind": "quickfix", "diagnostics": [ %1$s ] },
                          { "title": "%3$s", "kind": "quickfix", "isPreferred": false, "diagnostics": [ %1$s ] },
                          { "title": "%4$s", "kind": "quickfix", "isPreferred": true, "diagnostics": [ %1$s ] }
                        ]""".formatted(diagnostic, FIRST_BY_NAME, SECOND_BY_NAME, PREFERRED),
                FIRST_BY_NAME, SECOND_BY_NAME, PREFERRED);

        assertEquals(List.of(PREFERRED, FIRST_BY_NAME, SECOND_BY_NAME), titlesInIntentionPopup());
    }

    public void testThePreferredRefactoringIsListedFirst() {
        assertCodeActions("test.preferred", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          { "title": "%s", "kind": "refactor" },
                          { "title": "%s", "kind": "refactor", "isPreferred": false },
                          { "title": "%s", "kind": "refactor", "isPreferred": true }
                        ]""".formatted(FIRST_BY_NAME, SECOND_BY_NAME, PREFERRED),
                FIRST_BY_NAME, SECOND_BY_NAME, PREFERRED);

        assertEquals(List.of(PREFERRED, FIRST_BY_NAME, SECOND_BY_NAME), titlesInIntentionPopup());
    }

    public void testADisabledCodeActionShowsItsReasonAndIsNotApplied() {
        // It has no edit, so applying it would resolve one
        var actions = assertCodeActions("test.preferred", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          {
                            "title": "%s",
                            "kind": "refactor.extract",
                            "disabled": { "reason": "%s" },
                            "data": { "id": 1 }
                          }
                        ]""".formatted(DISABLED, DISABLED_REASON),
                DISABLED);
        var intention = assertFindIntentionByText(DISABLED, actions);
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolvedWithAnEdit());

        // Invoked as IntelliJ does for an intention that starts in a write action, in a command
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), DISABLED, null,
                () -> intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
        waitUntilAResolvedEditWouldBeApplied();

        assertEquals(List.of(DISABLED_REASON), hints);
        assertEquals("world", myFixture.getEditor().getDocument().getText());
    }

    public void testACommandDoesNotKeepTheStateOfTheCodeActionWhoseSlotItReuses() {
        var actions = assertCodeActions("test.preferred", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          {
                            "title": "%s",
                            "kind": "refactor.extract",
                            "isPreferred": true,
                            "disabled": { "reason": "%s" }
                          }
                        ]""".formatted(DISABLED, DISABLED_REASON),
                DISABLED);
        var slot = assertFindIntentionByText(DISABLED, actions);

        // Another caret position makes another request, whose command takes the same slot
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forLeft(new Command(COMMAND, "unused"))));
        myFixture.getEditor().getCaretModel().moveToOffset(0);
        var reused = assertFindIntentionByText(COMMAND, myFixture.getAvailableIntentions());
        var action = IntentionActionDelegate.unwrap(reused);
        assertSame(IntentionActionDelegate.unwrap(slot), action);

        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), COMMAND, null,
                () -> reused.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
        UIUtil.dispatchAllInvocationEvents();

        assertEquals("the disabled reason of the previous code action must not be shown", List.of(), hints);
        assertEquals(PriorityAction.Priority.NORMAL, ((PriorityAction) action).getPriority());
    }

    /**
     * Waits until a resolved edit, which the intention would queue with {@code invokeLater}, has been applied: a
     * runnable queued after it in the same modality runs after it. See {@link ResolvedCodeActionTest}.
     */
    private void waitUntilAResolvedEditWouldBeApplied() {
        var queuedAfterTheEdit = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> queuedAfterTheEdit.set(true));
        PlatformTestUtil.waitWithEventsDispatching("the events queued by the invocation must run",
                queuedAfterTheEdit::get, IN_MEMORY_TIMEOUT_SECONDS);
    }

    /** Returns the text of a hint, without its HTML. */
    private static @NotNull String textOf(@NotNull JComponent component) {
        String text = component instanceof HintUtil.HintLabel label ? label.getText() : component.toString();
        return StringUtil.removeHtmlTags(text, true).replaceAll("\\s+", " ").trim();
    }

    /** Returns the code action as resolved, whose edit inserts a text at the start of the file. */
    private CodeAction resolvedWithAnEdit() {
        var resolved = new CodeAction(DISABLED);
        resolved.setEdit(new WorkspaceEdit(Map.of(LSPIJUtils.toUriAsString(myFixture.getFile().getVirtualFile()),
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), "applied ")))));
        return resolved;
    }

    /** Returns the titles of this test's code actions, in the order in which the Alt+Enter popup lists them. */
    private List<String> titlesInIntentionPopup() {
        UIUtil.dispatchAllInvocationEvents();
        var intentions = ShowIntentionsPass.getActionsToShow(myFixture.getEditor(), myFixture.getFile());
        var titles = List.of(FIRST_BY_NAME, SECOND_BY_NAME, PREFERRED);
        return CachedIntentions
                .createAndUpdateActions(myFixture.getProject(), myFixture.getFile(), myFixture.getEditor(), intentions)
                .getAllActions()
                .stream()
                .map(action -> action.getText())
                .filter(titles::contains)
                .toList();
    }
}
