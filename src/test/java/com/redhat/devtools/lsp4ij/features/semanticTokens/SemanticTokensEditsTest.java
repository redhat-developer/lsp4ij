/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.semanticTokens;

import org.eclipse.lsp4j.SemanticTokensEdit;
import org.junit.Test;

import java.util.List;

import static com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokensSupport.applyEdits;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * The edits of a <code>textDocument/semanticTokens/full/delta</code> answer, applied to the semantic tokens they are the
 * edits of.
 */
public class SemanticTokensEditsTest {

    // Two tokens
    private static final List<Integer> DATA = List.of(
            0, 0, 3, 0, 0,
            1, 0, 3, 1, 0);

    @Test
    public void anInsertAddsTokens() {
        assertEquals(List.of(
                        0, 0, 3, 0, 0,
                        0, 4, 3, 1, 0,
                        1, 0, 3, 1, 0),
                applyEdits(DATA, List.of(new SemanticTokensEdit(5, 0, List.of(0, 4, 3, 1, 0)))));
    }

    @Test
    public void aDeleteRemovesTokens() {
        assertEquals(List.of(1, 0, 3, 1, 0), applyEdits(DATA, List.of(new SemanticTokensEdit(0, 5, null))));
    }

    @Test
    public void aReplaceChangesTokens() {
        // The second token becomes a function
        assertEquals(List.of(
                        0, 0, 3, 0, 0,
                        1, 0, 3, 0, 0),
                applyEdits(DATA, List.of(new SemanticTokensEdit(8, 1, List.of(0)))));
    }

    @Test
    public void theStartsOfSeveralEditsAreIndexesInThePreviousTokens() {
        // As in VS Code: each start is an index in the previous tokens, whatever the edits before it insert or delete,
        // and the edits apply in the order of their starts, not in the order of the answer
        assertEquals(List.of(
                        0, 0, 3, 0, 0,
                        0, 4, 3, 1, 0,
                        1, 0, 3, 0, 0),
                applyEdits(DATA, List.of(
                        new SemanticTokensEdit(8, 1, List.of(0)),
                        new SemanticTokensEdit(5, 0, List.of(0, 4, 3, 1, 0)))));
    }

    @Test
    public void anInsertAtTheEndAddsTokens() {
        assertEquals(List.of(
                        0, 0, 3, 0, 0,
                        1, 0, 3, 1, 0,
                        1, 0, 2, 0, 0),
                applyEdits(DATA, List.of(new SemanticTokensEdit(10, 0, List.of(1, 0, 2, 0, 0)))));
    }

    @Test
    public void noEditsKeepTheTokens() {
        assertSame(DATA, applyEdits(DATA, List.of()));
        assertSame(DATA, applyEdits(DATA, null));
    }

    @Test
    public void anEditPastTheEndDoesNotFit() {
        assertNull(applyEdits(DATA, List.of(new SemanticTokensEdit(11, 0, List.of(1, 0, 2, 0, 0)))));
        assertNull(applyEdits(DATA, List.of(new SemanticTokensEdit(8, 5, List.of(0)))));
    }

    @Test
    public void aDeleteCountThatOverflowsDoesNotFit() {
        // 1 + Integer.MAX_VALUE overflows to a negative end
        assertNull(applyEdits(DATA, List.of(new SemanticTokensEdit(1, Integer.MAX_VALUE, null))));
        assertNull(applyEdits(DATA, List.of(new SemanticTokensEdit(0, -1, null))));
    }

    @Test
    public void overlappingEditsDoNotFit() {
        assertNull(applyEdits(DATA, List.of(
                new SemanticTokensEdit(0, 5, null),
                new SemanticTokensEdit(3, 1, List.of(1)))));
    }

    @Test
    public void editsThatLeaveAPartOfATokenDoNotFit() {
        assertNull(applyEdits(DATA, List.of(new SemanticTokensEdit(0, 3, null))));
    }
}
