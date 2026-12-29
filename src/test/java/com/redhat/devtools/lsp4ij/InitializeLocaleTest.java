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
package com.redhat.devtools.lsp4ij;

import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;

import java.util.concurrent.TimeUnit;

/**
 * LSP4IJ sends the language of the IDE in the {@code locale} of {@code initialize}, so that a language server can give
 * its messages in it (#2948).
 */
public class InitializeLocaleTest extends LSPCodeInsightFixtureTestCase {

    public InitializeLocaleTest() {
        super("*.foo");
    }

    public void testTheLanguageServerGetsTheLanguageOfTheIDE() throws Exception {
        MockLanguageServer.reset();
        var file = myFixture.configureByText("test.foo", "foo");
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        // English, as no language pack is installed, whatever the language of the operating system
        assertEquals("en", MockLanguageServer.INSTANCE.getInitializeParams().getLocale());
    }
}
