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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.util.io.HttpRequests;
import com.intellij.util.system.CpuArch;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersion;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionRange;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import java.io.IOException;
import java.util.Comparator;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.StreamSupport;

/**
 * Finds the archive of the newest release of Node.js for this platform, which a server supports, with its checksum, as
 * nodejs.org lists them (#3017).
 */
@ApiStatus.Internal
public class NodejsFetcher implements AssetFetcher {

    private static final Logger LOGGER = LoggerFactory.getLogger(NodejsFetcher.class);

    private static final String DIST_URL = "https://nodejs.org/dist/";

    // Not v27.0.0-alpha.0.6.0, which the list has too
    private static final Pattern RELEASE = Pattern.compile("v\\d{1,9}\\.\\d{1,9}\\.\\d{1,9}");
    // A line of SHASUMS256.txt
    private static final Pattern CHECKSUM = Pattern.compile("(?<checksum>[0-9a-f]{64}) [ *](?<file>\\S+)");

    private final @Nullable String versions;
    private final boolean current;
    private final @NotNull String distUrl;
    private final @Nullable Platform platform;

    /**
     * Creates the fetcher.
     *
     * @param versions the versions which the server supports, as {@code >=22 <25}, or null for any.
     * @param current  true for the newest release, and false for the newest one with long-term support.
     */
    public NodejsFetcher(@Nullable String versions, boolean current) {
        this(versions, current, DIST_URL, Platform.of(LanguageServerTemplate.OS_KEY, CpuArch.CURRENT));
    }

    /**
     * For the tests: the releases which the given URL lists, for the given platform.
     *
     * @param distUrl  the URL of the releases, which ends with a slash.
     * @param platform the platform, or null for one which Node.js has no archive for.
     */
    NodejsFetcher(@Nullable String versions, boolean current, @NotNull String distUrl, @Nullable Platform platform) {
        this.versions = versions;
        this.current = current;
        this.distUrl = distUrl;
        this.platform = platform;
    }

    /**
     * Returns true if Node.js has an archive for this platform.
     */
    static boolean isPlatformSupported() {
        return Platform.of(LanguageServerTemplate.OS_KEY, CpuArch.CURRENT) != null;
    }

    /**
     * How Node.js names its archive for a platform.
     *
     * @param key    its name in the {@code files} of a release, as {@code osx-arm64-tar}.
     * @param suffix the end of the name of the archive, as {@code darwin-arm64.tar.xz}.
     */
    record Platform(@NotNull String key, @NotNull String suffix) {

        /**
         * Returns the platform of the given OS and CPU, or null if Node.js has no archive for it.
         */
        static @Nullable Platform of(@Nullable String os, @NotNull CpuArch cpu) {
            String arch = cpu == CpuArch.X86_64 ? "x64" : cpu == CpuArch.ARM64 ? "arm64" : null;
            if (os == null || arch == null) {
                return null;
            }
            return switch (os) {
                case "windows" ->
                        new Platform("win-" + arch + "-zip", "win-" + arch + ".zip");
                case "mac" ->
                        new Platform("osx-" + arch + "-tar", "darwin-" + arch + ".tar.xz");
                case "unix" -> new Platform("linux-" + arch, "linux-" + arch + ".tar.xz");
                default -> null;
            };
        }
    }

    @Override
    public @Nullable String getDownloadUrl(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                           @NotNull Function<JsonObject, Boolean> assetMatcher,
                                           @NotNull Reporter reporter) {
        FoundAsset found = findAsset(releaseMatcher, assetMatcher, reporter);
        return found != null ? found.downloadUrl() : null;
    }

    /**
     * Finds the archive of the newest release, with its version and its checksum. An archive without a checksum isn't
     * found: nothing would tell a damaged one.
     */
    @Override
    public @Nullable FoundAsset findAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                          @NotNull Function<JsonObject, Boolean> assetMatcher,
                                          @NotNull Reporter reporter) {
        return find(reporter, Level.WARN);
    }

    private @Nullable FoundAsset find(@NotNull Reporter reporter, @NotNull Level failureLevel) {
        if (platform == null) {
            return fail("Node.js has no archive for this platform: " + LanguageServerTemplate.OS_KEY + ", "
                    + CpuArch.CURRENT.name(), reporter);
        }
        var range = versions != null ? RuntimeVersionRange.parse(versions) : null;
        if (versions != null && range == null) {
            return fail("The version '" + versions + "' of the nodejs of the installer isn't a range, as >=22 <25",
                    reporter);
        }
        String url = distUrl + "index.json";
        try {
            reporter.setText("> Loading the releases of Node.js: " + url);
            var release = findRelease(JsonParser.parseString(HttpRequests.request(url).readString(null)), range);
            reporter.checkCanceled();
            if (release.isEmpty()) {
                return fail("Node.js has no " + (current ? "" : "LTS ") + "release for this platform"
                        + (versions != null ? " with a version " + versions : ""), reporter);
            }
            String tag = release.get();
            String file = "node-" + tag + "-" + platform.suffix();
            url = distUrl + tag + "/SHASUMS256.txt";
            reporter.setText("> Loading the checksums of Node.js " + tag + ": " + url);
            var checksum = findChecksum(HttpRequests.request(url).readString(null), file);
            reporter.checkCanceled();
            return checksum.isPresent()
                    ? new FoundAsset(distUrl + tag + "/" + file, tag.substring(1), null, checksum.get())
                    : fail("There is no checksum of " + file + " in " + url, reporter);
        } catch (IOException | JsonParseException e) {
            LOGGER.atLevel(failureLevel).setCause(e).log("Cannot read {}", url);
            return fail("The releases of Node.js can't be read from " + url + ": " + e.getMessage(), reporter);
        }
    }

    // Each lookup reads the list again. The daily check for a newer release says nothing when it can't, as offline
    @Override
    public @Nullable FoundAsset findLatestAsset(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                                @NotNull Function<JsonObject, Boolean> assetMatcher,
                                                @NotNull Reporter reporter) {
        return find(reporter, Level.DEBUG);
    }

    @Override
    public @NotNull String getLookup(@NotNull Function<JsonObject, Boolean> releaseMatcher,
                                     @NotNull Function<JsonObject, Boolean> assetMatcher) {
        return "nodejs:" + (current ? "current" : "lts") + ":" + (versions != null ? versions : "");
    }

    @Override
    public @NotNull String getSource() {
        return "nodejs.org";
    }

    private static @Nullable FoundAsset fail(@NotNull String reason, @NotNull Reporter reporter) {
        reporter.setText(reason);
        reporter.addFailureReason(reason);
        return null;
    }

    /**
     * Returns the tag of the newest release which the server supports and which has an archive for the platform.
     */
    private @NotNull Optional<String> findRelease(@NotNull JsonElement index, @Nullable RuntimeVersionRange range) {
        JsonArray releases = index.isJsonArray() ? index.getAsJsonArray() : new JsonArray();
        return StreamSupport.stream(releases.spliterator(), false)
                .filter(JsonElement::isJsonObject)
                .map(JsonElement::getAsJsonObject)
                .filter(release -> current || isLts(release))
                .filter(this::hasArchive)
                .map(release -> JSONUtils.getString(release, "version"))
                .filter(tag -> tag != null && RELEASE.matcher(tag).matches())
                .filter(tag -> range == null || range.contains(versionOf(tag)))
                .max(Comparator.comparing(NodejsFetcher::versionOf));
    }

    private static @NotNull RuntimeVersion versionOf(@NotNull String tag) {
        return RuntimeVersion.of(tag.substring(1));
    }

    /**
     * Returns whether the given release has long-term support: its {@code lts} is then a name, and else false.
     */
    private static boolean isLts(@NotNull JsonObject release) {
        JsonElement lts = release.get("lts");
        return lts != null && lts.isJsonPrimitive() && lts.getAsJsonPrimitive().isString();
    }

    private boolean hasArchive(@NotNull JsonObject release) {
        return platform != null && release.get("files") instanceof JsonArray files
                && StreamSupport.stream(files.spliterator(), false)
                .anyMatch(file -> file.isJsonPrimitive() && platform.key().equals(file.getAsString()));
    }

    private static @NotNull Optional<String> findChecksum(@NotNull String checksums, @NotNull String file) {
        return checksums.lines()
                .map(CHECKSUM::matcher)
                .filter(line -> line.matches() && file.equals(line.group("file")))
                .map(line -> line.group("checksum"))
                .findFirst();
    }
}
