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

import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The version of a runtime, as {@code 22.11.0}, which the command of a {@code checkRuntime} printed (#3007).
 *
 * @param text    the version as the runtime prints it, as {@code 25-ea}.
 * @param numbers its numbers, which tell whether a range has it.
 */
@ApiStatus.Internal
public record RuntimeVersion(@NotNull String text,
                             @NotNull List<Integer> numbers) implements Comparable<RuntimeVersion> {

    // Up to 9 digits, which fit an int
    private static final String NUMBERS = "\\d{1,9}(?:\\.\\d{1,9})*";
    private static final String VERSION = "v?(?<numbers>" + NUMBERS + ")(?!\\d)(?<suffix>[-+_][\\w.+-]*)?";

    // A line of dotnet --list-runtimes, as Microsoft.NETCore.App 10.0.1 [/usr/share/dotnet/shared/…]
    private static final Pattern DOTNET_RUNTIME = Pattern.compile("(?m)^Microsoft\\.NETCore\\.App " + VERSION);
    // As openjdk version "25.0.1", go version go1.27.0 or Apple Swift version 6.2, and not the version of the driver
    // which swift --version prints first
    private static final Pattern AFTER_ITS_NAME =
            Pattern.compile("(?i)(?<!driver )\\bversion[:\\s\"]+(?:go)?" + VERSION);
    // As v22.11.0 or Python 3.14.0: with a dot, as another number can be the line of an error
    private static final Pattern ANYWHERE = Pattern.compile("(?<![\\w.])(?=v?\\d+\\.\\d)" + VERSION);

    // A line of the log of the JVM, as [0.001s][warning][gc] …, which some of its options print before the version
    private static final Pattern JVM_LOG = Pattern.compile("(?m)^\\[[^]\\n]*]\\[.*$");

    public RuntimeVersion {
        numbers = List.copyOf(numbers);
    }

    /**
     * Returns the version which the given output of a runtime says, or null if it says none. A runtime which lists its
     * versions, as {@code dotnet --list-runtimes}, has the newest of them.
     *
     * @param printed what the runtime printed.
     * @return the version, or null.
     */
    static @Nullable RuntimeVersion find(@NotNull String printed) {
        String output = JVM_LOG.matcher(printed).replaceAll("");
        var dotnet = DOTNET_RUNTIME.matcher(output).results()
                .map(line -> create(line.group(1), line.group(2)))
                .max(Comparator.naturalOrder());
        if (dotnet.isPresent()) {
            return dotnet.get();
        }
        for (var pattern : List.of(AFTER_ITS_NAME, ANYWHERE)) {
            Matcher matcher = pattern.matcher(output);
            if (matcher.find()) {
                return create(matcher.group("numbers"), matcher.group("suffix"));
            }
        }
        return null;
    }

    /**
     * Returns the version with the given numbers, as {@code 22.11.0}.
     */
    public static @NotNull RuntimeVersion of(@NotNull String numbers) {
        return create(numbers, null);
    }

    private static @NotNull RuntimeVersion create(@NotNull String numbers, @Nullable String suffix) {
        // Java up to 8 calls itself 1.8.0_402
        String named = suffix != null && suffix.startsWith("_") && numbers.startsWith("1.")
                ? numbers.substring("1.".length()) : numbers;
        return new RuntimeVersion(suffix != null ? named + suffix : named,
                Pattern.compile("\\.").splitAsStream(named).map(Integer::valueOf).toList());
    }

    /**
     * Compares the numbers of the versions: one which is missing counts as 0, so that 25 is 25.0.0, and a suffix, as
     * {@code -ea}, doesn't count.
     */
    @Override
    public int compareTo(@NotNull RuntimeVersion other) {
        for (int i = 0; i < Math.max(numbers.size(), other.numbers.size()); i++) {
            int compared = Integer.compare(number(i), other.number(i));
            if (compared != 0) {
                return compared;
            }
        }
        return 0;
    }

    private int number(int index) {
        return index < numbers.size() ? numbers.get(index) : 0;
    }
}
