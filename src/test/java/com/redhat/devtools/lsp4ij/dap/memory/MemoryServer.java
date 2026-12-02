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

import org.eclipse.lsp4j.debug.CancelArguments;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.ContinueArguments;
import org.eclipse.lsp4j.debug.ContinueResponse;
import org.eclipse.lsp4j.debug.ContinuedEventArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.MemoryEventArguments;
import org.eclipse.lsp4j.debug.ReadMemoryArguments;
import org.eclipse.lsp4j.debug.ReadMemoryResponse;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.SetVariableArguments;
import org.eclipse.lsp4j.debug.SetVariableResponse;
import org.eclipse.lsp4j.debug.StackFrame;
import org.eclipse.lsp4j.debug.StackTraceArguments;
import org.eclipse.lsp4j.debug.StackTraceResponse;
import org.eclipse.lsp4j.debug.StoppedEventArguments;
import org.eclipse.lsp4j.debug.StoppedEventArgumentsReason;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.Variable;
import org.eclipse.lsp4j.debug.VariablesArguments;
import org.eclipse.lsp4j.debug.VariablesResponse;
import org.eclipse.lsp4j.debug.WriteMemoryArguments;
import org.eclipse.lsp4j.debug.WriteMemoryResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.RequestMessage;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A DAP server of a C program stopped in 'main', with one thread, whose locals are 'buf', a {@code char[16]} with
 * "Hello, world!" and a memory reference, and 'len', an {@code int} without one (#2112).
 * <p>
 * Its memory is the 64 KiB from {@link #BASE}, readable and writable; the bytes after them are unreadable, as those
 * past the end of a stack. It records the 'readMemory', 'writeMemory' and 'cancel' requests that it gets, and the
 * test can change its memory and stop the program again, as a step does, or send a 'memory' event.
 * </p>
 */
public class MemoryServer implements IDebugProtocolServer {

    /**
     * The address of the first byte of the memory.
     */
    public static final long BASE = 0x7FFEEFBF0000L;
    /**
     * The number of readable bytes from {@link #BASE}.
     */
    public static final int SIZE = 0x10000;
    /**
     * The address of 'buf'.
     */
    public static final long BUF = BASE + 0xF5A0;
    /**
     * The memory reference of 'buf'.
     */
    public static final String BUF_REFERENCE = reference(BUF);
    /**
     * The memory reference of the byte after the readable memory.
     */
    public static final String END_REFERENCE = reference(BASE + SIZE);

    private static final int THREAD_ID = 1;
    private static final int FRAME_ID = 1;
    private static final int LOCALS_REFERENCE = 1;

    private final boolean supportsReadMemory;
    private final boolean supportsWriteMemory;
    private final ServerSocket serverSocket;
    private final byte[] memory = new byte[SIZE];
    private final CompletableFuture<InitializeRequestArguments> initializeArguments = new CompletableFuture<>();
    private final List<ReadMemoryArguments> reads = new CopyOnWriteArrayList<>();
    private final List<Integer> readIds = new CopyOnWriteArrayList<>();
    private final List<WriteMemoryArguments> writes = new CopyOnWriteArrayList<>();
    private final List<Integer> cancels = new CopyOnWriteArrayList<>();
    private final AtomicBoolean holdReads = new AtomicBoolean();
    private volatile IDebugProtocolClient client;

    public MemoryServer(boolean supportsReadMemory, boolean supportsWriteMemory) throws IOException {
        this.supportsReadMemory = supportsReadMemory;
        this.supportsWriteMemory = supportsWriteMemory;
        // 'len' is 13 and 'p' points to 'buf', just before it, as on a stack
        put(BUF - 0x10, new byte[]{0x0D, 0, 0, 0});
        put(BUF - 0x08, littleEndian(BUF));
        put(BUF, "Hello, world!".getBytes(StandardCharsets.US_ASCII));
        this.serverSocket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        var accept = new java.lang.Thread(() -> {
            try {
                var socket = serverSocket.accept();
                var launcher = DSPLauncher.createServerLauncher(this, socket.getInputStream(), socket.getOutputStream(),
                        null, consumer -> message -> {
                            // The ids of the 'readMemory' requests, which 'cancel' names
                            if (message instanceof RequestMessage request && "readMemory".equals(request.getMethod())) {
                                readIds.add(Integer.valueOf(request.getId()));
                            }
                            consumer.consume(message);
                        });
                client = launcher.getRemoteProxy();
                launcher.startListening();
            } catch (IOException e) {
                // closed by the test
            }
        }, "Memory DAP server");
        accept.setDaemon(true);
        accept.start();
    }

    /**
     * Returns the memory reference of the given address, as a debug adapter such as lldb-dap gives it.
     */
    public static @NotNull String reference(long address) {
        return "0x" + Long.toHexString(address);
    }

    public int getPort() {
        return serverSocket.getLocalPort();
    }

    public void close() throws IOException {
        serverSocket.close();
    }

    public @NotNull CompletableFuture<InitializeRequestArguments> getInitializeArguments() {
        return initializeArguments;
    }

    public @NotNull List<ReadMemoryArguments> getReads() {
        return reads;
    }

    public @NotNull List<Integer> getReadIds() {
        return readIds;
    }

    public @NotNull List<WriteMemoryArguments> getWrites() {
        return writes;
    }

    public @NotNull List<Integer> getCancels() {
        return cancels;
    }

    /**
     * Holds the answers to the 'readMemory' requests from now on, as a debug adapter busy with a slow read does.
     */
    public void holdReads() {
        holdReads.set(true);
    }

    /**
     * Returns the given number of bytes of the memory at the given address.
     */
    public synchronized byte @NotNull [] get(long address, int count) {
        int from = (int) (address - BASE);
        return Arrays.copyOfRange(memory, from, from + count);
    }

    /**
     * Puts the given bytes in the memory at the given address.
     */
    public synchronized void put(long address, byte @NotNull [] bytes) {
        System.arraycopy(bytes, 0, memory, (int) (address - BASE), bytes.length);
    }

    /**
     * Changes the given bytes of the memory, and stops the program again, as a step which changed them: the program
     * continues, then stops.
     */
    public void step(long address, byte @NotNull [] bytes) {
        var continued = new ContinuedEventArguments();
        continued.setThreadId(THREAD_ID);
        continued.setAllThreadsContinued(true);
        client.continued(continued);
        put(address, bytes);
        stop(StoppedEventArgumentsReason.STEP);
    }

    /**
     * Says that the program runs, as after a 'continue' that the debug adapter started itself.
     */
    public void run() {
        var continued = new ContinuedEventArguments();
        continued.setThreadId(THREAD_ID);
        continued.setAllThreadsContinued(true);
        client.continued(continued);
    }

    /**
     * Stops the program, as at a breakpoint.
     */
    public void stop() {
        stop(StoppedEventArgumentsReason.BREAKPOINT);
    }

    /**
     * Sends a 'memory' event for the given bytes from the given memory reference.
     */
    public void sendMemoryEvent(@NotNull String memoryReference, int offset, int count) {
        var event = new MemoryEventArguments();
        event.setMemoryReference(memoryReference);
        event.setOffset(offset);
        event.setCount(count);
        client.memory(event);
    }

    private void stop(String reason) {
        var stopped = new StoppedEventArguments();
        stopped.setReason(reason);
        stopped.setThreadId(THREAD_ID);
        stopped.setAllThreadsStopped(true);
        client.stopped(stopped);
    }

    @Override
    public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
        initializeArguments.complete(args);
        var capabilities = new Capabilities();
        capabilities.setSupportsConfigurationDoneRequest(true);
        capabilities.setSupportsSetVariable(true);
        capabilities.setSupportsCancelRequest(true);
        capabilities.setSupportsReadMemoryRequest(supportsReadMemory);
        capabilities.setSupportsWriteMemoryRequest(supportsWriteMemory);
        return CompletableFuture.completedFuture(capabilities);
    }

    @Override
    public CompletableFuture<Void> attach(Map<String, Object> args) {
        return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
    }

    @Override
    public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
        return CompletableFuture.completedFuture(null).thenRun(this::stop);
    }

    @Override
    public CompletableFuture<ThreadsResponse> threads() {
        var thread = new Thread();
        thread.setId(THREAD_ID);
        thread.setName("main");
        var response = new ThreadsResponse();
        response.setThreads(new Thread[]{thread});
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<StackTraceResponse> stackTrace(StackTraceArguments args) {
        var frame = new StackFrame();
        frame.setId(FRAME_ID);
        frame.setName("main");
        frame.setLine(1);
        var response = new StackTraceResponse();
        response.setStackFrames(new StackFrame[]{frame});
        response.setTotalFrames(1);
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<ScopesResponse> scopes(ScopesArguments args) {
        var locals = new Scope();
        locals.setName("Locals");
        locals.setVariablesReference(LOCALS_REFERENCE);
        var response = new ScopesResponse();
        response.setScopes(new Scope[]{locals});
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<VariablesResponse> variables(VariablesArguments args) {
        var buf = new Variable();
        buf.setName("buf");
        buf.setValue("\"" + new String(get(BUF, 13), StandardCharsets.US_ASCII) + "\"");
        buf.setType("char[16]");
        buf.setMemoryReference(BUF_REFERENCE);
        var len = new Variable();
        len.setName("len");
        len.setValue(String.valueOf(get(BUF - 0x10, 1)[0]));
        len.setType("int");
        var response = new VariablesResponse();
        response.setVariables(new Variable[]{buf, len});
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<SetVariableResponse> setVariable(SetVariableArguments args) {
        // As 'buf = buf + 1' would: the new value has its own memory
        var response = new SetVariableResponse();
        response.setValue(args.getValue());
        response.setMemoryReference(reference(BUF + 1));
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<EvaluateResponse> evaluate(EvaluateArguments args) {
        var response = new EvaluateResponse();
        String expression = args.getExpression();
        if ("buf".equals(expression)) {
            response.setResult("\"" + new String(get(BUF, 13), StandardCharsets.US_ASCII) + "\"");
            response.setMemoryReference(BUF_REFERENCE);
        } else if (expression.startsWith("0x")) {
            // An address, which is its own memory reference
            response.setResult(expression);
            response.setMemoryReference(expression);
        } else {
            return CompletableFuture.failedFuture(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.InvalidParams, "No symbol \"" + expression + "\" in current context.", null)));
        }
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<ReadMemoryResponse> readMemory(ReadMemoryArguments args) {
        reads.add(args);
        if (holdReads.get()) {
            // never answered: a 'cancel' ends it
            return new CompletableFuture<>();
        }
        long address = Long.parseUnsignedLong(args.getMemoryReference().substring(2), 16)
                + (args.getOffset() != null ? args.getOffset() : 0);
        int readable = (int) Math.max(0, Math.min(args.getCount(), BASE + SIZE - address));
        var response = new ReadMemoryResponse();
        response.setAddress(reference(address));
        response.setData(Base64.getEncoder().encodeToString(readable > 0 ? get(address, readable) : new byte[0]));
        if (readable < args.getCount()) {
            response.setUnreadableBytes(args.getCount() - readable);
        }
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<WriteMemoryResponse> writeMemory(WriteMemoryArguments args) {
        writes.add(args);
        long address = Long.parseUnsignedLong(args.getMemoryReference().substring(2), 16)
                + (args.getOffset() != null ? args.getOffset() : 0);
        byte[] data = Base64.getDecoder().decode(args.getData());
        int writable = (int) Math.max(0, Math.min(data.length, BASE + SIZE - address));
        if (writable < data.length && !Boolean.TRUE.equals(args.getAllowPartial())) {
            return CompletableFuture.failedFuture(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.InvalidRequest, "Cannot access memory at address " + reference(address + writable), null)));
        }
        put(address, Arrays.copyOf(data, writable));
        var response = new WriteMemoryResponse();
        response.setBytesWritten(writable);
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<Void> cancel(CancelArguments args) {
        cancels.add(args.getRequestId());
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<ContinueResponse> continue_(ContinueArguments args) {
        var response = new ContinueResponse();
        response.setAllThreadsContinued(true);
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<Void> disconnect(DisconnectArguments args) {
        return CompletableFuture.completedFuture(null);
    }

    private static byte @NotNull [] littleEndian(long value) {
        byte[] bytes = new byte[8];
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (value >>> (8 * i));
        }
        return bytes;
    }
}
