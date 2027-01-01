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
package com.redhat.devtools.lsp4ij.console;

import com.intellij.execution.impl.ConsoleViewImpl;
import com.intellij.execution.ui.ConsoleView;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.wm.RegisterToolWindowTask;
import com.intellij.openapi.wm.ToolWindowManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.content.ContentFactory;
import com.intellij.util.ui.StatusText;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper.LSPTraceMessage;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.CannotStartServerException;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.ServerWasStoppedException;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.jsonrpc.RemoteEndpoint;
import org.eclipse.lsp4j.jsonrpc.messages.NotificationMessage;
import org.eclipse.lsp4j.jsonrpc.services.GenericEndpoint;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.redhat.devtools.lsp4ij.console.LSPConsoleToolWindowPanel.LANGUAGE_SERVERS_TOOL_WINDOW_ID;

/**
 * Once a language server didn't start or stopped unexpectedly, the tab "Errors" of its LSP console has the exception,
 * and the other tabs lead to it: an empty one says why it is empty, and one which has something says in one line that
 * the language server ended, after its last messages (#2921). The tabs say in their names and tooltips who writes in
 * them (#2922).
 */
public class LSPConsoleServerEndTest extends LSPCodeInsightFixtureTestCase {

    private static final int TIMEOUT = 10;
    private static final String STOPPED = "The server was stopped unexpectedly.";
    private static final String LINE = STOPPED + " See Errors.\n";

    private Project project;
    private MockLanguageServerDefinition definition;
    private LanguageServerWrapper languageServer;
    private LSPConsoleToolWindowPanel panel;
    private LanguageServerProcessTreeNode node;

    public LSPConsoleServerEndTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new MockLanguageServerDefinition("server-end-server", false);
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.serverend"),
                        "plaintext")));
        setTrace(ServerTrace.off);
        languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        panel = new LSPConsoleToolWindowPanel(project);
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server", () -> {
            var serverNode = panel.getExplorer().findNodeForServer(definition);
            node = serverNode != null ? serverNode.getActiveProcessTreeNode() : null;
            return node != null;
        }, TIMEOUT);
        // The log of the language server finds the panel through the tool window
        var toolWindow = ToolWindowManager.getInstance(project)
                .registerToolWindow(RegisterToolWindowTask.notClosable(LANGUAGE_SERVERS_TOOL_WINDOW_ID));
        toolWindow.getContentManager().addContent(ContentFactory.getInstance().createContent(panel, "", false));
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            var toolWindow = ToolWindowManager.getInstance(project).getToolWindow(LANGUAGE_SERVERS_TOOL_WINDOW_ID);
            if (toolWindow != null) {
                toolWindow.remove();
            }
            if (panel != null) {
                Disposer.dispose(panel);
            }
            if (languageServer != null) {
                languageServer.setServerError(null);
                languageServer.updateStatus(ServerStatus.stopped);
                languageServer.stop();
            }
            setTrace(ServerTrace.off);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheTabsSayWhoWritesInThem() {
        assertEquals(List.of("Info", "LSP Trace", "Server Log", "Errors"), panel.getTabTitles(node));
        assertEquals(List.of(
                        "The state of the process, the actions for it, and the setup of its language server",
                        "The messages between the IDE and the language server, and the output of its installation",
                        "What the language server itself writes: its log messages, its own trace and its standard error",
                        "The errors of the other two tabs, and why the language server didn't start or stopped "
                                + "unexpectedly"),
                panel.getTabTooltips(node));
    }

    public void testEmptyTabsSayWhyAndLeadToTheErrorsWhichAreInOneTabOnly() {
        assertEquals("The trace of this language server is off. Enable trace to show its messages here.",
                textOf(panel.getEmptyTracesText(node)));
        assertEquals("No log messages from this language server.", textOf(panel.getEmptyLogsText(node)));

        end(new ServerWasStoppedException(STOPPED));

        waitForErrors(1);
        String error = textOf(panel.getErrorsConsoleView(node));
        assertTrue(error, error.contains("ServerWasStoppedException: " + STOPPED));
        // Enable trace stays, just when the trace helps
        assertEquals("The trace of this language server is off. Enable trace to show its messages here. See Errors.",
                textOf(panel.getEmptyTracesText(node)));
        assertEquals("No log messages from this language server. See Errors.", textOf(panel.getEmptyLogsText(node)));
        for (var text : Arrays.asList(panel.getEmptyTracesText(node), panel.getEmptyLogsText(node))) {
            assertNotNull(text);
            LSPConsoleTraceOffTest.assertLink(text, "See Errors");
        }
        assertEquals("", textOf(panel.getTracesConsoleView(node)));
        assertEquals("", textOf(panel.getLogsConsoleView(node)));

        panel.getErrorsConsoleView(node).clear();
        PlatformTestUtil.waitWithEventsDispatching("Without errors, the tabs lead nowhere",
                () -> "No log messages from this language server.".equals(textOf(panel.getEmptyLogsText(node))),
                TIMEOUT);
    }

    public void testAnEmptyTraceWhichIsOnSaysThatThereAreNoMessagesYet() {
        setTrace(ServerTrace.verbose);
        PlatformTestUtil.waitWithEventsDispatching("The tab must say that there are no messages",
                () -> "No messages yet.".equals(textOf(panel.getEmptyTracesText(node))), TIMEOUT);

        // As with a wrong command: its process never ran
        end(new CannotStartProcessException(new IOException("Cannot run program \"nope\"")));

        waitForErrors(1);
        assertEquals("No messages yet. See Errors.", textOf(panel.getEmptyTracesText(node)));
        assertEquals("", textOf(panel.getTracesConsoleView(node)));
    }

    public void testTheServerEndsInOneLineAfterItsLastMessages() {
        setTrace(ServerTrace.messages);
        ServerMessageHandler.logStandardError(languageServer, "The last words of the language server");
        PlatformTestUtil.waitWithEventsDispatching("The log must show",
                () -> panel.getTabTitles(node).contains("Server Log (1)"), TIMEOUT);

        // The trace waits half a second before it shows, and the language server ends at once
        trace("test/last");
        end(new ServerWasStoppedException(STOPPED));

        PlatformTestUtil.waitWithEventsDispatching(() -> "The tab LSP Trace must say that it ended, but shows:\n"
                        + textOf(panel.getTracesConsoleView(node)),
                () -> textOf(panel.getTracesConsoleView(node)).endsWith(LINE), TIMEOUT);
        String traces = textOf(panel.getTracesConsoleView(node));
        assertTrue(traces, traces.indexOf("test/last") > 0 && traces.indexOf("test/last") < traces.indexOf(STOPPED));
        assertFalse("The exception is in the tab Errors only: " + traces, traces.contains("Exception"));
        assertEquals("The last words of the language server\n" + LINE, textOf(panel.getLogsConsoleView(node)));
        // The line is no trace and no log
        PlatformTestUtil.waitWithEventsDispatching(() -> "The titles must not count it: " + panel.getTabTitles(node),
                () -> List.of("Info", "LSP Trace (1)", "Server Log (1)", "Errors (1)").equals(panel.getTabTitles(node)),
                TIMEOUT);

        // The link of the line
        var logs = (ConsoleViewImpl) panel.getLogsConsoleView(node);
        assertNotNull(logs);
        var link = logs.getHyperlinks().getHyperlinkAt(logs.getText().indexOf("See Errors") + 1);
        assertNotNull("See Errors is a link", link);
        link.navigate(project);
        assertEquals("Errors (1)", panel.getSelectedTabTitle(node));

        // Once Clear All took the line too, the text of the empty tab leads there
        logs.clear();
        PlatformTestUtil.waitWithEventsDispatching(() -> "The cleared tab must say so, not: "
                        + textOf(panel.getEmptyLogsText(node)),
                () -> "No log messages from this language server. See Errors.".equals(
                        textOf(panel.getEmptyLogsText(node))),
                TIMEOUT);
    }

    public void testErrorsHasTheErrorTracesOfOneBatchAroundTheEndInTheirOrder() {
        panel.showTraces(node, List.of(
                new LSPTraceMessage("The error before the end\n", true),
                new LSPTraceMessage("", false, new ServerWasStoppedException(STOPPED)),
                new LSPTraceMessage("The error of the next start\n", true)));
        waitForErrors(3);

        String errors = textOf(panel.getErrorsConsoleView(node));
        assertTrue(errors, errors.indexOf("The error before the end") < errors.indexOf(STOPPED)
                && errors.indexOf(STOPPED) < errors.indexOf("The error of the next start"));
        assertTrue(errors, errors.startsWith("The error before the end"));
    }

    public void testTheLineComesBeforeTheMessagesOfAStartWhichFollowsAtOnce() {
        setTrace(ServerTrace.messages);
        trace("test/last");
        end(new ServerWasStoppedException(STOPPED));
        languageServer.updateStatus(ServerStatus.stopped);
        languageServer.updateStatus(ServerStatus.starting);
        trace("test/nextStart");

        PlatformTestUtil.waitWithEventsDispatching(() -> "The messages of the next start must show, but it shows:\n"
                        + textOf(panel.getTracesConsoleView(node)),
                () -> textOf(panel.getTracesConsoleView(node)).contains("test/nextStart"), TIMEOUT);
        String traces = textOf(panel.getTracesConsoleView(node));
        assertTrue(traces, traces.indexOf("test/last") < traces.indexOf(STOPPED)
                && traces.indexOf(STOPPED) < traces.indexOf("test/nextStart"));
        assertTrue(traces, traces.contains(LINE));
    }

    public void testAStartWhichFailsAgainAndAgainShowsItsLineOnce() {
        ServerMessageHandler.logStandardError(languageServer, "before");

        end(new ServerWasStoppedException(STOPPED));
        end(new ServerWasStoppedException(STOPPED));
        waitForErrors(2);
        assertEquals("before\n" + LINE, waitForLogs(LINE));
        // Which the same event would have printed in the other tab, which is empty
        assertEquals("", textOf(panel.getTracesConsoleView(node)));
        assertEquals("The trace of this language server is off. Enable trace to show its messages here. See Errors.",
                textOf(panel.getEmptyTracesText(node)));

        ServerMessageHandler.logStandardError(languageServer, "after");
        end(new ServerWasStoppedException(STOPPED));
        waitForErrors(3);
        assertEquals("before\n" + LINE + "after\n" + LINE, waitForLogs("after\n" + LINE));
    }

    public void testAnEndAfterClearAllShowsItsLineAgain() {
        ServerMessageHandler.logStandardError(languageServer, "before");
        end(new ServerWasStoppedException(STOPPED));
        waitForLogs(LINE);
        int size = textOf(panel.getLogsConsoleView(node)).length();

        var logs = (ConsoleViewImpl) panel.getLogsConsoleView(node);
        assertNotNull(logs);
        logs.clear();
        // The console clears its text after the title and the text of the empty tab say so: a flush before then, as
        // that of waitForLogs, would add the next lines to the old text
        PlatformTestUtil.waitWithEventsDispatching("Clear All must empty the tab", () -> logs.getText().isEmpty()
                && panel.getEmptyLogsText(node) != null && panel.getTabTitles(node).contains("Server Log"), TIMEOUT);
        // As long as what was there before, the line included
        ServerMessageHandler.logStandardError(languageServer, "x".repeat(size - 1));
        end(new ServerWasStoppedException(STOPPED));

        assertTrue(waitForLogs(LINE).startsWith("xxx"));
    }

    public void testAFailedStartWhoseErrorIsKeptWrappedShowsItOnce() {
        ServerMessageHandler.logStandardError(languageServer, "before");
        var cause = new IOException("The initialize request failed");
        languageServer.addServerEnd(cause);
        LanguageServerLifecycleManager.getInstance(project).onError(languageServer, cause);
        assertEquals("before\nThe initialize request failed. See Errors.\n", waitForLogs("See Errors.\n"));

        // As a view which opens later is told it
        LanguageServerLifecycleManager.getInstance(project).onError(languageServer,
                new CannotStartServerException("Error while starting language server", cause));
        LanguageServerLifecycleManager.getInstance(project).onError(languageServer, new IOException("Another one"));

        waitForErrors(2);
        String errors = textOf(panel.getErrorsConsoleView(node));
        assertFalse(errors, errors.contains("CannotStartServerException"));
    }

    public void testAnErrorOfALanguageServerWhichRunsIsNoEnd() {
        ServerMessageHandler.logStandardError(languageServer, "before");

        LanguageServerLifecycleManager.getInstance(project).onError(languageServer, new IOException("Stream closed"));
        waitForErrors(1);
        // One which isn't installed didn't start, though
        languageServer.reportNotInstalled(new ServerNotInstalledException("It isn't installed"));

        assertEquals("before\nIt isn't installed. See Errors.\n", waitForLogs("See Errors.\n"));
    }

    public void testTheFoldOfTheLastTraceEndsBeforeTheLine() {
        setTrace(ServerTrace.verbose);
        trace("test/first");
        trace("test/last");

        end(new ServerWasStoppedException(STOPPED));

        PlatformTestUtil.waitWithEventsDispatching("The tab LSP Trace must say that it ended",
                () -> textOf(panel.getTracesConsoleView(node)).endsWith(LINE), TIMEOUT);
        var traces = (ConsoleViewImpl) panel.getTracesConsoleView(node);
        assertNotNull(traces);
        var editor = traces.getEditor();
        assertNotNull(editor);
        int line = editor.getDocument().getText().indexOf(STOPPED);
        var folds = editor.getFoldingModel().getAllFoldRegions();
        assertSize(2, folds);
        assertTrue("No fold hides the line: " + Arrays.toString(folds),
                Arrays.stream(folds).allMatch(fold -> fold.getEndOffset() < line));
        // The same event would have printed it in the other tab, which is empty
        assertEquals("", textOf(panel.getLogsConsoleView(node)));
    }

    public void testTheReasonIsOneLineWithoutTheNameOfAClass() {
        assertEquals(STOPPED, LSPConsoleToolWindowPanel.getReason(new ServerWasStoppedException(STOPPED)));
        assertEquals("Cannot run program \"nope\".", LSPConsoleToolWindowPanel.getReason(
                new CannotStartProcessException(new IOException("Cannot run program \"nope\"\nand more"))));
        assertEquals("语言服务器未安装。", LSPConsoleToolWindowPanel.getReason(new IOException("语言服务器未安装。")));
        assertEquals("The language server ended with an error (NullPointerException).",
                LSPConsoleToolWindowPanel.getReason(new NullPointerException()));
    }

    private void setTrace(@NotNull ServerTrace trace) {
        ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(),
                new LanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(trace));
    }

    /**
     * Traces a message from the language server.
     */
    private void trace(@NotNull String method) {
        var notification = new NotificationMessage();
        notification.setMethod(method);
        notification.setParams(Map.of("some", "parameter"));
        LanguageServerLifecycleManager.getInstance(project).logLSPMessage(notification,
                new RemoteEndpoint(message -> {
                }, new GenericEndpoint(new Object())), languageServer);
    }

    /**
     * Ends the language server with the given error, as a start which fails, or a process which stops.
     */
    private void end(@NotNull LanguageServerException error) {
        languageServer.setServerError(error);
        languageServer.addServerEnd(error);
        LanguageServerLifecycleManager.getInstance(project).onError(languageServer, error);
    }

    /**
     * Waits until the title of the tab "Errors" has the given number of errors, which the texts of the empty tabs then
     * know too.
     */
    private void waitForErrors(int number) {
        PlatformTestUtil.waitWithEventsDispatching("Errors (" + number + ")",
                () -> panel.getTabTitles(node).contains("Errors (" + number + ")"), TIMEOUT);
    }

    private @NotNull String waitForLogs(@NotNull String end) {
        PlatformTestUtil.waitWithEventsDispatching(() -> "The tab Server Log must end with " + end + ", but shows:\n"
                        + textOf(panel.getLogsConsoleView(node)),
                () -> textOf(panel.getLogsConsoleView(node)).endsWith(end), TIMEOUT);
        return textOf(panel.getLogsConsoleView(node));
    }

    private static @NotNull String textOf(@Nullable StatusText text) {
        return text != null ? text.getComponent().getCharSequence(false).toString() : "the console";
    }

    private static @NotNull String textOf(@Nullable ConsoleView view) {
        assertNotNull(view);
        var console = (ConsoleViewImpl) view;
        console.flushDeferredText();
        return console.getText();
    }
}
