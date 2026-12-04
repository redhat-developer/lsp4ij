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
package com.redhat.devtools.lsp4ij.server.capabilities;

import com.redhat.devtools.lsp4ij.LSPIJUtils;
import org.eclipse.lsp4j.DocumentFilter;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.WorkspaceFolder;
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/**
 * A dynamic registration is for the files that the patterns of its document selector match: a relative pattern (LSP
 * 3.18) matches the path of a file under its base, a workspace folder or a URI, relative to that base, and a glob
 * pattern the whole path of a file. The mapping of the files gives no language id.
 */
public class DocumentSelectorPatternTest extends DocumentSelectorFixtureTestCase {

    public DocumentSelectorPatternTest() {
        super(null);
    }

    public void testARelativePatternWithABaseUriMatchesTheFilesUnderItsBase() throws Exception {
        var inside = myFixture.addFileToProject("src/main.foo", "main");
        var nested = myFixture.addFileToProject("src/nested/main.foo", "main");
        var outside = myFixture.addFileToProject("other/main.foo", "main");
        var feature = selectionRangeFeature(inside);

        // The URI of the directory, as the platform writes it, with its drive letter on Windows
        String base = LSPIJUtils.toUriAsString(inside.getVirtualFile().getParent());
        register(new DocumentFilter(null, null, Either.forRight(new RelativePattern(Either.forRight(base), "**/*.foo"))));

        awaitSupported(feature, inside);
        assertTrue("the relative pattern must match a file in a subdirectory of its base",
                feature.isSelectionRangeSupported(nested));
        assertFalse("the relative pattern must not match a file outside its base",
                feature.isSelectionRangeSupported(outside));
    }

    public void testARelativePatternWithAWorkspaceFolderBaseMatchesThePathRelativeToTheFolder() throws Exception {
        var inside = myFixture.addFileToProject("src/main.foo", "main");
        // Its path starts with the characters of the path of the base, but it isn't under the base
        var sibling = myFixture.addFileToProject("src2/main.foo", "main");
        var feature = selectionRangeFeature(inside);

        var folder = new WorkspaceFolder(LSPIJUtils.toUriAsString(inside.getVirtualFile().getParent()), "src");
        // "*.foo" matches no absolute path: it matches the path relative to the folder only
        register(new DocumentFilter(null, null, Either.forRight(new RelativePattern(Either.forLeft(folder), "*.foo"))));

        awaitSupported(feature, inside);
        assertFalse("the relative pattern must not match a file of a sibling directory of its base",
                feature.isSelectionRangeSupported(sibling));
    }

    public void testAGlobPatternMatchesTheWholePathOfAFile() throws Exception {
        var inside = myFixture.addFileToProject("src/main.foo", "main");
        var outside = myFixture.addFileToProject("other/main.foo", "main");
        var feature = selectionRangeFeature(inside);

        register(new DocumentFilter(null, null, Either.forLeft("**/src/*.foo")));

        awaitSupported(feature, inside);
        assertFalse("the glob pattern must not match a file of another directory",
                feature.isSelectionRangeSupported(outside));
    }

    public void testWithoutALanguageIdTheSchemeAndThePatternOfAFilterWithALanguageDecide() throws Exception {
        var inside = myFixture.addFileToProject("src/main.foo", "main");
        var outside = myFixture.addFileToProject("other/main.foo", "main");
        var feature = selectionRangeFeature(inside);

        // The mapping gives no language id, so the language doesn't fail the filter, as before LSP4IJ 0.7.0: the scheme
        // matches both files, and the pattern only the file under its base
        String base = LSPIJUtils.toUriAsString(inside.getVirtualFile().getParent());
        register(new DocumentFilter("foo", "file", Either.forRight(new RelativePattern(Either.forRight(base), "*.foo"))));

        awaitSupported(feature, inside);
        assertFalse("the pattern of the filter must not match a file outside its base",
                feature.isSelectionRangeSupported(outside));
    }
}
