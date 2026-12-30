/*******************************************************************************
 * Copyright (c) 2019 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.util.Alarm;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.features.files.PendingFileWrites;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSynchronization;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.runCancellableReadAction;

/**
 * Synchronize IntelliJ document (open, content changed, close, save)
 * with LSP notifications (didOpen, didChanged, didClose, didSave).
 * <p>
 * A plugin reaches the synchronizer of a document of its language server with {@link OpenedDocument#getSynchronizer()}.
 * To send a request of its own which must see the latest edit of the document, it sends the request once
 * {@code getDidOpenFuture().thenCompose(server -> flushPendingChanges())} completes: the language server then has the
 * didOpen of the document and the didChange of every edit made before {@link #flushPendingChanges()} ran, and reads the
 * request after them.
 * </p>
 * <p>
 * A synchronizer belongs to one connection of its document: a different synchronizer for the same URI means that the
 * document was closed and opened again, see {@link OpenedDocument#getSynchronizer()}.
 * </p>
 */
public class DocumentContentSynchronizer implements DocumentListener, Disposable {

    public enum RefreshPullDiagnosticOrigin {
        ON_REGISTER_CAPABILITY,
        ON_WORKSPACE_REFRESH
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(DocumentContentSynchronizer.class);

    private static final long WAIT_AFTER_SENDING_DID_OPEN = 500L;

    // After this many textDocument/willSaveWaitUntil timeouts, the request is no longer sent for the document
    static final int WILL_SAVE_WAIT_UNTIL_MAX_TIMEOUTS = 3;

    private final @NotNull LanguageServerWrapper languageServerWrapper;
    private final @NotNull Document document;
    private final @NotNull String fileUri;
    private final @NotNull TextDocumentSyncOptions syncOptions;
    private final @NotNull VirtualFile file;
    private final @Nullable String documentText;
    private final long documentModificationStamp;
    private final @Nullable String languageId;

    // Update the LSP version and its matching editor stamp together under changeEvents.
    // The stamp is -1 until the text associated with a version is known. Volatile also
    // supports callers that only need getVersion(), without inspecting the pending changes.
    private volatile int version = 0;
    private long synchronizedModificationStamp = -1;
    private final List<TextDocumentContentChangeEvent> changeEvents;
    private volatile @NotNull CompletableFuture<Void> lastDidChangeFuture = CompletableFuture.completedFuture(null);
    private @Nullable CompletableFuture<LanguageServer> didOpenFuture;
    // Whether didOpen and didClose have been queued. Both change under changeEvents, where the
    // notifications they describe are queued, so that the server receives didOpen before any
    // didChange or didClose, nothing after didClose, and didClose only after a didOpen.
    private boolean opened;
    private boolean closed;
    // The didOpen notification once it is queued: a later didChange or didClose waits for it, and is not
    // sent if it failed. Guarded by changeEvents.
    private @Nullable CompletableFuture<LanguageServer> didOpenNotification;
    // Completes once the didOpen and the changes queued before it are dispatched, without the pause
    // that didOpenFuture adds for other requests
    private volatile @Nullable CompletableFuture<Void> openSent;

    // Not null when the file is synchronized as a notebook, with notebookDocument/* notifications only. The server's
    // selector decides it at first; it becomes null if the open then finds no cells to send, as a text document does
    private volatile @Nullable NotebookSynchronization notebook;
    // Not null when the file is a text document only because it has no cell which the server selects yet
    private volatile @Nullable NotebookSynchronization unselectedNotebook;
    private final AtomicBoolean notebookSelectionScheduled = new AtomicBoolean();
    // Held while the diagnostics of the cells are applied, so that those applied last are those computed last
    private final Object notebookDiagnosticsLock = new Object();
    // Whether the notebookDocument/didOpen is queued. Written under changeEvents
    private volatile boolean notebookOpened;
    private final AtomicBoolean notebookFlushScheduled = new AtomicBoolean();
    private final AtomicBoolean notebookDiagnosticsScheduled = new AtomicBoolean();

    // Create the Alarm while its owner is alive, never from a delayed document callback.
    // It does not schedule work until a request is added.
    private final Disposable diagnosticLifetime;
    private final Alarm debouncePullDiagnosticsAlarm;
    private boolean diagnosticNotPulledOnDidOpen;
    // The result ID of the last pulled report applied to this document, sent as the next pull's
    // previousResultId. Guarded by diagnosticLifetime.
    private @Nullable String pullResultId;
    // The textDocument/willSaveWaitUntil requests that took too long. Saves run on the UI thread.
    private int willSaveWaitUntilTimeouts;

    /**
     * Compatibility constructor for callers without a stamp for the supplied text.
     * If documentText is supplied, versioned edits cannot be accepted until a didChange
     * establishes which editor state the protocol version represents.
     */
    public DocumentContentSynchronizer(@NotNull LanguageServerWrapper languageServerWrapper,
                                       @NotNull String fileUri,
                                       @NotNull VirtualFile file,
                                       @NotNull Document document,
                                       @Nullable String documentText,
                                       @Nullable String languageId) {
        this(languageServerWrapper, fileUri, file, document, documentText, -1, languageId);
    }

    DocumentContentSynchronizer(@NotNull LanguageServerWrapper languageServerWrapper,
                                @NotNull String fileUri,
                                @NotNull VirtualFile file,
                                @NotNull Document document,
                                @Nullable String documentText,
                                long documentModificationStamp,
                                @Nullable String languageId) {
        this.languageServerWrapper = languageServerWrapper;
        this.file = file;
        this.fileUri = fileUri;
        this.syncOptions = languageServerWrapper.getSyncOptions();
        this.document = document;
        this.documentText = documentText;
        this.documentModificationStamp = documentModificationStamp;
        this.languageId = languageId;

        this.notebook = NotebookSupport.createSynchronization(file, fileUri,
                languageServerWrapper.getServerCapabilitiesSync(),
                languageServerWrapper::nextDocumentVersion,
                language -> languageServerWrapper.getServerDefinition().getLanguageId(language));

        // Initialize LSP change events
        changeEvents = new ArrayList<>();
        diagnosticLifetime = Disposer.newDisposable();
        debouncePullDiagnosticsAlarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, diagnosticLifetime);
    }

    /**
     * Returns the future of the didOpen of the document, which completes with the language server once the didOpen,
     * and the changes made before it, have been dispatched to the language server.
     * <p>
     * The first call sends the didOpen, unless the connection of the document already did, and later calls return the
     * same future, so the didOpen is sent once. If the language server doesn't want didOpen and didClose, nothing is
     * sent, and the future is that of the initialized language server. Outside unit-test mode, the future completes a
     * short pause after the didOpen is dispatched, which leaves the language server time to read the document before
     * other requests.
     * </p>
     * <p>
     * The future fails for a document that was closed before its didOpen was sent, with a
     * {@link CancellationException}, and if the language server couldn't start.
     * </p>
     *
     * @return the future of the didOpen of the document.
     */
    public @NotNull CompletableFuture<LanguageServer> getDidOpenFuture() {
        return getDidOpenFuture(languageServerWrapper::getInitializedServer);
    }

    /**
     * As {@link #getDidOpenFuture()}, with a didOpen, if it isn't asked for yet, which is sent to the server that the
     * given supplier gives: as the one of the start of the server which the document was connected on.
     */
    @NotNull
    CompletableFuture<LanguageServer> getDidOpenFuture(
            @NotNull Supplier<CompletableFuture<LanguageServer>> initializedServer) {
        if (didOpenFuture != null) {
            return didOpenFuture;
        }
        return getDidOpenFutureSync(initializedServer);
    }

    private synchronized @NotNull CompletableFuture<LanguageServer> getDidOpenFutureSync(
            @NotNull Supplier<CompletableFuture<LanguageServer>> server) {
        if (didOpenFuture != null) {
            return didOpenFuture;
        }

        if (notebook != null) {
            var notebookOpen = openNotebook(server);
            if (notebookOpen != null) {
                return didOpenFuture = notebookOpen;
            }
            // No cells to send: the document is opened as a text document
        }

        if (!syncOptions.getOpenClose()) {
            // Don't send textDocument/didOpen
            return didOpenFuture = server.get();
        }

        // add a document buffer
        TextDocumentItem textDocument = new TextDocumentItem();
        textDocument.setUri(this.fileUri);
        long modificationStamp;
        if (documentText != null && !changedSinceCapture()) {
            // Reuse the captured text and stamp while the document still has them: rereading the document
            // here can deadlock when a VFS rename holds the write lock while waiting for reconnection.
            textDocument.setText(documentText);
            modificationStamp = documentModificationStamp;
        } else {
            modificationStamp = readDocumentState(() -> {
                // The current text already contains the changes queued so far, since this read
                // cannot overlap the write action that queued them. A didChange sending them after
                // this didOpen would apply them twice.
                synchronized (changeEvents) {
                    changeEvents.clear();
                }
                textDocument.setText(document.getText());
                return document.getModificationStamp();
            });
        }

        @NotNull String languageId = this.languageId != null ? this.languageId :
                languageServerWrapper.getServerDefinition().getLanguageId(file, languageServerWrapper.getProject());
        textDocument.setLanguageId(languageId);
        var initializedServer = server.get();
        CompletableFuture<LanguageServer> didOpen;
        synchronized (changeEvents) {
            if (closed) {
                // The document was closed first; an open now could never be balanced by a close
                return didOpenFuture = CompletableFuture.failedFuture(
                        new CancellationException("The document was closed before it was opened"));
            }
            version = languageServerWrapper.nextDocumentVersion();
            synchronizedModificationStamp = modificationStamp;
            textDocument.setVersion(version);
            // Send didOpen like didChange and didClose, so that it keeps its place among them, and
            // decide it under the same monitor as them, so that neither can reach the server first
            opened = true;
            didOpen = languageServerWrapper.sendNotification(initializedServer, ls -> {
                ls.getTextDocumentService()
                        .didOpen(new DidOpenTextDocumentParams(textDocument));
                return ls;
            });
            didOpenNotification = didOpen;
        }
        // Changes made since a captured text was read wait for the didOpen; send them after it, before
        // the requests that wait for the open. Sending them needs read access: a thread that has it, as
        // in a write action, sends them now, and any other from a pooled thread, since a caller can hold
        // the wrapper's documentsLock, which a write action can be waiting for.
        CompletableFuture<Void> changesSent = ApplicationManager.getApplication().isReadAccessAllowed()
                ? sendDidChangeEvents()
                : didOpen.thenCompose(ls -> CompletableFuture.supplyAsync(this::sendDidChangeEvents)
                        .thenCompose(sent -> sent));
        openSent = didOpen.thenCompose(ls -> changesSent);
        didOpenFuture = didOpen
                .thenCompose(ls -> changesSent.thenApply(sent -> ls))
                .thenCompose(ls ->
                        CompletableFuture.supplyAsync(() -> {
                            if (!ApplicationManager.getApplication().isUnitTestMode()) {
                                try {
                                    // Wait 500ms after sending didOpen notification
                                    // to be sure that the notification has been sent before
                                    // consuming other LSP request like 'textDocument/codeLens'.
                                    TimeUnit.MILLISECONDS.sleep(WAIT_AFTER_SENDING_DID_OPEN);
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                }
                            }
                            return ls;
                        })
                );
        processPullDiagnosticIfNeeded(didOpenFuture, version);
        return didOpenFuture;
    }

    /**
     * Returns whether the document changed since its text was captured for the didOpen. This listener is added only
     * when the document connects, after the capture, so it did not hear the changes made in between: the captured text
     * is then out of date, and the didOpen reads the current one. A change heard since this listener was added makes
     * the didOpen read it too, which is the text that the queued changes lead to anyway. The read waits for a running
     * write action, so a write action that changed the document since the capture must not wait for this didOpen; the
     * move of a document connects it without waiting.
     */
    private boolean changedSinceCapture() {
        return documentModificationStamp != -1 && document.getModificationStamp() != documentModificationStamp;
    }

    @Override
    public void documentChanged(@NotNull DocumentEvent event) {
        DocumentListener.super.documentChanged(event);
        if (notebook != null) {
            scheduleNotebookFlush();
            return;
        }
        if (unselectedNotebook != null) {
            scheduleNotebookSelection();
        }
        var syncKind = getTextDocumentSyncKind();
        if (syncKind == TextDocumentSyncKind.None) {
            return;
        }
        if (syncKind == TextDocumentSyncKind.Full) {
            synchronized (changeEvents) {
                changeEvents.clear();
                changeEvents.add(createChangeEvent(event));
            }
        }

        if (ApplicationManager.getApplication().isUnitTestMode()) {
            sendDidChangeEvents();
        } else {
            Project project = languageServerWrapper.getProject();
            PsiDocumentManager.getInstance(project)
                    .performForCommittedDocument(event.getDocument(), this::sendDidChangeEvents);
        }
    }

    /**
     * Flushes any pending textDocument/didChange notifications to the language server.
     * This ensures the server has an up-to-date view of the document before other requests.
     * <p>
     * This method should be called before sending requests that depend on the current
     * document state (e.g., onTypeFormatting) to avoid out-of-bounds position errors.
     * <p>
     * If events are pending, sends them and returns a future that completes when the
     * notification has been dispatched. If events were already sent by another caller
     * (e.g., {@code performForCommittedDocument}), returns the future tracking that
     * dispatch, ensuring the caller waits for it to complete before proceeding.
     * <p>
     * Before the document is opened, the server has no document for such a request, so this opens it;
     * the didOpen is followed by the pending changes, and the future completes once both are dispatched.
     * <p>
     * Cancelling the returned future doesn't cancel the notifications, or make them look dispatched.
     * <p>
     * Guarantee: once the returned future completes, the notifications with every edit made to the document before
     * this call have been handed to the connection of the language server, which writes its messages in order. A
     * request sent after that, as in
     * {@code getDidOpenFuture().thenCompose(server -> flushPendingChanges()).thenCompose(unused -> request)}, reaches
     * the language server after them, so it is answered for the text that the document had when this was called. An
     * edit made after this call isn't covered: flush again for it. "Dispatched" doesn't mean that the language server
     * has processed the notifications, only that it reads them before the request.
     * </p>
     * <p>
     * For a document synchronized as a notebook, the changes of its cells are sent once the write action which made
     * them is over, and this does not wait for them.
     * </p>
     * <p>
     * Threads: this may be called from any thread, and doesn't wait for the language server. Sending the pending
     * changes reads the document: a thread with read access, as the UI thread or one in a read or write action, sends
     * them at once; another thread takes a short, cancellable read action, so it can wait for a running write action
     * to end. Do not call it while holding a lock that a write action can wait for.
     * </p>
     *
     * @return a CompletableFuture that completes when all didChange notifications have been dispatched
     */
    public CompletableFuture<Void> flushPendingChanges() {
        boolean beforeOpen;
        synchronized (changeEvents) {
            beforeOpen = syncOptions.getOpenClose() && !opened && !closed;
        }
        if (beforeOpen) {
            var open = getDidOpenFuture();
            var sent = openSent;
            return sent != null ? sent.copy() : open.thenApply(ls -> null);
        }
        // A copy, so that a caller who cancels it leaves the dispatch tracked, as isCurrentTextSent reads it
        return sendDidChangeEvents().copy();
    }

    /**
     * Sends the pending changes now, which outside unit-test mode wait for the document to be committed,
     * so that a request about to be sent can wait for them with {@link #getLastChangeSent()}. The caller
     * must have read access, as in a write action, and must not hold the wrapper's documentsLock: sending
     * takes the wrapper's monitor, which stop() takes before documentsLock.
     */
    void sendPendingChanges() {
        sendDidChangeEvents();
    }

    /**
     * Returns a future that completes once the changes made to the opened document so far have been
     * dispatched, so that a request sent after it is answered for the current text. Pending changes are
     * sent from a pooled thread: sending them needs read access and takes the wrapper's monitor, and the
     * caller can hold the wrapper's documentsLock, which a write action can be waiting for.
     *
     * @return a CompletableFuture that completes when the changes made so far have been dispatched
     */
    @NotNull
    CompletableFuture<Void> getChangesSent() {
        synchronized (changeEvents) {
            if (changeEvents.isEmpty()) {
                return lastDidChangeFuture.copy();
            }
        }
        return CompletableFuture.supplyAsync(this::sendDidChangeEvents)
                .thenCompose(sent -> sent);
    }

    /**
     * Returns a future that completes once the changes already sent have been dispatched. Unlike
     * {@link #getChangesSent()}, it does not send pending changes, so waiting for it never needs
     * read access.
     *
     * @return a CompletableFuture that completes when the last didChange sent has been dispatched
     */
    @NotNull
    CompletableFuture<Void> getLastChangeSent() {
        return lastDidChangeFuture.copy();
    }

    /**
     * Reads document state on this thread when it already has read access, as inside a write action,
     * and otherwise in a cancellable read action, so a pending write action is never blocked.
     */
    private <T> T readDocumentState(@NotNull Supplier<T> read) {
        if (ApplicationManager.getApplication().isReadAccessAllowed()) {
            return read.get();
        }
        return runCancellableReadAction(read::get, languageServerWrapper);
    }

    private CompletableFuture<Void> sendDidChangeEvents() {
        synchronized (changeEvents) {
            if (changeEvents.isEmpty()) {
                // No document state to read. On-type formatting may await this barrier in a write action.
                return lastDidChangeFuture;
            }
        }
        // Incremental events are queued before the document changes. Acquire read access before
        // consuming them under the monitor so the batch and stamp describe the same completed state.
        // The block makes no cancellation check once it starts, so a cancellable read consumes the
        // batch once: it is only retried before starting, while a write action is pending.
        var initializedServer = languageServerWrapper.getInitializedServer();
        return readDocumentState(() -> queueDidChangeEvents(initializedServer, true));
    }

    /**
     * Queues the pending changes as one textDocument/didChange.
     *
     * @param initializedServer the server, for a document whose didOpen isn't queued.
     * @param recordStamp       whether to record the modification stamp of the document that the batch brings the
     *                          server to, which needs the read access that the caller then holds.
     * @return the future of the didChange, or of the last one if no change is pending.
     */
    private CompletableFuture<Void> queueDidChangeEvents(@NotNull CompletableFuture<LanguageServer> initializedServer,
                                                         boolean recordStamp) {
        CompletableFuture<Void> barrier;
        final int version;
        final CompletableFuture<LanguageServer> didChange;
        synchronized (changeEvents) {
            if (changeEvents.isEmpty()) {
                return lastDidChangeFuture;
            }
            if (closed || syncOptions.getOpenClose() && !opened) {
                // Before didOpen the changes wait for it, which either contains them or is
                // followed by them; after didClose the server no longer has the document.
                return lastDidChangeFuture;
            }
            List<TextDocumentContentChangeEvent> events = new ArrayList<>(changeEvents);
            changeEvents.clear();
            barrier = new CompletableFuture<>();
            lastDidChangeFuture = barrier;
            // Record the state represented by this batch before another flush can advance it.
            version = languageServerWrapper.nextDocumentVersion();
            this.version = version;
            if (recordStamp) {
                synchronizedModificationStamp = document.getModificationStamp();
            }

            // send 'textDocument/didChange' notification, queued under the monitor so that a
            // concurrent close cannot queue its didClose before it
            DidChangeTextDocumentParams changeParamsToSend = new DidChangeTextDocumentParams(new VersionedTextDocumentIdentifier(), events);
            changeParamsToSend.getTextDocument().setUri(fileUri);
            changeParamsToSend.getTextDocument().setVersion(version);
            didChange = languageServerWrapper.sendNotification(
                    didOpenNotification != null ? didOpenNotification : initializedServer, ls -> {
                ls.getTextDocumentService().didChange(changeParamsToSend);
                return ls;
            });
        }
        processPullDiagnosticIfNeeded(didChange, version);
        didChange.whenComplete((ls, ex) -> {
            if (ex != null) {
                barrier.completeExceptionally(ex);
            } else {
                barrier.complete(null);
            }
        });
        return barrier;
    }

    @Override
    public void beforeDocumentChange(@NotNull DocumentEvent event) {
        if (notebook != null) {
            // The cells are compared once changed
            return;
        }
        if (getTextDocumentSyncKind() == TextDocumentSyncKind.Incremental) {
            // this really needs to happen before event gets actually
            // applied, to properly compute positions
            synchronized (changeEvents) {
                changeEvents.add(createChangeEvent(event));
            }
        }
    }

    private TextDocumentContentChangeEvent createChangeEvent(DocumentEvent event) {
        Document document = event.getDocument();
        TextDocumentSyncKind syncKind = getTextDocumentSyncKind();
        switch (syncKind) {
            case None:
                return null;
            case Full: {
                TextDocumentContentChangeEvent changeEvent = new TextDocumentContentChangeEvent();
                changeEvent.setText(event.getDocument().getText());
                return changeEvent;
            }
            case Incremental: {
                TextDocumentContentChangeEvent changeEvent = new TextDocumentContentChangeEvent();
                CharSequence newText = event.getNewFragment();
                int offset = event.getOffset();
                int length = event.getOldLength();
                try {
                    // try to convert the Eclipse start/end offset to LS range.
                    Range range = new Range(LSPIJUtils.toPosition(offset, document),
                            LSPIJUtils.toPosition(offset + length, document));
                    changeEvent.setRange(range);
                    changeEvent.setText(newText.toString());
                    changeEvent.setRangeLength(length);
                } catch (Exception e) {
                    // error while conversion (should never occur)
                    // set the full document text as changes.
                    changeEvent.setText(document.getText());
                }
                return changeEvent;
            }
        }
        return null;
    }

    /**
     * Sends {@code textDocument/willSave} and {@code textDocument/willSaveWaitUntil}, as the server asks for them,
     * before the document is saved. The edits that willSaveWaitUntil returns by the deadline are applied to the
     * document, so that they are saved with it. LSP allows dropping the edits of a request that takes too long: after
     * {@value #WILL_SAVE_WAIT_UNTIL_MAX_TIMEOUTS} timeouts, the request is no longer sent for this document.
     * <p>
     * Called in the write action of the save, on the UI thread, which waits for the server at most until the deadline.
     * Once it has passed, willSaveWaitUntil is not sent.
     *
     * @param deadlineNanos the {@link System#nanoTime()} until which the save may wait for the edits, shared by the
     *                      documents saved together
     */
    void documentWillSave(long deadlineNanos) {
        if (notebook != null) {
            // The server has no text document to save
            return;
        }
        boolean willSave = Boolean.TRUE.equals(syncOptions.getWillSave());
        boolean willSaveWaitUntil = Boolean.TRUE.equals(syncOptions.getWillSaveWaitUntil())
                && willSaveWaitUntilTimeouts < WILL_SAVE_WAIT_UNTIL_MAX_TIMEOUTS;
        if (!willSave && !willSaveWaitUntil) {
            return;
        }
        synchronized (changeEvents) {
            if (closed || syncOptions.getOpenClose() && !opened) {
                // The server has no document to save
                return;
            }
        }
        // The server must have the text that is saved
        sendDidChangeEvents();
        // IntelliJ does not say why a document is saved
        var params = new WillSaveTextDocumentParams(new TextDocumentIdentifier(fileUri), TextDocumentSaveReason.Manual);
        if (willSave) {
            languageServerWrapper.sendNotification(ls -> {
                ls.getTextDocumentService().willSave(params);
                return ls;
            });
        }
        if (!willSaveWaitUntil || deadlineNanos - System.nanoTime() <= 0) {
            // A save after the documents saved before it in the same batch have used up the budget waits no more
            return;
        }
        // Sent from the dispatcher once the notifications before it are, so that the server has the text and the willSave
        var sent = new AtomicBoolean();
        CompletableFuture<List<TextEdit>> request = languageServerWrapper.sendNotification(ls -> ls)
                .thenCompose(ls -> {
                    if (ls == null) {
                        return CompletableFuture.completedFuture(null);
                    }
                    sent.set(true);
                    return ls.getTextDocumentService().willSaveWaitUntil(params);
                });
        List<TextEdit> edits;
        try {
            edits = request.get(Math.max(0L, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            request.cancel(true);
            if (!sent.get()) {
                // Not the fault of the server: a notification before it, as the didSave of another file, still waits
                // for the disk (#2975)
                LOGGER.warn("textDocument/willSaveWaitUntil for '{}' isn't sent: the notifications before it still wait",
                        fileUri);
                return;
            }
            willSaveWaitUntilTimeouts++;
            LOGGER.warn("textDocument/willSaveWaitUntil for '{}' took too long, so its edits are dropped{}", fileUri,
                    willSaveWaitUntilTimeouts < WILL_SAVE_WAIT_UNTIL_MAX_TIMEOUTS ? "" : ", and it is no longer sent for this document");
            return;
        } catch (ExecutionException | CancellationException e) {
            LOGGER.warn("textDocument/willSaveWaitUntil for '{}' failed", fileUri, e);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        if (edits == null || edits.isEmpty()) {
            return;
        }
        // A command of its own, so that Undo reverts the server's edits alone
        CommandProcessor.getInstance().executeCommand(languageServerWrapper.getProject(),
                () -> LSPIJUtils.applyEdits(null, document, edits),
                LanguageServerBundle.message("lsp.will.save.wait.until.command"), null);
        // Sent before the didSave of this save
        sendDidChangeEvents();
    }

    public void documentSaved() {
        if (notebook != null) {
            notebookSaved();
            return;
        }
        if (!languageServerWrapper.isSaveSupported()) {
            // Don't send textDocument/didSave
            return;
        }

        // Send textDocument/didSave
        languageServerWrapper.sendNotification(ls -> {
            TextDocumentIdentifier identifier = new TextDocumentIdentifier(fileUri);
            var saveOptions = syncOptions.getSave();
            boolean includedText = saveOptions.isRight() && saveOptions.getRight().getIncludeText() != null && saveOptions.getRight().getIncludeText();
            DidSaveTextDocumentParams params = new DidSaveTextDocumentParams(identifier, includedText ? document.getText() : null);
            // A language server can read the saved file from disk, as one which runs a compiler does
            PendingFileWrites.await(file, languageServerWrapper.getProject());
            ls.getTextDocumentService().didSave(params);
            return ls;
        });
    }

    public void documentClosed() {
        if (notebook != null) {
            closeNotebook();
            return;
        }
        // When LS is shut down all documents are being disconnected. No need to send "didClose" message to the LS that is being shut down or not yet started
        boolean sendDidClose = syncOptions.getOpenClose() && languageServerWrapper.isActive();
        CompletableFuture<LanguageServer> initializedServer = null;
        if (sendDidClose) {
            // Ensure pending textDocument/didChange events are sent before the file is closed.
            //
            // This handles the specific case where a file is being renamed:
            // the original file is closed (triggering a textDocument/didClose),
            // but workspace/willRenameFiles may modify the file before that.
            // Without this call, the didChange notification could be sent
            // after didClose, breaking the expected LSP event order.
            //
            // Without starting the server: the caller can hold documentsLock, as the close of an editor and the switch
            // of a notebook do, and start() waits for the wrapper's monitor, which stop() holds while it waits for
            // documentsLock. A server which is no longer started gets no didClose.
            initializedServer = languageServerWrapper.getStartedServer();
            if (initializedServer != null && !changeEvents.isEmpty()) {
                // Without reading the document: its stamp only checks edits against this synchronizer, which closes,
                // and a read could wait for a write action while the caller holds documentsLock, as a stop's
                // disconnection does, which a write action that disconnects a document then waits for
                queueDidChangeEvents(initializedServer, false);
            }
        }

        synchronized (changeEvents) {
            if (closed) {
                return;
            }
            closed = true;
            // A close notification requires a previous open notification
            if (initializedServer != null && opened) {
                // Send textDocument/didClose, after a didOpen that was sent
                languageServerWrapper.sendNotification(didOpenNotification, ls -> {
                    TextDocumentIdentifier identifier = new TextDocumentIdentifier(fileUri);
                    DidCloseTextDocumentParams params = new DidCloseTextDocumentParams(identifier);
                    ls.getTextDocumentService().didClose(params);
                    return ls;
                });
            }
        }
    }

    /**
     * Returns the text document sync kind capabilities of the server and {@link TextDocumentSyncKind#Full} otherwise.
     *
     * @return the text document sync kind capabilities of the server and {@link TextDocumentSyncKind#Full} otherwise.
     */
    private TextDocumentSyncKind getTextDocumentSyncKind() {
        return syncOptions.getChange();
    }

    /**
     * Returns the IntelliJ document whose changes this synchronizer sends to the language server.
     *
     * @return the document.
     */
    public @NotNull Document getDocument() {
        return this.document;
    }

    /**
     * Returns the current version of the LSP {@link TextDocumentItem}.
     *
     * @return the current version of the LSP {@link TextDocumentItem}.
     */
    public int getVersion() {
        return version;
    }

    /**
     * Returns whether the given version describes the current buffer, with no pending changes.
     * The caller holds read or write access to keep the document stable. Checking the version,
     * stamp and event queue under the same monitor prevents mixing states from different flushes.
     * This describes the text assigned to a notification, not an acknowledgement from the server.
     */
    boolean isCurrentVersion(int expectedVersion) {
        synchronized (changeEvents) {
            return version == expectedVersion && isCurrentTextAssigned();
        }
    }

    /**
     * Returns whether the current buffer has been handed to the server's connection: no change is pending, and the
     * notification with the current text, didOpen or didChange, has been dispatched to the connection, which writes
     * its messages in order. A request sent after this returns true reaches the server after that text, even one
     * that does not wait for the document's changes. A message from the server can still cross that text.
     */
    boolean isCurrentTextSent() {
        synchronized (changeEvents) {
            var open = didOpenNotification;
            return isCurrentTextAssigned() && lastDidChangeFuture.isDone() && (open == null || open.isDone());
        }
    }

    // The caller holds changeEvents
    private boolean isCurrentTextAssigned() {
        return changeEvents.isEmpty() && document.getModificationStamp() == synchronizedModificationStamp;
    }

    /**
     * Returns whether the file is synchronized with the language server as a notebook, and so not as a text document.
     */
    @ApiStatus.Internal
    public boolean isNotebookDocument() {
        return notebookOpened;
    }

    /**
     * Returns true if the document is synchronized as a notebook with a language server which asks for its
     * notebookDocument/didSave.
     */
    @ApiStatus.Internal
    public boolean isSavedAsNotebook() {
        var synchronization = notebook;
        return notebookOpened && synchronization != null && synchronization.isSaveSupported();
    }

    // Queues the notebookDocument/didOpen, or returns null if the document is to be opened as a text document instead
    private @Nullable CompletableFuture<LanguageServer> openNotebook(
            @NotNull Supplier<CompletableFuture<LanguageServer>> server) {
        var initializedServer = server.get();
        var notebookOpen = readDocumentState(() -> {
            synchronized (changeEvents) {
                var synchronization = notebook;
                if (closed) {
                    return CompletableFuture.<LanguageServer>failedFuture(
                            new CancellationException("The document was closed before it was opened"));
                }
                if (synchronization == null) {
                    return null;
                }
                int notebookVersion = languageServerWrapper.nextDocumentVersion();
                var params = synchronization.open(languageServerWrapper.getProject(), document, notebookVersion);
                if (params == null) {
                    if (synchronization.awaitsSelectedCell()) {
                        unselectedNotebook = synchronization;
                    }
                    notebook = null;
                    return null;
                }
                version = notebookVersion;
                synchronizedModificationStamp = document.getModificationStamp();
                opened = true;
                notebookOpened = true;
                var didOpen = languageServerWrapper.sendNotification(initializedServer, ls -> {
                    ls.getNotebookDocumentService().didOpen(params);
                    return ls;
                });
                didOpenNotification = didOpen;
                openSent = didOpen.thenApply(ls -> null);
                return didOpen;
            }
        });
        if (notebookOpened) {
            languageServerWrapper.warnOnceThatCellDiagnosticsAreNotPulled(file);
        }
        return notebookOpen;
    }

    /**
     * Sends the changes of the cells once the current write action is over, when the IDE has updated its cells for
     * them.
     */
    private void scheduleNotebookFlush() {
        if (notebookFlushScheduled.compareAndSet(false, true)) {
            ApplicationManager.getApplication().invokeLater(() -> {
                notebookFlushScheduled.set(false);
                sendNotebookChanges();
            }, ModalityState.any());
        }
    }

    /**
     * Connects the file again, as a notebook, once the current write action is over if it then has a cell which the
     * server selects.
     */
    private void scheduleNotebookSelection() {
        if (notebookSelectionScheduled.compareAndSet(false, true)) {
            ApplicationManager.getApplication().invokeLater(() -> {
                notebookSelectionScheduled.set(false);
                var synchronization = unselectedNotebook;
                synchronized (changeEvents) {
                    if (synchronization == null || closed || languageServerWrapper.getProject().isDisposed()) {
                        return;
                    }
                }
                if (readDocumentState(() ->
                        synchronization.hasSelectedCell(languageServerWrapper.getProject(), document))) {
                    unselectedNotebook = null;
                    languageServerWrapper.reconnectNotebook(this);
                }
            }, ModalityState.any());
        }
    }

    private void sendNotebookChanges() {
        synchronized (changeEvents) {
            if (closed || languageServerWrapper.getProject().isDisposed() || !notebookOpened) {
                // The didOpen, when it is asked for, takes the current cells
                return;
            }
        }
        boolean updateDiagnostics = readDocumentState(() -> {
            synchronized (changeEvents) {
                var synchronization = notebook;
                if (closed || synchronization == null) {
                    return false;
                }
                int notebookVersion = languageServerWrapper.nextDocumentVersion();
                var params = synchronization.change(languageServerWrapper.getProject(), document, notebookVersion);
                synchronizedModificationStamp = document.getModificationStamp();
                if (params == null) {
                    return synchronization.hasMovedCells();
                }
                version = notebookVersion;
                lastDidChangeFuture = languageServerWrapper.sendNotification(didOpenNotification, ls -> {
                    ls.getNotebookDocumentService().didChange(params);
                    return ls;
                }).thenApply(ls -> null);
                return true;
            }
        });
        var synchronization = notebook;
        if (synchronization != null
                && (synchronization.hasUnreadableCells() || synchronization.awaitsSelectedCell())) {
            languageServerWrapper.reconnectNotebook(this);
            return;
        }
        if (updateDiagnostics) {
            // The cells may have moved, and their diagnostics with them
            scheduleNotebookDiagnosticsUpdate();
        }
    }

    private void notebookSaved() {
        var synchronization = notebook;
        if (synchronization == null || !synchronization.isSaveSupported()) {
            return;
        }
        if (notebookFlushScheduled.get()) {
            // After the changes which wait for the IDE to update its cells
            ApplicationManager.getApplication().invokeLater(this::sendNotebookDidSave, ModalityState.any());
        } else {
            sendNotebookDidSave();
        }
    }

    private void sendNotebookDidSave() {
        synchronized (changeEvents) {
            var synchronization = notebook;
            if (closed || !notebookOpened || synchronization == null) {
                return;
            }
            var params = synchronization.save();
            languageServerWrapper.sendNotification(didOpenNotification, ls -> {
                PendingFileWrites.await(file, languageServerWrapper.getProject());
                ls.getNotebookDocumentService().didSave(params);
                return ls;
            });
        }
    }

    private void closeNotebook() {
        synchronized (changeEvents) {
            if (closed) {
                return;
            }
            closed = true;
            // As for a text document, no close is sent to a server which is being shut down
            var synchronization = notebook;
            if (notebookOpened && synchronization != null && languageServerWrapper.isActive()) {
                var params = synchronization.close();
                languageServerWrapper.sendNotification(didOpenNotification, ls -> {
                    ls.getNotebookDocumentService().didClose(params);
                    return ls;
                });
            }
        }
    }

    /**
     * Takes the diagnostics published for a cell, and returns true if the cell is of the notebook of this document.
     */
    boolean publishCellDiagnostics(@NotNull PublishDiagnosticsParams params) {
        var synchronization = notebook;
        if (synchronization == null || !synchronization.setCellDiagnostics(params)) {
            return false;
        }
        scheduleNotebookDiagnosticsUpdate();
        return true;
    }

    /**
     * Schedules an update of the diagnostics of the document from those of its cells, off the UI thread and the thread
     * of the server's messages, unless one is scheduled which hasn't cleared its flag yet. Each update takes the
     * diagnostics of all cells, so that the publications of a burst, one per cell, are taken by one update instead of
     * one each. An update clears the flag once it holds the lock, before it reads the diagnostics: the first
     * publication while an update runs schedules the next one, which waits for the lock, the publications after it
     * schedule nothing more, and a publication once that one has cleared the flag schedules another.
     */
    private void scheduleNotebookDiagnosticsUpdate() {
        if (notebookDiagnosticsScheduled.compareAndSet(false, true)) {
            ApplicationManager.getApplication().executeOnPooledThread(this::updateNotebookDiagnostics);
        }
    }

    private void updateNotebookDiagnostics() {
        synchronized (notebookDiagnosticsLock) {
            notebookDiagnosticsScheduled.set(false);
            var synchronization = notebook;
            if (synchronization != null) {
                languageServerWrapper.updateNotebookDiagnostics(this, synchronization::getDocumentDiagnostics);
            }
        }
    }

    @Override
    public void dispose() {
        // Retire diagnostics before documentClosed can flush changes and schedule another pull.
        // A private parent lets disposal and scheduling share a lock; registering the Alarm under
        // this synchronizer would dispose the child before this method can acquire that lock.
        synchronized (diagnosticLifetime) {
            Disposer.dispose(diagnosticLifetime);
        }
        documentClosed();
    }

    /**
     * Refresh pull diagnostic according the given origin.
     *
     * @param origin the origin (call by 'textDocument/diagnostic' by dynamic registerCapability or by 'workspace/diagnostic/refresh')
     */
    public void refreshPullDiagnostic(@NotNull RefreshPullDiagnosticOrigin origin) {
        if (notebookOpened) {
            // The server may support pull diagnostics only from its dynamic registration on
            languageServerWrapper.warnOnceThatCellDiagnosticsAreNotPulled(file);
            return;
        }
        int currentVersion = version;
        if (origin == RefreshPullDiagnosticOrigin.ON_REGISTER_CAPABILITY) {
            // called by 'textDocument/diagnostic' by dynamic registerCapability
            // we need to consume the 'textDocument/diagnostic' if when didOpen has occurred, the pull diagnostic
            // capability was not enabled.
            if (!isDiagnosticNotPulledOnDidOpen()) {
                // the didOpen have already consumed the 'textDocument/diagnostic', do nothing
                return;
            }
        } else if (origin == RefreshPullDiagnosticOrigin.ON_WORKSPACE_REFRESH) {
            // called by 'workspace/diagnostic/refresh'
            // Set version to -1 to force the call of the pull diagnostic even if version has not changed.
            currentVersion = -1;
        }
        processPullDiagnosticIfNeeded(null, currentVersion);
    }

    /**
     * Process LSP pull diagnostic if the language server supports it.
     *
     * @param didFuture the didOpen, didChange future.
     * @param version   the current document version.
     */
    private void processPullDiagnosticIfNeeded(@Nullable CompletableFuture<LanguageServer> didFuture,
                                               int version) {
        if (debouncePullDiagnosticsAlarm.isDisposed()) {
            // Sending a notification can restart the connection and dispose this synchronizer.
            return;
        }
        boolean debounceValidation = didFuture != null && !ApplicationManager.getApplication().isUnitTestMode();
        if (!isPullDiagnosticsSupported()) {
            // The language server doesn't support pull diagnostics.
            diagnosticNotPulledOnDidOpen = didFuture != null && didFuture == didOpenFuture;
            return;
        }
        if (!debounceValidation) {
            // Refresh pull diagnostic without debounce
            if (version != -1 && version != this.version) {
                // The document has changed, do nothing
                return;
            }
            if (didOpenFuture == null) {
                return;
            }
            var ls = didOpenFuture.getNow(null);
            if (ls == null) {
                // The didOpen is not finished, refresh the pull diagnostic when server is ready
                didOpenFuture.
                        thenAccept(readyLs -> refreshPullDiagnostic(version, readyLs));
            } else {
                // The server is ready, refresh the pull diagnostics
                refreshPullDiagnostic(version, ls);
            }
            return;
        }
        // Refresh pull diagnostic with debounce (after a didOpen , didChange).
        synchronized (diagnosticLifetime) {
            if (debouncePullDiagnosticsAlarm.isDisposed()) {
                return;
            }
            debouncePullDiagnosticsAlarm.cancelAllRequests();
        }
        didFuture
                .thenApply(ls -> {
                    // didOpen, didChange notification has been sent, consume 'textDocument/diagnostic' with debounce mode.
                    synchronized (diagnosticLifetime) {
                        if (!debouncePullDiagnosticsAlarm.isDisposed()) {
                            debouncePullDiagnosticsAlarm.addRequest(() -> refreshPullDiagnostic(version, ls), 500);
                        }
                    }
                    return ls;
                });
    }

    private void refreshPullDiagnostic(int version, @NotNull LanguageServer ls) {
        if (debouncePullDiagnosticsAlarm.isDisposed() || (version != -1 && version != this.version)) {
            return;
        }
        // Consume 'textDocument/diagnostic'
        DocumentDiagnosticParams params = new DocumentDiagnosticParams();
        params.setIdentifier(getPullIdentifier());
        params.setTextDocument(new TextDocumentIdentifier(fileUri));
        synchronized (diagnosticLifetime) {
            // The server answers with an unchanged report when the result it gave is still accurate
            params.setPreviousResultId(pullResultId);
        }
        ls.getTextDocumentService()
                .diagnostic(params)
                .thenAcceptAsync(diagnosticReport -> {
                    // Disposal must wait for publication, or prevent the entire reply from being applied. The
                    // documents lock of the language server comes first: the publication of the diagnostics of a
                    // document that isn't open takes it, and a disconnect holds it while it disposes this
                    // synchronizer, which takes diagnosticLifetime
                    synchronized (languageServerWrapper.getDocumentsLock()) {
                        synchronized (diagnosticLifetime) {
                            if (debouncePullDiagnosticsAlarm.isDisposed() || diagnosticReport == null ||
                                    (version != -1 && version != this.version)) {
                                // The document changed or its synchronizer was retired while the request was pending.
                                return;
                            }
                            var clientFeatures = languageServerWrapper.getClientFeatures();
                            // Update the diagnostics cache from the opened file and refresh UI to process LSPDiagnosticsApplier.
                            if (diagnosticReport.isLeft()) {
                                RelatedFullDocumentDiagnosticReport fileReport = diagnosticReport.getLeft();
                                // Update the diagnostics cache from the opened file
                                updatePullDiagnostics(file, fileReport);
                                updateRelatedPullDiagnostics(fileReport.getRelatedDocuments(), clientFeatures);
                                pullResultId = fileReport.getResultId();
                            } else if (diagnosticReport.isRight()) {
                                // The opened file's diagnostics are unchanged, but those of related documents can change.
                                updateRelatedPullDiagnostics(diagnosticReport.getRight().getRelatedDocuments(), clientFeatures);
                                pullResultId = diagnosticReport.getRight().getResultId();
                            }
                        }
                    }
                });
    }

    /**
     * Updates the diagnostics of the documents related to a pulled report. A report of either kind can
     * carry them: code in one file can produce diagnostics in another file it depends on.
     */
    private void updateRelatedPullDiagnostics(@Nullable Map<String, Either<FullDocumentDiagnosticReport, UnchangedDocumentDiagnosticReport>> relatedDocuments,
                                              @NotNull LSPClientFeatures clientFeatures) {
        if (relatedDocuments == null) {
            return;
        }
        for (var relatedDocument : relatedDocuments.entrySet()) {
            String documentUri = relatedDocument.getKey();
            Either<FullDocumentDiagnosticReport, UnchangedDocumentDiagnosticReport> fileReport = relatedDocument.getValue();
            if (fileReport != null) {
                if (fileReport.isLeft()) {
                    VirtualFile file = FileUriSupport.findFileByUri(documentUri, clientFeatures);
                    if (file != null) {
                        updatePullDiagnostics(file, fileReport.getLeft());
                    }
                } else if (fileReport.isRight()) {
                    // TODO: implement UnchangedDocumentDiagnosticReport
                }
            }
        }
    }

    private void updatePullDiagnostics(@NotNull VirtualFile file,
                                       @NotNull FullDocumentDiagnosticReport diagnosticReport) {
        // Update diagnostics for the opened/closed document
        List<Diagnostic> diagnostics = diagnosticReport.getItems() != null ? diagnosticReport.getItems() : Collections.emptyList();
        String identifier = getPullIdentifier();
        if (identifier == null) {
            identifier = LSPDocumentBase.PULL_DIAGNOSTIC_IDENTIFIER;
        }
        languageServerWrapper.updateDiagnostics(file, identifier, diagnostics, null);
    }

    /**
     * @return the result ID that the next pull sends as its previousResultId
     */
    @TestOnly
    @Nullable String getPullResultId() {
        synchronized (diagnosticLifetime) {
            return pullResultId;
        }
    }

    @Nullable
    private String getPullIdentifier() {
        var clientFeatures = languageServerWrapper.getClientFeatures();
        return clientFeatures.getDiagnosticFeature().getDiagnosticIdentifier();
    }

    public boolean isPullDiagnosticsSupported() {
        // The diagnostics of the cells of a notebook are those that the server publishes
        return notebook == null && languageServerWrapper.getClientFeatures().getDiagnosticFeature().isDiagnosticSupported(file);
    }

    private boolean isDiagnosticNotPulledOnDidOpen() {
        return diagnosticNotPulledOnDidOpen;
    }
}
