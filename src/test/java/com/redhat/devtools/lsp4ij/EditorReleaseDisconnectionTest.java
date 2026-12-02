/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A file that an editor outside a tab shows, as a diff viewer or a preview does, and that a feature connected, is
 * disconnected once the last such editor is released, unless a tab shows it (#2341).
 */
public class EditorReleaseDisconnectionTest extends LSPCodeInsightFixtureTestCase {

    private final List<Editor> editors = new ArrayList<>();

    public EditorReleaseDisconnectionTest() {
        super("*.ts");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            List.copyOf(editors).forEach(this::release);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    public void testAFileThatOnlyAPreviewShowsIsDisconnectedWhenThePreviewIsReleased() throws Exception {
        keepTheLanguageServerRunning();
        var file = myFixture.addFileToProject("preview.ts", "const value=1;");
        var preview = preview(file);
        var wrapper = connect(file);
        var uri = wrapper.toUri(file.getVirtualFile());
        assertNotNull(wrapper.getOpenedDocument(uri));
        // A feature of the preview has made the LSP support of the file
        LSPFileSupport.getSupport(file);

        release(preview);

        PlatformTestUtil.waitWithEventsDispatching("the file that no editor shows must be disconnected",
                () -> wrapper.getOpenedDocument(uri) == null, IN_MEMORY_TIMEOUT_SECONDS);
        // So that a tab of the file connects it again
        PlatformTestUtil.waitWithEventsDispatching("the LSP support of the file must be disposed",
                () -> !LSPFileSupport.hasSupport(file), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAFileThatATabShowsStaysConnected() throws Exception {
        keepTheLanguageServerRunning();
        var file = myFixture.addFileToProject("tab.ts", "const value=1;");
        FileEditorManager.getInstance(getProject()).openFile(file.getVirtualFile(), false);
        var preview = preview(file);
        var wrapper = connect(file);
        var uri = wrapper.toUri(file.getVirtualFile());

        release(preview);
        waitForTheEventsPostedBefore();

        assertNotNull(wrapper.getOpenedDocument(uri));
    }

    public void testAFileThatAnotherPreviewShowsStaysConnectedUntilItIsReleased() throws Exception {
        keepTheLanguageServerRunning();
        var file = myFixture.addFileToProject("previews.ts", "const value=1;");
        var first = preview(file);
        var second = preview(file);
        var wrapper = connect(file);
        var uri = wrapper.toUri(file.getVirtualFile());

        release(first);
        waitForTheEventsPostedBefore();
        assertNotNull("the second preview still shows the file", wrapper.getOpenedDocument(uri));

        release(second);
        PlatformTestUtil.waitWithEventsDispatching("the file that no editor shows must be disconnected",
                () -> wrapper.getOpenedDocument(uri) == null, IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testAPreviewKeepsTheFileThatARequestConnectedForItsTime() throws Exception {
        keepTheLanguageServerRunning();
        var file = myFixture.addFileToProject("scoped.ts", "const value=1;");
        var preview = preview(file);
        LanguageServerWrapper wrapper;
        try (var scope = new DocumentConnectionScope()) {
            // A request connects the file for its time, as formatting does, and no feature of the preview has yet
            wrapper = LanguageServiceAccessor.getInstance(getProject()).getLanguageServersForScope(file, null, null, scope)
                    .get(30, TimeUnit.SECONDS).get(0).getServerWrapper();
        }
        var uri = wrapper.toUri(file.getVirtualFile());
        waitForTheEventsPostedBefore();
        assertNotNull("the preview must keep the file connected once the request has ended", wrapper.getOpenedDocument(uri));

        release(preview);

        PlatformTestUtil.waitWithEventsDispatching("the file that no editor shows must be disconnected",
                () -> wrapper.getOpenedDocument(uri) == null, IN_MEMORY_TIMEOUT_SECONDS);
    }

    /**
     * Connects a file that a tab shows, so that the language server doesn't stop when the files of a test disconnect.
     */
    private void keepTheLanguageServerRunning() throws Exception {
        connect(myFixture.configureByText("main.ts", "const main=1;"));
    }

    private Editor preview(PsiFile file) {
        var document = LSPIJUtils.getDocument(file.getVirtualFile());
        assertNotNull(document);
        var editor = EditorFactory.getInstance().createEditor(document, getProject(), file.getVirtualFile(), true,
                EditorKind.PREVIEW);
        editors.add(editor);
        return editor;
    }

    private void release(Editor editor) {
        if (editors.remove(editor) && !editor.isDisposed()) {
            EditorFactory.getInstance().releaseEditor(editor);
        }
    }

    /**
     * Waits until the EDT has run what was posted to it before, as the disconnection that follows a release.
     */
    private static void waitForTheEventsPostedBefore() {
        var dispatched = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> dispatched.set(true), ModalityState.any());
        PlatformTestUtil.waitWithEventsDispatching("the EDT must run the events posted before",
                dispatched::get, IN_MEMORY_TIMEOUT_SECONDS);
    }

    private LanguageServerWrapper connect(PsiFile file) throws Exception {
        return LanguageServiceAccessor.getInstance(getProject()).getLanguageServers(file, null, null)
                .get(30, TimeUnit.SECONDS).get(0).getServerWrapper();
    }

    private Project getProject() {
        return myFixture.getProject();
    }
}
