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
package com.redhat.devtools.lsp4ij.features.selectionRange;

import com.google.gson.reflect.TypeToken;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPSelectionRangeFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.SelectionRange;

import java.util.List;

/**
 * Metals gives, for a keyword such as {@code def}, the enclosing definition as the smallest selection range: a
 * double-click, or the first Extend Selection, selects the keyword, as in VS Code, and the next ones the ranges of the
 * language server (#1179).
 */
public class ScalaSelectionRangeTest extends LSPSelectionRangeFixtureTestCase {

    public ScalaSelectionRangeTest() {
        super("*.scala");
    }

    private static final String TEXT = """
            object Demo:
              def greet(name: String): String = "Hello, " + name
            """;

    // As Metals answers for the keyword def: the definition, then the object
    private static final String RANGES = """
            [
              {
                "range": {
                  "start": { "line": 1, "character": 2 },
                  "end": { "line": 1, "character": 52 }
                },
                "parent": {
                  "range": {
                    "start": { "line": 0, "character": 0 },
                    "end": { "line": 1, "character": 52 }
                  }
                }
              }
            ]
            """;

    public void testADoubleClickOnAKeywordSelectsTheKeyword() {
        List<SelectionRange> ranges = JSONUtils.getLsp4jGson().fromJson(RANGES, new TypeToken<List<SelectionRange>>() {
        }.getType());
        MockLanguageServer.INSTANCE.setSelectionRanges(ranges);
        var file = myFixture.configureByText("Demo.scala", TEXT);
        var editor = myFixture.getEditor();
        editor.getCaretModel().moveToOffset(TEXT.indexOf("def greet") + 1);
        awaitLanguageServers(file);

        // What a double-click in the editor runs
        editor.getCaretModel().getCurrentCaret().selectWordAtCaret(false);

        assertEquals("def", editor.getSelectionModel().getSelectedText());
    }

    public void testExtendSelectionOnAKeywordSelectsTheKeywordBeforeItsDefinition() {
        assertSelectionRanges("Demo.scala", TEXT, "def greet", RANGES,
                "def",
                "def greet(name: String): String = \"Hello, \" + name",
                "  def greet(name: String): String = \"Hello, \" + name\n",
                // The object without its line end doesn't contain the line of the definition, which is selected whole
                "object Demo:\n  def greet(name: String): String = \"Hello, \" + name\n"
        );
    }
}
