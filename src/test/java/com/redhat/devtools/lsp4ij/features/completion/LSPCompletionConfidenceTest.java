/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.completion;

import com.intellij.codeInsight.completion.CompletionConfidence;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.intellij.util.ThreeState;

/**
 * {@link LSPCompletionConfidence} never skips the completion popup, as IntelliJ asks it: with the editor. A plugin
 * registers it for its languages, as Quarkus Tools does for Qute, so that the language server's completion shows as
 * soon as the user types.
 */
public class LSPCompletionConfidenceTest extends BasePlatformTestCase {

    public void testTheCompletionPopupIsNeverSkipped() {
        var file = myFixture.configureByText("confidence.txt", "text");
        var element = file.findElementAt(0);
        assertNotNull(element);

        CompletionConfidence confidence = new LSPCompletionConfidence();

        assertEquals(ThreeState.NO, confidence.shouldSkipAutopopup(myFixture.getEditor(), element, file, 0));
    }
}
