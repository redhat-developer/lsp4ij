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
package com.redhat.devtools.lsp4ij.settings;

import com.intellij.openapi.project.Project;
import com.intellij.util.messages.Topic;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Told on the application message bus when the user disables a language server in one scope, or enables it again
 * (#1393), see {@link LanguageServerEnablement}: once the language server stopped or started for it.
 */
@ApiStatus.Internal
public interface LanguageServerEnablementListener {

    @Topic.AppLevel
    Topic<LanguageServerEnablementListener> TOPIC = new Topic<>(LanguageServerEnablementListener.class,
            Topic.BroadcastDirection.NONE);

    /**
     * Called when the user disabled the language server with the given id in one scope, or enabled it again.
     *
     * @param languageServerId the language server id.
     * @param project          the project for a change in one project, and null for a change in all projects.
     * @param enabled          true if the language server is enabled in that scope now, false if it is disabled.
     */
    void enablementChanged(@NotNull String languageServerId, @Nullable Project project, boolean enabled);
}
