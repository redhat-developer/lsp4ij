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

import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerSettings.UserDefinedLanguageServerItemSettings;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateBase;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedTransport;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;

/**
 * The store of the language servers of the IDE: {@link UserDefinedLanguageServerSettings} keeps their settings and the
 * values which belong to this machine, and {@link GlobalLanguageServerSettings} their configurations, and those of the
 * language servers of plugins. Both are settings of the application, which save a field changed in place at their next
 * save, so that a setter which changes only a field needs no more.
 */
final class IdeLanguageServerStore implements UserDefinedLanguageServerStore {

    static final IdeLanguageServerStore INSTANCE = new IdeLanguageServerStore();

    private final ServerLocalValues localValues = new LocalValues();

    private IdeLanguageServerStore() {
    }

    @Override
    public @Nullable UserDefinedLanguageServerItemSettings getItemSettings(@NotNull String serverId) {
        return UserDefinedLanguageServerSettings.getInstance().getUserDefinedLanguageServerSettings(serverId);
    }

    @Override
    public @NotNull LanguageServerSettings getConfigurations() {
        return GlobalLanguageServerSettings.getInstance();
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
            UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(serverId, settings);
        }
    }

    @Override
    public void setTemplateBase(@NotNull String serverId, @Nullable LanguageServerTemplateBase templateBase) {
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
    public @NotNull ServerLocalValues localValues() {
        return localValues;
    }

    /**
     * The values of the language servers of the IDE which belong to this machine, which their settings keep, as the
     * whole of the settings of the IDE belong to this machine.
     */
    private final class LocalValues implements ServerLocalValues {

        @Override
        public @NotNull Map<String, String> getInputValues(@NotNull String serverId) {
            var settings = getItemSettings(serverId);
            return settings != null ? settings.getInputValues() : Map.of();
        }

        @Override
        public void setInputValues(@NotNull String serverId, @NotNull Map<String, String> inputValues) {
            var settings = getItemSettings(serverId);
            if (settings != null) {
                settings.setInputValues(inputValues);
                // Set again, so that the change handlers of the settings are told
                UserDefinedLanguageServerSettings.getInstance().setUserDefinedLanguageServerSettings(serverId, settings);
            }
        }

        @Override
        public boolean isInstallAlreadyDone(@NotNull String serverId) {
            var settings = getItemSettings(serverId);
            return settings != null && settings.isInstallAlreadyDone();
        }

        @Override
        public void setInstallAlreadyDone(@NotNull String serverId, boolean installAlreadyDone) {
            var settings = getItemSettings(serverId);
            if (settings != null) {
                settings.setInstallAlreadyDone(installAlreadyDone);
            }
        }
    }
}
