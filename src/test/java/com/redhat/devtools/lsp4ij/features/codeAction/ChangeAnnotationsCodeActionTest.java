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
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.google.gson.JsonObject;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.ChangeAnnotations;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeActionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.AnnotatedTextEdit;
import org.eclipse.lsp4j.ChangeAnnotation;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentEdit;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A code action whose edit has a change whose change annotation needs confirmation applies that change once the user
 * confirms it, whether the code action has its edit or is resolved (#2246).
 */
public class ChangeAnnotationsCodeActionTest extends LSPCodeActionFixtureTestCase {

    private static final String TITLE = "Greet";
    private static final String OUTSIDE = "Edit outside of the workspace";

    private final AtomicReference<String> askedTitle = new AtomicReference<>();
    private PsiFile other;

    public ChangeAnnotationsCodeActionTest() {
        super("*.greeting");
    }

    public void testTheConfirmedChangesOfACodeActionWithItsEditAreApplied() {
        confirmWith(Set.of(OUTSIDE));

        invoke(withEdit());

        assertEquals("the title of the code action is the dialog's", TITLE, askedTitle.get());
        assertEquals("hello world!", otherText());
    }

    public void testAChangeOfACodeActionWithItsEditThatTheUserDoesntCheckIsLeftOut() {
        confirmWith(Set.of());

        invoke(withEdit());

        assertEquals("world!", otherText());
    }

    public void testACancelledCodeActionWithItsEditAppliesNothing() {
        confirmWith(null);

        invoke(withEdit());

        assertEquals(TITLE, askedTitle.get());
        assertEquals("world", otherText());
    }

    /**
     * The intention loads another code action when it gets the code actions of a new highlighting, which can come
     * before the user is asked to confirm the changes: the code action that the user chose is the one applied.
     */
    public void testTheCodeActionThatTheUserChoseIsAppliedWhenTheIntentionLoadsAnotherBeforeTheDialog() throws Exception {
        confirmWith(Set.of(OUTSIDE));
        var intention = withEdit();
        var lazy = (LSPLazyCodeActionIntentionAction) IntentionActionDelegate.unwrap(intention);
        var languageServer = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(myFixture.getFile(), null, null)
                .get(30, TimeUnit.SECONDS).get(0);
        var another = new CodeAction("Another");
        var anotherEdit = new TextDocumentEdit(new VersionedTextDocumentIdentifier(LSPIJUtils.toUriAsString(other), null),
                List.of(Either.forLeft(new TextEdit(range(0), "another "))));
        another.setEdit(new WorkspaceEdit(List.of(Either.forLeft(anotherEdit))));

        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), TITLE, null, () -> {
            intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile());
            lazy.setLazyCodeActions(index -> Either.forLeft(new CodeActionData(Either.forRight(another), languageServer)));
            assertEquals("the intention has loaded the other code action", "Another", lazy.getText());
        });
        PlatformTestUtil.waitWithEventsDispatching("the user is asked to confirm the changes",
                () -> askedTitle.get() != null, 30);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("hello world!", otherText());
    }

    public void testTheConfirmedChangesOfAResolvedCodeActionAreApplied() {
        confirmWith(Set.of(OUTSIDE));

        invoke(resolved());

        assertEquals(TITLE, askedTitle.get());
        assertEquals("hello world!", otherText());
    }

    public void testAChangeOfAResolvedCodeActionThatTheUserDoesntCheckIsLeftOut() {
        confirmWith(Set.of());

        invoke(resolved());

        assertEquals("world!", otherText());
    }

    private void confirmWith(@Nullable Set<String> labels) {
        ChangeAnnotations.setConfirmer((project, title, groups) -> {
            askedTitle.set(title);
            return labels;
        }, getTestRootDisposable());
    }

    /**
     * Returns the intention of a code action which has its edit.
     */
    private @NotNull IntentionAction withEdit() {
        var uri = fileUri();
        var codeAction = new CodeAction(TITLE);
        codeAction.setKind("refactor");
        codeAction.setEdit(edit(uri));
        var actions = assertCodeActions("test.greeting", IntentionActionKind.INTENTION_ONLY, "world<caret>",
                List.of(codeAction), TITLE);
        return assertFindIntentionByText(TITLE, actions);
    }

    /**
     * Returns the intention of a code action which the language server resolves with its edit.
     */
    private @NotNull IntentionAction resolved() {
        var uri = fileUri();
        var codeAction = new CodeAction(TITLE);
        codeAction.setKind("refactor");
        var data = new JsonObject();
        data.addProperty("id", 1);
        codeAction.setData(data);
        var resolved = new CodeAction(TITLE);
        resolved.setEdit(edit(uri));
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolved);
        var actions = assertCodeActions("test.greeting", IntentionActionKind.INTENTION_ONLY, "world<caret>",
                List.of(codeAction), TITLE);
        return assertFindIntentionByText(TITLE, actions);
    }

    /**
     * Returns the URI of the file which the code actions change, another one than the file they are for.
     */
    private @NotNull String fileUri() {
        other = myFixture.addFileToProject("other.txt", "world");
        return LSPIJUtils.toUriAsString(other);
    }

    private @NotNull String otherText() {
        var document = FileDocumentManager.getInstance().getDocument(other.getVirtualFile());
        assertNotNull(document);
        return document.getText();
    }

    /**
     * Inserts "hello " in the other file with an annotation which needs confirmation, and "!" without one.
     */
    private static @NotNull WorkspaceEdit edit(@NotNull String uri) {
        var outside = new ChangeAnnotation(OUTSIDE);
        outside.setNeedsConfirmation(true);
        var edit = new WorkspaceEdit(List.of(Either.forLeft(new TextDocumentEdit(
                new VersionedTextDocumentIdentifier(uri, null),
                List.of(Either.forLeft(new AnnotatedTextEdit(range(0), "hello ", "outside")),
                        Either.forLeft(new TextEdit(range(5), "!")))))));
        edit.setChangeAnnotations(Map.of("outside", outside));
        return edit;
    }

    /**
     * Invokes the intention as IntelliJ does for one that starts in a write action, in a command, and waits until the
     * user is asked: the dialog doesn't open in the write action.
     */
    private void invoke(@NotNull IntentionAction intention) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), TITLE, null,
                () -> intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
        PlatformTestUtil.waitWithEventsDispatching("the user is asked to confirm the changes",
                () -> askedTitle.get() != null, 30);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private static @NotNull Range range(int character) {
        return new Range(new Position(0, character), new Position(0, character));
    }
}
