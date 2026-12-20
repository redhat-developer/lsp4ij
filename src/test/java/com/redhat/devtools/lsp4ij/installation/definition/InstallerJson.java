/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.installation.definition;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;

import java.util.Set;

/**
 * Changes the JSON of a bundled installer in its tests.
 */
public final class InstallerJson {

    // The keys of a value by OS of an installer, as "file": {"windows": ..., "default": ...}
    private static final Set<String> OS_KEYS = Set.of("windows", "mac", "unix", "default");

    private InstallerJson() {
    }

    /**
     * Declares the given property in the {@code properties} of the given installer, which it adds when the installer
     * has none, as a {@code serverDist} in a temp folder of a test, which replaces the default folder of the server of a
     * bundled installer (#2699).
     *
     * @param installer the JSON of the installer.
     * @param name      the name of the property.
     * @param value     the value of the property.
     */
    public static void declareProperty(@NotNull JsonObject installer, @NotNull String name, @NotNull String value) {
        var properties = installer.getAsJsonObject("properties");
        if (properties == null) {
            properties = new JsonObject();
            installer.add("properties", properties);
        }
        properties.addProperty(name, value);
    }

    /**
     * Returns the given installer as LSP4IJ reads it on the given OS, whatever the OS which runs the test, so that a
     * test on macOS runs the tasks of an installer for Windows: each value by OS, as
     * {@code "file": {"windows": ..., "default": ...}}, is replaced with its value for that OS, or else with its
     * {@code default}, and is left out when it has neither, as the task then has none. A value by CPU of the OS stays,
     * which LSP4IJ takes for the CPU of the test.
     *
     * @param installer the JSON of the installer, which stays as it is.
     * @param os        the key of the OS in an installer: {@code windows}, {@code mac} or {@code unix}.
     * @return the JSON of the installer on that OS.
     */
    public static @NotNull JsonObject forOs(@NotNull JsonObject installer, @NotNull String os) {
        JsonObject forOs = new JsonObject();
        installer.entrySet().forEach(entry -> {
            JsonElement value = entry.getValue();
            if (isByOs(value)) {
                JsonObject byOs = value.getAsJsonObject();
                JsonElement ofOs = byOs.has(os) ? byOs.get(os) : byOs.get("default");
                if (ofOs != null) {
                    forOs.add(entry.getKey(), ofOs.deepCopy());
                }
            } else if (value.isJsonObject()) {
                forOs.add(entry.getKey(), forOs(value.getAsJsonObject(), os));
            } else {
                forOs.add(entry.getKey(), value.deepCopy());
            }
        });
        return forOs;
    }

    private static boolean isByOs(@NotNull JsonElement value) {
        return value.isJsonObject() && !value.getAsJsonObject().isEmpty()
                && OS_KEYS.containsAll(value.getAsJsonObject().keySet());
    }
}
