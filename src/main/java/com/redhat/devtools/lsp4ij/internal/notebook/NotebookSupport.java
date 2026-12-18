/*******************************************************************************
 * Copyright (c) 2026 Contributors to the LSP4IJ project.
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * https://www.eclipse.org/legal/epl-2.0/
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.notebook;

import com.intellij.diagnostic.PluginException;
import com.intellij.lang.Language;
import com.intellij.openapi.application.ApplicationInfo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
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
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.IntSupplier;

/**
 * Whether notebooks can be synchronized with language servers (LSP 3.17 notebookDocument/*).
 */
public final class NotebookSupport {

    public static final String JUPYTER_NOTEBOOK_TYPE = "jupyter-notebook";

    private static final Logger LOGGER = Logger.getInstance(NotebookSupport.class);

    private static volatile @Nullable NotebookCellsProvider testProvider;
    private static volatile boolean noProviderForTests;
    // Set once the notebook API of the IDE turned out to be another one than the one this was compiled against
    private static volatile boolean brokenNotebookApi;
    // The notebooks whose cells the IDE failed to read, so that each is logged once
    private static final Set<String> unreadableNotebooks = ConcurrentHashMap.newKeySet();

    private NotebookSupport() {
    }

    /**
     * Returns the provider of the cells of the IDE's notebooks, or null if the IDE has no Notebook Files plugin
     * (com.intellij.notebooks.core), or has another notebook API than expected.
     */
    public static @Nullable NotebookCellsProvider getCellsProvider() {
        if (brokenNotebookApi || noProviderForTests) {
            return null;
        }
        var provider = testProvider;
        if (provider != null) {
            return provider;
        }
        if (ApplicationManager.getApplication() == null) {
            // As in a unit test of the client capabilities
            return null;
        }
        try {
            return ApplicationManager.getApplication().getService(NotebookCellsProvider.class);
        } catch (LinkageError | PluginException e) {
            // The creation of a service wraps what it throws in a PluginException
            turnOff(e);
            return null;
        }
    }

    /**
     * Returns the cells of the document, or null if the IDE can't read it as a notebook. The caller has read access.
     * LSP4IJ has no upper bound on the IDE's build: a notebook API which a later IDE changed turns the notebook
     * support off, so that notebooks are synchronized as text documents, instead of failing every request about them.
     * A notebook whose cells the API fails to read with another exception is synchronized as a text document, without
     * turning the support off.
     */
    static @Nullable List<IDENotebookCell> getCells(@NotNull NotebookCellsProvider provider,
                                                    @NotNull Project project,
                                                    @NotNull Document document,
                                                    @NotNull String notebookUri) {
        if (brokenNotebookApi) {
            return null;
        }
        try {
            return provider.getCells(project, document);
        } catch (LinkageError e) {
            turnOff(e);
            return null;
        } catch (RuntimeException e) {
            if (e instanceof ControlFlowException) {
                // As a ProcessCanceledException, which restarts the read action
                throw e;
            }
            if (unreadableNotebooks.add(notebookUri)) {
                LOGGER.warn("The notebook " + notebookUri + " is synchronized as a text document: the IDE failed to "
                        + "read its cells", e);
            }
            return null;
        }
    }

    /**
     * Returns true if the IDE reads the given Jupyter notebook as cells, which LSP4IJ synchronizes with a language server,
     * and false if a language server would get it as a text document: when the IDE has no notebook support, opens the
     * notebook as text, or has no plugin which reads the cells of the notebook's file. The caller has read access.
     *
     * @param project the project.
     * @param file    the notebook.
     * @return true if the IDE reads the cells of the notebook.
     */
    public static boolean canReadCells(@NotNull Project project, @NotNull VirtualFile file) {
        var provider = getCellsProvider();
        if (provider == null || !isNotebookFile(file)) {
            return false;
        }
        Document document = FileDocumentManager.getInstance().getDocument(file);
        return document != null && getCells(provider, project, document, LSPIJUtils.toUriAsString(file)) != null;
    }

    private static synchronized void turnOff(@NotNull Throwable error) {
        if (!brokenNotebookApi) {
            brokenNotebookApi = true;
            var application = ApplicationManager.getApplication();
            LOGGER.warn("Notebooks are synchronized as text documents: the notebook API of this IDE (build "
                    + (application != null ? ApplicationInfo.getInstance().getBuild().asString() : "unknown")
                    + ") isn't the expected one", error);
        }
    }

    @TestOnly
    public static void setCellsProviderForTests(@Nullable NotebookCellsProvider provider) {
        testProvider = provider;
        noProviderForTests = false;
        brokenNotebookApi = false;
    }

    /**
     * As an IDE without notebook support, whatever the IDE of the tests has.
     */
    @TestOnly
    public static void setNoCellsProviderForTests() {
        setCellsProviderForTests(null);
        noProviderForTests = true;
    }

    public static boolean isNotebookFile(@NotNull VirtualFile file) {
        return "ipynb".equalsIgnoreCase(file.getExtension());
    }

    /**
     * Returns the synchronization of the file as a notebook, or null if the file is to be synchronized as a text
     * document: it is no Jupyter notebook, the IDE has no notebook support, the server's notebookDocumentSync doesn't
     * select it, or its URI has no path to give to its cells. The cells are read when the notebook is opened, which
     * has read access, and which falls back to a text document if there are none to send.
     *
     * @param versions    gives the versions of the cells.
     * @param languageIds gives the language ID that the server's definition maps to the language of a cell, or null.
     */
    public static @Nullable NotebookSynchronization createSynchronization(@NotNull VirtualFile file,
                                                                          @NotNull String fileUri,
                                                                          @Nullable ServerCapabilities capabilities,
                                                                          @NotNull IntSupplier versions,
                                                                          @NotNull Function<Language, String> languageIds) {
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
        // LSP 3.17: a selector which names no notebook, only cells, selects the notebooks with such a cell
        boolean selectedByNotebook = false;
        Set<String> languages = new HashSet<>();
        for (NotebookSelector selector : options.getNotebookSelector()) {
            if (!selectsNotebook(selector, fileUri)) {
                continue;
            }
            selected = true;
            selectedByNotebook |= selector.getNotebook() != null;
            if (selector.getCells() == null || selector.getCells().isEmpty()) {
                allLanguages = true;
            } else {
                selector.getCells().forEach(cell -> languages.add(cell.getLanguage()));
            }
        }
        if (!selected || NotebookSynchronization.toCellUri(fileUri, "") == null) {
            return null;
        }
        return new NotebookSynchronization(provider, fileUri, allLanguages ? null : languages,
                !selectedByNotebook, Boolean.TRUE.equals(options.getSave()), versions, languageIds);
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
