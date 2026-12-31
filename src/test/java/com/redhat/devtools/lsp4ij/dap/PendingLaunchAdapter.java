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
package com.redhat.devtools.lsp4ij.dap;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A debug adapter, run in a process of its own by {@link DAPStopDuringLaunchTest}, whose start of the program takes
 * long, as one which prepares a native process to be debugged: it answers 'initialize' at once, and holds the answers
 * to 'launch', 'setBreakpoints' and 'setExceptionBreakpoints' back. A 'disconnect' interrupts that start: it cleans up
 * for a given time, then fails the requests which it held back, answers the 'disconnect', and exits once its input has
 * closed. It records what it gets and does, one line each, with the milliseconds since its start.
 * <p>
 * It reads its input on a thread of its own, so that it sees the end of its input also while it cleans up.
 */
public final class PendingLaunchAdapter {

    /** Cleans up for the milliseconds of the third argument, and then answers. */
    static final String CLEANUP = "cleanup";
    /** Never answers 'disconnect', and exits once its input has closed. */
    static final String UNANSWERED = "unanswered";
    /** Answers 'launch' with an error, without being asked to end. */
    static final String REFUSE = "refuse";
    /**
     * Answers 'launch' with an error after 'configurationDone', when a debug adapter which sends 'initialized' first
     * starts the program.
     */
    static final String REFUSE_LATE = "refuseLate";
    /** Answers 'setBreakpoints' with an error, and 'launch' never, as it waits for 'configurationDone'. */
    static final String REFUSE_BREAKPOINTS = "refuseBreakpoints";
    /** Answers 'initialize' with an error, and keeps the connection open. */
    static final String REFUSE_INITIALIZE = "refuseInitialize";
    /** Answers 'launch' with an error once it has the breakpoints, whose request it never answers. */
    static final String REFUSE_LAUNCH_ONLY = "refuseLaunchOnly";
    /** Exits by itself with 3 while its start is pending. */
    static final String EXIT = "exit";

    /** The message of the requests which it held back and then fails. */
    static final String LAUNCH_ERROR = "The start was interrupted";

    /**
     * The short form of {@link #LAUNCH_ERROR}, which isn't for the user.
     */
    static final String LAUNCH_ERROR_CODE = "start_interrupted";

    private static final long START = System.nanoTime();
    private static final CountDownLatch INPUT_CLOSED = new CountDownLatch(1);
    private static final List<JsonObject> HELD_BACK = new ArrayList<>();
    private static Path trace;
    private static int seq;

    private PendingLaunchAdapter() {
    }

    public static void main(String[] args) throws Exception {
        trace = Path.of(args[0]);
        String mode = args[1];
        long cleanupMillis = Long.parseLong(args[2]);
        boolean supportsCancel = Boolean.parseBoolean(args[3]);
        JsonObject request;
        while ((request = read(System.in)) != null) {
            String command = request.get("command").getAsString();
            record(command);
            switch (command) {
                case "initialize" -> {
                    if (mode.equals(REFUSE_INITIALIZE)) {
                        waitUntilTheTestHasSeenTheStart();
                        answer(request, false, null);
                        break;
                    }
                    var capabilities = new JsonObject();
                    capabilities.addProperty("supportsConfigurationDoneRequest", true);
                    capabilities.addProperty("supportsCancelRequest", supportsCancel);
                    answer(request, true, capabilities);
                    var initialized = new JsonObject();
                    initialized.addProperty("type", "event");
                    initialized.addProperty("event", "initialized");
                    write(initialized);
                }
                case "launch", "attach", "setBreakpoints", "setExceptionBreakpoints" -> {
                    HELD_BACK.add(request);
                    if (mode.equals(REFUSE) && command.equals("setBreakpoints")) {
                        waitUntilTheTestHasSeenTheStart();
                        for (JsonObject held : HELD_BACK) {
                            answer(held, false, null);
                        }
                    }
                    if (mode.equals(REFUSE_LAUNCH_ONLY) && command.equals("setBreakpoints")) {
                        waitUntilTheTestHasSeenTheStart();
                        for (JsonObject held : HELD_BACK) {
                            if (held.get("command").getAsString().equals("launch")) {
                                answer(held, false, null);
                            }
                        }
                    }
                    if (mode.equals(REFUSE_LATE) && !command.equals("launch")) {
                        waitUntilTheTestHasSeenTheStart();
                        HELD_BACK.remove(request);
                        var verified = new JsonObject();
                        verified.addProperty("verified", true);
                        var breakpoints = new JsonArray();
                        breakpoints.add(verified);
                        var body = new JsonObject();
                        body.add("breakpoints", breakpoints);
                        answer(request, true, body);
                    }
                    if (mode.equals(REFUSE_BREAKPOINTS) && command.equals("setBreakpoints")) {
                        waitUntilTheTestHasSeenTheStart();
                        answer(request, false, null);
                    }
                    if (mode.equals(EXIT) && command.equals("setBreakpoints")) {
                        waitUntilTheTestHasSeenTheStart();
                        record("exit");
                        Runtime.getRuntime().halt(3);
                    }
                }
                case "configurationDone" -> {
                    answer(request, true, null);
                    if (mode.equals(REFUSE_LATE)) {
                        for (JsonObject held : HELD_BACK) {
                            answer(held, false, null);
                        }
                    }
                }
                case "disconnect" -> {
                    if (mode.startsWith(REFUSE)) {
                        answer(request, true, null);
                    } else if (mode.equals(CLEANUP)) {
                        var disconnect = request;
                        new Thread(() -> cleanUp(disconnect, cleanupMillis), "cleanup").start();
                    }
                }
                default -> answer(request, true, null);
            }
        }
        record("eof");
        INPUT_CLOSED.countDown();
        if (!mode.equals(CLEANUP)) {
            Runtime.getRuntime().halt(0);
        }
    }

    /**
     * Returns the file which the test creates once it has seen the pending start, for the debug adapter with the given
     * trace.
     */
    static Path seenByTheTest(Path trace) {
        return trace.resolveSibling("seen.txt");
    }

    private static void waitUntilTheTestHasSeenTheStart() throws InterruptedException {
        while (!Files.exists(seenByTheTest(trace))) {
            TimeUnit.MILLISECONDS.sleep(20);
        }
    }

    private static void cleanUp(JsonObject disconnect, long cleanupMillis) {
        try {
            TimeUnit.MILLISECONDS.sleep(cleanupMillis);
            record("cleaned up");
            for (JsonObject request : HELD_BACK) {
                answer(request, false, null);
            }
            synchronized (PendingLaunchAdapter.class) {
                // Together: the client closes the input as it gets the answer, which records "eof"
                answer(disconnect, true, null);
                record("answered");
            }
            INPUT_CLOSED.await();
            Runtime.getRuntime().halt(0);
        } catch (InterruptedException | IOException e) {
            record("failed: " + e);
            Runtime.getRuntime().halt(1);
        }
    }

    private static void answer(JsonObject request, boolean success, JsonObject body) throws IOException {
        var response = new JsonObject();
        response.addProperty("type", "response");
        response.add("request_seq", request.get("seq"));
        response.add("command", request.get("command"));
        response.addProperty("success", success);
        if (!success) {
            // The short form of the error, and the message for the user
            response.addProperty("message", LAUNCH_ERROR_CODE);
            body = JsonParser.parseString("{\"error\":{\"id\":1,\"format\":\"The start was {how}\","
                    + "\"variables\":{\"how\":\"interrupted\"},\"showUser\":true}}").getAsJsonObject();
        }
        if (body != null) {
            response.add("body", body);
        }
        write(response);
    }

    private static synchronized void write(JsonObject message) throws IOException {
        message.addProperty("seq", ++seq);
        byte[] body = message.toString().getBytes(StandardCharsets.UTF_8);
        System.out.write(("Content-Length: " + body.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        System.out.write(body);
        System.out.flush();
        if (System.out.checkError()) {
            // The client no longer reads: a 'cleaned up' without an 'answered' after it
            throw new IOException("the output is closed");
        }
    }

    private static JsonObject read(InputStream in) throws IOException {
        int length = -1;
        var line = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c != '\n') {
                line.append((char) c);
                continue;
            }
            String header = line.toString().trim();
            line.setLength(0);
            if (header.startsWith("Content-Length:")) {
                length = Integer.parseInt(header.substring("Content-Length:".length()).trim());
            } else if (header.isEmpty() && length >= 0) {
                return JsonParser.parseString(new String(in.readNBytes(length), StandardCharsets.UTF_8))
                        .getAsJsonObject();
            }
        }
        return null;
    }

    private static synchronized void record(String event) {
        try {
            Files.writeString(trace, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - START) + " " + event + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
