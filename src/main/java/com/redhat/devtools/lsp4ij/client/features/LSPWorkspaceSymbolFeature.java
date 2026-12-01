/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client.features;

import com.redhat.devtools.lsp4ij.ServerStatus;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.SymbolInformation;
import org.eclipse.lsp4j.SymbolTag;
import org.eclipse.lsp4j.WorkspaceSymbol;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

import static com.redhat.devtools.lsp4ij.server.capabilities.TextDocumentServerCapabilityRegistry.hasCapability;

/**
 * LSP workspace symbol feature.
 */
@ApiStatus.Experimental
public class LSPWorkspaceSymbolFeature extends AbstractLSPWorkspaceFeature {

    @Override
    public boolean isEnabled() {
        var serverStatus = getServerStatus();
        return serverStatus == ServerStatus.starting || serverStatus == ServerStatus.started;
    }

    @Override
    public boolean isSupported() {
        var serverCapabilities = getClientFeatures().getServerWrapper().getServerCapabilitiesSync();
        return serverCapabilities != null &&
                hasCapability(serverCapabilities.getWorkspaceSymbolProvider());
    }

    /**
     * Returns true if the given symbol of a 'workspace/symbol' answer is deprecated, which Go to Symbol strikes out: it
     * has the tag {@link SymbolTag#Deprecated}, or the boolean {@code deprecated}, which servers still send to a client
     * that declares no {@code tagSupport}.
     *
     * @param symbol the symbol.
     * @return true if the given symbol is deprecated and false otherwise.
     */
    public boolean isDeprecated(@NotNull SymbolInformation symbol) {
        // The boolean is deprecated since LSP 3.16, in favour of the tags, which LSP4J 1.0 has
        return hasDeprecatedTag(symbol.getTags()) || Boolean.TRUE.equals(symbol.getDeprecated());
    }

    /**
     * Returns true if the given symbol of a 'workspace/symbol' answer is deprecated, which Go to Symbol strikes out: it
     * has the tag {@link SymbolTag#Deprecated}.
     *
     * @param symbol the symbol.
     * @return true if the given symbol is deprecated and false otherwise.
     */
    public boolean isDeprecated(@NotNull WorkspaceSymbol symbol) {
        return hasDeprecatedTag(symbol.getTags());
    }

    private static boolean hasDeprecatedTag(@Nullable List<SymbolTag> tags) {
        return tags != null && tags.contains(SymbolTag.Deprecated);
    }

    /**
     * Returns true if the language server resolves the location of a workspace symbol with 'workspaceSymbol/resolve'
     * and false otherwise.
     *
     * @return true if the language server resolves the location of a workspace symbol and false otherwise.
     */
    public boolean isResolveSupported() {
        var serverCapabilities = getClientFeatures().getServerWrapper().getServerCapabilitiesSync();
        var workspaceSymbolProvider = serverCapabilities != null ? serverCapabilities.getWorkspaceSymbolProvider() : null;
        return workspaceSymbolProvider != null && workspaceSymbolProvider.isRight()
                && Boolean.TRUE.equals(workspaceSymbolProvider.getRight().getResolveProvider());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        // Do nothing
    }

    /**
     * Determines whether or not the language server's workspace/symbol feature implementation is efficient enough to
     * support the JetBrains' IDE's gotoClassContributor EP. In general, the action associated with that EP is invoked
     * much more frequently than the action associated with the IDE's gotoSymbolContributor, so this method should only
     * return true if the language server's implementation of workspace/symbol can realistically accommodate those
     * requests.
     *
     * @return true if the language server's workspace/symbol feature can support the IDE's gotoClassContributor EP
     * efficiently; otherwise false
     */
    public boolean supportsGotoClass() {
        // Default to unsupported
        return false;
    }
}
