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

package com.redhat.devtools.lsp4ij.features.highlight;

import com.intellij.codeInsight.TargetElementEvaluatorEx2;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.util.BitUtil;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LanguageServersRegistry;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.LSPPsiElement;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;

import java.util.Set;

/**
 * Finds the name identifier at the specified coordinates as the target PSI element.
 */
public class LSPTargetElementEvaluator extends TargetElementEvaluatorEx2 {

    /**
     * The handlers of IntelliJ's Go to Declaration (or Usages), and of Go to Declaration only, by name, as the second
     * is internal: both ask the GotoDeclarationHandlers first.
     */
    @VisibleForTesting
    static final Set<String> GOTO_DECLARATION_HANDLERS = Set.of(
            "com.intellij.codeInsight.navigation.actions.GotoDeclarationOrUsageHandler2",
            "com.intellij.codeInsight.navigation.actions.GotoDeclarationOnlyHandler2");

    @Override
    @Nullable
    public PsiElement adjustReferenceOrReferencedElement(@NotNull PsiFile file,
                                                         @NotNull Editor editor,
                                                         int offset,
                                                         int flags,
                                                         @Nullable PsiElement refElement) {
        if (!LanguageServersRegistry.getInstance().isFileSupported(file)) {
            return null;
        }

        if (ProjectIndexingManager.isIndexingAll()) {
            return null;
        }

        // See if the view provider can provide an element
        LSPSemanticTokensFileViewProvider semanticTokensFileViewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);
        if (semanticTokensFileViewProvider != null) {
            PsiElement element = semanticTokensFileViewProvider.findElementAt(offset);
            // Without semantic tokens, the element is a stub for the whole file, which keeps Ctrl+hover from
            // underlining a word as a link, as it asks for referenced elements only. An action which asks for the
            // element named at the caret, as Go to Implementation, which asks the language server at the start of the
            // element, gets the word at the caret instead (#2541)
            if (element == null
                    || !BitUtil.isSet(flags, TargetElementUtil.ELEMENT_NAME_ACCEPTED)
                    || !element.getTextRange().equals(file.getTextRange())) {
                return element;
            }
        }

        // Go to Declaration, which Ctrl+hover shows the target of, asks the GotoDeclarationHandlers first, among them
        // LSPGotoDeclarationHandler, which asks the language server for the definition. When it asks this evaluator
        // next, the language server had none, and the word at the caret would be its own declaration: Ctrl+hover would
        // underline any word as a link, and Go to Declaration would go to its start (#2722). Go to Type Declaration asks
        // with the same flags, and needs the word, to ask the language server for its type.
        if (!BitUtil.isSet(flags, TargetElementUtil.ELEMENT_NAME_ACCEPTED) && isAskedByGotoDeclaration()) {
            return null;
        }

        // Nope. Try to find the word at the caret and return a fake PSI element for it
        TextRange targetTextRange = LSPIJUtils.getWordRangeAt(editor.getDocument(), file, offset);
        return targetTextRange != null ? new LSPPsiElement(file, targetTextRange) : null;
    }

    /**
     * Returns true if Go to Declaration asks: IntelliJ tells an evaluator nothing else of the action which asks it.
     *
     * @return true if Go to Declaration asks.
     */
    private static boolean isAskedByGotoDeclaration() {
        return StackWalker.getInstance().walk(frames -> frames
                .map(frame -> outerClassName(frame.getClassName()))
                .anyMatch(GOTO_DECLARATION_HANDLERS::contains));
    }

    // The class of its companion, or of a lambda, is in its outer class
    private static @NotNull String outerClassName(@NotNull String className) {
        int nested = className.indexOf('$');
        return nested < 0 ? className : className.substring(0, nested);
    }

    /**
     * Go to Implementation leaves out the element of LSP4IJ at the caret, which this evaluator gives for the word at
     * the caret or a semantic token, and which is of any language, so that IntelliJ asks this evaluator also for a
     * language with its own PSI: the answer of the language server to textDocument/implementation is the whole list, in
     * which the word at the caret is only when the language server says so. Included, it made a chooser of a single
     * implementation (#2596).
     */
    @Override
    public boolean includeSelfInGotoImplementation(@NotNull PsiElement element) {
        return !(element instanceof LSPPsiElement) && super.includeSelfInGotoImplementation(element);
    }
}
