/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.OpenedDocument;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.HoverParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;

/**
 * Tests the public API with which a plugin reaches the opened documents of its language server, on
 * {@link LSPClientFeatures} and on {@link LanguageServerItem}, and sends their pending edits before a request of its
 * own.
 */
public class ClientOpenedDocumentsTest extends LSPCodeInsightFixtureTestCase {

    public ClientOpenedDocumentsTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The messages that the language server reads, from this test only
        MockLanguageServer.reset();
    }

    public void testAnOpenedFileGivesTheDocumentOfTheLanguageServer() {
        var file = myFixture.configureByText("main.foo", "main");
        var item = connect(file);
        var wrapper = item.getServerWrapper();
        var uri = wrapper.toUri(file.getVirtualFile());
        var expected = wrapper.getOpenedDocument(uri);
        assertNotNull(expected);
        var features = item.getClientFeatures();

        assertSame(expected, features.getOpenedDocument(file.getVirtualFile()));
        assertSame(expected, features.getOpenedDocument(uri));
        assertSame(expected, item.getOpenedDocument(file.getVirtualFile()));
        assertSame(expected, item.getOpenedDocument(uri));
        assertEquals(file.getVirtualFile(), expected.getFile());
        var synchronizer = expected.getSynchronizer();
        assertNotNull(synchronizer);
        assertSame(myFixture.getEditor().getDocument(), synchronizer.getDocument());
    }

    public void testAFileThatIsNotOpenedGivesNoDocument() {
        var item = connect(myFixture.configureByText("main.foo", "main"));
        var other = myFixture.addFileToProject("other.foo", "other").getVirtualFile();
        var wrapper = item.getServerWrapper();
        var uri = wrapper.toUri(other);
        var features = item.getClientFeatures();

        assertNull(features.getOpenedDocument(other));
        assertNull(features.getOpenedDocument(uri));
        assertNull(item.getOpenedDocument(other));
        assertNull(item.getOpenedDocument(uri));
        // Looking the document up doesn't connect the file
        assertFalse(wrapper.isConnectedTo(uri));
        assertEquals(Set.of(myFixture.getFile().getVirtualFile()), files(features.getOpenedDocuments()));
    }

    public void testAClosedFileHasNoDocument() {
        var kept = myFixture.configureByText("kept.foo", "kept").getVirtualFile();
        connect(myFixture.getFile());
        var closed = myFixture.configureByText("closed.foo", "closed").getVirtualFile();
        var item = connect(myFixture.getFile());
        var features = item.getClientFeatures();
        var document = features.getOpenedDocument(closed);
        assertNotNull(document);
        var documentsOfTheFeatures = features.getOpenedDocuments();
        var documentsOfTheItem = item.getOpenedDocuments();

        close(closed, item);

        assertNull(features.getOpenedDocument(closed));
        assertNull(features.getOpenedDocument(item.getServerWrapper().toUri(closed)));
        assertNull(item.getOpenedDocument(closed));
        assertEquals(Set.of(kept), files(features.getOpenedDocuments()));
        assertEquals(Set.of(kept), files(item.getOpenedDocuments()));
        // The snapshots taken before the close still have it
        assertTrue(documentsOfTheFeatures.contains(document));
        assertTrue(documentsOfTheItem.contains(document));
    }

    public void testTheOpenedDocumentsAreThoseOfTheOpenedFiles() {
        var first = myFixture.configureByText("first.foo", "first").getVirtualFile();
        connect(myFixture.getFile());
        var second = myFixture.configureByText("second.foo", "second").getVirtualFile();
        var item = connect(myFixture.getFile());
        var expected = Set.copyOf(item.getServerWrapper().getOpenedDocuments());
        assertEquals(Set.of(first, second), files(expected));
        var features = item.getClientFeatures();

        var documentsOfTheFeatures = features.getOpenedDocuments();
        var documentsOfTheItem = item.getOpenedDocuments();

        assertEquals(expected.size(), documentsOfTheFeatures.size());
        assertEquals(expected, Set.copyOf(documentsOfTheFeatures));
        assertEquals(expected.size(), documentsOfTheItem.size());
        assertEquals(expected, Set.copyOf(documentsOfTheItem));
        assertThrows(UnsupportedOperationException.class, documentsOfTheFeatures::clear);
        assertThrows(UnsupportedOperationException.class, documentsOfTheItem::clear);
    }

    /**
     * Edits the document while the language server's dispatcher still holds an earlier notification, so the didChange
     * of the edit waits behind it, then sends a hover once {@code getDidOpenFuture().thenCompose(server ->
     * flushPendingChanges())} completes, and checks that the language server reads the hover after the didChange.
     */
    public void testARequestSentAfterTheFlushSeesTheLatestEdit() throws Exception {
        var file = myFixture.configureByText("main.foo", "");
        var item = connect(file);
        var document = item.getClientFeatures().getOpenedDocument(file.getVirtualFile());
        assertNotNull(document);
        var synchronizer = document.getSynchronizer();
        assertNotNull(synchronizer);
        var uri = item.getServerWrapper().toUriString(file.getVirtualFile());
        var dispatcherFree = new CompletableFuture<Void>();
        item.getServerWrapper().sendNotification(server -> {
            dispatcherFree.join();
            return server;
        });
        try {
            type("a");

            var hover = synchronizer.getDidOpenFuture()
                    .thenCompose(server -> synchronizer.flushPendingChanges().thenApply(unused -> server))
                    .thenCompose(server -> server.getTextDocumentService()
                            .hover(new HoverParams(new TextDocumentIdentifier(uri), new Position(0, 1))));
            assertFalse("The hover must wait for the didChange of the edit", hover.isDone());

            dispatcherFree.complete(null);
            PlatformTestUtil.waitWithEventsDispatching("The language server must answer the hover", hover::isDone,
                    IN_MEMORY_TIMEOUT_SECONDS);
            hover.get();
        } finally {
            dispatcherFree.complete(null);
        }

        assertEquals(List.of("didChange", "hover"), received("didChange", "hover"));
        var didChanges = MockLanguageServer.INSTANCE.getDidChangeEvents();
        assertEquals(1, didChanges.size());
        assertEquals("a", didChanges.get(0).getContentChanges().get(0).getText());
        assertEquals(synchronizer.getVersion(), (int) didChanges.get(0).getTextDocument().getVersion());
    }

    /**
     * Connects the given file to its language server, and returns the language server.
     */
    private static @NotNull LanguageServerItem connect(@NotNull PsiFile file) {
        var servers = awaitLanguageServers(file);
        assertEquals(1, servers.size());
        var item = servers.get(0);
        var wrapper = item.getServerWrapper();
        assertTrue(wrapper.isConnectedTo(wrapper.toUri(file.getVirtualFile())));
        return item;
    }

    private void close(@NotNull VirtualFile file, @NotNull LanguageServerItem item) {
        var editors = FileEditorManager.getInstance(myFixture.getProject());
        editors.closeFile(file);
        // The fixture has no editor provider for this extension, so deliver the close event explicitly, as
        // FileEditorManager does in the IDE
        myFixture.getProject().getMessageBus().syncPublisher(FileEditorManagerListener.FILE_EDITOR_MANAGER)
                .fileClosed(editors, file);
        var wrapper = item.getServerWrapper();
        PlatformTestUtil.waitWithEventsDispatching("The closed editor must disconnect the file",
                () -> !wrapper.isConnectedTo(wrapper.toUri(file)), IN_MEMORY_TIMEOUT_SECONDS);
    }

    private void type(@NotNull String text) {
        var document = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                () -> document.insertString(document.getTextLength(), text));
    }

    private static @NotNull Set<VirtualFile> files(@NotNull Collection<OpenedDocument> documents) {
        return documents.stream()
                .map(OpenedDocument::getFile)
                .collect(Collectors.toSet());
    }

    private static @NotNull List<String> received(@NotNull String... kinds) {
        var wanted = List.of(kinds);
        return MockLanguageServer.INSTANCE.getNotifications().stream()
                .filter(wanted::contains)
                .toList();
    }
}
