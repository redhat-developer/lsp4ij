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

    enum LookupStatus {
        FOUND,
        NOT_FOUND,
        HTTP_ERROR,
        PARSE_ERROR,
        NETWORK_ERROR
    }

    record LookupResult(@NotNull LookupStatus status,
                        @Nullable String version,
                        @Nullable String downloadUrl,
                        @Nullable String errorMessage) {
    }

    record DocsResponse(@Nullable JsonArray docs,
                         @Nullable LookupStatus errorStatus,
                         @Nullable String errorMessage) {
    }

    private record FetchResult(@Nullable String json,
                               @Nullable LookupStatus errorStatus,
                               @Nullable String errorMessage) {
    }

    public MavenArtifactFetcher(@NotNull String groupId, @NotNull String artifactId) {
        this(groupId, artifactId, DEFAULT_SEARCH_BASE_URL, DEFAULT_REPO_BASE_URL, 0);
    }

    MavenArtifactFetcher(@NotNull String groupId,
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
            LookupResult result = findMatchingDoc(docs, docMatcher);
            if (result.status() == LookupStatus.FOUND && result.downloadUrl() != null) {
                reporter.setText("Artifact found " + result.downloadUrl());
                return result.downloadUrl();
            }
            reporter.setText("No matching artifact found....");
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            reporter.setText("Error while searching Maven artifacts: ", e);
            LOGGER.warn("Cannot find the Maven artifact {}:{}", groupId, artifactId, e);
        }
        return null;
    }

    @NotNull DocsResponse fetchDocsForAudit(@NotNull Reporter reporter) {
        if (docs != null) {
            return new DocsResponse(docs, null, null);
        }
        FetchResult fetched = fetchDocsFromMavenCentralLocal(reporter);
        if (fetched.json() == null) {
            return new DocsResponse(null,
                    fetched.errorStatus() != null ? fetched.errorStatus() : LookupStatus.NETWORK_ERROR,
                    fetched.errorMessage());
        }
        try {
            JsonElement parsed = JsonParser.parseString(fetched.json());
            if (!parsed.isJsonObject()) {
                return new DocsResponse(null, LookupStatus.PARSE_ERROR,
                        "Expected JSON object from Maven Central search API");
            }
            JsonObject root = parsed.getAsJsonObject();
            JsonElement responseElem = root.get("response");
            if (responseElem == null || !responseElem.isJsonObject()) {
                return new DocsResponse(null, LookupStatus.PARSE_ERROR,
                        "Missing 'response' object in Maven Central search API JSON");
            }
            JsonElement docsElem = responseElem.getAsJsonObject().get("docs");
            if (docsElem == null || !docsElem.isJsonArray()) {
                return new DocsResponse(null, LookupStatus.PARSE_ERROR,
                        "Missing 'docs' array in Maven Central search API JSON");
            }
            JsonArray array = docsElem.getAsJsonArray();
            docs = array;
            return new DocsResponse(array, null, null);
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            return new DocsResponse(null, LookupStatus.PARSE_ERROR,
                    e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    @NotNull LookupResult findMatchingDoc(@NotNull JsonArray docs,
                                          @NotNull Function<JsonObject, Boolean> docMatcher) {
        for (JsonElement docElem : docs) {
            if (!docElem.isJsonObject()) {
                return new LookupResult(LookupStatus.PARSE_ERROR, null, null,
                        "Malformed doc entry in Maven Central search API JSON for " + groupId + ":" + artifactId);
            }
            JsonObject doc = docElem.getAsJsonObject();
            if (docMatcher.apply(doc)) {
                JsonElement versionElem = doc.get("latestVersion");
                if (versionElem == null || versionElem.isJsonNull() || !versionElem.isJsonPrimitive()) {
                    return new LookupResult(LookupStatus.PARSE_ERROR, null, null,
                            "Missing 'latestVersion' in Maven Central doc for " + groupId + ":" + artifactId);
                }
                String version = versionElem.getAsString();
                if (version.isBlank()) {
                    return new LookupResult(LookupStatus.PARSE_ERROR, null, null,
                            "Blank 'latestVersion' in Maven Central doc for " + groupId + ":" + artifactId);
                }
                return new LookupResult(LookupStatus.FOUND, version, buildArtifactUrl(version), null);
            }
        }
        return new LookupResult(LookupStatus.NOT_FOUND, null, null,
                "No matching artifact found for " + groupId + ":" + artifactId);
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
        String json = fetchDocsFromMavenCentralLocal(reporter).json();
        if (json == null) {
            return null;
        }
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        return docs = root.getAsJsonObject("response").getAsJsonArray("docs");
    }

    private @NotNull FetchResult fetchDocsFromMavenCentralLocal(@NotNull Reporter reporter) {
        String query = String.format("g:\"%s\" AND a:\"%s\"", groupId, artifactId);
        String encodedQuery = URLEncoder.encode(query, StandardCharsets.UTF_8);
        String urlStr = searchBaseUrl + "/solrsearch/select?q=" + encodedQuery + "&rows=20&wt=json";
        reporter.setText("> Loading Maven docs: " + urlStr);

        LookupStatus errorStatus = null;
        String errorMessage = null;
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
                errorStatus = LookupStatus.HTTP_ERROR;
                errorMessage = "Maven Central API returned HTTP " + responseCode;
                throw new RuntimeException(errorMessage);
            }
            try (BufferedReader br = new BufferedReader(new InputStreamReader(conn.getInputStream()))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
                return new FetchResult(sb.toString(), null, null);
            }
        } catch (CancellationException e) {
            throw e;
        } catch (Exception e) {
            if (errorStatus == null) {
                errorStatus = LookupStatus.NETWORK_ERROR;
            }
            if (errorMessage == null) {
                errorMessage = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            reporter.setText("Error while loading Maven docs: ", e);
            LOGGER.warn("Cannot search Maven Central for the artifact {}:{}", groupId, artifactId, e);
        }
        return new FetchResult(null, errorStatus, errorMessage);
    }
}
