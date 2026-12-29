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
package com.redhat.devtools.lsp4ij.client.features;

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.server.capabilities.MonikerCapabilityRegistry;
import org.eclipse.lsp4j.Moniker;
import org.eclipse.lsp4j.ServerCapabilities;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * LSP moniker feature: the name which a language server gives a symbol beyond its file, as the fully qualified name of
 * a PHP method, which {@code Copy LSP Qualified Name} copies.
 *
 * @since 0.31.3
 */
@ApiStatus.Experimental
public class LSPMonikerFeature extends AbstractLSPDocumentFeature {

    private MonikerCapabilityRegistry monikerCapabilityRegistry;

    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return isMonikerSupported(file);
    }

    /**
     * Returns true if the language server supports the monikers of the given file, and false otherwise.
     *
     * @param file the file.
     * @return true if the language server supports the monikers of the given file, and false otherwise.
     */
    public boolean isMonikerSupported(@NotNull PsiFile file) {
        return getMonikerCapabilityRegistry().isMonikerSupported(file);
    }

    /**
     * Returns the text which {@code Copy LSP Qualified Name} copies for the given moniker, or null to ignore it. The
     * default is its identifier.
     *
     * @param moniker the moniker.
     * @return the text to copy for the given moniker, or null to ignore it.
     */
    public @Nullable String getText(@NotNull Moniker moniker) {
        return moniker.getIdentifier();
    }

    @ApiStatus.Internal
    public MonikerCapabilityRegistry getMonikerCapabilityRegistry() {
        if (monikerCapabilityRegistry == null) {
            initMonikerCapabilityRegistry();
        }
        return monikerCapabilityRegistry;
    }

    private synchronized void initMonikerCapabilityRegistry() {
        if (monikerCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        monikerCapabilityRegistry = new MonikerCapabilityRegistry(clientFeatures);
        monikerCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        if (monikerCapabilityRegistry != null) {
            monikerCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }
}
