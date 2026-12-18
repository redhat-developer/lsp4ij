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
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.ThrowableRunnable;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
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

    /**
     * The folder of the base of the language server (#2589), in the format of a template (G14 of #2588).
     */
    public static final String BASE_FOLDER = "base";

    /**
     * The files of a folder, in the order of the export.
     */
    static final List<String> FILE_NAMES = List.of(TEMPLATE_FILE_NAME, INITIALIZATION_OPTIONS_FILE_NAME,
            EXPERIMENTAL_FILE_NAME, SETTINGS_FILE_NAME, SETTINGS_SCHEMA_FILE_NAME, CLIENT_SETTINGS_FILE_NAME,
            INSTALLER_FILE_NAME, WORKSPACE_FOLDER_SETTINGS_FILE_NAME);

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
            readFiles(base, BASE_FOLDER + "/", BASE_FILE_NAMES, files);
        }
        return new LanguageServerFolderContent(files);
    }

    /**
     * Returns these files of the given folder, but the text of its document for each one whose document has changes
     * which aren't saved, as the user typed them in an editor: a write which merges with them keeps them.
     *
     * @param folder the folder of these files.
     * @return the files, with the unsaved texts of their documents.
     */
    @NotNull LanguageServerFolderContent withUnsavedDocuments(@NotNull VirtualFile folder) {
        var documents = FileDocumentManager.getInstance();
        Map<String, String> texts = new LinkedHashMap<>(files);
        texts.replaceAll((path, text) -> {
            VirtualFile file = find(folder, path);
            Document document = file != null ? documents.getCachedDocument(file) : null;
            return document != null && documents.isDocumentUnsaved(document) ? document.getText() : text;
        });
        return new LanguageServerFolderContent(texts, deletions);
    }

    static void readFiles(@NotNull VirtualFile folder, @NotNull String prefix, @NotNull List<String> names,
                          @NotNull Map<String, String> files) throws IOException {
        for (String name : names) {
            VirtualFile file = child(folder, name);
            if (file != null && !file.isDirectory()) {
                // Not with the encoding which the IDE has for the file, which may be another one
                files.put(prefix + name, new String(withoutBom(file.contentsToByteArray()), StandardCharsets.UTF_8));
            }
        }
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
     * editor has open, checks first, and changes nothing if the check fails.
     *
     * @param folder the folder of the language server.
     * @return the changes, which apply in a write action.
     * @throws IOException if a file can't be read, or if a file or a directory which would change is read-only.
     */
    public @NotNull Write check(@NotNull VirtualFile folder) throws IOException {
        Map<String, byte[]> changed = new LinkedHashMap<>();
        List<String> readOnly = new ArrayList<>();
        for (var file : files.entrySet()) {
            byte[] content = file.getValue().getBytes(StandardCharsets.UTF_8);
            VirtualFile existing = find(folder, file.getKey());
            // A file which differs only by a BOM, which an editor of Windows may add, stays as it is
            if (existing != null && Arrays.equals(content, withoutBom(existing.contentsToByteArray()))) {
                continue;
            }
            // A new file is created in the deepest directory which exists already
            VirtualFile target = existing != null ? existing : folder;
            if (existing == null && file.getKey().contains("/")) {
                VirtualFile directory = child(folder, file.getKey().substring(0, file.getKey().lastIndexOf('/')));
                target = directory != null ? directory : folder;
            }
            if (!target.isWritable()) {
                readOnly.add(file.getKey());
            }
            changed.put(file.getKey(), content);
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
        }
        if (!readOnly.isEmpty()) {
            throw new IOException("Can't write " + String.join(", ", readOnly) + " in " + folder.getPath());
        }
        return new Write(folder, changed, deleted);
    }

    /**
     * The changes of a folder which {@link #check} found that it can make.
     */
    @ApiStatus.Internal
    public static final class Write {

        private final @NotNull VirtualFile folder;
        private final @NotNull Map<String, byte[]> changed;
        private final @NotNull Map<String, VirtualFile> deleted;

        private Write(@NotNull VirtualFile folder,
                      @NotNull Map<String, byte[]> changed,
                      @NotNull Map<String, VirtualFile> deleted) {
            this.folder = folder;
            this.changed = changed;
            this.deleted = deleted;
        }

        /**
         * Writes the files which changed, creates the new ones, and deletes the deletions, in a write action. A file
         * which has its new content already isn't written, as one which was saved through its document since the
         * check: it would be written twice, and the document, which the second write reloads, would lose its undo. A
         * subfolder which a deletion leaves empty is deleted too; one with another file, as a README.md of the user's,
         * stays. If a change fails, as when the disk is full or another process locks a file, which the check can't
         * tell, the changes before it are undone, the last one first, so that the folder isn't left half written.
         *
         * @param requestor the requestor of the VFS events, of the directories created and deleted too, which tells the
         *                  writes of LSP4IJ from those of others.
         * @return the paths of the files which were written, then of those which were deleted.
         * @throws IOException if a file can't be written or deleted.
         */
        public @NotNull List<String> apply(@NotNull Object requestor) throws IOException {
            ApplicationManager.getApplication().assertWriteAccessAllowed();
            List<ThrowableRunnable<IOException>> undos = new ArrayList<>();
            try {
                List<String> paths = new ArrayList<>();
                for (var file : changed.entrySet()) {
                    String path = file.getKey();
                    VirtualFile target = find(folder, path);
                    if (target != null && Arrays.equals(file.getValue(), withoutBom(target.contentsToByteArray()))) {
                        continue;
                    }
                    if (target == null) {
                        VirtualFile directory = folder;
                        int slash = path.lastIndexOf('/');
                        if (slash >= 0) {
                            String name = path.substring(0, slash);
                            VirtualFile existing = child(folder, name);
                            if (existing != null) {
                                directory = existing;
                            } else {
                                directory = folder.createChildDirectory(requestor, name);
                                undos.add(deletionOf(directory, requestor));
                            }
                        }
                        target = directory.createChildData(requestor, path.substring(slash + 1));
                        undos.add(deletionOf(target, requestor));
                    } else {
                        // The content as it is, with its BOM
                        byte[] previous = target.contentsToByteArray();
                        VirtualFile written = target;
                        undos.add(() -> written.setBinaryContent(previous, -1, -1, requestor));
                    }
                    target.setBinaryContent(file.getValue(), -1, -1, requestor);
                    paths.add(path);
                }
                for (var deletion : deleted.entrySet()) {
                    String path = deletion.getKey();
                    VirtualFile file = deletion.getValue();
                    VirtualFile directory = file.getParent();
                    String fileName = file.getName();
                    byte[] previous = file.contentsToByteArray();
                    file.delete(requestor);
                    // Its directory is found again: one which the deletion left empty is created again first
                    undos.add(() -> directoryOf(path).createChildData(requestor, fileName)
                            .setBinaryContent(previous, -1, -1, requestor));
                    if (!directory.equals(folder) && directory.getChildren().length == 0) {
                        String directoryName = directory.getName();
                        directory.delete(requestor);
                        undos.add(() -> folder.createChildDirectory(requestor, directoryName));
                    }
                }
                paths.addAll(deleted.keySet());
                return paths;
            } catch (IOException e) {
                undo(undos, e);
                throw e;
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

        /**
         * Returns what deletes the given file or directory, which a write created.
         */
        private static @NotNull ThrowableRunnable<IOException> deletionOf(@NotNull VirtualFile file,
                                                                          @NotNull Object requestor) {
            return () -> file.delete(requestor);
        }
    }

    /**
     * Undoes the given changes, the last one first, after the given failure. A change which can't be undone is added to
     * the failure, as suppressed, and the others are undone still.
     *
     * @param undos   what undoes each change, in the order of the changes.
     * @param failure the failure, which the caller throws then.
     */
    static void undo(@NotNull List<ThrowableRunnable<IOException>> undos, @NotNull IOException failure) {
        for (int i = undos.size() - 1; i >= 0; i--) {
            try {
                undos.get(i).run();
            } catch (IOException e) {
                failure.addSuppressed(e);
            }
        }
    }

    /**
     * Returns the given content of a file without its UTF-8 BOM, which isn't part of its text, as
     * {@code VfsUtilCore.loadText} reads it.
     */
    private static byte @NotNull [] withoutBom(byte @NotNull [] content) {
        return CharsetToolkit.hasUTF8Bom(content)
                ? Arrays.copyOfRange(content, CharsetToolkit.UTF8_BOM.length, content.length)
                : content;
    }

    /**
     * Returns the file of the given path in the given folder, of at most one subfolder, as {@code base/template.json},
     * found by exact names, or null.
     */
    private static @Nullable VirtualFile find(@NotNull VirtualFile folder, @NotNull String path) {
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
}
