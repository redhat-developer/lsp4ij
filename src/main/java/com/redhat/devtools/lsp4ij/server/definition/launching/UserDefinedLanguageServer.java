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

import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * The requests of their own which LSP4IJ sends to the language servers of its templates. They are declared here, as
 * LSP4J drops the answer to a request which the interface of the language server doesn't declare.
 */
@ApiStatus.Internal
public interface UserDefinedLanguageServer extends LanguageServer {

    /**
     * The template of the request {@code angular/getComponentsWithTemplateFile}.
     *
     * @param textDocument the HTML template.
     */
    record AngularTemplateParams(@NotNull TextDocumentIdentifier textDocument) {
    }

    /**
     * Asks the Angular Language Server for the components which use an HTML template (#3030).
     *
     * @param params the template.
     * @return the components, and null when the template is in no Angular project.
     */
    @JsonRequest("angular/getComponentsWithTemplateFile")
    @NotNull CompletableFuture<@Nullable List<Location>> getAngularComponentsWithTemplateFile(
            @NotNull AngularTemplateParams params);
}
