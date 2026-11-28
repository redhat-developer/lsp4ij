/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService.OpenCloseNotification;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;

import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * The document of a deleted file, which is closed whether or not an editor has the file open (#2335).
 */
public class DeletedFileDocumentTest extends LSPCodeInsightFixtureTestCase {

    public DeletedFileDocumentTest() {
        super("*.ts");
    }

    public void testTheDocumentOfADeletedFileThatNoEditorHasOpenIsClosed() throws Exception {
        PsiFile file = myFixture.addFileToProject("noEditor.ts", "const value=1;");
        var wrapper = connect(file);
        URI uri = wrapper.toUri(file.getVirtualFile());
        assertFalse(FileEditorManager.getInstance(myFixture.getProject()).isFileOpen(file.getVirtualFile()));

        delete(file.getVirtualFile());

        awaitClosed(wrapper, uri);
    }

    public void testTheDocumentOfADeletedFileWithAnEditorIsClosed() throws Exception {
        PsiFile file = myFixture.addFileToProject("withEditor.ts", "const value=1;");
        FileEditorManager.getInstance(myFixture.getProject()).openFile(file.getVirtualFile(), false);
        var wrapper = connect(file);
        URI uri = wrapper.toUri(file.getVirtualFile());

        delete(file.getVirtualFile());

        awaitClosed(wrapper, uri);
    }

    public void testTheDocumentsOfTheFilesOfADeletedDirectoryAreClosed() throws Exception {
        PsiFile file = myFixture.addFileToProject("deleted/nested/inDirectory.ts", "const value=1;");
        var wrapper = connect(file);
        URI uri = wrapper.toUri(file.getVirtualFile());
        VirtualFile directory = file.getVirtualFile().getParent().getParent();

        delete(directory);

        awaitClosed(wrapper, uri);
    }

    public void testANewFileAtTheUrlOfADeletedOneIsConnectedWithItsOwnText() throws Exception {
        PsiFile file = myFixture.addFileToProject("recreated.ts", "const deleted=1;");
        var wrapper = connect(file);
        URI uri = wrapper.toUri(file.getVirtualFile());
        VirtualFile parent = file.getVirtualFile().getParent();
        delete(file.getVirtualFile());
        awaitClosed(wrapper, uri);

        VirtualFile created = WriteAction.computeAndWait(() -> {
            VirtualFile newFile = parent.createChildData(this, "recreated.ts");
            VfsUtil.saveText(newFile, "const created=2;");
            return newFile;
        });
        PsiFile createdPsi = PsiManager.getInstance(myFixture.getProject()).findFile(created);
        assertNotNull(createdPsi);
        var opened = new CompletableFuture<DidOpenTextDocumentParams>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setDidOpenCallback(opened);
        var createdWrapper = connect(createdPsi);

        var document = createdWrapper.getOpenedDocument(uri);
        assertNotNull(document);
        assertEquals(created, document.getFile());
        assertEquals("const created=2;", opened.get(10, TimeUnit.SECONDS).getTextDocument().getText());
    }

    public void testALanguageServerWhoseLastDocumentIsDeletedStops() throws Exception {
        PsiFile file = myFixture.addFileToProject("last.ts", "const value=1;");
        var wrapper = connect(file);
        URI uri = wrapper.toUri(file.getVirtualFile());

        delete(file.getVirtualFile());

        awaitClosed(wrapper, uri);
        // As when the last editor of a document closes, the language server then follows its idle-stop policy, which
        // stops it at once in tests
        PlatformTestUtil.waitWithEventsDispatching("the language server without a document must stop",
                () -> !wrapper.isActive(), 10);
    }

    public void testAConnectionThatWaitsForTheLanguageServerAsItsFileIsDeletedLeavesTheFileDisconnected() throws Exception {
        var wrapper = connect(myFixture.addFileToProject("first.ts", "const first=1;"));
        var stopped = wrapper.stop();
        PlatformTestUtil.waitWithEventsDispatching("the language server must stop", stopped::isDone, 10);
        PsiFile file = myFixture.addFileToProject("deletedAsItConnects.ts", "const value=1;");
        URI uri = wrapper.toUri(file.getVirtualFile());
        var notifications = MockLanguageServer.INSTANCE.getNotifications();
        int initializes = Collections.frequency(notifications, "initialize");

        var initialize = MockLanguageServer.INSTANCE.holdInitialize();
        CompletableFuture<List<LanguageServerItem>> servers;
        try {
            servers = ReadAction.compute(() -> LanguageServiceAccessor.getInstance(myFixture.getProject())
                    .getLanguageServers(file, null, null));
            // The connection waits for the initialize of the language server that it started
            PlatformTestUtil.waitWithEventsDispatching("the connection must start the language server",
                    () -> Collections.frequency(notifications, "initialize") > initializes, 10);
            delete(file.getVirtualFile());
        } finally {
            initialize.complete(null);
        }

        servers.get(10, TimeUnit.SECONDS);
        assertNull("the deleted file must not be connected", wrapper.getOpenedDocument(uri));
    }

    /**
     * Connects the given file to its language server, and waits until the language server has read its didOpen.
     */
    private LanguageServerWrapper connect(PsiFile file) throws Exception {
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS).get(0).getServerWrapper();
        var opened = new OpenCloseNotification(true, wrapper.toUri(file.getVirtualFile()));
        PlatformTestUtil.waitWithEventsDispatching("the language server must read the didOpen of the file",
                () -> MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().contains(opened), 10);
        return wrapper;
    }

    private void delete(VirtualFile file) throws Exception {
        WriteAction.runAndWait(() -> file.delete(this));
    }

    /**
     * Waits until the document with the given URI is disconnected and the language server has read its didClose.
     */
    private static void awaitClosed(LanguageServerWrapper wrapper, URI uri) {
        var closed = new OpenCloseNotification(false, uri);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the document of the deleted file must be closed; the server read "
                        + MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications(),
                () -> wrapper.getOpenedDocument(uri) == null
                        && MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().contains(closed), 10);
    }
}
