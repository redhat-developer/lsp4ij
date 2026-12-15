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
package com.redhat.devtools.lsp4ij.client;

import com.google.gson.JsonElement;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Passes the {@code telemetry/event} notifications of a language server to
 * {@link LSPClientFeatures#handleTelemetryEvent} one at a time, in their order, and off the thread which reads the
 * messages of the server (#2248).
 * <p>
 * A language server has one queue, which its restarts keep, as they keep its client features: the events which the
 * client of a stopped server queued still come, before those of the client of the restarted server, and never at the
 * same time as them.
 */
@ApiStatus.Internal
public final class TelemetryEventQueue {

    private static final Logger LOGGER = LoggerFactory.getLogger(TelemetryEventQueue.class);

    /**
     * The most telemetry events of the server which wait for {@link LSPClientFeatures#handleTelemetryEvent}, the one
     * which it handles included: beyond, the next events are dropped, so that a slow handler can't fill the memory.
     */
    static final int MAX_PENDING_EVENTS = 1_000;

    private final @NotNull LanguageServerWrapper wrapper;
    private final Executor executor = AppExecutorUtil.createBoundedApplicationPoolExecutor("LSP Telemetry Events", 1);
    private final AtomicInteger pendingEvents = new AtomicInteger();
    // Whether events are dropped since the backlog was last empty, so that each overload is logged once
    private final AtomicBoolean dropping = new AtomicBoolean();

    /**
     * Creates the queue of the telemetry events of the given language server.
     *
     * @param wrapper the language server.
     */
    public TelemetryEventQueue(@NotNull LanguageServerWrapper wrapper) {
        this.wrapper = wrapper;
    }

    /**
     * Queues an event of the language server, from the thread which reads its messages, which this doesn't block.
     *
     * @param payload the payload of the event, neither empty nor null.
     */
    void add(@NotNull JsonElement payload) {
        if (wrapper.isDisposed()) {
            return;
        }
        // The client features of the language server, which exist while it sends messages: the delivery of a queued
        // event creates none, as it would on a language server that was removed meanwhile, whose features are disposed
        LSPClientFeatures features = wrapper.getClientFeatures();
        if (pendingEvents.incrementAndGet() > MAX_PENDING_EVENTS) {
            // Dropped rather than waited for: this is the thread which reads the messages of the server
            pendingEvents.decrementAndGet();
            if (dropping.compareAndSet(false, true)) {
                LOGGER.warn("Dropping telemetry/event notifications of language server {}: {} wait for its handler",
                        wrapper.getServerDefinition().getId(), MAX_PENDING_EVENTS);
            }
            return;
        }
        executor.execute(() -> {
            try {
                // Still after a stop of the language server, as an event which it sent before it stopped, but no
                // longer once it was removed or its project closed
                if (wrapper.isDisposed() || wrapper.getProject().isDisposed()) {
                    return;
                }
                features.handleTelemetryEvent(payload);
            } catch (RuntimeException e) {
                LOGGER.warn("Failed to handle a telemetry/event notification of language server {}",
                        wrapper.getServerDefinition().getId(), e);
            } finally {
                if (pendingEvents.decrementAndGet() == 0) {
                    dropping.set(false);
                }
            }
        });
    }

    /**
     * Returns the number of events which wait for {@link LSPClientFeatures#handleTelemetryEvent}, the one which it
     * handles included.
     */
    @VisibleForTesting
    int getPendingEvents() {
        return pendingEvents.get();
    }
}
