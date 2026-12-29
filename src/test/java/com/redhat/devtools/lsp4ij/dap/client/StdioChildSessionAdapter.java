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
package com.redhat.devtools.lsp4ij.dap.client;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

/**
 * A debug adapter on its standard input and output, run in a process of its own by {@link DAPSessionTreeTest}, which
 * has the client attach to a process that the program starts once it is configured, as debugpy does: it sends
 * 'startDebugging', with the port of the first argument as {@code connect.port}, or without a port if it is 0. It
 * records the requests which it gets, and the answer of the client, one line each, in the file of the second argument.
 */
public final class StdioChildSessionAdapter {

    private static int seq;

    private StdioChildSessionAdapter() {
    }

    public static void main(String[] args) throws Exception {
        int port = Integer.parseInt(args[0]);
        Path trace = Path.of(args[1]);
        JsonObject message;
        while ((message = read(System.in)) != null) {
            if (message.get("type").getAsString().equals("response")) {
                record(trace, "startDebugging " + (message.get("success").getAsBoolean() ? "succeeded"
                        : "failed: " + message.get("message").getAsString()));
                continue;
            }
            String command = message.get("command").getAsString();
            record(trace, command);
            var body = new JsonObject();
            if (command.equals("initialize")) {
                body.addProperty("supportsConfigurationDoneRequest", true);
            }
            answer(message, body);
            if (command.equals("launch")) {
                var initialized = new JsonObject();
                initialized.addProperty("type", "event");
                initialized.addProperty("event", "initialized");
                write(initialized);
            } else if (command.equals("configurationDone")) {
                startDebugging(port);
            }
        }
    }

    private static void startDebugging(int port) throws IOException {
        var configuration = new JsonObject();
        if (port != 0) {
            var connect = new JsonObject();
            connect.addProperty("host", "127.0.0.1");
            connect.addProperty("port", port);
            configuration.add("connect", connect);
        }
        var arguments = new JsonObject();
        arguments.addProperty("request", "attach");
        arguments.add("configuration", configuration);
        var request = new JsonObject();
        request.addProperty("type", "request");
        request.addProperty("command", "startDebugging");
        request.add("arguments", arguments);
        write(request);
    }

    private static void answer(JsonObject request, JsonObject body) throws IOException {
        var response = new JsonObject();
        response.addProperty("type", "response");
        response.add("request_seq", request.get("seq"));
        response.add("command", request.get("command"));
        response.addProperty("success", true);
        response.add("body", body);
        write(response);
    }

    private static void record(Path trace, String line) throws IOException {
        Files.writeString(trace, line + "\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static void write(JsonObject message) throws IOException {
        message.addProperty("seq", ++seq);
        byte[] content = message.toString().getBytes(StandardCharsets.UTF_8);
        System.out.write(("Content-Length: " + content.length + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        System.out.write(content);
        System.out.flush();
    }

    private static JsonObject read(InputStream in) throws IOException {
        int length = -1;
        var line = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                String header = line.toString().trim();
                line.setLength(0);
                if (header.isEmpty()) {
                    return JsonParser.parseString(new String(in.readNBytes(length), StandardCharsets.UTF_8))
                            .getAsJsonObject();
                }
                if (header.startsWith("Content-Length:")) {
                    length = Integer.parseInt(header.substring("Content-Length:".length()).trim());
                }
            } else {
                line.append((char) c);
            }
        }
        return null;
    }
}
