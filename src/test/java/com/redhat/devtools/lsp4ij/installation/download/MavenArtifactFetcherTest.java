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

import com.intellij.testFramework.TestApplicationManager;
import com.redhat.devtools.lsp4ij.installation.download.GitHubAssetFetcherTest.RecordingReporter;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.net.ServerSocket;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The download of a {@code maven} source is the jar of the latest release of the artifact, as its
 * {@code maven-metadata.xml} on the repository gives it, rather than as the search of Maven Central gives it, whose
 * index of camel-lsp-server stopped at 1.31.0 while the repository has 1.38.0 (#2795).
 */
public class MavenArtifactFetcherTest {

    private static final String ARTIFACT_PATH = "/maven2/com/github/camel-tooling/camel-lsp-server/";
    private static final String METADATA_PATH = ARTIFACT_PATH + "maven-metadata.xml";

    // As the repository has it for camel-lsp-server, shortened
    private static final String CAMEL_METADATA = """
            <?xml version="1.0" encoding="UTF-8"?>
            <metadata>
              <groupId>com.github.camel-tooling</groupId>
              <artifactId>camel-lsp-server</artifactId>
              <versioning>
                <latest>1.38.0</latest>
                <release>1.38.0</release>
                <versions>
                  <version>1.0.0</version>
                  <version>1.31.0</version>
                  <version>1.37.0</version>
                  <version>1.38.0</version>
                </versions>
                <lastUpdated>20261201232520</lastUpdated>
              </versioning>
            </metadata>
            """;

    private LocalHttpServer repository;

    @BeforeClass
    public static void initPlatform() {
        // HttpRequests takes the proxy settings of the IDE
        TestApplicationManager.getInstance();
    }

    @Before
    public void startRepository() throws Exception {
        repository = new LocalHttpServer();
    }

    @After
    public void stopRepository() {
        repository.close();
    }

    @Test
    public void testTheDownloadIsTheJarOfTheReleaseOfTheMetadata() {
        repository.answer(ARTIFACT_PATH + "maven-metadata.xml", Response.ok(CAMEL_METADATA));

        String downloadUrl = fetcher().getDownloadUrl(release -> true, doc -> true, new RecordingReporter());

        assertEquals(repository.url() + ARTIFACT_PATH + "1.38.0/camel-lsp-server-1.38.0.jar", downloadUrl);
    }

    @Test
    public void testWithoutMetadataTheDownloadTakesItsUrl() {
        // No metadata, as the repository answers for an artifact which it doesn't have: the download takes its url
        var reporter = new RecordingReporter();

        assertNull(fetcher().getDownloadUrl(release -> true, doc -> true, reporter));
        assertTrue(reporter.output().contains("Error while loading Maven metadata"), reporter.output());
    }

    @Test
    public void testTheMatcherOfTheArtifactGetsItsCoordinatesAndItsRelease() {
        repository.answer(ARTIFACT_PATH + "maven-metadata.xml", Response.ok(CAMEL_METADATA));

        String downloadUrl = fetcher().getDownloadUrl(release -> true,
                doc -> doc.get("g").getAsString().equals("com.github.camel-tooling")
                        && doc.get("a").getAsString().equals("camel-lsp-server")
                        && doc.get("latestVersion").getAsString().equals("1.38.0"),
                new RecordingReporter());

        assertEquals(repository.url() + ARTIFACT_PATH + "1.38.0/camel-lsp-server-1.38.0.jar", downloadUrl);
    }

    @Test
    public void testWithoutReleaseTheLatestReleaseIsTheLastVersionWhichIsntASnapshot() throws Exception {
        assertEquals("1.1.0", MavenArtifactFetcher.releaseOf("""
                <metadata>
                  <versioning>
                    <versions>
                      <version>1.0.0</version>
                      <version>1.1.0</version>
                      <version>1.2.0-SNAPSHOT</version>
                    </versions>
                  </versioning>
                </metadata>
                """));
    }

    @Test
    public void testTheReleaseOfMetadataWithANamespace() throws Exception {
        assertEquals("2.0.0", MavenArtifactFetcher.releaseOf("""
                <metadata xmlns="http://maven.apache.org/METADATA/1.1.0" modelVersion="1.1.0">
                  <versioning>
                    <release>2.0.0</release>
                  </versioning>
                </metadata>
                """));
    }

    @Test
    public void testMetadataWithoutAReleaseHasNone() throws Exception {
        assertNull(MavenArtifactFetcher.releaseOf("""
                <metadata>
                  <versioning>
                    <versions>
                      <version>1.0.0-SNAPSHOT</version>
                    </versions>
                  </versioning>
                </metadata>
                """));
        assertNull(MavenArtifactFetcher.releaseOf("<metadata/>"));
    }

    @Test
    public void testTheLookupOfTheAuditFindsTheJarOfTheRelease() {
        repository.answer(METADATA_PATH, Response.ok(CAMEL_METADATA));

        var result = fetcher().lookUpLatestRelease(2_000);

        assertEquals(MavenArtifactFetcher.LookupStatus.FOUND, result.status());
        assertEquals("1.38.0", result.version());
        assertEquals(repository.url() + ARTIFACT_PATH + "1.38.0/camel-lsp-server-1.38.0.jar", result.downloadUrl());
    }

    @Test
    public void testTheLookupOfTheAuditSaysWhyThereIsNoRelease() {
        // The answer of the repository, and the status of the lookup
        Map<Response, MavenArtifactFetcher.LookupStatus> expected = new LinkedHashMap<>();
        expected.put(new Response(404, Map.of(), ""), MavenArtifactFetcher.LookupStatus.NOT_FOUND);
        expected.put(Response.ok("<metadata><versioning><versions><version>1.0-SNAPSHOT</version></versions>"
                + "</versioning></metadata>"), MavenArtifactFetcher.LookupStatus.NOT_FOUND);
        // An artifact which is gone stays gone; a repository which is busy, or which refuses for now, may answer later
        expected.put(new Response(410, Map.of(), ""), MavenArtifactFetcher.LookupStatus.PERMANENT_ERROR);
        expected.put(new Response(503, Map.of(), ""), MavenArtifactFetcher.LookupStatus.HTTP_ERROR);
        expected.put(new Response(403, Map.of(), ""), MavenArtifactFetcher.LookupStatus.HTTP_ERROR);
        expected.put(new Response(429, Map.of(), ""), MavenArtifactFetcher.LookupStatus.HTTP_ERROR);
        expected.put(Response.ok("<metadata><versioning>"), MavenArtifactFetcher.LookupStatus.PARSE_ERROR);

        expected.forEach((response, status) -> {
            repository.answer(METADATA_PATH, response);
            var result = fetcher().lookUpLatestRelease(2_000);
            assertEquals(status, result.status(), response.toString());
            assertNull(result.downloadUrl(), response.toString());
            assertNotNull(result.errorMessage(), response.toString());
        });
    }

    @Test
    public void testTheLookupOfTheAuditOfARepositoryWhichIsntThereIsANetworkError() throws Exception {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        var fetcher = new MavenArtifactFetcher("com.github.camel-tooling", "camel-lsp-server",
                "http://127.0.0.1:" + port + "/maven2/");

        var result = fetcher.lookUpLatestRelease(2_000);

        assertEquals(MavenArtifactFetcher.LookupStatus.NETWORK_ERROR, result.status());
    }

    @Test
    public void testTheLookupOfTheAuditKeepsNothing() {
        var fetcher = fetcher();
        assertEquals(MavenArtifactFetcher.LookupStatus.NOT_FOUND, fetcher.lookUpLatestRelease(2_000).status());
        repository.answer(METADATA_PATH, Response.ok(CAMEL_METADATA));

        assertEquals(MavenArtifactFetcher.LookupStatus.FOUND, fetcher.lookUpLatestRelease(2_000).status());
    }

    private MavenArtifactFetcher fetcher() {
        return new MavenArtifactFetcher("com.github.camel-tooling", "camel-lsp-server", repository.url() + "/maven2/");
    }
}
