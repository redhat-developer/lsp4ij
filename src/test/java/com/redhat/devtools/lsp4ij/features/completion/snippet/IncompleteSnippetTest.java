/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.completion.snippet;

import com.redhat.devtools.lsp4ij.features.completion.snippet.handler.LspSnippetNode;
import org.junit.Test;

import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetAssert.parse;
import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetAssert.placeholder;
import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetAssert.tabstop;
import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetAssert.text;
import static com.redhat.devtools.lsp4ij.features.completion.snippet.LspSnippetAssert.variable;

/**
 * A {@code $} which starts no complete tab stop, placeholder, choice or variable is a text, as in VS Code, also when the
 * snippet is cut off in one (#2908).
 */
public class IncompleteSnippetTest {

    @Test
    public void dollarAtTheEnd() {
        assertParsed("cost 5$", text("cost 5"), text("$"));
        assertParsed("$1$", tabstop(1), text("$"));
        assertParsed("$", text("$"));
    }

    @Test
    public void dollarBeforeText() {
        assertParsed("$ 5", text("$"), text(" 5"));
        assertParsed("$$1", text("$"), tabstop(1));
        assertParsed("($)", text("("), text("$"), text(")"));
        assertParsed("${}", text("${"), text("}"));
    }

    @Test
    public void nameOfAVariable() {
        assertParsed("($TM_FILENAME).a", text("("), variable("TM_FILENAME"), text(").a"));
    }

    @Test
    public void cutOff() {
        assertParsed("${", text("${"));
        assertParsed("a ${1", text("a "), text("${1"));
        assertParsed("a ${foo", text("a "), text("${foo"));
        assertParsed("a ${1|b,c", text("a "), text("${1|b,c"));
        assertParsed("a ${1|b,c|", text("a "), text("${1|b,c|"));
        assertParsed("a\\", text("a\\"));
    }

    @Test
    public void cutOffInAPlaceholder() {
        assertParsed("${1:a", placeholder(1, "a", 1));
        assertParsed("${1:${a", text("${1:${a"));
        LspSnippetNode[] nested = parse("${1:${2");
        LspSnippetAssert.assertEquals(nested, placeholder(1, "", 1), text("${2"));
    }

    @Test
    public void notCompleteBeforeText() {
        assertParsed("${1x} $2", text("${1"), text("x} "), tabstop(2));
        assertParsed("$99999999999 a", text("$99999999999"), text(" a"));
    }

    @Test
    public void longerThanTheBuffer() {
        String longText = "a".repeat(3000);
        assertParsed(longText + "${1|" + longText, text(longText), text("${1|" + longText));
    }

    private static void assertParsed(String snippet, LspSnippetNode... expected) {
        LspSnippetAssert.assertEquals(parse(snippet), expected);
    }
}
