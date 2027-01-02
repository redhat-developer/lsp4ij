/*******************************************************************************
 * Copyright (c) 2027 Red Hat Inc. and others.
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

import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.ValidationInfo;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.ui.PortField;
import com.intellij.ui.UiInterceptors;
import com.intellij.ui.components.JBCheckBox;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerExplorer;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerInfo;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerInfo.Row;
import com.redhat.devtools.lsp4ij.console.explorer.LanguageServerProcessTreeNode;
import com.redhat.devtools.lsp4ij.console.explorer.RestartWithDebugDialog;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.RestartWithDebugServerAction;
import com.redhat.devtools.lsp4ij.console.explorer.actions.StopServerAction;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockConnectionProvider;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import com.redhat.devtools.lsp4ij.server.JavaDebugRun;
import com.redhat.devtools.lsp4ij.server.JavaProcessCommandBuilder;
import com.redhat.devtools.lsp4ij.server.ProcessDataProvider;
import com.redhat.devtools.lsp4ij.server.SocketStreamConnectionProvider;
import com.redhat.devtools.lsp4ij.server.StreamConnectionProvider;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Restart with Debug... of a process in the LSP Consoles: it starts the language server of a plugin once with a debug
 * port, which isn't saved (#3077).
 */
public class LSPConsoleRestartWithDebugTest extends LSPCodeInsightFixtureTestCase {

    // Only ends a hang: a wait whose condition is met returns at once
    private static final int TIMEOUT = 60;

    private static final List<String> WITH_DEBUG = List.of(RestartServerAction.ACTION_ID, StopServerAction.ACTION_ID,
            RestartWithDebugServerAction.ACTION_ID);

    private Project project;
    private DebugDefinition definition;
    private LSPConsoleToolWindowPanel panel;
    private LanguageServerExplorer explorer;

    public LSPConsoleRestartWithDebugTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        project = myFixture.getProject();
        definition = new DebugDefinition();
        LanguageServersRegistry.getInstance().addServerDefinition(project, definition, List.of(
                ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.debug-restart"), null)));
        panel = new LSPConsoleToolWindowPanel(project);
        explorer = panel.getExplorer();
        PlatformTestUtil.waitWithEventsDispatching("The view must show the language server",
                () -> explorer.findNodeForServer(definition) != null, TIMEOUT);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            UiInterceptors.clear();
            definition.stopGate.complete(null);
            definition.startGate.complete(null);
            definition.createGate.complete(null);
            Disposer.dispose(panel);
            definition.setEnabled(true, project);
            for (var languageServer : LanguageServiceAccessor.getInstance(project).getStartedServers()) {
                if (languageServer.getServerDefinition() == definition) {
                    languageServer.stop();
                }
            }
            definition.servers.forEach(MockLanguageServer::waitBeforeTearDown);
            LanguageServersRegistry.getInstance().removeServerDefinition(project, definition);
            // The light project, and its settings, outlive the test
            ProjectLanguageServerSettings.getInstance(project).getState().myState.remove(definition.getId());
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheProcessHasTheDebugPortForOneStartOnly() throws Exception {
        var languageServer = start();
        var node = processNode();
        var info = awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        assertNull(debugPort(info));
        assertEquals(List.of("Restart", "Stop", "Restart with Debug..."),
                buttons(node).stream().map(JButton::getText).toList());
        assertNull(jdwp(0));
        int port = freePort();

        answer(dialog -> {
            assertEquals("The default of the IDE", new JavaDebugRun.Options(5005, false), dialog.getOptions());
            choose(dialog, port, false);
        });
        clickRestartWithDebug(node);

        awaitStart(languageServer, 2);
        assertEquals(jdwp(port, false), jdwp(1));
        assertEquals(port + ", only for this run", debugPort(awaitInfo(node, i -> debugPort(i) != null)));
        assertNull("nothing is saved", ProjectLanguageServerSettings.getInstance(project)
                .getLanguageServerSettings(definition.getId()));

        // LSP4IJ starts a crashed language server again by itself
        definition.providers.get(1).crash();
        languageServer.getInitializedServer();
        awaitStart(languageServer, 3);
        assertNull(jdwp(2));
        awaitInfo(node, i -> i.state().startsWith("Started") && debugPort(i) == null);
    }

    public void testARestartEndsTheDebugPort() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, false));
        awaitStart(languageServer, 2);
        assertEquals(jdwp(5005, false), jdwp(1));

        languageServer.restart();

        awaitStart(languageServer, 3);
        assertNull(jdwp(2));
        awaitInfo(node, i -> i.state().startsWith("Started") && debugPort(i) == null);
    }

    public void testTheDialogStartsWithTheSavedValuesWhichTheNextStartHasAgain() throws Exception {
        var saved = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        saved.setDebugPort("1044");
        saved.setDebugSuspend(true);
        ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(), saved);
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        assertEquals(jdwp(1044, true), jdwp(0));
        int port = freePort();

        answer(dialog -> {
            assertEquals(new JavaDebugRun.Options(1044, true), dialog.getOptions());
            choose(dialog, port, false);
        });
        clickRestartWithDebug(node);
        awaitStart(languageServer, 2);
        assertEquals(jdwp(port, false), jdwp(1));

        languageServer.restart();

        awaitStart(languageServer, 3);
        assertEquals(jdwp(1044, true), jdwp(2));
    }

    public void testCancelLeavesTheProcessAsItIs() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));

        answer(dialog -> dialog.close(RestartWithDebugDialog.CANCEL_EXIT_CODE));
        clickRestartWithDebug(node);

        PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
        assertEquals(ServerStatus.started, languageServer.getServerStatus());
        assertEquals(1, definition.providers.size());
    }

    public void testAProcessWhichWaitsForADebuggerSaysSo() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        definition.initializeGate = new CompletableFuture<>();
        // As for a language server which connects to a socket, whose start returns only once it is connected
        definition.startGate = new CompletableFuture<>();
        definition.stopGate = new CompletableFuture<>();
        try {
            languageServer.restartWithDebug(new JavaDebugRun.Options(5005, true));
            // The tab already shows the status, which stays the same when the wait for the debugger begins
            awaitInfo(node, i -> "Starting".equals(i.state()) && "5005, only for this run".equals(debugPort(i)));
            definition.stopGate.complete(null);

            awaitInfo(node, i -> "5005, only for this run. The language server waits for a debugger."
                    .equals(debugPort(i)));
            assertEquals("it can restart again while it waits", WITH_DEBUG,
                    awaitInfo(node, i -> !i.actions().isEmpty()).actions());
        } finally {
            definition.startGate.complete(null);
            definition.initializeGate.complete(null);
        }
        awaitInfo(node, i -> "5005, only for this run".equals(debugPort(i)));
    }

    public void testALanguageServerWhichConnectsToASocketHasTheTimeToWaitForADebugger() throws Exception {
        doTestSocket(false);
    }

    public void testACommandWhichGetsThePortOfTheSocketHasTheTimeToWaitForADebuggerToo() throws Exception {
        // The plugin creates it while the process starts, as the command line of startAndAccept and startAndConnect
        definition.java = false;
        doTestSocket(true);
    }

    private void doTestSocket(boolean createsCommandAtStart) throws Exception {
        var languageServer = start();
        processNode();
        var timeouts = new CopyOnWriteArrayList<Duration>();
        definition.socketProvider = () -> new SocketStreamConnectionProvider(
                SocketStreamConnectionProvider.Direction.ACCEPT, null, 0, port -> new GeneralCommandLine("java")) {
            @Override
            public void start() throws CannotStartProcessException {
                if (createsCommandAtStart) {
                    new JavaProcessCommandBuilder(project, definition.getId()).setJar("server.jar").create();
                }
                timeouts.add(getStartTimeout());
                throw new CannotStartProcessException("It only tells its timeout");
            }
        };

        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, true));

        PlatformTestUtil.waitWithEventsDispatching("The language server must start",
                () -> !timeouts.isEmpty(), TIMEOUT);
        assertEquals(Duration.ofDays(1), timeouts.get(0));
    }

    public void testTheStartWaitsForTheEndOfTheProcessBefore() throws Exception {
        var languageServer = start();
        processNode();
        // Its port can be the same one, without which the new process ends at once
        definition.stopGate = new CompletableFuture<>();
        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, false));
        PlatformTestUtil.waitWithEventsDispatching("The language server must start",
                () -> languageServer.getServerStatus() == ServerStatus.starting, TIMEOUT);

        definition.stopGate.complete(null);

        awaitStart(languageServer, 2);
        assertEquals(List.of("create", "stopped", "create"), definition.events.subList(0, 3));
        assertEquals(jdwp(5005, false), jdwp(1));
    }

    public void testARestartWithTheDebugPortOfTheSettingsWaitsForTheEndOfTheProcessBefore() throws Exception {
        saveDebugPort();
        doTestRestart(List.of("create", "stopped", "create"));
    }

    private void saveDebugPort() {
        var saved = new ProjectLanguageServerSettings.LanguageServerDefinitionSettings();
        saved.setDebugPort("5005");
        ProjectLanguageServerSettings.getInstance(project).updateSettings(definition.getId(), saved);
    }

    public void testARestartWithoutADebugPortStartsAtOnce() throws Exception {
        doTestRestart(List.of("create", "create", "stopped"));
    }

    private void doTestRestart(List<String> expected) throws Exception {
        boolean waits = "stopped".equals(expected.get(1));
        var languageServer = start();
        processNode();
        definition.stopGate = new CompletableFuture<>();

        languageServer.restart();

        PlatformTestUtil.waitWithEventsDispatching("The language server must start", () -> waits
                ? languageServer.getServerStatus() == ServerStatus.starting : definition.events.size() == 2, TIMEOUT);
        definition.stopGate.complete(null);
        awaitStart(languageServer, 2);
        PlatformTestUtil.waitWithEventsDispatching("The process before must end",
                () -> definition.events.contains("stopped"), TIMEOUT);
        assertEquals(expected, definition.events.subList(0, 3));
    }

    public void testTheStartWaitsUntilTheProcessBeforeIsGone() throws Exception {
        doTestProcess(languageServer -> languageServer.restartWithDebug(new JavaDebugRun.Options(5005, true)));
    }

    public void testARestartWithTheDebugPortOfTheSettingsWaitsUntilTheProcessBeforeIsGone() throws Exception {
        saveDebugPort();
        doTestProcess(LanguageServerWrapper::restart);
    }

    public void testARestartWaitsForAProcessWhichWasBeingCreated() throws Exception {
        saveDebugPort();
        // Its connection knows it only once the stop has waited for its creation
        definition.pidOnceStopped = true;
        doTestProcess(LanguageServerWrapper::restart);
    }

    private void doTestProcess(Consumer<LanguageServerWrapper> restart) throws Exception {
        // A stop only asks the process to end
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                PathManager.getJarPathForClass(WaitingProcess.class), WaitingProcess.class.getName())
                .redirectErrorStream(true).start();
        try {
            definition.process = process;
            var languageServer = start();
            restart.accept(languageServer);
            PlatformTestUtil.waitWithEventsDispatching("The language server must start",
                    () -> languageServer.getServerStatus() == ServerStatus.starting, TIMEOUT);
            assertFalse("nothing waits for a debugger yet", languageServer.isWaitingForDebugger());

            process.getOutputStream().close();

            awaitStart(languageServer, 2);
            assertEquals(List.of("create", "stopped", "create"), definition.events.subList(0, 3));
        } finally {
            process.destroyForcibly();
        }
    }

    public void testAStopWhileTheStartWaitsEndsIt() throws Exception {
        var languageServer = start();
        processNode();
        definition.stopGate = new CompletableFuture<>();
        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, false));
        PlatformTestUtil.waitWithEventsDispatching("The language server must start",
                () -> languageServer.getServerStatus() == ServerStatus.starting, TIMEOUT);

        languageServer.stop();
        definition.stopGate.complete(null);

        PlatformTestUtil.waitWithEventsDispatching("The language server must stop",
                () -> languageServer.getServerStatus() == ServerStatus.stopped
                        && definition.events.contains("stopped"), TIMEOUT);
        assertEquals(1, definition.providers.size());
        assertNull(languageServer.getDebugOptionsOfThisRun());
    }

    public void testAStopWhileThePluginCreatesTheConnectionStartsNoProcess() throws Exception {
        var languageServer = start();
        processNode();
        definition.createGate = new CompletableFuture<>();
        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, true));
        PlatformTestUtil.waitWithEventsDispatching("The plugin must create the connection",
                () -> definition.events.stream().filter("create"::equals).count() == 2, TIMEOUT);

        languageServer.stop();
        definition.createGate.complete(null);

        PlatformTestUtil.waitWithEventsDispatching("The connection must be stopped",
                () -> definition.providers.size() == 2 && definition.providers.get(1).stopped, TIMEOUT);
        assertFalse(definition.providers.get(1).started);
    }

    public void testACommandWhichThePluginKeptSaysThatItHasNoDebugPort() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        definition.java = false;

        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, false));

        awaitStart(languageServer, 2);
        awaitInfo(node, i -> i.state().startsWith("Started") && debugPort(i) == null
                && !i.actions().contains(RestartWithDebugServerAction.ACTION_ID));
        // The language server keeps the line until the tool window, which this view isn't in, shows it
        panel.showPendingLogs(node, languageServer);
        PlatformTestUtil.waitWithEventsDispatching("The tab Server Log must say so",
                () -> panel.getTabTitles(node).contains("Server Log (1)"), TIMEOUT);
    }

    public void testALanguageServerWhichDoesNotUseTheDebugPortHasNoRestartWithDebug() throws Exception {
        definition.java = false;
        start();
        var node = processNode();

        awaitInfo(node, i -> List.of(RestartServerAction.ACTION_ID, StopServerAction.ACTION_ID).equals(i.actions())
                && i.state().startsWith("Started"));
    }

    public void testAStoppedProcessCanStartWithDebug() throws Exception {
        var languageServer = start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        languageServer.stop();

        awaitInfo(node, i -> i.state().equals("Stopped") && List.of(RestartServerAction.ACTION_ID,
                RestartWithDebugServerAction.ACTION_ID).equals(i.actions()));
        languageServer.restartWithDebug(new JavaDebugRun.Options(5005, false));
        awaitStart(languageServer, 2);
        assertEquals(jdwp(5005, false), jdwp(1));
    }

    public void testTheContextMenuHasItToo() throws Exception {
        start();
        var node = processNode();
        awaitInfo(node, i -> WITH_DEBUG.equals(i.actions()));
        explorer.selectAndExpand(node);

        assertContainsElements(List.of(explorer.createPopupActionGroup().getChildActionsOrStubs()),
                ActionManager.getInstance().getAction(RestartWithDebugServerAction.ACTION_ID));
    }

    public void testTheDialogRefusesAPortWhichAnotherProcessListensOn() throws Exception {
        var languageServer = start();
        try (var other = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            int port = other.getLocalPort();
            var dialog = new RestartWithDebugDialog(languageServer);
            try {
                choose(dialog, port, false);
                var problem = validate(dialog);
                assertNotNull(problem);
                assertTrue(problem, problem.startsWith("Port " + port + " can't be used: "));

                // Its own, which it gives back before it starts again
                definition.commandOfTheProcess = List.of(jdwp(port, false));
                languageServer.restart();
                awaitStart(languageServer, 2);
                assertNull(validate(dialog));

                // No longer once it ended, although the language server keeps the command
                languageServer.stop();
                PlatformTestUtil.waitWithEventsDispatching("The language server must stop",
                        () -> languageServer.getServerStatus() == ServerStatus.stopped, TIMEOUT);
                assertNotNull(validate(dialog));
            } finally {
                Disposer.dispose(dialog.getDisposable());
            }
        }
    }

    private static @Nullable String validate(@NotNull RestartWithDebugDialog dialog) throws Exception {
        var method = RestartWithDebugDialog.class.getDeclaredMethod("doValidate");
        method.setAccessible(true);
        var problem = (ValidationInfo) method.invoke(dialog);
        return problem != null ? problem.message : null;
    }

    private void answer(@NotNull Consumer<RestartWithDebugDialog> answer) {
        UiInterceptors.register(new UiInterceptors.UiInterceptor<>(RestartWithDebugDialog.class) {
            @Override
            protected void doIntercept(@NotNull RestartWithDebugDialog dialog) {
                answer.accept(dialog);
                if (!dialog.isDisposed()) {
                    dialog.close(RestartWithDebugDialog.OK_EXIT_CODE);
                }
            }
        });
    }

    private static void choose(@NotNull RestartWithDebugDialog dialog, int port, boolean suspend) {
        // A dialog has no content pane in a headless test
        var form = (JComponent) dialog.getPreferredFocusedComponent().getParent();
        UIUtil.findComponentOfType(form, PortField.class).setNumber(port);
        UIUtil.findComponentOfType(form, JBCheckBox.class).setSelected(suspend);
    }

    private static int freePort() throws IOException {
        try (var socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static @NotNull String jdwp(int port, boolean suspend) {
        return "-agentlib:jdwp=transport=dt_socket,server=y,suspend=" + (suspend ? "y" : "n") + ",address=" + port;
    }

    /**
     * Returns the debug argument of the given start, or null if it has none.
     */
    private @Nullable String jdwp(int start) {
        return definition.providers.get(start).getCommands().stream()
                .filter(argument -> argument.startsWith("-agentlib:jdwp="))
                .findFirst().orElse(null);
    }

    private static @Nullable String debugPort(@NotNull LanguageServerInfo info) {
        return info.rows().stream().filter(row -> "Debug port:".equals(row.label())).map(Row::value)
                .findFirst().orElse(null);
    }

    private @NotNull LanguageServerWrapper start() throws Exception {
        var languageServer = LanguageServiceAccessor.getInstance(project).forceCreateServer(definition);
        languageServer.start();
        languageServer.getInitializedServer().get(TIMEOUT, TimeUnit.SECONDS);
        return languageServer;
    }

    private void awaitStart(@NotNull LanguageServerWrapper languageServer, int number) {
        PlatformTestUtil.waitWithEventsDispatching("The language server must start again",
                () -> definition.providers.size() == number
                        && languageServer.getServerStatus() == ServerStatus.started, TIMEOUT);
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

    private @NotNull List<JButton> buttons(@NotNull LanguageServerProcessTreeNode node) {
        return UIUtil.findComponentsOfType(panel.getInfoPanel(node), JButton.class).stream()
                .filter(button -> button.getName() != null && button.getName().startsWith("lsp.console.explorer."))
                .toList();
    }

    private void clickRestartWithDebug(@NotNull LanguageServerProcessTreeNode node) {
        buttons(node).stream().filter(button -> RestartWithDebugServerAction.ACTION_ID.equals(button.getName()))
                .findFirst().orElseThrow().doClick();
    }

    /**
     * A process which runs until its standard input closes.
     */
    public static final class WaitingProcess {

        public static void main(String[] args) throws IOException {
            while (System.in.read() != -1) {
                // Goes on
            }
        }
    }

    /**
     * The connection of a language server whose plugin builds its command.
     */
    private final class CommandConnectionProvider extends MockConnectionProvider implements ProcessDataProvider {

        private final List<Runnable> unexpectedStopHandlers = new CopyOnWriteArrayList<>();
        private final List<String> commands;
        private volatile boolean crashed;
        private volatile boolean started;
        private volatile boolean stopped;

        CommandConnectionProvider(@NotNull MockLanguageServer server, @NotNull List<String> commands) {
            super(server);
            this.commands = commands;
        }

        @Override
        public void addUnexpectedServerStopHandler(Runnable handler) {
            unexpectedStopHandlers.add(handler);
        }

        @Override
        public void start() throws CannotStartProcessException {
            started = true;
            definition.startGate.join();
            super.start();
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
        public void stop() {
            definition.stopGate.join();
            super.stop();
            if (!stopped) {
                stopped = true;
                definition.events.add("stopped");
            }
        }

        @Override
        public @Nullable Long getPid() {
            var process = definition.process;
            return process != null && definition.providers.indexOf(this) == 0
                    && (stopped || !definition.pidOnceStopped) ? process.pid() : null;
        }

        @Override
        public @NotNull List<String> getCommands() {
            return commands;
        }
    }

    private final class DebugDefinition extends MockLanguageServerDefinition {

        final List<MockLanguageServer> servers = new CopyOnWriteArrayList<>();
        final List<CommandConnectionProvider> providers = new CopyOnWriteArrayList<>();
        final List<String> events = new CopyOnWriteArrayList<>();
        volatile CompletableFuture<Void> initializeGate;
        volatile CompletableFuture<Void> stopGate = CompletableFuture.completedFuture(null);
        volatile CompletableFuture<Void> startGate = CompletableFuture.completedFuture(null);
        volatile boolean pidOnceStopped;
        volatile CompletableFuture<Void> createGate = CompletableFuture.completedFuture(null);
        volatile Supplier<StreamConnectionProvider> socketProvider;
        volatile List<String> commandOfTheProcess;
        volatile Process process;
        volatile boolean java = true;

        DebugDefinition() {
            super("debug-restart-server", false);
        }

        @Override
        public @NotNull StreamConnectionProvider createConnectionProvider(@NotNull Project project) {
            events.add(process != null && !providers.isEmpty() && process.isAlive() ? "create too early" : "create");
            createGate.join();
            var server = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
            servers.add(server);
            if (initializeGate != null) {
                var gate = server.holdInitialize();
                initializeGate.thenRun(() -> gate.complete(null));
            }
            // As the plugin of a language server which runs with Java does
            var commands = java ? new JavaProcessCommandBuilder(project, getId()).setJar("server.jar").create()
                    : List.of("node", "server.js");
            if (socketProvider != null) {
                return socketProvider.get();
            }
            var provider = new CommandConnectionProvider(server,
                    commandOfTheProcess != null ? commandOfTheProcess : commands);
            providers.add(provider);
            return provider;
        }
    }
}
