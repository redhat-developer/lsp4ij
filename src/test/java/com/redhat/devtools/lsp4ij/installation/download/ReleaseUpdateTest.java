/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.google.gson.JsonObject;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.TestApplicationManager;
import com.intellij.util.xmlb.XmlSerializer;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext.DownloadedRelease;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTaskRegistry;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.DownloadTask;
import com.redhat.devtools.lsp4ij.installation.download.GitHubAssetFetcherTest.RecordingReporter;
import com.redhat.devtools.lsp4ij.installation.download.GitHubDownloadTaskTest.RecordingContext;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Request;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases;
import com.redhat.devtools.lsp4ij.installation.updates.InstalledReleases.Update;
import com.redhat.devtools.lsp4ij.installation.updates.ReleaseUpdateChecker;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.After;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.redhat.devtools.lsp4ij.installation.download.GitHubAssetFetcherTest.RELEASES_PATH;
import static com.redhat.devtools.lsp4ij.installation.download.GitHubAssetFetcherTest.RESET;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An installation keeps the release which its downloads installed, and the check, at most once a day, says when a
 * newer release is available, which a reinstallation then installs (#2835).
 */
public class ReleaseUpdateTest {

    private static final String GITHUB = "github:owner/repo:server.jar";
    private static final String PRERELEASE = "github:owner/repo:prerelease:server.jar";
    private static final String V1_PATH = "/download/v1.0/server.jar";
    private static final String V2_PATH = "/download/v2.0/server.jar";
    private static final long DAY = InstalledReleases.CHECK_INTERVAL_MILLIS;

    private static final String MAVEN_PATH = "/maven2/org/example/server/";
    private static final String MAVEN = "maven:org.example:server";

    private LocalHttpServer server;
    private Path outputDir;
    private String serverKey;
    // A thread for each call which a test makes in the background, rather than the common pool, which on a machine
    // with few cores, as the macOS runner of the CI, has too few threads for the calls which a test holds at once
    private ExecutorService calls;

    @BeforeClass
    public static void initPlatform() {
        TestApplicationManager.getInstance();
    }

    @Before
    public void startServer() throws Exception {
        server = new LocalHttpServer();
        outputDir = Files.createTempDirectory("lsp4ij-release-update");
        // The releases are kept for the IDE: a server of its own for each test
        serverKey = InstalledReleases.languageServerKey("test-" + UUID.randomUUID());
        calls = Executors.newCachedThreadPool();
    }

    @After
    public void stopServer() throws Exception {
        try {
            server.close();
            NioFiles.deleteRecursively(outputDir);
        } finally {
            calls.shutdownNow();
        }
    }

    /**
     * Makes the given call in the background, on a thread of its own.
     */
    private <T> @NotNull CompletableFuture<T> async(@NotNull Supplier<T> call) {
        return CompletableFuture.supplyAsync(call, calls);
    }

    @Test
    public void testADownloadOfAGitHubReleaseRecordsItsTag() {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));

        var context = new RecordingContext();
        assertTrue(createGitHubTask(null).run(context), context.output());

        assertEquals(List.of(new DownloadedRelease(GITHUB, "v1.0")), context.getDownloadedReleases());
    }

    @Test
    public void testADownloadWhichFallsBackToItsUrlRecordsNoRelease() {
        server.answer(RELEASES_PATH, GitHubAssetFetcherTest.rateLimit(403, 60, RESET));
        server.answer("/fixed/server.jar", Response.ok("fixed server"));

        var context = new RecordingContext();
        assertTrue(createGitHubTask(server.url() + "/fixed/server.jar").run(context), context.output());

        // Which release the 'url' is isn't known: nothing to compare
        assertEquals(List.of(new DownloadedRelease(GITHUB, null)), context.getDownloadedReleases());
    }

    @Test
    public void testTheCheckFindsANewerGitHubReleaseWhichAReinstallationInstalls() throws Exception {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)), Response.ok(releases("v2.0", V2_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer(V2_PATH, Response.ok("server 2"));
        var installer = createInstaller(createGitHubTask(null));
        var releases = InstalledReleases.getInstance();

        assertTrue(install(installer));
        // The installation ended before
        long installedAt = System.currentTimeMillis();
        assertEquals("server 1", Files.readString(outputDir.resolve("server.jar")));
        assertNull(releases.getUpdate(serverKey), "the run installed the latest release");
        // Not before a day
        assertEquals(List.of(), releases.claimCheck(serverKey, installedAt + DAY / 2));
        List<String> lookups = releases.claimCheck(serverKey, installedAt + DAY);
        assertEquals(List.of(GITHUB), lookups);
        // Claimed: nothing else checks it for a day
        assertEquals(List.of(), releases.claimCheck(serverKey, installedAt + DAY));

        ReleaseUpdateChecker.check(serverKey, installer, lookups, installedAt + DAY);

        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), releases.getUpdate(serverKey));
        // The reinstallation installs the release which the check found, without loading the releases again
        assertTrue(install(installer));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        assertNull(releases.getUpdate(serverKey), "the reinstallation installed the newer release");
        assertEquals(List.of(RELEASES_PATH, V1_PATH, RELEASES_PATH, V2_PATH),
                server.requests().stream().map(Request::path).toList());
    }

    @Test
    public void testTheCheckSaysNothingWhenTheGitHubApiGivesNoReleases() {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)),
                GitHubAssetFetcherTest.rateLimit(403, 60, RESET));
        server.answer(V1_PATH, Response.ok("server 1"));
        var installer = createInstaller(createGitHubTask(null));

        assertTrue(install(installer));
        check(installer);

        assertNull(InstalledReleases.getInstance().getUpdate(serverKey));
    }

    @Test
    public void testAFailedRunKeepsNoRelease() {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)));
        server.answer(V1_PATH, new Response(404, Map.of(), "Not Found"));

        assertFalse(install(createInstaller(createGitHubTask(null))));

        assertEquals(List.of(), InstalledReleases.getInstance().claimCheck(serverKey,
                System.currentTimeMillis() + DAY));
    }

    @Test
    public void testTheCheckFindsANewerMavenRelease() throws Exception {
        server.answer(MAVEN_PATH + "maven-metadata.xml", Response.ok(metadata("1.37.0")),
                Response.ok(metadata("1.38.0")));
        server.answer(MAVEN_PATH + "1.37.0/server-1.37.0.jar", Response.ok("server 1.37.0"));
        server.answer(MAVEN_PATH + "1.38.0/server-1.38.0.jar", Response.ok("server 1.38.0"));
        var fetcher = new MavenArtifactFetcher("org.example", "server", server.url() + "/maven2/");
        var installer = createInstaller(createTask(fetcher, doc -> true, doc -> true, null, "server.jar"));

        assertTrue(install(installer));
        check(installer);

        assertEquals(new Update(MAVEN, "1.37.0", "1.38.0"), InstalledReleases.getInstance().getUpdate(serverKey));
        assertTrue(install(installer));
        assertEquals("server 1.38.0", Files.readString(outputDir.resolve("server.jar")));
        assertNull(InstalledReleases.getInstance().getUpdate(serverKey));
    }

    @Test
    public void testARunWhichDownloadsNoKnownReleaseForgetsTheOneBeforeAndARunWithoutDownloadsKeepsIt() {
        var releases = InstalledReleases.getInstance();
        long now = System.currentTimeMillis();
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")), now - DAY);
        assertEquals(List.of(GITHUB), releases.claimCheck(serverKey, now));
        releases.checked(serverKey, now, Map.of(GITHUB, "v2.0"), Set.of(GITHUB));
        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), releases.getUpdate(serverKey));

        // As a run which only runs a command
        releases.installed(serverKey, List.of(), now);
        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), releases.getUpdate(serverKey));

        // As a download which fell back to its 'url'
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, null)), now);
        assertNull(releases.getUpdate(serverKey));
        assertEquals(List.of(), releases.claimCheck(serverKey, now + DAY));
    }

    @Test
    public void testTheReleasesAreSavedAndLoaded() {
        var state = new InstalledReleases.ReleasesState();
        var saved = new InstalledReleases();
        saved.loadState(state);
        saved.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")), 1000L);
        assertEquals(List.of(GITHUB), saved.claimCheck(serverKey, 1000L + DAY));
        saved.checked(serverKey, 1000L + DAY, Map.of(GITHUB, "v2.0"), Set.of(GITHUB));

        var loaded = new InstalledReleases();
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(saved.getState()),
                InstalledReleases.ReleasesState.class));

        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), loaded.getUpdate(serverKey));
        assertEquals(List.of(), loaded.claimCheck(serverKey, 1000L + DAY + DAY / 2), "checked a day after");
        assertEquals(List.of(GITHUB), loaded.claimCheck(serverKey, 1000L + 2 * DAY));
    }

    @Test
    public void testADownloadOfItsUrlOnlyRecordsNoLookup() {
        server.answer("/fixed/server.jar", Response.ok("fixed server"));

        var context = new RecordingContext();
        assertTrue(createUrlTask().run(context), context.output());

        assertEquals(List.of(new DownloadedRelease(null, null)), context.getDownloadedReleases());
    }

    @Test
    public void testAReinstallationOfAFixedUrlForgetsTheUpdate() {
        var releases = InstalledReleases.getInstance();
        long now = System.currentTimeMillis();
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")), now - DAY);
        releases.claimCheck(serverKey, now);
        releases.checked(serverKey, now, Map.of(GITHUB, "v2.0"), Set.of(GITHUB));
        server.answer("/fixed/server.jar", Response.ok("fixed server"));

        // As once the installer downloads a fixed version, as after a bad release
        assertTrue(install(createInstaller(createUrlTask())));

        assertNull(releases.getUpdate(serverKey));
        assertEquals(List.of(), releases.claimCheck(serverKey, now + 2 * DAY));
    }

    @Test
    public void testTheCheckForgetsTheReleaseOfALookupWhichTheInstallerNoLongerHas() {
        var releases = InstalledReleases.getInstance();
        long now = System.currentTimeMillis();
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")), now - 2 * DAY);
        releases.claimCheck(serverKey, now - DAY);
        releases.checked(serverKey, now - DAY, Map.of(GITHUB, "v2.0"), Set.of(GITHUB));
        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), releases.getUpdate(serverKey));

        // The installer downloads a fixed 'url' now, which the server wasn't installed with again
        List<String> lookups = releases.claimCheck(serverKey, now);
        ReleaseUpdateChecker.check(serverKey, createInstaller(createUrlTask()), lookups, now);

        assertNull(releases.getUpdate(serverKey));
        assertTrue(server.requests().isEmpty(), "a download of a fixed 'url' isn't looked up");
    }

    @Test
    public void testACheckWhichEndsAfterAnInstallationChangesNothing() {
        var releases = InstalledReleases.getInstance();
        long now = System.currentTimeMillis();
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v1.0")), now - DAY);
        assertEquals(List.of(GITHUB), releases.claimCheck(serverKey, now));
        // Installed again while the check runs, with the latest release
        releases.installed(serverKey, List.of(new DownloadedRelease(GITHUB, "v2.0")), now + 1);

        // Which found the release before
        releases.checked(serverKey, now, Map.of(GITHUB, "v1.5"), Set.of(GITHUB));

        assertNull(releases.getUpdate(serverKey), "the installation installed a newer release than the check found");
    }

    @Test
    public void testACheckWhoseLatestReleaseHasNoAssetYetKeepsTheReleasesOfTheInstallation() throws Exception {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)), Response.ok("""
                [{"tag_name": "v2.0", "prerelease": false, "assets": []}]"""));
        server.answer(V1_PATH, Response.ok("server 1"));
        var installer = createInstaller(createGitHubTask(null));

        assertTrue(install(installer));
        check(installer);

        assertNull(InstalledReleases.getInstance().getUpdate(serverKey));
        // As its assets are still being uploaded: a reinstallation installs from the releases loaded before
        assertTrue(install(installer));
        assertEquals("server 1", Files.readString(outputDir.resolve("server.jar")));
        assertEquals(List.of(RELEASES_PATH, V1_PATH, RELEASES_PATH, V1_PATH),
                server.requests().stream().map(Request::path).toList());
    }

    @Test
    public void testTheCheckKeepsTheReleasesOfTheStableAndThePrereleaseDownloadsOfARepositoryApart() throws Exception {
        server.answer(RELEASES_PATH, Response.ok(channels("v2.0-rc1", "v1.0")),
                Response.ok(channels("v2.0-rc2", "v1.0")));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer("/download/v2.0-rc1/server.jar", Response.ok("server 2 rc1"));
        server.answer("/download/v2.0-rc2/server.jar", Response.ok("server 2 rc2"));
        var installer = createChannelsInstaller();
        var releases = InstalledReleases.getInstance();

        assertTrue(install(installer));
        assertEquals("server 2 rc1", Files.readString(outputDir.resolve("next.jar")));
        long claimedAt = System.currentTimeMillis() + DAY;
        List<String> lookups = releases.claimCheck(serverKey, claimedAt);
        assertEquals(List.of(GITHUB, PRERELEASE), lookups);
        ReleaseUpdateChecker.check(serverKey, installer, lookups, claimedAt);

        // Only the prerelease is newer: the release of each download is compared with the latest of its own
        assertEquals(new Update(PRERELEASE, "v2.0-rc1", "v2.0-rc2"), releases.getUpdate(serverKey));
        assertTrue(install(installer));
        assertEquals("server 1", Files.readString(outputDir.resolve("server.jar")));
        assertEquals("server 2 rc2", Files.readString(outputDir.resolve("next.jar")));
        assertNull(releases.getUpdate(serverKey));
    }

    @Test
    public void testTheCheckOfTheReleasesOfARepositoryLeavesItsPrereleaseWhoseAssetIsntUploadedYetReinstallable()
            throws Exception {
        // The latest prerelease has no asset yet, as one whose assets are still being uploaded
        server.answer(RELEASES_PATH, Response.ok(channels("v2.0-rc1", "v1.0")), Response.ok("""
                [{"tag_name": "v2.0-rc2", "prerelease": true, "assets": []},
                 {"tag_name": "v2.0", "prerelease": false,
                  "assets": [{"name": "server.jar", "browser_download_url": "%s"}]}]"""
                .formatted(server.url() + V2_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer(V2_PATH, Response.ok("server 2"));
        server.answer("/download/v2.0-rc1/server.jar", Response.ok("server 2 rc1"));
        var installer = createChannelsInstaller();

        assertTrue(install(installer));
        check(installer);

        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), InstalledReleases.getInstance().getUpdate(serverKey));
        // The release which the check found, and the prerelease which the installation installed, which the check of
        // the prerelease didn't find a newer one of
        assertTrue(install(installer));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        assertEquals("server 2 rc1", Files.readString(outputDir.resolve("next.jar")));
        assertNull(InstalledReleases.getInstance().getUpdate(serverKey));
    }

    @Test
    public void testTheCheckOfOneAssetOfARepositoryLeavesAnotherWhichItsLatestReleaseHasntYetReinstallable()
            throws Exception {
        server.answer(RELEASES_PATH, Response.ok("""
                [{"tag_name": "v1.0", "prerelease": false,
                  "assets": [{"name": "server.jar", "browser_download_url": "%1$s/download/v1.0/server.jar"},
                             {"name": "tool.jar", "browser_download_url": "%1$s/download/v1.0/tool.jar"}]}]"""
                .formatted(server.url())), Response.ok(releases("v2.0", V2_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer(V2_PATH, Response.ok("server 2"));
        server.answer("/download/v1.0/tool.jar", Response.ok("tool 1"));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var descriptor = new ServerInstallerDescriptor("test", false, new InstallerTaskRegistry());
        var tool = createDownload(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, "tool.jar", "tool.jar", null,
                descriptor);
        var installer = createInstaller(createDownload(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, "server.jar",
                "server.jar", tool, descriptor));
        var releases = InstalledReleases.getInstance();

        assertTrue(install(installer));
        long claimedAt = System.currentTimeMillis() + DAY;
        List<String> lookups = releases.claimCheck(serverKey, claimedAt);
        assertEquals(List.of(GITHUB, "github:owner/repo:tool.jar"), lookups);
        ReleaseUpdateChecker.check(serverKey, installer, lookups, claimedAt);

        // The latest release has the asset of the server only
        assertEquals(new Update(GITHUB, "v1.0", "v2.0"), releases.getUpdate(serverKey));
        assertTrue(install(installer));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        assertEquals("tool 1", Files.readString(outputDir.resolve("tool.jar")));
        assertNull(releases.getUpdate(serverKey));
    }

    @Test
    public void testTheChecksOfTwoGlobsOfARepositoryAreApart() throws Exception {
        server.answer(RELEASES_PATH, Response.ok("""
                [{"tag_name": "v1.0", "prerelease": false,
                  "assets": [{"name": "server-1.0.jar", "browser_download_url": "%1$s/download/v1.0/server.jar"},
                             {"name": "tool-1.0.jar", "browser_download_url": "%1$s/download/v1.0/tool.jar"}]}]"""
                .formatted(server.url())), Response.ok("""
                [{"tag_name": "v2.0", "prerelease": false,
                  "assets": [{"name": "server-2.0.jar", "browser_download_url": "%s"}]}]"""
                .formatted(server.url() + V2_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer(V2_PATH, Response.ok("server 2"));
        server.answer("/download/v1.0/tool.jar", Response.ok("tool 1"));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var descriptor = new ServerInstallerDescriptor("test", false, new InstallerTaskRegistry());
        var tool = createDownload(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, "tool-*.jar", "tool.jar", null,
                descriptor);
        var installer = createInstaller(createDownload(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, "server-*.jar",
                "server.jar", tool, descriptor));
        var releases = InstalledReleases.getInstance();

        assertTrue(install(installer));
        long claimedAt = System.currentTimeMillis() + DAY;
        List<String> lookups = releases.claimCheck(serverKey, claimedAt);
        assertEquals(List.of("github:owner/repo:server-*.jar", "github:owner/repo:tool-*.jar"), lookups);
        ReleaseUpdateChecker.check(serverKey, installer, lookups, claimedAt);

        assertEquals(new Update("github:owner/repo:server-*.jar", "v1.0", "v2.0"), releases.getUpdate(serverKey));
        assertTrue(install(installer));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        assertEquals("tool 1", Files.readString(outputDir.resolve("tool.jar")));
        assertNull(releases.getUpdate(serverKey));
    }

    @Test
    public void testADownloadWhoseFiltersALookupCantNameRecordsNoLookup() {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);

        var context = new RecordingContext();
        assertTrue(createTask(fetcher, GitHubAssetFetcher.RELEASE_MATCHER,
                asset -> "server.jar".equals(asset.get("name").getAsString()), null, null).run(context),
                context.output());

        // A plugin's own filter of the asset: which other download has the same one can't be told
        assertEquals(List.of(new DownloadedRelease(null, null)), context.getDownloadedReleases());
    }

    @Test
    public void testACheckWhichEndsAfterALaterOneOfTheSameRepositorySaysWhatTheLaterOneFound() throws Exception {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)), Response.ok(releases("v2.0", V2_PATH)));
        server.answer(V2_PATH, Response.ok("server 2"));
        // Which two servers of the repository share
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");
        var hold = server.hold(RELEASES_PATH);

        // The check of one server, whose answer, of before a release, comes late
        var late = async(() -> fetcher.findLatestAsset(GitHubAssetFetcher.RELEASE_MATCHER,
                assetMatcher, new RecordingReporter()));
        hold.awaitArrival();
        var found = fetcher.findLatestAsset(GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v2.0", found != null ? found.release() : null);
        hold.release();

        found = late.get(30, TimeUnit.SECONDS);
        assertEquals("v2.0", found != null ? found.release() : null);
        // The reinstallation of either installs the release which both checks found, without loading the releases
        assertTrue(createTask(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, null, null)
                .run(new RecordingContext()));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        assertEquals(List.of(RELEASES_PATH, RELEASES_PATH, V2_PATH),
                server.requests().stream().map(Request::path).toList());
    }

    @Test
    public void testADownloadWhoseReleasesComeAfterThoseOfALaterCheckInstallsTheReleaseWhichTheCheckFound()
            throws Exception {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)), Response.ok(releases("v2.0", V2_PATH)));
        server.answer(V2_PATH, Response.ok("server 2"));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");
        var hold = server.hold(RELEASES_PATH);

        // The first installation of one server, whose releases come late
        var installation = async(() -> createTask(fetcher, GitHubAssetFetcher.RELEASE_MATCHER,
                assetMatcher, null, null).run(new RecordingContext()));
        hold.awaitArrival();
        // The check of another server of the repository
        var found = fetcher.findLatestAsset(GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v2.0", found != null ? found.release() : null);
        hold.release();

        assertTrue(installation.get(30, TimeUnit.SECONDS));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
    }

    @Test
    public void testACheckWhichEndsAfterALaterFirstLoadDoesntMakeTheReinstallationInstallAnOlderRelease()
            throws Exception {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)), Response.ok(releases("v2.0", V2_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer(V2_PATH, Response.ok("server 2"));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");
        var hold = server.hold(RELEASES_PATH);

        // The check of one server, whose answer, of before a release, comes late
        var late = async(() -> fetcher.findLatestAsset(GitHubAssetFetcher.RELEASE_MATCHER,
                assetMatcher, new RecordingReporter()));
        hold.awaitArrival();
        // The first installation of another server of the repository, which loads the releases after the release
        assertTrue(createTask(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, null, null)
                .run(new RecordingContext()));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        hold.release();
        // The check says what the next download installs: the release which the installation found
        var found = late.get(30, TimeUnit.SECONDS);
        assertEquals("v2.0", found != null ? found.release() : null);

        // The releases which the installation loaded are newer than those of the check
        assertTrue(createTask(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, null, null)
                .run(new RecordingContext()));
        assertEquals("server 2", Files.readString(outputDir.resolve("server.jar")));
        assertEquals(List.of(RELEASES_PATH, RELEASES_PATH, V2_PATH, V2_PATH),
                server.requests().stream().map(Request::path).toList());
    }

    @Test
    public void testAReinstallationInstallsWhatItsCheckFoundIfALaterLoadFoundAPrereleaseWithoutItsAssetYet()
            throws Exception {
        server.answer(RELEASES_PATH, Response.ok(channels("v2.0-rc1", "v1.0")), Response.ok("""
                [{"tag_name": "v2.0-rc2", "prerelease": true, "assets": []},
                 {"tag_name": "v1.0", "prerelease": false,
                  "assets": [{"name": "server.jar", "browser_download_url": "%s"}]}]"""
                .formatted(server.url() + V1_PATH)));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");

        // The check of the prerelease of one server, after a restart of the IDE, which loaded none
        var checked = fetcher.findLatestAsset(GitHubAssetFetcher.PRERELEASE_MATCHER, assetMatcher,
                new RecordingReporter());
        assertEquals("v2.0-rc1", checked != null ? checked.release() : null);
        // The first installation of the release of another server of the repository, once the next prerelease is
        // published, whose assets are still being uploaded
        var found = fetcher.findAsset(GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v1.0", found != null ? found.release() : null);

        // The reinstallation of the prerelease installs what its check found, rather than nothing
        found = fetcher.findAsset(GitHubAssetFetcher.PRERELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v2.0-rc1", found != null ? found.release() : null);
        assertEquals(List.of(RELEASES_PATH, RELEASES_PATH), server.requests().stream().map(Request::path).toList());
    }

    @Test
    public void testAReinstallationInstallsThePrereleaseWhichTheCheckSaidAfterALaterLoadFoundOneStillBeingUploaded()
            throws Exception {
        server.answer(RELEASES_PATH, Response.ok(channels("v2.0-rc1", "v1.0")),
                Response.ok(channels("v2.0-rc2", "v1.0")), Response.ok("""
                        [{"tag_name": "v2.0-rc3", "prerelease": true, "assets": []},
                         {"tag_name": "v1.0", "prerelease": false,
                          "assets": [{"name": "server.jar", "browser_download_url": "%s"}]}]"""
                        .formatted(server.url() + V1_PATH)));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");

        // The check of the prerelease of one server, and the first installations of two other servers of the
        // repository, which start in that order, and whose answers are held
        var checkHold = server.hold(RELEASES_PATH);
        var check = async(() -> fetcher.findLatestAsset(GitHubAssetFetcher.PRERELEASE_MATCHER,
                assetMatcher, new RecordingReporter()));
        checkHold.awaitArrival();
        var firstHold = server.hold(RELEASES_PATH);
        var first = async(() -> fetcher.findAsset(GitHubAssetFetcher.RELEASE_MATCHER,
                assetMatcher, new RecordingReporter()));
        firstHold.awaitArrival();
        var secondHold = server.hold(RELEASES_PATH);
        var second = async(() -> fetcher.findAsset(GitHubAssetFetcher.RELEASE_MATCHER,
                assetMatcher, new RecordingReporter()));
        secondHold.awaitArrival();

        // The first installation loads rc2, which the check then says
        firstHold.release();
        assertNotNull(first.get(30, TimeUnit.SECONDS));
        checkHold.release();
        var checked = check.get(30, TimeUnit.SECONDS);
        assertEquals("v2.0-rc2", checked != null ? checked.release() : null);
        // The second loads rc3, whose assets are still being uploaded
        secondHold.release();
        assertNotNull(second.get(30, TimeUnit.SECONDS));

        // The reinstallation of the prerelease installs what the check said
        var found = fetcher.findAsset(GitHubAssetFetcher.PRERELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v2.0-rc2", found != null ? found.release() : null);
    }

    @Test
    public void testAFirstLoadWhichEndsAfterALaterOneKeepsTheReleasesOfTheLaterOne() throws Exception {
        server.answer(RELEASES_PATH, Response.ok(releases("v1.0", V1_PATH)), Response.ok(releases("v2.0", V2_PATH)));
        server.answer(V1_PATH, Response.ok("server 1"));
        server.answer(V2_PATH, Response.ok("server 2"));
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");
        var hold = server.hold(RELEASES_PATH);

        // The first installations of two servers of the repository at once: the answer of the first comes late
        var first = async(() -> fetcher.findAsset(GitHubAssetFetcher.RELEASE_MATCHER,
                assetMatcher, new RecordingReporter()));
        hold.awaitArrival();
        var found = fetcher.findAsset(GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v2.0", found != null ? found.release() : null);
        hold.release();
        found = first.get(30, TimeUnit.SECONDS);
        assertEquals("v2.0", found != null ? found.release() : null);

        // The next download installs from the releases of the later load
        found = fetcher.findAsset(GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, new RecordingReporter());
        assertEquals("v2.0", found != null ? found.release() : null);
        assertEquals(List.of(RELEASES_PATH, RELEASES_PATH), server.requests().stream().map(Request::path).toList());
    }

    @Test
    public void testACheckWhichEndsAfterALaterOneOfTheSameArtifactSaysWhatTheLaterOneFound() throws Exception {
        String metadataPath = MAVEN_PATH + "maven-metadata.xml";
        server.answer(metadataPath, Response.ok(metadata("1.37.0")), Response.ok(metadata("1.38.0")));
        var fetcher = new MavenArtifactFetcher("org.example", "server", server.url() + "/maven2/");
        Function<JsonObject, Boolean> anyArtifact = doc -> true;
        var hold = server.hold(metadataPath);

        var late = async(() -> fetcher.findLatestAsset(anyArtifact, anyArtifact,
                new RecordingReporter()));
        hold.awaitArrival();
        var found = fetcher.findLatestAsset(anyArtifact, anyArtifact, new RecordingReporter());
        assertEquals("1.38.0", found != null ? found.release() : null);
        hold.release();

        found = late.get(30, TimeUnit.SECONDS);
        assertEquals("1.38.0", found != null ? found.release() : null);
        found = fetcher.findAsset(anyArtifact, anyArtifact, new RecordingReporter());
        assertEquals("1.38.0", found != null ? found.release() : null);
        assertEquals(List.of(metadataPath, metadataPath), server.requests().stream().map(Request::path).toList());
    }

    /**
     * Checks the given installer of the server of the test, a day after its installation, as the start of the server
     * does then.
     */
    private void check(@NotNull ServerInstallerDescriptor installer) {
        long claimedAt = System.currentTimeMillis() + DAY;
        List<String> lookups = InstalledReleases.getInstance().claimCheck(serverKey, claimedAt);
        assertFalse(lookups.isEmpty(), "the installation must have kept a release to check");
        ReleaseUpdateChecker.check(serverKey, installer, lookups, claimedAt);
    }

    private boolean install(@NotNull ServerInstallerDescriptor installer) {
        var context = new RecordingContext();
        context.setShowNotification(false);
        context.setInstalledServerKey(serverKey);
        return ServerInstallerManager.getInstance().install(installer, context);
    }

    private @NotNull DownloadTask createUrlTask() {
        var outputInfo = new DownloadTask.OutputInfo(outputDir.toString(), null, false, false);
        var descriptor = new ServerInstallerDescriptor("test", false, new InstallerTaskRegistry());
        return new DownloadTask(null, "download", null, null, server.url() + "/fixed/server.jar", null, outputInfo,
                descriptor);
    }

    private @NotNull DownloadTask createGitHubTask(@Nullable String url) {
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        return createTask(fetcher, GitHubAssetFetcher.RELEASE_MATCHER,
                new GitHubAssetFetcher.AssetMatcher("server.jar"), url, null);
    }

    private @NotNull DownloadTask createTask(@NotNull AssetFetcher fetcher,
                                             @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                             @NotNull Function<JsonObject, Boolean> assetMatcher,
                                             @Nullable String url,
                                             @Nullable String fileName) {
        var assetFetcherInfo = new DownloadTask.AssetFetcherInfo(fetcher, releaseMatcher, assetMatcher);
        var outputInfo = new DownloadTask.OutputInfo(outputDir.toString(), fileName, false, false);
        var descriptor = new ServerInstallerDescriptor("test", false, new InstallerTaskRegistry());
        return new DownloadTask(null, "download", null, null, url, assetFetcherInfo, outputInfo, descriptor);
    }

    private static @NotNull ServerInstallerDescriptor createInstaller(@NotNull DownloadTask task) {
        var installer = task.getServerInstallerDeclaration();
        installer.setRun(task);
        return installer;
    }

    private @NotNull String releases(@NotNull String tag, @NotNull String assetPath) {
        return """
                [{"tag_name": "%s", "prerelease": false,
                  "assets": [{"name": "server.jar", "browser_download_url": "%s"}]}]"""
                .formatted(tag, server.url() + assetPath);
    }

    /**
     * Returns an installer which downloads the asset {@code server.jar} of the latest release of the repository, as
     * {@code server.jar}, and then that of its latest prerelease, as {@code next.jar}, with one fetcher, as the
     * manager of the fetchers gives it for the repository.
     */
    private @NotNull ServerInstallerDescriptor createChannelsInstaller() {
        var fetcher = new GitHubAssetFetcher("owner", "repo", server.url(), name -> null, () -> null);
        var descriptor = new ServerInstallerDescriptor("test", false, new InstallerTaskRegistry());
        var prerelease = new DownloadTask(null, "download the prerelease", null, null, null,
                new DownloadTask.AssetFetcherInfo(fetcher, GitHubAssetFetcher.PRERELEASE_MATCHER,
                        new GitHubAssetFetcher.AssetMatcher("server.jar")),
                new DownloadTask.OutputInfo(outputDir.toString(), "next.jar", false, false), descriptor);
        return createInstaller(createDownload(fetcher, GitHubAssetFetcher.RELEASE_MATCHER, "server.jar",
                "server.jar", prerelease, descriptor));
    }

    /**
     * Returns a download of the asset of the given pattern of the releases of the given filter, as the given file,
     * followed by the given task.
     */
    private @NotNull DownloadTask createDownload(@NotNull GitHubAssetFetcher fetcher,
                                                 @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                 @NotNull String assetPattern,
                                                 @NotNull String fileName,
                                                 @Nullable DownloadTask onSuccess,
                                                 @NotNull ServerInstallerDescriptor descriptor) {
        return new DownloadTask(null, "download " + fileName, null, onSuccess, null,
                new DownloadTask.AssetFetcherInfo(fetcher, releaseMatcher,
                        new GitHubAssetFetcher.AssetMatcher(assetPattern)),
                new DownloadTask.OutputInfo(outputDir.toString(), fileName, false, false), descriptor);
    }

    /**
     * Returns the releases of the repository with the given prerelease and, older, release, each with the asset
     * {@code server.jar} at {@code /download/<tag>/server.jar}.
     */
    private @NotNull String channels(@NotNull String prerelease, @NotNull String release) {
        return """
                [{"tag_name": "%1$s", "prerelease": true,
                  "assets": [{"name": "server.jar", "browser_download_url": "%3$s/download/%1$s/server.jar"}]},
                 {"tag_name": "%2$s", "prerelease": false,
                  "assets": [{"name": "server.jar", "browser_download_url": "%3$s/download/%2$s/server.jar"}]}]"""
                .formatted(prerelease, release, server.url());
    }

    private static @NotNull String metadata(@NotNull String release) {
        return """
                <?xml version="1.0" encoding="UTF-8"?>
                <metadata>
                  <groupId>org.example</groupId>
                  <artifactId>server</artifactId>
                  <versioning>
                    <latest>%1$s</latest>
                    <release>%1$s</release>
                  </versioning>
                </metadata>
                """.formatted(release);
    }
}
