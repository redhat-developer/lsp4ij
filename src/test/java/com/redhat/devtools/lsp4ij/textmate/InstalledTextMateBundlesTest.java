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
package com.redhat.devtools.lsp4ij.textmate;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.ex.EditorEx;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor.ServerKind;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerManager;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.TextMateBundleTask;
import com.redhat.devtools.lsp4ij.installation.download.DownloadUtils;
import com.redhat.devtools.lsp4ij.textmate.InstalledTextMateBundles.Bundle;
import com.redhat.devtools.lsp4ij.textmate.InstalledTextMateBundles.InstalledBundle;
import com.sun.net.httpserver.HttpServer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.plugins.textmate.TextMateFileType;
import org.jetbrains.plugins.textmate.TextMateService;
import org.jetbrains.plugins.textmate.configuration.TextMateUserBundlesSettings;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Tests the TextMate grammars which an installer installs (#3045), with the TextMate plugin of the IDE.
 */
public class InstalledTextMateBundlesTest extends BasePlatformTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    private Path base;
    private Path directory;
    private InstalledTextMateBundles bundles;
    private final List<Notification> notifications = new CopyOnWriteArrayList<>();

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        base = FileUtil.createTempDirectory("textMateBundles", null, true).toPath();
        directory = base.resolve("textmate");
        bundles = new InstalledTextMateBundles(directory);
        ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), InstalledTextMateBundles.class,
                bundles, getTestRootDisposable());
        getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC,
                new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // The IDE of the next test has none of these grammars
            Objects.requireNonNull(TextMateUserBundlesSettings.getInstance()).setBundlesConfig(Map.of());
            bundles = new InstalledTextMateBundles(base.resolve("none"));
            ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), InstalledTextMateBundles.class,
                    bundles, getTestRootDisposable());
            reload();
            PlatformTestUtil.waitWithEventsDispatching("the grammars of the test must be gone",
                    () -> TextMateService.getInstance().getLanguageDescriptorByFileName("a.lsptm") == null,
                    TIMEOUT_SECONDS);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testTheFilesHaveColorsWithoutARestart() throws Exception {
        var file = myFixture.addFileToProject("before.lsptm", "hello").getVirtualFile();
        assertNotSame(TextMateFileType.INSTANCE, file.getFileType());
        var bundle = bundle("extension/", "source.lsptm");

        bundles.installLater(bundle, getProject());

        awaitScope("source.lsptm");
        PlatformTestUtil.waitWithEventsDispatching("the file must get the file type of TextMate",
                () -> file.getFileType() == TextMateFileType.INSTANCE, TIMEOUT_SECONDS);
        assertEquals(List.of(new InstalledBundle("lsptm", directory.resolve("lsptm").resolve(bundle.sha256()))),
                bundles.list());
        assertEquals("nothing else is left", List.of(bundle.sha256()), children("lsptm"));
    }

    public void testANewVersionReplacesTheEarlierOne() throws Exception {
        assertTrue(install(bundle("", "source.older")));
        makeOlder("lsptm");
        var old = bundle("", "source.old");
        assertTrue(install(old));
        reload();
        awaitScope("source.old");
        makeOlder("lsptm");
        Path leftover = Files.createDirectory(directory.resolve("lsptm").resolve(".tmp-1"));
        Files.setLastModifiedTime(leftover, FileTime.from(Instant.now().minus(2, ChronoUnit.DAYS)));

        var bundle = bundle("root-1.0/", "source.new");
        assertTrue("the colors are those of the earlier version", install(bundle));
        reload();

        awaitScope("source.new");
        assertEquals("the new and the previous version", Set.of(old.sha256(), bundle.sha256()),
                Set.copyOf(children("lsptm")));

        // As an IDE with the LSP4IJ whose installer has the previous version
        bundles.installLater(old, getProject());

        awaitScope("source.old");
        assertEquals(Set.of(old.sha256(), bundle.sha256()), Set.copyOf(children("lsptm")));
    }

    /** Makes the installed versions an hour older, so that the next one is the newest, whatever the clock. */
    private void makeOlder(@NotNull String name) throws IOException {
        for (String version : children(name)) {
            Path folder = directory.resolve(name).resolve(version);
            Files.setLastModifiedTime(folder,
                    FileTime.from(Files.getLastModifiedTime(folder).toInstant().minus(1, ChronoUnit.HOURS)));
        }
    }

    public void testABundleWhichAnotherIdeInstalledIsLoaded() throws Exception {
        reload();
        var bundle = bundle("extension/", "source.lsptm");
        var ofAnotherIde = new InstalledTextMateBundles(directory);
        assertTrue(install(ofAnotherIde, bundle));
        assertNull(TextMateService.getInstance().getLanguageDescriptorByFileName("a.lsptm"));

        bundles.installLater(bundle, getProject());

        awaitScope("source.lsptm");
    }

    public void testANewVersionWithTheSameScopeColorsAnOpenFileAgain() throws Exception {
        assertTrue(install(bundle("", "source.lsptm", "hello")));
        reload();
        awaitScope("source.lsptm");
        myFixture.configureByText("open.lsptm", "hello world");
        awaitKeyword("hello");

        assertTrue(install(bundle("", "source.lsptm", "world")));
        reload();

        awaitKeyword("world");
    }

    private void awaitKeyword(@NotNull String keyword) {
        var editor = ((EditorEx) myFixture.getEditor());
        PlatformTestUtil.waitWithEventsDispatching(keyword + " must be the keyword", () -> {
            List<String> keywords = new ArrayList<>();
            for (var tokens = editor.getHighlighter().createIterator(0); !tokens.atEnd(); tokens.advance()) {
                if (tokens.getTokenType().toString().contains("keyword")) {
                    keywords.add(editor.getDocument().getText().substring(tokens.getStart(), tokens.getEnd()));
                }
            }
            return keywords.equals(List.of(keyword));
        }, TIMEOUT_SECONDS);
    }

    public void testTheStartInstallsTheGrammarsAfterTheRuntimeCheck() throws Exception {
        var bundle = bundle("extension/", "source.lsptm");

        assertNull(start(javaCommand(), bundle.url(), bundle.sha256()));

        awaitScope("source.lsptm");
    }

    public void testTheStartSucceedsWithoutTheGrammars() throws Exception {
        var bundle = bundle("extension/", "source.lsptm");

        assertNull("another checksum", start(javaCommand(), bundle.url(), "0".repeat(64)));
        assertNull("no checksum", start(javaCommand(), bundle.url(), "none"));
        awaitNotification();
        assertEquals(List.of(), bundles.list());

        assertNotNull("without its runtime", start("lsp4ij-no-such-runtime", bundle.url(), bundle.sha256()));
        assertEquals(List.of(), bundles.list());
    }

    private static @NotNull String javaCommand() {
        return Path.of(System.getProperty("java.home"), "bin", SystemInfo.isWindows ? "java.exe" : "java").toString();
    }

    private @Nullable InstallerContext.StartFailure start(@NotNull String java, @NotNull String url,
                                                          @NotNull String sha256) throws Exception {
        var manager = ServerInstallerManager.getInstance();
        var installer = manager.loadInstaller("""
                {"name": "Test", "start": {"checkRuntime": {"runtime": "Java", "command": [%s, "-version"],
                    "onSuccess": {"textMateBundle": {
                        "bundle": "lsptm", "url": "%s", "sha256": "%s", "files": ["*.lsptm"]}}}}}
                """.formatted(new JsonPrimitive(java), url, sha256), ServerKind.LANGUAGE_SERVER);
        var context = new InstallerContext(getProject(), InstallerContext.InstallerAction.START);
        var start = CompletableFuture.supplyAsync(() -> manager.start(installer, "server", null, context),
                AppExecutorUtil.getAppExecutorService());
        PlatformTestUtil.waitWithEventsDispatching("the check must end", start::isDone, TIMEOUT_SECONDS);
        return start.get() ? null : context.getStartFailure();
    }

    public void testAFailedInstallationIsTriedOncePerRunOfTheIde() throws Exception {
        var bundle = new Bundle("lsptm", bundle("", "source.lsptm").url(), "0".repeat(64), List.of("*.lsptm"));

        bundles.installLater(bundle, null, getProject());
        assertEquals("without the TextMate plugin", List.of(), notifications);
        assertFalse(Files.exists(directory));

        var tries = new AtomicInteger();
        var support = new TextMateSupport() {
            @Override
            public boolean hasColors(@NotNull Collection<String> fileNames) {
                tries.incrementAndGet();
                return false;
            }

            @Override
            public boolean canRead(@NotNull Path directory) {
                return true;
            }

            @Override
            public void reload() {
                fail("nothing was installed");
            }
        };
        bundles.installLater(bundle, support, getProject());
        awaitNotification();
        bundles.installLater(bundle, support, getProject());
        // Installs after the second try, if there was one
        assertTrue(install(bundle("", "source.lsptm")));
        assertEquals(1, tries.get());
        assertSize(1, notifications);
    }

    public void testAnInstalledBundleIsNotDownloadedAgain() throws Exception {
        var bundle = bundle("", "source.lsptm");
        assertTrue(install(bundle));

        Files.delete(Path.of(URI.create(bundle.url())));

        var reloaded = new AtomicInteger();
        var ofThisIde = new InstalledTextMateBundles(directory);
        ofThisIde.loadInstalled(bundle, new TextMateSupport() {
            @Override
            public boolean hasColors(@NotNull Collection<String> fileNames) {
                ofThisIde.load();
                return true;
            }

            @Override
            public boolean canRead(@NotNull Path directory) {
                return true;
            }

            @Override
            public void reload() {
                reloaded.incrementAndGet();
            }
        });

        assertEquals("the bundle is loaded", 0, reloaded.get());
        assertEquals(List.of(), notifications);
        assertEquals(List.of(bundle.sha256()), children("lsptm"));
    }

    public void testTheUrlCanHaveAQuery() throws Exception {
        var bundle = bundle("", "source.lsptm");
        byte[] archive = Files.readAllBytes(Path.of(URI.create(bundle.url())));
        // A file: URL with a query can't be opened on Windows
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                exchange.sendResponseHeaders(200, archive.length);
                exchange.getResponseBody().write(archive);
            }
        });
        server.start();
        try {
            assertTrue(install(new Bundle("lsptm", "http://127.0.0.1:" + server.getAddress().getPort()
                    + "/a.vsix?a=b/c", bundle.sha256(), bundle.files())));
        } finally {
            server.stop(0);
        }
    }

    private void awaitNotification() {
        PlatformTestUtil.waitWithEventsDispatching("the user must be told", () -> !notifications.isEmpty(),
                TIMEOUT_SECONDS);
    }

    public void testABundleOfTheUserWins() throws Exception {
        Path ofUser = base.resolve("of user");
        writeBundle(ofUser, "source.user");
        var settings = Objects.requireNonNull(TextMateUserBundlesSettings.getInstance());

        assertTrue(install(bundle("extension/", "source.lsptm")));
        for (int round = 0; round < 10; round++) {
            settings.addBundle(ofUser.toString(), "user");
            reload();
            awaitScope("source.user");
            settings.disableBundle(ofUser.toString());
            reload();
            awaitScope("source.lsptm");
        }
    }

    public void testNothingIsInstalledIfTheIdeHasColors() throws Exception {
        Path ofUser = base.resolve("user");
        writeBundle(ofUser, "source.user");
        Objects.requireNonNull(TextMateUserBundlesSettings.getInstance()).addBundle(ofUser.toString(), "user");
        reload();
        awaitScope("source.user");

        assertFalse("a TextMate bundle", install(bundle("extension/", "source.lsptm")));
        var archive = archive("extension/", "source.lsptm");
        assertFalse("a file type of the IDE", install(new Bundle("xml", archive.toUri().toString(),
                DownloadUtils.sha256(archive), List.of("*.lsptm2", "*.xml"))));
        assertEquals(List.of(), bundles.list());
        assertFalse(Files.exists(directory));
    }

    public void testAnotherChecksumInstallsNothingAndTellsTheUser() throws Exception {
        var archive = archive("extension/", "source.lsptm");
        var bundle = new Bundle("lsptm", archive.toUri().toString(), "0".repeat(64), List.of("*.lsptm"));

        bundles.installLater(bundle, getProject());

        awaitNotification();
        assertEquals(LanguageServerBundle.message("textmate.bundle.failed.title"), notifications.get(0).getTitle());
        assertTrue(notifications.get(0).getContent(), notifications.get(0).getContent().contains("SHA-256"));
        assertEquals(List.of(), bundles.list());
        assertEquals("no temporary folder is left", List.of(), children("lsptm"));
    }

    public void testAConfigurationWhichTheIdeCannotReadIsLeftOut() throws Exception {
        Path archive = base.resolve("configurations.vsix");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            put(zip, "extension/package.json", """
                    {
                      "name": "test",
                      "contributes": {
                        "languages": [
                          { "id": "lsptm", "extensions": [".lsptm"], "configuration": "./good.json" },
                          { "id": "other", "extensions": [".lsptm3"], "configuration": "./wrong.json" }
                        ],
                        "grammars": [
                          { "language": "lsptm", "scopeName": "source.lsptm", "path": "./syntaxes/a.json" },
                          { "language": "other", "scopeName": "source.lsptm3", "path": "./syntaxes/a.json" }
                        ]
                      }
                    }
                    """);
            put(zip, "extension/good.json", "{\"comments\": {\"blockComment\": [\"<!\", \"!>\"]}}");
            // As the one of Expert for eex
            put(zip, "extension/wrong.json", "{\"comments\": {\"blockComment\": [[\"<!\", \"!>\"]]}}");
            put(zip, "extension/syntaxes/a.json", files("source.lsptm", "hello").get("syntaxes/a.json"));
        }
        var bundle = new Bundle("lsptm", archive.toUri().toString(), DownloadUtils.sha256(archive),
                List.of("*.lsptm"));

        assertTrue(install(bundle));
        // In a test, the IDE throws for a bundle which it reports to the user
        reload();

        awaitScope("source.lsptm");
        var languages = JsonParser.parseString(Files.readString(
                        directory.resolve("lsptm").resolve(bundle.sha256()).resolve("package.json")))
                .getAsJsonObject().getAsJsonObject("contributes").getAsJsonArray("languages");
        assertEquals("./good.json", languages.get(0).getAsJsonObject().get("configuration").getAsString());
        assertFalse(languages.get(1).getAsJsonObject().has("configuration"));
    }

    public void testSnippetsWhichTheIdeCannotReadAreLeftOut() throws Exception {
        Path archive = base.resolve("snippets.vsix");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            // The first as the one of Astro, without a language
            put(zip, "extension/package.json", """
                    {
                      "name": "test",
                      "contributes": {
                        "languages": [{ "id": "lsptm", "extensions": [".lsptm"], "configuration": "./good.json" }],
                        "grammars": [{ "language": "lsptm", "scopeName": "source.lsptm", "path": "./a.json" }],
                        "snippets": [
                          { "scope": "lsptm", "path": "./wrong.code-snippets" },
                          { "language": "lsptm", "path": "./good.code-snippets" }
                        ]
                      }
                    }
                    """);
            put(zip, "extension/good.json", "{\"comments\": {\"blockComment\": [\"<!\", \"!>\"]}}");
            put(zip, "extension/a.json", files("source.lsptm", "hello").get("syntaxes/a.json"));
            String snippets = "{\"page\": {\"prefix\": \"page\", \"body\": \"a page\"}}";
            put(zip, "extension/wrong.code-snippets", snippets);
            put(zip, "extension/good.code-snippets", snippets);
        }
        var bundle = new Bundle("lsptm", archive.toUri().toString(), DownloadUtils.sha256(archive),
                List.of("*.lsptm"));

        assertTrue(install(bundle));
        // In a test, the IDE throws for a bundle which it reports to the user
        reload();

        awaitScope("source.lsptm");
        var contributes = JsonParser.parseString(Files.readString(
                        directory.resolve("lsptm").resolve(bundle.sha256()).resolve("package.json")))
                .getAsJsonObject().getAsJsonObject("contributes");
        assertEquals("[{\"language\":\"lsptm\",\"path\":\"./good.code-snippets\"}]",
                contributes.getAsJsonArray("snippets").toString());
        assertTrue("the configuration stays", contributes.getAsJsonArray("languages").get(0).getAsJsonObject()
                .has("configuration"));
    }

    public void testTheLibrariesOfTheExtensionAreNotUnpacked() throws Exception {
        Path archive = base.resolve("libraries.vsix");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            put(zip, "extension/node_modules/", "");
            put(zip, "extension/node_modules/svelte/package.json", "{}");
            put(zip, "extension/my_node_modules/readme.md", "not a library");
            for (var file : files("source.lsptm", "hello").entrySet()) {
                put(zip, "extension/" + file.getKey(), file.getValue());
            }
        }
        var bundle = new Bundle("lsptm", archive.toUri().toString(), DownloadUtils.sha256(archive),
                List.of("*.lsptm"));

        assertTrue(install(bundle));

        assertSameElements(children("lsptm/" + bundle.sha256()), "package.json", "syntaxes", "my_node_modules");
    }

    public void testAnArchiveWithoutAManifestInstallsNothing() throws Exception {
        Path archive = base.resolve("empty.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            put(zip, "extension/readme.md", "none");
        }
        try {
            install(new Bundle("lsptm", archive.toUri().toString(), DownloadUtils.sha256(archive),
                    List.of("*.lsptm")));
            fail("there is no package.json");
        } catch (ExecutionException e) {
            assertEquals("empty.zip has no package.json", e.getCause().getCause().getMessage());
        }
        assertEquals(List.of(), bundles.list());
    }

    public void testAnArchiveWithABrokenGrammarInstallsNothing() throws Exception {
        var files = files("source.lsptm", "one");
        Path archive = base.resolve("broken.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            put(zip, "extension/package.json", files.get("package.json"));
            put(zip, "extension/syntaxes/a.json", "{ \"scopeName\": \"source.lsptm\", \"patterns\": [");
        }
        try {
            install(new Bundle("lsptm", archive.toUri().toString(), DownloadUtils.sha256(archive),
                    List.of("*.lsptm")));
            fail("the grammar is broken");
        } catch (ExecutionException e) {
            assertEquals("The IDE can't read the grammars", e.getCause().getCause().getMessage());
        }
        assertEquals(List.of(), bundles.list());
    }

    public void testTheTaskReadsTheBundle() {
        assertEquals(new Bundle("elixir", "https://example.com/a.vsix", "a".repeat(64), List.of("*.ex", "*.exs")),
                task("""
                        "bundle": "elixir", "url": "https://example.com/a.vsix", "sha256": "%s",
                        "files": ["*.ex", "*.exs"]""".formatted("A".repeat(64))).getBundle());
        for (String wrong : List.of("\"bundle\": \"../elixir\", \"sha256\": \"" + "a".repeat(64) + "\"",
                "\"bundle\": \"elixir\", \"sha256\": \"12\"", "\"bundle\": \"elixir\"")) {
            assertNull(wrong, task(wrong + ", \"url\": \"https://example.com/a.vsix\", \"files\": [\"*.ex\"]")
                    .getBundle());
        }
        assertNull("no files", task("\"bundle\": \"elixir\", \"url\": \"https://example.com/a.vsix\", \"sha256\": \""
                + "a".repeat(64) + "\"").getBundle());
    }

    private static @NotNull TextMateBundleTask task(@NotNull String keys) {
        InstallerTask start = ServerInstallerManager.getInstance().loadInstaller(JsonParser.parseString(
                "{\"name\": \"Test\", \"start\": {\"textMateBundle\": {" + keys + "}}}").getAsJsonObject()).getStart();
        return assertInstanceOf(start, TextMateBundleTask.class);
    }

    private boolean install(@NotNull Bundle bundle) throws Exception {
        return install(bundles, bundle);
    }

    private static boolean install(@NotNull InstalledTextMateBundles bundles, @NotNull Bundle bundle) throws Exception {
        var support = Objects.requireNonNull(TextMateSupport.getInstance());
        return CompletableFuture.supplyAsync(() -> {
            try {
                return bundles.install(bundle, support, new EmptyProgressIndicator());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, AppExecutorUtil.getAppExecutorService()).get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static void reload() {
        var reload = ApplicationManager.getApplication().executeOnPooledThread(
                () -> Objects.requireNonNull(TextMateSupport.getInstance()).reload());
        PlatformTestUtil.waitWithEventsDispatching("the bundles must load", reload::isDone, TIMEOUT_SECONDS);
        try {
            reload.get();
        } catch (InterruptedException | ExecutionException e) {
            throw new AssertionError("the bundles must load", e);
        }
    }

    private static void awaitScope(@NotNull String scope) {
        PlatformTestUtil.waitWithEventsDispatching("the grammar must be " + scope, () -> {
            var descriptor = TextMateService.getInstance().getLanguageDescriptorByFileName("a.lsptm");
            // The scope is null while the bundles load
            return descriptor != null && scope.equals(Objects.toString(descriptor.getRootScopeName(), null));
        }, TIMEOUT_SECONDS);
    }

    private @NotNull List<String> children(@NotNull String name) throws IOException {
        try (var children = Files.list(directory.resolve(name))) {
            return children.map(child -> child.getFileName().toString()).toList();
        }
    }

    private @NotNull Bundle bundle(@NotNull String root, @NotNull String scope) throws IOException {
        return bundle(root, scope, "hello");
    }

    private @NotNull Bundle bundle(@NotNull String root, @NotNull String scope, @NotNull String keyword)
            throws IOException {
        Path archive = archive(root, scope, keyword);
        return new Bundle("lsptm", archive.toUri().toString(), DownloadUtils.sha256(archive), List.of("*.lsptm"));
    }

    private @NotNull Path archive(@NotNull String root, @NotNull String scope) throws IOException {
        return archive(root, scope, "hello");
    }

    private @NotNull Path archive(@NotNull String root, @NotNull String scope, @NotNull String keyword)
            throws IOException {
        Path archive = base.resolve(scope + keyword + ".vsix");
        try (var zip = new ZipOutputStream(Files.newOutputStream(archive))) {
            put(zip, "[Content_Types].xml", "<Types/>");
            for (var file : files(scope, keyword).entrySet()) {
                put(zip, root + file.getKey(), file.getValue());
            }
        }
        return archive;
    }

    private static void writeBundle(@NotNull Path folder, @NotNull String scope) throws IOException {
        for (var file : files(scope, "hello").entrySet()) {
            Path path = folder.resolve(file.getKey());
            Files.createDirectories(path.getParent());
            Files.writeString(path, file.getValue());
        }
    }

    private static void put(@NotNull ZipOutputStream zip, @NotNull String name, @NotNull String content)
            throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static @NotNull Map<String, String> files(@NotNull String scope, @NotNull String keyword) {
        return Map.of("package.json", """
                {
                  "name": "test",
                  "version": "1.0.0",
                  "contributes": {
                    "languages": [{ "id": "lsptm", "extensions": [".lsptm"] }],
                    "grammars": [{ "language": "lsptm", "scopeName": "%s", "path": "./syntaxes/a.json" }]
                  }
                }
                """.formatted(scope), "syntaxes/a.json", """
                {
                  "scopeName": "%s",
                  "patterns": [{ "name": "keyword.control", "match": "%s" }]
                }
                """.formatted(scope, keyword));
    }
}
