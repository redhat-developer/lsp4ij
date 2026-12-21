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

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.Function;

/**
 * Test-only adapter exposing package-private {@link GitHubAssetFetcher} and {@link MavenArtifactFetcher}
 * hooks to the installer download audit without adding audit APIs to production classes.
 */
public final class AuditFetcherAdapter {

    public enum GitHubStatus {
        FOUND,
        ASSET_NOT_FOUND,
        NO_MATCHING_RELEASE,
        RATE_LIMITED,
        AUTH_ERROR,
        NOT_FOUND,
        HTTP_ERROR,
        PARSE_ERROR,
        NETWORK_ERROR
    }

    public record GitHubReleases(@Nullable JsonArray releases,
                                 @Nullable GitHubStatus errorStatus,
                                 @Nullable String errorMessage,
                                 @NotNull List<String> failureReasons) {
    }

    public record GitHubMatch(@NotNull GitHubStatus status,
                              @Nullable String downloadUrl,
                              @Nullable String assetName,
                              @Nullable String releaseTag,
                              @Nullable String publishedAt,
                              @Nullable String errorMessage) {
    }

    public enum MavenStatus {
        FOUND,
        NOT_FOUND,
        HTTP_ERROR,
        PARSE_ERROR,
        NETWORK_ERROR
    }

    public record MavenDocs(@Nullable JsonArray docs,
                            @Nullable MavenStatus errorStatus,
                            @Nullable String errorMessage) {
    }

    public record MavenMatch(@NotNull MavenStatus status,
                             @Nullable String version,
                             @Nullable String downloadUrl,
                             @Nullable String errorMessage) {
    }

    private AuditFetcherAdapter() {
    }

    public static @NotNull GitHubReleases fetchGitHubReleases(@NotNull String owner,
                                                              @NotNull String repository,
                                                              @NotNull String apiUrl,
                                                              @NotNull Function<String, String> environment,
                                                              int timeoutMillis,
                                                              @NotNull Reporter reporter) {
        GitHubAssetFetcher fetcher = new GitHubAssetFetcher(owner, repository, apiUrl, environment, () -> null, timeoutMillis);
        GitHubAssetFetcher.ReleasesResponse response = fetcher.fetchReleasesForAudit(reporter);
        return new GitHubReleases(
                response.releases(),
                response.errorStatus() != null ? GitHubStatus.valueOf(response.errorStatus().name()) : null,
                response.errorMessage(),
                response.failureReasons()
        );
    }

    public static @NotNull GitHubMatch matchGitHubAsset(@NotNull JsonArray releases,
                                                        boolean prerelease,
                                                        @NotNull String assetPattern) {
        var releaseMatcher = new GitHubAssetFetcher.ReleaseMatcher(prerelease);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher(assetPattern);
        GitHubAssetFetcher.LookupResult result = GitHubAssetFetcher.findMatchingAsset(releases, releaseMatcher, assetMatcher);
        return new GitHubMatch(
                GitHubStatus.valueOf(result.status().name()),
                result.downloadUrl(),
                result.assetName(),
                result.releaseTag(),
                result.publishedAt(),
                result.errorMessage()
        );
    }

    public static @Nullable Integer countGitHubReleasesBehind(@Nullable JsonArray releases,
                                                              boolean prerelease,
                                                              @NotNull String assetPattern,
                                                              @NotNull String targetTag) {
        var releaseMatcher = new GitHubAssetFetcher.ReleaseMatcher(prerelease);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher(assetPattern);
        return GitHubAssetFetcher.countReleasesBehind(releases, releaseMatcher, assetMatcher, targetTag);
    }

    public static @NotNull MavenDocs fetchMavenDocs(@NotNull String groupId,
                                                    @NotNull String artifactId,
                                                    @NotNull String searchBaseUrl,
                                                    @NotNull String repoBaseUrl,
                                                    int timeoutMillis,
                                                    @NotNull Reporter reporter) {
        MavenArtifactFetcher fetcher = new MavenArtifactFetcher(groupId, artifactId, searchBaseUrl, repoBaseUrl, timeoutMillis);
        MavenArtifactFetcher.DocsResponse response = fetcher.fetchDocsForAudit(reporter);
        return new MavenDocs(
                response.docs(),
                response.errorStatus() != null ? MavenStatus.valueOf(response.errorStatus().name()) : null,
                response.errorMessage()
        );
    }

    public static @NotNull MavenMatch matchMavenDoc(@NotNull String groupId,
                                                    @NotNull String artifactId,
                                                    @NotNull String repoBaseUrl,
                                                    @NotNull JsonArray docs,
                                                    @NotNull Function<JsonObject, Boolean> docMatcher) {
        MavenArtifactFetcher fetcher = new MavenArtifactFetcher(groupId, artifactId, "", repoBaseUrl, 0);
        MavenArtifactFetcher.LookupResult result = fetcher.findMatchingDoc(docs, docMatcher);
        return new MavenMatch(
                MavenStatus.valueOf(result.status().name()),
                result.version(),
                result.downloadUrl(),
                result.errorMessage()
        );
    }
}
