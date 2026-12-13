/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction.quickfix;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionIntentionAction;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionProvider;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import com.redhat.devtools.lsp4ij.internal.PsiFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;

/**
 * This class returns 20 IJ {@link LSPLazyCodeActionIntentionAction} which does nothing. It loads the LSP code actions
 * for the given diagnostic only when user triggers the quick fixes for the diagnostic.
 *
 * @author Angelo ZERR
 */
public class LSPLazyCodeActions implements LSPLazyCodeActionProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPLazyCodeActions.class);

    private static final int NB_LAZY_CODE_ACTIONS = 20;

    // The diagnostic
    private final List<Diagnostic> diagnostics;

    // The virtual file. Kept as is rather than resolved to a PsiFile: diagnostics are published on the LSP
    // message thread, where a read action would wait for any pending write action, and a write action on the
    // EDT may itself be waiting for a response queued behind that very message.
    private final VirtualFile file;

    // The language server which has reported the diagnostic
    private final LanguageServerItem languageServer;

    // List of lazy code actions
    private final List<IntentionAction> codeActions;

    // LSP code actions request used to load code action for the diagnostic.
    private volatile CompletableFuture<List<CodeActionData>> lspCodeActionRequest = null;
    private CancellationSupport cancellationSupport;

    // The request whose code actions the EDT did not wait for, and the refresh of the file's editors once they load
    private @Nullable CompletableFuture<?> refreshedRequest;
    private @Nullable CompletableFuture<Void> refresh;

    public LSPLazyCodeActions(@NotNull List<Diagnostic> diagnostics,
                              @NotNull VirtualFile file,
                              @NotNull LanguageServerItem languageServer) {
        this.diagnostics = diagnostics;
        this.file = file;
        this.languageServer = languageServer;
        // Create 20 lazy IJ quick fixes which does nothing (IntentAction#isAvailable returns false)
        codeActions = new ArrayList<>(NB_LAZY_CODE_ACTIONS);
        for (int i = 0; i < NB_LAZY_CODE_ACTIONS; i++) {
            codeActions.add(new LSPQuickFixIntentionAction(this, i));
        }
    }

    /**
     * Returns the LSP CodeAction for the given index and null otherwise.
     *
     * @param index the code action index.
     * @return the LSP CodeAction for the given index and null otherwise.
     */
    @Override
    public @Nullable Either<CodeActionData, Boolean> getCodeActionAt(int index) {
        List<CodeActionData> codeActions = getOrLoadCodeActions();
        if (codeActions != null) {
            if (codeActions.size() > index) {
                // The LSP code actions are loaded and it matches the given index
                return Either.forLeft(codeActions.get(index));
            }
            return Either.forRight(Boolean.FALSE);
        }
        return null;
    }

    private @Nullable List<CodeActionData> getOrLoadCodeActions() {
        CompletableFuture<List<CodeActionData>> future;
        synchronized (this) {
            future = lspCodeActionRequest;
            if (future == null) {
                // Create LSP textDocument/codeAction request. Highlighting passes run in parallel: without the lock,
                // a second load cancels the first request before it is sent, and the stored request can be that
                // cancelled one. cancel() clears a retired request; other failures are kept, so that availability
                // checks do not each send a request to a failing server.
                future = loadCodeActionsFor(diagnostics);
                lspCodeActionRequest = future;
            }
        }
        if (!future.isDone() && ApplicationManager.getApplication().isDispatchThread()) {
            // The EDT never waits for the language server, which would freeze the IDE for as long as it takes. The
            // code actions are not loaded yet; the intention pass shows the quick fixes once they are.
            refreshWhenLoaded(future);
            return null;
        }
        // Wait for the LSP response, cooperating with IntelliJ's threading model.
        // See https://github.com/redhat-developer/lsp4ij/issues/1648
        try {
            awaitWithCheckCanceled(future);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return null;
        }
        if (future != lspCodeActionRequest) {
            // cancel() retired this request while it was pending. A cancelled request completes without code
            // actions, which says nothing about the available code actions, so report them as not loaded yet.
            return null;
        }
        if (isDoneNormally(future)) {
            return future.getNow(null);
        }
        return null;
    }

    /**
     * load code actions for the given diagnostic.
     *
     * @param diagnostics the LSP diagnostic.
     * @return list of Intellij {@link IntentionAction} which are used to create Intellij QuickFix.
     */
    private CompletableFuture<List<CodeActionData>> loadCodeActionsFor(@NotNull List<Diagnostic> diagnostics) {
        if (cancellationSupport != null) {
            cancellationSupport.cancel();
        }
        // Each request keeps its own cancellation: the field can hold a newer one by the time the server is ready.
        CancellationSupport requestCancellation = new CancellationSupport();
        cancellationSupport = requestCancellation;
        // The language server of its current start, without starting it again as getInitializedServer() would. Once it
        // has stopped, as for idleness when a moved file left it, the diagnostic is one of an ended start, whose quick
        // fixes the editor shows until it applies the diagnostics of the file again: a start for them would have no
        // document of the file, and nothing would stop it again
        CompletableFuture<LanguageServer> startedServer = languageServer.getServerWrapper().getStartedServer();
        if (startedServer == null) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        return startedServer
                        .thenCompose(ls -> {
                            if (ls == null) {
                                // The language server stopped meanwhile, or is disposed: there are no code actions.
                                return CompletableFuture.completedFuture(Collections.<CodeActionData>emptyList());
                            }
                            if (requestCancellation.isCanceled()) {
                                // cancel() retired this request while the server initialized: don't send it.
                                return CompletableFuture.completedFuture(Collections.<CodeActionData>emptyList());
                            }

                            // Collect code action for the given file by using the language server
                            CodeActionParams params = createCodeActionParams(diagnostics, file, languageServer.getClientFeatures());
                            return requestCancellation.execute(ls.getTextDocumentService()
                                    .codeAction(params), languageServer, LSPRequestConstants.TEXT_DOCUMENT_CODE_ACTION)
                                    .thenApply(codeActions -> {
                                        if (codeActions == null || codeActions.isEmpty()) {
                                            return Collections.emptyList();
                                        }
                                        var shown = codeActions
                                                .stream()
                                                .filter(ca -> {
                                                    if (ca.isRight()) {
                                                        CodeAction codeAction = ca.getRight();
                                                        return codeAction.getKind() == null ||
                                                                codeAction.getKind().isEmpty() ||
                                                                codeAction.getKind().startsWith(CodeActionKind.QuickFix);
                                                    }
                                                    return true;
                                                })
                                                .toList();
                                        // Followed by the "Learn more" entry of the documentation that the server
                                        // gives for their kind
                                        return CodeActionData.withDocumentation(shown, languageServer);
                                    });
                        });
    }

    /**
     * Create the LSP code action parameters for the given diagnostic and file.
     *
     * @param diagnostics the diagnostic.
     * @param file        the file.
     * @return the LSP code action parameters for the given diagnostic and file.
     */
    private static CodeActionParams createCodeActionParams(@NotNull List<Diagnostic> diagnostics,
                                                           @NotNull VirtualFile file,
                                                           @NotNull FileUriSupport fileUriSupport) {
        CodeActionParams params = new CodeActionParams();
        var identifier = new TextDocumentIdentifier(FileUriSupport.toString(file, fileUriSupport));
        params.setTextDocument(identifier);
        // As diagnostic list is never empty, and it is sorted by the max range, the code action range parameter is the first diagnostic
        Range range = diagnostics.get(0).getRange();
        params.setRange(range);

        CodeActionContext context = new CodeActionContext(diagnostics);
        // Collect only 'quickfix' code actions, the other code actions will appear in the Refactoring menu
        context.setOnly(Collections.singletonList(CodeActionKind.QuickFix));
        context.setTriggerKind(CodeActionTriggerKind.Automatic);
        params.setContext(context);
        return params;
    }

    /**
     * Returns the list of lazy code actions.
     *
     * @return the list of lazy code actions.
     */
    public List<IntentionAction> getCodeActions() {
        return codeActions;
    }

    /**
     * Cancel if needed the LSP request textDocument/codeAction
     */
    public synchronized void cancel() {
        if (cancellationSupport != null) {
            cancellationSupport.cancel();
        }
        // The editor can keep the quick fixes that use these code actions, for example when the same diagnostics
        // are published again, so the next use must send a new request.
        lspCodeActionRequest = null;
    }

    /**
     * Returns true if a textDocument/codeAction request has been created and not cancelled since.
     */
    @TestOnly
    synchronized boolean hasRequest() {
        return lspCodeActionRequest != null;
    }

    /**
     * Refreshes the code actions of the file's editors once the given request has loaded them, unless the file changed
     * meanwhile, when its edit has restarted its highlighting already: the restarted intention pass shows the quick
     * fixes. Each request refreshes once, however often the EDT asks while it is pending.
     */
    private synchronized void refreshWhenLoaded(@NotNull CompletableFuture<?> request) {
        if (refreshedRequest == request) {
            return;
        }
        var psiFile = LSPIJUtils.getPsiFile(file, languageServer.getProject());
        if (psiFile == null) {
            return;
        }
        refreshedRequest = request;
        refresh = EditorFeatureManager.getInstance(psiFile.getProject())
                .refreshEditorFeatureWhenAllDone(request, psiFile, EditorFeatureType.CODE_ACTION,
                        new PsiFileCancelChecker(psiFile));
    }

    /**
     * Returns the refresh that the last request the EDT did not wait for makes once it has loaded, done once it has
     * refreshed or found the file changed, or null when there is none.
     */
    @TestOnly
    public synchronized @Nullable CompletableFuture<Void> getRefresh() {
        return refresh;
    }
}
