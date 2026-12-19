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

import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.Inventory;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.AuditReport;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.CheckResult;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.FailureKind;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.FreshnessStatus;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDownloadAudit.Outcome;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
    void discoversAllBundledLspAndDapDescriptors() throws IOException {
        Path templatesDir = Path.of("src/main/resources/templates");
        Inventory inventory = InstallerDescriptorInventory.discover(templatesDir);

        assertEquals(49, inventory.totalDescriptors());
        assertEquals(39, inventory.lspDescriptors());
        assertEquals(10, inventory.dapDescriptors());
        assertEquals(28, inventory.downloadSpecs().size());
        assertTrue(inventory.downloadSpecs().stream()
                .anyMatch(s -> "rust-analyzer".equals(s.installerId()) && s.github() != null));
        assertTrue(inventory.downloadSpecs().stream()
                .anyMatch(s -> "camel-lsp-server".equals(s.installerId()) && s.maven() != null));
        assertTrue(inventory.downloadSpecs().stream()
                .anyMatch(s -> "terraform-ls".equals(s.installerId()) && s.github() == null && s.maven() == null));
    }

    @Test
    void resolvesOsArchAliasesAndDefaults() throws IOException {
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

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(0, report.inconclusiveChecks());
        assertTrue(report.results().stream().anyMatch(r -> "unix/riscv64".equals(r.platform()) && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream().anyMatch(r -> "unix/arm32".equals(r.platform()) && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream().anyMatch(r -> "mac/arm64".equals(r.platform()) && r.outcome() == Outcome.PASS));
        assertTrue(report.results().stream().allMatch(r -> r.freshness() == FreshnessStatus.NOT_APPLICABLE));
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

        // Substring match, normal release, outdated fallback by 1 release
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

        // Wildcard match, prerelease, current fallback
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

        CheckResult normal = report.results().stream().filter(r -> "normal-srv".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals("v1.5.0", normal.latestVersionOrTag());
        assertEquals(FreshnessStatus.OUTDATED, normal.freshness());
        assertEquals(1, normal.releasesBehind());

        CheckResult pre = report.results().stream().filter(r -> "pre-srv".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals("snapshot_20261218", pre.latestVersionOrTag());
        assertEquals(FreshnessStatus.CURRENT, pre.freshness());
        assertEquals(0, pre.releasesBehind());

        // Token must never appear in JSON or Markdown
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
        CheckResult missing = report.results().stream().filter(r -> "missing-asset".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(FailureKind.ASSET_NOT_FOUND, missing.failureKind());
        assertTrue(missing.isDynamicLookupFailure());
        assertFalse(missing.isFallbackFailure());
        CheckResult dead = report.results().stream().filter(r -> "dead-asset".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(FailureKind.ASSET_URL_UNREACHABLE, dead.failureKind());
    }

    @Test
    void classifiesRateLimitAuthAndRepoNotFoundDistinctly() throws IOException {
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

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult rate = report.results().stream().filter(r -> "rate-srv".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(Outcome.INCONCLUSIVE, rate.outcome());
        assertEquals(FailureKind.RATE_LIMITED, rate.failureKind());

        CheckResult auth = report.results().stream().filter(r -> "auth-srv".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(Outcome.INCONCLUSIVE, auth.outcome());
        assertEquals(FailureKind.AUTH_ERROR, auth.failureKind());

        CheckResult nf = report.results().stream().filter(r -> "notfound-srv".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(Outcome.CONFIRMED_FAILURE, nf.outcome());
        assertEquals(FailureKind.REPO_NOT_FOUND, nf.failureKind());
    }

    @Test
    void rateLimitOnlyCausesExitCode2InsteadOfGreen() throws IOException {
        server.answer("/repos/acme/ratelimited/releases", new TestResponse(429,
                Map.of("Retry-After", "60"), "{\"message\":\"Too many requests\"}"));
        writeInstaller("lsp", "rate-srv", """
                { "id": "rate-srv", "run": { "download": { "github": { "owner": "acme", "repository": "ratelimited", "asset": "a.zip" } } } }
                """);

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(1, report.inconclusiveChecks());
        assertEquals(2, report.exitCode(false));
    }

    @Test
    void mavenResolutionAndUnreachableArtifact() throws IOException {
        server.answer("/solrsearch/select",
                TestResponse.ok("{\"response\":{\"docs\":[{\"latestVersion\":\"2.0.0\"}]}}"));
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

        CheckResult good = report.results().stream().filter(r -> "good-maven".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(Outcome.PASS, good.outcome());
        assertEquals("2.0.0", good.latestVersionOrTag());
        assertEquals("1.9.0", good.fallbackVersionOrTag());
        assertEquals(FreshnessStatus.OUTDATED, good.freshness());

        CheckResult bad = report.results().stream().filter(r -> "bad-maven".equals(r.installerId())).findFirst().orElseThrow();
        assertEquals(Outcome.CONFIRMED_FAILURE, bad.outcome());
        assertEquals(FailureKind.MAVEN_ARTIFACT_UNREACHABLE, bad.failureKind());
    }

    @Test
    void mavenLookupOlderThanFallbackIsClassifiedAsDiscrepancyNotOutdated() throws IOException {
        server.answer("/solrsearch/select",
                TestResponse.ok("{\"response\":{\"docs\":[{\"latestVersion\":\"1.31.0\"}]}}"));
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
        assertEquals(1, report.fallbackFailureChecks());

        CheckResult degraded = find(report, "degraded-srv");
        assertTrue(degraded.isDynamicLookupFailure());
        assertFalse(degraded.isFallbackFailure());
        assertTrue(degraded.hasReachableFallback());

        CheckResult broken = find(report, "broken-srv");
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
                  {
                    "tag_name": "v2.0.0",
                    "prerelease": false,
                    "assets": []
                  },
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                    ]
                  }
                ]
                """.formatted(server.url())));
        server.answer("/acme/compat/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        server.answer("/repos/acme/compat-behind/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v3.0.0",
                    "prerelease": false,
                    "assets": []
                  },
                  {
                    "tag_name": "v2.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                    ]
                  },
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                    ]
                  }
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
        assertEquals(1, report.latestCompatibleChecks());
        assertEquals(1, report.outdatedFallbackChecks());

        CheckResult compat = find(report, "latest-compat");
        assertEquals(FailureKind.ASSET_NOT_FOUND, compat.failureKind());
        assertEquals(FreshnessStatus.LATEST_COMPATIBLE, compat.freshness());
        assertEquals(0, compat.releasesBehind());

        CheckResult behind = find(report, "newer-compat-exists");
        assertEquals(FailureKind.ASSET_NOT_FOUND, behind.failureKind());
        assertEquals(FreshnessStatus.OUTDATED, behind.freshness());
        assertEquals(1, behind.releasesBehind());

        String md = report.toMarkdown();
        assertTrue(md.contains("Latest compatible asset (v1.0.0)"));
        assertFalse(md.contains("`latest-compat` | acme/compat"));
    }

    @Test
    void fallbackTagAbsentFromReleasesYieldsUnavailableFreshness() throws IOException {
        server.answer("/repos/acme/history/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v2.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v2.0.0/srv.zip" }
                    ]
                  }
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
    }

    @Test
    void mavenVersionComparisonHandlesQualifiersEquivalenceAndIncomparableVersions() throws IOException {
        // 1. 1.0.0.Final fallback vs 2.0.0.Final lookup -> OUTDATED
        // 2. 1.0 fallback vs 1.0.0 lookup -> CURRENT
        // 3. 1.0.0-alpha fallback vs 1.0.0-beta lookup -> UNAVAILABLE (incomparable)
        server.answer("/solrsearch/select",
                TestResponse.ok("{\"response\":{\"docs\":[{\"latestVersion\":\"2.0.0.Final\"}]}}"),
                TestResponse.ok("{\"response\":{\"docs\":[{\"latestVersion\":\"1.0.0\"}]}}"),
                TestResponse.ok("{\"response\":{\"docs\":[{\"latestVersion\":\"1.0.0-beta\"}]}}"));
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
    void refusedTokenFollowedByAnonymous404ReportsAuthErrorRatherThanMissingRepo() throws IOException {
        server.answer("/repos/acme/private-or-bad/releases",
                new TestResponse(401, Map.of(), "{\"message\":\"Bad credentials\"}"),
                new TestResponse(404, Map.of(), "{\"message\":\"Not Found\"}"));

        writeInstaller("lsp", "auth-404", """
                { "id": "auth-404", "run": { "download": { "github": { "owner": "acme", "repository": "private-or-bad", "asset": "a.zip" } } } }
                """);

        AuditReport report = createAudit(Map.of("GITHUB_TOKEN", SECRET_TOKEN)).run(tempDir);

        CheckResult result = find(report, "auth-404");
        assertEquals(Outcome.INCONCLUSIVE, result.outcome());
        assertEquals(FailureKind.AUTH_ERROR, result.failureKind());
        assertFalse(report.toJson().contains(SECRET_TOKEN));
        assertFalse(report.toMarkdown().contains(SECRET_TOKEN));
    }

    @Test
    void refusedTokenRateLimitFollowedByAnonymous404PreservesRateLimited() throws IOException {
        server.answer("/repos/acme/rate-404/releases",
                new TestResponse(403,
                        Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Limit", "5000", "X-RateLimit-Reset", "1795444507"),
                        "{\"message\":\"API rate limit exceeded\"}"),
                new TestResponse(404, Map.of(), "{\"message\":\"Not Found\"}"));

        writeInstaller("lsp", "rate-404", """
                { "id": "rate-404", "run": { "download": { "github": { "owner": "acme", "repository": "rate-404", "asset": "a.zip" } } } }
                """);

        AuditReport report = createAudit(Map.of("GITHUB_TOKEN", SECRET_TOKEN)).run(tempDir);

        CheckResult result = find(report, "rate-404");
        assertEquals(Outcome.INCONCLUSIVE, result.outcome());
        assertEquals(FailureKind.RATE_LIMITED, result.failureKind());
        assertFalse(report.toJson().contains(SECRET_TOKEN));
        assertFalse(report.toMarkdown().contains(SECRET_TOKEN));
    }

    @Test
    void refusedTokenFollowedBySuccessfulAnonymousRetrySucceeds() throws IOException {
        server.answer("/repos/acme/retry-ok/releases",
                new TestResponse(401, Map.of(), "{\"message\":\"Bad credentials\"}"),
                TestResponse.ok("""
                        [
                          {
                            "tag_name": "v1.0.0",
                            "prerelease": false,
                            "assets": [
                              { "name": "a.zip", "browser_download_url": "%s/dl/v1.0.0/a.zip" }
                            ]
                          }
                        ]
                        """.formatted(server.url())));
        server.answer("/dl/v1.0.0/a.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "retry-ok", """
                { "id": "retry-ok", "run": { "download": { "github": { "owner": "acme", "repository": "retry-ok", "asset": "a.zip" } } } }
                """);

        AuditReport report = createAudit(Map.of("GITHUB_TOKEN", SECRET_TOKEN)).run(tempDir);

        CheckResult result = find(report, "retry-ok");
        assertEquals(Outcome.PASS, result.outcome());
        assertEquals(FailureKind.NONE, result.failureKind());
        assertEquals("v1.0.0", result.latestVersionOrTag());
        assertFalse(report.toJson().contains(SECRET_TOKEN));
        assertFalse(report.toMarkdown().contains(SECRET_TOKEN));
    }

    @Test
    void cachesFailedMavenLookupAcrossPlatformsInSameAuditRun() throws IOException {
        server.answer("/solrsearch/select", new TestResponse(503, Map.of(), "Service Unavailable"));
        server.answer("/win.jar", TestResponse.ok("jar"));
        server.answer("/lin.jar", TestResponse.ok("jar"));
        server.answer("/mac.jar", TestResponse.ok("jar"));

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

        assertEquals(9, report.inconclusiveChecks());
        assertTrue(report.results().stream().allMatch(r -> r.failureKind() == FailureKind.HTTP_ERROR));
        assertEquals(1, server.requestCount("/solrsearch/select"));
    }

    @Test
    void fallbackWhoseOwnReleaseLacksMatchingAssetIsNotMarkedLatestCompatible() throws IOException {
        server.answer("/repos/acme/no-compat/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v2.0.0",
                    "prerelease": false,
                    "assets": []
                  },
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": []
                  }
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
        assertEquals(Outcome.CONFIRMED_FAILURE, result.outcome());
        assertEquals(FailureKind.ASSET_NOT_FOUND, result.failureKind());
        assertEquals(FreshnessStatus.UNAVAILABLE, result.freshness());
        assertEquals(0, report.latestCompatibleChecks());
        assertEquals(1, report.unavailableFreshnessChecks());
    }

    @Test
    void sameTagWithAssetNotFoundYieldsUnavailableWhileFoundYieldsCurrent() throws IOException {
        server.answer("/repos/acme/same-tag-miss/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": []
                  }
                ]
                """));
        server.answer("/acme/same-tag-miss/releases/download/v1.0.0/srv.zip", TestResponse.ok("ok"));

        server.answer("/repos/acme/same-tag-hit/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                    ]
                  }
                ]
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
    void malformedGitHubJsonWith200CachesFailureAcrossPlatformsInSameAuditRun() throws IOException {
        server.answer("/repos/acme/bad-json/releases", TestResponse.ok("{not-valid-json"));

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

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(9, report.inconclusiveChecks());
        assertTrue(report.results().stream().allMatch(r -> r.failureKind() == FailureKind.NETWORK_ERROR));
        assertEquals(1, server.requestCount("/repos/acme/bad-json/releases"));
    }

    @Test
    void malformedMavenJsonWith200CachesFailureAcrossPlatformsInSameAuditRun() throws IOException {
        server.answer("/solrsearch/select", TestResponse.ok("{not-valid-json"));
        server.answer("/win.jar", TestResponse.ok("jar"));
        server.answer("/lin.jar", TestResponse.ok("jar"));
        server.answer("/mac.jar", TestResponse.ok("jar"));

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

        assertEquals(9, report.inconclusiveChecks());
        assertTrue(report.results().stream().allMatch(r -> r.failureKind() == FailureKind.NETWORK_ERROR));
        assertEquals(1, server.requestCount("/solrsearch/select"));
    }

    @Test
    void missingAssetPatternWithNoFallbackIsNotApplicableWhileWithFallbackIsUnavailable() throws IOException {
        server.answer("/fallback/ok.zip", TestResponse.ok("ok"));

        writeInstaller("lsp", "missing-pattern-no-url", """
                {
                  "id": "missing-pattern-no-url",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "missing-pattern",
                        "asset": {
                          "windows": "   "
                        }
                      }
                    }
                  }
                }
                """);

        writeInstaller("lsp", "missing-pattern-with-url", """
                {
                  "id": "missing-pattern-with-url",
                  "run": {
                    "download": {
                      "github": {
                        "owner": "acme",
                        "repository": "missing-pattern",
                        "asset": {
                          "windows": "   "
                        }
                      },
                      "url": {
                        "windows": "%s/fallback/ok.zip"
                      }
                    }
                  }
                }
                """.formatted(server.url()));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        CheckResult noUrl = find(report, "missing-pattern-no-url");
        assertEquals(FailureKind.MISSING_ASSET_PATTERN, noUrl.failureKind());
        assertEquals(FreshnessStatus.NOT_APPLICABLE, noUrl.freshness());

        CheckResult withUrl = find(report, "missing-pattern-with-url");
        assertEquals(FailureKind.MISSING_ASSET_PATTERN, withUrl.failureKind());
        assertEquals(FreshnessStatus.UNAVAILABLE, withUrl.freshness());
        assertEquals(3, report.unavailableFreshnessChecks());
        assertEquals(1, report.unavailableFreshnessInstallers());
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
    void cachesFailedGitHubLookupAcrossPlatformsInSameAuditRun() throws IOException {
        server.answer("/repos/acme/cached-fail/releases", new TestResponse(403,
                Map.of("X-RateLimit-Remaining", "0", "X-RateLimit-Limit", "60", "X-RateLimit-Reset", "1795444507"),
                "{\"message\":\"API rate limit exceeded\"}"));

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

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(9, report.inconclusiveChecks());
        assertEquals(1, server.requestCount("/repos/acme/cached-fail/releases"));
    }

    @Test
    void handlesBlankFixedUrlBlankGitHubAssetAndBlankFallbacksWithoutThrowing() throws IOException {
        server.answer("/repos/acme/blank-test/releases", TestResponse.ok("""
                [
                  {
                    "tag_name": "v1.0.0",
                    "prerelease": false,
                    "assets": [
                      { "name": "srv.zip", "browser_download_url": "%s/dl/v1.0.0/srv.zip" }
                    ]
                  }
                ]
                """.formatted(server.url())));
        server.answer("/dl/v1.0.0/srv.zip", TestResponse.ok("ok"));
        server.answer("/fallback/ok.zip", TestResponse.ok("ok"));

        server.answer("/solrsearch/select",
                TestResponse.ok("{\"response\":{\"docs\":[{\"latestVersion\":\"1.0.0\"}]}}"));
        server.answer("/com/example/maven-blank/1.0.0/maven-blank-1.0.0.jar", TestResponse.ok("jar"));

        // 1. Blank fixed URL
        writeInstaller("lsp", "blank-fixed-url", """
                { "id": "blank-fixed-url", "run": { "download": { "url": "   " } } }
                """);

        // 2. Blank GitHub asset pattern with reachable fallback (must not match every asset)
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

        // 3. Valid GitHub asset with blank fallback URL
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

        // 4. Valid Maven lookup with blank fallback URL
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

        CheckResult blankAsset = find(report, "blank-gh-asset");
        assertEquals(Outcome.CONFIRMED_FAILURE, blankAsset.outcome());
        assertEquals(FailureKind.MISSING_ASSET_PATTERN, blankAsset.failureKind());
        assertTrue(blankAsset.isDynamicLookupFailure());
        assertFalse(blankAsset.isFallbackFailure());
        assertTrue(blankAsset.hasReachableFallback());

        CheckResult blankGhFallback = find(report, "blank-gh-fallback");
        assertEquals(Outcome.CONFIRMED_FAILURE, blankGhFallback.outcome());
        assertEquals(FailureKind.MISSING_FALLBACK_URL, blankGhFallback.failureKind());
        assertFalse(blankGhFallback.isDynamicLookupFailure());
        assertTrue(blankGhFallback.isFallbackFailure());

        CheckResult blankMavenFallback = find(report, "blank-maven-fallback");
        assertEquals(Outcome.CONFIRMED_FAILURE, blankMavenFallback.outcome());
        assertEquals(FailureKind.MISSING_FALLBACK_URL, blankMavenFallback.failureKind());
        assertFalse(blankMavenFallback.isDynamicLookupFailure());
        assertTrue(blankMavenFallback.isFallbackFailure());
        assertEquals("1.0.0", blankMavenFallback.latestVersionOrTag());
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
                .anyMatch(r -> r.platform().startsWith("mac/") && r.failureKind() == FailureKind.MISSING_FALLBACK_URL));
        assertTrue(report.results().stream()
                .anyMatch(r -> r.platform().startsWith("windows/") && r.outcome() == Outcome.PASS));

        // Verify JSON report parses cleanly
        var jsonObj = JsonParser.parseString(report.toJson()).getAsJsonObject();
        assertNotNull(jsonObj.get("results"));
        assertNull(find(report, "partial-fallback").resolvedAssetUrl() == null ? "" : null);
    }

    @Test
    void handlesTimeoutAndNetworkFailureAsInconclusive() throws IOException {
        int unusedPort;
        try (var sock = new java.net.ServerSocket(0)) {
            unusedPort = sock.getLocalPort();
        }
        writeInstaller("lsp", "unreachable-port", """
                { "id": "unreachable-port", "run": { "download": { "url": "http://127.0.0.1:%d/file.zip" } } }
                """.formatted(unusedPort));

        AuditReport report = createAudit(Map.of()).run(tempDir);

        assertEquals(0, report.confirmedFailures());
        assertEquals(1, report.inconclusiveChecks());
        assertEquals(2, report.exitCode(false));
        assertEquals(FailureKind.URL_CHECK_INCONCLUSIVE, find(report, "unreachable-port").failureKind());
    }

    private @NotNull InstallerDownloadAudit createAudit(@NotNull Map<String, String> env) {
        return new InstallerDownloadAudit(server.url(), server.url(), server.url(), env::get, 5_000);
    }

    private void writeInstaller(@NotNull String kind, @NotNull String id, @NotNull String json) throws IOException {
        Path dir = tempDir.resolve(kind).resolve(id);
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("installer.json"), json, StandardCharsets.UTF_8);
    }

    private static @NotNull CheckResult find(@NotNull AuditReport report, @NotNull String installerId) {
        return report.results().stream()
                .filter(r -> installerId.equals(r.installerId()))
                .findFirst()
                .orElseThrow();
    }

    private record TestResponse(int code,
                                @NotNull Map<String, String> headers,
                                @NotNull String body,
                                boolean rejectHead) {
        TestResponse(int code, @NotNull Map<String, String> headers, @NotNull String body) {
            this(code, headers, body, false);
        }

        static @NotNull TestResponse ok(@NotNull String body) {
            return new TestResponse(200, Map.of(), body, false);
        }

        static @NotNull TestResponse headRejectedGetOk(@NotNull String body) {
            return new TestResponse(200, Map.of(), body, true);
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
                int status = resp.code();
                if ("HEAD".equalsIgnoreCase(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(status, -1);
                } else {
                    exchange.sendResponseHeaders(status, bytes.length > 0 ? bytes.length : -1);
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
