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
package com.redhat.devtools.lsp4ij.features.documentation;

import com.intellij.openapi.project.IndexNotReadyException;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.indexing.ProjectIndexingManager;
import com.redhat.devtools.lsp4ij.features.AbstractLSPDocumentFeatureSupport;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.eclipse.lsp4j.HoverParams;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * LSP hover support which loads and caches hover by consuming:
 *
 * <ul>
 *     <li>LSP 'textDocument/hover' requests</li>
 * </ul>
 */
public class LSPHoverSupport extends AbstractLSPDocumentFeatureSupport<HoverParams, List<HoverData>> {

    private static final Logger LOGGER = LoggerFactory.getLogger(LSPHoverSupport.class);

    /**
     * The order of the hovers of several language servers: by the names of the language servers, then by their ids,
     * rather than the order in which they are found for the file, which can change from one hover to the next (#390).
     */
    private static final Comparator<LanguageServerItem> BY_SERVER_NAME = Comparator
            .comparing((LanguageServerItem server) -> server.getServerDefinition().getDisplayName(),
                    String.CASE_INSENSITIVE_ORDER)
            .thenComparing(server -> server.getServerDefinition().getId());

    private Integer previousOffset;

    // The modification count of the language servers of the project when the hover was loaded: a language server
    // added, removed, started or stopped since may answer, or no longer, so the hover loaded before isn't given again
    private long serversModificationCount = -1;

    // true if the hover was loaded while the IDE indexed, from only some of the language servers of the file: it isn't
    // given again once the IDE has indexed, nor is one from all of them while the IDE indexes. The modification count
    // of the project doesn't tell, as when the IDE only scans the files, or indexes another project
    private boolean loadedWhileIndexing;

    public LSPHoverSupport(@NotNull PsiFile file) {
        super(file, true, true);
    }

    @Override
    protected synchronized CompletableFuture<List<HoverData>> load(HoverParams params) {
        // Read before the requests are sent, as the modification stamps are: a language server which starts for this
        // hover makes the hover out of date for the next one, which then asks it too
        long modificationCount = getServersModificationCount();
        var future = super.load(params);
        serversModificationCount = modificationCount;
        return future;
    }

    @Override
    protected boolean checkValid() {
        return super.checkValid() && serversModificationCount == getServersModificationCount()
                && loadedWhileIndexing == ProjectIndexingManager.isWaitingForIndexing(getFile().getProject());
    }

    private long getServersModificationCount() {
        return LanguageServiceAccessor.getInstance(getFile().getProject()).getModificationCount();
    }

    public CompletableFuture<List<HoverData>> getHover(LSPHoverParams params) {
        int offset = params.getOffset();
        if (previousOffset != null && !previousOffset.equals(offset)) {
            super.cancel();
        }
        previousOffset = offset;
        return super.getFeatureData(params);
    }

    @Override
    protected CompletableFuture<List<HoverData>> doLoad(HoverParams params, CancellationSupport cancellationSupport) {
        PsiFile file = super.getFile();
        // Read once, for the language servers which are asked and for the hover which is kept
        loadedWhileIndexing = ProjectIndexingManager.isWaitingForIndexing(file.getProject());
        return getHover(file, params, loadedWhileIndexing, cancellationSupport);
    }

    private static @NotNull CompletableFuture<List<HoverData>> getHover(@NotNull PsiFile file,
                                                                        @NotNull HoverParams params,
                                                                        boolean whileIndexing,
                                                                        @NotNull CancellationSupport cancellationSupport) {
        return getLanguageServers(file,
                f -> whileIndexing ? isAskedWhileIndexing(f, file) : f.getHoverFeature().isEnabled(file),
                f -> f.getHoverFeature().isSupported(file))
                .thenComposeAsync(languageServers -> {
                    // Here languageServers is the list of language servers which matches the given file
                    // and which have hover capability
                    if (languageServers.isEmpty()) {
                        return CompletableFuture.completedFuture(Collections.emptyList());
                    }

                    // Collect list of textDocument/hover future for each language servers, in the order of their names
                    List<CompletableFuture<HoverData>> hoverPerServerFutures = languageServers
                            .stream()
                            .sorted(BY_SERVER_NAME)
                            .map(languageServer -> getHoverFor(params, file, languageServer, cancellationSupport))
                            .toList();

                    // Merge list of textDocument/hover future in one future which return the list of highlights
                    return mergeInOneFuture(hoverPerServerFutures, cancellationSupport);
                });
    }

    /**
     * Returns true if a language server of the given file which runs already gives its hover while the IDE indexes.
     *
     * @param file the file.
     * @return true if a language server of the given file which runs already gives its hover while the IDE indexes.
     */
    static boolean canHoverWhileIndexing(@NotNull PsiFile file) {
        var accessor = LanguageServiceAccessor.getInstance(file.getProject());
        if (accessor.isMatchedAsynchronously(file)) {
            // The hover would wait until the IDE has indexed
            return false;
        }
        return accessor.getLanguageServersMappedTo(file).stream()
                .anyMatch(ls -> isAskedWhileIndexing(ls.getClientFeatures(), file));
    }

    /**
     * Returns true if the given language server is asked for its hover while the IDE indexes. One which can't tell
     * isn't, and doesn't keep the other language servers of the file from answering.
     */
    private static boolean isAskedWhileIndexing(@NotNull LSPClientFeatures clientFeatures, @NotNull PsiFile file) {
        // One which doesn't run isn't started before the IDE has indexed
        if (clientFeatures.getServerStatus() != ServerStatus.started) {
            return false;
        }
        try {
            var hoverFeature = clientFeatures.getHoverFeature();
            return hoverFeature.isEnabledWhileIndexing(file)
                    && clientFeatures.isEnabled(file.getVirtualFile())
                    && hoverFeature.isEnabled(file);
        } catch (IndexNotReadyException e) {
            LOGGER.debug("The language server '{}' needs the indexes to tell whether it gives a hover",
                    clientFeatures.getServerDefinition().getId());
            return false;
        }
    }

    public static @NotNull CompletableFuture<List<HoverData>> mergeInOneFuture(@NotNull List<CompletableFuture<HoverData>> futures,
                                                                               @NotNull CancellationSupport cancellationSupport) {
        CompletableFuture<Void> allFutures = cancellationSupport
                .execute(CompletableFuture.allOf(futures.toArray(new CompletableFuture<?>[0])));
        return allFutures.thenApply(Void -> {
            List<HoverData> mergedDataList = new ArrayList<>(futures.size());
            for (CompletableFuture<HoverData> dataListFuture : futures) {
                var data = dataListFuture.join();
                if (data != null) {
                    mergedDataList.add(data);
                }
            }
            return mergedDataList;
        });
    }

    private static CompletableFuture<@Nullable HoverData> getHoverFor(@NotNull HoverParams params,
                                                                      @NotNull PsiFile file,
                                                                      @NotNull LanguageServerItem languageServer,
                                                                      @NotNull CancellationSupport cancellationSupport) {
        // Update textDocument Uri with custom file Uri if needed
        updateTextDocumentUri(params.getTextDocument(), file, languageServer);
        return cancellationSupport.execute(languageServer
                        .getTextDocumentService()
                        .hover(params), languageServer, LSPRequestConstants.TEXT_DOCUMENT_HOVER)
                .thenApply(hover -> hover != null ? new HoverData(hover, languageServer) : null);
    }

}
