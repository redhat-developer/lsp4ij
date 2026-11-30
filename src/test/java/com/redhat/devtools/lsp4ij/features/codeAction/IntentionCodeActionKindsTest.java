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

import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeActionFeature;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionCodeActionSupport;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionContext;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.CodeActionRegistrationOptions;
import org.eclipse.lsp4j.CodeActionTriggerKind;
import org.eclipse.lsp4j.DocumentFilter;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The request for the intention actions at the caret asks only for the kinds of code actions that the language server
 * lists, other than {@code quickfix}: the intention actions leave out the quick fixes, which LSP4IJ asks for with the
 * diagnostics, in requests of their own, so the server needn't compute them again (#2306).
 */
public class IntentionCodeActionKindsTest extends LSPCodeInsightFixtureTestCase {

    public IntentionCodeActionKindsTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The mock server leaves out the code actions of the kinds that the request doesn't ask for
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring()), Either.forRight(quickFix())));
    }

    public void testTheIntentionsAskOnlyForTheListedKindsOtherThanQuickFix() throws Exception {
        listKinds(CodeActionKind.QuickFix, CodeActionKind.RefactorInline, CodeActionKind.Source);
        PsiFile file = myFixture.configureByText("test.ts", "const foo = 1;");

        assertEquals(List.of("Inline constant"), intentions(file));
        assertEquals(List.of(CodeActionKind.RefactorInline, CodeActionKind.Source), only());
    }

    public void testTheIntentionsAskForEveryKindWhenTheServerDoesNotListItsKinds() throws Exception {
        PsiFile file = myFixture.configureByText("test.ts", "const foo = 1;");

        assertEquals(List.of("Inline constant"), intentions(file));
        assertNull("the request must ask for every kind, as before", only());
    }

    public void testTheIntentionsAskForEveryKindWhenTheServerListsTheEmptyKind() throws Exception {
        // The empty kind is the one of the code actions without a kind, which no other kind asks for
        listKinds(CodeActionKind.Empty, CodeActionKind.RefactorInline);
        PsiFile file = myFixture.configureByText("test.ts", "const foo = 1;");

        assertEquals(List.of("Inline constant"), intentions(file));
        assertNull("the request must ask for every kind, as before", only());
    }

    public void testAServerWithOnlyQuickFixesIsNotAskedForTheIntentions() throws Exception {
        listKinds(CodeActionKind.QuickFix);
        PsiFile file = myFixture.configureByText("test.ts", "const foo = 1;");

        assertEquals(List.of(), intentions(file));
        assertEquals("no textDocument/codeAction request must be sent", 0, requests());
    }

    public void testTheIntentionsAskForTheKindsOfEveryRegistration() throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCodeActionProvider((Either<Boolean, CodeActionOptions>) null);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring()), Either.forRight(quickFix())));
        PsiFile file = myFixture.configureByText("test.ts", "const foo = 1;");
        LSPCodeActionFeature feature = codeActionFeature(file);
        // Neither capability nor registration: a request, which an adopter's isSupported may allow, asks for every kind
        assertNull("without capability nor registration, the request must ask for every kind",
                feature.getIntentionCodeActionKinds(file));

        // The registration of another file's kinds too: the request asks for more kinds than the file has, never fewer
        register("refactorings", "**/test.ts", CodeActionKind.RefactorInline);
        register("elsewhere", "**/other.ts", CodeActionKind.QuickFix, CodeActionKind.Source);
        PlatformTestUtil.waitWithEventsDispatching("both registrations must be applied",
                () -> Objects.equals(List.of(CodeActionKind.RefactorInline, CodeActionKind.Source),
                        feature.getIntentionCodeActionKinds(file)), IN_MEMORY_TIMEOUT_SECONDS);

        assertEquals(List.of("Inline constant"), intentions(file));
        assertEquals(List.of(CodeActionKind.RefactorInline, CodeActionKind.Source), only());

        // A registration which doesn't list its kinds may return any kind
        register("any kind", "**/test.ts");
        PlatformTestUtil.waitWithEventsDispatching("the registration without kinds must be applied",
                () -> feature.getIntentionCodeActionKinds(file) == null, IN_MEMORY_TIMEOUT_SECONDS);

        assertEquals(List.of("Inline constant"), intentions(file));
        assertNull("the request must ask for every kind", only());
    }

    /**
     * Makes the mock language server list the given kinds of code actions in its capabilities.
     */
    private static void listKinds(String... kinds) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var codeActionOptions = new CodeActionOptions(Arrays.asList(kinds));
            codeActionOptions.setResolveProvider(Boolean.TRUE);
            capabilities.setCodeActionProvider(codeActionOptions);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.setCodeActions(List.of(Either.forRight(refactoring()), Either.forRight(quickFix())));
    }

    /**
     * Returns the titles of the intention actions at the start of the file, from a support with no cached answer, as
     * {@code LSPIntentionAction} asks for them.
     */
    private static List<String> intentions(@NotNull PsiFile file) throws Exception {
        var context = new CodeActionContext(List.of());
        context.setTriggerKind(CodeActionTriggerKind.Automatic);
        var textDocument = new TextDocumentIdentifier(FileUriSupport.toString(file.getVirtualFile(), null));
        var params = new CodeActionParams(textDocument, new Range(new Position(0, 0), new Position(0, 0)), context);
        CompletableFuture<List<CodeActionData>> codeActions = new LSPIntentionCodeActionSupport(file).getCodeActions(params);
        PlatformTestUtil.waitWithEventsDispatching("the intention actions must load", codeActions::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        return codeActions.get().stream()
                .map(codeAction -> codeAction.codeAction().getRight().getTitle())
                .toList();
    }

    /**
     * Returns the kinds that the last textDocument/codeAction request asked for, null for every kind.
     */
    private static @Nullable List<String> only() {
        var params = MockLanguageServer.INSTANCE.getTextDocumentService().lastCodeActionParams;
        assertNotNull("a textDocument/codeAction request must be sent", params);
        return params.getContext().getOnly();
    }

    private static int requests() {
        return MockLanguageServer.INSTANCE.getTextDocumentService().codeActionRequests.get();
    }

    private LSPCodeActionFeature codeActionFeature(@NotNull PsiFile file) throws Exception {
        return LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS)
                .get(0)
                .getClientFeatures()
                .getCodeActionFeature();
    }

    /**
     * Registers textDocument/codeAction for the files of the given pattern, with the given kinds, or without kinds when
     * none are given.
     */
    private static void register(@NotNull String id, @NotNull String pattern, String... kinds) throws Exception {
        var options = new CodeActionRegistrationOptions(kinds.length > 0 ? Arrays.asList(kinds) : null);
        options.setDocumentSelector(List.of(new DocumentFilter(null, null, Either.forLeft(pattern))));
        var registered = MockLanguageServer.INSTANCE.getRemoteProxies().get(0)
                .registerCapability(new RegistrationParams(List.of(new Registration(id, "textDocument/codeAction", options))));
        PlatformTestUtil.waitWithEventsDispatching("the client must answer the registration", registered::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        registered.get();
    }

    private static CodeAction refactoring() {
        CodeAction refactoring = new CodeAction("Inline constant");
        refactoring.setKind(CodeActionKind.RefactorInline);
        return refactoring;
    }

    private static CodeAction quickFix() {
        CodeAction quickFix = new CodeAction("Remove unused declaration for: 'foo'");
        quickFix.setKind(CodeActionKind.QuickFix);
        return quickFix;
    }
}
