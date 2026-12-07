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

import com.intellij.openapi.command.undo.UndoManager;
import com.intellij.openapi.fileEditor.TextEditor;
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.ui.UIUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.ApplyWorkspaceEditParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * The undo command of an edit which a language server applies with {@code workspace/applyEdit} is named with the label
 * of the edit, which LSP meant for the undo stack, or, without one, with the language server, rather than "Undefined".
 */
public class WorkspaceEditUndoNameTest extends LSPCodeInsightFixtureTestCase {

    public WorkspaceEditUndoNameTest() {
        super("*.foo");
    }

    public void testTheUndoOfAnEditIsNamedWithItsLabel() throws Exception {
        apply("Organize Imports");

        assertEquals("Undo Organize Imports", undoName());
    }

    public void testTheUndoOfAnEditWithoutALabelIsNamedWithTheLanguageServer() throws Exception {
        String server = apply(null);

        assertEquals("Undo " + LanguageServerBundle.message("lsp.workspace.edit.undo.name", server), undoName());
    }

    public void testTheUndoOfAnEditWithABlankLabelIsNamedWithTheLanguageServer() throws Exception {
        String server = apply("  ");

        assertEquals("Undo " + LanguageServerBundle.message("lsp.workspace.edit.undo.name", server), undoName());
    }

    /**
     * Opens a file of the mock language server, which sends an edit of it with the given label, and returns the name
     * of the language server once the edit is applied.
     */
    private @NotNull String apply(@Nullable String label) throws Exception {
        MockLanguageServer.reset();
        var file = myFixture.configureByText("main.foo", "before");
        var server = LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(file, null, null).get(30, TimeUnit.SECONDS).get(0);
        String uri = server.getServerWrapper().toUri(file.getVirtualFile()).toString();
        var edit = new WorkspaceEdit(Map.of(uri,
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, 6)), "after"))));
        var params = new ApplyWorkspaceEditParams(edit);
        params.setLabel(label);
        assertEquals(1, MockLanguageServer.INSTANCE.getRemoteProxies().size());
        var pending = MockLanguageServer.INSTANCE.getRemoteProxies().get(0).applyEdit(params);
        PlatformTestUtil.waitWithEventsDispatching("workspace/applyEdit reply", pending::isDone, 30);
        assertTrue("The edit must be applied", pending.join().isApplied());
        assertEquals("after", myFixture.getEditor().getDocument().getText());
        return server.getServerDefinition().getDisplayName();
    }

    private @NotNull String undoName() {
        TextEditor editor = TextEditorProvider.getInstance().getTextEditor(myFixture.getEditor());
        var undo = UndoManager.getInstance(myFixture.getProject());
        assertTrue(undo.isUndoAvailable(editor));
        // Without the mnemonic of the Edit menu
        return UIUtil.removeMnemonic(undo.getUndoActionNameAndDescription(editor).first);
    }
}
