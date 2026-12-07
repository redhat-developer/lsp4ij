/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;

/**
 * Tests of {@link LSPCodeActionFeature#getFamilyName(CodeAction)}.
 */
public class LSPCodeActionFamilyNameTest extends BasePlatformTestCase {

    public void testRefactorMove() {
        assertEquals("Move", getFamilyName(CodeActionKind.RefactorMove));
    }

    public void testSubKindHasTheFamilyNameOfItsNearestKnownParent() {
        assertEquals("Move", getFamilyName("refactor.move.newFile"));
        assertEquals("Extract", getFamilyName("refactor.extract.function"));
        assertEquals("Rewrite", getFamilyName("refactor.rewrite.arrow.braces"));
        assertEquals("Fix All", getFamilyName("source.fixAll.eslint"));
        assertEquals("Refactor", getFamilyName("refactor.foo"));
    }

    public void testUnknownKindIsEmpty() {
        assertEquals("Empty", getFamilyName("foo.bar"));
        // Only a whole segment makes a kind the parent of another one
        assertEquals("Empty", getFamilyName("refactorX"));
        assertEquals("Empty", getFamilyName(""));
        assertEquals("Empty", getFamilyName(null));
    }

    private static String getFamilyName(String kind) {
        var codeAction = new CodeAction();
        codeAction.setKind(kind);
        return new LSPCodeActionFeature().getFamilyName(codeAction);
    }
}
