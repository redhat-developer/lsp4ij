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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.process.NopProcessHandler;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.dap.configurations.extractors.NetworkAddressExtractor;
import com.redhat.devtools.lsp4ij.dap.descriptors.ServerReadyConfig;
import org.jetbrains.annotations.NotNull;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;

/**
 * The wait for a debug adapter to print a line which matches its ready pattern ends (#2633): with the address and the
 * port of the line, an IPv6 address without its brackets, when the line comes, and otherwise, once the debug adapter
 * has printed nothing for the timeout after its last line, with a failure which names the pattern and the last lines
 * which it printed on its standard output and error, rather than never. A debug adapter which prints nothing, as one
 * which compiles what it needs first, is waited for as long as it takes, and each line puts the timeout off. The tests
 * of the timeout move the clock of the tracker on rather than let the timeout pass, so that no line comes too late for
 * it however slow the machine is, but one, of a single line, whose short timeout passes as the scheduled check sees it.
 */
public class DAPServerReadyTrackerTest extends BasePlatformTestCase {

    // Bounds the waits for the tracker, so that a test fails instead of hanging
    private static final long BOUND_SECONDS = 60;
    private static final String RDBG_PATTERN = "DEBUGGER: Debugger can attach via TCP/IP (${address}:${port})";
    // The pattern of the Ruby template, which rdbg doesn't print (#2628)
    private static final String TEMPLATE_PATTERN = "Debug server listening at ";
    private static final Duration TIMEOUT = DAPServerReadyTracker.READY_PATTERN_TIMEOUT;

    public void testADebugAdapterWhichPrintsTheLineOfItsReadyPatternIsReadyAtTheAddressAndThePortOfTheLine()
            throws Exception {
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(new ServerReadyConfig(RDBG_PATTERN), DebugMode.LAUNCH, processHandler);
        tracker.track();

        processHandler.notifyTextAvailable("DEBUGGER: Debugger can attach via TCP/IP ([::1]:12345)\n",
                ProcessOutputType.STDERR);

        tracker.get(BOUND_SECONDS, TimeUnit.SECONDS);
        assertEquals("::1", tracker.getAddress());
        assertEquals(Integer.valueOf(12345), tracker.getPort());
        assertNull(tracker.getNotReadyFailure());
    }

    public void testTheLineOfADebugAdapterWhichTalksOverItsStandardInputAndOutputOnlySaysThatItIsReady()
            throws Exception {
        // A debug adapter whose transport is stdio is talked to over its standard input and output, whatever address and
        // port the line has (#2563)
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(
                ServerReadyConfig.readyPatternOnly(new NetworkAddressExtractor(RDBG_PATTERN)), DebugMode.LAUNCH,
                processHandler);
        tracker.track();

        processHandler.notifyTextAvailable("DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:12345)\n",
                ProcessOutputType.STDERR);

        tracker.get(BOUND_SECONDS, TimeUnit.SECONDS);
        assertNull(tracker.getAddress());
        assertNull(tracker.getPort());
        assertNull(tracker.getNotReadyFailure());
    }

    public void testADebugAdapterWhichPrintsNoLineThatMatchesItsReadyPatternAndThenNothingFailsWithWhatItPrinted()
            throws Exception {
        var now = new AtomicLong();
        DAPServerReadyTracker.setReadyPatternClock(now::get, getTestRootDisposable());
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(new ServerReadyConfig(TEMPLATE_PATTERN), DebugMode.LAUNCH,
                processHandler);
        // As rdbg prints, and the command line, which the process handler prints and the debug adapter doesn't
        processHandler.notifyTextAvailable("rdbg --open --port 12345 hello.rb\n", ProcessOutputType.SYSTEM);
        processHandler.notifyTextAvailable("DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:12345)\n",
                ProcessOutputType.STDERR);
        processHandler.notifyTextAvailable(" \n", ProcessOutputType.STDOUT);
        processHandler.notifyTextAvailable("  Hello  \n", ProcessOutputType.STDOUT);
        processHandler.notifyTextAvailable("DEBUGGER: wait for debugger connection...\n", ProcessOutputType.STDERR);

        tracker.track();

        now.addAndGet(TIMEOUT.toNanos());
        tracker.checkIdleNow();
        var notReady = getNotReadyFailure(tracker);
        assertEquals(TEMPLATE_PATTERN, notReady.getPattern());
        assertEquals(TIMEOUT, notReady.getTimeout());
        assertEquals("what the debug adapter printed on its standard output and error, stripped, without blank lines",
                List.of("DEBUGGER: Debugger can attach via TCP/IP (127.0.0.1:12345)", "Hello",
                        "DEBUGGER: wait for debugger connection..."),
                notReady.getPrintedLines());
    }

    public void testTheFailureOfADebugAdapterWhichPrintsManyLinesHasTheLastOnes() throws Exception {
        var now = new AtomicLong();
        DAPServerReadyTracker.setReadyPatternClock(now::get, getTestRootDisposable());
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(new ServerReadyConfig(TEMPLATE_PATTERN), DebugMode.LAUNCH,
                processHandler);
        IntStream.rangeClosed(1, DAPAdapterExitListener.MAX_LINES + 2)
                .forEach(line -> processHandler.notifyTextAvailable("line " + line + "\n", ProcessOutputType.STDOUT));

        tracker.track();

        now.addAndGet(TIMEOUT.toNanos());
        tracker.checkIdleNow();
        assertEquals(IntStream.rangeClosed(3, DAPAdapterExitListener.MAX_LINES + 2).mapToObj(line -> "line " + line)
                .toList(), getNotReadyFailure(tracker).getPrintedLines());
    }

    public void testADebugAdapterWhichPrintsNothingIsWaitedForUntilItPrintsALine() throws Exception {
        var now = new AtomicLong();
        DAPServerReadyTracker.setReadyPatternClock(now::get, getTestRootDisposable());
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(new ServerReadyConfig(TEMPLATE_PATTERN), DebugMode.LAUNCH,
                processHandler);
        tracker.track();

        // As the Julia template, which installs and compiles what its debug adapter needs without a word, on its first
        // run
        now.addAndGet(Duration.ofHours(1).toNanos());
        tracker.checkIdleNow();
        assertFalse("a debug adapter which has printed nothing is waited for", tracker.isDone());

        processHandler.notifyTextAvailable("Precompiling DebugAdapter...\n", ProcessOutputType.STDERR);
        now.addAndGet(TIMEOUT.minusSeconds(1).toNanos());
        tracker.checkIdleNow();
        assertFalse("the timeout counts from the first line", tracker.isDone());

        now.addAndGet(Duration.ofSeconds(1).toNanos());
        tracker.checkIdleNow();
        assertEquals(List.of("Precompiling DebugAdapter..."), getNotReadyFailure(tracker).getPrintedLines());
    }

    public void testEachLineWhichTheDebugAdapterPrintsPutsTheTimeoutOff() throws Exception {
        var now = new AtomicLong();
        DAPServerReadyTracker.setReadyPatternClock(now::get, getTestRootDisposable());
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(new ServerReadyConfig(TEMPLATE_PATTERN), DebugMode.LAUNCH,
                processHandler);
        tracker.track();
        processHandler.notifyTextAvailable("Installing...\n", ProcessOutputType.STDOUT);

        now.addAndGet(TIMEOUT.minusSeconds(1).toNanos());
        processHandler.notifyTextAvailable("Still installing...\n", ProcessOutputType.STDOUT);
        now.addAndGet(TIMEOUT.minusSeconds(1).toNanos());
        tracker.checkIdleNow();
        assertFalse("the timeout counts from the last line", tracker.isDone());

        now.addAndGet(Duration.ofSeconds(1).toNanos());
        tracker.checkIdleNow();
        var notReady = getNotReadyFailure(tracker);
        assertEquals(TIMEOUT, notReady.getTimeout());
        assertEquals(List.of("Installing...", "Still installing..."), notReady.getPrintedLines());
    }

    public void testADebugAdapterWhichPrintsOnlyBlankLinesFailsWithoutLines() throws Exception {
        // A short timeout which passes for real, as the scheduled check sees it: a single line can't come too late
        DAPServerReadyTracker.setReadyPatternTimeout(Duration.ofMillis(200), getTestRootDisposable());
        var processHandler = startedProcessHandler();
        var tracker = new DAPServerReadyTracker(new ServerReadyConfig(TEMPLATE_PATTERN), DebugMode.LAUNCH,
                processHandler);
        processHandler.notifyTextAvailable(" \n", ProcessOutputType.STDOUT);

        tracker.track();

        assertEmpty(getNotReadyFailure(tracker).getPrintedLines());
    }

    private static @NotNull NopProcessHandler startedProcessHandler() {
        var processHandler = new NopProcessHandler();
        processHandler.startNotify();
        return processHandler;
    }

    /**
     * Waits for the given tracker to fail, and returns its failure, which must be the one of a debug adapter which
     * printed no line that matches its ready pattern in time.
     */
    private static @NotNull DAPServerReadyTracker.NotReadyException getNotReadyFailure(
            @NotNull DAPServerReadyTracker tracker) throws Exception {
        try {
            tracker.get(BOUND_SECONDS, TimeUnit.SECONDS);
        } catch (ExecutionException e) {
            var notReady = assertInstanceOf(e.getCause(), DAPServerReadyTracker.NotReadyException.class);
            assertSame(notReady, tracker.getNotReadyFailure());
            return notReady;
        }
        throw new AssertionError("the tracker of a debug adapter which printed no line that matches its ready "
                + "pattern is ready");
    }
}
