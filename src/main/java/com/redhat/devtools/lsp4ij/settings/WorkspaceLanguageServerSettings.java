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

import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.components.StoragePathMacros;
import com.intellij.openapi.project.Project;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * The settings of the language servers in a project which are the user's own: whether the user disabled a language
 * server in this project (#1393). The workspace file of the project ({@code .idea/workspace.xml}) keeps them, which
 * IntelliJ keeps out of version control, so that a language server which one user disabled stays enabled for the
 * others who share the project. The settings of a project which a team may share are
 * {@link ProjectLanguageServerSettings}.
 */
@ApiStatus.Internal
@State(
        name = "LanguageServerWorkspaceSettings",
        storages = @Storage(StoragePathMacros.WORKSPACE_FILE)
)
public class WorkspaceLanguageServerSettings extends LanguageServerSettings {

    public static WorkspaceLanguageServerSettings getInstance(@NotNull Project project) {
        return project.getService(WorkspaceLanguageServerSettings.class);
    }
}
