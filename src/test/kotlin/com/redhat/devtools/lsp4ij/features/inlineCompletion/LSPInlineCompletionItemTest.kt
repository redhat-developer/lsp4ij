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
package com.redhat.devtools.lsp4ij.features.inlineCompletion

import com.intellij.codeInsight.inline.completion.elements.InlineCompletionSkipTextElement
import com.intellij.codeInsight.template.impl.TemplateManagerImpl
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.Disposer
import com.redhat.devtools.lsp4ij.fixtures.LSPInlineCompletionTestCase
import com.redhat.devtools.lsp4ij.fixtures.LSPInlineCompletionTestDSL
import com.redhat.devtools.lsp4ij.fixtures.testInlineCompletion
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/**
 * What an inline completion item shows and inserts: the text of its range which stays (#2903), its snippet (#2904) and
 * its command (#2905).
 */
class LSPInlineCompletionItemTest : LSPInlineCompletionTestCase("*.inline-item") {

    // The range (#2903)

    fun testTheTextAfterTheCaretStays() = assertAccepted(
        "foo(<caret>)", item("foo(a, b)", 0, 5), shown = "a, b)", "foo(a, b)<caret>"
    )

    fun testTheTextAfterTheCaretStaysInPieces() = withItems("foo(<caret>);", item("foo(a) + b; // c", 0, 6)) {
        assertParts("a[)] + b[;] // c")
        insert()
        assertFileContent("foo(a) + b; // c<caret>")
    }

    fun testTheTextAfterTheCaretStaysInTheFirstLine() = withItems(
        "if (<caret>) {", item("if (a) {\n  b(() => {\n  })", 0, 7)
    ) {
        assertParts("a[) {]\n  b(() => {\n  })")
        insert()
        assertFileContent("if (a) {\n  b(() => {\n  })<caret>")
    }

    fun testTheTextAfterTheCaretStaysInALaterLine() = withItems("foo(<caret>)", item("foo(\n  a\n)", 0, 5)) {
        assertParts("\n  a\n[)]")
        insert()
        assertFileContent("foo(\n  a\n)<caret>")
    }

    fun testTheTextOutsideOfTheRangeStays() = assertAccepted(
        "x = conso<caret>; // y", item("console", 4, 9), shown = "le", "x = console<caret>; // y"
    )

    fun testNoRange() = assertAccepted("foo(<caret>)", """{"insertText":"a, b"}""", shown = "a, b", "foo(a, b<caret>)")

    fun testTheTextBeforeTheCaretDiffers() = assertHidden("conole.<caret>", item("console.log()", 0, 7))

    fun testTheTextAfterTheCaretWouldBeRemoved() = assertHidden("foo(<caret>x)", item("foo(y)", 0, 6))

    fun testNothingNew() = assertHidden("foo(<caret>)", item("foo()", 0, 5))

    fun testTheCaretIsOutsideOfTheRange() = assertHidden("foo bar<caret>", item("foot", 0, 3))

    fun testOnlyTheFilterTextMatches() = assertHidden(
        "conole.<caret>", item("console.log()", 0, 7, ""","filterText":"conole.""""))

    fun testTheFilterTextDiffers() = assertHidden("con<caret>", item("console", 0, 3, ""","filterText":"log""""))

    fun testTheIndentationOfTheDocumentStays() = assertAccepted(
        "{\n\tre<caret>", item("    return x;\n}", 0, 3, line = 1), shown = "turn x;\n}", "{\n\treturn x;\n}<caret>"
    )

    fun testTheFilterTextHasNoIndentation() = assertAccepted(
        "\tre<caret>", item("\treturn x;", 0, 3, ""","filterText":"return x;""""),
        shown = "turn x;", "\treturn x;<caret>"
    )

    fun testTheRangeEndsBeforeItStarts() = assertHidden("foo<caret>", item("foot", 3, 0))

    fun testWindowsLineSeparators() = assertAccepted(
        "a<caret>", """{"insertText":" {\r\n}"}""", shown = " {\n}", "a {\n}<caret>"
    )

    fun testAnItemWhichIsNotValid() = assertHidden("foo<caret>", """{"insertText":"foot","range":{}}""")

    fun testOnlySpaces() = assertHidden("foo<caret>", """{"insertText":"  "}""")

    fun testNoItemCanBeShown() = withItems("con<caret>", item("log", 0, 3)) {
        assertInlineHidden()
    }

    fun testTheItemExtendsTheSelectedCompletion() {
        fillLookup("console", "constant")
        withItems("con<caret>", item("constantly", 0, 3), item("console.log()", 0, 3), call = {
            createLookup()
        }) {
            delay()
            assertInlineRender("sole.log()")
            nextVariant()
            assertInlineRender("sole.log()")
        }
    }

    fun testOnlyTheItemsWhichCanBeShownAreVariants() = withItems(
        "con<caret>", item("log", 0, 3), item("console", 0, 3), item("constant", 0, 3)
    ) {
        assertInlineRender("sole")
        nextVariant()
        assertInlineRender("stant")
        nextVariant()
        assertInlineRender("sole")
    }

    // Snippets (#2904)

    fun testASnippetStartsItsTemplate() = withItems("<caret>", snippet("log(§{1:value}, §{2:other})§0", 0, 0)) {
        assertInlineRender("log(value, other)")
        insert()
        assertText("log(value, other)", selected = "value")
        nextTabStop()
        assertText("log(value, other)", selected = "other")
        nextTabStop()
        assertFileContent("log(value, other)<caret>")
        assertNoTemplate()
    }

    fun testASnippetReplacesTheTextOfItsRange() = withItems(
        "x = lo<caret>g();", snippet("log(§{1:value})", 4, 9, command("snippet"))
    ) {
        assertInlineRender("g(value)")
        insert()
        assertEquals("[\"snippet\"]", executedCommand.get(30, TimeUnit.SECONDS).arguments.toString())
        assertText("x = log(value);", selected = "value")
        nextTabStop()
        assertFileContent("x = log(value)<caret>;")
        assertNoTemplate()
    }

    fun testASnippetAcceptedAfterTypingItsStart() = withItems("<caret>;", snippet("log(§{1:value})", 0, 0)) {
        typeChar('l')
        typeChar('o')
        delay()
        insert()
        assertText("log(value);", selected = "value")
    }

    fun testASnippetWithLinkedTabStopsAndAChoice() = withItems("<caret>", snippet("§{1|let,var|} a; §1", 0, 0)) {
        assertInlineRender("let a; let")
        insert()
        // The template starts once the insertion is over
        withTimeout(30.seconds) {
            while (withContext(Dispatchers.EDT) { myFixture.lookup } == null) {
                delay(20.milliseconds)
            }
        }
        assertText("let a; let", selected = "let")
        assertSameElements(myFixture.lookupElementStrings!!, "let", "var")
    }

    fun testASnippetWhichIsCutOff() = withItems("<caret>;", snippet("log(§{1:a}, §{2", 0, 0)) {
        assertInlineRender("log(a, \${2")
        insert()
        assertText("log(a, \${2;", selected = "a")
        nextTabStop()
        assertFileContent("log(a, \${2<caret>;")
    }

    fun testASnippetWithOneEmptyTabStop() = withItems("<caret>;", snippet("log(§1)", 0, 0)) {
        assertInlineRender("log()")
        insert()
        assertFileContent("log(<caret>);")
    }

    fun testASnippetWithoutTabStop() = assertAccepted(
        "<caret>;", snippet("a \\\\§ §TM_FILENAME", 0, 0),
        shown = "a \$ test.inline-item", "a \$ test.inline-item<caret>;"
    )

    fun testASnippetKeepsItsIndentation() = withItems("\t<caret>", snippet("  if (§{1:a}) {\\n      b\\n  }", 0, 1)) {
        insert()
        assertText("\tif (a) {\n      b\n  }", selected = "a")
    }

    fun testASnippetAcceptedAfterItsFirstWord() = withItems("x = <caret>();", snippet("log(§{1:value})", 4, 6)) {
        callAction(IdeActions.ACTION_INSERT_INLINE_COMPLETION_WORD)
        assertFileContent("x = log<caret>();")
        assertNoTemplate()
        insert()
        assertText("x = log(value);", selected = "value")
    }

    // Commands (#2905)

    fun testTheCommandRunsOnceTheItemIsInserted() = withItems(
        "con<caret>", item("console", 0, 3, command("first")), item("constant", 0, 3, command("second"))
    ) {
        nextVariant()
        assertFalse("The item is only shown", executedCommand.isDone)
        insert()
        assertFileContent("constant<caret>")
        val executed = executedCommand.get(30, TimeUnit.SECONDS)
        assertEquals(MockLanguageServer.SUPPORTED_COMMAND_ID, executed.command)
        assertEquals("[\"second\"]", executed.arguments.toString())
    }

    fun testTheCommandRunsAnActionOnceTheInsertionIsOver() {
        // An action can't show a completion popup or a dialog in the write action of the insertion
        val writing = CompletableFuture<Boolean>()
        val action = object : AnAction() {
            override fun actionPerformed(e: AnActionEvent) {
                writing.complete(ApplicationManager.getApplication().isWriteAccessAllowed)
            }
        }
        val actionId = "lsp4ij.test.inline-item"
        ActionManager.getInstance().registerAction(actionId, action)
        Disposer.register(testRootDisposable) { ActionManager.getInstance().unregisterAction(actionId) }
        withItems("con<caret>", item("console", 0, 3, ""","command":{"title":"","command":"$actionId"}""")) {
            insert()
            assertFalse(writing.get(30, TimeUnit.SECONDS))
        }
    }

    fun testTheCommandWaitsForTheWholeItem() = withItems(
        "<caret>", item("one two", 0, 0, command("whole"))
    ) {
        callAction(IdeActions.ACTION_INSERT_INLINE_COMPLETION_WORD)
        assertFileContent("one<caret>")
        assertFalse("Only a word is accepted", executedCommand.isDone)
        insert()
        assertFileContent("one two<caret>")
        assertEquals("[\"whole\"]", executedCommand.get(30, TimeUnit.SECONDS).arguments.toString())
    }

    private fun item(insertText: String, start: Int, end: Int, more: String = "", line: Int = 0) =
        """{"insertText":"${insertText.replace("\n", "\\n").replace("\t", "\\t")}",${range(line, start, end)}$more}"""

    private fun snippet(value: String, start: Int, end: Int, more: String = "") =
        """{"insertText":{"kind":"snippet","value":"${value.withDollars()}"},${range(0, start, end)}$more}"""

    /** Kotlin takes `$` for its own templates: `§` stands for it in the snippets. */
    private fun String.withDollars() = replace('§', '$')

    private fun range(line: Int, start: Int, end: Int) =
        """"range":{"start":{"line":$line,"character":$start},"end":{"line":$line,"character":$end}}"""

    private fun command(argument: String) =
        ""","command":{"title":"","command":"${MockLanguageServer.SUPPORTED_COMMAND_ID}","arguments":["$argument"]}"""

    private fun assertAccepted(text: String, item: String, shown: String, expected: String) = withItems(text, item) {
        assertInlineRender(shown)
        insert()
        assertFileContent(expected)
        assertNoTemplate()
    }

    /** Asserts that the given item isn't shown, but the one after it, which shows that the language server answered. */
    private fun assertHidden(text: String, item: String) = withItems(text, item, """{"insertText":"shown"}""") {
        assertInlineRender("shown")
        nextVariant()
        assertInlineRender("shown")
    }

    /** Asserts what is shown, with the text of the document which stays between it in brackets. */
    private suspend fun assertParts(expected: String) = assertEquals(expected, getVariant(0).elements.joinToString("") {
        if (it is InlineCompletionSkipTextElement) "[${it.text}]" else it.text
    })

    /** Calls inline completion in the given text, for which the language server has the given items. */
    private fun withItems(
        text: String,
        vararg items: String,
        call: suspend LSPInlineCompletionTestDSL.() -> Unit = { callInlineCompletion() },
        test: suspend LSPInlineCompletionTestDSL.() -> Unit
    ) {
        TemplateManagerImpl.setTemplateTesting(testRootDisposable)
        myFixture.configureByText("test.inline-item", text)
        testInlineCompletion(myFixture, """{"items":[${items.joinToString()}]}""", timeout = 60.seconds) {
            try {
                registerServer()
                awaitServer()
                call()
                delay()
                test()
            } finally {
                unregisterServer()
            }
        }
    }

    /** Asserts the text, and the tab stop of the running template which is selected. */
    private suspend fun assertText(expected: String, selected: String) = withContext(Dispatchers.EDT) {
        assertEquals(expected, readAction { myFixture.editor.document.text })
        assertNotNull(TemplateManagerImpl.getTemplateState(myFixture.editor))
        assertEquals(selected, myFixture.editor.selectionModel.selectedText)
    }

    private suspend fun assertNoTemplate() = withContext(Dispatchers.EDT) {
        assertNull(TemplateManagerImpl.getTemplateState(myFixture.editor))
    }

    private suspend fun nextTabStop() = withContext(Dispatchers.EDT) {
        assertNotNull(TemplateManagerImpl.getTemplateState(myFixture.editor)).nextTab()
    }
}
