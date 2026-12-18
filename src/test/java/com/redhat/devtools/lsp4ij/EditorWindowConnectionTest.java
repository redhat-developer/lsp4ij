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

import com.intellij.codeInsight.codeVision.settings.CodeVisionSettings;
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileEditorManagerKeys;
import com.intellij.openapi.fileEditor.impl.EditorWindow;
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.TestActionEvent;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.containers.ContainerUtil;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import kotlinx.coroutines.CoroutineScope;
import kotlinx.coroutines.CoroutineScopeKt;
import kotlinx.coroutines.SupervisorKt;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.Nullable;

import javax.swing.SwingConstants;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * A file open in an editor of any window or tab group stays connected to its language servers, which receive its
 * didOpen once and its didClose only when its last editor closes: also while the editor of a new tab group is still
 * being created, and when the platform closes an editor to open the file again in another window or tab group, as for
 * a tab dragged into a detached window. A request for the servers of the file that is under way as its last editor
 * closes, as for the folding of the file, doesn't connect it again after the close.
 * <p>
 * The test editor manager has no windows, so the platform's own editor manager, with its tab groups, replaces it. A
 * detached window is a frame, which a headless test can't create. Its tab group, into which a drop opens the file, is
 * stood in for by another tab group of the main window, which the editor manager treats alike. Code vision is
 * disabled, as it asks for the servers of a file whose editor opens, which could connect the file again after the
 * close of its last editor.
 */
public class EditorWindowConnectionTest extends LSPCodeInsightFixtureTestCase {

    private boolean codeVisionEnabled;
    private Disposable editorManagerReplacement;
    private CoroutineScope editorManagerScope;
    private FileEditorManagerImpl editors;

    public EditorWindowConnectionTest() {
        super("*.ts");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        codeVisionEnabled = CodeVisionSettings.getInstance().getCodeVisionEnabled();
        CodeVisionSettings.getInstance().setCodeVisionEnabled(false);
        var project = myFixture.getProject();
        editorManagerReplacement = Disposer.newDisposable();
        editorManagerScope = CoroutineScopeKt.CoroutineScope(SupervisorKt.SupervisorJob(null));
        editors = new FileEditorManagerImpl(project, editorManagerScope);
        ServiceContainerUtil.replaceService(project, FileEditorManager.class, editors, editorManagerReplacement);
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            editors.closeAllFiles();
            Disposer.dispose(editors);
            Disposer.dispose(editorManagerReplacement);
            CoroutineScopeKt.cancel(editorManagerScope, null);
            CodeVisionSettings.getInstance().setCodeVisionEnabled(codeVisionEnabled);
        } finally {
            super.tearDown();
        }
    }

    public void testAFileOpenInTwoTabGroupsStaysConnectedUntilItsLastEditorCloses() throws Exception {
        var file = openConnected("open-in-two-tab-groups.ts");
        var first = editors.getCurrentWindow();
        var second = first.split(SwingConstants.VERTICAL, true, file, false);
        assertNotNull("the split must open the file in a second tab group", second);

        // Closed right after the split, whose tab group the platform can still be creating its editor of the file for
        editors.closeFile(file, first);

        assertTrue("the file must stay open in the second tab group", second.isFileOpen(file));
        assertTheServerHasTheFileOpen(file);
        assertClosingTheLastEditorSendsOneDidClose(file, second);
    }

    /**
     * The IDE asks for the servers of a file in the background, as for the folding of the editor of a tab group that it
     * creates (IntelliJ 2025.3) or in a highlighting pass (2026.3). The last editor of the file closes while such a
     * request matches the servers, and the request goes on only after the close, without looking at its cancellation,
     * as a request that a busy machine has descheduled: it must not connect the file again, which its language server
     * would then keep open.
     */
    public void testARequestUnderWayAsTheLastEditorClosesLeavesTheFileDisconnected() throws Exception {
        var file = openConnected("asked-for-as-it-closes.ts");
        stopHighlighting();
        var psiFile = psiFileOf(file);
        var hold = new RequestHold();
        var request = askInTheBackground(() -> LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(psiFile, hold.asFilter(), null), new EmptyProgressIndicator());
        try {
            hold.awaitHeld();
            assertClosingTheLastEditorSendsOneDidClose(file, editors.getCurrentWindow());
        } finally {
            hold.release();
        }
        PlatformTestUtil.waitWithEventsDispatching("the request must end once released", request::isDone, 10);
        assertNull("inconclusive: " + hold.endedEarly, hold.endedEarly);
        assertNoDidOpenAfterTheClose(file);
    }

    /**
     * The IDE cancels what it computes in the background for an editor as it disposes the editor, before it tells that
     * the file closed. A request of the closed editor that asks for the servers only after the close, as a request that
     * a busy machine has descheduled before it reached LanguageServiceAccessor, must not connect the file again.
     */
    public void testARequestCancelledAsTheLastEditorClosesLeavesTheFileDisconnected() throws Exception {
        var file = openConnected("cancelled-as-it-closes.ts");
        stopHighlighting();
        var psiFile = psiFileOf(file);
        var hold = new RequestHold();
        var indicator = new EmptyProgressIndicator();
        var request = askInTheBackground(() -> {
            hold.hold();
            return LanguageServiceAccessor.getInstance(myFixture.getProject()).getLanguageServers(psiFile, null, null);
        }, indicator);
        try {
            // Once the request runs, as its start would undo an earlier cancellation
            hold.awaitHeld();
            indicator.cancel();
            assertClosingTheLastEditorSendsOneDidClose(file, editors.getCurrentWindow());
        } finally {
            hold.release();
        }
        PlatformTestUtil.waitWithEventsDispatching("the request must end once released", request::isDone, 10);
        assertNull("inconclusive: " + hold.endedEarly, hold.endedEarly);
        assertNoDidOpenAfterTheClose(file);
    }

    /**
     * A file made from text has no virtual file, so no editor's closes to count: its request has no language servers,
     * as before the count was read ahead of the match.
     */
    public void testAFileWithoutAVirtualFileHasNoLanguageServers() throws Exception {
        var psiFile = PsiFileFactory.getInstance(myFixture.getProject())
                .createFileFromText("from-text.ts", PlainTextFileType.INSTANCE, "const value=1;");
        assertNull("a file made from text must have no virtual file", psiFile.getVirtualFile());

        var servers = ReadAction.compute(() -> LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(psiFile, null, null));

        assertEquals(List.of(), servers.get(10, TimeUnit.SECONDS));
    }

    public void testAFileWhoseEditorMovesToTheOppositeTabGroupStaysConnected() throws Exception {
        var file = openConnected("moved-to-opposite-tab-group.ts");
        var source = editors.getCurrentWindow();
        var target = source.split(SwingConstants.VERTICAL, true, otherFile(), false);
        assertNotNull("the split must open another file in a second tab group", target);

        // The platform's action closes the editor, marked as closed to be opened again, then opens the file in the
        // opposite tab group
        var action = ActionManager.getInstance().getAction("MoveEditorToOppositeTabGroup");
        var context = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, myFixture.getProject())
                .add(CommonDataKeys.VIRTUAL_FILE, file)
                .add(EditorWindow.DATA_KEY, source)
                .build();
        action.actionPerformed(TestActionEvent.createTestEvent(action, context));

        assertTrue("the editor must move to the opposite tab group", target.isFileOpen(file));
        assertTheServerHasTheFileOpen(file);
        assertClosingTheLastEditorSendsOneDidClose(file, target);
    }

    public void testAFileWhoseEditorIsDraggedIntoAnotherWindowStaysConnected() throws Exception {
        var file = openConnected("dragged-into-another-window.ts");
        var source = editors.getCurrentWindow();
        var target = source.split(SwingConstants.VERTICAL, true, otherFile(), false);
        assertNotNull("the split must open another file in a second tab group", target);

        // As the drag of a tab into another window ends: it closes the editor, marked as closed to be opened again,
        // and the drop opens the file in the window only later, in a coroutine, as it does for a detached window. The
        // drag (EditorTabbedContainerDragOutDelegate) marks the file with FileEditorManagerImpl.CLOSING_TO_REOPEN,
        // deprecated for FileEditorManagerKeys.CLOSING_TO_REOPEN, the same key, which LSP4IJ reads
        file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, true);
        editors.closeFile(file, source);
        file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, null);
        assertFalse("the file must be in no editor until the drop opens it", editors.isFileOpen(file));
        // Deprecated (#2655), and an error for a Kotlin caller from 2026.2, but the only call which opens a file in a
        // given window: its replacement, openFile(VirtualFile, EditorWindow, FileEditorOpenOptions), takes
        // FileEditorOpenOptions, which is internal in 2025.3 to 2026.2
        editors.openFileWithProviders(file, false, target);

        assertTrue("the drop must open the file in the other window", target.isFileOpen(file));
        assertTheServerHasTheFileOpen(file);
        assertClosingTheLastEditorSendsOneDidClose(file, target);
    }

    /**
     * The marker that the platform's editor manager puts on a file whose editor closes to open again,
     * {@link FileEditorManagerKeys#CLOSING_TO_REOPEN}, tells LSP4IJ that the file stays open (#2274).
     */
    public void testTheMarkerOfTheEditorManagerTellsThatAnEditorClosesToReopen() {
        var file = otherFile();
        assertFalse("a file without the marker must not be closing to reopen",
                ConnectDocumentToLanguageServerSetupParticipant.isClosingToReopen(file));
        file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, true);
        try {
            assertTrue("the marker of the platform's editor manager must tell that the editor closes to reopen",
                    ConnectDocumentToLanguageServerSetupParticipant.isClosingToReopen(file));
        } finally {
            file.putUserData(FileEditorManagerKeys.CLOSING_TO_REOPEN, null);
        }
        assertFalse("a file whose marker is removed must not be closing to reopen",
                ConnectDocumentToLanguageServerSetupParticipant.isClosingToReopen(file));
    }

    /**
     * Opens a new file in an editor and connects it as a feature of the editor does, once the server has read its
     * didOpen.
     */
    private VirtualFile openConnected(String fileName) {
        var psiFile = myFixture.addFileToProject(fileName, "const value=1;");
        var file = psiFile.getVirtualFile();
        editors.openFile(file, true);
        var servers = ReadAction.compute(() -> LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(psiFile, null, null));
        PlatformTestUtil.waitWithEventsDispatching("the file must be connected", servers::isDone, 10);
        PlatformTestUtil.waitWithEventsDispatching(() -> "the server must read the didOpen of the open file; it read "
                + openCloseNotificationsOf(file), () -> !openCloseNotificationsOf(file).isEmpty(), 10);
        assertEquals(List.of("didOpen"), openCloseNotificationsOf(file));
        return file;
    }

    /** A file that no language server serves, to give a second tab group an editor. */
    private VirtualFile otherFile() {
        return myFixture.addFileToProject("other.txt", "other").getVirtualFile();
    }

    /**
     * Asserts that the server has read the didOpen of the file and no didClose, once it has read all that was sent
     * until now: a probe sent after it reaches the server after it.
     */
    private void assertTheServerHasTheFileOpen(VirtualFile file) {
        assertTrue("the file must be open in an editor", editors.isFileOpen(file));
        var wrapper = ContainerUtil.getOnlyItem(LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers());
        assertNotNull("the server of the file must have started", wrapper);
        var probe = new CompletableFuture<DidSaveTextDocumentParams>();
        MockLanguageServer.INSTANCE.getTextDocumentService().setDidSaveCallback(probe);
        var uri = wrapper.toUri(file).toString();
        wrapper.sendNotification(server -> {
            server.getTextDocumentService().didSave(new DidSaveTextDocumentParams(new TextDocumentIdentifier(uri)));
            return server;
        });
        PlatformTestUtil.waitWithEventsDispatching("the server must read the probe sent after the editor changes",
                probe::isDone, 10);
        assertEquals("the server must keep the file open while an editor of it remains",
                List.of("didOpen"), openCloseNotificationsOf(file));
    }

    private void assertClosingTheLastEditorSendsOneDidClose(VirtualFile file, EditorWindow window) {
        editors.closeFile(file, window);

        assertFalse("the closed editor must be the last of the file", editors.isFileOpen(file));
        PlatformTestUtil.waitWithEventsDispatching(() -> "closing the last editor must send the didClose; the server read "
                + openCloseNotificationsOf(file), () -> openCloseNotificationsOf(file).contains("didClose"), 10);
        assertEquals(List.of("didOpen", "didClose"), openCloseNotificationsOf(file));
    }

    /**
     * Stops the highlighting of the project, which asks for the servers of the file too, and whose requests the close
     * of the last editor doesn't cancel in IntelliJ 2026.3. One that comes late, as one that waits for a held request,
     * which holds the lock on the project's language servers while it matches them, would connect the file as any
     * request for a file without an editor does. Stopping the highlighting cancels them, so that the request of the test
     * is the only one under way.
     */
    private void stopHighlighting() {
        DaemonCodeAnalyzer.getInstance(myFixture.getProject()).disableUpdateByTimer(getTestRootDisposable());
    }

    /**
     * Asks for the servers of a file on a background thread, in a read action under the given progress indicator, as
     * the IDE computes the features of an editor.
     */
    private static CompletableFuture<List<LanguageServerItem>> askInTheBackground(
            Supplier<CompletableFuture<List<LanguageServerItem>>> request, ProgressIndicator indicator) {
        return CompletableFuture.supplyAsync(() -> ProgressManager.getInstance().runProcess(
                        () -> ReadAction.compute(request::get), indicator), AppExecutorUtil.getAppExecutorService())
                .thenCompose(servers -> servers);
    }

    private PsiFile psiFileOf(VirtualFile file) {
        return ReadAction.compute(() -> PsiManager.getInstance(myFixture.getProject()).findFile(file));
    }

    /**
     * Asserts that the server read no didOpen of the file after its didClose. A connection of the file that a request
     * started sends its didOpen before a connection of another file that starts after the request.
     */
    private void assertNoDidOpenAfterTheClose(VirtualFile file) {
        var later = myFixture.addFileToProject("connected-later.ts", "const later=1;");
        var connection = new DocumentConnectionScope();
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServersForScope(later, null, null, connection)
                .whenComplete((servers, error) -> connection.close());
        PlatformTestUtil.waitWithEventsDispatching("a later connection must send its didOpen",
                () -> openCloseNotificationsOf(later.getVirtualFile()).contains("didOpen"), 10);
        assertEquals("the server must read no didOpen of the closed file after its didClose",
                List.of("didOpen", "didClose"), openCloseNotificationsOf(file));
    }

    /**
     * Holds the first request that comes to it, in its read action, as long as the test asks: as a filter of the servers,
     * where LanguageServiceAccessor matches the servers of the file. The hold doesn't look at the cancellation of the
     * request, as a request that a busy machine has descheduled doesn't see it either. A write action that waits for
     * the held read action ends the hold, as does a hold of 30 s: the test is then inconclusive.
     */
    private static final class RequestHold {

        private final CompletableFuture<Void> held = new CompletableFuture<>();
        private volatile boolean released;
        // Why the hold ended before its release, or null
        private volatile @Nullable String endedEarly;

        Predicate<LSPClientFeatures> asFilter() {
            return features -> {
                hold();
                return true;
            };
        }

        void hold() {
            if (!held.complete(null)) {
                return;
            }
            var application = ApplicationManagerEx.getApplicationEx();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
            while (!released) {
                if (application.isWriteActionPending()) {
                    endedEarly = "a write action waited for the held request";
                    return;
                }
                if (System.nanoTime() - deadline > 0) {
                    endedEarly = "the request was held for 30 s";
                    return;
                }
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
        }

        void awaitHeld() throws Exception {
            try {
                held.get(10, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                throw new AssertionError("the request must come to the hold", e);
            }
        }

        void release() {
            released = true;
        }
    }

    /** The didOpen and didClose notifications of the file that the server read, in the order it read them. */
    private static List<String> openCloseNotificationsOf(VirtualFile file) {
        return MockLanguageServer.INSTANCE.getTextDocumentService().getOpenCloseNotifications().stream()
                .filter(notification -> notification.uri().getPath().endsWith("/" + file.getName()))
                .map(notification -> notification.open() ? "didOpen" : "didClose")
                .toList();
    }
}
