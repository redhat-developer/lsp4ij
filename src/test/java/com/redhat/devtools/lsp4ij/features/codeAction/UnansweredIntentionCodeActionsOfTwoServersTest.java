/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.ActionUiKind;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.actionSystem.ex.AnActionListener;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.TestFixtureBuilder;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionAction0;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionTriggerKind;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * When one of the language servers of a file doesn't answer an intention's textDocument/codeAction request, as it finds
 * its content modified, the next check of the intentions sends the request again to that language server only, and
 * keeps the answers of the others, for the same caret and text: they aren't asked again, and an error that one of them
 * answered with isn't reported again (#2825).
 */
public class UnansweredIntentionCodeActionsOfTwoServersTest extends UsefulTestCase {

    // Only ends a hang: a check waits for the answers of the mock language servers, which come at once
    private static final long HANG_SECONDS = 60;

    private LSPCodeInsightTestFixture myFixture;
    private final List<CodeActionServerDefinition> definitions = new ArrayList<>();

    public void testOnlyTheServerWhichDidNotAnswerIsAskedAgain() throws Exception {
        var alpha = add("test-code-action-alpha", "Alpha");
        var beta = add("test-code-action-beta", "Beta");
        var file = configure();
        answerWith(beta, ResponseErrorCode.ContentModified);

        assertEquals(List.of("Alpha action"), actionsToShow(file));
        assertEquals(1, requests(alpha));
        assertEquals(1, requests(beta));

        assertEquals(List.of("Alpha action", "Beta action"), actionsToShow(file));
        assertEquals("The answer of the server which answered is kept", 1, requests(alpha));
        assertEquals(2, requests(beta));

        assertEquals(List.of("Alpha action", "Beta action"), actionsToShow(file));
        assertEquals(1, requests(alpha));
        assertEquals(2, requests(beta));
    }

    public void testAnErrorOfAServerIsNotAskedForAgainWhenTheOtherDidNotAnswer() throws Exception {
        var alpha = add("test-code-action-alpha", "Alpha");
        var beta = add("test-code-action-beta", "Beta");
        var file = configure();
        answerWith(alpha, ResponseErrorCode.InternalError);
        answerWith(beta, ResponseErrorCode.ContentModified);

        assertEquals(List.of(), actionsToShow(file));

        assertEquals(List.of("Beta action"), actionsToShow(file));
        assertEquals("The error, which was reported, isn't asked for, nor reported, again", 1, requests(alpha));
        assertEquals(2, requests(beta));
    }

    public void testAllTheServersAreAskedAgainOnceTheTextChanged() throws Exception {
        var alpha = add("test-code-action-alpha", "Alpha");
        var beta = add("test-code-action-beta", "Beta");
        var file = configure();
        answerWith(beta, ResponseErrorCode.ContentModified);
        assertEquals(List.of("Alpha action"), actionsToShow(file));

        // After the caret, which stays where it is. The highlighting commits the document before it checks the
        // intentions.
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            var document = myFixture.getEditor().getDocument();
            document.insertString(document.getTextLength(), " ");
            PsiDocumentManager.getInstance(myFixture.getProject()).commitDocument(document);
        });

        assertEquals(List.of("Alpha action", "Beta action"), actionsToShow(file));
        assertEquals("The answer was given for another text", 2, requests(alpha));
        assertEquals(2, requests(beta));
    }

    public void testAllTheServersAreAskedAgainOnceTheCaretMoved() throws Exception {
        var alpha = add("test-code-action-alpha", "Alpha");
        var beta = add("test-code-action-beta", "Beta");
        var file = configure();
        answerWith(beta, ResponseErrorCode.ContentModified);
        assertEquals(List.of("Alpha action"), actionsToShow(file));

        myFixture.getEditor().getCaretModel().moveToOffset(myFixture.getEditor().getCaretModel().getOffset() + 1);

        assertEquals(List.of("Alpha action", "Beta action"), actionsToShow(file));
        assertEquals("The answer was given for another caret", 2, requests(alpha));
        assertEquals(2, requests(beta));
    }

    public void testTheFirstIntentionAloneSendsTheRequestAgainToTheServerWhichDidNotAnswer() throws Exception {
        var alpha = add("test-code-action-alpha", "Alpha");
        var beta = add("test-code-action-beta", "Beta");
        var file = configure();
        answerWith(beta, ResponseErrorCode.ContentModified);
        assertTrue(check(file));

        assertTrue(check(file));

        assertEquals(1, requests(alpha));
        assertEquals(2, requests(beta));
    }

    public void testShowContextActionsAsksAllTheServersAgainWithTheTriggerKindInvoked() throws Exception {
        var alpha = add("test-code-action-alpha", "Alpha");
        var beta = add("test-code-action-beta", "Beta");
        var file = configure();
        answerWith(beta, ResponseErrorCode.ContentModified);
        assertEquals(List.of("Alpha action"), actionsToShow(file));

        // The user asks for the code actions at the caret (#2824)
        var action = ActionManager.getInstance().getAction(IdeActions.ACTION_SHOW_INTENTION_ACTIONS);
        var event = AnActionEvent.createEvent(action,
                SimpleDataContext.getSimpleContext(CommonDataKeys.EDITOR, myFixture.getEditor()),
                null, ActionPlaces.KEYBOARD_SHORTCUT, ActionUiKind.NONE, null);
        ApplicationManager.getApplication().getMessageBus().syncPublisher(AnActionListener.TOPIC)
                .beforeActionPerformed(action, event);

        assertEquals(List.of("Alpha action", "Beta action"), actionsToShow(file));
        assertEquals("The answer to the automatic request is there, and the server is asked again", 2, requests(alpha));
        assertEquals(2, requests(beta));
        assertEquals(CodeActionTriggerKind.Invoked,
                alpha.getServer().getTextDocumentService().lastCodeActionParams.getContext().getTriggerKind());
        assertEquals(CodeActionTriggerKind.Invoked,
                beta.getServer().getTextDocumentService().lastCodeActionParams.getContext().getTriggerKind());
    }

    /**
     * Opens a file which both language servers support, with the caret on a word, and waits for them to start.
     */
    private PsiFile configure() throws Exception {
        var file = myFixture.configureByText("main.foo", "a w<caret>ord");
        var servers = LanguageServiceAccessor.getInstance(file.getProject())
                .getLanguageServers(file, null, null)
                .get(HANG_SECONDS, TimeUnit.SECONDS);
        assertSize(definitions.size(), servers);
        return file;
    }

    /**
     * Returns true if the first intention is available at the caret, as a check of the intentions off the EDT finds it.
     */
    private boolean check(@NotNull PsiFile file) throws Exception {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        new LSPIntentionAction0().isAvailable(myFixture.getProject(), myFixture.getEditor(), file)))
                .get(HANG_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Returns the texts of the code actions of the language servers which IntelliJ shows at the caret, sorted, from a
     * check of all the intentions off the EDT.
     */
    private List<String> actionsToShow(@NotNull PsiFile file) throws Exception {
        return ApplicationManager.getApplication()
                .executeOnPooledThread(() -> ReadAction.compute(() ->
                        ShowIntentionsPass.getActionsToShow(myFixture.getEditor(), file)
                                .intentionsToShow
                                .stream()
                                .map(descriptor -> descriptor.getAction().getText())
                                .filter(text -> text.endsWith(" action"))
                                .sorted()
                                .toList()))
                .get(HANG_SECONDS, TimeUnit.SECONDS);
    }

    private static void answerWith(@NotNull CodeActionServerDefinition definition, @NotNull ResponseErrorCode code) {
        definition.getServer().getTextDocumentService()
                .answerCodeActionsWith(new ResponseError(code, code.name(), null));
    }

    private static int requests(@NotNull CodeActionServerDefinition definition) {
        return definition.getServer().getTextDocumentService().codeActionRequests.get();
    }

    private @NotNull CodeActionServerDefinition add(@NotNull String id, @NotNull String name) {
        var definition = new CodeActionServerDefinition(id, name);
        definitions.add(definition);
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        return definition;
    }

    /**
     * A language server with the given name, which has a refactoring named after it.
     */
    private static class CodeActionServerDefinition extends MockLanguageServerDefinition {

        private final @NotNull String name;
        private final @NotNull MockLanguageServer server;

        CodeActionServerDefinition(@NotNull String id, @NotNull String name) {
            super(id, false);
            this.name = name;
            this.server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            CodeAction refactoring = new CodeAction(name + " action");
            refactoring.setKind(CodeActionKind.RefactorInline);
            server.setCodeActions(List.of(Either.forRight(refactoring)));
        }

        @Override
        public @NotNull String getDisplayName() {
            return name;
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull MockLanguageServer getServer() {
            return server;
        }
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestFixtureBuilder<IdeaProjectTestFixture> projectBuilder =
                IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName());
        myFixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(projectBuilder.getFixture());
        myFixture.setUp();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var definition : definitions) {
                definition.getServer().waitBeforeTearDown();
                LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), definition);
            }
            myFixture.tearDown();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            myFixture = null;
            definitions.clear();
            super.tearDown();
        }
    }
}
