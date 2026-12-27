/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.breakpoints.XBreakpointProperties;
import com.intellij.xdebugger.breakpoints.XBreakpointType;
import com.intellij.xdebugger.breakpoints.XLineBreakpoint;
import com.intellij.xdebugger.breakpoints.XLineBreakpointType;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfigurationOptions;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import org.eclipse.lsp4j.debug.Breakpoint;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.SetBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsResponse;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * IntelliJ holds its lock of the breakpoints while it registers a breakpoint in the handler, and takes it to show a
 * breakpoint in the session. The handler must hold none of its own locks as it shows one, or two threads wait for each
 * other, and the IDE freezes (#2917). Here the session, as it shows a breakpoint, waits for what another thread does
 * with the handler, as it waits for the lock which that thread holds in the IDE.
 */
public class DAPBreakpointLocksTest extends HeavyPlatformTestCase {

    // Only ends the wait of a deadlock
    private static final int DEADLOCK_SECONDS = 60;

    // What the session was asked to show, in this order
    private final List<String> shown = new CopyOnWriteArrayList<>();
    // What waited for the handler until the session gave up
    private final List<String> deadlocks = new CopyOnWriteArrayList<>();
    // What failed in another thread, but for the exception which the session throws for a test
    private final List<Throwable> failures = new CopyOnWriteArrayList<>();
    // What another thread does with the handler as the session shows the next breakpoint
    private volatile @Nullable Runnable meanwhile;
    private final List<Future<?>> otherThreads = new CopyOnWriteArrayList<>();
    // Whether the session, as it shows a breakpoint, stops if the progress of its thread is cancelled
    private boolean checkCanceled;
    private Path dir;
    private NativeLineBreakpointType nativeType;
    private BreakpointHandlerBase<XLineBreakpoint<?>> handler;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        dir = Files.createTempDirectory("dap-breakpoint-locks-");
        nativeType = new NativeLineBreakpointType();
        XBreakpointType.EXTENSION_POINT_NAME.getPoint().registerExtension(nativeType, getTestRootDisposable());
        handler = handler();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            for (var other : otherThreads) {
                // After a deadlock, which ended as the session gave up
                other.get(DEADLOCK_SECONDS, TimeUnit.SECONDS);
            }
            handler.dispose();
            NioFiles.deleteRecursively(dir);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testABreakpointIsAddedWhileTheAnswerForAnotherOneIsShown() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("first.lua");
        var second = dapBreakpoint("second.lua");
        handler.registerBreakpoint(first);
        handler.initialize(server.proxy, new Capabilities());

        meanwhile = () -> handler.registerBreakpoint(second);
        server.answer(0, true);

        assertNoDeadlock();
        assertEquals(List.of("first.lua verified"), shown);
        // One request for each source, for the two breakpoints
        assertEquals(List.of("first.lua", "first.lua", "second.lua"), server.requestedFiles());
    }

    public void testATemporaryBreakpointIsAddedAndRemovedWhileAnAnswerIsShown() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("first.lua");
        handler.registerBreakpoint(first);
        handler.initialize(server.proxy, new Capabilities());

        // As Run to Cursor
        var position = BreakpointPositions.of(dapBreakpoint("cursor.lua"));
        assertNotNull(position);
        meanwhile = () -> {
            handler.registerTemporaryBreakpoint(position);
            handler.unregisterTemporaryBreakpoint(position);
        };
        server.answer(0, true);

        assertNoDeadlock();
        assertEquals(List.of("first.lua verified"), shown);
    }

    public void testABreakpointIsShadowedWhileTheEndOfItsSessionIsShown() throws Exception {
        var server = new Server();
        var forwarded = nativeBreakpoint("first.lua");
        var shadowing = dapBreakpoint("first.lua");
        handler.registerBreakpoint(forwarded);
        handler.initialize(server.proxy, new Capabilities());
        server.answer(0, true);
        shown.clear();

        meanwhile = () -> handler.registerBreakpoint(shadowing);
        handler.forgetSession(server.proxy);

        assertNoDeadlock();
        // In the order in which they were decided
        assertEquals(List.of("first.lua invalid", "first.lua inactive"), shown);
    }

    public void testABreakpointIsShadowedWhileAnEventForItIsShown() throws Exception {
        var server = new Server();
        var forwarded = nativeBreakpoint("first.lua");
        var shadowing = dapBreakpoint("first.lua");
        handler.registerBreakpoint(forwarded);
        handler.initialize(server.proxy, new Capabilities());

        meanwhile = () -> handler.registerBreakpoint(shadowing);
        // A 'breakpoint' event of the debug adapter, which comes outside of the turns of the requests
        handler.updateBreakpoint(server.proxy, breakpoint(true), forwarded);

        assertNoDeadlock();
        assertEquals(List.of("first.lua verified", "first.lua inactive"), shown);
    }

    public void testTheRequestsAreSentInTheOrderInWhichTheyReadTheBreakpoints() throws Exception {
        var server = new Server();
        var second = dapBreakpoint("second.lua");
        handler.registerBreakpoint(dapBreakpoint("first.lua"));
        handler.initialize(server.proxy, new Capabilities());

        // The breakpoint is removed while the request which adds it is on its way: the one which clears it comes after
        var removal = new AtomicReference<Thread>();
        server.beforeRequest = arguments -> {
            if (arguments.getSource().getName().equals("second.lua") && removal.get() == null) {
                var thread = new Thread(() -> handler.unregisterBreakpoint(second, false), "Removes the breakpoint");
                removal.set(thread);
                thread.start();
                awaitWaitingOrDone(thread);
            }
        };
        handler.registerBreakpoint(second);
        assertNotNull(removal.get());
        removal.get().join(TimeUnit.SECONDS.toMillis(DEADLOCK_SECONDS));

        assertFalse(removal.get().isAlive());
        assertEquals(List.of(1, 0), server.requests.stream()
                .filter(arguments -> arguments.getSource().getName().equals("second.lua"))
                .map(arguments -> arguments.getBreakpoints().length)
                .toList());
    }

    private static void awaitWaitingOrDone(@NotNull Thread thread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(DEADLOCK_SECONDS);
        while (thread.getState() != Thread.State.WAITING && thread.getState() != Thread.State.BLOCKED
                && thread.getState() != Thread.State.TERMINATED) {
            assertTrue("The other thread must wait for its turn", System.nanoTime() < deadline);
            Thread.onSpinWait();
        }
    }

    public void testALaterAnswerIsShownAfterTheOneWhichIsBeingShown() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("first.lua");
        handler.registerBreakpoint(first);
        handler.initialize(server.proxy, new Capabilities());

        // As a 'breakpoint' event of the debug adapter
        meanwhile = () -> handler.updateBreakpoint(server.proxy, breakpoint(false), first);
        server.answer(0, true);

        assertNoDeadlock();
        assertEquals(List.of("first.lua verified", "first.lua invalid"), shown);
    }

    public void testAnAnswerIsNotShownOnABreakpointWhichWasRegisteredAgain() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("both.lua", 0);
        var second = dapBreakpoint("both.lua", 1);
        handler.registerBreakpoint(first);
        handler.registerBreakpoint(second);
        handler.initialize(server.proxy, new Capabilities());

        // As IntelliJ does when the condition of the second one changes, before its answer is shown
        meanwhile = () -> {
            handler.unregisterBreakpoint(second, false);
            handler.registerBreakpoint(second);
        };
        server.answer(0, true);

        assertNoDeadlock();
        assertEquals("The second one waits for its new answer", List.of("both.lua verified"), shown);
        server.answer(server.requests.size() - 1, false);
        assertEquals(List.of("both.lua verified", "both.lua invalid", "both.lua invalid"), shown);
    }

    public void testABreakpointWhichCannotBeShownLeavesTheOthers() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("first.lua");
        handler.registerBreakpoint(first);
        var sent = handler.initialize(server.proxy, new Capabilities());

        meanwhile = () -> {
            handler.updateBreakpoint(server.proxy, breakpoint(false), first);
            throw new CannotShowException();
        };
        server.answer(0, true);

        assertNoDeadlock();
        assertTrue("The answer doesn't fail with it", sent.isDone() && !sent.isCompletedExceptionally());
        assertEquals(List.of("first.lua invalid"), shown);
        handler.updateBreakpoint(server.proxy, breakpoint(true), first);
        assertEquals(List.of("first.lua invalid", "first.lua verified"), shown);
    }

    public void testABreakpointIsShownByAThreadWhichIsInterrupted() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("first.lua");
        handler.registerBreakpoint(first);
        handler.initialize(server.proxy, new Capabilities());

        // The wait for the other thread stops for an interrupt, as the one for IntelliJ's lock of the breakpoints
        meanwhile = () -> { };
        Thread.currentThread().interrupt();
        try {
            server.answer(0, true);
        } finally {
            assertTrue("The thread stays interrupted", Thread.interrupted());
        }

        assertNoDeadlock();
        assertEquals(List.of("first.lua verified"), shown);
    }

    public void testABreakpointIsShownByAThreadWhoseProgressIsCancelled() throws Exception {
        var server = new Server();
        var first = dapBreakpoint("first.lua");
        handler.registerBreakpoint(first);
        handler.initialize(server.proxy, new Capabilities());

        var indicator = new EmptyProgressIndicator();
        // As IntelliJ waits for its lock of the breakpoints
        meanwhile = () -> { };
        ProgressManager.getInstance().executeProcessUnderProgress(() -> {
            indicator.cancel();
            checkCanceled = true;
            server.answer(0, true);
        }, indicator);

        assertNoDeadlock();
        assertEquals(List.of("first.lua verified"), shown);
    }

    private void assertNoDeadlock() {
        assertNull("The session must have shown a breakpoint", meanwhile);
        assertEquals(List.of(), failures);
        assertEquals("The handler must hold no lock while the session shows a breakpoint", List.of(), deadlocks);
    }

    private XDebugSession session() {
        return (XDebugSession) Proxy.newProxyInstance(XDebugSession.class.getClassLoader(),
                new Class<?>[]{XDebugSession.class}, (proxy, method, args) -> {
                    String state = switch (method.getName()) {
                        case "setBreakpointVerified" -> "verified";
                        case "setBreakpointInvalid" -> "invalid";
                        case "updateBreakpointPresentation" -> "inactive";
                        default -> null;
                    };
                    if (state != null) {
                        if (checkCanceled) {
                            ProgressManager.checkCanceled();
                        }
                        waitForTheOtherThread();
                        shown.add(((XLineBreakpoint<?>) args[0]).getShortFilePath() + " " + state);
                    }
                    return null;
                });
    }

    private void waitForTheOtherThread() throws Exception {
        var other = meanwhile;
        if (other == null) {
            return;
        }
        meanwhile = null;
        var otherThread = ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                other.run();
                return null;
            } catch (CannotShowException e) {
                return e;
            } catch (Throwable e) {
                failures.add(e);
                return null;
            }
        });
        otherThreads.add(otherThread);
        CannotShowException cannotShow;
        try {
            cannotShow = otherThread.get(DEADLOCK_SECONDS, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            deadlocks.add("Another thread waited for the handler, and the session for that thread");
            return;
        }
        if (cannotShow != null) {
            throw cannotShow;
        }
    }

    /**
     * What the session throws as it can't show a breakpoint.
     */
    private static final class CannotShowException extends RuntimeException {
    }

    private @NotNull XLineBreakpoint<?> dapBreakpoint(@NotNull String fileName) throws Exception {
        return dapBreakpoint(fileName, 0);
    }

    private @NotNull XLineBreakpoint<?> dapBreakpoint(@NotNull String fileName, int line) throws Exception {
        var file = file(fileName);
        return WriteAction.compute(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(new DAPBreakpointType(), file.getUrl(), line, new DAPBreakpointProperties()));
    }

    private @NotNull XLineBreakpoint<?> nativeBreakpoint(@NotNull String fileName) throws Exception {
        var file = file(fileName);
        return WriteAction.compute(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(nativeType, file.getUrl(), 0, null));
    }

    private @NotNull VirtualFile file(@NotNull String name) throws Exception {
        var path = dir.resolve(name);
        Files.writeString(path, "local a = 1\nlocal b = 2\n");
        var file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        return file;
    }

    private static @NotNull Breakpoint breakpoint(boolean verified) {
        var breakpoint = new Breakpoint();
        breakpoint.setId(1);
        breakpoint.setLine(1);
        breakpoint.setVerified(verified);
        return breakpoint;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private @NotNull BreakpointHandlerBase<XLineBreakpoint<?>> handler() throws Exception {
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var configuration = type.getConfigurationFactories()[0].createTemplateConfiguration(getProject());
        var environment = ExecutionEnvironmentBuilder.create(getProject(),
                DefaultDebugExecutor.getDebugExecutorInstance(), configuration).build();
        var descriptor = new DebugAdapterDescriptor(new DAPRunConfigurationOptions(), environment, null) {
            @Override
            public @NotNull ProcessHandler startServer() {
                throw new UnsupportedOperationException();
            }

            @Override
            public @NotNull String getId() {
                return "breakpoint-locks";
            }

            @Override
            public @NotNull Map<String, Object> getDapParameters() {
                return Map.of();
            }

            @Override
            public @NotNull FileType getFileType() {
                return PlainTextFileType.INSTANCE;
            }

            @Override
            public boolean isDebuggableFile(@NotNull VirtualFile file, @NotNull Project project) {
                return true;
            }
        };
        return (BreakpointHandlerBase) new DAPBreakpointHandlerBase<>(DAPBreakpointType.class, session(), descriptor,
                getProject()) {
        };
    }

    /**
     * A debug adapter which answers a 'setBreakpoints' request when the test says so.
     */
    private static final class Server {

        private final List<SetBreakpointsArguments> requests = new CopyOnWriteArrayList<>();
        private final List<CompletableFuture<SetBreakpointsResponse>> answers = new CopyOnWriteArrayList<>();
        // What happens while a request is on its way
        private volatile @NotNull Consumer<SetBreakpointsArguments> beforeRequest = arguments -> { };
        private final IDebugProtocolServer proxy = (IDebugProtocolServer) Proxy.newProxyInstance(
                IDebugProtocolServer.class.getClassLoader(), new Class<?>[]{IDebugProtocolServer.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "setBreakpoints" -> {
                        var answer = new CompletableFuture<SetBreakpointsResponse>();
                        beforeRequest.accept((SetBreakpointsArguments) args[0]);
                        requests.add((SetBreakpointsArguments) args[0]);
                        answers.add(answer);
                        yield answer;
                    }
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> throw new AssertionError(method.getName());
                });

        void answer(int request, boolean verified) {
            var response = new SetBreakpointsResponse();
            response.setBreakpoints(Arrays.stream(requests.get(request).getBreakpoints())
                    .map(source -> {
                        var breakpoint = breakpoint(verified);
                        breakpoint.setId(source.getLine());
                        breakpoint.setLine(source.getLine());
                        return breakpoint;
                    })
                    .toArray(Breakpoint[]::new));
            answers.get(request).complete(response);
        }

        @NotNull List<String> requestedFiles() {
            return requests.stream().map(request -> request.getSource().getName()).sorted().toList();
        }
    }

    /**
     * A native line breakpoint type, like the JavaScript one.
     */
    public static final class NativeLineBreakpointType extends XLineBreakpointType<XBreakpointProperties<?>> {

        public NativeLineBreakpointType() {
            super("lsp4ij-test-native-line-locks", "Test native line breakpoint");
        }

        @Override
        public @Nullable XBreakpointProperties<?> createBreakpointProperties(@NotNull VirtualFile file, int line) {
            return null;
        }
    }
}
