/*******************************************************************************
 * Copyright (c) 2026 Red Hat, Inc. and others.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * SPDX-License-Identifier: EPL-2.0
 ******************************************************************************/
package com.redhat.devtools.lsp4ij;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.FileViewProvider;
import com.intellij.psi.LanguageFileViewProviders;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiInvalidElementAccessException;
import com.intellij.psi.PsiManager;
import com.intellij.psi.SingleRootFileViewProvider;
import com.intellij.psi.impl.source.PsiPlainTextFileImpl;
import org.jetbrains.annotations.NotNull;

/**
 * Text files whose PSI reports, as the PSI of a class file and stub-based PSI do, that it is invalid when asked for the
 * file it is in. Most PSI doesn't, and the Java plugin, which has the PSI of class files, isn't in the tests (#2709).
 */
final class CheckedTextFiles {

    private CheckedTextFiles() {
    }

    /**
     * Gives the text files that get their PSI from now on, until the given disposable is disposed, a
     * {@link CheckedTextFile} as their PSI.
     *
     * @param parentDisposable the disposable.
     */
    static void register(@NotNull Disposable parentDisposable) {
        LanguageFileViewProviders.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE,
                (file, language, manager, eventSystemEnabled) -> new CheckedTextFileViewProvider(manager, file, eventSystemEnabled),
                parentDisposable);
    }

    /**
     * Gives a text file a {@link CheckedTextFile} as its PSI.
     */
    private static final class CheckedTextFileViewProvider extends SingleRootFileViewProvider {

        CheckedTextFileViewProvider(@NotNull PsiManager manager, @NotNull VirtualFile file, boolean eventSystemEnabled) {
            super(manager, file, eventSystemEnabled);
        }

        @Override
        protected @NotNull PsiFile createFile(@NotNull Project project, @NotNull VirtualFile file, @NotNull FileType fileType) {
            return new CheckedTextFile(this);
        }
    }

    /**
     * The PSI of a text file, which reports, as the PSI of a class file does, that it is invalid when asked for the file
     * it is in.
     */
    static final class CheckedTextFile extends PsiPlainTextFileImpl {

        private CheckedTextFile(@NotNull FileViewProvider viewProvider) {
            super(viewProvider);
        }

        @Override
        public @NotNull PsiFile getContainingFile() {
            if (!isValid()) {
                throw new PsiInvalidElementAccessException(this);
            }
            return this;
        }
    }
}
