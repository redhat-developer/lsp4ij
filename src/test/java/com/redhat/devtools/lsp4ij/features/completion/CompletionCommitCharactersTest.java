/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.lookup.impl.LookupImpl;
import com.intellij.codeInsight.lookup.LookupFocusDegree;
import com.intellij.codeInsight.template.TemplateManager;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.CompletionRegistrationOptions;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The commit characters of a language server ('CompletionItem.commitCharacters',
 * 'CompletionList.itemDefaults.commitCharacters' and 'CompletionOptions.allCommitCharacters') accept the selected
 * item of a focused lookup, besides the characters on which IntelliJ accepts it.
 */
public class CompletionCommitCharactersTest extends LSPCompletionFixtureTestCase {

    // IntelliJ accepts no item on '<' or '#': it closes the lookup
    private static final String FILE_NAME = "test.commit";

    public CompletionCommitCharactersTest() {
        super("*.commit");
    }

    public void testACommitCharacterOfTheItemAcceptsItAndIsTypedAfterIt() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('#');

        assertText("fooBar#");
        assertNull("the lookup is closed", myFixture.getLookup());
    }

    public void testTheCommitCharactersOfTheListDefaultsAcceptAnItem() {
        complete("""
                {
                  "isIncomplete": false,
                  "itemDefaults": { "commitCharacters": ["#"] },
                  "items": [
                    {"label": "fooBar", "sortText": "1"},
                    {"label": "fooBaz", "sortText": "2"}
                  ]
                }""");

        myFixture.type('#');

        assertText("fooBar#");
    }

    public void testAllCommitCharactersOfTheServerAcceptAnItem() {
        setAllCommitCharacters("#");
        complete("""
                [
                  {"label": "fooBar", "sortText": "1"},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('#');

        assertText("fooBar#");
    }

    public void testTheCommitCharactersOfTheItemOverrideTheListDefaultsAndTheServer() {
        setAllCommitCharacters("#");
        complete("""
                {
                  "isIncomplete": false,
                  "itemDefaults": { "commitCharacters": ["#"] },
                  "items": [
                    {"label": "fooBar", "sortText": "1", "commitCharacters": ["<"]},
                    {"label": "fooBaz", "sortText": "2"}
                  ]
                }""");

        myFixture.type('#');

        assertText("f#");
    }

    public void testAnItemWithAnEmptyListHasNoCommitCharacter() {
        setAllCommitCharacters("#");
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": []},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('#');

        assertText("f#");
    }

    public void testTheSelectedItemIsTheOneWhoseCommitCharactersCount() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1"},
                  {"label": "fooBaz", "sortText": "2", "commitCharacters": ["#"]}
                ]""");
        myFixture.getLookup().setCurrentItem(myFixture.getLookupElements()[1]);

        myFixture.type('#');

        assertText("fooBaz#");
    }

    public void testAnUnfocusedLookupAcceptsNoItem() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");
        ((LookupImpl) myFixture.getLookup()).setLookupFocusDegree(LookupFocusDegree.UNFOCUSED);

        myFixture.type('#');

        assertText("f#");
    }

    public void testACharacterOnWhichIntelliJAcceptsAnItemStillDoes() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('.');

        // The server doesn't list '.'
        assertText("fooBar.");
        assertNull("the lookup is closed", myFixture.getLookup());
    }

    public void testEveryCharacterOnWhichIntelliJAcceptsAnItemIsTypedAfterIt() {
        for (char character : new char[]{',', ';', '=', ' ', ':'}) {
            complete("""
                    [
                      {"label": "fooBar", "sortText": "1"},
                      {"label": "fooBaz", "sortText": "2"}
                    ]""");

            myFixture.type(character);

            assertText("fooBar" + character);
        }
    }

    public void testAnOpeningParenthesisIsTypedAfterAPlainItem() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1"},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('(');

        assertText("fooBar(");
    }

    public void testAnOpeningParenthesisIsNotTypedIntoTheTemplateOfASnippetWithArguments() {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertTextFormat": 2, "insertText": "fooBar(${1:name})"},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('(');

        assertText("fooBar(name)");
        assertNotNull("the template is started", TemplateManager.getInstance(myFixture.getProject()).getActiveTemplate(myFixture.getEditor()));
    }

    public void testAnOpeningParenthesisIsNotTypedTwiceAtTheTabStopOfASnippet() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertTextFormat": 2, "insertText": "fooBar($1)"},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('(');

        assertText("fooBar()");
    }

    public void testAnOpeningParenthesisIsNotTypedAfterAPlainItemWithItsOwnParentheses() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertText": "fooBar()"},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('(');

        assertText("fooBar()");
    }

    public void testAnOpeningParenthesisIsNotTypedAfterASnippetWithItsOwnParenthesesAndNoTabStop() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertTextFormat": 2, "insertText": "fooBar()"},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('(');

        assertText("fooBar()");
    }

    public void testAnOpeningParenthesisOfTheServerIsTypedAfterAnItemWithItsOwnParentheses() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertText": "fooBar()", "commitCharacters": ["("]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('(');

        assertText("fooBar()(");
    }

    public void testTabTypesNoCharacterAfterTheItem() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('\t');

        assertText("fooBar");
    }

    public void testAllCommitCharactersOfADynamicRegistrationAcceptAnItem() throws Exception {
        // A server which registers completion once it is started, instead of in its static capabilities
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.setCompletionProvider(null);
            return capabilities;
        });
        MockLanguageServer.INSTANCE.setCompletionList(JSONUtils.getLsp4jGson().fromJson("""
                {"isIncomplete": false, "items": [
                  {"label": "fooBar", "sortText": "1"},
                  {"label": "fooBaz", "sortText": "2"}
                ]}""", CompletionList.class));
        var file = myFixture.configureByText(FILE_NAME, "f<caret>");
        var feature = awaitLanguageServers(file).get(0).getClientFeatures().getCompletionFeature();
        var options = new CompletionRegistrationOptions(List.of("."), false);
        options.setAllCommitCharacters(List.of("#"));
        var registration = MockLanguageServer.INSTANCE.getRemoteProxies().get(0).registerCapability(
                new RegistrationParams(List.of(new Registration("completion", "textDocument/completion", options))));
        PlatformTestUtil.waitWithEventsDispatching("the client must answer the registration", registration::isDone,
                IN_MEMORY_TIMEOUT_SECONDS);
        registration.get();
        PlatformTestUtil.waitWithEventsDispatching("the registration must enable completion",
                () -> feature.isCompletionSupported(file), IN_MEMORY_TIMEOUT_SECONDS);
        assertTrue(feature.isCompletionTriggerCharactersSupported(file, "."));

        myFixture.completeBasic();
        myFixture.type('#');

        assertText("fooBar#");
    }

    public void testASnippetWithAPlaceholderStartsItsTemplateWithoutTheCommitCharacter() {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertTextFormat": 2, "insertText": "fooBar(${1:name})", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('#');

        assertText("fooBar(name)");
        assertNotNull("the template is started", TemplateManager.getInstance(myFixture.getProject()).getActiveTemplate(myFixture.getEditor()));
    }

    public void testASnippetWithASingleEmptyTabStopDoesNotTypeTheCommitCharacterInIt() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "insertTextFormat": 2, "insertText": "fooBar($1)", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('#');

        assertText("fooBar()");
    }

    public void testEnterTypesNoCharacterAfterTheItem() {
        complete("""
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": ["#"]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""");

        myFixture.type('\n');

        assertText("fooBar");
    }

    public void testTheCommitCharacterIsTypedAfterAnItemWithAdditionalTextEdits() {
        assertCompletion(FILE_NAME, "\nf<caret> end", """
                [
                  {"label": "fooBar", "sortText": "1", "commitCharacters": ["#"],
                   "textEdit": {"newText": "fooBar",
                     "range": {"start": {"line": 1, "character": 0}, "end": {"line": 1, "character": 1}}},
                   "additionalTextEdits": [{"newText": "import;",
                     "range": {"start": {"line": 0, "character": 0}, "end": {"line": 0, "character": 0}}}]},
                  {"label": "fooBaz", "sortText": "2"}
                ]""", "fooBar", "fooBaz");

        myFixture.type('#');

        assertText("import;\nfooBar# end");
    }

    private void complete(@NotNull String jsonCompletionList) {
        assertCompletion(FILE_NAME, "f<caret>", jsonCompletionList, "fooBar", "fooBaz");
    }

    /** Starts the language server of this test with the given character in its {@code allCommitCharacters}. */
    private static void setAllCommitCharacters(@NotNull String character) {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            capabilities.getCompletionProvider().setAllCommitCharacters(List.of(character));
            return capabilities;
        });
    }

    private void assertText(@NotNull String expected) {
        assertEquals(expected, myFixture.getEditor().getDocument().getText());
    }
}
