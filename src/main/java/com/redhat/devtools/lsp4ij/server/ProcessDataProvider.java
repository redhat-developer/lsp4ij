/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Process data provider (pid and commands)
 */
public interface ProcessDataProvider {

    /**
     * Returns the current process pid and null otherwise.
     *
     * @return the current process pid and null otherwise.
     */
    @Nullable Long getPid();

    /**
     * Returns the commands used to start the language server.
     *
     * @return the commands used to start the language server.
     */
    List<String> getCommands();

    /**
     * Returns the pid of the given process, and null when there is no process or the process can't tell its pid, as a
     * process that the IDE's WSL agent starts, whose {@link Process#pid()} throws {@link UnsupportedOperationException}:
     * such a process has no pid on the side of the IDE.
     *
     * @param process the process, or null.
     * @return the pid of the process, and null when there is none.
     */
    static @Nullable Long pidOf(@Nullable Process process) {
        if (process == null) {
            return null;
        }
        try {
            return process.pid();
        } catch (UnsupportedOperationException e) {
            return null;
        }
    }

    /**
     * Returns the pid that the given provider gives, and null when it gives none or can't tell it, as
     * {@link #pidOf(Process)} does for a process: the pid is only shown, so a provider which can't tell it, such as one
     * whose process the IDE's WSL agent starts, must not fail what asks for it.
     *
     * @param provider the provider.
     * @return the pid that the provider gives, and null when there is none.
     */
    static @Nullable Long pidOf(@NotNull ProcessDataProvider provider) {
        try {
            return provider.getPid();
        } catch (UnsupportedOperationException e) {
            return null;
        }
    }
}
