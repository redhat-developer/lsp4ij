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
package com.redhat.devtools.lsp4ij.features.formatting;

import com.intellij.formatting.service.AsyncDocumentFormattingService;
import com.intellij.formatting.service.AsyncFormattingRequest;
import com.intellij.lang.LanguageFormattingRestriction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPFileSupport;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.LSPFormattingFeature;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.List;

/**
 * Abstract class for LSP {@link AsyncDocumentFormattingService} implementation.
 */
public abstract class AbstractLSPFormattingService extends AsyncDocumentFormattingService {

    @Nullable
    @Override
    protected FormattingTask createFormattingTask(@NotNull AsyncFormattingRequest formattingRequest) {
        File ioFile = formattingRequest.getIOFile();
        if (ioFile == null) {
            return null;
        }
        VirtualFile file = LSPIJUtils.findResourceFor(ioFile);
        if (file == null) {
            return null;
        }
        Project project = formattingRequest.getContext().getProject();
        PsiFile psiFile = LSPIJUtils.getPsiFile(file, project);
        if (psiFile == null) {
            return null;
        }
        List<TextRange> formattingRanges = getFormattingRanges(formattingRequest);
        return new LSPFormattingTask(psiFile, formattingRanges, formattingRequest);
    }

    private static class LSPFormattingTask implements FormattingTask {

        private final @NotNull PsiFile psiFile;

        private final @NotNull List<TextRange> formattingRanges;

        private final @NotNull AsyncFormattingRequest formattingRequest;

        private LSPFormattingSupport formattingSupport;

        private LSPFormattingTask(@NotNull PsiFile psiFile, @NotNull List<TextRange> formattingRanges, @NotNull AsyncFormattingRequest formattingRequest) {
            this.psiFile = psiFile;
            this.formattingRanges = formattingRanges;
            this.formattingRequest = formattingRequest;
        }

        @Override
        public void run() {
            formattingSupport = LSPFileSupport.getSupport(psiFile).getFormattingSupport();
            formattingSupport.cancel();
            Editor[] editors = LSPIJUtils.editorsForFile(psiFile.getVirtualFile(), psiFile.getProject());
            Editor editor = editors.length > 0 ? editors[0] : null;
            Document document = editor != null ? editor.getDocument() : LSPIJUtils.getDocument(psiFile.getVirtualFile());
            if (document != null) {
                formattingSupport.format(document, psiFile, editor, formattingRanges, formattingRequest);
            }
        }

        @Override
        public boolean cancel() {
            if (formattingSupport != null) {
                formattingSupport.cancel();
            }
            return true;
        }

        @Override
        public boolean isRunUnderProgress() {
            return true;
        }

    }

    @Override
    protected @NotNull String getNotificationGroupId() {
        return "LSP4IJ";
    }

    @Override
    protected @NotNull String getName() {
        return "LSP Formatting";
    }

    @Override
    public final boolean canFormat(@NotNull PsiFile file) {
        // Also while the IDE indexes: a format, as of Actions on Save, comes once, so that one which is refused is
        // lost, and it needs none of the indexes of the IDE, as the language server has the document (#2914)
        if (!LanguageServersRegistry.getInstance().isFileSupported(file)) {
            // The file is not associated to a language server
            return false;
        }
        if (!isFormatterAllowed(file)) {
            // The file is excluded from formatting (ex: a "Do not format" pattern of the code style settings)
            return false;
        }
        Project project = file.getProject();
        var accessor = LanguageServiceAccessor.getInstance(project);
        if (DumbService.isDumb(project) && accessor.isMatchedAsynchronously(file)) {
            // The format would wait until the IDE has indexed, which a format on the UI thread, as one which a plugin
            // makes synchronous, would keep from ending
            return false;
        }
        try {
            return accessor.hasAny(file, ls -> canSupportFormatting(ls, file));
        } catch (IndexNotReadyException e) {
            // The plugin of a language server asks an index whether its language server formats the file
            return false;
        }
    }

    /**
     * Returns true if no {@link LanguageFormattingRestriction} forbids formatting the given file. IntelliJ asks the
     * restrictions only for its own formatter (in {@code LanguageFormatting#forContext}), so a formatting service
     * must ask them itself.
     *
     * @param file the Psi file.
     * @return true if no {@link LanguageFormattingRestriction} forbids formatting the given file.
     */
    private static boolean isFormatterAllowed(@NotNull PsiFile file) {
        return LanguageFormattingRestriction.EP_NAME.getExtensionList().stream()
                .allMatch(restriction -> restriction.isFormatterAllowed(file));
    }

    private boolean canSupportFormatting(@NotNull LanguageServerWrapper ls,
                                         @NotNull PsiFile file) {
        var formattingFeature= ls.getClientFeatures().getFormattingFeature();
        if (!formattingFeature.isEnabled(file)) {
            return false;
        }
        return canSupportFormatting(formattingFeature, file);
    }

    protected abstract boolean canSupportFormatting(@NotNull LSPFormattingFeature formattingFeature,
                                                    @NotNull PsiFile file);

    private static @NotNull List<TextRange> getFormattingRanges(@NotNull AsyncFormattingRequest formattingRequest) {
        List<TextRange> ranges = formattingRequest.getFormattingRanges();
        if (ranges.size() == 1 && ranges.get(0).getLength() == formattingRequest.getDocumentText().length()) {
            // The full document must be formatted
            return List.of();
        }
        return List.copyOf(ranges);
    }

}
