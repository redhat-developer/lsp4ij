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
package com.redhat.devtools.lsp4ij.dap.settings;

import com.redhat.devtools.lsp4ij.dap.definitions.DebugAdapterServerDefinition;
import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.ItemSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * Where the settings of a debug adapter are stored, which the code that reads or changes the stored values of one
 * debug adapter goes through, so that a debug adapter can be stored elsewhere than in the settings of the IDE, as one
 * shared with a project in its {@code .lsp4ij} folder (#2588).
 */
@ApiStatus.Internal
public interface UserDefinedDebugAdapterStore {

    /**
     * Returns the store of the given debug adapter.
     *
     * @param definition a debug adapter, user-defined or from a plugin.
     * @return the store of the debug adapter: the settings of the IDE, which store every debug adapter until a debug
     * adapter can be shared with a project.
     */
    static @NotNull UserDefinedDebugAdapterStore of(@NotNull DebugAdapterServerDefinition definition) {
        return ide();
    }

    /**
     * Returns the store of the debug adapters of the IDE, which keep their settings in the settings of the IDE.
     *
     * @return the store of the debug adapters of the IDE.
     */
    static @NotNull UserDefinedDebugAdapterStore ide() {
        return IdeDebugAdapterStore.INSTANCE;
    }

    /**
     * Returns the stored settings of the given user-defined debug adapter, which a change of their fields changes.
     *
     * @param serverId the id of the debug adapter.
     * @return the settings of the debug adapter, or null if this store has no debug adapter of that id.
     */
    @Nullable
    ItemSettings getItemSettings(@NotNull String serverId);

    /**
     * Stores the command and the transport which an installer gave the given debug adapter, and tells the listeners of
     * the settings, which nothing else tells of the change.
     *
     * @param serverId    the id of the debug adapter.
     * @param commandLine the command of the debug adapter.
     * @param transport   how LSP4IJ talks to the debug adapter with that command.
     */
    void setCommandLine(@NotNull String serverId, @Nullable String commandLine, @NotNull UserDefinedTransport transport);

    /**
     * Stores the values of the template which the given debug adapter was created from, after an update from it
     * (#2589).
     *
     * @param serverId     the id of the debug adapter.
     * @param templateBase the values of the template, and its version.
     */
    void setTemplateBase(@NotNull String serverId, @Nullable DAPTemplateBase templateBase);

    /**
     * Stores the version of its template which the user chose to ignore for the given debug adapter (#2589).
     *
     * @param serverId the id of the debug adapter.
     * @param version  the ignored version of the template, or null to ignore none.
     */
    void setIgnoredTemplateVersion(@NotNull String serverId, @Nullable String version);

    /**
     * Returns the exception breakpoint filters which this store keeps under the given id: the id of a debug adapter, or
     * the name of a run configuration without one, under which an LSP4IJ before 0.31.0 kept them (#2603).
     *
     * @param id the id under which the filters are kept.
     * @return the exception breakpoint filters, or null if this store keeps none under that id.
     */
    @Nullable
    FilterItemSettings getFilterSettings(@NotNull String id);
}
