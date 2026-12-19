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

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.util.SystemProperties;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Writes the paths of the project and of the user's home in a command or a path of a language server which a project
 * shares as {@code $PROJECT_DIR$} and {@code $USER_HOME$}, so that the folder is the same on every machine (#2588), as
 * the storage of the IDE writes its settings, and in the strings of its JSON values. A path is found with {@code /} or
 * with {@code \} as separator, as a command for Windows has it, and whatever its case where the file system ignores
 * it, but not in a path which starts with {@code \\?\} or {@code \\.\}. #2588 part C, portable paths, plugs in
 * here.
 *
 * @param projectDir    the directory of the project, or null for none.
 * @param userHome      the user's home directory, or null for none.
 * @param caseSensitive whether the file system tells names which differ only in their case apart.
 */
@ApiStatus.Internal
public record ProjectServerPathCodec(@Nullable String projectDir, @Nullable String userHome, boolean caseSensitive) {

    /**
     * Returns the codec of the given project, on the file system of this machine.
     *
     * @param project the project.
     * @return the codec.
     */
    public static @NotNull ProjectServerPathCodec of(@NotNull Project project) {
        return new ProjectServerPathCodec(project.getBasePath(), SystemProperties.getUserHome(),
                SystemInfo.isFileSystemCaseSensitive);
    }

    /**
     * Returns the given text with the paths of the project and of the user's home, and those of their files, written
     * as their macros. Only whole components are: a path which only starts with one of them, as {@code /home/me2} or
     * {@code /home/me+old} for {@code /home/me}, stays.
     *
     * @param text a command line or a path.
     * @return the text with the macros.
     */
    public @NotNull String collapse(@NotNull String text) {
        String collapsed = text;
        for (var replacement : replacements()) {
            collapsed = replace(Text.of(collapsed), replacement, false);
        }
        return collapsed;
    }

    /**
     * Returns the given JSON with the paths of the project and of the user's home, and those of their files, written as
     * their macros in its strings, the names of its members included, as for JSON whose macros LSP4IJ expands in the
     * whole text, as the configuration of a language server. A path is found as the text of the string has it, as
     * {@code C:\\Users\\me} for {@code C:\Users\me}, and its other characters, their escapes, the comments and the
     * layout of the JSON stay as they are. Only whole components are: a path is one where its string starts, or after
     * a character which can't continue a name, as the {@code =} of {@code --log=/home/me/logs}, and it ends with a
     * separator or with its string, so that {@code /home/me old/cache}, {@code /home/me-old} and
     * {@code /home/me+old} stay for {@code /home/me}, as their names can have spaces, quotes and {@code =}.
     *
     * @param json the text of JSON, or of JSON with comments.
     * @return the JSON with the macros.
     */
    public @NotNull String collapseJson(@NotNull String json) {
        return collapseJson(json, true);
    }

    /**
     * Returns the given JSON with the paths of the project and of the user's home written as their macros in its string
     * values, as {@link #collapseJson(String)} does, but not in the names of its members, as for JSON whose macros
     * LSP4IJ expands in its values only, as an installer or a debug configuration, whose names, as those of the source
     * map of CodeLLDB, stay as they are.
     *
     * @param json the text of JSON, or of JSON with comments.
     * @return the JSON with the macros in its values.
     */
    public @NotNull String collapseJsonValues(@NotNull String json) {
        return collapseJson(json, false);
    }

    private @NotNull String collapseJson(@NotNull String json, boolean names) {
        var replacements = replacements();
        if (replacements.isEmpty()) {
            return json;
        }
        StringBuilder collapsed = new StringBuilder(json.length());
        int i = 0;
        while (i < json.length()) {
            char c = json.charAt(i);
            int end = c == '"' ? endOfString(json, i) : c == '/' ? endOfComment(json, i) : i + 1;
            if (end < 0) {
                // A string or a comment which doesn't end, as in JSON which isn't valid, stays as it is
                collapsed.append(json, i, json.length());
                break;
            }
            if (c == '"' && (names || !isName(json, end))) {
                collapsed.append('"').append(collapseString(json.substring(i + 1, end - 1), replacements)).append('"');
            } else {
                collapsed.append(json, i, end);
            }
            i = end;
        }
        return collapsed.toString();
    }

    /**
     * Returns the given text of a JSON string, without its quotes, with the macros, or as it is if it has an escape
     * which JSON doesn't have.
     */
    private @NotNull String collapseString(@NotNull String string, @NotNull List<Replacement> replacements) {
        String collapsed = string;
        for (var replacement : replacements) {
            var text = Text.ofJsonString(collapsed);
            if (text == null) {
                return string;
            }
            collapsed = replace(text, replacement, true);
        }
        return collapsed;
    }

    /**
     * Returns the paths of the macros which this codec knows, each with {@code /} and with {@code \} as separator, the
     * longer path first, as the project is often in the home, without a root, which every path would start with.
     */
    private @NotNull List<Replacement> replacements() {
        Map<String, String> macros = new LinkedHashMap<>();
        macros.put("$PROJECT_DIR$", projectDir);
        macros.put("$USER_HOME$", userHome);
        return macros.entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .sorted(Comparator.comparingInt(entry -> -entry.getValue().length()))
                .flatMap(entry -> {
                    String path = trimSeparators(entry.getValue());
                    return path.isEmpty() || path.endsWith(":")
                            ? Stream.empty()
                            : Stream.of(path.replace('\\', '/'), path.replace('/', '\\')).distinct()
                            .map(form -> new Replacement(form, entry.getKey()));
                })
                .toList();
    }

    /**
     * Returns the given text with the path of the given replacement written as its macro where it is a whole path.
     *
     * @param text        the text, as a command line, or the characters of a JSON string, which are matched once
     *                    their escapes are read.
     * @param replacement the path and its macro.
     * @param json        whether the text is a JSON string, whose path ends only with a separator or with the string,
     *                    rather than with a delimiter of a command line too.
     */
    private @NotNull String replace(@NotNull Text text, @NotNull Replacement replacement, boolean json) {
        String value = text.value();
        String path = replacement.path();
        StringBuilder replaced = new StringBuilder(text.raw().length());
        int i = 0;
        while (i < value.length()) {
            int end = i + path.length();
            if (value.regionMatches(!caseSensitive, i, path, 0, path.length())
                    && (i == 0 || !isNameChar(value.charAt(i - 1)))
                    && (end == value.length() || (json ? isSeparator(value.charAt(end)) : isComponentEnd(value.charAt(end))))
                    && !isInDevicePath(value, i)) {
                replaced.append(replacement.macro());
                i = end;
            } else {
                replaced.append(text.raw(), text.start(i), text.start(i + 1));
                i++;
            }
        }
        return replaced.toString();
    }

    /**
     * Returns true if the given position of the text is in a path of Windows which starts with {@code \\?\} or
     * {@code \\.\}: such a path needs {@code \} as separator, which a macro may not give back when it is expanded.
     */
    private static boolean isInDevicePath(@NotNull String text, int position) {
        int start = position;
        while (start > 0 && !isPathDelimiter(text.charAt(start - 1))) {
            start--;
        }
        String path = text.substring(start, position);
        return path.startsWith("\\\\?\\") || path.startsWith("\\\\.\\");
    }

    /**
     * Returns true if the given character ends the path before it in a command line, as a space, a quote or the
     * {@code =} of an option.
     */
    private static boolean isPathDelimiter(char c) {
        return Character.isWhitespace(c) || c == '"' || c == '\'' || c == '=';
    }

    /**
     * Returns true if the given character, after a path, ends its last component: a separator, or the end of the path
     * in a command line. Any other character continues the name, as {@code +} in {@code /work/app+tools}.
     */
    private static boolean isComponentEnd(char c) {
        return isSeparator(c) || isPathDelimiter(c);
    }

    private static boolean isSeparator(char c) {
        return c == '/' || c == '\\';
    }

    /**
     * Returns true if the given character may continue the name of a file or directory, so that a path which it follows
     * is another path.
     */
    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.' || c == '~';
    }

    private static @NotNull String trimSeparators(@NotNull String path) {
        int end = path.length();
        while (end > 0 && isSeparator(path.charAt(end - 1))) {
            end--;
        }
        return path.substring(0, end);
    }

    /**
     * Returns the position after the quote which ends the JSON string whose quote is at the given position, or -1 if
     * the string doesn't end.
     */
    private static int endOfString(@NotNull String json, int quote) {
        int i = quote + 1;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (c == '"') {
                return i + 1;
            }
            i += c == '\\' ? 2 : 1;
        }
        return -1;
    }

    /**
     * Returns the position after the comment which starts at the given {@code /} of JSON, as JSON with comments has
     * them, the position after the {@code /} if no comment starts there, or -1 if a block comment doesn't end.
     */
    private static int endOfComment(@NotNull String json, int slash) {
        if (json.startsWith("//", slash)) {
            int end = slash + 2;
            while (end < json.length() && json.charAt(end) != '\n' && json.charAt(end) != '\r') {
                end++;
            }
            return end;
        }
        if (json.startsWith("/*", slash)) {
            int end = json.indexOf("*/", slash + 2);
            return end < 0 ? -1 : end + 2;
        }
        return slash + 1;
    }

    /**
     * Returns true if the JSON string which ends before the given position is the name of a member, which a colon
     * follows, after whitespace and the comments of JSON with comments.
     */
    private static boolean isName(@NotNull String json, int end) {
        int i = end;
        while (i < json.length()) {
            char c = json.charAt(i);
            if (Character.isWhitespace(c)) {
                i++;
            } else if (c == '/' && (json.startsWith("//", i) || json.startsWith("/*", i))) {
                i = endOfComment(json, i);
                if (i < 0) {
                    return false;
                }
            } else {
                return c == ':';
            }
        }
        return false;
    }

    /**
     * A path and the macro which it is written as.
     */
    private record Replacement(@NotNull String path, @NotNull String macro) {
    }

    /**
     * The characters of a text which a path is matched in, and the text which has them: the same text for a command
     * line, and the text of a JSON string, with its escapes, for a JSON string.
     *
     * @param value   the characters, once escapes are read.
     * @param raw     the text which has them.
     * @param offsets the position in the text of each character, and the length of the text after them, or null if
     *                each character is the one at its position.
     */
    private record Text(@NotNull String value, @NotNull String raw, int @Nullable [] offsets) {

        /**
         * Returns the characters of the given text, as a command line has them.
         */
        static @NotNull Text of(@NotNull String text) {
            return new Text(text, text, null);
        }

        /**
         * Returns the characters of the given text of a JSON string, without its quotes, or null if it has an escape
         * which JSON doesn't have.
         */
        static @Nullable Text ofJsonString(@NotNull String raw) {
            StringBuilder value = new StringBuilder(raw.length());
            int[] offsets = new int[raw.length() + 1];
            int i = 0;
            while (i < raw.length()) {
                offsets[value.length()] = i;
                char c = raw.charAt(i);
                if (c != '\\') {
                    value.append(c);
                    i++;
                    continue;
                }
                char escaped = i + 1 < raw.length() ? raw.charAt(i + 1) : 0;
                if (escaped == 'u') {
                    if (i + 6 > raw.length() || !raw.substring(i + 2, i + 6).chars().allMatch(HexFormat::isHexDigit)) {
                        return null;
                    }
                    value.append((char) HexFormat.fromHexDigits(raw, i + 2, i + 6));
                    i += 6;
                    continue;
                }
                int index = "\"\\/bfnrt".indexOf(escaped);
                if (index < 0) {
                    return null;
                }
                value.append("\"\\/\b\f\n\r\t".charAt(index));
                i += 2;
            }
            offsets[value.length()] = raw.length();
            return new Text(value.toString(), raw, Arrays.copyOf(offsets, value.length() + 1));
        }

        /**
         * Returns the position in the text of the character at the given index, or the length of the text for the
         * length of the characters.
         */
        int start(int index) {
            return offsets != null ? offsets[index] : index;
        }
    }
}
