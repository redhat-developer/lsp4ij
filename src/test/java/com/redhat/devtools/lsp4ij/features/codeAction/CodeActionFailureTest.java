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
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeActionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.RenameFile;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A code action which the user chose, and which can't be applied because of its language server, says so: the language
 * server fails to resolve it, stops before it answers, can't start again, or gives nothing to apply (#3039).
 */
public class CodeActionFailureTest extends LSPCodeActionFixtureTestCase {

    private static final String TITLE = "Use List<String>";

    /** The texts of the hints shown in the editors since the test started. */
    private final List<String> hints = new CopyOnWriteArrayList<>();
    private LanguageServerItem server;

    public CodeActionFailureTest() {
        super("*.failure");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(EditorHintListener.TOPIC, new EditorHintListener() {
                    @Override
                    public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags,
                                          @NotNull HintHint hintInfo) {
                        if (hint.getComponent() instanceof HintUtil.HintLabel label) {
                            // The entities are kept: a title such as List<String> must not be HTML
                            hints.add(label.getText());
                        }
                    }
                });
    }

    public void testAnErrorOfTheResolveIsShown() {
        var intention = intention();
        resolveFailsWith(ResponseErrorCode.InternalError, "No <type> found");

        invoke(intention);

        assertHint(LanguageServerBundle.message("lsp.intention.code.action.resolve.error", TITLE, serverName(),
                "No <type> found"));
    }

    public void testAStopOfTheLanguageServerBeforeItAnswersIsShown() {
        var intention = intention();
        var wrapper = server.getServerWrapper();
        MockLanguageServer.INSTANCE.getTextDocumentService().setResolveCodeActionProcessor(codeAction -> {
            // Never answered: LSP4J doesn't complete the request when the connection closes
            ApplicationManager.getApplication().executeOnPooledThread(() -> wrapper.stop());
            return new CompletableFuture<>();
        });

        invoke(intention);

        assertHint(LanguageServerBundle.message("lsp.intention.code.action.server.stopped", TITLE, serverName()));
    }

    /**
     * The stop cancels the request, and the language server can answer that before the request ends here (#3060).
     */
    public void testTheAnswerToTheCancellationOfAStopIsShownAsTheStop() {
        var intention = intention();
        resolveFailsWith(ResponseErrorCode.RequestCancelled, "The request has been cancelled");

        invoke(intention);

        assertHint(LanguageServerBundle.message("lsp.intention.code.action.server.stopped", TITLE, serverName()));
    }

    public void testACancellationOfTheLanguageServerItselfIsShownAsItsError() {
        var intention = intention();
        resolveFailsWith(ResponseErrorCode.ServerCancelled, "Too busy");

        invoke(intention);

        assertHint(LanguageServerBundle.message("lsp.intention.code.action.resolve.error", TITLE, serverName(),
                "Too busy"));
    }

    public void testALanguageServerWhichCannotStartIsShown() {
        var intention = intention();
        var wrapper = server.getServerWrapper();
        wrapper.stopAndDisable();

        invoke(intention);

        assertHint(LanguageServerBundle.message("lsp.intention.code.action.server.stopped", TITLE, serverName()));
        assertEquals("nothing is asked", 0,
                MockLanguageServer.INSTANCE.getTextDocumentService().resolveCodeActionRequests.get());
    }

    public void testACodeActionWithNothingToApplyIsShown() {
        var intention = intention();
        MockLanguageServer.INSTANCE.getTextDocumentService().setResolveCodeActionProcessor(
                CompletableFuture::completedFuture);

        invoke(intention);

        assertHint(LanguageServerBundle.message("lsp.intention.code.action.empty", TITLE, serverName()));
    }

    public void testAnEmptyEditIsShown() {
        // Offered once: a restart of the highlighting which is late would fail the highlighting of a later round
        var intention = intention();
        for (var edit : List.of(new WorkspaceEdit(), new WorkspaceEdit(Map.of()), new WorkspaceEdit(List.of()),
                new WorkspaceEdit(Map.of("file:///test.failure", List.of())))) {
            hints.clear();
            resolveTo(edit, null);

            invoke(intention);

            assertHint(LanguageServerBundle.message("lsp.intention.code.action.empty", TITLE, serverName()));
        }
    }

    public void testAnEditWhichFailsIsShownAndItsCommandIsNotExecuted() {
        var intention = intention();
        String existing = LSPIJUtils.toUriAsString(
                myFixture.addFileToProject("existing.failure", "").getVirtualFile());
        resolveTo(new WorkspaceEdit(List.of(Either.forRight(new RenameFile(uri(), existing)))),
                new Command("Run", MockLanguageServer.SUPPORTED_COMMAND_ID));

        invoke(intention);

        PlatformTestUtil.waitWithEventsDispatching("a hint must be shown", () -> !hints.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        assertTrue(hints.toString(), hints.get(0).contains("was not fully applied"));
        assertFalse(MockLanguageServer.INSTANCE.getWorkspaceService().getExecutedCommand().isDone());
    }

    public void testACommandOfADisabledLanguageServerNamesIt() {
        intention();
        server.getServerWrapper().stopAndDisable();

        assertCommandNamesTheLanguageServer(server);
    }

    public void testACommandOfALanguageServerWhichFailsToStartNamesIt() {
        intention();

        // As in the pause after a restart which failed
        assertCommandNamesTheLanguageServer(new LanguageServerItem(server.getServer(), server.getServerWrapper()) {
            @Override
            public @NotNull CompletableFuture<LanguageServer> getInitializedServer() {
                return CompletableFuture.failedFuture(new LanguageServerException("No such program"));
            }
        });
    }

    /** Asserts that the notification for a command of the given language server, which doesn't run, names it. */
    private void assertCommandNamesTheLanguageServer(@NotNull LanguageServerItem server) {
        var notifications = new CopyOnWriteArrayList<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
        String command = MockLanguageServer.SUPPORTED_COMMAND_ID;
        assertTrue(server.supportsCommand(new Command("Run", command)));

        CommandExecutor.executeCommand(new LSPCommandContext(new Command("Run", command), myFixture.getFile(),
                LSPCommandContext.ExecutedBy.CODE_ACTION, myFixture.getEditor(), server));

        PlatformTestUtil.waitWithEventsDispatching("a notification must name the language server",
                () -> notifications.stream().anyMatch(notification -> serverName().equals(notification.getTitle())
                        && notification.getContent().contains(command)), IN_MEMORY_TIMEOUT_SECONDS);
        assertFalse(notifications.stream().anyMatch(notification -> notification.getContent().contains("null")));
    }

    /** Returns the intention of a code action without an edit, which the language server gives once it is resolved. */
    private @NotNull IntentionAction intention() {
        var codeAction = new CodeAction(TITLE);
        codeAction.setKind("refactor");
        codeAction.setData(Map.of("id", 1));
        var intention = assertFindIntentionByText(TITLE, assertCodeActions("test.failure",
                IntentionActionKind.INTENTION_ONLY, "world<caret>", List.of(codeAction), TITLE));
        server = awaitLanguageServers(myFixture.getFile()).get(0);
        return intention;
    }

    private void resolveTo(@NotNull WorkspaceEdit edit, @Nullable Command command) {
        MockLanguageServer.INSTANCE.getTextDocumentService().setResolveCodeActionProcessor(codeAction -> {
            var resolved = new CodeAction(TITLE);
            resolved.setEdit(edit);
            resolved.setCommand(command);
            return CompletableFuture.completedFuture(resolved);
        });
    }

    private static void resolveFailsWith(@NotNull ResponseErrorCode code, @NotNull String message) {
        MockLanguageServer.INSTANCE.getTextDocumentService().setResolveCodeActionProcessor(codeAction ->
                CompletableFuture.failedFuture(new ResponseErrorException(new ResponseError(code, message, null))));
    }

    private @NotNull String uri() {
        return LSPIJUtils.toUriAsString(myFixture.getFile().getVirtualFile());
    }

    private void invoke(@NotNull IntentionAction intention) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), TITLE, null,
                () -> intention.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
    }

    /** Waits for the hint of the given text, and asserts that nothing else happened in the editor. */
    private void assertHint(@NotNull String expected) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "a hint must be shown: " + hints, () -> !hints.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(1, hints.size());
        assertTrue(hints.toString(), hints.get(0).contains(
                expected.replace("<", "&lt;").replace(">", "&gt;")));
        assertEquals("world", myFixture.getEditor().getDocument().getText());
    }

    private @NotNull String serverName() {
        return server.getServerDefinition().getDisplayName();
    }
}
