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

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LanguageServerBundle;
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import com.redhat.devtools.lsp4ij.server.capabilities.CodeActionCapabilityRegistry;
import org.eclipse.lsp4j.CodeAction;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionKindDocumentation;
import org.eclipse.lsp4j.Command;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Set;

/**
 * LSP codeAction feature.
 */
@ApiStatus.Experimental
public class LSPCodeActionFeature extends AbstractLSPDocumentFeature {

    private CodeActionCapabilityRegistry codeActionCapabilityRegistry;

    @Override
    public boolean isSupported(@NotNull PsiFile file) {
        return isCodeActionSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support codeAction and false otherwise.
     *
     * @param file    the file.
     * @return true if the file associated with a language server can support codeAction and false otherwise.
     */
    public boolean isCodeActionSupported(@NotNull PsiFile file) {
        return getCodeActionCapabilityRegistry().isCodeActionSupported(file);
    }

    /**
     * Returns true if the file associated with a language server can support resolve codeAction and false otherwise.
     *
     * @param file the file.
     * @return true if the file associated with a language server can support resolve codeAction and false otherwise.
     */
    public boolean isResolveCodeActionSupported(@NotNull PsiFile file) {
        return getCodeActionCapabilityRegistry().isResolveCodeActionSupported(file);
    }


    /**
     * Returns true if quick fixes are enabled and false otherwise.
     *
     * @return true if quick fixes are enabled and false otherwise.
     */
    public boolean isQuickFixesEnabled(@NotNull PsiFile file) {
        return isEnabled(file);
    }

    /**
     * Returns true if intent action are enabled and false otherwise.
     *
     * @return true if intent action are enabled and false otherwise.
     */
    public boolean isIntentionActionsEnabled(@NotNull PsiFile file) {
        return isEnabled(file);
    }

    /**
     * Returns the kinds of code actions that the request for the intention actions at the caret asks the language
     * server for ({@code CodeActionContext.only}): the kinds that the server says it may return, other than
     * {@code quickfix}. The intention actions leave out the quick fixes, which LSP4IJ asks for with the diagnostics, in
     * requests of their own, so that the server needn't compute them again.
     *
     * @param file the file.
     * @return the kinds of code actions that the request for the intention actions asks for, an empty list to send no
     * request, as for a server which has only quick fixes, or null to ask for every kind, as for a server which doesn't
     * list its kinds.
     */
    public @Nullable List<String> getIntentionCodeActionKinds(@NotNull PsiFile file) {
        Set<String> kinds = getCodeActionCapabilityRegistry().getCodeActionKinds();
        if (kinds == null) {
            return null;
        }
        return kinds.stream()
                .filter(kind -> !CodeActionKind.QuickFix.equals(kind))
                .toList();
    }

    /**
     * Returns the IntelliJ intention action text from the given LSP code action and null to ignore the code action.
     *
     * @param codeAction the LSP code action.
     * @return the IntelliJ intention action  text from the given LSP code action and null to ignore the code action.
     */
    @Nullable
    public String getText(@NotNull CodeAction codeAction) {
        return codeAction.getTitle();
    }

    /**
     * Returns the IntelliJ intention action family name from the given LSP code action: the label of its kind, or of
     * the nearest parent of its kind that has one, as code action kinds are hierarchical
     * ({@code refactor.move.newFile} is a {@code refactor.move}).
     *
     * @param codeAction the LSP code action.
     * @return the IntelliJ intention action family name from the given LSP code action.
     */
    @NotNull
    public String getFamilyName(@NotNull CodeAction codeAction) {
        String kind = codeAction.getKind();
        while (StringUtils.isNotBlank(kind)) {
            switch (kind) {
                case CodeActionKind.QuickFix:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.quickfix");
                case CodeActionKind.Refactor:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.refactor");
                case CodeActionKind.RefactorExtract:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.refactor.extract");
                case CodeActionKind.RefactorInline:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.refactor.inline");
                case CodeActionKind.RefactorRewrite:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.refactor.rewrite");
                case CodeActionKind.RefactorMove:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.refactor.move");
                case CodeActionKind.Source:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.source");
                case CodeActionKind.SourceFixAll:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.source.fixAll");
                case CodeActionKind.SourceOrganizeImports:
                    return LanguageServerBundle.message("lsp.intention.code.action.kind.source.organizeImports");
            }
            // Go on with the parent kind: a.b.c, then a.b, then a
            kind = getParentKind(kind);
        }
        return LanguageServerBundle.message("lsp.intention.code.action.kind.empty");
    }

    /**
     * Returns the parent of the given code action kind, as code action kinds are hierarchical: {@code a.b} for
     * {@code a.b.c}, then {@code a}, then null.
     */
    private static @Nullable String getParentKind(@NotNull String kind) {
        int dot = kind.lastIndexOf('.');
        return dot < 0 ? null : kind.substring(0, dot);
    }

    /**
     * Returns the command of the documentation that the language server gives for the kind of the given code actions
     * ({@code CodeActionOptions.documentation}, LSP 3.18), which LSP4IJ shows after them as a "Learn more" entry that
     * executes the command, or null to show none.
     * <p>
     * The default shows at most one entry for the code actions of a language server, as LSP says: the documentation of
     * the first code action, in the server's order, whose kind is documented, of the most specific documented kind
     * that contains it, as {@code refactor.extract}, then {@code refactor}, for {@code refactor.extract.function}. The
     * text of the entry is the title of the command, or "Learn more about" the documented kind for a command without a
     * title.
     *
     * @param codeActions the code actions of the language server, which LSP4IJ shows as quick fixes or as intentions.
     * @return the command of the documentation to show after the given code actions, whose title is the text of the
     * entry, or null to show none.
     */
    public @Nullable Command getDocumentation(@NotNull List<Either<Command, CodeAction>> codeActions) {
        List<CodeActionKindDocumentation> documentation =
                getCodeActionCapabilityRegistry().getCodeActionDocumentation();
        if (documentation.isEmpty()) {
            return null;
        }
        for (var codeAction : codeActions) {
            if (codeAction == null || !codeAction.isRight() || getText(codeAction.getRight()) == null) {
                // A command has no kind, and a code action without a text is not shown
                continue;
            }
            String kind = codeAction.getRight().getKind();
            while (StringUtils.isNotBlank(kind)) {
                for (var entry : documentation) {
                    if (kind.equals(entry.getKind())) {
                        return toDocumentationCommand(entry);
                    }
                }
                kind = getParentKind(kind);
            }
        }
        return null;
    }

    private static @NotNull Command toDocumentationCommand(@NotNull CodeActionKindDocumentation documentation) {
        Command command = documentation.getCommand();
        if (StringUtils.isNotBlank(command.getTitle())) {
            return command;
        }
        String title = LanguageServerBundle.message("lsp.intention.code.action.documentation", documentation.getKind());
        return new Command(title, command.getCommand(), command.getArguments());
    }

    /**
     * Returns the IntelliJ intention action text from the given LSP command and null to ignore the command.
     *
     * @param command the LSP command.
     * @return the IntelliJ intention action  text from the given LSP command and null to ignore the command.
     */
    @Nullable
    public String getText(@NotNull Command command) {
        return command.getTitle();
    }

    /**
     * Returns the IntelliJ intention action family name from the given LSP command.
     *
     * @param command the LSP command.
     * @return the IntelliJ intention action family name from the given LSP command.
     */
    @NotNull
    public String getFamilyName(@NotNull Command command) {
        return "LSP Command";
    }

    public CodeActionCapabilityRegistry getCodeActionCapabilityRegistry() {
        if (codeActionCapabilityRegistry == null) {
            initCodeActionCapabilityRegistry();
        }
        return codeActionCapabilityRegistry;
    }

    private synchronized void initCodeActionCapabilityRegistry() {
        if(codeActionCapabilityRegistry != null) {
            return;
        }
        var clientFeatures = getClientFeatures();
        codeActionCapabilityRegistry = new CodeActionCapabilityRegistry(clientFeatures);
        codeActionCapabilityRegistry.setServerCapabilities(clientFeatures.getServerWrapper().getServerCapabilitiesSync());
    }

    @Override
    public void setServerCapabilities(@Nullable ServerCapabilities serverCapabilities) {
        if(codeActionCapabilityRegistry != null) {
            codeActionCapabilityRegistry.setServerCapabilities(serverCapabilities);
        }
    }
}
