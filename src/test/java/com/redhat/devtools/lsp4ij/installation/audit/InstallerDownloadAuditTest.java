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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.Inventory;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.ServerKind;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.AuditReport;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.CheckResult;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.FailureKind;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.FreshnessStatus;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.Outcome;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Deterministic unit tests for {@link InstallerDescriptorInventory}, {@link UrlReachabilityChecker},
 * and {@link InstallerDownloadAudit} using a local HTTP server.
 */
public class InstallerDownloadAuditTest {

    private static final String SECRET_TOKEN = "ghp_secretTokenMustNeverLeak123456";

    private TestHttpServer server;

    @TempDir
    Path tempDir;

    @BeforeEach
    void startServer() throws IOException {
        server = new TestHttpServer();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.close();
        }
    }

    @Test
    void discoversAllBundledLspAndDapDescriptorsWithoutHardcodedTotals() throws IOException {
        Path templatesDir = Path.of("src/main/resources/templates");
        Inventory inventory = InstallerDescriptorInventory.discover(templatesDir);

        Set<String> expectedLsp = enumerateBundledIds(templatesDir.resolve("lsp"));
        Set<String> expectedDap = enumerateBundledIds(templatesDir.resolve("dap"));
        assertEquals(expectedLsp.size(), inventory.lspDescriptors());
        assertEquals(expectedDap.size(), inventory.dapDescriptors());
        assertEquals(expectedLsp.size() + expectedDap.size(), inventory.totalDescriptors());

        Set<String> discoveredDownloadIds = inventory.downloadSpecs().stream()
                .map(s -> s.kind().getFolder() + "/" + s.installerId())
                .collect(Collectors.toSet());
        assertTrue(discoveredDownloadIds.contains("lsp/rust-analyzer"));
        assertTrue(discoveredDownloadIds.contains("lsp/camel-lsp-server"));
        assertTrue(discoveredDownloadIds.contains("lsp/terraform-ls"));

        assertTrue(inventory.downloadSpecs().stream()
                .anyMatch(s -> "rust-analyzer".equals(s.installerId()) && s.github() != null));
        assertTrue(inventory.downloadSpecs().stream()
                .anyMatch(s -> "camel-lsp-server".equals(s.installerId()) && s.maven() != null));
        assertTrue(inventory.downloadSpecs().stream()
                .anyMatch(s -> "terraform-ls".equals(s.installerId()) && s.github() == null && s.maven() == null));
    }

    @Test
    void fixedFixtureCountsExactDownloadTasks() throws IOException {
        writeInstaller("lsp", "gh-srv", """
                { "id": "gh-srv", "run": { "download": { "github": { "owner": "a", "repository": "b", "asset": "c.zip" } } } }
                """);
        writeInstaller("dap", "url-srv", """
                { "id": "url-srv", "run": { "download": { "url": "https://example.com/d.zip" } } }
                """);
        writeInstaller("lsp", "exec-only", """
                { "id": "exec-only", "run": { "exec": { "command": "npm install -g foo" } } }
                """);

        Inventory inventory = InstallerDescriptorInventory.discover(tempDir);

        assertEquals(3, inventory.totalDescriptors());
        assertEquals(2, inventory.lspDescriptors());
        assertEquals(1, inventory.dapDescriptors());
        assertEquals(2, inventory.downloadSpecs().size());
    }

    @Test
    void rejectsMissingRootAndEmptyOrNoDownloadInventoryAndAllowsSingleKind() throws IOException {
        Path missing = tempDir.resolve("does-not-exist");
        assertThrows(IllegalArgumentException.class, () -> InstallerDescriptorInventory.discover(missing));

        Path emptyRoot = tempDir.resolve("empty-root");
        Files.createDirectories(emptyRoot);
        assertThrows(IllegalStateException.class, () -> InstallerDescriptorInventory.discover(emptyRoot));

        Path noDownloads = tempDir.resolve("no-downloads");
        Path execDir = noDownloads.resolve("lsp").resolve("exec-only");
        Files.createDirectories(execDir);
        Files.writeString(execDir.resolve("installer.json"),
                """
                { "id": "exec-only", "run": { "exec": { "command": "echo hi" } } }
                """, StandardCharsets.UTF_8);
        assertThrows(IllegalStateException.class, () -> InstallerDescriptorInventory.discover(noDownloads));

        // Valid root with only DAP kind
        Path dapOnly = tempDir.resolve("dap-only");
        Path dapDir = dapOnly.resolve("dap").resolve("only-dap");
        Files.createDirectories(dapDir);
        Files.writeString(dapDir.resolve("installer.json"),
                """
                { "id": "only-dap", "run": { "download": { "url": "https://example.com/dap.zip" } } }
                """, StandardCharsets.UTF_8);
        Inventory dapInventory = InstallerDescriptorInventory.discover(dapOnly);
        assertEquals(1, dapInventory.totalDescriptors());
        assertEquals(0, dapInventory.lspDescriptors());
        assertEquals(1, dapInventory.dapDescriptors());
        assertEquals(1, dapInventory.downloadSpecs().size());
    }

    @Test
    void resolvesOsArchAliasesDefaultsAndExplicitDefaultArchitecturesWithOsOverrides() throws IOException {
        server.answer("/files/win-x64.zip", TestResponse.ok("win64"));
        server.answer("/files/win-default.zip", TestResponse.ok("windef"));
        server.answer("/files/linux-amd64.tar.gz", TestResponse.ok("lin64"));
        server.answer("/files/linux-arm64.tar.gz", TestResponse.ok("linarm64"));
        server.answer("/files/linux-arm32.tar.gz", TestResponse.ok("linarm32"));
        server.answer("/files/linux-riscv64.tar.gz", TestResponse.ok("linriscv"));
        server.answer("/files/mac-default.tar.gz", TestResponse.ok("macdef"));

        writeInstaller("lsp", "alias-server", """
                {
                  "id": "alias-server",
                  "name": "Alias Server",
                  "run": {
                    "download": {
                      "url": {
                        "windows": {
                          "x86_64": "%s/files/win-x64.zip",
                          "default": "%s/files/win-default.zip"
                        },
                        "unix": {
                          "amd64": "%s/files/linux-amd64.tar.gz",
                          "aarch64": "%s/files/linux-arm64.tar.gz",
                          "arm": "%s/files/linux-arm32.tar.gz",
                          "riscv64": "%s/files/linux-riscv64.tar.gz"
                        },
                        "default": "%s/files/mac-default.tar.gz"
                      }
                    }
                  }
                }
                """.formatted(server.url(), server.url(), server.url(), server.url(),
                server.url(), server.url(), server.url()));

        // Explicit architecture under "default" map with an explicit OS override
        server.answer("/default-riscv.tar.gz", TestResponse.ok("riscv"));
        server.answer("/win-override.zip", TestResponse.ok("win-override"));
        writeInstaller("lsp", "default-arch-server", """
                {
                  "id": "default-arch-server",
                  "run": {
                    "download": {
                      "url": {
                        "windows": "%s/win-override.zip",
                        "default": {
                          "riscv64": "%s/default-riscv.tar.gz"
                        }
                      }
                    }
                  }
                }
                """.formatted(server.url(), server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.inconclusiveChecks());
        assertEquals(0, report.exitCode(false));

        // 32-bit platforms are NOT probed unless explicitly declared; unix/arm32 IS declared here
        assertFalse(report.results().stream().anyMatch(r -> "alias-server".equals(r.installerId()) && "windows/x86".equals(r.platform())));
        assertFalse(report.results().stream().anyMatch(r -> "alias-server".equals(r.installerId()) && "unix/x86".equals(r.platform())));
        assertTrue(report.results().stream().anyMatch(r -> "alias-server".equals(r.installerId()) && "unix/arm32".equals(r.platform()) && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream().anyMatch(r -> "alias-server".equals(r.installerId()) && "unix/riscv64".equals(r.platform()) && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream().anyMatch(r -> "alias-server".equals(r.installerId()) && "mac/arm64".equals(r.platform()) && r.outcome() == Outcome.PASS));

        // default-arch-server expands riscv64 to unix/riscv64 and mac/riscv64, while windows uses its explicit override
        assertTrue(report.results().stream().anyMatch(r -> "default-arch-server".equals(r.installerId())
                && "unix/riscv64".equals(r.platform())
                && (server.url() + "/default-riscv.tar.gz").equals(r.fallbackUrl())
                && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream().anyMatch(r -> "default-arch-server".equals(r.installerId())
                && "windows/x86_64".equals(r.platform())
                && (server.url() + "/win-override.zip").equals(r.fallbackUrl())
                && r.outcome() == Outcome.PASS));
    }

    @Test
    void fixedUrlWithoutGitHubAssetIsAuditedAsFixedUrlNotMissingAssetPattern() throws IOException {
        server.answer("/repos/acme/mixed/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv-win.zip", "browser_download_url": "%s/dl/v1.0.0/srv-win.zip" }
                    ]
                  }
                ]
                """.formatted(server.url())));
        server.answer("/dl/v1.0.0/srv-win.zip", TestResponse.ok("ok"));
        server.answer("/fixed/mac.tar.gz", TestResponse.ok("ok"));
        server.answer("/fixed/broken.tar.gz", new TestResponse(404, Map.of(), ""));

        // GitHub block has asset for windows only, and url has a fixed fallback for mac
        writeInstaller("lsp", "mixed-gh-and-fixed", """
                {
                  "id": "mixed-gh-and-fixed",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "mixed",
                        "asset": {
                          "windows": "srv-win.zip"
                        }
                      },
                      "url": {
                        "mac": "%s/fixed/mac.tar.gz"
                      }
                    }
                  }
                }
                """.formatted(server.url()));

        // GitHub block has no asset for any platform, only a broken fixed url for unix
        writeInstaller("lsp", "broken-fixed-only", """
                {
                  "id": "broken-fixed-only",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "mixed",
                        "asset": {
                          "windows": "srv-win.zip"
                        }
                      },
                      "url": {
                        "unix": "%s/fixed/broken.tar.gz"
                      }
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult macFixed = report.results().stream()
                .filter(r -> "mixed-gh-and-fixed".equals(r.installerId()) && "mac/x86_64".equals(r.platform()))
                .findFirst().orElseThrow();
        assertEquals("url", macFixed.sourceType());
        assertEquals(Outcome.PASS, macFixed.outcome());
        assertEquals(FailureKind.NONE, macFixed.failureKind());

        CheckResult unixBroken = report.results().stream()
                .filter(r -> "broken-fixed-only".equals(r.installerId()) && "unix/x86_64".equals(r.platform()))
                .findFirst().orElseThrow();
        assertEquals("url", unixBroken.sourceType());
        assertEquals(Outcome.CONFIRMED_FAILURE, unixBroken.outcome());
        assertEquals(FailureKind.FALLBACK_URL_UNREACHABLE, unixBroken.failureKind());
    }

    @Test
    void detectsInvalidGitHubAndMavenDescriptorBlocksEvenWhenFallbackUrlWorks() throws IOException {
        server.answer("/ok.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "gh-typo-repo", """
                {
                  "id": "gh-typo-repo",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repo": "wrong-key", "asset": "a.zip" },
                      "url": "%s/ok.zip"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "gh-non-object", """
                {
                  "id": "gh-non-object",
                  "run": {
                    "download": {
                      "github": "acme/repo",
                      "url": "%s/ok.zip"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "maven-blank-artifact", """
                {
                  "id": "maven-blank-artifact",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": " " },
                      "url": "%s/ok.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(3, report.confirmedFailures());
        assertEquals(1, report.exitCode(false));
        for (String id : List.of("gh-typo-repo", "gh-non-object", "maven-blank-artifact")) {
            CheckResult r = find(report, id);
            assertEquals(Outcome.CONFIRMED_FAILURE, r.outcome());
            assertEquals(FailureKind.INVALID_DESCRIPTOR, r.failureKind());
        }
    }

    @Test
    void githubPrereleaseAndNormalReleaseSelectionWithSubstringAndWildcardMatching() throws IOException {
        server.answer("/repos/acme/normal-repo/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v2.0.0-nightly",
                    "prerelease": true,
                    "published_at": "2026-12-18T00:00:00Z",
                    "assets": [
                      { "name": "srv-linux-x86_64.tar.gz", "browser_download_url": "%s/dl/nightly.tar.gz" }
                    ]
                  },
                  {
                    "tag_name": "v1.5.0",
                    "prerelease": false,
                    "published_at": "2026-12-17T00:00:00Z",
                    "assets": [
                      { "name": "srv-linux-x86_64.tar.gz", "browser_download_url": "%s/dl/v1.5.0/srv-linux-x86_64.tar.gz" }
                    ]
                  },
                  {
                    "tag_name": "v1.4.0",
                    "prerelease": false,
                    "published_at": "2026-12-01T00:00:00Z",
                    "assets": [
                      { "name": "srv-linux-x86_64.tar.gz", "browser_download_url": "%s/dl/v1.4.0/srv-linux-x86_64.tar.gz" }
                    ]
                  }
                ]
                """.formatted(server.url(), server.url(), server.url())));
        server.answer("/dl/v1.5.0/srv-linux-x86_64.tar.gz", TestResponse.ok("ok"));
        server.answer("/acme/normal-repo/releases/download/v1.4.0/srv-linux-x86_64.tar.gz", TestResponse.ok("ok"));

        server.answer("/repos/acme/pre-repo/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "snapshot_20261218",
                    "prerelease": true,
                    "published_at": "2026-12-18T00:00:00Z",
                    "assets": [
                      { "name": "tool-linux-20261218.zip", "browser_download_url": "%s/dl/pre/tool-linux-20261218.zip" }
                    ]
                  }
                ]
                """.formatted(server.url())));
        server.answer("/dl/pre/tool-linux-20261218.zip", TestResponse.ok("ok"));
        server.answer("/acme/pre-repo/releases/download/snapshot_20261218/tool-linux-20261218.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "normal-srv", """
                {
                  "id": "normal-srv",
                  "name": "Normal Server",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "normal-repo",
                        "prerelease": false,
                        "asset": "srv-linux-x86_64"
                      },
                      "url": "%s/acme/normal-repo/releases/download/v1.4.0/srv-linux-x86_64.tar.gz"
                    }
                  }
                }
                """.formatted(server.url()));

        writeInstaller("dap", "pre-srv", """
                {
                  "id": "pre-srv",
                  "name": "Pre Server",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "pre-repo",
                        "prerelease": true,
                        "asset": "tool-linux-*.zip"
                      },
                      "url": "%s/acme/pre-repo/releases/download/snapshot_20261218/tool-linux-20261218.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of("GITHUB_TOKEN", SECRET_TOKEN)).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.inconclusiveChecks());
        assertEquals(1, report.outdatedFallbackChecks());
        assertEquals(1, report.outdatedFallbackInstallers());
        assertEquals(0, report.exitCode(false));
        assertEquals(1, report.exitCode(true));

        CheckResult normal = find(report, "normal-srv");
        assertEquals("v1.5.0", normal.latestVersionOrTag());
        assertEquals(FreshnessStatus.OUTDATED, normal.freshness());
        assertEquals(1, normal.releasesBehind());

        CheckResult pre = find(report, "pre-srv");
        assertEquals("snapshot_20261218", pre.latestVersionOrTag());
        assertEquals(FreshnessStatus.CURRENT, pre.freshness());
        assertEquals(0, pre.releasesBehind());

        assertFalse(report.toJson().contains(SECRET_TOKEN));
        assertFalse(report.toMarkdown().contains(SECRET_TOKEN));
    }

    @Test
    void detectsMissingAssetAndUnreachableAssetUrl() throws IOException {
        server.answer("/repos/acme/broken/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "published_at": "2026-12-18T00:00:00Z",
                    "assets": [
                      { "name": "other-asset.zip", "browser_download_url": "%s/dl/other.zip" },
                      { "name": "dead-asset.zip", "browser_download_url": "%s/dl/dead.zip" }
                    ]
                  }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/dl/dead.zip", new TestResponse(404, Map.of(), ""));

        writeInstaller("lsp", "missing-asset", """
                {
                  "id": "missing-asset",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "broken",
                        "asset": "expected-asset.zip"
                      }
                    }
                  }
                }
                """);
        writeInstaller("lsp", "dead-asset", """
                {
                  "id": "dead-asset",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "broken",
                        "asset": "dead-asset.zip"
                      }
                    }
                  }
                }
                """);

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(2, report.confirmedFailures());
        assertEquals(2, report.dynamicLookupFailureChecks());
        assertEquals(0, report.fallbackFailureChecks());
        assertEquals(1, report.exitCode(false));
        CheckResult missing = find(report, "missing-asset");
        assertEquals(FailureKind.ASSET_NOT_FOUND, missing.failureKind());
        assertTrue(missing.isDynamicLookupFailure());
        assertFalse(missing.isFallbackFailure());
        CheckResult dead = find(report, "dead-asset");
        assertEquals(FailureKind.ASSET_URL_UNREACHABLE, dead.failureKind());
    }

    @Test
    void classifiesRateLimitAuthAndRepoNotFoundDistinctlyIncludingWithToken() throws IOException {
        server.answer("/repos/acme/ratelimited/releases", new TestResponse(403,
                Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Limit", "60", "X-RateLimit-Reset", "1795444507"),
                "{\"message\":\"API rate limit exceeded\"}"));
        server.answer("/repos/acme/authfail/releases", new TestResponse(401,
                Map.of(), "{\"message\":\"Bad credentials\"}"));
        server.answer("/repos/acme/notfound/releases", new TestResponse(404,
                Map.of(), "{\"message\":\"Not Found\"}"));

        writeInstaller("lsp", "rate-srv", """
                { "id": "rate-srv", "run": { "download": { "github": { "owner": "acme", "repository": "ratelimited", "asset": "a.zip" } } } }
                """);
        writeInstaller("lsp", "auth-srv", """
                { "id": "auth-srv", "run": { "download": { "github": { "owner": "acme", "repository": "authfail", "asset": "a.zip" } } } }
                """);
        writeInstaller("lsp", "notfound-srv", """
                { "id": "notfound-srv", "run": { "download": { "github": { "owner": "acme", "repository": "notfound", "asset": "a.zip" } } } }
                """);

        // Without token
        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult rate = find(report, "rate-srv");
        assertEquals(Outcome.INCONCLUSIVE, rate.outcome());
        assertEquals(FailureKind.RATE_LIMITED, rate.failureKind());

        CheckResult auth = find(report, "auth-srv");
        assertEquals(Outcome.INCONCLUSIVE, auth.outcome());
        assertEquals(FailureKind.AUTH_ERROR, auth.failureKind());

        CheckResult nf = find(report, "notfound-srv");
        assertEquals(Outcome.CONFIRMED_FAILURE, nf.outcome());
        assertEquals(FailureKind.REPO_NOT_FOUND, nf.failureKind());

        // With GITHUB_TOKEN: 404 followed by anonymous 404 must ALSO classify as REPO_NOT_FOUND
        AuditReport tokenReport = createAudit(Map.of("GITHUB_TOKEN", SECRET_TOKEN)).run(tempDir);
        CheckResult tokenNf = find(tokenReport, "notfound-srv");
        assertEquals(Outcome.CONFIRMED_FAILURE, tokenNf.outcome());
        assertEquals(FailureKind.REPO_NOT_FOUND, tokenNf.failureKind());
    }

    @Test
    void inconclusiveChecksDoNotFailExitCodeAndABrokenFallbackOfAnInconclusiveLookupIsReportedWithoutFailing()
            throws IOException {
        server.answer("/repos/acme/ratelimited/releases", new TestResponse(429,
                Map.of("Retry-After", "60"), "{\"message\":\"Too many requests\"}"));
        server.answer("/ok-fallback.zip", TestResponse.ok("ok"));
        server.answer("/dead-fallback.zip", new TestResponse(404, Map.of(), ""));

        writeInstaller("lsp", "rate-only", """
                { "id": "rate-only", "run": { "download": { "github": { "owner": "acme", "repository": "ratelimited", "asset": "a.zip" }, "url": "%s/ok-fallback.zip" } } }
                """.formatted(server.url()));

        AuditReport usableReport = createAudit(Map.of()).run(tempDir);
        assertEquals(0, usableReport.confirmedFailures());
        assertEquals(1, usableReport.inconclusiveChecks());
        assertEquals(0, usableReport.exitCode(false));

        writeInstaller("lsp", "rate-dead-fallback", """
                { "id": "rate-dead-fallback", "run": { "download": { "github": { "owner": "acme", "repository": "ratelimited", "asset": "a.zip" }, "url": "%s/dead-fallback.zip" } } }
                """.formatted(server.url()));

        AuditReport brokenReport = createAudit(Map.of()).run(tempDir);
        CheckResult broken = find(brokenReport, "rate-dead-fallback");
        // Whether a real install needs the fallback depends on its own lookup, which this run couldn't check: the
        // run fails only when it does, rather than in the weeks when the lookup of the audit is rate limited
        assertEquals(Outcome.INCONCLUSIVE, broken.outcome());
        assertEquals(FailureKind.RATE_LIMITED, broken.failureKind());
        assertTrue(broken.isFallbackFailure());
        assertTrue(broken.message().contains("Fallback URL failed"), broken.message());
        assertEquals(1, brokenReport.fallbackFailureChecks());
        assertEquals(0, brokenReport.exitCode(false));
    }

    @Test
    void missingAssetWithInconclusiveFallbackIsConfirmedFailureNotDowngradedToInconclusive() throws IOException {
        server.answer("/repos/acme/missing/releases", TestResponse.ok("""
                [ { "tag_name": "v1.0.0", "prerelease": false, "assets": [] } ]
                """));
        server.answer("/slow-fallback.zip", new TestResponse(503, Map.of(), ""));

        writeInstaller("lsp", "missing-plus-503", """
                {
                  "id": "missing-plus-503",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "missing", "asset": "srv.zip" },
                      "url": "%s/slow-fallback.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult result = find(report, "missing-plus-503");
        assertEquals(Outcome.CONFIRMED_FAILURE, result.outcome());
        assertEquals(FailureKind.ASSET_NOT_FOUND, result.failureKind());
        assertTrue(result.message().contains("Fallback URL check inconclusive"));
        assertEquals(1, report.exitCode(false));
    }

    @Test
    void retriesTransientFailuresAndDoesNotLeakCachesAcrossRunsOnSameAuditInstance() throws IOException {
        // First response 503, retry succeeds with 200
        server.answer("/repos/acme/flaky/releases",
                new TestResponse(503, Map.of(), "Service Unavailable"),
                TestResponse.ok("""
                        [ { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                          { "name": "srv.zip", "browser_download_url": "%s/dl/srv.zip" }
                        ] } ]
                        """.formatted(server.url())));
        server.answer("/dl/srv.zip", new TestResponse(503, Map.of(), ""), TestResponse.ok("ok"));

        // Second run test: initially 404, then repaired to 200 before second run on same audit instance
        server.answer("/repaired.zip", new TestResponse(404, Map.of(), ""));

        writeInstaller("lsp", "flaky-gh", """
                { "id": "flaky-gh", "run": { "download": { "github": { "owner": "acme", "repository": "flaky", "asset": "srv.zip" } } } }
                """);
        writeInstaller("lsp", "repaired-url", """
                { "id": "repaired-url", "run": { "download": { "url": "%s/repaired.zip" } } }
                """.formatted(server.url()));

        InstallerDownloadAudit audit = new InstallerDownloadAudit(
                server.url(), server.url(), Map.<String, String>of()::get, 5_000, 1);

        AuditReport firstRun = audit.run(tempDir);
        assertEquals(Outcome.PASS, find(firstRun, "flaky-gh").outcome());
        assertEquals(Outcome.CONFIRMED_FAILURE, find(firstRun, "repaired-url").outcome());

        // Repair the URL and rerun using the SAME InstallerDownloadAudit instance
        server.answer("/repaired.zip", TestResponse.ok("fixed"));
        AuditReport secondRun = audit.run(tempDir);
        assertEquals(Outcome.PASS, find(secondRun, "repaired-url").outcome());
        assertEquals(0, secondRun.exitCode(false));
    }

    @Test
    void mavenResolutionAndUnreachableArtifact() throws IOException {
        server.answer("/com/example/good-ls/maven-metadata.xml", mavenMetadata("2.0.0"));
        server.answer("/com/example/bad-ls/maven-metadata.xml", mavenMetadata("2.0.0"));
        server.answer("/com/example/good-ls/2.0.0/good-ls-2.0.0.jar", TestResponse.ok("jar"));
        server.answer("/com/example/good-ls/1.9.0/good-ls-1.9.0.jar", TestResponse.ok("old-jar"));
        server.answer("/com/example/bad-ls/2.0.0/bad-ls-2.0.0.jar", new TestResponse(404, Map.of(), ""));

        writeInstaller("lsp", "good-maven", """
                {
                  "id": "good-maven",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "good-ls" },
                      "url": "%s/com/example/good-ls/1.9.0/good-ls-1.9.0.jar"
                    }
                  }
                }
                """.formatted(server.url()));

        writeInstaller("lsp", "bad-maven", """
                {
                  "id": "bad-maven",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "bad-ls" }
                    }
                  }
                }
                """);

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult good = find(report, "good-maven");
        assertEquals(Outcome.PASS, good.outcome());
        assertEquals("2.0.0", good.latestVersionOrTag());
        assertEquals("1.9.0", good.fallbackVersionOrTag());
        assertEquals(FreshnessStatus.OUTDATED, good.freshness());

        CheckResult bad = find(report, "bad-maven");
        assertEquals(Outcome.CONFIRMED_FAILURE, bad.outcome());
        assertEquals(FailureKind.MAVEN_ARTIFACT_UNREACHABLE, bad.failureKind());
    }

    @Test
    void mavenLookupOlderThanFallbackIsClassifiedAsDiscrepancyNotOutdated() throws IOException {
        server.answer("/com/example/camel-ls/maven-metadata.xml", mavenMetadata("1.31.0"));
        server.answer("/com/example/camel-ls/1.31.0/camel-ls-1.31.0.jar", TestResponse.ok("old-jar"));
        server.answer("/com/example/camel-ls/1.38.0/camel-ls-1.38.0.jar", TestResponse.ok("new-jar"));

        writeInstaller("lsp", "camel-ls", """
                {
                  "id": "camel-ls",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "camel-ls" },
                      "url": "%s/com/example/camel-ls/1.38.0/camel-ls-1.38.0.jar"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.outdatedFallbackChecks());
        assertEquals(1, report.discrepancyChecks());
        assertEquals(1, report.discrepancyInstallers());
        CheckResult camel = find(report, "camel-ls");
        assertEquals(Outcome.PASS, camel.outcome());
        assertEquals("1.31.0", camel.latestVersionOrTag());
        assertEquals("1.38.0", camel.fallbackVersionOrTag());
        assertEquals(FreshnessStatus.DISCREPANCY, camel.freshness());
        assertTrue(report.toMarkdown().contains("Lookup / Fallback Version Disagreements"));
        // Only an outdated fallback fails the run with failOnOutdated, not one which is newer than the lookup
        assertEquals(0, report.exitCode(true));
    }

    @Test
    void dynamicLookupFailureDistinguishesReachableVsBrokenFallback() throws IOException {
        server.answer("/repos/acme/mismatch/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v2.0.0",
                    "prerelease": false,
                    "assets": []
                  }
                ]
                """));
        server.answer("/dl/v1.0.0/ok.zip", TestResponse.ok("ok"));
        server.answer("/dl/v1.0.0/dead.zip", new TestResponse(404, Map.of(), ""));

        writeInstaller("lsp", "degraded-srv", """
                {
                  "id": "degraded-srv",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "mismatch", "asset": "srv.zip" },
                      "url": "%s/dl/v1.0.0/ok.zip"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "broken-srv", """
                {
                  "id": "broken-srv",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "mismatch", "asset": "srv.zip" },
                      "url": "%s/dl/v1.0.0/dead.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(2, report.dynamicLookupFailureChecks());
        assertEquals(1, report.degradedChecks());
        assertEquals(1, report.confirmedFailures());
        assertEquals(1, report.fallbackFailureChecks());
        assertEquals(1, report.exitCode(false));

        CheckResult degraded = find(report, "degraded-srv");
        assertEquals(Outcome.DEGRADED, degraded.outcome());
        assertTrue(degraded.isDynamicLookupFailure());
        assertFalse(degraded.isFallbackFailure());
        assertTrue(degraded.hasReachableFallback());

        CheckResult broken = find(report, "broken-srv");
        assertEquals(Outcome.CONFIRMED_FAILURE, broken.outcome());
        assertTrue(broken.isDynamicLookupFailure());
        assertTrue(broken.isFallbackFailure());
        assertFalse(broken.hasReachableFallback());

        String md = report.toMarkdown();
        assertTrue(md.contains("Degraded (fallback reachable)"));
        assertTrue(md.contains("Broken (no working fallback)"));
        assertTrue(md.contains("### Fallback URL Failures"));
    }

    @Test
    void fallbackUsingLatestCompatibleAssetIsNotMarkedOutdatedWhenNewerReleaseLacksAsset() throws IOException {
        server.answer("/repos/acme/compat/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [] },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url())));
        server.answer("/acme/compat/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        server.answer("/repos/acme/compat-behind/releases", TestResponse.ok("""
                [
                  { "tag_name": "v3.0.0", "prerelease": false, "assets": [] },
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                  ] },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/acme/compat-behind/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "latest-compat", """
                {
                  "id": "latest-compat",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "compat", "asset": "srv.zip" },
                      "url": "%s/acme/compat/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        writeInstaller("lsp", "newer-compat-exists", """
                {
                  "id": "newer-compat-exists",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "compat-behind", "asset": "srv.zip" },
                      "url": "%s/acme/compat-behind/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(2, report.dynamicLookupFailureChecks());
        assertEquals(2, report.degradedChecks());
        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.exitCode(false));
        assertEquals(1, report.latestCompatibleChecks());
        assertEquals(1, report.outdatedFallbackChecks());

        CheckResult compat = find(report, "latest-compat");
        assertEquals(Outcome.DEGRADED, compat.outcome());
        assertEquals(FailureKind.ASSET_NOT_FOUND, compat.failureKind());
        assertEquals(FreshnessStatus.LATEST_COMPATIBLE, compat.freshness());
        assertEquals(0, compat.releasesBehind());

        CheckResult behind = find(report, "newer-compat-exists");
        assertEquals(Outcome.DEGRADED, behind.outcome());
        assertEquals(FailureKind.ASSET_NOT_FOUND, behind.failureKind());
        assertEquals(FreshnessStatus.OUTDATED, behind.freshness());
        assertEquals(1, behind.releasesBehind());
    }

    @Test
    void releaseWithNullAssetsCountsAsAReleaseWithoutTheAsset() {
        JsonArray releases = JsonParser.parseString("""
                [
                  { "tag_name": "v3.0.0", "prerelease": false, "assets": null },
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [ { "name": "srv.zip" } ] },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [ { "name": "srv.zip" } ] }
                ]
                """).getAsJsonArray();

        // v3.0.0 has no srv.zip, so the fallback of v1.0.0 is one compatible release behind, rather than a
        // ClassCastException which fails the target
        assertEquals(1, AuditFetcherAdapter.countGitHubReleasesBehind(releases, false, "srv.zip", "v1.0.0"));
    }

    @Test
    void fallbackHostOwnerRepoMismatchYieldsUnavailableFreshness() throws IOException {
        server.answer("/repos/acme/real-repo/releases", TestResponse.ok("""
                [
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url())));
        server.answer("/dl/v1.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/other-owner/other-repo/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "wrong-repo-fallback", """
                {
                  "id": "wrong-repo-fallback",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "real-repo", "asset": "srv.zip" },
                      "url": "%s/other-owner/other-repo/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult r = find(report, "wrong-repo-fallback");
        assertEquals(Outcome.PASS, r.outcome());
        assertEquals(FreshnessStatus.UNAVAILABLE, r.freshness());
    }

    @Test
    void malformedReleaseHistoryDoesNotAbortAuditAndYieldsUnavailableFreshness() throws IOException {
        server.answer("/repos/acme/malformed-history/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v2.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                    ]
                  },
                  null,
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                    ]
                  }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/dl/v2.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/acme/malformed-history/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "malformed-hist", """
                {
                  "id": "malformed-hist",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "malformed-history", "asset": "srv.zip" },
                      "url": "%s/acme/malformed-history/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult r = find(report, "malformed-hist");
        assertEquals(Outcome.PASS, r.outcome());
        assertEquals(FreshnessStatus.UNAVAILABLE, r.freshness());
        assertNull(r.releasesBehind());
    }

    @Test
    void fallbackTagAbsentFromReleasesYieldsUnavailableFreshness() throws IOException {
        server.answer("/repos/acme/history/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url())));
        server.answer("/dl/v2.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/acme/history/releases/download/v0.5.0/srv.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "old-history", """
                {
                  "id": "old-history",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "history", "asset": "srv.zip" },
                      "url": "%s/acme/history/releases/download/v0.5.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult result = find(report, "old-history");
        assertEquals(Outcome.PASS, result.outcome());
        assertEquals(FreshnessStatus.UNAVAILABLE, result.freshness());
        assertNull(result.releasesBehind());
        assertEquals(0, report.outdatedFallbackChecks());
        assertEquals(0, report.latestCompatibleChecks());
        assertEquals(1, report.unavailableFreshnessChecks());
        assertEquals(1, report.unavailableFreshnessInstallers());
        String md = report.toMarkdown();
        assertTrue(md.contains("Unknown Fallback Freshness"));
        assertFalse(md.contains("All installer download checks passed and all tracked fallbacks are current."));
        // A fallback whose freshness isn't known isn't an outdated one
        assertEquals(0, report.exitCode(true));
    }

    @Test
    void mavenVersionComparisonHandlesQualifiersEquivalenceAndIncomparableVersions() throws IOException {
        server.answer("/com/example/final-ls/maven-metadata.xml", mavenMetadata("2.0.0.Final"));
        server.answer("/com/example/equiv-ls/maven-metadata.xml", mavenMetadata("1.0.0"));
        server.answer("/com/example/incomp-ls/maven-metadata.xml", mavenMetadata("1.0.0-beta"));
        server.answer("/com/example/final-ls/2.0.0.Final/final-ls-2.0.0.Final.jar", TestResponse.ok("jar"));
        server.answer("/com/example/final-ls/1.0.0.Final/final-ls-1.0.0.Final.jar", TestResponse.ok("jar"));
        server.answer("/com/example/equiv-ls/1.0.0/equiv-ls-1.0.0.jar", TestResponse.ok("jar"));
        server.answer("/com/example/equiv-ls/1.0/equiv-ls-1.0.jar", TestResponse.ok("jar"));
        server.answer("/com/example/incomp-ls/1.0.0-beta/incomp-ls-1.0.0-beta.jar", TestResponse.ok("jar"));
        server.answer("/com/example/incomp-ls/1.0.0-alpha/incomp-ls-1.0.0-alpha.jar", TestResponse.ok("jar"));

        writeInstaller("lsp", "a-final-ls", """
                {
                  "id": "a-final-ls",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "final-ls" },
                      "url": "%s/com/example/final-ls/1.0.0.Final/final-ls-1.0.0.Final.jar"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "b-equiv-ls", """
                {
                  "id": "b-equiv-ls",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "equiv-ls" },
                      "url": "%s/com/example/equiv-ls/1.0/equiv-ls-1.0.jar"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "c-incomp-ls", """
                {
                  "id": "c-incomp-ls",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "incomp-ls" },
                      "url": "%s/com/example/incomp-ls/1.0.0-alpha/incomp-ls-1.0.0-alpha.jar"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(FreshnessStatus.OUTDATED, find(report, "a-final-ls").freshness());
        assertEquals(FreshnessStatus.CURRENT, find(report, "b-equiv-ls").freshness());
        assertEquals(FreshnessStatus.UNAVAILABLE, find(report, "c-incomp-ls").freshness());
        assertEquals(1, report.outdatedFallbackChecks());
        assertEquals(1, report.unavailableFreshnessChecks());
    }

    @Test
    void refusedTokenFollowedByAnonymous404ReportsAuthErrorAndRateLimitPreservesRateLimited() throws IOException {
        server.answer("/repos/acme/private-or-bad/releases",
                new TestResponse(401, Map.of(), "{\"message\":\"Bad credentials\"}"),
                new TestResponse(404, Map.of(), "{\"message\":\"Not Found\"}"));
        server.answer("/repos/acme/rate-404/releases",
                new TestResponse(403,
                        Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Limit", "5000", "X-RateLimit-Reset", "1795444507"),
                        "{\"message\":\"API rate limit exceeded\"}"),
                new TestResponse(404, Map.of(), "{\"message\":\"Not Found\"}"));
        server.answer("/repos/acme/retry-ok/releases",
                new TestResponse(401, Map.of(), "{\"message\":\"Bad credentials\"}"),
                TestResponse.ok("""
                        [ { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                          { "name": "a.zip", "browser_download_url": "%s/dl/v1.0.0/a.zip" }
                        ] } ]
                        """.formatted(server.url())));
        server.answer("/dl/v1.0.0/a.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "auth-404", """
                { "id": "auth-404", "run": { "download": { "github": { "owner": "acme", "repository": "private-or-bad", "asset": "a.zip" } } } }
                """);
        writeInstaller("lsp", "rate-404", """
                { "id": "rate-404", "run": { "download": { "github": { "owner": "acme", "repository": "rate-404", "asset": "a.zip" } } } }
                """);
        writeInstaller("lsp", "retry-ok", """
                { "id": "retry-ok", "run": { "download": { "github": { "owner": "acme", "repository": "retry-ok", "asset": "a.zip" } } } }
                """);

        AuditReport report = createAudit(Map.of("GITHUB_TOKEN", SECRET_TOKEN)).run(tempDir);

        CheckResult authResult = find(report, "auth-404");
        assertEquals(Outcome.INCONCLUSIVE, authResult.outcome());
        assertEquals(FailureKind.AUTH_ERROR, authResult.failureKind());

        CheckResult rateResult = find(report, "rate-404");
        assertEquals(Outcome.INCONCLUSIVE, rateResult.outcome());
        assertEquals(FailureKind.RATE_LIMITED, rateResult.failureKind());

        CheckResult retryOk = find(report, "retry-ok");
        assertEquals(Outcome.PASS, retryOk.outcome());
        assertEquals("v1.0.0", retryOk.latestVersionOrTag());

        assertFalse(report.toJson().contains(SECRET_TOKEN));
        assertFalse(report.toMarkdown().contains(SECRET_TOKEN));
    }

    @Test
    void cachesFailedGitHubAndMavenLookupsAcrossPlatformsInSameAuditRun() throws IOException {
        server.answer("/repos/acme/cached-fail/releases", new TestResponse(403,
                Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Limit", "60", "X-RateLimit-Reset", "1795444507"),
                "{\"message\":\"API rate limit exceeded\"}"));
        server.answer("/com/example/multi-fail/maven-metadata.xml", new TestResponse(503, Map.of(), "Service Unavailable"));
        server.answer("/win.jar", TestResponse.ok("jar"));
        server.answer("/lin.jar", TestResponse.ok("jar"));
        server.answer("/mac.jar", TestResponse.ok("jar"));

        writeInstaller("lsp", "multi-platform-rate", """
                {
                  "id": "multi-platform-rate",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "cached-fail",
                        "asset": {
                          "windows": "srv-win.zip",
                          "unix": "srv-linux.zip",
                          "mac": "srv-mac.zip"
                        }
                      }
                    }
                  }
                }
                """);

        writeInstaller("lsp", "multi-maven-fail", """
                {
                  "id": "multi-maven-fail",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "multi-fail" },
                      "url": {
                        "windows": "%s/win.jar",
                        "unix": "%s/lin.jar",
                        "mac": "%s/mac.jar"
                      }
                    }
                  }
                }
                """.formatted(server.url(), server.url(), server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        // A lookup which couldn't be checked is inconclusive, also where the fallback works
        assertEquals(12, report.inconclusiveChecks());
        assertEquals(0, report.degradedChecks());
        List<CheckResult> mavenResults = report.results().stream()
                .filter(r -> "multi-maven-fail".equals(r.installerId()))
                .toList();
        assertFalse(mavenResults.isEmpty());
        assertTrue(mavenResults.stream().allMatch(r -> r.failureKind() == FailureKind.HTTP_ERROR));
        assertEquals(1, server.requestCount("/repos/acme/cached-fail/releases"));
        assertEquals(1, server.requestCount("/com/example/multi-fail/maven-metadata.xml"));
    }

    @Test
    void malformedGitHubAndMavenJsonWith200CachesFailureAsParseError() throws IOException {
        server.answer("/repos/acme/bad-json/releases", TestResponse.ok("{not-valid-json"));
        server.answer("/com/example/bad-json/maven-metadata.xml", TestResponse.ok("<metadata><versioning>"));
        server.answer("/win.jar", TestResponse.ok("jar"));
        server.answer("/lin.jar", TestResponse.ok("jar"));
        server.answer("/mac.jar", TestResponse.ok("jar"));

        writeInstaller("lsp", "gh-bad-json", """
                {
                  "id": "gh-bad-json",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "bad-json",
                        "asset": {
                          "windows": "srv-win.zip",
                          "unix": "srv-linux.zip",
                          "mac": "srv-mac.zip"
                        }
                      }
                    }
                  }
                }
                """);

        writeInstaller("lsp", "maven-bad-json", """
                {
                  "id": "maven-bad-json",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "bad-json" },
                      "url": {
                        "windows": "%s/win.jar",
                        "unix": "%s/lin.jar",
                        "mac": "%s/mac.jar"
                      }
                    }
                  }
                }
                """.formatted(server.url(), server.url(), server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        for (String id : List.of("gh-bad-json", "maven-bad-json")) {
            List<CheckResult> results = report.results().stream().filter(r -> id.equals(r.installerId())).toList();
            assertFalse(results.isEmpty(), id);
            assertTrue(results.stream().allMatch(r -> r.failureKind() == FailureKind.PARSE_ERROR), id);
        }
        assertEquals(1, server.requestCount("/repos/acme/bad-json/releases"));
        assertEquals(1, server.requestCount("/com/example/bad-json/maven-metadata.xml"));
    }

    @Test
    void fallbackWhoseOwnReleaseLacksMatchingAssetIsNotMarkedLatestCompatible() throws IOException {
        server.answer("/repos/acme/no-compat/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [] },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [] }
                ]
                """));
        server.answer("/acme/no-compat/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "incompatible-fallback-release", """
                {
                  "id": "incompatible-fallback-release",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "no-compat", "asset": "srv.zip" },
                      "url": "%s/acme/no-compat/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult result = find(report, "incompatible-fallback-release");
        assertEquals(Outcome.DEGRADED, result.outcome());
        assertEquals(FailureKind.ASSET_NOT_FOUND, result.failureKind());
        assertEquals(FreshnessStatus.UNAVAILABLE, result.freshness());
        assertEquals(0, report.latestCompatibleChecks());
        assertEquals(1, report.unavailableFreshnessChecks());
    }

    @Test
    void sameTagWithAssetNotFoundYieldsUnavailableWhileFoundYieldsCurrent() throws IOException {
        server.answer("/repos/acme/same-tag-miss/releases", TestResponse.ok("""
                [ { "tag_name": "v1.0.0", "prerelease": false, "assets": [] } ]
                """));
        server.answer("/acme/same-tag-miss/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        server.answer("/repos/acme/same-tag-hit/releases", TestResponse.ok("""
                [ { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                  { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                ] } ]
                """.formatted(server.url())));
        server.answer("/dl/v1.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/acme/same-tag-hit/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "same-tag-miss", """
                {
                  "id": "same-tag-miss",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "same-tag-miss", "asset": "srv.zip" },
                      "url": "%s/acme/same-tag-miss/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        writeInstaller("lsp", "same-tag-hit", """
                {
                  "id": "same-tag-hit",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "same-tag-hit", "asset": "srv.zip" },
                      "url": "%s/acme/same-tag-hit/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult miss = find(report, "same-tag-miss");
        assertEquals(FailureKind.ASSET_NOT_FOUND, miss.failureKind());
        assertEquals(FreshnessStatus.UNAVAILABLE, miss.freshness());
        assertNull(miss.releasesBehind());

        CheckResult hit = find(report, "same-tag-hit");
        assertEquals(Outcome.PASS, hit.outcome());
        assertEquals(FreshnessStatus.CURRENT, hit.freshness());
        assertEquals(0, hit.releasesBehind());
    }

    @Test
    void largeNumericVersionSegmentsCompareWithoutOverflow() {
        assertEquals(1, InstallerDownloadAudit.compareVersions("20261219999999999999.1.0", "20261219999999999998.1.0"));
        assertEquals(-1, InstallerDownloadAudit.compareVersions("20261219999999999998.1.0", "20261219999999999999.1.0"));
        assertEquals(0, InstallerDownloadAudit.compareVersions("20261219999999999999.1", "20261219999999999999.1.0"));
        assertEquals(1, InstallerDownloadAudit.compareVersions("20261219999999999999.2.0.Final", "20261219999999999999.1.0.Final"));
        assertNull(InstallerDownloadAudit.compareVersions("20261219999999999999-alpha", "20261219999999999999-beta"));
    }

    @Test
    void handlesBlankFixedUrlBlankGitHubAssetAndBlankFallbacksWithoutThrowing() throws IOException {
        server.answer("/repos/acme/blank-test/releases", TestResponse.ok("""
                [ { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                  { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                ] } ]
                """.formatted(server.url())));
        server.answer("/dl/v1.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/fallback/ok.zip", TestResponse.ok("ok"));

        server.answer("/com/example/maven-blank/maven-metadata.xml", mavenMetadata("1.0.0"));
        server.answer("/com/example/maven-blank/1.0.0/maven-blank-1.0.0.jar", TestResponse.ok("jar"));

        writeInstaller("lsp", "blank-fixed-url", """
                { "id": "blank-fixed-url", "run": { "download": { "url": "   " } } }
                """);

        writeInstaller("lsp", "blank-gh-asset", """
                {
                  "id": "blank-gh-asset",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "blank-test", "asset": "   " },
                      "url": "%s/fallback/ok.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        writeInstaller("lsp", "blank-gh-fallback", """
                {
                  "id": "blank-gh-fallback",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "blank-test", "asset": "srv.zip" },
                      "url": "  "
                    }
                  }
                }
                """);

        writeInstaller("lsp", "blank-maven-fallback", """
                {
                  "id": "blank-maven-fallback",
                  "run": {
                    "download": {
                      "maven": { "groupId": "com.example", "artifactId": "maven-blank" },
                      "url": " "
                    }
                  }
                }
                """);

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult blankFixed = find(report, "blank-fixed-url");
        assertEquals(Outcome.CONFIRMED_FAILURE, blankFixed.outcome());
        assertEquals(FailureKind.MISSING_FALLBACK_URL, blankFixed.failureKind());
        assertTrue(blankFixed.isFallbackFailure());

        // Blank asset with reachable fallback is audited as a fixed URL and passes
        CheckResult blankAsset = find(report, "blank-gh-asset");
        assertEquals(Outcome.PASS, blankAsset.outcome());
        assertEquals("url", blankAsset.sourceType());

        // Valid GitHub lookup + blank fallback: platform is usable (PASS), fallback failure is still recorded
        CheckResult blankGhFallback = find(report, "blank-gh-fallback");
        assertEquals(Outcome.PASS, blankGhFallback.outcome());
        assertEquals(FailureKind.MISSING_FALLBACK_URL, blankGhFallback.failureKind());
        assertTrue(blankGhFallback.isFallbackFailure());

        // Valid Maven lookup + blank fallback: platform is usable (PASS), fallback failure is still recorded
        CheckResult blankMavenFallback = find(report, "blank-maven-fallback");
        assertEquals(Outcome.PASS, blankMavenFallback.outcome());
        assertEquals(FailureKind.MISSING_FALLBACK_URL, blankMavenFallback.failureKind());
        assertTrue(blankMavenFallback.isFallbackFailure());
        assertEquals("1.0.0", blankMavenFallback.latestVersionOrTag());
    }

    @Test
    void headTimeoutFollowedByGet404OrGet200UsesDefinitiveGetResult() throws IOException {
        server.answer("/head-503-get-404.zip", TestResponse.headStatusGetStatus(503, 404, ""));
        server.answer("/head-503-get-200.zip", TestResponse.headStatusGetStatus(503, 200, "ok"));

        UrlReachabilityChecker checker = new UrlReachabilityChecker(2_000, 5, 0);

        UrlReachabilityChecker.Result r404 = checker.check(server.url() + "/head-503-get-404.zip");
        assertEquals(UrlReachabilityChecker.Status.HTTP_ERROR, r404.status());
        assertEquals(404, r404.httpStatus());

        UrlReachabilityChecker.Result r200 = checker.check(server.url() + "/head-503-get-200.zip");
        assertEquals(UrlReachabilityChecker.Status.REACHABLE, r200.status());
        assertEquals(200, r200.httpStatus());
    }

    @Test
    void unknownHostIsClassifiedAsPermanentFailureWithExceptionClassName() throws IOException {
        UrlReachabilityChecker checker = new UrlReachabilityChecker(2_000, 5, 0);
        UrlReachabilityChecker.Result result = checker.check("https://nonexistent.invalid/server.zip");
        assertEquals(UrlReachabilityChecker.Status.HTTP_ERROR, result.status());
        assertNotNull(result.errorMessage());
        assertTrue(result.errorMessage().contains("UnknownHostException"));
    }

    @Test
    void redactsCredentialsEmbeddedInFallbackUrlsFromJsonAndMarkdown() throws IOException {
        server.answer("/secret/server.zip", TestResponse.ok("ok"));
        String credUrl = server.url().replace("http://", "http://alice:supersecretpass@") + "/secret/server.zip?token=myquerysecret";

        writeInstaller("lsp", "cred-url", """
                { "id": "cred-url", "run": { "download": { "url": "%s" } } }
                """.formatted(credUrl));

        AuditReport report = createAudit(Map.of()).run(tempDir);
        String json = report.toJson();
        String md = report.toMarkdown();

        assertFalse(json.contains("supersecretpass"));
        assertFalse(json.contains("myquerysecret"));
        assertFalse(md.contains("supersecretpass"));
        assertFalse(md.contains("myquerysecret"));
    }

    @Test
    void unsupportedUrlSchemesAndMalformedUrlsDoNotCrashAudit() throws IOException {
        server.answer("/valid.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "ftp-url", """
                { "id": "ftp-url", "run": { "download": { "url": "ftp://example.com/server.zip" } } }
                """);
        writeInstaller("lsp", "malformed-url", """
                { "id": "malformed-url", "run": { "download": { "url": "not a valid url" } } }
                """);
        writeInstaller("lsp", "valid-http", """
                { "id": "valid-http", "run": { "download": { "url": "%s/valid.zip" } } }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult ftp = find(report, "ftp-url");
        assertEquals(Outcome.CONFIRMED_FAILURE, ftp.outcome());
        assertEquals(FailureKind.FALLBACK_URL_UNREACHABLE, ftp.failureKind());
        assertEquals("INVALID URL", ftp.fallbackUrlStatus());

        CheckResult malformed = find(report, "malformed-url");
        assertEquals(Outcome.CONFIRMED_FAILURE, malformed.outcome());
        assertEquals(FailureKind.FALLBACK_URL_UNREACHABLE, malformed.failureKind());
        assertEquals("INVALID URL", malformed.fallbackUrlStatus());

        CheckResult valid = find(report, "valid-http");
        assertEquals(Outcome.PASS, valid.outcome());
        assertEquals("OK (200)", valid.fallbackUrlStatus());
    }

    @Test
    void handlesHeadRejectedRedirectAndFallbackErrors() throws IOException {
        server.answer("/no-head.zip", TestResponse.headRejectedGetOk("payload"));
        server.answer("/redirect.zip", new TestResponse(302, Map.of("Location", server.url() + "/final.zip"), ""));
        server.answer("/final.zip", TestResponse.ok("final"));
        server.answer("/broken.zip", new TestResponse(404, Map.of(), ""));
        server.answer("/temp-error.zip", new TestResponse(503, Map.of(), ""));

        writeInstaller("lsp", "head-rejected", """
                { "id": "head-rejected", "run": { "download": { "url": "%s/no-head.zip" } } }
                """.formatted(server.url()));
        writeInstaller("lsp", "redirect-ok", """
                { "id": "redirect-ok", "run": { "download": { "url": "%s/redirect.zip" } } }
                """.formatted(server.url()));
        writeInstaller("lsp", "broken-url", """
                { "id": "broken-url", "run": { "download": { "url": "%s/broken.zip" } } }
                """.formatted(server.url()));
        writeInstaller("lsp", "temp-url", """
                { "id": "temp-url", "run": { "download": { "url": "%s/temp-error.zip" } } }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(Outcome.PASS, find(report, "head-rejected").outcome());
        assertEquals(Outcome.PASS, find(report, "redirect-ok").outcome());
        assertEquals(Outcome.CONFIRMED_FAILURE, find(report, "broken-url").outcome());
        assertEquals(FailureKind.FALLBACK_URL_UNREACHABLE, find(report, "broken-url").failureKind());
        assertEquals(Outcome.INCONCLUSIVE, find(report, "temp-url").outcome());
        assertEquals(FailureKind.URL_CHECK_INCONCLUSIVE, find(report, "temp-url").failureKind());
    }

    @Test
    void detectsMissingPlatformFallbackAndNeverExecutesCommands() throws IOException {
        Path sentinel = tempDir.resolve("should-not-exist.txt");
        server.answer("/repos/acme/partial/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv-win.zip", "browser_download_url": "%s/dl/win.zip" },
                      { "name": "srv-mac.zip", "browser_download_url": "%s/dl/mac.zip" }
                    ]
                  }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/dl/win.zip", TestResponse.ok("ok"));
        server.answer("/dl/mac.zip", TestResponse.ok("ok"));
        server.answer("/fallback/win.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "partial-fallback", """
                {
                  "id": "partial-fallback",
                  "check": {
                    "exec": {
                      "command": "touch %s"
                    }
                  },
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "partial",
                        "asset": {
                          "windows": "srv-win.zip",
                          "mac": "srv-mac.zip"
                        }
                      },
                      "url": {
                        "windows": "%s/fallback/win.zip"
                      },
                      "onSuccess": {
                        "exec": {
                          "command": "touch %s"
                        }
                      }
                    }
                  }
                }
                """.formatted(sentinel.toString().replace("\\", "/"), server.url(),
                sentinel.toString().replace("\\", "/")));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertFalse(Files.exists(sentinel), "Audit must never execute installer commands");
        assertTrue(report.results().stream()
                .anyMatch(r -> r.platform().startsWith("mac/") && r.failureKind() == FailureKind.MISSING_FALLBACK_URL && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream()
                .anyMatch(r -> r.platform().startsWith("windows/") && r.outcome() == Outcome.PASS));

        var jsonObj = JsonParser.parseString(report.toJson()).getAsJsonObject();
        assertNotNull(jsonObj.get("results"));
    }

    @Test
    void handlesTimeoutAndNetworkFailureAsInconclusive() throws IOException {
        int unusedPort;
        try (var sock = new ServerSocket(0)) {
            unusedPort = sock.getLocalPort();
        }
        writeInstaller("lsp", "unreachable-port", """
                { "id": "unreachable-port", "run": { "download": { "url": "http://127.0.0.1:%d/file.zip" } } }
                """.formatted(unusedPort));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(1, report.inconclusiveChecks());
        assertEquals(0, report.exitCode(false));
        assertEquals(FailureKind.URL_CHECK_INCONCLUSIVE, find(report, "unreachable-port").failureKind());
    }

    @Test
    void inconclusiveLookupWithReachableFallbackIsInconclusiveAndExitsZero() throws IOException {
        server.answer("/repos/acme/inconc-fb/releases", new TestResponse(503, Map.of(), "busy"));
        server.answer("/acme/inconc-fb/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));
        writeInstaller("lsp", "inconc-fb", """
                {
                  "id": "inconc-fb",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "inconc-fb", "asset": "srv.zip" },
                      "url": "%s/acme/inconc-fb/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult result = find(report, "inconc-fb");
        // A real install whose lookup works gets the URL of the lookup, which couldn't be checked
        assertEquals(Outcome.INCONCLUSIVE, result.outcome());
        assertEquals(FailureKind.HTTP_ERROR, result.failureKind());
        assertFalse(result.fallbackFailed());
        assertEquals(0, report.degradedChecks());
        assertEquals(1, report.inconclusiveChecks());
        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.exitCode(false));
        assertFalse(report.toMarkdown().contains("All installer download checks passed"));
    }

    @Test
    void redirectLoopIsDetectedImmediatelyWithoutExhaustingMaxRedirects() throws IOException {
        server.answer("/loop-a", new TestResponse(302, Map.of("Location", server.url() + "/loop-b"), ""));
        server.answer("/loop-b", new TestResponse(302, Map.of("Location", server.url() + "/loop-a"), ""));

        UrlReachabilityChecker checker = new UrlReachabilityChecker(2_000, 10, 0);
        UrlReachabilityChecker.Result result = checker.check(server.url() + "/loop-a");

        assertEquals(UrlReachabilityChecker.Status.INCONCLUSIVE, result.status());
        assertNotNull(result.errorMessage());
        assertTrue(result.errorMessage().contains("Redirect loop"));
        assertTrue(server.requestCount("/loop-a") <= 4);
    }

    @Test
    void malformedAssetObjectDoesNotAbortAuditAndYieldsUnavailableFreshness() throws IOException {
        server.answer("/repos/acme/bad-asset/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [ {} ] },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url())));
        server.answer("/acme/bad-asset/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/ok.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "bad-asset", """
                {
                  "id": "bad-asset",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "bad-asset", "asset": "srv.zip" },
                      "url": "%s/acme/bad-asset/releases/download/v1.0.0/srv.zip"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "healthy-after-bad-asset", """
                { "id": "healthy-after-bad-asset", "run": { "download": { "url": "%s/ok.zip" } } }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult bad = find(report, "bad-asset");
        assertEquals(Outcome.DEGRADED, bad.outcome());
        assertEquals(FailureKind.PARSE_ERROR, bad.failureKind());
        assertEquals(FreshnessStatus.UNAVAILABLE, bad.freshness());
        assertEquals(Outcome.PASS, find(report, "healthy-after-bad-asset").outcome());
    }

    @Test
    void auditTimeBudgetExceededMarksRemainingTargetsInconclusive() throws IOException {
        writeInstaller("lsp", "budget-target", """
                { "id": "budget-target", "run": { "download": { "url": "%s/never-called.zip" } } }
                """.formatted(server.url()));

        InstallerDownloadAudit audit = new InstallerDownloadAudit(
                server.url(), server.url(), Map.<String, String>of()::get, 1_000, 0, 0L);
        AuditReport report = audit.run(tempDir);

        CheckResult result = find(report, "budget-target");
        assertEquals(Outcome.INCONCLUSIVE, result.outcome());
        assertEquals(FailureKind.BUDGET_EXCEEDED, result.failureKind());
        assertTrue(result.message() != null && result.message().contains("budget"));
        assertEquals(0, report.exitCode(false));
    }

    @Test
    void connectionErrorsUseConnectionErrorLabelRatherThanInvalidUrl() throws IOException {
        writeInstaller("lsp", "dns-fail", """
                { "id": "dns-fail", "run": { "download": { "url": "https://nonexistent.invalid/server.zip" } } }
                """);

        AuditReport report = createAudit(Map.of()).run(tempDir);
        CheckResult result = find(report, "dns-fail");
        assertEquals(Outcome.CONFIRMED_FAILURE, result.outcome());
        assertEquals("CONNECTION ERROR", result.fallbackUrlStatus());
    }

    @Test
    void malformedReleaseHistoryVariantsYieldUnavailableWithoutAborting() throws IOException {
        server.answer("/repos/acme/hist-nonobj/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                  ] },
                  "not-an-object",
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/repos/acme/hist-bad-assets/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                  ] },
                  { "tag_name": "v1.5.0", "prerelease": false, "assets": "not-an-array" },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/repos/acme/hist-null-asset/releases", TestResponse.ok("""
                [
                  { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                  ] },
                  { "tag_name": "v1.5.0", "prerelease": false, "assets": [ null, {} ] },
                  { "tag_name": "v1.0.0", "prerelease": false, "assets": [
                    { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                  ] }
                ]
                """.formatted(server.url(), server.url())));
        server.answer("/dl/v2.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/fb/v1.0.0/srv.zip", TestResponse.ok("ok"));

        for (String id : List.of("hist-nonobj", "hist-bad-assets", "hist-null-asset")) {
            writeInstaller("lsp", id, """
                    {
                      "id": "%s",
                      "run": {
                        "download": {
                          "github": { "owner": "acme", "repository": "%s", "asset": "srv.zip" },
                          "url": "%s/acme/%s/releases/download/v1.0.0/srv.zip"
                        }
                      }
                    }
                    """.formatted(id, id, server.url(), id));
            server.answer("/acme/" + id + "/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));
        }

        AuditReport report = createAudit(Map.of()).run(tempDir);
        assertEquals(0, report.confirmedFailures());
        for (String id : List.of("hist-nonobj", "hist-bad-assets", "hist-null-asset")) {
            CheckResult r = find(report, id);
            assertEquals(Outcome.PASS, r.outcome(), id);
            assertEquals(FreshnessStatus.UNAVAILABLE, r.freshness(), id);
            assertNull(r.releasesBehind(), id);
        }
    }

    @Test
    void aFoundDownloadWhichIsDeadFailsAlsoWithAFallbackWhichWorks() throws IOException {
        // A real install downloads the URL that the lookup found, and never its fallback
        server.answer("/repos/acme/dead-found/releases", TestResponse.ok("""
                [ { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                  { "name": "srv.zip", "browser_download_url": "%s/dl/dead/srv.zip" }
                ] } ]
                """.formatted(server.url())));
        server.answer("/dl/dead/srv.zip", new TestResponse(404, Map.of(), ""));
        server.answer("/com/example/dead-jar/maven-metadata.xml", mavenMetadata("2.0.0"));
        server.answer("/com/example/dead-jar/2.0.0/dead-jar-2.0.0.jar", new TestResponse(404, Map.of(), ""));
        server.answer("/ok-fallback.zip", TestResponse.ok("ok"));
        writeInstaller("lsp", "dead-github", """
                { "id": "dead-github", "run": { "download": { "github": { "owner": "acme", "repository": "dead-found", "asset": "srv.zip" }, "url": "%s/ok-fallback.zip" } } }
                """.formatted(server.url()));
        writeInstaller("lsp", "dead-maven", """
                { "id": "dead-maven", "run": { "download": { "maven": { "groupId": "com.example", "artifactId": "dead-jar" }, "url": "%s/ok-fallback.zip" } } }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult github = find(report, "dead-github");
        assertEquals(Outcome.CONFIRMED_FAILURE, github.outcome());
        assertEquals(FailureKind.ASSET_URL_UNREACHABLE, github.failureKind());
        CheckResult maven = find(report, "dead-maven");
        assertEquals(Outcome.CONFIRMED_FAILURE, maven.outcome());
        assertEquals(FailureKind.MAVEN_ARTIFACT_UNREACHABLE, maven.failureKind());
        assertEquals(0, report.degradedChecks());
        assertEquals(1, report.exitCode(false));
        // The summary, which the issue of the workflow has, says so too
        String md = report.toMarkdown();
        assertTrue(md.contains("Broken (the found URL fails; installs don't use the fallback)"), md);
        assertFalse(md.contains("Degraded (fallback reachable)"), md);
    }

    @Test
    void aFoundDownloadWhoseCheckIsInconclusiveStaysInconclusiveWithAFallbackWhichWorks() throws IOException {
        server.answer("/repos/acme/busy-found/releases", TestResponse.ok("""
                [ { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                  { "name": "srv.zip", "browser_download_url": "%s/dl/busy/srv.zip" }
                ] } ]
                """.formatted(server.url())));
        server.answer("/dl/busy/srv.zip", new TestResponse(503, Map.of(), "busy"));
        server.answer("/ok-fallback.zip", TestResponse.ok("ok"));
        writeInstaller("lsp", "busy-github", """
                { "id": "busy-github", "run": { "download": { "github": { "owner": "acme", "repository": "busy-found", "asset": "srv.zip" }, "url": "%s/ok-fallback.zip" } } }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult busy = find(report, "busy-github");
        assertEquals(Outcome.INCONCLUSIVE, busy.outcome());
        assertEquals(FailureKind.URL_CHECK_INCONCLUSIVE, busy.failureKind());
        assertEquals(0, report.exitCode(false));
    }

    @Test
    void aLookupWhichCantSucceedLaterIsAConfirmedFailureAndA403WithoutReasonIsNot() throws IOException {
        // As a repository blocked for legal reasons, a Maven artifact which is gone, or a repository name with a
        // space: not worth trying again next week
        server.answer("/repos/acme/blocked/releases", new TestResponse(451, Map.of(),
                "{\"message\":\"Repository access blocked\"}"));
        server.answer("/com/example/gone/maven-metadata.xml", new TestResponse(410, Map.of(), ""));
        // As GitHub's secondary rate limit can answer, without the headers of a rate limit
        server.answer("/repos/acme/forbidden/releases", new TestResponse(403, Map.of(),
                "{\"message\":\"Forbidden\"}"));
        writeInstaller("lsp", "blocked", """
                { "id": "blocked", "run": { "download": { "github": { "owner": "acme", "repository": "blocked", "asset": "srv.zip" } } } }
                """);
        writeInstaller("lsp", "gone", """
                { "id": "gone", "run": { "download": { "maven": { "groupId": "com.example", "artifactId": "gone" } } } }
                """);
        writeInstaller("lsp", "spaced", """
                { "id": "spaced", "run": { "download": { "github": { "owner": "acme", "repository": "has space", "asset": "srv.zip" } } } }
                """);
        writeInstaller("lsp", "forbidden", """
                { "id": "forbidden", "run": { "download": { "github": { "owner": "acme", "repository": "forbidden", "asset": "srv.zip" } } } }
                """);

        AuditReport report = createAudit(Map.of()).run(tempDir);

        for (String id : List.of("blocked", "gone", "spaced")) {
            CheckResult result = find(report, id);
            assertEquals(Outcome.CONFIRMED_FAILURE, result.outcome(), id + ": " + result.message());
            assertEquals(FailureKind.PERMANENT_ERROR, result.failureKind(), id + ": " + result.message());
            assertTrue(result.isDynamicLookupFailure(), id);
        }
        CheckResult forbidden = find(report, "forbidden");
        assertEquals(Outcome.INCONCLUSIVE, forbidden.outcome(), forbidden.message());
        assertEquals(FailureKind.HTTP_ERROR, forbidden.failureKind());
        assertEquals(1, report.exitCode(false));
    }

    @Test
    void aRequestTimeoutOfAUrlIsInconclusiveRatherThanAFailure() {
        server.answer("/slow.zip", new TestResponse(408, Map.of(), ""));

        var result = new UrlReachabilityChecker(2_000, 5, 0).check(server.url() + "/slow.zip");

        assertEquals(UrlReachabilityChecker.Status.INCONCLUSIVE, result.status(), result.errorMessage());
    }

    @Test
    void aGetWhichTimesOutAfterAHeadWhichIsRefusedIsInconclusiveRatherThanAFailure() throws IOException {
        // HEAD refused, as by many CDNs, then a GET which doesn't answer within the timeout
        var answer = new CountDownLatch(1);
        HttpServer hanging = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var executor = Executors.newCachedThreadPool();
        hanging.setExecutor(executor);
        hanging.createContext("/", exchange -> {
            try {
                if ("HEAD".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                } else {
                    answer.await(10, TimeUnit.SECONDS);
                    exchange.sendResponseHeaders(200, -1);
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                exchange.close();
            }
        });
        hanging.start();
        try {
            String url = "http://127.0.0.1:" + hanging.getAddress().getPort() + "/srv.zip";

            var result = new UrlReachabilityChecker(500, 5, 0).check(url);

            assertEquals(UrlReachabilityChecker.Status.INCONCLUSIVE, result.status(), result.errorMessage());
        } finally {
            answer.countDown();
            hanging.stop(0);
            executor.shutdownNow();
        }
    }

    @Test
    void aServerWhichSendsItsAnswerSlowlyIsLeftAtTheTimeBudgetOfTheCheck() throws Exception {
        // One byte every 100 ms: no read waits as long as the timeout of 500 ms, but the whole answer takes 20 s
        String answer = "HTTP/1.1 200 OK\r\nX-Slow: " + "a".repeat(160) + "\r\nContent-Length: 0\r\n\r\n";
        List<Socket> clients = new CopyOnWriteArrayList<>();
        try (ServerSocket slow = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            Thread sender = new Thread(() -> {
                while (!slow.isClosed()) {
                    try {
                        Socket client = slow.accept();
                        clients.add(client);
                        // Not a virtual thread: the first one in the JVM which waits to write starts a thread of the
                        // JDK that never ends, "Write-Updater", which the IDE's test framework takes for a leak
                        Thread answering = new Thread(() -> {
                            try (client; OutputStream out = client.getOutputStream()) {
                                for (byte b : answer.getBytes(StandardCharsets.US_ASCII)) {
                                    out.write(b);
                                    out.flush();
                                    Thread.sleep(100);
                                }
                            } catch (IOException | InterruptedException ignored) {
                                // The check closed the connection, or the test ended
                            }
                        }, "slow-answer-client");
                        answering.setDaemon(true);
                        answering.start();
                    } catch (IOException e) {
                        return;
                    }
                }
            }, "slow-answer");
            sender.setDaemon(true);
            sender.start();
            String url = "http://127.0.0.1:" + slow.getLocalPort() + "/srv.zip";

            long start = System.nanoTime();
            var result = new UrlReachabilityChecker(500, 5, 0).check(url);
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);

            assertEquals(UrlReachabilityChecker.Status.INCONCLUSIVE, result.status(), result.errorMessage());
            assertNotNull(result.errorMessage());
            assertTrue(result.errorMessage().contains("time budget"), result.errorMessage());
            // The budget is three timeouts, 1.5 s, and the check leaves the request at its deadline; the answer would
            // take 20 s. The bound is twice the budget, for slow runners
            assertTrue(elapsedMillis < 3_000, "took " + elapsedMillis + " ms");
        } finally {
            for (Socket client : clients) {
                client.close();
            }
        }
    }

    @Test
    void theReportHasTheFieldsWhichTheWorkflowReads() throws IOException {
        // The workflow decides whether to open an issue from these: a renamed field would be undefined there, and
        // no issue would open
        server.answer("/fixed.zip", TestResponse.ok("ok"));
        writeInstaller("lsp", "fixed", """
                { "id": "fixed", "run": { "download": { "url": "%s/fixed.zip" } } }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);
        JsonObject json = JsonParser.parseString(report.toJson()).getAsJsonObject();

        assertEquals(report.totalChecks(), json.get("totalChecks").getAsInt());
        assertEquals(report.downloadInstallers(), json.get("downloadInstallers").getAsInt());
        assertEquals(report.confirmedFailures(), json.get("confirmedFailures").getAsInt());
        assertEquals(report.outdatedFallbackChecks(), json.get("outdatedFallbackChecks").getAsInt());
        assertTrue(report.totalChecks() > 0);
    }

    @Test
    void outcomeCombinationsPreserveDiagnosticsAndExitCodes() throws IOException {
        server.answer("/repos/acme/pass-dead-fb/releases", TestResponse.ok("""
                [ { "tag_name": "v2.0.0", "prerelease": false, "assets": [
                  { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                ] } ]
                """.formatted(server.url())));
        server.answer("/dl/v2.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/dead-fb.zip", new TestResponse(404, Map.of(), ""));

        server.answer("/repos/acme/both-inconc/releases", new TestResponse(503, Map.of(), "busy"));
        server.answer("/inconc-fb.zip", new TestResponse(503, Map.of(), "busy"));

        writeInstaller("lsp", "pass-dead-fb", """
                {
                  "id": "pass-dead-fb",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "pass-dead-fb", "asset": "srv.zip" },
                      "url": "%s/dead-fb.zip"
                    }
                  }
                }
                """.formatted(server.url()));
        writeInstaller("lsp", "both-inconc", """
                {
                  "id": "both-inconc",
                  "run": {
                    "download": {
                      "github": { "owner": "acme", "repository": "both-inconc", "asset": "srv.zip" },
                      "url": "%s/inconc-fb.zip"
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult passDeadFb = find(report, "pass-dead-fb");
        assertEquals(Outcome.PASS, passDeadFb.outcome());
        assertTrue(passDeadFb.isFallbackFailure());
        assertEquals(FailureKind.FALLBACK_URL_UNREACHABLE, passDeadFb.failureKind());
        assertNotNull(passDeadFb.message());
        assertTrue(passDeadFb.message().contains("404"));

        CheckResult bothInconc = find(report, "both-inconc");
        assertEquals(Outcome.INCONCLUSIVE, bothInconc.outcome());
        assertNotNull(bothInconc.message());
        assertTrue(bothInconc.message().contains("503"));
        assertTrue(bothInconc.message().contains("Fallback URL check inconclusive"));

        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.exitCode(false));
    }

    private @NotNull InstallerDownloadAudit createAudit(@NotNull Map<String, String> env) {
        return new InstallerDownloadAudit(server.url(), server.url(), env::get, 5_000, 0);
    }

    private void writeInstaller(@NotNull String kind, @NotNull String id, @NotNull String json) throws IOException {
        Path dir = tempDir.resolve(kind).resolve(id);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("installer.json"), json, StandardCharsets.UTF_8);
    }

    private static @NotNull Set<String> enumerateBundledIds(@NotNull Path kindDir) throws IOException {
        Set<String> ids = new TreeSet<>();
        try (Stream<Path> dirs = Files.list(kindDir)) {
            for (Path dir : dirs.filter(Files::isDirectory).toList()) {
                if (Files.isRegularFile(dir.resolve("installer.json"))) {
                    ids.add(dir.getFileName().toString());
                }
            }
        }
        return ids;
    }

    private static @NotNull CheckResult find(@NotNull AuditReport report, @NotNull String installerId) {
        return report.results().stream()
                .filter(r -> installerId.equals(r.installerId()))
                .findFirst()
                .orElseThrow();
    }

    /**
     * The {@code maven-metadata.xml} of an artifact whose latest release is the given version, which the download from
     * Maven Central reads (#2795).
     */
    private static @NotNull TestResponse mavenMetadata(@NotNull String release) {
        return TestResponse.ok("""
                <metadata>
                  <versioning>
                    <release>%s</release>
                  </versioning>
                </metadata>
                """.formatted(release));
    }

    private record TestResponse(int code,
                                int headCode,
                                @NotNull Map<String, String> headers,
                                @NotNull String body,
                                boolean rejectHead) {
        TestResponse(int code, @NotNull Map<String, String> headers, @NotNull String body) {
            this(code, code, headers, body, false);
        }

        static @NotNull TestResponse ok(@NotNull String body) {
            return new TestResponse(200, 200, Map.of(), body, false);
        }

        static @NotNull TestResponse headRejectedGetOk(@NotNull String body) {
            return new TestResponse(200, 405, Map.of(), body, true);
        }

        static @NotNull TestResponse headStatusGetStatus(int headCode, int getCode, @NotNull String body) {
            return new TestResponse(getCode, headCode, Map.of(), body, false);
        }
    }

    private static final class TestHttpServer implements AutoCloseable {
        private final HttpServer httpServer;
        private final Map<String, List<TestResponse>> responses = new ConcurrentHashMap<>();
        private final Map<String, Integer> requestCounts = new ConcurrentHashMap<>();

        TestHttpServer() throws IOException {
            this.httpServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            this.httpServer.createContext("/", this::handle);
            this.httpServer.start();
        }

        @NotNull String url() {
            return "http://127.0.0.1:" + httpServer.getAddress().getPort();
        }

        void answer(@NotNull String path, @NotNull TestResponse... resps) {
            responses.put(path, new CopyOnWriteArrayList<>(List.of(resps)));
        }

        int requestCount(@NotNull String path) {
            return requestCounts.getOrDefault(path, 0);
        }

        private void handle(@NotNull HttpExchange exchange) throws IOException {
            try {
                String path = exchange.getRequestURI().getPath();
                requestCounts.merge(path, 1, Integer::sum);
                List<TestResponse> list = responses.getOrDefault(path, List.of(new TestResponse(404, Map.of(), "")));
                TestResponse resp = list.size() > 1 ? list.remove(0) : list.get(0);
                if (resp.rejectHead() && "HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                    return;
                }
                resp.headers().forEach((k, v) -> exchange.getResponseHeaders().add(k, v));
                byte[] bytes = resp.body().getBytes(StandardCharsets.UTF_8);
                if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(resp.headCode(), -1);
                } else {
                    exchange.sendResponseHeaders(resp.code(), bytes.length > 0 ? bytes.length : -1);
                    if (bytes.length > 0) {
                        try (OutputStream out = exchange.getResponseBody()) {
                            out.write(bytes);
                        }
                    }
                }
            } finally {
                exchange.close();
            }
        }

        @Override
        public void close() {
            httpServer.stop(0);
        }
    }
}
