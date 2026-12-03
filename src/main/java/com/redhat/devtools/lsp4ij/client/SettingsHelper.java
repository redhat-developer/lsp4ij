/*******************************************************************************
 * Copyright (c) 2023 Red Hat Inc. and others.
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
package com.redhat.devtools.lsp4ij.client;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Helpers for extracting nested settings from json.
 */
public class SettingsHelper {

    private SettingsHelper() {
    }

    /**
     * Extract nested settings from JSON.
     *
     * @param section path to the JSON element to retrieve (e.g., "a.b.c")
     * @param parent  JSON object to search
     * @return the JSON element found at the specified path, or null if not found
     */
    public static @Nullable JsonElement findSettings(@Nullable String section,
                                                     @Nullable JsonObject parent) {
        if (section == null || parent == null) {
            return null;
        }

        if (parent.has(section)) {
            return parent.get(section);
        }

        // Traverse nested structure using dot-separated keys
        final var sections = section.split("[.]");
        boolean found = false;
        JsonElement current = parent;
        for (var split : sections) {
            if (current instanceof JsonObject currentObject) {
                if (currentObject.has(split)) {
                    current = currentObject.get(split);
                    found = true;
                } else {
                    found = false;
                    break;
                }
            } else {
                found = false;
                break;
            }
        }

        if (found) {
            return current;
        }

        // Attempt fallback matching by removing keys that don't match the path
        JsonObject clonedParent = parent.deepCopy();
        for (var key : Set.copyOf(clonedParent.keySet())) {
            var keySplit = key.split("[.]");
            if (sections.length > keySplit.length) {
                clonedParent.remove(key);
                continue;
            }
            for (int i = 0; i < sections.length; i++) {
                if (!sections[i].equals(keySplit[i])) {
                    clonedParent.remove(key);
                    break;
                }
            }
        }
        return clonedParent.isEmpty() ? null : clonedParent;
    }

    /**
     * Parses the given JSON content and optionally expands keys with dot notation
     * into nested objects (e.g., {"a.b": 1} => {"a": {"b": 1}}).
     *
     * @param content JSON string
     * @param expand  true to expand dotted keys into nested objects
     * @return parsed JSON element
     */
    public static JsonElement parseJson(@NotNull String content, boolean expand) {
        JsonElement parsed = JsonParser.parseString(content);
        if (!expand || !parsed.isJsonObject() || !containsDottedKey(parsed.getAsJsonObject())) {
            return parsed;
        }
        Map<String, JsonElement> flat = flatten(parsed);
        return expand(flat);
    }

    /**
     * Returns the given override settings deep-merged over the given base settings, as the configuration of a project
     * is merged over the configuration of all projects: two JSON objects are merged key by key, recursively, and any
     * other value of the override, an array or a JSON {@code null} included, replaces the base value. When only one of
     * them is given, the result is a copy of it. Neither is modified, and the result is always a new element, which
     * shares no JSON object or array with them: the caller may change it.
     *
     * @param base     the settings to merge over, or null if there are none.
     * @param override the settings which win, or null if there are none.
     * @return a new element: the override merged over the base, a copy of the one which is given if the other is null,
     * or null if neither is.
     */
    public static @Nullable JsonElement mergeSettings(@Nullable JsonElement base,
                                                      @Nullable JsonElement override) {
        if (base == null || override == null) {
            JsonElement given = base != null ? base : override;
            return given != null ? given.deepCopy() : null;
        }
        return merge(base, override);
    }

    private static @NotNull JsonElement merge(@NotNull JsonElement base,
                                              @NotNull JsonElement override) {
        if (!(base instanceof JsonObject baseObject && override instanceof JsonObject overrideObject)) {
            // Copied, so that a change of the result doesn't reach the settings it comes from
            return override.deepCopy();
        }
        JsonObject merged = baseObject.deepCopy();
        for (Map.Entry<String, JsonElement> entry : overrideObject.entrySet()) {
            // A member set to null is a JsonNull, never a Java null: only a missing member is null here
            JsonElement baseValue = baseObject.get(entry.getKey());
            merged.add(entry.getKey(), baseValue != null
                    ? merge(baseValue, entry.getValue())
                    : entry.getValue().deepCopy());
        }
        return merged;
    }

    private static boolean containsDottedKey(@NotNull JsonObject obj) {
        for (String key : obj.keySet()) {
            if (key.contains(".")) return true;
        }
        return false;
    }

    private static Map<String, JsonElement> flatten(@NotNull JsonElement element) {
        Map<String, JsonElement> map = new LinkedHashMap<>();
        flattenRecursive("", element, map);
        return map;
    }

    private static void flattenRecursive(@NotNull String prefix,
                                         @NotNull JsonElement element,
                                         @NotNull Map<String, JsonElement> map) {
        if (element instanceof JsonObject object && (!object.isEmpty() || prefix.isEmpty())) {
            for (Map.Entry<String, JsonElement> entry : object.entrySet()) {
                String newKey = prefix.isEmpty() ? entry.getKey() : prefix + "." + entry.getKey();
                flattenRecursive(newKey, entry.getValue(), map);
            }
        } else {
            // A value, as an empty object is too: it has no key of its own to carry it into the expanded JSON
            map.put(prefix, element);
        }
    }

    /**
     * Expands a map of dot-notated keys into a nested JSON structure.
     *
     * @param flatMap flat map of key => value, where keys may use dot notation
     * @return nested JsonObject
     */
    private static JsonObject expand(@NotNull Map<String, JsonElement> flatMap) {
        JsonObject root = new JsonObject();
        for (Map.Entry<String, JsonElement> entry : flatMap.entrySet()) {
            insert(root, entry.getKey(), entry.getValue());
        }
        return root;
    }

    private static void insert(@NotNull JsonObject root,
                               @NotNull String dottedKey,
                               @Nullable JsonElement value) {
        JsonObject current = root;
        int start = 0;
        int end;
        while ((end = dottedKey.indexOf('.', start)) != -1) {
            String part = dottedKey.substring(start, end);
            JsonElement next = current.get(part);
            if (!(next instanceof JsonObject)) {
                JsonObject newObj = new JsonObject();
                current.add(part, newObj);
                next = newObj;
            }
            current = next.getAsJsonObject();
            start = end + 1;
        }
        String finalKey = dottedKey.substring(start);
        if (value instanceof JsonObject object && object.isEmpty() && current.get(finalKey) instanceof JsonObject) {
            // An empty object adds no key to the object which other dotted keys have already filled, as in
            // {"server.mode": "release", "server": {}}
            return;
        }
        current.add(finalKey, value);
    }
}
