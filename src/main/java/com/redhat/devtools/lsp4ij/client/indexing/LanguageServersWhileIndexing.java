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
package com.redhat.devtools.lsp4ij.client.indexing;

import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Predicate;

/**
 * The language servers of a file which are asked for an LSP feature also while the IDE indexes.
 */
@ApiStatus.Internal
public final class LanguageServersWhileIndexing {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageServersWhileIndexing.class);

    private LanguageServersWhileIndexing() {
    }

    /**
     * Returns true if a language server of the given file is asked for an LSP feature while the IDE indexes.
     *
     * @param file      the file.
     * @param isEnabled tells whether the feature is enabled for the file, and while the IDE indexes.
     * @return true if a language server of the given file is asked for an LSP feature while the IDE indexes.
     */
    public static boolean hasAny(@NotNull PsiFile file, @NotNull Predicate<LSPClientFeatures> isEnabled) {
        var accessor = LanguageServiceAccessor.getInstance(file.getProject());
        if (accessor.isMatchedAsynchronously(file)) {
            // The feature would wait until the IDE has indexed
            return false;
        }
        return accessor.getLanguageServersMappedTo(file).stream()
                .anyMatch(ls -> isAsked(ls.getClientFeatures(), file, isEnabled));
    }

    /**
     * Returns true if the given language server is asked for an LSP feature while the IDE indexes. One which can't tell
     * isn't, and doesn't keep the other language servers of the file from answering.
     *
     * @param clientFeatures the client features of the language server.
     * @param file           the file.
     * @param isEnabled      tells whether the feature is enabled for the file, and while the IDE indexes.
     * @return true if the given language server is asked for an LSP feature while the IDE indexes.
     */
    public static boolean isAsked(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file,
                                  @NotNull Predicate<LSPClientFeatures> isEnabled) {
        // A feature starts none while the IDE indexes: the selection of a file does, for one which may start then
        if (clientFeatures.getServerStatus() != ServerStatus.started) {
            return false;
        }
        try {
            return isEnabled.test(clientFeatures) && clientFeatures.isEnabled(file.getVirtualFile());
        } catch (IndexNotReadyException e) {
            LOGGER.debug("The language server '{}' needs the indexes to tell whether an LSP feature is enabled",
                    clientFeatures.getServerDefinition().getId());
            return false;
        }
    }
}
