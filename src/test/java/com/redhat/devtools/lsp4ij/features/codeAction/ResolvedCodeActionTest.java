/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.codeInsight.hint.HintUtil;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeActionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.JComponent;

/**
 * A code action without an edit is resolved when it is invoked, and its edit arrives after the
 * intention's command has ended. It is applied in a command of its own, which Undo reverts, and only to
 * the text it was resolved for. A refused edit shows the reason in an error hint, which the tests check.
 */
public class ResolvedCodeActionTest extends LSPCodeActionFixtureTestCase {

    private static final String TITLE = "Insert a greeting";

    /** The texts of the hints shown in the editors since the test started, such as why an edit was refused. */
    private final List<String> hints = new CopyOnWriteArrayList<>();

    public ResolvedCodeActionTest() {
        super("*.greeting");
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

    public void testUndoRevertsTheResolvedEditAlone() throws Exception {
        var intention = greetingIntention();
        resolveTo("hello ");
        type("!");
        // IntelliJ checks an intention again before it invokes it: the intention offers its code action for the new
        // text, as it applies none that it offered for the old one
        PsiDocumentManager.getInstance(myFixture.getProject()).commitAllDocuments();
        assertTrue(isAvailable(intention));

        invoke(intention);
        waitUntilTheResolvedEditIsAppliedOrRefused();
        assertNotRefused();
        assertEquals("hello world!", document().getText());

        // the typing before the code action is not undone with it
        myFixture.performEditorAction(IdeActions.ACTION_UNDO);
        assertEquals("world!", document().getText());
    }

    public void testAResolvedEditIsNotAppliedToTextThatChangedMeanwhile() throws Exception {
        var intention = greetingIntention();
        resolveTo("hello ");

        invoke(intention);
        // typed after the code action was resolved, before its edit is applied
        whileTheResolvedEditWaits(() -> type("!"));
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertRefused("lsp.workspace.edit.document.changed", myFixture.getFile().getVirtualFile());
        assertEquals("world!", document().getText());
    }

    public void testAResolvedEditAppliesToAFileOpenedMeanwhileWhoseTextIsUnchanged() throws Exception {
        var intention = greetingIntention();
        var other = myFixture.addFileToProject("other.greeting", "world").getVirtualFile();
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolved(other, "hello "));
        assertFalse("the language server must not have the other file open yet", isOpenInTheServer(other));

        invoke(intention);
        // opened in an editor after the code action was resolved, before its edit is applied
        whileTheResolvedEditWaits(() -> openInEditor(other));
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertNotRefused();
        assertEquals("hello world", LSPIJUtils.getDocument(other).getText());
    }

    public void testAResolvedEditIsNotAppliedToAFileOpenedAndChangedMeanwhile() throws Exception {
        var intention = greetingIntention();
        var other = myFixture.addFileToProject("other.greeting", "world").getVirtualFile();
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolved(other, "hello "));

        var document = LSPIJUtils.getDocument(other);
        invoke(intention);
        whileTheResolvedEditWaits(() -> {
            openInEditor(other);
            // typed in the opened file before the edit is applied
            WriteCommandAction.runWriteCommandAction(myFixture.getProject(), "Typing", null,
                    () -> document.insertString(document.getTextLength(), "!"));
        });
        waitUntilTheResolvedEditIsAppliedOrRefused();

        assertRefused("lsp.workspace.edit.document.opened", other);
        assertEquals("world!", document.getText());
    }

    public void testACodeActionWithACommandIsResolvedForItsEditWhichIsAppliedBeforeTheCommand() throws Exception {
        var actions = assertCodeActions("test.greeting", IntentionActionKind.INTENTION_ONLY, "world<caret>",
                // language=JSON
                """
                        [
                          {
                            "title": "%s",
                            "kind": "refactor",
                            "data": { "id": 2 },
                            "command": { "title": "After the greeting", "command": "%s" }
                          }
                        ]""".formatted(TITLE, MockLanguageServer.SUPPORTED_COMMAND_ID),
                TITLE);
        var intention = assertFindIntentionByText(TITLE, actions);
        var resolved = resolved("hello ");
        resolved.setCommand(new Command("After the greeting", MockLanguageServer.SUPPORTED_COMMAND_ID));
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolved);

        invoke(intention);
        waitUntilTheResolvedEditIsAppliedOrRefused();

        // the edit which the language server computes lazily is applied, and then its command is executed
        assertNotRefused();
        assertEquals("hello world", document().getText());
        var executed = MockLanguageServer.INSTANCE.getWorkspaceService().getExecutedCommand()
                .get(10, TimeUnit.SECONDS);
        assertEquals(MockLanguageServer.SUPPORTED_COMMAND_ID, executed.getCommand());
    }

    private IntentionAction greetingIntention() {
        var actions = assertCodeActions("test.greeting", IntentionActionKind.INTENTION_ONLY, "world<caret>",
                // language=JSON
                """
                        [
                          {
                            "title": "%s",
                            "kind": "refactor",
                            "data": { "id": 1 }
                          }
                        ]""".formatted(TITLE),
                TITLE);
        return assertFindIntentionByText(TITLE, actions);
    }

    /**
     * Returns whether the intention is available, asked as the intention pass asks, in a read action off the EDT, where
     * it waits for the code actions.
     */
    private boolean isAvailable(IntentionAction intention) throws Exception {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        intention.isAvailable(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile())))
                .get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /** Invokes the intention as IntelliJ does for one that starts in a write action, in a command. */
    private void invoke(IntentionAction intention) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), TITLE, null,
                () -> intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
    }

    /**
     * Runs the given steps, which come after the intention has queued its resolved edit and before the edit is applied,
     * while a dialog holds the edit back. The intention queues the edit with {@code invokeLater}, in the modality of no
     * dialog, and the platform can run it while it dispatches the events in any call of the steps, not only while the
     * test waits for the edit: in a CI run, the edit's command ran inside the command of the typing that it must be
     * refused for, before the typing, and the edit was applied to the text it was resolved for. While a dialog is
     * shown, the UI thread runs only the runnables queued for its modality, and the ones of the modality of no dialog
     * after it has closed, in the order they were queued.
     */
    private static void whileTheResolvedEditWaits(@NotNull ThrowableRunnable<Exception> steps) throws Exception {
        var dialog = new Object();
        LaterInvocator.enterModal(dialog);
        try {
            steps.run();
        } finally {
            LaterInvocator.leaveModal(dialog);
        }
    }

    /**
     * Waits until the resolved edit of the intention invoked last has been applied, or refused, while the UI thread
     * dispatches its events. The intention queued the edit with {@code invokeLater}, so it has run once a runnable
     * queued after it in the same modality has: the runnables of a modality run in the order they were queued.
     * Dispatching the events once isn't enough on IntelliJ 2025.3 and later: while a write action is pending or runs in
     * the background, the UI thread holds back the runnables that need the write-intent lock, as the edit does, and
     * one dispatch can end before that write action does.
     */
    private void waitUntilTheResolvedEditIsAppliedOrRefused() {
        var queuedAfterTheEdit = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> queuedAfterTheEdit.set(true));
        PlatformTestUtil.waitWithEventsDispatching("the resolved edit must be applied or refused",
                queuedAfterTheEdit::get, IN_MEMORY_TIMEOUT_SECONDS);
    }

    /** Asserts that no resolved edit was refused: a refusal shows its reason in a hint. */
    private void assertNotRefused() {
        assertEmpty("The resolved edit must not be refused", hints);
    }

    /**
     * Asserts that the resolved edit was refused, for the reason that the given message of the bundle gives for the
     * given file, and for no other. When it wasn't, the failure says whether the intention asked the language server to
     * resolve the code action, and the text that the file has: whether the edit was queued at all, and whether it was
     * applied.
     */
    private void assertRefused(@NotNull String reasonKey, @NotNull VirtualFile file) {
        assertEquals("The resolved edit must be refused, for this reason alone. The language server was asked to resolve "
                        + MockLanguageServer.INSTANCE.getTextDocumentService().resolveCodeActionRequests.get()
                        + " code action(s), and " + file.getName() + " has the text '"
                        + LSPIJUtils.getDocument(file).getText() + "'",
                List.of(LanguageServerBundle.message(reasonKey, LSPIJUtils.toUriAsString(file))), hints);
    }

    /** Returns the text of a hint, without its HTML. */
    private static @NotNull String textOf(@NotNull JComponent component) {
        String text = component instanceof HintUtil.HintLabel label ? label.getText() : component.toString();
        return StringUtil.removeHtmlTags(text, true).replaceAll("\\s+", " ").trim();
    }

    /**
     * Opens the file in an editor, as a user does, and waits until its language server has received its didOpen.
     * The editor connects the file asynchronously, so its servers are asked for here too, which connects it if the
     * editor hasn't yet. Neither wait dispatches events.
     */
    private void openInEditor(VirtualFile file) throws Exception {
        var opened = new CompletableFuture<DidOpenTextDocumentParams>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setDidOpenCallback(opened,
                params -> params.getTextDocument().getUri().endsWith("/" + file.getName()));
        FileEditorManager.getInstance(myFixture.getProject()).openFile(file, true);
        var psiFile = PsiManager.getInstance(myFixture.getProject()).findFile(file);
        try {
            LanguageServiceAccessor.getInstance(myFixture.getProject())
                    .getLanguageServers(psiFile, null, null).get(30, TimeUnit.SECONDS);
            opened.get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new AssertionError("the language server didn't receive the didOpen of " + file.getName(), e);
        }
        assertTrue(isOpenInTheServer(file));
    }

    private boolean isOpenInTheServer(VirtualFile file) {
        return MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().stream()
                .anyMatch(notification -> notification.open()
                        && notification.uri().getPath().endsWith("/" + file.getName()));
    }

    private void type(String text) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), "Typing", null,
                () -> document().insertString(document().getTextLength(), text));
    }

    private void resolveTo(String insertion) {
        MockLanguageServer.INSTANCE.setResolvedCodeAction(resolved(insertion));
    }

    /** Returns the resolved code action, whose edit inserts the given text at the start of the file. */
    private CodeAction resolved(String insertion) {
        return resolved(myFixture.getFile().getVirtualFile(), insertion);
    }

    /** Returns the resolved code action, whose edit inserts the given text at the start of the given file. */
    private static CodeAction resolved(VirtualFile file, String insertion) {
        var resolved = new CodeAction(TITLE);
        resolved.setEdit(new WorkspaceEdit(Map.of(LSPIJUtils.toUriAsString(file),
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 0)), insertion)))));
        return resolved;
    }

    private Document document() {
        return myFixture.getEditor().getDocument();
    }
}
