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

import com.redhat.devtools.lsp4ij.installation.definition.InstallerContext;
import com.redhat.devtools.lsp4ij.server.CannotStartProcessException;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Says that the {@code start} of the installer of a language server failed before the start of its process, as when
 * the runtime which it needs doesn't run in the directory where it starts (#2502). The notification which says that
 * the language server can't start shows the message of the installer, with its actions, as one which sets a version
 * of the runtime for the project.
 */
@ApiStatus.Internal
public final class StartCheckFailedException extends CannotStartProcessException {

    private final transient @NotNull InstallerContext.StartFailure failure;

    public StartCheckFailedException(@NotNull InstallerContext.StartFailure failure) {
        super(failure.getPlainText());
        this.failure = failure;
    }

    /**
     * Returns what the {@code start} of the installer says.
     *
     * @return what the {@code start} of the installer says.
     */
    public @NotNull InstallerContext.StartFailure getFailure() {
        return failure;
    }
}
