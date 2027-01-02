/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.lifecycle;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.eclipse.lsp4j.jsonrpc.messages.MessageIssue;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Language server lifecycle manager
 */
public class LanguageServerLifecycleManager {

    public static LanguageServerLifecycleManager getInstance(@NotNull Project project) {
        return project.getService(LanguageServerLifecycleManager.class);
    }

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServerLifecycleManager.class);

    private final Collection<LanguageServerLifecycleListener> listeners;

    private boolean disposed;

    public LanguageServerLifecycleManager() {
        this(new ConcurrentLinkedQueue<>());
    }

    public LanguageServerLifecycleManager(Collection<LanguageServerLifecycleListener> listeners) {
        this.listeners = listeners;
    }

    public void addLanguageServerLifecycleListener(LanguageServerLifecycleListener listener) {
        this.listeners.add(listener);
    }

    public void removeLanguageServerLifecycleListener(LanguageServerLifecycleListener listener) {
        this.listeners.remove(listener);
    }

    public void onStatusChanged(LanguageServerWrapper languageServer) {
        if (isDisposed()) {
            return;
        }
        for (LanguageServerLifecycleListener listener : this.listeners) {
            try {
                listener.handleStatusChanged(languageServer);
            } catch (Exception e) {
                LOGGER.error("Error while status changed of the language server '{}'", languageServer.getServerDefinition().getId(), e);
            }
        }
    }

    public void logLSPMessage(Message message, MessageConsumer consumer, LanguageServerWrapper languageServer) {
        logLSPMessage(message, List.of(), consumer, languageServer);
    }

    /**
     * Traces the given message, which LSP4J could not parse for the given issues, or parsed if there are none, and
     * tells the listeners about it.
     *
     * @param message        the message.
     * @param issues         the issues that LSP4J found in the message, which are empty if it parsed it.
     * @param consumer       the message consumer.
     * @param languageServer the language server.
     */
    public void logLSPMessage(Message message, List<MessageIssue> issues, MessageConsumer consumer, LanguageServerWrapper languageServer) {
        if (isDisposed()) {
            return;
        }
        try {
            // The trace is kept even if no LSP console takes it yet, as at the start of the IDE, before the LSP console
            // exists: it shows the trace once it opens (#19)
            languageServer.addTrace(message, issues, consumer);
        } catch (Exception e) {
            LOGGER.error("Error while tracing LSP message of the language server '{}'", languageServer.getServerDefinition().getId(), e);
        }
        for (LanguageServerLifecycleListener listener : this.listeners) {
            try {
                listener.handleLSPMessage(message, consumer, languageServer);
            } catch (Exception e) {
                LOGGER.error("Error while handling LSP message of the language server '{}'", languageServer.getServerDefinition().getId(), e);
            }
        }
    }

    public void onDisposed(LanguageServerWrapper languageServer) {
        if (isDisposed()) {
            return;
        }
        for (LanguageServerLifecycleListener listener : this.listeners) {
            try {
                listener.handleDisposed(languageServer);
            } catch (Exception e) {
                LOGGER.error("Error while disposing the language server '{}'", languageServer.getServerDefinition().getId(), e);
            }
        }
    }

    public void onPendingStopChanged(LanguageServerWrapper languageServer) {
        if (isDisposed()) {
            return;
        }
        for (LanguageServerLifecycleListener listener : this.listeners) {
            try {
                listener.handlePendingStopChanged(languageServer);
            } catch (Exception e) {
                LOGGER.error("Error while handling pending stop change of the language server '{}'", languageServer.getServerDefinition().getId(), e);
            }
        }
    }

    @ApiStatus.Internal
    public void onWaitingForDebugger(@NotNull LanguageServerWrapper languageServer) {
        if (isDisposed()) {
            return;
        }
        for (LanguageServerLifecycleListener listener : this.listeners) {
            try {
                listener.handleWaitingForDebugger(languageServer);
            } catch (Exception e) {
                LOGGER.error("Error while handling the wait of the language server '{}' for a debugger",
                        languageServer.getServerDefinition().getId(), e);
            }
        }
    }

    public void onError(LanguageServerWrapper languageServer, Throwable exception) {
        if (isDisposed()) {
            return;
        }
        for (LanguageServerLifecycleListener listener : this.listeners) {
            try {
                listener.handleError(languageServer, exception);
            } catch (Exception e) {
                LOGGER.error("Error while handling error of the language server '{}'", languageServer.getServerDefinition().getId(), e);
            }
        }
    }
    public boolean isDisposed() {
        return disposed;
    }

    public void dispose() {
        disposed = true;
        listeners.forEach(LanguageServerLifecycleListener::dispose);
        listeners.clear();
    }


}
