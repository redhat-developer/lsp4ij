/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.project;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FILE_NAMES;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.FILE_NAMES;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

/**
 * The folder of a language server or of a debug adapter which a project shares (#2588) at one moment: the files which
 * LSP4IJ reads and writes, by their paths in the folder, with their texts, as {@link LanguageServerFolderContent#read}
 * and {@link DebugAdapterFolderContent#read} give them, or that the folder was missing. Other files of the folder, as a
 * README.md in {@code base/}, aren't part of it.
 * <p>
 * A server of the project has the revision which its model was made from, which its registration takes and its writes
 * replace with the one which they wrote. A write of the folder is made against a revision, and changes nothing if the
 * folder no longer has it, rather than write over a change which the model doesn't have.
 *
 * @param exists false if the folder was missing, which then has no files.
 * @param files  the texts of the files by their paths, with {@code /} as separator, in the order of their paths.
 */
@ApiStatus.Internal
public record FolderRevision(boolean exists, @NotNull Map<String, String> files) {

    /**
     * The revision of a folder which is missing.
     */
    public static final FolderRevision MISSING = new FolderRevision(false, Map.of());

    public FolderRevision {
        if (!exists && !files.isEmpty()) {
            throw new IllegalArgumentException("A missing folder has no files");
        }
        files = Collections.unmodifiableMap(new TreeMap<>(files));
    }

    /**
     * Returns the revision of a folder which has the given files.
     *
     * @param content the files of the folder, as {@link LanguageServerFolderContent#read} reads them.
     * @return the revision.
     */
    public static @NotNull FolderRevision of(@NotNull LanguageServerFolderContent content) {
        return new FolderRevision(true, content.files());
    }

    /**
     * Returns the revision of a folder which has the given files.
     *
     * @param content the files of the folder, as {@link DebugAdapterFolderContent#read} reads them.
     * @return the revision.
     */
    public static @NotNull FolderRevision of(@NotNull DebugAdapterFolderContent content) {
        return new FolderRevision(true, content.files());
    }

    /**
     * Which files of a folder LSP4IJ reads and writes, by their names, in the folder and in {@code base/}.
     */
    @ApiStatus.Internal
    public enum Format {
        /**
         * The files of a language server ({@link LanguageServerFolderContent}).
         */
        LANGUAGE_SERVER {
            @Override
            boolean hasFile(@NotNull String subfolder, @NotNull String name) {
                return (subfolder.isEmpty() ? FILE_NAMES : BASE_FILE_NAMES).contains(name);
            }
        },
        /**
         * The files of a debug adapter ({@link DebugAdapterFolderContent}), whose debug configurations have names of
         * their own, as {@code launch.Remote.json}.
         */
        DEBUG_ADAPTER {
            @Override
            boolean hasFile(@NotNull String subfolder, @NotNull String name) {
                return TEMPLATE_FILE_NAME.equals(name) || INSTALLER_FILE_NAME.equals(name)
                        || DebugAdapterFolderContent.configurationMode(name) != null;
            }
        };

        /**
         * Returns true if a file of the given name in the given subfolder is one which LSP4IJ reads and writes.
         *
         * @param subfolder the subfolder, as {@code base}, or an empty string for the folder itself.
         * @param name      the name of the file, which is exact.
         * @return true if the file is one of the format.
         */
        abstract boolean hasFile(@NotNull String subfolder, @NotNull String name);
    }

    /**
     * Returns the revision of the given folder as it is on disk, read without the VFS, which doesn't see a change made
     * outside of the IDE until it refreshes. Each directory is listed once, and a file is one of the folder by its
     * exact name, as the VFS finds it, also where the file system ignores the case. A file or a directory which is
     * deleted as it is read, as by a pull of the VCS, is missing, as it is once it is read.
     *
     * @param folder the folder.
     * @param format which files of the folder LSP4IJ reads and writes.
     * @return the revision, {@link #MISSING} if the folder doesn't exist.
     * @throws IOException if the folder isn't a directory, if it or a file of the format is a symbolic link whose
     *                     target doesn't exist, or if a directory can't be listed, or a file can't be read.
     */
    public static @NotNull FolderRevision readFromDisk(@NotNull Path folder,
                                                       @NotNull Format format) throws IOException {
        BasicFileAttributes attributes = attributesOf(folder);
        if (attributes == null) {
            return MISSING;
        }
        if (!attributes.isDirectory()) {
            // Not a folder which a write could take as missing, and create
            throw new NotDirectoryException(folder.toString());
        }
        List<Path> children = childrenOf(folder);
        if (children == null) {
            return MISSING;
        }
        Map<String, String> files = new TreeMap<>();
        for (Path child : children) {
            String name = String.valueOf(child.getFileName());
            if (BASE_FOLDER.equals(name)) {
                BasicFileAttributes baseAttributes = attributesOf(child);
                List<Path> baseChildren = baseAttributes != null && baseAttributes.isDirectory()
                        ? childrenOf(child)
                        : null;
                for (Path baseChild : baseChildren != null ? baseChildren : List.<Path>of()) {
                    readFile(baseChild, BASE_FOLDER, format, files);
                }
            } else {
                readFile(child, "", format, files);
            }
        }
        return new FolderRevision(true, files);
    }

    /**
     * Returns the attributes of the given file, or null if it doesn't exist, rather than take a file which can't be
     * read as a missing one, as {@link Files#isDirectory} does.
     *
     * @throws IOException if the file can't be read, or is a symbolic link whose target doesn't exist, which isn't a
     *                     missing file: the write would otherwise create one in its place, beside the files which its
     *                     target had.
     */
    private static @Nullable BasicFileAttributes attributesOf(@NotNull Path file) throws IOException {
        try {
            return Files.readAttributes(file, BasicFileAttributes.class);
        } catch (NoSuchFileException e) {
            BasicFileAttributes link;
            try {
                link = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            } catch (NoSuchFileException missing) {
                return null;
            }
            if (link.isSymbolicLink()) {
                throw new FileSystemException(file.toString(), null, "The symbolic link is broken");
            }
            // Created again since, as by a pull of the VCS: read as it is then
            return Files.readAttributes(file, BasicFileAttributes.class);
        }
    }

    /**
     * Returns the children of the given directory, or null if it was deleted since.
     */
    private static @Nullable List<Path> childrenOf(@NotNull Path directory) throws IOException {
        try (var children = Files.list(directory)) {
            return new ArrayList<>(children.toList());
        } catch (NoSuchFileException e) {
            return null;
        } catch (UncheckedIOException e) {
            // As the listing goes on, of a directory which is deleted meanwhile, or which can't be read any longer
            if (e.getCause() instanceof NoSuchFileException) {
                return null;
            }
            throw e.getCause();
        }
    }

    private static void readFile(@NotNull Path file,
                                 @NotNull String subfolder,
                                 @NotNull Format format,
                                 @NotNull Map<String, String> files) throws IOException {
        String name = String.valueOf(file.getFileName());
        if (!format.hasFile(subfolder, name)) {
            return;
        }
        BasicFileAttributes attributes = attributesOf(file);
        if (attributes == null || !attributes.isRegularFile()) {
            return;
        }
        try {
            files.put(subfolder.isEmpty() ? name : subfolder + "/" + name,
                    LanguageServerFolderContent.text(Files.readAllBytes(file)));
        } catch (NoSuchFileException e) {
            // Deleted since it was listed
        }
    }

    /**
     * Returns the revision which the folder has once the given files are written to it, and the given deletions are
     * deleted, as a write of the folder does: the other files stay as they were.
     *
     * @param written   the texts of the files which are written, by their paths.
     * @param deletions the paths of the files which are deleted, but those which are written.
     * @return the revision of the folder once it is written.
     */
    @NotNull FolderRevision written(@NotNull Map<String, String> written, @NotNull Set<String> deletions) {
        Map<String, String> files = new TreeMap<>(this.files);
        files.keySet().removeAll(deletions);
        // As the folder is read back, from the bytes which are written: a text which UTF-8 can't encode as it is, as
        // one with a lone surrogate, is written otherwise
        written.forEach((path, text) -> files.put(path,
                LanguageServerFolderContent.text(text.getBytes(StandardCharsets.UTF_8))));
        return new FolderRevision(true, files);
    }
}
