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
package com.redhat.devtools.lsp4ij.installation;

import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.jetbrains.annotations.NotNull;

/**
 * The error of a server which doesn't start as it isn't installed: its installer installs it into the user's
 * environment outside LSP4IJ, and the user answered "Not now" when LSP4IJ asked whether to install it (#1958), or, for
 * a debug adapter, the run of its installer stopped at a {@code showMessage} without actions, which says what is
 * missing ({@link InstallerMessageShownException}, #2481). Its message says that the server isn't installed, and, for a
 * language server or a debug adapter, how to install it. It
 * has no stack trace, which would say nothing more to the user, as the LSP
 * console shows the error of a language server with its stack trace.
 */
public class ServerNotInstalledException extends CannotStartProcessException {

    /**
     * Creates the error of a server which isn't installed.
     *
     * @param message what the user sees: that the server isn't installed, and how to install it.
     */
    public ServerNotInstalledException(@NotNull String message) {
        super(message);
    }

    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
