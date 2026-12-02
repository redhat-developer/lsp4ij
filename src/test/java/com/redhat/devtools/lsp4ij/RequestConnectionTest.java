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
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingStrategyBase;
import com.redhat.devtools.lsp4ij.features.implementation.LSPImplementationParams;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.usages.LSPUsageSupport;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.eclipse.lsp4j.DocumentLinkOptions;
import org.eclipse.lsp4j.DocumentLinkParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SymbolKind;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TypeHierarchyItem;
import org.eclipse.lsp4j.TypeHierarchySubtypesParams;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A request about a file that no editor shows, as Find Usages from the Project view, doesn't keep the file connected
 * for good (#2341): Find Usages, Go to Implementation and the document links connect it for the time of the request
 * only, the requests of a hierarchy about an item that a language server gave don't connect its file, and the end of
 * the indexing refreshes only the files that an editor shows.
 */
public class RequestConnectionTest extends LSPCodeInsightFixtureTestCase {

    private static final Position START = new Position(0, 0);

    public RequestConnectionTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setReferencesProvider(true);
            capabilities.setImplementationProvider(true);
            capabilities.setDocumentLinkProvider(new DocumentLinkOptions());
            capabilities.setTypeHierarchyProvider(true);
            return capabilities;
        });
    }

    public void testFindUsagesConnectsAFileThatNoEditorShowsForTheRequestOnly() throws Exception {
        keepTheLanguageServerRunning();
        var file = myFixture.addFileToProject("usages.ts", "const value=1;");

        waitFor(new LSPUsageSupport(file).getFeatureData(new LSPUsageSupport.LSPUsageSupportParams(START)));

        assertConnectedForTheRequestOnly("usages.ts");
    }

    public void testFindUsagesKeepsAFileThatAnEditorShowsConnected() throws Exception {
        var file = keepTheLanguageServerRunning();

        waitFor(new LSPUsageSupport(file).getFeatureData(new LSPUsageSupport.LSPUsageSupportParams(START)));
        waitForTheEventsPostedBefore();

        assertEquals(List.of("didOpen"), openCloseNotificationsOf("main.ts"));
    }

    public void testGoToImplementationConnectsAFileThatNoEditorShowsForTheRequestOnly() throws Exception {
        keepTheLanguageServerRunning();
        var file = myFixture.addFileToProject("implementations.ts", "const value=1;");

        waitFor(ReadAction.compute(() -> LSPFileSupport.getSupport(file).getImplementationSupport())
                .getAnsweredImplementations(new LSPImplementationParams(new TextDocumentIdentifier(), START, 0)));

        assertConnectedForTheRequestOnly("implementations.ts");
    }

    public void testTheDocumentLinksOfAFileThatNoEditorShowsConnectItForTheRequestOnly() throws Exception {
        keepTheLanguageServerRunning();
        // As Inspect Code asks for them
        var file = myFixture.addFileToProject("links.ts", "const value=1;");

        waitFor(ReadAction.compute(() -> LSPFileSupport.getSupport(file).getDocumentLinkSupport())
                .getDocumentLinks(new DocumentLinkParams(new TextDocumentIdentifier())));

        assertConnectedForTheRequestOnly("links.ts");
    }

    public void testTheSubtypesOfAnItemAreAskedWithoutConnectingItsFile() throws Exception {
        keepTheLanguageServerRunning();
        // A node of a type hierarchy, in a file that no editor shows, which is expanded
        var file = myFixture.addFileToProject("types.ts", "class A {}");
        var range = new Range(START, START);
        var item = new TypeHierarchyItem("A", SymbolKind.Class, LSPIJUtils.toUriAsString(file), range, range, null);

        var subtypes = waitFor(ReadAction.compute(() -> LSPFileSupport.getSupport(file).getTypeHierarchySubtypesSupport())
                .getTypeHierarchySubtypes(new TypeHierarchySubtypesParams(item)));

        assertEquals("the running language server answers", 2, subtypes.size());
        waitForTheEventsPostedBefore();
        assertEmpty(openCloseNotificationsOf("types.ts"));
    }

    public void testTheEndOfTheIndexingConnectsOnlyTheFilesThatAnEditorShows() throws Exception {
        keepTheLanguageServerRunning();
        // A preview shows the file, which no feature has connected yet, and no editor shows the other one
        var shown = myFixture.addFileToProject("shown.ts", "const shown=1;");
        var notShown = myFixture.addFileToProject("notShown.ts", "const notShown=1;");
        var preview = EditorFactory.getInstance().createViewer(
                Objects.requireNonNull(LSPIJUtils.getDocument(shown.getVirtualFile())), getProject(), EditorKind.PREVIEW);
        try {
            // Features ask about both files while the project indexes, as Find Usages from the Project view about the
            // one that no editor shows
            DumbModeTestUtils.runInDumbModeSynchronously(getProject(), () -> {
                assertEquals(ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(shown));
                assertEquals(ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(notShown));
            });
            var shownOpened = new CompletableFuture<DidOpenTextDocumentParams>();
            MockLanguageServer.INSTANCE.getTextDocumentService().setDidOpenCallback(shownOpened,
                    params -> params.getTextDocument().getUri().endsWith("/shown.ts"));

            // The end of the indexing refreshes the files that the features asked about
            var strategy = new ProjectIndexingStrategyBase() {
                void indexingEnded() {
                    onFinishedDumbIndexing(getProject());
                }
            };
            strategy.indexingEnded();

            PlatformTestUtil.waitWithEventsDispatching("the end of the indexing must connect the file that the preview shows",
                    shownOpened::isDone, IN_MEMORY_TIMEOUT_SECONDS);
            // A request which the language server answers after any didOpen that the refresh sent with that of the shown
            // file. Not one of the LSP support of the file, whose requests the refresh of its features cancels
            waitFor(new LSPUsageSupport(shown).getFeatureData(new LSPUsageSupport.LSPUsageSupportParams(START)));
            assertEmpty(openCloseNotificationsOf("notShown.ts"));
        } finally {
            EditorFactory.getInstance().releaseEditor(preview);
        }
    }

    /**
     * Opens a file in the editor of the fixture and connects it, so that the language server runs, and doesn't stop
     * when the files of a test disconnect.
     */
    private @NotNull PsiFile keepTheLanguageServerRunning() throws Exception {
        var file = myFixture.configureByText("main.ts", "const main=1;");
        waitFor(LanguageServiceAccessor.getInstance(getProject()).getLanguageServers(file, null, null));
        return file;
    }

    private void assertConnectedForTheRequestOnly(@NotNull String fileName) {
        PlatformTestUtil.waitWithEventsDispatching(fileName + " must be connected for the request, and disconnected once it ends",
                () -> openCloseNotificationsOf(fileName).equals(List.of("didOpen", "didClose")), IN_MEMORY_TIMEOUT_SECONDS);
    }

    /**
     * Waits until the EDT has run what was posted to it before, as the end of the connection of a request.
     */
    private static void waitForTheEventsPostedBefore() {
        var dispatched = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> dispatched.set(true), ModalityState.any());
        PlatformTestUtil.waitWithEventsDispatching("the EDT must run the events posted before", dispatched::get,
                IN_MEMORY_TIMEOUT_SECONDS);
    }

    private static <T> T waitFor(@NotNull CompletableFuture<T> future) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the language server must answer", future::isDone, IN_MEMORY_TIMEOUT_SECONDS);
        return future.get(1, TimeUnit.SECONDS);
    }

    /**
     * The didOpen and didClose notifications of the file that the language server read, in their order.
     */
    private static List<String> openCloseNotificationsOf(@NotNull String fileName) {
        return MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().stream()
                .filter(notification -> notification.uri().getPath().endsWith("/" + fileName))
                .map(notification -> notification.open() ? "didOpen" : "didClose")
                .toList();
    }

    private Project getProject() {
        return myFixture.getProject();
    }
}
