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
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenModifier;
import com.redhat.devtools.lsp4ij.features.semanticTokens.LSPSemanticTokenType;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.definition.ClientConfigurableLanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings.ClientConfigurationSemanticTokenTypeSettings;
import com.redhat.devtools.lsp4ij.server.definition.launching.ClientConfigurationSettings.ClientConfigurationSemanticTokensSettings;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * The semantic tokens of a user-defined language server, which its client configuration can turn off with
 * {@code semanticTokens.enabled}, and whose custom types and modifiers it declares with
 * {@code semanticTokens.customTokenTypes} and {@code semanticTokens.customTokenModifiers}.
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

    @Override
    public @Nullable Boolean getAugmentsSyntaxTokens() {
        var settings = getSettings();
        // As the client configuration says, and otherwise as the file associations of the language server say
        return settings != null && settings.augmentsSyntaxTokens != null
                ? settings.augmentsSyntaxTokens
                : super.getAugmentsSyntaxTokens();
    }

    @Override
    public @NotNull List<LSPSemanticTokenType> getCustomSemanticTokenTypes() {
        var settings = getSettings();
        if (settings == null || settings.customTokenTypes == null) {
            return List.of();
        }
        // A type without a name is left out
        return settings.customTokenTypes.stream()
                .filter(type -> type != null && StringUtils.isNotBlank(type.id))
                .map(UserDefinedSemanticTokensFeature::toTokenType)
                .toList();
    }

    @Override
    public @NotNull List<LSPSemanticTokenModifier> getCustomSemanticTokenModifiers() {
        var settings = getSettings();
        if (settings == null || settings.customTokenModifiers == null) {
            return List.of();
        }
        // A modifier without a name is left out
        return settings.customTokenModifiers.stream()
                .filter(modifier -> modifier != null && StringUtils.isNotBlank(modifier.id))
                .map(modifier -> new LSPSemanticTokenModifier(modifier.id, blankToNull(modifier.superModifier)))
                .toList();
    }

    private static @NotNull LSPSemanticTokenType toTokenType(@NotNull ClientConfigurationSemanticTokenTypeSettings settings) {
        var type = new LSPSemanticTokenType(Objects.requireNonNull(settings.id), blankToNull(settings.superType))
                .withTextAttributesKey(blankToNull(settings.textAttributesKey));
        if (settings.identifier != null) {
            type = type.withIdentifier(settings.identifier);
        }
        if (settings.declaration != null) {
            type = type.withDeclaration(settings.declaration);
        }
        if (settings.type != null) {
            type = type.withType(settings.type);
        }
        if (settings.keyword != null) {
            type = type.withKeyword(settings.keyword);
        }
        return type;
    }

    private static @Nullable String blankToNull(@Nullable String value) {
        return StringUtils.isNotBlank(value) ? value : null;
    }
}
