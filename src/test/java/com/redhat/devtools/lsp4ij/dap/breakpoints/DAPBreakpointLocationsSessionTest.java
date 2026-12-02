/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.breakpoints;

import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.ConfigurationType;
import com.intellij.execution.executors.DefaultDebugExecutor;
import com.intellij.execution.runners.ExecutionEnvironmentBuilder;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.LeakHunter;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.xdebugger.XDebugSession;
import com.intellij.xdebugger.XDebugSessionListener;
import com.intellij.xdebugger.XDebuggerManager;
import com.intellij.xdebugger.XDebuggerUtil;
import com.intellij.xdebugger.breakpoints.XLineBreakpointType;
import com.redhat.devtools.lsp4ij.dap.DAPDebugProcess;
import com.redhat.devtools.lsp4ij.dap.DebugAdapterManager;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.configurations.DAPRunConfiguration;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.eclipse.lsp4j.debug.Breakpoint;
import org.eclipse.lsp4j.debug.BreakpointLocation;
import org.eclipse.lsp4j.debug.BreakpointLocationsArguments;
import org.eclipse.lsp4j.debug.BreakpointLocationsResponse;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsResponse;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.concurrency.Promise;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * The variants of a DAP breakpoint on a line come from the 'breakpointLocations' request of a running DAP session
 * (#2110): the whole line and each location, and a breakpoint on a location sends its column.
 */
public class DAPBreakpointLocationsSessionTest extends HeavyPlatformTestCase {

    /**
     * Bounds the waits for the session and the DAP server, so that a test fails instead of hanging.
     */
    private static final int BOUND_SECONDS = 120;
    private static final String SERVER_ID = "dap-breakpoint-locations-test";
    private static final String CODE = "foo(() => bar(), x => baz(x));\nqux();\n";

    private LocationsServer server;
    private XDebugSession session;
    private UserDefinedDebugAdapterServerDefinition definition;
    private Path dir;
    private VirtualFile file;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // A DAP server for JavaScript files, which the session of the test is of
        definition = new UserDefinedDebugAdapterServerDefinition(SERVER_ID, "Breakpoint locations test", "unused",
                List.of(), List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of("*.js"), null)));
        DebugAdapterManager.getInstance().addDebugAdapterServerWithoutNotification(definition);
        dir = Files.createTempDirectory("dap-breakpoint-locations-");
        var path = dir.resolve("app.js");
        Files.writeString(path, CODE);
        file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
        assertNotNull(file);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            if (session != null && !session.isStopped()) {
                session.stop();
            }
            if (server != null) {
                server.close();
            }
            DebugAdapterManager.getInstance().removeDebugAdapterServer(definition);
            // Through the VFS, which first finishes the writes of the file that IntelliJ 2026.3 makes in the background,
            // as the save of its document: a file deleted under them makes them fail, which fails the test
            if (file != null && file.isValid()) {
                WriteAction.runAndWait(() -> file.delete(this));
            }
            FileUtil.delete(dir.toFile());
        } finally {
            super.tearDown();
        }
    }

    public void testTheVariantsOfALineAreTheWholeLineAndEachLocation() throws Exception {
        debug(true);
        var type = type();

        var variants = variants(type, 0);

        assertEquals(List.of("Line", "foo(() => bar(), x => baz(x));", "bar()", "baz(x)"),
                variants.stream().map(XLineBreakpointType.XLineBreakpointVariant::getText).toList());
        assertEquals(Arrays.asList(null, new TextRange(0, 30), new TextRange(10, 15), new TextRange(22, 28)),
                variants.stream().map(XLineBreakpointType.XLineBreakpointVariant::getHighlightRange).toList());
        assertEquals("the synchronous variants, as IntelliJ 2024.2's inline breakpoints ask for them, are those of the answer",
                List.of("Line", "foo(() => bar(), x => baz(x));", "bar()", "baz(x)"),
                type.computeVariants(getProject(), XDebuggerUtil.getInstance().createPosition(file, 0)).stream()
                        .map(XLineBreakpointType.XLineBreakpointVariant::getText).toList());
        assertEmpty("a line with one location has no variants", variants(type, 1));
    }

    public void testABreakpointOnALocationSendsItsColumn() throws Exception {
        debug(true);
        var type = type();
        var variants = variants(type, 0);
        var bar = variants.get(2);

        var breakpoint = WriteAction.compute(() -> XDebuggerManager.getInstance(getProject()).getBreakpointManager()
                .addLineBreakpoint(type, file.getUrl(), 0, (DAPBreakpointProperties) bar.createProperties()));

        PlatformTestUtil.waitWithEventsDispatching("the DAP server gets the breakpoint on its column",
                () -> server.sentBreakpoints().contains("1:11"), BOUND_SECONDS);
        assertEquals(new TextRange(10, 15), type.getHighlightRange(breakpoint));
        assertTrue(type.variantAndBreakpointMatch(breakpoint, bar));
        assertFalse("the breakpoint isn't on the whole line", type.variantAndBreakpointMatch(breakpoint, variants.get(0)));
    }

    public void testTheTypeDoesNotKeepAStoppedSession() throws Exception {
        debug(true);
        var type = type();
        assertSize(4, variants(type, 0));
        var stopped = new CompletableFuture<Void>();
        session.addSessionListener(new XDebugSessionListener() {
            @Override
            public void sessionStopped() {
                stopped.complete(null);
            }
        });

        session.stop();
        PlatformTestUtil.waitWithEventsDispatching("the session stops", stopped::isDone, BOUND_SECONDS);

        // The type lives as long as the IDE, and remembers the locations that a session gave only until it stops
        LeakHunter.checkLeak(type, DAPDebugProcess.class);
    }

    public void testAnAnswerForAnEarlierTextGivesNoVariants() throws Exception {
        debug(true);
        var type = type();
        var answer = new CompletableFuture<Void>();
        server.answer = answer;
        var document = ReadAction.compute(() -> FileDocumentManager.getInstance().getDocument(file));
        assertNotNull(document);
        // The file of the test is in a temporary directory, outside the project, which the edit reaches by its path and
        // by its canonical path, which on macOS is under /private/var
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), dir.toString(), dir.toRealPath().toString());

        Promise<List<? extends XLineBreakpointType<DAPBreakpointProperties>.XLineBreakpointVariant>> variants =
                type.computeVariantsAsync(getProject(), XDebuggerUtil.getInstance().createPosition(file, 0));
        PlatformTestUtil.waitWithEventsDispatching("the DAP server is asked for the locations",
                () -> !server.locationRequests.isEmpty(), BOUND_SECONDS);
        // The line changes while the answer comes: its columns are those of the earlier text
        WriteCommandAction.runWriteCommandAction(getProject(), () -> {
            document.insertString(0, "  ");
            FileDocumentManager.getInstance().saveDocument(document);
        });
        answer.complete(null);
        PlatformTestUtil.waitWithEventsDispatching("the variants are computed",
                () -> variants.getState() != Promise.State.PENDING, BOUND_SECONDS);

        assertEmpty(Objects.requireNonNull(variants.blockingGet(1, TimeUnit.SECONDS)));
        assertEmpty("nor are its locations kept", type.computeVariants(getProject(),
                XDebuggerUtil.getInstance().createPosition(file, 0)));
    }

    public void testADAPServerWhichDoesNotAnswerGivesNoVariants() throws Exception {
        debug(true);
        // The DAP server never answers the 'breakpointLocations' request
        server.answer = new CompletableFuture<>();

        assertEmpty("the breakpoint is on the whole line", variants(type(), 0));
        assertEquals(List.of(1), List.copyOf(server.locationRequests));
    }

    public void testADAPServerWithoutTheRequestGivesNoVariants() throws Exception {
        debug(false);

        assertEmpty(variants(type(), 0));
        assertEquals(0, server.locationRequests.size());
    }

    private static @NotNull DAPBreakpointType type() {
        return Objects.requireNonNull(XDebuggerUtil.getInstance().findBreakpointType(DAPBreakpointType.class));
    }

    private @NotNull List<? extends XLineBreakpointType<DAPBreakpointProperties>.XLineBreakpointVariant> variants(
            @NotNull DAPBreakpointType type, int line) throws Exception {
        Promise<List<? extends XLineBreakpointType<DAPBreakpointProperties>.XLineBreakpointVariant>> variants =
                type.computeVariantsAsync(getProject(), XDebuggerUtil.getInstance().createPosition(file, line));
        PlatformTestUtil.waitWithEventsDispatching("the variants are computed",
                () -> variants.getState() != Promise.State.PENDING, BOUND_SECONDS);
        return Objects.requireNonNull(variants.blockingGet(1, TimeUnit.SECONDS));
    }

    /**
     * Starts debugging, attached to a new {@link LocationsServer}, and waits until the session is configured.
     */
    private void debug(boolean supportsBreakpointLocations) throws Exception {
        server = new LocationsServer(supportsBreakpointLocations);
        var type = Arrays.stream(ConfigurationType.CONFIGURATION_TYPE_EP.getExtensions())
                .filter(t -> t.getId().equals("DAPConfiguration")).findFirst().orElseThrow();
        var settings = RunManager.getInstance(getProject()).createConfiguration("locations", type.getConfigurationFactories()[0]);
        var configuration = (DAPRunConfiguration) settings.getConfiguration();
        configuration.setServerId(SERVER_ID);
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
     * A DAP server which gives the locations of the first line of the code: the line, "bar()" and "baz(x)", and one
     * location for the other lines.
     */
    private static class LocationsServer implements IDebugProtocolServer {

        private final ServerSocket serverSocket;
        private final boolean supportsBreakpointLocations;
        private final CompletableFuture<Void> configured = new CompletableFuture<>();
        private final List<Integer> locationRequests = new CopyOnWriteArrayList<>();
        private final List<SetBreakpointsArguments> setBreakpoints = new CopyOnWriteArrayList<>();
        // Completes when the DAP server answers the 'breakpointLocations' request
        private volatile CompletableFuture<Void> answer = CompletableFuture.completedFuture(null);
        private volatile IDebugProtocolClient client;

        LocationsServer(boolean supportsBreakpointLocations) throws IOException {
            this.supportsBreakpointLocations = supportsBreakpointLocations;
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

        /**
         * Returns the breakpoints that the client sent, as "line:column".
         */
        @NotNull List<String> sentBreakpoints() {
            return setBreakpoints.stream()
                    .flatMap(arguments -> Arrays.stream(arguments.getBreakpoints()))
                    .map(breakpoint -> breakpoint.getLine() + ":" + breakpoint.getColumn())
                    .toList();
        }

        @Override
        public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
            var capabilities = new Capabilities();
            capabilities.setSupportsConfigurationDoneRequest(true);
            capabilities.setSupportsBreakpointLocationsRequest(supportsBreakpointLocations);
            return CompletableFuture.completedFuture(capabilities);
        }

        @Override
        public CompletableFuture<BreakpointLocationsResponse> breakpointLocations(BreakpointLocationsArguments args) {
            locationRequests.add(args.getLine());
            var response = new BreakpointLocationsResponse();
            response.setBreakpoints(args.getLine() == 1
                    ? new BreakpointLocation[]{location(1, 1, null), location(1, 11, 16), location(1, 23, 29)}
                    : new BreakpointLocation[]{location(args.getLine(), 1, null)});
            return answer.thenApply(answered -> response);
        }

        private static @NotNull BreakpointLocation location(int line, int column, Integer endColumn) {
            var location = new BreakpointLocation();
            location.setLine(line);
            location.setColumn(column);
            location.setEndColumn(endColumn);
            return location;
        }

        @Override
        public CompletableFuture<SetBreakpointsResponse> setBreakpoints(SetBreakpointsArguments args) {
            setBreakpoints.add(args);
            var response = new SetBreakpointsResponse();
            response.setBreakpoints(Arrays.stream(args.getBreakpoints()).map(sourceBreakpoint -> {
                var breakpoint = new Breakpoint();
                breakpoint.setVerified(true);
                return breakpoint;
            }).toArray(Breakpoint[]::new));
            return CompletableFuture.completedFuture(response);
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
