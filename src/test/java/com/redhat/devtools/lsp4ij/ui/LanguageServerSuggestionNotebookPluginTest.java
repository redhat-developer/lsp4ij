/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.ui;

import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess;
import com.intellij.testFramework.fixtures.BasePlatformTestCase;
import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplate;
import com.redhat.devtools.lsp4ij.launching.templates.LanguageServerTemplateManager;

/**
 * The banner of a Jupyter notebook which the IDE opens with its own notebook plugins, whose cells it reads with their
 * API, suggests basedpyright (#2715). It runs in testNotebook, on an IDE with the Notebook Files and Jupyter plugins.
 */
public class LanguageServerSuggestionNotebookPluginTest extends BasePlatformTestCase {

    private static final String NOTEBOOK = """
            {
             "cells": [
              {"cell_type": "code", "execution_count": null, "metadata": {}, "outputs": [], "source": ["a = 1"]}
             ],
             "metadata": {"language_info": {"name": "python"}},
             "nbformat": 4,
             "nbformat_minor": 5
            }
            """;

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

    public void testTheBannerOfANotebookWhoseCellsTheIdeReadsSuggestsBasedpyright() {
        assertNotNull("the IDE must give a provider of the cells of its notebooks", NotebookSupport.getCellsProvider());
        var notebook = myFixture.configureByText("analysis.ipynb", NOTEBOOK).getVirtualFile();
        assertTrue("the IDE must read the cells of the notebook", NotebookSupport.canReadCells(getProject(), notebook));

        var suggestion = new LanguageServerSuggestionEditorNotificationProvider().suggest(getProject(), notebook);

        assertNotNull("the banner of a notebook whose cells the IDE reads should suggest a template", suggestion);
        assertContainsElements(suggestion.templates().stream().map(LanguageServerTemplate::getId).toList(),
                "basedpyright");
        assertTrue("the language server created from the banner maps the notebooks only", suggestion.notebook());
    }
}
