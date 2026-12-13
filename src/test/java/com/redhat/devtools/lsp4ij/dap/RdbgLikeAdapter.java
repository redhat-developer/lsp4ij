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

import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;

import java.io.IOException;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * A debug adapter, run in a process of its own by {@link DAPAdapterExitsAtStartTest}, which listens on a port of its
 * own choice and writes on its standard error what rdbg writes then (#2628): the address and the port, an IPv6 address
 * in brackets, as {@code DEBUGGER: Debugger can attach via TCP/IP ([::1]:12345)}, and that it waits for its client.
 * Over the connection, it answers the 'initialize' request, and exits with 0 when it gets the 'launch' request, as
 * {@link InitializeThenExitAdapter} does. It exits with 2 once its standard input closes, as when the session which
 * didn't connect to it ends it, unless it is given {@link #IGNORE_INPUT}, as rdbg, which doesn't read its input; and
 * by itself after two minutes, so that it can't outlive a test that fails.
 */
public final class RdbgLikeAdapter implements IDebugProtocolServer {

    /**
     * The ready pattern of what the debug adapter writes once it listens.
     */
    static final String READY_PATTERN = "DEBUGGER: Debugger can attach via TCP/IP (${address}:${port})";
    static final String LISTENING = "DEBUGGER: Debugger can attach via TCP/IP (";
    static final String WAITING = "DEBUGGER: wait for debugger connection...";
    /**
     * The argument which makes it not read its standard input, so that it doesn't end as its input closes.
     */
    static final String IGNORE_INPUT = "--ignore-input";

    private RdbgLikeAdapter() {
    }

    public static void main(String[] args) throws IOException {
        if (!List.of(args).contains(IGNORE_INPUT)) {
            var input = new Thread(() -> {
                readUntilEnd();
                System.exit(2);
            });
            input.setDaemon(true);
            input.start();
        }
        try (var server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            server.setSoTimeout(120_000);
            System.err.println(LISTENING + hostAndPort(server) + ")");
            System.err.println(WAITING);
            System.err.flush();
            Socket socket = server.accept();
            DSPLauncher.createServerLauncher(new RdbgLikeAdapter(), socket.getInputStream(), socket.getOutputStream())
                    .startListening();
        }
    }

    @Override
    public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
        return CompletableFuture.completedFuture(new Capabilities());
    }

    @Override
    public CompletableFuture<Void> launch(Map<String, Object> args) {
        System.exit(0);
        return CompletableFuture.completedFuture(null);
    }

    /**
     * Returns the address and the port of the given server socket as rdbg writes them, an IPv6 address in brackets.
     */
    private static String hostAndPort(ServerSocket server) {
        InetAddress address = server.getInetAddress();
        String host = address.getHostAddress();
        return (address instanceof Inet6Address ? "[" + host + "]" : host) + ":" + server.getLocalPort();
    }

    private static void readUntilEnd() {
        try {
            while (System.in.read() != -1) {
                // the input is read only to see it close
            }
        } catch (IOException e) {
            // closed
        }
    }
}
