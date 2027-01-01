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

import com.google.gson.JsonObject;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Reads the settings of a {@code .vscode/settings.json} which isn't valid, as while the user types, as far as they can
 * be read, as VS Code does (#2920). It needs the JSON module of the IDE.
 */
@ApiStatus.Internal
public interface VSCodeSettingsRecovery {

    /**
     * Returns the recovery, or null in an IDE without the JSON module.
     */
    static @Nullable VSCodeSettingsRecovery getInstance() {
        return ApplicationManager.getApplication().getService(VSCodeSettingsRecovery.class);
    }

    /**
     * Returns the settings of the given content which can be read. Call it in a read action.
     *
     * @param project the project.
     * @param content the content of the file.
     * @return the settings, or null if none can be read.
     */
    @Nullable
    JsonObject recover(@NotNull Project project, @NotNull String content);
}
