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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.intellij.codeInsight.daemon.impl.ShowIntentionsPass;
import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.codeInsight.intention.IntentionActionDelegate;
import com.intellij.codeInsight.intention.PriorityAction;
import com.intellij.codeInsight.intention.impl.CachedIntentions;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeActionFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeActionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionKindDocumentation;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionRegistrationOptions;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.DocumentFilter;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The documentation that a language server gives for a kind of code actions ({@code CodeActionOptions.documentation},
 * LSP 3.18) is shown after the code actions of that kind, or of a sub-kind of it, as a "Learn more" entry which
 * executes its command: at most one entry for the code actions of a language server, as LSP says.
 */
public class CodeActionDocumentationTest extends LSPCodeActionFixtureTestCase {

    private static final String REWRITE = "Rewrite as arrow function";
    private static final String EXTRACT = "Extract function";
    private static final String INLINE = "Inline variable";
    private static final String QUICK_FIX = "Add missing import";

    private static final String REFACTORINGS = "Learn more about refactorings";
    private static final String EXTRACTIONS = "Learn more about extractions";
    private static final String QUICK_FIXES = "Learn more about quick fixes";
    private static final String SOURCE_ACTIONS = "Learn more about source actions";

    public CodeActionDocumentationTest() {
        super("*.learn");
    }

    public void testTheDocumentationOfTheKindOfACodeActionIsShownAfterItAndExecutesItsCommand() throws Exception {
        documentation(documentation(CodeActionKind.Refactor, REFACTORINGS, "refactorings"));
        var actions = assertCodeActions("test.learn", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          { "title": "%s", "kind": "refactor.rewrite.arrow" }
                        ]""".formatted(REWRITE),
                REWRITE, REFACTORINGS);

        // Listed after the code actions, though its text sorts before theirs
        assertEquals(List.of(REWRITE, REFACTORINGS), titlesInIntentionPopup(REWRITE, REFACTORINGS));
        var learnMore = assertFindIntentionByText(REFACTORINGS, actions);
        var action = (LSPLazyCodeActionIntentionAction) IntentionActionDelegate.unwrap(learnMore);
        assertEquals(PriorityAction.Priority.LOW, action.getPriority());
        assertEquals("Code action documentation", action.getFamilyName());

        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), REFACTORINGS, null,
                () -> learnMore.invoke(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()));
        var executed = MockLanguageServer.INSTANCE.getWorkspaceService().getExecutedCommand();
        PlatformTestUtil.waitWithEventsDispatching("the documentation command must be executed", executed::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(MockLanguageServer.SUPPORTED_COMMAND_ID, executed.get().getCommand());
        assertEquals(List.of(new JsonPrimitive("refactorings")), executed.get().getArguments());
    }

    public void testOnlyTheMostSpecificDocumentationOfTheFirstDocumentedCodeActionIsShown() {
        documentation(
                documentation(CodeActionKind.Refactor, REFACTORINGS, "refactorings"),
                documentation(CodeActionKind.RefactorExtract, EXTRACTIONS, "extractions"));
        var actions = assertCodeActions("test.learn", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          { "title": "%s", "kind": "refactor.extract.function" },
                          { "title": "%s", "kind": "refactor.inline" }
                        ]""".formatted(EXTRACT, INLINE),
                EXTRACT, INLINE, EXTRACTIONS);

        assertSameElements(availableTexts(actions), EXTRACT, INLINE, EXTRACTIONS);
    }

    public void testTheDocumentationOfAnotherKindIsNotShown() {
        // Only a whole segment makes a kind the parent of another one: refactor.ex doesn't contain refactor.extract
        documentation(
                documentation(CodeActionKind.Source, SOURCE_ACTIONS, "source"),
                documentation("refactor.ex", EXTRACTIONS, "extractions"));
        var actions = assertCodeActions("test.learn", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          { "title": "%s", "kind": "refactor.extract" }
                        ]""".formatted(EXTRACT),
                EXTRACT);

        assertSameElements(availableTexts(actions), EXTRACT);
    }

    public void testTheDocumentationOfQuickFixesIsShownWithTheQuickFixesOfADiagnostic() {
        documentation(documentation(CodeActionKind.QuickFix, QUICK_FIXES, "quickfixes"));
        String diagnostic = """
                {
                  "range": { "start": { "line": 0, "character": 0 }, "end": { "line": 0, "character": 5 } },
                  "severity": 1,
                  "message": "Cannot find name 'world'"
                }""";
        var actions = assertCodeActions("test.learn", IntentionActionKind.QUICK_FIX_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          { "title": "%s", "kind": "quickfix", "diagnostics": [ %s ] }
                        ]""".formatted(QUICK_FIX, diagnostic),
                QUICK_FIX, QUICK_FIXES);

        assertSameElements(availableTexts(actions), QUICK_FIX, QUICK_FIXES);
    }

    public void testACommandWithoutTitleIsNamedByItsKindAndAMalformedEntryIsIgnored() {
        var withoutTitle = documentation(CodeActionKind.Refactor, null, "refactorings");
        var withoutCommand = new CodeActionKindDocumentation();
        withoutCommand.setKind(CodeActionKind.RefactorExtract);
        var withoutKind = new CodeActionKindDocumentation();
        withoutKind.setCommand(new Command(EXTRACTIONS, MockLanguageServer.SUPPORTED_COMMAND_ID));
        documentation(withoutCommand, withoutKind, withoutTitle);
        var actions = assertCodeActions("test.learn", IntentionActionKind.INTENTION_ONLY, "wor<caret>ld",
                // language=JSON
                """
                        [
                          { "title": "%s", "kind": "refactor.extract" }
                        ]""".formatted(EXTRACT),
                EXTRACT, "Learn more about refactor");

        assertSameElements(availableTexts(actions), EXTRACT, "Learn more about refactor");
    }

    public void testTheDocumentationOfACodeActionRegistrationIsShown() throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCodeActionProvider((Either<Boolean, CodeActionOptions>) null);
            return capabilities;
        });
        PsiFile file = myFixture.configureByText("test.learn", "world");
        LSPCodeActionFeature feature = codeActionFeature(file);
        var extract = new CodeAction(EXTRACT);
        extract.setKind("refactor.extract.function");
        List<Either<Command, CodeAction>> codeActions = List.of(Either.forRight(extract));
        assertNull("without documentation, no entry must be shown", feature.getDocumentation(codeActions));

        register(documentation(CodeActionKind.RefactorExtract, EXTRACTIONS, "extractions"));
        PlatformTestUtil.waitWithEventsDispatching("the registration must be applied",
                () -> feature.getDocumentation(codeActions) != null, IN_MEMORY_TIMEOUT_SECONDS);

        Command command = feature.getDocumentation(codeActions);
        assertEquals(EXTRACTIONS, command.getTitle());
        assertEquals(MockLanguageServer.SUPPORTED_COMMAND_ID, command.getCommand());
    }

    /**
     * Makes the mock language server give the given documentation in its code action options.
     */
    private static void documentation(CodeActionKindDocumentation... documentation) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var codeActionOptions = new CodeActionOptions();
            codeActionOptions.setResolveProvider(Boolean.TRUE);
            codeActionOptions.setDocumentation(Arrays.asList(documentation));
            capabilities.setCodeActionProvider(codeActionOptions);
            return capabilities;
        });
    }

    private static CodeActionKindDocumentation documentation(@NotNull String kind,
                                                             String title,
                                                             @NotNull String argument) {
        var command = new Command();
        if (title != null) {
            // A language server can leave the title out, though LSP says that a command has one
            command.setTitle(title);
        }
        command.setCommand(MockLanguageServer.SUPPORTED_COMMAND_ID);
        command.setArguments(List.of(argument));
        var documentation = new CodeActionKindDocumentation();
        documentation.setKind(kind);
        documentation.setCommand(command);
        return documentation;
    }

    /**
     * Registers textDocument/codeAction for the files of the test with the given documentation, which LSP4J's
     * {@link CodeActionRegistrationOptions} doesn't have.
     */
    private static void register(@NotNull CodeActionKindDocumentation documentation) throws Exception {
        var options = new CodeActionRegistrationOptions();
        options.setDocumentSelector(List.of(new DocumentFilter(null, null, Either.forLeft("**/test.learn"))));
        JsonObject json = JSONUtils.getLsp4jGson().toJsonTree(options).getAsJsonObject();
        JsonArray entries = new JsonArray();
        entries.add(JSONUtils.getLsp4jGson().toJsonTree(documentation));
        json.add("documentation", entries);
        var registration = new Registration("documented", "textDocument/codeAction", json);
        var registered = MockLanguageServer.INSTANCE.getRemoteProxies().get(0)
                .registerCapability(new RegistrationParams(List.of(registration)));
        PlatformTestUtil.waitWithEventsDispatching("the client must answer the registration", registered::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        registered.get();
    }

    private LSPCodeActionFeature codeActionFeature(@NotNull PsiFile file) throws Exception {
        return LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .get(0)
                .getClientFeatures()
                .getCodeActionFeature();
    }

    /**
     * Returns the texts of the given actions of LSP4IJ which are available.
     */
    private List<String> availableTexts(@NotNull List<IntentionAction> actions) {
        return actions.stream()
                .filter(action -> IntentionActionDelegate.unwrap(action) instanceof LSPLazyCodeActionIntentionAction)
                .filter(action ->
                        action.isAvailable(myFixture.getProject(), myFixture.getEditor(), myFixture.getFile()))
                .map(IntentionAction::getText)
                .toList();
    }

    /** Returns the given titles, in the order in which the Alt+Enter popup lists them. */
    private List<String> titlesInIntentionPopup(String... titles) {
        UIUtil.dispatchAllInvocationEvents();
        var intentions = ShowIntentionsPass.getActionsToShow(myFixture.getEditor(), myFixture.getFile());
        var shown = List.of(titles);
        return CachedIntentions
                .createAndUpdateActions(myFixture.getProject(), myFixture.getFile(), myFixture.getEditor(), intentions)
                .getAllActions()
                .stream()
                .map(action -> action.getText())
                .filter(shown::contains)
                .toList();
    }
}
