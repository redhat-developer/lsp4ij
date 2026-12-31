/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeLens;

import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/**
 * Code lens Data
 */
public class CodeLensData {

    private static final Logger LOGGER = LoggerFactory.getLogger(CodeLensData.class);

    private final @NotNull LanguageServerItem languageServer;
    // Set by the thread which gets the resolved code lens, and read by those which show it
    private volatile @NotNull CodeLens codeLens;
    private volatile boolean toResolve;
    private CompletableFuture<CodeLens> resolveCodeLensFuture;
    private CodeLensDataResult result;

    public CodeLensData(@NotNull CodeLens codeLens,
                        @NotNull LanguageServerItem languageServer,
                        boolean toResolve) {
        this.codeLens = codeLens;
        this.languageServer = languageServer;
        this.toResolve = toResolve;
    }

    public @NotNull CodeLens getCodeLens() {
        return codeLens;
    }

    public @NotNull LanguageServerItem getLanguageServer() {
        return languageServer;
    }

    public boolean isToResolve() {
        return toResolve;
    }

    /**
     * Resolves the code lens with codeLens/resolve. Several threads can ask at once, as the Code Vision of two editors
     * of the file: the request is sent once, so that the code lens is also counted once as resolved.
     *
     * @return the resolved code lens, or null when the language server doesn't resolve it.
     */
    public synchronized CompletableFuture<CodeLens> resolveCodeLens() {
        if (resolveCodeLensFuture != null) {
            return resolveCodeLensFuture;
        }
        // Use a CancellationSupport to catch errors like ResponseErrorException
        // and ignore them
        CancellationSupport cancellationSupport = new CancellationSupport();
        // Chain the side-effects into the returned future so that callers waiting
        // via allOf() are guaranteed the codeLens field is updated before they read it.
        resolveCodeLensFuture = cancellationSupport.execute(languageServer
                        .getTextDocumentService()
                        .resolveCodeLens(codeLens),
                languageServer,
                LSPRequestConstants.CODE_LENS_RESOLVE, false)
                .exceptionally(this::ignoreResolveError)
                .thenApply(cl -> {
                    if (cl != null) {
                        codeLens = cl;
                        toResolve = false;
                        result.decrementResolve();
                    }
                    return cl;
                });
        return resolveCodeLensFuture;
    }

    /**
     * Leaves a code lens out which the language server refuses to resolve, without a notification: the user didn't ask
     * for it, and would see one after each change of the file. The Angular Language Server does so for an HTML file
     * which no component uses (#3030).
     */
    private @Nullable CodeLens ignoreResolveError(@NotNull Throwable error) {
        Throwable cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof ResponseErrorException) {
            LOGGER.debug("The language server '{}' didn't resolve a code lens",
                    languageServer.getServerDefinition().getDisplayName(), cause);
            return null;
        }
        throw error instanceof CompletionException completionError ? completionError : new CompletionException(error);
    }

    void setResult(CodeLensDataResult result) {
        this.result = result;
    }
}
