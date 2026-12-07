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
package com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider;

import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * The semantic tokens that a file view provider keeps, one entry per token by its start offset (#2347), with the longer
 * tokens that a later token at their start replaced.
 */
public class LSPSemanticTokensStorageTest extends BasePlatformTestCase {

    public void testOverlappingTokensAddedAgainAreKeptOnce() {
        var file = myFixture.configureByText("test.txt", "aaaaaaa bbb");
        var tokens = new LSPSemanticTokensFileViewProviderHelper.SemanticTokens(new ConcurrentSkipListMap<>(),
                new ConcurrentHashMap<>(), new AtomicInteger(), new AtomicReference<>());

        // A token over "aaaaaaa", and a shorter one at its start, as each highlighting pass adds them for a file view
        // provider which overrides addSemanticToken (#2446)
        for (int pass = 0; pass < 3; pass++) {
            tokens.add(new LSPSemanticToken(file, new TextRange(0, 7), "variable", null));
            tokens.add(new LSPSemanticToken(file, new TextRange(0, 3), "function", null));
        }

        assertEquals("the longer token is kept once", 1, tokens.longer().get(0).size());
        assertEquals(new TextRange(0, 3), tokens.at(1).getTextRange());
        assertEquals(new TextRange(0, 7), tokens.at(5).getTextRange());
        assertNull(tokens.at(7));
    }
}
