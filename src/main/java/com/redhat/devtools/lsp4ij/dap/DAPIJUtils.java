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
package com.redhat.devtools.lsp4ij.dap;

import com.intellij.openapi.vfs.VirtualFile;
import org.eclipse.lsp4j.debug.Source;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Debug Adapter Protocol (DAP) utilities.
 */
public class DAPIJUtils {

    private DAPIJUtils() {

    }

    @NotNull
    public static String getFilePath(@NotNull VirtualFile file) {
        // Files inside JARs or virtual file systems do not support toNioPath()
        if (file.isInLocalFileSystem()) {
            // File is on disk: return the native OS path (e.g. C:\foo\bar on Windows)
            return file.toNioPath().toString();
        }
        // Fallback for JARs and virtual files: return the IntelliJ path (e.g. /path/to/lib.jar!/com/foo/Bar.class)
        return file.getPath();
    }

    /**
     * Returns true if the given path, as a run configuration stores its file, is the path of the given file
     * ({@link #getFilePath(VirtualFile)}): the same text, or for a file on disk, the same local path once both are
     * normalized, as {@code /work/./a.js} and {@code /work/a.js}.
     *
     * @param file the file.
     * @param path the path, or null.
     * @return true if the path is the one of the file.
     */
    public static boolean isFilePath(@NotNull VirtualFile file, @Nullable String path) {
        if (path == null || path.isBlank()) {
            return false;
        }
        String filePath = getFilePath(file);
        if (filePath.equals(path)) {
            return true;
        }
        if (!file.isInLocalFileSystem()) {
            // The path of a file in a JAR or in another virtual file system, compared as it is written
            return false;
        }
        try {
            return Path.of(filePath).normalize().equals(Path.of(path).normalize());
        } catch (InvalidPathException e) {
            // Not a path of this OS, which no file on disk has
            return false;
        }
    }

    @NotNull
    public static String getFileName(@NotNull VirtualFile file) {
        return file.getName();
    }

    /**
     * Returns the valid path of the DAP source path and null otherwise.
     *
     * @param source the DAP source.
     * @return the valid path of the DAP source path and null otherwise.
     */
    public static @Nullable Path getValidFilePath(@NotNull Source source) {
        try {
            // ex: source.path = C:\Users\XXXX\IdeaProjects\test-ls\bar.ts
            return Paths.get(source.getPath().trim());
        } catch (Exception e) {
            // Invalid path...
            // ex: <node_internals>/internal/modules/cjs/loader
            return null;
        }
    }
}
