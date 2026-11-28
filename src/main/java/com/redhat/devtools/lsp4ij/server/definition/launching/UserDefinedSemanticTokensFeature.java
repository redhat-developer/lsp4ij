/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.server.definition.launching;

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature;
import com.redhat.devtools.lsp4ij.server.definition.ClientConfigurableLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings.ClientConfigurationSemanticTokensSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The semantic tokens of a user-defined language server, which its client configuration can turn off with
 * {@code semanticTokens.enabled}.
 */
public class UserDefinedSemanticTokensFeature extends LSPSemanticTokensFeature {

    private @Nullable ClientConfigurationSemanticTokensSettings getSettings() {
        var serverDefinition = (ClientConfigurableLanguageServerDefinition) getClientFeatures().getServerDefinition();
        ClientConfigurationSettings clientConfiguration = serverDefinition.getLanguageServerClientConfiguration();
        return clientConfiguration != null ? clientConfiguration.semanticTokens : null;
    }

    @Override
    public boolean isEnabled(@NotNull PsiFile file) {
        var settings = getSettings();
        // Enabled unless the client configuration turns it off
        return super.isEnabled(file) && (settings == null || settings.enabled);
    }
}
