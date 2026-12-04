/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.console;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A debug adapter, run in a process of its own by {@link DAPStdioConsoleSessionTest}, which talks DAP over its standard
 * input and output, as debugpy's adapter does. It answers 'initialize' with a response much larger than a read of the
 * process output (8192 characters), written in pieces, writes several messages at once, writes a line to its standard
 * error, and sends the program's output as an 'output' event once it is launched.
 */
public final class StdioDebugAdapter {

    /**
     * The line that the debug adapter writes to its standard error.
     */
    public static final String STDERR_LINE = "stdio adapter: a line on the standard error";

    /**
     * The output of the program, which the debug adapter sends with an 'output' event.
     */
    public static final String PROGRAM_OUTPUT = "program output of the stdio adapter";

    /**
     * A field of the 'initialize' response, whose value makes the response much larger than a read of the process
     * output, and which the console must not show.
     */
    public static final String PADDING_FIELD = "lsp4ijPadding";

    private static final Pattern SEQ = Pattern.compile("\"seq\"\\s*:\\s*(\\d+)");
    private static final Pattern COMMAND = Pattern.compile("\"command\"\\s*:\\s*\"([^\"]+)\"");

    private static int seq;

    private StdioDebugAdapter() {
    }

    public static void main(String[] args) throws IOException {
        InputStream in = System.in;
        OutputStream out = System.out;
        String request;
        while ((request = readMessage(in)) != null) {
            int requestSeq = Integer.parseInt(find(SEQ, request, "0"));
            String command = find(COMMAND, request, "");
            switch (command) {
                case "initialize" -> {
                    System.err.println(STDERR_LINE);
                    System.err.flush();
                    String padding = "x".repeat(20_000);
                    writeInPieces(out, response(requestSeq, command,
                            "{\"supportsConfigurationDoneRequest\": true, \"" + PADDING_FIELD + "\": \"" + padding + "\"}"));
                    // Two messages at once
                    write(out, frame(event("initialized", "{}")) + frame(event("capabilities",
                            "{\"capabilities\": {\"" + PADDING_FIELD + "\": \"" + "y".repeat(3_000) + "\"}}")));
                }
                case "launch" -> {
                    write(out, frame(response(requestSeq, command, "{}")));
                    write(out, frame(event("output",
                            "{\"category\": \"stdout\", \"output\": \"" + PROGRAM_OUTPUT + "\\n\"}")));
                }
                case "threads" -> write(out, frame(response(requestSeq, command, "{\"threads\": []}")));
                case "disconnect", "terminate" -> {
                    write(out, frame(response(requestSeq, command, "{}")));
                    return;
                }
                // setBreakpoints and the other requests, whose answer may list breakpoints
                default -> write(out, frame(response(requestSeq, command, "{\"breakpoints\": []}")));
            }
        }
    }

    private static String response(int requestSeq, String command, String body) {
        return "{\"seq\": " + (++seq) + ", \"type\": \"response\", \"request_seq\": " + requestSeq
                + ", \"success\": true, \"command\": \"" + command + "\", \"body\": " + body + "}";
    }

    private static String event(String event, String body) {
        return "{\"seq\": " + (++seq) + ", \"type\": \"event\", \"event\": \"" + event + "\", \"body\": " + body + "}";
    }

    private static String frame(String json) {
        return "Content-Length: " + json.getBytes(StandardCharsets.UTF_8).length + "\r\n\r\n" + json;
    }

    private static void write(OutputStream out, String text) throws IOException {
        out.write(text.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    /**
     * Writes the message in pieces which cut its header and its body, as an adapter that writes a large message in
     * several writes does.
     */
    private static void writeInPieces(OutputStream out, String json) throws IOException {
        String frame = frame(json);
        int headerCut = "Content-Len".length();
        int bodyCut = frame.indexOf("\r\n\r\n") + 4 + json.length() / 3;
        write(out, frame.substring(0, headerCut));
        write(out, frame.substring(headerCut, bodyCut));
        write(out, frame.substring(bodyCut));
    }

    private static String find(Pattern pattern, String text, String otherwise) {
        Matcher matcher = pattern.matcher(text);
        return matcher.find() ? matcher.group(1) : otherwise;
    }

    /**
     * Reads a DAP message: its header lines, up to an empty line, and the number of bytes of its Content-Length.
     *
     * @return the JSON of the message, or null at the end of the input.
     */
    private static String readMessage(InputStream in) throws IOException {
        int length = -1;
        String line;
        while ((line = readLine(in)) != null) {
            if (line.isEmpty()) {
                if (length >= 0) {
                    break;
                }
                continue;
            }
            if (line.startsWith("Content-Length:")) {
                length = Integer.parseInt(line.substring("Content-Length:".length()).trim());
            }
        }
        if (line == null) {
            return null;
        }
        byte[] body = in.readNBytes(length);
        return body.length < length ? null : new String(body, StandardCharsets.UTF_8);
    }

    private static String readLine(InputStream in) throws IOException {
        var line = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                String text = line.toString(StandardCharsets.US_ASCII);
                return text.endsWith("\r") ? text.substring(0, text.length() - 1) : text;
            }
            line.write(c);
        }
        return line.size() > 0 ? line.toString(StandardCharsets.US_ASCII) : null;
    }
}
