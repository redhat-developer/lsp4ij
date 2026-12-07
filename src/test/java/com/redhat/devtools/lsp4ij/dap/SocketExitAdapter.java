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

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

/**
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which listens on the port of its
 * first argument, as vscode-js-debug does, and writes that it listens. Once the client has connected and sent the
 * 'initialize' request, it closes the connection without answering, writes on its standard error, and exits with 1 a
 * moment later, so that the connection closes before its process ends, as with a debug adapter which crashes.
 */
public final class SocketExitAdapter {

    static final String ERROR = "the socket debug adapter exits before it answers";

    private SocketExitAdapter() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = Integer.parseInt(args[0]);
        try (var server = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            System.out.println("Debug server listening at " + server.getInetAddress().getHostAddress() + ":" + port);
            System.out.flush();
            try (Socket socket = server.accept()) {
                readUntilInitialize(socket.getInputStream());
            }
        }
        // The process ends a moment after its connection has closed
        Thread.sleep(200);
        System.err.println(ERROR);
        System.exit(1);
    }

    /**
     * Reads the given input until the client has sent the 'initialize' request, or the input ends.
     */
    static void readUntilInitialize(InputStream input) throws IOException {
        var read = new StringBuilder();
        byte[] buffer = new byte[1024];
        int count;
        while (!read.toString().contains("\"initialize\"") && (count = input.read(buffer)) != -1) {
            read.append(new String(buffer, 0, count, StandardCharsets.UTF_8));
        }
    }
}
