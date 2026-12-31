/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.TestApplicationManager;
import com.intellij.util.system.CpuArch;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext.InstallationStatus;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.DownloadTask;
import com.redhat.devtools.lsp4ij.installation.download.AssetFetcher.FoundAsset;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Request;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import com.redhat.devtools.lsp4ij.installation.download.NodejsFetcher.Platform;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The {@code nodejs} of a download finds the newest release of Node.js which a server supports, and a download checks
 * the checksum of its file before it installs anything (#3017).
 */
public class NodejsFetcherTest {

    private static final Platform LINUX = new Platform("linux-x64", "linux-x64.tar.xz");
    private static final String CHECKSUM = "a".repeat(64);
    // Of abc
    private static final String ABC_CHECKSUM = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";

    // As https://nodejs.org/dist/index.json, whose newest release comes first: the order must not matter
    private static final String INDEX = """
            [
              {"version": "v27.0.0-alpha.0.6.0", "files": ["linux-x64", "osx-arm64-tar"], "lts": false},
              {"version": "v24.9.0", "files": ["linux-x64", "osx-x64-tar"], "lts": "Krypton"},
              {"version": "v26.10.0", "files": ["linux-x64", "osx-arm64-tar"], "lts": "Lithium"},
              {"version": "v26.9.1", "files": ["linux-x64", "osx-arm64-tar", "win-x64-zip"], "lts": "Lithium"},
              {"version": "v26.11.0", "files": ["osx-arm64-tar", "win-x64-zip"], "lts": "Lithium"},
              {"version": "v27.1.0", "files": ["linux-x64"], "lts": false}
            ]
            """;

    private final List<String> reasons = new ArrayList<>();
    private LocalHttpServer server;
    private Path outputDir;

    @BeforeAll
    static void initPlatform() {
        TestApplicationManager.getInstance();
    }

    @BeforeEach
    void startServer() throws Exception {
        server = new LocalHttpServer();
        outputDir = Files.createTempDirectory("lsp4ij-nodejs");
        server.answer("/index.json", Response.ok(INDEX));
        for (String tag : List.of("v24.9.0", "v26.10.0", "v27.1.0")) {
            server.answer("/" + tag + "/SHASUMS256.txt", Response.ok("b".repeat(64) + "  node-" + tag + ".pkg\n"
                    + CHECKSUM + "  node-" + tag + "-linux-x64.tar.xz\n"));
        }
    }

    @AfterEach
    void stopServer() throws Exception {
        server.close();
        NioFiles.deleteRecursively(outputDir);
    }

    @Test
    void theNewestReleaseWithLongTermSupportAndAnArchiveForThePlatformIsFound() {
        // 26.10 is newer than 26.9, 26.11 has no archive for the platform, and 27.1 no long-term support
        assertEquals(found("26.10.0"), find(null, false));
        assertEquals(List.of(), reasons);
    }

    @Test
    void theNewestReleaseIsFoundWhenItNeedsNoLongTermSupport() {
        // Not the alpha of 27, which has no version of a release
        assertEquals(found("27.1.0"), find(null, true));
    }

    @Test
    void onlyAVersionWhichTheServerSupportsIsFound() {
        assertEquals(found("24.9.0"), find(">=22 <26", false));
        assertEquals(found("26.10.0"), find(">=26.10", false));

        assertNull(find(">=28", false));
        assertEquals(List.of("Node.js has no LTS release for this platform with a version >=28"), reasons);
    }

    @Test
    void aVersionWhichIsNoRangeFindsNothingAndAsksNothing() {
        assertNull(find("^22", false));

        assertEquals(List.of("The version '^22' of the nodejs of the installer isn't a range, as >=22 <25"), reasons);
        assertEquals(List.of(), server.requests());
    }

    @Test
    void anArchiveWithoutAChecksumIsNotFound() {
        server.answer("/v26.10.0/SHASUMS256.txt", Response.ok(CHECKSUM + "  node-v26.10.0-linux-x64.tar.gz\n"));

        assertNull(find(null, false));
        assertEquals(List.of("There is no checksum of node-v26.10.0-linux-x64.tar.xz in "
                + server.url() + "/v26.10.0/SHASUMS256.txt"), reasons);
    }

    @Test
    void aListWhichCanNotBeReadSaysWhy() {
        for (var response : List.of(new Response(503, Map.of(), ""), Response.ok("<html>{"), Response.ok("{}"))) {
            reasons.clear();
            server.answer("/index.json", response);

            assertNull(find(null, false));
            assertEquals(1, reasons.size(), reasons.toString());
        }
    }

    @Test
    void aPlatformWithoutAnArchiveFindsNothing() {
        assertNull(new NodejsFetcher(null, false, server.url() + "/", null).findAsset(o -> true, o -> true,
                reporter()));
        assertEquals(1, reasons.size(), reasons.toString());
        assertEquals(List.of(), server.requests());
    }

    @Test
    void theNamesOfTheArchives() {
        assertEquals(new Platform("win-x64-zip", "win-x64.zip"), Platform.of("windows", CpuArch.X86_64));
        assertEquals(new Platform("win-arm64-zip", "win-arm64.zip"), Platform.of("windows", CpuArch.ARM64));
        assertEquals(new Platform("osx-arm64-tar", "darwin-arm64.tar.xz"), Platform.of("mac", CpuArch.ARM64));
        assertEquals(LINUX, Platform.of("unix", CpuArch.X86_64));
        assertNull(Platform.of("unix", CpuArch.X86));
        assertNull(Platform.of(null, CpuArch.X86_64));
    }

    @Test
    void theInstallerJsonGivesTheReleaseTypeAndTheVersions() {
        assertEquals("nodejs:lts:>=22", lookup("{\"version\": \">=22\"}"));
        assertEquals("nodejs:lts:", lookup("{\"release-type\": \"lts\"}"));
        // No text, which then fails as no range, and not as if there were none
        assertEquals("nodejs:lts:22", lookup("{\"version\": 22}"));
        assertEquals("nodejs:lts:", lookup("{\"version\": null, \"release-type\": \"latest\"}"));
        assertEquals("nodejs:current:", lookup("{\"release-type\": \"current\"}"));
    }

    @Test
    void nodejsIsInstalledWithItsSymbolicLinks() throws Exception {
        var files = Map.of("node-v26.10.0-linux-x64/bin/node", "node",
                "node-v26.10.0-linux-x64/lib/node_modules/npm/bin/npm-cli.js", "npm");
        // Windows lets not every user make a symbolic link, and the archive for it has none
        var links = SystemInfo.isWindows ? Map.<String, String>of()
                : Map.of("node-v26.10.0-linux-x64/bin/npm", "../lib/node_modules/npm/bin/npm-cli.js");
        byte[] archive = DownloadUtilsTest.xz(DownloadUtilsTest.tar(files, links));
        Path file = Files.write(outputDir.resolve("expected"), archive);
        server.answer("/v26.10.0/SHASUMS256.txt",
                Response.ok(DownloadUtils.sha256(file) + "  node-v26.10.0-linux-x64.tar.xz\n"));
        server.answer("/v26.10.0/node-v26.10.0-linux-x64.tar.xz", Response.ok(archive));

        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        assertTrue(download(null, null, true).run(context), messages(context));

        Path node = outputDir.resolve("node");
        assertEquals("node", Files.readString(node.resolve("bin/node")));
        if (!SystemInfo.isWindows) {
            assertTrue(Files.isSymbolicLink(node.resolve("bin/npm")));
            assertEquals("npm", Files.readString(node.resolve("bin/npm")));
        }
        assertEquals(List.of(new InstallerContext.DownloadedRelease("nodejs:lts:", "26.10.0")),
                context.getDownloadedReleases());
    }

    @Test
    void anArchiveOfNodejsWithAnotherChecksumIsNotInstalled() throws Exception {
        Path earlier = Files.createDirectories(outputDir.resolve("node/bin")).resolve("node");
        Files.writeString(earlier, "earlier");
        server.answer("/v26.10.0/node-v26.10.0-linux-x64.tar.xz",
                Response.ok(DownloadUtilsTest.xz(DownloadUtilsTest.tar(Map.of("node/bin/node", "other")))));

        var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        assertFalse(download(null, null, true).run(context));

        assertEquals("earlier", Files.readString(earlier), "the one which is installed stays");
        assertTrue(messages(context).contains("and not " + CHECKSUM), messages(context));
        assertEquals(List.of(), context.getDownloadedReleases(), "nothing is recorded as installed");
    }

    @Test
    void theFileOfTheUrlWhichReplacesNodejsIsInstalledOnlyWithItsChecksum() throws Exception {
        server.answer("/index.json", new Response(503, Map.of(), ""));
        server.answer("/server.jar", Response.ok("abc"));
        Path jar = outputDir.resolve("node/server.jar");

        var wrong = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        assertFalse(download(server.url() + "/server.jar", CHECKSUM, true).run(wrong));
        assertFalse(Files.exists(jar));
        assertEquals(List.of(), wrong.getDownloadedReleases(), "nothing is recorded as installed");

        var right = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
        assertTrue(download(server.url() + "/server.jar", ABC_CHECKSUM, true).run(right), messages(right));
        assertEquals("abc", Files.readString(jar));
        assertTrue(messages(right).contains("The latest release could not be found (nodejs.org)"), messages(right));
    }

    @Test
    void theFileOfAUrlIsInstalledOnlyWithItsChecksum() throws Exception {
        server.answer("/server.jar", Response.ok("abc".getBytes(StandardCharsets.UTF_8)));
        Path jar = outputDir.resolve("node/server.jar");

        // An empty one is the one of a sha256 without a checksum for this platform
        for (String wrong : List.of(CHECKSUM, "", "abc")) {
            var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
            assertFalse(download(server.url() + "/server.jar", wrong, false).run(context), wrong);
            assertTrue(messages(context).contains("The SHA-256 checksum of server.jar is " + ABC_CHECKSUM),
                    messages(context));
            assertFalse(Files.exists(jar), wrong);
        }
        for (String right : new String[]{ABC_CHECKSUM, ABC_CHECKSUM.toUpperCase(Locale.ROOT), null}) {
            Files.deleteIfExists(jar);
            var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
            assertTrue(download(server.url() + "/server.jar", right, false).run(context), messages(context));
            assertEquals("abc", Files.readString(jar));
        }
    }

    @Test
    void theSha256OfTheInstallerJsonIsChecked() {
        server.answer("/server.jar", Response.ok("abc"));
        for (String sha256 : List.of("\"" + CHECKSUM + "\"", "{\"another-os\": \"" + CHECKSUM + "\"}")) {
            var context = new InstallerContext(null, InstallerContext.InstallerAction.RUN);
            var run = ServerInstallerManager.getInstance().loadInstaller("""
                    {"name": "test", "run": {"download": {"url": "%s", "sha256": %s, "output": {"dir": "%s"}}}}
                    """.formatted(server.url() + "/server.jar", sha256,
                    outputDir.toString().replace('\\', '/'))).getRun();
            assertNotNull(run);

            assertFalse(run.execute(context), sha256);
            assertTrue(messages(context).contains("The SHA-256 checksum of server.jar"), messages(context));
        }
        assertEquals(List.of(new Request("/server.jar", null), new Request("/server.jar", null)), server.requests());
    }

    private @NotNull FoundAsset found(@NotNull String version) {
        return new FoundAsset(server.url() + "/v" + version + "/node-v" + version + "-linux-x64.tar.xz", version, null,
                CHECKSUM);
    }

    private @Nullable FoundAsset find(@Nullable String versions, boolean current) {
        return fetcher(versions, current).findAsset(release -> true, asset -> true, reporter());
    }

    private @NotNull NodejsFetcher fetcher(@Nullable String versions, boolean current) {
        return new NodejsFetcher(versions, current, server.url() + "/", LINUX);
    }

    private @NotNull Reporter reporter() {
        return new Reporter() {
            @Override
            public void setText(@NotNull String text) {
            }

            @Override
            public void setText(@NotNull String text, @NotNull Exception e) {
            }

            @Override
            public void addFailureReason(@NotNull String reason) {
                reasons.add(reason);
            }

            @Override
            public void checkCanceled() {
            }
        };
    }

    /**
     * Returns a download into the folder {@code node}, of Node.js or of the given URL.
     */
    private @NotNull DownloadTask download(@Nullable String url, @Nullable String sha256, boolean nodejs) {
        var descriptor = ServerInstallerManager.getInstance().loadInstaller("{\"name\": \"test\"}");
        var info = nodejs ? new DownloadTask.AssetFetcherInfo(fetcher(null, false), o -> true, o -> true) : null;
        return new DownloadTask(null, "download", null, null, url, sha256, info,
                new DownloadTask.OutputInfo(outputDir.resolve("node").toString(), null, false, true), descriptor);
    }

    private static @NotNull String messages(@NotNull InstallerContext context) {
        return context.getStatus().stream().map(InstallationStatus::message).collect(Collectors.joining("\n"));
    }

    private static @Nullable String lookup(@NotNull String nodejs) {
        ServerInstallerDescriptor installer = ServerInstallerManager.getInstance()
                .loadInstaller("{\"name\": \"test\", \"run\": {\"download\": {\"nodejs\": " + nodejs + "}}}");
        var info = assertInstanceOf(DownloadTask.class, installer.getRun()).getAssetFetcherInfo();
        assertNotNull(info);
        return info.assetFetcher().getLookup(info.releaseMatcher(), info.assetMatcher());
    }
}
