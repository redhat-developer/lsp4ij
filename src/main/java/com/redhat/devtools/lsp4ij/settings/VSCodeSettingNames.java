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
package com.redhat.devtools.lsp4ij.settings;

import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The settings of {@code .vscode/settings.json} which the client configuration of a language server declares as its own
 * (#2920): the name of each, or of a section, in the file, with its name in the configuration of the language server.
 * They are the same, except for a language server whose extension of VS Code sends it a setting with another name, as
 * {@code run} for {@code eslint.run}.
 *
 * @param names the names in the configuration of the language server, by the names in the file. If the file has the
 *              same setting with several names, the last one wins.
 */
@ApiStatus.Internal
public record VSCodeSettingNames(@NotNull Map<String, String> names) {

    /**
     * Returns the settings which the given client configuration declares, or null if it declares none: the sections of
     * the language server are those of its JSON Schema and of its configurations then.
     */
    public static @Nullable VSCodeSettingNames of(@Nullable ClientConfigurationSettings clientConfiguration) {
        var declared = clientConfiguration != null ? clientConfiguration.vsCodeSettings : null;
        if (declared == null) {
            return null;
        }
        Map<String, String> names = new LinkedHashMap<>();
        if (declared.names != null) {
            declared.names.forEach((name, serverName) -> add(names, name, serverName));
        }
        // After the others, as a later one wins: a setting which the file has with the name of the language server too
        if (declared.sections != null) {
            declared.sections.forEach(section -> add(names, section, section));
        }
        return names.isEmpty() ? null : new VSCodeSettingNames(names);
    }

    private static void add(@NotNull Map<String, String> names, @Nullable String name, @Nullable String serverName) {
        // The JSON of the user can have a null, or a name which isn't written yet
        if (name != null && !name.isBlank() && serverName != null && !serverName.isBlank()) {
            names.putIfAbsent(name, serverName);
        }
    }
}
