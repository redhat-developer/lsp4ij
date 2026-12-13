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

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A request which the client sends off the calling thread ({@link DAPClient#sendOn}), as an evaluation which IntelliJ
 * asks for on the EDT (#2642), is cancelled with the future of its answer, as an abandoned evaluation cancels it
 * (#2438): before it is sent, it is never sent, and once it is sent, or while it is written, the future of the request
 * is cancelled, on the executor, as LSP4J then tells the debug adapter with a write.
 */
class DAPClientSendOnTest {

    private static final long BOUND_SECONDS = 10;

    @Test
    void theAnswerIsTheOneOfTheRequest() throws Exception {
        var answer = DAPClient.sendOn(Runnable::run, () -> CompletableFuture.completedFuture("answer"));

        assertEquals("answer", answer.get(BOUND_SECONDS, TimeUnit.SECONDS));
    }

    @Test
    void aRequestWhoseAnswerIsCancelledBeforeItIsSentIsNeverSent() {
        Queue<Runnable> executor = new ConcurrentLinkedQueue<>();
        var sent = new AtomicBoolean();
        var answer = DAPClient.sendOn(executor::add, () -> {
            sent.set(true);
            return new CompletableFuture<String>();
        });

        answer.cancel(true);
        var send = executor.poll();
        assertNotNull(send);
        send.run();

        assertFalse(sent.get(), "the request is not sent");
    }

    @Test
    void aRequestWhoseAnswerIsCancelledOnceItIsSentIsCancelledOnTheExecutor() {
        Queue<Runnable> executor = new ConcurrentLinkedQueue<>();
        var request = new CompletableFuture<String>();
        var answer = DAPClient.sendOn(executor::add, () -> request);
        runNext(executor);

        answer.cancel(true);

        assertFalse(request.isCancelled(), "not on the thread which cancels the answer");
        runNext(executor);
        assertTrue(request.isCancelled(), "the request is cancelled");
    }

    @Test
    void aRequestWhoseAnswerIsCancelledWhileItIsWrittenIsCancelledOnceItIsSent() {
        Queue<Runnable> executor = new ConcurrentLinkedQueue<>();
        var request = new CompletableFuture<String>();
        var answer = new AtomicReference<CompletableFuture<String>>();
        answer.set(DAPClient.sendOn(executor::add, () -> {
            // As the EDT does while the write of the request is blocked
            answer.get().cancel(true);
            return request;
        }));
        runNext(executor);

        runNext(executor);

        assertTrue(request.isCancelled(), "the request is cancelled");
    }

    @Test
    void theAnswerOfARequestWhichFailsFailsWithItsError() {
        var error = new IllegalStateException("refused");
        var answer = DAPClient.sendOn(Runnable::run, () -> CompletableFuture.<String>failedFuture(error));

        var thrown = assertThrows(ExecutionException.class, () -> answer.get(BOUND_SECONDS, TimeUnit.SECONDS));
        assertSame(error, thrown.getCause());
    }

    private static void runNext(@NotNull Queue<Runnable> executor) {
        var next = executor.poll();
        assertNotNull(next, "a task on the executor");
        next.run();
    }
}
