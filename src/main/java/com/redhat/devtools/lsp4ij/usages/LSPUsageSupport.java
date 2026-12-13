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
package com.redhat.devtools.lsp4ij.usages;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import com.intellij.psi.PsiFile;
import com.intellij.util.ThreeState;
import com.redhat.devtools.lsp4ij.JSONUtils;
import com.redhat.devtools.lsp4ij.LSPIJUtils;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.features.AbstractLSPDocumentFeatureSupport;
import com.redhat.devtools.lsp4ij.features.progress.LSPProgressManager;
import com.redhat.devtools.lsp4ij.features.progress.LSPWorkDoneProgress;
import com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProvider;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import com.redhat.devtools.lsp4ij.internal.CancellationUtil;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * LSP usage support which collect:
 * <ul>
 *      <li>textDocument/declaration</li>
 *      <li>textDocument/definition</li>
 *      <li>textDocument/typeDefinition</li>
 *      <li>textDocument/references</li>
 *      <li>textDocument/implementation</li>
 *  </ul>
 */
public class LSPUsageSupport extends AbstractLSPDocumentFeatureSupport<LSPUsageSupport.LSPUsageSupportParams, List<LSPUsagePsiElement>> {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPUsageSupport.class);

    /**
     * The parameters of a search of usages.
     *
     * @param position      the position of the element whose usages are searched.
     * @param partialUsages the consumer of the usages that a language server reports as partial results of its
     *                      references and implementations, before its answer, which then has the others (#2244), or
     *                      null to have all the usages with the answers only.
     */
    public record LSPUsageSupportParams(@NotNull Position position,
                                        @Nullable Consumer<List<LSPUsagePsiElement>> partialUsages) {

        public LSPUsageSupportParams(@NotNull Position position) {
            this(position, null);
        }
    }

    public LSPUsageSupport(@NotNull PsiFile file) {
        super(file, false);
    }

    @Override
    protected CompletableFuture<List<LSPUsagePsiElement>> doLoad(LSPUsageSupportParams params, CancellationSupport cancellationSupport) {
        PsiFile file = super.getFile();
        return collectUsages(file, params, cancellationSupport);
    }

    private static @NotNull CompletableFuture<List<LSPUsagePsiElement>> collectUsages(@NotNull PsiFile file,
                                                                                      @NotNull LSPUsageSupportParams params,
                                                                                      @NotNull CancellationSupport cancellationSupport) {
        var textDocumentIdentifier = new TextDocumentIdentifier();
        Project project = file.getProject();
        // The file is connected for the time of the request only, as no editor may show it (#2341)
        return requestForItsTime(file,
                f -> f.getUsageFeature().isEnabled(file),
                f -> f.getUsageFeature().isSupported(file),
                cancellationSupport,
                languageServers -> {
                    // Here languageServers is the list of language servers which matches the given file
                    // and which have usage (references, implementation, etc) capability
                    if (languageServers.isEmpty()) {
                        return CompletableFuture.completedFuture(null);
                    }

                    // Assume we need to collect everything
                    boolean collectDefinitions = true;
                    boolean collectTypeDefinitions = true;

                    // If we can determine the type of element being searched, see if we can/should search for less
                    Position position = params.position();
                    Document document = LSPIJUtils.getDocument(file);
                    int offset = document != null ? LSPIJUtils.toOffset(position, document) : -1;
                    if (offset > -1) {
                        // In a read action, as the file view provider reads the file, which this thread doesn't
                        ThreeState isType = ApplicationManager.getApplication().runReadAction((Computable<ThreeState>) () -> {
                            var semanticTokensFileViewProvider = LSPSemanticTokensFileViewProvider.getInstance(file);
                            return semanticTokensFileViewProvider != null
                                    ? semanticTokensFileViewProvider.isType(offset)
                                    : ThreeState.UNSURE;
                        });
                        // Don't collect non-type definitions for type elements
                        if (isType == ThreeState.YES) {
                            collectDefinitions = false;
                        }
                        // Don't collect type definitions for non-type elements
                        else if (isType == ThreeState.NO) {
                            collectTypeDefinitions = false;
                        }
                    }

                    DeclarationParams declarationParams = new DeclarationParams(textDocumentIdentifier, position);
                    DefinitionParams definitionParams = new DefinitionParams(textDocumentIdentifier, position);
                    TypeDefinitionParams typeDefinitionParams = new TypeDefinitionParams(textDocumentIdentifier, position);
                    ReferenceParams referenceParams = createReferenceParams(textDocumentIdentifier, position, project);
                    ImplementationParams implementationParams = new ImplementationParams(textDocumentIdentifier, position);

                    List<CompletableFuture<List<LSPUsagePsiElement>>> allFutures = new ArrayList<>();
                    for (var ls : languageServers) {
                        var clientFeature = ls.getClientFeatures();

                        // Collect declarations
                        if (clientFeature.getDeclarationFeature().isEnabled(file)
                                && clientFeature.getDeclarationFeature().isSupported(file)) {
                            updateTextDocumentUri(declarationParams.getTextDocument(), file, ls);
                            allFutures.add(
                                    // Update textDocument Uri with custom file Uri if needed
                                    cancellationSupport.execute(ls
                                                    .getTextDocumentService()
                                                    .declaration(declarationParams), ls, LSPRequestConstants.TEXT_DOCUMENT_DECLARATION)
                                            .handle(reportUsages(ls, project, LSPUsagePsiElement.UsageKind.declarations))
                            );
                        }

                        // Collect definitions
                        if (collectDefinitions
                                && clientFeature.getDefinitionFeature().isEnabled(file)
                                && clientFeature.getDefinitionFeature().isSupported(file)) {
                            updateTextDocumentUri(definitionParams.getTextDocument(), file, ls);
                            allFutures.add(
                                    cancellationSupport.execute(ls
                                                    .getTextDocumentService()
                                                    .definition(definitionParams), ls, LSPRequestConstants.TEXT_DOCUMENT_DEFINITION)
                                            .handle(reportUsages(ls, project, LSPUsagePsiElement.UsageKind.definitions))
                            );
                        }

                        // Collect type definitions
                        if (collectTypeDefinitions
                                && clientFeature.getTypeDefinitionFeature().isEnabled(file)
                                && clientFeature.getTypeDefinitionFeature().isSupported(file)) {
                            updateTextDocumentUri(typeDefinitionParams.getTextDocument(), file, ls);
                            allFutures.add(
                                    cancellationSupport.execute(ls
                                                    .getTextDocumentService()
                                                    .typeDefinition(typeDefinitionParams), ls, LSPRequestConstants.TEXT_DOCUMENT_TYPE_DEFINITION)
                                            .handle(reportUsages(ls, project, LSPUsagePsiElement.UsageKind.typeDefinitions))
                            );
                        }

                        // Collect references
                        if (clientFeature.getReferencesFeature().isEnabled(file)
                                && clientFeature.getReferencesFeature().isSupported(file)) {
                            updateTextDocumentUri(referenceParams.getTextDocument(), file, ls);
                            // With a token of its own for its progress when the server reports it, and one for its
                            // partial results when the search takes them as they come (#2244)
                            var references = LSPWorkDoneProgress.withToken(
                                    LSPWorkDoneProgress.isReported(ls.getServerCapabilities().getReferencesProvider()),
                                    referenceParams, () -> new ReferenceParams(referenceParams.getTextDocument(),
                                            referenceParams.getPosition(), referenceParams.getContext()));
                            var partialReferences = PartialUsages.register(ls, params.partialUsages(), LSPUsageSupport::parseLocations,
                                    locations -> createUsages(locations, ls.getClientFeatures(), LSPUsagePsiElement.UsageKind.references, project));
                            var referencesRequest = partialReferences != null
                                    ? withPartialResultToken(references, partialReferences.token) : references;
                            allFutures.add(PartialUsages.withAnswer(partialReferences, () ->
                                    cancellationSupport.execute(ls
                                                    .getTextDocumentService()
                                                    .references(referencesRequest),
                                                    ls, LSPRequestConstants.TEXT_DOCUMENT_REFERENCES)
                                            .handle(reportUsages2(ls, project, LSPUsagePsiElement.UsageKind.references)))
                            );
                        }

                        // Collect implementations
                        if (clientFeature.getImplementationFeature().isEnabled(file)
                                && clientFeature.getImplementationFeature().isSupported(file)) {
                            updateTextDocumentUri(implementationParams.getTextDocument(), file, ls);
                            // With a token of its own for its progress when the server reports it, and one for its
                            // partial results when the search takes them as they come (#2244)
                            var implementations = LSPWorkDoneProgress.withToken(
                                    LSPWorkDoneProgress.isReported(ls.getServerCapabilities().getImplementationProvider()),
                                    implementationParams, () -> new ImplementationParams(
                                            implementationParams.getTextDocument(), implementationParams.getPosition()));
                            var partialImplementations = PartialUsages.register(ls, params.partialUsages(), LSPUsageSupport::parseLocationsOrLinks,
                                    locations -> createUsages(locations, ls.getClientFeatures(), LSPUsagePsiElement.UsageKind.implementations, project));
                            var implementationsRequest = partialImplementations != null
                                    ? withPartialResultToken(implementations, partialImplementations.token) : implementations;
                            allFutures.add(PartialUsages.withAnswer(partialImplementations, () ->
                                    cancellationSupport.execute(ls
                                                    .getTextDocumentService()
                                                    .implementation(implementationsRequest),
                                                    ls, LSPRequestConstants.TEXT_DOCUMENT_IMPLEMENTATION)
                                            .handle(reportUsages(ls, project, LSPUsagePsiElement.UsageKind.implementations)))
                            );
                        }

                    }

                    // Merge list of textDocument/references future in one future which return the list of location information
                    return CompletableFutures.mergeInOneFuture(allFutures, cancellationSupport);
                });
    }

    /**
     * Returns a copy of the given references parameters with the given partial result token, as the parameters are
     * those of all the language servers.
     */
    private static @NotNull ReferenceParams withPartialResultToken(@NotNull ReferenceParams params, @NotNull String token) {
        var request = new ReferenceParams(params.getTextDocument(), params.getPosition(), params.getContext());
        request.setWorkDoneToken(params.getWorkDoneToken());
        request.setPartialResultToken(Either.forLeft(token));
        return request;
    }

    /**
     * Returns a copy of the given implementation parameters with the given partial result token.
     */
    private static @NotNull ImplementationParams withPartialResultToken(@NotNull ImplementationParams params, @NotNull String token) {
        var request = new ImplementationParams(params.getTextDocument(), params.getPosition());
        request.setWorkDoneToken(params.getWorkDoneToken());
        request.setPartialResultToken(Either.forLeft(token));
        return request;
    }

    /**
     * Returns the locations of a partial result of 'textDocument/references', a JSON array of locations.
     */
    private static @NotNull List<Location> parseLocations(@NotNull Object value) {
        var gson = JSONUtils.getLsp4jGson();
        Location[] locations = gson.fromJson(gson.toJsonTree(value), Location[].class);
        return locations != null ? List.of(locations) : List.of();
    }

    /**
     * Returns the locations of a partial result of 'textDocument/implementation', a JSON array of locations or of
     * location links.
     */
    private static @NotNull Either<List<? extends Location>, List<? extends LocationLink>> parseLocationsOrLinks(@NotNull Object value) {
        var gson = JSONUtils.getLsp4jGson();
        var json = gson.toJsonTree(value);
        boolean links = json.isJsonArray() && !json.getAsJsonArray().isEmpty()
                && json.getAsJsonArray().get(0).isJsonObject()
                && json.getAsJsonArray().get(0).getAsJsonObject().has("targetUri");
        if (links) {
            LocationLink[] locationLinks = gson.fromJson(json, LocationLink[].class);
            return Either.forRight(locationLinks != null ? List.of(locationLinks) : List.of());
        }
        Location[] locations = gson.fromJson(json, Location[].class);
        return Either.forLeft(locations != null ? List.of(locations) : List.of());
    }

    /**
     * The partial results of a request of a search of usages (#2244): the usages that the language server reports on
     * the partial result token of the request, before its answer, are given to the consumer of the search as they
     * come, and kept for the result of the request, whose answer has the others: the answer of a server which streams
     * its result is empty, and that of a server which ignores the token has them all.
     */
    static final class PartialUsages {

        final String token = "lsp4ij-partial-" + UUID.randomUUID();
        // Appended batch by batch as the partial results come, and read once they all came
        private final Queue<LSPUsagePsiElement> usages = new ConcurrentLinkedQueue<>();
        // The partial results whose usages wait for the documents that the language server provides
        private final Queue<CompletableFuture<Void>> preparations = new ConcurrentLinkedQueue<>();
        private final LSPProgressManager progressManager;

        private PartialUsages(@NotNull LSPProgressManager progressManager) {
            this.progressManager = progressManager;
        }

        /**
         * Registers the partial results of a request to the given language server, and returns them, or null when the
         * search takes no partial results, or the language server has no client.
         * <p>
         * A partial result is parsed, and its usages are made once the language server has given the documents that it
         * provides with {@code workspace/textDocumentContent}, as for the answer (CancellationSupport.execute): the
         * usage of such a document needs its file.
         * </p>
         */
        static <T> @Nullable PartialUsages register(@NotNull LanguageServerItem ls,
                                                    @Nullable Consumer<List<LSPUsagePsiElement>> consumer,
                                                    @NotNull Function<Object, T> parse,
                                                    @NotNull Function<T, List<LSPUsagePsiElement>> toUsages) {
            var client = consumer != null ? ls.getServerWrapper().getLanguageClient() : null;
            if (client == null) {
                return null;
            }
            var partial = new PartialUsages(client.getProgressManager());
            partial.progressManager.registerPartialResults(partial.token, value -> {
                T result;
                try {
                    result = parse.apply(value);
                } catch (RuntimeException e) {
                    LOGGER.warn("Invalid partial result of a search of usages", e);
                    return;
                }
                partial.preparations.add(ls.getClientFeatures().prepareDocumentContent(result, ls.getServer())
                        .thenAccept(prepared -> {
                            var usages = toUsages.apply(prepared);
                            if (!usages.isEmpty()) {
                                partial.usages.addAll(usages);
                                consumer.accept(usages);
                            }
                        })
                        .exceptionally(e -> {
                            if (!CancellationUtil.isRequestCancelledException(e)) {
                                LOGGER.warn("Invalid partial result of a search of usages", e);
                            }
                            return null;
                        }));
            });
            return partial;
        }

        /**
         * Sends the request, and returns its usages, the partial ones and those of its answer, once it answers. The
         * partial results are unregistered once it answers, or if it fails at once, as when the search is cancelled
         * before the request is sent.
         */
        static @NotNull CompletableFuture<List<LSPUsagePsiElement>> withAnswer(@Nullable PartialUsages partial,
                                                                               @NotNull Supplier<CompletableFuture<List<LSPUsagePsiElement>>> request) {
            if (partial == null) {
                return request.get();
            }
            CompletableFuture<List<LSPUsagePsiElement>> answer;
            try {
                answer = request.get();
            } catch (RuntimeException e) {
                partial.progressManager.unregisterPartialResults(partial.token);
                throw e;
            }
            return answer.whenComplete((result, error) -> partial.progressManager.unregisterPartialResults(partial.token))
                    // The usages of the partial results, which all came before the answer, once they are made
                    .thenCompose(result -> CompletableFuture.allOf(partial.preparations.toArray(new CompletableFuture<?>[0]))
                            .thenApply(ignored -> {
                                if (partial.usages.isEmpty()) {
                                    return result;
                                }
                                var all = new ArrayList<>(partial.usages);
                                if (result != null) {
                                    all.addAll(result);
                                }
                                return all;
                            }));
        }
    }

    private static BiFunction<? super List<? extends Location>, Throwable, ? extends List<LSPUsagePsiElement>> reportUsages2(
            @NotNull LanguageServerItem ls,
            @NotNull Project project,
            @NotNull LSPUsagePsiElement.UsageKind usageKind) {
        return (locations, error) -> {
            if (error != null) {
                return Collections.emptyList();
            }
            return createUsages(locations, ls.getClientFeatures(), usageKind, project);
        };
    }

    @NotNull
    private static BiFunction<Either<List<? extends Location>, List<? extends LocationLink>>, Throwable, List<LSPUsagePsiElement>> reportUsages(
            @NotNull LanguageServerItem ls,
            @NotNull Project project,
            @NotNull LSPUsagePsiElement.UsageKind usageKind) {
        return (locations, error) -> {
            if (error != null) {
                // How to report error ?
                // - in the log it is a bad idea since it is an error in language server and some ls like go throw an error when there are no response
                // - in the Find usages tree, it should be a good idea, bit how to manage that?
                return Collections.emptyList();
            }
            return createUsages(locations, ls.getClientFeatures(), usageKind, project);
        };
    }

    private static List<LSPUsagePsiElement> createUsages(@Nullable List<? extends Location> locations,
                                                         @NotNull LSPClientFeatures clientFeatures,
                                                         @NotNull LSPUsagePsiElement.UsageKind usageKind,
                                                         @NotNull Project project) {
        if (locations == null || locations.isEmpty()) {
            return Collections.emptyList();
        }
        return locations
                .stream()
                .map(location -> LSPUsagesManager.toPsiElement(location, clientFeatures, usageKind, project))
                .filter(Objects::nonNull)
                .toList();
    }

    private static List<LSPUsagePsiElement> createUsages(@Nullable Either<List<? extends Location>, List<? extends LocationLink>> locations,
                                                         @NotNull LSPClientFeatures clientFeatures,
                                                         @Nullable LSPUsagePsiElement.UsageKind usageKind,
                                                         @Nullable Project project) {
        if (locations == null) {
            return Collections.emptyList();
        }
        if (locations.isLeft()) {
            return createUsages(locations.getLeft(), clientFeatures, usageKind, project);
        }
        return createUsagesFromLocationLinks(locations.getRight(), clientFeatures, usageKind, project);
    }

    private static List<LSPUsagePsiElement> createUsagesFromLocationLinks(@Nullable List<? extends LocationLink> locations,
                                                                          @Nullable FileUriSupport fileUriSupport,
                                                                          @NotNull LSPUsagePsiElement.UsageKind usageKind,
                                                                          @NotNull Project project) {
        if (locations == null || locations.isEmpty()) {
            return Collections.emptyList();
        }
        return locations
                .stream()
                .map(location -> LSPUsagesManager.toPsiElement(location, fileUriSupport, usageKind, project))
                .filter(Objects::nonNull)
                .toList();
    }

    private static ReferenceParams createReferenceParams(@NotNull TextDocumentIdentifier textDocument, @NotNull Position position, @NotNull Project project) {
        ReferenceContext context = new ReferenceContext();
        // TODO: manage "IncludeDeclaration" with a settings
        context.setIncludeDeclaration(true);
        return new ReferenceParams(textDocument, position, context);
    }


}
