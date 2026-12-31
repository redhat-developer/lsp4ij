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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import com.google.gson.JsonObject;
import com.intellij.execution.ui.ConsoleViewContentType;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.ExceptionUtil;
import com.intellij.util.system.CpuArch;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.installation.definition.InstallerTask;
import com.redhat.devtools.lsp4ij.installation.definition.SecretRedactor;
import com.redhat.devtools.lsp4ij.installation.definition.ServerInstallerDescriptor;
import com.redhat.devtools.lsp4ij.installation.download.AssetFetcher;
import com.redhat.devtools.lsp4ij.installation.download.DownloadUtils;
import com.redhat.devtools.lsp4ij.installation.download.GitHubAssetFetcher;
import com.redhat.devtools.lsp4ij.installation.download.Reporter;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.server.definition.launching.CommandUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * <pre>
 *     "download": {
 *       "name": "Download Camel Language Server",
 *       "url": "https://repo1.maven.org/maven2/com/github/camel-tooling/camel-lsp-server/1.31.0/camel-lsp-server-1.31.0.jar",
 *       "output": {
 *         "dir": "$USER_HOME$/.lsp4ij/lsp/camel-lsp-server"
 *       },
 *       "onSuccess": {
 *         "configureServer": {
 *           "name": "Configure Camel Language Server command",
 *           "command": "java -jar \"${output.dir}/${output.file.name}\"",
 *           "update": true
 *         }
 *       }
 *     }
 * </pre>
 */
public class DownloadTask extends InstallerTask {

    private static final Logger LOGGER = LoggerFactory.getLogger(DownloadTask.class);

    private final @Nullable String downloadUrl;
    private final @Nullable DownloadTask.AssetFetcherInfo assetFetcherInfo;
    private final @Nullable DownloadTask.@Nullable OutputInfo outputInfo;
    // The checksum of the file of the 'url', or null if the installer gives none
    private final @Nullable String sha256;

    public DownloadTask(@Nullable String id,
                        @Nullable String name,
                        @Nullable InstallerTask onFail,
                        @Nullable InstallerTask onSuccess,
                        @Nullable String downloadUrl,
                        @Nullable DownloadTask.AssetFetcherInfo assetFetcherInfo,
                        @Nullable OutputInfo outputInfo,
                        @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        this(id, name, onFail, onSuccess, downloadUrl, null, assetFetcherInfo, outputInfo, serverInstallerDeclaration);
    }

    /**
     * Creates a download which checks the file of its {@code url} (#3017).
     *
     * @param sha256 the SHA-256 checksum of the file of the {@code url}, in hexadecimal, or null to not check it. No
     *               file matches another text, as an empty one: a mistake in it never installs a file unchecked.
     */
    @ApiStatus.Internal
    public DownloadTask(@Nullable String id,
                        @Nullable String name,
                        @Nullable InstallerTask onFail,
                        @Nullable InstallerTask onSuccess,
                        @Nullable String downloadUrl,
                        @Nullable String sha256,
                        @Nullable DownloadTask.AssetFetcherInfo assetFetcherInfo,
                        @Nullable OutputInfo outputInfo,
                        @NotNull ServerInstallerDescriptor serverInstallerDeclaration) {
        super(id, name, onFail, onSuccess, serverInstallerDeclaration);
        this.downloadUrl = downloadUrl;
        this.assetFetcherInfo = assetFetcherInfo;
        this.outputInfo = outputInfo;
        this.sha256 = sha256;
    }

    private static String extractFileName(String url) {
        // The query and the fragment of the URL, as a token, aren't part of the name: a '?' can't be in a file name on
        // Windows, and an archive is recognized by the extension of its name (#2206)
        int end = url.length();
        int query = url.indexOf('?');
        if (query >= 0) {
            end = query;
        }
        int fragment = url.indexOf('#');
        if (fragment >= 0 && fragment < end) {
            end = fragment;
        }
        String path = url.substring(0, end);
        int slash = path.lastIndexOf('/');
        if (slash < 0 || slash == path.length() - 1) return "";
        return path.substring(slash + 1);
    }

    @Override
    public boolean run(@NotNull InstallerContext context) {
        String outputDirectory = outputInfo != null ? outputInfo.dir() : null;
        String property = outputDirectory != null ? context.getUnresolvedPropertyOfPath(outputDirectory) : null;
        if (property != null) {
            // Before the download, which would go into a folder with the name of the property (#2868)
            String error = "The output.dir '" + outputDirectory + "' has "
                    + context.describeUnresolvedProperty(property);
            context.printError(error);
            context.addErrorMessage(StringUtil.escapeXmlEntities(error));
            return false;
        }
        String installer = getServerInstallerDeclaration().getName();
        long lookupStart = System.nanoTime();
        DownloadUrl found = getDownloadUrl(context);
        long lookupMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - lookupStart);
        String downloadUrl = found.url();
        try {
            if (downloadUrl == null) {
                if (!found.failureReasons().isEmpty()) {
                    // The asset fetcher said in the console why it gave no URL, as when the rate limit of the GitHub
                    // API is reached: the notification says it too, instead of asking for a url or a github.asset
                    // which matches the platform (#2188)
                    context.addErrorMessage(found.failureReasons().stream()
                            .map(reason -> "<p>" + StringUtil.escapeXmlEntities(reason) + "</p>")
                            .collect(Collectors.joining()));
                    return false;
                }
                LOGGER.warn("Installer '{}': no download URL for the OS {} and the architecture {}",
                        installer, LanguageServerTemplate.OS_KEY, CpuArch.CURRENT.name().toLowerCase());
                // language=html
                String htmlError = """
                        <p>Unable to retrieve the download URL for your platform <code>%s</code> and architecture <code>%s</code>.</p>
                        <p>You must define a valid <a href="https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#unique-url">url</a>
                        or <a href="https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#github-asset-download">github.asset</a>
                        in your <code>installer.json</code>, matching your OS and architecture.</p>
                        """.formatted(LanguageServerTemplate.OS_KEY, CpuArch.CURRENT.name().toLowerCase());
                printLoggedError(htmlError, context);
                context.addErrorMessage(htmlError);
                return false;
            }
            context.print("> Downloading asset: " + downloadUrl);

            // Extract filename from URL
            String originFileName = extractFileName(downloadUrl);
            if (originFileName.isEmpty()) {
                printLoggedError("Cannot extract file name from URL.", context);
                LOGGER.warn("Installer '{}': cannot extract the file name from the download URL {}", installer,
                        SecretRedactor.redact(downloadUrl));
                return false;
            }

            Path tempDir = Files.createTempDirectory("lsp4ij-downloads");
            Path downloadedAsset = tempDir.resolve(originFileName);

            // Download with progress
            long downloadStart = System.nanoTime();
            DownloadUtils.download(downloadUrl, downloadedAsset, context.getProgressIndicator());
            LOGGER.info("Installer '{}' downloaded {} ({} bytes) in {} ms; its URL comes from {} ({} ms)",
                    installer,
                    // A URL can hold a secret, as a token in its query or a password in its user info
                    SecretRedactor.redact(downloadUrl),
                    Files.size(downloadedAsset),
                    TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - downloadStart),
                    found.source(),
                    lookupMillis);
            context.print("\nDownloaded asset done in " + downloadedAsset.toString());
            if (found.sha256() != null && !hasChecksum(downloadedAsset, found.sha256(), context)) {
                // Before anything of it is extracted or replaces the server which is installed
                NioFiles.deleteRecursively(tempDir);
                return false;
            }

            // Create output directory where downloaded file must be extracted
            String dir = getDir();
            // Resolve ${key} variables before IntelliJ macros so that properties
            // like ${serverDist} defined in installer.json can be used in output.dir
            dir = context.resolveValues(dir);
            var project = context.getProject();
            String resolvedDir = CommandUtils.resolveCommandLine(dir, project);
            Path outputDir = Paths.get(resolvedDir);
            Files.createDirectories(outputDir);

            String outputFileName = outputInfo != null ? outputInfo.fileName() : null;
            Path decompressedDir = null;
            boolean extracted = false;
            var decompressor = DownloadUtils.getDecompressor(downloadedAsset);
            if (decompressor != null) {
                context.print("> Extracting asset in " + outputDir.toString());
                decompressedDir = decompressor.decompress(downloadedAsset, outputDir);
                Files.deleteIfExists(downloadedAsset);
                context.print("Extracted asset done");
                extracted = true;
            }

            if (extracted) {
                // Downloaded asset is a zip, tar, etc file
                if (decompressedDir != null && Files.isDirectory(decompressedDir)) {
                    if (outputInfo != null && outputInfo.stripRootFolder()) {
                        // The content of the root folder of the archive, as perllsp-0.17.0-x86_64-apple-darwin/, goes
                        // into the dir itself, so the server is found at the same place from one version to the next
                        moveContentInto(decompressedDir, outputDir);
                    } else {
                        // The extracted downloaded asset is a directory, adjust the dir where the server will be hosted
                        var decompressFolderName = decompressedDir.getName(decompressedDir.getNameCount() - 1);
                        dir = dir + "/" + decompressFolderName;
                        outputDir = outputDir.resolve(decompressFolderName);
                    }
                }
            } else {
                // Downloaded asset is a simple file (ex: *.jar file)
                // Copy downloaded file in the output dir
                File downloadedFile = downloadedAsset.toFile();
                if (outputFileName == null) {
                    // Here there is no declaration of file/name:
                    // "file" :{
                    //    "name": "foo.java"
                    // }
                    // the file name becomes the downloaded file name
                    outputFileName = downloadedFile.getName();
                }
                Path outputFile = outputDir.resolve(outputFileName);
                // Delete old server file which has been previously installed.
                Files.deleteIfExists(outputFile);

                context.print("> Copy downloaded asset '" + downloadedFile.getName() + "' in " + outputFile.toString());
                FileUtil.copy(downloadedFile, outputFile.toFile());
                Files.deleteIfExists(downloadedAsset);
            }
            // Update ${output.dir} property
            context.putProperty("output.dir", dir);

            if (outputFileName != null) {
                // Update ${output.file.name} property
                context.putProperty("output.file.name", outputFileName);

                Path exeFile = outputDir.resolve(outputFileName);
                if (!Files.exists(exeFile)) {
                    // language=HTML
                    String htmlError = """
                            <p>The file name <code>%s</code> specified in <a href='https://github.com/redhat-developer/lsp4ij/blob/main/docs/Installer.md#output-customization'><code>output.file.name</code></a>
                             for your platform <code>%s</code> and architecture <code>%s</code>
                            was not found in the downloaded archive at <code>%s</code>.</p>
                            <p>Please update the <code>output.file.name</code> section of your <code>installer.json</code> to correctly match your OS and architecture.</p>
                            """.formatted(outputFileName, LanguageServerTemplate.OS_KEY, CpuArch.CURRENT.name().toLowerCase(), outputDir.toString());
                    printLoggedError(htmlError, context);
                    context.addErrorMessage(htmlError);
                    LOGGER.warn("Installer '{}': the file {} of output.file.name isn't in {}", installer,
                            outputFileName, outputDir);
                    return false;
                }
                if (outputInfo != null && outputInfo.executable()) {
                    // Set executable permission
                    context.print("> Setting executable permission for: " + exeFile.toString());
                    FileUtil.setExecutable(exeFile.toFile());

                }
            }
            context.addInfoMessage("Server has been downloaded correctly in '" + outputDir.toString() + "'");
            // What was installed, for the check of a newer release (#2835): a download of its 'url' only, and a release
            // which isn't known, as the 'url' of a fallback, leave nothing to compare, and the server shows no update
            String lookup = assetFetcherInfo != null
                    ? assetFetcherInfo.assetFetcher().getLookup(assetFetcherInfo.releaseMatcher(),
                    assetFetcherInfo.assetMatcher()) : null;
            context.addDownloadedRelease(new InstallerContext.DownloadedRelease(lookup,
                    lookup != null ? found.release() : null));
            if (found.fallback()) {
                // Not only a line of the output: the fixed version of the 'url' may be much older than the latest
                // release, and nothing else would say that it was installed instead (#1961)
                context.addWarningMessage(getFallbackWarning(found));
            } else if (found.withoutApi()) {
                // The latest release, as without the failure: what the GitHub API said, as its rate limit and where a
                // token raises it, is told all the same (#2834)
                context.addInfoMessage(getWithoutApiMessage(found));
            }
            return true;
        } catch (ProcessCanceledException e) {
            // Progress indicator was cancelled
            return false;
        } catch (Exception e) {
            context.addErrorMessage("Download server failed: " + e.getMessage());
            printLoggedError("Download server failed: " + ExceptionUtil.getThrowableText(e), context);
            // The text of the exception, with its stack, can have the URL too
            LOGGER.warn("Installer '{}': the download of {} failed\n{}", installer, SecretRedactor.redact(downloadUrl),
                    SecretRedactor.redact(ExceptionUtil.getThrowableText(e)));
            return false;
        }
    }

    /**
     * Returns whether the given file, which was downloaded, has the given SHA-256 checksum, and says it if it doesn't.
     */
    private boolean hasChecksum(@NotNull Path file,
                                @NotNull String expected,
                                @NotNull InstallerContext context) throws IOException {
        String actual = DownloadUtils.sha256(file);
        if (actual.equalsIgnoreCase(expected.trim())) {
            context.print("The SHA-256 checksum matches: " + actual);
            return true;
        }
        String error = "The SHA-256 checksum of " + file.getFileName() + " is " + actual + ", and not "
                + (expected.isBlank() ? "known for this platform" : expected.trim())
                + ". The file may be damaged, or not the expected one, so it wasn't installed.";
        printLoggedError(error, context);
        context.addErrorMessage(StringUtil.escapeXmlEntities(error));
        LOGGER.warn("Installer '{}': {}", getServerInstallerDeclaration().getName(), error);
        return false;
    }

    /**
     * Prints the given error, which this task logs itself, with what it downloaded: the IDE's log gets the printed
     * error at DEBUG only, so that it doesn't have it twice.
     *
     * @param error   the error.
     * @param context the installer context.
     */
    private static void printLoggedError(@NotNull String error, @NotNull InstallerContext context) {
        context.print(error, ConsoleViewContentType.ERROR_OUTPUT, Level.FINE);
    }

    /**
     * Moves the content of the given folder into the given parent folder, replacing what is there under the same names,
     * as the files of an earlier install, and deletes the folder.
     */
    private static void moveContentInto(@NotNull Path folder, @NotNull Path parent) throws IOException {
        // Renamed first, since it can hold a file or a folder of its own name
        Path renamed = Files.move(folder, folder.resolveSibling(folder.getFileName() + "-" + UUID.randomUUID()));
        try (Stream<Path> children = Files.list(renamed)) {
            for (Path child : children.toList()) {
                Path target = parent.resolve(child.getFileName().toString());
                NioFiles.deleteRecursively(target);
                Files.move(child, target);
            }
        }
        Files.delete(renamed);
    }

    private String getDir() {
        String dir = outputInfo != null ? outputInfo.dir() : null;
        if (dir == null) {
            dir = "$USER_HOME$/.lsp4ij/" + UUID.randomUUID();
        }
        return dir;
    }

    /**
     * Returns the warning which says that the 'url' of the download was installed, as its lookup of the latest release
     * found none, with the reasons which the lookup gave, as the rate limit of the GitHub API.
     */
    private static @NotNull String getFallbackWarning(@NotNull DownloadUrl found) {
        // language=html
        var warning = new StringBuilder("<p>The latest release could not be found")
                .append(" (").append(StringUtil.escapeXmlEntities(found.lookup())).append("), so the fixed ")
                .append("<code>url</code> of the installer was downloaded, which may be an older version: <code>")
                .append(StringUtil.escapeXmlEntities(SecretRedactor.redact(Objects.requireNonNull(found.url()))))
                .append("</code>. Reinstall the server later to get the latest release.</p>");
        found.failureReasons().forEach(reason -> warning.append("<p>")
                .append(StringUtil.escapeXmlEntities(reason)).append("</p>"));
        return warning.toString();
    }

    /**
     * Returns the message which says that the asset of the latest release was downloaded from GitHub without the GitHub
     * API, which gave no releases, with the reasons which the GitHub API gave, as its rate limit.
     */
    private static @NotNull String getWithoutApiMessage(@NotNull DownloadUrl found) {
        // language=html
        var message = new StringBuilder("<p>The GitHub API gave no releases, so the asset of the latest release was ")
                .append("downloaded from GitHub without it: <code>")
                .append(StringUtil.escapeXmlEntities(SecretRedactor.redact(Objects.requireNonNull(found.url()))))
                .append("</code>.</p>");
        found.failureReasons().forEach(reason -> message.append("<p>")
                .append(StringUtil.escapeXmlEntities(reason)).append("</p>"));
        return message.toString();
    }

    private @NotNull DownloadUrl getDownloadUrl(@NotNull InstallerContext context) {
        if (assetFetcherInfo == null) {
            return new DownloadUrl(downloadUrl, "its 'url'", List.of(), false, "", false, null, sha256);
        }
        AssetFetcher assetFetcher = assetFetcherInfo.assetFetcher();
        var reporter = new FailureReasonsReporter(context, new ArrayList<>());
        AssetFetcher.FoundAsset asset = assetFetcher.findAsset(assetFetcherInfo.releaseMatcher(),
                assetFetcherInfo.assetMatcher(),
                reporter);
        String url = asset != null ? asset.downloadUrl() : null;
        if (url != null) {
            return new DownloadUrl(url, assetFetcher.getSource(), List.of(), false, "", false, asset.release(),
                    asset.sha256());
        }
        if (assetFetcher instanceof GitHubAssetFetcher github) {
            // The latest release, which GitHub serves without its API, rather than the fixed 'url', which may be much
            // older, or nothing, when there's no 'url' (#2834)
            url = github.getLatestReleaseDownloadUrl(assetFetcherInfo.releaseMatcher(),
                    assetFetcherInfo.assetMatcher(),
                    reporter);
            if (url != null) {
                return new DownloadUrl(url, github.getSource(), List.copyOf(reporter.failureReasons()), false, "",
                        true, null, null);
            }
        }
        context.print("Cannot retrieve url from 'github/asset', 'maven', 'nodejs', fallback to the 'url' "
                + "JSON property");
        LOGGER.info("Installer '{}': no download URL from {}; falling back to the 'url' of the download: {}",
                getServerInstallerDeclaration().getName(),
                assetFetcher.getSource(),
                downloadUrl != null ? SecretRedactor.redact(downloadUrl) : "none");
        return new DownloadUrl(downloadUrl, "its 'url', since its 'github', 'maven' or 'nodejs' gave none",
                List.copyOf(reporter.failureReasons()), true, assetFetcher.getSource(), false, null,
                sha256);
    }

    /**
     * The URL of a download, and where it comes from, for the log.
     *
     * @param url            the URL of the download, or null if there is none.
     * @param source         where the URL comes from.
     * @param failureReasons the messages which explain why the asset fetcher gave no URL, as the rate limit of the
     *                       GitHub API, for the notification, or an empty list if it gave one or didn't explain.
     * @param fallback       true if the URL is the 'url' of the download, as the asset fetcher gave none.
     * @param lookup         where the asset fetcher which gave no URL looked, for the warning of a fallback.
     * @param withoutApi     true if the URL is that of the asset of the latest release on GitHub, as the GitHub API
     *                       gave no releases.
     * @param release        the release of the asset which the asset fetcher found, as the tag of a GitHub release,
     *                       or null if the URL comes from elsewhere, or the fetcher doesn't know it.
     * @param sha256         the SHA-256 checksum which the file must have, or null if none is known (#3017).
     */
    private record DownloadUrl(@Nullable String url,
                               @NotNull String source,
                               @NotNull List<String> failureReasons,
                               boolean fallback,
                               @NotNull String lookup,
                               boolean withoutApi,
                               @Nullable String release,
                               @Nullable String sha256) {
    }

    /**
     * Reports to the given context, and adds the failure reasons of an asset fetcher to the given list, which the
     * notification shows when the download has no URL.
     *
     * @param context        the installer context.
     * @param failureReasons the failure reasons that the asset fetcher reports.
     */
    private record FailureReasonsReporter(@NotNull InstallerContext context,
                                          @NotNull List<String> failureReasons) implements Reporter {

        @Override
        public void setText(@NotNull String text) {
            context.setText(text);
        }

        @Override
        public void setText(@NotNull String text, @NotNull Exception e) {
            context.setText(text, e);
        }

        @Override
        public void addFailureReason(@NotNull String reason) {
            failureReasons.add(reason);
        }

        @Override
        public void checkCanceled() {
            context.checkCanceled();
        }
    }

    /**
     * Returns how this task looks up what it downloads, which the check for a newer release looks up again (#2835),
     * or null if it downloads its {@code url} only.
     *
     * @return how this task looks up what it downloads, or null.
     */
    @ApiStatus.Internal
    public @Nullable AssetFetcherInfo getAssetFetcherInfo() {
        return assetFetcherInfo;
    }

    public record AssetFetcherInfo(@NotNull AssetFetcher assetFetcher,
                                   @NotNull Function<JsonObject, Boolean> releaseMatcher,
                                   @NotNull Function<JsonObject, Boolean> assetMatcher) {
    }

    public record OutputInfo(@Nullable String dir,
                             @Nullable String fileName,
                             boolean executable,
                             boolean stripRootFolder) {
    }

}
