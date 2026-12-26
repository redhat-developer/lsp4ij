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

import com.intellij.codeInsight.inline.completion.DefaultInlineCompletionInsertHandler
import com.intellij.codeInsight.inline.completion.InlineCompletionInsertEnvironment
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionElement
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionGrayTextElement
import com.intellij.codeInsight.inline.completion.elements.InlineCompletionSkipTextElement
import com.intellij.codeInsight.inline.completion.suggestion.InlineCompletionVariant
import com.intellij.codeInsight.template.Template
import com.intellij.codeInsight.template.TemplateManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiFile
import com.redhat.devtools.lsp4ij.LSPIJUtils
import com.redhat.devtools.lsp4ij.LanguageServerItem
import com.redhat.devtools.lsp4ij.commands.CommandExecutor
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext
import com.redhat.devtools.lsp4ij.features.completion.SnippetTemplateFactory
import kotlinx.coroutines.flow.asFlow
import org.eclipse.lsp4j.Command
import org.eclipse.lsp4j.InlineCompletionItem
import org.eclipse.lsp4j.Range
import org.eclipse.lsp4j.SelectedCompletionInfo

/**
 * An inline completion item as the editor shows it at the caret, and what accepting it does besides inserting its text:
 * it starts the live template of a snippet, and runs the command of the item.
 */
internal class LSPInlineCompletionProposal private constructor(
    /** What the editor shows: the new text, and between it the text after the caret which the item keeps. */
    private val elements: List<InlineCompletionElement>,
    /** The text of the item, all of which is in the document once the item is accepted. */
    private val text: String,
    /** The live template of a snippet. */
    private val template: Template?,
    private val command: Command?,
    private val languageServer: LanguageServerItem
) {

    /** Returns the variant which shows this item, and gives it to [InsertHandler] once it is accepted. */
    fun toVariant(): InlineCompletionVariant {
        val data = UserDataHolderBase()
        data.putUserData(PROPOSAL, this)
        return InlineCompletionVariant.build(data, elements.asFlow())
    }

    private fun afterInsertion(environment: InlineCompletionInsertEnvironment) {
        val editor = environment.editor
        val project = editor.project ?: return
        if (template != null) {
            // The inserted range ends with the item, and starts after what was typed of it before it was accepted
            val end = environment.insertedRange.endOffset
            val range = TextRange(end - text.length, end)
            if (startsWithChoice(template)) {
                // IntelliJ hides the popup of the lookup once this returns, and would hide the one of the choice
                invokeLater(editor, project) {
                    WriteCommandAction.runWriteCommandAction(project) {
                        startTemplate(template, range, editor, project)
                    }
                }
            } else {
                startTemplate(template, range, editor, project)
            }
        }
        if (command != null) {
            // Not in the write action of the insertion: an action of the client can't open a popup or a dialog there
            invokeLater(editor, project) {
                CommandExecutor.executeCommand(
                    LSPCommandContext(
                        command, environment.file, LSPCommandContext.ExecutedBy.COMPLETION, editor, languageServer
                    )
                )
            }
        }
    }

    private fun invokeLater(editor: Editor, project: Project, action: Runnable) {
        ApplicationManager.getApplication().invokeLater(action) { editor.isDisposed || project.isDisposed }
    }

    private fun startsWithChoice(template: Template): Boolean {
        val choices = template.variables.firstOrNull()?.expression?.calculateLookupItems(null)
        return choices != null && choices.size > 1
    }

    /** Starts the given template in place of the text of the snippet, as for a completion item which is a snippet. */
    private fun startTemplate(template: Template, range: TextRange, editor: Editor, project: Project) {
        val document = editor.document
        val moveToFirstTabStop = SnippetTemplateFactory.shouldMoveToFirstTabStop(template)
        if ((!moveToFirstTabStop && !SnippetTemplateFactory.shouldStartTemplate(template)) ||
            range.startOffset < 0 || range.endOffset > document.textLength || document.getText(range) != text
        ) {
            // No tab stop to go to, or not the text of the snippet: the inserted text stays as it is
            return
        }
        // The template inserts the values of its variables itself
        document.replaceString(range.startOffset, range.endOffset, template.templateText)
        if (moveToFirstTabStop) {
            editor.caretModel.moveToOffset(range.startOffset + template.getSegmentOffset(0))
        } else {
            editor.caretModel.moveToOffset(range.startOffset)
            TemplateManager.getInstance(project).startTemplate(editor, template)
        }
    }

    /** Finishes the insertion of an accepted item. */
    object InsertHandler : DefaultInlineCompletionInsertHandler() {

        override fun afterInsertion(
            environment: InlineCompletionInsertEnvironment,
            elements: List<InlineCompletionElement>
        ) {
            // Removes the text after the caret which the inserted text has too
            super.afterInsertion(environment, elements)
            environment.getUserData(PROPOSAL)?.afterInsertion(environment)
        }
    }

    companion object {

        private val PROPOSAL = Key.create<LSPInlineCompletionProposal>("lsp4ij.inlineCompletion.proposal")

        /**
         * Returns the given item as the editor can show it at the caret, or null if it can't.
         *
         * As LSP specifies, an item is shown if the text which it replaces starts its filter text, or else its insert
         * text. As VS Code does, this holds for the text before the caret; the insert text must have the characters of
         * the text after the caret too, in their order, as `foo(a, b)` has the `)` of `foo(|)`: only new text can be
         * shown at the caret, not a removal.
         *
         * To call in a read action.
         *
         * @param item           the item.
         * @param languageServer the language server which gave the item.
         * @param file           the file.
         * @param document       the document of the file.
         * @param offset         the offset of the caret.
         * @param selected       the item which the completion popup selects, which the item must extend, if any.
         */
        fun create(
            item: InlineCompletionItem,
            languageServer: LanguageServerItem,
            file: PsiFile,
            document: Document,
            offset: Int,
            selected: SelectedCompletionInfo?
        ): LSPInlineCompletionProposal? {
            val position = LSPIJUtils.toPosition(offset, document)
            val range = item.range ?: Range(position, position)
            val startOffset = LSPIJUtils.toOffset(range.start, document)
            val endOffset = LSPIJUtils.toOffset(range.end, document)
            if (offset !in startOffset..endOffset) {
                return null
            }
            val before = document.getText(TextRange(startOffset, offset))
            val after = document.getText(TextRange(offset, endOffset))

            var insertText = InsertText.create(item, range, document, file) ?: return null
            if (insertText.text.isBlank()) {
                // Nothing to see
                return null
            }
            if (selected != null && (item.range != selected.range || !insertText.text.startsWith(selected.text))) {
                return null
            }

            // The language server can indent the line differently, as with spaces rather than a tab: the indentation of
            // the document stays
            val indentation = getIndentation(before, startOffset, document)
            val indented = before.substring(indentation.length)
            val filterText = item.filterText?.ifEmpty { null }
            if (filterText != null && !filterText.startsWith(before) &&
                (indentation.isEmpty() || !filterText.trimStart(*INDENTATION).startsWith(indented))
            ) {
                return null
            }
            var typed = before
            if (!insertText.text.startsWith(before)) {
                if (indentation.isEmpty()) {
                    return null
                }
                typed = indented
                insertText = insertText.withoutIndentation(range, document, file)
                if (!insertText.text.startsWith(typed)) {
                    return null
                }
            }
            val elements = getElements(insertText.text.substring(typed.length), after)
            if (elements == null || elements.none { it is InlineCompletionGrayTextElement }) {
                return null
            }
            return LSPInlineCompletionProposal(
                elements, insertText.text, insertText.template, item.command, languageServer
            )
        }

        private val INDENTATION = charArrayOf(' ', '\t')

        /** Returns the indentation which the given text starts with, if nothing else is before it in its line. */
        private fun getIndentation(text: String, startOffset: Int, document: Document): String {
            val lineStart = document.getLineStartOffset(document.getLineNumber(startOffset))
            return if (document.getText(TextRange(lineStart, startOffset)).isBlank())
                text.takeWhile { it in INDENTATION }
            else ""
        }

        /**
         * Returns the given new text as gray text around the characters of the text after the caret, which stay where
         * they are; or null if the new text doesn't have them all, in their order.
         */
        private fun getElements(newText: String, after: String): List<InlineCompletionElement>? {
            // In its first line if it can, as the text after the caret is in the line of the caret
            val kept = findKept(newText.substringBefore('\n'), after) ?: findKept(newText, after) ?: return null
            return buildList {
                var start = 0
                for (end in 1..newText.length) {
                    if (end == newText.length || (end in kept) != (start in kept)) {
                        val part = newText.substring(start, end)
                        add(
                            if (start in kept) InlineCompletionSkipTextElement(part)
                            else InlineCompletionGrayTextElement(part)
                        )
                        start = end
                    }
                }
            }
        }

        /**
         * Returns the indexes in the given new text of the characters of the text after the caret, or null if it
         * doesn't have them all, in their order. From the end, as the text after the caret mostly closes the new text.
         */
        private fun findKept(newText: String, after: String): Set<Int>? {
            val kept = HashSet<Int>()
            var end = newText.length
            for (char in after.reversed()) {
                end = newText.lastIndexOf(char, end - 1)
                if (end == -1) {
                    return null
                }
                kept.add(end)
            }
            return kept
        }
    }

    /** The insert text of an item, with the template of a snippet. */
    private class InsertText(private val source: String, val text: String, val template: Template?) {

        /** Returns this insert text without the indentation of its first line. */
        fun withoutIndentation(range: Range, document: Document, file: PsiFile): InsertText {
            val source = source.trimStart(*INDENTATION)
            return if (template != null) ofSnippet(source, range, document, file) else InsertText(source, source, null)
        }

        companion object {

            fun create(item: InlineCompletionItem, range: Range, document: Document, file: PsiFile): InsertText? {
                val insertText = item.insertText ?: return null
                // The text of a document has no \r
                val source = StringUtil.convertLineSeparators(insertText.map({ it }, { it.value }) ?: return null)
                return if (insertText.isLeft) InsertText(source, source, null)
                else ofSnippet(source, range, document, file)
            }

            private fun ofSnippet(snippet: String, range: Range, document: Document, file: PsiFile): InsertText {
                val template = SnippetTemplateFactory.createTemplate(
                    snippet,
                    file.project,
                    { SnippetTemplateFactory.getVariableValue(it, range, document, file) },
                    null,
                    true
                )
                // LSP has no insert text mode for an inline completion, whose text is inserted as it is
                template.setToIndent(false)
                template.setToReformat(false)
                return InsertText(snippet, getText(template), template)
            }

            /** Returns the text of the given template with the values of its variables, which its own text lacks. */
            private fun getText(template: Template): String {
                val values = template.variables.associate {
                    it.name to it.expression.calculateResult(null)?.toString().orEmpty()
                }
                return buildString {
                    append(template.templateText)
                    for (segment in template.segmentsCount - 1 downTo 0) {
                        insert(template.getSegmentOffset(segment), values[template.getSegmentName(segment)].orEmpty())
                    }
                }
            }
        }
    }
}
