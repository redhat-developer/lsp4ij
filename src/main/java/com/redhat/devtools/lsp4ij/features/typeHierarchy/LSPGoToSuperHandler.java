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
package com.redhat.devtools.lsp4ij.features.typeHierarchy;

import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.lang.LanguageCodeInsightActionHandler;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.progress.Task;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.ExecuteLSPFeatureStatus;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.usages.LSPUsageType;
import com.redhat.devtools.lsp4ij.usages.LSPUsagesManager;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.TypeHierarchySupertypesParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;

/**
 * Go to Super (Ctrl+U) with LSP 'typeHierarchy/supertypes': goes from the type at the caret to its supertypes, which
 * the language server gives for the items of 'textDocument/prepareTypeHierarchy' at the caret, as the Type Hierarchy
 * view shows them (#652). One supertype is opened at once, and several are shown in a popup, as Go to Implementation
 * shows its implementations.
 * <p>
 * LSP4IJ registers it for the {@code TEXT} and {@code textmate} languages; a plugin registers it for its own language
 * with the {@code codeInsight.gotoSuper} extension point.
 */
public class LSPGoToSuperHandler implements LanguageCodeInsightActionHandler {

    @Override
    public boolean isValidFor(Editor editor, PsiFile file) {
        if (file == null || ProjectIndexingManager.canExecuteLSPFeature(file) != ExecuteLSPFeatureStatus.NOW) {
            return false;
        }
        return LanguageServiceAccessor.getInstance(file.getProject())
                .hasAny(file, ls -> ls.getClientFeatures().getTypeHierarchyFeature().isEnabled(file)
                        && ls.getClientFeatures().getTypeHierarchyFeature().isSupported(file));
    }

    @Override
    public void invoke(@NotNull Project project, @NotNull Editor editor, @NotNull PsiFile psiFile) {
        Document document = editor.getDocument();
        int offset = TargetElementUtil.adjustOffset(psiFile, document, editor.getCaretModel().getOffset());
        DataContext dataContext = SimpleDataContext.getSimpleContext(CommonDataKeys.EDITOR, editor);
        String title = LanguageServerBundle.message("lsp.goto.super.progress.title", psiFile.getName(), offset);
        ProgressManager.getInstance().run(new Task.Backgroundable(project, title, true) {
            @Override
            public void run(@NotNull ProgressIndicator indicator) {
                // A cancelled progress throws ProcessCanceledException, which shows nothing
                List<LocationData> supertypes = getSupertypes(psiFile, document, offset);
                if (supertypes == null) {
                    // A request has been cancelled, or no language server has answered it (CancellationSupport has
                    // reported their errors): there is no answer to show
                    return;
                }
                ApplicationManager.getApplication().invokeLater(() ->
                        LSPUsagesManager.getInstance(project)
                                .findShowUsagesInPopup(supertypes, LSPUsageType.Supertypes, dataContext, null));
            }
        });
    }

    @Override
    public boolean startInWriteAction() {
        return false;
    }

    /**
     * Returns the supertypes of the types at the given offset, as the locations of their names, and null when a
     * request has no answer.
     */
    private static @Nullable List<LocationData> getSupertypes(@NotNull PsiFile psiFile,
                                                              @NotNull Document document,
                                                              int offset) {
        LSPFileSupport fileSupport = LSPFileSupport.getSupport(psiFile);
        var params = new LSPTypeHierarchyPrepareParams(new TextDocumentIdentifier(), LSPIJUtils.toPosition(offset, document), offset);
        CompletableFuture<List<TypeHierarchyItemData>> types = fileSupport.getPrepareTypeHierarchySupport()
                .getPrepareTypeHierarchies(params);
        if (!await(types)) {
            return null;
        }
        List<LocationData> supertypes = new ArrayList<>();
        for (TypeHierarchyItemData type : Objects.requireNonNullElse(types.getNow(null), List.<TypeHierarchyItemData>of())) {
            CompletableFuture<List<TypeHierarchyItemData>> supertypesOfType = fileSupport.getTypeHierarchySupertypesSupport()
                    .getTypeHierarchySupertypes(new TypeHierarchySupertypesParams(type.typeHierarchyItem()));
            if (!await(supertypesOfType)) {
                return null;
            }
            for (TypeHierarchyItemData supertype : Objects.requireNonNullElse(supertypesOfType.getNow(null), List.<TypeHierarchyItemData>of())) {
                var item = supertype.typeHierarchyItem();
                supertypes.add(new LocationData(new Location(item.getUri(), item.getSelectionRange()), supertype.languageServer()));
            }
        }
        return supertypes;
    }

    /**
     * Waits for the given request, and returns true if it has an answer, and false otherwise.
     *
     * @throws ProcessCanceledException if the progress is cancelled.
     */
    private static boolean await(@NotNull CompletableFuture<?> request) {
        try {
            awaitWithCheckCanceled(request);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return false;
        }
        return isDoneNormally(request);
    }
}
