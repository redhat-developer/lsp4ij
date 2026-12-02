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

import com.intellij.codeInsight.lookup.LookupElement;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * The completion items of a language server whose client configuration says so ({@code completion.useFuzzyMatching})
 * are matched fuzzily too, as VS Code matches them: an item which contains the typed characters in their order, the
 * first one at the start of a word, is shown after the items which IntelliJ matches by their prefix or their camel humps
 * (#834). Off by default, as a JetBrains IDE matches completions.
 */
public class CompletionFuzzyMatchingTest extends LSPCompletionFixtureTestCase {

    private static final String ITEMS = """
            [
              {
                "label": "toString",
                "kind": 2
              },
              {
                "label": "string",
                "kind": 2
              },
              {
                "label": "testSuite",
                "kind": 2
              }
            ]""";

    private MockLanguageServerDefinition definition;

    public CompletionFuzzyMatchingTest() {
        super("*.txt");
        setClientConfigurable(true);
    }

    @Override
    protected @NotNull MockLanguageServerDefinition createServerDefinition(boolean clientConfigurable) {
        definition = super.createServerDefinition(clientConfigurable);
        return definition;
    }

    public void testFuzzyMatchingIsOffByDefault() {
        assertCompletion("test.txt", "x.tsg<caret>", ITEMS);
    }

    public void testAnItemWhichContainsTheTypedCharactersInOrderIsShown() {
        useFuzzyMatching();

        // Not inserted at once, as it isn't a start match
        assertCompletion("test.txt", "x.tsg<caret>", ITEMS, "toString");
        assertFalse(getLookupStrings().toString(), getLookupStrings().contains("testSuite"));

        assertApplyCompletionItem(getLookupStrings().indexOf("toString"), "x.toString<caret>");
    }

    public void testTheItemsWhichMatchOnlyFuzzilyComeAfterTheOthers() {
        useFuzzyMatching();

        // toString, which the language server sends first, matches tsg only fuzzily, and tsgCount by its prefix
        assertCompletion("test.txt", "x.tsg<caret>", """
                [
                  {
                    "label": "toString",
                    "kind": 2
                  },
                  {
                    "label": "tsgCount",
                    "kind": 2
                  }
                ]""", "tsgCount", "toString");

        var lookupStrings = getLookupStrings();
        assertTrue(lookupStrings.toString(), lookupStrings.indexOf("tsgCount") < lookupStrings.indexOf("toString"));
    }

    public void testTheFirstTypedCharacterMatchesAtTheStartOfAWord() {
        assertTrue(LSPFuzzyPrefixMatcher.isFuzzyMatch("tsg", "toString", false));
        assertTrue(LSPFuzzyPrefixMatcher.isFuzzyMatch("sng", "toString", false));
        assertTrue(LSPFuzzyPrefixMatcher.isFuzzyMatch("ng", "find_ng", false));
        assertFalse("not inside a word", LSPFuzzyPrefixMatcher.isFuzzyMatch("ing", "toString", false));
        assertFalse("not in their order", LSPFuzzyPrefixMatcher.isFuzzyMatch("gts", "toString", false));
        assertFalse("the case matters", LSPFuzzyPrefixMatcher.isFuzzyMatch("TSG", "toString", true));
        assertTrue(LSPFuzzyPrefixMatcher.isFuzzyMatch("", "toString", true));
    }

    private void useFuzzyMatching() {
        Objects.requireNonNull(definition.getLanguageServerClientConfiguration()).completion.useFuzzyMatching = true;
    }

    private @NotNull List<String> getLookupStrings() {
        return Stream.of(myFixture.getLookupElements())
                .map(LookupElement::getLookupString)
                .toList();
    }
}
