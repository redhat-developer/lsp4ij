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
import com.redhat.devtools.lsp4ij.server.capabilities.InlineCompletionCapabilityRegistry;
import org.eclipse.lsp4j.ServerCapabilities;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * LSP inline completion feature.
 * <p>
 * Unlike most features of {@link LSPClientFeatures}, it stays {@link ApiStatus.Experimental}: LSP 3.18, which
 * adds {@code textDocument/inlineCompletion}, is still a draft, as LSP4J marks it, and the API can change with it (see
 * <a href="https://github.com/redhat-developer/lsp4ij/issues/2751">#2751</a>).
 *
 * @since LSP 3.18.0
 */
@ApiStatus.Experimental
public class LSPInlineCompletionFeature extends AbstractLSPDocumentFeature {

    private InlineCompletionCapabilityRegistry inlineCompletionCapabilityRegistry;

    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return isInlineCompletionSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support inline completion and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support inline completion and false otherwise.
     */
    public boolean isInlineCompletionSupported(@NotNull PsiFile file) {
        return getInlineCompletionCapabilityRegistry().isInlineCompletionSupported(file);
    }

    @ApiStatus.Internal
    public InlineCompletionCapabilityRegistry getInlineCompletionCapabilityRegistry() {
        if (inlineCompletionCapabilityRegistry == null) {
            initInlineCompletionCapabilityRegistry();
        }
        return inlineCompletionCapabilityRegistry;
    }

    private synchronized void initInlineCompletionCapabilityRegistry() {
        if (inlineCompletionCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        inlineCompletionCapabilityRegistry = new InlineCompletionCapabilityRegistry(clientFeatures);
        inlineCompletionCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        if (inlineCompletionCapabilityRegistry != null) {
            inlineCompletionCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }

    /**
     * Returns true if inline completion should be enabled for the specified file.
     * By default, returns true, as for the other LSP features.
     *
     * @param file the file
     * @return true if inline completion should be enabled for the specified file
     */
    @Override
    public boolean isEnabled(@NotNull PsiFile file) {
        // Enabled as the other LSP features are. The class stays experimental because the LSP 3.18 inlineCompletion it
        // implements is still a draft (#2751), not because inline completion is opt-in
        return super.isEnabled(file);
    }
}
