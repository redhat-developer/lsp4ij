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
package com.redhat.devtools.lsp4ij.features.typeHierarchy;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.EditorHintFixture;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TypeHierarchyItem;
import org.eclipse.lsp4j.TypeHierarchyPrepareParams;
import org.eclipse.lsp4j.TypeHierarchyRegistrationOptions;
import org.eclipse.lsp4j.TypeHierarchySupertypesParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Go to Super (Ctrl+U) goes from the type at the caret to its supertypes, which the language server gives with
 * 'typeHierarchy/supertypes' for the items of 'textDocument/prepareTypeHierarchy' at the caret (#652).
 */
public class GoToSuperTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = """
            class Base
            class Derived extends Base
            """;
    private static final Range BASE = new Range(new Position(0, 6), new Position(0, 10));
    private static final Range DERIVED = new Range(new Position(1, 6), new Position(1, 13));

    // The names of the types whose supertypes the language server was asked for
    private final List<String> supertypesOf = new CopyOnWriteArrayList<>();
    private EditorHintFixture hints;
    private PsiFile file;

    public GoToSuperTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        hints = new EditorHintFixture(getTestRootDisposable());
    }

    public void testGoesToTheSupertypeOfTheTypeAtTheCaret() throws Exception {
        open(List.of(BASE), true);

        goToSuper();

        PlatformTestUtil.waitWithEventsDispatching("the caret goes to the name of the supertype",
                () -> myFixture.getEditor().getCaretModel().getOffset() == TEXT.indexOf("Base"), 10);
        assertEquals(List.of("Derived"), supertypesOf);
    }

    public void testATypeWithoutSupertypesShowsAHint() throws Exception {
        open(List.of(), true);

        goToSuper();

        PlatformTestUtil.waitWithEventsDispatching("a hint says that there is no supertype",
                () -> hints.getCurrentHintText() != null, 10);
        assertTrue(hints.getCurrentHintText(), hints.getCurrentHintText().contains("No Supertype found."));
        assertEquals(List.of("Derived"), supertypesOf);
    }

    public void testGoToSuperIsNotAvailableWithoutTypeHierarchy() throws Exception {
        open(List.of(BASE), false);

        assertFalse(new LSPGoToSuperHandler().isValidFor(myFixture.getEditor(), file));
    }

    private void goToSuper() {
        myFixture.performEditorAction(IdeActions.ACTION_GOTO_SUPER);
        PlatformTestUtil.waitWithEventsDispatching("the language server is asked for the supertypes",
                () -> !supertypesOf.isEmpty(), 10);
    }

    /**
     * Opens the file with the caret on "Derived", with a language server which gives the type at the caret, Derived,
     * and the given ranges of the file as its supertypes, all named "Base".
     */
    private void open(@NotNull List<Range> supertypes, boolean typeHierarchy) throws Exception {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            if (!typeHierarchy) {
                capabilities.setTypeHierarchyProvider((Either<Boolean, TypeHierarchyRegistrationOptions>) null);
            }
            return capabilities;
        });
        MockLanguageServer.INSTANCE.setTextDocumentService(new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<TypeHierarchyItem>> prepareTypeHierarchy(TypeHierarchyPrepareParams params) {
                String uri = params.getTextDocument().getUri();
                return CompletableFuture.completedFuture(List.of(
                        new TypeHierarchyItem("Derived", SymbolKind.Class, uri, DERIVED, DERIVED)));
            }

            @Override
            public CompletableFuture<List<TypeHierarchyItem>> typeHierarchySupertypes(TypeHierarchySupertypesParams params) {
                supertypesOf.add(params.getItem().getName());
                String uri = params.getItem().getUri();
                return CompletableFuture.completedFuture(supertypes.stream()
                        .map(range -> new TypeHierarchyItem("Base", SymbolKind.Class, uri, range, range))
                        .toList());
            }
        });
        file = myFixture.configureByText("main.foo", TEXT.replace("class Derived", "class Der<caret>ived"));
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS);
        // Let the new editor take its size, which would otherwise hide a hint shown before it (HIDE_BY_SCROLLING)
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }
}
