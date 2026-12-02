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
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.completion.PrefixMatcher;
import com.intellij.codeInsight.completion.impl.CamelHumpMatcher;
import org.jetbrains.annotations.NotNull;

/**
 * A prefix matcher which matches a completion item as IntelliJ does, by its prefix or its camel humps, and also as VS
 * Code does, fuzzily: the item contains the characters of the prefix in their order, the first one at the start of a
 * word, as {@code tsg} in {@code toString} (#834). An item which matches only fuzzily is no start match, so the lookup
 * shows it after the items which match as IntelliJ matches them.
 * <p>
 * A language server returns such items when it filters fuzzily, which IntelliJ's {@link CamelHumpMatcher} would leave
 * out. LSP4IJ uses this matcher only when {@link com.redhat.devtools.lsp4ij.client.features.LSPCompletionFeature#useFuzzyMatching}
 * says so, since a JetBrains IDE doesn't match completions fuzzily.
 */
public class LSPFuzzyPrefixMatcher extends PrefixMatcher {

    private final boolean caseSensitive;
    private final @NotNull CamelHumpMatcher camelHumpMatcher;

    /**
     * Creates a fuzzy prefix matcher.
     *
     * @param prefix        the prefix.
     * @param caseSensitive whether the case of the characters must match.
     */
    public LSPFuzzyPrefixMatcher(@NotNull String prefix, boolean caseSensitive) {
        super(prefix);
        this.caseSensitive = caseSensitive;
        this.camelHumpMatcher = new CamelHumpMatcher(prefix, caseSensitive);
    }

    @Override
    public boolean prefixMatches(@NotNull String name) {
        return camelHumpMatcher.prefixMatches(name) || isFuzzyMatch(myPrefix, name, caseSensitive);
    }

    @Override
    public boolean isStartMatch(String name) {
        return camelHumpMatcher.isStartMatch(name);
    }

    @Override
    public int matchingDegree(String string) {
        return camelHumpMatcher.prefixMatches(string) ? camelHumpMatcher.matchingDegree(string) : Integer.MIN_VALUE;
    }

    @Override
    public @NotNull PrefixMatcher cloneWithPrefix(@NotNull String prefix) {
        return new LSPFuzzyPrefixMatcher(prefix, caseSensitive);
    }

    /**
     * Returns true if the given name contains the characters of the given prefix in their order, the first one at the
     * start of a word of the name: its start, after a character which is neither a letter nor a digit, or an upper case
     * letter after a lower case one.
     *
     * @param prefix        the prefix.
     * @param name          the name.
     * @param caseSensitive whether the case of the characters must match.
     * @return true if the name matches the prefix fuzzily, and false otherwise.
     */
    static boolean isFuzzyMatch(@NotNull String prefix, @NotNull String name, boolean caseSensitive) {
        if (prefix.isEmpty()) {
            return true;
        }
        for (int start = 0; start < name.length(); start++) {
            if (isWordStart(name, start) && same(prefix.charAt(0), name.charAt(start), caseSensitive)
                    && containsInOrder(prefix, name, start + 1, caseSensitive)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns true if the given name contains the characters of the given prefix after its first one, in their order,
     * from the given index.
     */
    private static boolean containsInOrder(@NotNull String prefix, @NotNull String name, int from, boolean caseSensitive) {
        int index = from;
        for (int i = 1; i < prefix.length(); i++) {
            char c = prefix.charAt(i);
            while (index < name.length() && !same(c, name.charAt(index), caseSensitive)) {
                index++;
            }
            if (index == name.length()) {
                return false;
            }
            index++;
        }
        return true;
    }

    private static boolean isWordStart(@NotNull String name, int index) {
        if (index == 0) {
            return true;
        }
        char previous = name.charAt(index - 1);
        char current = name.charAt(index);
        return !Character.isLetterOrDigit(previous)
                || (Character.isUpperCase(current) && Character.isLowerCase(previous));
    }

    private static boolean same(char a, char b, boolean caseSensitive) {
        return caseSensitive ? a == b : Character.toLowerCase(a) == Character.toLowerCase(b);
    }
}
