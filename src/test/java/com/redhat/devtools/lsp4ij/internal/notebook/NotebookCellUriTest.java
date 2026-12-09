/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

/**
 * The URI of a cell keeps the encoding of the URI of its notebook.
 */
public class NotebookCellUriTest {

    @Test
    public void theEncodedPathOfTheNotebookIsKept() {
        assertEquals("vscode-notebook-cell:/C:/Meus%20V%C3%ADdeos/a.ipynb#c1-python",
                NotebookSynchronization.toCellUri("file:///C:/Meus%20V%C3%ADdeos/a.ipynb", "c1-python"));
    }

    @Test
    public void aNotebookUriWithoutAPathGivesNoCellUri() {
        assertNull(NotebookSynchronization.toCellUri("untitled:a.ipynb", "c1-python"));
    }

    @Test
    public void theAuthorityOfTheNotebookIsKept() {
        assertEquals("vscode-notebook-cell://server/share/a.ipynb#c1-python",
                NotebookSynchronization.toCellUri("file://server/share/a.ipynb", "c1-python"));
    }
}
