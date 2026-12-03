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

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPInlayHintFeature;
import com.redhat.devtools.lsp4ij.server.definition.ClientConfigurableLanguageServerDefinition;
import org.jetbrains.annotations.NotNull;

/**
 * The inlay hint feature of a user-defined language server, which limits the length of the inlay hints of a line as its
 * client configuration says ({@code inlayHint.maximumLength}).
 */
public class UserDefinedInlayHintFeature extends LSPInlayHintFeature {

    @Override
    public int getMaximumLength(@NotNull PsiFile file) {
        var serverDefinition = (ClientConfigurableLanguageServerDefinition) getClientFeatures().getServerDefinition();
        ClientConfigurationSettings clientConfiguration = serverDefinition.getLanguageServerClientConfiguration();
        return clientConfiguration != null ? Math.max(0, clientConfiguration.inlayHint.maximumLength) : super.getMaximumLength(file);
    }
}
