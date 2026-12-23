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
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.util.io.HttpRequests;
import org.jdom.Element;
import org.jdom.JDOMException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.util.List;
import java.util.function.Function;

/**
 * Utility class to fetch the download URL of a Maven artifact from Maven Central.
 */
public class MavenArtifactFetcher implements AssetFetcher {

    private static final Logger LOGGER = LoggerFactory.getLogger(MavenArtifactFetcher.class);

    private static final String REPOSITORY_URL = "https://repo1.maven.org/maven2/";

    private final @NotNull String groupId;
    private final @NotNull String artifactId;
    private final @NotNull String repositoryUrl;
    private @Nullable String release;

    public MavenArtifactFetcher(@NotNull String groupId, @NotNull String artifactId) {
        this(groupId, artifactId, REPOSITORY_URL);
    }

    /**
     * For the tests: the artifact of the given repository.
     *
     * @param repositoryUrl the URL of the repository, which ends with a slash.
     */
    MavenArtifactFetcher(@NotNull String groupId, @NotNull String artifactId, @NotNull String repositoryUrl) {
        this.groupId = groupId;
        this.artifactId = artifactId;
        this.repositoryUrl = repositoryUrl;
    }

    /**
     * Finds the download URL of the jar of the latest release of the artifact, as the {@code maven-metadata.xml} of
     * the artifact on Maven Central gives it, which Maven itself reads, and which has a release once it is published.
     * Not the search of Maven Central, whose index of an artifact may miss its releases of months (#2795).
     *
     * @param releaseMatcher the filter to select the desired release (e.g. prerelease or not), which the artifact
     *                       doesn't use.
     * @param docMatcher     the filter to select the artifact, given its {@code g}, {@code a} and
     *                       {@code latestVersion}, as the search of Maven Central gives them.
     * @param reporter       an object to report progress or status messages
     * @return the download URL of the matching artifact, or null if none found, as when the metadata can't be read:
     * the download then takes its {@code url}.
     */
    @Override
    public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                           @NotNull Function<JsonObject, Boolean> docMatcher,
                                           @NotNull Reporter reporter) {
        String version = getOrLoadRelease(reporter);
        if (version == null) {
            return null;
        }
        reporter.setText("> Searching Maven artifact to download....");
        var doc = new JsonObject();
        doc.addProperty("g", groupId);
        doc.addProperty("a", artifactId);
        doc.addProperty("latestVersion", version);
        if (docMatcher.apply(doc)) {
            String url = getJarUrl(version);
            reporter.setText("Artifact found " + url);
            return url;
        }
        reporter.setText("No matching artifact found....");
        return null;
    }

    @Override
    public @NotNull String getSource() {
        return "Maven Central";
    }

    private @NotNull String getArtifactUrl() {
        return repositoryUrl + groupId.replace('.', '/') + "/" + artifactId + "/";
    }

    private @NotNull String getMetadataUrl() {
        return getArtifactUrl() + "maven-metadata.xml";
    }

    private @NotNull String getJarUrl(@NotNull String version) {
        return getArtifactUrl() + version + "/" + artifactId + "-" + version + ".jar";
    }

    private @Nullable String getOrLoadRelease(@NotNull Reporter reporter) {
        if (release != null) {
            return release;
        }
        String url = getMetadataUrl();
        reporter.setText("> Loading Maven metadata: " + url);
        try {
            release = readRelease(0);
            if (release == null) {
                reporter.setText("No release in " + url);
            }
            return release;
        } catch (IOException | JDOMException e) {
            reporter.setText("Error while loading Maven metadata: ", e);
            LOGGER.warn("Cannot load the Maven metadata of the artifact {}:{}", groupId, artifactId, e);
            return null;
        }
    }

    /**
     * Reads the latest release of the artifact from its {@code maven-metadata.xml}, as {@link #getDownloadUrl} and the
     * audit of the installers' downloads both do.
     *
     * @param timeoutMillis the timeout of the connection and of the read, or 0 for those of {@link HttpRequests}.
     * @return the latest release, or null if the artifact has none.
     * @throws JDOMException if the metadata isn't XML.
     * @throws IOException   if the metadata can't be read, as {@link HttpRequests.HttpStatusException} for an HTTP error.
     */
    private @Nullable String readRelease(int timeoutMillis) throws IOException, JDOMException {
        var request = HttpRequests.request(getMetadataUrl());
        if (timeoutMillis > 0) {
            request = request.connectTimeout(timeoutMillis).readTimeout(timeoutMillis);
        }
        return releaseOf(request.readString());
    }

    /**
     * What the audit of the installers' downloads, in the tests, learns of the latest release of an artifact.
     */
    enum LookupStatus {
        FOUND,
        NOT_FOUND,
        HTTP_ERROR,
        // An HTTP error which the same request would get again, as GitHubAssetFetcher.isPermanentHttpError says
        PERMANENT_ERROR,
        PARSE_ERROR,
        NETWORK_ERROR
    }

    /**
     * The latest release of an artifact and the URL of its jar, or why the audit found none.
     */
    record LookupResult(@NotNull LookupStatus status,
                        @Nullable String version,
                        @Nullable String downloadUrl,
                        @Nullable String errorMessage) {
    }

    /**
     * For the audit of the installers' downloads, in the tests: the latest release of the artifact and the URL of its
     * jar, as {@link #getDownloadUrl} finds them, or why there is none. It keeps nothing, unlike getDownloadUrl.
     *
     * @param timeoutMillis the timeout of the connection and of the read, or 0 for those of {@link HttpRequests}.
     * @return the result of the lookup.
     */
    @NotNull LookupResult lookUpLatestRelease(int timeoutMillis) {
        String url = getMetadataUrl();
        try {
            String version = readRelease(timeoutMillis);
            return version != null
                    ? new LookupResult(LookupStatus.FOUND, version, getJarUrl(version), null)
                    : new LookupResult(LookupStatus.NOT_FOUND, null, null, "No release in " + url);
        } catch (HttpRequests.HttpStatusException e) {
            int code = e.getStatusCode();
            var status = code == 404 ? LookupStatus.NOT_FOUND
                    : GitHubAssetFetcher.isPermanentHttpError(code) ? LookupStatus.PERMANENT_ERROR
                    : LookupStatus.HTTP_ERROR;
            return new LookupResult(status, null, null, "HTTP " + e.getStatusCode() + " for " + url);
        } catch (JDOMException e) {
            return new LookupResult(LookupStatus.PARSE_ERROR, null, null,
                    "The metadata " + url + " isn't XML: " + e.getMessage());
        } catch (IOException e) {
            return new LookupResult(LookupStatus.NETWORK_ERROR, null, null,
                    e.getClass().getSimpleName() + " for " + url + ": " + e.getMessage());
        }
    }

    /**
     * Returns the latest release of the given {@code maven-metadata.xml} of an artifact: its {@code release}, or else
     * the last of its versions which isn't a snapshot, as Maven lists them in the order they were published.
     *
     * @param metadata the text of the {@code maven-metadata.xml} of an artifact.
     * @return the latest release, or null if the artifact has none.
     * @throws JDOMException if the metadata isn't XML.
     * @throws IOException   if the metadata can't be read.
     */
    static @Nullable String releaseOf(@NotNull String metadata) throws JDOMException, IOException {
        Element root = JDOMUtil.load(metadata);
        Element versioning = root.getChild("versioning", root.getNamespace());
        if (versioning == null) {
            return null;
        }
        String release = versioning.getChildTextTrim("release", root.getNamespace());
        if (release != null && !release.isEmpty()) {
            return release;
        }
        Element versions = versioning.getChild("versions", root.getNamespace());
        List<String> released = versions == null
                ? List.of()
                : versions.getChildren("version", root.getNamespace()).stream()
                .map(Element::getTextTrim)
                .filter(version -> !version.isEmpty() && !version.endsWith("-SNAPSHOT"))
                .toList();
        return released.isEmpty() ? null : released.getLast();
    }
}
