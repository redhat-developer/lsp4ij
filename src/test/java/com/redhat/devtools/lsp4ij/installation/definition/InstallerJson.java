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

import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;

/**
 * Changes the JSON of a bundled installer in its tests.
 */
public final class InstallerJson {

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
}
