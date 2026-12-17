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
package com.redhat.devtools.lsp4ij.launching;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Map;

/**
 * The values of user-defined language servers which belong to this machine, by the id of the language server: the
 * values of the inputs of its command, as a path which an installer gave (#2368), and whether its installer has run.
 * A language server shared with a project shares its other settings, and not these (#2588).
 * <p>
 * The values of a language server which the store doesn't have are none: a getter gives the default, and a setter does
 * nothing.
 */
@ApiStatus.Internal
public interface ServerLocalValues {

    /**
     * Returns the values of the inputs of the command of the given language server, by the id of the input.
     *
     * @param serverId the id of the language server.
     * @return the values of the inputs, empty if none has a value.
     */
    @NotNull
    Map<String, String> getInputValues(@NotNull String serverId);

    /**
     * Stores the values of the inputs of the command of the given language server, and tells the listeners of the
     * settings, as an installer which sets an input does.
     *
     * @param serverId    the id of the language server.
     * @param inputValues the values of the inputs, by the id of the input.
     */
    void setInputValues(@NotNull String serverId, @NotNull Map<String, String> inputValues);

    /**
     * Returns true if the installer of the given language server has run, so that it doesn't run again at its start,
     * and false otherwise.
     *
     * @param serverId the id of the language server.
     * @return true if the installer of the language server has run and false otherwise.
     */
    boolean isInstallAlreadyDone(@NotNull String serverId);

    /**
     * Stores whether the installer of the given language server has run.
     *
     * @param serverId           the id of the language server.
     * @param installAlreadyDone true if the installer has run and false otherwise.
     */
    void setInstallAlreadyDone(@NotNull String serverId, boolean installAlreadyDone);
}
