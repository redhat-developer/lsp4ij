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

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationType;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.util.io.Decompressor;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.ServerMessageHandler;
import com.redhat.devtools.lsp4ij.installation.download.DownloadUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static com.intellij.openapi.util.text.StringUtil.escapeXmlEntities;

/**
 * The TextMate bundles which the installers of the servers installed for the colors of their files, in
 * {@code ~/.lsp4ij/textmate/<name>/<checksum of the archive>} (#3045).
 */
@ApiStatus.Internal
public final class InstalledTextMateBundles {

    private static final Logger LOGGER = LoggerFactory.getLogger(InstalledTextMateBundles.class);

    private static final Pattern NAME = Pattern.compile("[a-z0-9][a-z0-9-]*");
    private static final Pattern SHA256 = Pattern.compile("[0-9a-fA-F]{64}");
    private static final Pattern LIBRARIES = Pattern.compile("(?:^|[/\\\\])node_modules(?:[/\\\\]|$)");
    private static final String MANIFEST = "package.json";
    private static final String TEMP_PREFIX = ".tmp-";

    /**
     * A bundle to install.
     *
     * @param name   the name of its folder, as {@code elixir}.
     * @param url    the archive of a VS Code extension with the grammars, as a {@code .vsix}.
     * @param sha256 the checksum of the archive.
     * @param files  the names of the files which it colors, as {@code *.ex}: nothing is installed if the IDE has
     *               colors for one of them.
     */
    public record Bundle(@NotNull String name,
                         @NotNull String url,
                         @NotNull String sha256,
                         @NotNull List<String> files) {

        public Bundle {
            if (!NAME.matcher(name).matches()) {
                throw new IllegalArgumentException("'" + name + "' isn't the name of a bundle, as elixir-1");
            }
            if (!SHA256.matcher(sha256).matches()) {
                throw new IllegalArgumentException("'" + sha256 + "' isn't a SHA-256 checksum");
            }
            sha256 = sha256.toLowerCase(Locale.ROOT);
            files = List.copyOf(files);
        }
    }

    /**
     * An installed bundle.
     *
     * @param name      its name.
     * @param directory the folder with its {@code package.json}.
     */
    public record InstalledBundle(@NotNull String name, @NotNull Path directory) {
    }

    private final @NotNull Path directory;
    // The bundles which this IDE installs, or tried to: the next start of the IDE tries again
    private final Set<Bundle> tried = ConcurrentHashMap.newKeySet();
    // The checksum by the name of the bundles which the installers of this IDE want
    private final Map<String, String> wanted = new ConcurrentHashMap<>();
    // The folders of the bundles which this IDE read last
    private volatile @NotNull Set<Path> loaded = Set.of();

    public InstalledTextMateBundles() {
        this(Path.of(System.getProperty("user.home"), ".lsp4ij", "textmate"));
    }

    @VisibleForTesting
    public InstalledTextMateBundles(@NotNull Path directory) {
        this.directory = directory;
    }

    public static @NotNull InstalledTextMateBundles getInstance() {
        return ApplicationManager.getApplication().getService(InstalledTextMateBundles.class);
    }

    /**
     * Returns the installed bundles, each in the version which an installer of this IDE wants, or else in the one which
     * was installed last, as by another IDE with another version of LSP4IJ.
     */
    public @NotNull List<InstalledBundle> list() {
        List<InstalledBundle> bundles = new ArrayList<>();
        for (Path folder : listFolders(directory)) {
            String name = folder.getFileName().toString();
            var versions = listVersions(folder);
            versions.stream()
                    .filter(version -> version.getFileName().toString().equals(wanted.get(name)))
                    .findFirst()
                    .or(() -> versions.stream().findFirst())
                    .ifPresent(version -> bundles.add(new InstalledBundle(name, version)));
        }
        return bundles;
    }

    /**
     * Returns the installed bundles for the TextMate plugin, which loads them.
     */
    @NotNull List<InstalledBundle> load() {
        var bundles = list();
        loaded = bundles.stream().map(InstalledBundle::directory).collect(Collectors.toUnmodifiableSet());
        return bundles;
    }

    /**
     * Installs the given bundle in the background, once per run of the IDE, unless it is installed, as by another IDE
     * which runs: then the TextMate plugin only loads it. Nothing is installed either if the IDE has colors for its
     * files and not from an earlier version of the bundle, or if the TextMate plugin is disabled. The user is told
     * about a failure.
     */
    public void installLater(@NotNull Bundle bundle, @Nullable Project project) {
        installLater(bundle, TextMateSupport.getInstance(), project);
    }

    @VisibleForTesting
    void installLater(@NotNull Bundle bundle, @Nullable TextMateSupport support, @Nullable Project project) {
        if (support == null || !tried.add(bundle)) {
            return;
        }
        wanted.put(bundle.name(), bundle.sha256());
        if (isInstalled(bundle)) {
            ApplicationManager.getApplication().executeOnPooledThread(() -> loadInstalled(bundle, support));
            return;
        }
        new Task.Backgroundable(project, LanguageServerBundle.message("textmate.bundle.installing", bundle.name())) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                try {
                    if (install(bundle, support, indicator)) {
                        support.reload();
                    }
                } catch (ProcessCanceledException e) {
                    throw e;
                } catch (IOException | RuntimeException e) {
                    LOGGER.warn("Cannot install the TextMate bundle '{}' from {}", bundle.name(), bundle.url(), e);
                    notifyFailure(bundle, e, project);
                }
            }
        }.queue();
    }

    @VisibleForTesting
    void loadInstalled(@NotNull Bundle bundle, @NotNull TextMateSupport support) {
        // Loads the bundles, if the IDE didn't yet
        support.hasColors(getNames(bundle));
        if (!loaded.contains(getDirectory(bundle))) {
            support.reload();
        }
    }

    /**
     * Installs the given bundle, and removes its versions before the previous one, which another IDE with another
     * version of LSP4IJ can want.
     *
     * @return false if nothing was installed, as the IDE has colors for the files, and no earlier version is installed.
     */
    @VisibleForTesting
    public boolean install(@NotNull Bundle bundle,
                           @NotNull TextMateSupport support,
                           @NotNull ProgressIndicator indicator) throws IOException {
        Path target = getDirectory(bundle);
        Path folder = target.getParent();
        // The colors of an earlier version are its own
        if (list().stream().noneMatch(installed -> installed.name().equals(bundle.name()))
                && support.hasColors(getNames(bundle))) {
            LOGGER.info("The TextMate bundle '{}' isn't installed, as the IDE has colors for its files", bundle.name());
            return false;
        }
        Files.createDirectories(folder);
        deleteLeftovers(folder);
        Path temp = Files.createTempDirectory(folder, TEMP_PREFIX);
        try {
            Path root = unpack(bundle, temp, indicator);
            makeReadable(root, support);
            Files.setLastModifiedTime(root, FileTime.fromMillis(System.currentTimeMillis()));
            try {
                Files.move(root, target);
            } catch (IOException e) {
                if (!isInstalled(bundle)) {
                    throw e;
                }
                // Another IDE installed it meanwhile
            }
        } finally {
            delete(temp);
        }
        listVersions(folder).stream().filter(version -> !version.equals(target)).skip(1).forEach(this::remove);
        LOGGER.info("Installed the TextMate bundle '{}' from {} in {}", bundle.name(), bundle.url(), target);
        return true;
    }

    /**
     * Removes the configurations of the languages, as their comments and brackets, and the snippets which the IDE can't
     * read from the bundle, as VS Code accepts more: the IDE would report the whole bundle.
     *
     * @throws IOException if the IDE can't read the bundle without them either.
     */
    private static void makeReadable(@NotNull Path root, @NotNull TextMateSupport support) throws IOException {
        if (support.canRead(root)) {
            return;
        }
        Path file = root.resolve(MANIFEST);
        JsonObject manifest;
        Map<JsonObject, JsonElement> configurations = new IdentityHashMap<>();
        JsonArray snippets = new JsonArray();
        JsonArray readableSnippets = new JsonArray();
        try {
            manifest = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
            if (manifest.get("contributes") instanceof JsonObject contributes) {
                if (contributes.get("languages") instanceof JsonArray languages) {
                    for (var language : languages) {
                        var configuration = language.getAsJsonObject().remove("configuration");
                        if (configuration != null) {
                            configurations.put(language.getAsJsonObject(), configuration);
                        }
                    }
                }
                if (contributes.get("snippets") instanceof JsonArray array) {
                    snippets = array;
                    contributes.add("snippets", readableSnippets);
                }
            }
        } catch (JsonParseException | IllegalStateException e) {
            throw new IOException("The " + MANIFEST + " can't be read: " + e.getMessage(), e);
        }
        Files.writeString(file, manifest.toString());
        if (!support.canRead(root)) {
            throw new IOException("The IDE can't read the grammars");
        }
        for (var entry : configurations.entrySet()) {
            var language = entry.getKey();
            language.add("configuration", entry.getValue());
            Files.writeString(file, manifest.toString());
            if (!support.canRead(root)) {
                LOGGER.info("The IDE can't read {} of a TextMate bundle, which is left out", entry.getValue());
                language.remove("configuration");
            }
        }
        for (var snippet : snippets) {
            readableSnippets.add(snippet);
            Files.writeString(file, manifest.toString());
            if (!support.canRead(root)) {
                // As the ones of Astro, which name their language in each snippet
                LOGGER.info("The IDE can't read the snippets {} of a TextMate bundle, which are left out", snippet);
                readableSnippets.remove(readableSnippets.size() - 1);
            }
        }
        Files.writeString(file, manifest.toString());
    }

    private static @NotNull Path unpack(@NotNull Bundle bundle,
                                        @NotNull Path temp,
                                        @NotNull ProgressIndicator indicator) throws IOException {
        String path = bundle.url().replaceFirst("[?#].*", "");
        Path archive = temp.resolve(path.substring(path.lastIndexOf('/') + 1));
        DownloadUtils.download(bundle.url(), archive, indicator);
        String actual = DownloadUtils.sha256(archive);
        if (!actual.equals(bundle.sha256())) {
            throw new IOException("The SHA-256 checksum of " + archive.getFileName() + " is " + actual + ", and not "
                    + bundle.sha256() + ". The file may be damaged, or not the expected one.");
        }
        indicator.checkCanceled();
        Path content = Files.createDirectory(temp.resolve("content"));
        // The libraries of an extension can be thousands of files, as of the one of Svelte
        new Decompressor.Zip(archive)
                .entryFilter(entry -> !LIBRARIES.matcher(entry.name).find())
                .extract(content);
        if (Files.isRegularFile(content.resolve(MANIFEST))) {
            return content;
        }
        // The folder "extension" of a .vsix, or the root folder of a source archive
        return listFolders(content).stream()
                .filter(child -> Files.isRegularFile(child.resolve(MANIFEST)))
                .findFirst()
                .orElseThrow(() -> new IOException(archive.getFileName() + " has no " + MANIFEST));
    }

    private @NotNull Path getDirectory(@NotNull Bundle bundle) {
        return directory.resolve(bundle.name()).resolve(bundle.sha256());
    }

    private boolean isInstalled(@NotNull Bundle bundle) {
        return Files.isRegularFile(getDirectory(bundle).resolve(MANIFEST));
    }

    private static @NotNull List<String> getNames(@NotNull Bundle bundle) {
        return bundle.files().stream().map(file -> file.replace("*", "a")).toList();
    }

    /**
     * Returns the folders of the installed versions, the one which was installed last first.
     */
    private static @NotNull List<Path> listVersions(@NotNull Path folder) {
        // The times are read once, as another IDE can change them
        Map<Path, FileTime> times = new LinkedHashMap<>();
        listFolders(folder).stream()
                .filter(version -> Files.isRegularFile(version.resolve(MANIFEST)))
                .forEach(version -> times.put(version, getTime(version)));
        return times.entrySet().stream()
                .sorted(Map.Entry.<Path, FileTime>comparingByValue().reversed())
                .map(Map.Entry::getKey)
                .toList();
    }

    /**
     * Removes the given version: it is renamed first, so that no part of it stays as an installed version.
     */
    private void remove(@NotNull Path version) {
        Path temp = version.resolveSibling(TEMP_PREFIX + UUID.randomUUID());
        try {
            Files.move(version, temp);
        } catch (IOException e) {
            LOGGER.warn("Cannot remove {}", version, e);
            return;
        }
        delete(temp);
    }

    /**
     * Deletes the temporary folders which are too old for an installation which still runs, as of an IDE which was
     * killed.
     */
    private void deleteLeftovers(@NotNull Path folder) {
        FileTime old = FileTime.from(Instant.now().minus(1, ChronoUnit.DAYS));
        try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(folder, TEMP_PREFIX + "*")) {
            for (Path leftover : leftovers) {
                if (getTime(leftover).compareTo(old) < 0) {
                    delete(leftover);
                }
            }
        } catch (IOException e) {
            LOGGER.warn("Cannot list {}", folder, e);
        }
    }

    private void delete(@NotNull Path path) {
        try {
            NioFiles.deleteRecursively(path);
        } catch (IOException e) {
            // As when another program reads it on Windows: a later installation deletes it
            LOGGER.warn("Cannot delete {}", path, e);
        }
    }

    private static @NotNull List<Path> listFolders(@NotNull Path parent) {
        List<Path> folders = new ArrayList<>();
        try (DirectoryStream<Path> children = Files.newDirectoryStream(parent, child -> Files.isDirectory(child)
                && !child.getFileName().toString().startsWith("."))) {
            children.forEach(folders::add);
        } catch (NoSuchFileException | NotDirectoryException e) {
            // Nothing is installed
            LOGGER.debug("There is no folder {}", parent, e);
        } catch (IOException e) {
            LOGGER.warn("Cannot list {}", parent, e);
        }
        folders.sort(null);
        return folders;
    }

    private static @NotNull FileTime getTime(@NotNull Path path) {
        try {
            return Files.getLastModifiedTime(path);
        } catch (IOException e) {
            LOGGER.debug("Cannot read the time of {}", path, e);
            return FileTime.fromMillis(0);
        }
    }

    private static void notifyFailure(@NotNull Bundle bundle, @NotNull Exception failure, @Nullable Project project) {
        Notifications.Bus.notify(new Notification(ServerMessageHandler.LSP_WINDOW_SHOW_MESSAGE_GROUP_ID,
                LanguageServerBundle.message("textmate.bundle.failed.title"),
                escapeXmlEntities(LanguageServerBundle.message("textmate.bundle.failed", bundle.name(),
                        Objects.requireNonNullElse(failure.getMessage(), failure.toString()))),
                NotificationType.WARNING), project);
    }
}
