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

import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.dap.DebugMode;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateManager;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.redhat.devtools.lsp4ij.project.LanguageServerFolderContent.BASE_FOLDER;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.templates.ServerTemplate.TEMPLATE_FILE_NAME;

/**
 * The files of the folder of a debug adapter, by their paths in the folder, as {@code base/launch.json}, with their
 * texts: the files which LSP4IJ reads and writes, which a project shares in {@code .lsp4ij/dap/<name>/} (#2588), as
 * those of a template: {@code template.json}, {@code installer.json}, and the debug configurations, each in a file
 * {@code launch*.json} or {@code attach*.json} ({@link #configurationMode}), in the folder and in {@code base/}. Other files of the folder, as a
 * README.md, aren't in it, and LSP4IJ leaves them as they are. The files are UTF-8, whatever the encoding of the
 * project, and their texts are without a BOM, as those of a language server ({@link LanguageServerFolderContent}).
 *
 * @param files     the texts of the files by their paths, with {@code /} as separator.
 * @param deletions the paths of the files which {@link #writeTo} deletes: those of the debug configurations which the
 *                  debug adapter no longer has, or whose id changed, and those of a base which it no longer has.
 */
@ApiStatus.Internal
public record DebugAdapterFolderContent(@NotNull Map<String, String> files, @NotNull Set<String> deletions) {

    private static final String JSON_EXTENSION = ".json";

    public DebugAdapterFolderContent {
        files = Collections.unmodifiableMap(new LinkedHashMap<>(files));
        deletions = Collections.unmodifiableSet(new LinkedHashSet<>(deletions));
    }

    public DebugAdapterFolderContent(@NotNull Map<String, String> files) {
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
        return asLanguageServerFolderContent().filesOf(subfolder);
    }

    /**
     * Returns the files of the given folder which LSP4IJ reads and writes, with their texts as they are, line separators
     * included: those which {@code DAPTemplateManager.createDapTemplate} reads, but debug configurations of another
     * extension than {@code .json}, found by their exact names, in the order of their names, in which it reads the debug
     * configurations.
     *
     * @param folder the folder of a debug adapter.
     * @return the files of the folder.
     * @throws IOException if a file can't be read.
     */
    public static @NotNull DebugAdapterFolderContent read(@NotNull VirtualFile folder) throws IOException {
        Map<String, String> files = new LinkedHashMap<>();
        LanguageServerFolderContent.readFiles(folder, "", templateFileNames(folder), files);
        VirtualFile base = LanguageServerFolderContent.child(folder, BASE_FOLDER);
        if (base != null && base.isDirectory()) {
            // One which can't be listed, which the VFS gives no files for, isn't read as a debug adapter without a base
            LanguageServerFolderContent.requireListed(base);
            LanguageServerFolderContent.readFiles(base, BASE_FOLDER + "/", templateFileNames(base), files);
        }
        return new DebugAdapterFolderContent(files);
    }

    /**
     * Makes the given folder have these files, and deletes the deletions, in a write action, as
     * {@link LanguageServerFolderContent#writeTo} does: a file whose content is the same isn't written, and nothing is
     * written or deleted if a file can't be.
     *
     * @param folder    the folder of the debug adapter.
     * @param requestor the requestor of the VFS events, which tells the writes of LSP4IJ from those of others.
     * @return the paths of the files which were written, then of those which were deleted.
     * @throws IOException if a file can't be read, written or deleted.
     */
    public @NotNull List<String> writeTo(@NotNull VirtualFile folder, @NotNull Object requestor) throws IOException {
        return new LanguageServerFolderContent(files, deletions).writeTo(folder, requestor);
    }

    private @NotNull LanguageServerFolderContent asLanguageServerFolderContent() {
        return new LanguageServerFolderContent(files);
    }

    /**
     * Returns the debug mode of the debug configuration in the file of the given name of a folder, a launch for
     * {@code launch*.json} and an attach for {@code attach*.json}, or null for another file, which LSP4IJ neither reads
     * nor deletes: the folder of a project may have files of the user's, as {@code launch.sh} or
     * {@code launch.json.orig}, which a bundled template hasn't.
     *
     * @param fileName the name of a file of the folder.
     * @return the debug mode, or null if the file is no debug configuration.
     */
    static @Nullable DebugMode configurationMode(@NotNull String fileName) {
        return fileName.endsWith(JSON_EXTENSION) ? DAPTemplateManager.getDebugMode(fileName) : null;
    }

    private static @NotNull List<String> templateFileNames(@NotNull VirtualFile folder) {
        return Arrays.stream(folder.getChildren())
                .filter(file -> !file.isDirectory())
                .map(VirtualFile::getName)
                .filter(name -> TEMPLATE_FILE_NAME.equals(name) || INSTALLER_FILE_NAME.equals(name)
                        || configurationMode(name) != null)
                .sorted()
                .toList();
    }
}
