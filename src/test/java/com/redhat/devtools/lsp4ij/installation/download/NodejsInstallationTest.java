/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.download;

import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.testFramework.HeavyPlatformTestCase;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.installation.download.LocalHttpServer.Response;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

/**
 * Tests the question before a download of Node.js (#3017).
 */
public class NodejsInstallationTest extends HeavyPlatformTestCase {

    private static final int BOUND_SECONDS = 30;

    private final List<String> failures = new CopyOnWriteArrayList<>();
    private final List<String> questions = new CopyOnWriteArrayList<>();
    private Path runtimes;

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        runtimes = getTempDir().createDir();
        InstalledRuntimes.setDirectory(runtimes, getTestRootDisposable());
    }

    public void testWithoutAUserNothingIsLookedUp() throws Exception {
        // The question of the IDE, and not one of a test
        assertFalse(await(download()));
        assertEmpty(failures);
    }

    public void testTheQuestionSaysTheSizeWhichTheServerSays() throws Exception {
        try (var server = new LocalHttpServer()) {
            server.answer("/node.zip", new Response(200, Map.of("Content-Length", "2000000"), ""));
            offer(server.url() + "/node.zip", () -> false);

            assertFalse(await(download()));
        }
        assertEquals(List.of("Download Node.js 26.15.1 (2 MB) from nodejs.org for LSP4IJ?"), questions);
        assertEmpty(failures);
    }

    public void testAnInstallationWhichFailsSaysWhy() throws Exception {
        // No server listens there
        offer("http://127.0.0.1:1/node.zip", () -> true);

        assertFalse(await(download()));

        assertSize(1, questions);
        assertSize(1, failures);
    }

    public void testASecondServerWaitsForTheAnswerAndIsNotAsked() throws Exception {
        var second = new CompletableFuture<CompletableFuture<Boolean>>();
        offer("http://127.0.0.1:1/node.zip", () -> {
            // While the question is open
            second.complete(download());
            Path bin = Files.createDirectories(runtimes.resolve(SystemInfo.isWindows ? "26.15.1" : "26.15.1/bin"));
            Files.createFile(bin.resolve(SystemInfo.isWindows ? "node.exe" : "node"));
            return true;
        });

        assertTrue(await(download()));
        assertTrue(await(second.get()));

        assertSize(1, questions);
        assertEmpty(failures);
    }

    private @NotNull CompletableFuture<Boolean> download() {
        return CompletableFuture.supplyAsync(() -> NodejsInstallation.askAndInstall(">=22", null, getProject(),
                        new EmptyProgressIndicator(), failures::add).isPresent(),
                task -> ApplicationManager.getApplication().executeOnPooledThread(task));
    }

    private static boolean await(@NotNull CompletableFuture<Boolean> download) throws Exception {
        PlatformTestUtil.waitWithEventsDispatching("the download ends", download::isDone, BOUND_SECONDS);
        return download.get();
    }

    @FunctionalInterface
    private interface Answer {
        boolean get() throws IOException;
    }

    private void offer(@NotNull String url, @NotNull Answer answer) {
        NodejsInstallation.set(range -> new AssetFetcher() {
            @Override
            public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                   @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                   @NotNull Reporter reporter) {
                return url;
            }

            @Override
            public @NotNull FoundAsset findAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                 @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                 @NotNull Reporter reporter) {
                return new FoundAsset(url, "26.15.1", null, "0".repeat(64));
            }
        }, (question, reason) -> {
            questions.add(question);
            try {
                return answer.get();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, getTestRootDisposable());
    }
}
