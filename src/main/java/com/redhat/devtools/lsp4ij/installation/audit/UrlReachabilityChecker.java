/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.audit;

import com.redhat.devtools.lsp4ij.installation.definition.SecretRedactor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.ProtocolException;
import java.net.URI;
import java.net.URL;
import java.net.URLConnection;
import java.util.Set;

/**
 * Verifies whether a download URL is reachable without downloading the full archive.
 *
 * <p>Uses {@code HEAD} first and falls back to a bounded {@code GET} ({@code Range: bytes=0-0})
 * when servers reject {@code HEAD}. Follows HTTP redirects manually (including cross-protocol
 * redirects) and distinguishes genuine 4xx HTTP errors from temporary 5xx or network failures.</p>
 */
@ApiStatus.Internal
public class UrlReachabilityChecker {

    private static final int DEFAULT_MAX_REDIRECTS = 10;
    private static final Set<Integer> REDIRECT_CODES = Set.of(
            HttpURLConnection.HTTP_MOVED_PERM,
            HttpURLConnection.HTTP_MOVED_TEMP,
            HttpURLConnection.HTTP_SEE_OTHER,
            307,
            308
    );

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

    public UrlReachabilityChecker(int timeoutMillis) {
        this(timeoutMillis, DEFAULT_MAX_REDIRECTS);
    }

    public UrlReachabilityChecker(int timeoutMillis, int maxRedirects) {
        this.timeoutMillis = timeoutMillis;
        this.maxRedirects = maxRedirects;
    }

    /**
     * Checks whether {@code urlString} responds with a 2xx status.
     *
     * @param urlString the URL to verify
     * @return the reachability result
     */
    public @NotNull Result check(@NotNull String urlString) {
        Result headResult = checkWithMethod(urlString, "HEAD");
        if (headResult.status() == Status.REACHABLE) {
            return headResult;
        }
        // Many CDNs, S3 presigned URLs, and GitHub release endpoints reject HEAD (400/403/405/501)
        if (headResult.httpStatus() == HttpURLConnection.HTTP_BAD_METHOD
                || headResult.httpStatus() == HttpURLConnection.HTTP_NOT_IMPLEMENTED
                || headResult.httpStatus() == HttpURLConnection.HTTP_FORBIDDEN
                || headResult.httpStatus() == HttpURLConnection.HTTP_BAD_REQUEST
                || headResult.status() == Status.INCONCLUSIVE) {
            Result getResult = checkWithMethod(urlString, "GET");
            if (getResult.status() == Status.REACHABLE || headResult.httpStatus() != 0) {
                return getResult;
            }
        }
        return headResult;
    }

    private @NotNull Result checkWithMethod(@NotNull String startUrl, @NotNull String method) {
        String currentUrl = startUrl;
        for (int redirect = 0; redirect <= maxRedirects; redirect++) {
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
                    conn.setConnectTimeout(timeoutMillis);
                    conn.setReadTimeout(timeoutMillis);
                }
                int code = conn.getResponseCode();
                drainAndClose(conn);
                if (REDIRECT_CODES.contains(code)) {
                    String location = conn.getHeaderField("Location");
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
                if (code >= 500 || code == 429) {
                    return new Result(Status.INCONCLUSIVE, code, SecretRedactor.redact(currentUrl),
                            "Temporary HTTP " + code + " (" + method + ")");
                }
                return new Result(Status.HTTP_ERROR, code, SecretRedactor.redact(currentUrl),
                        "HTTP " + code + " (" + method + ")");
            } catch (ProtocolException e) {
                return new Result(Status.INCONCLUSIVE, 0, SecretRedactor.redact(currentUrl),
                        e.getMessage());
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

    private static void drainAndClose(@NotNull HttpURLConnection conn) {
        try (InputStream is = conn.getErrorStream() != null ? conn.getErrorStream() : conn.getInputStream()) {
            // Close immediately without reading full payload
        } catch (IOException ignored) {
        }
    }
}
