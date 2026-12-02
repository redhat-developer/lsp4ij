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
package com.redhat.devtools.lsp4ij.dap.memory;

import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.LightVirtualFile;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.Reference;
import java.lang.ref.WeakReference;
import java.util.Arrays;

/**
 * The file of a Memory view (#2112): the memory around a memory reference of a debug session, which its editor,
 * {@link DAPMemoryFileEditor}, shows. The file keeps the client of the session weakly, so that a tab left open doesn't
 * keep a session that ended.
 */
public final class DAPMemoryFile extends LightVirtualFile {

    private final @NotNull Reference<DAPClient> client;
    private final @NotNull String memoryReference;

    private DAPMemoryFile(@NotNull String name, @NotNull DAPClient client, @NotNull String memoryReference) {
        super(name + " · " + memoryReference, DAPMemoryFileType.INSTANCE, "");
        this.client = new WeakReference<>(client);
        this.memoryReference = memoryReference;
        setWritable(false);
    }

    /**
     * Opens the Memory view of the given memory reference of the given client in an editor tab, or selects its tab
     * when it is open already.
     *
     * @param project         the project.
     * @param client          the client of the debug session.
     * @param name            the name of the value whose memory it is, as its tab shows it.
     * @param memoryReference the memory reference.
     * @return the file of the Memory view.
     */
    public static @NotNull DAPMemoryFile open(@NotNull Project project,
                                              @NotNull DAPClient client,
                                              @NotNull String name,
                                              @NotNull String memoryReference) {
        var manager = FileEditorManager.getInstance(project);
        var file = Arrays.stream(manager.getOpenFiles())
                .filter(open -> open instanceof DAPMemoryFile memory
                        && memory.getClient() == client
                        && memory.getMemoryReference().equals(memoryReference))
                .map(DAPMemoryFile.class::cast)
                .findFirst()
                .orElseGet(() -> new DAPMemoryFile(name, client, memoryReference));
        manager.openFile(file, true);
        return file;
    }

    /**
     * Returns the client of the debug session, or null once the session ended and its client is gone.
     *
     * @return the client of the debug session, or null.
     */
    public @Nullable DAPClient getClient() {
        return client.get();
    }

    /**
     * Returns the memory reference which the view shows the memory around.
     *
     * @return the memory reference.
     */
    public @NotNull String getMemoryReference() {
        return memoryReference;
    }
}
