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
import org.eclipse.lsp4j.debug.ReadMemoryResponse;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/**
 * The pages of memory around a memory reference that the Memory view shows (#2112): a page is read with 'readMemory'
 * the first time one of its bytes is asked for, and kept until the program stops again.
 * <p>
 * Each page keeps what the read before its current one gave, which the view shows while the current read runs, and
 * which tells the bytes that changed. While the program runs, nothing is read. A read whose page is no longer shown is
 * cancelled, with the 'cancel' request when the debug adapter supports it.
 * </p>
 * <p>
 * The cache is used on the EDT; the reads run on pooled threads.
 * </p>
 */
final class MemoryPageCache {

    /**
     * A byte which is not read yet.
     */
    static final int NOT_READ = -1;

    // Gives the client of the debug adapter, which the file of the view keeps weakly: a view left open doesn't keep a
    // debug session which ended
    private final @NotNull Supplier<@Nullable DAPClient> client;
    private final @NotNull Supplier<String> memoryReference;
    private final @NotNull IntConsumer onPageRead;
    private final Map<Integer, Entry> entries = new ConcurrentHashMap<>();
    private volatile boolean reading = true;

    /**
     * A page: its current read, or null when it is to be read again, and what the read before it gave, or null.
     */
    private record Entry(@Nullable PageRead current, @Nullable MemoryPage previous) {
    }

    /**
     * @param client          gives the client of the debug adapter, or null once the debug session ended.
     * @param memoryReference the memory reference, as it is now.
     * @param onPageRead      called with the index of each page once it is read, on any thread.
     */
    MemoryPageCache(@NotNull Supplier<@Nullable DAPClient> client, @NotNull Supplier<String> memoryReference, @NotNull IntConsumer onPageRead) {
        this.client = client;
        this.memoryReference = memoryReference;
        this.onPageRead = onPageRead;
    }

    /**
     * Returns the byte at the given offset from the memory reference, from 0 to 255 or {@link MemoryPage#UNREADABLE},
     * as its current read gives it, or as the read before it gave it while it runs, or {@link #NOT_READ}. Asking for a
     * byte whose page is not read starts its read, unless the program runs.
     */
    int byteAt(int offset) {
        int index = Math.floorDiv(offset, MemoryPage.SIZE);
        var page = readPage(index);
        if (page == null) {
            var entry = entries.get(index);
            page = entry != null ? entry.previous() : null;
        }
        return page != null ? page.byteAt(offset - index * MemoryPage.SIZE) : NOT_READ;
    }

    /**
     * Returns true when the byte at the given offset is read since the last stop of the program.
     */
    boolean isRead(int offset) {
        int index = Math.floorDiv(offset, MemoryPage.SIZE);
        var entry = entries.get(index);
        return entry != null && entry.current() != null && entry.current().page.getNow(null) != null;
    }

    /**
     * Returns true when the byte at the given offset is not the same as the read before gave it: both reads read it,
     * and its value changed.
     */
    boolean isChanged(int offset) {
        int index = Math.floorDiv(offset, MemoryPage.SIZE);
        var entry = entries.get(index);
        if (entry == null || entry.previous() == null || entry.current() == null) {
            return false;
        }
        var page = entry.current().page.getNow(null);
        if (page == null) {
            return false;
        }
        int offsetInPage = offset - index * MemoryPage.SIZE;
        int now = page.byteAt(offsetInPage);
        int before = entry.previous().byteAt(offsetInPage);
        return now != MemoryPage.UNREADABLE && before != MemoryPage.UNREADABLE && now != before;
    }

    /**
     * Returns the error of the read of the page of the given offset, or null when it has none, or isn't read yet.
     */
    @Nullable String errorAt(int offset) {
        var entry = entries.get(Math.floorDiv(offset, MemoryPage.SIZE));
        var page = entry != null && entry.current() != null ? entry.current().page.getNow(null) : null;
        return page != null ? page.error() : null;
    }

    /**
     * Returns the read of the page of the given index, which asking for it starts, unless the program runs: the
     * future then completes once the program stopped and the page is read.
     */
    @NotNull CompletableFuture<MemoryPage> page(int index) {
        var entry = entries.get(index);
        if (entry != null && entry.current() != null) {
            return entry.current().page;
        }
        var read = new PageRead(index);
        entries.put(index, new Entry(read, entry != null ? entry.previous() : null));
        if (reading) {
            read.start();
        }
        return read.page;
    }

    /**
     * Says that the program runs: the pages are not read while it runs, and the reads which run are cancelled.
     */
    void run() {
        reading = false;
        entries.replaceAll((index, entry) -> forget(entry));
    }

    /**
     * Says that the program stopped: each page is read again when it is shown, and keeps what it had, which tells the
     * bytes that changed.
     */
    void stop() {
        entries.replaceAll((index, entry) -> forget(entry));
        reading = true;
    }

    /**
     * Reads again the pages of the given bytes, which the debug adapter says changed, when they are shown.
     *
     * @param from the offset of the first byte.
     * @param to   the offset after the last byte.
     */
    void invalidate(int from, int to) {
        int first = Math.floorDiv(from, MemoryPage.SIZE);
        int last = Math.floorDiv(to - 1, MemoryPage.SIZE);
        entries.replaceAll((index, entry) -> index >= first && index <= last ? forget(entry) : entry);
    }

    /**
     * Forgets what the reads with a memory reference that no longer reads gave: the pages are read again when they are
     * shown, with the memory reference as it is now, and keep what the reads before gave, which tells the bytes that
     * changed.
     */
    void forgetReads() {
        entries.replaceAll((index, entry) -> {
            var current = entry.current();
            if (current != null && !current.page.isDone()) {
                current.cancel();
            }
            return new Entry(null, entry.previous());
        });
    }

    /**
     * Reads again all the pages, when they are shown.
     */
    void invalidateAll() {
        entries.replaceAll((index, entry) -> forget(entry));
    }

    /**
     * Cancels the reads of the pages which are not among the given ones, those that the view shows: they are read
     * again if they are shown again.
     *
     * @param shown the indexes of the pages that the view shows.
     */
    void retain(@NotNull Collection<Integer> shown) {
        entries.replaceAll((index, entry) -> {
            var current = entry.current();
            if (shown.contains(index) || current == null || current.page.isDone()) {
                return entry;
            }
            current.cancel();
            return new Entry(null, entry.previous());
        });
    }

    /**
     * Returns the page of the given index as it is read since the last stop, which asking for it reads, or null while
     * it is read.
     */
    private @Nullable MemoryPage readPage(int index) {
        var entry = entries.get(index);
        if (entry == null || entry.current() == null) {
            if (!reading) {
                return null;
            }
            page(index);
            entry = entries.get(index);
        }
        return entry != null && entry.current() != null ? entry.current().page.getNow(null) : null;
    }

    /**
     * Returns the given page as one to read again, which keeps what it has: its current page once read, else the
     * one before; its read, if it runs, is cancelled.
     */
    private static @NotNull Entry forget(@NotNull Entry entry) {
        var current = entry.current();
        if (current == null) {
            return entry;
        }
        var page = current.page.getNow(null);
        if (page == null) {
            current.cancel();
            return new Entry(null, entry.previous());
        }
        return new Entry(null, page);
    }

    /**
     * The read of a page: its 'readMemory' request, sent from a pooled thread, since the view asks for its bytes on
     * the EDT and sending a request may wait for the connection.
     */
    private final class PageRead {

        private final int index;
        private final CompletableFuture<MemoryPage> page = new CompletableFuture<>();
        private final AtomicReference<CompletableFuture<ReadMemoryResponse>> request = new AtomicReference<>();
        private volatile boolean cancelled;

        PageRead(int index) {
            this.index = index;
        }

        void start() {
            var client = MemoryPageCache.this.client.get();
            if (client == null) {
                page.complete(MemoryPage.failed(index, "The debug session ended."));
                return;
            }
            AppExecutorUtil.getAppExecutorService().execute(() -> {
                if (cancelled) {
                    return;
                }
                var sent = client.readMemory(memoryReference.get(), index * MemoryPage.SIZE, MemoryPage.SIZE);
                request.set(sent);
                if (cancelled) {
                    sent.cancel(true);
                    return;
                }
                sent.whenComplete((response, error) -> {
                    if (cancelled) {
                        return;
                    }
                    page.complete(error == null ? MemoryPage.of(index, response) : MemoryPage.failed(index, messageOf(error)));
                    onPageRead.accept(index);
                });
            });
        }

        /**
         * Cancels the read: its request, with the 'cancel' request when the debug adapter supports it.
         */
        void cancel() {
            cancelled = true;
            var sent = request.get();
            if (sent != null) {
                // From a pooled thread, as the read was sent: cancelling the request writes the 'cancel' request, which
                // would block the EDT while the debug adapter doesn't read (#2416)
                AppExecutorUtil.getAppExecutorService().execute(() -> sent.cancel(true));
            }
            page.cancel(true);
        }
    }

    /**
     * Returns the message of the given error of a request, as the debug adapter gave it.
     */
    static @NotNull String messageOf(@NotNull Throwable error) {
        var cause = error instanceof CompletionException && error.getCause() != null ? error.getCause() : error;
        if (cause instanceof ResponseErrorException responseError) {
            return responseError.getResponseError().getMessage();
        }
        return cause.getMessage() != null ? cause.getMessage() : cause.toString();
    }
}
