/*******************************************************************************
 * Copyright (c) 2025 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.dap.configurations.options;

import org.jetbrains.annotations.Nullable;

/**
 * Attach configurable.
 */
public interface AttachConfigurable {

    @Nullable String getAttachAddress();

    void setAttachAddress(@Nullable String attachAddress);

    @Nullable String getAttachPort();

    void setAttachPort(@Nullable String attachPort);

    /**
     * Returns true if an attach starts the command of the Debug Adapter server, as a launch does, and sends it the
     * attach request, instead of connecting to a Debug Adapter server which runs, at the attach address and port: for a
     * Debug Adapter that attaches to the program itself, and talks DAP over its standard input and output, as GDB's,
     * edb's and netcoredbg's do.
     *
     * @return true if an attach starts the command of the Debug Adapter server.
     */
    default boolean isAttachStartServer() {
        return false;
    }

    /**
     * Sets whether an attach starts the command of the Debug Adapter server (see {@link #isAttachStartServer()}).
     * Configurations which can't store it ignore it.
     *
     * @param attachStartServer true if an attach starts the command of the Debug Adapter server.
     */
    default void setAttachStartServer(boolean attachStartServer) {
    }

}
