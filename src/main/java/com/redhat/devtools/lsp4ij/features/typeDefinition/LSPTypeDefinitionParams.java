/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and typeDefinition
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.typeDefinition;

import org.eclipse.lsp4j.TypeDefinitionParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * LSP typeDefinition parameters which hosts the offset where typeDefinition has been triggered.
 */
public class LSPTypeDefinitionParams extends TypeDefinitionParams {

    // Use transient to avoid serializing the fields when GSON will be processed
    private transient final int offset;
    private transient boolean goToAction;
    private transient boolean whileIndexing;

    public LSPTypeDefinitionParams(TextDocumentIdentifier textDocument, Position position, int offset) {
        super.setTextDocument(textDocument);
        super.setPosition(position);
        this.offset = offset;
    }

    public int getOffset() {
        return offset;
    }

    /**
     * Returns true if the action of the {@code Go To} menu asks, and asks other language servers than IntelliJ does by
     * itself.
     */
    @ApiStatus.Internal
    public boolean isGoToAction() {
        return goToAction;
    }

    /**
     * Sets whether the action of the {@code Go To} menu asks, and a plugin enables it apart from what IntelliJ asks by
     * itself (#1617). When none does, the action takes the answer which IntelliJ got already.
     *
     * @param goToAction true if the action asks, and is enabled apart.
     * @return these parameters.
     */
    @ApiStatus.Internal
    public @NotNull LSPTypeDefinitionParams ofGoToAction(boolean goToAction) {
        this.goToAction = goToAction;
        return this;
    }

    /**
     * Returns true if the action of the {@code Go To} menu asks while the IDE indexes, and so only the language servers
     * which need no index.
     */
    @ApiStatus.Internal
    public boolean isWhileIndexing() {
        return whileIndexing;
    }

    /**
     * Sets whether the action of the {@code Go To} menu asks while the IDE indexes (#2997).
     *
     * @param whileIndexing true if the action asks while the IDE indexes.
     * @return these parameters.
     */
    @ApiStatus.Internal
    public @NotNull LSPTypeDefinitionParams ofWhileIndexing(boolean whileIndexing) {
        this.whileIndexing = whileIndexing;
        return this;
    }
}
