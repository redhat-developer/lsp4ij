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

import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.Set;

import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.CLIENT_SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.EXPERIMENTAL_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INITIALIZATION_OPTIONS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.INSTALLER_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.SETTINGS_SCHEMA_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.TEMPLATE_FILE_NAME;
import static com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate.WORKSPACE_FOLDER_SETTINGS_FILE_NAME;

/**
 * The names of the folders of servers, made from their names: the folders of a zip export, and of the servers which a
 * project stores in {@code .lsp4ij/} (#2588). A name is valid on Windows, macOS and Linux, and unique among the given
 * ones, also where the file system ignores the case.
 */
@ApiStatus.Internal
public final class ServerFolderNames {

    private static final int MAX_ZIP_ENTRY_BYTES = 65535;
    private static final int MAX_FOLDER_COMPONENT_BYTES = 200;
    private static final int MAX_CHILD_FILENAME_BYTES = Math.max(
            Math.max(
                    Math.max(utf8ByteLength(TEMPLATE_FILE_NAME), utf8ByteLength(INITIALIZATION_OPTIONS_FILE_NAME)),
                    Math.max(utf8ByteLength(EXPERIMENTAL_FILE_NAME), utf8ByteLength(SETTINGS_FILE_NAME))),
            Math.max(
                    Math.max(utf8ByteLength(SETTINGS_SCHEMA_FILE_NAME), utf8ByteLength(CLIENT_SETTINGS_FILE_NAME)),
                    Math.max(utf8ByteLength(INSTALLER_FILE_NAME), utf8ByteLength(WORKSPACE_FOLDER_SETTINGS_FILE_NAME))));
    static final int MAX_FOLDER_NAME_BYTES = Math.min(
            MAX_FOLDER_COMPONENT_BYTES,
            MAX_ZIP_ENTRY_BYTES - 1 - MAX_CHILD_FILENAME_BYTES);

    private static final Set<String> WINDOWS_RESERVED_DEVICE_NAMES = Set.of(
            "CON", "PRN", "AUX", "NUL",
            "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
            "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9"
    );

    private ServerFolderNames() {
    }

    /**
     * Returns the name of a new folder for the server of the given name, which isn't one of the given used names, and
     * adds it to them: the server name without the characters which a file system refuses, at most 200 bytes long in
     * UTF-8, with a suffix such as {@code " (2)"} when the name is used already.
     *
     * @param displayName     the name of the server, or null for a server without one.
     * @param usedFolderNames the keys of the names which are used already, to which the key of the new name is added.
     * @return the name of the folder.
     */
    public static @NotNull String allocateUniqueFolderName(@Nullable String displayName,
                                                           @NotNull Set<String> usedFolderNames) {
        return allocateUniqueFolderName(displayName, usedFolderNames, 0);
    }

    /**
     * Returns the part of a new name, for the server or the file of the given name, which isn't one of the given used
     * names, and adds it to them, as {@link #allocateUniqueFolderName(String, Set)} does, but at most as long as the
     * 200 bytes leave beside the given number of bytes of the rest of the name, such as the start and the extension of
     * a file name.
     *
     * @param displayName     the name of the server or the file, or null for one without.
     * @param usedFolderNames the keys of the parts which are used already, to which the key of the new part is added.
     * @param reservedBytes   the number of bytes in UTF-8 of the rest of the name.
     * @return the part of the name.
     */
    public static @NotNull String allocateUniqueFolderName(@Nullable String displayName,
                                                           @NotNull Set<String> usedFolderNames,
                                                           int reservedBytes) {
        int maxBytes = Math.max(1, MAX_FOLDER_NAME_BYTES - reservedBytes);
        String baseName = sanitizeZipFolderName(displayName);
        String candidate = normalizeTruncatedFolderName(truncateUtf8(baseName, maxBytes), maxBytes);
        int suffix = 2;
        while (!usedFolderNames.add(folderNameKey(candidate))) {
            String suffixText = " (" + suffix + ")";
            int maxBaseBytes = Math.max(1, maxBytes - utf8ByteLength(suffixText));
            String truncatedBase = normalizeTruncatedFolderName(truncateUtf8(baseName, maxBaseBytes), maxBaseBytes);
            candidate = truncatedBase + suffixText;
            suffix++;
        }
        return candidate;
    }

    /**
     * Returns the key of a folder name, which is the same for the names that a file system may take for the same folder:
     * names that differ only in their case, as on Windows and macOS, or in the normalization of their Unicode characters,
     * as on APFS. The names of the files of a folder have the same keys.
     *
     * @param folderName the name of a folder or of a file.
     * @return the key of the name, which {@link #allocateUniqueFolderName} takes in its used names.
     */
    public static @NotNull String folderNameKey(@NotNull String folderName) {
        return Normalizer.normalize(folderName.toLowerCase(Locale.ROOT), Normalizer.Form.NFC);
    }

    private static @NotNull String normalizeTruncatedFolderName(@NotNull String truncated, int maxBytes) {
        String cleaned = stripTrailingDotsAndSpaces(truncated.trim());
        if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned)) {
            cleaned = "language-server";
        }
        if (isWindowsReservedDeviceName(cleaned)) {
            cleaned = "_" + cleaned;
        }
        if (utf8ByteLength(cleaned) > maxBytes) {
            cleaned = stripTrailingDotsAndSpaces(truncateUtf8(cleaned, maxBytes));
            if (cleaned.isEmpty() || ".".equals(cleaned) || "..".equals(cleaned) || isWindowsReservedDeviceName(cleaned)) {
                cleaned = truncateUtf8("language-server", maxBytes);
            }
        }
        return cleaned;
    }

    private static @NotNull String sanitizeZipFolderName(@Nullable String displayName) {
        if (StringUtils.isBlank(displayName)) {
            return "language-server";
        }
        StringBuilder sb = new StringBuilder(displayName.length());
        // Composed, so that two spellings of a name in Unicode give one folder name
        String trimmed = Normalizer.normalize(displayName.trim(), Normalizer.Form.NFC);
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (Character.isHighSurrogate(c) && i + 1 < trimmed.length() && Character.isLowSurrogate(trimmed.charAt(i + 1))) {
                // A surrogate pair, such as an emoji, stays
                sb.append(c).append(trimmed.charAt(++i));
            } else if (Character.isSurrogate(c) || c < 0x20 || c == 0x7F || c == '<' || c == '>' || c == ':' || c == '"'
                    || c == '/' || c == '\\' || c == '|' || c == '?' || c == '*') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String sanitized = stripTrailingDotsAndSpaces(sb.toString().trim());
        if (sanitized.isBlank() || ".".equals(sanitized) || "..".equals(sanitized)) {
            return "language-server";
        }
        if (isWindowsReservedDeviceName(sanitized)) {
            return "_" + sanitized;
        }
        return sanitized;
    }

    private static @NotNull String stripTrailingDotsAndSpaces(@NotNull String value) {
        int end = value.length();
        while (end > 0) {
            char c = value.charAt(end - 1);
            if (c == '.' || c == ' ') {
                end--;
            } else {
                break;
            }
        }
        return end == value.length() ? value : value.substring(0, end);
    }

    private static boolean isWindowsReservedDeviceName(@NotNull String name) {
        int dotIndex = name.indexOf('.');
        String stem = (dotIndex >= 0 ? name.substring(0, dotIndex) : name).trim();
        return WINDOWS_RESERVED_DEVICE_NAMES.contains(stem.toUpperCase(Locale.ROOT));
    }

    private static int utf8ByteLength(@NotNull String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    private static @NotNull String truncateUtf8(@NotNull String value, int maxBytes) {
        if (utf8ByteLength(value) <= maxBytes) {
            return value;
        }
        int byteCount = 0;
        int i = 0;
        while (i < value.length()) {
            int cp = value.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = utf8CodePointLength(cp);
            if (byteCount + cpBytes > maxBytes) {
                break;
            }
            byteCount += cpBytes;
            i += charCount;
        }
        return value.substring(0, i);
    }

    private static int utf8CodePointLength(int codePoint) {
        if (codePoint <= 0x7F) {
            return 1;
        }
        if (codePoint <= 0x7FF) {
            return 2;
        }
        if (codePoint <= 0xFFFF) {
            return Character.isSurrogate((char) codePoint) ? 1 : 3;
        }
        return 4;
    }
}
