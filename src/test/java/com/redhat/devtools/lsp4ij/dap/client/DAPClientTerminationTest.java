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

import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The end of a DAP session decides between the answer to 'terminate' or 'disconnect' and the end of the connection in
 * the order in which they came, also when they come while the call which sends the request hasn't returned yet: LSP4J
 * registers the answer before it writes the request, so a debug adapter may answer, and close its connection, before
 * that call returns. Each test holds the threads in a given order with latches, as the sending thread of
 * {@link DAPClient#terminateAsync()} and the thread which sees the end of the connection would run.
 */
public class DAPClientTerminationTest {

    private static final int BOUND_SECONDS = 10;

    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final AtomicInteger disposals = new AtomicInteger();
    private final DAPClientTermination termination = new DAPClientTermination(disposals::incrementAndGet);
    // The disposals of the client when the termination completed
    private final CompletableFuture<Integer> disposalsAtCompletion = termination.completion()
            .handle((result, error) -> disposals.get());

    @AfterEach
    void tearDown() {
        threads.shutdownNow();
    }

    @Test
    void aRefusalWhichCameBeforeTheSendReturnedIsKeptWhenTheConnectionClosedMeanwhile() throws Exception {
        var refusal = new ResponseErrorException(new ResponseError(ResponseErrorCode.InternalError, "refused", null));
        var answered = new CountDownLatch(1);
        var maySendReturn = new CountDownLatch(1);
        Future<?> sending = threads.submit(() -> {
            termination.requestSending();
            // The call to server.disconnect(): the debug adapter refuses it before the call returns
            var answer = new CompletableFuture<>();
            answer.completeExceptionally(refusal);
            answered.countDown();
            await(maySendReturn);
            termination.requestSent(answer);
            // As the callback of terminateAsync() does for a refusal
            answer.whenComplete((result, error) -> termination.finish(error));
            return null;
        });
        assertTrue(answered.await(BOUND_SECONDS, TimeUnit.SECONDS));

        // Then the debug adapter closes the connection, which the client sees while the call hasn't returned yet
        threads.submit(() -> termination.connectionClosed(false)).get(BOUND_SECONDS, TimeUnit.SECONDS);
        maySendReturn.countDown();
        sending.get(BOUND_SECONDS, TimeUnit.SECONDS);

        var failure = assertThrows(ExecutionException.class,
                () -> termination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS));
        assertSame(refusal, failure.getCause());
        assertTrue(disposalsAtCompletion.get(BOUND_SECONDS, TimeUnit.SECONDS) > 0,
                "the client is disposed before the termination completes");
    }

    @Test
    void theEndOfTheConnectionWhileTheRequestIsSentCompletesTheTerminationOnceItIsSent() throws Exception {
        var sent = new CountDownLatch(1);
        var maySendReturn = new CountDownLatch(1);
        var answer = new CompletableFuture<>();
        Future<?> sending = threads.submit(() -> {
            termination.requestSending();
            sent.countDown();
            await(maySendReturn);
            termination.requestSent(answer);
            return null;
        });
        assertTrue(sent.await(BOUND_SECONDS, TimeUnit.SECONDS));

        // The debug adapter closes the connection without an answer
        threads.submit(() -> termination.connectionClosed(false)).get(BOUND_SECONDS, TimeUnit.SECONDS);
        assertFalse(termination.completion().isDone(), "the call which sends the request decides once it returned");
        assertEquals(1, disposals.get(), "the client is disposed, which ends a write that blocks on a socket");
        maySendReturn.countDown();
        sending.get(BOUND_SECONDS, TimeUnit.SECONDS);

        // No answer will come: the termination succeeds at once, without waiting for the timeout of the answer
        assertFalse(answer.isDone());
        termination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS);
        assertTrue(disposalsAtCompletion.get(BOUND_SECONDS, TimeUnit.SECONDS) > 0);
    }

    @Test
    void aWriteWhichFailsOnceTheConnectionClosedLeavesTheTerminationToTheAnswer() throws Exception {
        termination.requestSending();
        termination.connectionClosed(false);
        // The dispose of the client closed the stream which the request was written to: LSP4J's RemoteEndpoint.request
        // catches the failed write, and completes the answer with its error, rather than throwing
        var answer = new CompletableFuture<>();
        answer.completeExceptionally(new IllegalStateException("stream closed"));

        termination.requestSent(answer);
        assertFalse(termination.completion().isDone(), "the caller of the answer decides");
        // As the callback of terminateAsync() does for an answer which failed once the connection closed
        termination.finish(null);

        termination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aDisposeWhichFailsAtTheEndOfTheConnectionWhileTheRequestIsSentFailsTheTermination() {
        var failure = new IllegalStateException("cleanup failure");
        // As DAPClient.dispose(), it runs once: a second call does nothing
        var disposed = new AtomicInteger();
        var failingTermination = new DAPClientTermination(() -> {
            if (disposed.getAndIncrement() == 0) {
                throw failure;
            }
        });
        failingTermination.requestSending();

        failingTermination.connectionClosed(false);
        assertFalse(failingTermination.completion().isDone());
        failingTermination.requestSent(new CompletableFuture<>());

        var error = assertThrows(ExecutionException.class,
                () -> failingTermination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS));
        assertSame(failure, error.getCause());
    }

    @Test
    void aSendWhichFailsOverAnOpenConnectionIsAnError() {
        var error = new IllegalStateException("write failed");
        termination.requestSending();

        termination.requestFailed(error);

        var failure = assertThrows(ExecutionException.class,
                () -> termination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS));
        assertSame(error, failure.getCause());
    }

    @Test
    void theEndOfTheConnectionWithoutAnAnswerCompletesTheTermination() throws Exception {
        termination.requestSending();
        termination.requestSent(new CompletableFuture<>());

        termination.connectionClosed(false);

        termination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS);
        assertEquals(1, disposalsAtCompletion.get(BOUND_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void theEndOfTheConnectionAfterARefusalLeavesTheTerminationToTheRefusal() throws Exception {
        var refusal = new ResponseErrorException(new ResponseError(ResponseErrorCode.InternalError, "refused", null));
        var answer = new CompletableFuture<>();
        termination.requestSending();
        termination.requestSent(answer);
        answer.completeExceptionally(refusal);

        termination.connectionClosed(false);
        assertFalse(termination.completion().isDone());
        termination.finish(refusal);

        var failure = assertThrows(ExecutionException.class,
                () -> termination.completion().get(BOUND_SECONDS, TimeUnit.SECONDS));
        assertInstanceOf(ResponseErrorException.class, failure.getCause());
        // A later call, as the end of the connection or the timeout of the answer, changes nothing
        termination.finish(null);
        assertTrue(termination.completion().isCompletedExceptionally());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(BOUND_SECONDS, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
