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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ThrowableRunnable;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.templates.ServerFolderNames;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.NotDirectoryException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Stream;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.ICON_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_SCHEMA_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKSPACE_FOLDER_SETTINGS_FILE_NAME;

/**
 * The files of the folder of a language server, by their paths in the folder, as {@code base/template.json}, with their
 * texts, in the order in which they are written: the files which LSP4IJ reads and writes, which a project shares in
 * {@code .lsp4ij/lsp/<name>/} (#2588), or which an export zips. Other files of the folder, as a README.md, aren't in it,
 * and LSP4IJ leaves them as they are. The files are UTF-8, as JSON is (RFC 8259), whatever the encoding of the project,
 * and their texts are without a BOM.
 *
 * @param files     the texts of the files by their paths, with {@code /} as separator.
 * @param deletions the paths of the files which {@link #writeTo} deletes, as those of a base which the language server
 *                  no longer has; empty for the files of a folder or of an export.
 */
@ApiStatus.Internal
public record LanguageServerFolderContent(@NotNull Map<String, String> files, @NotNull Set<String> deletions) {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerFolderContent.class);

    private static final byte[] UTF8_BOM = {(byte) 0xEF, (byte) 0xBB, (byte) 0xBF};

    /**
     * The folder of the base of the language server (#2589), in the format of a template (G14 of #2588).
     */
    public static final String BASE_FOLDER = "base";

    /**
     * The files of a folder, in the order of the export.
     */
    static final List<String> FILE_NAMES = List.of(TEMPLATE_FILE_NAME, INITIALIZATION_OPTIONS_FILE_NAME,
            EXPERIMENTAL_FILE_NAME, SETTINGS_FILE_NAME, SETTINGS_SCHEMA_FILE_NAME, CLIENT_SETTINGS_FILE_NAME,
            INSTALLER_FILE_NAME, WORKSPACE_FOLDER_SETTINGS_FILE_NAME, ICON_FILE_NAME);

    /**
     * The files of the base, which has no experimental capabilities and no workspace folder settings.
     */
    static final List<String> BASE_FILE_NAMES = List.of(TEMPLATE_FILE_NAME, INITIALIZATION_OPTIONS_FILE_NAME,
            SETTINGS_FILE_NAME, SETTINGS_SCHEMA_FILE_NAME, CLIENT_SETTINGS_FILE_NAME, INSTALLER_FILE_NAME);

    public LanguageServerFolderContent {
        // Map.copyOf would lose the order of the export
        files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
        deletions = Collections.unmodifiableSet(new LinkedHashSet<>(deletions));
    }

    public LanguageServerFolderContent(@NotNull Map<String, String> files) {
        this(files, Set.of());
    }

    /**
     * Returns the text of the file of the given path, or null if the folder has no such file.
     *
     * @param path the path of the file in the folder, as {@code base/template.json}.
     * @return the text of the file, or null.
     */
    public @Nullable String get(@NotNull String path) {
        return files.get(path);
    }

    /**
     * Returns the files of the given subfolder by their names, as {@code template.json} for {@code base/template.json},
     * or those of the folder itself for an empty subfolder.
     *
     * @param subfolder the subfolder, as {@code base}, or an empty string for the folder itself.
     * @return the texts of the files by their names.
     */
    public @NotNull Map<String, String> filesOf(@NotNull String subfolder) {
        String prefix = subfolder.isEmpty() ? "" : subfolder + "/";
        Map<String, String> filesOf = new LinkedHashMap<>();
        files.forEach((path, text) -> {
            if (path.startsWith(prefix) && path.indexOf('/', prefix.length()) < 0) {
                filesOf.put(path.substring(prefix.length()), text);
            }
        });
        return filesOf;
    }

    /**
     * Returns the files of the given folder which LSP4IJ reads and writes, with their texts as they are, line separators
     * included. A file is found by its exact name, as {@code LanguageServerTemplateManager.createLsTemplate} finds it.
     *
     * @param folder the folder of a language server.
     * @return the files of the folder.
     * @throws IOException if a file can't be read.
     */
    public static @NotNull LanguageServerFolderContent read(@NotNull VirtualFile folder) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        readFiles(folder, "", FILE_NAMES, files);
        VirtualFile base = child(folder, BASE_FOLDER);
        if (base != null && base.isDirectory()) {
            requireListed(base);
            readFiles(base, BASE_FOLDER + "/", BASE_FILE_NAMES, files);
        }
        return new LanguageServerFolderContent(files);
    }

    /**
     * Throws why the given directory of a folder, as {@code base/}, can't be listed, if it can't: the VFS gives no
     * files for it then, as for an empty one, which would read as a folder without its files, as a language server
     * without its base. One which is empty can be listed.
     *
     * @param directory the directory.
     * @throws IOException if it can't be listed.
     */
    static void requireListed(@NotNull VirtualFile directory) throws IOException {
        String unlisted = directory.getChildren().length == 0 ? whyNotListed(directory.toNioPath()) : null;
        if (unlisted != null) {
            throw new IOException(unlisted);
        }
    }

    /**
     * Returns why the files of the given folder can't be listed, or null if they can, or if it is gone: a folder which
     * was deleted on disk once the VFS saw it, or replaced by a file, as by a checkout, has no files, which the next
     * refresh of the VFS tells, and none which can't be read.
     */
    static @Nullable String whyNotListed(@NotNull Path folder) {
        try (Stream<Path> ignored = Files.list(folder)) {
            return null;
        } catch (NoSuchFileException | NotDirectoryException e) {
            return null;
        } catch (IOException | UncheckedIOException e) {
            return FolderWriteFailure.describe(e);
        }
    }

    static void readFiles(@NotNull VirtualFile folder, @NotNull String prefix, @NotNull List<String> names,
                          @NotNull Map<String, String> files) throws IOException {
        for (String name : names) {
            VirtualFile file = child(folder, name);
            if (file != null && !file.isDirectory()) {
                files.put(prefix + name, text(file.contentsToByteArray()));
            }
        }
    }

    /**
     * Returns the text of a file of the given content, in UTF-8, not with the encoding which the IDE has for the file,
     * which may be another one.
     */
    static @NotNull String text(byte @NotNull [] content) {
        return new String(withoutBom(content), StandardCharsets.UTF_8);
    }

    /**
     * Writes the files whose contents differ from those of the given folder, creates those which it hasn't, and deletes
     * the deletions which it has, in a write action, as {@link #check} and {@link Write#apply} do one after the other.
     *
     * @param folder    the folder of the language server.
     * @param requestor the requestor of the VFS events, of the directories created and deleted too, which tells the
     *                  writes of LSP4IJ from those of others.
     * @return the paths of the files which were written, then of those which were deleted.
     * @throws IOException if a file can't be read, written or deleted.
     */
    public @NotNull List<String> writeTo(@NotNull VirtualFile folder, @NotNull Object requestor) throws IOException {
        return check(folder).apply(requestor);
    }

    /**
     * Returns what {@link Write#apply} changes in the given folder, once it is checked that each change can be made: a
     * file whose content is the same isn't written, and keeps its modification stamp, so that the VCS shows no change
     * and the watcher of the folder sees none. A file which would be written must be writable, and the directory of a
     * new one or of a deletion too; nothing is written or deleted otherwise, as a file which the VCS locks, so that the
     * folder isn't left half written. A caller which changes other files with it, as the documents of the files which an
     * editor has open, checks first, and changes nothing if the check fails. Nor is a file or a directory created
     * beside one whose name differs only by case, as {@code Settings.json}, which LSP4IJ doesn't read, on every OS:
     * where the file system ignores the case, the write would go over that file. Nor is a file written which isn't in
     * UTF-8, whose characters the write would lose.
     *
     * @param folder the folder of the language server.
     * @return the changes, which apply in a write action.
     * @throws IOException if a file can't be read, if a file or a directory which would change is read-only, if a
     *                     new one has the name of another in another case, or if a file which would change isn't in
     *                     UTF-8.
     */
    public @NotNull Write check(@NotNull VirtualFile folder) throws IOException {
        Map<String, byte[]> changed = new LinkedHashMap<>();
        // The content of each file which the write changes or deletes, as the write found it
        Map<String, byte[]> preimages = new LinkedHashMap<>();
        List<String> readOnly = new ArrayList<>();
        // Once for a directory of several files
        Set<String> otherCase = new LinkedHashSet<>();
        List<String> notUtf8 = new ArrayList<>();
        for (var file : files.entrySet()) {
            byte[] content = file.getValue().getBytes(StandardCharsets.UTF_8);
            VirtualFile existing = find(folder, file.getKey());
            byte[] preimage = existing != null ? existing.contentsToByteArray() : null;
            // A file which differs only by a BOM, which an editor of Windows may add, stays as it is
            if (preimage != null && Arrays.equals(content, withoutBom(preimage))) {
                continue;
            }
            if (preimage != null && !isUtf8(preimage)) {
                // Its text is the one which UTF-8 gives, without the characters which it can't decode: a file whose
                // text doesn't change keeps its bytes, and another one isn't written, which would lose them (#2961)
                if (!file.getValue().equals(text(preimage))) {
                    notUtf8.add(file.getKey());
                }
                continue;
            }
            if (preimage != null) {
                preimages.put(file.getKey(), preimage);
            }
            // A new file is created in the deepest directory which exists already
            VirtualFile target = existing != null ? existing : folder;
            if (existing == null) {
                String path = file.getKey();
                int slash = path.lastIndexOf('/');
                VirtualFile directory = slash >= 0 ? child(folder, path.substring(0, slash)) : folder;
                target = directory != null ? directory : folder;
                String name = directory != null ? path.substring(slash + 1) : path.substring(0, slash);
                VirtualFile parent = directory != null ? directory : folder;
                String clash = otherCaseOf(parent, name);
                if (clash != null) {
                    otherCase.add(caseClash(parent, clash, name, directory == null));
                }
            }
            if (!target.isWritable()) {
                readOnly.add(file.getKey());
            }
            changed.put(file.getKey(), content);
        }
        if (!otherCase.isEmpty()) {
            throw FolderWriteException.of(FolderWriteFailure.Kind.OTHER, String.join(" ", otherCase));
        }
        if (!notUtf8.isEmpty()) {
            throw notUtf8(folder, notUtf8);
        }
        Map<String, VirtualFile> deleted = new LinkedHashMap<>();
        for (String path : deletions) {
            VirtualFile file = files.containsKey(path) ? null : find(folder, path);
            if (file == null) {
                continue;
            }
            // Windows refuses to delete a read-only file, and every OS a file of a read-only directory
            VirtualFile directory = file.getParent();
            if (!file.isWritable() || directory == null || !directory.isWritable()) {
                readOnly.add(path);
            }
            deleted.put(path, file);
            preimages.put(path, file.contentsToByteArray());
        }
        if (!readOnly.isEmpty()) {
            throw FolderWriteException.of(FolderWriteFailure.Kind.READ_ONLY,
                    "Can't write " + String.join(", ", readOnly) + " in " + folder.getPath());
        }
        return new Write(folder, changed, deleted, preimages);
    }

    /**
     * The changes of a folder which {@link #check} found that it can make.
     */
    @ApiStatus.Internal
    public static final class Write {

        private final @NotNull VirtualFile folder;
        private final @NotNull Map<String, byte[]> changed;
        private final @NotNull Map<String, VirtualFile> deleted;
        private final @NotNull Map<String, byte[]> preimages;

        private Write(@NotNull VirtualFile folder,
                      @NotNull Map<String, byte[]> changed,
                      @NotNull Map<String, VirtualFile> deleted,
                      @NotNull Map<String, byte[]> preimages) {
            this.folder = folder;
            this.changed = changed;
            this.deleted = deleted;
            this.preimages = preimages;
        }

        /**
         * Returns the paths in the folder of the files and the directories which {@link #apply} changes, as it puts
         * them back too when it fails: the files which it writes, creates or deletes, the subfolders which it creates
         * for new files, and those of the deletions, which it deletes once they are empty.
         *
         * @return the paths, with {@code /} as separator.
         */
        @NotNull Set<String> paths() {
            Set<String> paths = new LinkedHashSet<>(changed.keySet());
            paths.addAll(deleted.keySet());
            for (String path : changed.keySet()) {
                int slash = path.lastIndexOf('/');
                if (slash >= 0 && child(folder, path.substring(0, slash)) == null) {
                    paths.add(path.substring(0, slash));
                }
            }
            for (String path : deleted.keySet()) {
                int slash = path.lastIndexOf('/');
                if (slash >= 0) {
                    paths.add(path.substring(0, slash));
                }
            }
            return paths;
        }

        /**
         * Writes the files which changed, creates the new ones, and deletes the deletions, in a write action. A file
         * which has its new content already isn't written, as one which was saved through its document since the
         * check: it would be written twice, and the document, which the second write reloads, would lose its undo. A
         * subfolder which a deletion leaves empty is deleted too; one with another file, as a README.md of the user's,
         * stays. If a change fails, as when the disk is full or another process locks a file, which the check can't
         * tell, the changes before it are undone, the last one first, so that the folder isn't left half written. So
         * are they if a file changed since the check, before the write changes or deletes it, as by a listener of a
         * change which the write made before, or got changes which the user typed in its editor and didn't save: that
         * change stays.
         *
         * @param requestor the requestor of the VFS events, of the directories created and deleted too, which tells the
         *                  writes of LSP4IJ from those of others.
         * @return the paths of the files which were written, then of those which were deleted.
         * @throws IOException if a file can't be written or deleted, as a {@link ChangedDuringTheWriteException} for a
         *                     file which changed since the check, and as a {@link FolderWriteException} of
         *                     {@link FolderWriteFailure.Kind#UNSAVED} for one which got unsaved changes.
         */
        public @NotNull List<String> apply(@NotNull Object requestor) throws IOException {
            return apply(requestor, Map.of());
        }

        /**
         * Applies the changes as {@link #apply(Object)} does, but for the given files, which the caller changed since
         * the check, in the same write, as through their documents, which a save may have changed further, as by
         * removing trailing spaces: they take the content which the write has for them, rather than fail the write,
         * if they still have the content which the caller gave: a listener of a later save may have changed them since,
         * which the write would lose.
         *
         * @param requestor the requestor of the VFS events.
         * @param ours      the content of the files which the caller changed since the check, as the caller left it, by
         *                  their paths.
         * @return the paths of the files which were written, then of those which were deleted.
         * @throws IOException as {@link #apply(Object)} does.
         */
        @NotNull List<String> apply(@NotNull Object requestor, @NotNull Map<String, byte[]> ours) throws IOException {
            ApplicationManager.getApplication().assertWriteAccessAllowed();
            List<Undo> undos = new ArrayList<>();
            try {
                List<String> paths = new ArrayList<>();
                for (var file : changed.entrySet()) {
                    String path = file.getKey();
                    VirtualFile target = find(folder, path);
                    if (target != null && Arrays.equals(file.getValue(), withoutBom(target.contentsToByteArray()))) {
                        continue;
                    }
                    checkAsFound(path, target, ours.containsKey(path) ? ours.get(path) : preimages.get(path));
                    if (target == null) {
                        VirtualFile directory = folder;
                        int slash = path.lastIndexOf('/');
                        if (slash >= 0) {
                            String name = path.substring(0, slash);
                            VirtualFile existing = child(folder, name);
                            if (existing != null) {
                                directory = existing;
                            } else {
                                // One of its name in another case, which a listener may have created since the check,
                                // which the VFS wouldn't give for it where the file system minds the case
                                checkNoOtherCase(folder, name, true);
                                directory = folder.createChildDirectory(requestor, name);
                                // As for a file below
                                if (!directory.getName().equals(name)) {
                                    throw new IOException(caseClash(folder, directory.getName(), name, true));
                                }
                                undos.add(Undo.deletionOfDirectory(directory));
                            }
                        }
                        String name = path.substring(slash + 1);
                        checkNoOtherCase(directory, name, false);
                        target = directory.createChildData(requestor, name);
                        // Where the file system ignores the case, the VFS gives a file of the name in another case,
                        // which another process or a listener created since the check, rather than a new one: it isn't
                        // written, nor deleted when the write is undone
                        if (!target.getName().equals(name)) {
                            throw new IOException(caseClash(directory, target.getName(), name, false));
                        }
                        undos.add(Undo.deletionOf(target, requestor));
                    } else {
                        // The content as it is, with its BOM
                        byte[] previous = target.contentsToByteArray();
                        VirtualFile written = target;
                        undos.add(new Undo(written.getPresentableUrl(),
                                () -> written.setBinaryContent(previous, -1, -1, requestor)));
                    }
                    target.setBinaryContent(file.getValue(), -1, -1, requestor);
                    paths.add(path);
                }
                for (var deletion : deleted.entrySet()) {
                    String path = deletion.getKey();
                    VirtualFile file = deletion.getValue();
                    // Still the file of its path: a listener may have moved it out of the folder, where its deletion
                    // would delete it, as the same file with the same content
                    if (!file.equals(find(folder, path))) {
                        throw new ChangedDuringTheWriteException(path, folder);
                    }
                    checkAsFound(path, file, preimages.get(path));
                    VirtualFile directory = file.getParent();
                    String fileName = file.getName();
                    byte[] previous = file.contentsToByteArray();
                    String deletedPath = file.getPresentableUrl();
                    file.delete(requestor);
                    // Its directory is found again: one which the deletion left empty is created again first
                    undos.add(new Undo(deletedPath, () -> directoryOf(path).createChildData(requestor, fileName)
                            .setBinaryContent(previous, -1, -1, requestor)));
                    if (!directory.equals(folder) && directory.getChildren().length == 0) {
                        String directoryName = directory.getName();
                        String directoryPath = directory.getPresentableUrl();
                        try {
                            // Not with a file which the VFS hasn't seen, as one which another process added
                            deleteEmptyDirectory(directory);
                            undos.add(new Undo(directoryPath,
                                    () -> folder.createChildDirectory(requestor, directoryName)));
                        } catch (DirectoryNotEmptyException e) {
                            // The subfolder keeps it, as one with a README.md of the user's
                        }
                    }
                }
                paths.addAll(deleted.keySet());
                return paths;
            } catch (IOException | RuntimeException e) {
                // A runtime failure, as of a file which became invalid, leaves the folder half written just as well
                undo(undos, e);
                throw e;
            }
        }

        /**
         * Checks that the file of the given path, which the write changes or deletes, has the given content, as the
         * check found it, or as the caller left it, as a file which didn't exist then doesn't, and that it has no
         * changes which the user typed in its editor and didn't save, before the write changes it: a listener of a
         * change which the write made before may have changed it, which the write would lose.
         *
         * @param path     the path of the file.
         * @param file     the file, or null if it doesn't exist.
         * @param preimage the content which the file has, or null if it didn't exist.
         * @throws IOException if the file changed, or has unsaved changes.
         */
        private void checkAsFound(@NotNull String path, @Nullable VirtualFile file, byte @Nullable [] preimage)
                throws IOException {
            boolean asFound = file == null
                    ? preimage == null
                    : preimage != null && Arrays.equals(preimage, file.contentsToByteArray());
            if (!asFound) {
                throw new ChangedDuringTheWriteException(path, folder);
            }
            if (file != null) {
                var documents = FileDocumentManager.getInstance();
                var document = documents.getCachedDocument(file);
                if (document != null && documents.isDocumentUnsaved(document)) {
                    throw FolderWriteException.unsaved(file.getPresentableUrl());
                }
            }
        }

        /**
         * Checks that the given directory has no child of the given name in another case, before the write creates a
         * file or a directory of that name in it, which would be the same one where the file system ignores the case.
         */
        private static void checkNoOtherCase(@NotNull VirtualFile directory, @NotNull String name, boolean isDirectory)
                throws IOException {
            String clash = otherCaseOf(directory, name);
            if (clash != null) {
                throw new IOException(caseClash(directory, clash, name, isDirectory));
            }
        }

        /**
         * Returns the directory of the file of the given path, the folder or one of its subfolders.
         */
        private @NotNull VirtualFile directoryOf(@NotNull String path) throws IOException {
            int slash = path.lastIndexOf('/');
            if (slash < 0) {
                return folder;
            }
            VirtualFile directory = child(folder, path.substring(0, slash));
            if (directory == null || !directory.isDirectory()) {
                throw new IOException("Can't find the directory of " + path + " in " + folder.getPath());
            }
            return directory;
        }
    }

    /**
     * Tells that a file of a folder changed during its write, before the write changed or deleted it, as by a listener
     * of a change which the write made before: the write puts back what it changed, and the change stays.
     */
    static final class ChangedDuringTheWriteException extends IOException {

        ChangedDuringTheWriteException(@NotNull String path, @NotNull VirtualFile folder) {
            super(path + " of " + folder.getPath() + " changed during the write");
        }
    }

    /**
     * What undoes one change of a write, of the given file or directory, as its path shows.
     *
     * @param path the file or the directory which the change changed, as its path shows.
     * @param step what undoes the change.
     */
    record Undo(@NotNull String path, @NotNull ThrowableRunnable<IOException> step) {

        /**
         * Returns what deletes the given file, which a write created.
         */
        static @NotNull Undo deletionOf(@NotNull VirtualFile file, @NotNull Object requestor) {
            return new Undo(file.getPresentableUrl(), () -> file.delete(requestor));
        }

        /**
         * Returns what deletes the given directory, which a write created, once the files which the write created in
         * it are deleted, as their own undos do first: only if it is empty on disk then. One which has a file which
         * another process or a listener added meanwhile, which the VFS may not have seen, keeps it, and isn't put back.
         */
        static @NotNull Undo deletionOfDirectory(@NotNull VirtualFile directory) {
            return new Undo(directory.getPresentableUrl(), () -> deleteEmptyDirectory(directory));
        }

        /**
         * Returns what deletes the given directory above a folder, which a write created, if it is empty on disk then:
         * one which got another folder meanwhile, as from another process, which the VFS may not have seen, or which
         * has the folder, which wasn't empty, keeps it, as other folders share it.
         */
        static @NotNull Undo deletionIfEmptyOf(@NotNull VirtualFile directory) {
            return new Undo(directory.getPresentableUrl(), () -> {
                try {
                    deleteEmptyDirectory(directory);
                } catch (DirectoryNotEmptyException e) {
                    LOGGER.debug("{} isn't empty: it stays", directory.getPresentableUrl());
                }
            });
        }
    }

    /**
     * Deletes the given directory if it is empty on disk, and tells the VFS. Unlike {@link VirtualFile#delete}, which
     * deletes what the directory has, also a file which the VFS hasn't seen, the deletion fails if the directory isn't
     * empty, in one operation of the file system, rather than once its files were listed, as another process may add
     * one in between.
     *
     * @param directory the directory.
     * @throws DirectoryNotEmptyException if the directory isn't empty, which stays as it is.
     * @throws IOException                if the directory can't be deleted.
     */
    static void deleteEmptyDirectory(@NotNull VirtualFile directory) throws IOException {
        Files.delete(directory.toNioPath());
        // The directory alone, whose deletion is the write's own: a refresh of its parent would find what another
        // process changed there too, which the watcher of .lsp4ij would take as a change of the write
        VfsUtil.markDirtyAndRefresh(false, false, false, directory);
    }

    /**
     * Tells that a change of a write which failed couldn't be undone, which the failure keeps as suppressed: the user is
     * told to check its file, which isn't as it was.
     */
    static final class NotPutBackException extends IOException {

        private final @NotNull String path;

        NotPutBackException(@NotNull String path, @NotNull Exception cause) {
            super("Couldn't put back " + path, cause);
            this.path = path;
        }

        /**
         * Returns the file or the directory which couldn't be put back, as its path shows.
         *
         * @return the path.
         */
        @NotNull String getPath() {
            return path;
        }
    }

    /**
     * Undoes the given changes, the last one first, after the given failure. A change which can't be undone is added to
     * the failure, as suppressed, with its path ({@link NotPutBackException}), and the others are undone still. A
     * cancellation of an undo goes on up, as the platform wants, rather than being told as a file not put back, once
     * the other changes are undone: the folder isn't left half written for it. The log names the change whose undo was
     * cancelled then, and those which couldn't be put back.
     *
     * @param undos   what undoes each change, in the order of the changes.
     * @param failure the failure, which the caller throws then.
     */
    static void undo(@NotNull List<Undo> undos, @NotNull Exception failure) {
        RuntimeException cancellation = null;
        // The changes whose undo was cancelled, which may not be put back
        List<String> interrupted = new ArrayList<>();
        for (int i = undos.size() - 1; i >= 0; i--) {
            var undo = undos.get(i);
            try {
                undo.step().run();
            } catch (IOException | RuntimeException e) {
                try {
                    FolderWriteFailure.rethrowIfCancellation(e);
                } catch (RuntimeException cancelled) {
                    if (cancellation == null) {
                        cancellation = cancelled;
                    }
                    interrupted.add(undo.path());
                    continue;
                }
                failure.addSuppressed(new NotPutBackException(undo.path(), e));
            }
        }
        if (cancellation != null) {
            // The cancellation takes the place of the failure, which no one tells the user of then: the log names what
            // may not be put back, the files whose undo was cancelled, and those which the failure has as suppressed
            LOGGER.warn("The write of a folder was cancelled while what it changed was put back: {} may not be put "
                    + "back", String.join(", ", interrupted), failure);
            throw cancellation;
        }
    }

    /**
     * Checks that the files of the given paths of the given folder, those which exist, are in UTF-8, whose text LSP4IJ
     * has as it is, before the folder is deleted, and the text is all that is left of them.
     *
     * @throws IOException if one isn't, with the message for the user, or if it can't be read.
     */
    static void checkUtf8(@NotNull VirtualFile folder, @NotNull Collection<String> paths) throws IOException {
        List<String> notUtf8 = new ArrayList<>();
        for (String path : paths) {
            VirtualFile file = find(folder, path);
            if (file != null && !isUtf8(file.contentsToByteArray())) {
                notUtf8.add(path);
            }
        }
        if (!notUtf8.isEmpty()) {
            throw notUtf8(folder, notUtf8);
        }
    }

    private static @NotNull FolderWriteException notUtf8(@NotNull VirtualFile folder, @NotNull List<String> paths) {
        return FolderWriteException.of(FolderWriteFailure.Kind.OTHER,
                LanguageServerBundle.message("language.server.project.failure.notUtf8", String.join(", ", paths),
                        folder.getPresentableUrl()));
    }

    /**
     * Returns whether the given content of a file is text in UTF-8, rather than in another encoding, as Windows-1252.
     */
    private static boolean isUtf8(byte @NotNull [] content) {
        try {
            StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content));
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /**
     * Returns the given content of a file without its UTF-8 BOM, which isn't part of its text, as
     * {@code VfsUtilCore.loadText} reads it.
     */
    private static byte @NotNull [] withoutBom(byte @NotNull [] content) {
        return hasUtf8Bom(content) ? Arrays.copyOfRange(content, UTF8_BOM.length, content.length) : content;
    }

    /**
     * Returns whether the given content starts with the UTF-8 BOM, as {@code CharsetToolkit.hasUTF8Bom} says, which
     * is internal.
     */
    private static boolean hasUtf8Bom(byte @NotNull [] content) {
        return Arrays.equals(content, 0, Math.min(UTF8_BOM.length, content.length), UTF8_BOM, 0, UTF8_BOM.length);
    }

    /**
     * Returns the file of the given path in the given folder, of at most one subfolder, as {@code base/template.json},
     * found by exact names, or null.
     */
    static @Nullable VirtualFile find(@NotNull VirtualFile folder, @NotNull String path) {
        int slash = path.indexOf('/');
        if (slash < 0) {
            return child(folder, path);
        }
        VirtualFile directory = child(folder, path.substring(0, slash));
        return directory != null && directory.isDirectory() ? child(directory, path.substring(slash + 1)) : null;
    }

    /**
     * Returns the child of the given name of the given folder, by its exact name also where the file system ignores the
     * case, as {@code LanguageServerTemplateManager.createLsTemplate} finds the files of a template.
     */
    static @Nullable VirtualFile child(@NotNull VirtualFile folder, @NotNull String name) {
        for (VirtualFile child : folder.getChildren()) {
            if (name.equals(child.getName())) {
                return child;
            }
        }
        return null;
    }

    /**
     * Returns the name of the child of the given folder whose name is the given one in another case, as
     * {@code Settings.json} for {@code settings.json}, or in another Unicode normalization, as the file systems which
     * ignore them compare names ({@link ServerFolderNames#folderNameKey}), or null.
     */
    private static @Nullable String otherCaseOf(@NotNull VirtualFile folder, @NotNull String name) {
        String key = ServerFolderNames.folderNameKey(name);
        for (VirtualFile child : folder.getChildren()) {
            if (!name.equals(child.getName()) && key.equals(ServerFolderNames.folderNameKey(child.getName()))) {
                return child.getName();
            }
        }
        return null;
    }

    /**
     * Returns what the user does about the given child of the given directory, whose name differs from that of the
     * given one of LSP4IJ only by case.
     *
     * @param directory   the directory.
     * @param clash       the name of the child.
     * @param name        the name of the file or the directory of LSP4IJ.
     * @param isDirectory true for a directory, as {@code base}.
     * @return the text, as the user reads it.
     */
    private static @NotNull String caseClash(@NotNull VirtualFile directory,
                                             @NotNull String clash,
                                             @NotNull String name,
                                             boolean isDirectory) {
        // The path as the system writes it, as the rest of the message has it
        return "Rename or delete " + clash + " in " + directory.getPresentableUrl()
                + ": where the file system ignores case (macOS, Windows), it is the same "
                + (isDirectory ? "directory" : "file") + " as " + name + ", which LSP4IJ writes.";
    }
}
