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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import org.jetbrains.annotations.NotNull;

/**
 * An input of the command of a user-defined language server, as its template declares it in {@code inputs}: a value
 * which the user, or the installer of the language server, fills in, and which the command takes as
 * {@code ${input:id}} (#2368).
 *
 * @param id                the id of the input, which the command takes as {@code ${input:id}}.
 * @param description       what the input is, as the settings show it, such as "Path to globalTypes.d.luau".
 * @param optional          true if the language server starts without the input: an argument of the command which
 *                          takes it is then left out while it is empty.
 * @param filledByInstaller true if the installer of the language server sets the input, with a {@code setInput}
 *                          task, and false if the user fills it in.
 */
public record UserDefinedInput(@NotNull String id,
                               @NotNull String description,
                               boolean optional,
                               boolean filledByInstaller) {

    /**
     * The {@code filledBy} of an input which the installer of the language server sets.
     */
    public static final @NotNull String FILLED_BY_INSTALLER = "installer";

    /**
     * Returns the text by which a command takes the input of the given id.
     *
     * @param id the id of the input.
     * @return the reference to the input in a command, {@code ${input:id}}.
     */
    public static @NotNull String reference(@NotNull String id) {
        return "${input:" + id + "}";
    }
}
