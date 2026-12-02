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
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.codeInsight.codeVision.CodeVisionAnchorKind;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import com.redhat.devtools.lsp4ij.server.definition.ClientConfigurableLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

/**
 * The code lens feature of a user-defined language server, which shows its code lenses where its client configuration
 * says ({@code codeLens.position}).
 */
public class UserDefinedCodeLensFeature extends LSPCodeLensFeature {

    @Override
    public @NotNull CodeVisionAnchorKind getAnchor(@NotNull PsiFile file) {
        var serverDefinition = (ClientConfigurableLanguageServerDefinition) getClientFeatures().getServerDefinition();
        ClientConfigurationSettings clientConfiguration = serverDefinition.getLanguageServerClientConfiguration();
        String position = clientConfiguration != null ? clientConfiguration.codeLens.position : null;
        if ("right".equalsIgnoreCase(position)) {
            return CodeVisionAnchorKind.Right;
        }
        if ("top".equalsIgnoreCase(position)) {
            return CodeVisionAnchorKind.Top;
        }
        return super.getAnchor(file);
    }
}
