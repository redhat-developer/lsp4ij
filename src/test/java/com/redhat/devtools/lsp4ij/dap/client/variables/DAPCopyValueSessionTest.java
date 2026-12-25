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
package com.redhat.devtools.lsp4ij.dap.client.variables;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.ide.CopyPasteManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XDebuggerTreeNodeHyperlink;
import com.intellij.xdebugger.frame.XFullValueEvaluator;
import com.intellij.xdebugger.frame.XValue;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueContainer;
import com.intellij.xdebugger.frame.XValueNode;
import com.intellij.xdebugger.frame.XValuePlace;
import com.intellij.xdebugger.frame.presentation.XValuePresentation;
import com.intellij.xdebugger.impl.actions.XDebuggerActions;
import com.intellij.xdebugger.impl.ui.tree.XDebuggerTree;
import com.intellij.xdebugger.impl.ui.tree.nodes.XValueNodeImpl;
import com.redhat.devtools.lsp4ij.dap.DAPDebuggerEditorsProvider;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateArgumentsContext;
import org.eclipse.lsp4j.debug.EvaluateResponse;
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
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.VariablePresentationHint;
import org.eclipse.lsp4j.debug.VariablesArguments;
import org.eclipse.lsp4j.debug.VariablesResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.awt.datatransfer.DataFlavor;
import java.awt.datatransfer.StringSelection;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;

/**
 * "Copy Value" of a DAP value, against a DAP server in the test's process which the session attaches to: with the
 * {@code supportsClipboardContext} capability, it copies the value of the value's expression which the debug adapter
 * gives for the clipboard, as VS Code's "Copy Value" does, rather than the value shown (#2838).
 */
public class DAPCopyValueSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final int FRAME_ID = 7;
    private static final int LOCALS_REFERENCE = 1;
    private static final int LAZY_REFERENCE = 2;
    private static final String BEFORE = "the clipboard before the copy";

    private ClipboardServer server;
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

    public void testCopyValueCopiesTheValueWhichTheDebugAdapterGivesForTheClipboard() throws Exception {
        debug(new ClipboardServer(true));
        var node = node(local("point"));

        assertEquals("Point { x: 1, y: 2 }", copyValue(node));

        var args = clipboardEvaluations();
        assertEquals(1, args.size());
        assertEquals("point", args.get(0).getExpression());
        assertEquals(Integer.valueOf(FRAME_ID), args.get(0).getFrameId());
        // The tree shows the value as before, without a link
        assertEquals("Point", node.getRawValue());
        assertNull("No link", node.getLink());
    }

    public void testCopyValueOfAnEvaluateResultEvaluatesItsExpressionForTheClipboard() throws Exception {
        // As a watch, or the result of Evaluate Expression
        debug(new ClipboardServer(true));

        assertEquals("Point { x: 0, y: 0 }", copyValue(node(evaluate("origin"))));

        var args = clipboardEvaluations();
        assertEquals(1, args.size());
        assertEquals("origin", args.get(0).getExpression());
        assertEquals(Integer.valueOf(FRAME_ID), args.get(0).getFrameId());
    }

    public void testCopyValueCopiesTheValueShownWhenTheDebugAdapterGivesNone() throws Exception {
        debug(new ClipboardServer(true));

        // The debug adapter answers the clipboard request of 'broken' with an error
        assertEquals("Broken", copyValue(node(local("broken"))));
        assertEquals(1, clipboardEvaluations().size());
    }

    public void testWithoutTheClipboardContextCopyValueCopiesTheValueShown() throws Exception {
        debug(new ClipboardServer(false));
        var node = node(local("point"));

        assertEquals("Point", copyValue(node));

        assertNull(node.getFullValueEvaluator());
        assertEquals(List.of(), clipboardEvaluations());
    }

    public void testCopyValueOfAVariableWithoutAnExpressionCopiesTheValueShown() throws Exception {
        // The debug adapter gives no 'evaluateName' for it
        debug(new ClipboardServer(true));
        var node = node(local("count"));

        assertEquals("1", copyValue(node));

        assertNull(node.getFullValueEvaluator());
        assertEquals(List.of(), clipboardEvaluations());
    }

    public void testALazyVariableKeepsItsShowValueLink() throws Exception {
        debug(new ClipboardServer(true));
        var node = node(local("size"));

        PlatformTestUtil.waitWithEventsDispatching("the node shows the link of a lazy variable",
                () -> node.getFullValueEvaluator() != null, BOUND_SECONDS);
        assertTrue(node.getFullValueEvaluator() instanceof DAPLazyValueEvaluator);
        assertTrue("The \"Show value\" link", node.getFullValueEvaluator().isEnabled());
    }

    public void testTheHintOfTheEditorHasNoClipboardValue() throws Exception {
        // The hint shows a link for any full value evaluator, enabled or not
        debug(new ClipboardServer(true));
        var evaluators = new ArrayList<XFullValueEvaluator>();
        var presented = new CompletableFuture<String>();

        local("point").computePresentation(new XValueNode() {
            @Override
            public void setPresentation(@Nullable Icon icon, @Nullable String type, @NotNull String value, boolean hasChildren) {
                presented.complete(value);
            }

            @Override
            public void setPresentation(@Nullable Icon icon, @NotNull XValuePresentation presentation, boolean hasChildren) {
                presented.complete(presentation.getType());
            }

            @Override
            public void setFullValueEvaluator(@NotNull XFullValueEvaluator fullValueEvaluator) {
                evaluators.add(fullValueEvaluator);
            }

            @Override
            public boolean isObsolete() {
                return false;
            }
        }, XValuePlace.TOOLTIP);

        PlatformTestUtil.waitForFuture(presented, BOUND_SECONDS * 1000L);
        assertEquals(List.of(), evaluators);
    }

    /**
     * Starts debugging, attached to the given server, and waits for the program to stop.
     */
    private void debug(@NotNull ClipboardServer server) throws Exception {
        this.server = server;
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("clipboard", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setDapParameters("{}");
        // the debug process connects to the DAP server in the background, as it does outside tests
        PlatformTestUtil.withSystemProperty("intellij.progress.task.ignoreHeadless", "true", () ->
                ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                        .buildAndExecute());
        PlatformTestUtil.waitWithEventsDispatching("the program stops", () -> {
            // no session tab is selected in tests, so there is no current session
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && session.isSuspended() && stopFrame() != null;
        }, BOUND_SECONDS);
    }

    /**
     * Returns the frame of the stop where the session is suspended: the top frame of the active stack of its suspend
     * context.
     */
    private @Nullable DAPStackFrame stopFrame() {
        var context = session.getSuspendContext();
        var stack = context != null ? context.getActiveExecutionStack() : null;
        return stack != null && stack.getTopFrame() instanceof DAPStackFrame frame ? frame : null;
    }

    /**
     * Returns the 'evaluate' requests with the context {@code clipboard} which the DAP server received.
     */
    private @NotNull List<EvaluateArguments> clipboardEvaluations() {
        return server.evaluations.stream()
                .filter(args -> EvaluateArgumentsContext.CLIPBOARD.equals(args.getContext()))
                .toList();
    }

    /**
     * Runs "Copy Value" with the given node selected in its tree, as Ctrl+C in the Variables view does, and returns what
     * it puts on the clipboard.
     */
    private @NotNull String copyValue(@NotNull XValueNodeImpl node) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the node shows its value", () -> node.getRawValue() != null,
                BOUND_SECONDS);
        // The node sets what Copy Value fetches after its value, in an event of its own
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        var clipboard = CopyPasteManager.getInstance();
        clipboard.setContents(new StringSelection(BEFORE));
        var action = ActionManager.getInstance().getAction(XDebuggerActions.COPY_VALUE);
        assertNotNull(action);
        // The selected node, its tree and the project, as the tree gives them to its actions: IntelliJ 2025.3 takes the
        // project from the tree, 2026 from the event
        var context = SimpleDataContext.builder()
                .add(XDebuggerTree.SELECTED_NODES, List.of(node))
                .add(XDebuggerTree.XDEBUGGER_TREE_KEY, node.getTree())
                .add(CommonDataKeys.PROJECT, getProject())
                .build();
        var event = TestActionEvent.createTestEvent(action, context);
        action.update(event);
        assertTrue("\"Copy Value\" is enabled", event.getPresentation().isEnabled());
        action.actionPerformed(event);
        PlatformTestUtil.waitWithEventsDispatching("\"Copy Value\" puts the value on the clipboard",
                () -> !BEFORE.equals(clipboard.getContents(DataFlavor.stringFlavor)), BOUND_SECONDS);
        return clipboard.getContents(DataFlavor.stringFlavor);
    }

    /**
     * Returns the DAP value of the given name in the locals of the top frame of the stop, as the Variables view gets it.
     */
    private @NotNull DAPValue local(@NotNull String name) {
        var frame = stopFrame();
        assertNotNull(frame);
        XValueContainer locals = children(frame).getBottomGroups().get(0);
        var children = children(locals);
        return (DAPValue) IntStream.range(0, children.size())
                .filter(i -> children.getName(i).equals(name))
                .mapToObj(children::getValue)
                .findFirst()
                .orElseThrow(() -> new AssertionError("No variable " + name));
    }

    /**
     * Returns the value of the given expression, evaluated in the top frame of the stop, as a watch.
     */
    private @NotNull DAPValue evaluate(@NotNull String expression) {
        var frame = stopFrame();
        assertNotNull(frame);
        var evaluator = frame.getEvaluator();
        assertNotNull(evaluator);
        var result = new CompletableFuture<XValue>();
        evaluator.evaluate(expression, new XDebuggerEvaluator.XEvaluationCallback() {
            @Override
            public void evaluated(@NotNull XValue value) {
                result.complete(value);
            }

            @Override
            public void errorOccurred(@NotNull String errorMessage) {
                result.completeExceptionally(new AssertionError(errorMessage));
            }
        }, null);
        return (DAPValue) PlatformTestUtil.waitForFuture(result, BOUND_SECONDS * 1000L);
    }

    /**
     * Returns a node of a debugger tree which shows the given value, as the Variables view does.
     */
    private @NotNull XValueNodeImpl node(@NotNull DAPValue value) {
        var tree = new XDebuggerTree(getProject(), new DAPDebuggerEditorsProvider(null, null), null,
                XDebuggerActions.VARIABLES_TREE_POPUP_GROUP, null);
        Disposer.register(getTestRootDisposable(), tree);
        return new XValueNodeImpl(tree, null, value.getName(), value);
    }

    private static @NotNull XValueChildrenList children(@NotNull XValueContainer container) {
        var all = new XValueChildrenList();
        var done = new CompletableFuture<XValueChildrenList>();
        container.computeChildren(new XCompositeNode() {
            @Override
            public void addChildren(@NotNull XValueChildrenList children, boolean last) {
                IntStream.range(0, children.size()).forEach(i -> all.add(children.getName(i), children.getValue(i)));
                children.getTopGroups().forEach(all::addTopGroup);
                children.getBottomGroups().forEach(all::addBottomGroup);
                if (last) {
                    done.complete(all);
                }
            }

            @Override
            public void tooManyChildren(int remaining) {
            }

            @Override
            public void setAlreadySorted(boolean alreadySorted) {
            }

            @Override
            public void setErrorMessage(@NotNull String errorMessage) {
                done.completeExceptionally(new AssertionError(errorMessage));
            }

            @Override
            public void setErrorMessage(@NotNull String errorMessage, @Nullable XDebuggerTreeNodeHyperlink link) {
                setErrorMessage(errorMessage);
            }

            @Override
            public void setMessage(@NotNull String message, @Nullable Icon icon, @NotNull SimpleTextAttributes attributes, @Nullable XDebuggerTreeNodeHyperlink link) {
            }
        });
        return PlatformTestUtil.waitForFuture(done, BOUND_SECONDS * 1000L);
    }

    /**
     * A DAP server of a program which stops in the frame 7, whose locals are 'point', with the 'evaluateName' point,
     * 'broken', with the 'evaluateName' broken, 'count', without one, and the lazy 'size'. For the clipboard, it gives
     * the whole value of 'point' and of 'origin', and fails for 'broken'.
     */
    private static class ClipboardServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final boolean clipboardContext;
        final List<EvaluateArguments> evaluations = new CopyOnWriteArrayList<>();
        private volatile IDebugProtocolClient client;

        ClipboardServer(boolean clipboardContext) throws IOException {
            this.clipboardContext = clipboardContext;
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
            }, "Clipboard DAP server");
            accept.setDaemon(true);
            accept.start();
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsClipboardContext(clipboardContext);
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
                stopped.setThreadId(1);
                stopped.setAllThreadsStopped(true);
                client.stopped(stopped);
            });
        }

        @Override
        public CompletableFuture<ThreadsResponse> threads() {
            var thread = new Thread();
            thread.setId(1);
            thread.setName("main");
            var response = new ThreadsResponse();
            response.setThreads(new Thread[]{thread});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<StackTraceResponse> stackTrace(StackTraceArguments args) {
            var frame = new StackFrame();
            frame.setId(FRAME_ID);
            frame.setName("main");
            frame.setLine(1);
            var response = new StackTraceResponse();
            response.setStackFrames(new StackFrame[]{frame});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<ScopesResponse> scopes(ScopesArguments args) {
            var locals = new Scope();
            locals.setName("Locals");
            locals.setVariablesReference(LOCALS_REFERENCE);
            var response = new ScopesResponse();
            response.setScopes(new Scope[]{locals});
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<VariablesResponse> variables(VariablesArguments args) {
            var response = new VariablesResponse();
            if (args.getVariablesReference() == LOCALS_REFERENCE) {
                var lazyHint = new VariablePresentationHint();
                lazyHint.setLazy(true);
                var size = variable("size", "(...)", "size", LAZY_REFERENCE);
                size.setPresentationHint(lazyHint);
                response.setVariables(new Variable[]{variable("point", "Point", "point", 0),
                        variable("broken", "Broken", "broken", 0), variable("count", "1", null, 0), size});
            } else {
                response.setVariables(new Variable[]{variable("size", "3", "size", 0)});
            }
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<EvaluateResponse> evaluate(EvaluateArguments args) {
            evaluations.add(args);
            boolean clipboard = EvaluateArgumentsContext.CLIPBOARD.equals(args.getContext());
            var response = new EvaluateResponse();
            response.setVariablesReference(0);
            switch (args.getExpression()) {
                case "point" -> response.setResult(clipboard ? "Point { x: 1, y: 2 }" : "Point");
                case "origin" -> response.setResult(clipboard ? "Point { x: 0, y: 0 }" : "Point");
                default -> {
                    return CompletableFuture.failedFuture(new ResponseErrorException(new ResponseError(
                            ResponseErrorCode.InternalError, "Cannot evaluate " + args.getExpression(), null)));
                }
            }
            return CompletableFuture.completedFuture(response);
        }

        @Override
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }

        private static @NotNull Variable variable(@NotNull String name,
                                                  @NotNull String value,
                                                  @Nullable String evaluateName,
                                                  int variablesReference) {
            var variable = new Variable();
            variable.setName(name);
            variable.setValue(value);
            variable.setEvaluateName(evaluateName);
            variable.setVariablesReference(variablesReference);
            return variable;
        }
    }
}
