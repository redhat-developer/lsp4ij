/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.client;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.filters.HyperlinkInfo;
import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.impl.EditorHyperlinkSupport;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XDebuggerTreeNodeHyperlink;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueContainer;
import com.redhat.devtools.lsp4ij.dap.DAPBundle;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.ContinuedEventArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.OutputEventArguments;
import org.eclipse.lsp4j.debug.OutputEventArgumentsCategory;
import org.eclipse.lsp4j.debug.Source;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.VariablesArguments;
import org.eclipse.lsp4j.debug.VariablesResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/**
 * Structured output of a DAP session, an 'output' event with a 'variablesReference', has a link after its text which
 * shows the tree of its value, whose children the debug adapter gives with the 'variables' request (#2168).
 */
public class DAPStructuredOutputSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;

    // The value of the logged object: { a: 1, b: { c: 2 } }
    private static final int OBJECT = 7;
    private static final int B = 8;

    private OutputServer server;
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

    public void testStructuredOutputHasALinkWhichShowsTheTreeOfItsValue() throws Exception {
        debug();

        server.output("Object {a: 1, b: {...}}\n", OBJECT, null);

        waitForConsoleLine("Object {a: 1, b: {...}} Show Value");
        var link = linkAt("Show Value");
        assertInstanceOf(link, DAPOutputValueLink.class);
        var value = ((DAPOutputValueLink) link).getValue();
        var children = children(value);
        assertEquals(List.of("a", "b"), names(children));
        assertEquals("the debug adapter gives the children of a child too", List.of("c"),
                names(children((XValueContainer) children.getValue(1))));
    }

    public void testOutputWithoutAReferenceHasNoLink() throws Exception {
        debug();

        server.output("plain\n", null, null);
        server.output("after\n", null, null);

        waitForConsoleLine("after");
        assertTrue("the plain output has no link", getConsoleText().lines().anyMatch("plain"::equals));
    }

    public void testStructuredOutputWithALocationHasBothLinks() throws Exception {
        debug();
        var source = new Source();
        source.setName("app.js");
        source.setPath("/tmp/app.js");

        server.output("Object\n", OBJECT, source);

        waitForConsoleLine("Object Show Value app.js:3");
    }

    public void testTheValueOfAnOutputIsNotAskedForOnceTheProgramHasRun() throws Exception {
        debug();

        server.output("Object\n", OBJECT, null);
        // The program runs, so that the reference of the output is out of date, and the debug adapter can give it to
        // another value. The output after it says that the client has received the 'continued' event, which comes
        // before it
        server.continued();
        server.output("running\n", null, null);

        waitForConsoleLine("running");
        var value = ((DAPOutputValueLink) linkAt("Show Value")).getValue();
        try {
            children(value);
            fail("The children of an out of date value are not shown");
        } catch (ExecutionException e) {
            assertEquals(DAPBundle.message("dap.output.value.stale"), e.getCause().getMessage());
        }
        assertEquals("No 'variables' request names a reference of an earlier execution", List.of(),
                List.copyOf(server.variablesRequests));
    }

    public void testStructuredOutputWhoseTextIsALineEndHasItsValueLink() throws Exception {
        debug();

        server.output("\n", OBJECT, null);
        server.output("after\n", null, null);

        waitForConsoleLine("after");
        assertTrue("the value link is on the line of the output",
                getConsoleText().lines().anyMatch("Show Value"::equals));
        assertInstanceOf(linkAt("Show Value"), DAPOutputValueLink.class);
    }

    public void testStructuredOutputWithoutTextHasItsValueLinkOnALineOfItsOwn() throws Exception {
        debug();

        server.output("before\n", null, null);
        server.output("", OBJECT, null);
        server.output("after\n", null, null);

        waitForConsoleLine("after");
        var lines = getConsoleText().lines().toList();
        int before = lines.indexOf("before");
        assertTrue("the console shows the output before, not:\n" + getConsoleText(), before >= 0);
        assertEquals(List.of("Show Value", "after"), lines.subList(before + 1, before + 3));
        assertInstanceOf(linkAt("Show Value"), DAPOutputValueLink.class);
    }

    public void testStructuredOutputWhoseTextIsALineEndHasNoSourceLink() throws Exception {
        debug();
        var source = new Source();
        source.setName("app.js");
        source.setPath("/tmp/app.js");

        server.output("\n", OBJECT, source);
        server.output("after\n", null, null);

        waitForConsoleLine("after");
        assertTrue("only the value link, as output without text has no source link",
                getConsoleText().lines().anyMatch("Show Value"::equals));
    }

    /**
     * Returns the link of the console whose text is the given one.
     */
    private @NotNull HyperlinkInfo linkAt(@NotNull String text) {
        var console = (ConsoleViewImpl) session.getConsoleView();
        var editor = console.getEditor();
        assertNotNull(editor);
        int offset = editor.getDocument().getText().indexOf(text);
        assertTrue("the console has the link '" + text + "'", offset >= 0);
        var link = EditorHyperlinkSupport.get(editor).getHyperlinkAt(offset);
        assertNotNull("a link at '" + text + "'", link);
        return link;
    }

    private static @NotNull List<String> names(@NotNull XValueChildrenList children) {
        return IntStream.range(0, children.size()).mapToObj(children::getName).toList();
    }

    /**
     * Returns the children of the given value, as the tree of a popup gets them, once the debug adapter has given them.
     */
    private static @NotNull XValueChildrenList children(@NotNull XValueContainer container) throws Exception {
        var all = new XValueChildrenList();
        var done = new CompletableFuture<XValueChildrenList>();
        container.computeChildren(new XCompositeNode() {
            @Override
            public void addChildren(@NotNull XValueChildrenList children, boolean last) {
                IntStream.range(0, children.size()).forEach(i -> all.add(children.getName(i), children.getValue(i)));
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
            public void setMessage(@NotNull String message, @Nullable Icon icon, @NotNull SimpleTextAttributes attributes,
                                   @Nullable XDebuggerTreeNodeHyperlink link) {
            }
        });
        PlatformTestUtil.waitWithEventsDispatching("the debug adapter gives the children", done::isDone, BOUND_SECONDS);
        return done.get(1, TimeUnit.SECONDS);
    }

    private void waitForConsoleLine(@NotNull String line) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "the console shows \"" + line + "\", not:\n" + getConsoleText(),
                () -> getConsoleText().lines().anyMatch(line::equals), BOUND_SECONDS);
    }

    private @NotNull String getConsoleText() {
        var console = (ConsoleViewImpl) session.getConsoleView();
        if (console == null) {
            return "";
        }
        // The console's editor exists once its component does
        console.getComponent();
        console.flushDeferredText();
        var editor = console.getEditor();
        return editor != null ? editor.getDocument().getText() : "";
    }

    /**
     * Starts debugging, attached to a new {@link OutputServer}, and waits until the session is configured.
     */
    private void debug() throws Exception {
        server = new OutputServer();
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("output", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setDebugMode(DebugMode.ATTACH);
        configuration.setAttachAddress(InetAddress.getLoopbackAddress().getHostAddress());
        configuration.setAttachPort(String.valueOf(server.getPort()));
        configuration.setAttachConfiguration("{}");
        ExecutionEnvironmentBuilder.create(getProject(), DefaultDebugExecutor.getDebugExecutorInstance(), configuration)
                .buildAndExecute();
        PlatformTestUtil.waitWithEventsDispatching("the debug session starts and is configured", () -> {
            var sessions = XDebuggerManager.getInstance(getProject()).getDebugSessions();
            session = sessions.length == 1 ? sessions[0] : null;
            return session != null && server.configured.isDone();
        }, BOUND_SECONDS);
    }

    /**
     * A DAP server which sends the output that the test asks for, and gives the children of the logged object.
     */
    private static class OutputServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final CompletableFuture<Void> configured = new CompletableFuture<>();
        // The references of the 'variables' requests, in the order they came
        private final List<Integer> variablesRequests = new CopyOnWriteArrayList<>();
        private volatile IDebugProtocolClient client;

        OutputServer() throws IOException {
            this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            CompletableFuture.runAsync(() -> {
                try {
                    var socket = serverSocket.accept();
                    var launcher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream());
                    client = launcher.getRemoteProxy();
                    launcher.startListening();
                } catch (IOException e) {
                    // closed by the test
                }
            });
        }

        int getPort() {
            return serverSocket.getLocalPort();
        }

        void close() throws IOException {
            serverSocket.close();
        }

        void output(@NotNull String text, @Nullable Integer variablesReference, @Nullable Source source) {
            var args = new OutputEventArguments();
            args.setCategory(OutputEventArgumentsCategory.CONSOLE);
            args.setOutput(text);
            args.setVariablesReference(variablesReference);
            if (source != null) {
                args.setSource(source);
                args.setLine(3);
            }
            client.output(args);
        }

        /**
         * Says that the program continued, as after a stop.
         */
        void continued() {
            var args = new ContinuedEventArguments();
            args.setThreadId(1);
            args.setAllThreadsContinued(true);
            client.continued(args);
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<Void> attach(Map<String, Object> args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
        }

        @Override
        public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
            return CompletableFuture.completedFuture(null).thenRun(() -> configured.complete(null));
        }

        @Override
        public CompletableFuture<VariablesResponse> variables(VariablesArguments args) {
            variablesRequests.add(args.getVariablesReference());
            var variables = new ArrayList<Variable>();
            if (args.getVariablesReference() == OBJECT) {
                variables.add(variable("a", "1", 0));
                variables.add(variable("b", "{c: 2}", B));
            } else if (args.getVariablesReference() == B) {
                variables.add(variable("c", "2", 0));
            }
            var response = new VariablesResponse();
            response.setVariables(variables.toArray(new Variable[0]));
            return CompletableFuture.completedFuture(response);
        }

        private static @NotNull Variable variable(@NotNull String name, @NotNull String value, int variablesReference) {
            var variable = new Variable();
            variable.setName(name);
            variable.setValue(value);
            variable.setVariablesReference(variablesReference);
            return variable;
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
        public CompletableFuture<Void> disconnect(DisconnectArguments args) {
            return CompletableFuture.completedFuture(null);
        }
    }
}
