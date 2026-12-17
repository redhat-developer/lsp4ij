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

import com.redhat.devtools.lsp4ij.dap.descriptors.templates.DAPTemplateBase;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.FilterItemSettings;
import com.redhat.devtools.lsp4ij.dap.settings.UserDefinedDebugAdapterServerSettings.ItemSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The store of the debug adapters of the IDE: {@link UserDefinedDebugAdapterServerSettings}, settings of the
 * application, which save a field changed in place at their next save, so that a setter which changes only a field
 * needs no more.
 */
final class IdeDebugAdapterStore implements UserDefinedDebugAdapterStore {

    static final IdeDebugAdapterStore INSTANCE = new IdeDebugAdapterStore();

    private IdeDebugAdapterStore() {
    }

    @Override
    public @Nullable ItemSettings getItemSettings(@NotNull String serverId) {
        return UserDefinedDebugAdapterServerSettings.getInstance().getSettings(serverId);
    }

    @Override
    public void setCommandLine(@NotNull String serverId,
                               @Nullable String commandLine,
                               @NotNull UserDefinedTransport transport) {
        var settings = getItemSettings(serverId);
        if (settings != null) {
            settings.setCommandLine(commandLine);
            settings.setTransport(transport);
            // Set again, so that the change handlers of the settings are told
            UserDefinedDebugAdapterServerSettings.getInstance().setSettings(serverId, settings);
        }
    }

    @Override
    public void setTemplateBase(@NotNull String serverId, @Nullable DAPTemplateBase templateBase) {
        var settings = getItemSettings(serverId);
        if (settings != null) {
            settings.setTemplateBase(templateBase);
        }
    }

    @Override
    public void setIgnoredTemplateVersion(@NotNull String serverId, @Nullable String version) {
        var settings = getItemSettings(serverId);
        if (settings != null) {
            settings.setIgnoredTemplateVersion(version);
        }
    }

    @Override
    public @Nullable FilterItemSettings getFilterSettings(@NotNull String id) {
        return UserDefinedDebugAdapterServerSettings.getInstance().getFilterSettings(id);
    }
}
