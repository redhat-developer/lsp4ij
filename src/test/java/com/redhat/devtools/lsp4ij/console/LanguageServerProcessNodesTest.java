/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.icons.AllIcons;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.wm.RegisterToolWindowTask;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.ui.content.ContentFactory;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServerManager;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeNode;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.actions.ShowErrorLogAction;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;
import org.eclipse.lsp4j.jsonrpc.services.GenericEndpoint;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.event.TreeModelEvent;
import javax.swing.event.TreeModelListener;
import javax.swing.tree.TreePath;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static com.redhat.devtools.lsp4ij.console.LSPConsoleToolWindowPanel.LANGUAGE_SERVERS_TOOL_WINDOW_ID;

/**
 * Tests the process nodes of the Language Servers view when one definition has several language server instances. A
 * process node shows the language server of its definition and root: one with the same root takes it over.
 */
public class LanguageServerProcessNodesTest extends LSPCodeInsightFixtureTestCase {

    // Only ends a hang: a wait whose condition is met returns at once
    private static final int TIMEOUT = 60;

    private static final String ID = "process-nodes-server";

    private Project project;
    private InstancesDefinition definition;
    private LSPConsoleToolWindowPanel panel;
    private LanguageServerExplorer explorer;
    private LanguageServerWrapper first;
    private LanguageServerWrapper second;

    public LanguageServerProcessNodesTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new InstancesDefinition();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.process-nodes"), "plaintext")));
        panel = new LSPConsoleToolWindowPanel(project);
        explorer = panel.getExplorer();
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server",
                () -> explorer.findNodeForServer(definition) != null, TIMEOUT);
        // The view loads the started language servers once the node exists, which must not move a selection later
        waitForTheConsolePanels();
        // The static methods of the panel find it through the tool window
        var toolWindow = ToolWindowManager.getInstance(project)
                .registerToolWindow(RegisterToolWindowTask.notClosable(LANGUAGE_SERVERS_TOOL_WINDOW_ID));
        toolWindow.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
        first = instance("a");
        second = instance("b");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var toolWindow = ToolWindowManager.getInstance(project).getToolWindow(LANGUAGE_SERVERS_TOOL_WINDOW_ID);
            if (toolWindow != null) {
                toolWindow.remove();
            }
            Disposer.dispose(panel);
            definition.setEnabled(true, project);
            for (var server : definition.servers) {
                server.waitBeforeTearDown();
            }
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        } finally {
            super.tearDown();
        }
    }

    public void testEachLanguageServerInstanceHasItsOwnProcessNode() {
        startBoth();

        assertEquals(2, serverNode().getChildCount());
        assertSame(first, processNode(first).getLanguageServer());
        assertSame(second, processNode(second).getLanguageServer());
    }

    public void testAProcessNodeShowsTheStatusOfItsLanguageServer() {
        first.updateStatus(ServerStatus.starting);
        second.updateStatus(ServerStatus.starting);
        first.updateStatus(ServerStatus.started);
        second.updateStatus(ServerStatus.stopped);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.started, processNode(first).getServerStatus());
        assertEquals(ServerStatus.stopped, processNode(second).getServerStatus());
    }

    public void testALanguageServerKeepsItsProcessNodeWhenItRestarts() {
        startBoth();
        var node = processNode(first);

        first.updateStatus(ServerStatus.stopped);
        first.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(2, serverNode().getChildCount());
        assertSame(node, processNode(first));
    }

    public void testTheTreeShowsTheProcessNodeOfALaterLanguageServer() {
        first.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        second.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        var tree = explorer.getTree();
        assertTrue(tree.getRowForPath(new TreePath(processNode(first).getPath())) >= 0);
        assertTrue(tree.getRowForPath(new TreePath(processNode(second).getPath())) >= 0);
    }

    public void testTwoLanguageServersThatStartAtOnceHaveOneRowEach() throws Exception {
        // Both nodes exist before the tree hears about the first one
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            first.updateStatus(ServerStatus.starting);
            second.updateStatus(ServerStatus.starting);
        }).get();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(1, rowsOf(processNode(first)));
        assertEquals(1, rowsOf(processNode(second)));
    }

    public void testAChangeBeforeTheTreeHearsOfANewProcessNodeFailsNothing() throws Exception {
        // The tree shows the node of the first instance
        ApplicationManager.getApplication().executeOnPooledThread(() -> first.updateStatus(ServerStatus.starting)).get();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(1, rowsOf(processNode(first)));

        // The node of the second instance goes after it in the model, and the tree hears of it later, on the EDT
        ApplicationManager.getApplication().executeOnPooledThread(() -> second.updateStatus(ServerStatus.starting)).get();
        // Meanwhile the first instance changes on the EDT, which refreshes the process nodes, as its disposal does: the
        // tree knows only one of them, and a change of the second one failed with an IndexOutOfBoundsException, which
        // the lifecycle manager logs as an error (#2381)
        var errors = new CopyOnWriteArrayList<LogRecord>();
        var handler = new Handler() {
            @Override
            public void publish(LogRecord logRecord) {
                if (logRecord.getLevel() == Level.SEVERE) {
                    errors.add(logRecord);
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        var logger = Logger.getLogger(LanguageServerLifecycleManager.class.getName());
        logger.addHandler(handler);
        try {
            first.updateStatus(ServerStatus.started);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        } finally {
            logger.removeHandler(handler);
        }
        assertEquals("The errors of the refresh: " + errors.stream().map(LogRecord::getThrown).toList(), List.of(), errors);

        assertEquals(1, rowsOf(processNode(first)));
        assertEquals(1, rowsOf(processNode(second)));
        assertEquals(ServerStatus.started, processNode(first).getServerStatus());
        assertEquals(ServerStatus.starting, processNode(second).getServerStatus());
    }

    public void testAProcessNodeShowsTheFolderOfItsInstance() {
        var withoutRoot = new LanguageServerWrapper(project, definition);
        Disposer.register(getTestRootDisposable(), withoutRoot);

        first.updateStatus(ServerStatus.starting);
        withoutRoot.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("a: starting", processNode(first).getDisplayName());
        assertEquals("starting", processNode(withoutRoot).getDisplayName());
    }

    public void testAProcessNodeShowsThePathOfItsRoot() throws Exception {
        // Two roots with the same name
        var a = instanceIn(myFixture.getTempDirFixture().findOrCreateDir("a/src"));
        var b = instanceIn(myFixture.getTempDirFixture().findOrCreateDir("b/src"));

        a.updateStatus(ServerStatus.starting);
        b.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        var labelOfA = processNode(a).getDisplayName();
        var labelOfB = processNode(b).getDisplayName();
        // A path of the system, relative to the project's directory or in full
        assertTrue(labelOfA, labelOfA.endsWith("a" + File.separator + "src: starting"));
        assertTrue(labelOfB, labelOfB.endsWith("b" + File.separator + "src: starting"));
    }

    public void testTheProcessNodesAreSortedByTheirRoot() {
        second.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        first.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertSame(processNode(first), serverNode().getChildAt(0));
        assertSame(processNode(second), serverNode().getChildAt(1));
    }

    public void testTheProcessNodeOfADisposedLanguageServerStaysWithItsLog() {
        startBoth();
        waitForTheConsolePanels();
        ServerMessageHandler.logMessage(second, new MessageParams(MessageType.Info, "Log of the second"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        var node = processNode(second);

        Disposer.dispose(second);
        waitForTheConsolePanels();

        assertEquals(2, serverNode().getChildCount());
        assertSame(node, processNode(second));
        assertEquals(ServerStatus.stopped, node.getServerStatus());
        assertTrue(panel.hasConsolePanel(node));
        assertEquals("Log of the second\n", logOf(second));
    }

    public void testALanguageServerDisposedWhileItStopsShowsThatItStopped() {
        startBoth();
        second.updateStatus(ServerStatus.stopping);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        // It reports no status for that: it was stopping already
        Disposer.dispose(second);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.stopped, processNode(second).getServerStatus());
    }

    public void testALanguageServerWithTheRootOfADisposedOneTakesItsProcessNodeOver() {
        startBoth();
        waitForTheConsolePanels();
        ServerMessageHandler.logMessage(second, new MessageParams(MessageType.Info, "Log of the second"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        var node = processNode(second);
        Disposer.dispose(second);
        waitForTheConsolePanels();

        var replacement = instance("b");
        replacement.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(2, serverNode().getChildCount());
        assertSame(node, processNode(replacement));
        assertSame(replacement, node.getLanguageServer());
        assertEquals(ServerStatus.starting, node.getServerStatus());
        assertEquals("Log of the second\n", logOf(replacement));
    }

    public void testALateStatusOfADisposedLanguageServerLeavesItsReplacementInTheNode() {
        startBoth();
        Disposer.dispose(second);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        var replacement = instance("b");
        replacement.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        second.updateStatus(ServerStatus.started);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        var node = processNode(replacement);
        assertSame(replacement, node.getLanguageServer());
        assertEquals(ServerStatus.starting, node.getServerStatus());
    }

    public void testAStatusStillOnItsWayDoesNotOutlastTheDisposalOfItsLanguageServer() throws Exception {
        // From a background thread, the status reaches the tree later, on the UI thread
        ApplicationManager.getApplication().executeOnPooledThread(() -> second.updateStatus(ServerStatus.starting)).get();

        Disposer.dispose(second);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.stopped, processNode(second).getServerStatus());
    }

    public void testADisposedLanguageServerWithoutAProcessNodeGetsNone() {
        Disposer.dispose(second);

        second.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertNull(serverNode().findProcessTreeNode(second));
    }

    public void testARemovedDefinitionGetsNoConsolePanelAgain() {
        startBoth();
        waitForTheConsolePanels();
        var serverNode = serverNode();
        var node = processNode(second);
        assertSame(node, selectedNode());

        // In the IDE, the accessor hears about the removal first, because the view opens later: the language servers
        // are disposed before the view removes the definition
        Disposer.dispose(first);
        Disposer.dispose(second);
        LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        waitForTheConsolePanels();

        assertNull(explorer.findNodeForServer(definition));
        assertFalse(panel.hasConsolePanel(serverNode));
        assertFalse(panel.hasConsolePanel(node));

        panel.showTrace(node, "A late trace");
        assertFalse(panel.hasConsolePanel(node));
        panel.showError(node, new IllegalStateException("A late error"));
        assertFalse(panel.hasConsolePanel(node));
    }

    public void testBothConsolesOfAProcessNodeGoWithItsDefinition() {
        startBoth();
        waitForTheConsolePanels();
        var traces = (ConsoleViewImpl) panel.getTracesConsoleView(processNode(second));
        var logs = (ConsoleViewImpl) panel.getLogsConsoleView(processNode(second));
        assertNotNull(traces.getEditor());
        assertNotNull(logs.getEditor());

        Disposer.dispose(first);
        Disposer.dispose(second);
        LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        waitForTheConsolePanels();

        assertNull(traces.getEditor());
        assertNull(logs.getEditor());
    }

    public void testTheNodeOfAnInstallationWithoutAnInstanceStaysWithItsLog() {
        // An installation without an instance gets a language server without a root, which is never started
        var installation = new LanguageServerWrapper(project, definition);
        Disposer.register(getTestRootDisposable(), installation);
        installation.updateStatus(ServerStatus.installing);
        waitForTheConsolePanels();
        var node = processNode(installation);
        panel.showTrace(node, "Output of the installer\n");
        installation.updateStatus(ServerStatus.installed);

        Disposer.dispose(installation);
        waitForTheConsolePanels();

        assertSame(node, serverNode().findProcessTreeNode((WorkspaceFolder) null));
        assertTrue(textOf(panel.getTracesConsoleView(node)).contains("Output of the installer"));

        // The next installation takes the node over
        var next = new LanguageServerWrapper(project, definition);
        Disposer.register(getTestRootDisposable(), next);
        next.updateStatus(ServerStatus.installing);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertSame(next, node.getLanguageServer());
        assertEquals(1, serverNode().getChildCount());
    }

    public void testStoppingOneInstanceLeavesTheOthersOn() {
        startBoth();

        first.stopAndDisable();

        PlatformTestUtil.waitWithEventsDispatching("The stopped instance must show that it is off",
                () -> "a: disabled".equals(processNode(first).getDisplayName()), TIMEOUT);
        assertEquals("b: starting", processNode(second).getDisplayName());
        assertNotSame(AllIcons.Actions.Cancel, processNode(second).getIcon());

        // Their Info tabs (#3066)
        var infoOfFirst = panel.getInfoPanel(processNode(first)).getInfo();
        assertEquals("Disabled", infoOfFirst.state());
        assertTrue(infoOfFirst.name(), infoOfFirst.name().endsWith(" · a"));
        assertEquals(List.of(EnableAndStartServerAction.ACTION_ID), infoOfFirst.actions());
        assertEquals("Starting", panel.getInfoPanel(processNode(second)).getInfo().state());
        var processes = panel.getInfoPanel(serverNode()).getInfo().processes();
        assertEquals(List.of("a: Disabled", "b: Starting"),
                processes.stream().map(process -> process.name() + ": " + process.state()).toList());
    }

    public void testASwitchedOffDefinitionShowsOnAllItsInstances() {
        startBoth();

        definition.setEnabled(false, project);
        // A status of any instance shows it on all of them
        first.updateStatus(ServerStatus.stopped);

        PlatformTestUtil.waitWithEventsDispatching("The other instance must show that its definition is off",
                () -> "b: disabled".equals(processNode(second).getDisplayName()), TIMEOUT);
        assertEquals(AllIcons.Actions.Cancel, processNode(second).getIcon());
    }

    public void testTheViewShowsTheLanguageServersStartedBeforeItOpened() {
        var manager = LanguageServerManager.getInstance(project);
        var options = new LanguageServerManager.StartOptions().setForceStart(true);
        manager.start(ID, root("a"), options);
        manager.start(ID, root("b"), options);
        PlatformTestUtil.waitWithEventsDispatching("Both instances must start",
                () -> manager.getServerStatus(ID, root("a")) == ServerStatus.started
                        && manager.getServerStatus(ID, root("b")) == ServerStatus.started, TIMEOUT);
        manager.stop(ID, root("b"), new LanguageServerManager.StopOptions().setWillDisable(false));
        PlatformTestUtil.waitWithEventsDispatching("The instance b must stop",
                () -> manager.getServerStatus(ID, root("b")) == ServerStatus.stopped, TIMEOUT);

        var laterPanel = new LSPConsoleToolWindowPanel(project);
        try {
            var laterExplorer = laterPanel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The view must show both instances", () -> {
                var node = laterExplorer.findNodeForServer(definition);
                return node != null && node.getChildCount() == 2;
            }, TIMEOUT);
            var node = laterExplorer.findNodeForServer(definition);
            assertEquals(ServerStatus.started, node.findProcessTreeNode(root("a")).getServerStatus());
            assertEquals(ServerStatus.stopped, node.findProcessTreeNode(root("b")).getServerStatus());
        } finally {
            Disposer.dispose(laterPanel);
        }
    }

    public void testAnInstanceThatReplacesAnotherWithItsRootKeepsItsTracesAndLogs() throws Exception {
        var instance = instanceOf(file("a/one.process-nodes"));
        PlatformTestUtil.waitWithEventsDispatching("The view must show the instance",
                () -> processNodeOrNull(instance) != null && processNode(instance).getServerStatus() == ServerStatus.started, TIMEOUT);
        waitForTheConsolePanels();
        var node = processNode(instance);
        ServerMessageHandler.logMessage(instance, new MessageParams(MessageType.Info, "Log of the replaced instance"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        fireStrategyChanged();
        var replacement = instanceOf(file("a/two.process-nodes"));
        PlatformTestUtil.waitWithEventsDispatching("The replaced instance must be disposed", instance::isDisposed, TIMEOUT);
        PlatformTestUtil.waitWithEventsDispatching("The replacement must take the node over",
                () -> node.getLanguageServer() == replacement && node.getServerStatus() == ServerStatus.started, TIMEOUT);

        assertNotSame(instance, replacement);
        assertEquals(1, serverNode().getChildCount());
        assertTrue(logOf(replacement).contains("Log of the replaced instance"));
    }

    public void testALanguageServerWithTheRootOfARunningInstanceLeavesItsNode() throws Exception {
        var instance = instanceOf(file("a/one.process-nodes"));
        PlatformTestUtil.waitWithEventsDispatching("The view must show the instance",
                () -> processNodeOrNull(instance) != null && processNode(instance).getServerStatus() == ServerStatus.started, TIMEOUT);

        // As an instance that was replaced but not disposed yet, whose status comes late
        var replaced = LanguageServerWrapper.forInstanceRoot(project, definition, instance.getInstanceRoot());
        Disposer.register(getTestRootDisposable(), replaced);
        replaced.updateStatus(ServerStatus.stopping);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        var node = processNode(instance);
        assertSame(instance, node.getLanguageServer());
        assertEquals(ServerStatus.started, node.getServerStatus());
    }

    public void testATraceGoesToTheProcessNodeOfItsLanguageServer() {
        startBoth();
        var settings = ProjectLanguageServerSettings.getInstance(project);
        settings.updateSettings(definition.getId(),
                new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.verbose));
        try {
            var message = new NotificationMessage();
            message.setMethod("test/traceOfTheSecond");
            var consumer = new StreamMessageConsumer(new ByteArrayOutputStream(), new MessageJsonHandler(Map.of()));

            LanguageServerLifecycleManager.getInstance(project).logLSPMessage(message, consumer, second);

            PlatformTestUtil.waitWithEventsDispatching("The trace must reach the second language server",
                    () -> textOf(panel.getTracesConsoleView(processNode(second))).contains("test/traceOfTheSecond"), TIMEOUT);
            assertEquals("", textOf(panel.getTracesConsoleView(processNode(first))));
        } finally {
            settings.updateSettings(definition.getId(),
                    new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.off));
        }
    }

    public void testAnErrorGoesToTheProcessNodeOfItsLanguageServer() {
        startBoth();

        LanguageServerLifecycleManager.getInstance(project).onError(second, new Exception("Error of the second"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertTrue(textOf(panel.getErrorsConsoleView(processNode(second))).contains("Error of the second"));
        assertEquals("The exception is no trace (#2921)", "", textOf(panel.getTracesConsoleView(processNode(second))));
        assertEquals("", textOf(panel.getErrorsConsoleView(processNode(first))));
    }

    public void testALogGoesToTheProcessNodeOfItsLanguageServer() {
        startBoth();

        ServerMessageHandler.logMessage(second, new MessageParams(MessageType.Info, "Log of the second"));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("", logOf(first));
        assertEquals("Log of the second\n", logOf(second));
    }

    public void testTheTabsOfAProcessNodeShowHowManyTracesLogsAndErrorsTheyGot() {
        startBoth();
        var node = processNode(second);
        assertEquals(List.of("Info", "LSP Trace", "Server Log", "Errors"), panel.getTabTitles(node));
        var settings = ProjectLanguageServerSettings.getInstance(project);
        settings.updateSettings(definition.getId(),
                new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.verbose));
        try {
            var notification = new NotificationMessage();
            notification.setMethod("test/notification");
            var errorResponse = new ResponseMessage();
            errorResponse.setId("1");
            errorResponse.setError(new ResponseError(ResponseErrorCode.MethodNotFound, "Unhandled method test/request", null));
            var received = new RemoteEndpoint(message -> {}, new GenericEndpoint(new Object()));
            var lifecycleManager = LanguageServerLifecycleManager.getInstance(project);

            // The answer to a cancelled request is no error: requests are cancelled all the time while the user types
            var cancelledResponse = new ResponseMessage();
            cancelledResponse.setId("2");
            cancelledResponse.setError(new ResponseError(ResponseErrorCode.RequestCancelled, "The request was cancelled", null));

            lifecycleManager.logLSPMessage(notification, received, second);
            lifecycleManager.logLSPMessage(errorResponse, received, second);
            lifecycleManager.logLSPMessage(cancelledResponse, received, second);

            PlatformTestUtil.waitWithEventsDispatching("The tabs must count the traces and the error among them",
                    () -> panel.getTabTitles(node).equals(List.of("Info", "LSP Trace (3)", "Server Log", "Errors (1)")),
                    TIMEOUT);
            String errors = textOf(panel.getErrorsConsoleView(node));
            assertTrue(errors, errors.contains("Unhandled method test/request"));
            assertFalse(errors, errors.contains("test/notification"));
            assertFalse(errors, errors.contains("The request was cancelled"));
        } finally {
            settings.updateSettings(definition.getId(),
                    new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.off));
        }

        ServerMessageHandler.logMessage(second, new MessageParams(MessageType.Info, "An info of the second"));
        ServerMessageHandler.logMessage(second, new MessageParams(MessageType.Error, "An error of the second"));
        LanguageServerLifecycleManager.getInstance(project).onError(second, new Exception("An exception of the second"));
        // A language server which talks LSP over its standard output logs everything to its standard error
        ServerMessageHandler.logStandardError(second, "A line of the standard error of the second");

        PlatformTestUtil.waitWithEventsDispatching("The tabs must count the logs, the error log and the exception",
                () -> panel.getTabTitles(node).equals(List.of("Info", "LSP Trace (3)", "Server Log (3)", "Errors (3)")),
                TIMEOUT);
        String errors = textOf(panel.getErrorsConsoleView(node));
        assertTrue(errors, errors.contains("An error of the second"));
        assertTrue(errors, errors.contains("An exception of the second"));
        assertFalse(errors, errors.contains("An info of the second"));
        assertFalse(errors, errors.contains("A line of the standard error of the second"));
        assertTrue(logOf(second).contains("A line of the standard error of the second"));
        assertEquals(List.of("Info", "LSP Trace", "Server Log", "Errors"), panel.getTabTitles(processNode(first)));

        // Clearing a tab sets its number back to 0. The console clears its text later than the title changes
        panel.getErrorsConsoleView(node).clear();
        PlatformTestUtil.waitWithEventsDispatching("Clear must empty the tab Errors and set its number back to 0",
                () -> panel.getTabTitles(node).equals(List.of("Info", "LSP Trace (3)", "Server Log (3)", "Errors"))
                        && textOf(panel.getErrorsConsoleView(node)).isEmpty(), TIMEOUT);
    }

    public void testALanguageClientLogsToTheProcessNodeOfItsLanguageServer() {
        startBoth();
        var client = definition.createLanguageClient(project);
        try {
            client.setServerWrapper(second);

            client.logMessage(new MessageParams(MessageType.Info, "Log of the second"));

            PlatformTestUtil.waitWithEventsDispatching("The log must reach the second language server",
                    () -> logOf(second).contains("Log of the second"), TIMEOUT);
            assertEquals("", logOf(first));
        } finally {
            client.dispose();
        }
    }

    public void testTheLogTabOfAnInstanceSelectsItsProcessNode() {
        startBoth();

        LSPConsoleToolWindowPanel.selectLogTab(definition, first.getInstanceRoot(), project);
        assertSame(processNode(first), selectedNode());

        LSPConsoleToolWindowPanel.selectLogTab(definition, second.getInstanceRoot(), project);
        assertSame(processNode(second), selectedNode());
    }

    public void testTheLogTabOfALanguageServerWhichCouldNotStartIsTheTabErrors() {
        startBoth();
        // Its process never ran, so that it wrote no log
        LanguageServerLifecycleManager.getInstance(project).onError(second, new Exception("Cannot run program"));
        waitForTabTitles(second, "Info", "LSP Trace", "Server Log", "Errors (1)");

        LSPConsoleToolWindowPanel.selectLogTab(definition, second.getInstanceRoot(), project);
        assertEquals("Errors (1)", panel.getSelectedTabTitle(processNode(second)));

        // The log says more once there is one
        ServerMessageHandler.logStandardError(second, "A line of the standard error of the second");
        waitForTabTitles(second, "Info", "LSP Trace", "Server Log (1)", "Errors (1)");
        LSPConsoleToolWindowPanel.selectLogTab(definition, second.getInstanceRoot(), project);
        assertEquals("Server Log (1)", panel.getSelectedTabTitle(processNode(second)));

        // Without a log and an error, it is the empty log
        LSPConsoleToolWindowPanel.selectLogTab(definition, first.getInstanceRoot(), project);
        assertEquals("Server Log", panel.getSelectedTabTitle(processNode(first)));
    }

    public void testTheLogFromBeforeTheLastStartDoesNotHideItsError() {
        startBoth();
        ServerMessageHandler.logStandardError(second, "A line of the start which succeeded");
        waitForTabTitles(second, "Info", "LSP Trace", "Server Log (1)", "Errors");
        second.updateStatus(ServerStatus.started);

        // Started again by the user, once its command is gone
        second.updateStatus(ServerStatus.stopped);
        second.updateStatus(ServerStatus.starting);
        LanguageServerLifecycleManager.getInstance(project).onError(second, new Exception("Cannot run program"));
        waitForTabTitles(second, "Info", "LSP Trace", "Server Log (1)", "Errors (1)");

        LSPConsoleToolWindowPanel.selectLogTab(definition, second.getInstanceRoot(), project);
        assertEquals("Errors (1)", panel.getSelectedTabTitle(processNode(second)));
    }

    public void testTheLogOfAFailedStartStaysTheOneToShowWhileLSP4IJTriesAgain() {
        startBoth();
        ServerMessageHandler.logStandardError(second, "The reason, which the language server wrote itself");
        second.setServerError(new LanguageServerException("The start failed"));
        LanguageServerLifecycleManager.getInstance(project).onError(second, second.getServerError());
        waitForTabTitles(second, "Info", "LSP Trace", "Server Log (1)", "Errors (1)");

        // LSP4IJ tries again by itself, with the error of the failed start
        second.updateStatus(ServerStatus.stopped);
        second.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        LSPConsoleToolWindowPanel.selectLogTab(definition, second.getInstanceRoot(), project);
        assertEquals("Server Log (1)", panel.getSelectedTabTitle(processNode(second)));
    }

    public void testALanguageServerWhichRunsIsShownWithTheTabAsItIs() {
        startBoth();

        LSPConsoleToolWindowPanel.showServer(definition, first.getInstanceRoot(), project, false);
        assertSame(processNode(first), selectedNode());
        assertEquals("Info", panel.getSelectedTabTitle(processNode(first)));

        LSPConsoleToolWindowPanel.showServer(definition, second.getInstanceRoot(), project, false);
        assertSame(processNode(second), selectedNode());
    }

    public void testALanguageServerWithoutAProcessIsSelectedByItsDefinition() {
        explorer.getTree().clearSelection();

        // As one which went before the tool window opened: neither has a node
        LSPConsoleToolWindowPanel.showServer(definition, first.getInstanceRoot(), project, true);
        assertSame(serverNode(), selectedNode());

        explorer.getTree().clearSelection();
        LSPConsoleToolWindowPanel.showServer(definition, first.getInstanceRoot(), project, false);
        assertSame(serverNode(), selectedNode());
    }

    public void testTheConsoleWhichShowsIsTheOneOfTheLastSelection() {
        startBoth();
        waitForTheConsolePanels();

        // Each selection shows its console from the background, where the earlier one can be the later one to end
        for (int i = 0; i < 200; i++) {
            var last = i % 2 == 0 ? second : first;
            explorer.selectAndExpand(processNode(last == first ? second : first));
            explorer.selectAndExpand(serverNode());
            explorer.selectAndExpand(processNode(last));
            waitForTheConsolePanels();
            assertSame("Selection " + i, processNode(last), panel.getShownNode());
        }
    }

    private void waitForTabTitles(@NotNull LanguageServerWrapper languageServer, @NotNull String... titles) {
        PlatformTestUtil.waitWithEventsDispatching("The titles of the tabs must be " + List.of(titles),
                () -> panel.getTabTitles(processNode(languageServer)).equals(List.of(titles)), TIMEOUT);
    }

    public void testShowLogsInAnErrorNotificationSelectsTheProcessNodeOfItsLanguageServer() {
        startBoth();
        var notification = CancellationSupport.showNotificationError(second, "Test", new Exception("Error of the second"));
        try {
            var action = ContainerUtil.find(notification.getActions(), a -> a instanceof ShowErrorLogAction);
            assertNotNull(action);

            action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));

            assertSame(processNode(second), selectedNode());
        } finally {
            notification.expire();
        }
    }

    public void testShowLogsSelectsTheProcessNodeOfTheInstanceThatReplacedItsLanguageServer() {
        startBoth();
        var notification = CancellationSupport.showNotificationError(second, "Test", new Exception("Error of the second"));
        try {
            var action = ContainerUtil.find(notification.getActions(), a -> a instanceof ShowErrorLogAction);
            assertNotNull(action);
            Disposer.dispose(second);
            var replacement = instance("b");
            replacement.updateStatus(ServerStatus.starting);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            explorer.selectAndExpand(processNode(first));

            action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));

            assertSame(processNode(replacement), selectedNode());
        } finally {
            notification.expire();
        }
    }

    public void testTheErrorNotificationOfAnInstanceNamesIt() {
        var notification = CancellationSupport.showNotificationError(second, "Test", new Exception("Error of the second"));
        try {
            assertEquals(definition.getDisplayName() + " (language server, b)", notification.getTitle());
        } finally {
            notification.expire();
        }
    }

    public void testADisposedLanguageServerExpiresItsCannotStartNotification() {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        project.getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                notifications.add(notification);
            }
        });
        // The failed start shows its notification, keeps it, and then reports its error. A dispose before it keeps the
        // notification is the case of testACannotStartNotificationShownWhileItsLanguageServerIsDisposedExpires
        List<LanguageServerWrapper> failed = new CopyOnWriteArrayList<>();
        var lifecycleManager = LanguageServerLifecycleManager.getInstance(project);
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
                failed.add(languageServer);
            }

            @Override
            public void dispose() {
            }
        };
        lifecycleManager.addLanguageServerLifecycleListener(listener);
        try {
            definition.cannotStart = true;
            var failing = instance("c");
            failing.restart();
            PlatformTestUtil.waitWithEventsDispatching(
                    "The start must fail with a notification, which its language server keeps",
                    () -> failed.contains(failing)
                            && ContainerUtil.exists(notifications, n -> "Cannot start server".equals(n.getSubtitle())),
                    TIMEOUT);
            var notification = ContainerUtil.find(notifications, n -> "Cannot start server".equals(n.getSubtitle()));
            assertFalse(notification.isExpired());

            Disposer.dispose(failing);

            assertTrue("The dispose must expire the notification", notification.isExpired());
        } finally {
            lifecycleManager.removeLanguageServerLifecycleListener(listener);
        }
    }

    public void testACannotStartNotificationShownWhileItsLanguageServerIsDisposedExpires() {
        List<Notification> notifications = new CopyOnWriteArrayList<>();
        definition.cannotStart = true;
        var failing = instance("c");
        project.getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if ("Cannot start server".equals(notification.getSubtitle())) {
                    notifications.add(notification);
                    // As the notification is shown, before its language server has it
                    Disposer.dispose(failing);
                }
            }
        });

        failing.restart();

        PlatformTestUtil.waitWithEventsDispatching("The start must fail with a notification",
                () -> !notifications.isEmpty() && failing.isDisposed(), TIMEOUT);
        PlatformTestUtil.waitWithEventsDispatching("The notification must expire",
                () -> notifications.get(0).isExpired(), TIMEOUT);
    }

    public void testShowLogsForADefinitionSelectsItsFirstProcessNode() {
        startBoth();
        var action = new ShowErrorLogAction(definition, project);

        action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));

        assertSame(processNode(first), selectedNode());
    }

    public void testABuiltPluginStillFindsRemoveConsolePanelForAServerNode() throws Exception {
        assertNotNull(LanguageServerExplorer.class.getMethod("removeConsolePanel", LanguageServerTreeNode.class));
        assertNotNull(LSPConsoleToolWindowPanel.class.getMethod("removeConsolePanel", LanguageServerTreeNode.class));
    }

    public void testALanguageServerCanStillBeCreatedWithANullInitialPath() {
        var languageServer = new LanguageServerWrapper(project, definition, null);
        Disposer.register(getTestRootDisposable(), languageServer);

        assertNull(languageServer.getInstanceRoot());
    }

    public void testTheLogOfADefinitionGoesToItsFirstProcessNode() {
        startBoth();

        ServerMessageHandler.logMessage(definition, new MessageParams(MessageType.Info, "Log of the definition"), project);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals("Log of the definition\n", logOf(first));
        assertEquals("", logOf(second));
    }

    public void testTheLogTabOfADefinitionSelectsItsFirstProcessNode() {
        startBoth();

        LSPConsoleToolWindowPanel.selectLogTab(definition, project);

        assertSame(processNode(first), selectedNode());
    }

    private static void waitForTheConsolePanels() {
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private void startBoth() {
        first.updateStatus(ServerStatus.starting);
        second.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private void fireStrategyChanged() {
        LanguageServersRegistry.getInstance().handleChangeEvent(new LanguageServerDefinitionListener.LanguageServerChangedEvent(
                LanguageServerDefinitionListener.LanguageServerDefinitionEvent.UpdatedBy.USER, project, definition,
                false, false, false, false, false, false, false, false, true));
    }

    private @NotNull LanguageServerWrapper instance(@NotNull String name) {
        var instance = LanguageServerWrapper.forInstanceRoot(project, definition, root(name));
        Disposer.register(getTestRootDisposable(), instance);
        return instance;
    }

    private @NotNull LanguageServerWrapper instanceIn(@NotNull VirtualFile directory) {
        var instance = LanguageServerWrapper.forInstanceRoot(project, definition,
                new WorkspaceFolder(LSPIJUtils.toUriAsString(directory), directory.getName()));
        Disposer.register(getTestRootDisposable(), instance);
        return instance;
    }

    private static @NotNull WorkspaceFolder root(@NotNull String name) {
        return new WorkspaceFolder("file:///" + name, name);
    }

    private @NotNull PsiFile file(@NotNull String path) {
        return myFixture.addFileToProject(path, "text");
    }

    private @NotNull LanguageServerWrapper instanceOf(@NotNull PsiFile file) throws Exception {
        CompletableFuture<List<LanguageServerItem>> servers = LanguageServiceAccessor.getInstance(project)
                .getLanguageServers(file, null, null);
        PlatformTestUtil.waitWithEventsDispatching("The language servers must answer", servers::isDone, TIMEOUT);
        assertEquals(1, servers.get().size());
        return servers.get().get(0).getServerWrapper();
    }

    private @NotNull String logOf(@NotNull LanguageServerWrapper languageServer) {
        return textOf(panel.getLogsConsoleView(processNode(languageServer)));
    }

    private static @NotNull String textOf(ConsoleView view) {
        assertNotNull(view);
        var console = (ConsoleViewImpl) view;
        console.flushDeferredText();
        return console.getText();
    }

    private int rowsOf(@NotNull LanguageServerProcessTreeNode node) {
        var tree = explorer.getTree();
        int rows = 0;
        for (int row = 0; row < tree.getRowCount(); row++) {
            if (tree.getPathForRow(row).getLastPathComponent() == node) {
                rows++;
            }
        }
        return rows;
    }

    private Object selectedNode() {
        return explorer.getTree().getSelectionPath().getLastPathComponent();
    }

    private @NotNull LanguageServerTreeNode serverNode() {
        var serverNode = explorer.findNodeForServer(definition);
        assertNotNull(serverNode);
        return serverNode;
    }

    private @Nullable LanguageServerProcessTreeNode processNodeOrNull(@NotNull LanguageServerWrapper languageServer) {
        var serverNode = explorer.findNodeForServer(definition);
        return serverNode != null ? serverNode.findProcessTreeNode(languageServer) : null;
    }

    private @NotNull LanguageServerProcessTreeNode processNode(@NotNull LanguageServerWrapper languageServer) {
        var node = processNodeOrNull(languageServer);
        assertNotNull(node);
        return node;
    }

    public void testAStatusThatFollowsAnotherAtOnceOnAnotherThreadIsNotLost() throws Exception {
        first.updateStatus(ServerStatus.stopped);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals(ServerStatus.stopped, processNode(first).getServerStatus());

        // As the stop of an installation from the Installer tab, of a language server that is stopped already: with
        // nothing to shut down, stopping and stopped come at once, from another thread, before the EDT gives the node
        // the first one (#1335)
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            first.updateStatus(ServerStatus.stopping);
            first.updateStatus(ServerStatus.stopped);
        }).get(TIMEOUT, TimeUnit.SECONDS);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        assertEquals(ServerStatus.stopped, processNode(first).getServerStatus());
    }

    public void testParentNodeStatusSingleInstance() {
        first.updateStatus(ServerStatus.started);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[started]", serverNode().getStatusBadge(project));

        first.updateStatus(ServerStatus.stopped);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[stopped]", serverNode().getStatusBadge(project));
    }

    public void testParentNodeStatusMixedInstances() {
        first.updateStatus(ServerStatus.started);
        second.updateStatus(ServerStatus.started);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[started]", serverNode().getStatusBadge(project));

        second.updateStatus(ServerStatus.stopped);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[1/2 started]", serverNode().getStatusBadge(project));
    }

    public void testParentNodeEmptyInstances() {
        var emptyDefinition = new InstancesDefinition();
        var emptyNode = new LanguageServerTreeNode(emptyDefinition, project);
        assertNull(emptyNode.getStatusBadge(project));
        assertNull(emptyNode.getStatusBadge());

        emptyDefinition.setEnabled(false, project);
        assertEquals("[disabled]", emptyNode.getStatusBadge(project));
        assertEquals("[disabled]", emptyNode.getStatusBadge());
    }

    public void testParentNodeDisabledWhenDefinitionDisabled() {
        startBoth();
        definition.setEnabled(false, project);
        assertEquals("[disabled]", serverNode().getStatusBadge(project));
    }

    public void testProcessNodeSecondaryText() {
        first.start();
        PlatformTestUtil.waitWithEventsDispatching("first must start", () -> first.getServerStatus() == ServerStatus.started, TIMEOUT);
        try {
            var node = processNode(first);
            assertNull(node.getSecondaryText());
        } finally {
            first.stop();
            PlatformTestUtil.waitWithEventsDispatching("first must stop", () -> first.getServerStatus() == ServerStatus.stopped, TIMEOUT);
        }
    }

    public void testParentAndProcessTooltips() {
        startBoth();
        String parentTooltip = serverNode().getToolTipText(project);
        assertNotNull(parentTooltip);
        assertTrue(parentTooltip.contains("Language Server:"));
        assertTrue(parentTooltip.contains("Status:"));
        assertTrue(parentTooltip.contains("Instances:"));

        String processTooltip = processNode(first).getToolTipText();
        assertNotNull(processTooltip);
        assertTrue(processTooltip.contains("Status:"));
        assertTrue(processTooltip.contains("Instance:"));
    }

    public void testParentNodeStatusMixedStartedAndCrashedInstances() {
        first.updateStatus(ServerStatus.started);
        second.updateStatus(ServerStatus.started);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[started]", serverNode().getStatusBadge(project));

        // Crash the second instance
        second.setServerError(new CannotStartProcessException("Simulated crash"));
        second.updateStatus(ServerStatus.stopped);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[1/2 started]", serverNode().getStatusBadge(project));

        // Crash the first instance too
        first.setServerError(new CannotStartProcessException("Simulated crash 1"));
        first.updateStatus(ServerStatus.stopped);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        assertEquals("[2/2 crashed]", serverNode().getStatusBadge(project));
    }

    public void testParentNodeDisabledWithZeroInstances() {
        var emptyDefinition = new InstancesDefinition();
        var emptyNode = new LanguageServerTreeNode(emptyDefinition, project);
        emptyDefinition.setEnabled(false, project);
        assertEquals("[disabled]", emptyNode.getStatusBadge(project));
        assertEquals("[disabled]", emptyNode.getStatusBadge());
    }

    public void testTooltipHtmlEscaping() {
        startBoth();
        second.setServerError(new CannotStartProcessException("<script>alert('xss')</script> & \"foo\""));
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        String parentTooltip = serverNode().getToolTipText(project);
        assertNotNull(parentTooltip);
        assertFalse(parentTooltip.contains("<script>"));
        assertTrue(parentTooltip.contains("&lt;script&gt;"));
        assertTrue(parentTooltip.contains("&amp;"));

        String processTooltip = processNode(second).getToolTipText();
        assertNotNull(processTooltip);
        assertFalse(processTooltip.contains("<script>"));
        assertTrue(processTooltip.contains("&lt;script&gt;"));
        assertTrue(processTooltip.contains("&amp;"));
    }

    public void testTreeRepaintsWhenPendingStopStartsAndEndsWithoutChangingServerStatus() throws Exception {
        first.updateStatus(ServerStatus.started);
        second.updateStatus(ServerStatus.started);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();

        Instant now = Instant.parse("2026-11-29T10:15:00Z");
        first.setClock(Clock.fixed(now, ZoneOffset.UTC));
        second.setClock(Clock.fixed(now, ZoneOffset.UTC));

        List<Object> changedNodes = new CopyOnWriteArrayList<>();
        TreeModelListener modelListener = new TreeModelListener() {
            @Override
            public void treeNodesChanged(TreeModelEvent e) {
                if (e.getChildren() != null) {
                    changedNodes.addAll(List.of(e.getChildren()));
                } else if (e.getTreePath() != null) {
                    changedNodes.add(e.getTreePath().getLastPathComponent());
                }
            }

            @Override
            public void treeNodesInserted(TreeModelEvent e) {
            }

            @Override
            public void treeNodesRemoved(TreeModelEvent e) {
            }

            @Override
            public void treeStructureChanged(TreeModelEvent e) {
            }
        };
        explorer.getTreeModel().addTreeModelListener(modelListener);
        var startStopTimer = LanguageServerWrapper.class.getDeclaredMethod("startStopTimer");
        startStopTimer.setAccessible(true);
        var removeStopTimer = LanguageServerWrapper.class.getDeclaredMethod("removeStopTimer");
        removeStopTimer.setAccessible(true);
        try {
            changedNodes.clear();
            startStopTimer.invoke(first);
            PlatformTestUtil.waitWithEventsDispatching("Tree must repaint when pending stop starts",
                    () -> changedNodes.contains(processNode(first)) && changedNodes.contains(serverNode()), TIMEOUT);

            assertEquals(ServerStatus.started, first.getServerStatus());
            assertEquals(ServerStatus.started, processNode(first).getServerStatus());
            assertEquals("idle, stops after 5 s at 10:15", processNode(first).getPendingStopText());
            // second is still active, so parent serverNode must not display misleading stop info
            assertNull(serverNode().getPendingStopText(project));

            changedNodes.clear();
            startStopTimer.invoke(second);
            PlatformTestUtil.waitWithEventsDispatching("Tree must repaint when second pending stop starts",
                    () -> changedNodes.contains(processNode(second)) && changedNodes.contains(serverNode()), TIMEOUT);
            assertEquals("idle, stops after 5 s at 10:15", serverNode().getPendingStopText(project));

            changedNodes.clear();
            removeStopTimer.invoke(first);
            PlatformTestUtil.waitWithEventsDispatching("Tree must repaint when pending stop is cancelled",
                    () -> changedNodes.contains(processNode(first)) && changedNodes.contains(serverNode()), TIMEOUT);
            assertNull(processNode(first).getPendingStopText());
            assertNull(serverNode().getPendingStopText(project));
        } finally {
            explorer.getTreeModel().removeTreeModelListener(modelListener);
            removeStopTimer.invoke(first);
            removeStopTimer.invoke(second);
        }
    }

    /**
     * The folder of a file named a, b or c is the root of its instance.
     */
    private static final class FolderStrategy implements WorkspaceFolderStrategy {

        @Override
        public boolean hasServerInstances() {
            return true;
        }

        @Override
        public boolean sendAllFoldersOnInitialization() {
            return true;
        }

        @Override
        public @NotNull List<WorkspaceFolder> getWorkspaceFolders(@NotNull Project project,
                                                                  @NotNull FileUriSupport fileUriSupport) {
            return new ArrayList<>();
        }

        @Override
        public @Nullable WorkspaceFolder getWorkspaceFolderForFile(@NotNull VirtualFile file,
                                                                   @NotNull Project project,
                                                                   @NotNull FileUriSupport fileUriSupport) {
            var parent = file.isDirectory() ? file : file.getParent();
            if (parent == null || !List.of("a", "b", "c").contains(parent.getName())) {
                return null;
            }
            return new WorkspaceFolder(FileUriSupport.toString(parent, fileUriSupport), parent.getName());
        }
    }

    private static final class InstancesDefinition extends MockLanguageServerDefinition {

        final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
        volatile boolean cannotStart;

        InstancesDefinition() {
            super(ID, false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            if (cannotStart) {
                return new MockConnectionProvider(server) {
                    @Override
                    public void start() throws CannotStartProcessException {
                        throw new CannotStartProcessException("Cannot run program \"missing\"");
                    }
                };
            }
            return new MockConnectionProvider(server);
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            return super.createClientFeatures().setWorkspaceFolderFeature(new LSPWorkspaceFolderFeature() {
                @Override
                protected @NotNull WorkspaceFolderStrategy createStrategy() {
                    return new FolderStrategy();
                }
            });
        }
    }
}
