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

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * The error of a debug adapter which isn't installed as the run of its installer failed at a {@code showMessage} task
 * without actions, which showed the user what is missing, as a tool that the server needs (#2481). The debug session
 * doesn't start, and no balloon other than the message of the installer needs to say why.
 */
@ApiStatus.Internal
public final class InstallerMessageShownException extends ServerNotInstalledException {

    /**
     * Creates the error of a server whose installer showed what is missing.
     *
     * @param message what the user sees where the server would have started: that the server isn't installed.
     */
    public InstallerMessageShownException(@NotNull String message) {
        super(message);
    }
}
