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

import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.util.AbstractProgressIndicatorBase;
import com.intellij.openapi.progress.util.ProgressIndicatorBase;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.testFramework.TestApplicationManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersion;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionRange;
import com.redhat.devtools.lsp4ij.installation.download.AssetFetcher.FoundAsset;
import com.redhat.devtools.lsp4ij.installation.download.InstalledRuntimes.InstalledRuntime;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import java.io.FileInputStream;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * LSP4IJ installs a version of Node.js into its own folder, only once it runs, and never a part of it (#3017).
 */
public class InstalledRuntimesTest {

    private static final String NODE = SystemInfo.isWindows ? "node.exe" : "bin/node";

    private LocalHttpServer server;
    private Path root;
    private Path directory;
    private InstalledRuntimes runtimes;

    @BeforeAll
    static void initPlatform() {
        TestApplicationManager.getInstance();
    }

    @BeforeEach
    void startServer() throws Exception {
        server = new LocalHttpServer();
        root = Files.createTempDirectory("lsp4ij-runtimes");
        directory = root.resolve("nodejs");
        // Windows runs no script as node.exe
        runtimes = new InstalledRuntimes(directory, SystemInfo.isWindows ? (runtime, indicator) -> {
            if (!Files.readString(runtime.program()).contains("echo v" + runtime.version().text())) {
                throw new IOException("Node.js " + runtime.version().text() + " doesn't run on this system");
            }
        } : InstalledRuntimes::checkRuns);
    }

    @AfterEach
    void stopServer() throws Exception {
        server.close();
        NioFiles.deleteRecursively(root);
    }

    @Test
    void aVersionIsInstalledOnceIntoItsFolder() throws Exception {
        var asset = asset("26.15.1", "echo v26.15.1");

        InstalledRuntime installed = runtimes.install(asset, new ProgressIndicatorBase());

        assertEquals(directory.resolve("26.15.1"), installed.home());
        assertTrue(Files.isRegularFile(installed.program()));
        if (!SystemInfo.isWindows) {
            assertEquals("npm", Files.readString(installed.binDirectory().resolve("npm")), "through its symbolic link");
            assertEquals(installed.program().toRealPath(),
                    installed.binDirectory().resolve("nodejs").toRealPath(), "the name of Debian and Ubuntu");
        }
        assertEquals(List.of(installed), runtimes.list());
        assertEquals(List.of(".lock", "26.15.1"), content());

        assertEquals(installed, runtimes.install(asset, new ProgressIndicatorBase()));
        assertEquals(1, server.requests().size(), "it isn't downloaded again");
    }

    @Test
    void theNewestVersionWhichAServerSupportsIsFound() throws Exception {
        assertEquals(List.of(), runtimes.list());
        for (String version : List.of("22.9.0", "26.15.1", "22.24.0")) {
            runtimes.install(asset(version, "echo v" + version), new ProgressIndicatorBase());
        }
        // No versions, or one without its program
        Files.createDirectories(directory.resolve("latest/bin"));
        Files.createDirectories(directory.resolve("28.0.0/bin"));

        assertEquals(List.of("26.15.1", "22.24.0", "22.9.0"),
                runtimes.list().stream().map(runtime -> runtime.version().text()).toList());
        assertEquals("26.15.1", runtimes.find(null).orElseThrow().version().text());
        assertEquals("22.24.0",
                runtimes.find(RuntimeVersionRange.parse(">=22 <24")).orElseThrow().version().text());
        assertTrue(runtimes.find(RuntimeVersionRange.parse(">=28")).isEmpty());
    }

    @Test
    void aRemovedVersionIsGoneAndCanBeInstalledAgain() throws Exception {
        var asset = asset("26.15.1", "echo v26.15.1");
        InstalledRuntime installed = runtimes.install(asset, new ProgressIndicatorBase());
        InstalledRuntime other = runtimes.install(asset("22.24.0", "echo v22.24.0"), new ProgressIndicatorBase());
        assertEquals(installed, runtimes.findByProgram(installed.program()).orElseThrow());
        assertTrue(runtimes.findByProgram(root.resolve("node")).isEmpty());
        assertTrue(runtimes.findByProgram(null).isEmpty());

        runtimes.remove(installed, new ProgressIndicatorBase());

        assertEquals(List.of(other), runtimes.list());
        assertEquals(List.of(".lock", "22.24.0"), content());
        // As by another IDE meanwhile
        runtimes.remove(installed, new ProgressIndicatorBase());
        assertEquals(installed, runtimes.install(asset, new ProgressIndicatorBase()));
    }

    @Test
    void onlyAVersionOfItsFolderIsRemoved() throws Exception {
        Path own = Files.createDirectories(root.resolve("own/26.15.1"));
        var runtime = new InstalledRuntime(RuntimeVersion.of("26.15.1"), own);

        assertThrows(IOException.class, () -> runtimes.remove(runtime, new ProgressIndicatorBase()));

        assertTrue(Files.isDirectory(own));
    }

    @Test
    void aVersionWhichDoesNotRunLeavesNothing() throws Exception {
        // As one which prints another version, or which needs a newer glibc
        for (String script : List.of("echo v1.0.0", "echo wrong glibc >&2\nexit 1")) {
            var error = assertThrows(IOException.class,
                    () -> runtimes.install(asset("26.15.1", script), new ProgressIndicatorBase()));

            assertTrue(error.getMessage().startsWith("Node.js 26.15.1 doesn't run on this system"),
                    error.getMessage());
            assertEquals(List.of(".lock"), content());
        }
    }

    @Test
    void anArchiveWithAnotherChecksumOrWithoutOneLeavesNothing() throws Exception {
        var asset = asset("26.15.1", "echo v26.15.1");
        String url = asset.downloadUrl();

        var error = assertThrows(IOException.class, () -> runtimes.install(
                new FoundAsset(url, "26.15.1", null, "a".repeat(64)), new ProgressIndicatorBase()));
        assertTrue(error.getMessage().contains("and not " + "a".repeat(64)), error.getMessage());
        assertEquals(List.of(".lock"), content());

        assertThrows(IOException.class, () -> runtimes.install(
                new FoundAsset(url, "26.15.1", null, null), new ProgressIndicatorBase()));
        // A version is the name of a folder
        assertThrows(IOException.class, () -> runtimes.install(
                new FoundAsset(url, "../26.15.1", null, asset.sha256()), new ProgressIndicatorBase()));
        assertEquals(1, server.requests().size(), "neither is downloaded");
    }

    @Test
    void whatAnInstallationWhichWasKilledLeftIsDeleted() throws Exception {
        Files.createDirectories(directory.resolve(".installing-1/content"));
        Files.createDirectories(directory.resolve("26.15.1/lib"));

        runtimes.install(asset("26.15.1", "echo v26.15.1"), new ProgressIndicatorBase());

        assertEquals(List.of(".lock", "26.15.1"), content());
        assertEquals(1, runtimes.list().size());
    }

    @Test
    void anInstallationWaitsForTheOneOfAnotherIde() throws Exception {
        Files.createDirectories(directory);
        var asset = asset("26.15.1", "echo v26.15.1");
        try (FileChannel channel = FileChannel.open(directory.resolve(".lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE);
             FileLock lock = channel.lock()) {
            var checks = new AtomicInteger();
            ProgressIndicator indicator = new AbstractProgressIndicatorBase() {
                @Override
                public void checkCanceled() {
                    super.checkCanceled();
                    // The first is before the lock of this IDE, the second before it tries the one of the file, and the
                    // third after it didn't get that
                    if (checks.incrementAndGet() == 3) {
                        assertEquals(List.of(), server.requests(), "nothing is downloaded without the lock");
                        try {
                            lock.release();
                        } catch (IOException e) {
                            throw new AssertionError(e);
                        }
                    }
                }
            };

            assertEquals("26.15.1", runtimes.install(asset, indicator).version().text());
        }
    }

    @Test
    void aCancelledInstallationLeavesNothing() throws Exception {
        var asset = asset("26.15.1", "echo v26.15.1");
        var indicator = new ProgressIndicatorBase();
        var cancelled = new InstalledRuntimes(directory, (runtime, progress) -> {
            indicator.cancel();
            progress.checkCanceled();
        });

        assertThrows(ProcessCanceledException.class, () -> cancelled.install(asset, indicator));

        assertEquals(List.of(".lock"), content());
    }

    @Test
    void anInstallationWhichWaitsForAnotherOneOfThisIdeCanBeCancelled() throws Exception {
        var asset = asset("26.15.1", "echo v26.15.1");
        var indicator = new ProgressIndicatorBase();
        var waited = new AtomicReference<Throwable>();
        // The other one waits meanwhile, as this one checks that it runs
        var installing = new InstalledRuntimes(directory, (runtime, progress) -> {
            var other = new Thread(() -> {
                try {
                    runtimes.install(asset, indicator);
                } catch (Throwable e) {
                    waited.set(e);
                }
            });
            other.start();
            indicator.cancel();
            try {
                other.join(TimeUnit.SECONDS.toMillis(30));
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
        });

        installing.install(asset, new ProgressIndicatorBase());

        assertInstanceOf(ProcessCanceledException.class, waited.get());
        assertEquals(1, runtimes.list().size());
    }

    @Test
    void aFolderWhoseFilesAreReadIsMovedOnceTheyAreClosed() throws Exception {
        // As by a virus scanner: Windows doesn't move it before
        var opened = new AtomicReference<FileInputStream>();
        ProgressIndicator indicator = new AbstractProgressIndicatorBase() {
            @Override
            public void checkCanceled() {
                super.checkCanceled();
                close(opened.get());
            }
        };
        var scanned = new InstalledRuntimes(directory,
                (runtime, progress) -> opened.set(new FileInputStream(runtime.program().toFile())));

        try {
            assertEquals("26.15.1",
                    scanned.install(asset("26.15.1", "echo v26.15.1"), indicator).version().text());
        } finally {
            close(opened.get());
        }
        assertEquals(List.of(".lock", "26.15.1"), content());
    }

    private static void close(@Nullable FileInputStream input) {
        try {
            if (input != null) {
                input.close();
            }
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    private @NotNull List<String> content() throws IOException {
        try (Stream<Path> files = Files.list(directory)) {
            return files.map(file -> file.getFileName().toString()).sorted().toList();
        }
    }

    /**
     * Returns a release whose {@code node} is the given script.
     */
    private @NotNull FoundAsset asset(@NotNull String version, @NotNull String script) throws IOException {
        String folder = "node-v" + version + "-test/";
        Map<String, String> files = new HashMap<>();
        files.put(folder + NODE, "#!/bin/sh\n" + script + "\n");
        files.put(folder + "lib/npm-cli.js", "npm");
        byte[] archive = DownloadUtilsTest.xz(DownloadUtilsTest.tar(files,
                SystemInfo.isWindows ? Map.of() : Map.of(folder + "bin/npm", "../lib/npm-cli.js")));
        String path = "/node-v" + version + "-test.tar.xz";
        server.answer(path, Response.ok(archive));
        return new FoundAsset(server.url() + path, version, null,
                DownloadUtils.sha256(Files.write(root.resolve("archive"), archive)));
    }
}
