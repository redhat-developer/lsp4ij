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

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.frame.XExecutionStack;
import com.intellij.xdebugger.frame.XStackFrame;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.StackTraceResponse;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/**
 * The stack frames of a stop, against a DAP server in the test's process which the session attaches to: the errors of
 * the 'stackTrace' request (#2836), and the frames page by page when the debug adapter supports delayed stack trace
 * loading (#2837). Its program has two threads, 'main', which stops, and 'worker'.
 */
public class DAPStackFramesSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final int MAIN = 1;
    private static final int WORKER = 2;
    private static final String ERROR = "Cannot read the stack: the thread is in native code";

    private FramesServer server;
    private XDebugSession session;

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (server != null) {
                server.close();
            }
        } finally {
            super.tearDown();
        }
    }

    // Errors (#2836)

    public void testTheFramesOfAThreadWhichTheDebugAdapterFailsToGiveShowItsError() throws Exception {
        server = new FramesServer(false, 3, true);
        server.failingThreads.add(WORKER);
        debug();

        var frames = new RecordingContainer(() -> false);
        stack(WORKER).computeStackFrames(0, frames);

        assertEquals("Frames not available: " + ERROR, frames.awaitError());
    }

    public void testAStopWhoseFramesTheDebugAdapterFailsToGiveSuspendsTheSession() throws Exception {
        // As VS Code pauses the session, and shows the error in its Call Stack view
        server = new FramesServer(false, 3, true);
        server.failingThreads.add(MAIN);
        debug();

        var stack = session.getSuspendContext().getActiveExecutionStack();
        assertNotNull("the stopped thread's stack is the active one", stack);
        assertEquals("main", stack.getDisplayName());
        assertNull("no frame is known", stack.getTopFrame());

        // The Frames view asks for the frames again, and shows the error when they fail again
        var failed = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, failed);
        assertEquals("Frames not available: " + ERROR, failed.awaitError());

        // and the frames, when the debug adapter gives them
        server.failingThreads.clear();
        // IntelliJ's Frames view asks for the frames of this stack too, when the session is suspended: a container which
        // asks while its request is still failing shares the error. Only the requests which came until now fail
        int failing = server.requestsOf(MAIN).size();
        RecordingContainer frames;
        do {
            frames = new RecordingContainer(() -> false);
            stack.computeStackFrames(0, frames);
        } while (frames.awaitFailed() && failing-- > 0);
        assertEquals(List.of(100, 101, 102), frames.awaitFrameIds());
        assertEquals(100, ((DAPStackFrame) stack.getTopFrame()).getFrameId());
    }

    // Paging (#2837)

    public void testAStopAsksForTheFirstPageOfFramesOnlyAndTheOthersWhenTheyAreShown() throws Exception {
        server = new FramesServer(true, 45, true);
        debug();

        // The session is suspended once the first page is known
        assertEquals(new Request(MAIN, 0, DAPExecutionStack.PAGE_SIZE), server.requests.get(0));
        var stack = session.getSuspendContext().getActiveExecutionStack();
        assertEquals(100, ((DAPStackFrame) stack.getTopFrame()).getFrameId());

        // The Frames view of the session pages the frames meanwhile: each page is asked for once all the same
        var frames = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, frames);
        assertEquals(IntStream.range(100, 145).boxed().toList(), frames.awaitFrameIds());
        assertEquals(List.of(new Request(MAIN, 0, 20), new Request(MAIN, 20, 20), new Request(MAIN, 40, 20)),
                server.requestsOf(MAIN));

        // The frames are kept: they are shown again without a request
        var again = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, again);
        assertEquals(IntStream.range(100, 145).boxed().toList(), again.awaitFrameIds());
        assertEquals(List.of(45), again.pageSizes());
        assertEquals(3, server.requestsOf(MAIN).size());
    }

    public void testTheFramesViewGetsTheFramesPageByPage() throws Exception {
        server = new FramesServer(true, 45, true);
        debug();

        var frames = new RecordingContainer(() -> false);
        stack(WORKER).computeStackFrames(0, frames);

        assertEquals(IntStream.range(100, 145).boxed().toList(), frames.awaitFrameIds());
        assertEquals("the pages, the last one last", List.of(20, 20, 5), frames.pageSizes());
        assertEquals(List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
    }

    public void testWithoutTotalFramesThePagesEndWithAShorterPage() throws Exception {
        server = new FramesServer(true, 40, false);
        debug();

        var frames = new RecordingContainer(() -> false);
        stack(WORKER).computeStackFrames(0, frames);

        assertEquals(IntStream.range(100, 140).boxed().toList(), frames.awaitFrameIds());
        // 40 frames are two full pages, and an empty one ends them
        assertEquals(List.of(20, 20, 0), frames.pageSizes());
        assertEquals(List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
    }

    public void testTheFramesViewWhichNoLongerShowsTheThreadStopsThePagesAndGoesOnLater() throws Exception {
        server = new FramesServer(true, 45, true);
        debug();
        var stack = stack(WORKER);

        // As when another thread is selected, once the view has the first page
        var obsolete = new AtomicBoolean();
        var frames = new RecordingContainer(obsolete::get);
        frames.onAdd = () -> obsolete.set(true);
        stack.computeStackFrames(0, frames);
        PlatformTestUtil.waitWithEventsDispatching("the view gets the first page", () -> obsolete.get(), BOUND_SECONDS);
        assertEquals(List.of(20), frames.pageSizes());
        assertEquals("no next page is asked for", List.of(new Request(WORKER, 0, 20)), server.requestsOf(WORKER));

        // The view shows the thread again, from the frames that it has
        var more = new RecordingContainer(() -> false);
        stack.computeStackFrames(20, more);
        assertEquals(IntStream.range(120, 145).boxed().toList(), more.awaitFrameIds());
        assertEquals(List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
    }

    public void testAnInvalidatedStackIsLoadedAgainFromItsFirstPage() throws Exception {
        server = new FramesServer(true, 45, true);
        debug();
        var stack = (DAPExecutionStack) stack(WORKER);
        var frames = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, frames);
        frames.awaitFrameIds();
        server.requests.clear();

        PlatformTestUtil.waitForFuture(stack.reloadStackFrames(), BOUND_SECONDS * 1000L);

        assertEquals(List.of(new Request(WORKER, 0, 20)), server.requestsOf(WORKER));
        var again = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, again);
        assertEquals(IntStream.range(100, 145).boxed().toList(), again.awaitFrameIds());
        assertEquals(List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
    }

    public void testWithoutDelayedStackTraceLoadingEveryRequestAsksForAllTheFrames() throws Exception {
        server = new FramesServer(false, 45, true);
        debug();

        var frames = new RecordingContainer(() -> false);
        stack(WORKER).computeStackFrames(0, frames);

        assertEquals(IntStream.range(100, 145).boxed().toList(), frames.awaitFrameIds());
        assertEquals(List.of(45), frames.pageSizes());
        assertEquals(List.of(new Request(MAIN, null, null)), server.requestsOf(MAIN));
        assertEquals(List.of(new Request(WORKER, null, null)), server.requestsOf(WORKER));
    }

    /**
     * Starts debugging, attached to the server, and waits for the session to be suspended where the main thread stopped.
     */
    private void debug() throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("frames", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setDapParameters("{}");
        // the debug process connects to the DAP server in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the main thread stops", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && session.isSuspended() && session.getSuspendContext() != null;
        }, BOUND_SECONDS);
    }

    public void testTheFramesViewWhichAsksAgainWhileAPageLoadsGetsEachFrameOnce() throws Exception {
        server = new FramesServer(true, 45, true);
        var secondPage = new CompletableFuture<Void>();
        server.heldPages.put(20, secondPage);
        debug();
        var stack = stack(WORKER);

        var frames = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, frames);
        PlatformTestUtil.waitWithEventsDispatching("the second page is asked for",
                () -> server.requestsOf(WORKER).size() == 2 && frames.pageSizes().size() == 1, BOUND_SECONDS);
        // As the Frames view does when it showed another thread and shows this one again while the second page loads:
        // it asks again, with the same container, from the frames that it has
        stack.computeStackFrames(20, frames);
        secondPage.complete(null);

        assertEquals(IntStream.range(100, 145).boxed().toList(), frames.awaitFrameIds());
        assertEquals("each page once", List.of(20, 20, 5), frames.pageSizes());
        assertEquals(List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
    }

    public void testAContainerBehindAnotherGetsTheFramesWhichAreLoadedWithoutAskingForThemAgain() throws Exception {
        server = new FramesServer(true, 45, true);
        debug();
        var stack = stack(WORKER);

        // A container which takes its time with the first page, while another one gets the next pages
        var slowAdd = new CompletableFuture<Void>();
        var slow = new RecordingContainer(() -> false);
        slow.onAdd = () -> {
            if (slow.pageSizes().size() == 1) {
                // On the thread which completes the page, not the EDT: nothing is loaded when the container asks
                PlatformTestUtil.waitForFuture(slowAdd, BOUND_SECONDS * 1000L);
            }
        };
        stack.computeStackFrames(0, slow);
        var fast = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, fast);
        assertEquals(IntStream.range(100, 145).boxed().toList(), fast.awaitFrameIds());
        slowAdd.complete(null);

        assertEquals(IntStream.range(100, 145).boxed().toList(), slow.awaitFrameIds());
        assertEquals("the first page, then the frames which the other container got", List.of(20, 25),
                slow.pageSizes());
        assertEquals(List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
        var last = slow.pages.get(1).get(24);
        assertTrue("the frames of the stack", ((DAPExecutionStack) stack).hasStackFrame(last));
    }

    public void testAContainerWhoseFramesAreLoadedAgainWhileAPageLoadsGetsTheNewFrames() throws Exception {
        server = new FramesServer(true, 45, true);
        var secondPage = new CompletableFuture<Void>();
        server.heldPages.put(20, secondPage);
        debug();
        var stack = (DAPExecutionStack) stack(WORKER);

        var frames = new RecordingContainer(() -> false);
        stack.computeStackFrames(0, frames);
        PlatformTestUtil.waitWithEventsDispatching("the second page is asked for",
                () -> server.requestsOf(WORKER).size() == 2 && frames.pageSizes().size() == 1, BOUND_SECONDS);
        // As after an 'invalidated' event of the stacks, while the second page loads
        PlatformTestUtil.waitForFuture(stack.reloadStackFrames(), BOUND_SECONDS * 1000L);
        secondPage.complete(null);

        assertEquals(IntStream.range(100, 145).boxed().toList(), frames.awaitFrameIds());
        assertEquals(List.of(20, 20, 5), frames.pageSizes());
        assertTrue("the frames after the first page are those which the stack has now",
                frames.pages.subList(1, 3).stream().flatMap(List::stream).allMatch(stack::hasStackFrame));
        assertEquals("the second page which was asked for before the frames were loaded again, then the new pages",
                List.of(new Request(WORKER, 0, 20), new Request(WORKER, 20, 20), new Request(WORKER, 0, 20),
                        new Request(WORKER, 20, 20), new Request(WORKER, 40, 20)),
                server.requestsOf(WORKER));
    }

    private @NotNull XExecutionStack stack(int threadId) {
        return Arrays.stream(session.getSuspendContext().getExecutionStacks())
                .filter(stack -> ((DAPExecutionStack) stack).getThreadId() == threadId)
                .findFirst().orElseThrow();
    }

    /**
     * Records what an execution stack gives the Frames view.
     */
    private static class RecordingContainer implements XExecutionStack.XStackFrameContainer {

        private final List<List<? extends XStackFrame>> pages = new CopyOnWriteArrayList<>();
        private final CompletableFuture<List<Integer>> frameIds = new CompletableFuture<>();
        private final CompletableFuture<String> error = new CompletableFuture<>();
        private final BooleanSupplier obsolete;
        private volatile @Nullable Runnable onAdd;

        RecordingContainer(@NotNull BooleanSupplier obsolete) {
            this.obsolete = obsolete;
        }

        @Override
        public void addStackFrames(@NotNull List<? extends XStackFrame> stackFrames, boolean last) {
            pages.add(List.copyOf(stackFrames));
            var added = onAdd;
            if (added != null) {
                added.run();
            }
            if (last) {
                frameIds.complete(pages.stream()
                        .flatMap(List::stream)
                        .map(frame -> ((DAPStackFrame) frame).getFrameId())
                        .toList());
            }
        }

        @Override
        public void errorOccurred(@NotNull String errorMessage) {
            error.complete(errorMessage);
            // So that a test which waits for the frames says which error it got, rather than that the wait took too long
            frameIds.completeExceptionally(new AssertionError(errorMessage));
        }

        @Override
        public boolean isObsolete() {
            return obsolete.getAsBoolean();
        }

        @NotNull List<Integer> awaitFrameIds() {
            return PlatformTestUtil.waitForFuture(frameIds, BOUND_SECONDS * 1000L);
        }

        /**
         * Waits for all the frames, or for an error, and returns true if it is an error.
         */
        boolean awaitFailed() {
            return PlatformTestUtil.waitForFuture(frameIds.handle((ids, failure) -> failure != null),
                    BOUND_SECONDS * 1000L);
        }

        @NotNull String awaitError() {
            return PlatformTestUtil.waitForFuture(error, BOUND_SECONDS * 1000L);
        }

        /**
         * Returns the number of frames of each call of {@link #addStackFrames}, in order.
         */
        @NotNull List<Integer> pageSizes() {
            return pages.stream().map(List::size).toList();
        }
    }

    /**
     * A 'stackTrace' request: its thread, and its 'startFrame' and 'levels', null when it asks for all the frames.
     */
    private record Request(int threadId, @Nullable Integer startFrame, @Nullable Integer levels) {
    }

    /**
     * A DAP server of a program with the threads 'main' and 'worker', each with the given number of frames, whose ids
     * are 100 and on. 'main' stops at a breakpoint once the configuration is done. With delayed stack trace loading, it
     * answers a page of the frames, with 'totalFrames' or without; the 'stackTrace' requests of the threads in
     * {@link #failingThreads} fail.
     */
    private static class FramesServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final boolean delayedStackTraceLoading;
        private final int frameCount;
        private final boolean totalFrames;
        final List<Integer> failingThreads = new CopyOnWriteArrayList<>();
        final List<Request> requests = new CopyOnWriteArrayList<>();
        // The answers to the 'stackTrace' requests of 'worker' from the given frames wait for the given futures
        final Map<Integer, CompletableFuture<Void>> heldPages = new ConcurrentHashMap<>();
        private volatile IDebugProtocolClient client;

        FramesServer(boolean delayedStackTraceLoading, int frameCount, boolean totalFrames) throws IOException {
            this.delayedStackTraceLoading = delayedStackTraceLoading;
            this.frameCount = frameCount;
            this.totalFrames = totalFrames;
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            var accept = new java.lang.Thread(() -> {
                try {
                    var socket = serverSocket.accept();
                    var launcher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream());
                    client = launcher.getRemoteProxy();
                    launcher.startListening();
                } catch (IOException e) {
                    // closed by the test
                }
            }, "Frames DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        List<Request> requestsOf(int threadId) {
            return requests.stream().filter(request -> request.threadId() == threadId).toList();
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsDelayedStackTraceLoading(delayedStackTraceLoading);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> {
                var stopped = new StoppedEventArguments();
                stopped.setReason(StoppedEventArgumentsReason.BREAKPOINT);
                stopped.setThreadId(MAIN);
                stopped.setAllThreadsStopped(true);
                client.stopped(stopped);
            });
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var response = new ThreadsResponse();
            response.setThreads(new Thread[]{thread(MAIN, "main"), thread(WORKER, "worker")});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<StackTraceResponse> stackTrace(StackTraceArguments args) {
            requests.add(new Request(args.getThreadId(), args.getStartFrame(), args.getLevels()));
            if (failingThreads.contains(args.getThreadId())) {
                return CompletableFuture.failedFuture(new ResponseErrorException(
                        new ResponseError(ResponseErrorCode.InternalError, ERROR, null)));
            }
            int start = args.getStartFrame() != null ? args.getStartFrame() : 0;
            int levels = args.getLevels() != null && args.getLevels() > 0 ? args.getLevels() : frameCount;
            var frames = new ArrayList<StackFrame>();
            for (int index = start; index < Math.min(frameCount, start + levels); index++) {
                var frame = new StackFrame();
                frame.setId(100 + index);
                frame.setName("frame" + index);
                frame.setLine(index + 1);
                frames.add(frame);
            }
            var response = new StackTraceResponse();
            response.setStackFrames(frames.toArray(StackFrame[]::new));
            if (totalFrames) {
                response.setTotalFrames(frameCount);
            }
            var held = args.getThreadId() == WORKER ? heldPages.get(start) : null;
            return held != null ? held.thenApply(ignored -> response) : CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<ScopesResponse> scopes(ScopesArguments args) {
            var response = new ScopesResponse();
            response.setScopes(new Scope[0]);
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }

        private static Thread thread(int id, String name) {
            var thread = new Thread();
            thread.setId(id);
            thread.setName(name);
            return thread;
        }
    }
}
