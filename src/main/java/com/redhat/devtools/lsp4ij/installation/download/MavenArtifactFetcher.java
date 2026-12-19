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
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/**
 * Utility class to fetch the download URL of a Maven artifact from Maven Central.
 */
public class MavenArtifactFetcher implements AssetFetcher {

    private static final Logger LOGGER = LoggerFactory.getLogger(MavenArtifactFetcher.class);

    private static final String DEFAULT_SEARCH_BASE_URL = "https://search.maven.org";
    private static final String DEFAULT_REPO_BASE_URL = "https://repo1.maven.org/maven2";

    private final @NotNull String groupId;
    private final @NotNull String artifactId;
    private final @NotNull String searchBaseUrl;
    private final @NotNull String repoBaseUrl;
    private final int timeoutMillis;
    private @Nullable JsonArray docs;
    private boolean docsFetchAttempted;
    private @Nullable LookupStatus lastFetchStatus;
    private @Nullable String lastFetchError;

    /**
     * Status of a structured Maven Central lookup for auditing.
     */
    @ApiStatus.Internal
    public enum LookupStatus {
        FOUND,
        NOT_FOUND,
        HTTP_ERROR,
        NETWORK_ERROR
    }

    /**
     * Structured result of a Maven Central lookup for auditing.
     */
    @ApiStatus.Internal
    public record LookupResult(@NotNull LookupStatus status,
                               @Nullable String version,
                               @Nullable String downloadUrl,
                               @Nullable String errorMessage) {
    }

    public MavenArtifactFetcher(@NotNull String groupId, @NotNull String artifactId) {
        this(groupId, artifactId, DEFAULT_SEARCH_BASE_URL, DEFAULT_REPO_BASE_URL, 0);
    }

    @ApiStatus.Internal
    public MavenArtifactFetcher(@NotNull String groupId,
                                @NotNull String artifactId,
                                @NotNull String searchBaseUrl,
                                @NotNull String repoBaseUrl,
                                int timeoutMillis) {
        this.groupId = groupId;
        this.artifactId = artifactId;
        this.searchBaseUrl = searchBaseUrl;
        this.repoBaseUrl = repoBaseUrl;
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * Finds the download URL for an asset in the latest release matching the given release filter
     * and asset filter.
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not)
     * @param docMatcher     the filter to select the desired asset within the release
     * @param reporter       an object to report progress or status messages
     * @return the download URL of the matching asset, or null if none found
     */
    @Override
    public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                           @NotNull Function<JsonObject, Boolean> docMatcher,
                                           @NotNull Reporter reporter) {
        try {
            JsonArray docs = getOrLoadDocs(reporter);
            if (docs == null) {
                return null;
            }
            reporter.setText("> Searching Maven artifact to download....");
            for (JsonElement docElem : docs) {
                JsonObject doc = docElem.getAsJsonObject();
                if (docMatcher.apply(doc)) {
                    String version = doc.get("latestVersion").getAsString();
                    String url = buildArtifactUrl(version);
                    reporter.setText("Artifact found " + url);
                    return url;
                }
            }
            reporter.setText("No matching artifact found....");
        } catch (Exception e) {
            reporter.setText("Error while searching Maven artifacts: ", e);
            LOGGER.warn("Cannot find the Maven artifact {}:{}", groupId, artifactId, e);
        }
        return null;
    }

    /**
     * Performs a structured lookup of the latest Maven artifact version, reusing the same
     * Maven Central query and URL construction logic as {@link #getDownloadUrl}.
     *
     * @param reporter an object to report progress or status messages
     * @return the structured lookup result
     */
    @ApiStatus.Internal
    public @NotNull LookupResult auditLookup(@NotNull Reporter reporter) {
        try {
            if (!docsFetchAttempted) {
                try {
                    getOrLoadDocs(reporter);
                    docsFetchAttempted = true;
                } catch (CancellationException e) {
                    throw e;
                } catch (Exception e) {
                    docsFetchAttempted = true;
                    if (lastFetchStatus == null) {
                        lastFetchStatus = LookupStatus.NETWORK_ERROR;
                    }
                    if (lastFetchError == null) {
                        lastFetchError = e.getMessage();
                    }
                    return new LookupResult(lastFetchStatus, null, null, lastFetchError);
                }
            }
            JsonArray loadedDocs = docs;
            if (loadedDocs == null) {
                LookupStatus status = lastFetchStatus != null ? lastFetchStatus : LookupStatus.NETWORK_ERROR;
                return new LookupResult(status, null, null, lastFetchError);
            }
            for (JsonElement docElem : loadedDocs) {
                JsonObject doc = docElem.getAsJsonObject();
                if (doc.has("latestVersion") && !doc.get("latestVersion").isJsonNull()) {
                    String version = doc.get("latestVersion").getAsString();
                    return new LookupResult(LookupStatus.FOUND, version, buildArtifactUrl(version), null);
                }
            }
            return new LookupResult(LookupStatus.NOT_FOUND, null, null,
                    "No matching artifact found for " + groupId + ":" + artifactId);
        } catch (Exception e) {
            return new LookupResult(LookupStatus.NETWORK_ERROR, null, null, e.getMessage());
        }
    }

    private @NotNull String buildArtifactUrl(@NotNull String version) {
        String groupPath = groupId.replace('.', '/');
        return repoBaseUrl + "/" + groupPath + "/" + artifactId + "/" + version + "/" +
                artifactId + "-" + version + ".jar";
    }

    @Override
    public @NotNull String getSource() {
        return "Maven Central";
    }

    private @Nullable JsonArray getOrLoadDocs(@NotNull Reporter reporter) throws Exception {
        if (docs != null) {
            return docs;
        }
        String json = fetchDocsFromMavenCentral(reporter);
        if (json == null) {
            return null;
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        return docs = root.getAsJsonObject("response").getAsJsonArray("docs");
    }

    private @Nullable String fetchDocsFromMavenCentral(@NotNull Reporter reporter) {
        lastFetchStatus = null;
        lastFetchError = null;
        String query = String.format("g:\"%s\" AND a:\"%s\"", groupId, artifactId);
        String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String urlStr = searchBaseUrl + "/solrsearch/select?q=" + encodedQuery + "&rows=20&wt=json";
        reporter.setText("> Loading Maven docs: " + urlStr);

        try {
            URL url = URI.create(urlStr).toURL();
            HttpURLConnection conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod("GET");
            if (timeoutMillis > 0) {
                conn.setConnectTimeout(timeoutMillis);
                conn.setReadTimeout(timeoutMillis);
            }
            int responseCode = conn.getResponseCode();
            if (responseCode != 200) {
                lastFetchStatus = LookupStatus.HTTP_ERROR;
                lastFetchError = "Maven Central API returned HTTP " + responseCode;
                throw new RuntimeException(lastFetchError);
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return sb.toString();
            }
        } catch (Exception e) {
            if (lastFetchStatus == null) {
                lastFetchStatus = LookupStatus.NETWORK_ERROR;
            }
            if (lastFetchError == null) {
                lastFetchError = e.getMessage();
            }
            reporter.setText("Error while loading Maven docs: ", e);
            LOGGER.warn("Cannot search Maven Central for the artifact {}:{}", groupId, artifactId, e);
        }
        return null;
    }
}
