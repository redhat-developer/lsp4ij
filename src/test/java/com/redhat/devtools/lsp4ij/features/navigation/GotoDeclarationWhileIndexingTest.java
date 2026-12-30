/*******************************************************************************
 * Copyright (c) 2026 Red Hat Inc. and others.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v. 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0, or the Apache License, Version 2.0
 * which is available at https://www.apache.org/licenses/LICENSE-2.0.
 *
 * SPDX-License-Identifier: EPL-2.0 OR Apache-2.0
 *
 * Contributors:
 *     Red Hat Inc. - initial API and implementation
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.features.navigation;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.testFramework.DumbModeTestUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.mock.MockTextDocumentService;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.LocationLink;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Go To Declaration asks the language server also while IntelliJ indexes (#867).
 */
public class GotoDeclarationWhileIndexingTest extends LSPCodeInsightFixtureTestCase {

    public GotoDeclarationWhileIndexingTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset();
        MockLanguageServer.INSTANCE.setTextDocumentService(new MockTextDocumentService(
                CompletableFuture::completedFuture) {
            @Override
            public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> definition(
                    DefinitionParams params) {
                return CompletableFuture.completedFuture(Either.forLeft(List.of(new Location(
                        params.getTextDocument().getUri(), new Range(new Position(0, 4), new Position(0, 9))))));
            }
        });
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            MockLanguageServer.reset();
        }
    }

    public void testTheCaretGoesToTheDeclaration() {
        var file = myFixture.configureByText("test.foo", "def thing\nuse th<caret>ing");
        assertOneElement(awaitLanguageServers(file));

        DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(),
                () -> myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION));

        assertEquals(4, myFixture.getCaretOffset());
    }
}
