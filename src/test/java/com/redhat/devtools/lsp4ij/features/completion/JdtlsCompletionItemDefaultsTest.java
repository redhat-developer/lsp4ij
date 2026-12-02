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

import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.redhat.devtools.lsp4ij.fixtures.LSPCompletionFixtureTestCase;

import java.util.Arrays;

/**
 * The completion that jdtls 1.64 answers after {@code text.} once LSP4IJ announces the item defaults
 * {@code insertTextFormat}, {@code insertTextMode} and {@code data}, and the deprecated tag (#2242). jdtls then sends the
 * snippet format of its items once, as the list's default, instead of in each item, and tags a deprecated method
 * instead of marking it deprecated. Recorded from jdtls, with its positions moved to a document of one line.
 */
public class JdtlsCompletionItemDefaultsTest extends LSPCompletionFixtureTestCase {

    private static final String TEST_FILE_NAME = "Main.java";

    // language=json
    private static final String JDTLS_COMPLETION_JSON = """
            {
              "isIncomplete": true,
              "items": [
                {
                  "label": "concat",
                  "labelDetails": {
                    "detail": "(String str)",
                    "description": "String"
                  },
                  "kind": 2,
                  "detail": "String.concat(String str) : String",
                  "sortText": "999999035",
                  "filterText": "concat(String str) : String",
                  "insertText": "concat",
                  "textEditText": "concat(${1:str})",
                  "command": {
                    "title": "",
                    "command": "java.completion.onDidSelect",
                    "arguments": [
                      "0",
                      "8"
                    ]
                  },
                  "data": {
                    "pid": "8",
                    "rid": "0"
                  }
                },
                {
                  "label": "getBytes",
                  "labelDetails": {
                    "detail": "(int srcBegin, int srcEnd, byte[] dst, int dstBegin)",
                    "description": "void"
                  },
                  "kind": 2,
                  "tags": [
                    1
                  ],
                  "detail": "String.getBytes(int srcBegin, int srcEnd, byte[] dst, int dstBegin) : void",
                  "sortText": "999999035",
                  "filterText": "getBytes(int srcBegin, int srcEnd, byte[] dst, int dstBegin) : void",
                  "insertText": "getBytes",
                  "textEditText": "getBytes(${1:srcBegin}, ${2:srcEnd}, ${3:dst}, ${4:dstBegin});",
                  "command": {
                    "title": "",
                    "command": "java.completion.onDidSelect",
                    "arguments": [
                      "0",
                      "20"
                    ]
                  },
                  "data": {
                    "pid": "20",
                    "rid": "0"
                  }
                },
                {
                  "label": "cast",
                  "labelDetails": {
                    "description": "Casts the expression to a new type"
                  },
                  "kind": 15,
                  "sortText": "999999999",
                  "filterText": "text.cast",
                  "textEdit": {
                    "range": {
                      "start": {
                        "line": 0,
                        "character": 0
                      },
                      "end": {
                        "line": 0,
                        "character": 5
                      }
                    },
                    "newText": "((${1})text)${0}"
                  },
                  "command": {
                    "title": "",
                    "command": "java.completion.onDidSelect",
                    "arguments": [
                      "2",
                      "0"
                    ]
                  },
                  "data": {
                    "rid": "2",
                    "pid": "0"
                  }
                }
              ],
              "itemDefaults": {
                "editRange": {
                  "insert": {
                    "start": {
                      "line": 0,
                      "character": 5
                    },
                    "end": {
                      "line": 0,
                      "character": 5
                    }
                  },
                  "replace": {
                    "start": {
                      "line": 0,
                      "character": 5
                    },
                    "end": {
                      "line": 0,
                      "character": 5
                    }
                  }
                },
                "insertTextFormat": 2,
                "data": {
                  "completionKinds": [
                    2,
                    6
                  ]
                }
              }
            }""";

    public JdtlsCompletionItemDefaultsTest() {
        super("*.java");
    }

    public void testAMethodWhoseSnippetFormatIsTheListsDefaultInsertsItsSnippet() {
        assertCompletion(TEST_FILE_NAME, "text.<caret>", JDTLS_COMPLETION_JSON, "concat", "getBytes", "cast");
        // Without the default format, the item's text would be inserted as it is: text.concat(${1:str})
        assertApplyCompletionItem(0, "text.concat(str)");
    }

    public void testAPostfixTemplateWhoseSnippetFormatIsTheListsDefaultInsertsItsSnippet() {
        assertCompletion(TEST_FILE_NAME, "text.<caret>", JDTLS_COMPLETION_JSON, "concat", "getBytes", "cast");
        // Without the default format: ((${1})text)${0}
        assertApplyCompletionItem(2, "(()text)");
    }

    public void testAMethodWithTheDeprecatedTagIsStruckOut() {
        assertCompletion(TEST_FILE_NAME, "text.<caret>", JDTLS_COMPLETION_JSON, "concat", "getBytes", "cast");
        var struckOut = Arrays.stream(myFixture.getLookupElements())
                .filter(element -> LookupElementPresentation.renderElement(element).isStrikeout())
                .map(element -> element.getLookupString())
                .toList();
        assertEquals("only the getBytes that jdtls tags deprecated is struck out", java.util.List.of("getBytes"), struckOut);
    }
}
