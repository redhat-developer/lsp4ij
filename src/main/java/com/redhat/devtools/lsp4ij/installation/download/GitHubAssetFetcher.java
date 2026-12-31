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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.util.EnvironmentUtil;
import com.redhat.devtools.lsp4ij.JSONUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Utility class to fetch the download URL of a GitHub asset from the releases of a given repository.
 *
 * <p>This class queries the GitHub API to retrieve the list of releases and selects an asset
 * based on customizable filtering criteria using {@link Function} filters.</p>
 */
public class GitHubAssetFetcher implements AssetFetcher {

    /**
     * Default filter that matches only non-prerelease releases.
     */
    public static final Function<JsonObject, Boolean> RELEASE_MATCHER = new ReleaseMatcher(false);

    /**
     * Filter that matches only prerelease releases.
     */
    public static final Function<JsonObject, Boolean> PRERELEASE_MATCHER = new ReleaseMatcher(true);

    /**
     * Implementation of {@link Function} to filter releases based on whether they are prereleases.
     */
    public static class ReleaseMatcher implements Function<JsonObject, Boolean> {

        private final boolean prerelease;

        /**
         * Creates a release filter that accepts releases based on the prerelease flag.
         *
         * @param prerelease true to accept only prerelease releases, false otherwise
         */
        public ReleaseMatcher(boolean prerelease) {
            this.prerelease = prerelease;
        }

        /**
         * Returns whether this filter accepts only prereleases.
         *
         * @return true if this filter accepts only prereleases, and false if it accepts only the other releases.
         */
        public boolean isPrerelease() {
            return prerelease;
        }

        /**
         * Applies the filter to a given release JSON object.
         *
         * @param release the JSON object representing a release
         * @return true if the release matches the prerelease criteria, false otherwise
         */
        @Override
        public Boolean apply(JsonObject release) {
            return prerelease == JSONUtils.getBoolean(release, "prerelease");
        }
    }

    /**
     * Implementation of {@link Function} to filter assets (files) within a release
     * by either a simple substring match or a glob pattern.
     */
    public static class AssetMatcher implements Function<JsonObject, Boolean> {

        private final @NotNull String pattern;
        private final @Nullable String assertPattern;
        private final Pattern globPattern;

        /**
         * Constructs an asset filter using either a simple substring or glob pattern.
         *
         * <p>If the pattern contains '*', it is treated as a glob pattern, otherwise as a substring.</p>
         *
         * @param assertPattern the pattern to match asset names against (glob or substring)
         */
        public AssetMatcher(@NotNull String assertPattern) {
            this.pattern = assertPattern;
            if (assertPattern.contains("*")) {
                this.assertPattern = null;
                this.globPattern = compileGlobToRegex(assertPattern);
            } else {
                this.assertPattern = assertPattern;
                this.globPattern = null;
            }
        }

        /**
         * Returns the pattern of this filter when it has no {@code *}, which an asset name contains, ignoring case, and
         * which is then the whole name of the asset, as for an asset whose name has no version.
         *
         * @return the pattern without {@code *}, or null if the pattern has a {@code *}.
         */
        public @Nullable String getAssetName() {
            return assertPattern;
        }

        /**
         * Returns the pattern of this filter, as it was given, with its {@code *} if it has one.
         *
         * @return the pattern.
         */
        @ApiStatus.Internal
        public @NotNull String getPattern() {
            return pattern;
        }

        /**
         * Applies the filter to a given asset JSON object.
         *
         * @param asset the JSON object representing an asset (file) in the release
         * @return true if the asset name matches the filter pattern, false otherwise
         */
        @Override
        public Boolean apply(JsonObject asset) {
            JsonElement nameElem = asset.get("name");
            if (nameElem == null || !nameElem.isJsonPrimitive()) {
                return false;
            }
            String name = nameElem.getAsString();
            if (globPattern != null) {
                return globPattern.matcher(name).matches();
            }
            if (assertPattern != null) {
                return name.toLowerCase().contains(assertPattern.toLowerCase());
            }
            return false;
        }

        /**
         * Converts a simple glob pattern to a compiled regular expression.
         *
         * <p>Currently supports only '*' as a wildcard matching any sequence of characters.</p>
         *
         * @param glob the glob pattern to convert
         * @return the compiled regex {@link Pattern}
         */
        private static Pattern compileGlobToRegex(String glob) {
            String[] parts = glob.split("\\*", -1);
            StringBuilder regex = new StringBuilder();
            for (int i = 0; i < parts.length; i++) {
                if (i > 0) {
                    regex.append(".*");
                }
                if (!parts[i].isEmpty()) {
                    regex.append(Pattern.quote(parts[i]));
                }
            }
            return Pattern.compile(regex.toString());
        }
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(GitHubAssetFetcher.class);

    /**
     * The URL of the GitHub API.
     */
    private static final String GITHUB_API_URL = "https://api.github.com";

    /**
     * The URL of GitHub, whose releases pages don't go through the GitHub API, nor its rate limit.
     */
    private static final String GITHUB_URL = "https://github.com";

    /**
     * The timeout of the connection and of the answer of GitHub to the request for the asset of the latest release,
     * without its API, when the fetcher has none: a GitHub which doesn't answer doesn't stop the fallback to the 'url'
     * of the download.
     */
    private static final int LATEST_RELEASE_TIMEOUT_MILLIS = 10_000;

    // The timeout of the requests of the check for a newer release, which runs in the background (#2835)
    private static final int CHECK_TIMEOUT_MILLIS = 30_000;

    /**
     * The environment variables which can hold a GitHub token, in order of precedence: {@code GITHUB_TOKEN}, and
     * {@code GH_TOKEN}, which the gh CLI reads. With a token, the GitHub API allows 5,000 requests an hour, instead of
     * 60 an hour by IP address (#2142). They come before the token of the LSP4IJ settings, as the environment comes
     * before the stored configuration of the gh CLI (#2188).
     */
    private static final List<String> TOKEN_VARIABLES = List.of("GITHUB_TOKEN", "GH_TOKEN");

    /**
     * Where to set a GitHub token in the IDE, which the message of the rate limit names.
     */
    static final String TOKEN_SETTING = "Settings | Languages & Frameworks | "
            + "Language Servers (LSP4IJ) | Servers, tab Configuration";

    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    // A permission of X-Accepted-GitHub-Permissions, as contents=read
    private static final Pattern PERMISSION = Pattern.compile("[a-z_]+=[a-z_]+");

    // The characters of a URL, which a header could otherwise put in the console, as a line break
    private static final Pattern URL_CHARACTERS = Pattern.compile("[A-Za-z0-9\\-._~:/?#\\[\\]@!$&'()*+,;=%]+");

    private final @NotNull String owner;
    private final @NotNull String repository;
    private final @NotNull String apiUrl;
    private final @NotNull String webUrl;
    private final @NotNull Function<String, String> environment;
    private final @NotNull Supplier<String> settingsToken;
    private final int timeoutMillis;
    // Written under this, with the number of their load; volatile for the reads without the lock: getOrLoadReleases
    // and fetchReleasesForAudit, which load them only if there are none and else return them, and
    // getLatestReleaseDownloadUrl, which only asks if there are some
    private volatile @Nullable JsonArray releases;
    // Guarded by this
    private long releasesLoad;
    // The releases which the check for a newer release found, by lookup ({@link #getLookup}), or those of this fetcher
    // which a load that started later found, if the check said what they have, which the downloads of that lookup, as
    // a reinstallation, try with those of this fetcher, and only they: the downloads of the other
    // channel, or of another asset, of the repository, install from those loaded before, whose asset the check of
    // theirs may not have found in the latest release, as one whose assets are still being uploaded (#2835). Guarded
    // by this
    private final Map<String, Checked> checked = new HashMap<>();
    // The loads of the releases and the checks, numbered as they start, as the servers of a repository share its
    // fetcher: the releases which a load found replace those of this fetcher only if no load which started later kept
    // its own, and those which a check found, or said, replace those of its lookup only if none which started later
    // were kept for the lookup. A download tries the releases of its lookup and those of this fetcher, those which
    // started later first, and installs from the first in whose latest release of its channel it finds its asset. A
    // load or a check which ends late then doesn't make a download install an older release than another one found
    // (#2835)
    private final AtomicLong loads = new AtomicLong();
    // Where the releases come from, for the log: never the token
    private volatile @NotNull String source = "the GitHub API";

    /**
     * The releases of a lookup, and the number of the check, or of the load, which found them, as {@link #loads} gave
     * it when it started.
     */
    private record Checked(long check, @NotNull JsonArray releases) {
    }

    enum LookupStatus {
        FOUND,
        ASSET_NOT_FOUND,
        NO_MATCHING_RELEASE,
        RATE_LIMITED,
        AUTH_ERROR,
        NOT_FOUND,
        HTTP_ERROR,
        // A request which can't succeed later either, as one that GitHub refuses for good, as a repository blocked for
        // legal reasons (HTTP 451), or one for a URL which isn't valid: unlike HTTP_ERROR, not worth trying again
        PERMANENT_ERROR,
        PARSE_ERROR,
        NETWORK_ERROR
    }

    record LookupResult(@NotNull LookupStatus status,
                        @Nullable String downloadUrl,
                        @Nullable String assetName,
                        @Nullable String releaseTag,
                        @Nullable String publishedAt,
                        @Nullable String errorMessage,
                        @NotNull List<String> failureReasons) {
    }

    record ReleasesResponse(@Nullable JsonArray releases,
                            @Nullable LookupStatus errorStatus,
                            @Nullable String errorMessage,
                            @NotNull List<String> failureReasons) {
    }

    private record FetchResult(@Nullable String json,
                               @Nullable LookupStatus errorStatus,
                               @Nullable String errorMessage,
                               @NotNull List<String> failureReasons) {
    }

    /**
     * Constructs a GitHubAssetFetcher for a given repository owner and name.
     *
     * @param owner the GitHub repository owner
     * @param repository the GitHub repository name
     */
    public GitHubAssetFetcher(@NotNull String owner, @NotNull String repository) {
        // The environment of the IDE, as the commands of the exec tasks get it: on macOS, with the variables of the
        // login shell when the IDE was started from the Dock
        this(owner, repository, GITHUB_API_URL, EnvironmentUtil::getValue, GitHubTokenSettings::getToken);
    }

    /**
     * Constructs a GitHubAssetFetcher for a given repository owner and name, which requests the given GitHub API, and
     * finds a GitHub token in the given environment only.
     *
     * @param owner       the GitHub repository owner
     * @param repository  the GitHub repository name
     * @param apiUrl      the URL of the GitHub API, without a trailing slash
     * @param environment the value of an environment variable, by name, or null if it isn't set
     */
    GitHubAssetFetcher(@NotNull String owner,
                       @NotNull String repository,
                       @NotNull String apiUrl,
                       @NotNull Function<String, String> environment) {
        this(owner, repository, apiUrl, environment, () -> null);
    }

    /**
     * Constructs a GitHubAssetFetcher for a given repository owner and name, which requests the given GitHub API, and
     * finds a GitHub token in the given environment, else in the LSP4IJ settings.
     *
     * @param owner         the GitHub repository owner
     * @param repository    the GitHub repository name
     * @param apiUrl        the URL of the GitHub API, without a trailing slash
     * @param environment   the value of an environment variable, by name, or null if it isn't set
     * @param settingsToken the GitHub token of the LSP4IJ settings, or null if there is none
     */
    GitHubAssetFetcher(@NotNull String owner,
                       @NotNull String repository,
                       @NotNull String apiUrl,
                       @NotNull Function<String, String> environment,
                       @NotNull Supplier<String> settingsToken) {
        this(owner, repository, apiUrl, environment, settingsToken, 0);
    }

    GitHubAssetFetcher(@NotNull String owner,
                       @NotNull String repository,
                       @NotNull String apiUrl,
                       @NotNull Function<String, String> environment,
                       @NotNull Supplier<String> settingsToken,
                       int timeoutMillis) {
        this.owner = owner;
        this.repository = repository;
        this.apiUrl = apiUrl;
        // A local server of the tests answers as the GitHub API and as GitHub
        this.webUrl = GITHUB_API_URL.equals(apiUrl) ? GITHUB_URL : apiUrl;
        this.environment = environment;
        this.settingsToken = settingsToken;
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * Finds the download URL for an asset in the latest non-prerelease release matching the given asset filter.
     *
     * @param assetMatcher the filter to select the desired asset
     * @param reporter an object to report progress or status messages
     * @return the download URL of the matching asset, or null if none found
     */
    public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> assetMatcher,
                                           @NotNull Reporter reporter) {
        return getDownloadUrl(RELEASE_MATCHER, assetMatcher, reporter);
    }

    /**
     * Finds the download URL for an asset in the latest release matching the given release filter
     * and asset filter.
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher the filter to select the desired asset within the release
     * @param reporter an object to report progress or status messages
     * @return the download URL of the matching asset, or null if none found
     */
    @Override
    public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                           @NotNull Function<JsonObject, Boolean> assetMatcher,
                                           @NotNull Reporter reporter) {
        FoundAsset found = findAsset(releaseMatcher, assetMatcher, reporter);
        return found != null ? found.downloadUrl() : null;
    }

    /**
     * Finds the asset of the latest release which matches the given filters, as {@link #getDownloadUrl} does, with
     * the tag of its release and when it was published, which an installation keeps (#2835).
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @param reporter       an object to report progress or status messages
     * @return the asset, or null if none found.
     */
    @Override
    @ApiStatus.Internal
    public @Nullable FoundAsset findAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                          @NotNull Function<JsonObject, Boolean> assetMatcher,
                                          @NotNull Reporter reporter) {
        try {
            List<JsonArray> newestFirst = getReleasesOf(getLookup(releaseMatcher, assetMatcher), reporter);
            if (newestFirst.isEmpty()) {
                return null;
            }
            reporter.setText("> Searching GitHub asset to download....");
            LookupResult result = findFirstMatchingAsset(newestFirst, releaseMatcher, assetMatcher);
            if (result != null) {
                reporter.setText("Asset found " + result.downloadUrl());
                return new FoundAsset(result.downloadUrl(), result.releaseTag(), result.publishedAt());
            }
            reporter.setText("No asset found to download....");
        } catch (CancellationException e) {
            // A cancelled install, as by the progress of the download: not a lookup which found nothing, which would
            // fall back to the 'url' of the download (#2748)
            throw e;
        } catch (Exception e) {
            // Exception swallowed silently (consider logging or reporting)
        }
        return null;
    }

    /**
     * Loads the releases again, rather than those which this fetcher loaded before in this IDE session, and finds the
     * asset of the latest one which matches the given filters, as the check for a newer release does (#2835). Loaded
     * releases in which it found the asset replace those of the lookup of the filters ({@link #getLookup}), so that the
     * next download of that lookup, as a reinstallation, installs the release which the check found. The check says
     * what that download installs, which a check or a load which started later may have found.
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @param reporter       an object to report progress or status messages
     * @return the asset, or null if the GitHub API gave no releases, as when its rate limit is reached, or the latest
     * release has no such asset.
     */
    @Override
    @ApiStatus.Internal
    public @Nullable FoundAsset findLatestAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                @NotNull Reporter reporter) {
        try {
            long check = loads.incrementAndGet();
            // In the background, which nothing cancels: a request which hangs mustn't hold its thread
            FetchResult fetched = fetchReleasesJsonLocal(reporter, timeoutMillis > 0 ? timeoutMillis
                    : CHECK_TIMEOUT_MILLIS);
            if (fetched.json() == null) {
                return null;
            }
            JsonElement parsed = JsonParser.parseString(fetched.json());
            if (!parsed.isJsonArray()) {
                return null;
            }
            JsonArray latest = parsed.getAsJsonArray();
            LookupResult result = findMatchingAsset(latest, releaseMatcher, assetMatcher);
            if (result.status() != LookupStatus.FOUND || result.downloadUrl() == null) {
                // As a release whose assets are still being uploaded: the releases loaded before stay, which the next
                // download installs from
                return null;
            }
            String lookup = getLookup(releaseMatcher, assetMatcher);
            // Filters which a lookup can't name keep nothing: no download could tell which releases are its own
            if (lookup != null) {
                // The check says what the next download of its lookup installs, which a check or a load which started
                // later may have found
                result = keep(lookup, check, latest, releaseMatcher, assetMatcher);
                if (result == null) {
                    return null;
                }
            }
            return new FoundAsset(result.downloadUrl(), result.releaseTag(), result.publishedAt());
        } catch (CancellationException e) {
            throw e;
        } catch (RuntimeException e) {
            // As a malformed answer: the check says nothing
            LOGGER.debug("Cannot look up the latest release of {}/{}", owner, repository, e);
            return null;
        }
    }

    /**
     * Returns {@code github:owner/repo:asset} for the releases that aren't prereleases, and
     * {@code github:owner/repo:prerelease:asset} for the prereleases, with the pattern of the asset, as it was given:
     * the latest release of each channel differs, and the latest release may have one asset and not yet another. A
     * check keeps the latest release of each apart, also for two downloads of an installer from the same repository
     * (#2835). Filters which aren't a {@link ReleaseMatcher} and an {@link AssetMatcher}, which a lookup can't name,
     * have none: the download shows no newer release rather than one which another download found.
     */
    @Override
    @ApiStatus.Internal
    public @Nullable String getLookup(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                      @NotNull Function<JsonObject, Boolean> assetMatcher) {
        if (!(releaseMatcher instanceof ReleaseMatcher release) || !(assetMatcher instanceof AssetMatcher asset)) {
            return null;
        }
        return "github:" + owner + "/" + repository + (release.isPrerelease() ? ":prerelease" : "") + ":"
                + asset.getPattern();
    }

    /**
     * Keeps the releases which the given check found for the given lookup, unless releases which started later were
     * kept for it, and finds the asset which the next download of the lookup installs then: in the releases of this
     * fetcher, if a load which started later found them and they have it, else in those of the lookup. The releases of
     * this fetcher in which it finds it are kept for the lookup then, with the number of their load: a load which
     * starts later yet may find a release whose assets are still being uploaded, and the download then installs what
     * the check said, rather than the older releases of the check (#2835).
     *
     * @param lookup         the lookup.
     * @param check          the number of the check, as {@link #loads} gave it when the check started.
     * @param found          the releases which the check found, which have the asset.
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @return what found the asset which the next download of the lookup installs, or null if none has it.
     */
    private synchronized @Nullable LookupResult keep(@NotNull String lookup, long check, @NotNull JsonArray found,
                                                     @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                     @NotNull Function<JsonObject, Boolean> assetMatcher) {
        Checked kept = checked.get(lookup);
        if (kept == null || check > kept.check()) {
            kept = new Checked(check, found);
            checked.put(lookup, kept);
        }
        JsonArray loaded = releases;
        if (loaded != null && releasesLoad > kept.check()) {
            LookupResult result = findFirstMatchingAsset(List.of(loaded), releaseMatcher, assetMatcher);
            if (result != null) {
                checked.put(lookup, new Checked(releasesLoad, loaded));
                return result;
            }
        }
        return findFirstMatchingAsset(List.of(kept.releases()), releaseMatcher, assetMatcher);
    }

    /**
     * Keeps the releases of the given load as those of this fetcher, unless a load which started later kept its own,
     * and returns the releases of this fetcher then.
     *
     * @param load   the number of the load, as {@link #loads} gave it when the load started.
     * @param loaded the releases which the load found.
     * @return the releases of this fetcher: those of the load, or those of a load which started later.
     */
    private synchronized @NotNull JsonArray keepLoaded(long load, @NotNull JsonArray loaded) {
        JsonArray kept = releases;
        if (kept == null || load > releasesLoad) {
            releasesLoad = load;
            releases = loaded;
            return loaded;
        }
        return kept;
    }

    /**
     * Returns the releases of the check of the given lookup and those of this fetcher which it has, the newest first:
     * those of the check first if it started after the load of those of this fetcher.
     *
     * @param lookup the lookup.
     * @return the releases, the newest first: none, one or both.
     */
    private synchronized @NotNull List<JsonArray> getKeptReleasesOf(@NotNull String lookup) {
        Checked kept = checked.get(lookup);
        JsonArray loaded = releases;
        if (kept == null) {
            return loaded != null ? List.of(loaded) : List.of();
        }
        if (loaded == null) {
            return List.of(kept.releases());
        }
        return kept.check() > releasesLoad ? List.of(kept.releases(), loaded) : List.of(loaded, kept.releases());
    }

    /**
     * Returns the releases which a download of the given lookup installs from, the newest first: those which the check
     * of the lookup found, and those of this fetcher, which it loads if it has none of either. The download installs
     * from the first in whose latest release of its channel it finds its asset: from those of the check, in which it
     * found it, if a later load of those of this fetcher found a release whose assets are still being uploaded (#2835).
     *
     * @param lookup   the lookup of the download, or null if its filters have none, which installs from the releases
     *                 of this fetcher.
     * @param reporter an object to report progress or status messages
     * @return the releases, the newest first, or none if loading failed
     * @throws Exception if an error occurs during loading
     */
    private @NotNull List<JsonArray> getReleasesOf(@Nullable String lookup, @NotNull Reporter reporter)
            throws Exception {
        List<JsonArray> kept = lookup != null ? getKeptReleasesOf(lookup) : List.of();
        if (!kept.isEmpty()) {
            return kept;
        }
        JsonArray loaded = getOrLoadReleases(reporter);
        // With those which a check found meanwhile
        kept = lookup != null ? getKeptReleasesOf(lookup) : List.of();
        return !kept.isEmpty() ? kept : loaded != null ? List.of(loaded) : List.of();
    }

    /**
     * Returns the URL of the asset of the latest release which GitHub serves without its API, at
     * {@code releases/latest/download/<asset>}, when the GitHub API gave no releases, as when its rate limit is
     * reached, or a proxy lets only GitHub through (#2834). It serves the asset of that name in the latest release,
     * the newest which is neither a draft nor a prerelease, and so only for a lookup of the releases that aren't
     * prereleases, whose asset pattern has no {@code *} and is the name of the asset, as for an asset whose name has no
     * version. The URL is returned only if GitHub answers it, without the token, which the GitHub API alone gets.
     *
     * @param releaseMatcher the filter of the releases of the lookup which gave no URL.
     * @param assetMatcher   the filter of the assets of the lookup which gave no URL.
     * @param reporter       an object to report progress or status messages.
     * @return the URL of the asset, or null if the GitHub API gave releases, the lookup can't use the latest release,
     * or GitHub doesn't answer the URL, as when the latest release has no asset of that name.
     */
    public @Nullable String getLatestReleaseDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                        @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                        @NotNull Reporter reporter) {
        if (releases != null
                || !(releaseMatcher instanceof ReleaseMatcher releaseFilter) || releaseFilter.isPrerelease()
                || !(assetMatcher instanceof AssetMatcher assetFilter) || assetFilter.getAssetName() == null) {
            return null;
        }
        String assetName = assetFilter.getAssetName();
        String urlStr = webUrl + "/" + owner + "/" + repository + "/releases/latest/download/"
                + URLEncoder.encode(assetName, StandardCharsets.UTF_8).replace("+", "%20");
        reporter.checkCanceled();
        reporter.setText("> Looking for " + assetName + " in the latest release, without the GitHub API: " + urlStr);
        try {
            long start = System.nanoTime();
            HttpURLConnection conn = (HttpURLConnection) URI.create(urlStr).toURL().openConnection();
            // Asks for the headers only: the download gets the asset. GitHub redirects to the asset, and a redirect
            // keeps the method
            conn.setRequestMethod("HEAD");
            int timeout = timeoutMillis > 0 ? timeoutMillis : LATEST_RELEASE_TIMEOUT_MILLIS;
            conn.setConnectTimeout(timeout);
            conn.setReadTimeout(timeout);
            int responseCode = conn.getResponseCode();
            conn.disconnect();
            LOGGER.debug("GitHub request HEAD {}: HTTP {} in {} ms", urlStr, responseCode,
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
            if (responseCode == HttpURLConnection.HTTP_OK) {
                source = "the latest release on GitHub, without the GitHub API, which gave no releases";
                reporter.setText("Asset found " + urlStr);
                return urlStr;
            }
            reporter.setText("No asset " + assetName + " in the latest release (HTTP " + responseCode + ")");
        } catch (IOException | IllegalArgumentException e) {
            reporter.setText("Cannot look for " + assetName + " in the latest release: " + e.getMessage());
        }
        return null;
    }

    @NotNull ReleasesResponse fetchReleasesForAudit(@NotNull Reporter reporter) {
        JsonArray kept = releases;
        if (kept != null) {
            return new ReleasesResponse(kept, null, null, List.of());
        }
        long load = loads.incrementAndGet();
        FetchResult fetched = fetchReleasesJsonLocal(reporter);
        if (fetched.json() == null) {
            return new ReleasesResponse(null,
                    fetched.errorStatus() != null ? fetched.errorStatus() : LookupStatus.NETWORK_ERROR,
                    fetched.errorMessage(),
                    fetched.failureReasons());
        }
        try {
            JsonElement parsed = JsonParser.parseString(fetched.json());
            if (!parsed.isJsonArray()) {
                return new ReleasesResponse(null, LookupStatus.PARSE_ERROR,
                        "Expected JSON array from GitHub releases API", fetched.failureReasons());
            }
            return new ReleasesResponse(keepLoaded(load, parsed.getAsJsonArray()), null, null, List.of());
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            return new ReleasesResponse(null, LookupStatus.PARSE_ERROR,
                    e.getClass().getSimpleName() + ": " + e.getMessage(), fetched.failureReasons());
        }
    }

    /**
     * Finds the asset which matches the given filters in the first of the given releases in whose latest release of
     * the channel of the filters it is, as {@link #findMatchingAsset} finds it.
     *
     * @param newestFirst    the releases, the newest first.
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param assetMatcher   the filter to select the desired asset within the release
     * @return what found the asset, with its URL, or null if none of the releases has it.
     */
    private static @Nullable LookupResult findFirstMatchingAsset(@NotNull List<JsonArray> newestFirst,
                                                                 @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                                 @NotNull Function<JsonObject, Boolean> assetMatcher) {
        for (JsonArray releases : newestFirst) {
            LookupResult result = findMatchingAsset(releases, releaseMatcher, assetMatcher);
            if (result.status() == LookupStatus.FOUND && result.downloadUrl() != null) {
                return result;
            }
        }
        return null;
    }

    static @NotNull LookupResult findMatchingAsset(@NotNull JsonArray releases,
                                                   @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                   @NotNull Function<JsonObject, Boolean> assetMatcher) {
        for (JsonElement releaseElem : releases) {
            if (!releaseElem.isJsonObject()) {
                return new LookupResult(LookupStatus.PARSE_ERROR, null, null, null, null,
                        "Malformed release entry in GitHub releases JSON", List.of());
            }
            JsonObject release = releaseElem.getAsJsonObject();
            if (!releaseMatcher.apply(release)) {
                continue;
            }
            String releaseTag = JSONUtils.getString(release, "tag_name");
            String publishedAt = JSONUtils.getString(release, "published_at");
            JsonElement assetsElem = release.get("assets");
            if (assetsElem != null && !assetsElem.isJsonNull()) {
                if (!assetsElem.isJsonArray()) {
                    return new LookupResult(LookupStatus.PARSE_ERROR, null, null, releaseTag, publishedAt,
                            "Malformed assets field in release " + (releaseTag != null ? releaseTag : "<unknown>"),
                            List.of());
                }
                for (JsonElement assetElem : assetsElem.getAsJsonArray()) {
                    if (!assetElem.isJsonObject()) {
                        return new LookupResult(LookupStatus.PARSE_ERROR, null, null, releaseTag, publishedAt,
                                "Malformed asset entry in release " + (releaseTag != null ? releaseTag : "<unknown>"),
                                List.of());
                    }
                    JsonObject asset = assetElem.getAsJsonObject();
                    JsonElement nameElem = asset.get("name");
                    if (nameElem == null || !nameElem.isJsonPrimitive()) {
                        return new LookupResult(LookupStatus.PARSE_ERROR, null, null, releaseTag, publishedAt,
                                "Malformed asset entry in release " + (releaseTag != null ? releaseTag : "<unknown>"),
                                List.of());
                    }
                    if (assetMatcher.apply(asset)) {
                        String assetName = JSONUtils.getString(asset, "name");
                        String downloadUrl = JSONUtils.getString(asset, "browser_download_url");
                        return new LookupResult(LookupStatus.FOUND, downloadUrl, assetName, releaseTag,
                                publishedAt, null, List.of());
                    }
                }
            }
            return new LookupResult(LookupStatus.ASSET_NOT_FOUND, null, null, releaseTag, publishedAt,
                    "No matching asset in release " + (releaseTag != null ? releaseTag : "<unknown>"), List.of());
        }
        return new LookupResult(LookupStatus.NO_MATCHING_RELEASE, null, null, null, null,
                "No matching release found in the latest 100 releases", List.of());
    }

    static @Nullable Integer countReleasesBehind(@Nullable JsonArray releases,
                                                 @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                 @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                 @NotNull String targetTag) {
        if (releases == null) {
            return null;
        }
        int compatibleNewer = 0;
        for (JsonElement releaseElem : releases) {
            if (!releaseElem.isJsonObject()) {
                return null;
            }
            JsonObject release = releaseElem.getAsJsonObject();
            if (!releaseMatcher.apply(release)) {
                continue;
            }
            String tag = JSONUtils.getString(release, "tag_name");
            if (tag == null) {
                return null;
            }
            JsonElement assetsElem = release.get("assets");
            if (assetsElem != null && !assetsElem.isJsonNull() && !assetsElem.isJsonArray()) {
                return null;
            }
            if (targetTag.equals(tag)) {
                Boolean matched = hasMatchingAsset(release, assetMatcher);
                return Boolean.TRUE.equals(matched) ? compatibleNewer : null;
            }
            Boolean matched = hasMatchingAsset(release, assetMatcher);
            if (matched == null) {
                return null;
            }
            if (matched) {
                compatibleNewer++;
            }
        }
        return null;
    }

    private static @Nullable Boolean hasMatchingAsset(@NotNull JsonObject release,
                                                      @NotNull Function<JsonObject, Boolean> assetMatcher) {
        // A release with "assets": null has none, as one without the member: getAsJsonArray would throw for it
        JsonElement assets = release.get("assets");
        if (assets == null || assets.isJsonNull()) {
            return false;
        }
        if (!assets.isJsonArray()) {
            return null;
        }
        for (JsonElement assetElem : assets.getAsJsonArray()) {
            if (!assetElem.isJsonObject()) {
                return null;
            }
            JsonObject asset = assetElem.getAsJsonObject();
            if (!asset.has("name") || !asset.get("name").isJsonPrimitive()) {
                return null;
            }
            if (assetMatcher.apply(asset)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns where the releases of the last download URL come from: the GitHub API, with the token of an environment
     * variable, by its name, or of the LSP4IJ settings, or anonymously. Never the token.
     *
     * @return where the releases of the last download URL come from.
     */
    @Override
    public @NotNull String getSource() {
        return source;
    }

    /**
     * Returns cached releases or loads them from GitHub if not already loaded.
     *
     * @param reporter an object to report progress or status messages
     * @return the JSON array of releases, or null if loading failed
     * @throws Exception if an error occurs during loading
     */
    private @Nullable JsonArray getOrLoadReleases(@NotNull Reporter reporter) throws Exception {
        JsonArray kept = releases;
        if (kept != null) {
            return kept;
        }
        long load = loads.incrementAndGet();
        String json = fetchReleasesJsonLocal(reporter).json();
        if (json == null) {
            return null;
        }
        return keepLoaded(load, JsonParser.parseString(json).getAsJsonArray());
    }

    /**
     * Returns the URL of the GitHub API which lists the releases of the given repository, the newest first. The API
     * lists 30 releases by default, and up to 100 with {@code per_page}: a repository which publishes many
     * prereleases, as the nightly builds of Open-MBEE/OpenSysML, can push its latest release out of the first 30, and
     * the installer then installs its fallback URL, an older version (#1961).
     *
     * @param owner      the owner of the repository.
     * @param repository the repository.
     * @return the URL which lists the releases of the repository.
     */
    static @NotNull String releasesUrl(@NotNull String owner, @NotNull String repository) {
        return releasesUrl(GITHUB_API_URL, owner, repository);
    }

    private static @NotNull String releasesUrl(@NotNull String apiUrl,
                                               @NotNull String owner,
                                               @NotNull String repository) {
        return apiUrl + "/repos/" + owner + "/" + repository + "/releases?per_page=100";
    }

    /**
     * Where a GitHub token comes from, as the console and the log name it: an environment variable, or the LSP4IJ
     * settings.
     *
     * @param name    the name which follows "the token of", as "the environment variable GITHUB_TOKEN".
     * @param subject the name at the start of a sentence, as "The environment variable GITHUB_TOKEN".
     * @param renewal what to do when GitHub refuses the token, as "Set GITHUB_TOKEN to a valid token, or unset it."
     */
    private record TokenSource(@NotNull String name, @NotNull String subject, @NotNull String renewal) {

        static final TokenSource SETTINGS = new TokenSource("the LSP4IJ settings", "The token of the LSP4IJ settings",
                "Set a valid token in " + TOKEN_SETTING + ", or remove it.");

        static @NotNull TokenSource variable(@NotNull String variable) {
            return new TokenSource("the environment variable " + variable, "The environment variable " + variable,
                    "Set " + variable + " to a valid token, or unset it.");
        }
    }

    /**
     * A GitHub token, and where it comes from. Its string doesn't show the token.
     *
     * @param source where the token comes from.
     * @param value  the token.
     */
    private record Token(@NotNull TokenSource source, @NotNull String value) {

        @Override
        public @NotNull String toString() {
            return "Token[" + source.name() + "]";
        }
    }

    /**
     * Returns the GitHub token of the first of these which has one: the environment variables of
     * {@link #TOKEN_VARIABLES}, and the LSP4IJ settings. The token is without the spaces around it, and a blank one
     * counts as none. Returns null if there is none.
     *
     * @param reporter an object to report progress or status messages
     * @return the GitHub token, or null if there is none.
     */
    private @Nullable Token findToken(@NotNull Reporter reporter) {
        for (String variable : TOKEN_VARIABLES) {
            Token token = toToken(environment.apply(variable), TokenSource.variable(variable), reporter);
            if (token != null) {
                return token;
            }
        }
        return toToken(read(settingsToken, TokenSource.SETTINGS.name()), TokenSource.SETTINGS, reporter);
    }

    /**
     * Returns the given value as a GitHub token from the given source, without the spaces around it, or null if it's
     * null or blank. A value with a space or a control character inside, which a token doesn't have, is reported,
     * without the value, and null is returned: a line break in a header would make {@link HttpURLConnection} throw an
     * exception whose message shows it.
     */
    private static @Nullable Token toToken(@Nullable String value,
                                           @NotNull TokenSource source,
                                           @NotNull Reporter reporter) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String token = value.strip();
        if (token.chars().allMatch(c -> c > ' ' && c < 0x7F)) {
            return new Token(source, token);
        }
        reporter.setText(source.subject()
                + " has characters which a GitHub token doesn't have: LSP4IJ doesn't send it to GitHub");
        LOGGER.warn("{} has characters which a GitHub token doesn't have: LSP4IJ doesn't send it to GitHub",
                source.subject());
        return null;
    }

    /**
     * Returns what the given source of a GitHub token gives, or null if it fails, as the Password Safe can: the
     * request is then sent without its token, as without one.
     */
    private static <T> @Nullable T read(@NotNull Supplier<T> source, @NotNull String name) {
        try {
            return source.get();
        } catch (RuntimeException e) {
            if (e instanceof ProcessCanceledException || e instanceof CancellationException) {
                throw e;
            }
            LOGGER.warn("Cannot read the GitHub token of {}", name, e);
            return null;
        }
    }

    /**
     * Fetches the raw JSON string of releases from the GitHub API.
     *
     * @param reporter an object to report progress or status messages
     * @return the JSON string of releases, or, without it, why it couldn't be loaded
     */
    private @NotNull FetchResult fetchReleasesJsonLocal(@NotNull Reporter reporter) {
        return fetchReleasesJsonLocal(reporter, timeoutMillis);
    }

    /**
     * Fetches the raw JSON string of releases from the GitHub API, with the given timeout.
     *
     * @param reporter an object to report progress or status messages
     * @param timeout  the timeout of the connection and of each read, in milliseconds, or 0 for none.
     * @return the JSON string of releases, or, without it, why it couldn't be loaded
     */
    private @NotNull FetchResult fetchReleasesJsonLocal(@NotNull Reporter reporter, int timeout) {
        String urlStr = releasesUrl(apiUrl, owner, repository);
        // Read at each request, after the IDE has loaded the environment of the login shell
        Token token = findToken(reporter);
        reporter.setText("> Loading GitHub releases: " + urlStr
                + (token != null ? " (with the token of " + token.source().name() + ")" : ""));
        // The messages which explain why the releases can't be loaded, reported only if they can't (#2188)
        List<String> failureReasons = new ArrayList<>();
        LookupStatus errorStatus = null;
        String auditErrorMessage = null;

        try {
            URL url = URI.create(urlStr).toURL();
            long start = System.nanoTime();
            HttpURLConnection conn = get(url, token, timeout);
            int responseCode = conn.getResponseCode();
            Token refusedToken = null;
            int refusedCode = 0;
            LookupStatus refusedStatus = null;
            if (token != null && isRefused(conn, responseCode)) {
                logRequest(url, token, conn, responseCode, start);
                refusedStatus = classifyHttpError(conn, responseCode, token);
                // The releases of a public repository don't need a token: one which GitHub refuses, as an expired
                // one, or whose rate limit is reached, doesn't keep them from installing. A request is tried again
                // once, and only when it had a token
                String refused = getErrorMessage(conn, responseCode, token);
                if (refused == null) {
                    refused = "GitHub API refused the token of " + token.source().name()
                            + " (HTTP " + responseCode + ").";
                }
                reporter.setText("Error while loading GitHub releases: ",
                        new GitHubApiError(refused + " Trying again without the token."));
                failureReasons.add(refused);
                LOGGER.warn("GitHub releases of {}/{}: {}", owner, repository, refused);
                LOGGER.info("GitHub releases of {}/{}: trying again anonymously, since GitHub refused the token of {}",
                        owner, repository, token.source().name());
                conn.disconnect();
                refusedToken = token;
                refusedCode = responseCode;
                token = null;
                start = System.nanoTime();
                conn = get(url, null, timeout);
                responseCode = conn.getResponseCode();
            }
            if (responseCode != 200) {
                logRequest(url, token, conn, responseCode, start);
                errorStatus = classifyRetryHttpError(conn, responseCode, token, refusedToken, refusedCode, refusedStatus);
                String error = getErrorMessage(conn, responseCode, token);
                if (error != null) {
                    // A 404 without the token after one with it isn't reported: the message of the first says more
                    if (refusedCode != HttpURLConnection.HTTP_NOT_FOUND
                            || responseCode != HttpURLConnection.HTTP_NOT_FOUND) {
                        failureReasons.add(error);
                    }
                    auditErrorMessage = String.join(" ", failureReasons);
                    if (auditErrorMessage.isBlank()) {
                        auditErrorMessage = error;
                    }
                    throw new GitHubApiError(error);
                }
                auditErrorMessage = refusedToken != null
                        ? String.join(" ", failureReasons) + " Anonymous retry returned HTTP " + responseCode + "."
                        : "GitHub API returned HTTP " + responseCode;
                throw new RuntimeException("GitHub API returned HTTP " + responseCode);
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                logRequest(url, token, conn, responseCode, start);
                source = "the GitHub API, " + (token != null
                        ? "with the token of " + token.source().name()
                        : "anonymously" + (refusedToken != null
                        ? ", since GitHub refused the token of " + refusedToken.source().name()
                        : ""));
                return new FetchResult(sb.toString(), null, null, List.of());
            }
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            if (errorStatus == null) {
                // Before GitHub answered: the network, or a request which can't be made, as for a repository whose
                // name has a space
                errorStatus = e instanceof IOException ? LookupStatus.NETWORK_ERROR : LookupStatus.PERMANENT_ERROR;
            }
            if (auditErrorMessage == null) {
                auditErrorMessage = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            reporter.setText("Error while loading GitHub releases: ", e);
            if (e instanceof GitHubApiError) {
                LOGGER.warn("Cannot load the GitHub releases of {}/{}: {}", owner, repository, e.getMessage());
            } else {
                LOGGER.warn("Cannot load the GitHub releases of {}/{}", owner, repository, e);
            }
            failureReasons.forEach(reporter::addFailureReason);
        }
        return new FetchResult(null, errorStatus, auditErrorMessage, List.copyOf(failureReasons));
    }

    private static @NotNull LookupStatus classifyRetryHttpError(@NotNull HttpURLConnection conn,
                                                                int responseCode,
                                                                @Nullable Token token,
                                                                @Nullable Token refusedToken,
                                                                int refusedCode,
                                                                @Nullable LookupStatus refusedStatus) {
        LookupStatus status = classifyHttpError(conn, responseCode, token);
        if (refusedToken != null && responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
            if (refusedStatus == LookupStatus.RATE_LIMITED) {
                return LookupStatus.RATE_LIMITED;
            }
            if (refusedCode == HttpURLConnection.HTTP_NOT_FOUND) {
                return LookupStatus.NOT_FOUND;
            }
            return LookupStatus.AUTH_ERROR;
        }
        return status;
    }

    private static @NotNull LookupStatus classifyHttpError(@NotNull HttpURLConnection conn,
                                                           int responseCode,
                                                           @Nullable Token token) {
        if (responseCode == HttpURLConnection.HTTP_FORBIDDEN || responseCode == 429) {
            boolean exhausted = "0".equals(conn.getHeaderField("X-RateLimit-Remaining"));
            String retryAfter = conn.getHeaderField("Retry-After");
            if (exhausted || retryAfter != null) {
                return LookupStatus.RATE_LIMITED;
            }
            if (token != null && (conn.getHeaderField("X-GitHub-SSO") != null
                    || !parsePermissions(conn.getHeaderField("X-Accepted-GitHub-Permissions")).isEmpty())) {
                return LookupStatus.AUTH_ERROR;
            }
        }
        if (responseCode == HttpURLConnection.HTTP_UNAUTHORIZED) {
            return LookupStatus.AUTH_ERROR;
        }
        if (responseCode == HttpURLConnection.HTTP_NOT_FOUND) {
            return LookupStatus.NOT_FOUND;
        }
        return isPermanentHttpError(responseCode) ? LookupStatus.PERMANENT_ERROR : LookupStatus.HTTP_ERROR;
    }

    /**
     * Returns true for an HTTP error which the same request would get again later: a 4xx, except 403, which a secondary
     * rate limit of GitHub answers without saying so, 408 and 429.
     */
    static boolean isPermanentHttpError(int responseCode) {
        return responseCode >= 400 && responseCode < 500
                && responseCode != HttpURLConnection.HTTP_FORBIDDEN
                && responseCode != HttpURLConnection.HTTP_CLIENT_TIMEOUT
                && responseCode != 429;
    }

    /**
     * Logs, for Debug Log Settings, the given request to the GitHub API: its URL, whether it had a token, by where it
     * comes from, its HTTP status, its rate limit and how long it took. Never the token.
     */
    private static void logRequest(@NotNull URL url,
                                   @Nullable Token token,
                                   @NotNull HttpURLConnection conn,
                                   int responseCode,
                                   long start) {
        if (!LOGGER.isDebugEnabled()) {
            return;
        }
        String remaining = conn.getHeaderField("X-RateLimit-Remaining");
        String limit = conn.getHeaderField("X-RateLimit-Limit");
        LOGGER.debug("GitHub API request {} {}: HTTP {} in {} ms{}",
                url,
                token != null ? "with the token of " + token.source().name() : "anonymously",
                responseCode,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start),
                remaining != null && limit != null
                        ? ", X-RateLimit-Remaining " + remaining + " of X-RateLimit-Limit " + limit
                        : "");
    }

    /**
     * Returns a GET request to the given URL of the GitHub API, with the given token, if any.
     *
     * @param url   the URL of the GitHub API.
     * @param token the GitHub token, or null.
     * @return the connection of the request.
     * @throws IOException if the connection can't be opened.
     */
    private static @NotNull HttpURLConnection get(@NotNull URL url, @Nullable Token token, int timeoutMillis) throws IOException {
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        if (timeoutMillis > 0) {
            conn.setConnectTimeout(timeoutMillis);
            conn.setReadTimeout(timeoutMillis);
        }
        if (token != null) {
            // HttpURLConnection follows the redirects, and drops the header on a redirect to another host, port or
            // protocol: the token goes to the GitHub API only
            conn.setRequestProperty("Authorization", "Bearer " + token.value());
        }
        return conn;
    }

    /**
     * Returns true if the GitHub API refused the token of a request with the given response: a 401, as for an expired
     * token, a 404, as for a token which can't read the repository, or a 403 or 429, as for a token that single
     * sign-on doesn't authorize, which lacks permissions, or whose rate limit is reached. A secondary rate limit,
     * whose {@code Retry-After} asks to wait before the next request, isn't.
     *
     * @param conn         the connection, with the response of the GitHub API.
     * @param responseCode the HTTP status code of the response.
     * @return true if the GitHub API refused the token.
     */
    private static boolean isRefused(@NotNull HttpURLConnection conn, int responseCode) {
        return switch (responseCode) {
            case HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_NOT_FOUND -> true;
            case HttpURLConnection.HTTP_FORBIDDEN, 429 -> conn.getHeaderField("Retry-After") == null
                    || "0".equals(conn.getHeaderField("X-RateLimit-Remaining"));
            default -> false;
        };
    }

    /**
     * Returns the message which explains the given error of the GitHub API when it's the rate limit, a token that
     * GitHub refused, or a repository that it didn't find, and null otherwise. The message never shows the token.
     *
     * @param conn         the connection, with the response of the GitHub API.
     * @param responseCode the HTTP status code of the response.
     * @param token        the GitHub token of the request, or null.
     * @return the message which explains the error, or null.
     */
    private @Nullable String getErrorMessage(@NotNull HttpURLConnection conn,
                                             int responseCode,
                                             @Nullable Token token) {
        if (responseCode == HttpURLConnection.HTTP_UNAUTHORIZED && token != null) {
            return "GitHub API refused the token of " + token.source().name()
                    + " (HTTP 401): the token is invalid or has expired. " + token.source().renewal();
        }
        if (responseCode == HttpURLConnection.HTTP_FORBIDDEN || responseCode == 429) {
            String rateLimit = getRateLimitMessage(conn, responseCode, token);
            if (rateLimit != null) {
                return rateLimit;
            }
        }
        if (responseCode != HttpURLConnection.HTTP_FORBIDDEN && responseCode != HttpURLConnection.HTTP_NOT_FOUND) {
            return null;
        }
        // A token which isn't authorized for an organization which enforces SAML single sign-on gets 403 or 404, and
        // X-GitHub-SSO: "required; url=<the URL which authorizes it>", or "partial-results; organizations=<ids>"
        String singleSignOn = conn.getHeaderField("X-GitHub-SSO");
        if (token != null && singleSignOn != null) {
            String url = getSingleSignOnUrl(singleSignOn, token);
            return "GitHub API refused the token of " + token.source().name() + " (HTTP "
                    + responseCode + "): the organization " + owner + " enforces SAML single sign-on, and the token "
                    + "isn't authorized for it. "
                    + (url != null ? "Authorize it at " + url + ", a link which expires after an hour."
                    : "Authorize it for " + owner + " in the settings of the token on GitHub.");
        }
        // As "contents=read", or "pull_requests=read,contents=read; issues=read,contents=read" for two sets of
        // permissions, either of which is enough
        List<List<String>> permissions = parsePermissions(conn.getHeaderField("X-Accepted-GitHub-Permissions"));
        if (responseCode == HttpURLConnection.HTTP_FORBIDDEN) {
            if (token == null || permissions.isEmpty()) {
                return null;
            }
            return "GitHub API refused the token of " + token.source().name()
                    + " (HTTP 403): the token lacks the " + formatPermissions(permissions) + ".";
        }
        // GitHub answers 404 for a private repository which the request can't read, so as not to show that it exists
        String notFound = "GitHub API returned HTTP 404: the repository " + owner + "/" + repository
                + " was not found, or it is private";
        if (token == null) {
            return notFound + ".";
        }
        return notFound + " and the token of " + token.source().name() + " can't read it."
                + (permissions.isEmpty() ? "" : " Reading it needs the " + formatPermissions(permissions) + ".");
    }

    /**
     * Returns the message which explains a 403 or 429 of the GitHub API when it's the rate limit, and null otherwise.
     * The GitHub API answers 403 or 429 at the rate limit, with {@code X-RateLimit-Remaining: 0} and the time when the
     * limit resets, in seconds since the epoch, in {@code X-RateLimit-Reset}, or, at a secondary rate limit, the
     * seconds to wait in {@code Retry-After}.
     *
     * @param conn         the connection, with the response of the GitHub API.
     * @param responseCode the HTTP status code of the response.
     * @param token        the GitHub token of the request, or null.
     * @return the message which explains the rate limit, or null.
     */
    private static @Nullable String getRateLimitMessage(@NotNull HttpURLConnection conn,
                                                        int responseCode,
                                                        @Nullable Token token) {
        boolean exhausted = "0".equals(conn.getHeaderField("X-RateLimit-Remaining"));
        String retryAfter = conn.getHeaderField("Retry-After");
        if (!exhausted && retryAfter == null) {
            return null;
        }
        StringBuilder message = new StringBuilder("GitHub API rate limit reached");
        if (token != null) {
            message.append(" for the token of ").append(token.source().name());
        }
        String limit = conn.getHeaderField("X-RateLimit-Limit");
        if (exhausted && limit != null) {
            message.append(": ").append(limit).append(" requests an hour");
        }
        message.append(" (HTTP ").append(responseCode).append(").");
        Long reset = exhausted ? parseLong(conn.getHeaderField("X-RateLimit-Reset")) : null;
        Long seconds = parseLong(retryAfter);
        if (reset != null) {
            message.append(" It resets at ").append(formatLocalTime(Instant.ofEpochSecond(reset))).append('.');
        } else if (seconds != null) {
            message.append(" Try again in ").append(seconds).append(" seconds, at ")
                    .append(formatLocalTime(Instant.now().plusSeconds(seconds))).append('.');
        }
        if (token == null) {
            message.append(" A GitHub token in ").append(TOKEN_SETTING)
                    .append(", or in the environment variable GITHUB_TOKEN of the IDE, raises the")
                    .append(exhausted ? " limit to 5,000 requests an hour." : " limit.");
        }
        return message.toString();
    }

    /**
     * Returns the URL of the given {@code X-GitHub-SSO} header, which authorizes the token for the organization, or
     * null if it has none, or one which isn't an https URL of the characters of a URL. The URL identifies the
     * authorization request, not the token; one which has the token isn't returned.
     */
    private static @Nullable String getSingleSignOnUrl(@NotNull String singleSignOn, @NotNull Token token) {
        for (String part : singleSignOn.split(";")) {
            String url = part.strip();
            if (url.startsWith("url=")) {
                url = url.substring("url=".length());
                return url.startsWith("https://") && URL_CHARACTERS.matcher(url).matches()
                        && !url.contains(token.value()) ? url : null;
            }
        }
        return null;
    }

    /**
     * Returns the sets of permissions of the given {@code X-Accepted-GitHub-Permissions} header, any of which is
     * enough, or an empty list if there is no header, or one which isn't made of permissions such as
     * {@code contents=read}.
     */
    private static @NotNull List<List<String>> parsePermissions(@Nullable String header) {
        if (header == null) {
            return List.of();
        }
        List<List<String>> sets = Arrays.stream(header.split(";"))
                .map(set -> Arrays.stream(set.split(","))
                        .map(String::strip)
                        .filter(permission -> !permission.isEmpty())
                        .toList())
                .filter(set -> !set.isEmpty())
                .toList();
        boolean valid = sets.stream()
                .flatMap(List::stream)
                .allMatch(permission -> PERMISSION.matcher(permission).matches());
        return valid ? sets : List.of();
    }

    /**
     * Returns the given sets of permissions, as {@code permission contents=read}, or
     * {@code permissions pull_requests=read and contents=read, or issues=read and contents=read}.
     */
    private static @NotNull String formatPermissions(@NotNull List<List<String>> sets) {
        boolean many = sets.size() > 1 || sets.get(0).size() > 1;
        return (many ? "permissions " : "permission ") + sets.stream()
                .map(set -> String.join(" and ", set))
                .collect(Collectors.joining(", or "));
    }

    private static @Nullable Long parseLong(@Nullable String value) {
        try {
            return value != null ? Long.parseLong(value.trim()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static @NotNull String formatLocalTime(@NotNull Instant instant) {
        return TIME_FORMATTER.withZone(ZoneId.systemDefault()).format(instant) + " (local time)";
    }

    /**
     * An error of the GitHub API whose message says what happened and what to do. The console shows the message
     * without a stack trace, which wouldn't help.
     */
    private static class GitHubApiError extends Exception {

        GitHubApiError(@NotNull String message) {
            super(message, null, false, false);
        }

        @Override
        public @NotNull String toString() {
            return getMessage();
        }
    }

}
