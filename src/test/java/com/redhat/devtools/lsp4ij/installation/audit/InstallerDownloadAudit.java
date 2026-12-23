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

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.DownloadSpec;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.GitHubConfig;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.Inventory;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.MavenConfig;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.PlatformTarget;
import com.redhat.devtools.lsp4ij.installation.audit.InstallerDescriptorInventory.ServerKind;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskFactoryBase;
import com.redhat.devtools.lsp4ij.installation.definition.SecretRedactor;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter.GitHubMatch;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter.GitHubReleases;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter.GitHubStatus;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter.MavenMatch;
import com.redhat.devtools.lsp4ij.installation.download.AuditFetcherAdapter.MavenStatus;
import com.redhat.devtools.lsp4ij.installation.download.Reporter;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Audits all bundled LSP and DAP installer download configurations without installing or executing any server.
 */
public class InstallerDownloadAudit {

    private static final int DEFAULT_TIMEOUT_MILLIS = 10_000;
    private static final int DEFAULT_MAX_RETRIES = 1;
    private static final long DEFAULT_MAX_RUN_MILLIS = 15 * 60_000L;
    private static final String DEFAULT_GITHUB_API_URL = "https://api.github.com";
    private static final String DEFAULT_MAVEN_REPO_URL = "https://repo1.maven.org/maven2";
    private static final Pattern GITHUB_RELEASE_TAG_PATTERN = Pattern.compile("/releases/download/([^/]+)/");
    private static final Pattern VERSION_WITH_SUFFIX = Pattern.compile("^(\\d+(?:\\.\\d+)*)([.-][A-Za-z0-9._-]+)?$");

    public enum Outcome {
        PASS,
        DEGRADED,
        CONFIRMED_FAILURE,
        INCONCLUSIVE
    }

    public enum FailureKind {
        NONE,
        INVALID_DESCRIPTOR,
        ASSET_NOT_FOUND,
        NO_MATCHING_RELEASE,
        REPO_NOT_FOUND,
        ASSET_URL_UNREACHABLE,
        MAVEN_NOT_FOUND,
        MAVEN_ARTIFACT_UNREACHABLE,
        FALLBACK_URL_UNREACHABLE,
        MISSING_FALLBACK_URL,
        MISSING_ASSET_PATTERN,
        RATE_LIMITED,
        AUTH_ERROR,
        PARSE_ERROR,
        NETWORK_ERROR,
        HTTP_ERROR,
        PERMANENT_ERROR,
        URL_CHECK_INCONCLUSIVE,
        BUDGET_EXCEEDED,
        UNEXPECTED_ERROR
    }

    public enum FreshnessStatus {
        CURRENT,
        LATEST_COMPATIBLE,
        OUTDATED,
        DISCREPANCY,
        UNAVAILABLE,
        NOT_APPLICABLE
    }

    public record CheckResult(@NotNull String installerId,
                              @NotNull String installerName,
                              @NotNull ServerKind kind,
                              @NotNull String platform,
                              @NotNull String sourceType,
                              @Nullable String coordinate,
                              boolean prerelease,
                              @Nullable String expectedAssetPattern,
                              @Nullable String latestVersionOrTag,
                              @Nullable String publishedAt,
                              @Nullable String resolvedAssetName,
                              @Nullable String resolvedAssetUrl,
                              @Nullable String assetUrlStatus,
                              @Nullable String fallbackUrl,
                              @Nullable String fallbackUrlStatus,
                              @Nullable String fallbackVersionOrTag,
                              @NotNull FreshnessStatus freshness,
                              @Nullable Integer releasesBehind,
                              @NotNull Outcome outcome,
                              @NotNull FailureKind failureKind,
                              boolean fallbackFailed,
                              @Nullable String message) {

        public boolean isDynamicLookupFailure() {
            return switch (failureKind) {
                case ASSET_NOT_FOUND, NO_MATCHING_RELEASE, REPO_NOT_FOUND, ASSET_URL_UNREACHABLE,
                        MAVEN_NOT_FOUND, MAVEN_ARTIFACT_UNREACHABLE, MISSING_ASSET_PATTERN,
                        PARSE_ERROR, PERMANENT_ERROR -> true;
                default -> false;
            };
        }

        public boolean isFallbackFailure() {
            return fallbackFailed
                    || failureKind == FailureKind.FALLBACK_URL_UNREACHABLE
                    || failureKind == FailureKind.MISSING_FALLBACK_URL;
        }

        public boolean hasReachableFallback() {
            return fallbackUrlStatus != null && fallbackUrlStatus.startsWith("OK (");
        }
    }

    public record AuditReport(@NotNull String generatedAt,
                              int totalDescriptors,
                              int lspDescriptors,
                              int dapDescriptors,
                              int downloadInstallers,
                              int uniqueFallbackUrls,
                              int totalChecks,
                              int passedChecks,
                              int degradedChecks,
                              int degradedInstallers,
                              int confirmedFailures,
                              int dynamicLookupFailureChecks,
                              int dynamicLookupFailureInstallers,
                              int fallbackFailureChecks,
                              int fallbackFailureInstallers,
                              int inconclusiveChecks,
                              int inconclusiveInstallers,
                              int outdatedFallbackChecks,
                              int outdatedFallbackInstallers,
                              int outdatedUniqueFallbackUrls,
                              int latestCompatibleChecks,
                              int latestCompatibleInstallers,
                              int unavailableFreshnessChecks,
                              int unavailableFreshnessInstallers,
                              int discrepancyChecks,
                              int discrepancyInstallers,
                              @NotNull List<CheckResult> results) {

        public int exitCode(boolean failOnOutdated) {
            if (totalChecks <= 0 || downloadInstallers <= 0) {
                return 1;
            }
            if (confirmedFailures > 0) {
                return 1;
            }
            if (failOnOutdated && outdatedFallbackChecks > 0) {
                return 1;
            }
            return 0;
        }

        public @NotNull String toJson() {
            Gson gson = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
            return gson.toJson(this);
        }

        public @NotNull String toMarkdown() {
            StringBuilder md = new StringBuilder();
            md.append("## Installer Download Audit\n\n");
            md.append("- **Generated at:** ").append(generatedAt).append('\n');
            md.append("- **Bundled descriptors:** ").append(totalDescriptors)
                    .append(" (").append(lspDescriptors).append(" LSP, ")
                    .append(dapDescriptors).append(" DAP)\n");
            md.append("- **Download-backed installers:** ").append(downloadInstallers)
                    .append(" (").append(uniqueFallbackUrls).append(" unique fallback URLs)\n");
            md.append("- **Platform checks:** ").append(totalChecks)
                    .append(" (").append(passedChecks).append(" passed, ")
                    .append(degradedChecks).append(" degraded, ")
                    .append(confirmedFailures).append(" confirmed broken, ")
                    .append(inconclusiveChecks).append(" inconclusive)\n");
            md.append("- **Category breakdown:** ")
                    .append(dynamicLookupFailureInstallers).append(" installer(s) / ")
                    .append(dynamicLookupFailureChecks).append(" check(s) with dynamic lookup failures; ")
                    .append(fallbackFailureInstallers).append(" installer(s) / ")
                    .append(fallbackFailureChecks).append(" check(s) with fallback URL failures; ")
                    .append(outdatedFallbackInstallers).append(" installer(s) / ")
                    .append(outdatedUniqueFallbackUrls).append(" unique URL(s) / ")
                    .append(outdatedFallbackChecks).append(" check(s) with outdated fallbacks; ")
                    .append(latestCompatibleInstallers).append(" installer(s) / ")
                    .append(latestCompatibleChecks).append(" check(s) using latest compatible asset; ")
                    .append(unavailableFreshnessInstallers).append(" installer(s) / ")
                    .append(unavailableFreshnessChecks).append(" check(s) with unknown freshness; ")
                    .append(discrepancyInstallers).append(" installer(s) / ")
                    .append(discrepancyChecks).append(" check(s) with lookup/fallback version disagreements; ")
                    .append(inconclusiveInstallers).append(" installer(s) / ")
                    .append(inconclusiveChecks).append(" check(s) inconclusive\n\n");

            List<CheckResult> broken = results.stream()
                    .filter(r -> r.outcome() == Outcome.CONFIRMED_FAILURE)
                    .toList();
            if (!broken.isEmpty()) {
                md.append("### Confirmed Broken Platforms\n\n");
                md.append("| Kind | Installer | Platform | Coordinate | Classification | Fallback Status | Details |\n");
                md.append("|---|---|---|---|---|---|---|\n");
                for (CheckResult r : broken) {
                    md.append("| ").append(r.kind().getFolder())
                            .append(" | `").append(r.installerId()).append('`')
                            .append(" | `").append(r.platform()).append('`')
                            .append(" | ").append(nullToDash(r.coordinate()))
                            .append(" | `").append(r.failureKind()).append('`')
                            .append(" | ").append(nullToDash(r.fallbackUrlStatus()))
                            .append(" | ").append(sanitizeMarkdownCell(r.message()))
                            .append(" |\n");
                }
                md.append('\n');
            }

            List<CheckResult> dynamicFailures = results.stream()
                    .filter(CheckResult::isDynamicLookupFailure)
                    .toList();
            if (!dynamicFailures.isEmpty()) {
                md.append("### Dynamic Lookup Failures\n\n");
                md.append("| Kind | Installer | Platform | Coordinate | Expected Asset | Classification | Fallback Status | Fallback Freshness | Impact | Details |\n");
                md.append("|---|---|---|---|---|---|---|---|---|---|\n");
                for (CheckResult r : dynamicFailures) {
                    // From the outcome: a real install doesn't use a fallback once the lookup gave a URL
                    String impact = switch (r.outcome()) {
                        case CONFIRMED_FAILURE -> r.hasReachableFallback()
                                ? "Broken (the found URL fails; installs don't use the fallback)"
                                : "Broken (no working fallback)";
                        case DEGRADED -> "Degraded (fallback reachable)";
                        case INCONCLUSIVE -> "Inconclusive";
                        case PASS -> "None";
                    };
                    String freshnessLabel = switch (r.freshness()) {
                        case LATEST_COMPATIBLE -> "Latest compatible asset (" + nullToDash(r.fallbackVersionOrTag()) + ")";
                        case OUTDATED -> "Outdated (" + nullToDash(r.fallbackVersionOrTag()) + ", "
                                + (r.releasesBehind() != null ? r.releasesBehind() + " compatible release(s) behind" : "behind") + ")";
                        case CURRENT -> "Current";
                        case DISCREPANCY -> "Version disagreement";
                        case UNAVAILABLE -> "Unknown";
                        case NOT_APPLICABLE -> "N/A";
                    };
                    md.append("| ").append(r.kind().getFolder())
                            .append(" | `").append(r.installerId()).append('`')
                            .append(" | `").append(r.platform()).append('`')
                            .append(" | ").append(nullToDash(r.coordinate()))
                            .append(" | ").append(r.expectedAssetPattern() != null ? "`" + r.expectedAssetPattern() + "`" : "-")
                            .append(" | `").append(r.failureKind()).append('`')
                            .append(" | ").append(nullToDash(r.fallbackUrlStatus()))
                            .append(" | ").append(freshnessLabel)
                            .append(" | ").append(impact)
                            .append(" | ").append(sanitizeMarkdownCell(r.message()))
                            .append(" |\n");
                }
                md.append('\n');
            }

            List<CheckResult> fallbackFailures = results.stream()
                    .filter(CheckResult::isFallbackFailure)
                    .toList();
            if (!fallbackFailures.isEmpty()) {
                md.append("### Fallback URL Failures\n\n");
                md.append("| Kind | Installer | Platform | Fallback URL | Fallback Status | Outcome | Details |\n");
                md.append("|---|---|---|---|---|---|---|\n");
                for (CheckResult r : fallbackFailures) {
                    md.append("| ").append(r.kind().getFolder())
                            .append(" | `").append(r.installerId()).append('`')
                            .append(" | `").append(r.platform()).append('`')
                            .append(" | ").append(nullToDash(r.fallbackUrl()))
                            .append(" | ").append(nullToDash(r.fallbackUrlStatus()))
                            .append(" | `").append(r.outcome()).append('`')
                            .append(" | ").append(sanitizeMarkdownCell(r.message()))
                            .append(" |\n");
                }
                md.append('\n');
            }

            List<CheckResult> inconclusive = results.stream()
                    .filter(r -> r.outcome() == Outcome.INCONCLUSIVE)
                    .toList();
            if (!inconclusive.isEmpty()) {
                md.append("### Inconclusive Network / API Failures\n\n");
                md.append("| Kind | Installer | Platform | Coordinate | Classification | Fallback Status | Details |\n");
                md.append("|---|---|---|---|---|---|---|\n");
                for (CheckResult r : inconclusive) {
                    md.append("| ").append(r.kind().getFolder())
                            .append(" | `").append(r.installerId()).append('`')
                            .append(" | `").append(r.platform()).append('`')
                            .append(" | ").append(nullToDash(r.coordinate()))
                            .append(" | `").append(r.failureKind()).append('`')
                            .append(" | ").append(nullToDash(r.fallbackUrlStatus()))
                            .append(" | ").append(sanitizeMarkdownCell(r.message()))
                            .append(" |\n");
                }
                md.append('\n');
            }

            List<CheckResult> outdated = results.stream()
                    .filter(r -> r.freshness() == FreshnessStatus.OUTDATED)
                    .toList();
            if (!outdated.isEmpty()) {
                md.append("### Outdated Fallback Versions\n\n");
                appendGroupedFreshnessTable(md, outdated, true);
            }

            List<CheckResult> discrepancies = results.stream()
                    .filter(r -> r.freshness() == FreshnessStatus.DISCREPANCY)
                    .toList();
            if (!discrepancies.isEmpty()) {
                md.append("### Lookup / Fallback Version Disagreements\n\n");
                md.append("The upstream lookup returned an older version than the configured fallback URL, so freshness cannot be reliably determined from the lookup result alone.\n\n");
                appendGroupedFreshnessTable(md, discrepancies, false);
            }

            List<CheckResult> unavailable = results.stream()
                    .filter(r -> r.freshness() == FreshnessStatus.UNAVAILABLE)
                    .toList();
            if (!unavailable.isEmpty()) {
                md.append("### Unknown Fallback Freshness\n\n");
                md.append("Freshness could not be reliably determined for the following fallback URLs from the available lookup metadata.\n\n");
                appendGroupedFreshnessTable(md, unavailable, false);
            }

            if (degradedChecks == 0 && broken.isEmpty() && dynamicFailures.isEmpty() && fallbackFailures.isEmpty()
                    && inconclusive.isEmpty() && outdated.isEmpty() && discrepancies.isEmpty()
                    && unavailable.isEmpty()) {
                md.append("All installer download checks passed and all tracked fallbacks are current.\n");
            }
            return md.toString();
        }

        private static void appendGroupedFreshnessTable(@NotNull StringBuilder md,
                                                        @NotNull List<CheckResult> items,
                                                        boolean includeBehind) {
            record GroupKey(@NotNull ServerKind kind,
                            @NotNull String installerId,
                            @Nullable String coordinate,
                            @Nullable String latest,
                            @Nullable String fallback,
                            @Nullable Integer behind) {
            }
            Map<GroupKey, List<String>> grouped = new LinkedHashMap<>();
            for (CheckResult r : items) {
                GroupKey key = new GroupKey(r.kind(), r.installerId(), r.coordinate(),
                        r.latestVersionOrTag(), r.fallbackVersionOrTag(), r.releasesBehind());
                grouped.computeIfAbsent(key, k -> new ArrayList<>()).add(r.platform());
            }

            if (includeBehind) {
                md.append("| Kind | Installer | Coordinate | Latest | Fallback | Behind | Affected Platforms |\n");
                md.append("|---|---|---|---|---|---|---|\n");
            } else {
                md.append("| Kind | Installer | Coordinate | Lookup Version | Fallback Version | Affected Platforms |\n");
                md.append("|---|---|---|---|---|---|\n");
            }
            for (Map.Entry<GroupKey, List<String>> entry : grouped.entrySet()) {
                GroupKey k = entry.getKey();
                List<String> platforms = entry.getValue();
                String platformSummary = platforms.size() == 1
                        ? "`" + platforms.get(0) + "`"
                        : platforms.size() + " platforms (`" + String.join("`, `", platforms) + "`)";
                md.append("| ").append(k.kind().getFolder())
                        .append(" | `").append(k.installerId()).append('`')
                        .append(" | ").append(nullToDash(k.coordinate()))
                        .append(" | ").append(nullToDash(k.latest()))
                        .append(" | ").append(nullToDash(k.fallback()));
                if (includeBehind) {
                    md.append(" | ").append(k.behind() != null ? k.behind() + " release(s)" : "unknown");
                }
                md.append(" | ").append(platformSummary).append(" |\n");
            }
            md.append('\n');
        }

        private static @NotNull String nullToDash(@Nullable String value) {
            return value != null && !value.isBlank() ? value : "-";
        }

        private static @NotNull String sanitizeMarkdownCell(@Nullable String value) {
            if (value == null || value.isBlank()) {
                return "-";
            }
            return value.replace("|", "\\|").replace("\r", " ").replace("\n", " ");
        }
    }

    private static final Reporter NO_OP_REPORTER = new Reporter() {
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

    private static final class RunContext {
        private final Map<String, GitHubReleases> githubCache = new HashMap<>();
        private final Map<String, MavenMatch> mavenCache = new HashMap<>();
        private final Map<String, UrlReachabilityChecker.Result> urlCache = new HashMap<>();
    }

    private final @NotNull String githubApiUrl;
    private final @NotNull String mavenRepoUrl;
    private final @NotNull Function<String, String> environment;
    private final int timeoutMillis;
    private final int maxRetries;
    private final long maxRunDurationMillis;
    private final @NotNull UrlReachabilityChecker urlChecker;

    public InstallerDownloadAudit() {
        this(DEFAULT_GITHUB_API_URL, DEFAULT_MAVEN_REPO_URL,
                System::getenv, DEFAULT_TIMEOUT_MILLIS, DEFAULT_MAX_RETRIES, DEFAULT_MAX_RUN_MILLIS);
    }

    public InstallerDownloadAudit(@NotNull String githubApiUrl,
                                  @NotNull String mavenRepoUrl,
                                  @NotNull Function<String, String> environment,
                                  int timeoutMillis) {
        this(githubApiUrl, mavenRepoUrl, environment, timeoutMillis, DEFAULT_MAX_RETRIES, DEFAULT_MAX_RUN_MILLIS);
    }

    public InstallerDownloadAudit(@NotNull String githubApiUrl,
                                  @NotNull String mavenRepoUrl,
                                  @NotNull Function<String, String> environment,
                                  int timeoutMillis,
                                  int maxRetries) {
        this(githubApiUrl, mavenRepoUrl, environment, timeoutMillis, maxRetries, DEFAULT_MAX_RUN_MILLIS);
    }

    public InstallerDownloadAudit(@NotNull String githubApiUrl,
                                  @NotNull String mavenRepoUrl,
                                  @NotNull Function<String, String> environment,
                                  int timeoutMillis,
                                  int maxRetries,
                                  long maxRunDurationMillis) {
        this.githubApiUrl = trimTrailingSlash(githubApiUrl);
        this.mavenRepoUrl = trimTrailingSlash(mavenRepoUrl);
        this.environment = environment;
        this.timeoutMillis = timeoutMillis;
        this.maxRetries = Math.max(0, maxRetries);
        this.maxRunDurationMillis = maxRunDurationMillis;
        this.urlChecker = new UrlReachabilityChecker(timeoutMillis, 10, this.maxRetries);
    }

    public @NotNull AuditReport run(@NotNull Path templatesRoot) throws IOException {
        Inventory inventory = InstallerDescriptorInventory.discover(templatesRoot);
        RunContext context = new RunContext();
        long deadlineNanos = maxRunDurationMillis >= 0
                ? System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(maxRunDurationMillis)
                : Long.MAX_VALUE;
        List<CheckResult> results = new ArrayList<>();
        for (DownloadSpec spec : inventory.downloadSpecs()) {
            for (PlatformTarget target : spec.targets()) {
                if (System.nanoTime() >= deadlineNanos) {
                    results.add(budgetExceededResult(spec, target));
                } else {
                    results.add(auditTargetSafely(spec, target, context));
                }
            }
        }

        Set<String> uniqueFallbacks = new LinkedHashSet<>();
        Set<String> degradedInstallers = new LinkedHashSet<>();
        Set<String> dynamicFailureInstallers = new LinkedHashSet<>();
        Set<String> fallbackFailureInstallers = new LinkedHashSet<>();
        Set<String> inconclusiveInstallers = new LinkedHashSet<>();
        Set<String> outdatedInstallers = new LinkedHashSet<>();
        Set<String> outdatedUrls = new LinkedHashSet<>();
        Set<String> latestCompatibleInstallers = new LinkedHashSet<>();
        Set<String> unavailableFreshnessInstallers = new LinkedHashSet<>();
        Set<String> discrepancyInstallers = new LinkedHashSet<>();

        int passed = 0;
        int degradedChecks = 0;
        int confirmedFailures = 0;
        int dynamicFailureChecks = 0;
        int fallbackFailureChecks = 0;
        int inconclusiveChecks = 0;
        int outdatedChecks = 0;
        int latestCompatibleChecks = 0;
        int unavailableFreshnessChecks = 0;
        int discrepancyChecks = 0;

        for (CheckResult r : results) {
            if (r.fallbackUrl() != null) {
                uniqueFallbacks.add(r.fallbackUrl());
            }
            String installerKey = r.kind().getFolder() + "/" + r.installerId();
            switch (r.outcome()) {
                case PASS -> passed++;
                case DEGRADED -> {
                    degradedChecks++;
                    degradedInstallers.add(installerKey);
                }
                case CONFIRMED_FAILURE -> confirmedFailures++;
                case INCONCLUSIVE -> {
                    inconclusiveChecks++;
                    inconclusiveInstallers.add(installerKey);
                }
            }
            if (r.isDynamicLookupFailure()) {
                dynamicFailureChecks++;
                dynamicFailureInstallers.add(installerKey);
            }
            if (r.isFallbackFailure()) {
                fallbackFailureChecks++;
                fallbackFailureInstallers.add(installerKey);
            }
            switch (r.freshness()) {
                case OUTDATED -> {
                    outdatedChecks++;
                    outdatedInstallers.add(installerKey);
                    if (r.fallbackUrl() != null) {
                        outdatedUrls.add(r.fallbackUrl());
                    }
                }
                case LATEST_COMPATIBLE -> {
                    latestCompatibleChecks++;
                    latestCompatibleInstallers.add(installerKey);
                }
                case UNAVAILABLE -> {
                    unavailableFreshnessChecks++;
                    unavailableFreshnessInstallers.add(installerKey);
                }
                case DISCREPANCY -> {
                    discrepancyChecks++;
                    discrepancyInstallers.add(installerKey);
                }
                default -> {
                }
            }
        }

        return new AuditReport(
                Instant.now().toString(),
                inventory.totalDescriptors(),
                inventory.lspDescriptors(),
                inventory.dapDescriptors(),
                inventory.downloadSpecs().size(),
                uniqueFallbacks.size(),
                results.size(),
                passed,
                degradedChecks,
                degradedInstallers.size(),
                confirmedFailures,
                dynamicFailureChecks,
                dynamicFailureInstallers.size(),
                fallbackFailureChecks,
                fallbackFailureInstallers.size(),
                inconclusiveChecks,
                inconclusiveInstallers.size(),
                outdatedChecks,
                outdatedInstallers.size(),
                outdatedUrls.size(),
                latestCompatibleChecks,
                latestCompatibleInstallers.size(),
                unavailableFreshnessChecks,
                unavailableFreshnessInstallers.size(),
                discrepancyChecks,
                discrepancyInstallers.size(),
                List.copyOf(results)
        );
    }

    private @NotNull CheckResult auditTargetSafely(@NotNull DownloadSpec spec,
                                                   @NotNull PlatformTarget target,
                                                   @NotNull RunContext context) {
        try {
            return auditTarget(spec, target, context);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            return new CheckResult(
                    spec.installerId(),
                    spec.installerName(),
                    spec.kind(),
                    target.id(),
                    spec.github() != null ? "github" : (spec.maven() != null ? "maven" : "url"),
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    FreshnessStatus.NOT_APPLICABLE,
                    null,
                    Outcome.CONFIRMED_FAILURE,
                    FailureKind.UNEXPECTED_ERROR,
                    false,
                    redact(e.getClass().getSimpleName() + ": " + e.getMessage())
            );
        }
    }

    private @NotNull CheckResult auditTarget(@NotNull DownloadSpec spec,
                                             @NotNull PlatformTarget target,
                                             @NotNull RunContext context) {
        String rawFallbackUrl = InstallerTaskFactoryBase.getStringFromOs(
                spec.downloadJson(), "url", target.os(), target.cpuArch(), target.osArch());
        String fallbackUrl = (rawFallbackUrl != null && !rawFallbackUrl.isBlank()) ? rawFallbackUrl : null;

        if (spec.descriptorError() != null) {
            UrlReachabilityChecker.Result fallbackReachability = checkUrlCached(fallbackUrl, context);
            boolean fallbackFailed = (spec.hasFallbackUrl() && fallbackUrl == null)
                    || (fallbackReachability != null && fallbackReachability.status() == UrlReachabilityChecker.Status.HTTP_ERROR);
            String message = spec.descriptorError();
            if (fallbackReachability != null && fallbackReachability.status() != UrlReachabilityChecker.Status.REACHABLE) {
                message += "; fallback: " + fallbackReachability.errorMessage();
            }
            return new CheckResult(
                    spec.installerId(),
                    spec.installerName(),
                    spec.kind(),
                    target.id(),
                    spec.downloadJson().has("github") ? "github" : "maven",
                    null,
                    false,
                    null,
                    null,
                    null,
                    null,
                    null,
                    null,
                    redact(fallbackUrl),
                    urlStatusLabel(fallbackReachability),
                    null,
                    FreshnessStatus.NOT_APPLICABLE,
                    null,
                    Outcome.CONFIRMED_FAILURE,
                    FailureKind.INVALID_DESCRIPTOR,
                    fallbackFailed,
                    redact(message)
            );
        }

        if (spec.github() != null) {
            return auditGitHubTarget(spec, spec.github(), target, fallbackUrl, context);
        }
        if (spec.maven() != null) {
            return auditMavenTarget(spec, spec.maven(), target, fallbackUrl, context);
        }
        return auditFixedUrlTarget(spec, target, fallbackUrl, context);
    }

    private @NotNull CheckResult auditGitHubTarget(@NotNull DownloadSpec spec,
                                                   @NotNull GitHubConfig github,
                                                   @NotNull PlatformTarget target,
                                                   @Nullable String fallbackUrl,
                                                   @NotNull RunContext context) {
        String coordinate = github.owner() + "/" + github.repository();
        String rawAssetPattern = github.githubJson() != null
                ? InstallerTaskFactoryBase.getStringFromOs(
                github.githubJson(), "asset", target.os(), target.cpuArch(), target.osArch())
                : null;
        String assetPattern = (rawAssetPattern != null && !rawAssetPattern.isBlank()) ? rawAssetPattern : null;

        // If no GitHub asset pattern applies to this platform but a fixed fallback URL is configured,
        // DownloadTaskFactory falls back to the fixed URL; audit it as a fixed URL.
        if (assetPattern == null && fallbackUrl != null) {
            return auditFixedUrlTarget(spec, target, fallbackUrl, context);
        }

        UrlReachabilityChecker.Result fallbackReachability = checkUrlCached(fallbackUrl, context);

        if (assetPattern == null) {
            boolean fallbackMissing = spec.hasFallbackUrl();
            return new CheckResult(spec.installerId(), spec.installerName(), spec.kind(), target.id(),
                    "github", coordinate, github.prerelease(), null, null, null,
                    null, null, null,
                    null, null, null,
                    FreshnessStatus.NOT_APPLICABLE, null,
                    Outcome.CONFIRMED_FAILURE, FailureKind.MISSING_ASSET_PATTERN, fallbackMissing,
                    "Missing github.asset pattern and fallback URL for " + target.id());
        }

        GitHubReleases releases = fetchGitHubReleasesCached(github, context);
        GitHubMatch match = releases.releases() != null
                ? AuditFetcherAdapter.matchGitHubAsset(releases.releases(), github.prerelease(), assetPattern)
                : new GitHubMatch(
                        releases.errorStatus() != null ? releases.errorStatus() : GitHubStatus.NETWORK_ERROR,
                        null, null, null, null, releases.errorMessage());

        String latestTag = match.releaseTag();
        String fallbackTag = extractGitHubTagForRepo(fallbackUrl, github.owner(), github.repository());
        FreshnessStatus freshness = FreshnessStatus.NOT_APPLICABLE;
        Integer releasesBehind = null;
        if (fallbackUrl != null) {
            if (latestTag != null && fallbackTag != null) {
                if (fallbackTag.equals(latestTag)) {
                    if (match.status() == GitHubStatus.FOUND) {
                        freshness = FreshnessStatus.CURRENT;
                        releasesBehind = 0;
                    } else {
                        freshness = FreshnessStatus.UNAVAILABLE;
                    }
                } else {
                    releasesBehind = AuditFetcherAdapter.countGitHubReleasesBehind(
                            releases.releases(), github.prerelease(), assetPattern, fallbackTag);
                    if (releasesBehind != null) {
                        freshness = releasesBehind == 0
                                ? FreshnessStatus.LATEST_COMPATIBLE
                                : FreshnessStatus.OUTDATED;
                    } else {
                        Integer cmp = compareVersions(latestTag, fallbackTag);
                        freshness = (cmp != null && cmp < 0)
                                ? FreshnessStatus.DISCREPANCY
                                : FreshnessStatus.UNAVAILABLE;
                    }
                }
            } else {
                freshness = FreshnessStatus.UNAVAILABLE;
            }
        }

        UrlReachabilityChecker.Result assetReachability = match.status() == GitHubStatus.FOUND
                ? checkUrlCached(match.downloadUrl(), context)
                : null;

        Outcome lookupOutcome = Outcome.PASS;
        FailureKind failureKind = FailureKind.NONE;
        String lookupMessage = null;

        switch (match.status()) {
            case FOUND -> {
                if (assetReachability == null || match.downloadUrl() == null) {
                    lookupOutcome = Outcome.CONFIRMED_FAILURE;
                    failureKind = FailureKind.ASSET_URL_UNREACHABLE;
                    lookupMessage = "Matched asset had no download URL";
                } else if (assetReachability.status() == UrlReachabilityChecker.Status.HTTP_ERROR) {
                    lookupOutcome = Outcome.CONFIRMED_FAILURE;
                    failureKind = FailureKind.ASSET_URL_UNREACHABLE;
                    lookupMessage = "Resolved asset URL failed: " + assetReachability.errorMessage();
                } else if (assetReachability.status() == UrlReachabilityChecker.Status.INCONCLUSIVE) {
                    lookupOutcome = Outcome.INCONCLUSIVE;
                    failureKind = FailureKind.URL_CHECK_INCONCLUSIVE;
                    lookupMessage = "Resolved asset URL check inconclusive: " + assetReachability.errorMessage();
                }
            }
            case ASSET_NOT_FOUND -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.ASSET_NOT_FOUND;
                lookupMessage = match.errorMessage();
            }
            case NO_MATCHING_RELEASE -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.NO_MATCHING_RELEASE;
                lookupMessage = match.errorMessage();
            }
            case NOT_FOUND -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.REPO_NOT_FOUND;
                lookupMessage = match.errorMessage();
            }
            case RATE_LIMITED -> {
                lookupOutcome = Outcome.INCONCLUSIVE;
                failureKind = FailureKind.RATE_LIMITED;
                lookupMessage = match.errorMessage();
            }
            case AUTH_ERROR -> {
                lookupOutcome = Outcome.INCONCLUSIVE;
                failureKind = FailureKind.AUTH_ERROR;
                lookupMessage = match.errorMessage();
            }
            case PARSE_ERROR -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.PARSE_ERROR;
                lookupMessage = match.errorMessage();
            }
            case HTTP_ERROR -> {
                lookupOutcome = Outcome.INCONCLUSIVE;
                failureKind = FailureKind.HTTP_ERROR;
                lookupMessage = match.errorMessage();
            }
            case PERMANENT_ERROR -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.PERMANENT_ERROR;
                lookupMessage = match.errorMessage();
            }
            case NETWORK_ERROR -> {
                lookupOutcome = Outcome.INCONCLUSIVE;
                failureKind = FailureKind.NETWORK_ERROR;
                lookupMessage = match.errorMessage();
            }
        }

        CombinedOutcome combined = combineOutcomes(
                lookupOutcome, failureKind, lookupMessage,
                match.status() == GitHubStatus.FOUND && match.downloadUrl() != null,
                spec.hasFallbackUrl(), fallbackUrl, fallbackReachability, target.id());

        return new CheckResult(
                spec.installerId(),
                spec.installerName(),
                spec.kind(),
                target.id(),
                "github",
                coordinate,
                github.prerelease(),
                assetPattern,
                latestTag,
                match.publishedAt(),
                match.assetName(),
                redact(match.downloadUrl()),
                urlStatusLabel(assetReachability),
                redact(fallbackUrl),
                urlStatusLabel(fallbackReachability),
                fallbackTag,
                freshness,
                releasesBehind,
                combined.outcome(),
                combined.failureKind(),
                combined.fallbackFailed(),
                redact(combined.message())
        );
    }

    private @NotNull CheckResult auditMavenTarget(@NotNull DownloadSpec spec,
                                                  @NotNull MavenConfig maven,
                                                  @NotNull PlatformTarget target,
                                                  @Nullable String fallbackUrl,
                                                  @NotNull RunContext context) {
        String coordinate = maven.groupId() + ":" + maven.artifactId();
        // As getDownloadUrl finds it: from the maven-metadata.xml of the artifact (#2795)
        MavenMatch match = fetchMavenReleaseCached(maven, context);

        UrlReachabilityChecker.Result assetReachability = match.status() == MavenStatus.FOUND
                ? checkUrlCached(match.downloadUrl(), context)
                : null;
        UrlReachabilityChecker.Result fallbackReachability = checkUrlCached(fallbackUrl, context);

        String fallbackVersion = extractMavenVersion(fallbackUrl, maven.artifactId());
        FreshnessStatus freshness = FreshnessStatus.NOT_APPLICABLE;
        if (fallbackUrl != null) {
            if (match.version() != null && fallbackVersion != null) {
                Integer cmp = compareVersions(match.version(), fallbackVersion);
                if (cmp == null) {
                    freshness = FreshnessStatus.UNAVAILABLE;
                } else if (cmp == 0) {
                    freshness = FreshnessStatus.CURRENT;
                } else if (cmp < 0) {
                    freshness = FreshnessStatus.DISCREPANCY;
                } else {
                    freshness = FreshnessStatus.OUTDATED;
                }
            } else {
                freshness = FreshnessStatus.UNAVAILABLE;
            }
        }

        Outcome lookupOutcome = Outcome.PASS;
        FailureKind failureKind = FailureKind.NONE;
        String lookupMessage = null;

        switch (match.status()) {
            case FOUND -> {
                if (assetReachability == null || assetReachability.status() == UrlReachabilityChecker.Status.HTTP_ERROR) {
                    lookupOutcome = Outcome.CONFIRMED_FAILURE;
                    failureKind = FailureKind.MAVEN_ARTIFACT_UNREACHABLE;
                    lookupMessage = "Maven artifact URL failed: "
                            + (assetReachability != null ? assetReachability.errorMessage() : "no URL");
                } else if (assetReachability.status() == UrlReachabilityChecker.Status.INCONCLUSIVE) {
                    lookupOutcome = Outcome.INCONCLUSIVE;
                    failureKind = FailureKind.URL_CHECK_INCONCLUSIVE;
                    lookupMessage = "Maven artifact URL check inconclusive: " + assetReachability.errorMessage();
                }
            }
            case NOT_FOUND -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.MAVEN_NOT_FOUND;
                lookupMessage = match.errorMessage();
            }
            case PARSE_ERROR -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.PARSE_ERROR;
                lookupMessage = match.errorMessage();
            }
            case HTTP_ERROR -> {
                lookupOutcome = Outcome.INCONCLUSIVE;
                failureKind = FailureKind.HTTP_ERROR;
                lookupMessage = match.errorMessage();
            }
            case PERMANENT_ERROR -> {
                lookupOutcome = Outcome.CONFIRMED_FAILURE;
                failureKind = FailureKind.PERMANENT_ERROR;
                lookupMessage = match.errorMessage();
            }
            case NETWORK_ERROR -> {
                lookupOutcome = Outcome.INCONCLUSIVE;
                failureKind = FailureKind.NETWORK_ERROR;
                lookupMessage = match.errorMessage();
            }
        }

        CombinedOutcome combined = combineOutcomes(
                lookupOutcome, failureKind, lookupMessage,
                match.status() == MavenStatus.FOUND && match.downloadUrl() != null,
                spec.hasFallbackUrl(), fallbackUrl, fallbackReachability, target.id());

        return new CheckResult(
                spec.installerId(),
                spec.installerName(),
                spec.kind(),
                target.id(),
                "maven",
                coordinate,
                false,
                null,
                match.version(),
                null,
                null,
                redact(match.downloadUrl()),
                urlStatusLabel(assetReachability),
                redact(fallbackUrl),
                urlStatusLabel(fallbackReachability),
                fallbackVersion,
                freshness,
                null,
                combined.outcome(),
                combined.failureKind(),
                combined.fallbackFailed(),
                redact(combined.message())
        );
    }

    private @NotNull CheckResult auditFixedUrlTarget(@NotNull DownloadSpec spec,
                                                     @NotNull PlatformTarget target,
                                                     @Nullable String fallbackUrl,
                                                     @NotNull RunContext context) {
        UrlReachabilityChecker.Result reachability = checkUrlCached(fallbackUrl, context);
        Outcome outcome;
        FailureKind failureKind;
        String message = null;
        boolean fallbackFailed = false;

        if (fallbackUrl == null || reachability == null) {
            outcome = Outcome.CONFIRMED_FAILURE;
            failureKind = FailureKind.MISSING_FALLBACK_URL;
            fallbackFailed = true;
            message = "Missing fixed download URL for " + target.id();
        } else if (reachability.status() == UrlReachabilityChecker.Status.REACHABLE) {
            outcome = Outcome.PASS;
            failureKind = FailureKind.NONE;
        } else if (reachability.status() == UrlReachabilityChecker.Status.HTTP_ERROR) {
            outcome = Outcome.CONFIRMED_FAILURE;
            failureKind = FailureKind.FALLBACK_URL_UNREACHABLE;
            fallbackFailed = true;
            message = "Fixed URL failed: " + reachability.errorMessage();
        } else {
            outcome = Outcome.INCONCLUSIVE;
            failureKind = FailureKind.URL_CHECK_INCONCLUSIVE;
            message = "Fixed URL check inconclusive: " + reachability.errorMessage();
        }

        return new CheckResult(
                spec.installerId(),
                spec.installerName(),
                spec.kind(),
                target.id(),
                "url",
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                redact(fallbackUrl),
                urlStatusLabel(reachability),
                null,
                FreshnessStatus.NOT_APPLICABLE,
                null,
                outcome,
                failureKind,
                fallbackFailed,
                redact(message)
        );
    }

    private record CombinedOutcome(@NotNull Outcome outcome,
                                   @NotNull FailureKind failureKind,
                                   boolean fallbackFailed,
                                   @Nullable String message) {
    }

    /**
     * Combines the outcome of the lookup of a platform with the check of its fallback URL. A real install uses the
     * fallback only when the lookup gives no URL, so a platform is broken only when there is no URL from the lookup and
     * no fallback which works. A fallback which is missing or dead is reported either way, without deciding the outcome
     * when the lookup gives a URL or can't be checked.
     */
    private static @NotNull CombinedOutcome combineOutcomes(@NotNull Outcome lookupOutcome,
                                                            @NotNull FailureKind lookupFailureKind,
                                                            @Nullable String lookupMessage,
                                                            boolean lookupGaveUrl,
                                                            boolean hasFallbackConfig,
                                                            @Nullable String fallbackUrl,
                                                            UrlReachabilityChecker.@Nullable Result fallbackReachability,
                                                            @NotNull String targetId) {
        boolean fallbackMissing = hasFallbackConfig && fallbackUrl == null;
        boolean fallbackHttpError = fallbackReachability != null
                && fallbackReachability.status() == UrlReachabilityChecker.Status.HTTP_ERROR;
        boolean fallbackFailed = fallbackMissing || fallbackHttpError;
        boolean fallbackReachable = fallbackReachability != null
                && fallbackReachability.status() == UrlReachabilityChecker.Status.REACHABLE;
        boolean fallbackInconclusive = fallbackReachability != null
                && fallbackReachability.status() == UrlReachabilityChecker.Status.INCONCLUSIVE;

        if (lookupOutcome == Outcome.PASS) {
            // Primary dynamic route works; preserve any fallback failure diagnostics without failing the platform.
            if (fallbackMissing) {
                return new CombinedOutcome(Outcome.PASS, FailureKind.MISSING_FALLBACK_URL, true,
                        "Dynamic lookup succeeded, but configured fallback URL is missing or blank for " + targetId);
            }
            if (fallbackHttpError) {
                return new CombinedOutcome(Outcome.PASS, FailureKind.FALLBACK_URL_UNREACHABLE, true,
                        "Dynamic lookup succeeded, but fallback URL failed: " + fallbackReachability.errorMessage());
            }
            if (fallbackInconclusive) {
                return new CombinedOutcome(Outcome.PASS, FailureKind.NONE, false,
                        "Dynamic lookup succeeded, but fallback URL check inconclusive: " + fallbackReachability.errorMessage());
            }
            return new CombinedOutcome(Outcome.PASS, FailureKind.NONE, false, null);
        }

        if (lookupGaveUrl) {
            // A real install downloads the URL of the lookup, and never the fallback, which can't make up for it
            String combinedMsg = lookupMessage;
            if (fallbackMissing) {
                combinedMsg = appendDetail(combinedMsg, "Fallback URL missing or blank for " + targetId);
            } else if (fallbackHttpError) {
                combinedMsg = appendDetail(combinedMsg, "Fallback URL failed: " + fallbackReachability.errorMessage());
            }
            return new CombinedOutcome(lookupOutcome, lookupFailureKind, fallbackFailed, combinedMsg);
        }

        if (lookupOutcome == Outcome.CONFIRMED_FAILURE) {
            if (fallbackReachable) {
                return new CombinedOutcome(Outcome.DEGRADED, lookupFailureKind, false, lookupMessage);
            }
            String combinedMsg = lookupMessage;
            if (fallbackMissing) {
                combinedMsg = appendDetail(combinedMsg, "Fallback URL missing or blank for " + targetId);
            } else if (fallbackHttpError) {
                combinedMsg = appendDetail(combinedMsg, "Fallback URL failed: " + fallbackReachability.errorMessage());
            } else if (fallbackInconclusive) {
                combinedMsg = appendDetail(combinedMsg, "Fallback URL check inconclusive: " + fallbackReachability.errorMessage());
            }
            return new CombinedOutcome(Outcome.CONFIRMED_FAILURE, lookupFailureKind, fallbackFailed, combinedMsg);
        }

        // lookupOutcome == Outcome.INCONCLUSIVE: whether a real install needs the fallback isn't known
        if (fallbackMissing) {
            return new CombinedOutcome(Outcome.INCONCLUSIVE, lookupFailureKind, true,
                    appendDetail(lookupMessage, "Fallback URL missing or blank for " + targetId));
        }
        if (fallbackHttpError) {
            return new CombinedOutcome(Outcome.INCONCLUSIVE, lookupFailureKind, true,
                    appendDetail(lookupMessage, "Fallback URL failed: " + fallbackReachability.errorMessage()));
        }
        if (fallbackReachable) {
            // Not degraded: a real install whose lookup works gets the URL of the lookup, which couldn't be checked
            return new CombinedOutcome(Outcome.INCONCLUSIVE, lookupFailureKind, false,
                    appendDetail(lookupMessage, "Fallback URL works"));
        }
        String combinedMsg = lookupMessage;
        if (fallbackInconclusive) {
            combinedMsg = appendDetail(combinedMsg, "Fallback URL check inconclusive: " + fallbackReachability.errorMessage());
        }
        return new CombinedOutcome(Outcome.INCONCLUSIVE, lookupFailureKind, false, combinedMsg);
    }

    private static @NotNull String appendDetail(@Nullable String base, @NotNull String extra) {
        if (base == null || base.isBlank()) {
            return extra;
        }
        return base + "; " + extra;
    }

    private @NotNull GitHubReleases fetchGitHubReleasesCached(@NotNull GitHubConfig github,
                                                             @NotNull RunContext context) {
        String key = github.owner() + "/" + github.repository();
        GitHubReleases cached = context.githubCache.get(key);
        if (cached != null) {
            return cached;
        }
        GitHubReleases result = AuditFetcherAdapter.fetchGitHubReleases(
                github.owner(), github.repository(), githubApiUrl, environment, timeoutMillis, NO_OP_REPORTER);
        for (int attempt = 0; attempt < maxRetries && isTransientGitHubError(result); attempt++) {
            result = AuditFetcherAdapter.fetchGitHubReleases(
                    github.owner(), github.repository(), githubApiUrl, environment, timeoutMillis, NO_OP_REPORTER);
        }
        context.githubCache.put(key, result);
        return result;
    }

    private static boolean isTransientGitHubError(@NotNull GitHubReleases result) {
        return result.releases() == null
                && (result.errorStatus() == GitHubStatus.HTTP_ERROR
                || result.errorStatus() == GitHubStatus.NETWORK_ERROR);
    }

    private @NotNull MavenMatch fetchMavenReleaseCached(@NotNull MavenConfig maven,
                                                        @NotNull RunContext context) {
        String key = maven.groupId() + ":" + maven.artifactId();
        MavenMatch cached = context.mavenCache.get(key);
        if (cached != null) {
            return cached;
        }
        MavenMatch result = AuditFetcherAdapter.fetchMavenRelease(
                maven.groupId(), maven.artifactId(), mavenRepoUrl, timeoutMillis);
        for (int attempt = 0; attempt < maxRetries && isTransientMavenError(result); attempt++) {
            result = AuditFetcherAdapter.fetchMavenRelease(
                    maven.groupId(), maven.artifactId(), mavenRepoUrl, timeoutMillis);
        }
        context.mavenCache.put(key, result);
        return result;
    }

    private static boolean isTransientMavenError(@NotNull MavenMatch result) {
        return result.status() == MavenStatus.HTTP_ERROR || result.status() == MavenStatus.NETWORK_ERROR;
    }

    private UrlReachabilityChecker.@Nullable Result checkUrlCached(@Nullable String url,
                                                                   @NotNull RunContext context) {
        if (url == null || url.isBlank()) {
            return null;
        }
        return context.urlCache.computeIfAbsent(url, urlChecker::check);
    }

    /**
     * Compares two versions when they are strictly numeric dotted versions (e.g. "1.0" vs "1.0.0",
     * "1.31.0" vs "1.38.0") or share the exact same qualifier suffix (e.g. "1.0.0.Final" vs "2.0.0.Final").
     * Returns null when the version pair cannot be reliably compared.
     */
    static @Nullable Integer compareVersions(@NotNull String lookupVersion, @NotNull String fallbackVersion) {
        if (lookupVersion.equals(fallbackVersion)) {
            return 0;
        }
        Matcher m1 = VERSION_WITH_SUFFIX.matcher(lookupVersion);
        Matcher m2 = VERSION_WITH_SUFFIX.matcher(fallbackVersion);
        if (!m1.matches() || !m2.matches()) {
            return null;
        }
        String suffix1 = m1.group(2) != null ? m1.group(2) : "";
        String suffix2 = m2.group(2) != null ? m2.group(2) : "";
        if (!suffix1.equalsIgnoreCase(suffix2)) {
            return null;
        }
        String[] a = m1.group(1).split("\\.");
        String[] b = m2.group(1).split("\\.");
        int len = Math.max(a.length, b.length);
        for (int i = 0; i < len; i++) {
            BigInteger va = i < a.length ? new BigInteger(a[i]) : BigInteger.ZERO;
            BigInteger vb = i < b.length ? new BigInteger(b[i]) : BigInteger.ZERO;
            int cmp = va.compareTo(vb);
            if (cmp != 0) {
                return cmp;
            }
        }
        return 0;
    }

    @Nullable String extractGitHubTagForRepo(@Nullable String url,
                                             @NotNull String owner,
                                             @NotNull String repository) {
        if (url == null) {
            return null;
        }
        String expectedGitHubPrefix = "https://github.com/" + owner + "/" + repository + "/releases/download/";
        boolean matchesGitHubHost = url.startsWith(expectedGitHubPrefix);
        boolean matchesCustomTestHost = !DEFAULT_GITHUB_API_URL.equals(githubApiUrl)
                && url.startsWith(githubApiUrl + "/" + owner + "/" + repository + "/releases/download/");
        if (!matchesGitHubHost && !matchesCustomTestHost) {
            return null;
        }
        Matcher matcher = GITHUB_RELEASE_TAG_PATTERN.matcher(url);
        return matcher.find() ? matcher.group(1) : null;
    }

    static @Nullable String extractMavenVersion(@Nullable String url, @NotNull String artifactId) {
        if (url == null) {
            return null;
        }
        Pattern pattern = Pattern.compile("/" + Pattern.quote(artifactId) + "/([^/]+)/"
                + Pattern.quote(artifactId) + "-([^/]+)\\.jar(?:[?#].*)?$");
        Matcher matcher = pattern.matcher(url);
        return matcher.find() ? matcher.group(1) : null;
    }

    private static @NotNull CheckResult budgetExceededResult(@NotNull DownloadSpec spec,
                                                               @NotNull PlatformTarget target) {
        return new CheckResult(
                spec.installerId(),
                spec.installerName(),
                spec.kind(),
                target.id(),
                spec.github() != null ? "github" : (spec.maven() != null ? "maven" : "url"),
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                FreshnessStatus.NOT_APPLICABLE,
                null,
                Outcome.INCONCLUSIVE,
                FailureKind.BUDGET_EXCEEDED,
                false,
                "Audit time budget exceeded"
        );
    }

    private static @Nullable String urlStatusLabel(UrlReachabilityChecker.@Nullable Result result) {
        if (result == null) {
            return null;
        }
        return switch (result.status()) {
            case REACHABLE -> "OK (" + result.httpStatus() + ")";
            case HTTP_ERROR -> {
                if (result.httpStatus() > 0) {
                    yield "HTTP " + result.httpStatus();
                }
                String err = result.errorMessage();
                if (err != null && (err.startsWith("Unsupported URL") || err.startsWith("Invalid URL"))) {
                    yield "INVALID URL";
                }
                yield "CONNECTION ERROR";
            }
            case INCONCLUSIVE -> "INCONCLUSIVE" + (result.httpStatus() > 0 ? " (" + result.httpStatus() + ")" : "");
        };
    }

    private static @Nullable String redact(@Nullable String text) {
        return text != null ? SecretRedactor.redact(text) : null;
    }

    private static @NotNull String trimTrailingSlash(@NotNull String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
