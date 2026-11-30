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
package com.redhat.devtools.lsp4ij.features.diagnostics;

import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.client.features.LSPDiagnosticFeature;
import org.eclipse.lsp4j.Diagnostic;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * The errors that language servers report for the files of a project, in the Problems window's Project Errors (#443),
 * for open and closed files, as LSP4IJ keeps the diagnostics of their documents. A language server's errors of a file
 * are replaced as a whole at each update of the file's diagnostics, and leave when its document is dropped or the
 * language server stops. A file for which the language server's
 * {@link LSPDiagnosticFeature#canReportProblem(VirtualFile)} is false has none, as it isn't a problem file either.
 * <p>
 * The Problems view is part of the platform up to IntelliJ 2026.2, and a bundled plugin of its own from 2026.3, which
 * LSP4IJ depends on optionally, so that its classes can't be loaded when that plugin is disabled. This class names none
 * of them, so that LSP4IJ's diagnostics don't depend on them: it reaches {@link LSPProjectErrorsProvider}, which
 * implements the Problems view's API, only when they can be loaded.
 */
@ApiStatus.Internal
public final class LSPProjectErrors {

    private static final Logger LOGGER = Logger.getInstance(LSPProjectErrors.class);

    private static final String PROBLEMS_COLLECTOR = "com.intellij.analysis.problemsView.ProblemsCollector";

    private static final boolean AVAILABLE = isProblemsViewLoadable();

    private LSPProjectErrors() {
    }

    /**
     * Returns true if the Problems view's classes can be loaded, and Project Errors lists the errors of language
     * servers, and false otherwise.
     */
    public static boolean isAvailable() {
        return AVAILABLE;
    }

    /**
     * Lists the errors of the given diagnostics of the given file, which the given language server has for it now, in
     * place of those listed for it before.
     *
     * @param languageServer the language server.
     * @param file           the file.
     * @param diagnostics    the diagnostics that the language server has for the file.
     */
    public static void update(@NotNull LanguageServerWrapper languageServer,
                              @NotNull VirtualFile file,
                              @NotNull List<Diagnostic> diagnostics) {
        var project = languageServer.getProject();
        if (AVAILABLE && !project.isDisposed()) {
            LSPProjectErrorsProvider.getInstance(project).update(languageServer, file, diagnostics);
        }
    }

    /**
     * Takes the errors of the given file that the given language server reported out of Project Errors.
     *
     * @param languageServer the language server.
     * @param file           the file.
     */
    public static void clear(@NotNull LanguageServerWrapper languageServer, @NotNull VirtualFile file) {
        var project = languageServer.getProject();
        if (AVAILABLE && !project.isDisposed()) {
            LSPProjectErrorsProvider.getInstance(project).clear(languageServer, file);
        }
    }

    /**
     * Takes all the errors that the given language server reported out of Project Errors.
     *
     * @param languageServer the language server.
     */
    public static void clear(@NotNull LanguageServerWrapper languageServer) {
        var project = languageServer.getProject();
        if (AVAILABLE && !project.isDisposed()) {
            LSPProjectErrorsProvider.getInstance(project).clear(languageServer);
        }
    }

    private static boolean isProblemsViewLoadable() {
        try {
            Class.forName(PROBLEMS_COLLECTOR, false, LSPProjectErrors.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError e) {
            LOGGER.info("The Problems view is not available: Project Errors doesn't list the errors of language servers");
            return false;
        }
    }
}
