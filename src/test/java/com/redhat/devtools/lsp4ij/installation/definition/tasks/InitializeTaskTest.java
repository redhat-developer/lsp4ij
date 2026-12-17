/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.testFramework.TestApplicationManager;
import com.intellij.util.net.NetUtils;
import com.redhat.devtools.lsp4ij.dap.definitions.userdefined.UserDefinedDebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.installation.CommandLineUpdater;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.logging.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * Tests that the {@code initialize} task of an installer counts a language server or a debug adapter as installed only
 * once it answers {@code initialize}, that it ends the server it started then, and that it leaves no process behind
 * (#1957).
 */
public class InitializeTaskTest {

    // Long enough for a JVM to start on a slow machine, for the servers which answer
    private static final int ANSWER_TIMEOUT = 30_000;
    // For the servers which don't answer, whose tests wait for all of it: long enough for the JVM of the server to start
    // and to get initialize on a slow machine, which the tests assert
    private static final int NO_ANSWER_TIMEOUT = 5_000;
    private static final String TRACE = "Test debug adapter listening at: ${address}:${port}";
    // For the servers which end once asked to: as long as a slow machine takes to answer the end and to end, instead of
    // the 2 s each for a user, after which the task destroys a server, which may not have read all it was sent then
    private static final Duration END_TIMEOUT = Duration.ofSeconds(30);
    // For the server which answers shutdown but doesn't end, whose test waits for all of it: as long as a slow machine
    // takes to read exit
    private static final Duration STAY_END_TIMEOUT = Duration.ofSeconds(10);

    private Path record;

    @BeforeClass
    public static void initPlatform() {
        TestApplicationManager.getInstance();
    }

    @Before
    public void createRecord() throws Exception {
        record = Files.createTempFile("lsp4ij-initialize", ".txt");
        Files.delete(record);
    }

    @After
    public void deleteRecord() throws Exception {
        Files.deleteIfExists(record);
    }

    // Language servers

    @Test
    public void testALanguageServerWhichAnswersInitializeIsInstalledAndGetsShutdownAndExit() throws Exception {
        var context = context(languageServer(command("lsp", "answer")));

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the language server answers initialize: " + context.printed);
        assertEquals(List.of("initialize", "shutdown", "exit"), received());
        assertTrue(context.printed.contains("The server answered initialize (test-server 1.0)."), context.printed.toString());
        assertGone();
    }

    @Test
    public void testALanguageServerWhichAnswersInitializeWithAnErrorIsInstalledAndTheConsoleSaysSo() throws Exception {
        var context = context(languageServer(command("lsp", "error")));

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "an error shows that the language server runs: " + context.printed);
        assertTrue(context.printed.stream().anyMatch(line -> line.contains("answered initialize with an error")
                && line.contains("test error")), context.printed.toString());
        assertEquals(List.of("initialize", "shutdown", "exit"), received());
        assertGone();
    }

    @Test
    public void testALanguageServerWhichNeverAnswersIsNotInstalledAfterTheTimeoutAndIsDestroyed() throws Exception {
        var context = context(languageServer(command("lsp", "silent")));

        long start = System.nanoTime();
        assertFalse(check(NO_ANSWER_TIMEOUT, context), "a language server which doesn't answer isn't installed");
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) >= NO_ANSWER_TIMEOUT, "it waits for the timeout");
        assertEquals(List.of("initialize"), received());
        assertTrue(context.printed.contains("The server didn't answer initialize within " + NO_ANSWER_TIMEOUT + " ms."),
                context.printed.toString());
        assertGone();
    }

    @Test
    public void testALanguageServerWhichEndsAtOnceIsNotInstalledWithoutWaitingForTheTimeout() throws Exception {
        var context = context(languageServer(command("lsp", "exit")));

        long start = System.nanoTime();
        assertFalse(check(ANSWER_TIMEOUT, context), "a language server which ends isn't installed");
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < ANSWER_TIMEOUT, "it doesn't wait for the timeout");
        assertGone();
    }

    @Test
    public void testACommandWhichSendsBackWhatItGetsIsNotALanguageServer() throws Exception {
        var context = context(languageServer(command("lsp", "echo")));

        assertFalse(check(ANSWER_TIMEOUT, context), "the error which comes back is the task's own: " + context.printed);
        assertTrue(context.printed.stream().anyMatch(line -> line.contains("as cat does")), context.printed.toString());
        assertGone();
    }

    @Test
    public void testACommandWhichDoesNotExistIsNotInstalled() {
        var context = context(languageServer("lsp4ij-no-such-language-server --stdio"));

        assertFalse(check(ANSWER_TIMEOUT, context), "a command which doesn't exist isn't installed");
        assertTrue(context.printed.stream().anyMatch(line -> line.startsWith("The server can't be started")),
                context.printed.toString());
    }

    @Test
    public void testALanguageServerWhichDoesNotEndOnceAskedToIsDestroyed() throws Exception {
        var context = context(languageServer(command("lsp", "stay")));
        var task = task(ANSWER_TIMEOUT);
        // The server answers shutdown, so the task sends exit at once, and then waits for all of the time, since the
        // server doesn't end: long enough for a slow machine to read exit, which the 2 s of a user weren't on Windows
        task.setEndTimeout(STAY_END_TIMEOUT);

        assertTrue(task.run(context), "the language server answers initialize: " + context.printed);
        assertEquals(List.of("initialize", "shutdown", "exit"), received());
        assertTrue(context.printed.contains("The server didn't end once asked to: its process is destroyed."),
                context.printed.toString());
        assertGone();
    }

    @Test
    public void testTheLanguageServerIsDestroyedWhenTheInstallationIsCancelled() throws Exception {
        var context = context(languageServer(command("lsp", "silent")));
        var indicator = new EmptyProgressIndicator();
        context.setProgressIndicator(indicator);
        var canceller = Executors.newSingleThreadExecutor();
        try {
            // Once the server got initialize, while the task waits for its answer
            canceller.execute(() -> {
                if (awaitReceived("initialize")) {
                    indicator.cancel();
                }
            });
            long start = System.nanoTime();
            assertThrows(ProcessCanceledException.class, () -> check(ANSWER_TIMEOUT, context));
            assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < ANSWER_TIMEOUT, "the cancellation ends the wait");
        } finally {
            canceller.shutdownNow();
        }
        assertGone();
    }

    @Test
    public void testALanguageServerWhichLSP4IJStartsOverASocketIsCheckedOverTheSocket() throws Exception {
        var server = languageServer(command("lsp", "answer", "listen", UserDefinedTransport.PORT_MACRO));
        server.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_CONNECT, null, 0));
        var context = context(server);

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the language server answers initialize over the socket: " + context.printed);
        assertEquals(List.of("initialize", "shutdown", "exit"), received());
        assertGone();
    }

    @Test
    public void testALanguageServerWhichLSP4IJStartsAndWhichConnectsToLSP4IJIsCheckedOverTheSocket() throws Exception {
        var server = languageServer(command("lsp", "answer", "connect", UserDefinedTransport.PORT_MACRO));
        server.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.START_AND_ACCEPT, null, 0));
        var context = context(server);

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the language server answers initialize over the socket: " + context.printed);
        assertEquals(List.of("initialize", "shutdown", "exit"), received());
        assertGone();
    }

    @Test
    public void testALanguageServerWhichRunsAlreadyIsNeitherStartedNorEnded() {
        var server = languageServer(command("lsp", "answer"));
        server.setTransport(UserDefinedTransport.of(UserDefinedTransport.Mode.ATTACH, "127.0.0.1", 9));
        var context = context(server);

        assertTrue(check(NO_ANSWER_TIMEOUT, context), "LSP4IJ doesn't start it, so it doesn't check it");
        assertFalse(Files.exists(record), "the command doesn't run");
    }

    @Test
    public void testAnInstallerWhichDoesNotKnowHowTheServerStartsCannotCheckIt() {
        var context = context(new CommandLineUpdater() {
            @Override
            public String getCommandLine() {
                return command("lsp", "answer");
            }

            @Override
            public void setCommandLine(String commandLine) {
            }
        });

        assertFalse(check(NO_ANSWER_TIMEOUT, context), "the task doesn't know what to start");
        assertFalse(Files.exists(record), "the command doesn't run");
    }

    // Debug adapters

    @Test
    public void testADebugAdapterWhichAnswersInitializeIsInstalledAndGetsDisconnect() throws Exception {
        var context = context(debugAdapter(command("dap", "answer"), null));

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the debug adapter answers initialize: " + context.printed);
        assertEquals(List.of("initialize", "disconnect"), received());
        assertGone();
    }

    @Test
    public void testADebugAdapterWhichAnswersInitializeWithAnErrorIsInstalled() throws Exception {
        var context = context(debugAdapter(command("dap", "error"), null));

        assertTrue(check(ANSWER_TIMEOUT, context), "an error shows that the debug adapter runs: " + context.printed);
        assertTrue(context.printed.stream().anyMatch(line -> line.contains("answered initialize with an error")),
                context.printed.toString());
        assertGone();
    }

    @Test
    public void testADebugAdapterWhichPrintsWhereItListensIsCheckedOverASocket() throws Exception {
        var context = context(debugAdapter(command("dap", "answer", "listen", "0", "print"), TRACE));

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the debug adapter answers initialize over the socket: " + context.printed);
        assertEquals(List.of("initialize", "disconnect"), received());
        assertGone();
    }

    @Test
    public void testADebugAdapterWhichListensOnThePortOfItsCommandIsCheckedOverASocket() throws Exception {
        var context = context(debugAdapter(command("dap", "answer", "listen", "${port}"), null));

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the debug adapter answers initialize over the socket: " + context.printed);
        assertEquals(List.of("initialize", "disconnect"), received());
        assertGone();
    }

    @Test
    public void testADebugAdapterWithASocketOnAFixedPortIsCheckedOverASocketToThatPort() throws Exception {
        // The command doesn't take the port: the debug adapter listens on it by itself, as its transport says (#2563)
        int port = NetUtils.findAvailableSocketPort();
        var server = debugAdapter(command("dap", "answer", "listen", String.valueOf(port)), null);
        server.setTransport(new UserDefinedTransport(UserDefinedTransport.Mode.START_AND_CONNECT, null, port));
        var context = context(server);

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the debug adapter answers initialize over the socket: " + context.printed);
        assertEquals(List.of("initialize", "disconnect"), received());
        assertGone();
    }

    @Test
    public void testADebugAdapterWhichTalksOverItsStandardInputAndOutputIsCheckedThereWithoutWaitingForItsPattern()
            throws Exception {
        // It never prints the line of its pattern, which only says that it is ready (#2563)
        var server = debugAdapter(command("dap", "answer"), TRACE);
        server.setTransport(UserDefinedTransport.STDIO);
        var context = context(server);

        assertTrue(checkAServerWhichEnds(ANSWER_TIMEOUT, context),
                "the debug adapter answers initialize over its standard input and output: " + context.printed);
        assertEquals(List.of("initialize", "disconnect"), received());
        assertGone();
    }

    @Test
    public void testADebugAdapterWhichNeverAnswersIsNotInstalledAfterTheTimeoutAndIsDestroyed() throws Exception {
        var context = context(debugAdapter(command("dap", "silent"), null));

        assertFalse(check(NO_ANSWER_TIMEOUT, context), "a debug adapter which doesn't answer isn't installed");
        assertEquals(List.of("initialize"), received());
        assertGone();
    }

    @Test
    public void testADebugAdapterWhichNeverPrintsWhereItListensIsNotInstalledAndIsDestroyed() throws Exception {
        var context = context(debugAdapter(command("dap", "silent"), TRACE));

        assertFalse(check(NO_ANSWER_TIMEOUT, context), "a debug adapter which never listens isn't installed");
        assertTrue(context.printed.contains("The server didn't start within " + NO_ANSWER_TIMEOUT + " ms."),
                context.printed.toString());
        assertGone();
    }

    @Test
    public void testACommandWhichSendsBackWhatItGetsIsNotADebugAdapter() throws Exception {
        var context = context(debugAdapter(command("dap", "echo"), null));

        assertFalse(check(ANSWER_TIMEOUT, context), "the error which comes back is the task's own: " + context.printed);
        assertGone();
    }

    @Test
    public void testADebugAdapterWithoutCommandIsNotInstalled() {
        var context = context(debugAdapter("", null));

        assertFalse(check(NO_ANSWER_TIMEOUT, context), "a debug adapter without command can't be started");
    }

    private static boolean check(int timeout, @NotNull InstallerContext context) {
        return task(timeout).run(context);
    }

    /**
     * Checks a server which answers initialize and ends once asked to, and gives it {@link #END_TIMEOUT} to answer the
     * end, and then to end.
     */
    private static boolean checkAServerWhichEnds(int timeout, @NotNull InstallerContext context) {
        var task = task(timeout);
        task.setEndTimeout(END_TIMEOUT);
        return task.run(context);
    }

    private static @NotNull InitializeTask task(int timeout) {
        var descriptor = new ServerInstallerDescriptor("test", false, new InstallerTaskRegistry());
        return new InitializeTask(null, "Check that the server starts", null, null, timeout, descriptor);
    }

    private static @NotNull UserDefinedLanguageServerDefinition languageServer(@NotNull String command) {
        return new UserDefinedLanguageServerDefinition("initialize-test", "Initialize test", null, command, Map.of(),
                true, null, null);
    }

    private static @NotNull UserDefinedDebugAdapterServerDefinition debugAdapter(@NotNull String command,
                                                                                 @Nullable String debugServerReadyPattern) {
        var server = new UserDefinedDebugAdapterServerDefinition("initialize-test", "Initialize test", command, List.of(),
                List.of());
        server.setIncludeSystemEnvironmentVariables(true);
        server.setDebugServerReadyPattern(debugServerReadyPattern);
        return server;
    }

    private static @NotNull RecordingContext context(@NotNull CommandLineUpdater server) {
        var context = new RecordingContext();
        context.setCommandLineUpdater(server);
        return context;
    }

    private @NotNull String command(@NotNull String protocol, @NotNull String behavior, @NotNull String... args) {
        return InitializeTestServer.commandLine(protocol, behavior, record, args);
    }

    /**
     * Returns the methods or commands which the test server got.
     */
    private @NotNull List<String> received() throws Exception {
        return Files.readAllLines(record).stream()
                .filter(line -> !line.startsWith("pid "))
                .toList();
    }

    /**
     * Waits until the test server got the given method or command, and returns true then, or false if it doesn't get it
     * within 30 seconds, or if the wait is interrupted.
     */
    private boolean awaitReceived(@NotNull String name) {
        try {
            for (long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(30); ; Thread.sleep(10)) {
                if (Files.exists(record) && Files.readAllLines(record).contains(name)) {
                    return true;
                }
                if (System.nanoTime() - end >= 0) {
                    return false;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /**
     * Asserts that the process of the test server is gone.
     */
    private void assertGone() throws Exception {
        long pid = Files.readAllLines(record).stream()
                .filter(line -> line.startsWith("pid "))
                .map(line -> Long.parseLong(line.substring("pid ".length())))
                .findFirst()
                .orElseThrow();
        // The task waits for the process to end, which the system then reaps
        var process = ProcessHandle.of(pid);
        if (process.isEmpty()) {
            return;
        }
        try {
            process.get().onExit().get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            fail("the process " + pid + " must be gone");
        }
    }

    /**
     * A context of the check of an installer which keeps what the task prints.
     */
    private static final class RecordingContext extends InstallerContext {

        private final List<String> printed = new CopyOnWriteArrayList<>();

        RecordingContext() {
            super(null, InstallerAction.CHECK);
        }

        // Each line that the task prints goes through it, whatever the level of the log
        @Override
        public void print(@Nullable String message, @NotNull ConsoleViewContentType contentType,
                          @NotNull Level logLevel) {
            if (message != null) {
                printed.add(message);
            }
            super.print(message, contentType, logLevel);
        }
    }
}
