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
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.UiInterceptors;
import com.intellij.ui.popup.AbstractPopup;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.AbstractLSPGoToFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPDeclarationFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPImplementationFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPReferencesFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPTypeDefinitionFeature;
import com.redhat.devtools.lsp4ij.features.declaration.LSPDeclarationParams;
import com.redhat.devtools.lsp4ij.features.implementation.LSPImplementationParams;
import com.redhat.devtools.lsp4ij.features.references.LSPGoToReferenceAction;
import com.redhat.devtools.lsp4ij.features.references.LSPReferenceParams;
import com.redhat.devtools.lsp4ij.features.typeDefinition.LSPTypeDefinitionParams;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import com.redhat.devtools.lsp4ij.usages.LSPUsageType;
import com.redhat.devtools.lsp4ij.usages.LSPUsagesManager;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.eclipse.lsp4j.DeclarationParams;
import org.eclipse.lsp4j.ImplementationParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.ReferenceParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TypeDefinitionParams;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import javax.swing.JList;
import javax.swing.KeyStroke;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * The LSP actions of the Go To menu ask a language server which needs no index also while IntelliJ indexes (#2997).
 */
public class GoToActionsWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int BOUND_SECONDS = 30;

    private static final String TEXT = "class Foo\nclass Bar\nnew F<caret>oo()";
    private static final int CARET = TEXT.indexOf("<caret>");
    private static final Range FOO = new Range(new Position(0, 6), new Position(0, 9));
    private static final Range BAR = new Range(new Position(1, 6), new Position(1, 9));
    private static final int FOO_OFFSET = 6;
    private static final int BAR_OFFSET = 16;

    private static final List<String> ACTIONS = List.of("LSP.GotoDeclaration", "LSP.GotoTypeDefinition",
            "LSP.GotoImplementation", "LSP.GotoReference");

    // The language servers which were asked
    private final Queue<String> asked = new ConcurrentLinkedQueue<>();
    // What each language server answers
    private volatile List<Range> answer = List.of(FOO);
    private volatile String uri;
    // What the language server of the fixture says
    private volatile Predicate<PsiFile> enabledWhileIndexing = file -> false;
    private volatile boolean enabled = true;

    public GoToActionsWhileIndexingTest() {
        super("*.foo", "*.first");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return withFeatures(new LSPClientFeatures(), file -> enabledWhileIndexing.test(file), file -> enabled);
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset(GoToActionsWhileIndexingTest::capabilities);
        MockLanguageServer.INSTANCE.setTextDocumentService(answering("first"));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            MockLanguageServer.reset();
        }
    }

    public void testByDefaultOnlyAUserDefinedLanguageServerIsAsked() {
        var file = open("test.foo", 1);

        assertEquals(List.of(false, false, false, false), whileIndexing(new LSPClientFeatures(), file));
        assertEquals(List.of(true, true, true, true),
                whileIndexing(new MockLanguageServerDefinition(true, false).createClientFeatures(), file));
    }

    public void testTheActionsGoToTheOnlyLocation() {
        enabledWhileIndexing = file -> true;
        open("test.foo", 1);

        for (var action : ACTIONS) {
            asked.clear();
            myFixture.getEditor().getCaretModel().moveToOffset(CARET);
            whileIndexing(() -> {
                assertTrue(action, perform(action));
                assertEquals(action, List.of("first"), List.copyOf(asked));
                assertCaretComesTo(FOO_OFFSET);
            });
        }
    }

    public void testSeveralLocationsShowInAListWhichOpensTheChosenOne() {
        enabledWhileIndexing = file -> true;
        answer = List.of(FOO, BAR);
        open("test.foo", 1);

        for (var action : ACTIONS) {
            myFixture.getEditor().getCaretModel().moveToOffset(CARET);
            var shown = new ArrayList<String>();
            whileIndexing(() -> {
                UiInterceptors.register(new UiInterceptors.UiInterceptor<>(AbstractPopup.class) {
                    @Override
                    protected void doIntercept(@NotNull AbstractPopup popup) {
                        var list = UIUtil.findComponentOfType(popup.getContent(), JList.class);
                        assertNotNull(list);
                        IntStream.range(0, list.getModel().getSize())
                                .forEach(i -> shown.add(list.getModel().getElementAt(i).toString()));
                        // Choose the second one, as Enter does
                        list.setSelectedIndex(1);
                        var enter = list.getActionForKeyStroke(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, 0));
                        assertNotNull(enter);
                        enter.actionPerformed(new ActionEvent(list, ActionEvent.ACTION_PERFORMED, null));
                    }
                });
                assertTrue(action, perform(action));
                PlatformTestUtil.waitWithEventsDispatching("the list shows for " + action, () -> !shown.isEmpty(),
                        BOUND_SECONDS);
                assertCaretComesTo(BAR_OFFSET);
            });
            assertSize(2, shown);
            assertTrue(shown.get(0), shown.get(0).contains("test.foo:1  class Foo"));
            assertTrue(shown.get(1), shown.get(1).contains("test.foo:2  class Bar"));
        }
    }

    public void testALocationWhichTwoLanguageServersGiveOpensWithoutAList() {
        enabledWhileIndexing = file -> true;
        answer = List.of(BAR);
        withASecondLanguageServer(() -> {
            open("test.foo", 2);

            whileIndexing(() -> {
                assertTrue(perform("LSP.GotoImplementation"));
                assertSameElements(asked, "first", "second");
                assertCaretComesTo(BAR_OFFSET);
            });
        });
    }

    public void testAnotherLanguageServerIsAskedOnceTheIdeHasIndexed() {
        open("test.foo", 1);

        for (var action : ACTIONS) {
            asked.clear();
            whileIndexing(() -> assertFalse(action, perform(action)));
            assertEmpty(asked);
            assertTrue(action, perform(action));
            assertEquals(action, List.of("first"), List.copyOf(asked));
        }
    }

    public void testTheLocationsOfSomeLanguageServersAreNotKeptOnceTheIdeHasIndexed() {
        withASecondLanguageServer(() -> {
            open("test.foo", 2);

            for (var action : ACTIONS) {
                asked.clear();
                myFixture.getEditor().getCaretModel().moveToOffset(CARET);
                whileIndexing(() -> {
                    assertTrue(action, perform(action));
                    assertEquals(action, List.of("second"), List.copyOf(asked));
                    assertCaretComesTo(FOO_OFFSET);
                });
                asked.clear();
                // At the same place
                myFixture.getEditor().getCaretModel().moveToOffset(CARET);
                answer = List.of();
                assertTrue(action, perform(action));
                assertSameElements(asked, "first", "second");
                answer = List.of(FOO);
            }
        });
    }

    /**
     * As when the IDE only scans the files, or another project indexes: no PSI changes then, which would drop them.
     */
    public void testTheSupportsDoNotKeepTheLocationsOfSomeLanguageServers() {
        withASecondLanguageServer(() -> {
            var support = LSPFileSupport.getSupport(open("test.foo", 2));
            var file = new TextDocumentIdentifier();
            var position = new Position(2, 5);
            var requests = List.<Function<Boolean, CompletableFuture<List<LocationData>>>>of(
                    whileIndexing -> support.getDeclarationSupport().getDeclarations(
                            new LSPDeclarationParams(file, position, CARET).ofWhileIndexing(whileIndexing)),
                    whileIndexing -> support.getTypeDefinitionSupport().getTypeDefinitions(
                            new LSPTypeDefinitionParams(file, position, CARET).ofWhileIndexing(whileIndexing)),
                    whileIndexing -> support.getImplementationSupport().getImplementations(
                            new LSPImplementationParams(file, position, CARET).ofWhileIndexing(whileIndexing)),
                    whileIndexing -> support.getReferenceSupport().getReferences(
                            new LSPReferenceParams(file, position, CARET).ofWhileIndexing(whileIndexing)));

            for (var request : requests) {
                asked.clear();
                await(request.apply(true));
                assertEquals(List.of("second"), List.copyOf(asked));
                asked.clear();
                // Another language server can have started since
                await(request.apply(true));
                assertEquals(List.of("second"), List.copyOf(asked));
                asked.clear();
                await(request.apply(false));
                assertSameElements(asked, "first", "second");
            }
        });
    }

    /**
     * As a command of a language server shows them, from a click in an editor which doesn't show any more.
     */
    public void testLocationsOfACommandShowInAListAlsoOnceTheirEditorIsHidden() {
        open("test.foo", 1);
        var editor = myFixture.getEditor();
        var click = new MouseEvent(editor.getContentComponent(), MouseEvent.MOUSE_CLICKED, 0, 0, 1, 1, 1, false);
        var server = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getStartedLanguageServers(myFixture.getFile(), null).get(0);
        var locations = Stream.of(FOO, BAR).map(range -> new LocationData(new Location(uri, range), server)).toList();
        var shown = new AtomicBoolean();
        whileIndexing(() -> {
            UiInterceptors.register(new UiInterceptors.UiInterceptor<>(AbstractPopup.class) {
                @Override
                protected void doIntercept(@NotNull AbstractPopup popup) {
                    shown.set(true);
                }
            });
            LSPUsagesManager.getInstance(myFixture.getProject()).findShowUsagesInPopup(locations,
                    LSPUsageType.References, SimpleDataContext.builder()
                            .add(CommonDataKeys.PROJECT, myFixture.getProject())
                            .add(CommonDataKeys.EDITOR, editor)
                            .build(), click);
            PlatformTestUtil.waitWithEventsDispatching("the list shows", shown::get, BOUND_SECONDS);
        });
    }

    public void testAnActionOfAPluginStillGivesItsOwnLocations() {
        var file = open("test.foo", 1);
        var editor = myFixture.getEditor();
        var asksThePlugin = new AtomicBoolean();
        var action = new LSPGoToReferenceAction() {
            @Override
            protected CompletableFuture<List<LocationData>> getLocations(@NotNull PsiFile psiFile,
                                                                         @NotNull Document document,
                                                                         @NotNull Editor editor,
                                                                         int offset) {
                asksThePlugin.set(true);
                return super.getLocations(psiFile, document, editor, offset);
            }
        };

        action.goTo(myFixture.getProject(), file, editor.getDocument(), editor, CARET,
                SimpleDataContext.getProjectContext(myFixture.getProject()));

        PlatformTestUtil.waitWithEventsDispatching("the plugin is asked", asksThePlugin::get, BOUND_SECONDS);
    }

    private static void await(@NotNull CompletableFuture<?> future) {
        PlatformTestUtil.waitWithEventsDispatching("the locations are answered", future::isDone, BOUND_SECONDS);
    }

    public void testAnActionWhichIsTurnedOffStaysOff() {
        enabledWhileIndexing = file -> true;
        enabled = false;
        open("test.foo", 1);

        whileIndexing(() -> ACTIONS.forEach(action -> assertFalse(action, perform(action))));
        assertEmpty(asked);
    }

    public void testAPluginWhichNeedsAnIndexToTellLeavesTheActionsToTheOtherLanguageServer() {
        enabledWhileIndexing = file -> {
            throw IndexNotReadyException.create();
        };
        withASecondLanguageServer(() -> {
            open("test.foo", 2);

            for (var action : ACTIONS) {
                asked.clear();
                whileIndexing(() -> assertTrue(action, perform(action)));
                assertEquals(action, List.of("second"), List.copyOf(asked));
            }
        });
    }

    public void testALanguageServerWhichDoesNotRunIsNotStarted() {
        enabledWhileIndexing = file -> true;
        withASecondLanguageServer(() -> {
            open("other.first", 1);
            var first = LanguageServiceAccessor.getInstance(myFixture.getProject());

            // The editor of a file of both opens while the IDE indexes, so that the second one waits
            whileIndexing(() -> {
                myFixture.configureByText("test.foo", TEXT);
                uri = LSPIJUtils.toUriAsString(myFixture.getFile());
                assertTrue(perform("LSP.GotoImplementation"));
                assertEquals(List.of("first"), List.copyOf(asked));
                assertSize(1, first.getStartedServers().stream()
                        .filter(server -> server.getServerStatus() != ServerStatus.none).toList());
            });
        });
    }

    private boolean perform(@NotNull String action) {
        boolean performed = myFixture.testAction(ActionManager.getInstance().getAction(action)).isEnabled();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        return performed;
    }

    private void assertCaretComesTo(int offset) {
        var editors = FileEditorManager.getInstance(myFixture.getProject());
        PlatformTestUtil.waitWithEventsDispatching("the caret comes to the location", () -> {
            var editor = editors.getSelectedTextEditor();
            return editor != null && editor.getCaretModel().getOffset() == offset;
        }, BOUND_SECONDS);
    }

    private static @NotNull List<Boolean> whileIndexing(@NotNull LSPClientFeatures features, @NotNull PsiFile file) {
        return Stream.<AbstractLSPGoToFeature>of(features.getDeclarationFeature(), features.getTypeDefinitionFeature(),
                        features.getImplementationFeature(), features.getReferencesFeature())
                .map(feature -> feature.isEnabledWhileIndexing(file))
                .toList();
    }

    private static @NotNull LSPClientFeatures withFeatures(@NotNull LSPClientFeatures features,
                                                           @NotNull Predicate<PsiFile> whileIndexing,
                                                           @NotNull Predicate<PsiFile> enabled) {
        return features
                .setDeclarationFeature(new LSPDeclarationFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return whileIndexing.test(file);
                    }

                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled.test(file);
                    }
                })
                .setTypeDefinitionFeature(new LSPTypeDefinitionFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return whileIndexing.test(file);
                    }

                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled.test(file);
                    }
                })
                .setImplementationFeature(new LSPImplementationFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return whileIndexing.test(file);
                    }

                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled.test(file);
                    }
                })
                .setReferencesFeature(new LSPReferencesFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return whileIndexing.test(file);
                    }

                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled.test(file);
                    }
                });
    }

    /**
     * Runs the given test with a second language server of the same files, which needs no index.
     */
    private void withASecondLanguageServer(@NotNull Runnable test) {
        var project = myFixture.getProject();
        var server = new MockLanguageServer(GoToActionsWhileIndexingTest::capabilities);
        server.setTextDocumentService(answering("second"));
        var definition = new MockLanguageServerDefinition("second", true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return withFeatures(super.createClientFeatures(), file -> true, file -> true);
            }

            @Override
            public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
                return new MockConnectionProvider(server);
            }

            @Override
            public @NotNull MockLanguageServer getServer() {
                return server;
            }
        };
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            test.run();
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }

    private @NotNull MockTextDocumentService answering(@NotNull String server) {
        return new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> declaration(
                    DeclarationParams params) {
                return CompletableFuture.completedFuture(Either.forLeft(locations(server)));
            }

            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> typeDefinition(
                    TypeDefinitionParams params) {
                return CompletableFuture.completedFuture(Either.forLeft(locations(server)));
            }

            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> implementation(
                    ImplementationParams params) {
                return CompletableFuture.completedFuture(Either.forLeft(locations(server)));
            }

            @Override
            public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
                return CompletableFuture.completedFuture(locations(server));
            }
        };
    }

    private @NotNull List<Location> locations(@NotNull String server) {
        asked.add(server);
        return answer.stream().map(range -> new Location(uri, range)).toList();
    }

    private static @NotNull ServerCapabilities capabilities() {
        var capabilities = MockLanguageServer.defaultServerCapabilities();
        capabilities.setDeclarationProvider(true);
        capabilities.setTypeDefinitionProvider(true);
        capabilities.setImplementationProvider(true);
        capabilities.setReferencesProvider(true);
        return capabilities;
    }

    private @NotNull PsiFile open(@NotNull String fileName, int servers) {
        var file = myFixture.configureByText(fileName, TEXT);
        uri = LSPIJUtils.toUriAsString(file);
        assertSize(servers, awaitLanguageServers(file));
        return file;
    }

    private void whileIndexing(@NotNull Runnable test) {
        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), test::run);
        waitUntilIndexingEnds(myFixture.getProject());
    }
}
