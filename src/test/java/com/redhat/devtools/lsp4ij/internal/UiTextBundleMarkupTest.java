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

import com.redhat.devtools.lsp4ij.UiTextBundle;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.abort;

/**
 * Tests {@link UiTextBundle}, which shows the code that the texts of the bundles mark between backticks (#2625), and that
 * the texts of the bundles mark it so that it shows. Reports the texts which have no Chinese text.
 */
class UiTextBundleMarkupTest {

    private final UiTextBundle bundle = new UiTextBundle(UiTextBundleMarkupTest.class, "messages.UiTextBundleTestBundle");

    private static final Pattern CODE = Pattern.compile("`([^`]*)`");

    @Test
    void aTextShowsItsCodeInBoldCodeAndTheRestEscaped() {
        assertEquals("<html>A port number, or <b><code>$key</code></b> or <b><code>${key}</code></b></html>",
                bundle.messageHtml("sample.port"));
        assertEquals("a &lt;b&gt; &amp; <b><code>x &lt; y</code></b><br>next line",
                bundle.messageHtmlBody("sample.body"));
    }

    @Test
    void theBackticksOfAValueShowAsTheyAre() {
        String command = "echo `date`";
        assertEquals("Its installer runs <b><code>echo `date`</code></b>, and a`b",
                bundle.messageHtmlBody("sample.runtime", command, "a`b"));
        assertEquals("Its installer runs echo `date`, and a`b",
                bundle.messagePlain("sample.runtime", command, "a`b"));
        assertEquals("<b><code>null</code></b>: null", bundle.messageHtmlBody("objects", null, null));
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

    /**
     * Reports the texts of a bundle which have no Chinese text, and which the UI shows in English, as a skipped test
     * with their keys as the reason, rather than as a failed one: a contributor needn't know Chinese (#2933).
     */
    @Test
    void theTextsOfTheLanguageServerBundleHaveAChineseText() throws IOException {
        reportTheTextsWithoutAChineseText("LanguageServerBundle");
    }

    @Test
    void theTextsOfTheDAPBundleHaveAChineseText() throws IOException {
        reportTheTextsWithoutAChineseText("DAPBundle");
    }

    private static void reportTheTextsWithoutAChineseText(@NotNull String bundle) throws IOException {
        var missing = new TreeSet<>(load(bundle + ".properties").stringPropertyNames());
        missing.removeAll(load(bundle + "_zh_CN.properties").stringPropertyNames());
        if (!missing.isEmpty()) {
            String report = missing.size() + " texts of " + bundle + " have no Chinese text in " + bundle
                    + "_zh_CN.properties:\n" + String.join("\n", missing);
            abort(report);
        }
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
        try (InputStream in = UiTextBundleMarkupTest.class.getResourceAsStream("/messages/" + file)) {
            assertNotNull(in, file);
            var properties = new Properties();
            properties.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            return properties;
        }
    }
}
