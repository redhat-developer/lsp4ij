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

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tests {@link UiTexts}, which shows the code that the texts of the bundles mark between backticks (#2625), and that
 * the texts of the bundles mark it so that it shows.
 */
class UiTextsTest {

    private static final Pattern CODE = Pattern.compile("`([^`]*)`");

    @Test
    void aTextShowsItsCodeInBoldCodeAndTheRestEscaped() {
        assertEquals("<html>A port number, or <b><code>$key</code></b> or <b><code>${key}</code></b></html>",
                UiTexts.html("A port number, or `$key` or `${key}`"));
        assertEquals("a &lt;b&gt; &amp; <b><code>x &lt; y</code></b><br>next line",
                UiTexts.body("a <b> & `x < y`\nnext line"));
    }

    @Test
    void aBacktickWithoutItsClosingOneShowsAsItIs() {
        assertEquals("<b><code>a</code></b> and ` alone", UiTexts.body("`a` and ` alone"));
        assertEquals("a and ` alone", UiTexts.plain("`a` and ` alone"));
    }

    @Test
    void aPlainTextHasItsCodeWithoutTheBackticks() {
        assertEquals("Write the environment variable FOO as NAME=value",
                UiTexts.plain("Write the environment variable `FOO` as `NAME=value`"));
    }

    @Test
    void theBackticksOfAValueShowAsTheyAre() {
        String command = "echo `date`";
        String text = "Its installer runs `" + UiTexts.value(command) + "`, and " + UiTexts.value("a`b");

        assertEquals("Its installer runs <b><code>echo `date`</code></b>, and a`b", UiTexts.body(text));
        assertEquals("Its installer runs echo `date`, and a`b", UiTexts.plain(text));
        assertEquals("null", UiTexts.value(null));
    }

    /**
     * Each text of a bundle closes each code which it opens, so that no backtick shows, and each translated text marks
     * the same code as the English one.
     */
    @Test
    void theTextsOfTheLanguageServerBundleMarkTheirCodeAlike() throws IOException {
        assertTheTextsMarkTheirCodeAlike("LanguageServerBundle");
    }

    @Test
    void theTextsOfTheDAPBundleMarkTheirCodeAlike() throws IOException {
        assertTheTextsMarkTheirCodeAlike("DAPBundle");
    }

    private static void assertTheTextsMarkTheirCodeAlike(@NotNull String bundle) throws IOException {
        Properties english = load(bundle + ".properties");
        Properties chinese = load(bundle + "_zh_CN.properties");
        List<String> problems = new ArrayList<>();
        for (Properties texts : List.of(english, chinese)) {
            for (String key : texts.stringPropertyNames()) {
                if (texts.getProperty(key).chars().filter(c -> c == '`').count() % 2 != 0) {
                    problems.add(key + " has a backtick without its closing one");
                }
            }
        }
        for (String key : chinese.stringPropertyNames()) {
            String text = english.getProperty(key);
            if (text != null && !codeOf(text).equals(codeOf(chinese.getProperty(key)))) {
                problems.add(key + " marks " + codeOf(chinese.getProperty(key)) + " in Chinese, but " + codeOf(text)
                        + " in English");
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
        assertTrue(english.stringPropertyNames().stream().anyMatch(key -> !codeOf(english.getProperty(key)).isEmpty()),
                "the bundle marks code");
    }

    private static @NotNull List<String> codeOf(@NotNull String text) {
        List<String> code = new ArrayList<>();
        Matcher matcher = CODE.matcher(text);
        while (matcher.find()) {
            code.add(matcher.group(1));
        }
        return code;
    }

    private static @NotNull Properties load(@NotNull String file) throws IOException {
        try (InputStream in = UiTextsTest.class.getResourceAsStream("/messages/" + file)) {
            assertNotNull(in, file);
            var properties = new Properties();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return properties;
        }
    }
}
