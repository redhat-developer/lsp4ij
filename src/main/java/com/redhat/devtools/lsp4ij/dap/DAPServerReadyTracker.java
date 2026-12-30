/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.execution.process.ProcessEvent;
import com.intellij.execution.process.ProcessHandler;
import com.intellij.execution.process.ProcessListener;
import com.intellij.execution.process.ProcessOutputType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Key;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.dap.configurations.extractors.NetworkAddressExtractor;
import com.redhat.devtools.lsp4ij.dap.descriptors.DebugAdapterDescriptor;
import com.redhat.devtools.lsp4ij.dap.descriptors.ServerReadyConfig;
import com.redhat.devtools.lsp4ij.internal.LoopbackAddresses;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * Tracker to notify that DAP server is ready to consume by DAP clients.
 * (DAP server is started and can be listened to a given port if DAP server uses Socket).
 * <p>
 * A DAP server which is waited for with its ready pattern, and which prints lines, but none that matches it, and then
 * nothing for {@link #READY_PATTERN_TIMEOUT}, fails the tracker with a {@link NotReadyException}, which names the
 * pattern and the last lines that the DAP server printed (#2633). A DAP server which prints nothing, as one which
 * installs or compiles what it needs before it starts, as the Julia template's does on its first run, and one which
 * goes on printing, are waited for as long as they take.
 */
public class DAPServerReadyTracker extends CompletableFuture<Void> implements ProcessListener {

    private static final Key<DAPServerReadyTracker> SERVER_READY_TRACKER_KEY = Key.create("dap.server.ready");

    /**
     * How long the client waits, after the last line which the DAP server printed, for a line which matches its ready
     * pattern: as long as vscode-go waits for Delve's {@code DAP server listening at:}, and as the {@code initialize}
     * task of an installer waits for a server.
     */
    static final Duration READY_PATTERN_TIMEOUT = Duration.ofSeconds(30);
    // How many of the last lines which the DAP server printed the failure shows, of at most so many characters, as for
    // the end of the error output of a DAP server which exits at start
    private static final int MAX_PRINTED_LINES = DAPAdapterExitListener.MAX_LINES;
    private static final int MAX_PRINTED_CHARS = 4000;

    // The wait for a line which matches the ready pattern, and the clock which measures it, which only a test changes
    private static volatile @NotNull Duration readyPatternTimeout = READY_PATTERN_TIMEOUT;
    private static volatile @NotNull LongSupplier readyPatternClock = System::nanoTime;

    private final @NotNull ServerReadyConfig config;
    private final @NotNull ProcessHandler processHandler;
    private final @NotNull DebugMode debugMode;
    private @Nullable String address;
    private @Nullable Integer port;
    private boolean foundedTrace;
    // Read once, so that a test which changes them changes them for the trackers which it creates afterwards only
    private final @NotNull Duration readyTimeout = readyPatternTimeout;
    private final @NotNull LongSupplier clock = readyPatternClock;
    // The end of what the DAP server printed on its standard output and error, for the failure of a DAP server whose
    // ready line doesn't come, and when it printed last. This lock also guards the fields below it
    private final StringBuilder printed = new StringBuilder();
    private long lastPrintedNanos;
    // The check whether the DAP server has printed nothing for the timeout, which its first line schedules
    private @Nullable ScheduledFuture<?> idleCheck;
    private boolean tracking = true;

    public DAPServerReadyTracker(@NotNull ServerReadyConfig config,
                                 @NotNull DebugMode debugMode,
                                 @NotNull ProcessHandler processHandler) {
        this.config = config;
        this.debugMode = debugMode;
        this.processHandler = processHandler;
        this.port = config.getPort() != null ? config.getPort() : DebugAdapterDescriptor.getServerPort(processHandler);
        this.address = config.getAddress();
        processHandler.addProcessListener(this);
        processHandler.putUserData(SERVER_READY_TRACKER_KEY, this);
    }

    @Nullable
    public Integer getPort() {
        return port;
    }

    @Nullable
    public String getAddress() {
        return address;
    }

    public CompletableFuture<Void> track() {
        if (waitForTimeout()) {
            //  Wait for some timeout...
            return this;
        }
        if (debugMode == DebugMode.ATTACH) {
            // "attach" mode, DAP client can be connected to the server now
            onServerReady();
            return this;
        }
        if (debugServerReadyPattern(null)) {
            return this;
        }
        if (port == null) {
            onServerReady();
            return this;
        }
        // wait for available socket...
        CompletableFuture.supplyAsync(() -> {
            while (!DAPServerReadyTracker.this.isDone()) {
                // The tracker future has not been cancelled
                // Check if socket is available for the given port
                if (isSocketAvailable(address, port)) {
                    // The socket is available, notify onServerReady
                    break;
                }
            }
            return null;
        }).thenRun(() -> onServerReady());
        return this;
    }

    /**
     * Returns true if the port of the host takes a connection on one of the host's addresses, or without a host, on one
     * of the loopback addresses, 127.0.0.1 and ::1, which the client then connects to.
     */
    static boolean isSocketAvailable(@Nullable String host, int port) {
        List<InetAddress> addresses;
        try {
            addresses = LoopbackAddresses.of(host);
        } catch (UnknownHostException e) {
            return false;
        }
        for (InetAddress address : addresses) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(address, port), TransportStreams.SocketTransportStreams.CONNECT_TIMEOUT_MILLIS);
                return true;
            } catch (IOException e) {
                // Not on this address: the next one
            }
        }
        return false;
    }

    private void onServerReady() {
        stopTracking();
        super.complete(null);
    }

    private void stopTracking() {
        synchronized (printed) {
            tracking = false;
            cancelIdleCheck();
        }
        processHandler.removeProcessListener(this);
        processHandler.putUserData(SERVER_READY_TRACKER_KEY, null);
    }

    /**
     * Keeps what the DAP server printed, and when, for the failure of a DAP server whose ready line doesn't come. Its
     * first line starts the check whether it prints nothing for the timeout, which each further line puts off.
     */
    private void keepPrinted(@NotNull String text) {
        synchronized (printed) {
            if (!tracking) {
                return;
            }
            printed.append(text);
            if (printed.length() > MAX_PRINTED_CHARS) {
                printed.delete(0, printed.length() - MAX_PRINTED_CHARS);
            }
            lastPrintedNanos = clock.getAsLong();
            if (idleCheck == null) {
                idleCheck = scheduleIdleCheck(readyTimeout.toNanos());
            }
        }
    }

    private @NotNull ScheduledFuture<?> scheduleIdleCheck(long delayNanos) {
        return AppExecutorUtil.getAppScheduledExecutorService()
                .schedule(this::checkIdle, delayNanos, TimeUnit.NANOSECONDS);
    }

    // Guarded by printed
    private void cancelIdleCheck() {
        if (idleCheck != null) {
            idleCheck.cancel(false);
            idleCheck = null;
        }
    }

    /**
     * Fails the tracker with a {@link NotReadyException} if the DAP server, which has printed a line which doesn't
     * match its ready pattern, has printed nothing since for the timeout, and checks again when the timeout would pass
     * otherwise.
     */
    private void checkIdle() {
        NetworkAddressExtractor pattern = config.getDebugServerReadyPattern();
        List<String> printedLines;
        synchronized (printed) {
            if (!tracking || idleCheck == null || pattern == null) {
                return;
            }
            long remainingNanos = readyTimeout.toNanos() - (clock.getAsLong() - lastPrintedNanos);
            cancelIdleCheck();
            if (remainingNanos > 0) {
                // Not yet, as it printed since: the timeout counts from its last line
                idleCheck = scheduleIdleCheck(remainingNanos);
                return;
            }
            // A line which comes from now on doesn't put the failure off
            tracking = false;
            printedLines = getPrintedLines();
        }
        stopTracking();
        completeExceptionally(new NotReadyException(pattern.getPattern(), readyTimeout, printedLines));
    }

    /**
     * Returns the failure of a DAP server which printed lines, none of which matches its ready pattern, and then
     * nothing for the timeout, or null if the tracker hasn't failed so.
     *
     * @return the failure, or null.
     */
    @Nullable
    NotReadyException getNotReadyFailure() {
        return state() == State.FAILED && exceptionNow() instanceof NotReadyException notReady ? notReady : null;
    }

    /**
     * Returns the last lines which the DAP server printed on its standard output and error, stripped, without blank
     * lines.
     *
     * @return the last lines which the DAP server printed, or none.
     */
    @NotNull
    List<String> getPrintedLines() {
        String text;
        synchronized (printed) {
            text = printed.toString();
        }
        List<String> lines = text.lines()
                .map(String::strip)
                .filter(line -> !line.isEmpty())
                .toList();
        return lines.subList(Math.max(0, lines.size() - MAX_PRINTED_LINES), lines.size());
    }

    /**
     * Sets how long the trackers which are created from now on wait, after the last line which the DAP server printed,
     * for a line which matches the ready pattern, until the given disposable is disposed, so that a test of a DAP
     * server whose line doesn't come doesn't wait {@link #READY_PATTERN_TIMEOUT}.
     *
     * @param timeout          how long to wait.
     * @param parentDisposable the disposable whose disposal restores the timeout before.
     */
    @TestOnly
    static void setReadyPatternTimeout(@NotNull Duration timeout, @NotNull Disposable parentDisposable) {
        Duration previous = readyPatternTimeout;
        readyPatternTimeout = timeout;
        Disposer.register(parentDisposable, () -> readyPatternTimeout = previous);
    }

    /**
     * Sets the clock, in nanoseconds, which the trackers which are created from now on measure how long the DAP server
     * has printed nothing with, until the given disposable is disposed, so that a test decides when the timeout has
     * passed ({@link #checkIdleNow()}), whatever the speed of the machine.
     *
     * @param nanos            the clock.
     * @param parentDisposable the disposable whose disposal restores the clock before.
     */
    @TestOnly
    static void setReadyPatternClock(@NotNull LongSupplier nanos, @NotNull Disposable parentDisposable) {
        LongSupplier previous = readyPatternClock;
        readyPatternClock = nanos;
        Disposer.register(parentDisposable, () -> readyPatternClock = previous);
    }

    /**
     * Checks now, as the scheduled check does, whether the DAP server has printed nothing for the timeout since its
     * last line, by the clock of the tracker, and fails the tracker if it has.
     */
    @TestOnly
    void checkIdleNow() {
        checkIdle();
    }

    @Override
    public boolean cancel(boolean mayInterruptIfRunning) {
        stopTracking();
        try {
            return super.cancel(mayInterruptIfRunning);
        } catch (Throwable e) {
            // Ignore any error while cancelling
            return false;
        }
    }

    @NotNull
    public static DAPServerReadyTracker getServerReadyTracker(@NotNull ProcessHandler processHandler) {
        return processHandler.getUserData(SERVER_READY_TRACKER_KEY);
    }

    @Override
    public void startNotified(@NotNull ProcessEvent event) {
        waitForTimeout();
    }

    @Override
    @SuppressWarnings("rawtypes") // The parameter of the ProcessListener of IntelliJ is raw
    public void onTextAvailable(@NotNull ProcessEvent event, @NotNull Key outputType) {
        if (config.getDebugServerReadyPattern() != null
                && (ProcessOutputType.isStdout(outputType) || ProcessOutputType.isStderr(outputType))) {
            // Not the command line, which the process handler prints as system output. Rather than wait for good,
            // while the DAP server waits for its client, for a DAP server which prints, but never the line, as one
            // whose pattern doesn't match what it prints (#2633)
            keepPrinted(event.getText());
        }
        debugServerReadyPattern(event.getText());
    }

    private boolean waitForTimeout() {
        Integer connectTimeout = config.getConnectTimeout();
        if (connectTimeout != null) {
            if (processHandler.isStartNotified()) {
                // The process is started
                CompletableFuture.runAsync(() -> {
                    try {
                        // Wait for some ms...
                        Thread.sleep(connectTimeout);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }).thenRun(() -> onServerReady()); // then notify that server is ready
            }
            return true;
        }
        return false;
    }

    private boolean debugServerReadyPattern(@Nullable String text) {
        try {
            if (!foundedTrace) {
                NetworkAddressExtractor trackTrace = config.getDebugServerReadyPattern();
                if (trackTrace != null) {
                    var result = trackTrace.extract(text);
                    if (result.matches()) {
                        // ex : text=DAP server listening at: 127.0.0.1:61537. A DAP server which talks over its standard
                        // input and output only says that it is ready: the client connects to no address and no port
                        // of its line (#2563)
                        if (port == null && config.isAddressFromReadyPattern()) {
                            String extractedPort = result.port();
                            if (extractedPort != null) {
                                // ex: extractedPort=61537
                                port = Integer.valueOf(extractedPort);
                            }
                        }
                        if (address == null && config.isAddressFromReadyPattern()) {
                            address = result.address();
                        }
                        foundedTrace = true;
                    }
                }
                return trackTrace != null;
            }
        } finally {
            if (foundedTrace) {
                onServerReady();
            }
        }
        return false;
    }

    /**
     * The failure of a DAP server which printed lines, none of which matches its ready pattern, and then nothing for
     * the timeout: the session reports it as a DAP server which didn't start, with the pattern and the last lines which
     * the DAP server printed.
     */
    static final class NotReadyException extends Exception {

        private final @NotNull String pattern;
        private final @NotNull Duration timeout;
        private final @NotNull List<String> printedLines;

        NotReadyException(@NotNull String pattern, @NotNull Duration timeout, @NotNull List<String> printedLines) {
            super("The DAP server printed no line which matches its ready pattern '" + pattern + "', and nothing for "
                    + timeout.toMillis() + " ms after its last line");
            this.pattern = pattern;
            this.timeout = timeout;
            this.printedLines = List.copyOf(printedLines);
        }

        /**
         * @return the ready pattern, as it was given.
         */
        @NotNull String getPattern() {
            return pattern;
        }

        /**
         * @return how long the client waited, after the last line which the DAP server printed, for a line which
         * matches the pattern.
         */
        @NotNull Duration getTimeout() {
            return timeout;
        }

        /**
         * @return the last lines which the DAP server printed on its standard output and error, stripped, without
         * blank lines, or none if it printed only blank lines.
         */
        @NotNull List<String> getPrintedLines() {
            return printedLines;
        }
    }
}
