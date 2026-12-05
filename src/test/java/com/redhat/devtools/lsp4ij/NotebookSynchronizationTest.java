/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.PlatformTestUtil;
import com.redhat.devtools.lsp4ij.fixtures.LSPCodeInsightFixtureTestCase;
import com.redhat.devtools.lsp4ij.internal.capabilities.ClientCapabilitiesFactory;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.mock.MockLanguageServer;
import com.redhat.devtools.lsp4ij.internal.notebook.IDENotebookCell;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookCellsProvider;
import org.eclipse.lsp4j.*;
import org.jetbrains.annotations.NotNull;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * A Jupyter notebook is synchronized with a language server whose notebookDocumentSync selects it as a notebook
 * document, and not as a text document.
 */
public class NotebookSynchronizationTest extends LSPCodeInsightFixtureTestCase {

    private static final String TEXT = "#%%\na = 1\n#%%\nb = a";

    /**
     * Cells as the IDE has them, read from the markers; the ID of a cell is the first character of its text.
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
                boolean code = !lines[i].startsWith("#%% md");
                cells.add(new IDENotebookCell("id" + lines[i + 1].charAt(0), code, code ? "python" : "markdown",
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
        replace("#%%\na = 2\n#%% md\nnote\n#%%\nb = a");

        var structure = await(DidChangeNotebookDocumentParams.class).getChange().getCells().getStructure();
        assertEquals(1, structure.getArray().getStart());
        assertEquals(0, structure.getArray().getDeleteCount());
        assertEquals(NotebookCellKind.Markup, structure.getArray().getCells().get(0).getKind());
        assertEquals("note", structure.getDidOpen().get(0).getText());

        MockLanguageServer.INSTANCE.getNotebookNotifications().clear();
        replace("#%%\nb = a\n#%% md\nnote");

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

        PlatformTestUtil.waitWithEventsDispatching("the diagnostic of the cell must reach the notebook",
                () -> !diagnostics(file).isEmpty(), SERVER_START_TIMEOUT_SECONDS);
        assertEquals(new Position(3, 4), diagnostics(file).get(0).getRange().getStart());

        // A new cell above moves the cell, and its diagnostic with it
        replace("#%%\nz = 0\n" + TEXT);

        PlatformTestUtil.waitWithEventsDispatching("the diagnostic must move with its cell",
                () -> diagnostics(file).stream().anyMatch(d -> d.getRange().getStart().getLine() == 5),
                SERVER_START_TIMEOUT_SECONDS);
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
        var file = myFixture.configureByText("test.ipynb", "#%% md\nnote\n#%%\na = 1");
        awaitLanguageServers(file);
        var open = await(DidOpenNotebookDocumentParams.class);
        assertEquals("the server gets the Python cell only", 1, open.getCellTextDocuments().size());
        var diagnostic = new Diagnostic(new Range(new Position(0, 0), new Position(0, 1)), "problem");
        MockLanguageServer.INSTANCE.publishDiagnostics(
                new PublishDiagnosticsParams(open.getCellTextDocuments().get(0).getUri(), List.of(diagnostic)));
        PlatformTestUtil.waitWithEventsDispatching("the diagnostic of the cell must reach the notebook",
                () -> !diagnostics(file).isEmpty(), IN_MEMORY_TIMEOUT_SECONDS);
        assertEquals(new Position(3, 0), diagnostics(file).get(0).getRange().getStart());

        // The Markdown cell above grows: nothing changes for the server, but the Python cell moves down
        replace("#%% md\nnote\nmore\nmore\n#%%\na = 1");

        PlatformTestUtil.waitWithEventsDispatching("the diagnostic must move with its cell",
                () -> diagnostics(file).stream().anyMatch(d -> d.getRange().getStart().getLine() == 5),
                IN_MEMORY_TIMEOUT_SECONDS);
        assertFalse("the server must get no change, as none of its cells changed",
                MockLanguageServer.INSTANCE.getNotebookNotifications().stream()
                        .anyMatch(DidChangeNotebookDocumentParams.class::isInstance));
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

        var file = myFixture.configureByText("test.ipynb", TEXT);

        assertEquals(1, awaitLanguageServers(file).size());
        assertTrue(MockLanguageServer.INSTANCE.getNotebookNotifications().isEmpty());
    }

    public void testASelectorWithAPatternWhichDoesNotMatchLeavesATextDocument() throws Exception {
        serverSelectsNotebooksMatching("**/other/*.ipynb");

        var file = myFixture.configureByText("test.ipynb", TEXT);

        assertEquals(1, awaitLanguageServers(file).size());
        assertTrue(MockLanguageServer.INSTANCE.getNotebookNotifications().isEmpty());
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
        assertEquals(new Position(3, 4), diagnostics(file).get(0).getRange().getStart());
    }

    public void testANotebookWhoseCellsAreNotReadyIsOpenedAtALaterChange() throws Exception {
        var ready = new AtomicBoolean();
        var cells = new FakeCellsProvider();
        NotebookSupport.setCellsProviderForTests((project, document) ->
                ready.get() ? cells.getCells(project, document) : null);
        serverSelectsNotebooks();
        var file = myFixture.configureByText("test.ipynb", TEXT);
        awaitLanguageServers(file);
        assertTrue(MockLanguageServer.INSTANCE.getNotebookNotifications().isEmpty());

        ready.set(true);
        replace(TEXT.replace("a = 1", "a = 2"));

        var open = await(DidOpenNotebookDocumentParams.class);
        assertEquals(List.of("a = 2", "b = a"),
                open.getCellTextDocuments().stream().map(TextDocumentItem::getText).toList());
        assertEquals("the didOpen has the change already", 1,
                MockLanguageServer.INSTANCE.getNotebookNotifications().size());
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
