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

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.text.MessageFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The texts of the language servers and of the debug adapters which a project shares (#2588) are translated in Chinese,
 * with the same values as in English, and each of them shows its values once formatted: a single quote, which
 * MessageFormat reads as the start of a quoted text, would leave out those after it. A value which the English text
 * formats as a number, as a count with {@code choice}, is one in Chinese too, and shows as the number of its plural.
 */
class ProjectServerBundleTest {

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(\\d+)");
    private static final Pattern NUMBER = Pattern.compile("\\{(\\d+)\\s*,\\s*(?:choice|number)");

    @Test
    void theTextsOfTheLanguageServersOfAProjectAreTranslatedWithTheirValues() throws IOException {
        assertTranslatedWithTheirValues("LanguageServerBundle", "language.server.project.");
    }

    @Test
    void theTextsOfTheDebugAdaptersOfAProjectAreTranslatedWithTheirValues() throws IOException {
        assertTranslatedWithTheirValues("DAPBundle", "dap.project.");
    }

    private static void assertTranslatedWithTheirValues(@NotNull String bundle, @NotNull String prefix)
            throws IOException {
        Properties english = load(bundle + ".properties");
        Properties chinese = load(bundle + "_zh_CN.properties");
        List<String> problems = new ArrayList<>();
        Set<String> keys = new TreeSet<>(english.stringPropertyNames());
        keys.removeIf(key -> !key.startsWith(prefix));
        assertFalse(keys.isEmpty(), prefix);
        for (String key : keys) {
            String text = english.getProperty(key);
            String translated = chinese.getProperty(key);
            if (translated == null) {
                problems.add(key + " isn't translated");
                continue;
            }
            Set<Integer> values = placeholdersOf(text);
            if (!values.equals(placeholdersOf(translated))) {
                problems.add(key + " has the values " + placeholdersOf(translated) + " in Chinese, but " + values
                        + " in English");
            }
            Set<Integer> numbers = numbersOf(text);
            for (String formatted : List.of(format(text, values, numbers), format(translated, values, numbers))) {
                for (int value : values) {
                    if (!formatted.contains(String.valueOf(argument(value, numbers)))) {
                        problems.add(key + " doesn't show its value " + value + ": " + formatted);
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    private static @NotNull Set<Integer> placeholdersOf(@NotNull String text) {
        Set<Integer> values = new TreeSet<>();
        Matcher matcher = PLACEHOLDER.matcher(text);
        while (matcher.find()) {
            values.add(Integer.parseInt(matcher.group(1)));
        }
        return values;
    }

    private static @NotNull Set<Integer> numbersOf(@NotNull String text) {
        Set<Integer> numbers = new TreeSet<>();
        Matcher matcher = NUMBER.matcher(text);
        while (matcher.find()) {
            numbers.add(Integer.parseInt(matcher.group(1)));
        }
        return numbers;
    }

    /**
     * Returns the argument of the given value: a number above one, which a plural shows, for a value formatted as a
     * number, otherwise a text which names it.
     */
    private static @NotNull Object argument(int value, @NotNull Set<Integer> numbers) {
        return numbers.contains(value) ? 70 + value : "<value" + value + ">";
    }

    private static @NotNull String format(@NotNull String text, @NotNull Set<Integer> values,
                                          @NotNull Set<Integer> numbers) {
        int count = values.stream().mapToInt(value -> value + 1).max().orElse(0);
        Object[] arguments = new Object[count];
        for (int i = 0; i < count; i++) {
            arguments[i] = argument(i, numbers);
        }
        return new MessageFormat(text).format(arguments);
    }

    private static @NotNull Properties load(@NotNull String file) throws IOException {
        try (InputStream in = ProjectServerBundleTest.class.getResourceAsStream("/messages/" + file)) {
            assertNotNull(in, file);
            var properties = new Properties();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return properties;
        }
    }
}
