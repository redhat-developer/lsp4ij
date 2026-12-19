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
 * Provider for workspace folder strategies.
 *
 * <p>This interface is meant to register workspace folder strategies with the extension point
 * {@link WorkspaceFolderStrategy#EP_NAME}, which LSP4IJ doesn't read yet: a plugin gives its strategy with
 * {@link com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature#createStrategy()}. It stays experimental
 * until the extension point is either used or removed, see
 * <a href="https://github.com/redhat-developer/lsp4ij/issues/2752">#2752</a>.</p>
 */
@ApiStatus.Experimental
public interface WorkspaceFolderStrategyProvider {

    /**
     * Creates a new instance of the workspace folder strategy.
     *
     * @return a new workspace folder strategy instance
     */
    @NotNull
    WorkspaceFolderStrategy createStrategy();
}
