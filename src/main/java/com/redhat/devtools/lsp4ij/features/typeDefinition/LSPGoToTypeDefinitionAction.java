/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and typeDefinition
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.typeDefinition;

import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.client.features.AbstractLSPGoToFeature;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.features.AbstractLSPGoToAction;
import com.redhat.devtools.lsp4ij.usages.LSPUsageType;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;

/**
 * LSP Go To TypeDefinition.
 */
public class LSPGoToTypeDefinitionAction extends AbstractLSPGoToAction {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPGoToTypeDefinitionAction.class);

    public LSPGoToTypeDefinitionAction() {
        super(LSPUsageType.TypeDefinitions);
    }

    @Override
    protected CompletableFuture<List<LocationData>> getLocations(@NotNull PsiFile psiFile,
                                                                 @NotNull Document document,
                                                                 @NotNull Editor editor,
                                                                 int offset) {
        return getLocations(psiFile, document, editor, offset, false);
    }

    @Override
    protected CompletableFuture<List<LocationData>> getLocations(@NotNull PsiFile psiFile,
                                                                 @NotNull Document document,
                                                                 @NotNull Editor editor,
                                                                 int offset,
                                                                 boolean whileIndexing) {
        LSPTypeDefinitionSupport typeDefinitionSupport = LSPFileSupport.getSupport(psiFile).getTypeDefinitionSupport();
        var params = new LSPTypeDefinitionParams(new TextDocumentIdentifier(),
                LSPIJUtils.toPosition(offset, document), offset)
                .ofGoToAction(!whileIndexing && isEnabledApart(psiFile, LSPClientFeatures::getTypeDefinitionFeature))
                .ofWhileIndexing(whileIndexing);
        CompletableFuture<List<LocationData>> typeDefinitionsFuture = typeDefinitionSupport.getAnsweredTypeDefinitions(params);
        try {
            awaitWithCheckCanceled(typeDefinitionsFuture);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException ignore) {
        }
        return typeDefinitionsFuture;
    }

    @Override
    protected @NotNull AbstractLSPGoToFeature getFeature(@NotNull LSPClientFeatures clientFeatures) {
        return clientFeatures.getTypeDefinitionFeature();
    }

    @Override
    protected boolean canSupportFeature(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file) {
        var feature = clientFeatures.getTypeDefinitionFeature();
        return feature.isGoToActionEnabled(file) && feature.isSupported(file);
    }

    @Override
    protected @NotNull String getProgressTitle(@NotNull PsiFile psiFile,
                                               int offset) {
        return LanguageServerBundle.message("lsp.goto.typeDefinition.progress.title", psiFile.getName(), offset);
    }
}
