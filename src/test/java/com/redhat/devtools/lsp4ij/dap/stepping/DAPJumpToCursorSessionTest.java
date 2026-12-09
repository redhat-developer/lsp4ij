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
package com.redhat.devtools.lsp4ij.dap.stepping;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.xdebugger.XDebugProcess;
import com.intellij.xdebugger.XDebugProcessStarter;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerManagerListener;
import com.intellij.xdebugger.frame.XStackFrame;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.DAPSuspendContext;
import com.redhat.devtools.lsp4ij.dap.client.DAPThreadRunState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPCommandLineState;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.GotoArguments;
import org.eclipse.lsp4j.debug.GotoTarget;
import org.eclipse.lsp4j.debug.GotoTargetsArguments;
import org.eclipse.lsp4j.debug.GotoTargetsResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.NextArguments;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.Source;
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * Jump to Cursor in a debug session, against a DAP server in the test's process which the session attaches to, as
 * debugpy and CodeLLDB support it (#2111). The action asks the DAP server for the targets of the line of the caret
 * ('gotoTargets'), and makes the stopped thread go on at the target ('goto'): the session runs once the DAP server has
 * answered, and the 'stopped' event with the reason 'goto' which follows suspends it at the target. A line without a
 * target is reported, and a refused jump leaves the session suspended where it was.
 */
public class DAPJumpToCursorSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final String SERVER_ID = "dap-jump-to-cursor-test";
    private static final int MAIN = 3;
    private static final String CODE = "a();\nb();\n  c();\nd();\n";
    private static final String CANNOT_JUMP = "Cannot jump to a line of another function";

    private JumpingServer server;
    private XDebugSession session;
    private UserDefinedDebugAdapterServerDefinition definition;
    private Path dir;
    private VirtualFile file;
    private Editor editor;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // A DAP server for JavaScript files, which the session of the test is of
        definition = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Jump to Cursor test", "unused",
                List.of(), List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.js"), null)));
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(definition);
        dir = Files.createTempDirectory("dap-jump-to-cursor-");
        // The file of the test is in a temporary directory, outside the project, which is reached by its path and by
        // its canonical path, which on macOS is under /private/var
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toString(), dir.toRealPath().toString());
        var path = dir.resolve("app.js");
        Files.writeString(path, CODE);
        file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
        var document = ReadAction.compute(() -> FileDocumentManager.getInstance().getDocument(file));
        assertNotNull(document);
        editor = EditorFactory.getInstance().createEditor(document, getProject());
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (editor != null) {
                EditorFactory.getInstance().releaseEditor(editor);
            }
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (server != null) {
                server.close();
            }
            DebugAdapterManager.getInstance().removeDebugAdapterServer(definition);
        } finally {
            super.tearDown();
        }
    }

    public void testJumpToCursorMakesTheThreadGoOnAtTheLineOfTheCaret() throws Exception {
        debug(true);
        var jumpToCursor = action();
        assertTrue("Jump to Cursor is shown and enabled while the program is stopped",
                update(jumpToCursor).getPresentation().isEnabledAndVisible());
        var client = ((DAPSuspendContext) session.getSuspendContext()).getClient();

        // In "c()" of the third line
        editor.getCaretModel().moveToOffset(CODE.indexOf("c()"));
        jumpToCursor.actionPerformed(update(jumpToCursor));

        var targetsArgs = (GotoTargetsArguments) request();
        assertEquals("The file of the editor", file.toNioPath().toString(), targetsArgs.getSource().getPath());
        assertEquals("app.js", targetsArgs.getSource().getName());
        assertEquals("The line of the caret, 1-based", 3, targetsArgs.getLine());
        assertEquals("The column of the caret, 1-based", Integer.valueOf(3), targetsArgs.getColumn());
        var gotoArgs = (GotoArguments) request();
        assertEquals("The thread of the stop", MAIN, gotoArgs.getThreadId());
        assertEquals("The target of the line", 7, gotoArgs.getTargetId());
        waitUntilResumed("once the DAP server answered Jump to Cursor");
        PlatformTestUtil.waitWithEventsDispatching("the thread shows running once the DAP server accepted Jump to Cursor",
                () -> client.getThreadRunStates().getState(MAIN) == DAPThreadRunState.RUNNING, BOUND_SECONDS);
        assertFalse("Jump to Cursor is disabled while the program runs",
                update(jumpToCursor).getPresentation().isEnabled());

        server.stop(StoppedEventArgumentsReason.GOTO);
        waitUntilStoppedAt(2, 3, "at the target");
    }

    public void testARefusedJumpLeavesTheSessionSuspendedWhereItWas() throws Exception {
        debug(true);
        server.refusesGoto = true;
        var resumed = new AtomicInteger();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionResumed() {
                resumed.incrementAndGet();
            }
        }, getTestRootDisposable());
        var context = (DAPSuspendContext) session.getSuspendContext();
        var client = context.getClient();

        editor.getCaretModel().moveToOffset(CODE.indexOf("c()"));
        var jumpToCursor = action();
        jumpToCursor.actionPerformed(update(jumpToCursor));
        assertInstanceOf(request(), GotoTargetsArguments.class);
        assertInstanceOf(request(), GotoArguments.class);
        // The execution epoch of the stop ended before 'goto' was sent, and is the current one again once the refusal
        // is handled: the values of the stop can still be set
        PlatformTestUtil.waitWithEventsDispatching("the execution epoch of the stop is the current one again, once the DAP server refused Jump to Cursor",
                () -> client.getExecutionEpoch() == context.getExecutionEpoch(), BOUND_SECONDS);
        assertTrue("The session stays suspended", session.isSuspended());
        assertSame("The session stays at the stop where it was", context, session.getSuspendContext());
        assertEquals("The times the session resumed", 0, resumed.get());
        assertEquals("The Threads tab still shows the thread stopped", DAPThreadRunState.STOPPED,
                client.getThreadRunStates().getState(MAIN));
    }

    public void testALineWithoutATargetIsReportedAndJumpsNowhere() throws Exception {
        debug(true);
        server.targets = List.of();
        var notifications = new CopyOnWriteArrayList<Notification>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });

        var jumpToCursor = action();
        jumpToCursor.actionPerformed(update(jumpToCursor));
        assertInstanceOf(request(), GotoTargetsArguments.class);
        String noTarget = DAPBundle.message("dap.stepping.jumpToCursor.noTarget");
        PlatformTestUtil.waitWithEventsDispatching("the session says that the line has no target",
                () -> notifications.stream().anyMatch(notification -> notification.getContent().contains(noTarget)),
                BOUND_SECONDS);

        // No 'goto' was sent: the next request which the DAP server gets is the step which follows
        assertTrue("The session stays suspended", session.isSuspended());
        session.stepOver(false);
        assertInstanceOf(request(), NextArguments.class);
    }

    public void testTheThreadGoesOnAtTheChosenTargetOfALineWithSeveral() throws Exception {
        debug(true);
        server.targets = List.of(target(7, "b()"), target(8, "c()"));
        var context = (DAPSuspendContext) session.getSuspendContext();
        var source = new Source();
        source.setPath(file.toNioPath().toString());
        var offered = new CopyOnWriteArrayList<String>();

        var jumped = DAPJumpToCursorAction.jumpTo(session, context, source, 2, 1, targets -> {
            Arrays.stream(targets).map(GotoTarget::getLabel).forEach(offered::add);
            return CompletableFuture.completedFuture(targets[1]);
        });
        PlatformTestUtil.waitWithEventsDispatching("the DAP server answers the jump", jumped::isDone, BOUND_SECONDS);

        assertInstanceOf(request(), GotoTargetsArguments.class);
        assertEquals("The labels of the targets which the user chooses from", List.of("b()", "c()"), offered);
        assertEquals("The chosen target", 8, ((GotoArguments) request()).getTargetId());
    }

    public void testJumpToCursorIsDisabledInAnEditorOfAFileWhichTheDAPServerDoesNotDebug() throws Exception {
        debug(true);
        var jumpToCursor = action();
        var other = EditorFactory.getInstance().createEditor(EditorFactory.getInstance().createDocument("notes"), getProject());
        try {
            var event = TestActionEvent.createTestEvent(jumpToCursor, SimpleDataContext.builder()
                    .add(XDebugSession.DATA_KEY, session)
                    .add(CommonDataKeys.EDITOR, other)
                    .build());
            jumpToCursor.update(event);
            assertTrue("Jump to Cursor is shown", event.getPresentation().isVisible());
            assertFalse("Jump to Cursor is disabled", event.getPresentation().isEnabled());
        } finally {
            EditorFactory.getInstance().releaseEditor(other);
        }
    }

    public void testJumpToCursorIsHiddenWhenTheDAPServerDoesNotSupportIt() throws Exception {
        debug(false);
        var jumpToCursor = action();
        assertFalse("Jump to Cursor is hidden", update(jumpToCursor).getPresentation().isVisible());

        // Performed anyway, it sends nothing: the next request which the DAP server gets is the step which follows
        jumpToCursor.actionPerformed(update(jumpToCursor));
        assertTrue("The session stays suspended", session.isSuspended());
        session.stepOver(false);
        assertInstanceOf(request(), NextArguments.class);
    }

    /**
     * A session which IntelliJ initializes without its tab, as one that shows its tool window only once it is
     * suspended, isn't told sessionInitialized() until then: its debug process connects to the DAP server once its
     * process handler starts, which IntelliJ does once the session has its debug process.
     */
    public void testASessionWithoutItsTabConnectsOnceItsProcessHandlerStarts() throws Exception {
        var configuration = attachConfiguration(true);
        var env = ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(),
                configuration).build();
        var state = (DAPCommandLineState) configuration.getState(env.getExecutor(), env);
        assertNotNull(state);

        // As a plugin which starts a DAP debug process in a session that shows its tool window once it is suspended
        XDebuggerManager.getInstance(getProject()).startSessionAndShowTab("jumping", null, true,
                new XDebugProcessStarter() {
                    @Override
                    public @NotNull XDebugProcess start(@NotNull XDebugSession newSession) throws ExecutionException {
                        return new DAPDebugProcess(state, newSession,
                                state.execute(env.getExecutor(), env.getRunner()), true);
                    }
                });

        waitForTheFirstStop();
    }

    /**
     * Starts debugging, attached to a new {@link JumpingServer}, and waits for the program to stop at its first line.
     */
    private void debug(boolean supportsGotoTargets) throws Exception {
        var configuration = attachConfiguration(supportsGotoTargets);
        // the debug process connects to the DAP server in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        waitForTheFirstStop();
    }

    /**
     * Returns a run configuration which attaches to a new {@link JumpingServer}.
     */
    private @NotNull DAPRunConfiguration attachConfiguration(boolean supportsGotoTargets) throws Exception {
        // IntelliJ tells this as soon as it has created the debug process, before it initializes the session with it
        var created = new AtomicReference<XDebugProcess>();
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(XDebuggerManager.TOPIC,
                new XDebuggerManagerListener() {
                    @Override
                    public void processStarted(@NotNull XDebugProcess debugProcess) {
                        created.set(debugProcess);
                    }
                });
        server = new JumpingServer(supportsGotoTargets, file.toNioPath().toString(),
                () -> hasItsDebugProcess(created.get()));
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("jumping", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(SERVER_ID);
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        return configuration;
    }

    /**
     * Waits for the program to stop at its first line. The DAP server, which stops the program as soon as it is
     * configured, is connected once, and only once IntelliJ has initialized the session with its debug process: before,
     * the session failed to show that stop.
     */
    private void waitForTheFirstStop() {
        PlatformTestUtil.waitWithEventsDispatching("the program stops", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && session.isSuspended() && currentFrameId() == 1;
        }, BOUND_SECONDS);
        assertEquals("The DAP server is asked to initialize once the session has its debug process", Boolean.TRUE,
                server.sessionHadItsProcess);
        assertEquals("The times the DAP server is asked to initialize", 1, server.initializations.get());
    }

    /**
     * Returns whether IntelliJ has initialized the session of the given debug process with it.
     */
    private static boolean hasItsDebugProcess(@Nullable XDebugProcess debugProcess) {
        if (debugProcess == null) {
            return false;
        }
        try {
            return debugProcess.getSession().getDebugProcess() == debugProcess;
        } catch (RuntimeException e) {
            // The session of IntelliJ has no debug process until it is initialized: getDebugProcess() throws
            return false;
        }
    }

    private int currentFrameId() {
        return session.getCurrentStackFrame() instanceof DAPStackFrame frame ? frame.getFrameId() : -1;
    }

    /**
     * Waits until the session is no longer suspended, and has cleared the frames of its stop, as after a step.
     */
    private void waitUntilResumed(@NotNull String after) {
        PlatformTestUtil.waitWithEventsDispatching("the session resumes " + after + ", and clears the frames of its stop",
                () -> !session.isSuspended() && session.getCurrentStackFrame() == null, BOUND_SECONDS);
    }

    /**
     * Waits until the session is suspended in the frame of the given stop of the program, counted from 1, at the given
     * line, 1-based.
     */
    private void waitUntilStoppedAt(int stop, int line, @NotNull String where) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the session is suspended " + where + ", in the frame " + stop
                        + " at the line " + line + "; " + describeSuspension(),
                () -> session.isSuspended() && stopFrame() instanceof DAPStackFrame frame
                        && frame.getFrameId() == stop && frame.getStackFrame().getLine() == line, BOUND_SECONDS);
    }

    /**
     * Returns the frame of the stop where the session is suspended: the top frame of the active stack of its suspend
     * context, rather than its current frame, which the Frames view can leave at a frame of the stop before, when it
     * selects that frame between the moment the session makes the top frame of the next stop its current frame and the
     * moment it tells the Frames view that it paused there (#2460).
     */
    private @Nullable XStackFrame stopFrame() {
        var context = session.getSuspendContext();
        var stack = context != null ? context.getActiveExecutionStack() : null;
        return stack != null ? stack.getTopFrame() : null;
    }

    /**
     * Describes where the session is, for the message of a wait which fails: whether it is suspended, the top frame of
     * the stop where it is, and its current frame.
     */
    private @NotNull String describeSuspension() {
        return "the session is " + (session.isSuspended() ? "" : "not ") + "suspended, at a stop whose top frame is "
                + frameName(stopFrame()) + ", and its current frame is " + frameName(session.getCurrentStackFrame());
    }

    private static @NotNull String frameName(@Nullable XStackFrame frame) {
        return frame instanceof DAPStackFrame dapFrame ?
                "the frame " + dapFrame.getFrameId() + " at the line " + dapFrame.getStackFrame().getLine() : "none";
    }

    /**
     * Returns the arguments of the next request which the DAP server received, other than those which describe the
     * program.
     */
    private @NotNull Object request() throws InterruptedException {
        PlatformTestUtil.waitWithEventsDispatching("the DAP server receives a request",
                () -> !server.requests.isEmpty(), BOUND_SECONDS);
        return server.requests.take();
    }

    private static @NotNull AnAction action() {
        var action = ActionManager.getInstance().getAction(DAPJumpToCursorAction.ID);
        assertInstanceOf(action, DAPJumpToCursorAction.class);
        assertEquals("Jump to Cursor", action.getTemplatePresentation().getText());
        return action;
    }

    private @NotNull AnActionEvent update(@NotNull AnAction action) {
        var event = TestActionEvent.createTestEvent(action, SimpleDataContext.builder()
                .add(XDebugSession.DATA_KEY, session)
                .add(CommonDataKeys.EDITOR, editor)
                .build());
        action.update(event);
        return event;
    }

    private static @NotNull GotoTarget target(int id, @NotNull String label) {
        var target = new GotoTarget();
        target.setId(id);
        target.setLabel(label);
        target.setLine(3);
        return target;
    }

    /**
     * A DAP server of a program with one thread, which the test stops. At its n-th stop, counted from 1, the thread is
     * in the frame n, at the line where it stopped: the first line, and then the line of the target which it went on
     * at. It gives one target for a line, with the id 7, unless the test gives others.
     */
    private static class JumpingServer implements IDebugProtocolServer {

        private final boolean supportsGotoTargets;
        private final String path;
        private final ServerSocket serverSocket;
        private final AtomicInteger stops = new AtomicInteger();
        private volatile int line = 1;
        // The arguments of the requests which jump and which resume the program
        private final LinkedBlockingQueue<Object> requests = new LinkedBlockingQueue<>();
        private volatile IDebugProtocolClient client;
        // Set by the test: the targets of a line, or null for one target on the line, with the id 7
        volatile List<GotoTarget> targets;
        // Set by the test: the DAP server refuses 'goto'
        volatile boolean refusesGoto;
        // Whether the session had its debug process when the DAP server was asked to initialize
        private final BooleanSupplier sessionHasItsProcess;
        volatile Boolean sessionHadItsProcess;
        final AtomicInteger initializations = new AtomicInteger();

        JumpingServer(boolean supportsGotoTargets, @NotNull String path, @NotNull BooleanSupplier sessionHasItsProcess)
                throws IOException {
            this.supportsGotoTargets = supportsGotoTargets;
            this.path = path;
            this.sessionHasItsProcess = sessionHasItsProcess;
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
            }, "Jumping DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        /**
         * Sends that the thread stopped, with the given reason.
         */
        void stop(@NotNull String reason) {
            stops.incrementAndGet();
            var stopped = new StoppedEventArguments();
            stopped.setReason(reason);
            stopped.setThreadId(MAIN);
            stopped.setAllThreadsStopped(true);
            client.stopped(stopped);
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            initializations.incrementAndGet();
            sessionHadItsProcess = sessionHasItsProcess.getAsBoolean();
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsGotoTargetsRequest(supportsGotoTargets);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> stop(StoppedEventArgumentsReason.PAUSE));
        }

        @Override
        public CompletableFuture<GotoTargetsResponse> gotoTargets(GotoTargetsArguments args) {
            requests.add(args);
            var given = targets;
            var response = new GotoTargetsResponse();
            response.setTargets(given != null ? given.toArray(GotoTarget[]::new) : new GotoTarget[]{target(7, "app.js:" + args.getLine())});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> goto_(GotoArguments args) {
            requests.add(args);
            if (refusesGoto) {
                return CompletableFuture.failedFuture(new ResponseErrorException(
                        new ResponseError(ResponseErrorCode.RequestFailed, CANNOT_JUMP, null)));
            }
            // The thread goes on at the line of the target, where the test stops it
            line = 3;
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<Void> next(NextArguments args) {
            requests.add(args);
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var thread = new Thread();
            thread.setId(MAIN);
            thread.setName("main");
            var response = new ThreadsResponse();
            response.setThreads(new Thread[]{thread});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<StackTraceResponse> stackTrace(StackTraceArguments args) {
            var source = new Source();
            source.setPath(path);
            source.setName("app.js");
            var frame = new StackFrame();
            frame.setId(stops.get());
            frame.setName("run");
            frame.setSource(source);
            frame.setLine(line);
            frame.setColumn(1);
            var response = new StackTraceResponse();
            response.setStackFrames(new StackFrame[]{frame});
            response.setTotalFrames(1);
            return CompletableFuture.completedFuture(response);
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
    }
}
