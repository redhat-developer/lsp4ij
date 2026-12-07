/*******************************************************************************
 * Copyright (c) 2025 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.installation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Command line of DAP/LSP server updater API.
 */
public interface CommandLineUpdater {

    /**
     * Returns the command line of the DAP/LSP server.
     * @return the command line of the DAP/LSP server.
     */
    String getCommandLine();

    /**
     * Set the command line of the DAP/LSP server.
     *
     * @param commandLine the command line of the DAP/LSP server.
     */
    void setCommandLine(String commandLine);

    /**
     * Returns how LSP4IJ starts the DAP/LSP server, with its current command line, for the {@code initialize} task of
     * its installer, or null if this updater doesn't know it: the {@code initialize} task then fails.
     *
     * @return how LSP4IJ starts the DAP/LSP server, or null if this updater doesn't know it.
     */
    default @Nullable ServerStarter getServerStarter() {
        return null;
    }

    /**
     * Sets the value of an input of the command of the DAP/LSP server, which the command takes as {@code ${input:id}},
     * instead of the whole command, so that the changes which the user made to the command stay, as for the
     * {@code setInput} task of an installer.
     *
     * @param id    the id of the input.
     * @param value the value of the input.
     * @return true if the input is set, and false if the server has no input of that id, or this updater can't set
     * inputs, as by default: the {@code setInput} task then fails.
     */
    default boolean setInput(@NotNull String id, @NotNull String value) {
        return false;
    }

}
