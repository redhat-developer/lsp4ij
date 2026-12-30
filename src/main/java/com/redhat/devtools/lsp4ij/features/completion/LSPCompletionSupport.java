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
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.indexing.LanguageServersWhileIndexing;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.AbstractLSPDocumentFeatureSupport;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import org.eclipse.lsp4j.CompletionContext;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionTriggerKind;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * LSP Completion support which loads and caches Completion information by consuming:
 *
 * <ul>
 *     <li>LSP 'textDocument/completion' requests</li>
 * </ul>
 */
public class LSPCompletionSupport extends AbstractLSPDocumentFeatureSupport<LSPCompletionParams, List<CompletionData>> {

    private Integer previousOffset;

    // true if the items were loaded while the IDE indexed, from only some of the language servers of the file, see
    // LSPHoverSupport
    private boolean loadedWhileIndexing;

    public LSPCompletionSupport(@NotNull PsiFile file) {
        super(file, true, true);
    }

    public CompletableFuture<List<CompletionData>> getCompletions(LSPCompletionParams params) {
        int offset = params.getOffset();
        if (previousOffset != null && !previousOffset.equals(offset)) {
            super.cancel();
        }
        previousOffset = offset;
        return super.getFeatureData(params);
    }

    @Override
    protected boolean checkValid() {
        return super.checkValid()
                && loadedWhileIndexing == ProjectIndexingManager.isWaitingForIndexing(getFile().getProject());
    }

    @Override
    protected CompletableFuture<List<CompletionData>> doLoad(@NotNull LSPCompletionParams params,
                                                             @NotNull CancellationSupport cancellationSupport) {
        PsiFile file = super.getFile();
        // Read once, for the language servers which are asked and for the items which are kept
        loadedWhileIndexing = ProjectIndexingManager.isWaitingForIndexing(file.getProject());
        return getCompletions(file, params, loadedWhileIndexing, cancellationSupport);
    }

    /**
     * Returns true if a language server of the given file which runs already completes while the IDE indexes.
     *
     * @param file the file.
     * @return true if a language server of the given file which runs already completes while the IDE indexes.
     */
    static boolean canCompleteWhileIndexing(@NotNull PsiFile file) {
        return LanguageServersWhileIndexing.hasAny(file, f -> isEnabledWhileIndexing(f, file));
    }

    private static boolean isEnabledWhileIndexing(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file) {
        var completionFeature = clientFeatures.getCompletionFeature();
        return completionFeature.isEnabledWhileIndexing(file) && completionFeature.isEnabled(file);
    }

    private static @NotNull CompletableFuture<List<CompletionData>> getCompletions(@NotNull PsiFile file,
                                                                                   @NotNull LSPCompletionParams params,
                                                                                   boolean whileIndexing,
                                                                                   @NotNull CancellationSupport cancellationSupport) {

        return getLanguageServers(file,
                f -> whileIndexing
                        ? LanguageServersWhileIndexing.isAsked(f, file, cf -> isEnabledWhileIndexing(cf, file))
                        : f.getCompletionFeature().isEnabled(file),
                f -> f.getCompletionFeature().isSupported(file))
                .thenComposeAsync(languageServers -> {
                    // Here languageServers is the list of language servers which matches the given file
                    // and which have completion capability
                    if (languageServers.isEmpty()) {
                        return CompletableFuture.completedFuture(Collections.emptyList());
                    }

                    // Collect list of textDocument/completion future for each language servers
                    List<CompletableFuture<List<CompletionData>>> completionPerServerFutures = languageServers
                            .stream()
                            .map(languageServer -> {
                                try {
                                    return getCompletionsFor(params, file, languageServer, cancellationSupport);
                                } catch (IndexNotReadyException e) {
                                    // The other language servers still answer, see LanguageServersWhileIndexing
                                    return CompletableFuture.completedFuture(List.<CompletionData>of());
                                }
                            })
                            .toList();

                    // Merge list of textDocument/completion future in one future which return the list of completion items
                    return CompletableFutures.mergeInOneFuture(completionPerServerFutures, cancellationSupport);
                });
    }

    private static CompletableFuture<List<CompletionData>> getCompletionsFor(@NotNull LSPCompletionParams params,
                                                                             @NotNull PsiFile file,
                                                                             @NotNull LanguageServerItem languageServer,
                                                                             @NotNull CancellationSupport cancellationSupport) {

        // Each language server gets params of its own: the request is written later, on the messageWriter
        // thread, so shared params could carry the next language server's document Uri and context
        LSPCompletionParams serverParams = new LSPCompletionParams(
                new TextDocumentIdentifier(),
                params.getPosition(),
                params.getOffset(),
                params.getCompletionChar(),
                params.isAutoPopup());
        // Update textDocument Uri with custom file Uri if needed
        updateTextDocumentUri(serverParams.getTextDocument(), file, languageServer);
        CompletionContext context = createCompletionContext(serverParams, file, languageServer);
        serverParams.setContext(context);
        return cancellationSupport.execute(languageServer
                        .getTextDocumentService()
                        .completion(serverParams), languageServer, LSPRequestConstants.TEXT_DOCUMENT_COMPLETION)
                .thenApplyAsync(result -> {
                    // textDocument/completion may return null: keep it as an empty list, so that
                    // LSPCompletionContributor asks again on typing when a trigger character gets no items
                    Either<List<CompletionItem>, CompletionList> completion = result != null
                            ? result
                            : Either.forLeft(List.of());
                    return List.of(new CompletionData(completion, languageServer, context.getTriggerKind()));
                });
    }

    private static CompletionContext createCompletionContext(LSPCompletionParams params, @NotNull PsiFile file, LanguageServerItem languageServer) {
        String completionChar = params.getCompletionChar();
        if (params.isAutoPopup() &&
                languageServer.getClientFeatures().getCompletionFeature().isCompletionTriggerCharactersSupported(file, completionChar)) {
            return new CompletionContext(CompletionTriggerKind.TriggerCharacter, completionChar);
        }
        return new CompletionContext(CompletionTriggerKind.Invoked);
    }


}
