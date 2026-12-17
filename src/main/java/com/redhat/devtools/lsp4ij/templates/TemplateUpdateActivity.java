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
package com.redhat.devtools.lsp4ij.templates;

import com.intellij.notification.Notification;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tells, once per IDE start, after the first project opens, which user-defined language servers and debug adapters
 * have a template which a later LSP4IJ improved (#2589): one notification for each, with Show changes, Apply and Ignore
 * this version (see {@link TemplateUpdates}). The settings are those of the IDE, so the first project tells for all.
 * <p>
 * A project activity runs in a background coroutine: the check reads the templates, which may load them, outside the
 * event dispatch thread. It needs no index, so it runs without waiting for indexing to end.
 */
@ApiStatus.Internal
public class TemplateUpdateActivity implements ProjectActivity, DumbAware {

    /**
     * Set by the first check, so that the IDE tells once per start, not once per opened project.
     */
    private static final AtomicBoolean CHECKED = new AtomicBoolean();

    @Override
    public @Nullable Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        notifyOnce(project, CHECKED);
        return null;
    }

    /**
     * Notifies the outdated servers in the given project, unless {@code checked} is already set.
     *
     * @param project the project in which the notifications show.
     * @param checked set by the first check, to tell only once.
     * @return the notifications, one for each outdated server, none if it told already.
     */
    @VisibleForTesting
    static @NotNull List<Notification> notifyOnce(@NotNull Project project, @NotNull AtomicBoolean checked) {
        if (!checked.compareAndSet(false, true)) {
            return List.of();
        }
        List<Notification> notifications = TemplateUpdates.findOutdated().stream()
                .map(update -> TemplateUpdates.createNotification(project, update))
                .toList();
        notifications.forEach(notification -> notification.notify(project));
        return notifications;
    }
}
