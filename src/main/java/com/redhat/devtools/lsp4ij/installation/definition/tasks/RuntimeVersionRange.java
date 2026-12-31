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
package com.redhat.devtools.lsp4ij.installation.definition.tasks;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The versions of a runtime which a server supports, as the {@code version} of a {@code checkRuntime} gives them
 * (#3007): {@code >=25}, {@code >=18 <23} or {@code <23}. Only these two comparisons, since a missing number counts
 * as 0 in both without a doubt, while {@code >18} could mean 18.1 or 19.
 *
 * @param from   the first version which the server supports, or null if there is none.
 * @param before the first version after them, or null if there is none.
 */
@ApiStatus.Internal
public record RuntimeVersionRange(@Nullable RuntimeVersion from, @Nullable RuntimeVersion before) {

    private static final String NUMBERS = "\\d{1,9}(?:\\.\\d{1,9})*";
    private static final Pattern RANGE = Pattern.compile(
            "(?:>=(" + NUMBERS + "))?(?:(?:^|(?<=\\d) )<(" + NUMBERS + "))?");

    /**
     * Returns the range which the given text is, or null if it is none: nothing else is read as a range, not even with
     * a space more, or a range without a version, as {@code >=25 <25}.
     *
     * @param text the text, as {@code >=25}.
     * @return the range, or null.
     */
    public static @Nullable RuntimeVersionRange parse(@NotNull String text) {
        Matcher matcher = RANGE.matcher(text);
        if (text.isEmpty() || !matcher.matches()) {
            return null;
        }
        var from = matcher.group(1) != null ? RuntimeVersion.of(matcher.group(1)) : null;
        var before = matcher.group(2) != null ? RuntimeVersion.of(matcher.group(2)) : null;
        return from != null && before != null && from.compareTo(before) >= 0 ? null
                : new RuntimeVersionRange(from, before);
    }

    /**
     * Returns whether the server supports the given version.
     */
    public boolean contains(@NotNull RuntimeVersion version) {
        return !isTooOld(version) && !isTooNew(version);
    }

    boolean isTooOld(@NotNull RuntimeVersion version) {
        return from != null && version.compareTo(from) < 0;
    }

    boolean isTooNew(@NotNull RuntimeVersion version) {
        return before != null && version.compareTo(before) >= 0;
    }
}
