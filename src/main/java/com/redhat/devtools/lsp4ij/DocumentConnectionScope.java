/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

/**
 * Owns temporary document connections for one request. Closing the scope releases only
 * its claims; an editor, another scope, or an ordinary feature can retain a connection.
 */
public final class DocumentConnectionScope implements AutoCloseable {
    // How many times the last editor of the file had closed when the editor asked for the connection, and null for a
    // request: a close since then disconnected the file, which the connection of the editor then leaves disconnected
    private final @Nullable Integer editorCloses;

    private final List<Runnable> releases = new ArrayList<>();
    private boolean closed;

    /**
     * Creates a scope for the connections of one request, which connect a document for the time of the request, also
     * when the last editor of its file closes meanwhile.
     */
    public DocumentConnectionScope() {
        this(null);
    }

    private DocumentConnectionScope(@Nullable Integer editorCloses) {
        this.editorCloses = editorCloses;
    }

    /**
     * Returns a scope for the connection which an editor of a file asks for, when the last editor of the file had
     * closed the given number of times. A close since then disconnected the file, which this connection then leaves
     * disconnected, rather than connecting it again for a moment, until the scope is released (#2717).
     *
     * @param editorCloses how many times the last editor of the file had closed in the project of the editor, as
     *                     {@link ConnectDocumentToLanguageServerSetupParticipant#getEditorCloses} gives it.
     * @return the scope.
     */
    @ApiStatus.Internal
    public static @NotNull DocumentConnectionScope forEditor(int editorCloses) {
        return new DocumentConnectionScope(editorCloses);
    }

    /**
     * Returns how many times the last editor of the file had closed when the editor asked for the connection, and null
     * for the connections of a request.
     */
    @Nullable Integer getEditorCloses() {
        return editorCloses;
    }

    void register(Runnable release) {
        synchronized (this) {
            if (!closed) {
                releases.add(release);
                return;
            }
        }
        release.run();
    }

    @Override
    public void close() {
        List<Runnable> pending;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            pending = List.copyOf(releases);
            releases.clear();
        }
        pending.forEach(Runnable::run);
    }
}
