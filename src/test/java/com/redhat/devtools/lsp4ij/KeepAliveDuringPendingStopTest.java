/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.util.Alarm;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Once its last document has disconnected, a language server is stopped after lastDocumentDisconnectedTimeout,
 * unless something keeps it alive by then: a lease taken while the stop is pending cancels it, and a stop that comes
 * due while keepServerAlive() says so, or fails to answer, leaves the server running. Until the stop runs, the server
 * stays started, and neither the pending stop nor its cancellation changes the status of an explicit stop. A lease
 * keeps the server running across a restart until it ends. A stop for idleness asked for while a restart connects the
 * open documents again, as by the end of a lease, is decided once they are connected or the start has ended without
 * that: the restarting server isn't stopped as it starts, and a restarted server that no stop was asked for keeps
 * running. So is a stop that comes due while a document connects, once it is connected or the connection has ended
 * without that: a connection cancels the pending stop only once it has connected its document, so that one which
 * connects nothing leaves it pending, and one asked for before a restart leaves it to the reconnection.
 */
public class KeepAliveDuringPendingStopTest extends UsefulTestCase {
    // How long a stop scheduled after the last document stays pending: until the test runs it, or the tear down cancels
    // it, however slow the runner is. Only the stop at once comes due by itself.
    private static final int PENDING_STOP_SECONDS = (int) TimeUnit.HOURS.toSeconds(1);

    private LSPCodeInsightTestFixture fixture;
    private KeptServer definition;
    // The language servers whose stop the test scheduled
    private final List<LanguageServerWrapper> scheduledStops = new CopyOnWriteArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var builder = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName());
        fixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(builder.getFixture());
        fixture.setUp();
        definition = new KeptServer();
        LanguageServersRegistry.getInstance().addServerDefinition(fixture.getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.kept"), null)));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            try {
                // A stop that the test left pending must not come due in a later test
                for (var wrapper : scheduledStops) {
                    stopAlarm(wrapper).cancelAllRequests();
                }
                if (fixture != null && definition != null) {
                    LanguageServersRegistry.getInstance().removeServerDefinition(fixture.getProject(), definition);
                }
            } finally {
                if (fixture != null) {
                    fixture.tearDown();
                }
            }
        } finally {
            super.tearDown();
        }
    }

    public void testTheServerStaysStartedWhileItsStopIsPending() throws Exception {
        var wrapper = start().getServerWrapper();
        Instant now = Instant.parse("2026-11-29T10:15:00Z");
        wrapper.setClock(Clock.fixed(now, ZoneOffset.UTC));
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        definition.statusChanges.clear();
        // As the last document's disconnection does when nothing keeps the server alive
        startStopTimer(wrapper);

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertEquals(now.plusSeconds(PENDING_STOP_SECONDS), wrapper.getPendingStopAt());
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());
        assertEquals(List.of(now.plusSeconds(PENDING_STOP_SECONDS)), pendingStopEvents);
        assertEmpty(definition.statusChanges);
    }

    public void testADocumentReconnectingCancelsThePendingStop() throws Exception {
        var wrapper = start().getServerWrapper();
        Instant now = Instant.parse("2026-11-29T10:15:00Z");
        wrapper.setClock(Clock.fixed(now, ZoneOffset.UTC));
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        startStopTimer(wrapper);
        assertNotNull(wrapper.getPendingStopAt());
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());

        var file = fixture.addFileToProject("reconnect.kept", "").getVirtualFile();
        assertNotNull(wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(10, TimeUnit.SECONDS));

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertEquals(0, stopAlarm(wrapper).getActiveRequestCount());
        assertEquals(2, pendingStopEvents.size());
        assertNull(pendingStopEvents.get(1));
    }

    public void testALeaseTakenWhileTheStopIsPendingCancelsIt() throws Exception {
        var item = start();
        var wrapper = item.getServerWrapper();
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        startStopTimer(wrapper);
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());
        assertNotNull(wrapper.getPendingStopAt());

        var lease = item.keepAlive();
        try {
            assertEquals(ServerStatus.started, wrapper.getServerStatus());
            assertEquals(0, stopAlarm(wrapper).getActiveRequestCount());
            assertNull(wrapper.getPendingStopAt());
            assertEquals(2, pendingStopEvents.size());
            assertNull(pendingStopEvents.get(1));
        } finally {
            lease.dispose();
        }
    }

    public void testALeaseThatCancelsAPendingStopLeavesAnExplicitStopStopping() throws Exception {
        var item = start();
        var wrapper = item.getServerWrapper();
        startStopTimer(wrapper);
        // An explicit stop() sets stopping, then cancels the pending stop: the lease comes in between
        wrapper.updateStatus(ServerStatus.stopping);

        var lease = item.keepAlive();
        try {
            assertEquals(0, stopAlarm(wrapper).getActiveRequestCount());
            assertEquals(ServerStatus.stopping, wrapper.getServerStatus());
        } finally {
            lease.dispose();
        }
    }

    public void testALeaseThatEndsAsTheServerRestartsLetsItStartBeforeItStops() throws Exception {
        var item = start();
        var wrapper = item.getServerWrapper();
        // As a file operation just before the restart takes one, which ends once the stopped server is told of it
        var lease = item.keepAlive();
        var initialize = definition.getServer().holdInitialize();
        CompletableFuture<LanguageServer> restarted;
        try {
            wrapper.restart();
            definition.statusChanges.clear();
            // A feature asks for the restarted server, which has no document until it has initialized
            restarted = wrapper.getInitializedServer();

            lease.dispose();
            assertFalse("the end of the lease must not stop the restarted server as it starts", restarted.isDone());
            assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
        } finally {
            initialize.complete(null);
        }
        // The request isn't ended by the end of the lease: it gets the restarted server, or none if the stop below
        // came first. In unit-test mode that stop comes at once, as nothing keeps the server running
        restarted.get(10, TimeUnit.SECONDS);
        // Then the end of the lease is decided: nothing keeps the server, which has no document, running
        PlatformTestUtil.waitWithEventsDispatching("the restarted server must stop once it has started",
                () -> definition.statusChanges.contains(ServerStatus.stopping), 10);
        var started = definition.statusChanges.indexOf(ServerStatus.started);
        assertTrue("the restarted server must start before the end of the lease stops it: " + definition.statusChanges,
                started >= 0 && started < definition.statusChanges.indexOf(ServerStatus.stopping));
    }

    public void testALeaseHeldAcrossARestartKeepsTheRestartedServerRunningUntilItEnds() throws Exception {
        var item = start();
        var wrapper = item.getServerWrapper();
        var heldAcross = item.keepAlive();
        try {
            wrapper.restart();
            var restarted = new LanguageServerItem(wrapper.getInitializedServer().get(10, TimeUnit.SECONDS), wrapper);
            awaitNoIdleStopHold(wrapper);
            assertSame(item, heldAcross.get());
            definition.statusChanges.clear();

            restarted.keepAlive().dispose();
            assertFalse("the lease held across the restart must keep the restarted server running",
                    definition.statusChanges.contains(ServerStatus.stopping));
        } finally {
            heldAcross.dispose();
        }
        // In unit-test mode, the stop comes at once
        assertTrue("the end of the last lease must stop the server, which has no document",
                definition.statusChanges.contains(ServerStatus.stopping));
    }

    public void testALeaseTakenAfterARestartStopsTheServerWithoutDocumentWhenItEnds() throws Exception {
        var wrapper = start().getServerWrapper();
        wrapper.restart();
        var item = new LanguageServerItem(wrapper.getInitializedServer().get(10, TimeUnit.SECONDS), wrapper);
        awaitNoIdleStopHold(wrapper);
        definition.statusChanges.clear();

        item.keepAlive().dispose();
        // In unit-test mode, the stop comes at once
        assertTrue("the end of the lease must stop the server, which has no document",
                definition.statusChanges.contains(ServerStatus.stopping));
    }

    public void testALeaseTakenBeforeTheServerStartsKeepsItRunningAndStopsItWhenItEnds() throws Exception {
        var wrapper = new LanguageServerWrapper(fixture.getProject(), definition);
        Disposer.register(getTestRootDisposable(), wrapper);
        var lease = new LanguageServerItem(null, wrapper).keepAlive();
        try {
            assertNotNull(wrapper.getInitializedServer().get(10, TimeUnit.SECONDS));
            // As the disconnection of the last document does: the lease keeps the server, which has none
            wrapper.maybeShutdown();
            assertEquals(ServerStatus.started, wrapper.getServerStatus());
            definition.statusChanges.clear();
        } finally {
            lease.dispose();
        }
        assertTrue("the end of the lease must stop the server, which has no document",
                definition.statusChanges.contains(ServerStatus.stopping));
    }

    public void testARestartedServerWithoutDocumentOrLeaseKeepsRunning() throws Exception {
        // As LanguageServerManager.start() restarts a stopped language server, which can be used without a document
        var wrapper = start().getServerWrapper();
        definition.statusChanges.clear();

        wrapper.restart();
        assertNotNull(wrapper.getInitializedServer().get(10, TimeUnit.SECONDS));
        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertEquals("only the stop of the restart must stop the server", 1,
                definition.statusChanges.stream().filter(ServerStatus.stopping::equals).count());
    }

    public void testTheReconnectionOfARestartEndsWhenItsStartFails() throws Exception {
        var item = start();
        var wrapper = item.getServerWrapper();
        definition.failingStart = true;

        wrapper.restart();
        PlatformTestUtil.waitWithEventsDispatching("the start of the restart must fail",
                () -> wrapper.getServerError() != null && wrapper.getServerStatus() == ServerStatus.stopped, 10);
        awaitNoIdleStopHold(wrapper);
        definition.statusChanges.clear();

        // Nothing holds off a stop for idleness any longer
        item.keepAlive().dispose();
        assertTrue(definition.statusChanges.contains(ServerStatus.stopping));
    }

    public void testTheReconnectionOfAStartForAnEndedConnectionEndsWhenTheStartIsStopped() throws Exception {
        var wrapper = start().getServerWrapper();
        var file = fixture.addFileToProject("ended.kept", "").getVirtualFile();
        assertNotNull(wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true))
                .get(10, TimeUnit.SECONDS));
        // As when the connection to the language server has ended: the next start connects its documents again
        endTheConnection(wrapper);
        var initialize = definition.getServer().holdInitialize();
        try {
            wrapper.start();
            wrapper.stop();
        } finally {
            initialize.complete(null);
        }
        awaitNoIdleStopHold(wrapper);
    }

    public void testTheReconnectionOfARestartEndsWhenTheRestartIsStopped() throws Exception {
        var item = start();
        var wrapper = item.getServerWrapper();
        var initialize = definition.getServer().holdInitialize();
        try {
            wrapper.restart();
            wrapper.stop();
        } finally {
            initialize.complete(null);
        }
        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.waitWithEventsDispatching("the stopped restart must end",
                () -> wrapper.getServerStatus() == ServerStatus.stopped, 10);
        definition.statusChanges.clear();

        // Nothing holds off a stop for idleness any longer
        item.keepAlive().dispose();
        assertTrue(definition.statusChanges.contains(ServerStatus.stopping));
    }

    public void testAStopThatComesDueWhileTheClientKeepsTheServerAliveLeavesItRunning() throws Exception {
        var wrapper = start().getServerWrapper();
        // keepServerAlive() is asked, not announced: it now says yes, while the stop is pending
        definition.keepAlive = true;

        wrapper.stopIfNotKeptAlive();
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertTrue(wrapper.isActive());
    }

    public void testAScheduledStopThatComesDueWhileTheClientKeepsTheServerAliveLeavesItRunning() throws Exception {
        definition.stopAtOnce = true;
        var wrapper = start().getServerWrapper();
        definition.keepAlive = true;
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        startStopTimer(wrapper);

        var stopAlarm = stopAlarm(wrapper);
        PlatformTestUtil.waitWithEventsDispatching("the scheduled stop must run",
                () -> stopAlarm.getActiveRequestCount() == 0, 10);
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertEmpty(pendingStopEvents);
        assertTrue(wrapper.isActive());
    }

    public void testADelayedStopThatComesDueWhileTheClientKeepsTheServerAliveClearsPendingStopTime() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        startStopTimer(wrapper);
        assertNotNull(wrapper.getPendingStopAt());

        definition.keepAlive = true;
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertTrue(wrapper.isActive());
        assertEquals(2, pendingStopEvents.size());
        assertNull(pendingStopEvents.get(1));
    }

    public void testAStopThatComesDueWhenTheKeepAliveCheckFailsLeavesTheServerRunning() throws Exception {
        var wrapper = start().getServerWrapper();
        definition.keepAliveFailure = new IllegalStateException("keepServerAlive() failed");

        wrapper.stopIfNotKeptAlive();
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertTrue(wrapper.isActive());
    }

    public void testAStopForIdlenessAskedForWhenTheKeepAliveCheckFailsLeavesTheServerRunning() throws Exception {
        var wrapper = start().getServerWrapper();
        definition.keepAliveFailure = new IllegalStateException("keepServerAlive() failed");

        // As the end of a lease, or of a connection that a stop came due during, asks for it
        wrapper.maybeShutdown();
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertTrue(wrapper.isActive());
    }

    public void testAScheduledStopThatComesDueWhenTheKeepAliveCheckFailsClearsPendingStopTime() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        startStopTimer(wrapper);
        assertNotNull(wrapper.getPendingStopAt());

        definition.keepAliveFailure = new IllegalStateException("keepServerAlive() failed");
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertTrue(wrapper.isActive());
        assertEquals(2, pendingStopEvents.size());
        assertNull(pendingStopEvents.get(1));
    }

    public void testARestartingServerClearsPendingStopAndDefersIdleStop() throws Exception {
        var wrapper = start().getServerWrapper();
        startStopTimer(wrapper);
        assertNotNull(wrapper.getPendingStopAt());

        var initialize = definition.getServer().holdInitialize();
        try {
            wrapper.restart();
            assertNull(wrapper.getPendingStopAt());
        } finally {
            initialize.complete(null);
        }
        assertNotNull(wrapper.getInitializedServer().get(10, TimeUnit.SECONDS));
        awaitNoIdleStopHold(wrapper);
        assertNull(wrapper.getPendingStopAt());
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
    }

    public void testALongTimeoutBeyondIntegerMaxMillisSchedulesInChunksAndDoesNotStopEarly() throws Exception {
        int longTimeoutSeconds = 3_000_000; // 3,000,000,000 ms > Integer.MAX_VALUE (2,147,483,647 ms)
        definition.timeoutSeconds = longTimeoutSeconds;
        var wrapper = start().getServerWrapper();
        Instant start = Instant.parse("2026-11-29T10:15:00Z");
        var clock = new MutableClock(start, ZoneOffset.UTC);
        wrapper.setClock(clock);
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        definition.statusChanges.clear();

        startStopTimer(wrapper);
        Instant expectedStopAt = start.plusSeconds(longTimeoutSeconds);
        assertEquals(expectedStopAt, wrapper.getPendingStopAt());
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());
        assertEquals(List.of(expectedStopAt), pendingStopEvents);

        // First Alarm chunk (Integer.MAX_VALUE ms) fires before pendingStopAt: must reschedule without stopping
        clock.advanceBy(Duration.ofMillis(Integer.MAX_VALUE));
        stopAlarm(wrapper).drainRequestsInTest();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertTrue(wrapper.isActive());
        assertEmpty(definition.statusChanges);
        assertEquals(expectedStopAt, wrapper.getPendingStopAt());
        assertEquals(1, pendingStopEvents.size());
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());

        // Remaining delay elapses up to pendingStopAt: now the final chunk clears pendingStopAt and stops the server
        long remainingMs = Duration.between(clock.instant(), expectedStopAt).toMillis();
        assertTrue("Expected positive remaining delay before pendingStopAt", remainingMs > 0);
        clock.advanceBy(Duration.ofMillis(remainingMs));
        stopAlarm(wrapper).drainRequestsInTest();

        assertNull(wrapper.getPendingStopAt());
        assertEquals(2, pendingStopEvents.size());
        assertNull(pendingStopEvents.get(1));
        PlatformTestUtil.waitWithEventsDispatching("the server must stop after the full long timeout",
                () -> definition.statusChanges.contains(ServerStatus.stopped), 10);
        assertEquals(List.of(ServerStatus.stopping, ServerStatus.stopped), definition.statusChanges);
    }

    public void testAStaleLongTimeoutCallbackDoesNotClearOrRescheduleANewerTimer() throws Exception {
        definition.timeoutSeconds = 3_000_000;
        var wrapper = start().getServerWrapper();
        Instant t0 = Instant.parse("2026-11-29T10:15:00Z");
        var clock = new MutableClock(t0, ZoneOffset.UTC);
        wrapper.setClock(clock);

        startStopTimer(wrapper);
        long firstGeneration = stopTimerGeneration(wrapper);

        // Replace with a newer timer
        clock.advanceBy(Duration.ofSeconds(60));
        definition.timeoutSeconds = PENDING_STOP_SECONDS;
        startStopTimer(wrapper);
        Instant secondExpectedStopAt = clock.instant().plusSeconds(PENDING_STOP_SECONDS);
        assertEquals(secondExpectedStopAt, wrapper.getPendingStopAt());

        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        definition.statusChanges.clear();

        // Simulate a stale callback from the first timer's chunk firing late
        var onStopTimerFired = LanguageServerWrapper.class.getDeclaredMethod("onStopTimerFired", long.class);
        onStopTimerFired.setAccessible(true);
        onStopTimerFired.invoke(wrapper, firstGeneration);

        assertEquals(secondExpectedStopAt, wrapper.getPendingStopAt());
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertEmpty(pendingStopEvents);
        assertEmpty(definition.statusChanges);
    }

    public void testASubMillisecondRemainingDurationReschedulesNonZeroDelayUntilTargetInstantIsReached() throws Exception {
        assertEquals(0L, LanguageServerWrapper.ceilingMillis(Duration.ZERO));
        assertEquals(1L, LanguageServerWrapper.ceilingMillis(Duration.ofNanos(1)));
        assertEquals(1L, LanguageServerWrapper.ceilingMillis(Duration.ofNanos(500_000)));
        assertEquals(2L, LanguageServerWrapper.ceilingMillis(Duration.ofMillis(1).plusNanos(1)));

        var wrapper = start().getServerWrapper();
        Instant t0 = Instant.parse("2026-11-29T10:15:00Z");
        var clock = new MutableClock(t0, ZoneOffset.UTC);
        wrapper.setClock(clock);
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);
        definition.statusChanges.clear();

        startStopTimer(wrapper);
        Instant expectedStopAt = t0.plusSeconds(PENDING_STOP_SECONDS);
        assertEquals(expectedStopAt, wrapper.getPendingStopAt());

        // Advance to 0.5 ms (500,000 ns) before expectedStopAt and fire the alarm callback early
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS).minusNanos(500_000));
        assertTrue(clock.instant().isBefore(expectedStopAt));
        assertEquals(1L, LanguageServerWrapper.ceilingMillis(Duration.between(clock.instant(), expectedStopAt)));
        stopAlarm(wrapper).drainRequestsInTest();

        // Server must stay started, pendingStopAt must remain set, and a non-zero follow-up chunk must be queued
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertTrue(wrapper.isActive());
        assertEquals(expectedStopAt, wrapper.getPendingStopAt());
        assertEquals(List.of(expectedStopAt), pendingStopEvents);
        assertEmpty(definition.statusChanges);
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());

        // Advance the remaining 500,000 ns to reach expectedStopAt and fire the rescheduled alarm
        clock.advanceBy(Duration.ofNanos(500_000));
        assertEquals(expectedStopAt, clock.instant());
        stopAlarm(wrapper).drainRequestsInTest();

        assertNull(wrapper.getPendingStopAt());
        assertEquals(2, pendingStopEvents.size());
        assertNull(pendingStopEvents.get(1));
        PlatformTestUtil.waitWithEventsDispatching("the server must stop once the target instant is reached",
                () -> definition.statusChanges.contains(ServerStatus.stopped), 10);
        assertEquals(List.of(ServerStatus.stopping, ServerStatus.stopped), definition.statusChanges);
    }

    public void testAScheduledStopThatFiresWhileReconnectingClearsPendingStopAndDefersIdleStop() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        List<Instant> pendingStopEvents = recordPendingStopChanges(wrapper);

        var initialize = definition.getServer().holdInitialize();
        CompletableFuture<LanguageServer> restarted;
        try {
            wrapper.restart();
            definition.statusChanges.clear();
            restarted = wrapper.getInitializedServer();
            assertTrue("the restart must hold off the stops for idleness until it has reconnected", idleStopHolds(wrapper) > 0);

            startStopTimer(wrapper);
            Instant scheduledStopAt = wrapper.getPendingStopAt();
            assertNotNull(scheduledStopAt);
            assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());

            // Fire the scheduled idle-stop timer while reconnection is still in progress
            clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
            stopAlarm(wrapper).drainRequestsInTest();

            assertNull(wrapper.getPendingStopAt());
            assertEquals(0, stopAlarm(wrapper).getActiveRequestCount());
            assertEquals(2, pendingStopEvents.size());
            assertEquals(scheduledStopAt, pendingStopEvents.get(0));
            assertNull(pendingStopEvents.get(1));
            assertFalse("The callback must not stop or cancel the restarting server during reconnection",
                    restarted.isDone());
            assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
            assertTrue(idleStopAskedWhileHeld(wrapper));
        } finally {
            initialize.complete(null);
        }

        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.waitWithEventsDispatching("the restarted server must stop once reconnection completes",
                () -> definition.statusChanges.contains(ServerStatus.stopped)
                        && wrapper.getServerStatus() == ServerStatus.stopped, 10);
        int started = definition.statusChanges.indexOf(ServerStatus.started);
        int stopping = definition.statusChanges.indexOf(ServerStatus.stopping);
        int stopped = definition.statusChanges.indexOf(ServerStatus.stopped);
        assertTrue("the restarted server must start before the deferred idle stop runs: " + definition.statusChanges,
                started >= 0 && stopping > started && stopped > stopping);
        assertEquals(ServerStatus.stopped, wrapper.getServerStatus());
        assertFalse(idleStopAskedWhileHeld(wrapper));
    }

    public void testAScheduledStopThatFiresWhileReconnectingKeepsServerRunningWhenDocumentReconnects() throws Exception {
        var psiFile = fixture.configureByText("reconnecting.kept", "");
        fixture.openFileInEditor(psiFile.getVirtualFile());
        var item = LanguageServerManager.getInstance(fixture.getProject()).getLanguageServer(definition.getId())
                .get(10, TimeUnit.SECONDS);
        assertNotNull(item);
        var wrapper = item.getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        PlatformTestUtil.waitWithEventsDispatching("the open document must connect",
                () -> wrapper.isConnectedTo(wrapper.toUri(psiFile.getVirtualFile())), 10);

        var initialize = definition.getServer().holdInitialize();
        CompletableFuture<LanguageServer> restarted;
        try {
            wrapper.restart();
            definition.statusChanges.clear();
            restarted = wrapper.getInitializedServer();
            assertTrue("the restart must hold off the stops for idleness until it has reconnected", idleStopHolds(wrapper) > 0);
            // The restart disconnects the open document before it connects it again: until then, the open document
            // keeps the server alive, and the stop that fires isn't asked for at all, as on a slow machine
            PlatformTestUtil.waitWithEventsDispatching("the restart must disconnect the open document",
                    () -> wrapper.getOpenedDocuments().isEmpty(), 10);

            // The stop that this schedules, also when something cancels it right after
            long stopTimer = stopTimerGeneration(wrapper) + 1;
            startStopTimer(wrapper);
            assertNotNull(wrapper.getPendingStopAt());

            clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
            stopAlarm(wrapper).drainRequestsInTest();

            assertNull(wrapper.getPendingStopAt());
            assertFalse(restarted.isDone());
            assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
            // Failed three times on CI (#2487): a connection of the open document asked for before the restart, as by
            // its editor or its code lens, reached the language server only now, and cancelled the stop before it fired
            assertTrue("the stop must be held off for the reconnection, but " + whatKeepsTheServerAlive(wrapper)
                            + (stopTimerGeneration(wrapper) != stopTimer ? ", and the stop was cancelled before it fired" : ""),
                    idleStopAskedWhileHeld(wrapper));
        } finally {
            initialize.complete(null);
        }

        assertNotNull(restarted.get(10, TimeUnit.SECONDS));
        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
        assertTrue(wrapper.isConnectedTo(wrapper.toUri(psiFile.getVirtualFile())));
    }

    public void testAConnectionAskedForBeforeARestartLeavesTheStopThatFiresWhileReconnectingToTheReconnection() throws Exception {
        var psiFile = fixture.configureByText("asked.kept", "");
        var file = psiFile.getVirtualFile();
        fixture.openFileInEditor(file);
        var item = LanguageServerManager.getInstance(fixture.getProject()).getLanguageServer(definition.getId())
                .get(10, TimeUnit.SECONDS);
        assertNotNull(item);
        var wrapper = item.getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        PlatformTestUtil.waitWithEventsDispatching("the open document must connect",
                () -> wrapper.isConnectedTo(wrapper.toUri(file)), 10);
        // A feature of the open file asks for its language server before the restart, as the selection of its editor
        // does, and the connection that it asks for then reaches the language server only once the restart has begun
        int editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, fixture.getProject());
        String url = file.getUrl();

        var initialize = definition.getServer().holdInitialize();
        CompletableFuture<LanguageServer> restarted;
        CompletableFuture<LanguageServer> askedBefore;
        try {
            wrapper.restart();
            definition.statusChanges.clear();
            restarted = wrapper.getInitializedServer();
            startStopTimer(wrapper);
            Instant stopAt = wrapper.getPendingStopAt();
            assertNotNull(stopAt);

            askedBefore = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true),
                    editorCloses, url);
            assertFalse("the connection must wait for the restarted server", askedBefore.isDone());
            assertEquals("a connection that hasn't connected the document must leave the stop pending", stopAt,
                    wrapper.getPendingStopAt());

            clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
            stopAlarm(wrapper).drainRequestsInTest();

            assertNull(wrapper.getPendingStopAt());
            assertFalse(restarted.isDone());
            assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
            assertTrue("the stop must be held off for the reconnection", idleStopAskedWhileHeld(wrapper));
        } finally {
            initialize.complete(null);
        }

        assertNotNull(askedBefore.get(10, TimeUnit.SECONDS));
        assertNotNull(restarted.get(10, TimeUnit.SECONDS));
        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
        assertTrue(wrapper.isConnectedTo(wrapper.toUri(file)));
    }

    public void testAConnectionThatConnectsNothingLeavesThePendingStop() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        var file = fixture.addFileToProject("closed.kept", "").getVirtualFile();
        // A feature of the file asks for its language server just before the last editor of the file closes, whose
        // disconnection, the last document's, schedules the stop
        int editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, fixture.getProject());
        ConnectDocumentToLanguageServerSetupParticipant.countEditorClose(file, fixture.getProject());
        startStopTimer(wrapper);
        Instant stopAt = wrapper.getPendingStopAt();
        assertNotNull(stopAt);
        definition.statusChanges.clear();

        // The connection that the feature asked for reaches the language server only now, and leaves the file
        // disconnected, as its last editor has closed since
        assertNull(wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true),
                editorCloses, file.getUrl()).get(10, TimeUnit.SECONDS));

        assertEquals("the connection, which connected nothing, must leave the stop pending", stopAt,
                wrapper.getPendingStopAt());
        assertEquals(1, stopAlarm(wrapper).getActiveRequestCount());
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();
        PlatformTestUtil.waitWithEventsDispatching("the server, which has no document, must stop",
                () -> definition.statusChanges.contains(ServerStatus.stopped), 10);
        assertEquals(List.of(ServerStatus.stopping, ServerStatus.stopped), definition.statusChanges);
    }

    public void testAStopThatComesDueWhileADocumentConnectsIsHeldOffUntilTheDocumentIsConnected() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        startStopTimer(wrapper);
        Instant stopAt = wrapper.getPendingStopAt();
        assertNotNull(stopAt);
        definition.statusChanges.clear();
        var file = fixture.addFileToProject("connecting.kept", "").getVirtualFile();
        // The connection registers the document only once a pooled thread runs it
        var queued = new CopyOnWriteArrayList<Runnable>();
        wrapper.setConnectionExecutor(queued::add);

        var connection = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
        assertEquals(1, queued.size());
        assertEquals("the connection must leave the stop pending until it has connected the document", stopAt,
                wrapper.getPendingStopAt());
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();
        assertFalse("the stop that comes due must not stop the server under the connection",
                definition.statusChanges.contains(ServerStatus.stopping));

        queued.forEach(Runnable::run);
        assertNotNull(connection.get(10, TimeUnit.SECONDS));
        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertEquals(0, stopAlarm(wrapper).getActiveRequestCount());
        assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
        assertTrue(wrapper.isConnectedTo(wrapper.toUri(file)));
    }

    public void testAConnectionThatConnectsNothingAfterAStopCameDueDuringItStopsTheServer() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        startStopTimer(wrapper);
        var file = fixture.addFileToProject("closing.kept", "").getVirtualFile();
        // A feature of the file asks for its language server, and the connection registers the document only once a
        // pooled thread runs it
        int editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, fixture.getProject());
        var queued = new CopyOnWriteArrayList<Runnable>();
        wrapper.setConnectionExecutor(queued::add);
        var connection = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true),
                editorCloses, file.getUrl());
        assertEquals(1, queued.size());
        definition.statusChanges.clear();

        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();
        assertTrue("the stop that comes due must be held off for the connection", idleStopAskedWhileHeld(wrapper));
        assertFalse(definition.statusChanges.contains(ServerStatus.stopping));

        // The last editor of the file closes before the connection registers the document, which it then doesn't
        ConnectDocumentToLanguageServerSetupParticipant.countEditorClose(file, fixture.getProject());
        queued.forEach(Runnable::run);
        assertNull(connection.get(10, TimeUnit.SECONDS));

        // The end of the connection decides the stop: nothing keeps the server, which has no document
        PlatformTestUtil.waitWithEventsDispatching("the server, which has no document, must stop once the connection ends",
                () -> definition.statusChanges.contains(ServerStatus.stopped), 10);
        assertEquals(List.of(ServerStatus.stopping, ServerStatus.stopped), definition.statusChanges);
    }

    public void testALeaseThatEndsAsADocumentConnectsLeavesTheServerToTheConnectedDocument() throws Exception {
        // As the end of a lease does
        assertAStopForIdlenessFindsTheDocumentThatConnectedSinceItsFirstCheck("lease.kept", LanguageServerWrapper::maybeShutdown);
    }

    public void testAStopThatComesDueAsADocumentConnectsLeavesTheServerToTheConnectedDocument() throws Exception {
        // As the stop scheduled after the last document does when it comes due
        assertAStopForIdlenessFindsTheDocumentThatConnectedSinceItsFirstCheck("due.kept",
                LanguageServerWrapper::stopIfNotKeptAlive);
    }

    /**
     * Runs the given stop for idleness on a thread of its own as a document connects. It finds nothing keeping the
     * language server alive, and then waits for the monitor of the language server, which this thread holds, as a stop
     * or a start can, while the connection registers the document and ends its hold. The stop then must find the
     * document, and leave the server running.
     */
    private void assertAStopForIdlenessFindsTheDocumentThatConnectedSinceItsFirstCheck(
            @NotNull String fileName, @NotNull Consumer<LanguageServerWrapper> stopForIdleness) throws Exception {
        var wrapper = start().getServerWrapper();
        definition.statusChanges.clear();
        var file = fixture.addFileToProject(fileName, "").getVirtualFile();
        // The connection registers the document only once a pooled thread runs it
        var queued = new CopyOnWriteArrayList<Runnable>();
        wrapper.setConnectionExecutor(queued::add);
        var connection = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
        assertEquals(1, queued.size());

        var stop = new Thread(() -> stopForIdleness.accept(wrapper), "stop for idleness of " + fileName);
        synchronized (wrapper) {
            stop.start();
            PlatformTestUtil.waitWithEventsDispatching("the stop must find nothing keeping the server alive, and wait for its monitor",
                    () -> isWaitingForTheMonitorOf(stop, wrapper), 10);
            queued.forEach(Runnable::run);
            assertTrue(wrapper.isConnectedTo(wrapper.toUri(file)));
            assertEquals("the connection, which connected the document, must have ended its hold", 0,
                    idleStopHolds(wrapper));
        }
        stop.join(TimeUnit.SECONDS.toMillis(10));
        assertFalse("the stop must end", stop.isAlive());

        assertNotNull("the connection must give the language server", connection.get(10, TimeUnit.SECONDS));
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertFalse("the stop must not stop the server, which has the connected document",
                definition.statusChanges.contains(ServerStatus.stopping));
        assertTrue(wrapper.isConnectedTo(wrapper.toUri(file)));
    }

    private static boolean isWaitingForTheMonitorOf(@NotNull Thread thread, @NotNull Object monitor) {
        var info = ManagementFactory.getThreadMXBean().getThreadInfo(thread.threadId());
        return info != null && info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(monitor);
    }

    public void testAnExplicitStopDuringAConnectionDecidesTheStopForIdlenessHeldOffForIt() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        startStopTimer(wrapper);
        var file = fixture.addFileToProject("stopped.kept", "").getVirtualFile();
        // The connection registers the document only once a pooled thread runs it
        var queued = new CopyOnWriteArrayList<Runnable>();
        wrapper.setConnectionExecutor(queued::add);
        var connection = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
        assertEquals(1, queued.size());
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();
        assertTrue("the stop that comes due must be held off for the connection", idleStopAskedWhileHeld(wrapper));

        // The user stops the language server, and it starts again without a document, as LanguageServerManager.start()
        // starts it
        wrapper.stop().get(10, TimeUnit.SECONDS);
        assertFalse("the explicit stop must decide the stop for idleness held off for the connection",
                idleStopAskedWhileHeld(wrapper));
        assertNotNull(wrapper.getInitializedServer().get(10, TimeUnit.SECONDS));
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        definition.statusChanges.clear();

        // The connection, which was for the stopped start, ends without the document
        queued.forEach(Runnable::run);
        assertNull(connection.get(10, TimeUnit.SECONDS));
        awaitNoIdleStopHold(wrapper);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertNull(wrapper.getPendingStopAt());
        assertFalse("the end of the connection must not stop the later start",
                definition.statusChanges.contains(ServerStatus.stopping));
    }

    public void testAnExplicitStopAsAConnectionEndsDecidesTheStopForIdlenessHeldOffForIt() throws Exception {
        var wrapper = start().getServerWrapper();
        var file = fixture.addFileToProject("ending.kept", "").getVirtualFile();
        // A feature of the file asks for its language server, and the connection registers the document only once a
        // pooled thread runs it
        int editorCloses = ConnectDocumentToLanguageServerSetupParticipant.getEditorCloses(file, fixture.getProject());
        var queued = new CopyOnWriteArrayList<Runnable>();
        wrapper.setConnectionExecutor(queued::add);
        var connection = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true),
                editorCloses, file.getUrl());
        assertEquals(1, queued.size());
        // As the end of a lease does
        wrapper.maybeShutdown();
        assertTrue("the stop for idleness must be held off for the connection", idleStopAskedWhileHeld(wrapper));
        // The last editor of the file closes before the connection registers the document, which it then doesn't
        ConnectDocumentToLanguageServerSetupParticipant.countEditorClose(file, fixture.getProject());

        long ending;
        CompletableFuture<LanguageServer> restarted;
        synchronized (wrapper) {
            queued.forEach(Runnable::run);
            assertNull(connection.get(10, TimeUnit.SECONDS));
            // The end of the connection takes the stop for idleness held off for it, finds nothing keeping the server
            // alive, and waits for the monitor of the language server, which this thread holds, as a stop or a start can
            ending = awaitAThreadWaitingForTheMonitorIn(wrapper, "maybeShutdown");
            // Meanwhile the user stops the language server, and it starts again without a document, as
            // LanguageServerManager.start() starts it
            wrapper.stop();
            restarted = wrapper.getInitializedServer();
            definition.statusChanges.clear();
        }
        PlatformTestUtil.waitWithEventsDispatching("the end of the connection must decide the stop for idleness",
                () -> !runsIn(ManagementFactory.getThreadMXBean().getThreadInfo(ending, Integer.MAX_VALUE),
                        "maybeShutdown"), 10);

        assertNotNull("the end of the connection must not stop the later start, which has no document",
                restarted.exceptionally(error -> null).get(10, TimeUnit.SECONDS));
        assertFalse(definition.statusChanges.contains(ServerStatus.stopping));
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
    }

    /**
     * Waits until a thread waits for the monitor of the language server, which the caller holds, in the given method of
     * it, and returns the id of that thread.
     */
    private static long awaitAThreadWaitingForTheMonitorIn(@NotNull LanguageServerWrapper wrapper,
                                                           @NotNull String method) {
        var waiting = new AtomicLong(-1);
        PlatformTestUtil.waitWithEventsDispatching("a thread must wait for the monitor of the language server in " + method,
                () -> {
                    Arrays.stream(ManagementFactory.getThreadMXBean().dumpAllThreads(false, false))
                            .filter(info -> info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                                    && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(wrapper)
                                    && runsIn(info, method))
                            .findFirst()
                            .ifPresent(info -> waiting.set(info.getThreadId()));
                    return waiting.get() >= 0;
                }, 10);
        return waiting.get();
    }

    /**
     * Returns true if the thread runs the given method of the language server, and false if it doesn't, or has ended.
     */
    private static boolean runsIn(@Nullable ThreadInfo thread, @NotNull String method) {
        return thread != null && Arrays.stream(thread.getStackTrace())
                .anyMatch(frame -> frame.getClassName().equals(LanguageServerWrapper.class.getName())
                        && frame.getMethodName().equals(method));
    }

    public void testAStopThatComesDueDuringAnExplicitStopLeavesItStopping() throws Exception {
        var wrapper = start().getServerWrapper();
        wrapper.stop().get(10, TimeUnit.SECONDS);
        // What an explicit stop() leaves while its shutdown runs: stopping, with the server's context dropped
        wrapper.updateStatus(ServerStatus.stopping);
        definition.keepAlive = true;

        wrapper.stopIfNotKeptAlive();
        assertEquals(ServerStatus.stopping, wrapper.getServerStatus());
        assertFalse(wrapper.isActive());
    }

    public void testAStopThatComesDueWithNothingKeepingTheServerStopsIt() throws Exception {
        var wrapper = start().getServerWrapper();
        var clock = new MutableClock(Instant.parse("2026-11-29T10:15:00Z"), ZoneOffset.UTC);
        wrapper.setClock(clock);
        definition.statusChanges.clear();
        startStopTimer(wrapper);
        assertEquals(ServerStatus.started, wrapper.getServerStatus());

        // Runs the scheduled stop now, as the alarm does once lastDocumentDisconnectedTimeout has passed
        clock.advanceBy(Duration.ofSeconds(PENDING_STOP_SECONDS));
        stopAlarm(wrapper).drainRequestsInTest();
        PlatformTestUtil.waitWithEventsDispatching("the server must stop",
                () -> definition.statusChanges.contains(ServerStatus.stopped), 10);
        assertEquals(List.of(ServerStatus.stopping, ServerStatus.stopped), definition.statusChanges);
    }

    /** The server started without a document, as LanguageServerManager starts one. */
    private LanguageServerItem start() throws Exception {
        var item = LanguageServerManager.getInstance(fixture.getProject()).getLanguageServer(definition.getId())
                .get(10, TimeUnit.SECONDS);
        assertNotNull(item);
        assertEquals(ServerStatus.started, item.getServerWrapper().getServerStatus());
        return item;
    }

    private void startStopTimer(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        scheduledStops.add(wrapper);
        var method = LanguageServerWrapper.class.getDeclaredMethod("startStopTimer");
        method.setAccessible(true);
        method.invoke(wrapper);
    }

    /**
     * Waits until nothing holds off the stops for idleness of the language server: no start connects its open
     * documents again, as a restart does, and no connection of a document is under way.
     */
    private static void awaitNoIdleStopHold(LanguageServerWrapper wrapper) {
        PlatformTestUtil.waitWithEventsDispatching(
                "the connections that hold off the stops for idleness, as the reconnection of a restart, must end", () -> {
                    try {
                        return idleStopHolds(wrapper) == 0;
                    } catch (ReflectiveOperationException e) {
                        throw new IllegalStateException(e);
                    }
                }, 10);
    }

    /**
     * Ends the connection to the language server as its end of stream does, which leaves the language server inactive.
     */
    private static void endTheConnection(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var launcherFuture = LanguageServerWrapper.class.getDeclaredField("launcherFuture");
        launcherFuture.setAccessible(true);
        launcherFuture.set(wrapper, CompletableFuture.completedFuture(null));
        assertFalse(wrapper.isActive());
    }

    private static Alarm stopAlarm(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var field = LanguageServerWrapper.class.getDeclaredField("stopAlarm");
        field.setAccessible(true);
        return (Alarm) field.get(wrapper);
    }

    private static long stopTimerGeneration(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var field = LanguageServerWrapper.class.getDeclaredField("stopTimerGeneration");
        field.setAccessible(true);
        return field.getLong(wrapper);
    }

    private static int idleStopHolds(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var field = LanguageServerWrapper.class.getDeclaredField("idleStopHolds");
        field.setAccessible(true);
        return field.getInt(wrapper);
    }

    // What keeps the language server alive, as LanguageServerWrapper.isKeptAlive() decides
    private static String whatKeepsTheServerAlive(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var field = LanguageServerWrapper.class.getDeclaredField("keepAliveCounter");
        field.setAccessible(true);
        return "opened documents " + wrapper.getOpenedDocuments().stream().map(document -> document.getFile().getName()).toList()
                + ", leases " + ((AtomicInteger) field.get(wrapper)).get()
                + ", keepServerAlive() " + wrapper.getClientFeatures().keepServerAlive();
    }

    private static boolean idleStopAskedWhileHeld(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var field = LanguageServerWrapper.class.getDeclaredField("idleStopAskedWhileHeld");
        field.setAccessible(true);
        return field.getBoolean(wrapper);
    }

    private static final class MutableClock extends Clock {
        private Instant instant;
        private final ZoneId zone;

        MutableClock(@NotNull Instant instant, @NotNull ZoneId zone) {
            this.instant = instant;
            this.zone = zone;
        }

        void advanceBy(@NotNull Duration duration) {
            this.instant = this.instant.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return zone;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return new MutableClock(instant, zone);
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private List<Instant> recordPendingStopChanges(@NotNull LanguageServerWrapper target) {
        List<Instant> events = new CopyOnWriteArrayList<>();
        var manager = LanguageServerLifecycleManager.getInstance(fixture.getProject());
        var listener = new LanguageServerLifecycleListener() {
            @Override
            public void handleStatusChanged(@NotNull LanguageServerWrapper languageServer) {
            }

            @Override
            public void handleLSPMessage(@NotNull Message message,
                                         @NotNull MessageConsumer messageConsumer,
                                         @NotNull LanguageServerWrapper languageServer) {
            }

            @Override
            public void handleError(@NotNull LanguageServerWrapper languageServer, @NotNull Throwable exception) {
            }

            @Override
            public void handlePendingStopChanged(@NotNull LanguageServerWrapper languageServer) {
                if (languageServer == target) {
                    events.add(languageServer.getPendingStopAt());
                }
            }

            @Override
            public void dispose() {
            }
        };
        manager.addLanguageServerLifecycleListener(listener);
        Disposer.register(getTestRootDisposable(), () -> manager.removeLanguageServerLifecycleListener(listener));
        return events;
    }

    private static class KeptServer extends MockLanguageServerDefinition {
        final List<ServerStatus> statusChanges = new CopyOnWriteArrayList<>();
        volatile boolean keepAlive;
        volatile @Nullable RuntimeException keepAliveFailure;
        volatile boolean stopAtOnce;
        volatile int timeoutSeconds = PENDING_STOP_SECONDS;
        volatile boolean failingStart;

        KeptServer() {
            super("keep-alive-during-pending-stop", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            if (!failingStart) {
                return super.createConnectionProvider(project);
            }
            return new MockConnectionProvider(getServer()) {
                @Override
                public synchronized void start() throws CannotStartProcessException {
                    throw new CannotStartProcessException("Simulated start failure");
                }
            };
        }

        @Override
        public int getLastDocumentDisconnectedTimeout() {
            return stopAtOnce ? 0 : timeoutSeconds;
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            return new LSPClientFeatures() {
                @Override
                public boolean keepServerAlive() {
                    var failure = keepAliveFailure;
                    if (failure != null) {
                        throw failure;
                    }
                    return keepAlive;
                }

                @Override
                public void handleServerStatusChanged(@NotNull ServerStatus serverStatus) {
                    statusChanges.add(serverStatus);
                }
            };
        }
    }
}
