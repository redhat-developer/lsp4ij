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

import org.eclipse.lsp4j.debug.Capabilities;
import org.eclipse.lsp4j.debug.ConfigurationDoneArguments;
import org.eclipse.lsp4j.debug.DisconnectArguments;
import org.eclipse.lsp4j.debug.InitializeRequestArguments;
import org.eclipse.lsp4j.debug.Thread;
import org.eclipse.lsp4j.debug.ThreadsResponse;
import org.eclipse.lsp4j.debug.launch.DSPLauncher;
import org.eclipse.lsp4j.debug.services.IDebugProtocolClient;
import org.eclipse.lsp4j.debug.services.IDebugProtocolServer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * A debug adapter that talks DAP over its standard input and output, as GDB's and edb's do, run as a process of its
 * own by a test. It records the request that starts its session, {@code attach} or {@code launch}, with its arguments,
 * in the file that its first argument names, and exits once it is disconnected or its input closes.
 */
public final class StdioAttachAdapter implements IDebugProtocolServer {

    private final Path record;
    private volatile IDebugProtocolClient client;

    private StdioAttachAdapter(Path record) {
        this.record = record;
    }

    public static void main(String[] args) throws Exception {
        var adapter = new StdioAttachAdapter(Path.of(args[0]));
        var launcher = DSPLauncher.createServerLauncher(adapter, System.in, System.out);
        adapter.client = launcher.getRemoteProxy();
        // Until the input closes
        launcher.startListening().get();
        System.exit(0);
    }

    @Override
    public CompletableFuture<Capabilities> initialize(InitializeRequestArguments args) {
        var capabilities = new Capabilities();
        capabilities.setSupportsConfigurationDoneRequest(true);
        return CompletableFuture.completedFuture(capabilities);
    }

    @Override
    public CompletableFuture<Void> attach(Map<String, Object> args) {
        record("attach", args);
        return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
    }

    @Override
    public CompletableFuture<Void> launch(Map<String, Object> args) {
        record("launch", args);
        return CompletableFuture.completedFuture(null).thenRun(() -> client.initialized());
    }

    @Override
    public CompletableFuture<Void> configurationDone(ConfigurationDoneArguments args) {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<ThreadsResponse> threads() {
        var response = new ThreadsResponse();
        response.setThreads(new Thread[0]);
        return CompletableFuture.completedFuture(response);
    }

    @Override
    public CompletableFuture<Void> disconnect(DisconnectArguments args) {
        record("disconnect", Map.of());
        // Exits once the response is sent
        return CompletableFuture.completedFuture(null).thenRun(() ->
                CompletableFuture.delayedExecutor(200, TimeUnit.MILLISECONDS).execute(() -> System.exit(0)));
    }

    private void record(String request, Map<String, Object> args) {
        try {
            Files.writeString(record, request + " " + new TreeMap<>(args) + "\n",
                    StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
