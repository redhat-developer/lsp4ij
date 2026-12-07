/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.features.files;

import com.intellij.psi.PsiElement;
import com.intellij.refactoring.rename.RenamePsiFileProcessor;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.Map;

/**
 * Renames a file or a directory as the platform's {@link RenamePsiFileProcessor} does, which it precedes, and asks the
 * language servers for the {@code workspace/willRenameFiles} edit of the rename while the rename detects its
 * conflicts: a server which answers with an error, as one that cannot update the references safely, adds a conflict
 * with its message, and the conflicts dialog asks whether to rename the file without its edit, before the file changes
 * (#2436).
 * <p>
 * IntelliJ asks only the first processor of the renamed element for its conflicts, and stops a rename only in its
 * conflicts dialog. A rename that another processor handles, as that of a class with its file, sends its requests in
 * {@link WillRenameFilesRefactoringHelper}, which reports an error that it can no longer stop the rename for.
 */
public class WillRenameFilesFileRenameProcessor extends RenamePsiFileProcessor {

    @Override
    public boolean canProcessElement(@NotNull PsiElement element) {
        return super.canProcessElement(element) && element.isValid()
                && WillRenameFilesPreparation.isWillRenameFilesSupported(element.getProject());
    }

    @Override
    public void findExistingNameConflicts(@NotNull PsiElement element,
                                          @NotNull String newName,
                                          @NotNull MultiMap<PsiElement, String> conflicts,
                                          @NotNull Map<PsiElement, String> allRenames) {
        super.findExistingNameConflicts(element, newName, conflicts, allRenames);
        WillRenameFilesPreparation.getInstance(element.getProject()).detectConflicts(List.of(element), conflicts);
    }
}
