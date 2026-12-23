/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v. 2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.audit;

import com.redhat.devtools.lsp4ij.installation.definition.SecretRedactor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.net.UnknownHostException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Verifies whether a download URL is reachable without downloading the full archive.
 *
 * <p>Uses {@code HEAD} first and falls back to a bounded {@code GET} ({@code Range: bytes=0-0})
 * when servers reject {@code HEAD} or {@code HEAD} is inconclusive. Follows HTTP redirects manually
 * (including cross-protocol redirects) and distinguishes permanent failures (4xx, unknown host,
 * TLS certificate errors, invalid URLs) from transient 5xx/timeout failures.</p>
 */
public class UrlReachabilityChecker {

    private static final int DEFAULT_MAX_REDIRECTS = 10;
    private static final int DEFAULT_MAX_RETRIES = 1;
    private static final Set<Integer> REDIRECT_CODES = Set.of(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308
    );

    /**
     * Runs the requests, so that a check can leave one at its deadline: the read timeout applies to each read of the
     * socket, so a server which sends its answer a little at a time can hold a request for much longer (#2748).
     */
    private static final ExecutorService REQUESTS = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "installer-audit-url-check");
        thread.setDaemon(true);
        return thread;
    });

    private record Response(int code, @Nullable String location) {
    }

    public enum Status {
        REACHABLE,
        HTTP_ERROR,
        INCONCLUSIVE
    }

    public record Result(@NotNull Status status,
                         int httpStatus,
                         @Nullable String finalUrl,
                         @Nullable String errorMessage) {
    }

    private final int timeoutMillis;
    private final int maxRedirects;
    private final int maxRetries;

    public UrlReachabilityChecker(int timeoutMillis) {
        this(timeoutMillis, DEFAULT_MAX_REDIRECTS, DEFAULT_MAX_RETRIES);
    }

    public UrlReachabilityChecker(int timeoutMillis, int maxRedirects, int maxRetries) {
        this.timeoutMillis = timeoutMillis;
        this.maxRedirects = maxRedirects;
        this.maxRetries = Math.max(0, maxRetries);
    }

    /**
     * Checks whether {@code urlString} responds with a 2xx status, retrying transient inconclusive
     * outcomes up to {@code maxRetries} times.
     *
     * @param urlString the URL to verify
     * @return the reachability result
     */
    public @NotNull Result check(@NotNull String urlString) {
        long startNanos = System.nanoTime();
        long maxBudgetNanos = timeoutMillis > 0 ? TimeUnit.MILLISECONDS.toNanos(timeoutMillis * 3L) : Long.MAX_VALUE;
        // The first attempt too: a chain of redirects, each with its timeouts, could take minutes (#2748)
        long deadlineNanos = maxBudgetNanos == Long.MAX_VALUE ? Long.MAX_VALUE : startNanos + maxBudgetNanos;
        Result result = checkOnce(urlString, deadlineNanos);
        for (int attempt = 0; attempt < maxRetries && result.status() == Status.INCONCLUSIVE; attempt++) {
            if (System.nanoTime() - startNanos >= maxBudgetNanos) {
                break;
            }
            result = checkOnce(urlString, deadlineNanos);
        }
        return result;
    }

    private static boolean isPast(long deadlineNanos) {
        return deadlineNanos != Long.MAX_VALUE && System.nanoTime() - deadlineNanos >= 0;
    }

    private static long remainingMillis(long deadlineNanos) {
        return deadlineNanos == Long.MAX_VALUE ? Long.MAX_VALUE
                : TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1) - 1);
    }

    private static @NotNull Result budgetExceeded(@NotNull String url, @NotNull String method) {
        return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(url),
                "URL check time budget exceeded (" + method + ")");
    }

    private @NotNull Result checkOnce(@NotNull String urlString, long deadlineNanos) {
        Result headResult = checkWithMethod(urlString, "HEAD", deadlineNanos);
        if (headResult.status() == Status.REACHABLE) {
            return headResult;
        }
        // Many CDNs, S3 presigned URLs, and GitHub release endpoints reject HEAD (400/403/405/501)
        // or time out on HEAD while GET succeeds or returns a definitive 404.
        if (headResult.httpStatus() == HttpURLConnection.HTTP_BAD_METHOD
                || headResult.httpStatus() == HttpURLConnection.HTTP_NOT_IMPLEMENTED
                || headResult.httpStatus() == HttpURLConnection.HTTP_FORBIDDEN
                || headResult.httpStatus() == HttpURLConnection.HTTP_BAD_REQUEST
                || headResult.status() == Status.INCONCLUSIVE) {
            if (isPast(deadlineNanos)) {
                return headResult.status() == Status.INCONCLUSIVE ? headResult
                        : new Result(Status.INCONCLUSIVE, 0, headResult.finalUrl(), "URL check time budget exceeded");
            }
            Result getResult = checkWithMethod(urlString, "GET", deadlineNanos);
            if (getResult.status() != Status.INCONCLUSIVE) {
                return getResult;
            }
            if (headResult.status() != Status.INCONCLUSIVE) {
                // HEAD was refused, which says nothing about the download, and GET couldn't tell, as when it timed
                // out: not a failure of the download (#2748)
                return getResult;
            }
            // Both HEAD and GET were inconclusive; keep the most informative diagnostic.
            if (getResult.errorMessage() != null && (headResult.errorMessage() == null || getResult.httpStatus() > 0)) {
                return getResult;
            }
        }
        return headResult;
    }

    private @NotNull Result checkWithMethod(@NotNull String startUrl, @NotNull String method, long deadlineNanos) {
        String currentUrl = startUrl;
        Set<String> visited = new HashSet<>();
        for (int redirect = 0; redirect <= maxRedirects; redirect++) {
            if (redirect > 0 && isPast(deadlineNanos)) {
                return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(currentUrl),
                        "URL check time budget exceeded after " + redirect + " redirect(s)");
            }
            if (!visited.add(currentUrl)) {
                return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(currentUrl),
                        "Redirect loop detected");
            }
            HttpURLConnection conn = null;
            try {
                URI uri = URI.create(currentUrl);
                String scheme = uri.getScheme();
                if (scheme == null || (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme))) {
                    return new Result(Status.HTTP_ERROR, 0, SecretRedactor.redact(currentUrl),
                            "Unsupported URL scheme: " + (scheme != null ? scheme : "<none>"));
                }
                URL url = uri.toURL();
                URLConnection rawConn = url.openConnection();
                if (!(rawConn instanceof HttpURLConnection httpConn)) {
                    return new Result(Status.HTTP_ERROR, 0, SecretRedactor.redact(currentUrl),
                            "Unsupported URL connection type");
                }
                conn = httpConn;
                conn.setInstanceFollowRedirects(false);
                conn.setRequestMethod(method);
                conn.setRequestProperty("User-Agent", "lsp4ij-installer-audit");
                if ("GET".equals(method)) {
                    conn.setRequestProperty("Range", "bytes=0-0");
                }
                if (timeoutMillis > 0) {
                    // No request gets more time than the check has left, for its connection and for each read
                    long millis = Math.min(timeoutMillis, remainingMillis(deadlineNanos));
                    if (millis <= 0) {
                        return budgetExceeded(currentUrl, method);
                    }
                    conn.setConnectTimeout((int) millis);
                    conn.setReadTimeout((int) millis);
                }
                Response response = exchange(conn, deadlineNanos);
                if (response == null) {
                    return budgetExceeded(currentUrl, method);
                }
                int code = response.code();
                if (REDIRECT_CODES.contains(code)) {
                    String location = response.location();
                    if (location == null || location.isBlank()) {
                        return new Result(Status.INCONCLUSIVE, code, SecretRedactor.redact(currentUrl),
                                "Redirect HTTP " + code + " without Location header");
                    }
                    currentUrl = URI.create(currentUrl).resolve(location).toString();
                    continue;
                }
                if (code >= 200 && code < 300) {
                    return new Result(Status.REACHABLE, code, SecretRedactor.redact(currentUrl), null);
                }
                if (code >= 500 || code == 429 || code == HttpURLConnection.HTTP_CLIENT_TIMEOUT) {
                    return new Result(Status.INCONCLUSIVE, code, SecretRedactor.redact(currentUrl),
                            "Temporary HTTP " + code + " (" + method + ")");
                }
                return new Result(Status.HTTP_ERROR, code, SecretRedactor.redact(currentUrl),
                        "HTTP " + code + " (" + method + ")");
            } catch (UnknownHostException | SSLException e) {
                return new Result(Status.HTTP_ERROR, 0, SecretRedactor.redact(currentUrl),
                        e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (ProtocolException e) {
                return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(currentUrl),
                        e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (IOException e) {
                return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(currentUrl),
                        e.getClass().getSimpleName() + ": " + e.getMessage());
            } catch (IllegalArgumentException e) {
                return new Result(Status.HTTP_ERROR, 0, SecretRedactor.redact(currentUrl),
                        "Invalid URL: " + e.getMessage());
            } finally {
                if (conn != null) {
                    conn.disconnect();
                }
            }
        }
        return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(currentUrl),
                "Exceeded maximum redirects (" + maxRedirects + ")");
    }

    /**
     * Sends the request and reads the status and the {@code Location} of its answer, giving up at the deadline.
     *
     * @return the answer, or null if the deadline passed first; the caller's {@code disconnect()}, which takes no
     * lock, then closes the connection, and the thread of the request ends with it
     */
    private static @Nullable Response exchange(@NotNull HttpURLConnection conn, long deadlineNanos) throws IOException {
        if (deadlineNanos == Long.MAX_VALUE) {
            return readResponse(conn);
        }
        Future<Response> future = REQUESTS.submit(() -> readResponse(conn));
        try {
            return future.get(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (TimeoutException e) {
            future.cancel(true);
            return null;
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("URL check interrupted");
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            if (cause instanceof IOException io) {
                throw io;
            }
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new IOException(cause);
        }
    }

    private static @NotNull Response readResponse(@NotNull HttpURLConnection conn) throws IOException {
        int code = conn.getResponseCode();
        drainAndClose(conn);
        return new Response(code, conn.getHeaderField("Location"));
    }

    private static void drainAndClose(@NotNull HttpURLConnection conn) {
        try (InputStream is = conn.getErrorStream() != null ? conn.getErrorStream() : conn.getInputStream()) {
            // Close immediately without reading full payload
        } catch (IOException ignored) {
        }
    }
}
