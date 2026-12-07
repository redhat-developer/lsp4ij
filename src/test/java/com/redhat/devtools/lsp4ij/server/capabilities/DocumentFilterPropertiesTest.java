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
import org.eclipse.lsp4j.jsonrpc.messages.Either;

/**
 * A file matches a document filter when it matches each of the language, scheme and pattern that the filter sets, as
 * the LSP specification says: a filter with a language and a pattern doesn't match a file of that language which the
 * pattern doesn't match. The mapping of the files gives them the language id {@code foo}.
 * <p>
 * A test of a filter which matches none of the files registers it before a filter which matches only the sentinel
 * file: once the sentinel has the feature, the filter is installed too.
 */
public class DocumentFilterPropertiesTest extends DocumentSelectorFixtureTestCase {

    private static final DocumentFilter SENTINEL_FILTER = new DocumentFilter(null, null, Either.forLeft("**/sentinel.foo"));

    public DocumentFilterPropertiesTest() {
        super("foo");
    }

    public void testALanguageAndARelativePatternMustBothMatch() throws Exception {
        var inside = myFixture.addFileToProject("src/main.foo", "main");
        var outside = myFixture.addFileToProject("other/main.foo", "main");
        var feature = selectionRangeFeature(inside);

        String base = LSPIJUtils.toUriAsString(inside.getVirtualFile().getParent());
        register(new DocumentFilter("foo", null, Either.forRight(new RelativePattern(Either.forRight(base), "*.foo"))));

        awaitSupported(feature, inside);
        assertFalse("a file of the language outside the base of the pattern must not match the filter",
                feature.isSelectionRangeSupported(outside));
    }

    public void testALanguageAndASchemeMustBothMatch() throws Exception {
        var main = myFixture.addFileToProject("main.foo", "main");
        var sentinel = myFixture.addFileToProject("sentinel.foo", "sentinel");
        var feature = selectionRangeFeature(main);

        register(new DocumentFilter("foo", "untitled", null), SENTINEL_FILTER);

        awaitSupported(feature, sentinel);
        assertFalse("a file of the language with another scheme must not match the filter",
                feature.isSelectionRangeSupported(main));
    }

    public void testALanguageAloneMatchesTheFilesOfThatLanguage() throws Exception {
        var main = myFixture.addFileToProject("main.foo", "main");
        var sentinel = myFixture.addFileToProject("sentinel.foo", "sentinel");
        var feature = selectionRangeFeature(main);

        register(new DocumentFilter("bar", null, null), SENTINEL_FILTER);
        awaitSupported(feature, sentinel);
        assertFalse("a file of another language must not match the filter", feature.isSelectionRangeSupported(main));

        register(new DocumentFilter("foo", null, null));
        awaitSupported(feature, main);
    }

    public void testASchemeAloneMatchesTheFilesOfThatScheme() throws Exception {
        var main = myFixture.addFileToProject("main.foo", "main");
        var sentinel = myFixture.addFileToProject("sentinel.foo", "sentinel");
        var feature = selectionRangeFeature(main);

        register(new DocumentFilter(null, "untitled", null), SENTINEL_FILTER);
        awaitSupported(feature, sentinel);
        assertFalse("a file of another scheme must not match the filter", feature.isSelectionRangeSupported(main));

        register(new DocumentFilter(null, "file", null));
        awaitSupported(feature, main);
    }
}
