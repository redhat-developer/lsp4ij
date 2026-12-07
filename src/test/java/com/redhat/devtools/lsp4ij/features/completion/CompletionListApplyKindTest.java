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

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPCompletionProposal;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionOptions;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

/**
 * The {@code applyKind} of a completion list (LSP 3.18) says whether the data and the commit characters of an item
 * replace the defaults of the list, as without it, or are merged with them: the union of the commit characters, and the
 * fields of the data of the item over those of the default data, without merging the nested fields.
 */
public class CompletionListApplyKindTest extends LSPCompletionFixtureTestCase {

    private static final String MERGE = "\"applyKind\": {\"commitCharacters\": 2, \"data\": 2}";
    private static final String REPLACE = "\"applyKind\": {\"commitCharacters\": 1, \"data\": 1}";
    private static final String FOO_VALUES = """
            "commitCharacters": [",", ";"], "data": {"kind": "item", "nested": {"y": 2}, "own": 3}""";
    private static final String DEFAULT_DATA = """
            {"kind": "default", "nested": {"x": 1}, "shared": 1}""";
    private static final String MERGED_DATA = """
            {"kind": "item", "nested": {"y": 2}, "shared": 1, "own": 3}""";

    public CompletionListApplyKindTest() {
        super("*.ts");
    }

    public void testMergeUnitesTheCommitCharactersAndMergesTheFieldsOfTheData() {
        complete(list(MERGE, FOO_VALUES));

        var foo = item("foo");
        assertEquals(List.of(".", ",", ";"), foo.getCommitCharacters());
        assertEquals("the fields of the item replace those of the default, nested ones included",
                json(MERGED_DATA), foo.getData());
    }

    public void testMergeGivesAnItemWithoutValuesTheDefaults() {
        complete(list(MERGE, FOO_VALUES));

        var foobar = item("foobar");
        assertEquals(List.of(".", ","), foobar.getCommitCharacters());
        assertEquals(json(DEFAULT_DATA), foobar.getData());
    }

    public void testMergeKeepsTheDataOfTheItemWhenItIsNotAnObject() {
        complete(list(MERGE, "\"data\": \"item\""));

        assertEquals(json("\"item\""), item("foo").getData());
    }

    public void testReplaceKeepsTheValuesOfTheItem() {
        complete(list(REPLACE, FOO_VALUES));

        var foo = item("foo");
        assertEquals(List.of(",", ";"), foo.getCommitCharacters());
        assertEquals(json("{\"kind\": \"item\", \"nested\": {\"y\": 2}, \"own\": 3}"), foo.getData());
        var foobar = item("foobar");
        assertEquals(List.of(".", ","), foobar.getCommitCharacters());
        assertEquals(json(DEFAULT_DATA), foobar.getData());
    }

    public void testWithoutApplyKindTheValuesOfTheItemReplaceTheDefaults() {
        complete(list("", FOO_VALUES));

        var foo = item("foo");
        assertEquals(List.of(",", ";"), foo.getCommitCharacters());
        assertEquals(json("{\"kind\": \"item\", \"nested\": {\"y\": 2}, \"own\": 3}"), foo.getData());
        assertEquals(json(DEFAULT_DATA), item("foobar").getData());
    }

    public void testTheMergedDataReachesCompletionItemResolve() {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCompletionProvider(new CompletionOptions(true, null));
            return capabilities;
        });
        var unresolvedFoo = new CompletableFuture<CompletionItem>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setResolveCompletionItemProcessor(unresolved -> {
            if ("foo".equals(unresolved.getLabel())) {
                unresolvedFoo.complete(unresolved);
            }
            return CompletableFuture.completedFuture(unresolved);
        });
        complete(list(MERGE, FOO_VALUES));

        myFixture.selectItem(lookupElement("foo"));

        PlatformTestUtil.waitWithEventsDispatching("the item must be resolved", unresolvedFoo::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals("the language server must receive the merged data", json(MERGED_DATA),
                unresolvedFoo.join().getData());
    }

    /**
     * Returns a completion list with the items foo, with the given values, and foobar, without values, and with default
     * commit characters and data, and the given apply kind.
     */
    private static @NotNull String list(@NotNull String applyKind, @NotNull String fooValues) {
        return """
                {
                  "items": [
                    {"label": "foo"%s},
                    {"label": "foobar"}
                  ],
                  "itemDefaults": {
                    "commitCharacters": [".", ","],
                    "data": %s
                  }%s
                }""".formatted(fooValues.isEmpty() ? "" : ", " + fooValues, DEFAULT_DATA,
                applyKind.isEmpty() ? "" : ", " + applyKind);
    }

    private void complete(@NotNull String completionList) {
        assertCompletion("test.ts", "f<caret>", completionList, "foo", "foobar");
    }

    /**
     * Returns the completion item that the lookup shows with the given label, once the defaults of its list apply.
     */
    private @NotNull CompletionItem item(@NotNull String label) {
        return ((LSPCompletionProposal) lookupElement(label).getObject()).getItem();
    }

    private @NotNull LookupElement lookupElement(@NotNull String lookupString) {
        return Stream.of(myFixture.getLookupElements())
                .filter(element -> lookupString.equals(element.getLookupString()))
                .findFirst()
                .orElseThrow();
    }

    private static @NotNull JsonElement json(@NotNull String json) {
        return JsonParser.parseString(json);
    }
}
