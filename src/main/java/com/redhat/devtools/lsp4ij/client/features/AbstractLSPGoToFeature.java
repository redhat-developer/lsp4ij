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
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

/**
 * Abstract class for an LSP document feature which has an action of its own in the {@code Go To} menu, next to what
 * IntelliJ asks by itself, as for {@code Find Usages}.
 */
public abstract class AbstractLSPGoToFeature extends AbstractLSPDocumentFeature {

    /**
     * Returns true if the action of this feature in the {@code Go To} menu, as {@code LSP Reference(s)}, is enabled for
     * the given file, and false otherwise: as {@link #isEnabled(PsiFile)} by default.
     * <p>
     * A plugin whose users can turn off what the language server adds to IntelliJ's own navigation, as for a language
     * which the IDE supports itself, returns false in {@link #isEnabled(PsiFile)} then, and true here, so that the
     * action, which the user chooses, still asks the language server (#1617). {@code Ctrl+Click} on a reference is
     * turned off with {@link LSPDefinitionFeature#isEnabled(PsiFile)}, which has no such action.
     * <p>
     * As {@link #isEnabled(PsiFile)}, it is called before the language server which matches the file is started.
     *
     * @param file the file.
     * @return true if the action of this feature in the {@code Go To} menu is enabled for the given file.
     * @since 0.31.3
     */
    public boolean isGoToActionEnabled(@NotNull PsiFile file) {
        return isEnabled(file);
    }

    /**
     * Returns true if the action of this feature in the {@code Go To} menu, as {@code LSP Reference(s)}, also asks the
     * language server while the IDE indexes, and false otherwise.
     * <p>
     * As for {@link LSPHoverFeature#isEnabledWhileIndexing(PsiFile)}, only a language server which runs already is
     * asked then. Return true for a language server which answers by itself. One which asks the IDE for its answer, as
     * for the classes of the project, needs the indexes, and must wait for them. {@link #isGoToActionEnabled(PsiFile)},
     * which must be true too, must need no index either.
     * <p>
     * The action is disabled while the plugin of a language server of the file needs the indexes to tell whether its
     * language server is for the file, with a {@link com.redhat.devtools.lsp4ij.DocumentMatcher}.
     *
     * @param file the file.
     * @return true if the action also asks the language server while the IDE indexes, and false otherwise.
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public boolean isEnabledWhileIndexing(@NotNull PsiFile file) {
        return false;
    }
}
