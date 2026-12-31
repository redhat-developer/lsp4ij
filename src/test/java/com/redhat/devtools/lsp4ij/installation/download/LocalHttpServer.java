/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * A local HTTP server, on 127.0.0.1, which stands for the GitHub API and for the downloads of the tests: it answers a
 * path as the test says, or with 404, and records the requests that it gets.
 */
final class LocalHttpServer implements AutoCloseable {

    /**
     * A request that the server got.
     *
     * @param path          the path of the request, without its query.
     * @param authorization the {@code Authorization} header of the request, or null if it has none.
     * @param method        the HTTP method of the request.
     */
    record Request(@NotNull String path, @Nullable String authorization, @NotNull String method) {

        /**
         * A GET request.
         */
        Request(@NotNull String path, @Nullable String authorization) {
            this(path, authorization, "GET");
        }
    }

    /**
     * A response of the server.
     *
     * @param code    the HTTP status code.
     * @param headers the headers of the response.
     * @param body    the body of the response.
     */
    record Response(int code, @NotNull Map<String, String> headers, byte @NotNull [] body) {

        Response(int code, @NotNull Map<String, String> headers, @NotNull String body) {
            this(code, headers, body.getBytes(StandardCharsets.UTF_8));
        }

        static @NotNull Response ok(byte @NotNull [] body) {
            return new Response(200, Map.of(), body);
        }

        static @NotNull Response ok(@NotNull String body) {
            return new Response(200, Map.of(), body);
        }

        static @NotNull Response redirect(int code, @NotNull String location) {
            return new Response(code, Map.of("Location", location), "");
        }
    }

    /**
     * A request which the server holds, once it took its answer, until the test lets it go.
     */
    static final class Hold {

        private final CountDownLatch arrived = new CountDownLatch(1);
        private final CountDownLatch released = new CountDownLatch(1);

        /**
         * Waits until the request came, and the server took its answer.
         */
        void awaitArrival() throws InterruptedException {
            if (!arrived.await(30, TimeUnit.SECONDS)) {
                throw new AssertionError("the held request must come");
            }
        }

        /**
         * Lets the server answer the request.
         */
        void release() {
            released.countDown();
        }
    }

    private final @NotNull HttpServer server;
    // A thread for each request: one which is held doesn't hold those which come after it
    private final @NotNull ExecutorService executor = Executors.newCachedThreadPool();
    private final @NotNull Map<String, List<Response>> responses = new ConcurrentHashMap<>();
    private final @NotNull Map<String, Hold> holds = new ConcurrentHashMap<>();
    private final @NotNull List<Request> requests = new CopyOnWriteArrayList<>();

    LocalHttpServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.setExecutor(executor);
        server.start();
    }

    /**
     * Returns the URL of the server, without a trailing slash.
     */
    @NotNull String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /**
     * Answers the requests to the given path, without its query, with the given responses, one after the other, and
     * then with the last one.
     */
    void answer(@NotNull String path, @NotNull Response... responses) {
        this.responses.put(path, new CopyOnWriteArrayList<>(List.of(responses)));
    }

    /**
     * Holds the next request to the given path, once the server took its answer, until the test lets it go, so that
     * a request which comes after it is answered first.
     */
    @NotNull Hold hold(@NotNull String path) {
        var hold = new Hold();
        holds.put(path, hold);
        return hold;
    }

    /**
     * Returns the requests that the server got, in order.
     */
    @NotNull List<Request> requests() {
        return List.copyOf(requests);
    }

    private void handle(@NotNull HttpExchange exchange) throws IOException {
        try {
            String path = exchange.getRequestURI().getPath();
            requests.add(new Request(path, exchange.getRequestHeaders().getFirst("Authorization"),
                    exchange.getRequestMethod()));
            List<Response> answers = responses.getOrDefault(path, List.of(new Response(404, Map.of(), "")));
            Response response;
            synchronized (answers) {
                response = answers.size() > 1 ? answers.remove(0) : answers.get(0);
            }
            Hold hold = holds.remove(path);
            if (hold != null) {
                hold.arrived.countDown();
                try {
                    if (!hold.released.await(30, TimeUnit.SECONDS)) {
                        throw new IOException("the held request of " + path + " wasn't let go");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IOException("closed while the request of " + path + " was held", e);
                }
            }
            response.headers().forEach((name, value) -> exchange.getResponseHeaders().add(name, value));
            // A HEAD request, as for the asset of the latest release (#2834), gets the headers only
            byte[] body = "HEAD".equals(exchange.getRequestMethod()) ? new byte[0]
                    : response.body();
            exchange.sendResponseHeaders(response.code(), body.length > 0 ? body.length : -1);
            if (body.length > 0) {
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            }
        } finally {
            exchange.close();
        }
    }

    @Override
    public void close() {
        server.stop(0);
        executor.shutdownNow();
    }
}
