/*******************************************************************************
 * Copyright (c) 2020 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerEvent;
import com.intellij.openapi.fileEditor.FileEditorManagerListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManagerListener;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Manages the connection between open editor files and Language Servers:
 * <ul>
 *   <li>Starts Language Servers when a supported file becomes active in the editor.</li>
 *   <li>Releases resources when a file is closed.</li>
 *   <li>Properly stops Language Servers when the project is closed ({@link ProjectClosingListener}).</li>
 * </ul>
 * <p>
 * It is declared as a project listener, so the platform delivers it the editor events of a project from the start,
 * including the selection of the editors reopened when the project opens.
 */
public class ConnectDocumentToLanguageServerSetupParticipant implements FileEditorManagerListener {

    private static final Key<AtomicInteger> EDITOR_CLOSES = Key.create("lsp4ij.editorCloses");

    // Coalesces the disposals of the LSP support of a file
    private static final Object DISPOSE_FILE_SUPPORT = new Object();

    /**
     * Returns how many times the last editor of the file has closed. Each close disconnects the file, so a connection
     * asked for before a close must not connect the file after it.
     */
    static int getEditorCloses(@NotNull VirtualFile file) {
        var closes = file.getUserData(EDITOR_CLOSES);
        return closes != null ? closes.get() : 0;
    }

    /**
     * Counts a close of the last editor of the file, before the close disconnects the file.
     */
    static void countEditorClose(@NotNull VirtualFile file) {
        file.putUserDataIfAbsent(EDITOR_CLOSES, new AtomicInteger()).incrementAndGet();
    }

    /**
     * The name of the platform's marker of a file whose editor closes to open again in another window or tab group.
     */
    private static final String CLOSING_TO_REOPEN = "CLOSING_TO_REOPEN";

    // The platform's marker, once found
    private static volatile Key<?> closingToReopen;

    /**
     * Returns true if the platform closes an editor of the file only to open the file again in another window or tab
     * group: a tab dragged into another window, a detached one included, or moved to the opposite tab group. The file
     * can be in no editor between the close and the open, which can follow later, as a drop into a detached window
     * opens the file in a coroutine. The file stays open, so such a close neither disconnects it nor counts as a close
     * of its last editor.
     * <p>
     * The platform marks the file with its key {@code CLOSING_TO_REOPEN}, which has no public field in 2024.2:
     * {@code FileEditorManagerImpl.CLOSING_TO_REOPEN} is internal on every supported version, and the public
     * {@code FileEditorManagerKeys.CLOSING_TO_REOPEN}, from 2024.3, is missing in 2024.2 (#2274). So the key is found
     * by its name, the same in all of them, which is a workaround: once the minimum version has
     * {@code FileEditorManagerKeys}, this reads it instead. The key exists once the platform's editor manager is
     * loaded, before any editor closes, and is kept once found.
     */
    @SuppressWarnings("deprecation")
    static boolean isClosingToReopen(@NotNull VirtualFile file) {
        Key<?> key = closingToReopen;
        if (key == null) {
            key = Key.findKeyByName(CLOSING_TO_REOPEN);
            if (key == null) {
                // The platform's editor manager isn't loaded, as with the editor manager of a test: no file is marked
                return false;
            }
            closingToReopen = key;
        }
        return Boolean.TRUE.equals(file.getUserData(key));
    }

    /**
     * Connects the file of a selected tab to its language servers. The connection is released once it is made, as a
     * request's is: an editor that shows the file then keeps it connected, and a file whose tab closed meanwhile is
     * disconnected again, since the close's disconnection has already happened.
     */
    private static void connectToLanguageServer(@NotNull PsiFile psiFile, @NotNull Project project) {
        var connection = new DocumentConnectionScope();
        LanguageServiceAccessor.getInstance(project)
                .getLanguageServersForScope(psiFile, null, null, connection)
                .whenComplete((servers, error) -> connection.close());
    }

    @Override
    public void fileOpened(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
        // Do not send textDocument/didOpen here:
        // this method is also called when a file is opened in the background (tab not visible).
        // To optimize performance, Language Servers are only started when the editor tab becomes active.
    }

    @Override
    public void selectionChanged(@NotNull FileEditorManagerEvent event) {
        VirtualFile file = event.getNewFile();
        if (file == null) {
            return;
        }
        var project = event.getManager().getProject();

        // Don't start Language Servers if the project is being disposed/closed
        if (project.isDisposed()) {
            return;
        }

        // Since file-to-server matching requires a read action,
        // and Language Server startup may be expensive,
        // schedule the connection asynchronously after indexing is finished.
        // Note: selectionChanged is always called on EDT, so we move getPsiFile()
        // and isFileSupported() calls off EDT to avoid slow operation violations.
        ProjectIndexingManager
                .waitForIndexingAll()
                .thenAccept(unused -> {
                    // Double-check project is still valid after async operations
                    if (project.isDisposed()) {
                        return;
                    }
                    // Execute in non-blocking ReadAction since getPsiFile and connectToLanguageServer require it
                    ReadAction.nonBlocking(() -> {
                                if (project.isDisposed()) {
                                    return null;
                                }
                                if (!FileEditorManager.getInstance(project).isFileOpen(file)) {
                                    // The tab was closed before this ran, and its file has no editor to connect for
                                    return null;
                                }
                                PsiFile psiFile = LSPIJUtils.getPsiFile(file, project);
                                if (psiFile == null || LanguageServiceAccessor.getInstance(project).isConnected(file)) {
                                    // No PsiFile available, or the file is already connected to a Language Server. A
                                    // file with an LSP support may not be: a request about a file that no editor
                                    // showed connects it for its own time only, or not at all (#2341)
                                    return null;
                                }
                                connectToLanguageServer(psiFile, project);
                                return null;
                            })
                            .expireWhen(() -> project.isDisposed())
                            .submit(AppExecutorUtil.getAppExecutorService());
                });
    }

    @Override
    public void fileClosed(@NotNull FileEditorManager source, @NotNull VirtualFile file) {
        if (!source.isFileOpen(file) && !isClosingToReopen(file)) {
            // Counted here, as a language server that is still starting has no file listener to count it
            countEditorClose(file);
        }
        disposeFileSupport(file, source.getProject());
    }

    /**
     * Disposes the LSP support of the given file, as when its last editor has closed: the next editor of the file
     * connects it again, which a file with an LSP support is taken to be already ({@link #selectionChanged}).
     */
    static void disposeFileSupport(@NotNull VirtualFile file, @NotNull Project project) {
        if (project.isDisposed()) {
            return;
        }
        ReadAction.nonBlocking(() -> {
                    if (project.isDisposed()) {
                        return null;
                    }
                    PsiFile psiFile = LSPIJUtils.getPsiFile(file, project);
                    if (psiFile != null && LSPFileSupport.hasSupport(psiFile)) {
                        LSPFileSupport.getSupport(psiFile).dispose();
                    }
                    return null;
                })
                .coalesceBy(DISPOSE_FILE_SUPPORT, file, project)
                .expireWhen(() -> project.isDisposed())
                .submit(AppExecutorUtil.getAppExecutorService());
    }

    /**
     * Stops the active Language Servers of a project when it is closed.
     */
    public static class ProjectClosingListener implements ProjectManagerListener {

        @Override
        public void projectClosing(@NotNull Project project) {
            // Stop active Language Servers and clean up resources before the project is closed.
            LanguageServerLifecycleManager.getInstance(project).dispose();
            LanguageServiceAccessor.getInstance(project).projectClosing(project);
        }
    }
}
