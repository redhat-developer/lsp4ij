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

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import org.eclipse.lsp4j.AnnotatedTextEdit;
import org.eclipse.lsp4j.ApplyWorkspaceEditParams;
import org.eclipse.lsp4j.ApplyWorkspaceEditResponse;
import org.eclipse.lsp4j.ChangeAnnotation;
import org.eclipse.lsp4j.FileOperationFilter;
import org.eclipse.lsp4j.FileOperationOptions;
import org.eclipse.lsp4j.FileOperationPattern;
import org.eclipse.lsp4j.FileOperationsServerCapabilities;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.TextDocumentEdit;
import org.eclipse.lsp4j.TextEdit;
import org.eclipse.lsp4j.VersionedTextDocumentIdentifier;
import org.eclipse.lsp4j.WorkspaceEdit;
import org.eclipse.lsp4j.WorkspaceServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/**
 * A workspace edit which a language server applies with workspace/applyEdit applies a change whose change annotation
 * needs confirmation once the user confirms it, and the edit of workspace/willRenameFiles, which is applied during a VFS
 * event, where the user can't be asked, leaves it out (#2246).
 */
public class ChangeAnnotationsWorkspaceEditTest extends LSPCodeInsightFixtureTestCase {

    private static final int BOUND_SECONDS = 30;
    private static final String OUTSIDE = "Edit outside of the workspace";

    private final AtomicReference<String> askedTitle = new AtomicReference<>();

    public ChangeAnnotationsWorkspaceEditTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var filters = new FileOperationOptions(List.of(new FileOperationFilter(new FileOperationPattern("**/*.foo"))));
            var operations = new FileOperationsServerCapabilities();
            operations.setWillRename(filters);
            var workspace = new WorkspaceServerCapabilities();
            workspace.setFileOperations(operations);
            capabilities.setWorkspace(workspace);
            return capabilities;
        });
        // The rename waits for the edit of workspace/willRenameFiles as long as a slow CI runner takes
        var settings = GlobalLanguageServerSettings.getInstance();
        int fileOperationsTimeout = settings.getFileOperationsTimeout();
        Disposer.register(getTestRootDisposable(), () -> settings.setFileOperationsTimeout(fileOperationsTimeout));
        settings.setFileOperationsTimeout((int) TimeUnit.SECONDS.toMillis(BOUND_SECONDS));
    }

    public void testApplyEditAppliesTheConfirmedChanges() {
        var file = open();
        confirmWith(Set.of(OUTSIDE));

        var response = applyEdit(edit(file));

        assertTrue(response.isApplied());
        assertEquals("the label of the edit is the dialog's title", "Fix all", askedTitle.get());
        assertEquals("1 2", myFixture.getEditor().getDocument().getText());
    }

    public void testApplyEditCountsAChangeThatTheUserDoesntCheckAsApplied() {
        var file = open();
        confirmWith(Set.of());

        var response = applyEdit(edit(file));

        assertTrue("as in VS Code", response.isApplied());
        assertEquals("1 two", myFixture.getEditor().getDocument().getText());
    }

    public void testApplyEditCancelledAppliesNothing() {
        var file = open();
        confirmWith(null);

        var response = applyEdit(edit(file));

        assertFalse(response.isApplied());
        assertEquals("The user didn't confirm the changes.", response.getFailureReason());
        assertEquals("one two", myFixture.getEditor().getDocument().getText());
    }

    public void testAWillRenameEditLeavesOutTheChangesToConfirm() throws Exception {
        var renamed = myFixture.getTempDirFixture().createFile("renamed.foo", "text");
        var other = myFixture.getTempDirFixture().createFile("other.foo", "one two");
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(PsiManager.getInstance(myFixture.getProject()).findFile(renamed), null, null)
                .get(BOUND_SECONDS, TimeUnit.SECONDS);
        ChangeAnnotations.setConfirmer((project, title, groups) -> {
            fail("The user can't be asked during a VFS event");
            return null;
        }, getTestRootDisposable());
        MockLanguageServer.INSTANCE.getWorkspaceService().setWillRename(edit(other));

        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            try {
                renamed.rename(this, "moved.foo");
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        });

        var document = FileDocumentManager.getInstance().getDocument(other);
        assertNotNull(document);
        PlatformTestUtil.waitWithEventsDispatching("the willRenameFiles edit must be applied",
                () -> !document.getText().startsWith("one"), BOUND_SECONDS);
        assertEquals("1 two", document.getText());
    }

    private @NotNull VirtualFile open() {
        var file = myFixture.configureByText("test.foo", "one two").getVirtualFile();
        awaitLanguageServers(myFixture.getFile());
        return file;
    }

    private void confirmWith(@Nullable Set<String> labels) {
        ChangeAnnotations.setConfirmer((project, title, groups) -> {
            askedTitle.set(title);
            return labels;
        }, getTestRootDisposable());
    }

    /**
     * Returns an edit of the given file: "one" to "1", and "two" to "2", with an annotation that needs confirmation.
     */
    private static @NotNull WorkspaceEdit edit(@NotNull VirtualFile file) {
        var outside = new ChangeAnnotation(OUTSIDE);
        outside.setNeedsConfirmation(true);
        var edit = new WorkspaceEdit(List.of(Either.forLeft(new TextDocumentEdit(
                new VersionedTextDocumentIdentifier(LSPIJUtils.toUri(file).toString(), null),
                List.of(Either.forLeft(new TextEdit(range(0, 3), "1")),
                        Either.forLeft(new AnnotatedTextEdit(range(4, 7), "2", "outside")))))));
        edit.setChangeAnnotations(Map.of("outside", outside));
        return edit;
    }

    private static @NotNull ApplyWorkspaceEditResponse applyEdit(@NotNull WorkspaceEdit edit) {
        assertEquals(1, MockLanguageServer.INSTANCE.getRemoteProxies().size());
        var pending = MockLanguageServer.INSTANCE.getRemoteProxies().get(0)
                .applyEdit(new ApplyWorkspaceEditParams(edit, "Fix all"));
        PlatformTestUtil.waitWithEventsDispatching("workspace/applyEdit reply", pending::isDone, BOUND_SECONDS);
        return pending.join();
    }

    private static @NotNull Range range(int start, int end) {
        return new Range(new Position(0, start), new Position(0, end));
    }
}
