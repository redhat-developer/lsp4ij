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
package com.redhat.devtools.lsp4ij.features.workspaceFolder;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Provider for workspace folder strategies, for the extension point
 * {@code com.redhat.devtools.lsp4ij.workspaceFolderStrategy}.
 *
 * @deprecated LSP4IJ never read the extension point {@code com.redhat.devtools.lsp4ij.workspaceFolderStrategy}, so a
 * provider registered with it gives no strategy. A plugin gives the strategy of its language server by overriding
 * {@link com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature#createStrategy()}.
 */
@Deprecated(since = "0.31.1", forRemoval = true)
@ApiStatus.ScheduledForRemoval(inVersion = "0.32.0")
public interface WorkspaceFolderStrategyProvider {

    /**
     * Creates a new instance of the workspace folder strategy.
     *
     * @return a new workspace folder strategy instance
     */
    @NotNull
    WorkspaceFolderStrategy createStrategy();
}
