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
package com.redhat.devtools.lsp4ij.features.moniker;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.util.Computable;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.DocumentConnectionScope;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.usages.LocationData;
import org.apache.commons.lang3.StringUtils;
import org.eclipse.lsp4j.DefinitionParams;
import org.eclipse.lsp4j.Location;
import org.eclipse.lsp4j.Moniker;
import org.eclipse.lsp4j.MonikerParams;
import org.eclipse.lsp4j.Position;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.eclipse.lsp4j.UniquenessLevel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.awaitWithCheckCanceled;
import static com.redhat.devtools.lsp4ij.internal.CompletableFutures.isDoneNormally;

/**
 * Finds the qualified name of the symbol at an offset: the moniker ({@code textDocument/moniker}) which the language
 * server gives its definition, as the name which a call has in its own file, or a keyword, isn't one.
 */
final class LSPQualifiedNames {

    // From the widest: a name which is unique in its document only is none for another file
    private static final List<String> UNIQUENESS = List.of(UniquenessLevel.Global, UniquenessLevel.Scheme,
            UniquenessLevel.Group, UniquenessLevel.Project);
    private static final List<String> WIDER_THAN_THE_PROJECT = List.of(UniquenessLevel.Global, UniquenessLevel.Scheme,
            UniquenessLevel.Group);

    private final @NotNull PsiFile file;
    private final @NotNull CancellationSupport cancellationSupport;
    private boolean failed;

    LSPQualifiedNames(@NotNull PsiFile file, @NotNull CancellationSupport cancellationSupport) {
        this.file = file;
        this.cancellationSupport = cancellationSupport;
    }

    /**
     * Returns true if the language server with the given features gives the names of the symbols of the given file.
     */
    static boolean isSupported(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file) {
        var feature = clientFeatures.getMonikerFeature();
        return feature.isEnabled(file) && feature.isSupported(file);
    }

    /**
     * Returns true if a language server failed a request, or didn't answer it: {@link CancellationSupport} has reported
     * its error, and it isn't known whether it has a name.
     */
    boolean isFailed() {
        return failed;
    }

    /**
     * Returns the qualified name of the symbol at the given position, of the first language server of the file which
     * has one, or null if none has. It waits for the language servers: to call in a background task, without a read
     * action.
     *
     * @param position the position, in the text as it was when the user asked for the name.
     * @return the qualified name of the symbol, or null.
     */
    @Nullable String find(@NotNull Position position) {
        // Only those which started, for which the action shows, rather than wait for another one, or start it
        var languageServers = await(LanguageServiceAccessor.getInstance(file.getProject())
                .getLanguageServers(file,
                        features -> features.getServerStatus() == ServerStatus.started
                                && features.getMonikerFeature().isEnabled(file),
                        features -> isSupported(features, file)));
        return languageServers != null ? find(languageServers, position) : null;
    }

    /**
     * Returns the qualified name of the symbol at the given position, of the first of the given language servers which
     * has one, or null if none has.
     */
    @Nullable String find(@NotNull List<LanguageServerItem> languageServers, @NotNull Position position) {
        return languageServers.stream()
                .map(languageServer -> findApart(languageServer, position))
                .filter(Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /**
     * Finds the name of the given language server, whether or not another one failed before.
     */
    private @Nullable String findApart(@NotNull LanguageServerItem languageServer, @NotNull Position position) {
        boolean otherFailed = failed;
        failed = false;
        try {
            return find(languageServer, position);
        } finally {
            failed |= otherFailed;
        }
    }

    private @Nullable String find(@NotNull LanguageServerItem languageServer, @NotNull Position position) {
        var definitionFeature = languageServer.getClientFeatures().getDefinitionFeature();
        if (!definitionFeature.isEnabled(file) || !definitionFeature.isSupported(file)) {
            return getName(languageServer, ask(languageServer, file, position), UNIQUENESS);
        }
        Location definition = getDefinition(languageServer, position);
        if (definition == null) {
            // No symbol, as a keyword, for which a language server can give the word as its name
            return null;
        }
        String name = findAt(languageServer, definition);
        if (name != null || failed) {
            return name;
        }
        // The definition has no moniker. The one of the caret can be the word alone there, which says that it is unique
        // in the project: one of a wider scope isn't
        return getName(languageServer, ask(languageServer, file, position), WIDER_THAN_THE_PROJECT);
    }

    /**
     * Returns the definition of the symbol at the given position, or null if there is none. It is a request of its own,
     * not the one of {@code Go to Declaration}, which another place that the user hovers cancels.
     */
    private @Nullable Location getDefinition(@NotNull LanguageServerItem languageServer, @NotNull Position position) {
        var request = languageServer.getTextDocumentService()
                .definition(new DefinitionParams(identifierOf(file, languageServer), position));
        var locations = await(languageServer, request, LSPRequestConstants.TEXT_DOCUMENT_DEFINITION);
        return LSPIJUtils.getLocations(locations, languageServer).stream()
                .map(LocationData::location)
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the name which the language server gives the symbol defined at the given location, whose file it may know
     * only once it is open: a file which no editor shows is opened for the time of the request.
     */
    private @Nullable String findAt(@NotNull LanguageServerItem languageServer, @NotNull Location definition) {
        Position position = definition.getRange().getStart();
        var virtualFile = FileUriSupport.findFileByUri(definition.getUri(), languageServer.getClientFeatures());
        if (virtualFile == null) {
            return null;
        }
        if (virtualFile.equals(file.getVirtualFile())) {
            return getName(languageServer, ask(languageServer, file, position), UNIQUENESS);
        }
        var project = file.getProject();
        PsiFile target = ApplicationManager.getApplication().runReadAction((Computable<PsiFile>) () ->
                project.isDisposed() || !virtualFile.isValid() ? null : LSPIJUtils.getPsiFile(virtualFile, project));
        if (target == null) {
            return null;
        }
        try (var connection = new DocumentConnectionScope()) {
            var languageServers = await(LanguageServiceAccessor.getInstance(project)
                    .getLanguageServersForScope(target, languageServer.getServerDefinition(), connection));
            if (languageServers == null) {
                return null;
            }
            return languageServers.stream()
                    .filter(server -> server.getServerWrapper() == languageServer.getServerWrapper())
                    .findFirst()
                    .map(server -> getName(server, ask(server, target, position), UNIQUENESS))
                    .orElse(null);
        }
    }

    private @Nullable List<Moniker> ask(@NotNull LanguageServerItem languageServer,
                                        @NotNull PsiFile file,
                                        @NotNull Position position) {
        var request = languageServer.getTextDocumentService()
                .moniker(new MonikerParams(identifierOf(file, languageServer), position));
        return await(languageServer, request, LSPRequestConstants.TEXT_DOCUMENT_MONIKER);
    }

    private static @NotNull TextDocumentIdentifier identifierOf(@NotNull PsiFile file,
                                                                @NotNull LanguageServerItem languageServer) {
        return new TextDocumentIdentifier(
                FileUriSupport.toString(file.getVirtualFile(), languageServer.getClientFeatures()));
    }

    /**
     * Waits for the answer to the given request, and notes when the language server doesn't give one.
     */
    private <T> @Nullable T await(@NotNull LanguageServerItem languageServer,
                                  @NotNull CompletableFuture<T> request,
                                  @NotNull String name) {
        T answer = await(cancellationSupport.execute(request, languageServer, name));
        if (!isDoneNormally(request)) {
            failed = true;
        }
        return answer;
    }

    /**
     * Returns the text of the moniker which is unique in the widest scope, as in the whole package rather than in the
     * project, of which another project can still find the symbol. Only those of the given scopes are names.
     */
    private static @Nullable String getName(@NotNull LanguageServerItem languageServer,
                                            @Nullable List<Moniker> monikers,
                                            @NotNull List<String> scopes) {
        if (monikers == null) {
            return null;
        }
        var feature = languageServer.getClientFeatures().getMonikerFeature();
        return monikers.stream()
                .filter(moniker -> moniker != null && moniker.getUnique() != null
                        && scopes.contains(moniker.getUnique()))
                .sorted(Comparator.comparingInt(moniker -> UNIQUENESS.indexOf(moniker.getUnique())))
                .map(feature::getText)
                .filter(StringUtils::isNotBlank)
                .findFirst()
                .orElse(null);
    }

    /**
     * Waits for the given future, and returns null if it fails, as {@link CancellationSupport} reports the errors of
     * the language servers.
     */
    private static <T> @Nullable T await(@NotNull CompletableFuture<T> future) {
        try {
            awaitWithCheckCanceled(future);
        } catch (ProcessCanceledException e) {
            throw e;
        } catch (CancellationException e) {
            return null;
        }
        return isDoneNormally(future) ? future.getNow(null) : null;
    }
}
