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

import org.eclipse.lsp4j.debug.Breakpoint;
import org.eclipse.lsp4j.debug.CancelArguments;
import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.ContinueArguments;
import org.eclipse.lsp4j.debug.ContinueResponse;
import org.eclipse.lsp4j.debug.ContinuedEventArguments;
import org.eclipse.lsp4j.debug.DataBreakpoint;
import org.eclipse.lsp4j.debug.DataBreakpointAccessType;
import org.eclipse.lsp4j.debug.DataBreakpointInfoArguments;
import org.eclipse.lsp4j.debug.DataBreakpointInfoResponse;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.EvaluateArguments;
import org.eclipse.lsp4j.debug.EvaluateResponse;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.InvalidatedEventArguments;
import org.eclipse.lsp4j.debug.MemoryEventArguments;
import org.eclipse.lsp4j.debug.ReadMemoryArguments;
import org.eclipse.lsp4j.debug.ReadMemoryResponse;
import org.eclipse.lsp4j.debug.Scope;
import org.eclipse.lsp4j.debug.ScopesArguments;
import org.eclipse.lsp4j.debug.ScopesResponse;
import org.eclipse.lsp4j.debug.SetBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetBreakpointsResponse;
import org.eclipse.lsp4j.debug.SetDataBreakpointsArguments;
import org.eclipse.lsp4j.debug.SetDataBreakpointsResponse;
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
import org.eclipse.lsp4j.debug.VariablePresentationHint;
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
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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
    // The frame of a helper that main calls, which has a 'buf' of its own
    private static final int HELPER_FRAME_ID = 2;
    private static final long HELPER_BUF = BASE + 0x8000;
    private static final int LOCALS_REFERENCE = 1;
    private static final int LAZY_BUF_REFERENCE = 2;

    private final boolean supportsReadMemory;
    private final boolean supportsWriteMemory;
    private final boolean supportsDataBreakpointBytes;
    private final ServerSocket serverSocket;
    private final byte[] memory = new byte[SIZE];
    private final CompletableFuture<InitializeRequestArguments> initializeArguments = new CompletableFuture<>();
    private final List<ReadMemoryArguments> reads = new CopyOnWriteArrayList<>();
    private final List<Integer> readIds = new CopyOnWriteArrayList<>();
    private final List<WriteMemoryArguments> writes = new CopyOnWriteArrayList<>();
    private final List<Integer> cancels = new CopyOnWriteArrayList<>();
    private final List<DataBreakpointInfoArguments> dataBreakpointInfos = new CopyOnWriteArrayList<>();
    // The data breakpoints of the last 'setDataBreakpoints' request
    private volatile List<DataBreakpoint> dataBreakpoints = List.of();
    private final AtomicBoolean holdReads = new AtomicBoolean();
    private final AtomicBoolean referencesPerStop = new AtomicBoolean();
    private final AtomicBoolean opaqueBufReference = new AtomicBoolean();
    private final AtomicBoolean holdBreakpoints = new AtomicBoolean();
    // The number of times the program stopped
    private final AtomicInteger stops = new AtomicInteger();
    // The functions of the frames of the stack, the top one first
    private volatile List<String> frames = List.of("main");
    // Where 'buf' is at this stop, which its memory reference of this stop reads
    private volatile long bufAddress = BUF;
    private final AtomicBoolean holdEvaluations = new AtomicBoolean();
    private final List<Map.Entry<CompletableFuture<EvaluateResponse>, EvaluateResponse>> heldEvaluations = new CopyOnWriteArrayList<>();
    private final AtomicBoolean lazyBuf = new AtomicBoolean();
    // Whether it holds the answers to the writes, the writes that it held, and the writes which came while it held one
    private final AtomicBoolean holdWrites = new AtomicBoolean();
    private final List<Map.Entry<CompletableFuture<WriteMemoryResponse>, WriteMemoryArguments>> heldWrites = new CopyOnWriteArrayList<>();
    private final AtomicInteger writesWhileHeld = new AtomicInteger();
    // The read which it holds, as "<memory reference> <offset>", and the reads that it held
    private volatile String heldRead;
    private final List<Map.Entry<CompletableFuture<ReadMemoryResponse>, ReadMemoryArguments>> heldReads = new CopyOnWriteArrayList<>();
    // The ids of the 'readMemory' requests that it held, in the order it held them
    private final List<Integer> heldReadIds = new CopyOnWriteArrayList<>();
    private final AtomicBoolean refuseWrites = new AtomicBoolean();
    // Whether the memory reads nothing, as memory which the program unmapped
    private final AtomicBoolean unmapped = new AtomicBoolean();
    private final AtomicBoolean evaluateAddresses = new AtomicBoolean(true);
    private volatile IDebugProtocolClient client;

    public MemoryServer(boolean supportsReadMemory, boolean supportsWriteMemory) throws IOException {
        this(supportsReadMemory, supportsWriteMemory, false);
    }

    public MemoryServer(boolean supportsReadMemory,
                        boolean supportsWriteMemory,
                        boolean supportsDataBreakpointBytes) throws IOException {
        this.supportsDataBreakpointBytes = supportsDataBreakpointBytes;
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
     * Gives 'buf' a memory reference of its own at each stop from now on, which reads nothing once the program
     * continued, as vscode-js-debug does: "buf@1" at the first stop, "buf@2" at the next one.
     */
    public void referencesPerStop() {
        referencesPerStop.set(true);
    }

    /**
     * Never answers the 'setBreakpoints' requests from now on, as a debug adapter slow to set a breakpoint: the program
     * doesn't continue after Run to Cursor, which sets one first.
     */
    public void holdBreakpoints() {
        holdBreakpoints.set(true);
    }

    /**
     * Gives 'buf' the opaque memory reference "buf" from now on, the same at each stop, which reads where 'buf' is.
     */
    public void opaqueBufReference() {
        opaqueBufReference.set(true);
    }

    /**
     * Returns the memory reference of 'buf' at this stop.
     */
    public @NotNull String getBufReference() {
        if (referencesPerStop.get()) {
            return "buf@" + stops.get();
        }
        return opaqueBufReference.get() ? "buf" : BUF_REFERENCE;
    }

    /**
     * Holds the answers to the 'readMemory' requests from now on, as a debug adapter busy with a slow read does.
     */
    public void holdReads() {
        holdReads.set(true);
    }

    /**
     * Answers the 'readMemory' requests from now on, and not those which it held.
     */
    public void answerReads() {
        holdReads.set(false);
    }

    /**
     * Holds the answers to the 'readMemory' requests of the given memory reference and offset from now on, until
     * {@link #answerHeldReads()}.
     */
    public void holdReadsOf(@NotNull String memoryReference, int offset) {
        heldRead = memoryReference + " " + offset;
    }

    /**
     * Returns the number of 'readMemory' requests which {@link #holdReadsOf} held.
     */
    public int getHeldReads() {
        return heldReads.size();
    }

    /**
     * Returns the ids of the 'readMemory' requests which {@link #holdReadsOf} held, in the order it held them, which
     * {@link #getCancels()} names. The id of a held read is there once {@link #getHeldReads()} counts it.
     */
    public @NotNull List<Integer> getHeldReadIds() {
        return heldReadIds;
    }

    /**
     * Answers the 'readMemory' requests which {@link #holdReadsOf} held, as it would have when they were asked, and the
     * next ones.
     */
    public void answerHeldReads() {
        heldRead = null;
        heldReads.forEach(held -> held.getKey().complete(read(held.getValue())));
    }

    /**
     * Gives the stack the frames of the given functions from now on, the top one first: "main", and "helper", which has
     * a 'buf' of its own.
     */
    public void setFrames(@NotNull String... functions) {
        frames = List.of(functions);
    }

    /**
     * Puts 'buf' at the given address at the next stops: its memory reference of each stop reads there, as one of
     * vscode-js-debug, whose buffer may be elsewhere at the next stop.
     */
    public void moveBufTo(long address) {
        bufAddress = address;
    }

    /**
     * Holds the answers to the 'evaluate' requests from now on, until {@link #answerEvaluation(int)}.
     */
    public void holdEvaluations() {
        holdEvaluations.set(true);
    }

    /**
     * Returns the number of 'evaluate' requests which it held.
     */
    public int getHeldEvaluations() {
        return heldEvaluations.size();
    }

    /**
     * Answers the 'evaluate' request which it held at the given index, as it would have when it was asked.
     */
    public void answerEvaluation(int index) {
        var held = heldEvaluations.get(index);
        held.getKey().complete(held.getValue());
    }

    /**
     * Adds a lazy local 'lazyBuf', whose value, with the memory reference of 'buf', is given only when it is asked for,
     * as debugpy's properties are.
     */
    public void lazyBuf() {
        lazyBuf.set(true);
    }

    /**
     * Holds the answers to the 'writeMemory' requests from now on, until {@link #answerHeldWrites()}.
     */
    public void holdWrites() {
        holdWrites.set(true);
    }

    /**
     * Returns the number of 'writeMemory' requests which it held.
     */
    public int getHeldWrites() {
        return heldWrites.size();
    }

    /**
     * Returns the number of 'writeMemory' requests which came while the answer to an earlier one was held.
     */
    public int getWritesWhileHeld() {
        return writesWhileHeld.get();
    }

    /**
     * Answers the 'writeMemory' requests which it held, in their order, as it would have when they came, and the next
     * ones.
     */
    public void answerHeldWrites() {
        holdWrites.set(false);
        heldWrites.forEach(held -> {
            if (!held.getKey().isDone()) {
                write(held.getValue()).whenComplete((response, error) -> {
                    if (error != null) {
                        held.getKey().completeExceptionally(error);
                    } else {
                        held.getKey().complete(response);
                    }
                });
            }
        });
    }

    /**
     * Refuses to evaluate an address from now on, as a debug adapter whose language has no such expression.
     */
    public void refuseAddressEvaluation() {
        evaluateAddresses.set(false);
    }

    /**
     * Reads nothing from now on, as memory which the program unmapped, until {@link #mapAgain()}: a memory reference
     * stays the same, but no longer reads.
     */
    public void unmap() {
        unmapped.set(true);
    }

    /**
     * Reads the memory again from now on, as memory which the program mapped again.
     */
    public void mapAgain() {
        unmapped.set(false);
    }

    /**
     * Refuses the 'writeMemory' requests from now on, as for memory which the program can't write.
     */
    public void refuseWrites() {
        refuseWrites.set(true);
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

    /**
     * Sends an 'invalidated' event of the given areas, or of all when none is given.
     */
    public void sendInvalidated(@NotNull String... areas) {
        var event = new InvalidatedEventArguments();
        event.setAreas(areas.length > 0 ? areas : null);
        client.invalidated(event);
    }

    private void stop(String reason) {
        stops.incrementAndGet();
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
        capabilities.setSupportsDataBreakpoints(true);
        capabilities.setSupportsDataBreakpointBytes(supportsDataBreakpointBytes);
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
        var stack = frames.stream().map(function -> {
            var frame = new StackFrame();
            frame.setId("helper".equals(function) ? HELPER_FRAME_ID : FRAME_ID);
            frame.setName(function);
            frame.setLine(1);
            return frame;
        }).toArray(StackFrame[]::new);
        var response = new StackTraceResponse();
        response.setStackFrames(stack);
        response.setTotalFrames(stack.length);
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
        if (args.getVariablesReference() == LAZY_BUF_REFERENCE) {
            // The value of 'lazyBuf', with the memory reference of 'buf'
            var value = new Variable();
            value.setName("");
            value.setValue("\"" + new String(get(BUF, 13), StandardCharsets.US_ASCII) + "\"");
            value.setMemoryReference(getBufReference());
            var response = new VariablesResponse();
            response.setVariables(new Variable[]{value});
            return CompletableFuture.completedFuture(response);
        }
        var buf = new Variable();
        buf.setName("buf");
        buf.setValue("\"" + new String(get(BUF, 13), StandardCharsets.US_ASCII) + "\"");
        buf.setType("char[16]");
        buf.setMemoryReference(getBufReference());
        buf.setEvaluateName("buf");
        var len = new Variable();
        len.setName("len");
        len.setValue(String.valueOf(get(BUF - 0x10, 1)[0]));
        len.setType("int");
        var locals = new ArrayList<>(List.of(buf, len));
        if (lazyBuf.get()) {
            var lazy = new Variable();
            lazy.setName("lazyBuf");
            lazy.setValue("");
            lazy.setVariablesReference(LAZY_BUF_REFERENCE);
            var hint = new VariablePresentationHint();
            hint.setLazy(true);
            lazy.setPresentationHint(hint);
            locals.add(lazy);
        }
        var response = new VariablesResponse();
        response.setVariables(locals.toArray(Variable[]::new));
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
        if ("buf".equals(expression) && Integer.valueOf(HELPER_FRAME_ID).equals(args.getFrameId())) {
            // The helper's own 'buf'
            response.setResult("\"" + new String(get(HELPER_BUF, 13), StandardCharsets.US_ASCII) + "\"");
            response.setMemoryReference(reference(HELPER_BUF));
        } else if ("buf".equals(expression)) {
            response.setResult("\"" + new String(get(BUF, 13), StandardCharsets.US_ASCII) + "\"");
            response.setMemoryReference(getBufReference());
        } else if (expression.startsWith("0x") && evaluateAddresses.get()) {
            // An address, which is its own memory reference
            response.setResult(expression);
            response.setMemoryReference(expression);
        } else {
            return CompletableFuture.failedFuture(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.InvalidParams, "No symbol \"" + expression + "\" in current context.", null)));
        }
        if (holdEvaluations.get()) {
            var held = new CompletableFuture<EvaluateResponse>();
            heldEvaluations.add(Map.entry(held, response));
            return held;
        }
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<SetBreakpointsResponse> setBreakpoints(SetBreakpointsArguments args) {
        if (holdBreakpoints.get()) {
            return new CompletableFuture<>();
        }
        var response = new SetBreakpointsResponse();
        response.setBreakpoints(new Breakpoint[0]);
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<ReadMemoryResponse> readMemory(ReadMemoryArguments args) {
        reads.add(args);
        if (holdReads.get()) {
            // never answered: a 'cancel' ends it
            return new CompletableFuture<>();
        }
        if ((args.getMemoryReference() + " " + args.getOffset()).equals(heldRead)) {
            var held = new CompletableFuture<ReadMemoryResponse>();
            // The id of this request: the thread which reads the requests, one at a time, added it to readIds just
            // before it called this method, so it is at the index of these arguments in reads
            heldReadIds.add(readIds.get(reads.size() - 1));
            heldReads.add(Map.entry(held, args));
            return held;
        }
        return CompletableFuture.completedFuture(read(args));
    }

    private @NotNull ReadMemoryResponse read(@NotNull ReadMemoryArguments args) {
        Long reference = addressOf(args.getMemoryReference());
        if (reference == null || unmapped.get()) {
            // A memory reference of a stop before, or unmapped memory, which reads nothing
            return new ReadMemoryResponse();
        }
        long address = reference + (args.getOffset() != null ? args.getOffset() : 0);
        int readable = (int) Math.max(0, Math.min(args.getCount(), BASE + SIZE - address));
        var response = new ReadMemoryResponse();
        response.setAddress(reference(address));
        response.setData(Base64.getEncoder().encodeToString(readable > 0 ? get(address, readable) : new byte[0]));
        if (readable < args.getCount()) {
            response.setUnreadableBytes(args.getCount() - readable);
        }
        return response;
    }

    @Override
    public CompletableFuture<WriteMemoryResponse> writeMemory(WriteMemoryArguments args) {
        writes.add(args);
        if (heldWrites.stream().anyMatch(held -> !held.getKey().isDone())) {
            writesWhileHeld.incrementAndGet();
        }
        if (holdWrites.get()) {
            var held = new CompletableFuture<WriteMemoryResponse>();
            heldWrites.add(Map.entry(held, args));
            return held;
        }
        return write(args);
    }

    private @NotNull CompletableFuture<WriteMemoryResponse> write(@NotNull WriteMemoryArguments args) {
        Long reference = addressOf(args.getMemoryReference());
        if (reference == null) {
            return CompletableFuture.failedFuture(new ResponseErrorException(
                    new ResponseError(ResponseErrorCode.InvalidParams, "Invalid memory reference", null)));
        }
        long address = reference + (args.getOffset() != null ? args.getOffset() : 0);
        byte[] data = Base64.getDecoder().decode(args.getData());
        int writable = refuseWrites.get() ? 0 : (int) Math.max(0, Math.min(data.length, BASE + SIZE - address));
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
    public CompletableFuture<DataBreakpointInfoResponse> dataBreakpointInfo(DataBreakpointInfoArguments args) {
        dataBreakpointInfos.add(args);
        var response = new DataBreakpointInfoResponse();
        response.setDataId(args.getName() + "/" + args.getBytes());
        response.setDescription(args.getBytes() + " bytes at " + args.getName());
        response.setAccessTypes(new DataBreakpointAccessType[]{
                DataBreakpointAccessType.READ, DataBreakpointAccessType.WRITE});
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<SetDataBreakpointsResponse> setDataBreakpoints(SetDataBreakpointsArguments args) {
        dataBreakpoints = List.of(args.getBreakpoints());
        var response = new SetDataBreakpointsResponse();
        response.setBreakpoints(Arrays.stream(args.getBreakpoints()).map(breakpoint -> {
            var set = new Breakpoint();
            set.setVerified(true);
            return set;
        }).toArray(Breakpoint[]::new));
        return CompletableFuture.completedFuture(response);
    }

    public @NotNull List<DataBreakpointInfoArguments> getDataBreakpointInfos() {
        return dataBreakpointInfos;
    }

    public @NotNull List<DataBreakpoint> getDataBreakpoints() {
        return dataBreakpoints;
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

    /**
     * Returns the address of the given memory reference, or null when it no longer reads.
     */
    private Long addressOf(@NotNull String memoryReference) {
        if ("buf".equals(memoryReference)) {
            // An opaque memory reference of 'buf', which reads where 'buf' is at each stop
            return bufAddress;
        }
        if (memoryReference.startsWith("buf@")) {
            return memoryReference.equals(getBufReference()) ? bufAddress : null;
        }
        return Long.parseUnsignedLong(memoryReference.substring(2), 16);
    }

    private static byte @NotNull [] littleEndian(long value) {
        byte[] bytes = new byte[8];
        for (int i = 0; i < 8; i++) {
            bytes[i] = (byte) (value >>> (8 * i));
        }
        return bytes;
    }
}
