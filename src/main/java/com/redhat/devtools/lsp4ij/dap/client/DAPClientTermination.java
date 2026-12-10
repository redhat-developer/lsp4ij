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
package com.redhat.devtools.lsp4ij.dap.client;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.concurrent.CompletableFuture;

/**
 * The end of a DAP session which the client ends with 'terminate' or 'disconnect': decides whether the answer to that
 * request or the end of the connection completes it, and completes it once, after the client is disposed.
 */
@ApiStatus.Internal
final class DAPClientTermination {

    private final Runnable dispose;
    private final CompletableFuture<Void> completion = new CompletableFuture<>();
    // Guards the state below, and is held while the termination disposes the client and completes, so that a second
    // caller waits until the dispose finished. Never held while the request is sent, which may block on its write.
    private final Object lock = new Object();
    private boolean sending;
    private boolean connectionClosed;
    private @Nullable CompletableFuture<?> answer;

    DAPClientTermination(@NotNull Runnable dispose) {
        this.dispose = dispose;
    }

    @NotNull
    CompletableFuture<Void> completion() {
        return completion;
    }

    /**
     * Says that the request which ends the session is about to be sent. Its answer may come before the call which
     * sends it returns, as LSP4J registers the answer before it writes the request: until {@link #requestSent} gives
     * that answer, the end of the connection doesn't decide the termination.
     */
    void requestSending() {
        synchronized (lock) {
            sending = true;
        }
    }

    /**
     * Gives the answer of the request which ends the session, once the call which sent it returned. If the connection
     * closed meanwhile without an answer, none will come, as LSP4J completes an answer which came before the end of
     * the connection before that end: the termination completes now. Otherwise the caller completes it when the answer
     * comes.
     *
     * @param answer the answer of 'terminate' or 'disconnect'.
     */
    void requestSent(@NotNull CompletableFuture<?> answer) {
        synchronized (lock) {
            this.answer = answer;
            sending = false;
            if (connectionClosed && !answer.isDone()) {
                finish(null);
            }
        }
    }

    /**
     * Says that the call which sends the request which ends the session failed. Once the connection closed, that is
     * the expected end, as when the dispose of the client at the end of the connection closed the stream which the
     * request was written to; otherwise the termination completes with the error.
     *
     * @param error the error of the call.
     */
    void requestFailed(@NotNull RuntimeException error) {
        synchronized (lock) {
            sending = false;
            finish(connectionClosed ? null : error);
        }
    }

    /**
     * Says that the connection to the debug adapter closed: no answer will come anymore. The termination completes now
     * unless the answer came, a refusal included, whose caller completes it, or the request is still being sent, whose
     * {@link #requestSent} or {@link #requestFailed} decides: the client is disposed then, which ends a write that
     * blocks, but the termination doesn't complete.
     *
     * @param clientDisposed true if the client was disposed already, as when the termination closed the connection.
     */
    void connectionClosed(boolean clientDisposed) {
        synchronized (lock) {
            connectionClosed = true;
            if (sending) {
                dispose.run();
                return;
            }
            if (!clientDisposed && (answer == null || !answer.isDone())) {
                finish(null);
            } else {
                dispose.run();
            }
        }
    }

    /**
     * Disposes the client and completes the termination, once: a second caller, as the timeout of the answer while the
     * end of the connection disposes the client, waits until the dispose finished, and changes nothing.
     *
     * @param error the error which the termination completes with, or null if it succeeded.
     */
    void finish(@Nullable Throwable error) {
        synchronized (lock) {
            if (completion.isDone()) {
                return;
            }
            try {
                dispose.run();
            } catch (RuntimeException e) {
                if (error == null) {
                    error = e;
                } else if (error != e) {
                    error.addSuppressed(e);
                }
            }
            if (error == null) {
                completion.complete(null);
            } else {
                completion.completeExceptionally(error);
            }
        }
    }
}
