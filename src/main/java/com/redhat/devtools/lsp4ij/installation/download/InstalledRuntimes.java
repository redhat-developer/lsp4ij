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

import com.intellij.execution.ExecutionException;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.process.CapturingProcessHandler;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.NioFiles;
import com.intellij.util.SystemProperties;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersion;
import com.redhat.devtools.lsp4ij.installation.definition.tasks.RuntimeVersionRange;
import java.nio.file.FileSystemException;
import java.util.concurrent.locks.ReentrantLock;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The versions of Node.js which LSP4IJ installed for its servers, each in its folder
 * {@code ~/.lsp4ij/runtime/nodejs/<version>} (#3017). The PATH of the system stays as it is.
 */
@ApiStatus.Internal
public final class InstalledRuntimes {

    private static final Logger LOGGER = LoggerFactory.getLogger(InstalledRuntimes.class);

    private static final Pattern VERSION = Pattern.compile("\\d{1,9}\\.\\d{1,9}\\.\\d{1,9}");
    // What an installation unpacks, before it moves it into place
    private static final String TEMP_PREFIX = ".installing-";
    private static final int RUN_TIMEOUT_MILLIS = 30_000;
    private static final int LOCK_POLL_MILLIS = 200;
    // How long Windows may refuse to move the folder, as while a virus scanner reads the files which were just written
    private static final long MOVE_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(20);
    // One installation at a time in this IDE, as the lock of a file is the one of the whole process
    private static final ReentrantLock INSTALLATION = new ReentrantLock();

    /**
     * An installed version of Node.js.
     *
     * @param version its version.
     * @param home    its folder.
     */
    public record InstalledRuntime(@NotNull RuntimeVersion version, @NotNull Path home) {

        /**
         * Returns the folder of its programs, {@code node} and {@code npm}, for the PATH of a server.
         */
        public @NotNull Path binDirectory() {
            return SystemInfo.isWindows ? home : home.resolve("bin");
        }

        /**
         * Returns the file of {@code node}.
         */
        public @NotNull Path program() {
            return binDirectory().resolve(SystemInfo.isWindows ? "node.exe" : "node");
        }
    }

    /**
     * Runs a version before it is moved into place, and throws an exception which says why when it doesn't run.
     */
    @FunctionalInterface
    interface RunCheck {
        void check(@NotNull InstalledRuntime runtime, @NotNull ProgressIndicator indicator) throws IOException;
    }

    private static volatile @NotNull InstalledRuntimes instance = new InstalledRuntimes();

    private final @NotNull Path directory;
    private final @NotNull RunCheck runCheck;

    public InstalledRuntimes() {
        this(Path.of(SystemProperties.getUserHome(), ".lsp4ij", "runtime", "nodejs"), InstalledRuntimes::checkRuns);
    }

    /**
     * For the tests: the versions in the given folder, which the given check runs.
     */
    InstalledRuntimes(@NotNull Path directory, @NotNull RunCheck runCheck) {
        this.directory = directory;
        this.runCheck = runCheck;
    }

    public static @NotNull InstalledRuntimes getInstance() {
        return instance;
    }

    /**
     * For the tests: has LSP4IJ use the versions in the given folder until the given parent is disposed.
     */
    @TestOnly
    public static void setDirectory(@NotNull Path directory, @NotNull Disposable parent) {
        var before = instance;
        instance = new InstalledRuntimes(directory, InstalledRuntimes::checkRuns);
        Disposer.register(parent, () -> instance = before);
    }

    /**
     * Returns the folder of the installed versions.
     */
    public @NotNull Path getDirectory() {
        return directory;
    }

    /**
     * Returns the installed version which has the given program, or empty if LSP4IJ didn't install it.
     */
    public @NotNull Optional<InstalledRuntime> findByProgram(@Nullable Path program) {
        return program == null ? Optional.empty()
                : list().stream().filter(runtime -> program.startsWith(runtime.home())).findFirst();
    }

    /**
     * Removes the given version. Its folder is moved away first, so that no part of it stays in place, as on Windows
     * while a server runs it, where the move fails. Not on the EDT.
     *
     * @param runtime   the version.
     * @param indicator the progress, which can cancel the wait for an installation.
     * @throws IOException              if it can't be removed: the message says why.
     * @throws ProcessCanceledException if the indicator is cancelled.
     */
    public void remove(@NotNull InstalledRuntime runtime, @NotNull ProgressIndicator indicator) throws IOException {
        if (!directory.equals(runtime.home().getParent())) {
            throw new IOException("LSP4IJ didn't install " + runtime.home());
        }
        lockInThisIde(indicator);
        try (FileChannel channel = FileChannel.open(directory.resolve(".lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock ignored = lock(channel, indicator)) {
            if (Files.exists(runtime.home())) {
                Path temp = directory.resolve(TEMP_PREFIX + UUID.randomUUID());
                Files.move(runtime.home(), temp);
                delete(temp);
                LOGGER.info("Removed Node.js {} from {}", runtime.version().text(), runtime.home());
            }
        } finally {
            INSTALLATION.unlock();
        }
    }

    /**
     * Returns the installed versions, the newest first.
     */
    public @NotNull List<InstalledRuntime> list() {
        List<InstalledRuntime> runtimes = new ArrayList<>();
        if (Files.isDirectory(directory)) {
            try (DirectoryStream<Path> homes = Files.newDirectoryStream(directory)) {
                for (Path home : homes) {
                    String name = home.getFileName().toString();
                    if (VERSION.matcher(name).matches()) {
                        var runtime = new InstalledRuntime(RuntimeVersion.of(name), home);
                        if (Files.isRegularFile(runtime.program())) {
                            runtimes.add(runtime);
                        }
                    }
                }
            } catch (IOException e) {
                LOGGER.warn("Cannot list the runtimes in {}", directory, e);
            }
        }
        runtimes.sort(Comparator.comparing(InstalledRuntime::version).reversed());
        return runtimes;
    }

    /**
     * Returns the newest installed version which the given range has.
     *
     * @param range the versions which a server supports, or null for any.
     */
    public @NotNull Optional<InstalledRuntime> find(@Nullable RuntimeVersionRange range) {
        return list().stream().filter(runtime -> range == null || range.contains(runtime.version())).findFirst();
    }

    /**
     * Installs the given release, unless it is installed. It is unpacked next to its folder, run once, and only then
     * moved there, so that the folder never has a part of it, nor one which doesn't run on this system, as with a too
     * old glibc. Another IDE which installs at the same time waits. Not on the EDT.
     *
     * @param asset     the archive, with its version and its checksum.
     * @param indicator the progress, which can cancel the installation.
     * @return the installed version.
     * @throws IOException              if it can't be installed: the message says why.
     * @throws ProcessCanceledException if the indicator is cancelled.
     */
    public @NotNull InstalledRuntime install(@NotNull AssetFetcher.FoundAsset asset,
                                             @NotNull ProgressIndicator indicator) throws IOException {
        String version = asset.release();
        String sha256 = asset.sha256();
        if (version == null || !VERSION.matcher(version).matches() || sha256 == null) {
            throw new IOException("The release has no version or no checksum: " + asset);
        }
        lockInThisIde(indicator);
        try {
            Files.createDirectories(directory);
            try (FileChannel channel = FileChannel.open(directory.resolve(".lock"),
                    StandardOpenOption.CREATE, StandardOpenOption.WRITE);
                 FileLock ignored = lock(channel, indicator)) {
                var installed = new InstalledRuntime(RuntimeVersion.of(version), directory.resolve(version));
                if (Files.isRegularFile(installed.program())) {
                    // As by the installation which held the lock
                    return installed;
                }
                deleteLeftovers();
                Path temp = Files.createDirectory(directory.resolve(TEMP_PREFIX + UUID.randomUUID()));
                try {
                    unpack(asset.downloadUrl(), sha256, temp, installed, indicator);
                } finally {
                    delete(temp);
                }
                return installed;
            }
        } finally {
            INSTALLATION.unlock();
        }
    }

    private void unpack(@NotNull String url,
                               @NotNull String sha256,
                               @NotNull Path temp,
                               @NotNull InstalledRuntime installed,
                               @NotNull ProgressIndicator indicator) throws IOException {
        Path archive = temp.resolve(url.substring(url.lastIndexOf('/') + 1));
        DownloadUtils.download(url, archive, indicator);
        String actual = DownloadUtils.sha256(archive);
        if (!actual.equalsIgnoreCase(sha256)) {
            throw new IOException("The SHA-256 checksum of " + archive.getFileName() + " is " + actual + ", and not "
                    + sha256 + ". The file may be damaged, or not the expected one.");
        }
        indicator.checkCanceled();
        indicator.setIndeterminate(true);
        var decompressor = DownloadUtils.getDecompressor(archive);
        Path root = decompressor != null
                ? decompressor.decompress(archive, Files.createDirectory(temp.resolve("content"))) : null;
        if (root == null) {
            throw new IOException(archive.getFileName() + " isn't an archive with one root folder");
        }
        indicator.checkCanceled();
        if (!SystemInfo.isWindows) {
            // For a server whose command is 'nodejs', as Debian and Ubuntu name it
            Path nodejs = root.resolve("bin").resolve("nodejs");
            if (!Files.exists(nodejs, LinkOption.NOFOLLOW_LINKS)) {
                Files.createSymbolicLink(nodejs, Path.of("node"));
            }
        }
        runCheck.check(new InstalledRuntime(installed.version(), root), indicator);
        // A folder without its node, as after a removal which failed
        NioFiles.deleteRecursively(installed.home());
        move(root, installed.home(), indicator);
        LOGGER.info("Installed Node.js {} from {} in {}", installed.version().text(), url, installed.home());
    }

    /**
     * Runs {@code node --version}, which must print the version.
     */
    static void checkRuns(@NotNull InstalledRuntime runtime,
                          @NotNull ProgressIndicator indicator) throws IOException {
        try {
            var output = new CapturingProcessHandler(new GeneralCommandLine(runtime.program().toString(), "--version")
                    .withWorkDirectory(runtime.home().toFile()))
                    .runProcessWithProgressIndicator(indicator, RUN_TIMEOUT_MILLIS);
            if (output.isCancelled()) {
                throw new ProcessCanceledException();
            }
            if (output.isTimeout() || output.getExitCode() != 0
                    || !output.getStdout().strip().equals("v" + runtime.version().text())) {
                throw new IOException("Node.js " + runtime.version().text() + " doesn't run on this system: "
                        + (output.isTimeout() ? "it still ran after " + RUN_TIMEOUT_MILLIS + " ms"
                        : "it exited with " + output.getExitCode() + ". " + output.getStdout().strip()
                        + output.getStderr().strip()));
            }
        } catch (ExecutionException e) {
            throw new IOException("Node.js " + runtime.version().text() + " doesn't run on this system: "
                    + e.getMessage(), e);
        }
    }

    private static void move(@NotNull Path from,
                             @NotNull Path to,
                             @NotNull ProgressIndicator indicator) throws IOException {
        long start = System.nanoTime();
        while (true) {
            try {
                Files.move(from, to);
                return;
            } catch (FileSystemException e) {
                if (!SystemInfo.isWindows) {
                    throw e;
                }
                if (System.nanoTime() - start > MOVE_TIMEOUT_NANOS) {
                    throw new IOException("Another program uses the files of " + from + ", so it can't be moved to "
                            + to + ": " + e.getMessage(), e);
                }
                LOGGER.debug("Cannot move {} yet", from, e);
            }
            indicator.checkCanceled();
            sleep();
        }
    }

    private static void sleep() {
        try {
            TimeUnit.MILLISECONDS.sleep(LOCK_POLL_MILLIS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProcessCanceledException(e);
        }
    }

    private static void lockInThisIde(@NotNull ProgressIndicator indicator) {
        try {
            do {
                indicator.checkCanceled();
            } while (!INSTALLATION.tryLock(LOCK_POLL_MILLIS, TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ProcessCanceledException(e);
        }
    }

    private static @NotNull FileLock lock(@NotNull FileChannel channel,
                                          @NotNull ProgressIndicator indicator) throws IOException {
        while (true) {
            indicator.checkCanceled();
            try {
                FileLock lock = channel.tryLock();
                if (lock != null) {
                    return lock;
                }
            } catch (OverlappingFileLockException e) {
                // This process holds it, as another copy of this class after an update of the plugin without a restart
                LOGGER.debug("The lock is held by this IDE", e);
            }
            sleep();
        }
    }

    /**
     * Deletes what an installation which didn't end left, as the one of an IDE which was killed. Only with the lock.
     */
    private void deleteLeftovers() throws IOException {
        try (DirectoryStream<Path> leftovers = Files.newDirectoryStream(directory, TEMP_PREFIX + "*")) {
            leftovers.forEach(InstalledRuntimes::delete);
        }
    }

    private static void delete(@NotNull Path folder) {
        try {
            NioFiles.deleteRecursively(folder);
        } catch (IOException e) {
            // The next installation tries it again
            LOGGER.warn("Cannot delete {}", folder, e);
        }
    }
}
