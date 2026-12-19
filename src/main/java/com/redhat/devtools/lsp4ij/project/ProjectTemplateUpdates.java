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

import com.intellij.notification.Notification;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.project.Project;
import com.intellij.util.concurrency.ThreadingAssertions;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdate;
import com.redhat.devtools.lsp4ij.templates.TemplateUpdates;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.TestOnly;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Tells of the updates of the servers of one kind which a project shares in {@code .lsp4ij} (G23 of #2588) from their
 * templates, which a later LSP4IJ improved (#2589): once after each load of the folders of the project, in that
 * project, rather than once per start of the IDE, as for the servers of the IDE ({@code TemplateUpdateActivity}). A
 * load may bring a server whose template changed, or the update of a teammate, which a pull brought.
 * <ul>
 *     <li>An outdated server is told of once: a later load doesn't tell of it again while its notification hasn't
 *     expired, as after a pull which changed another folder. Once it expired without an action of its own, the next
 *     load tells of it again.</li>
 *     <li>The notification of a server which is no longer offered its update expires: once a pull brought the update
 *     of a teammate, whose base is the template now, or the version which the team ignores, or removed the server.</li>
 * </ul>
 * The templates are read off the event dispatch thread, as their first read loads them all; the servers are then
 * checked, and told of, on the event dispatch thread, as their loads change them.
 */
@ApiStatus.Internal
final class ProjectTemplateUpdates {

    private final @NotNull Project project;
    private final @NotNull Runnable loadTemplates;
    private final @NotNull BooleanSupplier hasServers;
    private final @NotNull Supplier<List<TemplateUpdate>> findOutdated;
    // The notification of each server which was told of, by its id. On the event dispatch thread
    private final Map<String, Told> told = new HashMap<>();
    private volatile @NotNull CompletableFuture<List<Notification>> lastCheck =
            CompletableFuture.completedFuture(List.of());

    /**
     * Creates the notifier of the updates of the servers of one kind of the given project.
     *
     * @param project       the project.
     * @param loadTemplates loads the templates of the servers, off the event dispatch thread.
     * @param hasServers    returns true if the project has a server of the kind.
     * @param findOutdated  returns the updates of the servers of the kind of the project which are offered one.
     */
    ProjectTemplateUpdates(@NotNull Project project,
                           @NotNull Runnable loadTemplates,
                           @NotNull BooleanSupplier hasServers,
                           @NotNull Supplier<List<TemplateUpdate>> findOutdated) {
        this.project = project;
        this.loadTemplates = loadTemplates;
        this.hasServers = hasServers;
        this.findOutdated = findOutdated;
    }

    private record Told(@NotNull TemplateUpdate update, @NotNull Notification notification) {
    }

    /**
     * Checks the servers once a load of the folders of the project registered them, and tells of those which are
     * offered an update, once the templates are read; on the event dispatch thread, as the load.
     */
    void check() {
        ThreadingAssertions.assertEventDispatchThread();
        var check = new CompletableFuture<List<Notification>>();
        lastCheck = check;
        if (told.isEmpty() && !hasServers.getAsBoolean()) {
            check.complete(List.of());
            return;
        }
        ApplicationManager.getApplication().executeOnPooledThread(() -> {
            try {
                loadTemplates.run();
            } finally {
                // Once the dialogs which show close, as the settings, whose Apply could write the folder meanwhile
                ApplicationManager.getApplication().invokeLater(() -> notifyOutdated(check), ModalityState.nonModal(),
                        project.getDisposed());
            }
        });
    }

    private void notifyOutdated(@NotNull CompletableFuture<List<Notification>> check) {
        try {
            told.values().removeIf(earlier -> {
                if (earlier.notification().isExpired()) {
                    return true;
                }
                if (earlier.update().isOffered()) {
                    return false;
                }
                earlier.notification().expire();
                return true;
            });
            List<Notification> notified = new ArrayList<>();
            for (var update : findOutdated.get()) {
                if (told.containsKey(update.getServerId())) {
                    continue;
                }
                var notification = TemplateUpdates.createNotification(project, update);
                told.put(update.getServerId(), new Told(update, notification));
                notification.notify(project);
                notified.add(notification);
            }
            check.complete(notified);
        } catch (RuntimeException | Error e) {
            check.completeExceptionally(e);
            throw e;
        }
    }

    /**
     * Returns the last check, which completes with the notifications which it showed once it told of the outdated
     * servers; never, if the project closed before.
     *
     * @return the last check.
     */
    @TestOnly
    @NotNull CompletableFuture<List<Notification>> getLastCheck() {
        return lastCheck;
    }
}
