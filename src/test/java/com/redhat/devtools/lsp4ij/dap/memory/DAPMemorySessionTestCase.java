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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.util.ui.UIUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator;
import com.intellij.xdebugger.frame.XCompositeNode;
import com.intellij.xdebugger.frame.XDebuggerTreeNodeHyperlink;
import com.intellij.xdebugger.frame.XValue;
import com.intellij.xdebugger.frame.XValueChildrenList;
import com.intellij.xdebugger.frame.XValueContainer;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import com.redhat.devtools.lsp4ij.dap.client.DAPStackFrame;
import com.redhat.devtools.lsp4ij.dap.client.variables.DAPValue;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.IntStream;

/**
 * A debug session attached to a {@link MemoryServer}, stopped in 'main', for the tests of the Memory view (#2112).
 */
public abstract class DAPMemorySessionTestCase extends HeavyPlatformTestCase {

    /**
     * Bounds the start of the session, until the program stops, so that a test fails instead of hanging: a session
     * starts slowly on a busy machine.
     */
    private static final int STARTUP_SECONDS = 120;
    /**
     * Bounds all that a test waits for once the program stopped, which the DAP server, in the test's process,
     * answers at once.
     */
    private static final int SCENARIO_SECONDS = 30;

    protected MemoryServer server;
    protected XDebugSession session;
    // The System.nanoTime() by which the test is done with the stopped program
    private long scenarioDeadline;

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

    /**
     * Starts debugging, attached to a new {@link MemoryServer} with the given capabilities, and waits until the
     * program stopped.
     */
    protected void debug(boolean supportsReadMemory, boolean supportsWriteMemory) throws Exception {
        debug(new MemoryServer(supportsReadMemory, supportsWriteMemory));
    }

    /**
     * Starts debugging, attached to the given {@link MemoryServer}, and waits until the program stopped.
     */
    protected void debug(@NotNull MemoryServer memoryServer) throws Exception {
        server = memoryServer;
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("memory", type.getConfigurationFactories()[0]);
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
            return session != null && session.isSuspended() && session.getCurrentStackFrame() instanceof DAPStackFrame;
        }, STARTUP_SECONDS);
        scenarioDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(SCENARIO_SECONDS);
    }

    /**
     * Returns the client of the stopped frame.
     */
    protected @NotNull DAPClient client() {
        return ((DAPStackFrame) Objects.requireNonNull(session.getCurrentStackFrame())).getClient();
    }

    /**
     * Returns the local of the given name of the stopped frame, as the Variables view gets it.
     */
    protected @NotNull DAPValue variable(@NotNull String name) {
        XValueContainer locals = children("the scopes of the stopped frame", Objects.requireNonNull(session.getCurrentStackFrame()))
                .getBottomGroups().get(0);
        var children = children("the locals", locals);
        return IntStream.range(0, children.size())
                .filter(i -> children.getName(i).equals(name))
                .mapToObj(i -> (DAPValue) children.getValue(i))
                .findFirst()
                .orElseThrow(() -> new AssertionError("No variable " + name));
    }

    /**
     * Returns the value of the given expression, evaluated in the stopped frame, as the Evaluate dialog gets it.
     */
    protected @NotNull DAPValue evaluate(@NotNull String expression) {
        var value = new CompletableFuture<XValue>();
        var evaluator = Objects.requireNonNull(Objects.requireNonNull(session.getCurrentStackFrame()).getEvaluator());
        evaluator.evaluate(expression, new XDebuggerEvaluator.XEvaluationCallback() {
            @Override
            public void evaluated(@NotNull XValue result) {
                value.complete(result);
            }

            @Override
            public void errorOccurred(@NotNull String errorMessage) {
                value.completeExceptionally(new AssertionError(errorMessage));
            }
        }, null);
        return (DAPValue) await("the value of " + expression, value);
    }

    /**
     * Opens the Memory view of the given memory reference, as View Memory does, and returns its editor once it shows
     * the memory reference.
     */
    protected @NotNull DAPMemoryFileEditor openView(@NotNull String memoryReference) {
        return openView(memoryReference, null);
    }

    /**
     * Opens the Memory view of the given memory reference, which the given expression gives, as View Memory does, and
     * returns its editor once it shows the memory reference.
     */
    protected @NotNull DAPMemoryFileEditor openView(@NotNull String memoryReference, @Nullable String expression) {
        var editor = createView(memoryReference, expression);
        await("the row of the memory reference", editor.getReferenceShown());
        return editor;
    }

    /**
     * Opens the Memory view of the given memory reference, which the given expression gives, as View Memory does, and
     * returns its editor at once, which reads the memory reference.
     */
    protected @NotNull DAPMemoryFileEditor createView(@NotNull String memoryReference, @Nullable String expression) {
        // In the function of the stopped frame, as View Memory of a local of it
        var file = DAPMemoryFile.open(getProject(), client(), "buf", memoryReference, expression,
                (DAPStackFrame) Objects.requireNonNull(session.getCurrentStackFrame()));
        // The editor that the IDE opens; the editor manager of the tests opens every file as text
        var editor = new DAPMemoryFileEditor(getProject(), file);
        Disposer.register(getTestRootDisposable(), editor);
        // As the IDE lays out the tab, which shows its first rows until it shows the memory reference
        editor.getComponent().setSize(980, 420);
        UIUtil.layoutRecursively(editor.getComponent());
        return editor;
    }

    /**
     * Returns the given rows of the Memory view as text, once their bytes are read since the last stop: showing them,
     * as drawing them does, reads them.
     */
    protected @NotNull List<String> rows(@NotNull MemoryTableModel model, int first, int last) {
        for (int row = first; row <= last; row++) {
            int read = row;
            await("the bytes of the row " + row, () -> {
                model.getRowText(read);
                return model.isRead(read);
            });
        }
        return IntStream.rangeClosed(first, last).mapToObj(model::getRowText).toList();
    }

    /**
     * Waits, dispatching events, until the given condition holds, within what is left of the time of the scenario.
     */
    protected void await(String operation, BooleanSupplier condition) {
        long remainingNanos = scenarioDeadline - System.nanoTime();
        // waitWithEventsDispatching counts whole seconds, and checks the condition once, at least
        int remainingSeconds = (int) Math.max(0, TimeUnit.NANOSECONDS.toSeconds(remainingNanos + 999_999_999L));
        PlatformTestUtil.waitWithEventsDispatching(() -> operation + " didn't come within the " + SCENARIO_SECONDS
                + " s that a test has once the program stopped", condition, remainingSeconds);
    }

    /**
     * Waits, without dispatching events, until the given condition holds, within what is left of the time of the
     * scenario: the view, which is told what happens on the EDT, isn't told meanwhile, as when the user types a byte
     * just before.
     */
    protected void awaitWithoutDispatching(String operation, BooleanSupplier condition) throws InterruptedException {
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > scenarioDeadline) {
                fail(operation + " didn't come within the " + SCENARIO_SECONDS + " s that a test has once the program stopped");
            }
            Thread.sleep(10);
        }
    }

    /**
     * Waits, dispatching events, for the given future, within what is left of the time of the scenario.
     */
    protected <T> T await(String operation, CompletableFuture<T> future) {
        await(operation, future::isDone);
        return future.join();
    }

    private @NotNull XValueChildrenList children(String operation, @NotNull XValueContainer container) {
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
            public void setMessage(@NotNull String message, @Nullable Icon icon, @NotNull SimpleTextAttributes attributes,
                                   @Nullable XDebuggerTreeNodeHyperlink link) {
            }
        });
        return await(operation, done);
    }
}
