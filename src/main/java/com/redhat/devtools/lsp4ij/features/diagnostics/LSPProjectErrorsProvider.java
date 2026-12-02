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

import com.intellij.analysis.problemsView.ProblemsCollector;
import com.intellij.analysis.problemsView.ProblemsProvider;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.client.features.LSPDiagnosticFeature;
import org.eclipse.lsp4j.Diagnostic;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The provider of the errors that language servers report for the files of a project, in the Problems window's Project
 * Errors, through {@link LSPProjectErrors}, which only reaches it when the Problems view's classes can be loaded.
 * IntelliJ fills Project Errors from its {@link ProblemsCollector}, which the problem files of the Project view
 * ({@link LSPDiagnosticUtils}) don't reach.
 * <p>
 * A language server's errors of a file are replaced as a whole at each update of the file's diagnostics. The errors
 * are the diagnostics that the language server's {@link LSPDiagnosticFeature#getHighlightSeverity(Diagnostic)} makes
 * errors.
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
public final class LSPProjectErrorsProvider implements ProblemsProvider {

    private final @NotNull Project project;

    // Each language server's errors of each file; guarded by this
    private final Map<LanguageServerWrapper, Map<VirtualFile, Set<LSPProjectError>>> listed = new HashMap<>();

    public LSPProjectErrorsProvider(@NotNull Project project) {
        this.project = project;
    }

    public static @NotNull LSPProjectErrorsProvider getInstance(@NotNull Project project) {
        return project.getService(LSPProjectErrorsProvider.class);
    }

    @Override
    public @NotNull Project getProject() {
        return project;
    }

    /**
     * Lists the errors of the given diagnostics of the given file, which the given language server has for it now, in
     * place of those listed for it before.
     *
     * @param languageServer the language server.
     * @param file           the file.
     * @param diagnostics    the diagnostics that the language server has for the file.
     */
    public void update(@NotNull LanguageServerWrapper languageServer,
                       @NotNull VirtualFile file,
                       @NotNull List<Diagnostic> diagnostics) {
        var diagnosticFeature = languageServer.getClientFeatures().getDiagnosticFeature();
        String serverName = languageServer.getServerDefinition().getDisplayName();
        Set<LSPProjectError> errors = new LinkedHashSet<>();
        for (Diagnostic diagnostic : diagnostics) {
            HighlightSeverity severity = diagnosticFeature.getHighlightSeverity(diagnostic);
            if (severity != null && severity.compareTo(HighlightSeverity.ERROR) >= 0 && diagnostic.getRange() != null) {
                errors.add(new LSPProjectError(this, languageServer, file, diagnostic,
                        diagnosticFeature.getMessage(diagnostic), serverName));
            }
        }
        list(languageServer, file, errors);
    }

    /**
     * Takes the errors of the given file that the given language server reported out of Project Errors.
     *
     * @param languageServer the language server.
     * @param file           the file.
     */
    public void clear(@NotNull LanguageServerWrapper languageServer, @NotNull VirtualFile file) {
        list(languageServer, file, Set.of());
    }

    /**
     * Takes all the errors that the given language server reported out of Project Errors.
     *
     * @param languageServer the language server.
     */
    public synchronized void clear(@NotNull LanguageServerWrapper languageServer) {
        var files = listed.get(languageServer);
        if (files != null) {
            List.copyOf(files.keySet()).forEach(file -> list(languageServer, file, Set.of()));
        }
    }

    /**
     * Lists the given errors of the given file, from the given language server, in place of those listed before.
     */
    private synchronized void list(@NotNull LanguageServerWrapper languageServer,
                                   @NotNull VirtualFile file,
                                   @NotNull Set<LSPProjectError> errors) {
        if (project.isDisposed()) {
            return;
        }
        var files = listed.get(languageServer);
        Set<LSPProjectError> before = files != null ? files.getOrDefault(file, Set.of()) : Set.of();
        if (before.isEmpty() && errors.isEmpty()) {
            return;
        }
        if (errors.isEmpty()) {
            files.remove(file);
            if (files.isEmpty()) {
                listed.remove(languageServer);
            }
        } else {
            listed.computeIfAbsent(languageServer, server -> new HashMap<>()).put(file, errors);
        }
        var collector = ProblemsCollector.getInstance(project);
        before.stream().filter(error -> !errors.contains(error)).forEach(collector::problemDisappeared);
        errors.stream().filter(error -> !before.contains(error)).forEach(collector::problemAppeared);
    }
}
