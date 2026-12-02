/*******************************************************************************
 * Copyright (c) 2024-2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 * FalsePattern - Performance improvements for huge files
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import com.intellij.codeInsight.daemon.impl.HighlightVisitor;
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.colors.CodeInsightColors;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import org.eclipse.lsp4j.SemanticTokensParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitUnlessWriteActionPending;

/**
 * LSP 'textDocument/semanticTokens' support by implementing IntelliJ {@link HighlightVisitor}.
 *
 * <p>
 * Implementing {@link HighlightVisitor} gives the capability to have an existing highlighter
 * (custom highlighter, TextMate highlighter) and add semantic coloration.
 * </p>
 *
 * <p>
 * <b>Threading note:</b> {@link #analyze} is invoked inside a read action (via
 * {@code GeneralHighlightingPass} → {@code DumbService.runReadActionInSmartMode}).
 * We must not hold the read lock while blocking on the LSP future, otherwise any
 * pending write action (e.g. opening the Git Push dialog) will be blocked on the
 * EDT, causing a visible UI freeze.
 * <br>
 * We use {@link ProgressIndicatorUtils#awaitWithCheckCanceled} because it cooperates with
 * IntelliJ's read/write lock protocol: it yields to write actions by throwing
 * {@link ProcessCanceledException} when the current progress indicator is
 * cancelled, allowing the framework to release the read lock and reschedule
 * the highlighting pass once the write action completes.
 * <br>
 * The IDE doesn't always cancel the pass for a write action that waits for the lock (#2017). So the wait also gives
 * way when a write action is pending: the pass then keeps the colors shown last, and restarts once the semantic tokens
 * come.
 * </p>
 *
 * <p>
 * <b>Stale token protection — two layers:</b>
 * <ol>
 *   <li><b>Stamp check (primary):</b> {@link #getSemanticTokens} captures the file's
 *       modification stamp before awaiting the LSP future. If the stamp changed while
 *       waiting, it drops the answer and returns the tokens shown last, whose tokens of
 *       an earlier text are applied only where that text is unchanged (see
 *       {@link UnchangedText}). The stamp is then threaded through to
 *       {@link #highlightSemanticTokens}, which re-checks it immediately before
 *       applying any highlights. If the document changed in the narrow window between
 *       those two points, no token is applied in that pass.</li>
 *   <li><b>Defensive guards (safety net):</b> {@link SemanticTokensData#highlight} and
 *       {@link LazyHighlightInfo#resolve} both validate that computed offsets are
 *       within the current document bounds before creating a
 *       {@link com.intellij.codeInsight.daemon.impl.HighlightInfo}.
 *       This covers the rare race where a write action lands in the narrow window
 *       between the two stamp checks (e.g. between the document-length snapshot in
 *       {@code SemanticTokensData} and the one in {@code highlightSemanticTokens}).</li>
 * </ol>
 * In both cases IntelliJ will reschedule the highlighting pass and the next pass
 * will produce correct results.
 * </p>
 */
@ApiStatus.Internal
public class LSPSemanticTokensHighlightVisitor implements HighlightVisitor {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPSemanticTokensHighlightVisitor.class);

    // How long the first highlighting of a file waits for the semantic tokens of the whole file before it asks for those
    // of its visible range too, as VS Code does: a language server that answers quickly is asked once
    private static final long VISIBLE_RANGE_DELAY_MILLIS = 100;
    // The delay that the highlighting waits: a test of a server which answers at once makes it long, as a slow runner
    // can take more than the default to bring the answer
    private static volatile long visibleRangeDelayMillis = VISIBLE_RANGE_DELAY_MILLIS;

    private @Nullable SemanticTokensData semanticTokens;

    @Override
    public boolean suitableForFile(@NotNull PsiFile file) {
        return LanguageServersRegistry.getInstance().isFileSupported(file);
    }

    private HighlightInfoHolder holder;
    private PsiSemanticHighlights psiHighlights;

    @Override
    public boolean analyze(@NotNull PsiFile file,
                           boolean updateWholeFile,
                           @NotNull HighlightInfoHolder holder,
                           @NotNull Runnable action) {
        // The highlighting of the file has run since its restarts so far, which tells a restart that IntelliJ lost
        if (LSPFileSupport.hasSupport(file)) {
            LSPFileSupport.getSupport(file).highlightingStarts();
        }
        if (ProjectIndexingManager.canExecuteLSPFeature(file) != ExecuteLSPFeatureStatus.NOW) {
            return true;
        }
        try {
            this.psiHighlights = null;
            this.holder = null;
            this.semanticTokens = null;

            var document = LSPIJUtils.getDocument(file.getVirtualFile());
            SemanticTokensResult result = document != null
                    ? getSemanticTokens(file, document, holder.getAnnotationSession().getPriorityRange())
                    : null;
            if (result != null) {
                this.semanticTokens = result.data();
                if (!result.data().shouldVisitPsiElement(file)) {
                    // The PsiFile must highlight without using HighlightVisitor#visit(PsiElement)
                    // e.g. TextMate or PlainText files.
                    highlightSemanticTokens(file, document, result, holder);
                    this.psiHighlights = null;
                    this.holder = null;
                } else {
                    // The PsiFile is a custom PsiFile with proper tokenization of PsiElements;
                    // highlighting is driven by HighlightVisitor#visit(PsiElement).
                    this.psiHighlights = highlightSemanticTokens(file, document, result, null);
                    this.holder = holder;
                }
            }
            action.run();
        } finally {
            this.holder = null;
            this.psiHighlights = null;
        }
        return true;
    }

    @Override
    public void visit(@NotNull PsiElement element) {
        if (semanticTokens == null || psiHighlights == null || !semanticTokens.isEligibleForSemanticHighlighting(element)) {
            // The current PsiElement must not be highlighted with semantic tokens.
            return;
        }
        int start = element.getTextOffset();
        if (start < 0) {
            return;
        }
        // The highlights of the tokens which start in the element: their colors, and the strikethrough of the
        // deprecated ones
        psiHighlights.addTo(holder, start, start + element.getTextLength());
    }

    /**
     * Pairs {@link SemanticTokensData} with the file modification stamp captured at
     * fetch time, and with the text of the file that the tokens were computed for.
     * Threading the stamp through to {@link #highlightSemanticTokens}
     * allows a second staleness check right before highlights are applied, without
     * an extra {@code getModificationStamp()} call.
     *
     * @param data              the semantic tokens.
     * @param modificationStamp the modification stamp of the file at fetch time.
     * @param tokensText        the text of the file that the semantic tokens were computed for: the text of the
     *                          file at fetch time, or an earlier one when the tokens are those shown last.
     */
    private record SemanticTokensResult(@NotNull SemanticTokensData data,
                                        long modificationStamp,
                                        @NotNull CharSequence tokensText) {}

    /**
     * Fetches semantic tokens from the LSP server for the given file.
     *
     * <p>
     * This method is called from {@link #analyze}, which runs inside a read action.
     * {@code awaitWithCheckCanceled} integrates with
     * IntelliJ's concurrency model: when a write action is requested, the current
     * progress indicator is cancelled → ProcessCanceledException is thrown →
     * the read lock is released → the write action can proceed immediately.
     * <br>
     * IntelliJ will reschedule the GeneralHighlightingPass (and therefore this
     * visitor) once the write action completes, so semantic tokens will still be
     * applied — just after a short delay.
     * </p>
     *
     * <p>
     * When the request has no answer, because it failed, or was cancelled (for instance by
     * {@code workspace/semanticTokens/refresh}, which asks again), the tokens shown last are
     * returned, so that the pass keeps the semantic colors of the file instead of removing them.
     * </p>
     *
     * <p>
     * The first highlighting of a file shows the semantic tokens of its visible range when they come first, see
     * {@link #getVisibleRangeSemanticTokens}.
     * </p>
     *
     * @param file         the PSI file for which semantic tokens are requested
     * @param document     the document of the file
     * @param visibleRange the range of the file that the highlighting does first: the visible one
     * @return the semantic tokens data paired with the modification stamp at fetch
     *         time, or {@code null} if the file has none
     * @throws ProcessCanceledException if the progress indicator is cancelled
     *                                  (e.g. a write action is pending); the caller
     *                                  (IntelliJ's highlighting framework) handles
     *                                  the reschedule automatically
     */
    private static @Nullable SemanticTokensResult getSemanticTokens(@NotNull PsiFile file,
                                                                    @NotNull Document document,
                                                                    @NotNull TextRange visibleRange) {
        LSPSemanticTokensSupport semanticTokensSupport = LSPFileSupport.getSupport(file).getSemanticTokensSupport();
        var params = new SemanticTokensParams(new TextDocumentIdentifier());
        CompletableFuture<SemanticTokensData> semanticTokensFuture = semanticTokensSupport.getSemanticTokens(params);

        // Capture the modification stamp before waiting so we can detect file edits
        // that occurred while the LSP server was responding.
        final long modificationStampBefore = file.getModificationStamp();

        SemanticTokensResult visibleRangeTokens = getVisibleRangeSemanticTokens(file, document, visibleRange,
                semanticTokensSupport, semanticTokensFuture, modificationStampBefore);
        if (visibleRangeTokens != null) {
            return visibleRangeTokens;
        }

        try {
            // Wait for the LSP future while cooperating with IntelliJ's lock model.
            // See class Javadoc for a detailed explanation of why this is safe.
            if (!awaitUnlessWriteActionPending(semanticTokensFuture)) {
                // A write action waits for the read lock of the pass, which the IDE didn't cancel (#2017): give way,
                // keep the colors shown last, and show the semantic tokens once they come
                var fileSupport = LSPFileSupport.getSupport(file);
                semanticTokensFuture.whenComplete((tokens, error) ->
                        fileSupport.restartDaemonCodeAnalyzerForSemanticTokensRefresh(LSPFileSupport.NO_CANCELLABLE_CHECKER));
                return getShownSemanticTokens(semanticTokensSupport, modificationStampBefore);
            }

        } catch (ProcessCanceledException e) {
            // A write action requested priority, or the pass was cancelled for another
            // reason (e.g. the editor was closed). Do NOT cancel the LSP future here:
            // the server response may arrive before the next rescheduled pass, in which
            // case it will be served from the support's internal cache at no extra cost.
            throw e;

        } catch (CancellationException e) {
            // The CompletableFuture itself was cancelled: keep the tokens shown last. A refresh or an edit
            // cancels the requests of the future, not the future, which then completes without an answer
            // (see below).
            return getShownSemanticTokens(semanticTokensSupport, modificationStampBefore);
        }

        // Primary staleness check: if the file was modified while we were waiting,
        // the answer no longer matches the document. Discard this answer, keep the
        // tokens shown last, and let the next highlighting pass request fresh ones.
        if (file.getModificationStamp() != modificationStampBefore) {
            semanticTokensSupport.cancel();
            return getShownSemanticTokens(semanticTokensSupport, file.getModificationStamp());
        }

        if (!isDoneNormally(semanticTokensFuture)) {
            // No language server answered: its request was cancelled, by the client (as a refresh or an edit
            // do) or by the language server itself (ServerCancelled, ContentModified), and the next pass asks
            // again; or the language server answered with an error, which the support keeps until the file
            // changes. Until then, keep the tokens shown last.
            return getShownSemanticTokens(semanticTokensSupport, modificationStampBefore);
        }
        SemanticTokensData data = semanticTokensFuture.getNow(null);
        if (data == null) {
            // The language servers answered that the file has no semantic tokens
            semanticTokensSupport.setShownTokens(null);
            return null;
        }
        CharSequence text = document.getImmutableCharSequence();
        semanticTokensSupport.setShownTokens(new LSPSemanticTokensSupport.ShownSemanticTokens(data, text));
        // Return the data together with the stamp so highlightSemanticTokens()
        // can perform its own staleness check before applying any highlights.
        return new SemanticTokensResult(data, modificationStampBefore, text);
    }

    /**
     * Returns the semantic tokens of the visible range of the file, at its first highlighting, when they come before
     * those of the whole file, and null otherwise.
     * <p>
     * The first answer for a large file can take a while, and until then the file has no semantic colors. So, as VS
     * Code does, the first highlighting of a file that is not visible whole, when the semantic tokens of the whole file
     * haven't come after {@value #VISIBLE_RANGE_DELAY_MILLIS} ms, also asks for the semantic tokens of its visible
     * range, from language servers that have both requests. If they come first, it shows them, and restarts once the
     * semantic tokens of the whole file come, which then replace them. Later highlightings show the colors shown last
     * while they wait.
     * </p>
     *
     * @param file                  the PSI file
     * @param document              the document of the file
     * @param visibleRange          the range of the file that the highlighting does first: the visible one
     * @param semanticTokensSupport the semantic tokens support of the file
     * @param semanticTokensFuture  the semantic tokens of the whole file
     * @param modificationStamp     the modification stamp of the file when they were asked for
     * @return the semantic tokens of the visible range of the file, or null
     */
    private static @Nullable SemanticTokensResult getVisibleRangeSemanticTokens(@NotNull PsiFile file,
                                                                                @NotNull Document document,
                                                                                @NotNull TextRange visibleRange,
                                                                                @NotNull LSPSemanticTokensSupport semanticTokensSupport,
                                                                                @NotNull CompletableFuture<SemanticTokensData> semanticTokensFuture,
                                                                                long modificationStamp) {
        if (semanticTokensFuture.isDone()
                || semanticTokensSupport.getShownTokens() != null
                || visibleRange.isEmpty()
                || visibleRange.getStartOffset() <= 0 && visibleRange.getEndOffset() >= document.getTextLength()) {
            // The semantic tokens of the whole file are there, or the colors shown last show while they come, or the
            // whole file is visible
            return null;
        }
        // The failures are not reported here: the semantic tokens of the whole file are waited for again, as usual,
        // and those of the visible range just don't show
        var wholeFileDone = semanticTokensFuture.handle((tokens, error) -> null);
        if (!awaitFirstDone(wholeFileDone, new CompletableFuture<>().completeOnTimeout(null, visibleRangeDelayMillis, TimeUnit.MILLISECONDS))
                || semanticTokensFuture.isDone()) {
            return null;
        }
        CompletableFuture<SemanticTokensData> visibleRangeFuture = semanticTokensSupport.getSemanticTokens(LSPIJUtils.toRange(visibleRange, document));
        if (!awaitFirstDone(wholeFileDone, visibleRangeFuture.handle((tokens, error) -> null))
                || semanticTokensFuture.isDone()
                || !isDoneNormally(visibleRangeFuture)) {
            // The semantic tokens of the whole file came first, or those of the visible range have no answer
            return null;
        }
        SemanticTokensData data = visibleRangeFuture.getNow(null);
        if (!LSPSemanticTokensSupport.hasTokens(data) || file.getModificationStamp() != modificationStamp) {
            return null;
        }
        CharSequence text = document.getImmutableCharSequence();
        semanticTokensSupport.setShownTokens(new LSPSemanticTokensSupport.ShownSemanticTokens(data, text));
        // Show the semantic tokens of the whole file once they come
        var fileSupport = LSPFileSupport.getSupport(file);
        semanticTokensFuture.whenComplete((tokens, error) ->
                fileSupport.restartDaemonCodeAnalyzerForSemanticTokensRefresh(LSPFileSupport.NO_CANCELLABLE_CHECKER));
        return new SemanticTokensResult(data, modificationStamp, text);
    }

    /**
     * Sets how long the first highlighting of a file waits for the semantic tokens of the whole file before it asks
     * for those of its visible range, or the default with a negative value.
     *
     * @param millis the delay in milliseconds, or a negative value for the default.
     */
    @TestOnly
    static void setVisibleRangeDelayMillis(long millis) {
        visibleRangeDelayMillis = millis >= 0 ? millis : VISIBLE_RANGE_DELAY_MILLIS;
    }

    /**
     * Waits for the first of the given futures to be done, which never fail, while cooperating with IntelliJ's lock
     * model as {@link #getSemanticTokens} does, and returns true; or returns false when a future was cancelled, or
     * when a write action waits for the read lock.
     *
     * @throws ProcessCanceledException if the progress indicator is cancelled
     */
    private static boolean awaitFirstDone(@NotNull CompletableFuture<?> first, @NotNull CompletableFuture<?> second) {
        try {
            return awaitUnlessWriteActionPending(CompletableFuture.anyOf(first, second));
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return false;
        }
    }

    /**
     * Returns the semantic tokens that the highlighting of the file shows, for the given modification stamp of the
     * file, or null when it shows none.
     */
    private static @Nullable SemanticTokensResult getShownSemanticTokens(@NotNull LSPSemanticTokensSupport semanticTokensSupport,
                                                                         long modificationStamp) {
        var shownTokens = semanticTokensSupport.getShownTokens();
        return shownTokens != null ? new SemanticTokensResult(shownTokens.data(), modificationStamp, shownTokens.text()) : null;
    }

    /**
     * Applies semantic token highlights to the given file.
     *
     * <p>The modification stamp carried by {@code result} is re-checked immediately
     * before any highlight is created. If the file was edited in the narrow window
     * between {@link #getSemanticTokens} returning and this method being called, the
     * tokens are already stale and none of them is applied in this pass, which
     * returns no highlights. The defensive guards in
     * {@link SemanticTokensData#highlight} and {@link LazyHighlightInfo#resolve} cover
     * the even narrower race where a write action arrives mid-highlight.</p>
     *
     * @param file     the PSI file
     * @param document the document of the file
     * @param result   the tokens + stamp returned by {@link #getSemanticTokens}
     * @param holder   the highlight holder, or {@code null} for the lazy (PSI-driven) path
     * @return the highlights of the tokens, which the visit of the PSI elements adds (lazy path), or {@code null}
     *         (direct path or stale tokens)
     */
    private static @Nullable PsiSemanticHighlights highlightSemanticTokens(@NotNull PsiFile file,
                                                                         @NotNull Document document,
                                                                         @NotNull SemanticTokensResult result,
                                                                         @Nullable HighlightInfoHolder holder) {

        // Secondary staleness check: apply no token if the document changed
        // between getSemanticTokens() and now. Applying tokens from a previous document
        // version would produce inverted or out-of-bounds offsets and cause
        // IllegalArgumentException inside HighlightInfo (see issue #1440).
        if (file.getModificationStamp() != result.modificationStamp()) {
            return null;
        }

        if (holder != null) {
            // Direct highlight path (TextMate / PlainText files).
            // LazyHighlightInfo.resolve() returns null for invalid ranges (defensive
            // guard for the rare race described in the class Javadoc); skip those.
            result.data().highlight(file, document, result.tokensText(), new LazyHighlightInfo.Consumer() {
                @Override
                public void accept(int start, int end, TextAttributesKey colorKey) {
                    add(holder, start, end, colorKey);
                }

                @Override
                public void acceptDeprecated(int start, int end) {
                    // The strikethrough of a deprecated token, on top of its color
                    add(holder, start, end, CodeInsightColors.DEPRECATED_ATTRIBUTES);
                }
            });
            return null;
        } else {
            // Lazy highlight path (custom PSI files): the highlights of all the tokens, in the order of their start
            // offsets; visit() adds those which start in each PsiElement.
            //
            // The document length is snapshotted here. A write action arriving after this
            // line could shrink the document; the guard in SemanticTokensData.highlight()
            // rejects out-of-bounds tokens, and PsiSemanticHighlights covers the remaining
            // window between that snapshot and this one.
            var highlights = new PsiSemanticHighlights(document.getTextLength());
            result.data().highlight(file, document, result.tokensText(), highlights);
            highlights.sortByStart();
            return highlights;
        }
    }

    private static void add(@NotNull HighlightInfoHolder holder, int start, int end, @NotNull TextAttributesKey colorKey) {
        var info = LazyHighlightInfo.resolve(start, end, colorKey);
        if (info != null) {
            holder.add(info);
        }
    }

    @Override
    public @NotNull HighlightVisitor clone() {
        return new LSPSemanticTokensHighlightVisitor();
    }
}
