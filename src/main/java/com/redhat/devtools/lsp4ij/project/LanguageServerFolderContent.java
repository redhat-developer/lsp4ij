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
import com.intellij.openapi.vfs.CharsetToolkit;
import com.intellij.openapi.vfs.VirtualFile;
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

    private static void readFiles(@NotNull VirtualFile folder, @NotNull String prefix, @NotNull List<String> names,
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
     * the deletions which it has, in a write action: a file whose content is the same isn't written, and keeps its
     * modification stamp, so that the VCS shows no change and the watcher of the folder sees none. A subfolder which a
     * deletion leaves empty is deleted too; one with another file, as a README.md of the user's, stays. Nothing is
     * written or deleted if a file which would be can't be, as a file which the VCS locks, so that the folder isn't left
     * half written.
     *
     * @param folder    the folder of the language server.
     * @param requestor the requestor of the VFS events, of the directories created and deleted too, which tells the
     *                  writes of LSP4IJ from those of others.
     * @return the paths of the files which were written, then of those which were deleted.
     * @throws IOException if a file can't be read, written or deleted.
     */
    public @NotNull List<String> writeTo(@NotNull VirtualFile folder, @NotNull Object requestor) throws IOException {
        ApplicationManager.getApplication().assertWriteAccessAllowed();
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
        for (var file : changed.entrySet()) {
            String path = file.getKey();
            VirtualFile target = find(folder, path);
            if (target == null) {
                VirtualFile directory = folder;
                int slash = path.lastIndexOf('/');
                if (slash >= 0) {
                    String name = path.substring(0, slash);
                    VirtualFile existing = child(folder, name);
                    directory = existing != null ? existing : folder.createChildDirectory(requestor, name);
                }
                target = directory.createChildData(requestor, path.substring(slash + 1));
            }
            target.setBinaryContent(file.getValue(), -1, -1, requestor);
        }
        for (VirtualFile file : deleted.values()) {
            VirtualFile directory = file.getParent();
            file.delete(requestor);
            if (!directory.equals(folder) && directory.getChildren().length == 0) {
                directory.delete(requestor);
            }
        }
        List<String> paths = new ArrayList<>(changed.keySet());
        paths.addAll(deleted.keySet());
        return paths;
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
