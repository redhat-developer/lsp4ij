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

import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Loads the language servers and the debug adapters which a project shares in its folder {@code .lsp4ij/} once the
 * project opens, if the project is trusted (#2588): see {@link ProjectServersLoader}.
 * <p>
 * A project activity runs in a background coroutine: the folders are refreshed in the VFS outside the event dispatch
 * thread, and read in a read action which doesn't block a write. It needs no index, so it runs without waiting for
 * indexing to end. A project without {@code .lsp4ij} costs one check that the folder is there.
 */
@ApiStatus.Internal
public class ProjectServersStartupActivity implements ProjectActivity, DumbAware {

    @Override
    public @Nullable Object execute(@NotNull Project project, @NotNull Continuation<? super Unit> continuation) {
        ProjectServersLoader.getInstance(project).load();
        return null;
    }
}
