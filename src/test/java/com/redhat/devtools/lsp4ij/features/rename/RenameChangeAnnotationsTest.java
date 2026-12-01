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
package com.redhat.devtools.lsp4ij.features.rename;

import com.intellij.openapi.actionSystem.IdeActions;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.ChangeAnnotations;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.AnnotatedTextEdit;
import org.eclipse.lsp4j.ChangeAnnotation;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.RenameParams;
import org.eclipse.lsp4j.TextDocumentEdit;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A rename whose workspace edit has a change whose change annotation needs confirmation, as rust-analyzer's rename of a
 * symbol which a dependency uses, applies that change once the user confirms it (#2246).
 */
public class RenameChangeAnnotationsTest extends LSPCodeInsightFixtureTestCase {

    private static final String OUTSIDE = "Edit outside of the workspace";

    private final AtomicReference<List<ChangeAnnotations.Group>> asked = new AtomicReference<>();
    private PsiFile lib;

    public RenameChangeAnnotationsTest() {
        super("*.rs");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        var serverCapabilities = MockLanguageServer.defaultServerCapabilities();
        serverCapabilities.setRenameProvider(Either.forLeft(Boolean.TRUE));
        MockLanguageServer.reset(() -> serverCapabilities);
        lib = myFixture.addFileToProject("lib.rs", "pub fn foo() {}");
    }

    public void testTheConfirmedChangesAreApplied() {
        confirmWith(Set.of(OUTSIDE));

        rename(true);

        assertEquals(List.of(new ChangeAnnotations.Group(OUTSIDE, "In a dependency", 1, List.of("lib.rs"))), asked.get());
        assertEquals("fn main() { bar(); }", myFixture.getEditor().getDocument().getText());
        assertEquals("pub fn bar() {}", libDocument().getText());
    }

    public void testAChangeThatTheUserDoesntCheckIsLeftOut() {
        confirmWith(Set.of());

        rename(true);

        assertEquals("fn main() { bar(); }", myFixture.getEditor().getDocument().getText());
        assertEquals("pub fn foo() {}", libDocument().getText());
    }

    public void testCancelRenamesNothing() {
        confirmWith(null);

        rename(true);

        assertNotNull(asked.get());
        assertEquals("fn main() { foo(); }", myFixture.getEditor().getDocument().getText());
        assertEquals("pub fn foo() {}", libDocument().getText());
    }

    public void testARenameWithoutChangesToConfirmDoesntAsk() {
        confirmWith(Set.of(OUTSIDE));

        rename(false);

        assertNull(asked.get());
        assertEquals("fn main() { bar(); }", myFixture.getEditor().getDocument().getText());
        assertEquals("pub fn bar() {}", libDocument().getText());
    }

    private void confirmWith(@Nullable Set<String> labels) {
        ChangeAnnotations.setConfirmer((project, title, groups) -> {
            asked.set(groups);
            return labels;
        }, getTestRootDisposable());
    }

    /**
     * Renames foo to bar: the language server changes the call of the current file, and lib.rs, with an annotation
     * which needs confirmation if {@code toConfirm}.
     */
    private void rename(boolean toConfirm) {
        var file = myFixture.configureByText("main.rs", "fn main() { f<caret>oo(); }");
        var outside = new ChangeAnnotation(OUTSIDE);
        outside.setNeedsConfirmation(toConfirm);
        outside.setDescription("In a dependency");
        var edit = new WorkspaceEdit(List.of(
                Either.forLeft(new TextDocumentEdit(new VersionedTextDocumentIdentifier(LSPIJUtils.toUriAsString(file), null),
                        List.of(Either.forLeft(new TextEdit(range(0, 12, 15), "bar"))))),
                Either.forLeft(new TextDocumentEdit(new VersionedTextDocumentIdentifier(LSPIJUtils.toUriAsString(lib), null),
                        List.of(Either.forLeft(new AnnotatedTextEdit(range(0, 7, 10), "bar", "outside")))))));
        edit.setChangeAnnotations(Map.of("outside", outside));
        MockLanguageServer.INSTANCE.setRenameProcessor(params -> edit);
        awaitLanguageServers(file);
        LSPRenameUnitTestMode.set(new LSPRenameUnitTestMode.LSPRenameUnitTestModeHandler() {
            @Override
            public void showErrorHint(String errorHintText) {
                fail("No error while renaming: " + errorHintText);
            }

            @Override
            public void showRenameRefactoringDialog(RenameParams renameParams) {
                renameParams.setNewName("bar");
            }
        });

        myFixture.performEditorAction(IdeActions.ACTION_RENAME);
        // The rename is applied on the EDT once the user confirmed the changes, or on the language server's answer
        PlatformTestUtil.waitWithEventsDispatching("the rename is applied, or the user asked",
                () -> asked.get() != null || myFixture.getEditor().getDocument().getText().contains("bar"), 30);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
    }

    private @NotNull Document libDocument() {
        var document = FileDocumentManager.getInstance().getDocument(lib.getVirtualFile());
        assertNotNull(document);
        return document;
    }

    private static @NotNull Range range(int line, int start, int end) {
        return new Range(new Position(line, start), new Position(line, end));
    }
}
