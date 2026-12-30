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
package com.redhat.devtools.lsp4ij.features.signatureHelp;

import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.utils.parameterInfo.MockCreateParameterInfoContext;
import com.intellij.testFramework.utils.parameterInfo.MockUpdateParameterInfoContext;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPSignatureHelpFeature;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedSignatureHelpFeature;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.SignatureHelp;
import org.eclipse.lsp4j.SignatureHelpParams;
import org.eclipse.lsp4j.SignatureInformation;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Predicate;

/**
 * Parameter Info asks a language server which needs no index also while IntelliJ indexes (#867).
 */
public class ParameterInfoWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int BOUND_SECONDS = 30;

    // The signature of each language server
    private static final String FIRST = "greet(name)";
    private static final String SECOND = "greet(first, last)";

    // The signatures of the language servers which were asked
    private final Queue<String> asked = new ConcurrentLinkedQueue<>();
    // What the language server of the fixture says
    private volatile Predicate<PsiFile> enabledWhileIndexing = file -> false;
    private volatile boolean enabled = true;
    private volatile boolean servesNeedsAnIndex;

    public ParameterInfoWhileIndexingTest() {
        super("*.foo", "*.first");
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        return new MockLanguageServerDefinition(clientConfigurable, true) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                var clientFeatures = new LSPClientFeatures() {
                    @Override
                    public boolean isEnabled(@NotNull VirtualFile file) {
                        if (servesNeedsAnIndex && DumbService.isDumb(getProject())) {
                            throw IndexNotReadyException.create();
                        }
                        return super.isEnabled(file);
                    }
                };
                return clientFeatures.setSignatureHelpFeature(new LSPSignatureHelpFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return enabledWhileIndexing.test(file);
                    }

                    @Override
                    public boolean isEnabled(@NotNull PsiFile file) {
                        return enabled;
                    }
                });
            }
        };
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setTextDocumentService(answering(FIRST));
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

        assertFalse(new LSPSignatureHelpFeature().isEnabledWhileIndexing(file));
        assertTrue(new UserDefinedSignatureHelpFeature().isEnabledWhileIndexing(file));
        assertInstanceOf(new MockLanguageServerDefinition(true, false).createClientFeatures().getSignatureHelpFeature(),
                UserDefinedSignatureHelpFeature.class);
    }

    public void testTheActionAsksALanguageServerWhichNeedsNoIndex() {
        enabledWhileIndexing = file -> true;
        open("test.foo", 1);

        whileIndexing(() -> {
            myFixture.performEditorAction("ParameterInfo");
            PlatformTestUtil.waitWithEventsDispatching("the language server is asked", () -> !asked.isEmpty(),
                    BOUND_SECONDS);
        });
    }

    public void testTheSignaturesShowWhileTheIdeIndexes() {
        enabledWhileIndexing = file -> true;
        var file = open("test.foo", 1);

        whileIndexing(() -> {
            var context = new MockCreateParameterInfoContext(myFixture.getEditor(), file);
            var handler = new LSPParameterInfoHandler();
            var element = handler.findElementForParameterInfo(context);
            assertNotNull(element);
            handler.showParameterInfo(element, context);
            PlatformTestUtil.waitWithEventsDispatching("the signatures show", () -> context.getItemsToShow() != null,
                    BOUND_SECONDS);
            assertEquals(FIRST, ((SignatureInformation) context.getItemsToShow()[0]).getLabel());
        });
    }

    public void testAnOpenPopupFollowsTheTextWhileTheIdeIndexes() {
        enabledWhileIndexing = file -> true;
        var file = open("test.foo", 1);

        whileIndexing(() -> assertNotNull(findElementForUpdating(file)));
    }

    public void testAnotherLanguageServerIsAskedOnceTheIdeHasIndexed() {
        var file = open("test.foo", 1);

        whileIndexing(() -> {
            assertNull(new LSPParameterInfoHandler().findElementForParameterInfo(
                    new MockCreateParameterInfoContext(myFixture.getEditor(), file)));
            // A popup which was open when the indexing started closes
            assertNull(findElementForUpdating(file));
            assertAsks(file);
        });
        assertAsks(file, FIRST);
    }

    public void testASignatureHelpWhichIsTurnedOffStaysOff() {
        enabledWhileIndexing = file -> true;
        enabled = false;
        var file = open("test.foo", 1);

        whileIndexing(() -> assertAsks(file));
        assertAsks(file);
    }

    public void testOnlyTheLanguageServerWhichNeedsNoIndexIsAsked() {
        withASecondLanguageServer(file -> true, () -> {
            var file = open("test.foo", 2);

            whileIndexing(() -> assertAsks(file, SECOND));
        });
    }

    public void testAPluginWhichNeedsAnIndexToTellLeavesTheSignaturesToTheOtherLanguageServer() {
        enabledWhileIndexing = file -> {
            throw IndexNotReadyException.create();
        };
        withASecondLanguageServer(file -> true, () -> {
            var file = open("test.foo", 2);

            whileIndexing(() -> assertAsks(file, SECOND));
        });
    }

    public void testALanguageServerWhichDoesNotRunIsNotStarted() {
        enabledWhileIndexing = file -> true;
        // No editor shows it, so nothing but its signature help can start its language servers
        var file = myFixture.addFileToProject("test.foo", "greet()");
        withASecondLanguageServer(file2 -> true, () -> {
            open("other.first", 1);

            whileIndexing(() -> assertAsks(file, FIRST));
            assertEquals(List.of(FIRST), runningServers());
        });
    }

    /**
     * As a character which triggers the popup asks, whatever the order of the language servers.
     */
    public void testAPluginWhichNeedsAnIndexToTellWhetherItServesAFileLeavesATypedCharacterToTheOtherLanguageServer() {
        withASecondLanguageServer(file -> true, () -> {
            var file = open("test.foo", 2);
            var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());
            servesNeedsAnIndex = true;

            whileIndexing(() -> {
                assertTrue(accessor.hasAny(file, server -> true));
                // Which asks each of them
                assertFalse(accessor.hasAny(file, server -> false));
            });
        });
    }

    /**
     * Asserts that the language servers with the given signatures, and no other, are asked for those of the file.
     */
    private void assertAsks(@NotNull PsiFile file, String @NotNull ... signatures) {
        asked.clear();
        var support = LSPFileSupport.getSupport(file).getSignatureHelpSupport();
        support.cancel();
        var help = support.getSignatureHelp(new SignatureHelpParams(new TextDocumentIdentifier(), new Position(0, 6)));
        PlatformTestUtil.waitWithEventsDispatching("the signature help is answered", help::isDone, BOUND_SECONDS);
        assertEquals(List.of(signatures), List.copyOf(asked));
        assertEquals(signatures.length > 0, help.getNow(null) != null);
    }

    private LSPSignatureHelperPsiElement findElementForUpdating(@NotNull PsiFile file) {
        return new LSPParameterInfoHandler().findElementForUpdatingParameterInfo(
                new MockUpdateParameterInfoContext(myFixture.getEditor(), file));
    }

    private @NotNull List<String> runningServers() {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().stream()
                .filter(server -> server.getServerStatus() != ServerStatus.none)
                .map(server -> server.getServerDefinition().getId().equals("second") ? SECOND : FIRST)
                .toList();
    }

    /**
     * Runs the given test with a second language server of the same files.
     */
    private void withASecondLanguageServer(@NotNull Predicate<PsiFile> whileIndexing, @NotNull Runnable test) {
        var project = myFixture.getProject();
        var definition = new MockLanguageServerDefinition("second", false) {
            @Override
            public @NotNull LSPClientFeatures createClientFeatures() {
                return super.createClientFeatures().setSignatureHelpFeature(new LSPSignatureHelpFeature() {
                    @Override
                    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
                        return whileIndexing.test(file);
                    }
                });
            }
        };
        definition.getServer().setTextDocumentService(answering(SECOND));
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null)));
        try {
            test.run();
        } finally {
            registry.removeServerDefinition(project, definition);
        }
    }

    private @NotNull MockTextDocumentService answering(@NotNull String signature) {
        return new MockTextDocumentService(CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<SignatureHelp> signatureHelp(SignatureHelpParams params) {
                asked.add(signature);
                return CompletableFuture.completedFuture(
                        new SignatureHelp(List.of(new SignatureInformation(signature)), 0, 0));
            }
        };
    }

    private @NotNull PsiFile open(@NotNull String fileName, int servers) {
        var file = myFixture.configureByText(fileName, "greet(<caret>)");
        assertSize(servers, awaitLanguageServers(file));
        return file;
    }

    private void whileIndexing(@NotNull Runnable test) {
        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), test::run);
        waitUntilIndexingEnds(myFixture.getProject());
    }
}
