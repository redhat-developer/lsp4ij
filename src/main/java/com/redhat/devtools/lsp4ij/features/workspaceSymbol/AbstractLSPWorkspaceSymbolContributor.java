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
package com.redhat.devtools.lsp4ij.features.workspaceSymbol;

import com.intellij.ide.util.gotoByName.ChooseByNamePopup;
import com.intellij.navigation.ChooseByNameContributorEx;
import com.intellij.navigation.GotoClassContributor;
import com.intellij.navigation.NavigationItem;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.util.Processor;
import com.intellij.util.indexing.FindSymbolParameters;
import com.intellij.util.indexing.IdFilter;
import com.redhat.devtools.lsp4ij.LSPWorkspaceSupport;
import com.redhat.devtools.lsp4ij.internal.CompletableFutures;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.runCancellableReadAction;
import static com.redhat.devtools.lsp4ij.internal.CancellationSupport.awaitWithCheckCanceled;

/**
 * Abstract base class for LSP goto symbol contributors.
 * <p>
 * As a {@link GotoClassContributor}, it gives Go to Symbol and Go to Class the qualified name of a symbol whose
 * language server gives its container, which IntelliJ matches a qualified query against, as {@code Point.distance}
 * (#2843). Without it, IntelliJ matches the query against the location string of the item, whose path doesn't name
 * the container.
 */
abstract class AbstractLSPWorkspaceSymbolContributor implements ChooseByNameContributorEx, GotoClassContributor {

    /**
     * Returns the qualified name of the given item: the {@code containerName} of its symbol, a dot, and its name, as
     * {@code Point.distance}, or null for an item without a container, which IntelliJ then qualifies with its location
     * string, as before. The container is as the language server writes it, which may have other separators, as the
     * Ecstasy language server's {@code Outline:Point} or {@code ecstasy:maps.Map}: the queries {@code Point.distance}
     * and {@code Outline:Point.distance} both find {@code distance} in {@code Outline:Point}.
     *
     * @param item the item of Go to Symbol or Go to Class.
     * @return the qualified name of the item, or null if its symbol has no container, or it isn't an item of LSP4IJ.
     */
    @Override
    public @Nullable String getQualifiedName(@NotNull NavigationItem item) {
        if (item instanceof WorkspaceSymbolData data && !StringUtil.isEmpty(data.getContainerName())
                && data.getName() != null) {
            return data.getContainerName() + getQualifiedNameSeparator() + data.getName();
        }
        return null;
    }

    @Override
    public @NotNull String getQualifiedNameSeparator() {
        return ".";
    }

    @Override
    public void processNames(@NotNull Processor<? super String> processor,
                             @NotNull GlobalSearchScope scope,
                             @Nullable IdFilter filter) {
        Project project = scope.getProject();
        if (project == null) {
            return;
        }
        String queryString = project.getUserData(ChooseByNamePopup.CURRENT_SEARCH_PATTERN);
        if (queryString == null) {
            queryString = "";
        }

        var workspaceSymbolsFuture = getWorkspaceSymbols(queryString, true, project);
        awaitWithCheckCanceled(workspaceSymbolsFuture);
        if (CompletableFutures.isDoneNormally(workspaceSymbolsFuture)) {
            var items = workspaceSymbolsFuture.getNow(null);
            if (items != null) {
                items.stream()
                        .filter(data -> data.getFile() != null && runCancellableReadAction(() -> scope.accept(data.getFile()), project))
                        .map(NavigationItem::getName)
                        // Each name once: IntelliJ asks for the items of each name it is given, so that a name given
                        // twice lists its symbols twice
                        .distinct()
                        .forEach(processor::process);
            }
        }
    }

    @Override
    public void processElementsWithName(@NotNull String name,
                                        @NotNull Processor<? super NavigationItem> processor,
                                        @NotNull FindSymbolParameters parameters) {
        var workspaceSymbolsFuture = getWorkspaceSymbols(name, false, parameters.getProject());
        awaitWithCheckCanceled(workspaceSymbolsFuture);
        if (CompletableFutures.isDoneNormally(workspaceSymbolsFuture)) {
            var items = workspaceSymbolsFuture.getNow(null);
            if (items != null) {
                items
                        .stream()
                        .filter(data -> data.getFile() != null && runCancellableReadAction(() -> parameters.getSearchScope().accept(data.getFile()), parameters.getProject()))
                        .forEach(processor::process);
            }
        }
    }

    private CompletableFuture<List<WorkspaceSymbolData>> getWorkspaceSymbols(@NotNull String name, boolean cancel, Project project) {
        // Consume LSP 'workspace/symbol' request
        LSPWorkspaceSymbolSupport workspaceSymbolSupport = LSPWorkspaceSupport.getSupport(project).getWorkspaceSymbolSupport();
        if (cancel) {
            workspaceSymbolSupport.cancel();
        }
        LSPWorkspaceSymbolParams params = createWorkspaceSymbolParams(name);
        return workspaceSymbolSupport.getWorkspaceSymbol(params);
    }

    /**
     * Creates the {@link LSPWorkspaceSymbolParams} implementation for this symbol contributor.
     *
     * @param name the (partial) name being requested
     * @return the LSP workspace symbol params
     */
    @NotNull
    protected abstract LSPWorkspaceSymbolParams createWorkspaceSymbolParams(@NotNull String name);
}