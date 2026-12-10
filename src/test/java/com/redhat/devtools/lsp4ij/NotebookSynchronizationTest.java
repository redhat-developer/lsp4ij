/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.lang.Language;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.util.WaitFor;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupportBase;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.capabilities.ClientCapabilitiesFactory;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.internal.notebook.IDENotebookCell;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookCellsProvider;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSynchronization;
import org.eclipse.lsp4j.Diagnostic;
import org.eclipse.lsp4j.DidChangeNotebookDocumentParams;
import org.eclipse.lsp4j.DidCloseNotebookDocumentParams;
import org.eclipse.lsp4j.DidOpenNotebookDocumentParams;
import org.eclipse.lsp4j.DidSaveNotebookDocumentParams;
import org.eclipse.lsp4j.InlayHintParams;
import org.eclipse.lsp4j.NotebookCell;
import org.eclipse.lsp4j.NotebookCellKind;
import org.eclipse.lsp4j.NotebookDocumentFilter;
import org.eclipse.lsp4j.NotebookDocumentSyncRegistrationOptions;
import org.eclipse.lsp4j.NotebookSelector;
import org.eclipse.lsp4j.NotebookSelectorCell;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.PublishDiagnosticsParams;
import org.eclipse.lsp4j.Range;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TextDocumentItem;
import org.eclipse.lsp4j.TextDocumentSyncKind;
import org.eclipse.lsp4j.TextDocumentSyncOptions;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.management.ManagementFactory;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * A Jupyter notebook is synchronized with a language server whose notebookDocumentSync selects it as a notebook
 * document, and not as a text document.
 */
public class NotebookSynchronizationTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "#%% a\na = 1\n#%% b\nb = a";

    /**
     * Cells as the IDE has them, read from the markers: "#%% id" starts a code cell and "#%% md id" a Markdown cell.
     */
    private static final class FakeCellsProvider implements NotebookCellsProvider {
        @Override
        public List<IDENotebookCell> getCells(@NotNull Project project, @NotNull Document document) {
            String[] lines = document.getText().split("\n", -1);
            List<IDENotebookCell> cells = new ArrayList<>();
            for (int i = 0; i < lines.length; i++) {
                if (!lines[i].startsWith("#%%")) {
                    continue;
                }
                int end = i + 1;
                while (end < lines.length && !lines[end].startsWith("#%%")) {
                    end++;
                }
                String[] marker = lines[i].split(" ");
                boolean code = !marker[1].equals("md");
                cells.add(new IDENotebookCell(marker[marker.length - 1], code, code ? "python" : "markdown", null,
                        i + 1, end - 1));
            }
            return cells;
        }
    }

    public NotebookSynchronizationTest() {
        super("*.ipynb");
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            super.tearDown();
        } finally {
            NotebookSupport.setCellsProviderForTests(null);
        }
    }

    public void testTheNotebookIsOpenedAsANotebookOnly() throws Exception {
        notebookServer();

        var file = myFixture.configureByText("test.ipynb", TEXT);
        var servers = awaitLanguageServers(file);

        assertTrue("the server must get no request about the notebook as a text document", servers.isEmpty());
        var open = await(DidOpenNotebookDocumentParams.class);
        assertEquals("jupyter-notebook", open.getNotebookDocument().getNotebookType());
        assertEquals(2, open.getNotebookDocument().getCells().size());
        assertEquals(List.of("a = 1", "b = a"),
                open.getCellTextDocuments().stream().map(TextDocumentItem::getText).toList());
        assertTrue(open.getCellTextDocuments().get(0).getUri().startsWith("vscode-notebook-cell:"));
        assertFalse("the notebook must not be opened as a text document too", isOpenedAsText());
    }

    public void testChangesOfTheCellsAreSent() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var open = await(DidOpenNotebookDocumentParams.class);
        var first = open.getCellTextDocuments().get(0).getUri();
        var second = open.getCellTextDocuments().get(1).getUri();

        replace(TEXT.replace("a = 1", "a = 2"));

        var edit = await(DidChangeNotebookDocumentParams.class).getChange().getCells();
        assertNull(edit.getStructure());
        assertEquals(1, edit.getTextContent().size());
        assertEquals(first, edit.getTextContent().get(0).getDocument().getUri());
        assertEquals("a = 2", edit.getTextContent().get(0).getChanges().get(0).getText());

        MockLanguageServer.INSTANCE.getNotebookNotifications().clear();
        replace("#%% a\na = 2\n#%% md n\nnote\n#%% b\nb = a");

        var structure = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertEquals(1, structure.getArray().getStart());
        assertEquals(0, structure.getArray().getDeleteCount());
        assertEquals(NotebookCellKind.Markup, structure.getArray().getCells().get(0).getKind());
        assertEquals("note", structure.getDidOpen().get(0).getText());
        // Above the versions of the other cells: a URI which comes back never gets an earlier version
        int version = structure.getDidOpen().get(0).getVersion();
        assertTrue(version > edit.getTextContent().get(0).getDocument().getVersion());
        assertTrue(open.getCellTextDocuments().stream().allMatch(cell -> version > cell.getVersion()));

        MockLanguageServer.INSTANCE.getNotebookNotifications().clear();
        replace("#%% b\nb = a\n#%% md n\nnote");

        var removal = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertEquals("a cell keeps its URI when it moves", second, removal.getArray().getCells().get(0).getDocument());
        assertEquals(List.of(first), removal.getDidClose().stream().map(TextDocumentIdentifier::getUri).toList());
    }

    public void testDiagnosticsOfACellAreShownAtItsLines() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var second = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(1).getUri();

        var diagnostic = new Diagnostic(new Range(new Position(0, 4), new Position(0, 5)), "problem in cell 2");
        MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(second, List.of(diagnostic)));

        awaitDiagnosticLines(file, 3);
        assertEquals(new Range(new Position(3, 4), new Position(3, 5)), diagnostics(file).get(0).getRange());

        // A new cell above moves the cell, and its diagnostic with it
        replace("#%% z\nz = 0\n" + TEXT);

        awaitDiagnosticLines(file, 5);
    }

    public void testDiagnosticsWithAnotherVersionThanTheCellAreShown() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var second = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(1).getUri();

        // As basedpyright 1.40.2 after cells were added or removed: the version isn't the one of the cell
        var diagnostic = new Diagnostic(new Range(new Position(0, 4), new Position(0, 5)), "problem in cell 2");
        MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(second, List.of(diagnostic), 8));

        PlatformTestUtil.waitWithEventsDispatching("the diagnostic of the cell must be shown",
                () -> !diagnostics(file).isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testDiagnosticsFollowTheirCellBelowACellWhichTheServerDoesNotGet() throws Exception {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setNotebook("jupyter-notebook");
            selector.setCells(List.of(new NotebookSelectorCell("python")));
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });
        var file = myFixture.configureByText("test.ipynb", "#%% md n\nnote\n#%% a\na = 1");
        awaitLanguageServers(file);
        var open = await(DidOpenNotebookDocumentParams.class);
        assertEquals("the server gets the Python cell only", 1, open.getCellTextDocuments().size());
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
        MockLanguageServer.INSTANCE.publishDiagnostics(
                new PublishDiagnosticsParams(open.getCellTextDocuments().get(0).getUri(), List.of(diagnostic)));
        awaitDiagnosticLines(file, 3);

        // The Markdown cell above grows: nothing changes for the server, but the Python cell moves down
        replace("#%% md n\nnote\nmore\nmore\n#%% a\na = 1");

        awaitDiagnosticLines(file, 5);
        // A later change of the Python cell: the only one that the server gets
        replace("#%% md n\nnote\nmore\nmore\n#%% a\na = 2");
        PlatformTestUtil.waitWithEventsDispatching("the change of the Python cell must be sent",
                () -> MockLanguageServer.INSTANCE.getNotebookNotifications().stream()
                        .filter(DidChangeNotebookDocumentParams.class::isInstance)
                        .map(DidChangeNotebookDocumentParams.class::cast)
                        .map(change -> change.getChange().getCells().getTextContent())
                        .anyMatch(content -> content != null
                                && "a = 2".equals(content.get(0).getChanges().get(0).getText())),
                SERVER_START_TIMEOUT_SECONDS);
        assertEquals("the server must get no change for the Markdown cell, which it doesn't have",
                List.of(DidOpenNotebookDocumentParams.class, DidChangeNotebookDocumentParams.class),
                MockLanguageServer.INSTANCE.getNotebookNotifications().stream().map(Object::getClass).toList());
    }

    public void testSaveAndCloseAreSent() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);

        replace(TEXT + "\n");
        FileDocumentManager.getInstance().saveDocument(myFixture.getEditor().getDocument());

        await(DidSaveNotebookDocumentParams.class);

        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .iterator().next();
        wrapper.disconnect(file.getVirtualFile(), false);

        assertEquals(2, await(DidCloseNotebookDocumentParams.class).getCellTextDocuments().size());
    }

    public void testWithoutTheNotebookSupportOfTheIDEItIsATextDocument() throws Exception {
        NotebookSupport.setNoCellsProviderForTests();
        serverSelectsNotebooks();
        assertNull(ClientCapabilitiesFactory.create(null).getNotebookDocument());

        var file = myFixture.configureByText("test.ipynb", TEXT);

        assertEquals(1, awaitLanguageServers(file).size());
        PlatformTestUtil.waitWithEventsDispatching("the text document must be opened",
                NotebookSynchronizationTest::isOpenedAsText, SERVER_START_TIMEOUT_SECONDS);
        assertTrue(MockLanguageServer.INSTANCE.getNotebookNotifications().isEmpty());
    }

    public void testAServerWithoutNotebookSyncGetsATextDocument() throws Exception {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset();
        assertNotNull(ClientCapabilitiesFactory.create(null).getNotebookDocument());

        assertOpenedAsTextOnly();
    }

    public void testASelectorWithAPatternWhichDoesNotMatchLeavesATextDocument() throws Exception {
        serverSelectsNotebooksMatching("**/other/*.ipynb");

        assertOpenedAsTextOnly();
    }

    public void testASelectorWithAPatternWhichMatchesOpensTheNotebook() throws Exception {
        serverSelectsNotebooksMatching("**/*.ipynb");

        var file = myFixture.configureByText("test.ipynb", TEXT);

        assertTrue(awaitLanguageServers(file).isEmpty());
        await(DidOpenNotebookDocumentParams.class);
    }

    public void testDiagnosticsOfACellUriWhichTheServerEncodesItsOwnWayAreShown() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var second = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(1).getUri();
        var encoded = second.replaceFirst(":/+", ":///").replace(".ipynb", "%2Eipynb");

        var diagnostic = new Diagnostic(new Range(new Position(0, 4), new Position(0, 5)), "problem in cell 2");
        MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(encoded, List.of(diagnostic)));

        PlatformTestUtil.waitWithEventsDispatching("the diagnostic of the cell must be shown",
                () -> !diagnostics(file).isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(List.of(new Range(new Position(3, 4), new Position(3, 5))),
                diagnostics(file).stream().map(Diagnostic::getRange).toList());
    }

    public void testWhenTheIDEGivesNoCellsTheNotebookIsATextDocument() throws Exception {
        NotebookSupport.setCellsProviderForTests((project, document) -> null);
        serverSelectsNotebooks();

        assertOpenedAsTextOnly();
    }

    public void testWhenTheNotebookAPIOfTheIDEIsAnotherOneTheNotebookIsATextDocument() throws Exception {
        NotebookSupport.setCellsProviderForTests((project, document) -> {
            throw new NoSuchMethodError("NotebookCellLines$Interval.getType()");
        });
        serverSelectsNotebooks();

        assertOpenedAsTextOnly();
    }

    public void testWhenTheNotebookAPIFailsTheNotebookIsATextDocument() throws Exception {
        NotebookSupport.setCellsProviderForTests((project, document) -> {
            throw new IllegalStateException("Failed requirement.");
        });
        serverSelectsNotebooks();

        assertOpenedAsTextOnly();
        assertNotNull("the support must stay on for the other notebooks", NotebookSupport.getCellsProvider());
    }

    public void testACancellationOfTheReadOfTheCellsIsNotCaught() {
        var file = myFixture.addFileToProject("cancelled.ipynb", TEXT);
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        var synchronization = synchronization(file, (project, d) -> {
            throw new ProcessCanceledException();
        }, language -> null);

        assertThrows(ProcessCanceledException.class,
                () -> synchronization.open(myFixture.getProject(), document, 1));
    }

    public void testAnOpenNotebookBecomesATextDocumentOnceItsCellsCantBeRead() throws Exception {
        var anotherApi = new AtomicBoolean();
        var cells = new FakeCellsProvider();
        NotebookSupport.setCellsProviderForTests((project, document) -> {
            if (anotherApi.get()) {
                throw new NoSuchMethodError("NotebookCellLines$Interval.getLanguage()");
            }
            return cells.getCells(project, document);
        });
        serverSelectsNotebooks();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var first = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(0).getUri();
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
        MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(first, List.of(diagnostic)));
        awaitDiagnosticLines(file, 1);

        anotherApi.set(true);
        replace(TEXT.replace("a = 1", "a = 2"));

        assertEquals(2, await(DidCloseNotebookDocumentParams.class).getCellTextDocuments().size());
        PlatformTestUtil.waitWithEventsDispatching("the text document must be opened",
                NotebookSynchronizationTest::isOpenedAsText, SERVER_START_TIMEOUT_SECONDS);
        awaitDiagnosticLines(file);

        replace(TEXT.replace("a = 1", "a = 3"));

        PlatformTestUtil.waitWithEventsDispatching("the change of the text document must be sent",
                () -> MockLanguageServer.INSTANCE.getNotifications().contains("didChange"),
                SERVER_START_TIMEOUT_SECONDS);
        assertEquals(List.of(DidOpenNotebookDocumentParams.class, DidCloseNotebookDocumentParams.class),
                MockLanguageServer.INSTANCE.getNotebookNotifications().stream().map(Object::getClass).toList());
    }

    public void testASelectorOfCellsWithoutAMatchingCellLeavesATextDocument() throws Exception {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setCells(List.of(new NotebookSelectorCell("julia")));
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });

        assertOpenedAsTextOnly();
    }

    public void testATextDocumentBecomesANotebookOnceItHasASelectedCell() throws Exception {
        serverSelectsPythonCells();
        var file = myFixture.configureByText("test.ipynb", "#%% md n\nnote");
        awaitLanguageServers(file);
        PlatformTestUtil.waitWithEventsDispatching("the text document must be opened",
                NotebookSynchronizationTest::isOpenedAsText, SERVER_START_TIMEOUT_SECONDS);

        replace("#%% md n\nnote\n#%% a\na = 1");

        assertEquals(List.of("a = 1"), await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().stream()
                .map(TextDocumentItem::getText).toList());
        assertEquals("the text document must be closed", 1, MockLanguageServer.INSTANCE.getTextDocumentService()
                .getOpenCloseNotifications().stream().filter(notification -> !notification.open()).count());
    }

    public void testANotebookBecomesATextDocumentOnceItHasNoSelectedCell() throws Exception {
        serverSelectsPythonCells();
        var file = myFixture.configureByText("test.ipynb", "#%% md n\nnote\n#%% a\na = 1");
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);

        replace("#%% md n\nnote");

        assertEquals("the cell which the server has must be closed", 1,
                await(DidCloseNotebookDocumentParams.class).getCellTextDocuments().size());
        PlatformTestUtil.waitWithEventsDispatching("the text document must be opened",
                NotebookSynchronizationTest::isOpenedAsText, SERVER_START_TIMEOUT_SECONDS);
        assertEquals(List.of(DidOpenNotebookDocumentParams.class, DidCloseNotebookDocumentParams.class),
                MockLanguageServer.INSTANCE.getNotebookNotifications().stream().map(Object::getClass).toList());

        MockLanguageServer.INSTANCE.getNotebookNotifications().clear();
        replace("#%% md n\nnote\n#%% a\na = 2");

        assertEquals(List.of("a = 2"), await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().stream()
                .map(TextDocumentItem::getText).toList());
    }

    public void testAStopDuringTheSwitchOfANotebookDoesNotStartTheServerAgain() throws Exception {
        serverSelectsPythonCells();
        // Without an editor, whose features would ask for the server, and start it again once it is stopped
        var file = myFixture.addFileToProject("test.ipynb", "#%% md n\nnote\n#%% a\na = 1");
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        assertNotNull(document);
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .iterator().next();
        var switchBefore = wrapper.getLastNotebookSwitch();

        CompletableFuture<Void> stopped;
        // Before it connects the file again, the switch checks under the wrapper's monitor that the start of the server
        // which it read before the didClose of the notebook is still the current one. This holds that monitor from the
        // edit until it has called stop(), as by a pause between the didClose and the didOpen of the text document
        synchronized (wrapper) {
            WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText("#%% md n\nnote"));
            await(DidCloseNotebookDocumentParams.class);
            stopped = wrapper.stop();
        }
        assertNotSame("the didClose must come from a switch", switchBefore, wrapper.getLastNotebookSwitch());
        wrapper.getLastNotebookSwitch().get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        stopped.get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS);

        assertFalse("the switch must not start the server again", wrapper.isActive());
        assertFalse("the stopped server must not get the file as a text document", isOpenedAsText());
    }

    public void testTheFeaturesOfTheFileAreAskedAgainAtTheEndOfASwitch() throws Exception {
        serverSelectsPythonCells();
        var file = myFixture.configureByText("test.ipynb", "#%% md n\nnote\n#%% a\na = 1");
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .iterator().next();
        var inlayHints = LSPFileSupport.getSupport(file).getInlayHintsSupport();
        var switchBefore = wrapper.getLastNotebookSwitch();

        replace("#%% md n\nnote");
        // As the inlay hints of the editor, asked after the edit which ends the notebook and before the switch, which
        // waits for the events of the UI thread: they go without the server, which still has the notebook, and they
        // are kept for the text of the file, which the switch doesn't change
        var identifier = new TextDocumentIdentifier(file.getVirtualFile().getUrl());
        ReadAction.run(() -> inlayHints.getInlayHints(
                new InlayHintParams(identifier, new Range(new Position(0, 0), new Position(0, 4)))));
        var duringTheSwitch = inlayHints.getFuture();
        assertNotNull(duringTheSwitch);

        PlatformTestUtil.waitWithEventsDispatching("the switch must end",
                () -> wrapper.getLastNotebookSwitch() != switchBefore && wrapper.getLastNotebookSwitch().isDone(),
                SERVER_START_TIMEOUT_SECONDS);
        // The server reads the didOpen after the switch has sent it
        PlatformTestUtil.waitWithEventsDispatching("the file must be a text document",
                NotebookSynchronizationTest::isOpenedAsText, SERVER_START_TIMEOUT_SECONDS);
        PlatformTestUtil.waitWithEventsDispatching("the inlay hints asked during the switch must be dropped",
                () -> inlayHints.getFuture() != duringTheSwitch, IN_MEMORY_TIMEOUT_SECONDS);
    }

    public void testASwitchWhoseConnectionFailsAtOnceLetsTheEndOfTheScopeReleaseTheDocument() throws Exception {
        serverSelectsPythonCells();
        var file = myFixture.addFileToProject("scoped.ipynb", "#%% md n\nnote");
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());
        try (var scope = new DocumentConnectionScope()) {
            var wrapper = accessor.getLanguageServersForScope(file, null, null, scope)
                    .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS).get(0).getServerWrapper();
            var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
            var switchBefore = wrapper.getLastNotebookSwitch();
            // As a URI support of the client which fails: the switch fails to connect the file again at once. Only for
            // the connection, so that the other users of the URI support, as the report of problems, don't log errors
            wrapper.getClientFeatures().setFileUriSupport(new FileUriSupportBase() {
                @Override
                public @Nullable URI getFileUri(@NotNull VirtualFile file) {
                    if (StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                            frame.getMethodName().equals("connectDocument")))) {
                        throw new IllegalStateException("The URI support fails");
                    }
                    return super.getFileUri(file);
                }
            });
            try {
                WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                        () -> document.setText("#%% md n\nnote\n#%% a\na = 1"));

                PlatformTestUtil.waitWithEventsDispatching("the switch must end",
                        () -> wrapper.getLastNotebookSwitch() != switchBefore
                                && wrapper.getLastNotebookSwitch().isDone(),
                        SERVER_START_TIMEOUT_SECONDS);
            } finally {
                wrapper.getClientFeatures().setFileUriSupport(FileUriSupport.DEFAULT);
            }

            scope.close();

            // The end of the last scope releases the document, so that the server can shut down when it's idle
            PlatformTestUtil.waitWithEventsDispatching("the end of the scope must release the document",
                    () -> hasNoScopedDocuments(wrapper), IN_MEMORY_TIMEOUT_SECONDS);
        }
    }

    private static boolean hasNoScopedDocuments(LanguageServerWrapper wrapper) {
        try {
            var lock = LanguageServerWrapper.class.getDeclaredField("documentsLock");
            lock.setAccessible(true);
            var scoped = LanguageServerWrapper.class.getDeclaredField("scopedDocuments");
            scoped.setAccessible(true);
            synchronized (lock.get(wrapper)) {
                return ((Map<?, ?>) scoped.get(wrapper)).isEmpty();
            }
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    public void testTheEndOfAScopeDisconnectsADocumentWhichWasConnectedAgain() throws Exception {
        serverSelectsPythonCells();
        var file = myFixture.addFileToProject("scoped.ipynb", "#%% md n\nnote");
        var accessor = LanguageServiceAccessor.getInstance(myFixture.getProject());
        try (var scope = new DocumentConnectionScope()) {
            var wrapper = accessor.getLanguageServersForScope(file, null, null, scope)
                    .get(SERVER_START_TIMEOUT_SECONDS, TimeUnit.SECONDS).get(0).getServerWrapper();
            var uri = wrapper.toUri(file.getVirtualFile());
            var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());

            WriteCommandAction.runWriteCommandAction(myFixture.getProject(),
                    () -> document.setText("#%% md n\nnote\n#%% a\na = 1"));

            await(DidOpenNotebookDocumentParams.class);
            PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
            assertNotNull("the scope must keep the notebook connected", wrapper.getOpenedDocument(uri));

            scope.close();

            await(DidCloseNotebookDocumentParams.class);
            assertNull(wrapper.getOpenedDocument(uri));
        }
    }

    public void testDiagnosticsOfACellDontWaitForTheLockOfTheDocuments() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var first = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(0).getUri();
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .iterator().next();
        var field = LanguageServerWrapper.class.getDeclaredField("documentsLock");
        field.setAccessible(true);
        var documentsLock = field.get(wrapper);
        var held = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        // As a move, which holds the lock in its write action: the URI support, which can wait for that write action,
        // must not be asked under the lock
        var holder = new Thread(() -> {
            synchronized (documentsLock) {
                held.countDown();
                try {
                    released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        holder.start();
        try {
            assertTrue(held.await(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
            MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(first, List.of(diagnostic)));

            // Without dispatching the events of the UI thread: some, as the release of a connection scope, take the
            // lock, which is only released once the diagnostics are there
            new WaitFor(IN_MEMORY_TIMEOUT_SECONDS * 1000) {
                @Override
                protected boolean condition() {
                    return !diagnostics(file).isEmpty();
                }
            };
            assertEquals(List.of(1), diagnostics(file).stream().map(d -> d.getRange().getStart().getLine()).toList());
        } finally {
            released.countDown();
            holder.join();
        }
    }

    public void testTheCellDiagnosticsPublishedWhileAnUpdateRunsAreTakenByOneUpdate() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var cells = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments();
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .iterator().next();
        var synchronizer = wrapper.getOpenedDocument(wrapper.toUri(file.getVirtualFile())).getSynchronizer();
        var updateLock = field(synchronizer, "notebookDiagnosticsLock");
        var scheduled = (AtomicBoolean) field(synchronizer, "notebookDiagnosticsScheduled");
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
        var held = new CountDownLatch(1);
        var released = new CountDownLatch(1);
        // As an update of the diagnostics which runs
        var running = new Thread(() -> {
            synchronized (updateLock) {
                held.countDown();
                try {
                    released.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });
        running.start();
        try {
            assertTrue(held.await(IN_MEMORY_TIMEOUT_SECONDS, TimeUnit.SECONDS));
            assertTrue(synchronizer.publishCellDiagnostics(
                    new PublishDiagnosticsParams(cells.get(0).getUri(), List.of(diagnostic))));
            PlatformTestUtil.waitWithEventsDispatching("the next update must wait for the one which runs",
                    () -> isAThreadBlockedOn(updateLock), IN_MEMORY_TIMEOUT_SECONDS);

            // The update which waits takes the publications meanwhile, which schedule no other one
            assertTrue("the update which waits must still be scheduled", scheduled.get());
            assertTrue(synchronizer.publishCellDiagnostics(
                    new PublishDiagnosticsParams(cells.get(1).getUri(), List.of(diagnostic))));
        } finally {
            released.countDown();
            running.join();
        }
        awaitDiagnosticLines(file, 1, 3);
    }

    private static boolean isAThreadBlockedOn(Object lock) {
        return Arrays.stream(ManagementFactory.getThreadMXBean().dumpAllThreads(true, false))
                .anyMatch(info -> info.getThreadState() == Thread.State.BLOCKED && info.getLockInfo() != null
                        && info.getLockInfo().getIdentityHashCode() == System.identityHashCode(lock));
    }

    private static Object field(Object owner, String name) throws ReflectiveOperationException {
        var field = owner.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(owner);
    }

    public void testANotebookSelectorOpensANotebookWithoutACellOfItsLanguages() throws Exception {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setNotebook("jupyter-notebook");
            selector.setCells(List.of(new NotebookSelectorCell("python")));
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });
        var file = myFixture.configureByText("test.ipynb", "#%% md n\nnote");

        assertTrue(awaitLanguageServers(file).isEmpty());
        assertTrue(await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().isEmpty());
    }

    public void testANotebookSelectorKeepsTheNotebookOpenWithoutACellOfItsLanguages() throws Exception {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setNotebook("jupyter-notebook");
            selector.setCells(List.of(new NotebookSelectorCell("python")));
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });
        var file = myFixture.configureByText("test.ipynb", "#%% md n\nnote\n#%% a\na = 1");
        awaitLanguageServers(file);
        var cell = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(0).getUri();

        replace("#%% md n\nnote");

        var structure = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertEquals(List.of(cell), structure.getDidClose().stream().map(TextDocumentIdentifier::getUri).toList());

        // A later change, which a notebook closed meanwhile would not get
        replace("#%% md n\nnote\n#%% a\na = 2");

        PlatformTestUtil.waitWithEventsDispatching("the change which adds the cell again must be sent",
                () -> MockLanguageServer.INSTANCE.getNotebookNotifications().stream()
                        .filter(DidChangeNotebookDocumentParams.class::isInstance).count() == 2,
                SERVER_START_TIMEOUT_SECONDS);
        assertEquals(List.of(DidOpenNotebookDocumentParams.class, DidChangeNotebookDocumentParams.class,
                        DidChangeNotebookDocumentParams.class),
                MockLanguageServer.INSTANCE.getNotebookNotifications().stream().map(Object::getClass).toList());
    }

    public void testDiagnosticsBeyondTheEndOfACellDontReachTheNextCell() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var first = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments().get(0).getUri();

        // As computed for a longer, older text of the cell
        var beyond = new Diagnostic(new Range(new Position(2, 0), new Position(2, 1)), "beyond the cell");
        var reaching = new Diagnostic(new Range(new Position(0, 2), new Position(3, 1)), "ends beyond the cell");
        MockLanguageServer.INSTANCE.publishDiagnostics(new PublishDiagnosticsParams(first, List.of(beyond, reaching)));

        PlatformTestUtil.waitWithEventsDispatching("the diagnostic of the cell must be shown",
                () -> !diagnostics(file).isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(List.of(new Range(new Position(1, 2), new Position(1, 5))),
                diagnostics(file).stream().map(Diagnostic::getRange).toList());
    }

    public void testDiagnosticsOfTwoCellsAreReplacedClearedAndRemovedWithTheirCell() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var cells = await(DidOpenNotebookDocumentParams.class).getCellTextDocuments();
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");

        MockLanguageServer.INSTANCE.publishDiagnostics(
                new PublishDiagnosticsParams(cells.get(0).getUri(), List.of(diagnostic)));
        MockLanguageServer.INSTANCE.publishDiagnostics(
                new PublishDiagnosticsParams(cells.get(1).getUri(), List.of(diagnostic)));
        awaitDiagnosticLines(file, 1, 3);

        MockLanguageServer.INSTANCE.publishDiagnostics(
                new PublishDiagnosticsParams(cells.get(0).getUri(), List.of()));
        awaitDiagnosticLines(file, 3);

        replace("#%% a\na = 1");
        awaitDiagnosticLines(file);

        // The cell comes back without its diagnostics, until the server publishes them again
        MockLanguageServer.INSTANCE.getNotebookNotifications().clear();
        replace(TEXT);
        await(DidChangeNotebookDocumentParams.class);
        MockLanguageServer.INSTANCE.publishDiagnostics(
                new PublishDiagnosticsParams(cells.get(0).getUri(), List.of(diagnostic)));
        awaitDiagnosticLines(file, 1);
    }

    public void testASaveWithAPendingChangeIsSentAfterTheChange() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        var open = await(DidOpenNotebookDocumentParams.class);

        replace(TEXT.replace("a = 1", "a = 2"));
        FileDocumentManager.getInstance().saveDocument(myFixture.getEditor().getDocument());

        await(DidSaveNotebookDocumentParams.class);
        var notifications = MockLanguageServer.INSTANCE.getNotebookNotifications();
        assertEquals(List.of(DidOpenNotebookDocumentParams.class, DidChangeNotebookDocumentParams.class,
                        DidSaveNotebookDocumentParams.class),
                notifications.stream().map(Object::getClass).toList());
        var change = await(DidChangeNotebookDocumentParams.class);
        assertTrue(change.getNotebookDocument().getVersion() > open.getNotebookDocument().getVersion());
        assertTrue(change.getChange().getCells().getTextContent().get(0).getDocument().getVersion()
                > open.getCellTextDocuments().get(0).getVersion());
    }

    public void testNoChangeIsSentAfterTheCloseOfANotebookWithAPendingChange() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);
        var wrapper = LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers()
                .iterator().next();

        replace(TEXT.replace("a = 1", "a = 2"));
        wrapper.disconnect(file.getVirtualFile(), false);

        await(DidCloseNotebookDocumentParams.class);
        PlatformTestUtil.dispatchAllEventsInIdeEventQueue();
        // Connected again: a change of the closed notebook would come before this didOpen
        awaitLanguageServers(file);
        PlatformTestUtil.waitWithEventsDispatching("the notebook must be opened again",
                () -> MockLanguageServer.INSTANCE.getNotebookNotifications().stream()
                        .filter(DidOpenNotebookDocumentParams.class::isInstance).count() == 2,
                SERVER_START_TIMEOUT_SECONDS);
        assertEquals(List.of(DidOpenNotebookDocumentParams.class, DidCloseNotebookDocumentParams.class,
                        DidOpenNotebookDocumentParams.class),
                MockLanguageServer.INSTANCE.getNotebookNotifications().stream().map(Object::getClass).toList());
    }

    public void testTheSpliceOfAStructureChangeGivesTheNewCells() {
        var file = myFixture.addFileToProject("splice.ipynb", "#%% a\n1\n#%% b\n2\n#%% c\n3");
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        var synchronization = synchronization(file, new FakeCellsProvider(), language -> null);
        var cells = new ArrayList<>(synchronization.open(myFixture.getProject(), document, 1).getNotebookDocument().getCells()
                .stream().map(NotebookCell::getDocument).toList());

        // Inserted, removed and moved at the first, a middle and the last place, and empty cells
        for (var ids : List.of("x a b c", "a x b c", "a b c x", "b c", "a c", "a b", "c a b", "a c b", "b c a",
                "x y", "", "a b c")) {
            var text = new StringBuilder();
            var expected = ids.isEmpty() ? List.<String>of() : List.of(ids.split(" "));
            expected.forEach(id -> text.append("#%% ").append(id).append('\n'));
            WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText(text));

            var change = synchronization.change(myFixture.getProject(), document, 2);
            var structure = change.getChange().getCells().getStructure();
            var splice = structure.getArray();
            var range = cells.subList(splice.getStart(), splice.getStart() + splice.getDeleteCount());
            range.clear();
            cells.addAll(splice.getStart(), splice.getCells().stream().map(NotebookCell::getDocument).toList());

            assertEquals(ids, expected, cells.stream()
                    .map(uri -> uri.substring(uri.indexOf('#') + 1, uri.lastIndexOf('-'))).toList());
        }
    }

    public void testTheLanguageIdOfTheDefinitionIsUsedAndEncodedInTheCellUri() {
        var file = myFixture.addFileToProject("language.ipynb", "#%% a\n1");
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        NotebookCellsProvider provider = (project, d) -> List.of(
                new IDENotebookCell("a", true, "text", PlainTextLanguage.INSTANCE, 1, 1));

        var synchronization = synchronization(file, provider, language -> "c#");
        var cell = synchronization.open(myFixture.getProject(), document, 1).getCellTextDocuments().get(0);
        var other = synchronization(file, provider, language -> "c_").open(myFixture.getProject(), document, 1)
                .getCellTextDocuments().get(0);

        assertEquals("c#", cell.getLanguageId());
        assertTrue(cell.getUri(), cell.getUri().endsWith("#a-c%23"));
        // A cell whose language changes is another cell for the server, also when one of the two language IDs has,
        // where the other has a _, a character which a URI fragment can't hold, as the # of c#
        assertTrue(other.getUri(), other.getUri().endsWith("#a-c_"));
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
        assertTrue(synchronization.setCellDiagnostics(new PublishDiagnosticsParams(cell.getUri(), List.of(diagnostic))));
    }

    public void testDiagnosticsOfACellWithoutARangeAreLeftOut() {
        var file = myFixture.addFileToProject("malformed.ipynb", "#%% a\na = 1");
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        var synchronization = synchronization(file, new FakeCellsProvider(), language -> null);
        var cell = synchronization.open(myFixture.getProject(), document, 1).getCellTextDocuments().get(0).getUri();
        var valid = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
        // As a server may send them, which LSP4J reads without checking them
        var withoutRange = new Diagnostic();
        withoutRange.setMessage("without a range");
        var withoutEnd = new Diagnostic();
        withoutEnd.setMessage("without an end");
        withoutEnd.setRange(new Range());
        withoutEnd.getRange().setStart(new Position(0, 0));

        assertTrue(synchronization.setCellDiagnostics(new PublishDiagnosticsParams(cell,
                Arrays.asList(withoutRange, null, valid, withoutEnd))));

        assertEquals("the diagnostic which has a range must be shown",
                List.of(new Range(new Position(1, 0), new Position(1, 1))),
                synchronization.getDocumentDiagnostics().stream().map(Diagnostic::getRange).toList());
    }

    public void testDiagnosticsOfAWindowsCellUriWhichTheServerEncodesAreTaken() {
        var file = myFixture.addFileToProject("windows.ipynb", "#%% a\n1");
        var document = FileDocumentManager.getInstance().getDocument(file.getVirtualFile());
        var synchronization = synchronization(file, "file:///c:/x/a.ipynb", new FakeCellsProvider(), l -> null);
        synchronization.open(myFixture.getProject(), document, 1);
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");

        assertTrue(synchronization.setCellDiagnostics(new PublishDiagnosticsParams(
                "vscode-notebook-cell:/c%3A/x/a.ipynb#a-python", List.of(diagnostic))));
        assertFalse(synchronization.setCellDiagnostics(new PublishDiagnosticsParams(
                "vscode-notebook-cell:/c%3A/x/a.ipynb#b-python", List.of(diagnostic))));
    }

    private static NotebookSynchronization synchronization(PsiFile file, NotebookCellsProvider provider,
                                                           Function<Language, String> languageIds) {
        return synchronization(file, LSPIJUtils.toUri(file.getVirtualFile()).toString(), provider, languageIds);
    }

    private static NotebookSynchronization synchronization(PsiFile file, String uri, NotebookCellsProvider provider,
                                                           Function<Language, String> languageIds) {
        NotebookSupport.setCellsProviderForTests(provider);
        var capabilities = new ServerCapabilities();
        var selector = new NotebookSelector();
        selector.setNotebook("jupyter-notebook");
        capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
        var versions = new AtomicInteger();
        return NotebookSupport.createSynchronization(file.getVirtualFile(), uri, capabilities,
                versions::incrementAndGet, languageIds);
    }

    private void awaitDiagnosticLines(PsiFile file, Integer... lines) {
        var expected = List.of(lines);
        PlatformTestUtil.waitWithEventsDispatching("the diagnostics must be at the lines " + expected,
                () -> expected.equals(diagnostics(file).stream()
                        .map(d -> d.getRange().getStart().getLine()).sorted().toList()),
                IN_MEMORY_TIMEOUT_SECONDS);
    }

    private void assertOpenedAsTextOnly() throws Exception {
        var file = myFixture.configureByText("test.ipynb", TEXT);

        assertEquals(1, awaitLanguageServers(file).size());
        PlatformTestUtil.waitWithEventsDispatching("the text document must be opened",
                NotebookSynchronizationTest::isOpenedAsText, SERVER_START_TIMEOUT_SECONDS);
        assertTrue(MockLanguageServer.INSTANCE.getNotebookNotifications().isEmpty());
    }

    public void testSaveAfterTheChangesWereSent() throws Exception {
        notebookServer();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);
        replace(TEXT.replace("a = 1", "a = 2"));
        await(DidChangeNotebookDocumentParams.class);

        FileDocumentManager.getInstance().saveDocument(myFixture.getEditor().getDocument());

        await(DidSaveNotebookDocumentParams.class);
    }

    public void testSaveIsSentToAServerWhichAsksOnlyForTheSaveOfNotebooks() throws Exception {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var textSync = new TextDocumentSyncOptions();
            textSync.setOpenClose(true);
            textSync.setChange(TextDocumentSyncKind.Full);
            capabilities.setTextDocumentSync(textSync);
            var selector = new NotebookSelector();
            selector.setNotebook("jupyter-notebook");
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector), true));
            return capabilities;
        });
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        await(DidOpenNotebookDocumentParams.class);
        replace(TEXT.replace("a = 1", "a = 2"));
        await(DidChangeNotebookDocumentParams.class);

        FileDocumentManager.getInstance().saveDocument(myFixture.getEditor().getDocument());

        await(DidSaveNotebookDocumentParams.class);
    }

    public void testASelectorWithARelativePatternWhichMatchesOpensTheNotebook() throws Exception {
        var file = notebookSelectedRelativeToItsFolder("*.ipynb");

        assertTrue(awaitLanguageServers(file).isEmpty());
        await(DidOpenNotebookDocumentParams.class);
    }

    public void testASelectorWithARelativePatternWhichDoesNotMatchLeavesATextDocument() throws Exception {
        var file = notebookSelectedRelativeToItsFolder("other/*.ipynb");

        assertEquals(1, awaitLanguageServers(file).size());
        assertTrue(MockLanguageServer.INSTANCE.getNotebookNotifications().isEmpty());
    }

    private PsiFile notebookSelectedRelativeToItsFolder(String pattern) {
        var file = myFixture.addFileToProject("notebooks/test.ipynb", TEXT);
        var folder = LSPIJUtils.toUri(file.getVirtualFile().getParent()).toString();
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var relative = new RelativePattern();
            relative.setBaseUri(folder);
            relative.setPattern(pattern);
            var filter = new NotebookDocumentFilter();
            filter.setPattern(relative);
            var selector = new NotebookSelector();
            selector.setNotebook(filter);
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });
        myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
        return file;
    }

    private static void serverSelectsNotebooksMatching(String pattern) {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var filter = new NotebookDocumentFilter();
            filter.setPattern(pattern);
            var selector = new NotebookSelector();
            selector.setNotebook(filter);
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });
    }

    private static boolean isOpenedAsText() {
        return MockLanguageServer.INSTANCE.getNotifications().stream().anyMatch(n -> n.startsWith("didOpen:"));
    }

    private static void notebookServer() {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        serverSelectsNotebooks();
    }

    // As Ruff: the selector names the language of the cells only
    private static void serverSelectsPythonCells() {
        NotebookSupport.setCellsProviderForTests(new FakeCellsProvider());
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setCells(List.of(new NotebookSelectorCell("python")));
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector)));
            return capabilities;
        });
    }

    private static void serverSelectsNotebooks() {
        MockLanguageServer.reset(() -> {
            var capabilities = MockLanguageServer.defaultServerCapabilities();
            var selector = new NotebookSelector();
            selector.setNotebook("jupyter-notebook");
            capabilities.setNotebookDocumentSync(new NotebookDocumentSyncRegistrationOptions(List.of(selector), true));
            return capabilities;
        });
    }

    private void replace(String text) {
        var document = myFixture.getEditor().getDocument();
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> document.setText(text));
    }

    private static <T> T await(Class<T> type) {
        PlatformTestUtil.waitWithEventsDispatching("the server must receive " + type.getSimpleName(),
                () -> MockLanguageServer.INSTANCE.getNotebookNotifications().stream().anyMatch(type::isInstance),
                SERVER_START_TIMEOUT_SECONDS);
        return MockLanguageServer.INSTANCE.getNotebookNotifications().stream()
                .filter(type::isInstance).map(type::cast).findFirst().orElseThrow();
    }

    private List<Diagnostic> diagnostics(PsiFile file) {
        return LanguageServiceAccessor.getInstance(myFixture.getProject()).getStartedServers().stream()
                .flatMap(wrapper -> wrapper.getOpenedDocuments().stream())
                .filter(document -> document.getFile().equals(file.getVirtualFile()))
                .flatMap(document -> document.getDiagnostics().stream())
                .toList();
    }
}
