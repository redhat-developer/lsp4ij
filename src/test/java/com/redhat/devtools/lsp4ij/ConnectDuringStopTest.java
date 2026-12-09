/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;

import java.lang.management.ManagementFactory;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A document that connects or closes while the language server stops does not deadlock with the stop. stop() holds
 * the wrapper's monitor while it waits for documentsLock, so connecting or closing a document must not wait for that
 * monitor while it holds documentsLock, as connecting did when it asked for the document's didOpen under the lock, and
 * closing when it asked for the initialized server. Nor does a stop between the connection of a document and its
 * didOpen make the didOpen start the server again.
 */
public class ConnectDuringStopTest extends LSPCodeInsightFixtureTestCase {

    public ConnectDuringStopTest() {
        super("*.foo");
    }

    public void testADocumentConnectingWhileTheServerStopsDoesNotHoldDocumentsLockForTheMonitor() throws Exception {
        var main = myFixture.configureByText("main.foo", "");
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(main, null, null).get(30, TimeUnit.SECONDS).get(0).getServerWrapper();
        var other = myFixture.addFileToProject("other.foo", "other").getVirtualFile();
        var documentsLock = documentsLock(wrapper);

        var connection = new AtomicReference<CompletableFuture<?>>();
        var outcome = new CompletableFuture<String>();
        var stopping = new Thread(() -> {
            try {
                // as stop() does: it holds the wrapper's monitor, and then takes documentsLock
                synchronized (wrapper) {
                    connection.set(wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true)));
                    // the connection goes on in a pooled thread, until it needs the monitor for the didOpen
                    var connecting = awaitBlockedForDidOpen(wrapper);
                    if (holds(connecting, documentsLock)) {
                        // taking documentsLock here would wait forever
                        outcome.complete("A document waits for the wrapper's monitor while it holds documentsLock:\n" + connecting);
                        return;
                    }
                    synchronized (documentsLock) {
                        outcome.complete(null);
                    }
                }
            } catch (Throwable e) {
                outcome.completeExceptionally(e);
            }
        }, "stopping while a document connects");
        stopping.setDaemon(true);
        stopping.start();

        var failure = outcome.get(30, TimeUnit.SECONDS);
        assertNull(failure, failure);
        // and once the monitor is free, the document connects
        assertNotNull(connection.get().get(30, TimeUnit.SECONDS));
    }

    public void testADocumentClosingWhileTheServerStopsDoesNotWaitForTheMonitor() throws Exception {
        var main = myFixture.configureByText("main.foo", "main");
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(main, null, null).get(30, TimeUnit.SECONDS).get(0).getServerWrapper();

        // As stop() does: it holds the wrapper's monitor, and then takes documentsLock, which the close of a document
        // holds, as the close of its editor or the switch of a notebook
        synchronized (wrapper) {
            var closed = CompletableFuture.runAsync(() -> wrapper.disconnect(main.getVirtualFile(), false),
                    AppExecutorUtil.getAppExecutorService());
            try {
                closed.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                fail("The close of a document waits for the wrapper's monitor while it holds documentsLock");
            }
        }
        // and the server still gets the didClose
        var path = wrapper.toUri(main.getVirtualFile()).getPath();
        PlatformTestUtil.waitWithEventsDispatching("the server must get the didClose",
                () -> openCloseNotificationsOf(path).contains("didClose"), 30);
    }

    public void testAStopBetweenTheRegistrationOfADocumentAndItsDidOpenDoesNotStartTheServerAgain() throws Exception {
        // Without an editor, whose highlighting would ask for the server, and start it again, once it is stopped
        var main = myFixture.addFileToProject("main.foo", "");
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(main, null, null).get(30, TimeUnit.SECONDS).get(0).getServerWrapper();
        var other = myFixture.addFileToProject("other.foo", "other").getVirtualFile();

        // As by the Pause action of the LSP console once the document is registered: the stop disconnects it before
        // its didOpen, which must not start the server again
        wrapper.setBeforeDidOpen(wrapper::stop);
        try {
            var connection = wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
            PlatformTestUtil.waitWithEventsDispatching("the connection must end", connection::isDone, 30);
            assertTrue("the connection must be cancelled", connection.isCompletedExceptionally());
        } finally {
            wrapper.setBeforeDidOpen(null);
        }

        flush();
        assertFalse("the didOpen of the disconnected document must not start the server again", wrapper.isActive());
        assertEquals(List.of(), openCloseNotificationsOf(wrapper.toUri(other).getPath()));
    }

    public void testAStopBeforeTheDidOpenOfAConnectedDocumentDoesNotStartTheServerAgain() throws Exception {
        // Without an editor, whose highlighting would ask for the server, and start it again, once it is stopped
        var main = myFixture.addFileToProject("main.foo", "");
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(main, null, null).get(30, TimeUnit.SECONDS).get(0).getServerWrapper();
        var other = myFixture.addFileToProject("other.foo", "other").getVirtualFile();
        // Connected without its didOpen, as by a write action
        assertNotNull(wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, false))
                .get(30, TimeUnit.SECONDS));

        // A later connection finds the document connected and asks for its didOpen, which a stop since then, as by the
        // Pause action, must not make start the server again
        wrapper.setBeforeDidOpen(wrapper::stop);
        try {
            var connection = wrapper.connect(other, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
            PlatformTestUtil.waitWithEventsDispatching("the connection must end", connection::isDone, 30);
            assertTrue("the connection must be cancelled", connection.isCompletedExceptionally());
        } finally {
            wrapper.setBeforeDidOpen(null);
        }

        flush();
        assertFalse("the didOpen of the disconnected document must not start the server again", wrapper.isActive());
        assertEquals(List.of(), openCloseNotificationsOf(wrapper.toUri(other).getPath()));
    }

    /**
     * Runs what the stop and the cancelled connection left to run, on the EDT and in non-blocking read actions, so that
     * a start of the server which they would make has been made.
     */
    private static void flush() {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    // The didOpen and didClose of the file of the given path, which is unique to a test
    private static List<String> openCloseNotificationsOf(String path) {
        return MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().stream()
                .filter(notification -> path.equals(notification.uri().getPath()))
                .map(notification -> notification.open() ? "didOpen" : "didClose")
                .toList();
    }

    /**
     * Waits for the pooled thread that connects the document to block on the wrapper's monitor, in the didOpen it
     * asks for.
     */
    private static ThreadInfo awaitBlockedForDidOpen(Object wrapper) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Optional<ThreadInfo> blocked = Arrays.stream(ManagementFactory.getThreadMXBean().dumpAllThreads(true, false))
                    .filter(info -> info.getThreadState() == Thread.State.BLOCKED
                            && info.getLockInfo() != null
                            && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(wrapper)
                            && Arrays.stream(info.getStackTrace()).anyMatch(frame ->
                            frame.getClassName().equals(DocumentContentSynchronizer.class.getName())
                                    && frame.getMethodName().equals("getDidOpenFutureSync")))
                    .findFirst();
            if (blocked.isPresent()) {
                return blocked.get();
            }
            Thread.sleep(10);
        }
        throw new AssertionError("The document never asked for its didOpen");
    }

    private static boolean holds(ThreadInfo thread, Object lock) {
        return Arrays.stream(thread.getLockedMonitors())
                .mapToInt(MonitorInfo::getIdentityHashCode)
                .anyMatch(hash -> hash == System.identityHashCode(lock));
    }

    private static Object documentsLock(LanguageServerWrapper wrapper) throws ReflectiveOperationException {
        var field = LanguageServerWrapper.class.getDeclaredField("documentsLock");
        field.setAccessible(true);
        return field.get(wrapper);
    }
}
