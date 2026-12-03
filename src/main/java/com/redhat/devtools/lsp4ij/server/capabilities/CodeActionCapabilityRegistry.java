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
import com.redhat.devtools.lsp4ij.internal.StringUtils;
import org.eclipse.lsp4j.CodeActionKind;
import org.eclipse.lsp4j.CodeActionKindDocumentation;
import org.eclipse.lsp4j.CodeActionOptions;
import org.eclipse.lsp4j.CodeActionRegistrationOptions;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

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

        // The documentation of kinds of code actions (LSP 3.18), which the code action options have, but not LSP4J's
        // CodeActionRegistrationOptions
        private List<CodeActionKindDocumentation> documentation;

        @Override
        public List<ExtendedDocumentSelector.ExtendedDocumentFilter> getFilters() {
            if (documentSelector == null) {
                documentSelector = new ExtendedDocumentSelector(super.getDocumentSelector());
            }
            return documentSelector.getFilters();
        }

        public @Nullable List<CodeActionKindDocumentation> getDocumentation() {
            return documentation;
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
     * Returns the documentation that the language server gives for kinds of code actions
     * ({@code CodeActionOptions.documentation}, LSP 3.18), in its capabilities and in all its code action
     * registrations, whatever their document selectors, as {@link #getCodeActionKinds()} returns their kinds. An entry
     * without a kind or without a command to execute is left out.
     *
     * @return the documentation of kinds of code actions, empty if the language server gives none.
     */
    public @NotNull List<CodeActionKindDocumentation> getCodeActionDocumentation() {
        var serverCapabilities = getServerCapabilities();
        var codeActionProvider = serverCapabilities != null ? serverCapabilities.getCodeActionProvider() : null;
        var fromCapabilities = codeActionProvider != null && codeActionProvider.isRight() ?
                codeActionProvider.getRight().getDocumentation() : null;
        var fromRegistrations = getOptions().stream()
                .map(options -> options instanceof ExtendedCodeActionFormattingRegistrationOptions extended ?
                        extended.getDocumentation() : null);
        return Stream.concat(Stream.ofNullable(fromCapabilities), fromRegistrations)
                .filter(Objects::nonNull)
                .flatMap(List::stream)
                .filter(CodeActionCapabilityRegistry::isValid)
                .toList();
    }

    private static boolean isValid(@Nullable CodeActionKindDocumentation documentation) {
        return documentation != null
                && StringUtils.isNotBlank(documentation.getKind())
                && documentation.getCommand() != null
                && StringUtils.isNotBlank(documentation.getCommand().getCommand());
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
