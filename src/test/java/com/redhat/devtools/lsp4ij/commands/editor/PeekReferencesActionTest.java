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
package com.redhat.devtools.lsp4ij.commands.editor;

import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.commands.CommandExecutor;
import com.redhat.devtools.lsp4ij.commands.LSPCommandContext;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The {@code roslyn.client.peekReferences} command of the code lenses of the C# Language Server (Roslyn), which gives
 * the URI and the position of the symbol but not its references, shows the references which the language servers of
 * the file give at that position (#2779).
 */
public class PeekReferencesActionTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "class Foo\nnew Foo()";
    // The class Foo, where the code lens of its reference count is
    private static final Position FOO = new Position(0, 6);
    // Its reference, the Foo of new Foo()
    private static final Range REFERENCE = new Range(new Position(1, 4), new Position(1, 7));
    private static final int REFERENCE_OFFSET = TEXT.indexOf("Foo()");

    public PeekReferencesActionTest() {
        super("*.foo");
    }

    public void testTheReferencesAtThePositionOfTheCommandAreShown() throws Exception {
        MockLanguageServer.reset();
        PsiFile file = myFixture.configureByText("main.foo", TEXT);
        String uri = LSPIJUtils.toUriAsString(file);
        var languageServers = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS);
        assertEquals(1, languageServers.size());
        MockLanguageServer.INSTANCE.getTextDocumentService().setMockReferences(new Location(uri, REFERENCE));
        assertEquals("the caret is elsewhere", 0, myFixture.getCaretOffset());
        // As Roslyn's codeLens/resolve gives it, which LSP4J reads as JSON
        var command = new Command("1 reference", "roslyn.client.peekReferences",
                List.of(new JsonPrimitive(uri), JsonParser.parseString("{\"line\": 0, \"character\": 6}")));
        var context = new LSPCommandContext(command, myFixture.getProject())
                .setPsiFile(file)
                .setEditor(myFixture.getEditor())
                .setPreferredLanguageServer(languageServers.get(0))
                .setShowNotificationError(false);

        assertTrue("the command runs an action", CommandExecutor.executeCommand(context).exists());

        // The one reference is opened, as LSP Reference(s) opens it
        PlatformTestUtil.waitWithEventsDispatching("the reference is shown",
                () -> myFixture.getEditor().getCaretModel().getOffset() == REFERENCE_OFFSET, 10);
        var requests = MockLanguageServer.INSTANCE.getTextDocumentService().getReferenceRequests();
        assertEquals(1, requests.size());
        assertEquals("the references at the position of the command, not at the caret", FOO,
                requests.get(0).getPosition());
        assertEquals(uri, requests.get(0).getTextDocument().getUri());
    }
}
