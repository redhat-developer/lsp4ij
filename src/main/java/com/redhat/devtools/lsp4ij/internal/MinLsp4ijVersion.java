/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Arrays;
import java.util.regex.Pattern;

/**
 * The minimum version of LSP4IJ that a {@code template.json} or an {@code installer.json} needs, its optional
 * {@code minLsp4ijVersion} (#2090), such as {@code "0.31.0"}.
 * <p>
 * An LSP4IJ older than that refuses the file, as it would misread what it doesn't know: it ignores a key or a task
 * which it doesn't know. A file without it has no minimum, and is read as before, by every version. The minimum is
 * compared with the version of the running LSP4IJ, whose suffix, as {@code -SNAPSHOT} or that of a nightly build, is
 * ignored: such a build counts as the version that it leads to.
 * </p>
 */
@ApiStatus.Internal
public final class MinLsp4ijVersion {

    private static final Logger LOGGER = LoggerFactory.getLogger(MinLsp4ijVersion.class);

    /**
     * The key of the minimum version of LSP4IJ in a {@code template.json} or an {@code installer.json}.
     */
    public static final String JSON_PROPERTY = "minLsp4ijVersion";

    // The numbers of a version, followed by any suffix, as -SNAPSHOT
    private static final Pattern VERSION = Pattern.compile("(\\d{1,9}(?:\\.\\d{1,9})*)(?:[^.\\d].*)?");

    private MinLsp4ijVersion() {
    }

    /**
     * Returns the minimum version of LSP4IJ of the given JSON object, or null when it has none.
     *
     * @param json the JSON object of a {@code template.json} or an {@code installer.json}.
     * @return the minimum version of LSP4IJ, as the file has it, or null.
     */
    public static @Nullable String read(@NotNull JsonObject json) {
        JsonElement value = json.get(JSON_PROPERTY);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        // A value which isn't a string is no version, and is refused as such
        return value.isJsonPrimitive() ? value.getAsString() : value.toString();
    }

    /**
     * Returns the minimum version of LSP4IJ of the given JSON content, or null when it has none, or isn't a JSON
     * object.
     *
     * @param json the content of a {@code template.json} or an {@code installer.json}.
     * @return the minimum version of LSP4IJ, as the file has it, or null.
     */
    public static @Nullable String read(@Nullable String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonElement element = JsonParser.parseString(json);
            return element.isJsonObject() ? read(element.getAsJsonObject()) : null;
        } catch (RuntimeException e) {
            // A file which isn't JSON is refused where it is read
            return null;
        }
    }

    /**
     * Returns the message which refuses a file that needs the given minimum version of LSP4IJ, when the running LSP4IJ
     * is older, or null when it isn't, or the file has no minimum.
     *
     * @param minVersion the minimum version of LSP4IJ of the file, or null when it has none.
     * @param file       what the file is, as "This template", to start the message.
     * @return the message which refuses the file, or null.
     */
    public static @Nullable String check(@Nullable String minVersion, @NotNull String file) {
        if (minVersion == null) {
            return null;
        }
        return check(minVersion, getRunningVersion(), file);
    }

    @VisibleForTesting
    static @Nullable String check(@Nullable String minVersion, @Nullable String runningVersion, @NotNull String file) {
        if (minVersion == null) {
            // No minimum: read as before, by every version
            return null;
        }
        int[] min = parse(minVersion);
        if (min == null) {
            return file + " needs LSP4IJ \"" + minVersion + "\", which isn't a version.";
        }
        int[] running = runningVersion != null ? parse(runningVersion) : null;
        if (running == null) {
            // This LSP4IJ doesn't know its own version: it reads the file as before
            LOGGER.warn("The version of LSP4IJ, '{}', isn't a version: the minimum version {} of {} isn't checked",
                    runningVersion, minVersion, file);
            return null;
        }
        if (compare(running, min) >= 0) {
            return null;
        }
        return file + " needs LSP4IJ " + minVersion + " or later, and this is " + runningVersion + ".";
    }

    /**
     * Returns the numbers of the given version, without its suffix, or null when it isn't a version.
     */
    @VisibleForTesting
    static int @Nullable [] parse(@NotNull String version) {
        var matcher = VERSION.matcher(version.trim());
        if (!matcher.matches()) {
            return null;
        }
        return Arrays.stream(matcher.group(1).split("\\.")).mapToInt(Integer::parseInt).toArray();
    }

    /**
     * Compares two versions number by number, a missing number counting as 0, as 0.31 and 0.31.0.
     */
    private static int compare(int @NotNull [] version, int @NotNull [] other) {
        for (int i = 0; i < Math.max(version.length, other.length); i++) {
            int difference = Integer.compare(i < version.length ? version[i] : 0, i < other.length ? other[i] : 0);
            if (difference != 0) {
                return difference;
            }
        }
        return 0;
    }

    /**
     * Returns the version of the running LSP4IJ, or null when it is unknown.
     */
    @VisibleForTesting
    public static @Nullable String getRunningVersion() {
        try {
            return PluginUtils.getPluginDescriptor().getVersion();
        } catch (RuntimeException e) {
            LOGGER.warn("The version of LSP4IJ is unknown", e);
            return null;
        }
    }
}
