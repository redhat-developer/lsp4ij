/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.launching.templates;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Each bundled template says what the Choose template popup shows of it (#2762): its languages, a description, and
 * the name of its server only where its id doesn't already name it.
 */
public class BundledTemplateLanguagesTest {

    @Test
    void everyBundledTemplateHasLanguagesADescriptionAndANameOfItsServerOtherThanItsId()
            throws IOException, URISyntaxException {
        var templates = new TreeMap<String, JsonObject>();
        BundledTemplateCommandsTest.bundledFiles().forEach((file, json) -> {
            if (file.endsWith("/template.json")) {
                templates.put(file, json);
            }
        });
        assertTrue(templates.size() > 50, "the bundled templates: " + templates.keySet());
        List<String> problems = new ArrayList<>();
        templates.forEach((file, template) -> {
            if (text(template, "language") == null) {
                problems.add(file + ": no language");
            }
            if (text(template, "description") == null) {
                problems.add(file + ": no description");
            }
            if (template.has("type")) {
                String type = text(template, "type");
                if (type == null || type.equals(text(template, "id"))) {
                    problems.add(file + ": a type which is empty or its id, " + template.get("type"));
                }
            }
        });
        assertEquals(List.of(), problems);
    }

    private static @Nullable String text(@NotNull JsonObject json, @NotNull String key) {
        JsonElement value = json.get(key);
        return value != null && value.isJsonPrimitive() && !value.getAsString().isBlank() ? value.getAsString() : null;
    }
}
