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

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.EditorKind;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.UnindexedFilesScannerExecutor;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.indexing.CancelledScanning;
import com.intellij.util.indexing.ScanningParameters;
import com.intellij.util.indexing.UnindexedFilesScanner;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import kotlinx.coroutines.CompletableDeferred;
import kotlinx.coroutines.CompletableDeferredKt;
import kotlinx.coroutines.Job;
import org.eclipse.lsp4j.DidOpenTextDocumentParams;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Tests of {@link ProjectIndexingManager}: when the LSP features wait for the indexing, and what its end
 * refreshes (#683).
 */
public class ProjectsIndexingTest extends LSPCodeInsightFixtureTestCase {

    private static final int TIMEOUT_SECONDS = 30;

    public ProjectsIndexingTest() {
        super("*.ts");
    }

    public void testAProjectIndexesUntilTheScanWhichOutlastsItsDumbModeEnds() {
        var project = myFixture.getProject();
        var scan = new HeldScan(project);
        try {
            DumbModeTestUtils.runInDumbModeSynchronously(project, () -> {
                assertTrue(ProjectIndexingManager.isIndexing(project));
                scan.start();
            });
            waitForTheEventsPostedBefore();
            assertFalse(DumbService.isDumb(project));
            assertTrue("the files are still scanned", scan.isRunning());
            assertTrue("the scan belongs to the indexing", ProjectIndexingManager.isIndexing(project));
        } finally {
            scan.end();
        }

        PlatformTestUtil.waitWithEventsDispatching("the indexing must end with the scan",
                () -> !ProjectIndexingManager.isIndexing(project), TIMEOUT_SECONDS);
    }

    public void testALaterScanWithoutADumbModeDoesNotPauseTheFeatures() {
        var project = myFixture.getProject();
        var scan = new HeldScan(project);
        try {
            scan.start();
            waitForTheEventsPostedBefore();

            assertTrue(scan.isRunning());
            assertFalse(DumbService.isDumb(project));
            assertFalse(ProjectIndexingManager.isIndexing(project));
        } finally {
            scan.end();
        }
    }

    public void testTheEndOfTheIndexingOfAnotherProjectConnectsTheFilesWhichWaitedForIt() throws Exception {
        assertTheFilesWhichWaitedForAnotherProjectAreConnected(
                other -> ProjectIndexingManager.getInstance(other).setIndexing(false));
    }

    public void testTheCloseOfAProjectWhichIndexesConnectsTheFilesWhichWaitedForIt() throws Exception {
        assertTheFilesWhichWaitedForAnotherProjectAreConnected(PlatformTestUtil::forceCloseProjectWithoutSaving);
    }

    public void testAFileWhoseEditorClosesAsTheIndexingEndsStaysDisconnected() throws Exception {
        var project = myFixture.getProject();
        var manager = ProjectIndexingManager.getInstance(project);
        var closed = myFixture.addFileToProject("closed.ts", "const closed=1;");
        var document = Objects.requireNonNull(LSPIJUtils.getDocument(closed.getVirtualFile()));
        var editor = EditorFactory.getInstance().createViewer(document, project, EditorKind.PREVIEW);
        var connector = AppExecutorUtil.getAppExecutorService();
        var attempted = new CompletableFuture<Void>();
        // The server runs, so a connection of the closed file would reach it at once
        try (var connection = new DocumentConnectionScope()) {
            connect("running.ts", connection);
            // The editor closes once it was found to show the file, and before the file is connected
            manager.setConnector(command -> CompletableFuture.runAsync(() -> {
                ConnectDocumentToLanguageServerSetupParticipant.countEditorClose(closed.getVirtualFile(), project);
                ApplicationManager.getApplication().invokeAndWait(
                        () -> EditorFactory.getInstance().releaseEditor(editor), ModalityState.any());
                command.run();
            }, connector).whenComplete((unused, error) -> attempted.complete(null)));
            manager.setIndexing(true);
            assertEquals(ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(closed));

            manager.setIndexing(false);

            PlatformTestUtil.waitWithEventsDispatching("the connection must be tried", attempted::isDone,
                    TIMEOUT_SECONDS);
            assertTrue(editor.isDisposed());
            var refresh = manager.getLastRefresh();
            PlatformTestUtil.waitWithEventsDispatching("the refresh must end", refresh::isDone, TIMEOUT_SECONDS);
            // A didOpen of the closed file would be sent before that of a later connection
            connect("later.ts", connection);
            assertFalse("the closed file must stay disconnected",
                    MockLanguageServer.INSTANCE.getNotifications().contains("didOpen:closed.ts"));
        } finally {
            manager.setConnector(connector);
            manager.setIndexing(false);
            if (!editor.isDisposed()) {
                EditorFactory.getInstance().releaseEditor(editor);
            }
        }
    }

    private void connect(@NotNull String fileName, @NotNull DocumentConnectionScope connection) {
        var file = myFixture.addFileToProject(fileName, "const value=1;");
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServersForScope(file, null, null, connection);
        PlatformTestUtil.waitWithEventsDispatching(fileName + " must be connected",
                () -> MockLanguageServer.INSTANCE.getNotifications().contains("didOpen:" + fileName), TIMEOUT_SECONDS);
    }

    private void assertTheFilesWhichWaitedForAnotherProjectAreConnected(@NotNull Consumer<Project> end)
            throws Exception {
        var project = myFixture.getProject();
        var file = myFixture.addFileToProject("shown.ts", "const shown=1;");
        var opened = new CompletableFuture<DidOpenTextDocumentParams>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setDidOpenCallback(opened,
                params -> params.getTextDocument().getUri().endsWith("/shown.ts"));
        var directory = FileUtil.createTempDirectory("other", null);
        var other = PlatformTestUtil.loadAndOpenProject(directory.toPath(), getTestRootDisposable());
        // An editor which connects no file by itself, as the selection of a tab does
        var document = Objects.requireNonNull(LSPIJUtils.getDocument(file.getVirtualFile()));
        var preview = EditorFactory.getInstance().createViewer(document, project, EditorKind.PREVIEW);
        try {
            PlatformTestUtil.waitWithEventsDispatching("both projects must be indexed",
                    () -> !ProjectIndexingManager.isIndexingAll(), TIMEOUT_SECONDS);
            ProjectIndexingManager.getInstance(other).setIndexing(true);
            ProjectIndexingManager.getInstance(project).setIndexing(true);
            assertEquals(ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(file));
            ProjectIndexingManager.getInstance(project).setIndexing(false);
            assertEquals("the features wait for the other project too",
                    ExecuteLSPFeatureStatus.AFTER_INDEXING, ProjectIndexingManager.canExecuteLSPFeature(file));

            end.accept(other);

            PlatformTestUtil.waitWithEventsDispatching("the file must be connected once no project indexes",
                    opened::isDone, TIMEOUT_SECONDS);
        } finally {
            ProjectIndexingManager.getInstance(project).setIndexing(false);
            EditorFactory.getInstance().releaseEditor(preview);
            if (!other.isDisposed()) {
                PlatformTestUtil.forceCloseProjectWithoutSaving(other);
            }
        }
    }

    private static void waitForTheEventsPostedBefore() {
        var dispatched = new AtomicBoolean();
        ApplicationManager.getApplication().invokeLater(() -> dispatched.set(true), ModalityState.any());
        PlatformTestUtil.waitWithEventsDispatching("the EDT must run the events posted before", dispatched::get,
                TIMEOUT_SECONDS);
    }

    /**
     * A scan of the files of a project by IntelliJ, which runs until the test ends it, and then scans nothing.
     */
    private static final class HeldScan {

        private final CompletableDeferred<ScanningParameters> files =
                CompletableDeferredKt.CompletableDeferred((Job) null);
        private final @NotNull Project project;

        private HeldScan(@NotNull Project project) {
            this.project = project;
        }

        private void start() {
            new UnindexedFilesScanner(project, files).queue();
        }

        private boolean isRunning() {
            return UnindexedFilesScannerExecutor.getInstance(project).isRunning().getValue();
        }

        private void end() {
            files.complete(CancelledScanning.INSTANCE);
            PlatformTestUtil.waitWithEventsDispatching("the scan must end", () -> !isRunning(), TIMEOUT_SECONDS);
        }
    }
}
