/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.files;

import com.intellij.notification.Notification;
import com.intellij.notification.Notifications;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.openapi.vfs.ex.dummy.DummyFileSystem;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import org.eclipse.lsp4j.DidChangeWatchedFilesRegistrationOptions;
import org.eclipse.lsp4j.DidSaveTextDocumentParams;
import org.eclipse.lsp4j.FileEvent;
import org.eclipse.lsp4j.FileSystemWatcher;
import org.eclipse.lsp4j.Registration;
import org.eclipse.lsp4j.RegistrationParams;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A language server which reads a file from disk as it hears that the file changed or was saved reads the new content,
 * also since IntelliJ 2026.2, which writes a saved document to disk in the background, after the VFS events (#2975).
 * <p>
 * IntelliJ writes the files one after the other, so each test saves a large file first: the file which the language
 * server reads then waits for its turn while the notification is on its way.
 */
public class PendingFileWritesTest extends LSPCodeInsightFixtureTestCase {

    private static final int ROUNDS = 20;
    // Below the 10 MB from which on IntelliJ writes at once
    private static final int LARGE_FILE_SIZE = 9_000_000;

    private Path directory;
    private Document largeDocument;

    public PendingFileWritesTest() {
        super("*.foo");
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        directory = Files.createTempDirectory("lsp4ij-writes-").toRealPath();
        Disposer.register(getTestRootDisposable(), () -> FileUtil.delete(directory.toFile()));
        largeDocument = document(createFile("large.txt"));
    }

    public void testAWatchedFileHasItsNewContentWhenTheServerHearsOfTheChange() throws Exception {
        var watched = createFile("watched.watched");
        connect(myFixture.configureByText("main.foo", "").getVirtualFile());
        // From the root of the disk, which LSP4IJ doesn't refresh: it would refresh the directory, if the pattern named
        // it, and find a file which is half written changed on disk
        var watcher = new FileSystemWatcher(Either.forRight(new RelativePattern(
                Either.forRight(directory.getRoot().toUri().toString()),
                "**/" + directory.getFileName() + "/*.watched")));
        MockLanguageServer.INSTANCE.getRemoteProxies().get(0)
                .registerCapability(new RegistrationParams(List.of(new Registration("watched",
                        "workspace/didChangeWatchedFiles",
                        new DidChangeWatchedFilesRegistrationOptions(List.of(watcher))))))
                .get(30, TimeUnit.SECONDS);
        Queue<String> contents = new ConcurrentLinkedQueue<>();
        MockLanguageServer.INSTANCE.getWorkspaceService().setWatchedFilesHandler(events -> {
            for (FileEvent event : events) {
                contents.add(read(Path.of(URI.create(event.getUri()))));
            }
        });

        List<String> expected = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            expected.add("content " + round);
            saveAfterLargeFile(document(watched), "content " + round, round);
            int count = round;
            PlatformTestUtil.waitWithEventsDispatching("the server must be told of the change",
                    () -> contents.size() >= count, 10);
        }

        assertEquals("what the server reads from disk", expected, List.copyOf(contents));
    }

    public void testAnOpenFileHasItsNewContentWhenTheServerHearsOfTheSave() throws Exception {
        var opened = createFile("opened.foo");
        myFixture.openFileInEditor(opened);
        connect(opened);

        List<String> expected = new ArrayList<>();
        List<String> contents = new ArrayList<>();
        for (int round = 1; round <= ROUNDS; round++) {
            expected.add("content " + round);
            // Read on the thread of the server, as it receives the notification
            var saved = new CompletableFuture<DidSaveTextDocumentParams>();
            var content = saved.thenApply(params -> read(Path.of(URI.create(params.getTextDocument().getUri()))));
            MockLanguageServer.INSTANCE.getTextDocumentService().setDidSaveCallback(saved);
            saveAfterLargeFile(document(opened), "content " + round, round);
            PlatformTestUtil.waitWithEventsDispatching("the server must be told of the save", content::isDone, 10);
            contents.add(content.get());
        }

        assertEquals("what the server reads from disk", expected, contents);
    }

    public void testAFailedWriteIsReportedAndOutlivesAnInterruptOfTheWait() throws Exception {
        var notifications = new ConcurrentLinkedQueue<Notification>();
        myFixture.getProject().getMessageBus().connect(getTestRootDisposable())
                .subscribe(Notifications.TOPIC, new Notifications() {
                    @Override
                    public void notify(@NotNull Notification notification) {
                        notifications.add(notification);
                    }
                });
        var started = new CountDownLatch(1);
        var goOn = new CountDownLatch(1);
        var fileSystem = new DummyFileSystem() {
            @Override
            public Path getNioPath(@NotNull VirtualFile file) {
                started.countDown();
                try {
                    goOn.await(30, TimeUnit.SECONDS);
                    // As IntelliJ does when several writes failed
                    var failures = new IllegalStateException("2 task(s) failed to execute");
                    failures.addSuppressed(new IOException("a.txt: disk full"));
                    failures.addSuppressed(new IOException("b.txt: disk full"));
                    throw failures;
                } catch (InterruptedException e) {
                    throw new IllegalStateException("the write was interrupted", e);
                }
            }
        };
        var file = fileOf(fileSystem);

        var waiting = new Thread(() -> PendingFileWrites.await(file, myFixture.getProject()), "notifications");
        waiting.start();
        assertTrue("the write must start", started.await(30, TimeUnit.SECONDS));
        // As the stop of the language server does
        waiting.interrupt();
        waiting.join(TimeUnit.SECONDS.toMillis(5));
        assertFalse("the interrupt must end the wait", waiting.isAlive());
        goOn.countDown();

        PlatformTestUtil.waitWithEventsDispatching("the user must be told of the failure",
                () -> !notifications.isEmpty(), 10);
        var content = notifications.element().getContent();
        assertTrue(content, content.contains("a.txt: disk full, b.txt: disk full"));
    }

    public void testADiskWhichDoesNotAnswerIsWaitedForOnlyOnce() throws Exception {
        var waits = new AtomicInteger();
        var answer = new CountDownLatch(1);
        var ended = new CountDownLatch(1);
        var file = fileOf(new DummyFileSystem() {
            @Override
            public Path getNioPath(@NotNull VirtualFile file) {
                waits.incrementAndGet();
                try {
                    answer.await(1, TimeUnit.MINUTES);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                ended.countDown();
                return null;
            }
        });
        try {
            PendingFileWrites.await(file, myFixture.getProject(), 100);
            // It would wait for the minute
            PendingFileWrites.await(file, myFixture.getProject(), TimeUnit.MINUTES.toMillis(2));
            assertEquals(1, waits.get());
        } finally {
            answer.countDown();
        }
        assertTrue("the first one ends", ended.await(30, TimeUnit.SECONDS));

        PlatformTestUtil.waitWithEventsDispatching("the disk answers again, so it is waited for again", () -> {
            PendingFileWrites.await(file, myFixture.getProject(), 10_000);
            return waits.get() == 2;
        }, 10);
    }

    private static VirtualFile fileOf(VirtualFileSystem fileSystem) {
        return new LightVirtualFile("saved.txt") {
            @Override
            public @NotNull VirtualFileSystem getFileSystem() {
                return fileSystem;
            }

            @Override
            public boolean isInLocalFileSystem() {
                return true;
            }
        };
    }

    private void saveAfterLargeFile(Document document, String content, int round) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> {
            largeDocument.setText(String.valueOf((char) ('a' + round)).repeat(LARGE_FILE_SIZE));
            document.setText(content);
        });
        FileDocumentManager.getInstance().saveDocument(largeDocument);
        FileDocumentManager.getInstance().saveDocument(document);
    }

    private void connect(VirtualFile file) throws Exception {
        var psiFile = PsiManager.getInstance(myFixture.getProject()).findFile(file);
        assertNotNull(file.getName(), psiFile);
        assertFalse("the file must have a language server", LanguageServiceAccessor.getInstance(myFixture.getProject())
                .getLanguageServers(psiFile, null, null).get(30, TimeUnit.SECONDS).isEmpty());
    }

    private VirtualFile createFile(String name) throws IOException {
        var file = LocalFileSystem.getInstance()
                .refreshAndFindFileByNioFile(Files.writeString(directory.resolve(name), "content 0"));
        assertNotNull(name, file);
        return file;
    }

    private static Document document(VirtualFile file) {
        var document = FileDocumentManager.getInstance().getDocument(file);
        assertNotNull(file.getName(), document);
        return document;
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
