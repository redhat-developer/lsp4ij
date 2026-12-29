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

import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.InsertTextFormat;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

import java.util.List;

/**
 * The variables of a completion snippet which are about its line have the line of the caret when the item has no text
 * edit, as with one (#2940).
 */
public class SnippetLineVariableCompletionTest extends LSPCompletionFixtureTestCase {

    public SnippetLineVariableCompletionTest() {
        super("*.snippet-test");
    }

    public void testLineNumber() {
        assertInserted("line $TM_LINE_NUMBER", "first\nline 2;");
    }

    public void testLineIndex() {
        assertInserted("line $TM_LINE_INDEX", "first\nline 1;");
    }

    public void testCurrentLine() {
        assertInserted("[$TM_CURRENT_LINE]", "first\n[blo;];");
    }

    public void testSelectedTextWithoutATextEdit() {
        assertInserted("[$TM_SELECTED_TEXT]", false, "first\n[];");
    }

    private void assertInserted(String snippet, String expected) {
        assertInserted(snippet, false, expected);
        assertInserted(snippet, true, expected);
    }

    private void assertInserted(String snippet, boolean withTextEdit, String expected) {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        var item = new CompletionItem("block");
        item.setInsertTextFormat(InsertTextFormat.Snippet);
        if (withTextEdit) {
            item.setTextEdit(Either.forLeft(new TextEdit(new Range(new Position(1, 0), new Position(1, 3)), snippet)));
        } else {
            item.setInsertText(snippet);
        }
        assertCompletion("test.snippet-test", "first\nblo<caret>;",
                new CompletionList(false, List.of(item, new CompletionItem("blockOther"))), "block", "blockOther");
        myFixture.getLookup().setCurrentItem(myFixture.getLookupElements()[0]);
        myFixture.finishLookup('\n');
        assertEquals(withTextEdit ? "with a text edit" : "without a text edit",
                expected, myFixture.getEditor().getDocument().getText());
    }
}
