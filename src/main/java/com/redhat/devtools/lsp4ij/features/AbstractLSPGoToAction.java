/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.actionSystem.*;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.features.AbstractLSPGoToFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.indexing.LanguageServersWhileIndexing;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.usages.LSPUsageType;
import com.redhat.devtools.lsp4ij.usages.LSPUsagesManager;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.eclipse.lsp4j.Location;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;

/**
 * Abstract class for Go To Implementation, Reference etc
 */
public abstract class AbstractLSPGoToAction extends AnAction implements DumbAware {

    @NotNull
    private final LSPUsageType usageType;

    public AbstractLSPGoToAction(@NotNull LSPUsageType usageType) {
        this.usageType = usageType;
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null) {
            return;
        }

        PsiFile psiFile = e.getData(CommonDataKeys.PSI_FILE);
        if (psiFile == null) {
            return;
        }

        VirtualFile file = psiFile.getVirtualFile();
        if (file == null) {
            return;
        }

        Editor editor = e.getData(CommonDataKeys.EDITOR);
        if (editor == null) {
            return;
        }

        Document document = LSPIJUtils.getDocument(file);
        if (document == null) {
            return;
        }
        // Consume LSP 'textDocument/implementation' request
        int offset = TargetElementUtil.adjustOffset(psiFile, document, editor.getCaretModel().getOffset());
        // Read once, for the language servers which are asked
        boolean whileIndexing = ProjectIndexingManager.isWaitingForIndexing(project);
        goTo(project, psiFile, document, editor, offset, e.getDataContext(), whileIndexing);
    }

    /**
     * Requests the locations at the given offset of the given file, in a background task, and shows them as the action
     * does: the location itself if there is one, in a popup if there are more, or a hint if there is none. Also for
     * the offset of a command of a language server, rather than the caret, as {@code roslyn.client.peekReferences}
     * (#2779).
     *
     * @param project     the project.
     * @param psiFile     the Psi file.
     * @param document    the document of the file.
     * @param editor      the editor of the file.
     * @param offset      the offset in the file.
     * @param dataContext the data context in which the locations are shown.
     */
    @ApiStatus.Internal
    public void goTo(@NotNull Project project,
                     @NotNull PsiFile psiFile,
                     @NotNull Document document,
                     @NotNull Editor editor,
                     int offset,
                     @NotNull DataContext dataContext) {
        // A command comes from a language server which runs, also while the IDE indexes: it asks as ever
        goTo(project, psiFile, document, editor, offset, dataContext, false);
    }

    private void goTo(@NotNull Project project,
                      @NotNull PsiFile psiFile,
                      @NotNull Document document,
                      @NotNull Editor editor,
                      int offset,
                      @NotNull DataContext dataContext,
                      boolean whileIndexing) {
        ProgressManager.getInstance().run(new Task.Backgroundable(project, getProgressTitle(psiFile, offset), true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                // A cancelled progress throws ProcessCanceledException, which shows nothing
                CompletableFuture<List<LocationData>> locationsFuture = whileIndexing
                        ? getLocations(psiFile, document, editor, offset, true)
                        // Which the action of a plugin can override
                        : getLocations(psiFile, document, editor, offset);
                if (!isDoneNormally(locationsFuture)) {
                    // textDocument/(declaration|implementation|references|typeDefinition) has been cancelled, or no
                    // language server has answered it (CancellationSupport has reported their errors), or it has
                    // failed (getLocations has logged it): there is no answer to show
                    return;
                }
                // textDocument/(declaration|implementation|references|typeDefinition) has been collected correctly
                List<LocationData> locations = locationsFuture.getNow(null);
                final List<LocationData> resultLocations = locations != null ? locations : Collections.emptyList();
                // Call "Find Usages" in popup mode.
                ApplicationManager.getApplication()
                        .invokeLater(() ->
                                LSPUsagesManager.getInstance(project).findShowUsagesInPopup(resultLocations,
                                        usageType,
                                        dataContext,
                                        null)
                        );
            }
        });
    }

    @Override
    public final void update(@NotNull AnActionEvent e) {
        e.getPresentation().setEnabled(canSupportAction(e));
    }


    private boolean canSupportAction(@NotNull AnActionEvent e) {
        Project project = e.getProject();
        if (project == null || project.isDisposed()) {
            return false;
        }

        PsiFile file = e.getData(CommonDataKeys.PSI_FILE);
        if (file == null) {
            return false;
        }
        var status = ProjectIndexingManager.canExecuteLSPFeature(file);
        if (status == ExecuteLSPFeatureStatus.NOT) {
            // The file is not associated to a language server
            return false;
        }
        if (status == ExecuteLSPFeatureStatus.AFTER_INDEXING) {
            return LanguageServersWhileIndexing.hasAny(file, clientFeatures -> {
                var feature = getFeature(clientFeatures);
                return feature != null && feature.isEnabledWhileIndexing(file)
                        && canSupportFeature(clientFeatures, file);
            });
        }
        // Check if the file can support the feature
        return LanguageServiceAccessor.getInstance(project)
                .hasAny(file, ls -> canSupportFeature(ls.getClientFeatures(), file));
    }


    /**
     * Returns true if a language server of the given file enables the action, but not what IntelliJ asks by itself, or
     * the other way round (#1617).
     *
     * @param file    the Psi file.
     * @param feature gives the feature of the action.
     * @return true if the action asks other language servers than IntelliJ does by itself.
     */
    @ApiStatus.Internal
    protected static boolean isEnabledApart(@NotNull PsiFile file,
                                            @NotNull Function<LSPClientFeatures, AbstractLSPGoToFeature> feature) {
        // Also a language server which is starting, as the request waits for it
        return ApplicationManager.getApplication().runReadAction((Computable<Boolean>) () ->
                LanguageServiceAccessor.getInstance(file.getProject())
                        .getLanguageServersMappedTo(file)
                        .stream()
                        .map(server -> feature.apply(server.getClientFeatures()))
                        .anyMatch(f -> f.isGoToActionEnabled(file) != f.isEnabled(file)));
    }

    /**
     * Returns the progress title used by the task monitor which execute the LSP GoTo feature.
     *
     * @param psiFile the Psi file.
     * @param offset  the offset.
     * @return the progress title used by the task monitor which execute the LSP GoTo feature.
     */
    protected abstract @NlsContexts.ProgressTitle @NotNull String getProgressTitle(@NotNull PsiFile psiFile,
                                                                                   int offset);

    /**
     * Returns the LSP {@link Location} list result of the execution of the LSP GoTo feature.
     *
     * @param psiFile  the Psi file.
     * @param document the document.
     * @param editor   the editor.
     * @param offset   the offset.
     * @return the LSP {@link Location} list result of the execution of the LSP GoTo feature.
     */
    protected abstract CompletableFuture<List<LocationData>> getLocations(@NotNull PsiFile psiFile,
                                                                          @NotNull Document document,
                                                                          @NotNull Editor editor,
                                                                          int offset);

    /**
     * Returns the locations, as {@link #getLocations(PsiFile, Document, Editor, int)}, also while the IDE indexes.
     *
     * @param psiFile       the Psi file.
     * @param document      the document.
     * @param editor        the editor.
     * @param offset        the offset.
     * @param whileIndexing true to ask only the language servers which are asked while the IDE indexes.
     * @return the locations.
     */
    @ApiStatus.Internal
    protected CompletableFuture<List<LocationData>> getLocations(@NotNull PsiFile psiFile,
                                                                 @NotNull Document document,
                                                                 @NotNull Editor editor,
                                                                 int offset,
                                                                 boolean whileIndexing) {
        return getLocations(psiFile, document, editor, offset);
    }

    /**
     * Returns the feature of the action, which tells whether the action asks a language server while the IDE indexes.
     *
     * @param clientFeatures the client features.
     * @return the feature, or null if the action asks none then.
     */
    @ApiStatus.Internal
    protected @Nullable AbstractLSPGoToFeature getFeature(@NotNull LSPClientFeatures clientFeatures) {
        return null;
    }

    /**
     * Returns true if the given language server is asked for the locations of a request.
     *
     * @param clientFeatures the client features of the language server.
     * @param file           the Psi file.
     * @param feature        the feature of the request.
     * @param goToAction     true if an action asks, and is enabled apart from what IntelliJ asks by itself.
     * @param whileIndexing  true if an action asks while the IDE indexes.
     * @return true if the given language server is asked.
     */
    @ApiStatus.Internal
    public static boolean isAsked(@NotNull LSPClientFeatures clientFeatures,
                                  @NotNull PsiFile file,
                                  @NotNull Function<LSPClientFeatures, ? extends AbstractLSPGoToFeature> feature,
                                  boolean goToAction,
                                  boolean whileIndexing) {
        if (whileIndexing) {
            return LanguageServersWhileIndexing.isAsked(clientFeatures, file, cf ->
                    feature.apply(cf).isEnabledWhileIndexing(file) && feature.apply(cf).isGoToActionEnabled(file));
        }
        return goToAction
                ? feature.apply(clientFeatures).isGoToActionEnabled(file)
                : feature.apply(clientFeatures).isEnabled(file);
    }

    /**
     * Returns true if the action is supported by the client features of the language server and false otherwise.
     *
     * @param clientFeatures the client features.
     * @param file           the Psi file.
     * @return true if the action is supported by the client features of the language server and false otherwise.
     */
    protected abstract boolean canSupportFeature(@NotNull LSPClientFeatures clientFeatures,
                                                 @NotNull PsiFile file);

    @Override
    public final @NotNull ActionUpdateThread getActionUpdateThread() {
        return ActionUpdateThread.BGT;
    }
}
