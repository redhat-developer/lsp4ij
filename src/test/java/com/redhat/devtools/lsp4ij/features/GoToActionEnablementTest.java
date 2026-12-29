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
package com.redhat.devtools.lsp4ij.features;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPDeclarationFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPImplementationFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPReferencesFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPTypeDefinitionFeature;
import com.redhat.devtools.lsp4ij.features.declaration.LSPDeclarationParams;
import com.redhat.devtools.lsp4ij.features.implementation.LSPImplementationParams;
import com.redhat.devtools.lsp4ij.features.references.LSPReferenceParams;
import com.redhat.devtools.lsp4ij.features.typeDefinition.LSPTypeDefinitionParams;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.eclipse.lsp4j.DeclarationParams;
import org.eclipse.lsp4j.ImplementationParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TypeDefinitionParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * A plugin turns off what its language server adds to IntelliJ's own navigation, with {@code isEnabled}, and keeps the
 * actions of the {@code Go To} menu, which the user chooses, with {@code isGoToActionEnabled} (#1617).
 */
public class GoToActionEnablementTest extends LSPCodeInsightFixtureTestCase {

    private static final List<String> ACTIONS = List.of("LSP.GotoReference", "LSP.GotoDeclaration",
            "LSP.GotoImplementation", "LSP.GotoTypeDefinition");
    private static final List<String> REQUESTS = List.of("references", "declaration", "implementation",
            "typeDefinition");
    // The supports complete with null when no language server can be asked, and with an empty list when one found
    // nothing
    private static final List<List<LocationData>> NOBODY_ASKED = Arrays.asList(null, null, null, null);

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private volatile boolean enabled;
    // null for the default of the features
    private volatile @Nullable Boolean goToActionEnabled;
    private PsiFile file;

    public GoToActionEnablementTest() {
        super("*.foo");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return new LSPClientFeatures()
                        .setReferencesFeature(new LSPReferencesFeature() {
                            @Override
                            public boolean isEnabled(@NotNull PsiFile file) {
                                return enabled;
                            }

                            @Override
                            public boolean isGoToActionEnabled(@NotNull PsiFile file) {
                                return goToActionEnabled != null ? goToActionEnabled : super.isGoToActionEnabled(file);
                            }
                        })
                        .setDeclarationFeature(new LSPDeclarationFeature() {
                            @Override
                            public boolean isEnabled(@NotNull PsiFile file) {
                                return enabled;
                            }

                            @Override
                            public boolean isGoToActionEnabled(@NotNull PsiFile file) {
                                return goToActionEnabled != null ? goToActionEnabled : super.isGoToActionEnabled(file);
                            }
                        })
                        .setImplementationFeature(new LSPImplementationFeature() {
                            @Override
                            public boolean isEnabled(@NotNull PsiFile file) {
                                return enabled;
                            }

                            @Override
                            public boolean isGoToActionEnabled(@NotNull PsiFile file) {
                                return goToActionEnabled != null ? goToActionEnabled : super.isGoToActionEnabled(file);
                            }
                        })
                        .setTypeDefinitionFeature(new LSPTypeDefinitionFeature() {
                            @Override
                            public boolean isEnabled(@NotNull PsiFile file) {
                                return enabled;
                            }

                            @Override
                            public boolean isGoToActionEnabled(@NotNull PsiFile file) {
                                return goToActionEnabled != null ? goToActionEnabled : super.isGoToActionEnabled(file);
                            }
                        });
            }
        };
    }

    public void testTheActionsAskWhileTheNavigationOfTheIDEDoesNot() throws Exception {
        open(false, true);

        assertEquals("IntelliJ by itself has nobody to ask", NOBODY_ASKED, askByItself());
        for (String action : ACTIONS) {
            assertTrue(action, isEnabled(action));
            perform(action);
        }

        assertEquals("only the actions ask", REQUESTS, requests);
        assertEquals("IntelliJ by itself doesn't get the answers of the actions", NOBODY_ASKED, askByItself());
        assertEquals(REQUESTS, requests);
    }

    public void testWithoutTheNavigationOfTheIDETheActionsAreDisabledByDefault() throws Exception {
        open(false, null);

        for (String action : ACTIONS) {
            assertFalse(action + " would find nothing", isEnabled(action));
        }
    }

    public void testTheActionsTakeTheAnswersWhichTheIDEGotWhenBothAreEnabled() throws Exception {
        open(true, null);

        assertEquals(List.of(List.of(), List.of(), List.of(), List.of()), askByItself());
        assertEquals(REQUESTS, sortedRequests());
        ACTIONS.forEach(this::perform);

        assertEquals("asked once", REQUESTS, sortedRequests());
    }

    private boolean isEnabled(@NotNull String actionId) {
        var event = TestActionEvent.createTestEvent(SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, myFixture.getProject())
                .add(CommonDataKeys.PSI_FILE, file)
                .add(CommonDataKeys.EDITOR, myFixture.getEditor())
                .build());
        ActionManager.getInstance().getAction(actionId).update(event);
        return event.getPresentation().isEnabled();
    }

    private void perform(@NotNull String actionId) {
        myFixture.performEditorAction(actionId);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    /**
     * Asks for the locations at the caret as IntelliJ's own navigation does, and returns the answers in the order of
     * {@link #REQUESTS}.
     */
    private @NotNull List<List<LocationData>> askByItself() throws Exception {
        var support = LSPFileSupport.getSupport(file);
        int offset = myFixture.getCaretOffset();
        var document = new TextDocumentIdentifier();
        var position = new Position(0, offset);
        List<CompletableFuture<List<LocationData>>> futures = List.of(
                support.getReferenceSupport()
                        .getReferences(new LSPReferenceParams(document, position, offset)),
                support.getDeclarationSupport()
                        .getDeclarations(new LSPDeclarationParams(document, position, offset)),
                support.getImplementationSupport()
                        .getImplementations(new LSPImplementationParams(document, position, offset)),
                support.getTypeDefinitionSupport()
                        .getTypeDefinitions(new LSPTypeDefinitionParams(document, position, offset)));
        List<List<LocationData>> answers = new ArrayList<>();
        for (var future : futures) {
            answers.add(future.get(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
        }
        return answers;
    }

    /**
     * Returns the requests in the order of {@link #REQUESTS}: those which are sent at the same time come in any.
     */
    private @NotNull List<String> sortedRequests() {
        return requests.stream().sorted(Comparator.comparingInt(REQUESTS::indexOf)).toList();
    }

    /**
     * Opens a file whose language server supports the four requests and finds nothing, and whose plugin enables the
     * features as given.
     */
    private void open(boolean enabled, @Nullable Boolean goToActionEnabled) throws Exception {
        this.enabled = enabled;
        this.goToActionEnabled = goToActionEnabled;
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setReferencesProvider(true);
            capabilities.setDeclarationProvider(true);
            capabilities.setImplementationProvider(true);
            capabilities.setTypeDefinitionProvider(true);
            return capabilities;
        });
        var service = new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
                requests.add("references");
                return CompletableFuture.completedFuture(List.of());
            }

            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> declaration(
                    DeclarationParams params) {
                return nothing("declaration");
            }

            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> implementation(
                    ImplementationParams params) {
                return nothing("implementation");
            }

            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> typeDefinition(
                    TypeDefinitionParams params) {
                return nothing("typeDefinition");
            }
        };
        MockLanguageServer.INSTANCE.setTextDocumentService(service);
        file = myFixture.configureByText("main.foo", "f<caret>oo");
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private @NotNull CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> nothing(
            @NotNull String request) {
        requests.add(request);
        return CompletableFuture.completedFuture(Either.forLeft(List.of()));
    }
}
