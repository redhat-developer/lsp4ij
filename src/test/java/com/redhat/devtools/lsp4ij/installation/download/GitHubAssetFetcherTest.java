/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Request;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.function.Supplier;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The lookup of a GitHub release asks the GitHub API for the most releases it gives on one page, 100 instead of 30,
 * so that the latest release of a repository with many prereleases is among them (#1961). It sends the GitHub token of
 * the environment variable {@code GITHUB_TOKEN}, or else {@code GH_TOKEN} (#2142), or else of the LSP4IJ settings
 * (#2188), to the GitHub API only, and never shows it.
 */
public class GitHubAssetFetcherTest {

    static final String TOKEN = "ghp_test0123456789abcdefTOKEN";
    static final String OTHER_TOKEN = "github_pat_test0123456789OTHER";

    // What the console says of a token of the LSP4IJ settings which GitHub refuses, after "(HTTP 401)"
    static final String SETTINGS_RENEWAL = ": the token is invalid or has expired. Set a valid token in Settings | "
            + "Languages & Frameworks | Language Servers (LSP4IJ) | Servers, tab Configuration, or remove it.";

    static final String RELEASES_PATH = "/repos/owner/repo/releases";

    // 2026-11-23T14:35:07Z, whose seconds aren't 0, which LocalTime#toString would leave out
    static final long RESET = 1795444507L;

    // What the console adds to the message of a token which GitHub refuses
    static final String RETRY = " Trying again without the token.";

    // What the message of the rate limit without a token says of a token, before what it raises the limit to
    static final String RAISE_LIMIT = " A GitHub token in Settings | Languages & Frameworks | Language Servers "
            + "(LSP4IJ) | Servers, tab Configuration, or in the environment variable GITHUB_TOKEN of the IDE, "
            + "raises the";

    // As in GitHub's documentation: the authorization request has the id of the token, not the token
    static final String SSO_URL = "https://github.com/orgs/owner/sso?authorization_request="
            + "AZSCKtL4U8yX1H3sCQIVnVgmjmon5fWxks5YrqhJgah0b2tlbl9pZM4EuMz4";

    private LocalHttpServer api;

    @BeforeEach
    void startApi() throws IOException {
        api = new LocalHttpServer();
    }

    @AfterEach
    void stopApi() {
        api.close();
    }

    @Test
    void assetMatcherEscapesRegexMetacharactersExceptStar() {
        var matcher = new GitHubAssetFetcher.AssetMatcher("tool[1]+(x)?\\*.zip");
        assertTrue(matcher.apply(JsonParser.parseString("{\"name\":\"tool[1]+(x)?\\\\v1.zip\"}").getAsJsonObject()));
        assertFalse(matcher.apply(JsonParser.parseString("{\"name\":\"tool1xxxv1.zip\"}").getAsJsonObject()));

        // Unclosed '[' must not throw PatternSyntaxException
        var bracketMatcher = new GitHubAssetFetcher.AssetMatcher("tool[*.zip");
        assertTrue(bracketMatcher.apply(JsonParser.parseString("{\"name\":\"tool[1.zip\"}").getAsJsonObject()));
    }

    @Test
    void assetMatcherWithAStarAtTheEndOrAtTheStartMatchesTheWholeName() {
        // As the asset patterns of docker-language-server, whose names end with a version
        var trailing = new GitHubAssetFetcher.AssetMatcher("docker-language-server-darwin-amd64-*");
        assertTrue(trailing.apply(asset("docker-language-server-darwin-amd64-v0.20.0")));
        assertFalse(trailing.apply(asset("docker-language-server-darwin-arm64-v0.20.0")));
        var leading = new GitHubAssetFetcher.AssetMatcher("*.vsix");
        assertTrue(leading.apply(asset("js-debug-1.2.vsix")));
        assertFalse(leading.apply(asset("js-debug-1.2.vsix.sha256")));
        // The '.' stands for itself
        assertFalse(new GitHubAssetFetcher.AssetMatcher("srv-*.zip").apply(asset("srv-1xzip")));
    }

    @Test
    void theDownloadIsTheAssetOfTheLatestReleaseWhichIsntAPrereleaseAndNoneForReleasesWhichArentAsExpected() {
        String url = api.url() + "/download/server.jar";
        String latest = """
                {"tag_name": "v1.0", "prerelease": false,
                 "assets": [{"name": "server.jar", "browser_download_url": "%s"}]}""".formatted(url);
        // The releases, and the URL of the download, as getDownloadUrl gave it before it was split for the audit
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("[{\"tag_name\": \"v2.0-rc\", \"prerelease\": true, \"assets\": [{\"name\": \"server.jar\", "
                + "\"browser_download_url\": \"" + api.url() + "/rc/server.jar\"}]}, " + latest + "]", url);
        // Only the latest release which isn't a prerelease is looked at
        expected.put("[{\"tag_name\": \"v2.0\", \"prerelease\": false, \"assets\": []}, " + latest + "]", null);
        expected.put("[{\"tag_name\": \"v2.0\", \"prerelease\": false, \"assets\": null}, " + latest + "]", null);
        expected.put("[\"v2.0\", " + latest + "]", null);
        // An asset without a name comes before the one of the server
        expected.put("[{\"tag_name\": \"v1.0\", \"prerelease\": false, \"assets\": [{\"browser_download_url\": \"x\"}, "
                + "{\"name\": \"server.jar\", \"browser_download_url\": \"" + url + "\"}]}]", null);
        // An asset which isn't an object comes after the one of the server
        expected.put("[{\"tag_name\": \"v1.0\", \"prerelease\": false, \"assets\": [{\"name\": \"server.jar\", "
                + "\"browser_download_url\": \"" + url + "\"}, 42]}]", url);
        expected.put("[{\"tag_name\": \"v1.0\", \"prerelease\": false, \"assets\": [{\"name\": \"server.jar\"}]}]", null);
        expected.put("{\"message\": \"not a list\"}", null);

        expected.forEach((releases, downloadUrl) -> {
            api.answer(RELEASES_PATH, Response.ok(releases));
            assertEquals(downloadUrl, fetch(Map.of(), new RecordingReporter()), releases);
        });
    }

    @Test
    void theReleasesAreAskedForOneHundredAtATime() {
        assertEquals("https://api.github.com/repos/Open-MBEE/OpenSysML/releases?per_page=100",
                GitHubAssetFetcher.releasesUrl("Open-MBEE", "OpenSysML"));
    }

    @Test
    void theTokenOfGitHubTokenIsSentToTheGitHubApi() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
        assertTrue(reporter.output().contains("(with the token of the environment variable GITHUB_TOKEN)"),
                "the console must say which variable the token comes from: " + reporter.output());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void theTokenOfGhTokenIsSentToTheGitHubApi() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        fetch(Map.of("GH_TOKEN", TOKEN), reporter);

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
        assertTrue(reporter.output().contains("(with the token of the environment variable GH_TOKEN)"),
                reporter.output());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void gitHubTokenTakesPrecedenceOverGhToken() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        fetch(Map.of("GITHUB_TOKEN", TOKEN, "GH_TOKEN", OTHER_TOKEN), reporter);

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
        assertNoToken(reporter, TOKEN);
        assertNoToken(reporter, OTHER_TOKEN);
    }

    @Test
    void noTokenIsSentWithoutTheVariables() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of(), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, null)), api.requests());
        // As before
        assertEquals("> Loading GitHub releases: " + api.url() + RELEASES_PATH + "?per_page=100",
                reporter.lines().get(0));
    }

    @Test
    void noTokenIsSentWhenTheVariablesAreBlank() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        fetch(Map.of("GITHUB_TOKEN", " ", "GH_TOKEN", ""), reporter);

        assertEquals(List.of(new Request(RELEASES_PATH, null)), api.requests());
        assertFalse(reporter.output().contains("token"), reporter.output());
    }

    @Test
    void aBlankGitHubTokenLeavesItToGhToken() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        fetch(Map.of("GITHUB_TOKEN", "\t", "GH_TOKEN", TOKEN), reporter);

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
    }

    @Test
    void theSpacesAroundTheTokenAreNotSent() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        fetch(Map.of("GITHUB_TOKEN", " " + TOKEN + "\n"), new RecordingReporter());

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
    }

    @Test
    void aTokenWithALineBreakInsideIsNotSentNorShown() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));
        String token = TOKEN + "\nX-Injected: " + OTHER_TOKEN;

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", token), reporter);

        // HttpURLConnection would throw an exception whose message shows the header
        assertNoToken(reporter, TOKEN);
        assertNoToken(reporter, OTHER_TOKEN);
        assertTrue(reporter.output().contains(
                        "The environment variable GITHUB_TOKEN has characters which a GitHub token doesn't have"),
                reporter.output());
        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, null)), api.requests());
    }

    @Test
    void theTokenGoesAlongARedirectWithinTheGitHubApi() {
        // As for a repository which was renamed
        api.answer(RELEASES_PATH, Response.redirect(301, api.url() + "/repositories/42/releases?per_page=100"));
        api.answer("/repositories/42/releases", Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN),
                        new Request("/repositories/42/releases", "Bearer " + TOKEN)),
                api.requests());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void theTokenDoesNotGoAlongARedirectToAnotherHost() throws IOException {
        try (var other = new LocalHttpServer()) {
            api.answer(RELEASES_PATH, Response.redirect(302, other.url() + "/releases"));
            other.answer("/releases", Response.ok(releases(other.url() + "/download/server.jar")));

            var reporter = new RecordingReporter();
            String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

            assertEquals(other.url() + "/download/server.jar", downloadUrl);
            assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
            assertEquals(List.of(new Request("/releases", null)), other.requests(),
                    "a redirect to another host must not get the token");
            assertNoToken(reporter, TOKEN);
        }
    }

    @Test
    void theTokenIsNotShownWhenTheRequestFails() {
        for (var response : List.of(error(401), error(403), error(404), error(500),
                rateLimit(403, 5000, RESET), rateLimit(429, 5000, RESET),
                new Response(403, Map.of("Retry-After", "60"), ""),
                new Response(403, Map.of("X-GitHub-SSO", "required; url=" + SSO_URL), ""),
                new Response(403, Map.of("X-GitHub-SSO", "required; url=" + SSO_URL + "&t=" + TOKEN), ""),
                new Response(403, Map.of("X-GitHub-SSO", "partial-results; organizations=21955855"), ""),
                new Response(403, Map.of("X-Accepted-GitHub-Permissions", "contents=read"), ""),
                new Response(404, Map.of("X-Accepted-GitHub-Permissions", "contents=read"), ""))) {
            api.answer(RELEASES_PATH, response);

            var reporter = new RecordingReporter();
            assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

            assertTrue(reporter.output().contains("Error while loading GitHub releases: "), reporter.output());
            assertNoToken(reporter, TOKEN);
        }
    }

    @Test
    void theRateLimitSaysWhenItResetsAndThatATokenRaisesIt() {
        for (int code : List.of(403, 429)) {
            api.answer(RELEASES_PATH, rateLimit(code, 60, RESET));

            var reporter = new RecordingReporter();
            assertNull(fetch(Map.of(), reporter));

            assertEquals("Error while loading GitHub releases: GitHub API rate limit reached: 60 requests an hour "
                            + "(HTTP " + code + "). It resets at " + localTime(RESET) + " (local time)." + RAISE_LIMIT
                            + " limit to 5,000 requests an hour.",
                    reporter.lines().get(1).strip(), "the message must explain the error, without a stack trace");
        }
    }

    @Test
    void theRateLimitResetsAtTheLocalTime() {
        api.answer(RELEASES_PATH, rateLimit(403, 60, RESET));
        TimeZone timeZone = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
            var reporter = new RecordingReporter();
            fetch(Map.of(), reporter);

            // 14 hours ahead of UTC
            String local = LocalTime.ofInstant(Instant.ofEpochSecond(RESET), ZoneId.of("Pacific/Kiritimati"))
                    .format(DateTimeFormatter.ISO_LOCAL_TIME);
            assertTrue(reporter.output().contains("It resets at " + local + " (local time)."), reporter.output());
        } finally {
            TimeZone.setDefault(timeZone);
        }
    }

    @Test
    void theRateLimitOfATokenNamesItsVariable() {
        api.answer(RELEASES_PATH, rateLimit(403, 5000, RESET));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GH_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API rate limit reached for the token of the "
                        + "environment variable GH_TOKEN: 5000 requests an hour (HTTP 403). It resets at "
                        + localTime(RESET) + " (local time)." + RETRY,
                reporter.lines().get(1).strip());
    }

    @Test
    void aSecondaryRateLimitSaysWhenToTryAgain() {
        api.answer(RELEASES_PATH, new Response(403, Map.of("Retry-After", "60", "X-RateLimit-Remaining", "42"), ""));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of(), reporter));

        String message = reporter.lines().get(1).strip();
        assertTrue(message.startsWith("Error while loading GitHub releases: GitHub API rate limit reached (HTTP 403). "
                + "Try again in 60 seconds, at "), message);
        assertTrue(message.endsWith(" (local time)." + RAISE_LIMIT + " limit."), message);
    }

    @Test
    void aTokenThatGitHubRefusesIsSaidToBeRefused() {
        api.answer(RELEASES_PATH, new Response(401, Map.of(), "{\"message\": \"Bad credentials\"}"));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GH_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GH_TOKEN (HTTP 401): the token is invalid or has expired. Set GH_TOKEN to a valid token, or "
                        + "unset it." + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void otherErrorsArePrintedAsBefore() {
        // A 401 and a 403 without a token, also with the permissions of a token, and a 403 which isn't the rate limit
        for (var response : List.of(error(401), error(403), error(500),
                new Response(403, Map.of("X-Accepted-GitHub-Permissions", "contents=read"), ""),
                new Response(403, Map.of("X-RateLimit-Remaining", "42", "X-RateLimit-Reset", "" + RESET), ""))) {
            api.answer(RELEASES_PATH, response);

            var reporter = new RecordingReporter();
            assertNull(fetch(Map.of(), reporter));

            assertTrue(reporter.lines().get(1).startsWith("Error while loading GitHub releases: "
                            + "java.lang.RuntimeException: GitHub API returned HTTP " + response.code()
                            + System.lineSeparator() + "\tat "),
                    reporter.output());
        }
    }

    @Test
    void aTokenWhichSingleSignOnDoesNotAuthorizeIsSaidToNeedItsLink() {
        api.answer(RELEASES_PATH, new Response(403, Map.of("X-GitHub-SSO", "required; url=" + SSO_URL),
                "{\"message\": \"Resource protected by organization SAML enforcement.\"}"));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GITHUB_TOKEN (HTTP 403): the organization owner enforces SAML single sign-on, and the token "
                        + "isn't authorized for it. Authorize it at " + SSO_URL
                        + ", a link which expires after an hour." + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aTokenWhichSingleSignOnDoesNotAuthorizeForPartialResultsIsSaidToNeedIt() {
        api.answer(RELEASES_PATH, new Response(403,
                Map.of("X-GitHub-SSO", "partial-results; organizations=21955855,20582480"), ""));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GH_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GH_TOKEN (HTTP 403): the organization owner enforces SAML single sign-on, and the token "
                        + "isn't authorized for it. Authorize it for owner in the settings of the token on GitHub."
                        + RETRY,
                reporter.lines().get(1).strip());
    }

    @Test
    void aSingleSignOnLinkWithTheTokenIsNotShown() {
        api.answer(RELEASES_PATH, new Response(403,
                Map.of("X-GitHub-SSO", "required; url=" + SSO_URL + "&t=" + TOKEN), ""));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertNoToken(reporter, TOKEN);
        assertTrue(reporter.lines().get(1).strip().endsWith(
                "Authorize it for owner in the settings of the token on GitHub." + RETRY), reporter.output());
    }

    @Test
    void aTokenWhichLacksAPermissionIsSaidToLackIt() {
        api.answer(RELEASES_PATH, new Response(403, Map.of("X-Accepted-GitHub-Permissions", "contents=read"),
                "{\"message\": \"Resource not accessible by personal access token\"}"));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GITHUB_TOKEN (HTTP 403): the token lacks the permission contents=read." + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aTokenWhichLacksPermissionsIsSaidToLackEitherSet() {
        api.answer(RELEASES_PATH, new Response(403, Map.of("X-Accepted-GitHub-Permissions",
                "pull_requests=read,contents=read; issues=read,contents=read"), ""));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GITHUB_TOKEN (HTTP 403): the token lacks the permissions pull_requests=read and "
                        + "contents=read, or issues=read and contents=read." + RETRY,
                reporter.lines().get(1).strip());
    }

    @Test
    void aRepositoryNotFoundWithATokenIsSaidToBeMissingOrPrivate() {
        api.answer(RELEASES_PATH, error(404));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API returned HTTP 404: the repository owner/repo "
                        + "was not found, or it is private and the token of the environment variable GITHUB_TOKEN "
                        + "can't read it." + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aRepositoryNotFoundWithATokenNamesThePermissionWhichReadsIt() {
        api.answer(RELEASES_PATH, new Response(404, Map.of("X-Accepted-GitHub-Permissions", "contents=read"), ""));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API returned HTTP 404: the repository owner/repo "
                        + "was not found, or it is private and the token of the environment variable GITHUB_TOKEN "
                        + "can't read it. Reading it needs the permission contents=read." + RETRY,
                reporter.lines().get(1).strip());
    }

    @Test
    void aRepositoryNotFoundWithoutATokenIsSaidToBeMissingOrPrivate() {
        api.answer(RELEASES_PATH, error(404));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of(), reporter));

        assertEquals("Error while loading GitHub releases: GitHub API returned HTTP 404: the repository owner/repo "
                        + "was not found, or it is private.",
                reporter.lines().get(1).strip());
    }

    @Test
    void aTokenThatGitHubRefusesIsNotNeededForAPublicRepository() {
        api.answer(RELEASES_PATH, new Response(401, Map.of(), "{\"message\": \"Bad credentials\"}"),
                Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN), new Request(RELEASES_PATH, null)),
                api.requests(), "the request must be tried again once, without the token");
        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GITHUB_TOKEN (HTTP 401): the token is invalid or has expired. Set GITHUB_TOKEN to a valid "
                        + "token, or unset it." + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aTokenWhichSingleSignOnDoesNotAuthorizeIsNotNeededForAPublicRepository() {
        api.answer(RELEASES_PATH, new Response(403, Map.of("X-GitHub-SSO", "required; url=" + SSO_URL), ""),
                Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN), new Request(RELEASES_PATH, null)),
                api.requests());
        assertTrue(reporter.lines().get(1).contains("enforces SAML single sign-on"), reporter.output());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aTokenWhichLacksAPermissionIsNotNeededForAPublicRepository() {
        api.answer(RELEASES_PATH, new Response(403, Map.of(),
                        "{\"message\": \"Resource not accessible by personal access token\"}"),
                Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(2, api.requests().size(), api.requests().toString());
        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the environment variable "
                        + "GITHUB_TOKEN (HTTP 403)." + RETRY,
                reporter.lines().get(1).strip());
    }

    @Test
    void theRateLimitOfATokenLeavesTheRequestToTheLimitWithoutIt() {
        api.answer(RELEASES_PATH, rateLimit(403, 5000, RESET),
                Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN), new Request(RELEASES_PATH, null)),
                api.requests());
    }

    @Test
    void aRepositoryNotFoundWithATokenIsAskedForOnceMoreWithoutIt() {
        api.answer(RELEASES_PATH, error(404));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN), new Request(RELEASES_PATH, null)),
                api.requests(), "the request must be tried again once only");
        assertEquals("Error while loading GitHub releases: GitHub API returned HTTP 404: the repository owner/repo "
                        + "was not found, or it is private.",
                reporter.lines().get(2).strip(), "the message must be the one of the request without the token");
        assertEquals(3, reporter.lines().size(), reporter.output());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aRequestWithoutATokenIsNotTriedAgain() {
        for (var response : List.of(error(401), error(403), error(404), error(500), rateLimit(403, 60, RESET),
                new Response(403, Map.of("X-GitHub-SSO", "required; url=" + SSO_URL), ""))) {
            try (var server = new LocalHttpServer()) {
                server.answer(RELEASES_PATH, response, Response.ok(releases(server.url() + "/download/server.jar")));

                var reporter = new RecordingReporter();
                assertNull(new GitHubAssetFetcher("owner", "repo", server.url(), name -> null)
                        .getDownloadUrl(new GitHubAssetFetcher.AssetMatcher("server.jar"), reporter));

                assertEquals(List.of(new Request(RELEASES_PATH, null)), server.requests(),
                        "HTTP " + response.code() + " without a token must not be tried again");
                assertFalse(reporter.output().contains(RETRY), reporter.output());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Test
    void aSecondaryRateLimitOfATokenIsNotTriedAgain() {
        // GitHub asks to wait for the seconds of Retry-After before the next request
        api.answer(RELEASES_PATH, new Response(403, Map.of("Retry-After", "60", "X-RateLimit-Remaining", "4000"), ""),
                Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of("GITHUB_TOKEN", TOKEN), reporter));

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
    }

    @Test
    void theLogHasEachRequestToTheGitHubApiAtDebugLevel() {
        api.answer(RELEASES_PATH, new Response(200,
                Map.of("X-RateLimit-Limit", "5000", "X-RateLimit-Remaining", "4999"),
                releases(api.url() + "/download/server.jar")));

        try (var log = new LogRecorder()) {
            fetch(Map.of("GITHUB_TOKEN", TOKEN), new RecordingReporter());

            assertEquals(1, log.lines().size(), log.output());
            assertTrue(log.lines().get(0).matches(Pattern.quote("FINE GitHub API request " + api.url() + RELEASES_PATH
                            + "?per_page=100 with the token of the environment variable GITHUB_TOKEN: HTTP 200 in ")
                            + "\\d+" + Pattern.quote(" ms, X-RateLimit-Remaining 4999 of X-RateLimit-Limit 5000")),
                    log.output());
            assertNoToken(log, TOKEN);
        }
    }

    @Test
    void theLogWarnsOfATokenThatGitHubRefusesAndSaysThatTheRequestIsTriedAgain() {
        api.answer(RELEASES_PATH, new Response(401, Map.of(), "{\"message\": \"Bad credentials\"}"),
                Response.ok(releases(api.url() + "/download/server.jar")));

        try (var log = new LogRecorder()) {
            fetch(Map.of("GITHUB_TOKEN", TOKEN), new RecordingReporter());

            var lines = log.lines();
            assertEquals(4, lines.size(), log.output());
            assertTrue(lines.get(0).startsWith("FINE GitHub API request " + api.url() + RELEASES_PATH
                    + "?per_page=100 with the token of the environment variable GITHUB_TOKEN: HTTP 401 in "),
                    lines.get(0));
            assertEquals("WARNING GitHub releases of owner/repo: GitHub API refused the token of the environment "
                    + "variable GITHUB_TOKEN (HTTP 401): the token is invalid or has expired. Set GITHUB_TOKEN to a "
                    + "valid token, or unset it.", lines.get(1));
            assertEquals("INFO GitHub releases of owner/repo: trying again anonymously, since GitHub refused the "
                    + "token of the environment variable GITHUB_TOKEN", lines.get(2));
            assertTrue(lines.get(3).startsWith("FINE GitHub API request " + api.url() + RELEASES_PATH
                    + "?per_page=100 anonymously: HTTP 200 in "), lines.get(3));
            assertNoToken(log, TOKEN);
        }
    }

    @Test
    void theLogWarnsOfTheRateLimit() {
        api.answer(RELEASES_PATH, rateLimit(403, 60, RESET));

        try (var log = new LogRecorder()) {
            fetch(Map.of(), new RecordingReporter());

            assertEquals("WARNING Cannot load the GitHub releases of owner/repo: GitHub API rate limit reached: 60 "
                            + "requests an hour (HTTP 403). It resets at " + localTime(RESET) + " (local time)."
                            + RAISE_LIMIT + " limit to 5,000 requests an hour.",
                    log.lines().get(1), log.output());
        }
    }

    @Test
    void theLogNeverHasTheToken() {
        for (var response : List.of(Response.ok(releases(api.url() + "/download/server.jar")), error(401),
                error(403), error(404), error(500), rateLimit(403, 5000, RESET),
                new Response(403, Map.of("Retry-After", "60"), ""),
                new Response(403, Map.of("X-GitHub-SSO", "required; url=" + SSO_URL + "&t=" + TOKEN), ""),
                new Response(403, Map.of("X-Accepted-GitHub-Permissions", "contents=read"), ""))) {
            for (String token : List.of(TOKEN, TOKEN + "\nX-Injected: " + OTHER_TOKEN)) {
                api.answer(RELEASES_PATH, response);

                try (var log = new LogRecorder()) {
                    fetch(Map.of("GITHUB_TOKEN", token), new RecordingReporter());

                    assertFalse(log.lines().isEmpty());
                    assertNoToken(log, TOKEN);
                    assertNoToken(log, OTHER_TOKEN);
                    assertFalse(log.output().contains("Bearer"), log.output());
                }
            }
        }
    }

    @Test
    void theTokenOfTheSettingsIsSentWithoutTheVariables() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of(), () -> " " + TOKEN + " ", reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
        assertEquals("> Loading GitHub releases: " + api.url() + RELEASES_PATH + "?per_page=100 (with the token of "
                + "the LSP4IJ settings)", reporter.lines().get(0));
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void aGitHubWhichDoesNotAnswerTheLatestReleaseGivesNoUrl() throws IOException {
        // A server which accepts connections, and never answers: the GitHub API, and then the request for the asset of
        // the latest release, time out, and the download falls back to its 'url' (#2834)
        try (var silent = new ServerSocket(0, 50, InetAddress.getLoopbackAddress())) {
            var fetcher = new GitHubAssetFetcher("owner", "repo", "http://127.0.0.1:" + silent.getLocalPort(),
                    Map.<String, String>of()::get, () -> null, 300);
            var assetMatcher = new GitHubAssetFetcher.AssetMatcher("server.jar");
            var reporter = new RecordingReporter();
            assertNull(fetcher.getDownloadUrl(assetMatcher, reporter));

            assertNull(fetcher.getLatestReleaseDownloadUrl(GitHubAssetFetcher.RELEASE_MATCHER, assetMatcher, reporter));
            assertTrue(reporter.output().contains("Cannot look for server.jar in the latest release: "),
                    reporter.output());
        }
    }

    @Test
    void theVariablesTakePrecedenceOverTheSettings() {
        for (String variable : List.of("GITHUB_TOKEN", "GH_TOKEN")) {
            try (var server = new LocalHttpServer()) {
                server.answer(RELEASES_PATH, Response.ok(releases(server.url() + "/download/server.jar")));
                var settings = new RecordingSettings(OTHER_TOKEN);

                var reporter = new RecordingReporter();
                new GitHubAssetFetcher("owner", "repo", server.url(), Map.of(variable, TOKEN)::get, settings)
                        .getDownloadUrl(new GitHubAssetFetcher.AssetMatcher("server.jar"), reporter);

                assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), server.requests(), variable);
                assertTrue(reporter.output().contains("(with the token of the environment variable " + variable + ")"),
                        reporter.output());
                assertEquals(0, settings.reads, "the Password Safe must not be read when " + variable + " is set");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
    }

    @Test
    void blankVariablesLeaveTheTokenToTheSettings() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        fetch(Map.of("GITHUB_TOKEN", " ", "GH_TOKEN", ""), () -> TOKEN, reporter);

        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN)), api.requests());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void noTokenIsSentWithoutAnySource() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        // An empty setting, as after its field was cleared, is no token
        fetch(Map.of(), () -> " ", reporter);

        assertEquals(List.of(new Request(RELEASES_PATH, null)), api.requests());
        // As before
        assertEquals("> Loading GitHub releases: " + api.url() + RELEASES_PATH + "?per_page=100",
                reporter.lines().get(0));
    }

    @Test
    void aSourceWhichFailsIsSkipped() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        try (var log = new LogRecorder()) {
            String downloadUrl = fetch(Map.of(), () -> {
                throw new IllegalStateException("The Password Safe is locked");
            }, new RecordingReporter());

            assertEquals(api.url() + "/download/server.jar", downloadUrl);
            assertEquals(List.of(new Request(RELEASES_PATH, null)), api.requests());
            assertTrue(log.lines().stream().anyMatch(line -> line.startsWith(
                    "WARNING Cannot read the GitHub token of the LSP4IJ settings\njava.lang.IllegalStateException: "
                            + "The Password Safe is locked")), log.output());
        }
    }

    @Test
    void aTokenOfTheSettingsWithALineBreakInsideIsNotSentNorShown() {
        api.answer(RELEASES_PATH, Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        fetch(Map.of(), () -> TOKEN + "\nX-Injected: " + OTHER_TOKEN, reporter);

        assertEquals("The token of the LSP4IJ settings has characters which a GitHub token doesn't have: LSP4IJ "
                + "doesn't send it to GitHub", reporter.lines().get(0));
        assertEquals(List.of(new Request(RELEASES_PATH, null)), api.requests());
        assertNoToken(reporter, TOKEN);
        assertNoToken(reporter, OTHER_TOKEN);
    }

    @Test
    void aTokenOfTheSettingsThatGitHubRefusesIsNamedAndNotNeededForAPublicRepository() {
        api.answer(RELEASES_PATH, new Response(401, Map.of(), "{\"message\": \"Bad credentials\"}"),
                Response.ok(releases(api.url() + "/download/server.jar")));

        var reporter = new RecordingReporter();
        String downloadUrl = fetch(Map.of(), () -> TOKEN, reporter);

        assertEquals(api.url() + "/download/server.jar", downloadUrl);
        assertEquals(List.of(new Request(RELEASES_PATH, "Bearer " + TOKEN), new Request(RELEASES_PATH, null)),
                api.requests(), "the request must be tried again once, without the token");
        assertEquals("Error while loading GitHub releases: GitHub API refused the token of the LSP4IJ settings "
                        + "(HTTP 401)" + SETTINGS_RENEWAL + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void theRateLimitOfATokenOfTheSettingsNamesIt() {
        api.answer(RELEASES_PATH, rateLimit(403, 5000, RESET), rateLimit(403, 60, RESET));

        var reporter = new RecordingReporter();
        assertNull(fetch(Map.of(), () -> TOKEN, reporter));

        assertEquals("Error while loading GitHub releases: GitHub API rate limit reached for the token of the LSP4IJ "
                        + "settings: 5000 requests an hour (HTTP 403). It resets at " + localTime(RESET)
                        + " (local time)." + RETRY,
                reporter.lines().get(1).strip());
        assertNoToken(reporter, TOKEN);
    }

    @Test
    void theLogNamesTheSourceOfTheTokenAndNeverHasIt() {
        api.answer(RELEASES_PATH, new Response(200,
                Map.of("X-RateLimit-Limit", "5000", "X-RateLimit-Remaining", "4999"),
                releases(api.url() + "/download/server.jar")));

        try (var log = new LogRecorder()) {
            var fetcher = new GitHubAssetFetcher("owner", "repo", api.url(), name -> null, () -> TOKEN);
            fetcher.getDownloadUrl(new GitHubAssetFetcher.AssetMatcher("server.jar"), new RecordingReporter());

            assertTrue(log.lines().get(0).startsWith("FINE GitHub API request " + api.url() + RELEASES_PATH
                    + "?per_page=100 with the token of the LSP4IJ settings: HTTP 200 in "), log.output());
            assertEquals("the GitHub API, with the token of the LSP4IJ settings", fetcher.getSource());
            assertNoToken(log, TOKEN);
            assertFalse(log.output().contains("Bearer"), log.output());
        }
    }

    static void assertNoToken(@NotNull LogRecorder log, @NotNull String token) {
        assertFalse(log.output().contains(token), "the log must not have the token");
    }

    /**
     * Returns the download URL of the asset {@code server.jar} of the latest release of {@code owner/repo}, which a new
     * fetcher finds through the local GitHub API, with the given environment variables.
     */
    private @Nullable String fetch(@NotNull Map<String, String> environment, @NotNull Reporter reporter) {
        return new GitHubAssetFetcher("owner", "repo", api.url(), environment::get)
                .getDownloadUrl(new GitHubAssetFetcher.AssetMatcher("server.jar"), reporter);
    }

    /**
     * Returns the download URL of the asset {@code server.jar} of the latest release of {@code owner/repo}, which a new
     * fetcher finds through the local GitHub API, with the given environment variables and token of the LSP4IJ
     * settings.
     */
    private @Nullable String fetch(@NotNull Map<String, String> environment,
                                   @NotNull Supplier<String> settingsToken,
                                   @NotNull Reporter reporter) {
        return new GitHubAssetFetcher("owner", "repo", api.url(), environment::get, settingsToken)
                .getDownloadUrl(new GitHubAssetFetcher.AssetMatcher("server.jar"), reporter);
    }

    /**
     * The GitHub token of the LSP4IJ settings, which counts how often the Password Safe is read.
     */
    static final class RecordingSettings implements Supplier<String> {

        private final @Nullable String token;
        private int reads;

        RecordingSettings(@Nullable String token) {
            this.token = token;
        }

        @Override
        public @Nullable String get() {
            reads++;
            return token;
        }
    }

    /**
     * Returns a response of the GitHub API with the given HTTP status code, which isn't the rate limit.
     */
    private static @NotNull Response error(int code) {
        return new Response(code, Map.of(), "{\"message\": \"failed\"}");
    }

    /**
     * Returns a response of the GitHub API at the given rate limit, which resets at the given time, in seconds since
     * the epoch.
     */
    static @NotNull Response rateLimit(int code, int limit, long reset) {
        return new Response(code, Map.of(
                "X-RateLimit-Limit", "" + limit,
                "X-RateLimit-Remaining", "0",
                "X-RateLimit-Used", "" + limit,
                "X-RateLimit-Reset", "" + reset,
                "X-RateLimit-Resource", "core"),
                "{\"message\": \"API rate limit exceeded for 127.0.0.1.\"}");
    }

    /**
     * Returns the given time, in seconds since the epoch, in the time zone of the JVM, as {@code 14:35:07}.
     */
    static @NotNull String localTime(long epochSecond) {
        return LocalTime.ofInstant(Instant.ofEpochSecond(epochSecond), ZoneId.systemDefault())
                .format(DateTimeFormatter.ISO_LOCAL_TIME);
    }

    /**
     * Returns the JSON of the releases of the GitHub API, with one release, whose one asset {@code server.jar} has the
     * given download URL.
     */
    private static @NotNull JsonObject asset(@NotNull String name) {
        JsonObject asset = new JsonObject();
        asset.addProperty("name", name);
        return asset;
    }

    static @NotNull String releases(@NotNull String downloadUrl) {
        return """
                [{"tag_name": "v1.0", "prerelease": false,
                  "assets": [{"name": "server.jar", "browser_download_url": "%s"}]}]""".formatted(downloadUrl);
    }

    static void assertNoToken(@NotNull RecordingReporter reporter, @NotNull String token) {
        assertFalse(reporter.output().contains(token), "the console must not show the token");
    }

    /**
     * Records what a fetcher reports, as the console of the installer shows it: an exception with its stack trace.
     */
    static class RecordingReporter implements Reporter {

        private final List<String> lines = new ArrayList<>();

        @Override
        public void setText(@NotNull String text) {
            lines.add(text);
        }

        @Override
        public void setText(@NotNull String text, @NotNull Exception e) {
            StringWriter stackTrace = new StringWriter();
            e.printStackTrace(new PrintWriter(stackTrace));
            lines.add(text + stackTrace);
        }

        @Override
        public void checkCanceled() {
        }

        @NotNull List<String> lines() {
            return lines;
        }

        @NotNull String output() {
            return String.join("\n", lines);
        }
    }
}
