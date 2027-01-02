/*******************************************************************************
 * Copyright (c) 2024 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.console;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ComboBox;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.SimpleColoredComponent;
import com.intellij.ui.SimpleTextAttributes;
import com.intellij.ui.components.ActionLink;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerInfo;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerInfo.Row;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerInfo.TraceLevel;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EditServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.EnableAndStartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.StopServerAction;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.installation.ServerNotInstalledException;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.CannotStartServerException;
import com.redhat.devtools.lsp4ij.server.LanguageServerException;
import com.redhat.devtools.lsp4ij.server.ProcessDataProvider;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.LanguageServerEnablement;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ServerTrace;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.ServerInfo;
import org.jetbrains.annotations.NotNull;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.tree.DefaultMutableTreeNode;
import java.awt.Color;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;

/**
 * The Info tab of a language server and of its process in the LSP Consoles: the state, the buttons of the actions for
 * it, and the setup (#3066).
 */
public class LSPConsoleInfoTabTest extends LSPCodeInsightFixtureTestCase {

    // Only ends a hang: a wait whose condition is met returns at once
    private static final int TIMEOUT = 60;

    private static final String ONLY_THIS_RUN = "only for this run, not saved";

    // The tests run outside the development mode, as the IDE of a user does: no Pause
    private static final List<String> ACTIONS_WHILE_IT_RUNS = List.of(RestartServerAction.ACTION_ID,
            StopServerAction.ACTION_ID);

    private Project project;
    private InfoDefinition definition;
    private LSPConsoleToolWindowPanel panel;
    private LanguageServerExplorer explorer;

    public LSPConsoleInfoTabTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new InfoDefinition();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.info-tab", "*.info"), null)));
        panel = new LSPConsoleToolWindowPanel(project);
        explorer = panel.getExplorer();
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server",
                () -> explorer.findNodeForServer(definition) != null, TIMEOUT);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            Disposer.dispose(panel);
            definition.setEnabled(true, project);
            for (var languageServer : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
                if (languageServer.getServerDefinition() == definition) {
                    languageServer.stop();
                }
            }
            definition.servers.forEach(MockLanguageServer::waitBeforeTearDown);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheInfoTabOfAProcessSaysWhatRuns() throws Exception {
        var languageServer = start();
        var node = processNode();

        assertEquals("Info", panel.getSelectedTabTitle(node));
        // Not its actions, which it has while it starts too
        var info = awaitInfo(node, i -> i.state().startsWith("Started"));
        assertEquals(ACTIONS_WHILE_IT_RUNS, info.actions());
        assertEquals("name", info.name());
        assertEquals("Started · pid 4711 · connect to localhost:5008", info.state());
        assertEquals(List.of("Started", " · pid 4711 · connect to localhost:5008"), stateParts(node));
        assertEquals(UIUtil.getLabelSuccessForeground(), stateColor(node));
        assertNull(info.error());
        assertEquals(List.of("Transport:", "Mappings:", "Server:", "Started at:"),
                info.rows().stream().map(Row::label).toList());
        assertEquals("Socket (connect to localhost:5008)", info.rows().get(0).value());
        assertEquals("*.info-tab, *.info", info.rows().get(1).value());
        assertEquals("Info server 1.2.3", info.rows().get(2).value());

        // A button has the text of its action, and its tooltip says what Stop does after the stop
        assertEquals(List.of("Restart", "Stop"), buttons(node).stream().map(JButton::getText).toList());
        assertEquals(List.of("Restart the language server",
                        "Stop the language server and disable it until you enable it again or the IDE restarts"),
                buttons(node).stream().map(JButton::getToolTipText).toList());

        languageServer.setClock(Clock.fixed(Instant.parse("2027-01-01T10:15:00Z"), ZoneOffset.UTC));
        invoke(languageServer, "startStopTimer");
        try {
            var idle = awaitInfo(node, i -> i.rows().size() == 5);
            assertEquals(new Row("Pending stop:", "At 10:15, as no open file needs the language server"),
                    idle.rows().get(4));
        } finally {
            invoke(languageServer, "removeStopTimer");
        }
        awaitInfo(node, i -> i.rows().size() == 4);
    }

    public void testRestartStartsAStoppedProcessAndOneWhichRuns() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> ACTIONS_WHILE_IT_RUNS.equals(i.actions()));

        // As Pause does in the development mode, and the end of its last file
        languageServer.stop();

        var paused = awaitInfo(node, i -> "Stopped".equals(i.state()));
        assertEquals(List.of(RestartServerAction.ACTION_ID), paused.actions());
        assertEquals("the start time and the name of the server go with the process", List.of("Mappings:"),
                paused.rows().stream().map(Row::label).toList());

        click(node, "Restart");

        awaitInfo(node, i -> i.state().startsWith("Started"));
        assertEquals(2, definition.servers.size());

        // Also while it runs, which the context menu had no Restart for
        click(node, "Restart");

        PlatformTestUtil.waitWithEventsDispatching("The language server must start again",
                () -> definition.servers.size() == 3, TIMEOUT);
        awaitInfo(node, i -> i.state().startsWith("Started"));
    }

    public void testStopSwitchesTheLanguageServerOffAndEnableAndStartOnAgain() throws Exception {
        start();
        var node = processNode();
        var serverNode = explorer.findNodeForServer(definition);
        awaitInfo(node, i -> ACTIONS_WHILE_IT_RUNS.equals(i.actions()));

        click(node, "Stop");

        var stopped = awaitInfo(node, i -> List.of(EnableAndStartServerAction.ACTION_ID).equals(i.actions()));
        assertEquals("Disabled", stopped.state());
        var server = panel.getInfoPanel(serverNode).getInfo();
        assertEquals("Disabled", server.state());
        assertEquals(List.of(EnableAndStartServerAction.ACTION_ID), server.actions());

        // From the tab of the language server
        click(serverNode, "Enable and Start");

        awaitInfo(node, i -> i.state().startsWith("Started"));
        assertNull(panel.getInfoPanel(serverNode).getInfo().state());
        assertEmpty(panel.getInfoPanel(serverNode).getInfo().actions());
    }

    public void testACrashSaysWhyAndLeadsToTheErrors() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> ACTIONS_WHILE_IT_RUNS.equals(i.actions()));

        languageServer.setServerError(new CannotStartProcessException("Cannot run program \"missing\"\n\tat a frame"));
        languageServer.updateStatus(ServerStatus.stopped);
        LanguageServerLifecycleManager.getInstance(project).onError(languageServer, languageServer.getServerError());

        var crashed = awaitInfo(node, i -> i.error() != null);
        assertEquals("Crashed · 0 of 20 restarts", crashed.state());
        assertEquals("Cannot run program \"missing\".", crashed.error());
        assertEquals(List.of(RestartServerAction.ACTION_ID), crashed.actions());
        assertEquals(List.of("Crashed", " · 0 of 20 restarts"), stateParts(node));
        assertEquals(SimpleTextAttributes.ERROR_ATTRIBUTES.getFgColor(), stateColor(node));
        assertEquals("the tab stays as it is", "Info", panel.getSelectedTabTitle(node));

        link(node, "See Errors").doClick();

        PlatformTestUtil.waitWithEventsDispatching("The link must select the tab Errors",
                () -> panel.getSelectedTabTitle(node).startsWith("Errors"), TIMEOUT);
    }

    public void testAFailedStartSaysItsCauseWithoutTheCommand() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started"));

        fail(languageServer, new CannotStartServerException("Error while starting language server 'x' (pid=1)",
                new IllegalStateException("Could not find tsserver")));
        assertEquals("Could not find tsserver.", awaitInfo(node, i -> i.error() != null).error());

        // The macros of the command are expanded there
        fail(languageServer, new CannotStartProcessException("The language server ended before it accepted a "
                + "connection: SocketStreamConnectionProvider [connect to localhost:5008, commandLine=server --token "
                + "secret [x]]"));
        assertEquals("The language server ended before it accepted a connection.",
                awaitInfo(node, i -> i.error() != null && i.error().startsWith("The language")).error());

        fail(languageServer, new CannotStartProcessException("Unable to start language server: "
                + "OSProcessStreamConnectionProvider [commandLine=server --token secret]"));
        assertEquals("Unable to start language server.",
                awaitInfo(node, i -> i.error() != null && i.error().startsWith("Unable")).error());

        fail(languageServer, new CannotStartProcessException("No connection within 5 s. Let it listen on localhost "
                + "instead. SocketStreamConnectionProvider [connect to 127.0.0.1:5007 or [::1]:5007, "
                + "commandLine=server --token secret]"));
        assertEquals("No connection within 5 s. Let it listen on localhost instead.",
                awaitInfo(node, i -> i.error() != null && i.error().startsWith("No connection")).error());

        // The language server of a plugin
        fail(languageServer, new CannotStartProcessException("Cannot run it: "
                + "ProcessStreamConnectionProvider [commands=[server, --token, secret], workingDir=/work]"));
        assertEquals("Cannot run it.",
                awaitInfo(node, i -> i.error() != null && i.error().startsWith("Cannot run")).error());
    }

    public void testTooManyFailedStartsSayWhy() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started"));
        languageServer.stopAndDisable();
        awaitInfo(node, i -> "Disabled".equals(i.state()));
        languageServer.setServerError(new CannotStartProcessException("Cannot run it"));
        var disabledByFailedStarts = LanguageServerWrapper.class.getDeclaredField("disabledByFailedStarts");
        disabledByFailedStarts.setAccessible(true);
        disabledByFailedStarts.set(languageServer, true);
        languageServer.updateStatus(ServerStatus.stopped);

        var info = awaitInfo(node, i -> i.error() != null);

        assertEquals("Disabled after 20 failed starts", info.state());
        assertEquals("Cannot run it.", info.error());
        assertEquals(List.of(EnableAndStartServerAction.ACTION_ID), info.actions());
        assertNotNull(link(node, "See Errors"));
        assertEquals("Disabled after 20 failed starts",
                panel.getInfoPanel(explorer.findNodeForServer(definition)).getInfo().state());

        // The user switched it off: the last error is no reason
        LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, false, project);
        try {
            languageServer.updateStatus(ServerStatus.stopped);
            assertNull(awaitInfo(node, i -> "Disabled in this project".equals(i.state())).error());
        } finally {
            LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, true, project);
        }
    }

    public void testALanguageServerWhichIsNotInstalledSaysHowToInstallIt() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started"));

        languageServer.updateStatus(ServerStatus.not_installed);
        // While the question whether to install it is open
        var asking = awaitInfo(node, i -> i.error() != null);
        assertEquals("Not installed", asking.state());
        assertEquals("name isn't installed, so it doesn't start. To install it, choose Install if Needed in its menu "
                + "in the LSP Consoles.", asking.error());
        assertFalse("the tab Errors has nothing yet", asking.inErrors());
        Color yellow = stateColor(node);
        assertFalse(yellow.equals(SimpleTextAttributes.ERROR_ATTRIBUTES.getFgColor()));
        assertFalse(yellow.equals(SimpleTextAttributes.GRAYED_ATTRIBUTES.getFgColor()));

        languageServer.reportNotInstalled(new ServerNotInstalledException("It isn't installed: run gem install it"));

        var info = awaitInfo(node, LanguageServerInfo::inErrors);
        assertEquals("Not installed", info.state());
        assertEquals(yellow, stateColor(node));
        assertNotNull(link(node, "See Errors"));
        assertEquals("It isn't installed: run gem install it.", info.error());
        assertEquals("Restart asks again", List.of(RestartServerAction.ACTION_ID), info.actions());
    }

    public void testClientFeaturesWhichFailLeaveTheTreeAndTheOtherTabs() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started"));

        definition.failing = true;
        languageServer.updateStatus(ServerStatus.starting);

        var info = awaitInfo(node, i -> i.rows().isEmpty());
        assertEquals("The IDE log says why its state can't be shown", info.state());
        assertEquals("starting pid:4711", node.getDisplayName());

        definition.failing = false;
        languageServer.updateStatus(ServerStatus.started);
        awaitInfo(node, i -> i.state().startsWith("Started"));
    }

    public void testADisabledLanguageServerWithoutAProcessDoesNotPromiseThatItStarts() {
        var infoPanel = panel.getInfoPanel(explorer.findNodeForServer(definition));
        var noProcess = LanguageServerBundle.message("lsp.console.info.no.process");
        assertTrue(labels(infoPanel).contains(noProcess));

        LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, false, project);
        try {
            PlatformTestUtil.waitWithEventsDispatching("The tab must show that the language server is disabled",
                    () -> "Disabled in this project".equals(infoPanel.getInfo().state()), TIMEOUT);
            assertFalse(labels(infoPanel).contains(noProcess));
        } finally {
            LanguageServerEnablement.setEnabled(definition, LanguageServerEnablement.Scope.PROJECT, true, project);
        }
    }

    public void testASelectedTextStaysSelectedWhenTheStateChanges() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started"));
        var mappings = text(node, "*.info-tab, *.info");
        mappings.select(0, 10);

        languageServer.updateStatus(ServerStatus.stopped);
        awaitInfo(node, i -> "Stopped".equals(i.state()));

        assertSame(mappings, text(node, "*.info-tab, *.info"));
        assertEquals("*.info-tab", mappings.getSelectedText());
    }

    public void testALanguageServerWhichTheUserCantStopHasNoActionsWhileItRuns() throws Exception {
        definition.canStopServerByUser = false;
        var languageServer = start();
        var node = processNode();

        awaitInfo(node, i -> i.state().startsWith("Started"));
        assertEmpty(panel.getInfoPanel(node).getInfo().actions());

        languageServer.updateStatus(ServerStatus.stopped);

        assertEquals(List.of(RestartServerAction.ACTION_ID),
                awaitInfo(node, i -> "Stopped".equals(i.state())).actions());
    }

    public void testTheContextMenuHasTheActionsOfTheInfoTab() throws Exception {
        start();
        var node = processNode();
        awaitInfo(node, i -> ACTIONS_WHILE_IT_RUNS.equals(i.actions()));
        explorer.selectAndExpand(node);

        List<AnAction> menu = List.of(explorer.createPopupActionGroup().getChildActionsOrStubs());

        assertEquals(ACTIONS_WHILE_IT_RUNS.stream().map(ActionManager.getInstance()::getAction).toList(),
                menu.subList(0, 2));
        assertEquals("the settings of its language server", 1,
                menu.stream().filter(EditServerAction.class::isInstance).count());
    }

    public void testTheInfoTabOfALanguageServerListsItsProcessesAndLeadsToThem() throws Exception {
        var serverNode = explorer.findNodeForServer(definition);
        var infoPanel = panel.getInfoPanel(serverNode);
        assertEquals(List.of(), infoPanel.getInfo().processes());

        var languageServer = start();
        var node = processNode();

        PlatformTestUtil.waitWithEventsDispatching(() -> "The process must run, but the tab has " + infoPanel.getInfo(),
                () -> infoPanel.getInfo().processes().size() == 1
                        && infoPanel.getInfo().processes().get(0).state()
                        .startsWith("Started · pid 4711 · connect to localhost:5008 · since "), TIMEOUT);
        assertSame(node, infoPanel.getInfo().processes().get(0).node());
        assertSame(languageServer, node.getLanguageServer());

        explorer.selectAndExpand(serverNode);
        UIUtil.findComponentsOfType(infoPanel, ActionLink.class).stream()
                .filter(link -> "name".equals(link.getText()))
                .findFirst().orElseThrow().doClick();

        assertSame(node, explorer.getTree().getLastSelectedPathComponent());
    }

    public void testAnInstallationShowsTheTabWhichItPrintsInUnlessAnotherOneWasSelected() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started"));

        languageServer.updateStatus(ServerStatus.installing);
        assertEmpty(awaitInfo(node, i -> "Installing".equals(i.state())).actions());
        assertEquals("LSP Trace", panel.getSelectedTabTitle(node));
        languageServer.updateStatus(ServerStatus.stopped);
        awaitInfo(node, i -> "Stopped".equals(i.state()));
        assertEquals("LSP Trace", panel.getSelectedTabTitle(node));

        // Which the user reads
        fail(languageServer, new CannotStartProcessException("Cannot run it"));
        awaitInfo(node, i -> i.error() != null);
        link(node, "See Errors").doClick();
        PlatformTestUtil.waitWithEventsDispatching("The link must select the tab Errors",
                () -> panel.getSelectedTabTitle(node).startsWith("Errors"), TIMEOUT);
        languageServer.updateStatus(ServerStatus.installing);
        awaitInfo(node, i -> "Installing".equals(i.state()));
        assertTrue(panel.getSelectedTabTitle(node).startsWith("Errors"));
    }

    public void testTheTraceLevelIsForThisRunOnly() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> new TraceLevel(ServerTrace.off, false).equals(i.trace()));
        assertFalse(labels(panel.getInfoPanel(node)).contains(ONLY_THIS_RUN));

        traceLevels(node).setSelectedItem(ServerTrace.messages);

        awaitInfo(node, i -> new TraceLevel(ServerTrace.messages, true).equals(i.trace()));
        assertTrue(labels(panel.getInfoPanel(node)).contains(ONLY_THIS_RUN));
        assertEquals(ServerTrace.messages, languageServer.getServerTrace());
        assertEquals(ServerTrace.off, languageServer.getSavedServerTrace());
        awaitNotification(definition.servers.get(0), "$/setTrace messages");

        // And back
        traceLevels(node).setSelectedItem(ServerTrace.off);
        awaitInfo(node, i -> new TraceLevel(ServerTrace.off, false).equals(i.trace()));
        assertFalse(labels(panel.getInfoPanel(node)).contains(ONLY_THIS_RUN));
        awaitNotification(definition.servers.get(0), "$/setTrace off");

        traceLevels(node).setSelectedItem(ServerTrace.messages);
        click(node, "Restart");

        awaitServer(2);
        awaitInfo(node, i -> i.state().startsWith("Started")
                && new TraceLevel(ServerTrace.off, false).equals(i.trace()));
        assertEquals("off", definition.servers.get(1).getInitializeParams().getTrace());
        assertEquals(ServerTrace.off, traceLevels(node).getSelectedItem());
    }

    public void testTheTraceLevelOfTheRunStaysAfterACrashAndEndsWithAStop() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started") && i.trace() != null);
        traceLevels(node).setSelectedItem(ServerTrace.verbose);

        definition.providers.get(0).crash();
        awaitInfo(node, i -> i.error() != null && "Crashed".equals(stateParts(node).get(0)));
        // As the next file, or feature, does
        languageServer.start();

        awaitServer(2);
        awaitInfo(node, i -> i.state().startsWith("Started")
                && new TraceLevel(ServerTrace.verbose, true).equals(i.trace()));
        assertEquals("verbose", definition.servers.get(1).getInitializeParams().getTrace());

        languageServer.stop().get(TIMEOUT, TimeUnit.SECONDS);

        assertEquals(ServerTrace.off, languageServer.getServerTrace());
        assertNull("nothing runs", awaitInfo(node, i -> "Stopped".equals(i.state())).trace());
    }

    public void testATraceLevelWhichIsSetWhileNothingRunsIsForTheNextRun() throws Exception {
        var languageServer = start();
        languageServer.stop().get(TIMEOUT, TimeUnit.SECONDS);

        languageServer.setServerTraceForThisRun(ServerTrace.verbose);
        languageServer.restart();

        awaitServer(2);
        languageServer.getInitializedServer().get(TIMEOUT, TimeUnit.SECONDS);
        assertEquals(ServerTrace.verbose, languageServer.getServerTrace());
        assertEquals("verbose", definition.servers.get(1).getInitializeParams().getTrace());
        languageServer.restart();

        awaitServer(3);
        languageServer.getInitializedServer().get(TIMEOUT, TimeUnit.SECONDS);
        assertEquals(ServerTrace.off, languageServer.getServerTrace());
        assertEquals("off", definition.servers.get(2).getInitializeParams().getTrace());
    }

    public void testATraceLevelWhichIsSetWhileTheLanguageServerStartsIsSentOnceItIsInitialized() throws Exception {
        var gate = new CompletableFuture<Void>();
        definition.initializeGate = gate;
        try {
            var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
            languageServer.start();
            awaitServer(1);

            languageServer.setServerTraceForThisRun(ServerTrace.verbose);
            gate.complete(null);

            var server = definition.servers.get(0);
            awaitNotification(server, "$/setTrace verbose");
            var notifications = server.getNotifications();
            assertTrue(notifications.toString(),
                    notifications.indexOf("initialized") < notifications.indexOf("$/setTrace verbose"));
            languageServer.getInitializedServer().get(TIMEOUT, TimeUnit.SECONDS);
            languageServer.stop();
            assertNotSame(ServerStatus.started, languageServer.getServerStatus());
            PlatformTestUtil.waitWithEventsDispatching("The level must end with the run",
                    () -> languageServer.getServerTrace() == ServerTrace.off, TIMEOUT);
        } finally {
            gate.complete(null);
        }
    }

    public void testAChangeOfTheSavedTraceLevelEndsTheOneOfTheNextRun() throws Exception {
        var languageServer = start();
        languageServer.stop().get(TIMEOUT, TimeUnit.SECONDS);
        languageServer.setServerTraceForThisRun(ServerTrace.verbose);
        try {
            setSavedTraceLevel(ServerTrace.messages);
            assertEquals(ServerTrace.messages, languageServer.getServerTrace());
        } finally {
            setSavedTraceLevel(ServerTrace.off);
        }
        assertEquals("the one of the next run doesn't return", ServerTrace.off, languageServer.getServerTrace());
    }

    public void testTheTraceLevelOnWhichTheListClosesCounts() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started") && i.trace() != null);
        var traceLevels = traceLevels(node);

        // As the arrow keys do
        traceLevels.firePopupMenuWillBecomeVisible();
        traceLevels.setSelectedItem(ServerTrace.messages);
        assertEquals(ServerTrace.off, languageServer.getServerTrace());
        // What changes meanwhile leaves the list open
        languageServer.updateStatus(ServerStatus.starting);
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertTrue(panel.getInfoPanel(node).getInfo().state().startsWith("Started"));
        languageServer.updateStatus(ServerStatus.started);
        traceLevels.setSelectedItem(ServerTrace.verbose);
        traceLevels.firePopupMenuWillBecomeInvisible();

        awaitInfo(node, i -> new TraceLevel(ServerTrace.verbose, true).equals(i.trace()));
        assertEquals(ServerTrace.verbose, languageServer.getServerTrace());
        awaitNotification(definition.servers.get(0), "$/setTrace verbose");
        assertFalse(definition.servers.get(0).getNotifications().contains("$/setTrace messages"));

        // Escape leaves the level as it is
        traceLevels.firePopupMenuWillBecomeVisible();
        traceLevels.setSelectedItem(ServerTrace.off);
        traceLevels.firePopupMenuCanceled();
        traceLevels.firePopupMenuWillBecomeInvisible();
        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(ServerTrace.verbose, traceLevels.getSelectedItem());
        assertEquals(ServerTrace.verbose, languageServer.getServerTrace());

        // A list which closes without a choice leaves the level which the settings got meanwhile
        traceLevels.firePopupMenuWillBecomeVisible();
        try {
            setSavedTraceLevel(ServerTrace.messages);
            traceLevels.firePopupMenuWillBecomeInvisible();
            awaitInfo(node, i -> new TraceLevel(ServerTrace.messages, false).equals(i.trace()));
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
            assertEquals(ServerTrace.messages, languageServer.getServerTrace());
            assertEquals(ServerTrace.messages, traceLevels.getSelectedItem());
        } finally {
            setSavedTraceLevel(ServerTrace.off);
        }
    }

    public void testALanguageServerWhichReplacesADisposedOneTakesOverTheTraceLevelOfTheNextRun() {
        var disposed = new LanguageServerWrapper(project, definition);
        var next = new LanguageServerWrapper(project, definition);
        try {
            disposed.setServerTraceForThisRun(ServerTrace.verbose);
            Disposer.dispose(disposed);

            next.takeOverServerTraceOfNextRun(disposed);

            assertEquals(ServerTrace.verbose, next.getServerTrace());
            assertEquals(ServerTrace.off, disposed.getServerTrace());
        } finally {
            Disposer.dispose(next);
        }
    }

    public void testAChangeOfTheSavedTraceLevelEndsTheOneOfTheRun() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> i.state().startsWith("Started") && i.trace() != null);
        traceLevels(node).setSelectedItem(ServerTrace.verbose);
        try {
            setSavedTraceLevel(ServerTrace.messages);
            awaitInfo(node, i -> new TraceLevel(ServerTrace.messages, false).equals(i.trace()));
            awaitNotification(definition.servers.get(0), "$/setTrace messages");

            // Back to what it was when the level of the run was chosen, which doesn't return
            setSavedTraceLevel(ServerTrace.off);
            awaitInfo(node, i -> new TraceLevel(ServerTrace.off, false).equals(i.trace()));
            awaitNotification(definition.servers.get(0), "$/setTrace off");
            assertEquals(ServerTrace.off, languageServer.getServerTrace());
        } finally {
            setSavedTraceLevel(ServerTrace.off);
        }
    }

    private void setSavedTraceLevel(@NotNull ServerTrace level) {
        ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(),
                new ProjectLanguageServerSettings.LanguageServerDefinitionSettings().setServerTrace(level));
    }

    private @NotNull ComboBox<?> traceLevels(@NotNull DefaultMutableTreeNode node) {
        return UIUtil.findComponentOfType(panel.getInfoPanel(node), ComboBox.class);
    }

    private void awaitServer(int number) {
        PlatformTestUtil.waitWithEventsDispatching("The language server must start again",
                () -> definition.servers.size() == number
                        && definition.servers.get(number - 1).getInitializeParams() != null, TIMEOUT);
    }

    private static void awaitNotification(@NotNull MockLanguageServer server, @NotNull String notification) {
        PlatformTestUtil.waitWithEventsDispatching("The language server must get " + notification,
                () -> server.getNotifications().contains(notification), TIMEOUT);
    }

    private @NotNull LanguageServerWrapper start() throws Exception {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.start();
        languageServer.getInitializedServer().get(TIMEOUT, TimeUnit.SECONDS);
        return languageServer;
    }

    private @NotNull LanguageServerProcessTreeNode processNode() {
        PlatformTestUtil.waitWithEventsDispatching("The view must show the process", () -> {
            var serverNode = explorer.findNodeForServer(definition);
            return serverNode != null && serverNode.getActiveProcessTreeNode() != null;
        }, TIMEOUT);
        return explorer.findNodeForServer(definition).getActiveProcessTreeNode();
    }

    private @NotNull LanguageServerInfo awaitInfo(@NotNull LanguageServerProcessTreeNode node,
                                                  @NotNull Predicate<LanguageServerInfo> condition) {
        var infoPanel = panel.getInfoPanel(node);
        PlatformTestUtil.waitWithEventsDispatching(() -> "The Info tab shows " + infoPanel.getInfo(),
                () -> condition.test(infoPanel.getInfo()), TIMEOUT);
        return infoPanel.getInfo();
    }

    private @NotNull List<JButton> buttons(@NotNull DefaultMutableTreeNode node) {
        // A link is a button too, and so is the arrow of the list of the trace levels
        return UIUtil.findComponentsOfType(panel.getInfoPanel(node), JButton.class).stream()
                .filter(button -> !(button instanceof ActionLink) && !(button.getParent() instanceof ComboBox))
                .toList();
    }

    private void click(@NotNull DefaultMutableTreeNode node, @NotNull String text) {
        buttons(node).stream().filter(button -> text.equals(button.getText())).findFirst().orElseThrow().doClick();
    }

    private void fail(@NotNull LanguageServerWrapper languageServer, @NotNull LanguageServerException error) {
        languageServer.setServerError(error);
        languageServer.updateStatus(ServerStatus.stopped);
        LanguageServerLifecycleManager.getInstance(project).onError(languageServer, error);
    }

    private @NotNull JTextArea text(@NotNull DefaultMutableTreeNode node, @NotNull String text) {
        return UIUtil.findComponentsOfType(panel.getInfoPanel(node), JTextArea.class).stream()
                .filter(area -> text.equals(area.getText()))
                .findFirst().orElseThrow();
    }

    private static @NotNull List<String> labels(@NotNull JComponent component) {
        return UIUtil.findComponentsOfType(component, JLabel.class).stream().map(JLabel::getText).toList();
    }

    private @NotNull List<String> stateParts(@NotNull DefaultMutableTreeNode node) {
        List<String> parts = new ArrayList<>();
        for (var iterator = state(node).iterator(); iterator.hasNext(); ) {
            parts.add(iterator.next());
        }
        return parts;
    }

    /**
     * Returns the color of the first word of the state.
     */
    private @NotNull Color stateColor(@NotNull DefaultMutableTreeNode node) {
        var iterator = state(node).iterator();
        iterator.next();
        return iterator.getTextAttributes().getFgColor();
    }

    private @NotNull SimpleColoredComponent state(@NotNull DefaultMutableTreeNode node) {
        return UIUtil.findComponentsOfType(panel.getInfoPanel(node), SimpleColoredComponent.class).stream()
                .filter(component -> "state".equals(component.getName()))
                .findFirst().orElseThrow();
    }

    private @NotNull ActionLink link(@NotNull LanguageServerProcessTreeNode node, @NotNull String text) {
        Stream<ActionLink> links = UIUtil.findComponentsOfType(panel.getInfoPanel(node), ActionLink.class).stream();
        return links.filter(link -> text.equals(link.getText())).findFirst().orElseThrow();
    }

    private static void invoke(@NotNull LanguageServerWrapper languageServer, @NotNull String name) throws Exception {
        var method = LanguageServerWrapper.class.getDeclaredMethod(name);
        method.setAccessible(true);
        method.invoke(languageServer);
    }

    /**
     * The connection to a process with a pid, over a socket.
     */
    private static final class SocketConnectionProvider extends MockConnectionProvider implements ProcessDataProvider {

        private final List<Runnable> unexpectedStopHandlers = new CopyOnWriteArrayList<>();
        private volatile boolean crashed;

        SocketConnectionProvider(@NotNull MockLanguageServer server) {
            super(server);
        }

        @Override
        public void addUnexpectedServerStopHandler(Runnable handler) {
            unexpectedStopHandlers.add(handler);
        }

        @Override
        public boolean isAlive() {
            return !crashed;
        }

        void crash() {
            crashed = true;
            stop();
            unexpectedStopHandlers.forEach(Runnable::run);
        }

        @Override
        public @NotNull Long getPid() {
            return 4711L;
        }

        @Override
        public @NotNull List<String> getCommands() {
            return List.of("info-server", "--token=a secret");
        }

        @Override
        public @NotNull String getConnectionDescription() {
            return "connect to localhost:5008";
        }
    }

    private static final class InfoDefinition extends MockLanguageServerDefinition {

        final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
        final List<SocketConnectionProvider> providers = new CopyOnWriteArrayList<>();
        volatile CompletableFuture<Void> initializeGate;
        volatile boolean canStopServerByUser = true;
        volatile boolean failing;

        InfoDefinition() {
            super("info-tab-server", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            server.getInitializeResult().setServerInfo(new ServerInfo("Info server", "1.2.3"));
            servers.add(server);
            if (initializeGate != null) {
                var gate = server.holdInitialize();
                initializeGate.thenRun(() -> gate.complete(null));
            }
            var provider = new SocketConnectionProvider(server);
            providers.add(provider);
            return provider;
        }

        @Override
        public @NotNull LSPClientFeatures createClientFeatures() {
            return new LSPClientFeatures() {
                @Override
                public boolean canStopServerByUser() {
                    if (failing) {
                        throw new IllegalStateException("The plugin fails");
                    }
                    return canStopServerByUser;
                }
            };
        }
    }
}
