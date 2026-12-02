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

import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.dap.client.DAPClient;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * The pages of memory around a memory reference that the Memory view shows (#2112): a page is read with 'readMemory'
 * the first time a byte of it is asked for, and kept.
 */
final class MemoryPageCache {

    /**
     * A byte whose page is being read.
     */
    static final int NOT_READ = -1;

    // Gives the client of the debug adapter, which the file of the view keeps weakly: a view left open doesn't keep a
    // debug session which ended
    private final @NotNull Supplier<@Nullable DAPClient> client;
    private final @NotNull String memoryReference;
    private final @NotNull IntConsumer onPageRead;
    private final Map<Integer, CompletableFuture<MemoryPage>> pages = new ConcurrentHashMap<>();

    /**
     * @param client          gives the client of the debug adapter, or null once the debug session ended.
     * @param memoryReference the memory reference.
     * @param onPageRead      called with the index of each page once it is read, on any thread.
     */
    MemoryPageCache(@NotNull Supplier<@Nullable DAPClient> client, @NotNull String memoryReference, @NotNull IntConsumer onPageRead) {
        this.client = client;
        this.memoryReference = memoryReference;
        this.onPageRead = onPageRead;
    }

    /**
     * Returns the byte at the given offset from the memory reference, from 0 to 255, {@link MemoryPage#UNREADABLE}, or
     * {@link #NOT_READ} while its page is read, which asking for it starts.
     */
    int byteAt(int offset) {
        int index = Math.floorDiv(offset, MemoryPage.SIZE);
        var page = page(index).getNow(null);
        return page != null ? page.byteAt(offset - index * MemoryPage.SIZE) : NOT_READ;
    }

    /**
     * Returns the error of the read of the page of the given offset, or null when it has none, or isn't read yet.
     */
    @Nullable String errorAt(int offset) {
        var page = pages.get(Math.floorDiv(offset, MemoryPage.SIZE));
        var read = page != null ? page.getNow(null) : null;
        return read != null ? read.error() : null;
    }

    /**
     * Returns the page of the given index, which asking for it reads, once.
     */
    @NotNull CompletableFuture<MemoryPage> page(int index) {
        return pages.computeIfAbsent(index, this::read);
    }

    /**
     * Forgets the pages, which are read again when they are asked for.
     */
    void clear() {
        pages.clear();
    }

    private @NotNull CompletableFuture<MemoryPage> read(int index) {
        var client = this.client.get();
        if (client == null) {
            return CompletableFuture.completedFuture(MemoryPage.failed(index, "The debug session ended."));
        }
        // Sent from a pooled thread: the Memory view asks for its bytes on the EDT, and sending a request may wait for
        // the connection
        return CompletableFuture.supplyAsync(() -> client.readMemory(memoryReference, index * MemoryPage.SIZE, MemoryPage.SIZE),
                        AppExecutorUtil.getAppExecutorService())
                .thenCompose(response -> response)
                .handle((response, error) -> error == null ?
                        MemoryPage.of(index, response) :
                        MemoryPage.failed(index, messageOf(error)))
                .whenComplete((page, error) -> onPageRead.accept(index));
    }

    private static @NotNull String messageOf(@NotNull Throwable error) {
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof ResponseErrorException responseError) {
            return responseError.getResponseError().getMessage();
        }
        return cause.getMessage() != null ? cause.getMessage() : cause.toString();
    }
}
