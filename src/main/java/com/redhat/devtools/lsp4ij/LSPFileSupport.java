/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileEditor.FileEditor;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.psi.PsiFile;
import com.intellij.util.Alarm;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.messages.MessageBusConnection;
import com.redhat.devtools.lsp4ij.client.CoalesceByKey;
import com.redhat.devtools.lsp4ij.features.callHierarchy.LSPCallHierarchyIncomingCallsSupport;
import com.redhat.devtools.lsp4ij.features.callHierarchy.LSPCallHierarchyOutgoingCallsSupport;
import com.redhat.devtools.lsp4ij.features.callHierarchy.LSPPrepareCallHierarchySupport;
import com.redhat.devtools.lsp4ij.features.codeAction.intention.LSPIntentionCodeActionSupport;
import com.redhat.devtools.lsp4ij.features.codeLens.LSPCodeLensSupport;
import com.redhat.devtools.lsp4ij.features.color.LSPColorSupport;
import com.redhat.devtools.lsp4ij.features.color.LSPColorPresentationSupport;
import com.redhat.devtools.lsp4ij.features.completion.LSPCompletionSupport;
import com.redhat.devtools.lsp4ij.features.declaration.LSPDeclarationSupport;
import com.redhat.devtools.lsp4ij.features.inlineCompletion.LSPInlineCompletionSupport;
import com.redhat.devtools.lsp4ij.features.documentLink.LSPDocumentLinkSupport;
import com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolSupport;
import com.redhat.devtools.lsp4ij.features.documentation.LSPHoverSupport;
import com.redhat.devtools.lsp4ij.features.foldingRange.LSPFoldingRangeSupport;
import com.redhat.devtools.lsp4ij.features.formatting.LSPFormattingSupport;
import com.redhat.devtools.lsp4ij.features.formatting.LSPOnTypeFormattingSupport;
import com.redhat.devtools.lsp4ij.features.highlight.LSPHighlightSupport;
import com.redhat.devtools.lsp4ij.features.implementation.LSPImplementationSupport;
import com.redhat.devtools.lsp4ij.features.inlayhint.LSPInlayHintsSupport;
import com.redhat.devtools.lsp4ij.features.navigation.LSPDefinitionSupport;
import com.redhat.devtools.lsp4ij.features.references.LSPReferenceSupport;
import com.redhat.devtools.lsp4ij.features.rename.LSPPrepareRenameSupport;
import com.redhat.devtools.lsp4ij.features.rename.LSPRenameSupport;
import com.redhat.devtools.lsp4ij.features.selectionRange.LSPSelectionRangeSupport;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokensSupport;
import com.redhat.devtools.lsp4ij.features.signatureHelp.LSPSignatureHelpSupport;
import com.redhat.devtools.lsp4ij.features.typeDefinition.LSPTypeDefinitionSupport;
import com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPPrepareTypeHierarchySupport;
import com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPTypeHierarchySubtypesSupport;
import com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPTypeHierarchySupertypesSupport;
import org.eclipse.lsp4j.jsonrpc.CancelChecker;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.concurrency.CancellablePromise;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * LSP file support stored in the opened {@link PsiFile} with key "lsp.file.support"
 * which manages and caches LSP textDocument requests like codeLens, inlayHint, color futures, etc.
 */
@ApiStatus.Internal
public class LSPFileSupport extends UserDataHolderBase implements Disposable {

    public static final @NotNull CancelChecker NO_CANCELLABLE_CHECKER = () -> {
    };
    private static final Key<LSPFileSupport> LSP_FILE_SUPPORT_KEY = Key.create("lsp.file.support");
    /**
     * How long a restart of the highlighting of the file waits at most for more requests to restart it, which it then
     * runs for too, in milliseconds.
     */
    private static final long RESTART_DEBOUNCE_MILLIS = 2000;
    /**
     * How long a restart of the highlighting of the file that a language server's
     * <code>workspace/semanticTokens/refresh</code> asks for waits at most, in milliseconds: the semantic tokens of a
     * visible editor are to be refreshed promptly, which is about as long as the highlighting waits after typing.
     */
    private static final long SEMANTIC_TOKENS_REFRESH_DELAY_MILLIS = 300;
    /**
     * How many times the highlighting of the file restarts again when IntelliJ lost a restart, see
     * {@link #restartDaemonCodeAnalyzerOnTheEdt}.
     */
    private static final int MAX_LOST_RESTARTS = 2;
    private final PsiFile file;
    private final LSPCodeLensSupport codeLensSupport;
    private final LSPInlayHintsSupport inlayHintsSupport;
    private final LSPColorSupport colorSupport;
    private final LSPColorPresentationSupport colorPresentationSupport;
    private final LSPFoldingRangeSupport foldingRangeSupport;
    private final LSPSelectionRangeSupport selectionRangeSupport;
    private final LSPFormattingSupport formattingSupport;
    private final LSPOnTypeFormattingSupport onTypeFormattingSupport;
    private final LSPHighlightSupport highlightSupport;
    private final LSPSignatureHelpSupport signatureHelpSupport;
    private final LSPDocumentLinkSupport documentLinkSupport;
    private final LSPHoverSupport hoverSupport;
    private final LSPIntentionCodeActionSupport intentionCodeActionSupport;
    private final LSPPrepareRenameSupport prepareRenameSupport;
    private final LSPRenameSupport renameSupport;
    private final LSPCompletionSupport completionSupport;
    private final LSPInlineCompletionSupport inlineCompletionSupport;
    private final LSPImplementationSupport implementationSupport;
    private final LSPReferenceSupport referenceSupport;
    private final LSPDefinitionSupport definitionSupport;
    private final LSPDeclarationSupport declarationSupport;
    private final LSPTypeDefinitionSupport typeDefinitionSupport;
    private final LSPSemanticTokensSupport semanticTokensSupport;
    private final LSPDocumentSymbolSupport documentSymbolSupport;
    private final LSPPrepareCallHierarchySupport prepareCallHierarchySupport;
    private final LSPCallHierarchyIncomingCallsSupport callHierarchyIncomingCallsSupport;
    private final LSPCallHierarchyOutgoingCallsSupport callHierarchyOutgoingCallsSupport;
    private final LSPPrepareTypeHierarchySupport prepareTypeHierarchySupport;
    private final LSPTypeHierarchySubtypesSupport typeHierarchySubtypesSupport;
    private final LSPTypeHierarchySupertypesSupport typeHierarchySupertypesSupport;
    private final List<Key<?>> keys = new ArrayList<>();
    private volatile Alarm refreshPsiFileAlarm = null;
    // How long a restart of the highlighting of the file waits for more requests, which only a test changes
    private volatile long restartDebounceMillis = RESTART_DEBOUNCE_MILLIS;
    // Runs where the highlighting of the file restarts, which only a test sets
    private volatile @Nullable Runnable restartHook;
    // The last restart of the highlighting of the file that the debounce submitted, which only a test reads
    private volatile @Nullable CancellablePromise<Boolean> lastRestart;
    // Whether a restart of the highlighting of the file is pending, when it runs, in System.nanoTime(), and the cancel
    // checkers of the requests that it runs for, guarded by this. The restart is pending until it takes its requests:
    // a request that comes later, even while the restart runs, asks for a restart of its own
    private boolean restartPending;
    private long pendingRestartTime;
    private final List<CancelChecker> pendingRestartCancelCheckers = new ArrayList<>();
    // Runs once a restart has taken its requests and submitted the restart, which only a test sets
    private volatile @Nullable Runnable restartTakenHook;
    // The restarts of the highlighting of the file, and how many of them there were when its highlighting last started,
    // so that a restart that IntelliJ lost can be told
    private final AtomicInteger restarts = new AtomicInteger();
    private volatile int highlightedRestarts;
    // Watches the daemon until the highlighting of the file has run since the last restart, and how many times the
    // highlighting restarted again since, on the EDT only
    private @Nullable MessageBusConnection restartWatch;
    private int lostRestarts;
    private boolean disposed;

    private LSPFileSupport(@NotNull PsiFile file) {
        this.file = file;
        this.codeLensSupport = new LSPCodeLensSupport(file);
        this.inlayHintsSupport = new LSPInlayHintsSupport(file);
        this.colorSupport = new LSPColorSupport(file);
        this.colorPresentationSupport = new LSPColorPresentationSupport(file);
        this.foldingRangeSupport = new LSPFoldingRangeSupport(file);
        this.selectionRangeSupport = new LSPSelectionRangeSupport(file);
        this.formattingSupport = new LSPFormattingSupport(file);
        this.onTypeFormattingSupport = new LSPOnTypeFormattingSupport(file);
        this.highlightSupport = new LSPHighlightSupport(file);
        this.signatureHelpSupport = new LSPSignatureHelpSupport(file);
        this.documentLinkSupport = new LSPDocumentLinkSupport(file);
        this.hoverSupport = new LSPHoverSupport(file);
        this.intentionCodeActionSupport = new LSPIntentionCodeActionSupport(file);
        this.prepareRenameSupport = new LSPPrepareRenameSupport(file);
        this.renameSupport = new LSPRenameSupport(file);
        this.completionSupport = new LSPCompletionSupport(file);
        this.inlineCompletionSupport = new LSPInlineCompletionSupport(file);
        this.implementationSupport = new LSPImplementationSupport(file);
        this.referenceSupport = new LSPReferenceSupport(file);
        this.definitionSupport = new LSPDefinitionSupport(file);
        this.declarationSupport = new LSPDeclarationSupport(file);
        this.typeDefinitionSupport = new LSPTypeDefinitionSupport(file);
        this.semanticTokensSupport = new LSPSemanticTokensSupport(file);
        this.documentSymbolSupport = new LSPDocumentSymbolSupport(file);
        this.prepareCallHierarchySupport = new LSPPrepareCallHierarchySupport(file);
        this.callHierarchyIncomingCallsSupport = new LSPCallHierarchyIncomingCallsSupport(file);
        this.callHierarchyOutgoingCallsSupport = new LSPCallHierarchyOutgoingCallsSupport(file);
        this.prepareTypeHierarchySupport = new LSPPrepareTypeHierarchySupport(file);
        this.typeHierarchySubtypesSupport = new LSPTypeHierarchySubtypesSupport(file);
        this.typeHierarchySupertypesSupport = new LSPTypeHierarchySupertypesSupport(file);
        file.putUserData(LSP_FILE_SUPPORT_KEY, this);
        // When project is disposed, we dispose the LSP file support
        Disposer.register(file.getProject(), this);

    }

    /**
     * Return the existing LSP file support for the given Psi file, or create a new one if necessary.
     *
     * @param file the Psi file.
     * @return the existing LSP file support for the given Psi file, or create a new one if necessary.
     */
    public static @NotNull LSPFileSupport getSupport(@NotNull PsiFile file) {
        LSPFileSupport support = file.getUserData(LSP_FILE_SUPPORT_KEY);
        if (support == null) {
            // create LSP support by taking care of multiple threads which could call it.
            support = createSupport(file);
        }
        return support;
    }

    private synchronized static @NotNull LSPFileSupport createSupport(@NotNull PsiFile file) {
        LSPFileSupport support = file.getUserData(LSP_FILE_SUPPORT_KEY);
        if (support != null) {
            return support;
        }
        return new LSPFileSupport(file);
    }

    /**
     * Returns true if the given Psi file has LSP support and false otherwise.
     *
     * @param file the Psi file.
     * @return true if the given Psi file has LSP support and false otherwise.
     */
    public static boolean hasSupport(@NotNull PsiFile file) {
        return file.getUserData(LSP_FILE_SUPPORT_KEY) != null;
    }

    @Override
    public void dispose() {
        this.disposed = true;
        // cancel all LSP requests
        file.putUserData(LSP_FILE_SUPPORT_KEY, null);
        getCodeLensSupport().cancel();
        getInlayHintsSupport().cancel();
        getColorSupport().cancel();
        getColorPresentationSupport().cancel();
        getFoldingRangeSupport().cancel();
        getSelectionRangeSupport().cancel();
        getFormattingSupport().cancel();
        getOnTypeFormattingSupport().cancel();
        getHighlightSupport().cancel();
        getSignatureHelpSupport().cancel();
        getDocumentLinkSupport().cancel();
        getHoverSupport().cancel();
        getIntentionCodeActionSupport().cancel();
        getPrepareRenameSupport().cancel();
        getRenameSupport().cancel();
        getCompletionSupport().cancel();
        getImplementationSupport().cancel();
        getReferenceSupport().cancel();
        getDeclarationSupport().cancel();
        getTypeDefinitionSupport().cancel();
        getSemanticTokensSupport().cancel();
        getDocumentSymbolSupport().cancel();
        getPrepareCallHierarchySupport().cancel();
        getCallHierarchyIncomingCallsSupport().cancel();
        getCallHierarchyOutgoingCallsSupport().cancel();
        getPrepareTypeHierarchySupport().cancel();
        getTypeHierarchySubtypesSupport().cancel();
        getTypeHierarchySupertypesSupport().cancel();
        for (var key : keys) {
            var value = super.getUserData(key);
            if (value instanceof Disposable disposable) {
                disposable.dispose();
            }
        }
    }

    /**
     * Returns the LSP codeLens support.
     *
     * @return the LSP codeLens support.
     */
    public LSPCodeLensSupport getCodeLensSupport() {
        return codeLensSupport;
    }

    /**
     * Returns the LSP inlayHint support.
     *
     * @return the LSP inlayHint support.
     */
    public LSPInlayHintsSupport getInlayHintsSupport() {
        return inlayHintsSupport;
    }

    /**
     * Returns the LSP color support.
     *
     * @return the LSP color support.
     */
    public LSPColorSupport getColorSupport() {
        return colorSupport;
    }

    /**
     * Returns the LSP color presentation support.
     *
     * @return the LSP color presentation support.
     */
    public LSPColorPresentationSupport getColorPresentationSupport() {
        return colorPresentationSupport;
    }

    /**
     * Returns the LSP folding range support.
     *
     * @return the LSP folding range support.
     */
    public LSPFoldingRangeSupport getFoldingRangeSupport() {
        return foldingRangeSupport;
    }

    /**
     * Returns the LSP selection range support.
     *
     * @return the LSP selection range support.
     */
    public LSPSelectionRangeSupport getSelectionRangeSupport() {
        return selectionRangeSupport;
    }

    /**
     * Returns the LSP formatting support.
     *
     * @return the LSP formatting support.
     */
    public LSPFormattingSupport getFormattingSupport() {
        return formattingSupport;
    }

    /**
     * Returns the LSP on-type formatting support.
     *
     * @return the LSP on-type formatting support.
     */
    public LSPOnTypeFormattingSupport getOnTypeFormattingSupport() {
        return onTypeFormattingSupport;
    }

    /**
     * Returns the LSP highlight support.
     *
     * @return the LSP highlight support.
     */
    public LSPHighlightSupport getHighlightSupport() {
        return highlightSupport;
    }

    /**
     * Returns the LSP signature help support.
     *
     * @return the LSP signature help support.
     */
    public LSPSignatureHelpSupport getSignatureHelpSupport() {
        return signatureHelpSupport;
    }

    /**
     * Returns the LSP document link support.
     *
     * @return the LSP document link support.
     */
    public LSPDocumentLinkSupport getDocumentLinkSupport() {
        return documentLinkSupport;
    }

    /**
     * Returns the LSP hover support.
     *
     * @return the LSP hover support.
     */
    public LSPHoverSupport getHoverSupport() {
        return hoverSupport;
    }

    /**
     * Returns the LSP code action support.
     *
     * @return the LSP code action support.
     */
    public LSPIntentionCodeActionSupport getIntentionCodeActionSupport() {
        return intentionCodeActionSupport;
    }

    /**
     * Returns the LSP prepare rename support.
     *
     * @return the LSP prepare rename support.
     */
    public LSPPrepareRenameSupport getPrepareRenameSupport() {
        return prepareRenameSupport;
    }

    /**
     * Returns the LSP prepare rename support.
     *
     * @return the LSP prepare rename support.
     */
    public LSPRenameSupport getRenameSupport() {
        return renameSupport;
    }

    /**
     * Returns the LSP completion support.
     *
     * @return the LSP completion support.
     */
    public LSPCompletionSupport getCompletionSupport() {
        return completionSupport;
    }

    /**
     * Returns the LSP inline completion support.
     *
     * @return the LSP inline completion support.
     */
    public LSPInlineCompletionSupport getInlineCompletionSupport() {
        return inlineCompletionSupport;
    }

    /**
     * Returns the LSP implementation support.
     *
     * @return the LSP implementation support.
     */
    public LSPImplementationSupport getImplementationSupport() {
        return implementationSupport;
    }

    /**
     * Returns the LSP reference support.
     *
     * @return the LSP reference support.
     */
    public LSPReferenceSupport getReferenceSupport() {
        return referenceSupport;
    }

    /**
     * Returns the LSP definition support.
     *
     * @return the LSP definition support.
     */
    public LSPDefinitionSupport getDefinitionSupport() {
        return definitionSupport;
    }

    /**
     * Returns the LSP declaration support.
     *
     * @return the LSP declaration support.
     */
    public LSPDeclarationSupport getDeclarationSupport() {
        return declarationSupport;
    }

    /**
     * Returns the LSP typeDefinition support.
     *
     * @return the LSP typeDefinition support.
     */
    public LSPTypeDefinitionSupport getTypeDefinitionSupport() {
        return typeDefinitionSupport;
    }

    /**
     * Returns the LSP semantic tokens support.
     *
     * @return the LSP semantic tokens support.
     */
    public LSPSemanticTokensSupport getSemanticTokensSupport() {
        return semanticTokensSupport;
    }

    /**
     * Returns the LSP document symbol support.
     *
     * @return the LSP document symbol support.
     */
    public LSPDocumentSymbolSupport getDocumentSymbolSupport() {
        return documentSymbolSupport;
    }

    /**
     * Returns the LSP prepare call hierarchy support.
     *
     * @return the LSP prepare call hierarchy support.
     */
    public LSPPrepareCallHierarchySupport getPrepareCallHierarchySupport() {
        return prepareCallHierarchySupport;
    }

    /**
     * Returns the LSP call hierarchy incoming calls support.
     *
     * @return the LSP call hierarchy incoming calls support.
     */
    public LSPCallHierarchyIncomingCallsSupport getCallHierarchyIncomingCallsSupport() {
        return callHierarchyIncomingCallsSupport;
    }

    /**
     * Returns the LSP prepare call hierarchy outgoing calls support.
     *
     * @return the LSP prepare call hierarchy outgoing calls support.
     */
    public LSPCallHierarchyOutgoingCallsSupport getCallHierarchyOutgoingCallsSupport() {
        return callHierarchyOutgoingCallsSupport;
    }

    /**
     * Returns the LSP prepare type hierarchy support.
     *
     * @return the LSP prepare type hierarchy support.
     */
    public LSPPrepareTypeHierarchySupport getPrepareTypeHierarchySupport() {
        return prepareTypeHierarchySupport;
    }

    /**
     * Returns the LSP type hierarchy subtypes support.
     *
     * @return the LSP type hierarchy subtypes support.
     */
    public LSPTypeHierarchySubtypesSupport getTypeHierarchySubtypesSupport() {
        return typeHierarchySubtypesSupport;
    }

    /**
     * Returns the LSP type hierarchy supertypes support.
     *
     * @return the LSP type hierarchy supertypes support.
     */
    public LSPTypeHierarchySupertypesSupport getTypeHierarchySupertypesSupport() {
        return typeHierarchySupertypesSupport;
    }

    /**
     * Call 'DaemonCodeAnalyzer.getInstance(project).restart(file);' with debounce.
     */
    public void restartDaemonCodeAnalyzerWithDebounce() {
        restartDaemonCodeAnalyzerWithDebounce(NO_CANCELLABLE_CHECKER);
    }

    /**
     * Call 'DaemonCodeAnalyzer.getInstance(project).restart(file);' with debounce by checking the given cancel checker.
     * <p>
     * The restart waits {@value #RESTART_DEBOUNCE_MILLIS} ms for more requests to restart the highlighting of the file,
     * which it then runs for too. A request never postpones a restart that is pending already, so that requests which
     * come more often than that, as from a language server which refreshes its features while it indexes, can't keep
     * the highlighting from restarting.
     *
     * @param cancelChecker the cancel checker.
     */
    public void restartDaemonCodeAnalyzerWithDebounce(@NotNull CancelChecker cancelChecker) {
        restartDaemonCodeAnalyzer(cancelChecker, restartDebounceMillis);
    }

    /**
     * Call 'DaemonCodeAnalyzer.getInstance(project).restart(file);' within a short delay, for a language server's
     * <code>workspace/semanticTokens/refresh</code>, by checking the given cancel checker: the semantic tokens of a
     * visible editor are to be refreshed promptly. A restart that is pending already runs then.
     *
     * @param cancelChecker the cancel checker.
     */
    @ApiStatus.Internal
    public void restartDaemonCodeAnalyzerForSemanticTokensRefresh(@NotNull CancelChecker cancelChecker) {
        restartDaemonCodeAnalyzer(cancelChecker, SEMANTIC_TOKENS_REFRESH_DELAY_MILLIS);
    }

    /**
     * Restarts the highlighting of the file after the given delay at the latest: unless a restart that is already
     * pending runs no later, which then runs for this request too. So a request never postpones the restart that an
     * earlier one asked for.
     *
     * @param cancelChecker the cancel checker of the request.
     * @param delayMillis   how long the restart waits at most, in milliseconds.
     */
    private void restartDaemonCodeAnalyzer(@NotNull CancelChecker cancelChecker, long delayMillis) {
        if (cancelChecker.isCanceled()) {
            return;
        }
        var alarm = getRefreshPsiFileAlarm();
        if (alarm == null) {
            return;
        }
        synchronized (this) {
            long time = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(delayMillis);
            pendingRestartCancelCheckers.add(cancelChecker);
            if (restartPending && pendingRestartTime - time <= 0) {
                // The pending restart runs no later than this request asks: it runs for this request too
                return;
            }
            restartPending = true;
            pendingRestartTime = time;
            alarm.cancelAllRequests();
            alarm.addRequest(this::restartDaemonCodeAnalyzerNow, delayMillis);
        }
    }

    private void restartDaemonCodeAnalyzerNow() {
        List<CancelChecker> cancelCheckers;
        synchronized (this) {
            // The restart takes its requests, so that a request made from now on schedules a restart of its own: the
            // Alarm counts this restart as pending until it returns, so it can't tell
            restartPending = false;
            cancelCheckers = List.copyOf(pendingRestartCancelCheckers);
            pendingRestartCancelCheckers.clear();
        }
        // The restart runs if one of its requests still asks for it
        CancelChecker cancelChecker = () -> {
            if (cancelCheckers.stream().allMatch(CancelChecker::isCanceled)) {
                throw new CancellationException();
            }
        };
        var project = file.getProject();
        var coalesceBy = new CoalesceByKey("psiFile/refresh", file.getVirtualFile().getUrl());
        var executeInSmartMode = DumbService.getInstance(project).isDumb();
        var action = ReadAction.nonBlocking((Callable<Boolean>) () -> !cancelChecker.isCanceled())
                .expireWith(this)
                .coalesceBy(coalesceBy)
                // On the EDT, where the daemon applies a pass once it has checked that the pass isn't cancelled. A
                // restart from another thread can come in between: the pass it cancels is then applied, and when it
                // had nothing to do, it marks the file as highlighted again, which loses the restart (#2356)
                .finishOnUiThread(ModalityState.any(), restart -> {
                    if (restart && file.isValid()) {
                        restartDaemonCodeAnalyzerOnTheEdt(project);
                        var hook = restartHook;
                        if (hook != null) {
                            hook.run();
                        }
                    }
                });
        if (executeInSmartMode) {
            // inSmartMode returns a new action, as each method of NonBlockingReadAction does (#2363)
            action = action.inSmartMode(project);
        }
        lastRestart = action.submit(AppExecutorUtil.getAppExecutorService());
        var takenHook = restartTakenHook;
        if (takenHook != null) {
            takenHook.run();
        }
    }

    /**
     * Restarts the highlighting of the file, on the EDT, and restarts it again if IntelliJ lost the restart.
     * <p>
     * IntelliJ creates the passes of an update of the daemon in the background, and marks those that it doesn't create,
     * as the file had nothing to highlight for them, as up to date, without checking that the file wasn't marked as to
     * highlight in between. A restart in between is then lost, and the file keeps its highlighting until the next
     * edit: the semantic tokens of a <code>workspace/semanticTokens/refresh</code> didn't show on IntelliJ 2025.3. So
     * once the daemon has finished with the file, the highlighting restarts again if it hasn't started since the
     * restart, up to {@value #MAX_LOST_RESTARTS} times: the highlighting doesn't run at all for some files.
     *
     * @param project the project of the file.
     */
    private void restartDaemonCodeAnalyzerOnTheEdt(@NotNull Project project) {
        DaemonCodeAnalyzer.getInstance(project).restart(file, "LSP4IJ: the results of a language server changed");
        // After the restart, which cancels the highlighting that runs: a highlighting that sees this restart starts
        // after it
        restarts.incrementAndGet();
        lostRestarts = 0;
        if (restartWatch == null && !disposed) {
            var watch = project.getMessageBus().connect(this);
            watch.subscribe(DaemonCodeAnalyzer.DAEMON_EVENT_TOPIC, new DaemonCodeAnalyzer.DaemonListener() {
                @Override
                public void daemonFinished(@NotNull Collection<? extends FileEditor> fileEditors) {
                    var virtualFile = file.getVirtualFile();
                    if (fileEditors.stream().anyMatch(fileEditor -> virtualFile.equals(fileEditor.getFile()))) {
                        ApplicationManager.getApplication().invokeLater(() -> restartAgainIfLost(project),
                                ModalityState.any(), o -> disposed);
                    }
                }
            });
            restartWatch = watch;
        }
    }

    /**
     * Restarts the highlighting of the file again when it hasn't started since the last restart while the daemon has
     * finished with the file: IntelliJ lost the restart. Stops watching the daemon otherwise.
     *
     * @param project the project of the file.
     */
    private void restartAgainIfLost(@NotNull Project project) {
        var watch = restartWatch;
        if (watch == null) {
            return;
        }
        if (highlightedRestarts >= restarts.get() || lostRestarts >= MAX_LOST_RESTARTS || !file.isValid()) {
            restartWatch = null;
            watch.disconnect();
            return;
        }
        lostRestarts++;
        DaemonCodeAnalyzer.getInstance(project).restart(file, "LSP4IJ: IntelliJ lost the restart of the highlighting");
    }

    /**
     * Tells that the highlighting of the file starts, which then has run since the restarts so far.
     */
    @ApiStatus.Internal
    public void highlightingStarts() {
        highlightedRestarts = restarts.get();
    }

    /**
     * Sets how long a restart of the highlighting of this file waits for more requests to restart it, which it then runs
     * with, instead of {@value #RESTART_DEBOUNCE_MILLIS} ms, so that a test can count the restarts that are pending
     * however slowly it runs: they would have run once that time is up.
     *
     * @param debounce how long a restart waits for more requests to restart the highlighting of this file.
     */
    @TestOnly
    public void setRestartDebounce(@NotNull Duration debounce) {
        this.restartDebounceMillis = debounce.toMillis();
    }

    /**
     * Sets a hook that runs where the highlighting of this file restarts, right after the restart, so that a test can see
     * on which thread it restarts.
     *
     * @param hook the hook, or {@code null} for none.
     */
    @TestOnly
    public void setRestartHook(@Nullable Runnable hook) {
        this.restartHook = hook;
    }

    /**
     * Returns the last restart of the highlighting of this file that the debounce submitted, done once it has run, or
     * {@code null} before the first one.
     *
     * @return the last restart that the debounce submitted, or {@code null}.
     */
    @TestOnly
    public @Nullable CancellablePromise<Boolean> getLastRestart() {
        return lastRestart;
    }

    /**
     * Sets what runs once a restart of the highlighting of this file has taken its requests and submitted the restart,
     * while the restart still runs, so that a test can ask for another restart then.
     *
     * @param hook what runs then, or null.
     */
    @TestOnly
    public void setRestartTakenHook(@Nullable Runnable hook) {
        this.restartTakenHook = hook;
    }

    private Alarm getRefreshPsiFileAlarm() {
        if (refreshPsiFileAlarm == null) {
            synchronized (this) {
                // Check disposed inside synchronized to prevent race condition
                if (disposed) {
                    return null;
                }
                if (refreshPsiFileAlarm == null) {
                    refreshPsiFileAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this);
                }
            }
        }
        return refreshPsiFileAlarm.isDisposed() ? null : refreshPsiFileAlarm;
    }

    public PsiFile getFile() {
        return file;
    }

    @Override
    public <T> void putUserData(@NotNull Key<T> key, @Nullable T value) {
        keys.add(key);
        super.putUserData(key, value);
    }

}
