/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and signatureHelp
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.server.capabilities.SignatureHelpCapabilityRegistry;
import org.eclipse.lsp4j.ServerCapabilities;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * LSP signatureHelp feature.
 */
public class LSPSignatureHelpFeature extends AbstractLSPDocumentFeature {

    private SignatureHelpCapabilityRegistry signatureHelpCapabilityRegistry;

    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return isSignatureHelpSupported(file);
    }

    /**
     * Returns true if the language server is also asked for its signature help while the IDE indexes, and false
     * otherwise.
     * <p>
     * As for {@link LSPHoverFeature#isEnabledWhileIndexing(PsiFile)}, only a language server which runs already is
     * asked then. Return true for a language server which answers by itself. One which asks the IDE for its answer, as
     * for the classes of the project, needs the indexes, and must wait for them. {@link #isEnabled(PsiFile)}, which
     * must be true too, must need no index either.
     * <p>
     * No language server of the file is asked while the plugin of one of them needs the indexes to tell whether its
     * language server is for the file, with a {@link com.redhat.devtools.lsp4ij.DocumentMatcher}.
     *
     * @param file the file.
     * @return true if the language server is also asked for its signature help while the IDE indexes, and false
     * otherwise.
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
        return false;
    }

    /**
     * Returns true if the file associated with a language server can support signatureHelp and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support signatureHelp and false otherwise.
     */
    public boolean isSignatureHelpSupported(@NotNull PsiFile file) {
        return getSignatureHelpCapabilityRegistry().isSignatureHelpSupported(file);
    }

    @ApiStatus.Internal
    public SignatureHelpCapabilityRegistry getSignatureHelpCapabilityRegistry() {
        if (signatureHelpCapabilityRegistry == null) {
            initSignatureHelpCapabilityRegistry();
        }
        return signatureHelpCapabilityRegistry;
    }

    private synchronized void initSignatureHelpCapabilityRegistry() {
        if (signatureHelpCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        signatureHelpCapabilityRegistry = new SignatureHelpCapabilityRegistry(clientFeatures);
        signatureHelpCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        if (signatureHelpCapabilityRegistry != null) {
            signatureHelpCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }

    /**
     * Returns true if the given character is defined as "signature trigger" in the server capability of the language server and false otherwise.
     *
     * @param file the file.
     * @param charTyped the current typed character.
     * @return true if the given character is defined as "signature trigger" in the server capability of the language server and false otherwise.
     */
    public boolean isSignatureTriggerCharactersSupported(@NotNull PsiFile file, String charTyped) {
        return getSignatureHelpCapabilityRegistry().isSignatureTriggerCharactersSupported(file, charTyped);
    }

}
