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

import com.google.gson.JsonElement;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.DocumentContentSynchronizer;
import com.redhat.devtools.lsp4ij.LSPRequestConstants;
import com.redhat.devtools.lsp4ij.LanguageServerWrapper;
import com.redhat.devtools.lsp4ij.OpenedDocument;
import com.redhat.devtools.lsp4ij.ServerStatus;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentFile;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentProvider;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentTargets;
import com.redhat.devtools.lsp4ij.installation.LanguageServerInstallerBase;
import com.redhat.devtools.lsp4ij.installation.ServerInstallationStatus;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import com.redhat.devtools.lsp4ij.server.DefaultLauncherBuilder;
import com.redhat.devtools.lsp4ij.server.capabilities.TextDocumentServerCapabilityRegistry;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.InitializeParams;
import org.eclipse.lsp4j.ServerCapabilities;
import org.eclipse.lsp4j.TextDocumentRegistrationOptions;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * LSP  client features.
 */
public class LSPClientFeatures implements Disposable, FileUriSupport {

    private LanguageServerWrapper serverWrapper;

    private ServerInstaller serverInstaller;

    // The check of the installation that checkServerInstallation() last found running
    private volatile @Nullable CompletableFuture<ServerInstallationStatus> installationCheck;

    private FileUriSupport fileUriSupport;

    private final AtomicReference<DocumentContentProvider> documentContentProvider = new AtomicReference<>();

    private LSPCallHierarchyFeature callHierarchyFeature;

    private LSPCodeActionFeature codeActionFeature;

    private LSPCodeLensFeature codeLensFeature;

    private LSPDocumentColorFeature documentColorFeature;

    private LSPCompletionFeature completionFeature;

    private LSPInlineCompletionFeature inlineCompletionFeature;

    private LSPDeclarationFeature declarationFeature;

    private LSPDefinitionFeature definitionFeature;

    private LSPDocumentLinkFeature documentLinkFeature;

    private LSPDocumentHighlightFeature documentHighlightFeature;

    private LSPDocumentSymbolFeature documentSymbolFeature;

    private LSPBreadcrumbsFeature breadcrumbsFeature;

    private LSPDiagnosticFeature diagnosticFeature;

    private LSPFoldingRangeFeature foldingRangeFeature;

    private LSPSelectionRangeFeature selectionRangeFeature;
    private LSPMonikerFeature monikerFeature;

    private LSPFormattingFeature formattingFeature;

    private LSPOnTypeFormattingFeature onTypeFormattingFeature;

    private LSPHoverFeature hoverFeature;

    private LSPImplementationFeature implementationFeature;

    private LSPInlayHintFeature inlayHintFeature;

    private LSPInlineValueFeature inlineValueFeature;

    private LSPLinkedEditingRangeFeature linkedEditingRangeFeature;

    private LSPProgressFeature progressFeature;

    private LSPReferencesFeature referencesFeature;

    private LSPRenameFeature renameFeature;

    private LSPSemanticTokensFeature semanticTokensFeature;

    private LSPSignatureHelpFeature signatureHelpFeature;

    private LSPTypeDefinitionFeature typeDefinitionFeature;

    private LSPTypeHierarchyFeature typeHierarchyFeature;

    private LSPUsageFeature usageFeature;

    private LSPWorkspaceSymbolFeature workspaceSymbolFeature;

    private LSPConfigurationFeature configurationFeature;

    private EditorBehaviorFeature editorBehaviorFeature;

    private LSPWorkspaceFolderFeature workspaceFolderFeature;
    private @Nullable LanguageServerDefinition serverDefinition;

    public LSPClientFeatures() {
        setFileUriSupport(FileUriSupport.DEFAULT);
    }

    /**
     * Returns true if the language server is enabled for the given file and false otherwise. Default to true
     * <p>
     * With a server installer, the default returns false until the installer has checked the installation. A new
     * instance of a definition with several instances, see
     * {@link com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy#hasServerInstances()}, whose
     * client features leave out the file which it is created for, stays only while that check runs: the installer
     * starts the definition once the check ends. So client features that leave out the files of some roots by the root
     * of their instance should decide that before they call {@code super.isEnabled(file)}, which starts no check then.
     * </p>
     *
     * @param file the file for test
     * @return true if the language server is enabled for the input and false otherwise. Default to true
     */
    public boolean isEnabled(@NotNull VirtualFile file) {
        return checkServerInstallation();
    }

    /**
     * Checks the server installation. If the server installer is available and the installation is complete,
     * returns {@code true} to indicate that the server is correctly installed and ready to be used. Otherwise,
     * returns {@code false} to disable the server startup during the installation process.
     *
     * @return {@code true} if the server is installed, {@code false} otherwise
     */
    protected final boolean checkServerInstallation() {
        var serverInstaller = getServerInstaller();
        if (serverInstaller != null) {
            if (serverInstaller instanceof LanguageServerInstallerBase installer) {
                installer.setCommandsProject(getProject());
            }
            var check = serverInstaller.checkInstallation();
            ServerInstallationStatus status;
            try {
                status = check.getNow(null);
            } catch (CompletionException | CancellationException e) {
                // The installation failed, the user answered Not now to the question of an installer which installs
                // into the user's environment, or a reset cancelled the installation, as a reinstall does (#1958): the
                // language server stays off until it is installed
                status = ServerInstallationStatus.NOT_INSTALLED;
            }
            if (status == ServerInstallationStatus.INSTALLED) {
                // The language server is correctly installed, enable it
                return true;
            }
            // Disable the language server startup while installation. A new instance of a definition with several
            // instances waits for this check, see isWaitingForServerInstallation()
            installationCheck = check;
            return false;
        }
        return true;
    }

    /**
     * Returns true if {@link #checkServerInstallation()} found the check of the installation running, and the server
     * installer hasn't reported the language server installed since: until then, these client features can't tell
     * whether they take a file. As {@link com.redhat.devtools.lsp4ij.installation.ServerInstallerBase} does, an
     * installer reports it before it starts the definition, and ends the check after that start.
     *
     * @return true if these client features wait for the check of the installation and false otherwise.
     */
    @ApiStatus.Internal
    public final boolean isWaitingForServerInstallation() {
        var check = installationCheck;
        if (check == null || check.isDone()) {
            return false;
        }
        var serverInstaller = getServerInstaller();
        return serverInstaller != null && serverInstaller.getStatus() != ServerInstallationStatus.INSTALLED;
    }

    /**
     * Returns the server installer and null otherwise.
     *
     * @return the server installer and null otherwise.
     */
    @Nullable
    public ServerInstaller getServerInstaller() {
        if (serverInstaller != null) {
            // Server installer on Project scope
            return serverInstaller;
        }
        // Server installer on Application scope
        return getServerDefinition().getServerInstaller();
    }

    /**
     * Registers a {@link ServerInstaller} for installing a language server in the scope of a specific project.
     *
     * <p>
     * This installer will be used only for the current project and overrides any global installer
     * returned by {@link com.redhat.devtools.lsp4ij.LanguageServerFactory#createServerInstaller()}.
     * </p>
     *
     * <p>
     * Use this method when you want to provide a project-specific installation logic,
     * such as downloading the server into the project's directory or using project-specific configuration.
     * </p>
     *
     * @param serverInstaller the {@link ServerInstaller} to use for this project; must not be {@code null}.
     */
    public void setServerInstaller(@NotNull ServerInstaller serverInstaller) {
        this.serverInstaller = serverInstaller;
        if (serverInstaller instanceof LSPClientFeatureAware clientFeaturesAware) {
            clientFeaturesAware.setClientFeatures(this);
        }
    }

    /**
     * Callback invoked when language server status changed.
     *
     * @param serverStatus server status
     */
    public void handleServerStatusChanged(@NotNull ServerStatus serverStatus) {
        // Do nothing
    }

    /**
     * Receives a <a href="https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#telemetry_event">telemetry/event</a>
     * notification of the language server, which asks the client to log a telemetry event. LSP doesn't say what the
     * client does with it, and LSP4IJ itself sends nothing anywhere: by default, the event is dropped. A plugin which
     * collects the telemetry of its language server, as vscode-java forwards the events of jdtls to Red Hat telemetry,
     * overrides this method.
     * <p>
     * The events of a language server come one at a time, in the order the server sent them, also across a restart of
     * the server, on a pooled thread rather than the thread which reads the messages of the server, so that a slow
     * handler holds up no other message. An event which the server sent before it stopped still comes, but not once the
     * language server is removed or its project closed. An exception thrown here is logged, and the next events still
     * come. An event without a payload, or with an empty
     * one, doesn't come. At most 1000 events wait for this method, the one it handles included: while that many wait,
     * the next events are dropped, with a warning in the log.
     * <p>
     * The payload is the JSON which the server sent, a {@link com.google.gson.JsonObject} or a
     * {@link com.google.gson.JsonArray}, with its numbers as the server wrote them, so that the handler formats them
     * as its telemetry needs: {@code getAsString()} gives {@code "12"} for {@code 12}, and {@code getAsLong()} or
     * {@code getAsBigDecimal()} give its exact value.
     * <p>
     * A language client which overrides {@link com.redhat.devtools.lsp4ij.client.LanguageClientImpl#telemetryEvent}
     * gets the events there instead, with their payload as LSP4J types it, as before this method.
     * <p>
     * Experimental while it is new: it comes with LSP4IJ 0.31.1, and can still change once plugins have used it.
     *
     * @param payload the payload of the event.
     */
    @ApiStatus.Experimental
    public void handleTelemetryEvent(@NotNull JsonElement payload) {
        // Do nothing
    }

    /**
     * This method is invoked just before {@link LanguageServer#initialize(InitializeParams)}
     * to enable customization of the language server's initialization parameters
     * (e.g., {@link InitializeParams#getWorkDoneToken()}).
     *
     * @param initializeParams the initialize parameters.
     */
    public void initializeParams(@NotNull InitializeParams initializeParams) {
    }

    public LSPClientFeatures setFileUriSupport(FileUriSupport fileUriSupport) {
        this.fileUriSupport = fileUriSupport;
        return this;
    }

    /**
     * Overrides this method if you need to generate custom URI.
     *
     * @param file the virtual file.
     * @return the file Uri and null otherwise.
     */
    @Override
    public @Nullable URI getFileUri(@NotNull VirtualFile file) {
        if (file instanceof DocumentContentFile contentFile) {
            return contentFile.getUri();
        }
        return fileUriSupport != null ? fileUriSupport.getFileUri(file) : null;
    }

    /**
     * Overrides this method if you need to support custom file uri.
     *
     * @param fileUri the file Uri.
     * @return the virtual file and null otherwise.
     */
    @Override
    public @Nullable VirtualFile findFileByUri(@NotNull String fileUri) {
        var provider = documentContentProvider.get();
        var content = provider != null ? provider.findFile(fileUri) : null;
        return content != null ? content : fileUriSupport != null ? fileUriSupport.findFileByUri(fileUri) : null;
    }

    @Override
    public String toString(@NotNull VirtualFile file) {
        if (file instanceof DocumentContentFile contentFile) {
            return contentFile.getUri().toString();
        }
        return fileUriSupport != null ? fileUriSupport.toString(file) : null;
    }

    /** Installs one connection's document provider, retiring any previous connection. */
    @ApiStatus.Internal
    public void installDocumentContentProvider(@NotNull DocumentContentProvider provider) {
        var previous = documentContentProvider.getAndSet(provider);
        if (previous != null && previous != provider) {
            previous.dispose();
        }
    }

    /** A retired client must not detach its replacement's provider. */
    @ApiStatus.Internal
    public void removeDocumentContentProvider(@NotNull DocumentContentProvider provider) {
        documentContentProvider.compareAndSet(provider, null);
        provider.dispose();
    }

    /** Retires the server-provided documents whose URI scheme the server no longer provides. */
    @ApiStatus.Internal
    public void retireUnprovidedDocumentContent() {
        var provider = documentContentProvider.get();
        if (provider != null) {
            provider.retireUnprovided();
        }
    }

    @ApiStatus.Internal
    public <T> CompletableFuture<T> prepareDocumentContent(T result, @NotNull LanguageServer server) {
        var provider = documentContentProvider.get();
        return provider != null && provider.owns(server)
                ? DocumentContentTargets.prepare(result, provider) : CompletableFuture.completedFuture(result);
    }

    @Override
    public @Nullable String toString(@NotNull URI fileUri, boolean directory) {
        return fileUriSupport != null ? fileUriSupport.toString(fileUri, directory) : null;
    }

    /**
     * Determines whether or not the language grammar for the file is case-sensitive.
     *
     * @param file the file
     * @return true if the file's language grammar is case-sensitive; otherwise false
     */
    public boolean isCaseSensitive(@NotNull PsiFile file) {
        // Default to case-insensitive
        return false;
    }

    /**
     * Returns the language grammar-specific line comment prefix for the file.
     *
     * @param file the file
     * @return the language grammar-specific line comment prefix for the file
     */
    @Nullable
    public String getLineCommentPrefix(@NotNull PsiFile file) {
        // Default to none
        return null;
    }

    /**
     * Returns the language grammar-specific block comment prefix for the file.
     *
     * @param file the file
     * @return the language grammar-specific block comment prefix for the file
     */
    @Nullable
    public String getBlockCommentPrefix(@NotNull PsiFile file) {
        // Default to none
        return null;
    }

    /**
     * Returns the language grammar-specific block comment suffix for the file.
     *
     * @param file the file
     * @return the language grammar-specific block comment suffix for the file
     */
    @Nullable
    public String getBlockCommentSuffix(@NotNull PsiFile file) {
        // Default to none
        return null;
    }

    /**
     * Returns the language grammar-specific statement terminator characters for the file.
     *
     * @param file the file
     * @return the language grammar-specific statement terminator characters for the file
     */
    @NotNull
    public String getStatementTerminatorCharacters(@NotNull PsiFile file) {
        // Default to none
        return "";
    }

    /**
     * Returns true if the server is kept alive even if all files associated with the language server are closed and false otherwise.
     *
     * @return true if the server is kept alive even if all files associated with the language server are closed and false otherwise.
     */
    public boolean keepServerAlive() {
        return false;
    }

    /**
     * Returns true if the language server starts as soon as a file which it serves is selected, also while the IDE
     * indexes, as when a project opens, and false if it starts only once the IDE has indexed.
     * <p>
     * By default, it starts once the IDE has indexed, as a language server can ask its plugin for what only the
     * indexes know, such as the classes of the project. Return true for one which needs nothing of them.
     * </p>
     *
     * @return true if the language server starts also while the IDE indexes, and false otherwise.
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public boolean canStartServerWhileIndexing() {
        return false;
    }

    /**
     * Returns true if the JSON-RPC id should be sent as integer instead of string and false otherwise.
     *
     * @return true if the JSON-RPC id should be sent as integer instead of string and false otherwise.
     */
    public boolean isUseIntAsJsonRpcId() {
        return false;
    }

    /**
     * Creates the {@link Launcher.Builder} used to build the LSP launcher.
     *
     * <p>The default implementation returns a {@link DefaultLauncherBuilder}.
     * Subclasses can override this to return a custom builder — for example,
     * a subclass of {@link DefaultLauncherBuilder} that overrides
     * {@link DefaultLauncherBuilder#createMessageProducer} to provide a custom
     * {@link org.eclipse.lsp4j.jsonrpc.MessageProducer}.</p>
     *
     * @param <S> the language server interface type.
     * @return the launcher builder.
     */
    public <S extends LanguageServer> @NotNull Launcher.Builder<S> createLauncherBuilder() {
        return new DefaultLauncherBuilder<>(this);
    }

    /**
     * Returns true if the user can stop or disable the language server from the context menu of the LSP console, and
     * restart it from the status bar while it starts or runs, and false otherwise.
     * <p>
     * By default, user can stop the server.
     * </p>
     *
     * @return true if the user can stop the language server, and false otherwise.
     */
    public boolean canStopServerByUser() {
        return true;
    }

    /**
     * Returns the project.
     *
     * @return the project.
     */
    @NotNull
    public final Project getProject() {
        return getServerWrapper().getProject();
    }

    /**
     * Returns the language server definition.
     *
     * @return the language server definition.
     */
    @NotNull
    public final LanguageServerDefinition getServerDefinition() {
        if (serverDefinition != null) {
            return serverDefinition;
        }
        return getServerWrapper().getServerDefinition();
    }

    /**
     * Returns true if the given language server id matches the server definition and false otherwise.
     *
     * @param languageServerId the language server id.
     * @return true if the given language server id matches the server definition and false otherwise.
     */
    public boolean isServerDefinition(@NotNull String languageServerId) {
        return languageServerId.equals(getServerDefinition().getId());
    }

    /**
     * Returns the server status.
     *
     * @return the server status.
     */
    @NotNull
    public final ServerStatus getServerStatus() {
        return getServerWrapper().getServerStatus();
    }

    /**
     * Returns the LSP4J language server.
     *
     * @return the LSP4J language server.
     */
    @Nullable
    public final LanguageServer getLanguageServer() {
        return getServerWrapper().getLanguageServer();
    }

    /**
     * Returns the document of the given file that is opened with this language server, and null if the file isn't
     * opened with it. The file is mapped to its URI as the language server knows it, with
     * {@link #getFileUri(VirtualFile)}, or the default URI when that gives none. This only looks the document up: it
     * never opens or connects the file, and never starts the language server.
     * <p>
     * The {@link OpenedDocument#getSynchronizer() synchronizer} of the document sends its edits to the language server:
     * a request of your own which must see the latest edit is sent once
     * {@code getDidOpenFuture().thenCompose(server -> flushPendingChanges())} completes, see
     * {@link DocumentContentSynchronizer#flushPendingChanges()}.
     * </p>
     *
     * @param file the file.
     * @return the document of the given file that is opened with this language server, and null otherwise.
     */
    @Nullable
    public final OpenedDocument getOpenedDocument(@NotNull VirtualFile file) {
        var serverWrapper = getServerWrapper();
        return serverWrapper != null ? serverWrapper.getOpenedDocument(serverWrapper.toUri(file)) : null;
    }

    /**
     * Returns the document of the given URI that is opened with this language server, and null if no document with
     * that URI is opened with it. The URI must be the one that the language server knows the document by, as
     * {@link #getFileUri(VirtualFile)} gives it. This only looks the document up: it never opens or connects a file,
     * and never starts the language server.
     *
     * @param fileUri the URI of the document.
     * @return the document of the given URI that is opened with this language server, and null otherwise.
     * @see #getOpenedDocument(VirtualFile)
     */
    @Nullable
    public final OpenedDocument getOpenedDocument(@NotNull URI fileUri) {
        var serverWrapper = getServerWrapper();
        return serverWrapper != null ? serverWrapper.getOpenedDocument(fileUri) : null;
    }

    /**
     * Returns the documents that are opened with this language server.
     * <p>
     * The collection is a snapshot, taken when this is called, which can't be modified: it can be iterated while
     * documents connect and disconnect, which doesn't change it. A document that connects later isn't in it, and a
     * document in it can be closed meanwhile, which {@link #getOpenedDocument(VirtualFile)} then tells. A document
     * whose {@link OpenedDocument#getSynchronizer() synchronizer} is null only keeps the diagnostics that the language
     * server published for a file open in an editor, which isn't connected to it.
     * </p>
     *
     * @return a snapshot of the documents that are opened with this language server.
     */
    @NotNull
    public final Collection<OpenedDocument> getOpenedDocuments() {
        var serverWrapper = getServerWrapper();
        // The wrapper gives a copy of its documents
        return serverWrapper != null
                ? Collections.unmodifiableCollection(serverWrapper.getOpenedDocuments())
                : List.of();
    }

    /**
     * Returns the LSP callHierarchy feature.
     *
     * @return the LSP callHierarchy feature.
     */
    @NotNull
    public final LSPCallHierarchyFeature getCallHierarchyFeature() {
        if (callHierarchyFeature == null) {
            initCallHierarchyFeature();
        }
        return callHierarchyFeature;
    }

    private synchronized void initCallHierarchyFeature() {
        if (callHierarchyFeature != null) {
            return;
        }
        setCallHierarchyFeature(new LSPCallHierarchyFeature());
    }

    /**
     * Initialize the LSP callHierarchy feature.
     *
     * @param callHierarchyFeature the LSP callHierarchy feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setCallHierarchyFeature(@NotNull LSPCallHierarchyFeature callHierarchyFeature) {
        callHierarchyFeature.setClientFeatures(this);
        this.callHierarchyFeature = callHierarchyFeature;
        return this;
    }

    /**
     * Returns the LSP codeAction feature.
     *
     * @return the LSP codeAction feature.
     */
    @NotNull
    public final LSPCodeActionFeature getCodeActionFeature() {
        if (codeActionFeature == null) {
            initCodeActionFeature();
        }
        return codeActionFeature;
    }

    private synchronized void initCodeActionFeature() {
        if (codeActionFeature != null) {
            return;
        }
        setCodeActionFeature(new LSPCodeActionFeature());
    }

    /**
     * Initialize the LSP codeAction feature.
     *
     * @param codeActionFeature the LSP codeAction feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setCodeActionFeature(@NotNull LSPCodeActionFeature codeActionFeature) {
        codeActionFeature.setClientFeatures(this);
        this.codeActionFeature = codeActionFeature;
        return this;
    }

    /**
     * Returns the LSP codeLens feature.
     *
     * @return the LSP codeLens feature.
     */
    @NotNull
    public final LSPCodeLensFeature getCodeLensFeature() {
        if (codeLensFeature == null) {
            initCodeLensFeature();
        }
        return codeLensFeature;
    }

    private synchronized void initCodeLensFeature() {
        if (codeLensFeature != null) {
            return;
        }
        setCodeLensFeature(new LSPCodeLensFeature());
    }

    /**
     * Initialize the LSP codeLens feature.
     *
     * @param codeLensFeature the LSP codeLens feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setCodeLensFeature(@NotNull LSPCodeLensFeature codeLensFeature) {
        codeLensFeature.setClientFeatures(this);
        this.codeLensFeature = codeLensFeature;
        return this;
    }

    /**
     * Returns the LSP color feature.
     *
     * @return the LSP color feature.
     */
    @NotNull
    public final LSPDocumentColorFeature getDocumentColorFeature() {
        if (documentColorFeature == null) {
            initDocumentColorFeature();
        }
        return documentColorFeature;
    }

    private synchronized void initDocumentColorFeature() {
        if (documentColorFeature != null) {
            return;
        }
        setDocumentColorFeature(new LSPDocumentColorFeature());
    }

    /**
     * Initialize the LSP color feature.
     *
     * @param documentColorFeature the LSP color feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setDocumentColorFeature(@NotNull LSPDocumentColorFeature documentColorFeature) {
        documentColorFeature.setClientFeatures(this);
        this.documentColorFeature = documentColorFeature;
        return this;
    }

    /**
     * Returns the LSP completion feature.
     *
     * @return the LSP completion feature.
     */
    @NotNull
    public final LSPCompletionFeature getCompletionFeature() {
        if (completionFeature == null) {
            initCompletionFeature();
        }
        return completionFeature;
    }

    private synchronized void initCompletionFeature() {
        if (completionFeature != null) {
            return;
        }
        setCompletionFeature(new LSPCompletionFeature());
    }

    /**
     * Initialize the LSP completion feature.
     *
     * @param completionFeature the LSP completion feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setCompletionFeature(@NotNull LSPCompletionFeature completionFeature) {
        completionFeature.setClientFeatures(this);
        this.completionFeature = completionFeature;
        return this;
    }

    /**
     * Returns the LSP inline completion feature.
     *
     * @return the LSP inline completion feature.
     */
    @NotNull
    public final LSPInlineCompletionFeature getInlineCompletionFeature() {
        if (inlineCompletionFeature == null) {
            initInlineCompletionFeature();
        }
        return inlineCompletionFeature;
    }

    private synchronized void initInlineCompletionFeature() {
        if (inlineCompletionFeature != null) {
            return;
        }
        setInlineCompletionFeature(new LSPInlineCompletionFeature());
    }

    /**
     * Initialize the LSP inline completion feature.
     *
     * @param inlineCompletionFeature the LSP inline completion feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setInlineCompletionFeature(@NotNull LSPInlineCompletionFeature inlineCompletionFeature) {
        inlineCompletionFeature.setClientFeatures(this);
        this.inlineCompletionFeature = inlineCompletionFeature;
        return this;
    }

    /**
     * Returns the LSP declaration feature.
     *
     * @return the LSP declaration feature.
     */
    @NotNull
    public final LSPDeclarationFeature getDeclarationFeature() {
        if (declarationFeature == null) {
            initDeclarationFeature();
        }
        return declarationFeature;
    }

    private synchronized void initDeclarationFeature() {
        if (declarationFeature != null) {
            return;
        }
        setDeclarationFeature(new LSPDeclarationFeature());
    }

    /**
     * Initialize the LSP declaration feature.
     *
     * @param declarationFeature the LSP declaration feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setDeclarationFeature(@NotNull LSPDeclarationFeature declarationFeature) {
        declarationFeature.setClientFeatures(this);
        this.declarationFeature = declarationFeature;
        return this;
    }

    /**
     * Returns the LSP definition feature.
     *
     * @return the LSP definition feature.
     */
    @NotNull
    public final LSPDefinitionFeature getDefinitionFeature() {
        if (definitionFeature == null) {
            initDefinitionFeature();
        }
        return definitionFeature;
    }

    private synchronized void initDefinitionFeature() {
        if (definitionFeature != null) {
            return;
        }
        setDefinitionFeature(new LSPDefinitionFeature());
    }

    /**
     * Initialize the LSP definition feature.
     *
     * @param definitionFeature the LSP definition feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setDefinitionFeature(@NotNull LSPDefinitionFeature definitionFeature) {
        definitionFeature.setClientFeatures(this);
        this.definitionFeature = definitionFeature;
        return this;
    }

    /**
     * Returns the LSP documentHighlight feature.
     *
     * @return the LSP documentHighlight feature.
     */
    @NotNull
    public final LSPDocumentHighlightFeature getDocumentHighlightFeature() {
        if (documentHighlightFeature == null) {
            initDocumentHighlightFeature();
        }
        return documentHighlightFeature;
    }

    private synchronized void initDocumentHighlightFeature() {
        if (documentHighlightFeature != null) {
            return;
        }
        setDocumentHighlightFeature(new LSPDocumentHighlightFeature());
    }

    /**
     * Initialize the LSP documentHighlight feature.
     *
     * @param documentHighlightFeature the LSP documentHighlight feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setDocumentHighlightFeature(@NotNull LSPDocumentHighlightFeature documentHighlightFeature) {
        documentHighlightFeature.setClientFeatures(this);
        this.documentHighlightFeature = documentHighlightFeature;
        return this;
    }

    /**
     * Returns the LSP documentLink feature.
     *
     * @return the LSP documentLink feature.
     */
    @NotNull
    public final LSPDocumentLinkFeature getDocumentLinkFeature() {
        if (documentLinkFeature == null) {
            initDocumentLinkFeature();
        }
        return documentLinkFeature;
    }

    private synchronized void initDocumentLinkFeature() {
        if (documentLinkFeature != null) {
            return;
        }
        setDocumentLinkFeature(new LSPDocumentLinkFeature());
    }

    /**
     * Initialize the LSP documentLink feature.
     *
     * @param documentLinkFeature the LSP documentLink feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setDocumentLinkFeature(@NotNull LSPDocumentLinkFeature documentLinkFeature) {
        documentLinkFeature.setClientFeatures(this);
        this.documentLinkFeature = documentLinkFeature;
        return this;
    }

    /**
     * Returns the LSP documentSymbol feature.
     *
     * @return the LSP documentSymbol feature.
     */
    @NotNull
    public final LSPDocumentSymbolFeature getDocumentSymbolFeature() {
        if (documentSymbolFeature == null) {
            initDocumentSymbolFeature();
        }
        return documentSymbolFeature;
    }

    private synchronized void initDocumentSymbolFeature() {
        if (documentSymbolFeature != null) {
            return;
        }
        setDocumentSymbolFeature(new LSPDocumentSymbolFeature());
    }

    /**
     * Initialize the LSP documentSymbol feature.
     *
     * @param documentSymbolFeature the LSP documentSymbol feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setDocumentSymbolFeature(@NotNull LSPDocumentSymbolFeature documentSymbolFeature) {
        documentSymbolFeature.setClientFeatures(this);
        this.documentSymbolFeature = documentSymbolFeature;
        return this;
    }

    /**
     * Returns the LSP breadcrumbs feature.
     *
     * @return the LSP breadcrumbs feature.
     */
    @NotNull
    public final LSPBreadcrumbsFeature getBreadcrumbsFeature() {
        if (breadcrumbsFeature == null) {
            initBreadcrumbsFeature();
        }
        return breadcrumbsFeature;
    }

    private synchronized void initBreadcrumbsFeature() {
        if (breadcrumbsFeature != null) {
            return;
        }
        setBreadcrumbsFeature(new LSPBreadcrumbsFeature());
    }

    /**
     * Initialize the LSP breadcrumbs feature.
     *
     * @param breadcrumbsFeature the LSP breadcrumbs feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setBreadcrumbsFeature(@NotNull LSPBreadcrumbsFeature breadcrumbsFeature) {
        breadcrumbsFeature.setClientFeatures(this);
        this.breadcrumbsFeature = breadcrumbsFeature;
        return this;
    }

    /**
     * Returns the LSP diagnostic feature.
     *
     * @return the LSP diagnostic feature.
     */
    @NotNull
    public final LSPDiagnosticFeature getDiagnosticFeature() {
        if (diagnosticFeature == null) {
            initDiagnosticFeature();
        }
        return diagnosticFeature;
    }

    private synchronized void initDiagnosticFeature() {
        if (diagnosticFeature != null) {
            return;
        }
        setDiagnosticFeature(new LSPDiagnosticFeature());
    }

    /**
     * Initialize the LSP diagnostic feature.
     *
     * @param diagnosticFeature the LSP diagnostic feature.
     * @return the LSP client feature.
     */
    public LSPClientFeatures setDiagnosticFeature(@NotNull LSPDiagnosticFeature diagnosticFeature) {
        diagnosticFeature.setClientFeatures(this);
        this.diagnosticFeature = diagnosticFeature;
        return this;
    }

    /**
     * Returns the LSP foldingRange feature.
     *
     * @return the LSP foldingRange feature.
     */
    @NotNull
    public final LSPFoldingRangeFeature getFoldingRangeFeature() {
        if (foldingRangeFeature == null) {
            initFoldingRangeFeature();
        }
        return foldingRangeFeature;
    }

    private synchronized void initFoldingRangeFeature() {
        if (foldingRangeFeature != null) {
            return;
        }
        setFoldingRangeFeature(new LSPFoldingRangeFeature());
    }

    /**
     * Initialize the LSP foldingRange feature.
     *
     * @param foldingRangeFeature the LSP foldingRange feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setFoldingRangeFeature(@NotNull LSPFoldingRangeFeature foldingRangeFeature) {
        foldingRangeFeature.setClientFeatures(this);
        this.foldingRangeFeature = foldingRangeFeature;
        return this;
    }

    /**
     * Returns the LSP selectionRange feature.
     *
     * @return the LSP selectionRange feature.
     */
    @NotNull
    public final LSPSelectionRangeFeature getSelectionRangeFeature() {
        if (selectionRangeFeature == null) {
            initSelectionRangeFeature();
        }
        return selectionRangeFeature;
    }

    private synchronized void initSelectionRangeFeature() {
        if (selectionRangeFeature != null) {
            return;
        }
        setSelectionRangeFeature(new LSPSelectionRangeFeature());
    }

    /**
     * Initialize the LSP selectionRange feature.
     *
     * @param selectionRangeFeature the LSP selectionRange feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setSelectionRangeFeature(@NotNull LSPSelectionRangeFeature selectionRangeFeature) {
        selectionRangeFeature.setClientFeatures(this);
        this.selectionRangeFeature = selectionRangeFeature;
        return this;
    }

    /**
     * Returns the LSP moniker feature.
     *
     * @return the LSP moniker feature.
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    @NotNull
    public final LSPMonikerFeature getMonikerFeature() {
        if (monikerFeature == null) {
            initMonikerFeature();
        }
        return monikerFeature;
    }

    private synchronized void initMonikerFeature() {
        if (monikerFeature != null) {
            return;
        }
        setMonikerFeature(new LSPMonikerFeature());
    }

    /**
     * Initialize the LSP moniker feature.
     *
     * @param monikerFeature the LSP moniker feature.
     * @return the LSP client features.
     * @since 0.31.3
     */
    @ApiStatus.Experimental
    public final LSPClientFeatures setMonikerFeature(@NotNull LSPMonikerFeature monikerFeature) {
        monikerFeature.setClientFeatures(this);
        this.monikerFeature = monikerFeature;
        return this;
    }

    /**
     * Returns the LSP formatting feature.
     *
     * @return the LSP formatting feature.
     */
    @NotNull
    public final LSPFormattingFeature getFormattingFeature() {
        if (formattingFeature == null) {
            initFormattingFeature();
        }
        return formattingFeature;
    }

    private synchronized void initFormattingFeature() {
        if (formattingFeature != null) {
            return;
        }
        setFormattingFeature(new LSPFormattingFeature());
    }

    /**
     * Initialize the LSP formatting feature.
     *
     * @param formattingFeature the LSP formatting feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setFormattingFeature(@NotNull LSPFormattingFeature formattingFeature) {
        formattingFeature.setClientFeatures(this);
        this.formattingFeature = formattingFeature;
        return this;
    }

    /**
     * Returns the LSP on-type formatting feature.
     *
     * @return the LSP on-type formatting feature.
     */
    @NotNull
    public final LSPOnTypeFormattingFeature getOnTypeFormattingFeature() {
        if (onTypeFormattingFeature == null) {
            initOnTypeFormattingFeature();
        }
        return onTypeFormattingFeature;
    }

    private synchronized void initOnTypeFormattingFeature() {
        if (onTypeFormattingFeature != null) {
            return;
        }
        setOnTypeFormattingFeature(new LSPOnTypeFormattingFeature());
    }

    /**
     * Initialize the LSP formatting feature.
     *
     * @param onTypeFormattingFeature the LSP formatting feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setOnTypeFormattingFeature(@NotNull LSPOnTypeFormattingFeature onTypeFormattingFeature) {
        onTypeFormattingFeature.setClientFeatures(this);
        this.onTypeFormattingFeature = onTypeFormattingFeature;
        return this;
    }

    /**
     * Returns the LSP hover feature.
     *
     * @return the LSP hover feature.
     */
    @NotNull
    public final LSPHoverFeature getHoverFeature() {
        if (hoverFeature == null) {
            initHoverFeature();
        }
        return hoverFeature;
    }

    private synchronized void initHoverFeature() {
        if (hoverFeature != null) {
            return;
        }
        setHoverFeature(new LSPHoverFeature());
    }

    /**
     * Initialize the LSP hover feature.
     *
     * @param hoverFeature the LSP hover feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setHoverFeature(@NotNull LSPHoverFeature hoverFeature) {
        hoverFeature.setClientFeatures(this);
        this.hoverFeature = hoverFeature;
        return this;
    }

    /**
     * Returns the LSP implementation feature.
     *
     * @return the LSP implementation feature.
     */
    @NotNull
    public final LSPImplementationFeature getImplementationFeature() {
        if (implementationFeature == null) {
            initImplementationFeature();
        }
        return implementationFeature;
    }

    private synchronized void initImplementationFeature() {
        if (implementationFeature != null) {
            return;
        }
        setImplementationFeature(new LSPImplementationFeature());
    }

    /**
     * Initialize the LSP implementation feature.
     *
     * @param implementationFeature the LSP implementation feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setImplementationFeature(@NotNull LSPImplementationFeature implementationFeature) {
        implementationFeature.setClientFeatures(this);
        this.implementationFeature = implementationFeature;
        return this;
    }

    /**
     * Returns the LSP inlayHint feature.
     *
     * @return the LSP inlayHint feature.
     */
    @NotNull
    public final LSPInlayHintFeature getInlayHintFeature() {
        if (inlayHintFeature == null) {
            initInlayHintFeature();
        }
        return inlayHintFeature;
    }

    private synchronized void initInlayHintFeature() {
        if (inlayHintFeature != null) {
            return;
        }
        setInlayHintFeature(new LSPInlayHintFeature());
    }

    /**
     * Initialize the LSP inlayHint feature.
     *
     * @param inlayHintFeature the LSP inlayHint feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setInlayHintFeature(@NotNull LSPInlayHintFeature inlayHintFeature) {
        inlayHintFeature.setClientFeatures(this);
        this.inlayHintFeature = inlayHintFeature;
        return this;
    }

    /**
     * Returns the LSP inlineValue feature.
     *
     * @return the LSP inlineValue feature.
     */
    @NotNull
    public final LSPInlineValueFeature getInlineValueFeature() {
        if (inlineValueFeature == null) {
            initInlineValueFeature();
        }
        return inlineValueFeature;
    }

    private synchronized void initInlineValueFeature() {
        if (inlineValueFeature != null) {
            return;
        }
        setInlineValueFeature(new LSPInlineValueFeature());
    }

    /**
     * Initialize the LSP inlineValue feature.
     *
     * @param inlineValueFeature the LSP inlineValue feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setInlineValueFeature(@NotNull LSPInlineValueFeature inlineValueFeature) {
        inlineValueFeature.setClientFeatures(this);
        this.inlineValueFeature = inlineValueFeature;
        return this;
    }

    /**
     * Returns the LSP linkedEditingRange feature.
     *
     * @return the LSP linkedEditingRange feature.
     */
    @NotNull
    public final LSPLinkedEditingRangeFeature getLinkedEditingRangeFeature() {
        if (linkedEditingRangeFeature == null) {
            initLinkedEditingRangeFeature();
        }
        return linkedEditingRangeFeature;
    }

    private synchronized void initLinkedEditingRangeFeature() {
        if (linkedEditingRangeFeature != null) {
            return;
        }
        setLinkedEditingRangeFeature(new LSPLinkedEditingRangeFeature());
    }

    /**
     * Initialize the LSP linkedEditingRange feature.
     *
     * @param linkedEditingRangeFeature the LSP linkedEditingRange feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setLinkedEditingRangeFeature(@NotNull LSPLinkedEditingRangeFeature linkedEditingRangeFeature) {
        linkedEditingRangeFeature.setClientFeatures(this);
        this.linkedEditingRangeFeature = linkedEditingRangeFeature;
        return this;
    }

    /**
     * Returns the LSP progress feature.
     *
     * @return the LSP progress feature.
     */
    @NotNull
    public final LSPProgressFeature getProgressFeature() {
        if (progressFeature == null) {
            initProgressFeature();
        }
        return progressFeature;
    }

    private synchronized void initProgressFeature() {
        if (progressFeature != null) {
            return;
        }
        setProgressFeature(new LSPProgressFeature());
    }

    /**
     * Initialize the LSP progress feature.
     *
     * @param progressFeature the LSP progress feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setProgressFeature(@NotNull LSPProgressFeature progressFeature) {
        progressFeature.setClientFeatures(this);
        this.progressFeature = progressFeature;
        return this;
    }

    /**
     * Returns the LSP references feature.
     *
     * @return the LSP references feature.
     */
    @NotNull
    public final LSPReferencesFeature getReferencesFeature() {
        if (referencesFeature == null) {
            initReferencesFeature();
        }
        return referencesFeature;
    }

    private synchronized void initReferencesFeature() {
        if (referencesFeature != null) {
            return;
        }
        setReferencesFeature(new LSPReferencesFeature());
    }

    /**
     * Initialize the LSP references feature.
     *
     * @param referencesFeature the LSP references feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setReferencesFeature(@NotNull LSPReferencesFeature referencesFeature) {
        referencesFeature.setClientFeatures(this);
        this.referencesFeature = referencesFeature;
        return this;
    }

    /**
     * Returns the LSP rename feature.
     *
     * @return the LSP rename feature.
     */
    @NotNull
    public final LSPRenameFeature getRenameFeature() {
        if (renameFeature == null) {
            initRenameFeature();
        }
        return renameFeature;
    }

    private synchronized void initRenameFeature() {
        if (renameFeature != null) {
            return;
        }
        setRenameFeature(new LSPRenameFeature());
    }

    /**
     * Initialize the LSP rename feature.
     *
     * @param renameFeature the LSP rename feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setRenameFeature(@NotNull LSPRenameFeature renameFeature) {
        renameFeature.setClientFeatures(this);
        this.renameFeature = renameFeature;
        return this;
    }

    /**
     * Returns the LSP semanticTokens feature.
     *
     * @return the LSP semanticTokens feature.
     */
    @NotNull
    public final LSPSemanticTokensFeature getSemanticTokensFeature() {
        if (semanticTokensFeature == null) {
            initSemanticTokensFeature();
        }
        return semanticTokensFeature;
    }

    private synchronized void initSemanticTokensFeature() {
        if (semanticTokensFeature != null) {
            return;
        }
        setSemanticTokensFeature(new LSPSemanticTokensFeature());
    }

    /**
     * Initialize the LSP semanticTokens feature.
     *
     * @param semanticTokensFeature the LSP semanticTokens feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setSemanticTokensFeature(@NotNull LSPSemanticTokensFeature semanticTokensFeature) {
        semanticTokensFeature.setClientFeatures(this);
        this.semanticTokensFeature = semanticTokensFeature;
        return this;
    }

    /**
     * Returns the LSP signatureHelp feature.
     *
     * @return the LSP signatureHelp feature.
     */
    @NotNull
    public final LSPSignatureHelpFeature getSignatureHelpFeature() {
        if (signatureHelpFeature == null) {
            initSignatureHelpFeature();
        }
        return signatureHelpFeature;
    }

    private synchronized void initSignatureHelpFeature() {
        if (signatureHelpFeature != null) {
            return;
        }
        setSignatureHelpFeature(new LSPSignatureHelpFeature());
    }

    /**
     * Initialize the LSP signatureHelp feature.
     *
     * @param signatureHelpFeature the LSP signatureHelp feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setSignatureHelpFeature(@NotNull LSPSignatureHelpFeature signatureHelpFeature) {
        signatureHelpFeature.setClientFeatures(this);
        this.signatureHelpFeature = signatureHelpFeature;
        return this;
    }

    /**
     * Returns the LSP typeDefinition feature.
     *
     * @return the LSP typeDefinition feature.
     */
    @NotNull
    public final LSPTypeDefinitionFeature getTypeDefinitionFeature() {
        if (typeDefinitionFeature == null) {
            initTypeDefinitionFeature();
        }
        return typeDefinitionFeature;
    }

    private synchronized void initTypeDefinitionFeature() {
        if (typeDefinitionFeature != null) {
            return;
        }
        setTypeDefinitionFeature(new LSPTypeDefinitionFeature());
    }

    /**
     * Initialize the LSP typeDefinition feature.
     *
     * @param typeDefinitionFeature the LSP typeDefinition feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setTypeDefinitionFeature(@NotNull LSPTypeDefinitionFeature typeDefinitionFeature) {
        typeDefinitionFeature.setClientFeatures(this);
        this.typeDefinitionFeature = typeDefinitionFeature;
        return this;
    }

    /**
     * Returns the LSP typeHierarchy feature.
     *
     * @return the LSP typeHierarchy feature.
     */
    @NotNull
    public final LSPTypeHierarchyFeature getTypeHierarchyFeature() {
        if (typeHierarchyFeature == null) {
            initTypeHierarchyFeature();
        }
        return typeHierarchyFeature;
    }

    private synchronized void initTypeHierarchyFeature() {
        if (typeHierarchyFeature != null) {
            return;
        }
        setTypeHierarchyFeature(new LSPTypeHierarchyFeature());
    }

    /**
     * Initialize the LSP typeHierarchy feature.
     *
     * @param typeHierarchyFeature the LSP typeHierarchy feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setTypeHierarchyFeature(@NotNull LSPTypeHierarchyFeature typeHierarchyFeature) {
        typeHierarchyFeature.setClientFeatures(this);
        this.typeHierarchyFeature = typeHierarchyFeature;
        return this;
    }

    /**
     * Returns the LSP usage feature.
     *
     * @return the LSP usage feature.
     */
    @NotNull
    public final LSPUsageFeature getUsageFeature() {
        if (usageFeature == null) {
            initUsageFeature();
        }
        return usageFeature;
    }

    private synchronized void initUsageFeature() {
        if (usageFeature != null) {
            return;
        }
        setUsageFeature(new LSPUsageFeature());
    }

    /**
     * Initialize the LSP usage feature.
     *
     * @param usageFeature the LSP usage feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setUsageFeature(@NotNull LSPUsageFeature usageFeature) {
        usageFeature.setClientFeatures(this);
        this.usageFeature = usageFeature;
        return this;
    }

    /**
     * Returns the LSP workspaceSymbol feature.
     *
     * @return the LSP workspaceSymbol feature.
     */
    @NotNull
    public final LSPWorkspaceSymbolFeature getWorkspaceSymbolFeature() {
        if (workspaceSymbolFeature == null) {
            initWorkspaceSymbolFeature();
        }
        return workspaceSymbolFeature;
    }

    private synchronized void initWorkspaceSymbolFeature() {
        if (workspaceSymbolFeature != null) {
            return;
        }
        setWorkspaceSymbolFeature(new LSPWorkspaceSymbolFeature());
    }

    /**
     * Initialize the LSP workspaceSymbol feature.
     *
     * @param workspaceSymbolFeature the LSP workspaceSymbol feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setWorkspaceSymbolFeature(@NotNull LSPWorkspaceSymbolFeature workspaceSymbolFeature) {
        workspaceSymbolFeature.setClientFeatures(this);
        this.workspaceSymbolFeature = workspaceSymbolFeature;
        return this;
    }

    /**
     * Returns the LSP configuration feature.
     *
     * @return the LSP configuration feature.
     */
    @NotNull
    public final LSPConfigurationFeature getConfigurationFeature() {
        if (configurationFeature == null) {
            initConfigurationFeature();
        }
        return configurationFeature;
    }

    private synchronized void initConfigurationFeature() {
        if (configurationFeature != null) {
            return;
        }
        setConfigurationFeature(new LSPConfigurationFeature());
    }

    /**
     * Initialize the LSP configuration feature.
     *
     * @param configurationFeature the LSP configuration feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setConfigurationFeature(@NotNull LSPConfigurationFeature configurationFeature) {
        configurationFeature.setClientFeatures(this);
        this.configurationFeature = configurationFeature;
        return this;
    }

    /**
     * Returns the editor behavior feature.
     *
     * @return the editor behavior feature.
     */
    @NotNull
    public EditorBehaviorFeature getEditorBehaviorFeature() {
        if (editorBehaviorFeature == null) {
            editorBehaviorFeature = new EditorBehaviorFeature(this);
        }
        return editorBehaviorFeature;
    }

    /**
     * Sets the editor behavior feature.
     *
     * @param editorBehaviorFeature the editor behavior feature
     * @return the LSP client features
     */
    public LSPClientFeatures setEditorBehaviorFeature(@NotNull EditorBehaviorFeature editorBehaviorFeature) {
        editorBehaviorFeature.setClientFeatures(this);
        this.editorBehaviorFeature = editorBehaviorFeature;
        return this;
    }

    /**
     * Returns the LSP workspace folder feature.
     *
     * @return the LSP workspace folder feature.
     */
    @NotNull
    public final LSPWorkspaceFolderFeature getWorkspaceFolderFeature() {
        if (workspaceFolderFeature == null) {
            initWorkspaceFolderFeature();
        }
        return workspaceFolderFeature;
    }

    private synchronized void initWorkspaceFolderFeature() {
        if (workspaceFolderFeature != null) {
            return;
        }
        setWorkspaceFolderFeature(new LSPWorkspaceFolderFeature());
    }

    /**
     * Initialize the LSP workspace folder feature.
     *
     * @param workspaceFolderFeature the LSP workspace folder feature.
     * @return the LSP client features.
     */
    public final LSPClientFeatures setWorkspaceFolderFeature(@NotNull LSPWorkspaceFolderFeature workspaceFolderFeature) {
        workspaceFolderFeature.setClientFeatures(this);
        this.workspaceFolderFeature = workspaceFolderFeature;
        return this;
    }

    /**
     * Set the language server wrapper.
     *
     * @param serverWrapper the language server wrapper.
     */
    @ApiStatus.Internal
    public final void setServerWrapper(LanguageServerWrapper serverWrapper) {
        this.serverWrapper = serverWrapper;
    }

    /**
     * Set the language server definition.
     *
     * @param serverDefinition the language server definition.
     */
    @ApiStatus.Internal
    public final void setServerDefinition(LanguageServerDefinition serverDefinition) {
        this.serverDefinition = serverDefinition;
    }

    /**
     * Returns the language server wrapper.
     *
     * @return the language server wrapper.
     */
    @ApiStatus.Internal
    public final LanguageServerWrapper getServerWrapper() {
        return serverWrapper;
    }

    /**
     * Dispose client features called when the language server is disposed.
     */
    @Override
    public void dispose() {
        var provider = documentContentProvider.getAndSet(null);
        if (provider != null) {
            provider.dispose();
        }
        if (callHierarchyFeature != null) {
            callHierarchyFeature.dispose();
        }
        if (codeActionFeature != null) {
            codeActionFeature.dispose();
        }
        if (codeLensFeature != null) {
            codeLensFeature.dispose();
        }
        if (completionFeature != null) {
            completionFeature.dispose();
        }
        if (declarationFeature != null) {
            declarationFeature.dispose();
        }
        if (definitionFeature != null) {
            definitionFeature.dispose();
        }
        if (diagnosticFeature != null) {
            diagnosticFeature.dispose();
        }
        if (documentColorFeature != null) {
            documentColorFeature.dispose();
        }
        if (documentHighlightFeature != null) {
            documentHighlightFeature.dispose();
        }
        if (documentLinkFeature != null) {
            documentLinkFeature.dispose();
        }
        if (documentSymbolFeature != null) {
            documentSymbolFeature.dispose();
        }
        if (foldingRangeFeature != null) {
            foldingRangeFeature.dispose();
        }
        if (formattingFeature != null) {
            formattingFeature.dispose();
        }
        if (hoverFeature != null) {
            hoverFeature.dispose();
        }
        if (implementationFeature != null) {
            implementationFeature.dispose();
        }
        if (inlayHintFeature != null) {
            inlayHintFeature.dispose();
        }
        if (inlineValueFeature != null) {
            inlineValueFeature.dispose();
        }
        if (linkedEditingRangeFeature != null) {
            linkedEditingRangeFeature.dispose();
        }
        if (monikerFeature != null) {
            monikerFeature.dispose();
        }
        if (referencesFeature != null) {
            referencesFeature.dispose();
        }
        if (renameFeature != null) {
            renameFeature.dispose();
        }
        if (semanticTokensFeature != null) {
            semanticTokensFeature.dispose();
        }
        if (signatureHelpFeature != null) {
            signatureHelpFeature.dispose();
        }
        if (typeDefinitionFeature != null) {
            typeDefinitionFeature.dispose();
        }
        if (typeHierarchyFeature != null) {
            typeHierarchyFeature.dispose();
        }
        if (usageFeature != null) {
            usageFeature.dispose();
        }
        if (workspaceSymbolFeature != null) {
            workspaceSymbolFeature.dispose();
        }
        if (workspaceFolderFeature != null) {
            workspaceFolderFeature.reset();
        }
    }

    @ApiStatus.Internal
    public void setServerCapabilities(@NotNull ServerCapabilities serverCapabilities) {
        if (callHierarchyFeature != null) {
            callHierarchyFeature.setServerCapabilities(serverCapabilities);
        }
        if (codeActionFeature != null) {
            codeActionFeature.setServerCapabilities(serverCapabilities);
        }
        if (codeLensFeature != null) {
            codeLensFeature.setServerCapabilities(serverCapabilities);
        }
        if (completionFeature != null) {
            completionFeature.setServerCapabilities(serverCapabilities);
        }
        if (declarationFeature != null) {
            declarationFeature.setServerCapabilities(serverCapabilities);
        }
        if (definitionFeature != null) {
            definitionFeature.setServerCapabilities(serverCapabilities);
        }
        if (diagnosticFeature != null) {
            diagnosticFeature.setServerCapabilities(serverCapabilities);
        }
        if (documentColorFeature != null) {
            documentColorFeature.setServerCapabilities(serverCapabilities);
        }
        if (documentHighlightFeature != null) {
            documentHighlightFeature.setServerCapabilities(serverCapabilities);
        }
        if (documentLinkFeature != null) {
            documentLinkFeature.setServerCapabilities(serverCapabilities);
        }
        if (documentSymbolFeature != null) {
            documentSymbolFeature.setServerCapabilities(serverCapabilities);
        }
        if (foldingRangeFeature != null) {
            foldingRangeFeature.setServerCapabilities(serverCapabilities);
        }
        if (formattingFeature != null) {
            formattingFeature.setServerCapabilities(serverCapabilities);
        }
        if (hoverFeature != null) {
            hoverFeature.setServerCapabilities(serverCapabilities);
        }
        if (implementationFeature != null) {
            implementationFeature.setServerCapabilities(serverCapabilities);
        }
        if (inlayHintFeature != null) {
            inlayHintFeature.setServerCapabilities(serverCapabilities);
        }
        if (inlineCompletionFeature != null) {
            inlineCompletionFeature.setServerCapabilities(serverCapabilities);
        }
        if (inlineValueFeature != null) {
            inlineValueFeature.setServerCapabilities(serverCapabilities);
        }
        if (linkedEditingRangeFeature != null) {
            linkedEditingRangeFeature.setServerCapabilities(serverCapabilities);
        }
        if (referencesFeature != null) {
            referencesFeature.setServerCapabilities(serverCapabilities);
        }
        if (renameFeature != null) {
            renameFeature.setServerCapabilities(serverCapabilities);
        }
        if (selectionRangeFeature != null) {
            selectionRangeFeature.setServerCapabilities(serverCapabilities);
        }
        if (monikerFeature != null) {
            monikerFeature.setServerCapabilities(serverCapabilities);
        }
        if (semanticTokensFeature != null) {
            semanticTokensFeature.setServerCapabilities(serverCapabilities);
        }
        if (signatureHelpFeature != null) {
            signatureHelpFeature.setServerCapabilities(serverCapabilities);
        }
        if (typeDefinitionFeature != null) {
            typeDefinitionFeature.setServerCapabilities(serverCapabilities);
        }
        if (typeHierarchyFeature != null) {
            typeHierarchyFeature.setServerCapabilities(serverCapabilities);
        }
        if (usageFeature != null) {
            usageFeature.setServerCapabilities(serverCapabilities);
        }
        if (workspaceSymbolFeature != null) {
            workspaceSymbolFeature.setServerCapabilities(serverCapabilities);
        }
    }

    @ApiStatus.Internal
    @Nullable
    public TextDocumentServerCapabilityRegistry<? extends TextDocumentRegistrationOptions> getCapabilityRegistry(String method) {
        if (method == null) {
            return null;
        }

        return switch (method) {
            // register 'textDocument/codeAction' capability
            case LSPRequestConstants.TEXT_DOCUMENT_CODE_ACTION ->
                    getCodeActionFeature().getCodeActionCapabilityRegistry();
            // register 'textDocument/codeLens' capability
            case LSPRequestConstants.TEXT_DOCUMENT_CODE_LENS -> getCodeLensFeature().getCodeLensCapabilityRegistry();
            // register 'textDocument/completion' capability
            case LSPRequestConstants.TEXT_DOCUMENT_COMPLETION ->
                    getCompletionFeature().getCompletionCapabilityRegistry();
            // register 'textDocument/declaration' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DECLARATION ->
                    getDeclarationFeature().getDeclarationCapabilityRegistry();
            // register 'textDocument/definition' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DEFINITION ->
                    getDefinitionFeature().getDefinitionCapabilityRegistry();
            // register 'textDocument/diagnostic' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DIAGNOSTIC ->
                    getDiagnosticFeature().getDiagnosticCapabilityRegistry();
            // register 'textDocument/documentColor' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DOCUMENT_COLOR ->
                    getDocumentColorFeature().getDocumentColorCapabilityRegistry();
            // register 'textDocument/documentHighlight' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DOCUMENT_HIGHLIGHT ->
                    getDocumentHighlightFeature().getDocumentHighlightCapabilityRegistry();
            // register 'textDocument/documentHighLink' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DOCUMENT_LINK ->
                    getDocumentLinkFeature().getDocumentLinkCapabilityRegistry();
            // register 'textDocument/documentSymbol' capability
            case LSPRequestConstants.TEXT_DOCUMENT_DOCUMENT_SYMBOL ->
                    getDocumentSymbolFeature().getDocumentSymbolCapabilityRegistry();
            // register 'textDocument/foldingRange' capability
            case LSPRequestConstants.TEXT_DOCUMENT_FOLDING_RANGE ->
                    getFoldingRangeFeature().getFoldingRangeCapabilityRegistry();
            // register 'textDocument/selectionRange' capability
            case LSPRequestConstants.TEXT_DOCUMENT_SELECTION_RANGE ->
                    getSelectionRangeFeature().getSelectionRangeCapabilityRegistry();
            // register 'textDocument/moniker' capability
            case LSPRequestConstants.TEXT_DOCUMENT_MONIKER ->
                    getMonikerFeature().getMonikerCapabilityRegistry();
            // register 'textDocument/formatting' capability
            case LSPRequestConstants.TEXT_DOCUMENT_FORMATTING ->
                    getFormattingFeature().getFormattingCapabilityRegistry();
            // register 'textDocument/rangeFormatting' capability
            case LSPRequestConstants.TEXT_DOCUMENT_RANGE_FORMATTING ->
                    getFormattingFeature().getRangeFormattingCapabilityRegistry();
            // register 'textDocument/hover' capability
            case LSPRequestConstants.TEXT_DOCUMENT_HOVER -> getHoverFeature().getHoverCapabilityRegistry();
            // register 'textDocument/implementation' capability
            case LSPRequestConstants.TEXT_DOCUMENT_IMPLEMENTATION ->
                    getImplementationFeature().getImplementationCapabilityRegistry();
            // register 'textDocument/inlayHint' capability
            case LSPRequestConstants.TEXT_DOCUMENT_INLAY_HINT -> getInlayHintFeature().getInlayHintCapabilityRegistry();
            // register 'textDocument/inlineCompletion' capability
            case LSPRequestConstants.TEXT_DOCUMENT_INLINE_COMPLETION ->
                    getInlineCompletionFeature().getInlineCompletionCapabilityRegistry();
            // register 'textDocument/inlineValue' capability
            case LSPRequestConstants.TEXT_DOCUMENT_INLINE_VALUE ->
                    getInlineValueFeature().getInlineValueCapabilityRegistry();
            // register 'textDocument/linkedEditingRange' capability
            case LSPRequestConstants.TEXT_DOCUMENT_LINKED_EDITING_RANGE ->
                    getLinkedEditingRangeFeature().getLinkedEditingRangeCapabilityRegistry();
            // register 'textDocument/prepareCallHierarchy' capability, the method a server registers call hierarchy
            // with, and 'textDocument/callHierarchy', which LSP4IJ looked up before
            case LSPRequestConstants.TEXT_DOCUMENT_PREPARE_CALL_HIERARCHY,
                 LSPRequestConstants.TEXT_DOCUMENT_CALL_HIERARCHY ->
                    getCallHierarchyFeature().getCallHierarchyCapabilityRegistry();
            // register 'textDocument/references' capability
            case LSPRequestConstants.TEXT_DOCUMENT_REFERENCES ->
                    getReferencesFeature().getReferencesCapabilityRegistry();
            // register 'textDocument/rename' capability
            case LSPRequestConstants.TEXT_DOCUMENT_RENAME -> getRenameFeature().getRenameCapabilityRegistry();
            // register 'textDocument/semanticTokens' capability
            case LSPRequestConstants.TEXT_DOCUMENT_SEMANTIC_TOKENS ->
                    getSemanticTokensFeature().getSemanticTokensCapabilityRegistry();
            // register 'textDocument/signatureHelp' capability
            case LSPRequestConstants.TEXT_DOCUMENT_SIGNATURE_HELP ->
                    getSignatureHelpFeature().getSignatureHelpCapabilityRegistry();
            // register 'textDocument/typeDefinition' capability
            case LSPRequestConstants.TEXT_DOCUMENT_TYPE_DEFINITION ->
                    getTypeDefinitionFeature().getTypeDefinitionCapabilityRegistry();
            // register 'textDocument/prepareTypeHierarchy' capability, the method a server registers type hierarchy
            // with, and 'textDocument/typeHierarchy', which LSP4IJ looked up before
            case LSPRequestConstants.TEXT_DOCUMENT_PREPARE_TYPE_HIERARCHY,
                 LSPRequestConstants.TEXT_DOCUMENT_TYPE_HIERARCHY ->
                    getTypeHierarchyFeature().getTypeHierarchyCapabilityRegistry();
            default -> null;
        };
    }
}
