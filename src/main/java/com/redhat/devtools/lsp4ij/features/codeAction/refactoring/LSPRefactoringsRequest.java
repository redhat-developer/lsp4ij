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
package com.redhat.devtools.lsp4ij.features.codeAction.refactoring;

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.WorkspaceEditSnapshot;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionContext;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.CodeActionTriggerKind;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;

/**
 * Asks the language servers of a file for their refactorings: the code actions of the kind {@code refactor}, and of the
 * kinds below it, as {@code refactor.extract}, with {@code textDocument/codeAction}.
 */
final class LSPRefactoringsRequest {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPRefactoringsRequest.class);

    private static final Comparator<Position> POSITION_ORDER =
            Comparator.comparingInt(Position::getLine).thenComparingInt(Position::getCharacter);

    /**
     * A refactoring which a language server offers.
     *
     * @param codeAction the code action.
     * @param snapshot   the documents of the language server as it was asked, which the edit of the code action is for.
     */
    record Offer(@NotNull CodeActionData codeAction, @NotNull WorkspaceEditSnapshot snapshot) {
    }

    private LSPRefactoringsRequest() {
    }

    /**
     * Returns true if the language server with the given features may offer refactorings in the given file: if its code
     * actions are enabled there, and it lists a kind of refactorings, or doesn't list its kinds.
     */
    static boolean mayHaveRefactorings(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file) {
        var feature = clientFeatures.getCodeActionFeature();
        if (!feature.isIntentionActionsEnabled(file) || !feature.isSupported(file)) {
            return false;
        }
        return !getKinds(clientFeatures, file).isEmpty();
    }

    /**
     * Returns the kinds of refactorings to ask the language server with the given features for: those among the kinds
     * of its intentions, which a plugin can narrow, or all of them if it doesn't list its kinds.
     */
    private static @NotNull List<String> getKinds(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file) {
        List<String> kinds = clientFeatures.getCodeActionFeature().getIntentionCodeActionKinds(file);
        return kinds == null ? List.of(CodeActionKind.Refactor)
                : kinds.stream().filter(kind -> isOfKind(kind, CodeActionKind.Refactor)).toList();
    }

    /**
     * Returns true if the given kind is the other one, or below it, as {@code refactor.extract} is below
     * {@code refactor}.
     */
    private static boolean isOfKind(@Nullable String kind, @NotNull String other) {
        return kind != null && (kind.equals(other) || kind.startsWith(other + "."));
    }

    /**
     * Asks the language servers of the given file for the refactorings of the given range.
     *
     * @param file                the file.
     * @param range               the selection, or the caret.
     * @param cancellationSupport cancels the requests.
     * @return the future of the refactorings, which fails if the language servers were asked and none answered.
     */
    static @NotNull CompletableFuture<List<Offer>> send(@NotNull PsiFile file,
                                                        @NotNull Range range,
                                                        @NotNull CancellationSupport cancellationSupport) {
        return CompletableFutures.answersOf(LanguageServiceAccessor.getInstance(file.getProject())
                .getLanguageServers(file,
                        features -> features.getCodeActionFeature().isIntentionActionsEnabled(file),
                        features -> mayHaveRefactorings(features, file))
                .thenComposeAsync(languageServers -> languageServers.isEmpty()
                        // The action doesn't know that no language server is for the file, as by its document matcher
                        ? CompletableFuture.completedFuture(List.of())
                        : CompletableFutures.mergeAnswersInOneFuture(languageServers.stream()
                        .map(languageServer -> send(file, range, languageServer, cancellationSupport))
                        .toList(), cancellationSupport)));
    }

    private static @NotNull CompletableFuture<List<Offer>> send(
            @NotNull PsiFile file,
            @NotNull Range range,
            @NotNull LanguageServerItem languageServer,
            @NotNull CancellationSupport cancellationSupport) {
        List<String> kinds = getKinds(languageServer.getClientFeatures(), file);
        var context = new CodeActionContext(getDiagnostics(file, range, languageServer), kinds);
        context.setTriggerKind(CodeActionTriggerKind.Invoked);
        var textDocument = new TextDocumentIdentifier(
                FileUriSupport.toString(file.getVirtualFile(), languageServer.getClientFeatures()));
        // Before the request is sent, as the edits are for the text which the language server has then
        var snapshot = WorkspaceEditSnapshot.capture(languageServer);
        var request = languageServer.getTextDocumentService()
                .codeAction(new CodeActionParams(textDocument, range, context));
        return cancellationSupport.execute(request, languageServer, LSPRequestConstants.TEXT_DOCUMENT_CODE_ACTION)
                .thenApplyAsync(codeActions -> {
                    if (codeActions == null) {
                        // The language server has none, or didn't answer: CancellationSupport has reported its error
                        return isDoneNormally(request) ? List.<Offer>of() : null;
                    }
                    return CodeActionData.withDocumentation(codeActions.stream()
                                    .filter(codeAction -> isOfKinds(codeAction, kinds))
                                    .toList(), languageServer)
                            .stream()
                            .map(codeAction -> new Offer(codeAction, snapshot))
                            .toList();
                })
                .exceptionally(error -> {
                    if (cancellationSupport.isCanceled() || request.isCancelled()) {
                        throw new CompletionException(error);
                    }
                    // As a connection which breaks: the refactorings of the other language servers still show
                    LOGGER.warn("Language server '{}' failed textDocument/codeAction for its refactorings",
                            languageServer.getServerDefinition().getDisplayName(), error);
                    return null;
                });
    }

    /**
     * Returns true for a code action of one of the given kinds. A command, or a code action without a kind, isn't known
     * to be a refactoring: a language server which doesn't look at the requested kinds gives those too.
     */
    private static boolean isOfKinds(@Nullable Either<Command, CodeAction> codeAction, @NotNull List<String> kinds) {
        return codeAction != null && codeAction.isRight()
                && kinds.stream().anyMatch(kind -> isOfKind(codeAction.getRight().getKind(), kind));
    }

    /**
     * Returns the diagnostics of the given language server which overlap the given range, as LSP asks for them in the
     * context of the request.
     */
    private static @NotNull List<Diagnostic> getDiagnostics(@NotNull PsiFile file,
                                                            @NotNull Range range,
                                                            @NotNull LanguageServerItem languageServer) {
        var uri = FileUriSupport.getFileUri(file.getVirtualFile(), languageServer.getClientFeatures());
        var document = languageServer.getServerWrapper().getOpenedDocument(uri);
        if (document == null) {
            return List.of();
        }
        return document.getDiagnostics().stream()
                .filter(diagnostic -> overlaps(diagnostic.getRange(), range))
                .toList();
    }

    private static boolean overlaps(@NotNull Range first, @NotNull Range second) {
        return POSITION_ORDER.compare(first.getStart(), second.getEnd()) <= 0
                && POSITION_ORDER.compare(second.getStart(), first.getEnd()) <= 0;
    }
}
