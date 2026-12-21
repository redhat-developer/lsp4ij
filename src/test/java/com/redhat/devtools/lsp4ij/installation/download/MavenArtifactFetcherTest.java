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
package com.redhat.devtools.lsp4ij.installation.download;

import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Tests {@link MavenArtifactFetcher#getDownloadUrl} and audit cancellation propagation against a local HTTP server.
 */
public class MavenArtifactFetcherTest {

    private LocalHttpServer server;

    @BeforeEach
    void startServer() throws IOException {
        server = new LocalHttpServer();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void getDownloadUrlSelectsMatchingDocAndConstructsArtifactUrl() {
        server.answer("/solrsearch/select", Response.ok("""
                {
                  "response": {
                    "docs": [
                      { "a": "other-artifact", "latestVersion": "9.9.9" },
                      { "a": "camel-lsp-server", "latestVersion": "1.38.0" }
                    ]
                  }
                }
                """));

        MavenArtifactFetcher fetcher = new MavenArtifactFetcher(
                "com.github.camel-tooling", "camel-lsp-server", server.url(), server.url() + "/maven2", 5_000);
        String url = fetcher.getDownloadUrl(
                obj -> true,
                doc -> "camel-lsp-server".equals(doc.get("a").getAsString()),
                noOpReporter());

        assertEquals(server.url() + "/maven2/com/github/camel-tooling/camel-lsp-server/1.38.0/camel-lsp-server-1.38.0.jar", url);
    }

    @Test
    void getDownloadUrlReturnsNullWhenDocMatcherRejectsAllDocs() {
        server.answer("/solrsearch/select", Response.ok("""
                {
                  "response": {
                    "docs": [
                      { "a": "other-artifact", "latestVersion": "9.9.9" }
                    ]
                  }
                }
                """));

        MavenArtifactFetcher fetcher = new MavenArtifactFetcher(
                "com.github.camel-tooling", "camel-lsp-server", server.url(), server.url() + "/maven2", 5_000);
        String url = fetcher.getDownloadUrl(
                obj -> true,
                doc -> "camel-lsp-server".equals(doc.get("a").getAsString()),
                noOpReporter());

        assertNull(url);
    }

    @Test
    void auditFetchPropagatesCancellationException() {
        Reporter cancellingReporter = new Reporter() {
            @Override
            public void setText(@NotNull String text) {
                throw new CancellationException("cancelled");
            }

            @Override
            public void setText(@NotNull String text, @NotNull Exception e) {
            }

            @Override
            public void checkCanceled() {
                throw new CancellationException("cancelled");
            }
        };

        assertThrows(CancellationException.class, () ->
                AuditFetcherAdapter.fetchMavenDocs(
                        "com.example", "demo", server.url(), server.url(), 5_000, cancellingReporter));
    }

    private static @NotNull Reporter noOpReporter() {
        return new Reporter() {
            @Override
            public void setText(@NotNull String text) {
            }

            @Override
            public void setText(@NotNull String text, @NotNull Exception e) {
            }

            @Override
            public void checkCanceled() {
            }
        };
    }
}
