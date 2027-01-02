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
package com.redhat.devtools.lsp4ij.ui.widget;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.lang.lsWidget.LanguageServicePopupSection;
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItem;
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItemsProvider;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleListener;
import com.redhat.devtools.lsp4ij.lifecycle.LanguageServerLifecycleManager;
import com.redhat.devtools.lsp4ij.project.ProjectLanguageServers;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinitionListener;
import kotlin.Unit;
import kotlin.jvm.functions.Function0;
import org.eclipse.lsp4j.jsonrpc.MessageConsumer;
import org.eclipse.lsp4j.jsonrpc.messages.Message;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shows the language servers of LSP4IJ in IntelliJ's status bar widget "Language Services", next to those of the IDE's
 * own LSP client (#212): those which serve the current file first, and then the others of the project. A language
 * server which is stopped, without an error, isn't shown, as the widget lists what runs.
 * <p>
 * IntelliJ's API of the widget is experimental, so that only this package uses it.
 */
@ApiStatus.Internal
public class LanguageServersWidgetItemsProvider extends LanguageServiceWidgetItemsProvider {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServersWidgetItemsProvider.class);

    private static final Comparator<LanguageServerWidgetItem> BY_NAME =
            Comparator.comparing(LanguageServerWidgetItem::getName, String.CASE_INSENSITIVE_ORDER);

    /**
     * Returns an item for each language server of the given project which runs, starts, is being installed, isn't
     * installed or failed. The widget asks for them in the background, in a read action.
     */
    @Override
    public @NotNull List<LanguageServiceWidgetItem> createWidgetItems(@NotNull Project project,
                                                                      @Nullable VirtualFile currentFile) {
        if (project.isDefault() || project.isDisposed()) {
            return List.of();
        }
        var accessor = LanguageServiceAccessor.getInstance(project);
        var languageServers = accessor.getStartedServers();
        if (languageServers.isEmpty()) {
            return List.of();
        }
        var psiFile = currentFile != null ? LSPIJUtils.getPsiFile(currentFile, project) : null;
        Set<LanguageServerWrapper> ofCurrentFile = psiFile != null
                ? accessor.getLanguageServersMappedTo(psiFile)
                : Set.of();
        return languageServers.stream()
                .map(languageServer -> createWidgetItem(languageServer, ofCurrentFile.contains(languageServer)
                        ? LanguageServicePopupSection.ForCurrentFile
                        : LanguageServicePopupSection.Other))
                .filter(Objects::nonNull)
                .sorted(BY_NAME)
                .map(LanguageServiceWidgetItem.class::cast)
                .toList();
    }

    /**
     * Returns the item of the given language server, or null if the widget doesn't show it, or if the code of its
     * plugin fails: an exception here would stop the widget, also for the other language servers and those of the IDE.
     */
    private static @Nullable LanguageServerWidgetItem createWidgetItem(@NotNull LanguageServerWrapper languageServer,
                                                                       @NotNull LanguageServicePopupSection section) {
        try {
            return LanguageServerWidgetItem.create(languageServer, section);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            // Of a future of the plugin, unless the widget itself is cancelled. The IDE doesn't log such an exception
            ProgressManager.checkCanceled();
            LOGGER.warn("Cannot show the language server '{}' in the status bar: {}",
                    languageServer.getServerDefinition().getId(), e.toString());
            return null;
        } catch (Exception | LinkageError e) {
            LOGGER.warn("Cannot show the language server '{}' in the status bar",
                    languageServer.getServerDefinition().getId(), e);
            return null;
        }
    }

    @Override
    public void registerWidgetUpdaters(@NotNull Project project,
                                       @NotNull Disposable widgetDisposable,
                                       @NotNull Function0<Unit> updateWidget) {
        var manager = LanguageServerLifecycleManager.getInstance(project);
        var updater = new WidgetUpdater(project, updateWidget);
        manager.addLanguageServerLifecycleListener(updater);
        // The name and the icon, which the settings change while the language server runs
        var definitionListener = new LanguageServerDefinitionListener() {
            @Override
            public void handleAdded(@NotNull LanguageServerAddedEvent event) {
                // It doesn't run yet
            }

            @Override
            public void handleRemoved(@NotNull LanguageServerRemovedEvent event) {
                // It is disposed, which the updater hears
            }

            @Override
            public void handleChanged(@NotNull LanguageServerChangedEvent event) {
                updater.update();
            }
        };
        var registry = LanguageServersRegistry.getInstance();
        var projectServers = ProjectLanguageServers.getInstance(project);
        registry.addLanguageServerDefinitionListener(definitionListener);
        projectServers.addLanguageServerDefinitionListener(definitionListener);
        Disposer.register(widgetDisposable, () -> {
            manager.removeLanguageServerLifecycleListener(updater);
            registry.removeLanguageServerDefinitionListener(definitionListener);
            projectServers.removeLanguageServerDefinitionListener(definitionListener);
            updater.dispose();
        });
    }

    /**
     * Updates the widget when a language server changes its status or its settings, reports an error or goes.
     */
    private static final class WidgetUpdater implements LanguageServerLifecycleListener {

        private static final long UPDATE_DELAY_MILLIS = 100;

        private final @NotNull Project project;
        private final @NotNull Function0<Unit> updateWidget;
        private final AtomicBoolean pending = new AtomicBoolean();
        private volatile boolean disposed;

        private WidgetUpdater(@NotNull Project project, @NotNull Function0<Unit> updateWidget) {
            this.project = project;
            this.updateWidget = updateWidget;
        }

        /**
         * Updates the widget a moment later, once for the changes which come meanwhile. The constructor of the widget,
         * which registers this, can still run in the background, and the widget can't update until it ends, at least
         * up to IntelliJ 2026.2.
         */
        private void update() {
            if (disposed || !pending.compareAndSet(false, true)) {
                return;
            }
            AppExecutorUtil.getAppScheduledExecutorService().schedule(
                    () -> ApplicationManager.getApplication().invokeLater(() -> {
                        pending.set(false);
                        if (!disposed) {
                            updateWidget.invoke();
                        }
                    }, ModalityState.any(), project.getDisposed()),
                    UPDATE_DELAY_MILLIS, TimeUnit.MILLISECONDS);
        }

        @Override
        public void handleStatusChanged(@NotNull LanguageServerWrapper languageServer) {
            update();
        }

        @Override
        public void handleDisposed(@NotNull LanguageServerWrapper languageServer) {
            update();
        }

        @Override
        public void handleError(@NotNull LanguageServerWrapper languageServer, @NotNull Throwable exception) {
            update();
        }

        @Override
        public void handleLSPMessage(@NotNull Message message,
                                     @NotNull MessageConsumer messageConsumer,
                                     @NotNull LanguageServerWrapper languageServer) {
            // The widget shows no messages
        }

        @Override
        public void dispose() {
            disposed = true;
        }
    }
}
