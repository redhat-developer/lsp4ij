/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.application.ApplicationListener;
import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.WriteAction;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesProcessor;
import com.intellij.refactoring.BaseRefactoringProcessor;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.settings.GlobalLanguageServerSettings;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseErrorCode;
import org.jetbrains.annotations.NotNull;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * IntelliJ makes the renames and moves of a refactoring in a write action, which blocks the UI. A rename or move
 * refactoring therefore sends workspace/willRenameFiles before its write action, waits for the edit under its
 * progress, and applies the edit when it renames the files, without sending the request again.
 */
public class FileOperationRefactoringTest extends LSPCodeInsightFixtureTestCase {

    private static final String OLD_TEXT = "class Box";
    private static final String NEW_TEXT = "class Parcel";

    // The write actions running now
    private final AtomicInteger writeActions = new AtomicInteger();

    public FileOperationRefactoringTest() {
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
            operations.setDidRename(filters);
            var workspace = new WorkspaceServerCapabilities();
            workspace.setFileOperations(operations);
            capabilities.setWorkspace(workspace);
            return capabilities;
        });
        ApplicationManager.getApplication().addApplicationListener(new ApplicationListener() {
            @Override
            public void writeActionStarted(@NotNull Object action) {
                writeActions.incrementAndGet();
            }

            @Override
            public void writeActionFinished(@NotNull Object action) {
                writeActions.decrementAndGet();
            }
        }, getTestRootDisposable());
        // The 5 s of the file operations setting, of which the delayed answer of the server takes 500 ms, are for a user
        // waiting for a rename: once they are up, the rename is made without the edit. The refactorings wait for it as
        // long as a slow CI runner takes, and the test's end restores the setting.
        var settings = GlobalLanguageServerSettings.getInstance();
        int fileOperationsTimeout = settings.getFileOperationsTimeout();
        Disposer.register(getTestRootDisposable(), () -> settings.setFileOperationsTimeout(fileOperationsTimeout));
        settings.setFileOperationsTimeout((int) TimeUnit.SECONDS.toMillis(30));
    }

    public void testRenameRefactoringAsksTheServerBeforeItsWriteAction() throws Exception {
        var renamed = myFixture.getTempDirFixture().createFile("renamed.foo", "text");
        var other = myFixture.getTempDirFixture().createFile("other.foo", OLD_TEXT);
        connect(renamed);
        answerWillRenameSlowlyWithAnEditTo(other);
        var askedInWriteAction = whetherTheServerIsAskedInAWriteAction();

        new RenameProcessor(myFixture.getProject(), psiFile(renamed), "moved.foo", false, false).run();

        assertFalse("workspace/willRenameFiles must be sent before the write action of the refactoring",
                askedInWriteAction.get(10, TimeUnit.SECONDS));
        var requests = MockLanguageServer.INSTANCE.getWorkspaceService().getWillRenameRequests();
        assertEquals("the rename must send workspace/willRenameFiles once", 1, requests.size());
        var fileRename = requests.get(0).getFiles().get(0);
        assertTrue(fileRename.getOldUri(), fileRename.getOldUri().endsWith("/renamed.foo"));
        assertTrue(fileRename.getNewUri(), fileRename.getNewUri().endsWith("/moved.foo"));
        assertEquals("moved.foo", renamed.getName());
        assertEquals("the willRenameFiles edit must be applied once", NEW_TEXT, text(other));
    }

    public void testRenameRefactoringAppliesTheEditToALoadedDocumentThatTheServerHasNotOpened() throws Exception {
        var renamed = myFixture.getTempDirFixture().createFile("renamed.foo", "text");
        var other = myFixture.getTempDirFixture().createFile("other.foo", OLD_TEXT);
        connect(renamed);
        // IntelliJ has loaded the document, but the server hasn't opened it, so it reads the file from disk
        var otherDocument = FileDocumentManager.getInstance().getDocument(other);
        assertNotNull(otherDocument);
        answerWillRenameSlowlyWithAnEditTo(other);

        new RenameProcessor(myFixture.getProject(), psiFile(renamed), "moved.foo", false, false).run();

        assertEquals("moved.foo", renamed.getName());
        assertEquals("the willRenameFiles edit must be applied", NEW_TEXT, otherDocument.getText());
    }

    public void testMoveRefactoringAsksTheServerOnceForAllMovedFilesBeforeItsWriteAction() throws Exception {
        var first = myFixture.getTempDirFixture().createFile("first.foo", "text");
        var second = myFixture.getTempDirFixture().createFile("second.foo", "text");
        var other = myFixture.getTempDirFixture().createFile("other.foo", OLD_TEXT);
        var destination = myFixture.getTempDirFixture().findOrCreateDir("destination");
        connect(first);
        answerWillRenameSlowlyWithAnEditTo(other);
        var askedInWriteAction = whetherTheServerIsAskedInAWriteAction();

        move(psiDirectory(destination), psiFile(first), psiFile(second));

        assertFalse("workspace/willRenameFiles must be sent before the write action of the refactoring",
                askedInWriteAction.get(10, TimeUnit.SECONDS));
        var requests = MockLanguageServer.INSTANCE.getWorkspaceService().getWillRenameRequests();
        assertEquals("the move must send workspace/willRenameFiles once", 1, requests.size());
        assertEquals("the request must contain both moved files", 2, requests.get(0).getFiles().size());
        assertEquals(destination, first.getParent());
        assertEquals(destination, second.getParent());
        assertEquals("the willRenameFiles edit must be applied once", NEW_TEXT, text(other));
    }

    public void testARenameThatTheServerRefusesStopsAtItsConflictBeforeTheFileChanges() throws Exception {
        var renamed = myFixture.getTempDirFixture().createFile("renamed.foo", "text");
        connect(renamed);
        refuseWillRename();

        String conflict = conflictOf(() ->
                new RenameProcessor(myFixture.getProject(), psiFile(renamed), "moved.foo", false, false).run());

        assertTrue(conflict, conflict.contains(REFUSAL));
        assertEquals("the file isn't renamed", "renamed.foo", renamed.getName());
        assertEquals("the rename asks the server once", 1,
                MockLanguageServer.INSTANCE.getWorkspaceService().getWillRenameRequests().size());
    }

    public void testARenameWhoseRefusalTheUserGoesOnWithIsMadeWithoutTheEditOfTheServer() throws Exception {
        var renamed = myFixture.getTempDirFixture().createFile("renamed.foo", "text");
        connect(renamed);
        refuseWillRename();
        var notifications = willRenameNotifications();

        // As a user who chooses Continue in the conflicts dialog
        BaseRefactoringProcessor.ConflictsInTestsException.withIgnoredConflicts(() ->
                new RenameProcessor(myFixture.getProject(), psiFile(renamed), "moved.foo", false, false).run());

        assertEquals("moved.foo", renamed.getName());
        assertEquals("the rename asks the server once", 1,
                MockLanguageServer.INSTANCE.getWorkspaceService().getWillRenameRequests().size());
        assertEquals("the conflicts dialog showed the refusal, which isn't reported again", List.of(), notifications);
    }

    public void testARenameWhoseRequestTheServerCancelsHasNoConflictAndIsNotReported() throws Exception {
        var notifications = willRenameNotifications();
        // Not a refusal: the rename goes on without the edit of the server, as before LSP4IJ showed the refusals
        for (var code : List.of(ResponseErrorCode.RequestCancelled, ResponseErrorCode.ServerCancelled,
                ResponseErrorCode.ContentModified)) {
            var renamed = myFixture.getTempDirFixture().createFile("renamed-" + code.getValue() + ".foo", "text");
            connect(renamed);
            MockLanguageServer.INSTANCE.getWorkspaceService().setWillRenameError(new ResponseError(code, code.name(), null));

            new RenameProcessor(myFixture.getProject(), psiFile(renamed), "moved-" + code.getValue() + ".foo", false, false).run();

            assertEquals(code.name(), "moved-" + code.getValue() + ".foo", renamed.getName());
        }
        assertEquals("nothing is reported", List.of(), notifications);
    }

    public void testAMoveThatTheServerRefusesStopsAtItsConflictBeforeTheFileChanges() throws Exception {
        var moved = myFixture.getTempDirFixture().createFile("moved.foo", "text");
        var destination = myFixture.getTempDirFixture().findOrCreateDir("destination");
        var origin = moved.getParent();
        connect(moved);
        refuseWillRename();

        String conflict = conflictOf(() -> move(psiDirectory(destination), psiFile(moved)));

        assertTrue(conflict, conflict.contains(REFUSAL));
        assertEquals("the file isn't moved", origin, moved.getParent());
    }

    public void testARenameThatTheServerRefusesOutsideARefactoringIsReported() throws Exception {
        var renamed = myFixture.getTempDirFixture().createFile("renamed.foo", "text");
        connect(renamed);
        refuseWillRename();
        var notifications = willRenameNotifications();

        // As a rename that no refactoring makes, which nothing can stop
        WriteAction.runAndWait(() -> renamed.rename(this, "moved.foo"));
        PlatformTestUtil.waitWithEventsDispatching("the refusal is reported", () -> !notifications.isEmpty(), 10);

        assertEquals("moved.foo", renamed.getName());
        assertTrue(notifications.toString(), notifications.get(0).contains(REFUSAL));
    }

    public void testARenameThatStoppedBeforeItsWriteActionAddsNothingToALaterMove() throws Exception {
        var moved = myFixture.getTempDirFixture().createFile("moved.foo", "text");
        var other = myFixture.getTempDirFixture().createFile("other.foo", OLD_TEXT);
        var destination = myFixture.getTempDirFixture().findOrCreateDir("destination");
        connect(moved);
        answerWillRenameSlowlyWithAnEditTo(other);
        // A rename plans the renames of its files before it searches for usages, and stops there when,
        // for example, the user cancels its preview
        var renames = new LinkedHashMap<PsiElement, String>(Map.of(psiFile(moved), "renamed.foo"));
        new RenameProcessor(myFixture.getProject(), psiFile(moved), "renamed.foo", false, false)
                .prepareRenaming(psiFile(moved), "renamed.foo", renames);

        move(psiDirectory(destination), psiFile(moved));

        var requests = MockLanguageServer.INSTANCE.getWorkspaceService().getWillRenameRequests();
        assertEquals("the move must send workspace/willRenameFiles once", 1, requests.size());
        var files = requests.get(0).getFiles();
        assertEquals("the request must contain the move only", 1, files.size());
        assertTrue(files.get(0).getNewUri(), files.get(0).getNewUri().endsWith("/destination/moved.foo"));
        assertEquals(destination, moved.getParent());
    }

    /**
     * Runs a move refactoring under a progress indicator, as the IDE does: since 2025.3, the platform's move of files
     * ({@code MoveFilesOrDirectoriesUtil.moveElements}) takes the indicator of the thread, which a test that runs the
     * processor directly doesn't have otherwise.
     */
    private void move(PsiDirectory destination, PsiElement... elements) {
        var processor = new MoveFilesOrDirectoriesProcessor(myFixture.getProject(), elements, destination, false, false,
                null, null);
        ProgressManager.getInstance().runProcess(processor::run, new EmptyProgressIndicator());
    }

    private static final String REFUSAL = "Cannot prove the references while the module doesn't compile";

    /**
     * Runs the given refactoring, which must stop at its conflicts, and returns them, as a test sees them.
     */
    private static String conflictOf(Runnable refactoring) {
        try {
            refactoring.run();
        } catch (BaseRefactoringProcessor.ConflictsInTestsException e) {
            return e.getMessage();
        }
        throw new AssertionError("the refactoring must stop at a conflict");
    }

    /**
     * The server answers workspace/willRenameFiles with an error, as one that refuses a rename it cannot make safely.
     */
    private static void refuseWillRename() {
        MockLanguageServer.INSTANCE.getWorkspaceService()
                .setWillRenameError(new ResponseError(ResponseErrorCode.RequestFailed, REFUSAL, null));
    }

    /**
     * Returns the contents of the notifications of workspace/willRenameFiles errors from now on.
     */
    private List<String> willRenameNotifications() {
        var notifications = new CopyOnWriteArrayList<String>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable()).subscribe(Notifications.TOPIC, new Notifications() {
            @Override
            public void notify(@NotNull Notification notification) {
                if ("workspace/willRenameFiles".equals(notification.getSubtitle())) {
                    notifications.add(notification.getContent());
                }
            }
        });
        return notifications;
    }

    /**
     * The server answers after a delay, to check that the refactoring waits for the edit.
     */
    private static void answerWillRenameSlowlyWithAnEditTo(VirtualFile file) {
        var workspaceService = MockLanguageServer.INSTANCE.getWorkspaceService();
        workspaceService.setWillRename(new WorkspaceEdit(Map.of(
                LSPIJUtils.toUri(file).toString(),
                List.of(new TextEdit(new Range(new Position(0, 0), new Position(0, OLD_TEXT.length())), NEW_TEXT)))));
        workspaceService.setWillRenameDelayMs(500);
    }

    /**
     * @return whether a write action was running when the server received the first workspace/willRenameFiles request
     */
    private CompletableFuture<Boolean> whetherTheServerIsAskedInAWriteAction() {
        var willRename = new CompletableFuture<RenameFilesParams>();
        // Runs when the server receives the request
        var askedInWriteAction = willRename.thenApply(params -> writeActions.get() > 0);
        MockLanguageServer.INSTANCE.getWorkspaceService().setWillRenameCallback(willRename);
        return askedInWriteAction;
    }

    private static String text(VirtualFile file) {
        return LSPIJUtils.getDocument(file).getText();
    }

    private PsiFile psiFile(VirtualFile file) {
        return LSPIJUtils.getPsiFile(file, myFixture.getProject());
    }

    private PsiDirectory psiDirectory(VirtualFile directory) {
        return PsiManager.getInstance(myFixture.getProject()).findDirectory(directory);
    }

    private void connect(VirtualFile file) throws Exception {
        LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(psiFile(file), null, null)
                .get(30, TimeUnit.SECONDS);
    }
}
