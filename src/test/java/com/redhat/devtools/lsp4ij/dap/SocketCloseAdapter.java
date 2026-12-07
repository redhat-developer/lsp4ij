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
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;

/**
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which listens on the port of its
 * first argument and writes that it listens, as {@link SocketExitAdapter} does. Once the client has connected and sent
 * the 'initialize' request, it writes on its standard error and closes the connection without answering, and its
 * process goes on running, for longer than the session waits for it to end (#2503). The session ends it; it exits by
 * itself after two minutes, so that it can't outlive a test that fails.
 */
public final class SocketCloseAdapter {

    static final String ERROR = "the socket debug adapter closes its connection before it answers";

    private SocketCloseAdapter() {
    }

    public static void main(String[] args) throws IOException, InterruptedException {
        int port = Integer.parseInt(args[0]);
        try (var server = new ServerSocket(port, 1, InetAddress.getLoopbackAddress())) {
            System.out.println("Debug server listening at " + server.getInetAddress().getHostAddress() + ":" + port);
            System.out.flush();
            try (Socket socket = server.accept()) {
                SocketExitAdapter.readUntilInitialize(socket.getInputStream());
                System.err.println(ERROR);
                System.err.flush();
            }
        }
        Thread.sleep(120_000);
    }
}
