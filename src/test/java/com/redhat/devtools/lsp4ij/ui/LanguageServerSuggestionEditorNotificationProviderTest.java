/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.json.JsonFileType;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.LightVirtualFile;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.LSPIJEditorUtils;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.settings.ui.ServerMappingsPanel;
import com.redhat.devtools.lsp4ij.templates.ServerMappingSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Map;
import java.util.UUID;

/**
 * The banner above the editor of a file which IntelliJ opens as plain text or with TextMate suggests the bundled
 * templates which match the file.
 */
public class LanguageServerSuggestionEditorNotificationProviderTest extends BasePlatformTestCase {

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        // The bundled templates are read from the jar of LSP4IJ in the test sandbox, which is outside the roots that a
        // test may read when the checkout isn't in the user's home directory
        String templates = PathManager.getResourceRoot(LanguageServerTemplateManager.class, "/templates/lsp");
        assertNotNull(templates);
        VfsRootAccess.allowRootAccess(getTestRootDisposable(), templates);
        LanguageServerSuggestionEditorNotificationProvider.suggestDismissedAgain();
    }

    @Override
    protected void tearDown() throws Exception {
        try {
            // The dismissed templates are kept for the whole IDE
            LanguageServerSuggestionEditorNotificationProvider.suggestDismissedAgain();
            NotebookSupport.setCellsProviderForTests(null);
        } catch (Throwable e) {
            addSuppressedException(e);
        } finally {
            super.tearDown();
        }
    }

    /**
     * Dismiss in the banner of a file hides the templates which it suggests, and only them: the banner of a file of
     * another language still suggests its template, rather than no banner suggesting any template ever again (#1173).
     */
    public void testADismissedTemplateIsNoLongerSuggested_andTheOthersStillAre() {
        var erlang = erlangFile();
        var go = myFixture.addFileToProject("src/main.go", "package main\n").getVirtualFile();
        var before = templateIds(Objects.requireNonNull(
                new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), go)));
        assertContainsElements(before, "gopls");

        LanguageServerSuggestionEditorNotificationProvider.dismiss(List.of("erlang-elp"));

        assertNull("the dismissed template", new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), erlang));
        var other = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), go);
        assertNotNull("the templates of another language", other);
        assertEquals(before, templateIds(other));
    }

    public void testSuggestAgainSuggestsTheDismissedTemplates() {
        var erlang = erlangFile();
        LanguageServerSuggestionEditorNotificationProvider.dismiss(List.of("erlang-elp"));
        assertEquals(List.of("erlang-elp"), LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds());

        LanguageServerSuggestionEditorNotificationProvider.suggestDismissedAgain();

        assertEquals(List.of(), LanguageServerSuggestionEditorNotificationProvider.getDismissedTemplateIds());
        var suggestion = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), erlang);
        assertNotNull(suggestion);
        assertEquals(List.of("erlang-elp"), templateIds(suggestion));
    }

    /**
     * erlang_ls is discontinued: its template says {@code "promotable": false}, so the banner of an Erlang file
     * suggests ELP, and not erlang-ls, which the New Language Server dialog still lists.
     */
    public void testTheBannerOfAnErlangFileSuggestsElpAndNotTheDiscontinuedErlangLs() {
        var file = erlangFile();

        var suggestion = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), file);

        assertNotNull("the banner of an Erlang file should suggest a template", suggestion);
        assertEquals(List.of("erlang-elp"), templateIds(suggestion));
        assertContainsElements(suggestion.patterns(), "*.erl");
        assertNotNull("the dialog still lists erlang-ls",
                LanguageServerTemplateManager.getInstance().findTemplateById("erlang-ls"));
    }

    /**
     * In an IDE without Python support, as PhpStorm or RubyMine, the banner of a Python file suggests basedpyright, which
     * maps the Python files too (#2707).
     */
    public void testTheBannerOfAPythonFileSuggestsBasedpyright() {
        PsiFile file = myFixture.addFileToProject("src/hello.py", "print('hello')\n");
        assertTextFile(file);

        var suggestion = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(),
                file.getVirtualFile());

        assertNotNull("the banner of a Python file should suggest a template", suggestion);
        assertContainsElements(templateIds(suggestion), "basedpyright");
        assertContainsElements(suggestion.patterns(), "*.py");
    }

    /**
     * A Jupyter notebook which the IDE opens as text, without notebook support, gets no banner: a language server
     * created for it would get the JSON of the notebook as a text document, as basedpyright would as Python (#2707).
     * The notebook is plain text by its own file type, since an IDE with a Jupyter file type, as IntelliJ IDEA 2026.1,
     * opens a notebook of the project as Jupyter, which gets no banner anyway.
     */
    public void testNoTemplateIsSuggestedForAJupyterNotebookWhichTheIdeOpensAsText() {
        VirtualFile notebook = new LightVirtualFile("analysis.ipynb", PlainTextFileType.INSTANCE, """
                {"cells": [], "metadata": {}, "nbformat": 4, "nbformat_minor": 5}
                """);
        PsiFile file = PsiManager.getInstance(getProject()).findFile(notebook);
        assertNotNull(file);
        assertTextFile(file);

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), notebook));
    }

    /**
     * In an IDE which opens a Jupyter notebook with its notebook support, as PyCharm does, the banner of the notebook
     * suggests basedpyright, which maps the notebooks (#2715). The notebook has a file type of the IDE, as Jupyter's,
     * which JSON stands in for here, and the IDE synchronizes its cells.
     */
    public void testTheBannerOfANotebookWhichTheIdeOpensAsANotebookSuggestsBasedpyright() {
        // The IDE reads the cells of the notebook, which has none
        NotebookSupport.setCellsProviderForTests((project, document) -> List.of());
        VirtualFile notebook = notebookOfTheIde();

        var suggestion = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), notebook);

        assertNotNull("the banner of a notebook which the IDE opens as a notebook should suggest a template", suggestion);
        assertContainsElements(templateIds(suggestion), "basedpyright");
        assertContainsElements(suggestion.patterns(), "*.ipynb");
        assertTrue("the language server created from the banner maps the notebooks only", suggestion.notebook());
    }

    /**
     * The banner of a notebook which the IDE opens as a notebook says that the language server checks it in addition to
     * the IDE's own checks, as PyCharm checks the Python of its cells itself; the banner of another file is unchanged
     * (#2715).
     */
    public void testTheBannerOfANotebookSaysTheLanguageServerChecksItInAdditionToTheIde() {
        assertEquals("*.ipynb files can also be checked by language servers (LSP4IJ), in addition to the IDE's own checks",
                LanguageServerSuggestionEditorNotificationProvider.getTitle("*.ipynb", true));
        assertEquals("*.py files are supported by language servers (LSP4IJ)",
                LanguageServerSuggestionEditorNotificationProvider.getTitle("*.py", false));
    }

    /**
     * A notebook whose cells the IDE can't read, although it has notebook support, as when no plugin reads the cells of
     * its file, gets no banner: a language server created for it would get the JSON of the notebook as a text document.
     */
    public void testNoTemplateIsSuggestedForANotebookWhoseCellsTheIdeCantRead() {
        NotebookSupport.setCellsProviderForTests((project, document) -> null);

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), notebookOfTheIde()));
    }

    /**
     * In an IDE without notebook support, a notebook which has a file type of the IDE gets no banner, as any other file
     * which the IDE supports: LSP4IJ can't synchronize its cells.
     */
    public void testNoTemplateIsSuggestedForANotebookInAnIdeWithoutNotebookSupport() {
        NotebookSupport.setNoCellsProviderForTests();

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), notebookOfTheIde()));
    }

    /**
     * A language server created from the banner of a notebook maps the notebooks, and not the Python files of the
     * template, which the IDE supports itself (#2715).
     */
    public void testTheLanguageServerOfANotebooksBannerMapsOnlyTheNotebooks() {
        var basedpyright = LanguageServerTemplateManager.getInstance().getTemplates().stream()
                .filter(template -> "basedpyright".equals(template.getId()))
                .findFirst().orElseThrow();
        var mappings = ServerMappingsPanel.getMappingsOf(basedpyright);
        assertTrue("the template maps the Python files too", mappings.stream()
                .anyMatch(mapping -> mapping.getFileNamePatterns() != null
                        && mapping.getFileNamePatterns().contains("*.py")));

        var notebookMappings = LanguageServerSuggestionEditorNotificationProvider.getMappingsOfTheNotebook(mappings,
                notebookOfTheIde(), null);

        assertEquals(1, notebookMappings.size());
        assertEquals(List.of("*.ipynb"), notebookMappings.get(0).getFileNamePatterns());
        assertEquals("python", notebookMappings.get(0).getLanguageId());
        // Copies: the mappings of the template are unchanged
        assertTrue(mappings.stream().anyMatch(mapping -> mapping.getFileNamePatterns() != null
                && mapping.getFileNamePatterns().contains("*.py")));
    }

    /**
     * A user of erlang-ls, whose language server maps the Erlang files, isn't offered ELP or another template for them.
     */
    public void testNoTemplateIsSuggestedForAFileThatALanguageServerFromATemplateMaps() {
        var file = erlangFile();
        addServer("erlang-ls", "*.erl");

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), file));
    }

    public void testNoTemplateIsSuggestedForAFileThatALanguageServerWithoutATemplateMaps() {
        var file = erlangFile();
        addServer(null, "*.erl");

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), file));
    }

    /**
     * A disabled language server still maps the file: the user turned it off, and a template isn't suggested instead.
     */
    public void testNoTemplateIsSuggestedForAFileThatADisabledLanguageServerMaps() {
        var file = erlangFile();
        addServer(null, "*.erl").setEnabled(false, getProject());

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), file));
    }

    public void testTheTemplatesAreSuggestedWhileTheLanguageServersMapOtherFiles() {
        var file = erlangFile();
        addServer(null, "*.other");

        var suggestion = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), file);

        assertNotNull("no language server maps hello.erl", suggestion);
        assertEquals(List.of("erlang-elp"), templateIds(suggestion));
    }

    /**
     * A language server created from a template, whose user removed the mapping of a file from it, keeps its template
     * from being suggested again for that file.
     */
    public void testATemplateIsNotSuggestedAgainForAFileThatItsLanguageServerDoesntMap() {
        var file = erlangFile();
        addServer("erlang-elp", "*.hrl");

        assertNull(new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), file));
    }

    /**
     * Adds a language server of the user, created from the template of the given id, or without one, which maps the
     * files of the given pattern, until the test ends.
     */
    private @NotNull UserDefinedLanguageServerDefinition addServer(@Nullable String templateId, @NotNull String pattern) {
        var definition = new UserDefinedLanguageServerDefinition(UUID.randomUUID().toString(), templateId,
                "My Erlang server", null, null, "my-erlang-server", null, Map.of(), false, null, false, null, null,
                null, null, null, null);
        var registry = LanguageServersRegistry.getInstance();
        registry.addServerDefinition(getProject(), definition,
                List.of(ServerMappingSettings.createFileNamePatternsMappingSettings(List.of(pattern), "erlang")));
        Disposer.register(getTestRootDisposable(), () -> registry.removeServerDefinition(getProject(), definition));
        return definition;
    }

    /**
     * Adds an Erlang file to the project, which IntelliJ opens as plain text or with TextMate, as without a plugin for
     * Erlang.
     */
    private @NotNull VirtualFile erlangFile() {
        PsiFile file = myFixture.addFileToProject("src/hello.erl", """
                -module(hello).
                -export([hello/0]).

                hello() -> ok.
                """);
        assertTrue("hello.erl should be plain text or TextMate, not " + file.getLanguage(),
                LSPIJEditorUtils.isPlainTextFile(file) || LSPIJEditorUtils.isTextMateFile(file));
        return file.getVirtualFile();
    }

    /**
     * A Jupyter notebook with a file type of the IDE, as an IDE with notebook support opens it, rather than as text.
     */
    private @NotNull VirtualFile notebookOfTheIde() {
        VirtualFile notebook = new LightVirtualFile("analysis.ipynb", JsonFileType.INSTANCE, """
                {"cells": [], "metadata": {}, "nbformat": 4, "nbformat_minor": 5}
                """);
        PsiFile file = PsiManager.getInstance(getProject()).findFile(notebook);
        assertNotNull(file);
        assertFalse("the notebook should have a file type of the IDE, not " + file.getLanguage(),
                LSPIJEditorUtils.isPlainTextFile(file) || LSPIJEditorUtils.isTextMateFile(file)
                        || LSPIJEditorUtils.isAbstractFileTypeFile(file));
        return notebook;
    }

    private static void assertTextFile(@NotNull PsiFile file) {
        assertTrue(file.getName() + " should be plain text or TextMate, not " + file.getLanguage(),
                LSPIJEditorUtils.isPlainTextFile(file) || LSPIJEditorUtils.isTextMateFile(file));
    }

    private static @NotNull List<String> templateIds(
            @NotNull LanguageServerSuggestionEditorNotificationProvider.Suggestion suggestion) {
        return suggestion.templates().stream().map(LanguageServerTemplate::getId).toList();
    }
}
