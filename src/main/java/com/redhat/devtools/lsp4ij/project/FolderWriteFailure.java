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

import com.intellij.openapi.diagnostic.ControlFlowException;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.FileSystemException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/**
 * Why the write of the folder of a language server or of a debug adapter of a project failed (#2588), which changed
 * nothing but the files which it couldn't put back: the page of its settings tells the user in its dialog, and a
 * notification otherwise.
 *
 * @param kind       what kept the folder from being written.
 * @param detail     the file which has unsaved changes for {@link Kind#UNSAVED}, as its path shows, the folder which
 *                   has the id of the server now for {@link Kind#RENAMED}, and otherwise the cause, as the user reads
 *                   it.
 * @param notPutBack the files and the directories which the write changed before it failed, and couldn't put back as
 *                   they were, as their paths show: the user checks them.
 * @param found      for {@link Kind#CHANGED} and {@link Kind#DELETED}, the revision of the folder which the write found
 *                   instead of the one which it was made against, {@link FolderRevision#MISSING} for a folder which
 *                   was deleted: the page of the settings writes against it next, so that its next Apply writes over
 *                   the change which it told of, and no other. Null for the other kinds.
 */
@ApiStatus.Internal
public record FolderWriteFailure(@NotNull Kind kind,
                                 @NotNull String detail,
                                 @NotNull List<String> notPutBack,
                                 @Nullable FolderRevision found) {

    public FolderWriteFailure {
        if (found != null && kind != Kind.CHANGED && kind != Kind.DELETED) {
            throw new IllegalArgumentException("A failure of " + kind + " found no revision of the folder");
        }
        notPutBack = List.copyOf(notPutBack);
    }

    public FolderWriteFailure(@NotNull Kind kind, @NotNull String detail, @NotNull List<String> notPutBack) {
        this(kind, detail, notPutBack, null);
    }

    /**
     * What kept a folder from being written, which the user is told in its own words.
     */
    public enum Kind {
        /**
         * A file or a directory which would change is read-only, or the VCS didn't check it out: the user makes it
         * writable.
         */
        READ_ONLY,
        /**
         * The folder changed since it was read, in the IDE or on disk, as by a git pull, or was created since: the next
         * Apply, once the IDE has seen the change, writes the settings of the page over it, and keeps the keys of its
         * files which the page doesn't hold.
         */
        CHANGED,
        /**
         * The folder was deleted since it was read, as by a git pull: the next Apply writes the settings of the page to
         * it again.
         */
        DELETED,
        /**
         * The folder is gone from its path, as a git pull renamed it, and another folder of the servers of its kind has
         * the id of its server now, which the server takes once the change loads: the detail names that folder, as the
         * user reads it, as {@code .lsp4ij/lsp/bar}.
         */
        RENAMED,
        /**
         * The folder on disk has the files which the write was made against, but the IDE hasn't read them yet, as after
         * a change made outside of it, which it reads now: the next Apply, in a moment, writes. The detail names the
         * files which the IDE has otherwise.
         */
        REFRESHING,
        /**
         * A file which would change, or be deleted, has changes which the user typed in an editor and didn't save: the
         * user saves or discards them.
         */
        UNSAVED,
        /**
         * Anything else, as a full disk, or a debug configuration which isn't a JSON object.
         */
        OTHER
    }

    /**
     * Returns why the given error kept a folder from being written, with the files which the write couldn't put back,
     * which its suppressed errors name: its own kind for a {@link FolderWriteException}, and {@link Kind#OTHER} with
     * its cause otherwise, as a runtime error of the write, which put back what it changed.
     *
     * @param error the error.
     * @return why the folder wasn't written.
     */
    static @NotNull FolderWriteFailure of(@NotNull Exception error) {
        List<String> notPutBack = Arrays.stream(error.getSuppressed())
                .filter(LanguageServerFolderContent.NotPutBackException.class::isInstance)
                .map(suppressed -> ((LanguageServerFolderContent.NotPutBackException) suppressed).getPath())
                .toList();
        return error instanceof FolderWriteException known
                ? new FolderWriteFailure(known.getKind(), known.getDetail(), notPutBack, known.getFound())
                : new FolderWriteFailure(Kind.OTHER, describe(error), notPutBack);
    }

    /**
     * Returns the cause of the given error as the user reads it. The message of an exception of NIO may be only the path
     * of its file, which says nothing of what went wrong without the name of the exception, as AccessDeniedException.
     *
     * @param error the error.
     * @return the cause.
     */
    static @NotNull String describe(@NotNull Exception error) {
        if (error instanceof FileSystemException) {
            return error.getClass().getSimpleName() + ": " + error.getMessage();
        }
        return Objects.requireNonNullElse(error.getMessage(), error.toString());
    }

    /**
     * Returns why the folder couldn't be written, or deleted, as the user reads it after the message of what failed, as
     * "Couldn't remove .lsp4ij/lsp/foo: ...", for a write which an action of the settings or a dialog made: in the words
     * of its kind, with what to do, and the files which the write changed and couldn't put back, which the user checks.
     *
     * @param folder the folder, as the user knows it, as {@code .lsp4ij/lsp/foo}.
     * @return the reason.
     */
    public @NotNull String reason(@NotNull String folder) {
        String reason = switch (kind) {
            case READ_ONLY -> LanguageServerBundle.message("language.server.project.failure.readOnly", detail);
            case CHANGED -> LanguageServerBundle.message("language.server.project.failure.changed", folder);
            case DELETED -> LanguageServerBundle.message("language.server.project.failure.deleted", folder);
            case RENAMED -> LanguageServerBundle.message("language.server.project.failure.renamed", folder, detail);
            case REFRESHING -> LanguageServerBundle.message("language.server.project.failure.refreshing", folder,
                    detail);
            case UNSAVED -> LanguageServerBundle.message("language.server.project.failure.unsaved", detail);
            case OTHER -> detail;
        };
        return notPutBack.isEmpty()
                ? reason
                : asSentence(reason) + " " + LanguageServerBundle.message("language.server.project.write.notPutBack",
                String.join(", ", notPutBack), folder);
    }

    /**
     * Returns this failure without the files which it couldn't put back, as for a deletion which stopped part of the
     * way, whose message names the files which it deleted already on its own.
     *
     * @return the failure, without the files.
     */
    public @NotNull FolderWriteFailure withoutNotPutBack() {
        return new FolderWriteFailure(kind, detail, List.of(), found);
    }

    /**
     * Returns the given message, which may end with the detail of a failure, as a sentence, which the list of the files
     * which the write couldn't put back can follow.
     *
     * @param message the message.
     * @return the message, with a period at its end if it has none, nor the ideographic one of Chinese.
     */
    public static @NotNull String asSentence(@NotNull String message) {
        return message.endsWith(".") || message.endsWith("\u3002") ? message : message + ".";
    }

    /**
     * Throws the given error if it is a cancellation, as of the progress which the write runs in, which isn't a failure
     * of the write: the platform wants it to go on up, rather than to be told as one.
     *
     * @param error the error.
     */
    public static void rethrowIfCancellation(@NotNull Exception error) {
        if (error instanceof RuntimeException runtime
                && (runtime instanceof ControlFlowException || runtime instanceof CancellationException)) {
            throw runtime;
        }
    }
}
