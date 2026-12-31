/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * A connection provider which starts the process of its language server: the command which starts it, and the
 * directory where it starts, in which the {@code start} of the installer of the language server checks, before each
 * start, that the runtime which it needs runs (#2502).
 */
@ApiStatus.Internal
public interface ServerProcessStart {

    /**
     * Returns the command which starts the language server, or null if it starts none, as one that LSP4IJ connects to.
     *
     * @return the command which starts the language server, or null.
     */
    @Nullable String getStartCommand();

    /**
     * Returns the directory where the language server starts, or null if it starts in no directory of its own.
     *
     * @return the directory where the language server starts, or null.
     */
    @Nullable String getStartDirectory();

    /**
     * Returns the environment of the process of the language server: the environment variables of the language server
     * over those of the IDE, as its command line gives them.
     *
     * @return the environment of the process of the language server.
     */
    @NotNull Map<String, String> getStartEnvironment();

    /**
     * Sets the PATH of the process of the language server, with which it finds the runtime which LSP4IJ installed, as
     * the check before the start says (#3017).
     *
     * @param path the PATH.
     */
    void setStartPath(@NotNull String path);
}
