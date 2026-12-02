/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.indexing;

import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.internal.PsiFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;

/**
 * Base class strategy to track project indexing state (start/end of dumb, files indexing).
 */
@ApiStatus.Internal
public abstract class ProjectIndexingStrategyBase {


    /**
     * On started scanning files.
     *
     * @param project the project.
     */
    protected final void onStartedScanning(@Nullable Project project) {
        if (project == null) {
            return;
        }
        ProjectIndexingManager.getInstance(project).scanning = true;
    }

    /**
     * On finished scanning files.
     * <p>
     * If all projects have finished their dumb and scanning files,
     * the language servers associated with the opened files of the project are started
     * and the opened editors are refreshed to display some LSP features like CodeLens, InlayHint, Folding.
     * </p>
     *
     * @param project the project.
     */
    protected final void onFinishedScanning(@Nullable Project project) {
        if (project == null) {
            return;
        }
        ProjectIndexingManager manager = ProjectIndexingManager.getInstance(project);
        manager.scanning = false;
        refreshEditorsFeaturesIfNeeded(manager);
    }

    /**
     * On started dumb indexing.
     *
     * @param project the project.
     */
    protected final void onStartedDumbIndexing(@Nullable Project project) {
        if (project == null) {
            return;
        }
        ProjectIndexingManager.getInstance(project).dumbIndexing = true;
    }

    /**
     * On finished dumb indexing.
     *
     * <p>
     * If all projects have finished their dumb and scanning files,
     * the language servers associated with the opened files of the project are started
     * and the opened editors are refreshed to display some LSP features like CodeLens, InlayHint, Folding.
     * </p>
     *
     * @param project the project.
     */
    protected final void onFinishedDumbIndexing(@Nullable Project project) {
        if (project == null) {
            return;
        }
        ProjectIndexingManager manager = ProjectIndexingManager.getInstance(project);
        manager.dumbIndexing = false;
        refreshEditorsFeaturesIfNeeded(manager);
    }

    /**
     * Returns true if a tab, or an editor outside a tab, as a preview, shows the given file.
     */
    private static boolean isShownInAnEditor(@NotNull VirtualFile file, @NotNull Project project) {
        return file.isValid() && (FileEditorManager.getInstance(project).isFileOpen(file)
                || LSPIJUtils.editorsForFile(file, project).length > 0);
    }

    private void refreshEditorsFeaturesIfNeeded(ProjectIndexingManager manager) {
        if (!ProjectIndexingManager.isIndexingAll()) {
            // All opened project are indexed,
            // refresh all editors which edit the files to refresh
            if (manager.project.isDefault() || manager.project.isDisposed()) {
                return;
            }
            while (!manager.filesToRefresh.isEmpty()) {
                var files = new HashSet<>(manager.filesToRefresh);
                for (var file : files) {
                    if (!isShownInAnEditor(file, manager.project)) {
                        // A feature asked about the file during the indexing, as Find Usages from the Project view:
                        // the file has no editor to refresh, and isn't connected for good (#2341)
                        continue;
                    }
                    var psiFile = LSPIJUtils.getPsiFile(file, manager.project);
                    // Try to send a textDocument/didOpen notification if the file is associated to the language server definition
                    LanguageServiceAccessor.getInstance(manager.project)
                            .getLanguageServers(psiFile, null, null)
                            .thenAccept(servers -> {
                                // textDocument/didOpen notification has been sent
                                if (servers.isEmpty()) {
                                    return;
                                }

                                // Refresh all features (code vision, inlay hints, folding,etc)
                                // of editors which edit the current file.
                                EditorFeatureManager.getInstance(manager.project)
                                        .refreshEditorFeature(psiFile, EditorFeatureType.ALL, true, new PsiFileCancelChecker(psiFile));

                            });
                }
                manager.filesToRefresh.removeAll(files);
            }
        }
    }
}
