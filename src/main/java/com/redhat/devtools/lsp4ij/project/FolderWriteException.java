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

import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Tells why the write of the folder of a language server or of a debug adapter of a project changed nothing (#2588), of
 * a kind which the user is told in its own words ({@link FolderWriteFailure}).
 */
@ApiStatus.Internal
final class FolderWriteException extends IOException {

    private final @NotNull FolderWriteFailure.Kind kind;
    private final @NotNull String detail;
    private final @Nullable FolderRevision found;

    /**
     * Creates the exception.
     *
     * @param kind    what kept the folder from being written.
     * @param detail  the file which has unsaved changes for {@link FolderWriteFailure.Kind#UNSAVED}, and otherwise the
     *                cause, as the user reads it.
     * @param message the message of the exception.
     */
    FolderWriteException(@NotNull FolderWriteFailure.Kind kind, @NotNull String detail, @NotNull String message) {
        this(kind, detail, message, null);
    }

    private FolderWriteException(@NotNull FolderWriteFailure.Kind kind,
                                 @NotNull String detail,
                                 @NotNull String message,
                                 @Nullable FolderRevision found) {
        super(message);
        this.kind = kind;
        this.detail = detail;
        this.found = found;
    }

    /**
     * Creates the exception for a file which has changes which the user typed in an editor and didn't save, which the
     * write would otherwise lose, or save with its own: the user saves or discards them first.
     *
     * @param file the file, as its path shows.
     * @return the exception.
     */
    static @NotNull FolderWriteException unsaved(@NotNull String file) {
        return new FolderWriteException(FolderWriteFailure.Kind.UNSAVED, file, file + " has unsaved changes");
    }

    /**
     * Creates the exception for a cause of the given kind.
     *
     * @param kind  what kept the folder from being written.
     * @param cause the cause, as the user reads it.
     * @return the exception.
     */
    static @NotNull FolderWriteException of(@NotNull FolderWriteFailure.Kind kind, @NotNull String cause) {
        return new FolderWriteException(kind, cause, cause);
    }

    /**
     * Creates the exception for a folder which no longer has the revision which the write was made against, as it
     * changed since, or was deleted since.
     *
     * @param folder the folder.
     * @param found  the revision of the folder which the write found on disk instead, {@link FolderRevision#MISSING}
     *               for one which was deleted.
     * @return the exception, of {@link FolderWriteFailure.Kind#CHANGED} or {@link FolderWriteFailure.Kind#DELETED},
     * with the revision which was found.
     */
    static @NotNull FolderWriteException changed(@NotNull Path folder, @NotNull FolderRevision found) {
        String cause = found.exists()
                ? "The folder " + folder + " changed during the write"
                : "The folder " + folder + " was deleted during the write";
        return new FolderWriteException(found.exists() ? FolderWriteFailure.Kind.CHANGED
                : FolderWriteFailure.Kind.DELETED, cause, cause, found);
    }

    /**
     * Creates the exception for a folder which has the revision which the write was made against on disk, but not in
     * the VFS, which hasn't read it yet, and which the caller asked to read the folder again: not a change which an
     * Apply again would write over, as it would fail the same way until the VFS has the files of the disk.
     *
     * @param folder the folder.
     * @param files  the files which the VFS has otherwise, as the user reads them.
     * @return the exception, of {@link FolderWriteFailure.Kind#REFRESHING}, whose detail names the files.
     */
    static @NotNull FolderWriteException refreshing(@NotNull Path folder, @NotNull String files) {
        return new FolderWriteException(FolderWriteFailure.Kind.REFRESHING, files,
                "The IDE is still reading " + files + " of " + folder + " from disk");
    }

    /**
     * Creates the exception for a folder which changed during the write, and which couldn't be read again, with the
     * cause: the write didn't find what the folder has instead, which an Apply again would write over.
     *
     * @param folder the folder.
     * @param cause  why the folder couldn't be read again.
     * @return the exception, of {@link FolderWriteFailure.Kind#OTHER}.
     */
    static @NotNull FolderWriteException unreadable(@NotNull Path folder, @NotNull IOException cause) {
        var exception = of(FolderWriteFailure.Kind.OTHER, "The folder " + folder
                + " changed during the write, and couldn't be read again: " + FolderWriteFailure.describe(cause));
        exception.initCause(cause);
        return exception;
    }

    /**
     * Creates the exception for a write once the given project is closed, which writes nothing.
     *
     * @param project the project.
     * @return the exception.
     */
    static @NotNull FolderWriteException projectClosed(@NotNull Project project) {
        return of(FolderWriteFailure.Kind.OTHER, "The project " + project.getName() + " is closed");
    }

    @NotNull FolderWriteFailure.Kind getKind() {
        return kind;
    }

    @NotNull String getDetail() {
        return detail;
    }

    @Nullable FolderRevision getFound() {
        return found;
    }
}
