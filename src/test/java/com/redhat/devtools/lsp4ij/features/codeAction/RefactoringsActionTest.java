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

import com.intellij.codeInsight.hint.EditorHintListener;
import com.intellij.codeInsight.hint.HintUtil;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.Presentation;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.ui.popup.util.BaseListPopupStep;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.HintHint;
import com.intellij.ui.LightweightHint;
import com.intellij.ui.UiInterceptors;
import com.intellij.ui.popup.list.ListPopupImpl;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeActionFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionDisabled;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.CodeActionTriggerKind;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The entry of the Refactor menu asks the language server for its refactorings once the user chooses it, shows them by
 * their kind, and applies the one which the user chooses (#196).
 */
public class RefactoringsActionTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "a = <selection>1 + 2</selection>;\nb = 3;\n";

    private final List<CodeActionParams> requests = new CopyOnWriteArrayList<>();
    private final List<String> hints = new CopyOnWriteArrayList<>();
    private volatile CompletableFuture<List<Either<Command, CodeAction>>> reply;
    private volatile CodeAction resolved;
    // Of a plugin, or null for those which the language server lists
    private volatile List<String> intentionKinds;

    public RefactoringsActionTest() {
        super("*.foo");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures().setCodeActionFeature(new LSPCodeActionFeature() {
                    @Override
                    public List<String> getIntentionCodeActionKinds(@NotNull PsiFile file) {
                        return intentionKinds != null ? intentionKinds : super.getIntentionCodeActionKinds(file);
                    }
                });
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        ApplicationManager.getApplication().getMessageBus().connect(getTestRootDisposable())
                .subscribe(EditorHintListener.TOPIC, new EditorHintListener() {
                    @Override
                    public void hintShown(@NotNull Editor editor, @NotNull LightweightHint hint, int flags,
                                          @NotNull HintHint hintInfo) {
                        var component = hint.getComponent();
                        hints.add(StringUtil.removeHtmlTags(component instanceof HintUtil.HintLabel label
                                ? label.getText() : component.toString(), true).trim());
                    }
                });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            UiInterceptors.clear();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheRefactoringsAreShownByTheirKind() throws Exception {
        var server = open((String[]) null);
        var overlapping = diagnostic(new Range(new Position(0, 8), new Position(0, 12)), "of the selection");
        publish(server, overlapping, diagnostic(new Range(new Position(1, 0), new Position(1, 1)), "of the next line"));
        reply(refactoring("Extract function", CodeActionKind.RefactorExtract),
                refactoring("Inline all", CodeActionKind.RefactorInline),
                refactoring("Extract constant", CodeActionKind.RefactorExtract + ".constant"),
                // Of a language server which gives more than it is asked for
                refactoring("Remove it", CodeActionKind.QuickFix),
                refactoring("Organize imports", CodeActionKind.SourceOrganizeImports),
                refactoring("Refactory", "refactory"),
                refactoring("Without a kind", null));
        assertEmpty("the menu asks no language server", requests);

        List<String> shown = new ArrayList<>();
        choose(step -> step.getValues().forEach(value -> {
            var separator = step.getSeparatorAbove(value);
            if (separator != null) {
                shown.add("-- " + separator.getText());
            }
            shown.add(step.getTextFor(value));
        }));

        assertEquals(List.of("-- Extract", "Extract function", "Extract constant", "-- Inline", "Inline all"), shown);
        assertSize(1, requests);
        var request = requests.get(0);
        assertEquals(new Range(new Position(0, 4), new Position(0, 9)), request.getRange());
        assertEquals(List.of(CodeActionKind.Refactor), request.getContext().getOnly());
        assertEquals(CodeActionTriggerKind.Invoked, request.getContext().getTriggerKind());
        assertEquals(List.of(overlapping), request.getContext().getDiagnostics());
    }

    public void testTheChosenRefactoringIsAppliedInOneStep() throws Exception {
        open((String[]) null);
        reply(withEdit("Inline all", CodeActionKind.RefactorInline, "0"),
                withEdit("Extract function", CodeActionKind.RefactorExtract, "sum()"));

        chooseByText("Extract function");

        assertEquals("a = sum();\nb = 3;\n", text());
        var fileEditor = FileEditorManager.getInstance(myFixture.getProject())
                .getSelectedEditor(myFixture.getFile().getVirtualFile());
        UndoManager.getInstance(myFixture.getProject()).undo(fileEditor);
        assertEquals("a = 1 + 2;\nb = 3;\n", text());
    }

    public void testTheEditOfARefactoringIsResolved() throws Exception {
        open((String[]) null);
        reply(refactoring("Extract function", CodeActionKind.RefactorExtract));
        resolved = withEdit("Extract function", CodeActionKind.RefactorExtract, "sum()");

        chooseByText("Extract function");

        PlatformTestUtil.waitWithEventsDispatching(() -> "The resolved edit is applied: " + text(),
                () -> text().equals("a = sum();\nb = 3;\n"), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testADisabledRefactoringSaysWhy() throws Exception {
        open((String[]) null);
        var disabled = withEdit("Extract function", CodeActionKind.RefactorExtract, "sum()");
        disabled.setDisabled(new CodeActionDisabled("Select a List<Statement>"));
        reply(disabled);

        chooseByText("Extract function (not available here)");

        assertEquals(List.of("Select a List<Statement>"), hints);
        assertEquals("a = 1 + 2;\nb = 3;\n", text());
    }

    public void testARefactoringOfATextWhichChangedIsNotApplied() throws Exception {
        open((String[]) null);
        reply(withEdit("Extract function", CodeActionKind.RefactorExtract, "sum()"));

        choose(step -> {
            WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                    () -> myFixture.getEditor().getDocument().insertString(0, "x = 0;\n"));
            step.onChosen(step.getValues().get(0), true);
            step.getFinalRunnable().run();
        });

        assertEquals(List.of(LanguageServerBundle.message("lsp.intention.code.action.unavailable")), hints);
        assertEquals("x = 0;\na = 1 + 2;\nb = 3;\n", text());
    }

    public void testARefactoringOfAnotherFileWhichChangedIsNotApplied() throws Exception {
        assertNotAppliedOnceAnotherFileChanged(false);
    }

    public void testAResolvedRefactoringOfAnotherFileWhichChangedIsNotApplied() throws Exception {
        assertNotAppliedOnceAnotherFileChanged(true);
    }

    private void assertNotAppliedOnceAnotherFileChanged(boolean resolve) throws Exception {
        open((String[]) null);
        var other = myFixture.addFileToProject("other.foo", "c = 1 + 2;\n");
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(other, null, null).get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        var ofBoth = refactoring("Extract function", CodeActionKind.RefactorExtract);
        var edits = List.of(new TextEdit(new Range(new Position(0, 4), new Position(0, 9)), "sum()"));
        ofBoth.setEdit(new WorkspaceEdit(Map.of(LSPIJUtils.toUriAsString(myFixture.getFile()), edits,
                LSPIJUtils.toUriAsString(other), edits)));
        if (resolve) {
            resolved = ofBoth;
            reply(refactoring("Extract function", CodeActionKind.RefactorExtract));
        } else {
            reply(ofBoth);
        }

        choose(step -> {
            WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                    () -> LSPIJUtils.getDocument(other.getVirtualFile()).insertString(0, "x = 0;\n"));
            step.onChosen(step.getValues().get(0), true);
            step.getFinalRunnable().run();
        });
        PlatformTestUtil.waitWithEventsDispatching("The reason shows", () -> !hints.isEmpty(),
                IN_MEMORY_TIMEOUT_SECONDS);

        assertEquals("nor the file which didn't change", "a = 1 + 2;\nb = 3;\n", text());
        assertEquals("x = 0;\nc = 1 + 2;\n", LSPIJUtils.getDocument(other.getVirtualFile()).getText());
        assertSize(1, hints);
    }

    public void testNoRefactoringsAreSaidToBeNone() throws Exception {
        open((String[]) null);
        reply(refactoring("Remove it", CodeActionKind.QuickFix));

        assertTrue(perform().isEnabledAndVisible());

        assertEquals(List.of(LanguageServerBundle.message("lsp.refactorings.none")), hints);
    }

    public void testAFailedRequestIsNotSaidToBeNone() throws Exception {
        open((String[]) null);
        reply = CompletableFuture.failedFuture(new ResponseErrorException(
                new ResponseError(ResponseErrorCode.InternalError, "Cannot compute the code actions", null)));

        assertTrue(perform().isEnabledAndVisible());

        assertSize(1, requests);
        assertEmpty(hints);
    }

    public void testTheActionIsHiddenWithoutRefactorings() throws Exception {
        open(CodeActionKind.QuickFix, CodeActionKind.Source);
        assertFalse("a language server without refactorings", perform().isVisible());

        myFixture.configureByText("main.txt", TEXT);
        assertFalse("a file without a language server", perform().isVisible());
        assertEmpty(requests);
    }

    public void testTheActionIsShownForAKindOfRefactorings() throws Exception {
        open(CodeActionKind.QuickFix, CodeActionKind.RefactorInline);
        reply();

        assertTrue(perform().isEnabledAndVisible());
        assertSize(1, requests);
        assertEquals(List.of(CodeActionKind.RefactorInline), requests.get(0).getContext().getOnly());
    }

    public void testAPluginNarrowsTheKindsOfTheRefactorings() throws Exception {
        intentionKinds = List.of(CodeActionKind.RefactorInline, CodeActionKind.Source);
        open((String[]) null);
        reply(refactoring("Extract function", CodeActionKind.RefactorExtract),
                refactoring("Inline all", CodeActionKind.RefactorInline));

        choose(step -> assertEquals(List.of("Inline all"), step.getValues().stream().map(step::getTextFor).toList()));

        assertEquals(List.of(CodeActionKind.RefactorInline), requests.get(0).getContext().getOnly());
    }

    /**
     * Opens a file whose language server lists the given kinds of code actions, or none for null.
     */
    private @NotNull LanguageServerItem open(String... kinds) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var options = kinds != null ? new CodeActionOptions(Arrays.asList(kinds)) : new CodeActionOptions();
            options.setResolveProvider(Boolean.TRUE);
            capabilities.setCodeActionProvider(options);
            return capabilities;
        });
        var service = new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<Either<Command, CodeAction>>> codeAction(CodeActionParams params) {
                if (params.getContext().getTriggerKind() != CodeActionTriggerKind.Invoked) {
                    // Of the light bulb
                    return CompletableFuture.completedFuture(List.of());
                }
                requests.add(params);
                return reply;
            }

            @Override
            public CompletableFuture<CodeAction> resolveCodeAction(CodeAction unresolved) {
                return CompletableFuture.completedFuture(resolved);
            }
        };
        MockLanguageServer.INSTANCE.setTextDocumentService(service);
        var file = myFixture.configureByText("main.foo", TEXT);
        var servers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null).get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        // The first change of the visible area of the new editor comes in a later event, and would hide a hint
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        return servers.get(0);
    }

    private void reply(CodeAction... codeActions) {
        reply = CompletableFuture.completedFuture(Arrays.stream(codeActions)
                .map(Either::<Command, CodeAction>forRight)
                .toList());
    }

    private static @NotNull CodeAction refactoring(@NotNull String title, String kind) {
        var codeAction = new CodeAction(title);
        codeAction.setKind(kind);
        return codeAction;
    }

    private @NotNull CodeAction withEdit(@NotNull String title, @NotNull String kind, @NotNull String newText) {
        var codeAction = refactoring(title, kind);
        codeAction.setEdit(new WorkspaceEdit(Map.of(LSPIJUtils.toUriAsString(myFixture.getFile()),
                List.of(new TextEdit(new Range(new Position(0, 4), new Position(0, 9)), newText)))));
        return codeAction;
    }

    private static @NotNull Diagnostic diagnostic(@NotNull Range range, @NotNull String message) {
        return new Diagnostic(range, message);
    }

    private void publish(@NotNull LanguageServerItem server, Diagnostic... diagnostics) {
        var uri = LSPIJUtils.toUri(myFixture.getFile());
        MockLanguageServer.INSTANCE.getRemoteProxies().get(0)
                .publishDiagnostics(new PublishDiagnosticsParams(uri.toString(), List.of(diagnostics)));
        PlatformTestUtil.waitWithEventsDispatching("The diagnostics are there", () -> {
            var document = server.getServerWrapper().getOpenedDocument(uri);
            return document != null && document.getDiagnostics().size() == diagnostics.length;
        }, IN_MEMORY_TIMEOUT_SECONDS);
    }

    private @NotNull Presentation perform() {
        var presentation = myFixture.testAction(ActionManager.getInstance().getAction("LSP.Refactorings"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        return presentation;
    }

    /**
     * Performs the action, and gives the step of the popup which it shows to the given consumer.
     */
    private void choose(@NotNull Consumer<BaseListPopupStep<Object>> popup) {
        List<BaseListPopupStep<Object>> shown = new ArrayList<>();
        UiInterceptors.register(new UiInterceptors.UiInterceptor<>(ListPopupImpl.class) {
            @Override
            @SuppressWarnings("unchecked")
            protected void doIntercept(@NotNull ListPopupImpl listPopup) {
                shown.add((BaseListPopupStep<Object>) listPopup.getListStep());
            }
        });
        assertTrue(perform().isEnabledAndVisible());
        assertSize(1, shown);
        popup.accept(shown.get(0));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private void chooseByText(@NotNull String text) {
        choose(step -> {
            var chosen = step.getValues().stream().filter(value -> text.equals(step.getTextFor(value))).toList();
            assertSize(1, chosen);
            step.onChosen(chosen.get(0), true);
            step.getFinalRunnable().run();
        });
    }

    private @NotNull String text() {
        return myFixture.getEditor().getDocument().getText();
    }
}
