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
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.openapi.editor.Document;
import com.intellij.psi.PsiFile;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.features.AbstractLSPDocumentFeatureSupport;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CancellationUtil;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.SemanticTokens;
import org.eclipse.lsp4j.SemanticTokensDelta;
import org.eclipse.lsp4j.SemanticTokensDeltaParams;
import org.eclipse.lsp4j.SemanticTokensEdit;
import org.eclipse.lsp4j.SemanticTokensLegend;
import org.eclipse.lsp4j.SemanticTokensParams;
import org.eclipse.lsp4j.SemanticTokensRangeParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;

/**
 * LSP semanticTokens support which loads and caches semantic tokens by consuming:
 *
 * <ul>
 *     <li>LSP 'textDocument/semanticTokens/full' requests</li>
 *     <li>LSP 'textDocument/semanticTokens/full/delta' requests, for the edits of the semantic tokens since the last
 *     answer of a language server which has them, see {@link PreviousResult}</li>
 *     <li>LSP 'textDocument/semanticTokens/range' requests, for the whole file, to a language server which has
 *     semantic tokens for a range only, and for the visible range of the file at its first highlighting, see
 *     {@link #getSemanticTokens(Range)}</li>
 * </ul>
 *
 * <p>
 * A request that no language server answered, because it was cancelled, by the client or by the language server
 * (ServerCancelled, ContentModified), completes exceptionally, and is not kept: the next highlighting pass asks again.
 * A request that a language server answered with an error completes exceptionally too, and is kept until the file
 * changes, so that its error isn't reported again at each restart of the highlighting. In both cases, the highlighting
 * shows the semantic tokens it showed last, which this support keeps, see {@link #getShownTokens()}.
 * </p>
 *
 * <p>
 * When several language servers of the file have semantic tokens, the file shows those of the first one, in the order
 * of the mappings of their definitions, which answers with semantic tokens. When a language server before it gave no
 * answer, or answered with an error, the request fails, and the file keeps the colors it shows.
 * </p>
 */
public class LSPSemanticTokensSupport extends AbstractLSPDocumentFeatureSupport<SemanticTokensParams, SemanticTokensData> {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPSemanticTokensSupport.class);

    private static final SemanticTokensLegend DEFAULT_LEGEND;

    // How many times a request that the language server cancelled itself, or whose content it found modified, is sent
    // again, and the delay before the first time, which doubles each time
    private static final int MAX_RETRIES = 3;
    private static final long RETRY_DELAY_MILLIS = 100;

    static {
        DEFAULT_LEGEND = new SemanticTokensLegend();
        DEFAULT_LEGEND.setTokenModifiers(Collections.emptyList());
        DEFAULT_LEGEND.setTokenTypes(Collections.emptyList());
    }

    /**
     * The semantic tokens that the highlighting of the file shows, with the text of the file they were decoded for.
     *
     * @param data the semantic tokens.
     * @param text the text of the file that the semantic tokens were decoded for: an immutable snapshot, as
     *             {@link Document#getImmutableCharSequence()} gives.
     */
    record ShownSemanticTokens(@NotNull SemanticTokensData data, @NotNull CharSequence text) {
    }

    // The semantic tokens that the highlighting of the file shows, which it shows again when a request has no answer
    private volatile @Nullable ShownSemanticTokens shownTokens;

    /**
     * The last semantic tokens that a language server answered for the file with a result id, which a
     * <code>textDocument/semanticTokens/full/delta</code> request asks for the edits since.
     *
     * @param server   the language server which answered: a restart of the language server starts another one, which
     *                 doesn't know the result id, and gets a <code>textDocument/semanticTokens/full</code> request.
     * @param resultId the result id of the semantic tokens.
     * @param data     the semantic tokens, which are not modified.
     */
    record PreviousResult(@NotNull LanguageServer server, @NotNull String resultId, @NotNull List<Integer> data) {

        /**
         * Returns the semantic tokens of the given answer to a <code>textDocument/semanticTokens/full/delta</code>
         * request for this result: the semantic tokens of a full answer, or this result with the edits of a delta
         * answer applied; and null when the edits don't fit this result.
         */
        @Nullable SemanticTokens apply(@NotNull Either<SemanticTokens, SemanticTokensDelta> answer) {
            if (answer.isLeft()) {
                return answer.getLeft();
            }
            SemanticTokensDelta delta = answer.getRight();
            List<Integer> edited = applyEdits(data, delta.getEdits());
            return edited != null ? new SemanticTokens(delta.getResultId(), edited) : null;
        }
    }

    // The last semantic tokens that each language server of the file answered with a result id
    private final Map<LanguageServerWrapper, PreviousResult> previousResults = new ConcurrentHashMap<>();

    // The request of the semantic tokens of the visible range of the file, see getSemanticTokens(Range)
    private @Nullable CancellationSupport visibleRangeCancellationSupport;

    /**
     * Returns the semantic tokens that the given edits make of the given ones, and null when the edits don't fit them.
     * As in VS Code, the start of each edit is an index in the given semantic tokens, not in those that the edits
     * before it make, and the edits don't overlap; they are applied in the order of their starts.
     *
     * @param data  the semantic tokens.
     * @param edits the edits of a <code>textDocument/semanticTokens/full/delta</code> answer.
     * @return the semantic tokens that the given edits make of the given ones, and null when an edit starts before the
     * end of the edit before it, or ends after the end of the semantic tokens, or when the semantic tokens that they
     * make are not groups of 5 integers.
     */
    @VisibleForTesting
    static @Nullable List<Integer> applyEdits(@NotNull List<Integer> data, @Nullable List<SemanticTokensEdit> edits) {
        if (edits == null || edits.isEmpty()) {
            return data;
        }
        List<SemanticTokensEdit> sortedEdits = edits.stream()
                .filter(Objects::nonNull)
                .sorted(Comparator.comparingInt(SemanticTokensEdit::getStart))
                .toList();
        var edited = new ArrayList<Integer>(data.size());
        int copied = 0;
        for (SemanticTokensEdit edit : sortedEdits) {
            int start = edit.getStart();
            int deleteCount = edit.getDeleteCount();
            // Checked before start + deleteCount, which a huge delete count would overflow
            if (start < copied || start > data.size() || deleteCount < 0 || deleteCount > data.size() - start) {
                return null;
            }
            int end = start + deleteCount;
            edited.addAll(data.subList(copied, start));
            if (edit.getData() != null) {
                edited.addAll(edit.getData());
            }
            copied = end;
        }
        edited.addAll(data.subList(copied, data.size()));
        return edited.size() % 5 == 0 ? edited : null;
    }

    public LSPSemanticTokensSupport(@NotNull PsiFile file) {
        super(file);
    }

    public CompletableFuture<SemanticTokensData> getSemanticTokens(SemanticTokensParams params) {
        return super.getFeatureData(params);
    }

    /**
     * Returns the semantic tokens of the given range of the file, which its first highlighting shows while the language
     * servers compute those of the whole file, as VS Code does: the first answer for a large file can take a while.
     * <p>
     * The future completes with null when a language server with semantic tokens for the file has no
     * <code>textDocument/semanticTokens/range</code>, or has nothing but it (it gets the range of the whole file
     * anyway): the highlighting waits for the semantic tokens of the whole file then. The request is not kept: an edit
     * cancels it, as {@link #cancel()} does, and so does the next one.
     *
     * @param range the range of the file, the visible one.
     * @return the semantic tokens of the given range of the file, or null.
     */
    @NotNull CompletableFuture<SemanticTokensData> getSemanticTokens(@NotNull Range range) {
        PsiFile file = super.getFile();
        var cancellationSupport = new CancellationSupport();
        synchronized (this) {
            if (visibleRangeCancellationSupport != null) {
                visibleRangeCancellationSupport.cancel();
            }
            visibleRangeCancellationSupport = cancellationSupport;
        }
        return getLanguageServers(file,
                f -> f.getSemanticTokensFeature().isEnabled(file),
                f -> f.getSemanticTokensFeature().isSupported(file))
                .thenComposeAsync(languageServers -> {
                    if (languageServers.isEmpty() || !languageServers.stream().allMatch(languageServer -> languageServer.getClientFeatures()
                            .getSemanticTokensFeature().getSemanticTokensCapabilityRegistry().isSemanticTokensFullAndRangeSupported(file))) {
                        return CompletableFuture.completedFuture(null);
                    }
                    // The same language server as for the whole file: the first, in the order of the mappings of their
                    // definitions, which answers with semantic tokens
                    List<CompletableFuture<ServerAnswer>> answers = languageServers
                            .stream()
                            .sorted(languageServerOrder())
                            .map(languageServer -> {
                                var textDocument = new TextDocumentIdentifier();
                                updateTextDocumentUri(textDocument, file, languageServer);
                                var rangeParams = new SemanticTokensRangeParams(textDocument, range);
                                var request = ServerRequest.of(() -> languageServer.getTextDocumentService().semanticTokensRange(rangeParams),
                                        LSPRequestConstants.TEXT_DOCUMENT_SEMANTIC_TOKENS_RANGE);
                                return getSemanticTokensFor(request, languageServer, cancellationSupport, 0);
                            })
                            .toList();
                    return firstSemanticTokens(answers, 0, null);
                });
    }

    @Override
    public synchronized void cancel() {
        super.cancel();
        if (visibleRangeCancellationSupport != null) {
            visibleRangeCancellationSupport.cancel();
            visibleRangeCancellationSupport = null;
        }
    }

    /**
     * Returns the semantic tokens that the highlighting of the file shows, and null when it shows none.
     *
     * @return the semantic tokens that the highlighting of the file shows, and null when it shows none.
     */
    @Nullable ShownSemanticTokens getShownTokens() {
        return shownTokens;
    }

    /**
     * Sets the semantic tokens that the highlighting of the file shows: the answer of a language server, or null when
     * the language servers answered that the file has none.
     *
     * @param shownTokens the semantic tokens that the highlighting of the file shows, or null.
     */
    void setShownTokens(@Nullable ShownSemanticTokens shownTokens) {
        this.shownTokens = shownTokens;
    }

    @Override
    protected CompletableFuture<SemanticTokensData> doLoad(SemanticTokensParams params, CancellationSupport cancellationSupport) {
        PsiFile file = super.getFile();
        // The range of the whole file, which a language server that has semantic tokens for a range only gets
        Document document = LSPIJUtils.getDocument(file);
        Range wholeFile = document != null
                ? new Range(new Position(0, 0), LSPIJUtils.toPosition(document.getTextLength(), document))
                : null;
        return getSemanticTokens(file, params, wholeFile, previousResults, cancellationSupport);
    }

    private static @NotNull CompletableFuture<SemanticTokensData> getSemanticTokens(@NotNull PsiFile file,
                                                                                    @NotNull SemanticTokensParams params,
                                                                                    @Nullable Range wholeFile,
                                                                                    @NotNull Map<LanguageServerWrapper, PreviousResult> previousResults,
                                                                                    @NotNull CancellationSupport cancellationSupport) {

        return getLanguageServers(file,
                f -> f.getSemanticTokensFeature().isEnabled(file),
                f -> f.getSemanticTokensFeature().isSupported(file))
                .thenComposeAsync(languageServers -> {
                    // Here languageServers is the list of language servers which matches the given file
                    // and which have semantic tokens capability
                    if (languageServers.isEmpty()) {
                        return CompletableFuture.completedFuture(null);
                    }

                    // Ask each language server, in the order of the mappings of their definitions, which doesn't
                    // depend on the order in which they started
                    List<CompletableFuture<ServerAnswer>> answers = languageServers
                            .stream()
                            .sorted(languageServerOrder())
                            .map(languageServer -> getSemanticTokensFor(params, wholeFile, file, languageServer, previousResults, cancellationSupport))
                            .toList();
                    return firstSemanticTokens(answers, 0, null);
                });
    }

    /**
     * Returns the order of the language servers of a file: the order of the mappings of their definitions, then of
     * their ids, and of the labels of their instances.
     */
    private static @NotNull Comparator<LanguageServerItem> languageServerOrder() {
        var registry = LanguageServersRegistry.getInstance();
        return Comparator.<LanguageServerItem>comparingInt(languageServer -> registry.getMappingOrder(languageServer.getServerDefinition()))
                .thenComparing(languageServer -> languageServer.getServerDefinition().getId())
                .thenComparing(languageServer -> Objects.requireNonNullElse(languageServer.getServerWrapper().getInstanceLabel(), ""));
    }

    /**
     * Returns the semantic tokens of the first of the given answers, from the given one, which has semantic tokens:
     * the semantic tokens of one language server only, as their tokens can overlap, and as VS Code does. Later
     * answers are waited for only while the earlier ones have none, so that a slower language server doesn't delay the
     * semantic tokens of the first. An answer with no tokens, null or an empty list, as many language servers answer
     * for a file they have nothing for, lets the next language server's answer be used.
     * <p>
     * A language server before the first one with semantic tokens that gave no answer, or answered with an error, fails
     * the request, as VS Code does: the file keeps the colors it shows, instead of taking those of a later language
     * server, or none, until that language server answers again. The future completes with the first answer without
     * tokens when all the language servers answered without tokens, which removes the colors of the file.
     *
     * @param answers  the answers of the language servers, in their order.
     * @param index    the first answer to look at.
     * @param noTokens the first answer without tokens before the given answer, or null.
     * @return the semantic tokens of the first of the given answers which has semantic tokens.
     */
    private static @NotNull CompletableFuture<SemanticTokensData> firstSemanticTokens(@NotNull List<CompletableFuture<ServerAnswer>> answers,
                                                                                      int index,
                                                                                      @Nullable SemanticTokensData noTokens) {
        if (index == answers.size()) {
            // The language servers answered that the file has no semantic tokens
            return CompletableFuture.completedFuture(noTokens);
        }
        return answers.get(index).thenCompose(answer -> switch (answer.status()) {
            case ANSWERED -> hasTokens(answer.data())
                    ? CompletableFuture.completedFuture(answer.data())
                    : firstSemanticTokens(answers, index + 1, noTokens != null ? noTokens : answer.data());
            // Kept until the file changes, so that the error isn't asked for, and reported, again at each restart of
            // the highlighting
            case ERROR -> CompletableFuture.<SemanticTokensData>failedFuture(new ErrorAnswerException());
            // Not kept, so that the next highlighting pass asks again
            case NO_ANSWER -> CompletableFuture.<SemanticTokensData>failedFuture(CompletableFutures.noAnswer());
        });
    }

    /**
     * Returns true if the given answer of a language server has semantic tokens, and false when it is null or has none.
     */
    static boolean hasTokens(@Nullable SemanticTokensData data) {
        if (data == null) {
            return false;
        }
        var tokens = data.getSemanticTokens().getData();
        return tokens != null && !tokens.isEmpty();
    }

    /**
     * Keeps a request that a language server answered with an error until the file changes, as an answer is kept, so
     * that the next restarts of the highlighting, which other features ask for too, don't send it again, and report its
     * error again. A request that no language server answered is not kept.
     */
    @Override
    protected boolean isValidLSPFuture() {
        return super.isValidLSPFuture() || (isErrorAnswer(getFuture()) && checkValid());
    }

    /**
     * Returns true if the given future of semantic tokens failed because a language server answered with an error, and
     * false otherwise.
     */
    private static boolean isErrorAnswer(@Nullable CompletableFuture<?> future) {
        if (future == null || !future.isCompletedExceptionally() || future.isCancelled()) {
            return false;
        }
        try {
            future.join();
            return false;
        } catch (CompletionException e) {
            return ExceptionUtil.causedBy(e, ErrorAnswerException.class);
        } catch (CancellationException e) {
            return false;
        }
    }

    /**
     * The failure of a request that a language server answered with an error, which the support keeps until the file
     * changes. Its cause is the failure of a request that no language server answered, which
     * CompletableFutures.awaitWithCheckCanceled logs at the debug level only: {@link CancellationSupport} has reported
     * the error.
     */
    private static final class ErrorAnswerException extends RuntimeException {

        private ErrorAnswerException() {
            // No stack trace: the failure is expected
            super("A language server answered with an error", CompletableFutures.noAnswer(), false, false);
        }
    }

    /**
     * How a language server answered a semantic tokens request.
     */
    enum AnswerStatus {
        /**
         * The language server answered, with semantic tokens or with null.
         */
        ANSWERED,
        /**
         * The language server answered with an error, which is kept until the file changes.
         */
        ERROR,
        /**
         * The request was cancelled, by the client, or by the language server (ServerCancelled, ContentModified), or
         * failed without an answer of the language server: the next highlighting pass asks again.
         */
        NO_ANSWER
    }

    /**
     * The answer of a language server to a semantic tokens request.
     *
     * @param data   the semantic tokens that the language server answered, or null when it answered null, or didn't
     *               answer.
     * @param status how the language server answered.
     */
    record ServerAnswer(@Nullable SemanticTokensData data, @NotNull AnswerStatus status) {

        private static final ServerAnswer ERROR = new ServerAnswer(null, AnswerStatus.ERROR);
        private static final ServerAnswer NO_ANSWER = new ServerAnswer(null, AnswerStatus.NO_ANSWER);
    }

    /**
     * A semantic tokens request to a language server, which can be sent again, to the same language server: a restart
     * of the language server disposes the support of the file, which cancels the requests that are to be sent again.
     *
     * @param send             sends the request.
     * @param method           the method of the request.
     * @param toSemanticTokens gives the semantic tokens of an answer of the language server other than null, or null
     *                         when the answer doesn't fit the request, as edits that don't fit the semantic tokens they
     *                         are the edits of.
     * @param fallback         the request sent instead, when an answer doesn't fit the request, or null.
     * @param <T>              the type of the answers of the language server.
     */
    record ServerRequest<T>(@NotNull Supplier<CompletableFuture<T>> send,
                            @NotNull String method,
                            @NotNull Function<T, @Nullable SemanticTokens> toSemanticTokens,
                            @Nullable ServerRequest<SemanticTokens> fallback) {

        /**
         * Returns a request whose answer is the semantic tokens.
         *
         * @param send   sends the request.
         * @param method the method of the request.
         * @return a request whose answer is the semantic tokens.
         */
        static @NotNull ServerRequest<SemanticTokens> of(@NotNull Supplier<CompletableFuture<SemanticTokens>> send,
                                                         @NotNull String method) {
            return new ServerRequest<>(send, method, Function.identity(), null);
        }
    }

    private static CompletableFuture<ServerAnswer> getSemanticTokensFor(@NotNull SemanticTokensParams params,
                                                                        @Nullable Range wholeFile,
                                                                        @NotNull PsiFile file,
                                                                        @NotNull LanguageServerItem languageServer,
                                                                        @NotNull Map<LanguageServerWrapper, PreviousResult> previousResults,
                                                                        @NotNull CancellationSupport cancellationSupport) {
        // The parameters of this language server, with the Uri of the file it knows, which its retries reuse
        var textDocument = new TextDocumentIdentifier();
        // Update textDocument Uri with custom file Uri if needed
        updateTextDocumentUri(textDocument, file, languageServer);
        var registry = languageServer.getClientFeatures().getSemanticTokensFeature().getSemanticTokensCapabilityRegistry();
        if (wholeFile != null && registry.isSemanticTokensRangeOnly(file)) {
            // A language server which has semantic tokens for a range only gets the range of the whole file
            var rangeParams = new SemanticTokensRangeParams(textDocument, wholeFile);
            rangeParams.setWorkDoneToken(params.getWorkDoneToken());
            rangeParams.setPartialResultToken(params.getPartialResultToken());
            var request = ServerRequest.of(() -> languageServer.getTextDocumentService().semanticTokensRange(rangeParams),
                    LSPRequestConstants.TEXT_DOCUMENT_SEMANTIC_TOKENS_RANGE);
            return getSemanticTokensFor(request, languageServer, cancellationSupport, 0);
        }

        var fullParams = new SemanticTokensParams(textDocument);
        fullParams.setWorkDoneToken(params.getWorkDoneToken());
        fullParams.setPartialResultToken(params.getPartialResultToken());
        var fullRequest = ServerRequest.of(() -> languageServer.getTextDocumentService().semanticTokensFull(fullParams),
                LSPRequestConstants.TEXT_DOCUMENT_SEMANTIC_TOKENS_FULL);
        var serverWrapper = languageServer.getServerWrapper();
        PreviousResult previous = previousResults.get(serverWrapper);
        CompletableFuture<ServerAnswer> answer;
        if (previous != null && previous.server() == languageServer.getServer() && registry.isSemanticTokensFullDeltaSupported(file)) {
            // The edits since the last answer, applied to that answer; edits that don't fit it ask for full tokens
            var deltaParams = new SemanticTokensDeltaParams(textDocument, previous.resultId());
            deltaParams.setWorkDoneToken(params.getWorkDoneToken());
            deltaParams.setPartialResultToken(params.getPartialResultToken());
            var deltaRequest = new ServerRequest<>(() -> languageServer.getTextDocumentService().semanticTokensFullDelta(deltaParams),
                    LSPRequestConstants.TEXT_DOCUMENT_SEMANTIC_TOKENS_FULL_DELTA, previous::apply, fullRequest);
            answer = getSemanticTokensFor(deltaRequest, languageServer, cancellationSupport, 0);
        } else {
            answer = getSemanticTokensFor(fullRequest, languageServer, cancellationSupport, 0);
        }
        return answer.thenApply(serverAnswer -> {
            keepPreviousResult(serverAnswer, languageServer, previousResults);
            return serverAnswer;
        });
    }

    /**
     * Keeps the semantic tokens of the given answer of the given language server, when they have a result id, for its
     * next <code>textDocument/semanticTokens/full/delta</code> request. An answer without a result id, or with an error,
     * forgets the previous result, so that the next request is a <code>textDocument/semanticTokens/full</code> one. A
     * request that has no answer, as a cancelled one, keeps it.
     */
    private static void keepPreviousResult(@NotNull ServerAnswer answer,
                                           @NotNull LanguageServerItem languageServer,
                                           @NotNull Map<LanguageServerWrapper, PreviousResult> previousResults) {
        var serverWrapper = languageServer.getServerWrapper();
        switch (answer.status()) {
            case ANSWERED -> {
                SemanticTokens semanticTokens = answer.data() != null ? answer.data().getSemanticTokens() : null;
                LanguageServer server = languageServer.getServer();
                if (semanticTokens != null && semanticTokens.getResultId() != null && semanticTokens.getData() != null && server != null) {
                    previousResults.put(serverWrapper, new PreviousResult(server, semanticTokens.getResultId(), semanticTokens.getData()));
                } else {
                    previousResults.remove(serverWrapper);
                }
            }
            case ERROR -> previousResults.remove(serverWrapper);
            case NO_ANSWER -> {
                // The language server didn't answer: the result it knows is still the previous one
            }
        }
    }

    /**
     * Sends the given semantic tokens request to the given language server, and sends it again, after a delay which
     * doubles each time, at most {@value #MAX_RETRIES} times, while the language server cancels it itself
     * (ServerCancelled), as the client declares <code>serverCancelSupport</code>, whose request the LSP specification
     * asks the client to send again, or because its content was modified (ContentModified), which the specification
     * lets the client send again.
     */
    @VisibleForTesting
    static <T> CompletableFuture<ServerAnswer> getSemanticTokensFor(@NotNull ServerRequest<T> serverRequest,
                                                                    @NotNull LanguageServerItem languageServer,
                                                                    @NotNull CancellationSupport cancellationSupport,
                                                                    int retries) {
        CompletableFuture<T> request;
        CompletableFuture<T> answer;
        try {
            request = serverRequest.send().get();
            answer = cancellationSupport.execute(request, languageServer, serverRequest.method());
        } catch (CancellationException e) {
            // The request has been cancelled before it was sent (a ProcessCanceledException is one)
            return CompletableFuture.completedFuture(ServerAnswer.NO_ANSWER);
        } catch (RuntimeException e) {
            // The request could not be sent: it fails, which the highlighting logs, and the next pass asks again
            return CompletableFuture.failedFuture(e);
        }
        return answer.handleAsync((serverAnswer, error) -> {
            if (error != null && !isCancellation(error)) {
                // A failure without an answer of the language server, as of a request that can't be written to a
                // language server that stopped, which CancellationSupport doesn't report: the request fails, which the
                // highlighting logs, and the next pass asks again
                return CompletableFuture.<ServerAnswer>failedFuture(error);
            }
            if (error != null || !isDoneNormally(request)) {
                // The language server hasn't answered with tokens: the request was cancelled, or the language server
                // answered with an error, which CancellationSupport has reported, and completed with null instead
                if (isToBeSentAgain(request) && !cancellationSupport.isCanceled()) {
                    if (retries < MAX_RETRIES) {
                        return sendAgain(serverRequest, languageServer, cancellationSupport, retries);
                    }
                    LOGGER.debug("The language server '{}' cancelled {}, or found its content modified, {} times: it is not sent again",
                            languageServer.getServerDefinition().getDisplayName(), serverRequest.method(), MAX_RETRIES + 1);
                }
                return CompletableFuture.completedFuture(isAnsweredWithError(request) ? ServerAnswer.ERROR : ServerAnswer.NO_ANSWER);
            }
            if (serverAnswer == null) {
                // textDocument/semanticTokens/full, full/delta and range may return null
                return CompletableFuture.completedFuture(new ServerAnswer(null, AnswerStatus.ANSWERED));
            }
            SemanticTokens semanticTokens = serverRequest.toSemanticTokens().apply(serverAnswer);
            if (semanticTokens == null) {
                // The edits of a textDocument/semanticTokens/full/delta answer don't fit the semantic tokens they are the
                // edits of: a bug of the language server, whose full semantic tokens are asked for instead
                LOGGER.warn("The language server '{}' answered {} with edits that don't fit its previous semantic tokens: its full semantic tokens are asked for instead",
                        languageServer.getServerDefinition().getDisplayName(), serverRequest.method());
                return serverRequest.fallback() != null
                        ? getSemanticTokensFor(serverRequest.fallback(), languageServer, cancellationSupport, 0)
                        : CompletableFuture.completedFuture(new ServerAnswer(null, AnswerStatus.ANSWERED));
            }
            return CompletableFuture.completedFuture(new ServerAnswer(new SemanticTokensData(semanticTokens,
                    getLegend(languageServer),
                    languageServer.getSemanticTokensColorsProvider(),
                    languageServer.getClientFeatures().getSemanticTokensFeature()), AnswerStatus.ANSWERED));
        }).thenCompose(Function.identity());
    }

    /**
     * Sends the given semantic tokens request again, once the delay of the given retry is over, unless the client has
     * cancelled it meanwhile, as an edit or a refresh does, whose highlighting asks again itself.
     */
    private static <T> CompletableFuture<ServerAnswer> sendAgain(@NotNull ServerRequest<T> serverRequest,
                                                             @NotNull LanguageServerItem languageServer,
                                                             @NotNull CancellationSupport cancellationSupport,
                                                             int retries) {
        var answer = new CompletableFuture<ServerAnswer>();
        AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> {
            try {
                if (cancellationSupport.isCanceled()) {
                    answer.complete(ServerAnswer.NO_ANSWER);
                    return;
                }
                getSemanticTokensFor(serverRequest, languageServer, cancellationSupport, retries + 1)
                        .whenComplete((serverAnswer, error) -> {
                            if (error != null) {
                                answer.completeExceptionally(error);
                            } else {
                                answer.complete(serverAnswer);
                            }
                        });
            } catch (Throwable e) {
                // The answer would never complete, and the highlighting would wait for it until the file changes
                answer.completeExceptionally(e);
            }
        }, RETRY_DELAY_MILLIS << retries, TimeUnit.MILLISECONDS);
        return answer;
    }

    /**
     * Returns true if the given failure is a cancellation of the request, by the client, and false otherwise.
     */
    private static boolean isCancellation(@NotNull Throwable error) {
        // A ProcessCanceledException is a CancellationException
        return ExceptionUtil.causedBy(error, CancellationException.class);
    }

    /**
     * Returns true if the given failed request is to be sent again: the language server cancelled it itself
     * (ServerCancelled), or answered that its content was modified (ContentModified), and false otherwise.
     */
    private static boolean isToBeSentAgain(@NotNull CompletableFuture<?> request) {
        if (!request.isCompletedExceptionally() || request.isCancelled()) {
            return false;
        }
        try {
            request.join();
            return false;
        } catch (CompletionException e) {
            return e.getCause() instanceof ResponseErrorException error
                    && (CancellationUtil.isServerCancelled(error) || CancellationUtil.isContentModified(error));
        } catch (CancellationException e) {
            return false;
        }
    }

    /**
     * Returns true if the language server answered the given failed request with an error other than a cancellation
     * (RequestCancelled, ServerCancelled) or ContentModified, and false otherwise: a cancelled request, or one that
     * failed without an answer of the language server, as when it stopped, is asked again.
     */
    private static boolean isAnsweredWithError(@NotNull CompletableFuture<?> request) {
        if (!request.isCompletedExceptionally() || request.isCancelled()) {
            return false;
        }
        try {
            request.join();
            return false;
        } catch (CompletionException e) {
            return e.getCause() instanceof ResponseErrorException error
                    && !CancellationUtil.isRequestCancelled(error)
                    && !CancellationUtil.isContentModified(error);
        } catch (CancellationException e) {
            return false;
        }
    }

    @NotNull
    private static SemanticTokensLegend getLegend(LanguageServerItem languageServer) {
        var semanticTokenFeature = languageServer.getClientFeatures().getSemanticTokensFeature();
        SemanticTokensLegend legend = semanticTokenFeature.getLegend();
        if (legend != null) {
            return legend;
        }
        var serverCapabilities = languageServer.getServerCapabilities();
        if (serverCapabilities != null &&
                serverCapabilities.getSemanticTokensProvider() != null &&
                serverCapabilities.getSemanticTokensProvider().getLegend() != null) {
            return serverCapabilities.getSemanticTokensProvider().getLegend();
        }
        return DEFAULT_LEGEND;
    }

}
