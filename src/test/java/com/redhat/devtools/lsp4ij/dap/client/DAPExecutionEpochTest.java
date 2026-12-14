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

import org.junit.jupiter.api.Test;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A request which names references of an execution epoch, such as Set Value's, is sent only while the epoch is the
 * current one, and before a request which resumes the program, or not at all.
 */
public class DAPExecutionEpochTest {

    private static final long BOUND_MILLIS = TimeUnit.SECONDS.toMillis(30);

    private final DAPExecutionEpoch epoch = new DAPExecutionEpoch();
    // What was written to the debug adapter, in order
    private final List<String> written = new CopyOnWriteArrayList<>();

    @Test
    void aRequestOfTheCurrentEpochIsSent() {
        int current = epoch.end();

        assertNotNull(epoch.send(current, this::setVariable));
        assertEquals(List.of("setVariable"), written);
    }

    @Test
    void aRequestOfAnEpochWhichAStopOrAContinuedEventEndedIsNotSent() {
        int stop = epoch.end();
        epoch.end();

        assertNull(epoch.send(stop, this::setVariable));
        assertEquals(List.of(), written);
    }

    @Test
    void aRequestOfAnEpochWhichAResumeEndedIsNotSent() {
        int stop = epoch.end();
        assertEquals(stop, epoch.endBeforeResuming());

        assertNull(epoch.send(stop, this::setVariable));
        assertEquals(List.of(), written);
    }

    @Test
    void aRequestWhoseReferencesAreNoLongerValidInTheCurrentEpochIsNotSent() {
        int stop = epoch.end();

        // As the references of a thread which continued alone, while the epoch goes on for the threads which stay stopped
        assertNull(epoch.send(stop, () -> false, this::setVariable));
        assertEquals(List.of(), written);
        assertNotNull(epoch.send(stop, () -> true, this::setVariable));
        assertEquals(List.of("setVariable"), written);
    }

    @Test
    void anEpochIsCurrentAgainWhenTheDebugAdapterRefusesToResume() {
        int stop = epoch.end();
        int ended = epoch.endBeforeResuming();

        assertTrue(epoch.resumeRefused(ended), "the epoch of the stop is the current one again");
        assertNotNull(epoch.send(stop, this::setVariable));
    }

    @Test
    void anEpochIsNotCurrentAgainWhenTheProgramStoppedSince() {
        int stop = epoch.end();
        int ended = epoch.endBeforeResuming();
        epoch.end();

        assertFalse(epoch.resumeRefused(ended), "the epoch of the later stop stays the current one");
        assertNull(epoch.send(stop, this::setVariable));
    }

    @Test
    void anEpochIsCurrentAgainOnceTheDebugAdapterRefusedEachRequestWhichResumedFromIt() {
        int stop = epoch.end();
        // Reverse Continue twice, before the debug adapter answers
        int first = epoch.endBeforeResuming();
        int second = epoch.endBeforeResuming();

        // The debug adapter answers in order
        epoch.resumeRefused(first);
        assertNull(epoch.send(stop, this::setVariable), "the second request may still resume the program");
        epoch.resumeRefused(second);
        assertNotNull(epoch.send(stop, this::setVariable));
        assertEquals(stop, epoch.get());
    }

    @Test
    void anEpochIsCurrentAgainOnceTheDebugAdapterRefusedEachRequestInTheOtherOrder() {
        int stop = epoch.end();
        int first = epoch.endBeforeResuming();
        int second = epoch.endBeforeResuming();

        epoch.resumeRefused(second);
        assertNull(epoch.send(stop, this::setVariable), "the first request may still resume the program");
        epoch.resumeRefused(first);
        assertNotNull(epoch.send(stop, this::setVariable));
        assertEquals(stop, epoch.get());
    }

    @Test
    void anEpochStaysEndedWhenTheDebugAdapterAcceptedTheFirstRequestWhichResumedFromIt() {
        int stop = epoch.end();
        epoch.endBeforeResuming();
        int second = epoch.endBeforeResuming();

        // The debug adapter accepts the first request, which runs the program, and refuses the second one
        epoch.resumeRefused(second);
        assertNull(epoch.send(stop, this::setVariable));
    }

    @Test
    void anEpochStaysEndedWhenTheDebugAdapterAcceptedTheSecondRequestWhichResumedFromIt() {
        int stop = epoch.end();
        int first = epoch.endBeforeResuming();
        epoch.endBeforeResuming();

        // The debug adapter refuses the first request, and accepts the second one, which runs the program
        epoch.resumeRefused(first);
        assertNull(epoch.send(stop, this::setVariable));
    }

    @Test
    void aRefusalOfARequestOfAnEarlierStopMakesNoEpochCurrentAgain() {
        epoch.end();
        int beforeTheStop = epoch.endBeforeResuming();
        int stop = epoch.end();
        int afterTheStop = epoch.endBeforeResuming();

        assertTrue(epoch.resumeRefused(afterTheStop), "the epoch of the last stop is the current one again");
        assertFalse(epoch.resumeRefused(beforeTheStop), "the program stopped since the earlier request");
        assertEquals(stop, epoch.get(), "the epoch of the last stop is the current one again, and no earlier one");
        assertNotNull(epoch.send(stop, this::setVariable));
    }

    @Test
    void aResumeRefusedWhileAStepBackIsPendingLeavesTheEpochOfTheStopEndedUntilTheStepBackIsRefusedToo() {
        int stop = epoch.end();
        // Step Back leaves the session suspended until the debug adapter answers, so that Resume can be performed
        int stepBack = epoch.endBeforeResuming();
        int resume = epoch.endBeforeResuming();

        assertTrue(epoch.resumeRefused(resume), "the program is where it was when Resume was sent: Step Back is pending");
        assertNull(epoch.send(stop, this::setVariable), "Step Back may still run the program");
        assertTrue(epoch.resumeRefused(stepBack), "the program is where it was when Step Back was sent");
        assertNotNull(epoch.send(stop, this::setVariable));
    }

    @Test
    void aStepBackRefusedWhileAResumeIsPendingLeavesTheEpochOfTheStopEndedUntilTheResumeIsRefusedToo() {
        int stop = epoch.end();
        int stepBack = epoch.endBeforeResuming();
        int resume = epoch.endBeforeResuming();

        assertFalse(epoch.resumeRefused(stepBack), "Resume may still run the program");
        assertNull(epoch.send(stop, this::setVariable));
        assertTrue(epoch.resumeRefused(resume), "the program is where it was before Step Back, once both were refused");
        assertNotNull(epoch.send(stop, this::setVariable));
        assertEquals(stop, epoch.get());
    }

    @Test
    void aStopOrAContinuedEventSinceARequestWhichResumedTheProgramIsKnown() {
        epoch.end();
        int ended = epoch.endBeforeResuming();
        assertFalse(epoch.stoppedOrContinuedSince(ended));

        epoch.end();
        assertTrue(epoch.stoppedOrContinuedSince(ended), "a stop or a 'continued' event since the request");
        assertFalse(epoch.stoppedOrContinuedSince(epoch.endBeforeResuming()));
    }

    @Test
    void aResumeEndsTheEpochWithoutWaitingForARequestOfTheEpochWhichIsWritten() throws Exception {
        int stop = epoch.end();
        var writing = new CountDownLatch(1);
        var mayWrite = new CountDownLatch(1);
        // Set Value checks the epoch and writes its request, which a debug adapter that doesn't read its input blocks...
        var setValue = new Thread(() -> epoch.send(stop, () -> {
            writing.countDown();
            await(mayWrite);
            return setVariable();
        }), "Set Value");
        setValue.start();
        assertTrue(writing.await(BOUND_MILLIS, TimeUnit.MILLISECONDS));
        try {
            // ... while the EDT ends the epoch, as the user resumes the program
            var edt = new Thread(epoch::endBeforeResuming, "EDT");
            edt.start();

            assertEquals(Thread.State.TERMINATED, waitUntilBlockedByOrEnded(edt, setValue),
                    "the EDT doesn't wait for the request which is written (#2651)");
            assertEquals(stop + 1, epoch.get());
        } finally {
            mayWrite.countDown();
            setValue.join(BOUND_MILLIS);
        }
        assertEquals(List.of("setVariable"), written);
        assertNull(epoch.send(stop, this::setVariable), "a request of the epoch which ended isn't sent");
    }

    @Test
    void theRequestWhichResumesTheProgramIsWrittenAfterTheRequestOfTheEpochWhichIsWritten() throws Exception {
        int stop = epoch.end();
        var writing = new CountDownLatch(1);
        var mayWrite = new CountDownLatch(1);
        // Set Value checks the epoch and writes its request...
        var setValue = new Thread(() -> epoch.send(stop, () -> {
            writing.countDown();
            await(mayWrite);
            return setVariable();
        }), "Set Value");
        setValue.start();
        assertTrue(writing.await(BOUND_MILLIS, TimeUnit.MILLISECONDS));
        // ... while Step Over ends the epoch on the EDT, and its request is written on the thread of the requests
        epoch.endBeforeResuming();
        var requests = new Thread(() -> {
            epoch.awaitRequestsOfEndedEpoch();
            written.add("next");
        }, "DAP Requests");
        requests.start();

        assertEquals(Thread.State.BLOCKED, waitUntilBlockedByOrEnded(requests, setValue),
                "the request which resumes the program waits for the request of the epoch");
        mayWrite.countDown();
        setValue.join(BOUND_MILLIS);
        requests.join(BOUND_MILLIS);
        assertEquals(List.of("setVariable", "next"), written, "the request of the epoch is written before the resume");
        assertNull(epoch.send(stop, this::setVariable), "the request of the epoch isn't sent after the resume");
    }

    @Test
    void aRefusalDoesNotWaitWhileARequestOfAnEpochIsWritten() throws Exception {
        epoch.end();
        int ended = epoch.endBeforeResuming();
        int stop = epoch.end();
        var writing = new CountDownLatch(1);
        var mayWrite = new CountDownLatch(1);
        // Set Value writes its request at the stop...
        var setValue = new Thread(() -> epoch.send(stop, () -> {
            writing.countDown();
            await(mayWrite);
            return setVariable();
        }), "Set Value");
        setValue.start();
        assertTrue(writing.await(BOUND_MILLIS, TimeUnit.MILLISECONDS), "Set Value doesn't write its request");
        // ... while the thread which reads the messages of the debug adapter handles the refusal of an earlier request
        var reader = new Thread(() -> epoch.resumeRefused(ended), "DAP messages");
        reader.start();
        try {
            assertEquals(Thread.State.TERMINATED, waitUntilBlockedByOrEnded(reader, setValue),
                    "the refusal waits for the request");
        } finally {
            mayWrite.countDown();
            setValue.join(BOUND_MILLIS);
            reader.join(BOUND_MILLIS);
        }
        assertEquals(stop, epoch.get(), "the epoch of the stop stays the current one");
        assertEquals(List.of("setVariable"), written);
    }

    private CompletableFuture<String> setVariable() {
        written.add("setVariable");
        return CompletableFuture.completedFuture("42");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(BOUND_MILLIS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    /**
     * Waits until the given thread is blocked on a lock which the given owner holds, or has ended, and returns its
     * state then.
     * <p>
     * A thread is also blocked for a moment on other locks of the JVM, such as a lock of the coverage agent or of a
     * class which another thread of the test's application loads: only a lock which the owner holds, which is the lock
     * of the epoch while the owner writes its request, counts.
     */
    private static Thread.State waitUntilBlockedByOrEnded(Thread thread, Thread owner) throws InterruptedException {
        var threads = ManagementFactory.getThreadMXBean();
        long end = System.currentTimeMillis() + BOUND_MILLIS;
        while (System.currentTimeMillis() < end) {
            var state = thread.getState();
            if (state == Thread.State.TERMINATED) {
                return state;
            }
            if (state == Thread.State.BLOCKED) {
                ThreadInfo info = threads.getThreadInfo(thread.threadId());
                if (info != null && info.getLockOwnerId() == owner.threadId()) {
                    return state;
                }
            }
            Thread.sleep(1);
        }
        return thread.getState();
    }
}
