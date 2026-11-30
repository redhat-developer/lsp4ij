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
package com.redhat.devtools.lsp4ij.server.capabilities;

import com.google.gson.JsonObject;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionRegistrationOptions;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Predicate;

/**
 * Server capability registry for 'textDocument/codeAction'.
 */
public class CodeActionCapabilityRegistry extends TextDocumentServerCapabilityRegistry<CodeActionRegistrationOptions> {

    private static final @NotNull Predicate<@NotNull ServerCapabilities> SERVER_CAPABILITIES_PREDICATE = sc ->
            hasCapability(sc.getCodeActionProvider());

    private static final @NotNull Predicate<@NotNull ServerCapabilities> RESOLVE_SERVER_CAPABILITIES_PREDICATE = sc -> {
        Either<Boolean, CodeActionOptions> codeActionProvider = sc.getCodeActionProvider();
        if (codeActionProvider != null && codeActionProvider.isRight()) {
            return hasCapability(codeActionProvider.getRight().getResolveProvider());
        }
        return false;
    };

    private static final @Nullable Predicate<@NotNull CodeActionRegistrationOptions> RESOLVE_REGISTRATION_OPTIONS_PREDICATE = o ->
            hasCapability(o.getResolveProvider());


    public CodeActionCapabilityRegistry(@NotNull LSPClientFeatures clientFeatures) {
        super(clientFeatures);
    }

    class ExtendedCodeActionFormattingRegistrationOptions extends CodeActionRegistrationOptions implements ExtendedDocumentSelector.DocumentFilersProvider {
        private transient ExtendedDocumentSelector documentSelector;

        @Override
        public List<ExtendedDocumentSelector.ExtendedDocumentFilter> getFilters() {
            if (documentSelector == null) {
                documentSelector = new ExtendedDocumentSelector(super.getDocumentSelector());
            }
            return documentSelector.getFilters();
        }
    }

    @Override
    protected @Nullable CodeActionRegistrationOptions create(@NotNull JsonObject registerOptions) {
        return JSONUtils.getLsp4jGson()
                .fromJson(registerOptions,
                        ExtendedCodeActionFormattingRegistrationOptions.class);
    }

    /**
     * Returns true if the language server can support codeAction and false otherwise.
     *
     * @param file the Psi file.
     * @return true if the language server can support codeAction and false otherwise.
     */
    public boolean isCodeActionSupported(@NotNull PsiFile file) {
        return super.isSupported(file, SERVER_CAPABILITIES_PREDICATE);
    }

    /**
     * Returns true if the language server can support resolve codeAction and false otherwise.
     *
     * @param file the Psi file.
     * @return true if the language server can support resolve codeAction and false otherwise.
     */
    public boolean isResolveCodeActionSupported(@NotNull PsiFile file) {
        return super.isSupported(file, RESOLVE_SERVER_CAPABILITIES_PREDICATE, RESOLVE_REGISTRATION_OPTIONS_PREDICATE);
    }

    /**
     * Returns the kinds of code actions that the language server says it may return, in its capabilities and in all its
     * code action registrations, whatever their document selectors, or null if one of them doesn't list its kinds, or
     * lists the empty kind, of the code actions without a kind, or if the server has neither, as when an adopter's
     * {@code LSPCodeActionFeature.isSupported} says that it has code actions.
     *
     * @return the kinds of code actions that the language server may return, or null if it may return any kind.
     */
    public @Nullable Set<String> getCodeActionKinds() {
        Set<String> kinds = new LinkedHashSet<>();
        boolean listed = false;
        var serverCapabilities = getServerCapabilities();
        var codeActionProvider = serverCapabilities != null ? serverCapabilities.getCodeActionProvider() : null;
        if (hasCapability(codeActionProvider)) {
            if (!addKinds(codeActionProvider.isRight() ? codeActionProvider.getRight().getCodeActionKinds() : null, kinds)) {
                return null;
            }
            listed = true;
        }
        for (var options : getOptions()) {
            if (!addKinds(options.getCodeActionKinds(), kinds)) {
                return null;
            }
            listed = true;
        }
        return listed ? kinds : null;
    }

    /**
     * Adds the given kinds, which a language server lists, to the given ones, and returns false if it lists none, or
     * the empty kind.
     */
    private static boolean addKinds(@Nullable List<String> listed, @NotNull Set<String> kinds) {
        if (listed == null || listed.isEmpty() || listed.contains(CodeActionKind.Empty)) {
            return false;
        }
        kinds.addAll(listed);
        return true;
    }

}
