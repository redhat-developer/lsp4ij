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
package com.redhat.devtools.lsp4ij.features;

import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiModificationTracker;
import com.redhat.devtools.lsp4ij.DocumentConnectionScope;
import com.redhat.devtools.lsp4ij.LanguageServerItem;
import com.redhat.devtools.lsp4ij.LanguageServiceAccessor;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.internal.CancellationSupport;
import org.eclipse.lsp4j.TextDocumentIdentifier;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Base class to consume LSP requests (ex : textDocument/codeLens) from all language servers applying to a given Psi file.
 *
 * @param <Params> the LSP requests parameters (ex : CodelensParams).
 * @param <Result> the LSP response results (ex : List<CodeLensData>).
 */
public abstract class AbstractLSPDocumentFeatureSupport<Params, Result> extends AbstractLSPFeatureSupport<Params, Result> {

    // The Psi file
    private final @NotNull PsiFile file;
    // The current modification stamp of the Psi file
    private long modificationStamp;
    // The current Psi modification count of the project
    private long projectModificationCount;

    // true if the future must be canceled when the Psi file is modified and false otherwise.
    private final boolean cancelWhenFileModified;

    // true if the future must also be canceled when another Psi file of the project is modified and false otherwise.
    private final boolean cancelWhenOtherFileModified;

    public AbstractLSPDocumentFeatureSupport(@NotNull PsiFile file) {
        this(file, true);
    }

    public AbstractLSPDocumentFeatureSupport(@NotNull PsiFile file, boolean cancelWhenFileModified) {
        this(file, cancelWhenFileModified, false);
    }

    /**
     * @param file                        the Psi file.
     * @param cancelWhenFileModified      true if the future must be canceled when the Psi file is modified and false otherwise.
     * @param cancelWhenOtherFileModified true if the future must also be canceled when another Psi file of the project is modified,
     *                                    because the result depends on other files too (ex : hover, definition), and false otherwise.
     */
    public AbstractLSPDocumentFeatureSupport(@NotNull PsiFile file, boolean cancelWhenFileModified, boolean cancelWhenOtherFileModified) {
        this.file = file;
        this.modificationStamp = -1;
        this.projectModificationCount = -1;
        this.cancelWhenFileModified = cancelWhenFileModified;
        this.cancelWhenOtherFileModified = cancelWhenOtherFileModified;
    }

    /**
     * Returns the Psi file.
     *
     * @return the Psi file.
     */
    public @NotNull PsiFile getFile() {
        return file;
    }

    @Override
    protected boolean checkValid() {
        return !cancelWhenFileModified || (this.file.getModificationStamp() == modificationStamp
                && (!cancelWhenOtherFileModified || getProjectModificationCount() == projectModificationCount));
    }

    /**
     * Cancel previous LSP requests and load the LSP requests for all language servers applying to a given Psi file by using the given cancellation support.
     *
     * @param params the LSP parameters expected to execute LSP requests.
     * @return the LSP response results.
     */
    protected synchronized CompletableFuture<Result> load(Params params) {
        // Read the current modification stamp of the Psi file, and the Psi modification count of the project, which
        // counts the modifications of the other files too, before the LSP requests are sent: a modification made while
        // they are sent makes their result out of date
        long modificationStamp = this.file.getModificationStamp();
        long projectModificationCount = cancelWhenOtherFileModified ? getProjectModificationCount() : -1;
        CompletableFuture<Result> future = super.load(params);
        // Update them after super.load(), which checks the current LSP requests against the previous ones
        this.modificationStamp = modificationStamp;
        this.projectModificationCount = projectModificationCount;
        return future;
    }

    private long getProjectModificationCount() {
        return PsiModificationTracker.getInstance(file.getProject()).getModificationCount();
    }

    protected static CompletableFuture<List<LanguageServerItem>> getLanguageServers(@NotNull PsiFile file,
                                                                  @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                                  @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter) {
        var project = file.getProject();
        if (project.isDefault() || project.isDisposed()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return LanguageServiceAccessor.getInstance(file.getProject())
                .getLanguageServers(file,
                        beforeStartingServerFilter,
                        afterStartingServerFilter);
    }

    /**
     * Sends the given request to the language servers of the given file which the filters accept, connecting the file
     * to them for the time of the request only, as formatting does: once the request completes, fails or is cancelled,
     * the file is disconnected, unless an editor shows it or another feature connected it. For a feature which may ask
     * about a file that no editor shows, as Find Usages from the Project view, which would otherwise keep the file
     * connected for good (#2341).
     *
     * @param file                       the file.
     * @param beforeStartingServerFilter the filter of the language servers before they start, or null.
     * @param afterStartingServerFilter  the filter of the language servers once they started, or null.
     * @param cancellationSupport        the cancellation support of the request, whose cancellation also ends the
     *                                   connection of the file while a language server still starts.
     * @param request                    sends the request to the given language servers.
     * @param <T>                        the type of the result of the request.
     * @return the future of the result of the request.
     */
    protected static <T> CompletableFuture<T> requestForItsTime(@NotNull PsiFile file,
                                                              @Nullable Predicate<LSPClientFeatures> beforeStartingServerFilter,
                                                              @Nullable Predicate<LSPClientFeatures> afterStartingServerFilter,
                                                              @NotNull CancellationSupport cancellationSupport,
                                                              @NotNull Function<List<LanguageServerItem>, ? extends CompletionStage<T>> request) {
        var connections = new DocumentConnectionScope();
        return cancellationSupport.execute(LanguageServiceAccessor.getInstance(file.getProject())
                        .getLanguageServersForScope(file, beforeStartingServerFilter, afterStartingServerFilter, connections))
                .thenComposeAsync(request)
                .whenComplete((result, error) -> connections.close());
    }

    /**
     * Returns the started language servers of the given file which the filters accept, without connecting the file to
     * them (see {@link LanguageServiceAccessor#getStartedLanguageServers(PsiFile, Predicate)}).
     *
     * @param file   the file.
     * @param filter the filter of the language servers, or null.
     * @return the future of the started language servers of the file which the filter accepts.
     */
    protected static CompletableFuture<List<LanguageServerItem>> getStartedLanguageServers(@NotNull PsiFile file,
                                                                                         @Nullable Predicate<LSPClientFeatures> filter) {
        var project = file.getProject();
        if (project.isDefault() || project.isDisposed()) {
            return CompletableFuture.completedFuture(List.of());
        }
        return CompletableFuture.completedFuture(LanguageServiceAccessor.getInstance(project)
                .getStartedLanguageServers(file, filter));
    }

    protected static void updateTextDocumentUri(@NotNull TextDocumentIdentifier textDocument,
                                                @NotNull PsiFile file,
                                                @NotNull LanguageServerItem languageServer) {
        textDocument.setUri(FileUriSupport.toString(file.getVirtualFile(), languageServer.getClientFeatures()));
    }
}
