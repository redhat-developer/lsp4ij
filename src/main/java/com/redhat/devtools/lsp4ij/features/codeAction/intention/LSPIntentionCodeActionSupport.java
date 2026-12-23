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
package com.redhat.devtools.lsp4ij.features.codeAction.intention;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.features.AbstractLSPDocumentFeatureSupport;
import com.redhat.devtools.lsp4ij.features.codeAction.CodeActionData;
import com.redhat.devtools.lsp4ij.features.codeAction.LSPLazyCodeActionProvider;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CancellationUtil;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import com.redhat.devtools.lsp4ij.internal.PsiFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import org.eclipse.lsp4j.CodeActionContext;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionParams;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitUnlessWriteActionPending;

/**
 * LSP code action support which loads and caches code actions by consuming:
 *
 * <ul>
 *     <li>LSP 'textDocument/codeAction' requests</li>
 * </ul>
 *
 * <p>
 * A request that a language server didn't answer, as it cancelled it itself (ServerCancelled, RequestCancelled) or
 * found its content modified (ContentModified), gives no code actions of that language server, and is kept only for
 * the rest of the check of the intentions: the next check asks that language server again, and keeps the answers of the
 * others, see {@link #forgetUnansweredCodeActions()}.
 * </p>
 */
public class LSPIntentionCodeActionSupport extends AbstractLSPDocumentFeatureSupport<CodeActionParams, List<CodeActionData>> implements LSPLazyCodeActionProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPIntentionCodeActionSupport.class);

    private CodeActionParams previousParams;

    // The cancellation of the request that the cached code actions come from, and of the last one of them that a
    // language server didn't answer: when they are the same, the cached code actions lack the ones of that language
    // server. Both are guarded by the lock of this support.
    private @Nullable CancellationSupport currentLoad;
    private @Nullable CancellationSupport unansweredLoad;
    // The answers of the language servers that answered the requests of the current load, and the modification stamp
    // of the file it was made for; and the answers that the next load keeps, as a check forgot the current one for a
    // language server which didn't answer. Guarded by the lock of this support.
    private @NotNull Map<LanguageServerWrapper, Answer> currentAnswers = Map.of();
    private long currentStamp;
    private @Nullable Kept kept;

    /**
     * The answer of a language server, of the start of it that gave it.
     */
    private record Answer(@Nullable LanguageServer server, @NotNull List<CodeActionData> codeActions) {
    }

    /**
     * The answers of the language servers which answered a load that a check forgot, for the file's text that it was
     * made for.
     */
    private record Kept(long stamp, @NotNull Map<LanguageServerWrapper, Answer> answers) {
    }

    // The request whose code actions the EDT did not wait for, and the refresh of the file's editors once they load
    private @Nullable CompletableFuture<?> refreshedRequest;
    private @Nullable CompletableFuture<Void> refresh;

    public LSPIntentionCodeActionSupport(@NotNull PsiFile file) {
        super(file);
    }

    /**
     * Get or load code actions for the given parameters.
     * If the parameters have changed from the previous call (e.g., caret moved),
     * cancel the in-flight request and start a new one.
     *
     * @param params the code action parameters (range, context, etc.)
     * @return a future that will complete with the list of code actions
     */
    public CompletableFuture<List<CodeActionData>> getCodeActions(@NotNull CodeActionParams params) {
        if (previousParams != null && hasChanged(params)) {
            // The caret or selection has changed, cancel the previous loading of textDocument/codeAction
            // to avoid wasting resources on obsolete results
            cancelForOtherParams();
        }
        previousParams = params;
        return super.getFeatureData(params);
    }

    /**
     * Check if the code action parameters have changed since the last request.
     * Used to determine if we should cancel the previous request and start a new one.
     *
     * @param params the new parameters to check
     * @return true if parameters changed (or this is the first request), false otherwise
     */
    public boolean hasChanged(CodeActionParams params) {
        return previousParams == null || !previousParams.equals(params);
    }

    /**
     * Forgets the cached code actions if a language server didn't answer the request they come from, as it cancelled it
     * itself or found its content modified, so that the next {@link #getCodeActions(CodeActionParams)} sends it again.
     * The LSP specification lets a client send such a request again. The next load keeps the answers of the other
     * language servers, for the same parameters and text, so that it doesn't ask them again, nor report an error that
     * one of them answered with again. The first intention of each check of the intentions calls this, off the EDT, so
     * that a check sends the request again at most once, and the EDT, which never waits for an answer, sends none.
     */
    public synchronized void forgetUnansweredCodeActions() {
        var future = getFuture();
        if (future != null && future.isDone() && currentLoad != null && currentLoad == unansweredLoad) {
            var answers = currentAnswers;
            super.cancel();
            kept = new Kept(currentStamp, answers);
        }
    }

    /**
     * Cancels the cached code actions, as the caret or the selection has changed: the next load asks all the language
     * servers, also the ones that answered a load that a check forgot.
     */
    private synchronized void cancelForOtherParams() {
        kept = null;
        super.cancel();
    }

    @Override
    protected CompletableFuture<List<CodeActionData>> doLoad(@NotNull CodeActionParams params,
                                                             @NotNull CancellationSupport cancellationSupport) {
        PsiFile file = super.getFile();
        // Called by load(), which holds the lock of this support, as forgetUnansweredCodeActions() does
        long stamp = file.getModificationStamp();
        var keptAnswers = kept != null && kept.stamp() == stamp ? kept.answers() : Map.<LanguageServerWrapper, Answer>of();
        kept = null;
        var answers = new ConcurrentHashMap<LanguageServerWrapper, Answer>();
        currentLoad = cancellationSupport;
        currentAnswers = answers;
        currentStamp = stamp;
        return getCodeActions(file, params, cancellationSupport, keptAnswers, answers,
                () -> markUnanswered(cancellationSupport));
    }

    /**
     * Notes that a language server didn't answer a request of the given load, if the cached code actions still come
     * from it: the answer of a load that a newer one replaced, which can come after the newer one's, notes nothing.
     */
    private synchronized void markUnanswered(@NotNull CancellationSupport load) {
        if (currentLoad == load) {
            unansweredLoad = load;
        }
    }

    private static @NotNull CompletableFuture<List<CodeActionData>> getCodeActions(@NotNull PsiFile file,
                                                                                   @NotNull CodeActionParams params,
                                                                                   @NotNull CancellationSupport cancellationSupport,
                                                                                   @NotNull Map<LanguageServerWrapper, Answer> keptAnswers,
                                                                                   @NotNull Map<LanguageServerWrapper, Answer> answers,
                                                                                   @NotNull Runnable onUnanswered) {

        return getLanguageServers(file,
                f -> f.getCodeActionFeature().isIntentionActionsEnabled(file),
                f -> f.getCodeActionFeature().isSupported(file))
                .thenComposeAsync(languageServers -> {
                    // Here languageServers is the list of language servers which matches the given file
                    // and which have code action capability
                    if (languageServers.isEmpty()) {
                        return CompletableFuture.completedFuture(Collections.emptyList());
                    }

                    // Collect list of textDocument/codeAction future for each language servers
                    List<CompletableFuture<List<CodeActionData>>> codeActionPerServerFutures = languageServers
                            .stream()
                            .map(languageServer -> getCodeActionsFor(params, file, languageServer, cancellationSupport,
                                    keptAnswers, answers, onUnanswered))
                            .toList();

                    // Merge list of textDocument/codeAction future in one future which return the list of code actions
                    return CompletableFutures.mergeInOneFuture(codeActionPerServerFutures, cancellationSupport);
                });
    }

    private static CompletableFuture<List<CodeActionData>> getCodeActionsFor(@NotNull CodeActionParams params,
                                                                             @NotNull PsiFile file,
                                                                             @NotNull LanguageServerItem languageServer,
                                                                             @NotNull CancellationSupport cancellationSupport,
                                                                             @NotNull Map<LanguageServerWrapper, Answer> keptAnswers,
                                                                             @NotNull Map<LanguageServerWrapper, Answer> answers,
                                                                             @NotNull Runnable onUnanswered) {
        var wrapper = languageServer.getServerWrapper();
        var keptAnswer = keptAnswers.get(wrapper);
        if (keptAnswer != null && keptAnswer.server() == languageServer.getServer()) {
            // The language server answered the request of the load that a check forgot, as another one didn't: the
            // answer of the same start of it stays (#2825)
            answers.put(wrapper, keptAnswer);
            return CompletableFuture.completedFuture(keptAnswer.codeActions());
        }
        // Update textDocument Uri with custom file Uri if needed
        updateTextDocumentUri(params.getTextDocument(), file, languageServer);
        // Only the kinds of the intentions, which leave out the quick fixes, so that the server doesn't compute them
        // again: LSP4IJ asks for them with the diagnostics, in requests of their own (#2306)
        List<String> kinds = languageServer.getClientFeatures().getCodeActionFeature().getIntentionCodeActionKinds(file);
        if (kinds != null && kinds.isEmpty()) {
            return CompletableFuture.completedFuture(Collections.emptyList());
        }
        CodeActionParams request = kinds != null ? withKinds(params, kinds) : params;
        var sent = languageServer.getTextDocumentService().codeAction(request);
        return cancellationSupport.execute(sent, languageServer, LSPRequestConstants.TEXT_DOCUMENT_CODE_ACTION)
                .thenApplyAsync(codeActions -> {
                    if (codeActions == null) {
                        // textDocument/codeAction may return null, and CancellationSupport gives null for a request
                        // that the language server didn't answer, which the next check of the intentions sends again,
                        // unless LSP4IJ cancelled it, when a newer request replaces it (#2825), and for one that the
                        // language server answered with another error, which CancellationSupport has reported
                        if (cancellationSupport.isCanceled() || sent.isCancelled()) {
                            return Collections.<CodeActionData>emptyList();
                        }
                        if (isUnanswered(sent)) {
                            LOGGER.debug("Language server '{}' didn't answer textDocument/codeAction: the next check of the intentions sends it again",
                                    languageServer.getServerDefinition().getDisplayName());
                            onUnanswered.run();
                        } else {
                            answers.put(wrapper, new Answer(languageServer.getServer(), Collections.emptyList()));
                        }
                        return Collections.<CodeActionData>emptyList();
                    }
                    var shown = codeActions.stream()
                            .filter(LSPIntentionCodeActionSupport::isValidCodeAction)
                            .toList();
                    // Followed by the "Learn more" entry of the documentation that the server gives for their kind
                    var withDocumentation = CodeActionData.withDocumentation(shown, languageServer);
                    answers.put(wrapper, new Answer(languageServer.getServer(), withDocumentation));
                    return withDocumentation;
                });
    }

    /**
     * Returns true if the language server didn't answer the given request, as it cancelled it itself (ServerCancelled,
     * RequestCancelled), or found its content modified (ContentModified), and false otherwise, as for a request that
     * LSP4IJ cancelled, or that the language server answered, with code actions or with another error.
     */
    private static boolean isUnanswered(@NotNull CompletableFuture<?> request) {
        if (!request.isCompletedExceptionally() || request.isCancelled()) {
            return false;
        }
        try {
            request.join();
            return false;
        } catch (CompletionException e) {
            return e.getCause() instanceof ResponseErrorException error
                    && (CancellationUtil.isRequestCancelled(error) || CancellationUtil.isContentModified(error));
        } catch (CancellationException e) {
            return false;
        }
    }

    /**
     * Returns a copy of the given parameters which asks only for the given kinds of code actions. The given ones stay
     * as they are: they are those of the file's previous request, for all its language servers.
     */
    private static @NotNull CodeActionParams withKinds(@NotNull CodeActionParams params, @NotNull List<String> kinds) {
        var context = new CodeActionContext(params.getContext().getDiagnostics(), kinds);
        context.setTriggerKind(params.getContext().getTriggerKind());
        return new CodeActionParams(params.getTextDocument(), params.getRange(), context);
    }

    /**
     * Returns the LSP CodeAction for the given index and null otherwise.
     *
     * @param index the code action index.
     * @return the LSP CodeAction for the given index and null otherwise.
     */
    @Override
    public @Nullable Either<CodeActionData, Boolean> getCodeActionAt(int index) {
        var future = super.getValidLSPFuture();
        if (future != null && !future.isDone() && ApplicationManager.getApplication().isDispatchThread()) {
            // The EDT never waits for the language server: IntelliJ asks the intentions for their text there, when
            // the lightbulb and the intention popup sort them, and the IDE would freeze for as long as the server
            // takes. The code actions are not loaded yet; the intention pass shows them once they are.
            refreshWhenLoaded(future);
            return null;
        }
        // This method is called from ShowIntentionsPass inside a ReadAction.
        // The wait cooperates with IntelliJ's threading model:
        // when a WriteAction is requested, the progress indicator is cancelled
        // → ProcessCanceledException → ReadAction released → WriteAction proceeds.
        // IntelliJ reschedules the pass automatically.
        // See https://github.com/redhat-developer/lsp4ij/issues/1648
        if (future != null) {
            try {
                if (!awaitUnlessWriteActionPending(future)) {
                    // A write action waits for the read lock of the pass, which the IDE didn't cancel (#2017): give
                    // way, as the EDT does, and the intention pass shows the code actions once they are loaded
                    refreshWhenLoaded(future);
                    return null;
                }
            } catch (ProcessCanceledException e) {
                throw e;
            } catch (CancellationException e) {
                return null;
            }
        }

        if (isDoneNormally(future)) {
            List<CodeActionData> codeActions = future.getNow(null);
            if (codeActions != null) {
                if (codeActions.size() > index) {
                    return Either.forLeft(codeActions.get(index));
                }
                return Either.forRight(Boolean.FALSE);
            }
        }
        return null;
    }

    /**
     * Returns true if the given code action is valid and false otherwise.
     *
     * @param codeAction the code action.
     * @return true if the given code action is valid and false otherwise.
     */
    private static boolean isValidCodeAction(@Nullable Either<org.eclipse.lsp4j.Command, org.eclipse.lsp4j.CodeAction> codeAction) {
        if (codeAction == null) {
            return false;
        }
        if (codeAction.isRight()) {
            // For IJ intention, 'quickfix' code action must be filtered.
            return !CodeActionKind.QuickFix.equals(codeAction.getRight().getKind());
        }
        return true;
    }

    /**
     * Refreshes the code actions of the file's editors once the given request has loaded them, unless the file changed
     * meanwhile, when its edit has restarted its highlighting already: the restarted intention pass shows them. Each
     * request refreshes once, however often the EDT asks while it is pending.
     */
    private synchronized void refreshWhenLoaded(@NotNull CompletableFuture<?> request) {
        if (refreshedRequest == request) {
            return;
        }
        refreshedRequest = request;
        PsiFile file = getFile();
        refresh = EditorFeatureManager.getInstance(file.getProject())
                .refreshEditorFeatureWhenAllDone(request, file, EditorFeatureType.CODE_ACTION,
                        new PsiFileCancelChecker(file));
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
