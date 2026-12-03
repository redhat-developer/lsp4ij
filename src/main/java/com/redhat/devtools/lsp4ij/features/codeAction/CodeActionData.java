/*******************************************************************************
 * Copyright (c) 2024 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.codeAction;

import com.redhat.devtools.lsp4ij.LanguageServerItem;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.stream.Stream;

/**
 * LSP document link data.
 *
 * @param codeAction               the LSP code action.
 * @param languageServer         the language server which has created the code action.
 * @param documentation          true if the code action is the command of the documentation that the language server
 *                               gives for the kind of its code actions, shown after them as a "Learn more" entry.
 */
public record CodeActionData(

        @NotNull Either<Command, CodeAction> codeAction,
        @NotNull LanguageServerItem languageServer,
        boolean documentation) {

    public CodeActionData(@NotNull Either<Command, CodeAction> codeAction,
                          @NotNull LanguageServerItem languageServer) {
        this(codeAction, languageServer, false);
    }

    /**
     * Returns the given code actions of the given language server, followed by the command of the documentation that
     * the server gives for their kind, if the code action feature shows one.
     *
     * @param codeActions    the code actions of the language server, as shown.
     * @param languageServer the language server.
     * @return the code actions, followed by the documentation entry, if any.
     */
    public static @NotNull List<CodeActionData> withDocumentation(
            @NotNull List<Either<Command, CodeAction>> codeActions,
            @NotNull LanguageServerItem languageServer) {
        Command documentation = languageServer.getClientFeatures().getCodeActionFeature().getDocumentation(codeActions);
        return Stream.concat(
                        codeActions.stream().map(codeAction -> new CodeActionData(codeAction, languageServer)),
                        Stream.ofNullable(documentation)
                                .map(command -> new CodeActionData(Either.forLeft(command), languageServer, true)))
                .toList();
    }
}
