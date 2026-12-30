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

import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * Tests of {@link ProjectIndexingManager}: when the LSP features wait for the indexing, and what its end
 * refreshes (#683).
 */
public class ProjectsIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    public ProjectsIndexingTest() {
        super("*.ts");
    }

    public void testAProjectIndexesFromTheStartOfADumbModeToItsEnd() {
        var project = myFixture.getProject();
        assertFalse(ProjectIndexingManager.isIndexing(project));

        DumbModeTestUtils.runInDumbModeSynchronously(project,
                () -> assertTrue(ProjectIndexingManager.isIndexing(project)));

        PlatformTestUtil.waitWithEventsDispatching("the indexing must end with the dumb mode",
                () -> !ProjectIndexingManager.isIndexing(project), TIMEOUT_SECONDS);
    }

    public void testTheEndOfTheIndexingOfAnotherProjectConnectsTheFilesWhichWaitedForIt() throws Exception {
        var file = myFixture.addFileToProject("shown.ts", "const shown=1;");
        var opened = new CompletableFuture<DidOpenTextDocumentParams>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setDidOpenCallback(opened,
                params -> params.getTextDocument().getUri().endsWith("/shown.ts"));
        var directory = FileUtil.createTempDirectory("other", null);
        var other = PlatformTestUtil.loadAndOpenProject(directory.toPath(), getTestRootDisposable());
        PlatformTestUtil.waitWithEventsDispatching("both projects must be indexed",
                () -> !ProjectIndexingManager.isIndexingAll(), TIMEOUT_SECONDS);
        // An editor which connects no file by itself, as the selection of a tab does
        var project = myFixture.getProject();
        var document = Objects.requireNonNull(LSPIJUtils.getDocument(file.getVirtualFile()));
        var preview = EditorFactory.getInstance().createViewer(document, project, EditorKind.PREVIEW);
        try {
            ProjectIndexingManager.getInstance(other).setIndexing(true);
            ProjectIndexingManager.getInstance(project).setIndexing(true);
            assertEquals(ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(file));
            ProjectIndexingManager.getInstance(project).setIndexing(false);
            assertEquals("the features wait for the other project too",
                    ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(file));

            ProjectIndexingManager.getInstance(other).setIndexing(false);

            PlatformTestUtil.waitWithEventsDispatching("the file must be connected once no project indexes",
                    opened::isDone, TIMEOUT_SECONDS);
        } finally {
            EditorFactory.getInstance().releaseEditor(preview);
            PlatformTestUtil.forceCloseProjectWithoutSaving(other);
        }
    }
}
