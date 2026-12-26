/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;
import org.eclipse.lsp4j.CompletionItem;
import org.eclipse.lsp4j.CompletionList;
import org.eclipse.lsp4j.InsertTextFormat;

import java.util.List;

/**
 * The caret goes to the final tab stop of a completion snippet, {@code $0}, once Tab went through the others: LSP
 * specifies that a snippet without one has it at its end (#2907).
 */
public class SnippetEndCompletionTest extends LSPCompletionFixtureTestCase {

    public SnippetEndCompletionTest() {
        super("*.snippet-test");
    }

    public void testAPlaceholder() {
        assertEnd("log(${1:value})", 1, "log(value)<caret>;");
    }

    public void testLinkedTabStops() {
        assertEnd("${1:a} = ${2:b} + $1", 2, "a = b + a<caret>;");
    }

    public void testOnlyAVariable() {
        assertEnd("a $TM_FILENAME", 0, "a test.snippet-test<caret>;");
    }

    public void testAVariableBeforeText() {
        assertEnd("a $TM_FILENAME b", 0, "a test.snippet-test b<caret>;");
    }

    public void testAVariableWithoutAValue() {
        assertEnd("a $TM_CURRENT_WORD b", 0, "a  b<caret>;");
    }

    public void testNoVariable() {
        assertEnd("a b", 0, "a b<caret>;");
    }

    public void testAnEmptyTabStop() {
        // The caret only moves to the one tab stop which has no value
        assertEnd("log($1)", 0, "log(<caret>);");
    }

    public void testAFinalTabStop() {
        assertEnd("log(${1:value}, $0)", 1, "log(value, <caret>);");
    }

    public void testAFinalTabStopWithAPlaceholder() {
        assertEnd("${1:a} ${0:b} c", 2, "a b<caret> c;");
    }

    /**
     * Accepts a completion item with the given snippet, presses Tab at each of its tab stops, and checks the caret.
     */
    private void assertEnd(String snippet, int tabStops, String expected) {
        TemplateManagerImpl.setTemplateTesting(getTestRootDisposable());
        var item = new CompletionItem("block");
        item.setInsertText(snippet);
        item.setInsertTextFormat(InsertTextFormat.Snippet);
        var other = new CompletionItem("blockOther");
        assertCompletion("test.snippet-test", "blo<caret>;",
                new CompletionList(false, List.of(item, other)), "block", "blockOther");
        myFixture.getLookup().setCurrentItem(myFixture.getLookupElements()[0]);
        myFixture.finishLookup('\n');
        for (int tabStop = 0; tabStop < tabStops; tabStop++) {
            var template = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
            assertNotNull("The template ended at tab stop " + tabStop, template);
            template.nextTab();
        }
        assertNull("The template ends", TemplateManagerImpl.getTemplateState(myFixture.getEditor()));
        myFixture.checkResult(expected);
    }
}
