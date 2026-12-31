/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.google.gson.JsonObject;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

/**
 * Asset fetcher API.
 */
public interface AssetFetcher {

    /**
     * Finds the download URL for an asset in the latest release matching the given release filter
     * and asset filter.
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @param reporter       an object to report progress or status messages
     * @return the download URL of the matching asset, or null if none found
     */
    @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                    @NotNull Function<JsonObject, Boolean> assetMatcher,
                                    @NotNull Reporter reporter);

    /**
     * Returns where the last download URL of this fetcher comes from, for the log, as "the GitHub API, anonymously".
     * It never has a secret, as a token.
     *
     * @return where the last download URL comes from.
     */
    default @NotNull String getSource() {
        return getClass().getSimpleName();
    }

    /**
     * The asset which a lookup found, and its release, which an installation keeps to say later whether a newer one
     * is available (#2835).
     *
     * @param downloadUrl the download URL of the asset.
     * @param release     the release of the asset, as the tag of a GitHub release or the version of a Maven artifact,
     *                    or null if the lookup doesn't know it.
     * @param publishedAt when the release was published, as the GitHub API gives it, or null if the lookup doesn't
     *                    know it.
     * @param sha256      the SHA-256 checksum which the file must have, in hexadecimal, or null if the lookup doesn't
     *                    know it (#3017).
     */
    @ApiStatus.Internal
    record FoundAsset(@NotNull String downloadUrl,
                      @Nullable String release,
                      @Nullable String publishedAt,
                      @Nullable String sha256) {

        FoundAsset(@NotNull String downloadUrl, @Nullable String release, @Nullable String publishedAt) {
            this(downloadUrl, release, publishedAt, null);
        }
    }

    /**
     * Finds the asset of the latest release which matches the given filters, as {@link #getDownloadUrl} does, with its
     * release. A fetcher which doesn't know the release gives the URL of {@link #getDownloadUrl} without it.
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @param reporter       an object to report progress or status messages
     * @return the asset, or null if none found.
     */
    @ApiStatus.Internal
    default @Nullable FoundAsset findAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                           @NotNull Function<JsonObject, Boolean> assetMatcher,
                                           @NotNull Reporter reporter) {
        String url = getDownloadUrl(releaseMatcher, assetMatcher, reporter);
        return url != null ? new FoundAsset(url, null, null) : null;
    }

    /**
     * Looks up the latest release again, rather than the one which this fetcher found before in this IDE session,
     * and finds its asset which matches the given filters, as the check for a newer release does (#2835). A lookup
     * which finds the releases keeps them for the next download of the same lookup ({@link #getLookup}), as a
     * reinstallation, so that it installs the release which the check found.
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @param reporter       an object to report progress or status messages
     * @return the asset, or null if none was found, as when the lookup failed, or the fetcher can't look up again.
     */
    @ApiStatus.Internal
    default @Nullable FoundAsset findLatestAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                 @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                 @NotNull Reporter reporter) {
        return null;
    }

    /**
     * Returns what this fetcher looks up with the given filters, as {@code github:owner/repo:asset} or
     * {@code maven:groupId:artifactId}, which an installation keeps with the release that it downloaded, or null if
     * the fetcher doesn't say, or can't name the filters (#2835). Two lookups whose latest release can differ, as the
     * prereleases of a repository and its other releases, or two of its assets, differ.
     *
     * @param releaseMatcher the filter of the releases of the download.
     * @param assetMatcher   the filter of the asset of the download.
     * @return what this fetcher looks up, or null.
     */
    @ApiStatus.Internal
    default @Nullable String getLookup(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                       @NotNull Function<JsonObject, Boolean> assetMatcher) {
        return null;
    }
}
