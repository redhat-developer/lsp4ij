/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook;

import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.features.files.PathPatternMatcher;
import org.eclipse.lsp4j.NotebookDocumentFilter;
import org.eclipse.lsp4j.NotebookSelector;
import org.eclipse.lsp4j.RelativePattern;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.net.URI;
import java.nio.file.FileSystemNotFoundException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.HashSet;
import java.util.Set;

/**
 * Whether notebooks can be synchronized with language servers (LSP 3.17 notebookDocument/*).
 */
public final class NotebookSupport {

    public static final String JUPYTER_NOTEBOOK_TYPE = "jupyter-notebook";

    /**
     * IntelliJ 2026.2, the first release whose notebook API is public.
     */
    private static final int MINIMUM_BUILD = 262;

    private static volatile @Nullable NotebookCellsProvider testProvider;

    private NotebookSupport() {
    }

    /**
     * Returns the provider of the cells of the IDE's notebooks, or null if the IDE is older than 2026.2 or has no
     * notebook plugin.
     */
    public static @Nullable NotebookCellsProvider getCellsProvider() {
        var provider = testProvider;
        if (provider != null) {
            return provider;
        }
        if (ApplicationManager.getApplication() == null) {
            // As in a unit test of the client capabilities
            return null;
        }
        // Checked before the service, whose implementation needs the notebook classes of 2026.2
        if (ApplicationInfo.getInstance().getBuild().getBaselineVersion() < MINIMUM_BUILD) {
            return null;
        }
        return ApplicationManager.getApplication().getService(NotebookCellsProvider.class);
    }

    @TestOnly
    public static void setCellsProviderForTests(@Nullable NotebookCellsProvider provider) {
        testProvider = provider;
    }

    public static boolean isNotebookFile(@NotNull VirtualFile file) {
        return "ipynb".equalsIgnoreCase(file.getExtension());
    }

    /**
     * Returns the synchronization of the file as a notebook, or null if the file is to be synchronized as a text
     * document: it is no Jupyter notebook, the IDE has no notebook support, or the server's notebookDocumentSync
     * doesn't select it. The cells are asked for later, as the notebook editor may not have taken up the document
     * when the file connects.
     */
    public static @Nullable NotebookSynchronization createSynchronization(@NotNull VirtualFile file,
                                                                          @NotNull String fileUri,
                                                                          @Nullable ServerCapabilities capabilities) {
        if (capabilities == null || capabilities.getNotebookDocumentSync() == null
                || !isNotebookFile(file)) {
            return null;
        }
        var provider = getCellsProvider();
        if (provider == null) {
            return null;
        }
        var options = capabilities.getNotebookDocumentSync();
        if (options.getNotebookSelector() == null) {
            return null;
        }
        boolean selected = false;
        boolean allLanguages = false;
        Set<String> languages = new HashSet<>();
        for (NotebookSelector selector : options.getNotebookSelector()) {
            if (!selectsNotebook(selector, fileUri)) {
                continue;
            }
            selected = true;
            if (selector.getCells() == null || selector.getCells().isEmpty()) {
                allLanguages = true;
            } else {
                selector.getCells().forEach(cell -> languages.add(cell.getLanguage()));
            }
        }
        if (!selected) {
            return null;
        }
        return new NotebookSynchronization(provider, fileUri, allLanguages ? null : languages,
                Boolean.TRUE.equals(options.getSave()));
    }

    private static boolean selectsNotebook(@NotNull NotebookSelector selector, @NotNull String fileUri) {
        var notebook = selector.getNotebook();
        if (notebook == null) {
            // The selector only names cell languages
            return true;
        }
        if (notebook.isLeft()) {
            return matches(notebook.getLeft(), JUPYTER_NOTEBOOK_TYPE);
        }
        NotebookDocumentFilter filter = notebook.getRight();
        return matches(filter.getNotebookType(), JUPYTER_NOTEBOOK_TYPE)
                && matches(filter.getScheme(), fileUri.substring(0, Math.max(0, fileUri.indexOf(':'))))
                && matchesPattern(filter.getPattern(), fileUri);
    }

    private static boolean matchesPattern(@Nullable Either<String, RelativePattern> pattern, @NotNull String fileUri) {
        if (pattern == null) {
            return true;
        }
        try {
            Path path = Paths.get(URI.create(fileUri));
            if (pattern.isLeft()) {
                return new PathPatternMatcher(pattern.getLeft(), null).matches(path);
            }
            var relative = pattern.getRight();
            var baseUri = relative.getBaseUri();
            Path base = Paths.get(URI.create(baseUri.isLeft() ? baseUri.getLeft().getUri() : baseUri.getRight()));
            return path.startsWith(base)
                    && new PathPatternMatcher(relative.getPattern(), null).matches(base.relativize(path));
        } catch (IllegalArgumentException | FileSystemNotFoundException e) {
            // A URI without a path of this machine matches no pattern
            return false;
        }
    }

    private static boolean matches(@Nullable String expected, @NotNull String actual) {
        return expected == null || "*".equals(expected) || expected.equals(actual);
    }
}
