/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.wm.RegisterToolWindowTask;
import com.intellij.openapi.wm.ToolWindow;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl;
import com.intellij.ui.content.ContentFactory;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerTreeRenderer;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.ServerWasStoppedException;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.settings.actions.ShowErrorLogAction;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.MessageParams;
import org.eclipse.lsp4j.MessageType;
import org.eclipse.lsp4j.ServerInfo;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.json.MessageJsonHandler;
import org.eclipse.lsp4j.jsonrpc.json.StreamMessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseMessage;
import org.eclipse.lsp4j.jsonrpc.services.GenericEndpoint;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;
import java.awt.Dimension;
import java.io.ByteArrayOutputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;

/**
 * Tests what the Language Servers view shows when it opens.
 */
public class LanguageServerExplorerLoadTest extends LSPCodeInsightFixtureTestCase {

    // The consumers of a message that LSP4IJ sends and of one that it receives, which tell the traces which it is
    private static final MessageConsumer SENT = new StreamMessageConsumer(new ByteArrayOutputStream(), new MessageJsonHandler(Map.of()));
    private static final MessageConsumer RECEIVED = new RemoteEndpoint(message -> {}, new GenericEndpoint(new Object()));

    private Project project;
    private MockLanguageServerDefinition definition;

    public LanguageServerExplorerLoadTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new MockLanguageServerDefinition("explorer-load-server", false);
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.explorer-load"), "plaintext")));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        } finally {
            super.tearDown();
        }
    }

    public void testTreeHeightDeterminesScrollRange() {
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var explorer = panel.getExplorer();
            var scrollPane = (JScrollPane) SwingUtilities.getAncestorOfClass(JScrollPane.class, explorer);
            assertNotNull(scrollPane);
            scrollPane.setSize(400, 200);
            // Simulate expanding the process nodes beyond the visible rows.
            explorer.getTree().setPreferredSize(new Dimension(300, 800));
            scrollPane.doLayout();
            scrollPane.getViewport().doLayout();

            var bar = scrollPane.getVerticalScrollBar();
            assertTrue("The last row must be reachable", bar.getMaximum() >= 800);
            assertTrue(bar.getMaximum() > bar.getVisibleAmount());
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testALanguageServerIsSelectedWhileTheViewOpens() {
        // The view selects the last language server that it shows, unless it is asked for another
        var selected = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        selected.updateStatus(ServerStatus.started);
        var other = addDefinition("explorer-other-server");
        LanguageServiceAccessor.getInstance(project).forceCreateServer(other).updateStatus(ServerStatus.started);
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var explorer = panel.getExplorer();
            var done = new AtomicBoolean();
            explorer.whenServersAreShown(() -> {
                explorer.selectAndExpand(explorer.findNodeForServer(definition).findProcessTreeNode(selected));
                done.set(true);
            });
            assertFalse("The view is still empty", done.get());
            PlatformTestUtil.waitWithEventsDispatching("The view must show the language servers", done::get, 10);

            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertSelected(explorer, definition);
        } finally {
            Disposer.dispose(panel);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, other);
        }
    }

    public void testShowLogsWhichOpensTheToolWindowShowsTheErrorFromBefore() {
        var accessor = LanguageServiceAccessor.getInstance(project);
        var failed = accessor.forceCreateServer(definition);
        failed.setServerError(new CannotStartProcessException("Cannot run program \"missing\""));
        failed.updateStatus(ServerStatus.stopped);
        // The view selects the last language server that it shows, unless it is asked for another
        var other = addDefinition("explorer-other-server");
        accessor.forceCreateServer(other).updateStatus(ServerStatus.started);
        var activations = new AtomicInteger();
        var toolWindow = new ToolWindowHeadlessManagerImpl.MockToolWindow(project) {
            @Override
            public void activate(@Nullable Runnable runnable, boolean autoFocusContents, boolean forced) {
                activations.incrementAndGet();
            }
        };
        var replacement = Disposer.newDisposable(getTestRootDisposable());
        ServiceContainerUtil.replaceService(project, ToolWindowManager.class, new ToolWindowHeadlessManagerImpl(project) {
            @Override
            public ToolWindow getToolWindow(@Nullable String id) {
                return LSPConsoleToolWindowPanel.LANGUAGE_SERVERS_TOOL_WINDOW_ID.equals(id) ? toolWindow : null;
            }
        }, replacement);
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            toolWindow.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
            var explorer = panel.getExplorer();
            assertNull("The view is still empty", explorer.findNodeForServer(definition));

            var action = new ShowErrorLogAction(failed);
            action.actionPerformed(TestActionEvent.createTestEvent(action, DataContext.EMPTY_CONTEXT));

            assertEquals("Show Logs must open the tool window", 1, activations.get());
            PlatformTestUtil.waitWithEventsDispatching("Show Logs must select the tab with the error", () -> {
                var serverNode = explorer.findNodeForServer(definition);
                var node = serverNode != null ? serverNode.getActiveProcessTreeNode() : null;
                return node != null && "Errors (1)".equals(panel.getSelectedTabTitle(node));
            }, 10);
            assertSelected(explorer, definition);
        } finally {
            Disposer.dispose(panel);
            Disposer.dispose(toolWindow.getContentManager());
            Disposer.dispose(replacement);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, other);
        }
    }

    public void testALanguageServerWhichIsStartedAgainAfterItFailedDoesNotTakeTheSelection() {
        var error = new AtomicReference<LanguageServerException>();
        var failing = addDefinition("explorer-failing-server");
        var languageServer = new LanguageServerWrapper(project, failing) {
            @Override
            public LanguageServerException getServerError() {
                return error.get();
            }
        };
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var explorer = panel.getExplorer();
            var shown = new AtomicBoolean();
            explorer.whenServersAreShown(() -> shown.set(true));
            PlatformTestUtil.waitWithEventsDispatching("The view must show the language servers", shown::get, 10);
            languageServer.updateStatus(ServerStatus.starting);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertSelected(explorer, failing);
            languageServer.updateStatus(ServerStatus.stopped);

            explorer.selectAndExpand(explorer.findNodeForServer(definition));
            error.set(new LanguageServerException("The last start failed"));
            languageServer.updateStatus(ServerStatus.starting);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertSelected(explorer, definition);

            // A restart by the user, which forgets the error, takes it
            languageServer.updateStatus(ServerStatus.stopped);
            error.set(null);
            languageServer.updateStatus(ServerStatus.starting);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertSelected(explorer, failing);
        } finally {
            Disposer.dispose(panel);
            Disposer.dispose(languageServer);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, failing);
        }
    }

    private @NotNull MockLanguageServerDefinition addDefinition(@NotNull String id) {
        var added = new MockLanguageServerDefinition(id, false);
        LanguageServersRegistry.getInstance().addServerDefinition(project, added, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*." + id), "plaintext")));
        return added;
    }

    /**
     * Asserts that the node of the given language server is selected, or one of its instances.
     */
    private static void assertSelected(@NotNull LanguageServerExplorer explorer,
                                       @NotNull MockLanguageServerDefinition expected) {
        var path = explorer.getTree().getSelectionPath();
        assertNotNull("A language server must be selected", path);
        assertSame(explorer.findNodeForServer(expected), path.getPathComponent(1));
    }

    public void testTheViewShowsALanguageServerStartedBeforeItOpened() {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.updateStatus(ServerStatus.started);

        // The loading steps used to race, so a single opening says little
        for (int opening = 0; opening < 10; opening++) {
            var panel = new LSPConsoleToolWindowPanel(project);
            try {
                var explorer = panel.getExplorer();
                PlatformTestUtil.waitWithEventsDispatching("The view must show the language server", () -> {
                    var node = explorer.findNodeForServer(definition);
                    return node != null && node.getActiveProcessTreeNode() != null;
                }, 10);
                assertEquals(ServerStatus.started, explorer.findNodeForServer(definition).getActiveProcessTreeNode().getServerStatus());
            } finally {
                Disposer.dispose(panel);
            }
        }
    }

    public void testTheViewShowsTheTracesOfALanguageServerFromBeforeItOpened() {
        traceWith(ServerTrace.messages);
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.updateStatus(ServerStatus.started);
        // A request and its response, before the view exists, as at the start of the IDE (#19)
        log(request("1", "test/requestBeforeTheView"), SENT, languageServer);
        log(response("1"), RECEIVED, languageServer);

        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            String traces = waitForTraces(panel, "Received response");
            assertTrue(traces, traces.contains("Sending request 'test/requestBeforeTheView - (1)'."));
            assertTrue(traces, traces.contains("Received response 'test/requestBeforeTheView - (1)'"));
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testTheViewShowsTheLogOfALanguageServerFromBeforeItOpened() {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        // Written as the language server starts, before the view exists, as when the Language Servers window wasn't
        // opened in the IDE session yet (#2725): a line of its standard error, and a window/logMessage
        ServerMessageHandler.logStandardError(languageServer, "Starting the server, line 1");
        ServerMessageHandler.logMessage(languageServer, new MessageParams(MessageType.Info, "Reading the configuration, line 2"));
        languageServer.updateStatus(ServerStatus.started);
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            String logs = waitForLogs(panel, "line 2");
            assertTrue(logs, logs.contains("Starting the server, line 1"));
            assertTrue("The lines keep their order: " + logs, logs.indexOf("line 1") < logs.indexOf("line 2"));
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testOnlyTheLatestLinesOfTheLogWaitForTheView() {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        ServerMessageHandler.logStandardError(languageServer, "The dropped line");
        for (int i = 1; i <= LanguageServerWrapper.MAX_PENDING_LOGS; i++) {
            ServerMessageHandler.logStandardError(languageServer, "Kept line " + i);
        }
        languageServer.updateStatus(ServerStatus.started);
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            String logs = waitForLogs(panel, "Kept line " + LanguageServerWrapper.MAX_PENDING_LOGS + "\n");
            assertFalse("The oldest line went", logs.contains("The dropped line"));
            assertTrue(logs.contains("Kept line 1\n"));
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testOnlyTheLatestTracesWaitForTheView() {
        traceWith(ServerTrace.messages);
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.updateStatus(ServerStatus.started);
        log(request("7", "test/droppedRequest"), SENT, languageServer);
        for (int i = 0; i < LanguageServerWrapper.MAX_PENDING_TRACES; i++) {
            var notification = new NotificationMessage();
            notification.setMethod("test/notification");
            log(notification, RECEIVED, languageServer);
        }
        log(response("7"), RECEIVED, languageServer);

        // The request went, as the oldest trace
        assertEquals(LanguageServerWrapper.MAX_PENDING_TRACES, languageServer.getTraces().size());
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            String traces = waitForTraces(panel, "Received response");
            assertFalse(traces.contains("Sending request 'test/droppedRequest"));
            // Its response still shows its method
            assertTrue(traces, traces.contains("Received response 'test/droppedRequest - (7)'"));
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testATraceFromBeforeTheViewOpenedShowsTheLatencyOfTheResponse() {
        traceWith(ServerTrace.messages);
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.updateStatus(ServerStatus.started);
        log(request("3", "test/slowRequest"), SENT, languageServer);
        // The trace takes the time of its message as it is logged, from the system clock: the request was logged before
        // this time, and the response is logged after the next one. The wait reads that clock too, so the latency is at
        // least what the test measures, which a sleep wouldn't promise, as the clock can be coarser than it
        var sent = Instant.now();
        PlatformTestUtil.waitWithEventsDispatching("300 ms must pass after the request",
                () -> Duration.between(sent, Instant.now()).toMillis() >= 300, 10);
        long elapsed = Instant.now().toEpochMilli() - sent.toEpochMilli();
        log(response("3"), RECEIVED, languageServer);

        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            String traces = waitForTraces(panel, "Received response");
            // The view shows both traces at once, with the latency from the times of their messages
            var latency = Pattern.compile("Received response 'test/slowRequest - \\(3\\)' in (\\d+)ms").matcher(traces);
            assertTrue(traces, latency.find());
            assertTrue("The latency is at least the " + elapsed + " ms between the request and the response: " + traces,
                    Long.parseLong(latency.group(1)) >= elapsed);
            assertTrue(elapsed >= 300);
        } finally {
            Disposer.dispose(panel);
        }
    }

    public void testShowLogsOfAStartWhichFailedBeforeTheViewOpenedShowsItsErrorRatherThanAnEarlierLog() {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.updateStatus(ServerStatus.starting);
        ServerMessageHandler.logStandardError(languageServer, "A line of the start which succeeded");
        languageServer.updateStatus(ServerStatus.started);
        // Started again by the user, once its command is gone
        languageServer.updateStatus(ServerStatus.stopped);
        languageServer.updateStatus(ServerStatus.starting);
        languageServer.setServerError(new LanguageServerException("Cannot run program"));
        var panel = new LSPConsoleToolWindowPanel(project);
        var toolWindow = ToolWindowManager.getInstance(project).registerToolWindow(
                RegisterToolWindowTask.notClosable(LSPConsoleToolWindowPanel.LANGUAGE_SERVERS_TOOL_WINDOW_ID));
        try {
            toolWindow.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
            waitForLogs(panel, "A line of the start which succeeded");
            var serverNode = panel.getExplorer().findNodeForServer(definition);
            assertNotNull(serverNode);
            var node = serverNode.getActiveProcessTreeNode();
            assertNotNull(node);
            PlatformTestUtil.waitWithEventsDispatching("The view must show the error",
                    () -> panel.getTabTitles(node).contains("Errors (1)"), 10);

            LSPConsoleToolWindowPanel.selectLogTab(definition, null, project);

            PlatformTestUtil.waitWithEventsDispatching(() -> "Show Logs must select the error, not "
                    + panel.getSelectedTabTitle(node), () -> "Errors (1)".equals(panel.getSelectedTabTitle(node)), 10);
        } finally {
            languageServer.setServerError(null);
            languageServer.updateStatus(ServerStatus.stopped);
            toolWindow.remove();
            Disposer.dispose(panel);
        }
    }

    public void testTheViewShowsEachRunFromBeforeItOpenedWithItsEnd() {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.updateStatus(ServerStatus.starting);
        ServerMessageHandler.logStandardError(languageServer, "A");
        var stopped = new ServerWasStoppedException("The server was stopped unexpectedly.");
        languageServer.setServerError(stopped);
        languageServer.addServerEnd(stopped);
        // LSP4IJ starts it again by itself
        languageServer.updateStatus(ServerStatus.stopped);
        languageServer.updateStatus(ServerStatus.starting);
        languageServer.setServerError(null);
        languageServer.updateStatus(ServerStatus.started);
        ServerMessageHandler.logStandardError(languageServer, "B");
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            assertEquals("A\nThe server was stopped unexpectedly. See Errors.\nB\n", waitForLogs(panel, "B\n"));
            // Which are there, though the language server runs again and has forgotten its error, and once
            var serverNode = panel.getExplorer().findNodeForServer(definition);
            assertNotNull(serverNode);
            var node = serverNode.getActiveProcessTreeNode();
            assertNotNull(node);
            PlatformTestUtil.waitWithEventsDispatching(() -> "The error must show once: " + panel.getTabTitles(node),
                    () -> panel.getTabTitles(node).contains("Errors (1)") && !languageServer.hasTraces(), 10);
            var errors = (ConsoleViewImpl) panel.getErrorsConsoleView(node);
            assertNotNull(errors);
            errors.flushDeferredText();
            assertEquals(1, StringUtil.getOccurrenceCount(errors.getText(), "ServerWasStoppedException"));
        } finally {
            languageServer.updateStatus(ServerStatus.stopped);
            Disposer.dispose(panel);
        }
    }

    public void testTheViewShowsThatALanguageServerEndedBeforeItOpenedAfterItsLastMessages() {
        traceWith(ServerTrace.messages);
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        ServerMessageHandler.logStandardError(languageServer, "The last line");
        var notification = new NotificationMessage();
        notification.setMethod("test/last");
        LanguageServerLifecycleManager.getInstance(project).logLSPMessage(notification,
                new RemoteEndpoint(message -> {
                }, new GenericEndpoint(new Object())), languageServer);
        var stopped = new ServerWasStoppedException("The server was stopped unexpectedly.");
        languageServer.setServerError(stopped);
        languageServer.addServerEnd(stopped);
        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            String logs = waitForLogs(panel, "See Errors.");
            assertEquals("The last line\nThe server was stopped unexpectedly. See Errors.\n", logs);
            var serverNode = panel.getExplorer().findNodeForServer(definition);
            assertNotNull(serverNode);
            var processNode = serverNode.getActiveProcessTreeNode();
            assertNotNull(processNode);
            String[] traces = {""};
            PlatformTestUtil.waitWithEventsDispatching(() -> "The end must show after the traces, but it shows: "
                    + traces[0], () -> {
                var view = (ConsoleViewImpl) panel.getTracesConsoleView(processNode);
                assertNotNull(view);
                view.flushDeferredText();
                traces[0] = view.getText();
                return traces[0].endsWith("The server was stopped unexpectedly. See Errors.\n");
            }, 10);
            assertTrue(traces[0], traces[0].contains("test/last"));
        } finally {
            languageServer.setServerError(null);
            Disposer.dispose(panel);
        }
    }

    private void traceWith(@NotNull ServerTrace serverTrace) {
        var settings = ProjectLanguageServerSettings.getInstance(project);
        settings.updateSettings(definition.getId(), new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(serverTrace));
        Disposer.register(getTestRootDisposable(), () -> settings.updateSettings(definition.getId(),
                new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(ServerTrace.off)));
    }

    private void log(@NotNull Message message, @NotNull MessageConsumer consumer, @NotNull LanguageServerWrapper languageServer) {
        LanguageServerLifecycleManager.getInstance(project).logLSPMessage(message, consumer, languageServer);
    }

    private static @NotNull RequestMessage request(@NotNull String id, @NotNull String method) {
        var request = new RequestMessage();
        request.setId(id);
        request.setMethod(method);
        return request;
    }

    private static @NotNull ResponseMessage response(@NotNull String id) {
        var response = new ResponseMessage();
        response.setId(id);
        response.setResult("done");
        return response;
    }

    /**
     * Waits until the Server Log tab of the language server in the given view contains the given text, and returns its
     * text.
     */
    private @NotNull String waitForLogs(@NotNull LSPConsoleToolWindowPanel panel, @NotNull String text) {
        var explorer = panel.getExplorer();
        String[] logs = {""};
        PlatformTestUtil.waitWithEventsDispatching("The view must show the log of the language server", () -> {
            var node = explorer.findNodeForServer(definition);
            var processNode = node != null ? node.getActiveProcessTreeNode() : null;
            var view = processNode != null ? panel.getLogsConsoleView(processNode) : null;
            if (view == null) {
                return false;
            }
            ((ConsoleViewImpl) view).flushDeferredText();
            logs[0] = ((ConsoleViewImpl) view).getText();
            return logs[0].contains(text);
        }, 10);
        return logs[0];
    }

    /**
     * Waits until the traces of the language server in the given view contain the given text, and returns them.
     */
    private @NotNull String waitForTraces(@NotNull LSPConsoleToolWindowPanel panel, @NotNull String text) {
        var explorer = panel.getExplorer();
        String[] traces = {""};
        PlatformTestUtil.waitWithEventsDispatching("The view must show the traces of the language server", () -> {
            var node = explorer.findNodeForServer(definition);
            var processNode = node != null ? node.getActiveProcessTreeNode() : null;
            var view = processNode != null ? panel.getTracesConsoleView(processNode) : null;
            if (view == null) {
                return false;
            }
            ((ConsoleViewImpl) view).flushDeferredText();
            traces[0] = ((ConsoleViewImpl) view).getText();
            return traces[0].contains(text);
        }, 10);
        return traces[0];
    }

    public void testTheViewShowsServerInfoOnHoverAndRetainsAfterShutdown() throws Exception {
        definition.getServer().getInitializeResult().setServerInfo(new ServerInfo("mock-ls", "1.2.3"));

        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.start();
        languageServer.getInitializedServer().get(10, TimeUnit.SECONDS);

        assertNotNull(languageServer.getServerInfo());
        assertEquals("mock-ls", languageServer.getServerInfo().getName());
        assertEquals("1.2.3", languageServer.getServerInfo().getVersion());

        var panel = new LSPConsoleToolWindowPanel(project);
        try {
            var explorer = panel.getExplorer();
            PlatformTestUtil.waitWithEventsDispatching("The view must show the language server", () -> {
                var node = explorer.findNodeForServer(definition);
                return node != null && node.getActiveProcessTreeNode() != null;
            }, 10);

            var serverNode = explorer.findNodeForServer(definition);
            assertNotNull(serverNode.getServerInfo());
            assertEquals("mock-ls", serverNode.getServerInfo().getName());
            assertEquals("1.2.3", serverNode.getServerInfo().getVersion());

            // Test renderer tooltip on server node
            var renderer = (LanguageServerTreeRenderer) explorer.getTree().getCellRenderer();
            renderer.customizeCellRenderer(explorer.getTree(), serverNode, false, false, false, 0, false);
            String tooltip = renderer.getToolTipText();
            assertNotNull(tooltip);
            assertTrue(tooltip.contains("mock-ls 1.2.3"));
            assertTrue(tooltip.contains("<b>Server:</b> mock-ls 1.2.3"));
            assertTrue(tooltip.contains("<b>Language Server:</b>"));

            // Stop server and verify metadata retention
            languageServer.stop().get(10, TimeUnit.SECONDS);
            assertEquals(ServerStatus.stopped, languageServer.getServerStatus());
            assertNotNull("ServerInfo must remain accessible after server shutdown", languageServer.getServerInfo());
            assertEquals("mock-ls", languageServer.getServerInfo().getName());
            assertEquals("1.2.3", languageServer.getServerInfo().getVersion());
            assertNotNull("ServerInfo must remain accessible on tree node after shutdown", serverNode.getServerInfo());
        } finally {
            Disposer.dispose(panel);
            languageServer.stop();
        }
    }
}
