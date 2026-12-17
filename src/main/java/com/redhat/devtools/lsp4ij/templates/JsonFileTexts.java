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
package com.redhat.devtools.lsp4ij.templates;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.util.LineSeparator;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.StringWriter;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * The texts of the JSON files of a server which a project shares (#2588), which LSP4IJ changes as little as it can: a
 * teammate's formatting, line separators and keys which this LSP4IJ doesn't know stay, so that a change of one value
 * is one line in a diff.
 */
@ApiStatus.Internal
public final class JsonFileTexts {

    // Without HTML escaping, which would write = as \u003d, and with nulls, as "url": null says there is no link
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create();

    // The white space before the first key or value of a line after the first
    private static final Pattern INDENT = Pattern.compile("\\n([ \\t]+)\\S");

    private JsonFileTexts() {
    }

    /**
     * Returns a copy of the given object with the given values: a key which the object has keeps its place, a new key
     * goes at the end, in the order of the values, and a value of null removes the key. The other keys, which LSP4IJ
     * may not know, stay as they are, in their order.
     *
     * @param existing the object of the file, or null for a new file.
     * @param values   the values by their keys, null for a key to remove.
     * @return the merged object.
     */
    public static @NotNull JsonObject merge(@Nullable JsonObject existing, @NotNull Map<String, JsonElement> values) {
        JsonObject merged = existing != null ? existing.deepCopy() : new JsonObject();
        // Gson's map replaces the value of a key which it has in place
        values.forEach((key, value) -> {
            if (value != null) {
                merged.add(key, value);
            } else {
                merged.remove(key);
            }
        });
        return merged;
    }

    /**
     * Returns the given JSON as the text of a file: pretty printed with the given indent, with {@code \n} as line
     * separator.
     *
     * @param json   the JSON.
     * @param indent the indent of one level, as that of the file, which {@link #indentOf(String)} gives.
     * @return the text.
     */
    public static @NotNull String toText(@NotNull JsonElement json, @NotNull String indent) {
        StringWriter text = new StringWriter();
        JsonWriter writer = new JsonWriter(text);
        writer.setIndent(indent);
        // Gson takes the escaping and the nulls from its own settings, and the indent from the writer
        GSON.toJson(json, writer);
        return text.toString();
    }

    /**
     * Returns the indent of one level of the given text of a JSON file: the white space before its first indented
     * line, and two spaces, as Gson indents, for a text without one or for a new file.
     *
     * @param text the text of the file, or null for a new file.
     * @return the indent.
     */
    public static @NotNull String indentOf(@Nullable String text) {
        Matcher indent = text != null ? INDENT.matcher(text) : null;
        return indent != null && indent.find() ? indent.group(1) : "  ";
    }

    /**
     * Returns the JSON of the given text, or null if it isn't JSON.
     *
     * @param text the text.
     * @return the JSON, or null.
     */
    public static @Nullable JsonElement parse(@Nullable String text) {
        if (text == null) {
            return null;
        }
        try {
            return JsonParser.parseString(text);
        } catch (JsonParseException e) {
            return null;
        }
    }

    /**
     * Returns true if both texts have the same JSON, whatever their formatting and the order of the keys of their
     * objects: a file whose values don't change keeps its text. Texts which aren't JSON are the same only as the same
     * text.
     *
     * @param text  a text, or null for no file.
     * @param other another text, or null for no file.
     * @return true if both have the same JSON.
     */
    public static boolean sameJson(@Nullable String text, @Nullable String other) {
        JsonElement json = parse(text);
        JsonElement otherJson = parse(other);
        return json != null && otherJson != null ? sameJson(json, otherJson) : Objects.equals(text, other);
    }

    /**
     * Returns true if both elements are the same JSON, whatever the order of the keys of their objects. Numbers are the
     * same only as the same text: Gson compares them as doubles, which would take a changed large number, or 1 and 1.0,
     * for the same and leave the change unwritten.
     *
     * @param json  an element.
     * @param other another element.
     * @return true if both are the same JSON.
     */
    public static boolean sameJson(@NotNull JsonElement json, @NotNull JsonElement other) {
        if (json.isJsonObject() && other.isJsonObject()) {
            var object = json.getAsJsonObject();
            var otherObject = other.getAsJsonObject();
            return object.size() == otherObject.size() && object.entrySet().stream().allMatch(entry ->
                    otherObject.has(entry.getKey()) && sameJson(entry.getValue(), otherObject.get(entry.getKey())));
        }
        if (json.isJsonArray() && other.isJsonArray()) {
            var array = json.getAsJsonArray();
            var otherArray = other.getAsJsonArray();
            return array.size() == otherArray.size() && IntStream.range(0, array.size())
                    .allMatch(i -> sameJson(array.get(i), otherArray.get(i)));
        }
        if (json.isJsonPrimitive() && other.isJsonPrimitive()
                && json.getAsJsonPrimitive().isNumber() && other.getAsJsonPrimitive().isNumber()) {
            return json.getAsString().equals(other.getAsString());
        }
        return json.equals(other);
    }

    /**
     * Returns the given text as the text of a file which has the given text now: with its line separators, and with a
     * final newline only if it has one. The text of a new file has the given line separator and a final newline.
     *
     * @param existing      the text of the file, or null for a new file.
     * @param text          the new text, with any line separators.
     * @param lineSeparator the line separator of a new file, or of a file whose text has none.
     * @return the new text in the style of the file.
     */
    public static @NotNull String withStyleOf(@Nullable String existing,
                                              @NotNull String text,
                                              @NotNull String lineSeparator) {
        LineSeparator separator = existing != null ? StringUtil.detectSeparators(existing) : null;
        boolean finalNewline = existing == null || existing.endsWith("\n") || existing.endsWith("\r");
        String styled = StringUtil.convertLineSeparators(text);
        if (styled.endsWith("\n")) {
            styled = styled.substring(0, styled.length() - 1);
        }
        if (finalNewline) {
            styled += "\n";
        }
        return StringUtil.convertLineSeparators(styled, separator != null ? separator.getSeparatorString() : lineSeparator);
    }

    /**
     * Returns true if the given text is what a missing optional file stands for: no text, or an empty object.
     *
     * @param text a text, or null.
     * @return true if the text is blank or {@code {}}.
     */
    public static boolean isEmpty(@Nullable String text) {
        if (text == null || text.isBlank()) {
            return true;
        }
        JsonElement json = parse(text);
        return json != null && json.isJsonObject() && json.getAsJsonObject().isEmpty();
    }
}
