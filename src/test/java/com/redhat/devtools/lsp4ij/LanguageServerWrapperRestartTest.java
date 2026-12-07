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
package com.redhat.devtools.lsp4ij;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.PlatformDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.testFramework.UsefulTestCase;
import com.intellij.testFramework.fixtures.IdeaProjectTestFixture;
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory;
import com.intellij.testFramework.fixtures.TestFixtureBuilder;
import com.intellij.ui.treeStructure.Tree;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightTestFixture;
import com.redhat.devtools.lsp4ij.fixtures.LSPTestFixtureFactory;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.actions.EnableAndStartLanguageServerAction;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.InitializeResult;
import org.eclipse.lsp4j.InitializedParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.eclipse.lsp4j.services.WorkspaceService;
import org.jetbrains.annotations.NotNull;

import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeModel;
import javax.swing.tree.TreePath;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Test for the restart attempts of {@link LanguageServerWrapper} after a start failure.
 *
 * @see <a href="https://github.com/redhat-developer/lsp4ij/issues/1673">#1673</a>
 */
public class LanguageServerWrapperRestartTest extends UsefulTestCase {

    private LSPCodeInsightTestFixture myFixture;
    private FailingOnceServerDefinition serverDefinition;

    public void testTheFirstRestartIsAtOnceAndThePauseDoublesFromTheSecondUpToTheLast() {
        var first = Duration.ofSeconds(1);
        var max = Duration.ofSeconds(30);
        List<Duration> pauses = new ArrayList<>();
        for (int restarts = 0; restarts <= 7; restarts++) {
            pauses.add(LanguageServerWrapper.restartPause(restarts, first, max));
        }
        assertEquals(List.of(Duration.ZERO, Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4),
                Duration.ofSeconds(8), Duration.ofSeconds(16), max, max), pauses);
        // as many restarts as a language server which fails for long has, without an overflow
        assertEquals(max, LanguageServerWrapper.restartPause(1000, first, max));
    }

    public void testAStartTooSoonAfterAFailedRestartStartsNothingUntilTheUserRestarts() {
        serverDefinition.failingConnections = Integer.MAX_VALUE;
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);
        // A pause which a test never waits for
        wrapper.setRestartPauses(Duration.ofHours(1), Duration.ofHours(1));

        wrapper.start();
        waitUntil(() -> serverDefinition.connectionCount.get() == 1 && wrapper.getServerError() != null
                && wrapper.getServerStatus() == ServerStatus.stopped, "the start should fail");
        // The first restart is at once
        wrapper.start();
        assertEquals(1, wrapper.getNumberOfRestartAttempts());
        waitUntil(() -> serverDefinition.connectionCount.get() == 2 && wrapper.getServerStatus() == ServerStatus.stopped,
                "the first restart should fail");

        // As each feature of the open files starts the language server: before the pause is over, nothing restarts
        for (int i = 0; i < 5; i++) {
            wrapper.start();
        }
        assertEquals(1, wrapper.getNumberOfRestartAttempts());
        assertEquals(2, serverDefinition.connectionCount.get());
        assertTrue(wrapper.isEnabled());
        // A feature which asks for the language server gets the failure of the last start, as after a restart which
        // fails: a feature doesn't keep a failed result, so it asks again after the pause, unlike an empty one
        var initialized = wrapper.getInitializedServer();
        assertTrue(initialized.isCompletedExceptionally());
        try {
            initialized.join();
            fail("the request should fail as the last start did");
        } catch (CompletionException e) {
            assertSame(wrapper.getServerError(), e.getCause());
        }
        // So does the connection of a file, as when the language server stopped and failed to start again between a
        // feature's request for it and the connection of the file
        var file = myFixture.addFileToProject("paused.foo", "paused").getVirtualFile();
        var connected = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
        try {
            connected.join();
            fail("the connection should fail as the last start did");
        } catch (CompletionException e) {
            assertSame(wrapper.getServerError(), e.getCause());
        }
        assertEquals(2, serverDefinition.connectionCount.get());

        // A restart by the user, as from the Language Servers view, doesn't wait
        wrapper.restart();
        waitUntil(() -> serverDefinition.connectionCount.get() == 3, "the restart by the user should start at once");
        assertEquals(0, wrapper.getNumberOfRestartAttempts());
    }

    public void testTooManyFailedStartsDisableTheLanguageServerWithANotificationWhichStartsItAgain() {
        serverDefinition.failingConnections = Integer.MAX_VALUE;
        Project project = myFixture.getProject();
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        project.getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        var wrapper = new LanguageServerWrapper(project, serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);
        // No pause between the restarts, which the test would wait for
        wrapper.setRestartPauses(Duration.ZERO, Duration.ZERO);

        // As the features of the open files do, each of which starts the language server: each start counts the failure
        // of the one before, and once they are too many, disables it
        waitUntil(() -> {
            if (wrapper.isEnabled()) {
                wrapper.start();
            }
            return !wrapper.isEnabled();
        }, "the failed starts should disable the language server");

        var disabled = notifications.stream()
                .filter(notification -> LanguageServerBundle.message("language.server.disabled.after.failed.starts",
                        wrapper.getMaxNumberOfRestartAttempts()).equals(notification.getSubtitle()))
                .toList();
        assertSize(1, disabled);
        assertEquals("Simulated start failure", disabled.get(0).getContent());
        assertEquals(LSPNotificationConstants.LANGUAGE_SERVER_STARTUP_ERRORS_ID, disabled.get(0).getGroupId());
        var enableAndStart = disabled.get(0).getActions().stream()
                .filter(EnableAndStartLanguageServerAction.class::isInstance)
                .map(EnableAndStartLanguageServerAction.class::cast)
                .findFirst()
                .orElseThrow();

        enableAndStart.actionPerformed(TestActionEvent.createTestEvent(), disabled.get(0));

        assertTrue(disabled.get(0).isExpired());
        assertTrue(wrapper.isEnabled());
        assertEquals(0, wrapper.getNumberOfRestartAttempts());
    }

    public void testTheLSPConsolesSayThatTooManyFailedStartsDisabledTheLanguageServerAndEnableAndStartIt() {
        serverDefinition.failingConnections = Integer.MAX_VALUE;
        Project project = myFixture.getProject();
        var wrapper = new LanguageServerWrapper(project, serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);
        // No pause between the restarts, which the test would wait for
        wrapper.setRestartPauses(Duration.ZERO, Duration.ZERO);
        waitUntil(() -> {
            if (wrapper.isEnabled()) {
                wrapper.start();
            }
            return !wrapper.isEnabled();
        }, "the failed starts should disable the language server");
        var serverNode = new LanguageServerTreeNode(serverDefinition, project);
        var treeModel = new DefaultTreeModel(serverNode);
        var processNode = new LanguageServerProcessTreeNode(wrapper, treeModel);
        serverNode.add(processNode);
        processNode.setServerStatus(wrapper.getServerStatus());

        String failedStarts = "disabled after " + wrapper.getMaxNumberOfRestartAttempts() + " failed starts";
        assertEquals(failedStarts, processNode.getDisplayName());
        assertEquals("[" + failedStarts + "]", serverNode.getStatusBadge(project));
        String tooltip = serverNode.getToolTipText(project);
        assertTrue(tooltip, tooltip.contains("<b>Reason:</b> D" + failedStarts.substring(1)));
        assertTrue(tooltip, tooltip.contains("<b>Error:</b> Simulated start failure"));
        assertTrue(processNode.isDisabled());
        assertTrue(serverNode.isDisabled(project));

        // The next start succeeds
        serverDefinition.failingConnections = 0;
        enableAndStart(treeModel, processNode);

        assertTrue(wrapper.isEnabled());
        assertFalse(wrapper.isDisabledByFailedStarts());
        assertEquals(0, wrapper.getNumberOfRestartAttempts());
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.started, "Enable and Start should start the language server");
        processNode.setServerStatus(wrapper.getServerStatus());
        assertNotNull(wrapper.getStartedAt());
        assertTrue(processNode.getToolTipText(), processNode.getToolTipText().contains("<b>Started:</b> "));

        // A stop which switches it off gives no reason
        wrapper.stopAndDisable();
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.stopped, "the stop should stop the language server");
        processNode.setServerStatus(wrapper.getServerStatus());
        assertEquals("disabled", processNode.getDisplayName());
        assertEquals("[disabled]", serverNode.getStatusBadge(project));
        tooltip = serverNode.getToolTipText(project);
        assertTrue(tooltip, tooltip.contains("<b>Reason:</b> Server is disabled"));
        assertNull(wrapper.getStartedAt());
    }

    public void testEnableAndStartOnALanguageServerSwitchedOffWithoutAnInstanceStartsIt() {
        serverDefinition.failingConnections = 0;
        Project project = myFixture.getProject();
        // As after a stop, when the project is opened again
        serverDefinition.setEnabled(false, project);
        var serverNode = new LanguageServerTreeNode(serverDefinition, project);
        var treeModel = new DefaultTreeModel(serverNode);
        assertTrue(serverNode.isDisabled(project));
        assertEquals("[disabled]", serverNode.getStatusBadge(project));

        enableAndStart(treeModel, serverNode);

        assertTrue(serverDefinition.isEnabled(project));
        waitUntil(() -> LanguageServiceAccessor.getInstance(project).getStartedServers().stream()
                        .anyMatch(ls -> ls.getServerDefinition() == serverDefinition && ls.getServerStatus() == ServerStatus.started),
                "Enable and Start should start the language server, which has no open file");
    }

    /**
     * Runs Enable and Start of the LSP Consoles on the given node, as its context menu does.
     */
    private static void enableAndStart(@NotNull DefaultTreeModel treeModel, @NotNull DefaultMutableTreeNode node) {
        var tree = new Tree(treeModel);
        tree.setSelectionPath(new TreePath(node.getPath()));
        var action = new EnableAndStartServerAction();
        action.actionPerformed(TestActionEvent.createTestEvent(action,
                SimpleDataContext.getSimpleContext(PlatformDataKeys.CONTEXT_COMPONENT, tree)));
    }

    public void testOnlyTheRestartsWithinTheWindowCountSoALanguageServerWhichFailsNowAndThenStaysEnabled() {
        serverDefinition.failingConnections = Integer.MAX_VALUE;
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);
        wrapper.setRestartPauses(Duration.ZERO, Duration.ZERO);
        // A window which each restart has left by the next start, as for a language server which crashes once a day
        wrapper.setRestartWindow(Duration.ZERO);

        // More failed starts than it takes to disable a language server whose restarts all count
        int starts = wrapper.getMaxNumberOfRestartAttempts() + 5;
        waitUntil(() -> {
            wrapper.start();
            return serverDefinition.connectionCount.get() >= starts || !wrapper.isEnabled();
        }, "the language server should start " + starts + " times");

        assertTrue(wrapper.isEnabled());
        assertTrue(String.valueOf(wrapper.getNumberOfRestartAttempts()), wrapper.getNumberOfRestartAttempts() <= 1);
    }

    public void testStartDoesNotAbortRestartInFlight() {
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);

        // The first start fails: serverError is set.
        wrapper.start();
        waitUntil(() -> wrapper.getServerError() != null && wrapper.getServerStatus() == ServerStatus.stopped,
                "the first start should fail");
        assertEquals(1, serverDefinition.connectionCount.get());

        // The next start() launches a restart attempt which initializes slowly.
        serverDefinition.getServer().setTimeToProceedQueries(2000);
        wrapper.start();
        waitUntil(() -> serverDefinition.connectionCount.get() == 2, "the restart attempt should be launched");
        assertEquals(1, wrapper.getNumberOfRestartAttempts());

        // Further start() calls while the attempt is still initializing must not abort it and spawn new processes.
        for (int i = 0; i < 5; i++) {
            wrapper.start();
        }
        assertEquals(2, serverDefinition.connectionCount.get());
        assertEquals(1, wrapper.getNumberOfRestartAttempts());

        // The restart attempt completes.
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.started, "the restart attempt should start the server");
        assertNull(wrapper.getServerError());
        assertEquals(2, serverDefinition.connectionCount.get());
        assertEquals(1, wrapper.getNumberOfRestartAttempts());
        serverDefinition.getServer().setTimeToProceedQueries(0);

        wrapper.stop();
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.stopped, "the server should stop");
    }

    public void testAStartWhichFailsBeforeStartReturnsStopsTheServer() throws Exception {
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);

        // The first connection fails before start() has returned, as when the pooled thread which creates it fails
        // at once
        var initialized = runPooledThreadTasksHere(wrapper::getInitializedServer);
        waitUntil(() -> wrapper.getServerError() != null && wrapper.getServerStatus() == ServerStatus.stopped,
                "the failed start should stop the server");
        // The caller gets the error of the start, as from a start which fails later, not a NullPointerException from
        // the failure handler
        try {
            initialized.get(10, TimeUnit.SECONDS);
            fail("the request should fail as the start did");
        } catch (ExecutionException e) {
            assertSame(wrapper.getServerError(), e.getCause());
        }

        // The next start starts the server
        wrapper.start();
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.started, "the next start should start the server");
        assertNull(wrapper.getServerError());
        assertEquals(2, serverDefinition.connectionCount.get());

        wrapper.stop();
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.stopped, "the server should stop");
    }

    public void testAReplacedAttemptDoesNotInstallItsServerWhenItsInitializeReplyComes() {
        var definition = new ScriptedServerDefinition();
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), definition);
        Disposer.register(getTestRootDisposable(), wrapper);

        // The start task runs in this thread, so the first attempt has sent initialize when start() returns
        runPooledThreadTasksHere(() -> {
            wrapper.start();
            return null;
        });
        var first = definition.servers.get(0);
        assertTrue(first.initializeSent);

        // A stop replaces the first attempt, and a newer start sends the second attempt's initialize. The start chain's
        // stages run in this thread as the test answers it.
        wrapper.stop();
        runPooledThreadTasksHere(() -> {
            wrapper.start();
            return null;
        });
        var second = definition.servers.get(1);
        second.reply();
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertSame(second, wrapper.getLanguageServer());

        // The first attempt's reply comes after the stop replaced it
        first.reply();
        assertSame("the replaced attempt must not install its server", second, wrapper.getLanguageServer());
        assertEquals(ServerStatus.started, wrapper.getServerStatus());
        assertFalse("the replaced attempt must not send its server initialized", first.initialized);

        wrapper.stop();
    }

    public void testAConnectionQueuedBeforeAStopNeitherStartsTheServerAgainNorConnectsTheFile() {
        var definition = new ScriptedServerDefinition();
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), definition);
        Disposer.register(getTestRootDisposable(), wrapper);
        var file = myFixture.addFileToProject("queued.foo", "queued").getVirtualFile();

        // The server starts, with its start task in this thread and its initialize answered by the test
        runPooledThreadTasksHere(() -> {
            wrapper.start();
            return null;
        });
        definition.servers.get(0).reply();
        assertEquals(ServerStatus.started, wrapper.getServerStatus());

        // The connection of a file is queued, and a stop comes before it runs
        var queued = new ArrayList<Runnable>();
        wrapper.setConnectionExecutor(queued::add);
        var connected = wrapper.connect(file, new LanguageServerWrapper.LSPFileConnectionInfo(null, null, null, true));
        assertEquals(1, queued.size());
        wrapper.stop();

        // The connection runs after the stop
        queued.forEach(Runnable::run);
        assertTrue("the connection must end without waiting for a server", connected.isDone());
        assertNull(connected.join());
        assertEquals("the connection must not start the server again", 1, definition.servers.size());
        assertNull("the file must not be connected", wrapper.getOpenedDocument(wrapper.toUri(file), false));
    }

    public void testAStartThatAStopReplacesBeforeItsTaskRunsLeavesTheServerStopped() {
        serverDefinition.failingConnections = 0;
        var wrapper = new LanguageServerWrapper(myFixture.getProject(), serverDefinition);
        Disposer.register(getTestRootDisposable(), wrapper);

        // No pooled thread is free yet for the start task, and a stop replaces the start meanwhile
        List<Runnable> startTasks = new ArrayList<>();
        withPooledThreadTasks(startTasks::add, () -> {
            wrapper.start();
            return null;
        });
        assertEquals(1, startTasks.size());
        wrapper.stop();
        waitUntil(() -> wrapper.getServerStatus() == ServerStatus.stopped, "the stop should end");

        startTasks.forEach(Runnable::run);
        assertEquals("the start task that runs late must leave the status of the stop", ServerStatus.stopped,
                wrapper.getServerStatus());
        assertEquals("the start task that runs late must not connect to the language server", 0,
                serverDefinition.connectionCount.get());
    }

    /**
     * Calls the action, running each task which this thread gives {@link Application#executeOnPooledThread(Runnable)}
     * before that call returns, as if a pooled thread ran it at once. For the call, the application is replaced by a
     * proxy which delegates to it.
     */
    private static <T> T runPooledThreadTasksHere(Supplier<T> action) {
        return withPooledThreadTasks(Runnable::run, action);
    }

    /**
     * Calls the action, giving each task which this thread gives {@link Application#executeOnPooledThread(Runnable)}
     * to the given handler instead of a pooled thread. For the call, the application is replaced by a proxy which
     * delegates to it.
     */
    private static <T> T withPooledThreadTasks(Consumer<Runnable> handler, Supplier<T> action) {
        var application = ApplicationManager.getApplication();
        var thread = Thread.currentThread();
        var inline = new AtomicBoolean(true);
        var inlineApplication = (Application) Proxy.newProxyInstance(
                application.getClass().getClassLoader(),
                publicInterfaces(application.getClass()),
                (proxy, method, args) -> {
                    if (inline.get()
                            && Thread.currentThread() == thread
                            && method.getName().equals("executeOnPooledThread")
                            && method.getParameterTypes()[0] == Runnable.class) {
                        handler.accept((Runnable) args[0]);
                        return CompletableFuture.completedFuture(null);
                    }
                    try {
                        return method.invoke(application, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
        var restore = Disposer.newDisposable();
        ApplicationManager.setApplication(inlineApplication, restore);
        try {
            return action.get();
        } finally {
            inline.set(false);
            Disposer.dispose(restore);
        }
    }

    private static Class<?>[] publicInterfaces(Class<?> type) {
        var interfaces = new LinkedHashSet<Class<?>>();
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            for (Class<?> i : c.getInterfaces()) {
                if (Modifier.isPublic(i.getModifiers())) {
                    interfaces.add(i);
                }
            }
        }
        return interfaces.toArray(Class<?>[]::new);
    }

    private static void waitUntil(BooleanSupplier condition, String message) {
        long deadline = System.currentTimeMillis() + 10_000;
        while (!condition.getAsBoolean()) {
            if (System.currentTimeMillis() > deadline) {
                fail("Timeout: " + message);
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                fail("Interrupted: " + message);
            }
        }
    }

    /**
     * Server definition whose first connection fails to start, or as many as a test sets.
     */
    private static class FailingOnceServerDefinition extends MockLanguageServerDefinition {

        private final AtomicInteger connectionCount = new AtomicInteger();
        private volatile int failingConnections = 1;

        FailingOnceServerDefinition() {
            super("test-server-restart", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            if (connectionCount.incrementAndGet() <= failingConnections) {
                return new MockConnectionProvider(getServer()) {
                    @Override
                    public void start() throws CannotStartProcessException {
                        throw new CannotStartProcessException("Simulated start failure");
                    }
                };
            }
            return super.createConnectionProvider(project);
        }
    }

    /**
     * Server definition whose every connection is to a new {@link ScriptedServer}, in place of the process's server,
     * so that the test answers each attempt's initialize.
     */
    private static class ScriptedServerDefinition extends MockLanguageServerDefinition {

        private final List<ScriptedServer> servers = new CopyOnWriteArrayList<>();

        ScriptedServerDefinition() {
            super("test-server-scripted", false);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            return new LSPClientFeatures() {
                @Override
                public <S extends LanguageServer> @NotNull Launcher.Builder<S> createLauncherBuilder() {
                    return new Launcher.Builder<>() {
                        @Override
                        @SuppressWarnings("unchecked")
                        public Launcher<S> create() {
                            var server = new ScriptedServer();
                            servers.add(server);
                            return new Launcher<>() {
                                @Override
                                public Future<Void> startListening() {
                                    return new CompletableFuture<>();
                                }

                                @Override
                                public S getRemoteProxy() {
                                    return (S) server;
                                }

                                @Override
                                public RemoteEndpoint getRemoteEndpoint() {
                                    return null;
                                }
                            };
                        }
                    };
                }
            };
        }
    }

    /**
     * Language server whose initialize reply comes when the test calls {@link #reply()}, in the test's thread.
     */
    private static class ScriptedServer implements LanguageServer {

        private final CompletableFuture<InitializeResult> initializeResult = new CompletableFuture<>();
        private volatile boolean initializeSent;
        private volatile boolean initialized;

        void reply() {
            initializeResult.complete(new InitializeResult(new ServerCapabilities()));
        }

        @Override
        public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
            initializeSent = true;
            return initializeResult;
        }

        @Override
        public void initialized(InitializedParams params) {
            initialized = true;
        }

        @Override
        public CompletableFuture<Object> shutdown() {
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public void exit() {
        }

        @Override
        public TextDocumentService getTextDocumentService() {
            return MockLanguageServer.INSTANCE.getTextDocumentService();
        }

        @Override
        public WorkspaceService getWorkspaceService() {
            return MockLanguageServer.INSTANCE.getWorkspaceService();
        }
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        TestFixtureBuilder<IdeaProjectTestFixture> projectBuilder = IdeaTestFixtureFactory.getFixtureFactory().createFixtureBuilder(getName());
        myFixture = LSPTestFixtureFactory.getFixtureFactory().createCodeInsightFixture(projectBuilder.getFixture());
        myFixture.setUp();
        serverDefinition = new FailingOnceServerDefinition();
        List<ServerMappingSettings> mappings = List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.foo"), null));
        LanguageServersRegistry.getInstance().addServerDefinition(myFixture.getProject(), serverDefinition, mappings);
    }

    @Override
    protected void tearDown() throws Exception {
        serverDefinition.getServer().waitBeforeTearDown();
        LanguageServersRegistry.getInstance().removeServerDefinition(myFixture.getProject(), serverDefinition);
        try {
            myFixture.tearDown();
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            myFixture = null;
            super.tearDown();
        }
    }

}
