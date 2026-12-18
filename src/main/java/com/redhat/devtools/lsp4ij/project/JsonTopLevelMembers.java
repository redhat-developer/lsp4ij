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
package com.redhat.devtools.lsp4ij.project;

import com.google.gson.JsonElement;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.redhat.devtools.lsp4ij.templates.JsonFileTexts;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Changes the string values of members of the top-level object of the text of a JSON file in place, as the id of a
 * {@code template.json} (#2588), so that the rest of the text, its comments and its formatting included, stays as it
 * is: a scan of the text, which knows its strings, their escapes, and comments of both styles, finds the members of the
 * object, but not those of the objects and arrays in it. The text is read as LSP4IJ reads it, leniently, with comments,
 * and strings in single quotes too; a text which has other lenient syntax around the members of the object, as a name
 * without quotes, isn't scanned, and its caller writes it whole.
 */
final class JsonTopLevelMembers {

    // What may be between the name of a member and its value which a new member takes, as ": "
    private static final Pattern COLON = Pattern.compile("[ \\t]*:[ \\t]*");

    private JsonTopLevelMembers() {
    }

    /**
     * Returns the given text with the given string values of members of its top-level object: the value of each member
     * of that name which the object has is replaced, unless it is that string already, and a member which it hasn't is
     * added at its start, after the opening brace, on a line of its own in the indent of the members if they are on
     * lines of their own, in the order of the given values.
     *
     * @param text   the text of the file.
     * @param values the values by the names of their members, in the order in which those which the object hasn't are
     *               added.
     * @return the text with the values, or null if it can't be scanned, as one which isn't an object.
     */
    static @Nullable String withStrings(@NotNull String text, @NotNull Map<String, String> values) {
        var scanner = new Scanner(text);
        var object = scanner.scanObject();
        if (object == null) {
            return null;
        }
        List<String> missing = values.keySet().stream()
                .filter(name -> object.members().stream().noneMatch(member -> member.name().equals(name)))
                .toList();
        // In one pass, in the order of the text: the new members go before the first member
        StringBuilder edited = new StringBuilder(text.length());
        int copied = 0;
        if (!missing.isEmpty()) {
            edited.append(text, 0, object.insertAt()).append(added(text, object, missing, values));
            copied = object.insertAt();
        }
        for (var member : object.members()) {
            String value = values.get(member.name());
            if (value != null && !value.equals(stringOf(text.substring(member.valueStart(), member.valueEnd())))) {
                edited.append(text, copied, member.valueStart()).append(quoted(value));
                copied = member.valueEnd();
            }
        }
        return edited.append(text, copied, text.length()).toString();
    }

    /**
     * Returns the text of the given members which the object hasn't, as it adds them at the place of the given object.
     */
    private static @NotNull String added(@NotNull String text,
                                         @NotNull ScannedObject object,
                                         @NotNull List<String> missing,
                                         @NotNull Map<String, String> values) {
        var first = object.members().isEmpty() ? null : object.members().get(0);
        String colon = first != null && COLON.matcher(text.substring(first.nameEnd(), first.valueStart())).matches()
                ? text.substring(first.nameEnd(), first.valueStart())
                : ": ";
        List<String> members = missing.stream()
                .map(name -> quoted(name) + colon + quoted(values.get(name)))
                .toList();
        StringBuilder added = new StringBuilder();
        String lineSeparator = object.lineSeparator();
        if (lineSeparator == null) {
            // On the line of the opening brace, before the first member
            added.append(String.join(", ", members));
            if (first != null) {
                added.append(", ");
            }
            return added.toString();
        }
        // On lines of their own, after the line of the opening brace, in the indent of the line after it
        String indent = first != null ? indentAt(text, object.insertAt()) : JsonFileTexts.indentOf(text);
        for (int i = 0; i < members.size(); i++) {
            added.append(indent).append(members.get(i));
            if (first != null || i < members.size() - 1) {
                added.append(',');
            }
            added.append(lineSeparator);
        }
        return added.toString();
    }

    private static @NotNull String indentAt(@NotNull String text, int lineStart) {
        int end = lineStart;
        while (end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) {
            end++;
        }
        return text.substring(lineStart, end);
    }

    /**
     * Returns the string of the given text of a value, as Gson reads it leniently, or null if it is no string.
     */
    private static @Nullable String stringOf(@NotNull String value) {
        try {
            JsonElement json = JsonParser.parseString(value);
            return json.isJsonPrimitive() && json.getAsJsonPrimitive().isString() ? json.getAsString() : null;
        } catch (JsonParseException e) {
            return null;
        }
    }

    private static @NotNull String quoted(@NotNull String value) {
        return new JsonPrimitive(value).toString();
    }

    /**
     * A member of the top-level object.
     *
     * @param name       the name of the member, as Gson reads it, its escapes resolved.
     * @param nameStart  the offset of the opening quote of its name.
     * @param nameEnd    the offset after the closing quote of its name.
     * @param valueStart the offset of its value.
     * @param valueEnd   the offset after its value.
     */
    private record Member(@NotNull String name, int nameStart, int nameEnd, int valueStart, int valueEnd) {
    }

    /**
     * The top-level object of a text.
     *
     * @param members       its members, in the order of the text.
     * @param insertAt      where a new member goes: at the start of the line after the opening brace, if the members
     *                      are on lines of their own, and else before the first member, or before the closing brace.
     * @param lineSeparator the line separator after the opening brace, which a new member is followed by, or null if
     *                      the first member is on the line of the opening brace.
     */
    private record ScannedObject(@NotNull List<Member> members, int insertAt, @Nullable String lineSeparator) {
    }

    /**
     * Scans a text, from its start.
     */
    private static final class Scanner {

        private final @NotNull String text;
        private int position;

        Scanner(@NotNull String text) {
            this.text = text;
        }

        /**
         * Returns the top-level object of the text, or null if the text is no object which this scanner knows, or has
         * more than white space after it.
         */
        @Nullable ScannedObject scanObject() {
            if (!skipBlanks() || !at('{')) {
                return null;
            }
            int open = position++;
            List<Member> members = new ArrayList<>();
            while (true) {
                if (!skipBlanks() || position >= text.length()) {
                    return null;
                }
                if (at('}')) {
                    break;
                }
                var member = scanMember();
                if (member == null) {
                    return null;
                }
                members.add(member);
                if (!skipBlanks()) {
                    return null;
                }
                if (at(',')) {
                    position++;
                } else if (!at('}')) {
                    return null;
                }
            }
            int close = position++;
            if (!skipBlanks() || position < text.length()) {
                return null;
            }
            int firstMember = members.isEmpty() ? close : members.get(0).nameStart();
            return placeOfANewMember(open, firstMember, members);
        }

        private @Nullable Member scanMember() {
            if (!at('"') && !at('\'')) {
                // A name without quotes, which the scan doesn't read
                return null;
            }
            int nameStart = position;
            if (!skipString()) {
                return null;
            }
            int nameEnd = position;
            String name = stringOf(text.substring(nameStart, nameEnd));
            if (name == null || !skipBlanks() || !at(':')) {
                return null;
            }
            position++;
            if (!skipBlanks()) {
                return null;
            }
            int valueStart = position;
            if (!skipValue()) {
                return null;
            }
            return new Member(name, nameStart, nameEnd, valueStart, position);
        }

        /**
         * Returns where a new member goes in the object which opens at the given offset, whose first member, or
         * closing brace if it has none, is at the given one: after the first line separator between them which no
         * comment has, if any.
         */
        private @NotNull ScannedObject placeOfANewMember(int open, int firstMember, @NotNull List<Member> members) {
            position = open + 1;
            while (position < firstMember) {
                char c = text.charAt(position);
                if (c == '\n' || c == '\r') {
                    String lineSeparator = c == '\r' && position + 1 < text.length() && text.charAt(position + 1) == '\n'
                            ? "\r\n"
                            : String.valueOf(c);
                    return new ScannedObject(List.copyOf(members), position + lineSeparator.length(), lineSeparator);
                }
                if (startsLineComment()) {
                    // To the line separator which ends it, which a new member goes after
                    while (position < firstMember && text.charAt(position) != '\n' && text.charAt(position) != '\r') {
                        position++;
                    }
                } else if (text.startsWith("/*", position)) {
                    int end = text.indexOf("*/", position + 2);
                    position = end < 0 ? firstMember : end + 2;
                } else {
                    position++;
                }
            }
            return new ScannedObject(List.copyOf(members), firstMember, null);
        }

        /**
         * Skips white space and comments: {@code //} and {@code #} to the end of their line, {@code /*} to its end.
         *
         * @return false if a comment isn't closed.
         */
        private boolean skipBlanks() {
            while (position < text.length()) {
                char c = text.charAt(position);
                if (c == ' ' || c == '\t' || c == '\n' || c == '\r') {
                    position++;
                } else if (startsLineComment()) {
                    while (position < text.length() && text.charAt(position) != '\n' && text.charAt(position) != '\r') {
                        position++;
                    }
                } else if (text.startsWith("/*", position)) {
                    int end = text.indexOf("*/", position + 2);
                    if (end < 0) {
                        return false;
                    }
                    position = end + 2;
                } else {
                    return true;
                }
            }
            return true;
        }

        private boolean startsLineComment() {
            return text.startsWith("//", position) || text.charAt(position) == '#';
        }

        /**
         * Skips the string at the position, in double or single quotes, with its escapes.
         *
         * @return false if it isn't closed.
         */
        private boolean skipString() {
            char quote = text.charAt(position++);
            while (position < text.length()) {
                char c = text.charAt(position++);
                if (c == '\\') {
                    position++;
                } else if (c == quote) {
                    return true;
                }
            }
            return false;
        }

        /**
         * Skips the value at the position: an object or an array with what it has, a string, or a literal, as a
         * number.
         *
         * @return false if it isn't closed, or there is no value.
         */
        private boolean skipValue() {
            if (position >= text.length()) {
                return false;
            }
            char c = text.charAt(position);
            if (c == '"' || c == '\'') {
                return skipString();
            }
            if (c == '{' || c == '[') {
                int depth = 0;
                while (position < text.length()) {
                    if (!skipBlanks() || position >= text.length()) {
                        return false;
                    }
                    char next = text.charAt(position);
                    if (next == '"' || next == '\'') {
                        if (!skipString()) {
                            return false;
                        }
                        continue;
                    }
                    if (isLiteral(next)) {
                        // A name or a value without quotes, whose quotes open no string
                        skipLiteral();
                        continue;
                    }
                    position++;
                    if (next == '{' || next == '[') {
                        depth++;
                    } else if (next == '}' || next == ']') {
                        depth--;
                        if (depth == 0) {
                            return true;
                        }
                    }
                }
                return false;
            }
            int start = position;
            skipLiteral();
            return position > start;
        }

        /**
         * Skips the literal at the position, to the first character which is no part of it: a quote in it, as in
         * {@code a'b}, which Gson reads as one string, opens no string.
         */
        private void skipLiteral() {
            while (position < text.length() && isLiteral(text.charAt(position))) {
                position++;
            }
        }

        /**
         * Returns true if the given character is part of a literal, as {@code true}, a number or a string without quotes,
         * as Gson reads one. A quote is part of it, but at its start, where it opens a string.
         */
        private static boolean isLiteral(char c) {
            return switch (c) {
                case '/', '\\', ';', '#', '=', '{', '}', '[', ']', ':', ',', ' ', '\t', '\f', '\r', '\n' -> false;
                default -> true;
            };
        }

        private boolean at(char c) {
            return position < text.length() && text.charAt(position) == c;
        }
    }
}
