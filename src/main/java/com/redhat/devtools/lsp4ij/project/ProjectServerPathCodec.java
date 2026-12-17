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

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Writes the paths of the project and of the user's home in a command or a path of a language server which a project
 * shares as {@code $PROJECT_DIR$} and {@code $USER_HOME$}, so that the folder is the same on every machine (#2588), as
 * the storage of the IDE writes its settings. A path is found with {@code /} or with {@code \} as separator, as a
 * command for Windows has it, and whatever its case where the file system ignores it, but not in a path which starts
 * with {@code \\?\} or {@code \\.\}. #2588 part C, portable paths, plugs in here.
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
        Map<String, String> macros = new LinkedHashMap<>();
        macros.put("$PROJECT_DIR$", projectDir);
        macros.put("$USER_HOME$", userHome);
        String collapsed = text;
        // The longer path first, as the project is often in the home
        for (var macro : macros.entrySet().stream()
                .filter(entry -> entry.getValue() != null)
                .sorted(Comparator.comparingInt(entry -> -entry.getValue().length()))
                .toList()) {
            String path = trimSeparators(macro.getValue());
            if (path.isEmpty() || path.endsWith(":")) {
                // A root, which every path would start with
                continue;
            }
            for (String form : Stream.of(path.replace('\\', '/'), path.replace('/', '\\')).distinct().toList()) {
                collapsed = replace(collapsed, form, macro.getKey());
            }
        }
        return collapsed;
    }

    private @NotNull String replace(@NotNull String text, @NotNull String path, @NotNull String macro) {
        StringBuilder replaced = new StringBuilder(text.length());
        int i = 0;
        while (i < text.length()) {
            int end = i + path.length();
            if (text.regionMatches(!caseSensitive, i, path, 0, path.length())
                    && (i == 0 || !isNameChar(text.charAt(i - 1)))
                    && (end == text.length() || isComponentEnd(text.charAt(end)))
                    && !isInDevicePath(text, i)) {
                replaced.append(macro);
                i = end;
            } else {
                replaced.append(text.charAt(i++));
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
        return c == '/' || c == '\\' || isPathDelimiter(c);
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
        while (end > 0 && (path.charAt(end - 1) == '/' || path.charAt(end - 1) == '\\')) {
            end--;
        }
        return path.substring(0, end);
    }
}
