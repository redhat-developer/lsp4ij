/*******************************************************************************
 * Copyright (c) 2019 Red Hat, Inc.
 * Distributed under license by Red Hat, Inc. All rights reserved.
 * This program is made available under the terms of the
 * Eclipse Public License v2.0 which accompanies this distribution,
 * and is available at https://www.eclipse.org/legal/epl-v20.html
 *
 * Contributors:
 * Red Hat, Inc. - initial API and implementation
 ******************************************************************************/
package com.redhat.devtools.lsp4ij.client;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.diagnostic.ControlFlowException;
import com.intellij.openapi.fileEditor.FileEditorManager;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.redhat.devtools.lsp4ij.*;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.FileUriSupport;
import com.redhat.devtools.lsp4ij.dap.client.variables.providers.LSPDebugVariablePositionProvider;
import com.redhat.devtools.lsp4ij.features.diagnostics.WorkspaceDiagnosticManager;
import com.redhat.devtools.lsp4ij.features.diagnostics.LSPDiagnosticHandler;
import com.redhat.devtools.lsp4ij.features.documentContent.DocumentContentProvider;
import com.redhat.devtools.lsp4ij.features.progress.LSPProgressManager;
import com.redhat.devtools.lsp4ij.internal.PsiFileCancelChecker;
import com.redhat.devtools.lsp4ij.internal.adapters.ConfigurationResult;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureManager;
import com.redhat.devtools.lsp4ij.internal.editor.EditorFeatureType;
import com.redhat.devtools.lsp4ij.launching.UserDefinedLanguageServerStore;
import com.redhat.devtools.lsp4ij.settings.LanguageServerConfigurations;
import com.redhat.devtools.lsp4ij.settings.LanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.ProjectLanguageServerSettings;
import com.redhat.devtools.lsp4ij.settings.VSCodeSettings;
import com.redhat.devtools.lsp4ij.server.definition.LanguageServerDefinition;
import com.redhat.devtools.lsp4ij.server.definition.launching.UserDefinedLanguageServerDefinition;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.json.JsonRpcMethod;
import org.eclipse.lsp4j.jsonrpc.json.JsonRpcMethodProvider;
import org.eclipse.lsp4j.jsonrpc.services.ServiceEndpoints;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

import static com.redhat.devtools.lsp4ij.internal.ApplicationUtils.runCancellableReadAction;

/**
 * LSP {@link LanguageClient} implementation for IntelliJ.
 */
public class LanguageClientImpl implements LanguageClient, JsonRpcMethodProvider, Disposable {

    private static final Logger LOGGER = LoggerFactory.getLogger(LanguageClientImpl.class);

    private static final String TELEMETRY_EVENT = "telemetry/event";

    private final @NotNull Project project;
    private Consumer<PublishDiagnosticsParams> diagnosticHandler;

    private @Nullable LanguageServer server;
    private @NotNull LanguageServerWrapper wrapper;
    private volatile boolean disposed;
    private volatile DocumentContentProvider documentContentProvider;
    private WorkspaceDiagnosticManager workspaceDiagnostics;

    private Runnable didChangeConfigurationListener;

    @NotNull
    private final LSPProgressManager progressManager;

    private final SettingsLanguageListener languageServerStartedListener;

    // The settings which the listener was added to, so that dispose() removes it from them: those of the store of the
    // language server, which is known once setServerWrapper() runs. Null before it, and after dispose()
    private @Nullable LanguageServerSettings configurations;

    public LanguageClientImpl(@NotNull Project project) {
        this.project = project;
        this.progressManager = new LSPProgressManager();
        this.languageServerStartedListener = new SettingsLanguageListener(this, project);
        ProjectLanguageServerSettings.getInstance(getProject()).addSettingsListener(languageServerStartedListener);
    }

    public @NotNull Project getProject() {
        return project;
    }

    @ApiStatus.Internal
    public void setServerWrapper(@NotNull LanguageServerWrapper wrapper) {
        this.wrapper = wrapper;
        listenToConfigurations(UserDefinedLanguageServerStore.of(wrapper.getServerDefinition()).getConfigurations());
    }

    /**
     * Listens to the given settings of the configuration of all projects of the language server, once. A disposed
     * client listens to none, as {@link #dispose()} may have run first.
     */
    private synchronized void listenToConfigurations(@NotNull LanguageServerSettings configurations) {
        if (disposed || this.configurations != null) {
            return;
        }
        configurations.addSettingsListener(languageServerStartedListener);
        this.configurations = configurations;
    }

    @NotNull LanguageServerWrapper getServerWrapper() {
        return wrapper;
    }

    public @NotNull LanguageServerDefinition getServerDefinition() {
        return wrapper.getServerDefinition();
    }

    @NotNull
    public LSPClientFeatures getClientFeatures() {
        return wrapper.getClientFeatures();
    }

    /**
     * Attaches this client to a server and prepares diagnostic and progress
     * handling.
     *
     * @param server the language server for this client connection
     */
    public final void connect(@NotNull LanguageServer server) {
        this.server = server;
        this.diagnosticHandler = new LSPDiagnosticHandler(wrapper);
        this.progressManager.connect(server, wrapper);
        this.documentContentProvider = new DocumentContentProvider(project, server, () -> {
            var capabilities = wrapper.getServerCapabilitiesSync();
            var workspace = capabilities != null ? capabilities.getWorkspace() : null;
            var content = workspace != null ? workspace.getTextDocumentContent() : null;
            return content != null ? content.getSchemes() : List.of();
        });
        getClientFeatures().installDocumentContentProvider(documentContentProvider);
        this.workspaceDiagnostics = new WorkspaceDiagnosticManager(server.getWorkspaceService(),
                AppExecutorUtil.createBoundedScheduledExecutorService("LSP workspace diagnostics", 1),
                this::matchWorkspaceDiagnosticFile, this::workspaceDiagnosticMatchingVersion,
                this::applyWorkspaceDiagnosticReport,
                wrapper::clearDocumentDiagnostics, wrapper::clearClosedDocumentDiagnostics);
    }

    protected final @Nullable LanguageServer getLanguageServer() {
        return server;
    }

    /**
     * Queues diagnostic provider changes from the server's capabilities.
     * Does nothing before connection or after disposal.
     */
    @ApiStatus.Internal
    public void updateWorkspaceDiagnosticProviders() {
        if (!isDisposed() && workspaceDiagnostics != null) {
            workspaceDiagnostics.updateProviders(getClientFeatures().getDiagnosticFeature()
                    .getDiagnosticCapabilityRegistry().getWorkspaceDiagnosticIdentifiers());
        }
    }

    /**
     * Queues result-ID invalidation after a document's diagnostic cache changes
     * ownership. URI resolution runs on the diagnostic executor, so callers
     * need not wait while holding the document lifecycle lock.
     *
     * @param fileUri the URI used by the wrapper's document caches
     */
    @ApiStatus.Internal
    public void invalidateWorkspaceDiagnosticCache(@NotNull URI fileUri) {
        if (!isDisposed() && workspaceDiagnostics != null) {
            workspaceDiagnostics.invalidate(fileUri, uri -> {
                var features = getClientFeatures();
                if (Objects.equals(uri, FileUriSupport.toString(fileUri, features))) {
                    return true;
                }
                // A server may use a different spelling for the same file URI.
                VirtualFile file = FileUriSupport.findFileByUri(uri, features);
                return file != null && fileUri.equals(FileUriSupport.getFileUri(file, features));
            });
        }
    }

    private CompletableFuture<Boolean> matchWorkspaceDiagnosticFile(String uri) {
        if (isDisposed()) {
            return CompletableFuture.completedFuture(false);
        }
        var features = getClientFeatures();
        VirtualFile file = FileUriSupport.findFileByUri(uri, features);
        if (file == null || !runCancellableReadAction(() -> !isDisposed() && file.isValid() && features.isEnabled(file), project)) {
            return CompletableFuture.completedFuture(false);
        }
        // A server may report every workspace file, including files routed to
        // another server by a DocumentMatcher. Feature enablement alone is not
        // sufficient: most clients keep its default (true).
        return LanguageServiceAccessor.getInstance(project).isFileMappedToServer(file, getServerDefinition());
    }

    private WorkspaceDiagnosticMatchingVersion workspaceDiagnosticMatchingVersion(String uri) {
        // Check only this file: unrelated typing must not invalidate every match.
        // Cached document stamps include unsaved edits without resolving PSI.
        VirtualFile file = FileUriSupport.findFileByUri(uri, getClientFeatures());
        long mappingVersion = LanguageServiceAccessor.getInstance(project).getFileMappingModificationCount(wrapper);
        if (file == null || !file.isValid()) {
            return new WorkspaceDiagnosticMatchingVersion(null, null, 0, 0, mappingVersion);
        }
        var document = FileDocumentManager.getInstance().getCachedDocument(file);
        return new WorkspaceDiagnosticMatchingVersion(file, file.getUrl(), file.getModificationStamp(),
                document != null ? document.getModificationStamp() : 0, mappingVersion);
    }

    private record WorkspaceDiagnosticMatchingVersion(@Nullable VirtualFile file, @Nullable String url, long fileStamp,
                                                       long documentStamp, long mappingVersion) { }

    private boolean applyWorkspaceDiagnosticReport(String identifier, WorkspaceDocumentDiagnosticReport report) {
        if (isDisposed()) {
            return false;
        }
        String uri = report.isLeft() ? report.getLeft().getUri() : report.getRight().getUri();
        Integer version = report.isLeft() ? report.getLeft().getVersion() : report.getRight().getVersion();
        var features = getClientFeatures();
        VirtualFile file = FileUriSupport.findFileByUri(uri, features);
        // Matching may have completed after the file or connection changed.
        if (file == null || !runCancellableReadAction(() -> !isDisposed() && file.isValid() && features.isEnabled(file), project)) {
            return false;
        }
        var fileUri = FileUriSupport.getFileUri(file, features);
        var opened = wrapper.getOpenedDocument(fileUri);
        var synchronizer = opened != null ? opened.getSynchronizer() : null;
        if (synchronizer != null && version != null && version < synchronizer.getVersion()) {
            return false;
        }
        if (synchronizer != null && synchronizer.isPullDiagnosticsSupported()
                && Objects.equals(identifier, features.getDiagnosticFeature().getDiagnosticIdentifier())) {
            if (report.isLeft()) {
                // Document pulls take precedence. Re-pull an unchanged open file to
                // reflect cross-file changes, without overwriting newer editor diagnostics.
                synchronizer.refreshPullDiagnostic(DocumentContentSynchronizer.RefreshPullDiagnosticOrigin.ON_WORKSPACE_REFRESH);
            }
        } else if (report.isLeft()) {
            var items = report.getLeft().getItems() != null ? report.getLeft().getItems() : List.<Diagnostic>of();
            if (opened == null && items.isEmpty()
                    && !FileEditorManager.getInstance(project).isFileOpen(file)
                    && (fileUri == null || wrapper.getClosedDocument(fileUri, false) == null)) {
                return true; // Retain the result ID without allocating an empty document cache.
            }
            wrapper.updateDiagnostics(file, identifier != null ? identifier : LSPDocumentBase.PULL_DIAGNOSTIC_IDENTIFIER,
                    items, version);
        }
        return true;
    }

    /**
     * Returns the JSON-RPC methods of this client as LSP4J reads them from its interfaces, except that
     * {@code telemetry/event} takes no typed parameter, so that LSP4J passes its payload as the JSON which the server
     * sent (#2248). Typed as an {@code Object}, the payload would be a {@code Map} whose numbers are all
     * {@code Double}s, and LSP4J would pass the elements of an array payload as the parameters of the notification,
     * so that only the first one came (eclipse-lsp4j/lsp4j#1025).
     * <p>
     * A client which overrides {@link #telemetryEvent(Object)} keeps the typed parameter, so that it still gets the
     * payload as it did before {@link LSPClientFeatures#handleTelemetryEvent}.
     */
    @Override
    public Map<String, JsonRpcMethod> supportedMethods() {
        var methods = new LinkedHashMap<>(ServiceEndpoints.getSupportedMethods(getClass()));
        if (!overridesTelemetryEvent()) {
            methods.put(TELEMETRY_EVENT, JsonRpcMethod.notification(TELEMETRY_EVENT));
        }
        return methods;
    }

    private boolean overridesTelemetryEvent() {
        try {
            return getClass().getMethod("telemetryEvent", Object.class).getDeclaringClass() != LanguageClientImpl.class;
        } catch (NoSuchMethodException e) {
            return false;
        }
    }

    @Override
    public void telemetryEvent(Object object) {
        if (object == null) {
            return;
        }
        // The JSON which the server sent (see supportedMethods()), unless a launcher of the client reads it otherwise
        JsonElement params = object instanceof JsonElement json ? json : new Gson().toJsonTree(object);
        // An array holds the parameters by position, of which the payload is the first: LSP4J and vscode-jsonrpc send
        // an array payload in an array of its own
        JsonElement payload = params instanceof JsonArray parameters
                ? parameters.isEmpty() ? JsonNull.INSTANCE : parameters.get(0)
                : params;
        if (payload.isJsonNull()
                || payload instanceof JsonObject event && event.isEmpty()
                || payload instanceof JsonArray array && array.isEmpty()) {
            return;
        }
        // One at a time, in their order, off this thread, which reads the messages of the server, and also across a
        // restart of the server, whose queue a restart keeps
        wrapper.getTelemetryEvents().add(payload);
    }

    @Override
    public CompletableFuture<MessageActionItem> showMessageRequest(ShowMessageRequestParams requestParams) {
        return ServerMessageHandler.showMessageRequest(getServerDefinition().getDisplayName(), requestParams, getProject());
    }

    @Override
    public void showMessage(MessageParams messageParams) {
        ServerMessageHandler.showMessage(getServerDefinition().getDisplayName(), messageParams, getProject());
    }

    @Override
    public CompletableFuture<ShowDocumentResult> showDocument(ShowDocumentParams params) {
        var provider = documentContentProvider;
        if (isDisposed()) {
            return CompletableFuture.completedFuture(new ShowDocumentResult(false));
        }
        if (provider == null || Boolean.TRUE.equals(params.getExternal()) || params.getUri() == null) {
            return ServerMessageHandler.showDocument(params, getClientFeatures(), getProject());
        }
        return provider.resolve(params.getUri()).thenCompose(ignored -> isDisposed()
                ? CompletableFuture.completedFuture(new ShowDocumentResult(false))
                : ServerMessageHandler.showDocument(params, getClientFeatures(), getProject()));
    }

    @Override
    public CompletableFuture<Void> refreshTextDocumentContent(TextDocumentContentRefreshParams params) {
        var provider = documentContentProvider;
        return isDisposed() || provider == null ? CompletableFuture.completedFuture(null)
                : provider.refresh(params.getUri());
    }

    @Override
    public void publishDiagnostics(PublishDiagnosticsParams diagnostics) {
        this.diagnosticHandler.accept(diagnostics);
    }

    @Override
    public void logMessage(MessageParams message) {
        CompletableFuture.runAsync(() -> ServerMessageHandler.logMessage(wrapper, message));
    }

    @Override
    public void logTrace(LogTraceParams params) {
        CompletableFuture.runAsync(() -> ServerMessageHandler.logTrace(wrapper, params));
    }

    /**
     * Returns the name of the undo command of the given edit: its label, or, without one, the edit of this language
     * server.
     */
    private @NotNull String getUndoName(@NotNull ApplyWorkspaceEditParams params) {
        String label = params.getLabel();
        return label != null && !label.isBlank()
                ? label
                : LanguageServerBundle.message("lsp.workspace.edit.undo.name", getServerDefinition().getDisplayName());
    }

    @Override
    public CompletableFuture<ApplyWorkspaceEditResponse> applyEdit(ApplyWorkspaceEditParams params) {
        // Capture before queuing the write, and refuse the edit if this client retires meanwhile.
        // For an unversioned server-initiated edit, receipt is the earliest state we can capture.
        var snapshot = WorkspaceEditSnapshot.capture(wrapper, () -> !isDisposed());
        CompletableFuture<ApplyWorkspaceEditResponse> future = new CompletableFuture<>();
        Runnable apply = () -> {
            if (getProject().isDisposed()) {
                future.complete(refused(LanguageServerBundle.message("lsp.workspace.edit.connection.changed")));
                return;
            }
            try {
                // The changes whose change annotation needs confirmation are applied if the user confirms them. Those
                // the user doesn't check count as applied, as in VS Code, and Cancel applies nothing.
                WorkspaceEdit edit = ChangeAnnotations.confirm(getProject(), params.getLabel(), params.getEdit());
                if (edit == null) {
                    future.complete(refused(LanguageServerBundle.message("lsp.change.annotations.cancelled")));
                    return;
                }
                // The undo command is named with the label of the edit, which LSP meant for the undo stack, or with
                // the language server: unnamed, IntelliJ offers to "Undo Undefined"
                WriteCommandAction.writeCommandAction(getProject()).withName(getUndoName(params)).run(() -> {
                    // Validate every target before applying any part of the edit, without releasing write access.
                    String reason = snapshot.validate(edit);
                    if (reason != null) {
                        future.complete(refused(reason));
                    } else {
                        String failure = LSPIJUtils.applyWorkspaceEdit(edit, null, true, new LinkedHashSet<>());
                        future.complete(failure == null ? new ApplyWorkspaceEditResponse(true) : refused(failure));
                    }
                });
            } catch (RuntimeException e) {
                future.completeExceptionally(e);
            }
        };
        var application = ApplicationManager.getApplication();
        // The dialog which asks to confirm changes doesn't open in a write action
        if (application.isDispatchThread()
                && !(application.isWriteAccessAllowed() && ChangeAnnotations.needsConfirmation(params.getEdit()))) {
            apply.run();
        } else {
            // Don't wait for the EDT on LSP4J's message thread: a write action can be waiting there for a
            // reply, such as to workspace/willRenameFiles, that only this thread can read.
            application.invokeLater(apply);
        }
        return future;
    }

    private static ApplyWorkspaceEditResponse refused(String reason) {
        var response = new ApplyWorkspaceEditResponse(false);
        response.setFailureReason(reason);
        return response;
    }

    @Override
    public CompletableFuture<Void> registerCapability(RegistrationParams params) {
        return CompletableFuture.runAsync(() -> wrapper.registerCapability(params, this));
    }

    @Override
    public CompletableFuture<Void> unregisterCapability(UnregistrationParams params) {
        return CompletableFuture.runAsync(() -> wrapper.unregisterCapability(params));
    }

    @Override
    public CompletableFuture<List<WorkspaceFolder>> workspaceFolders() {
        return CompletableFuture.supplyAsync(() ->
            wrapper.getClientFeatures()
                .getWorkspaceFolderFeature()
                .getInitialWorkspaceFolders(project)
        );
    }


    @Override
    public CompletableFuture<Void> refreshCodeLenses() {
        return refreshEditorFeatures(EditorFeatureType.CODE_VISION);
    }

    @Override
    public CompletableFuture<Void> refreshInlayHints() {
        return refreshEditorFeatures(EditorFeatureType.DECLARATIVE_INLAY_HINT);
    }

    @Override
    public CompletableFuture<Void> refreshSemanticTokens() {
        return refreshEditorFeatures(EditorFeatureType.SEMANTIC_TOKENS);
    }

    private CompletableFuture<Void> refreshEditorFeatures(EditorFeatureType feature) {
        if (wrapper != null && !isDisposed() && !wrapper.isDisposed()) {
            EditorFeatureManager.getInstance(project).refreshEditorFeatures(this,
                    () -> wrapper.getOpenedDocuments().stream().map(OpenedDocument::getFile).toList(), feature,
                    () -> {
                        if (isDisposed() || wrapper.isDisposed()) {
                            throw new CancellationException();
                        }
                    });
        }
        // Acknowledge scheduling. Coalescing superseded work must not fail an LSP refresh RPC.
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> refreshInlineValues() {
        if (!isDisposed()) {
            LSPDebugVariablePositionProvider.refreshInlineValues(project);
        }
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<Void> refreshFoldingRanges() {
        return refreshEditorFeatures(EditorFeatureType.FOLDING);
    }

    /**
     * Requests fresh diagnostics for open documents and workspace providers.
     *
     * @return a future completed after refresh work is dispatched, without
     *         waiting for diagnostic results
     */
    @Override
    public CompletableFuture<Void> refreshDiagnostics() {
        return CompletableFuture.runAsync(() -> {
            if (!isDisposed()) {
                refreshDiagnosticsForAllOpenedFiles();
                if (workspaceDiagnostics != null) {
                    workspaceDiagnostics.refresh();
                }
            }
        });
    }

    private void refreshDiagnosticsForAllOpenedFiles() {
        // Received request 'workspace/diagnostic/refresh
        for (var openedDocument : wrapper.getOpenedDocuments()) {
            if (openedDocument.getSynchronizer() != null) {
                openedDocument.getSynchronizer()
                        .refreshPullDiagnostic(DocumentContentSynchronizer.RefreshPullDiagnosticOrigin.ON_WORKSPACE_REFRESH);
            }
        }
    }

    @Override
    public CompletableFuture<Void> createProgress(WorkDoneProgressCreateParams params) {
        return progressManager.createProgress(params);
    }

    /**
     * Routes progress notifications to workspace diagnostics and progress
     * tracking.
     *
     * @param params the progress notification received from the language server
     */
    /**
     * Returns the progress manager of the language server, which shows its work done progress and routes the partial
     * results of the requests that LSP4IJ sends with a partial result token.
     *
     * @return the progress manager of the language server.
     */
    @ApiStatus.Internal
    public @NotNull LSPProgressManager getProgressManager() {
        return progressManager;
    }

    @Override
    public void notifyProgress(ProgressParams params) {
        if (workspaceDiagnostics != null) {
            workspaceDiagnostics.notifyProgress(params);
        }
        progressManager.notifyProgress(params);
    }

    @Override
    public CompletableFuture<List<Object>> configuration(ConfigurationParams params) {
        return CompletableFuture.supplyAsync(() -> {
            // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_configuration
            // A ConfigurationResult: the settings given as JSON keep their null members on the wire
            List<Object> settings = new ConfigurationResult();
            for (ConfigurationItem item : params.getItems()) {
                String section = item.getSection();
                Object result = findSettings(section);
                // The response is the configuration setting or null, according to the spec:
                //  - If a scope URI is provided the client should return the setting scoped to the provided resource.
                //  - If the client can’t provide a configuration setting for a given scope then null needs to be present in the returned array.
                settings.add(result);
            }
            return settings;
        });
    }

    /**
     * Returns the settings retrieved by the given section and null otherwise.
     *
     * <p>
     * This method is implemented by default to work with JsonObject ({@link LanguageClientImpl#createSettings()}
     * must return an instance of {@link JsonObject} but this method can be overridden to return another structure.
     * </p>
     *
     * @param section the section. In the base implementation, a null section indicates a request for the entire
     *                settings object.
     * @return the settings retrieved by a valid section and null otherwise.
     */
    protected Object findSettings(@Nullable String section) {
        var config = createSettings();
        if (config instanceof JsonObject json) {
            if (section == null || section.isEmpty()) {
                return config;
            }
            return findSettings(section, json);
        }
        return null;
    }

    protected static Object findSettings(String section, JsonObject jsonObject) {
        return SettingsHelper.findSettings(section, jsonObject);
    }

    /**
     * Create the settings to send via 'workspace/didChangeConfiguration' and null otherwise.
     *
     * <p>
     * By default, they are the configuration of the language server for all projects, with the configuration of this
     * project deep-merged over it when it has one (see {@link SettingsHelper#mergeSettings(JsonElement, JsonElement)}):
     * both are the JSON of the Configuration tab of its settings, with their macros, such as {@code $PROJECT_DIR$},
     * resolved. The Expand check box of the configuration of all projects, checked when the language server has no
     * settings, decides for both whether their dotted keys are expanded into nested objects: if it is checked and a
     * top-level key of a configuration has a dot, every dotted key of that configuration is. The configuration of this
     * project is merged only when it is a JSON object. Each call returns a new tree, which the caller may change.
     * </p>
     *
     * <p>
     * A user-defined language server also gets the settings which the {@code .vscode/settings.json} of a trusted
     * project has for it, which the configuration of this project wins over
     * (see {@link LanguageServerConfigurations#merge}).
     * </p>
     *
     * @return the settings to send via 'workspace/didChangeConfiguration' and null otherwise.
     */
    @Nullable
    protected Object createSettings() {
        var definition = getServerDefinition();
        var project = getProject();
        if (definition instanceof UserDefinedLanguageServerDefinition && !project.isDisposed()) {
            try {
                return LanguageServerConfigurations.merge(definition, project,
                        VSCodeSettings.getInstance(project).getSettingsToSend(definition));
            } catch (RuntimeException e) {
                if (e instanceof ControlFlowException) {
                    throw e;
                }
                LOGGER.error("Error while reading the settings of .vscode/settings.json for the language server '{}'",
                        definition.getId(), e);
            }
        }
        return LanguageServerConfigurations.merge(definition, project, null);
    }

    protected synchronized Runnable getDidChangeConfigurationListener() {
        if (didChangeConfigurationListener != null) {
            return didChangeConfigurationListener;
        }
        didChangeConfigurationListener = this::triggerChangeConfiguration;
        return didChangeConfigurationListener;
    }

    /**
     * Sends the Trace setting of the language server to it with <code>$/setTrace</code>, after it changed, as VS Code
     * does when its <code>trace.server</code> setting changes. The language server then reports its own trace with
     * <code>$/logTrace</code>, see {@link #logTrace(LogTraceParams)}.
     */
    public void sendServerTrace() {
        if (getLanguageServer() == null) {
            return;
        }
        var params = new SetTraceParams(wrapper.getServerTrace().name());
        // Through the wrapper's notifications: they wait for the end of initialization, before which the client must
        // send the server no notification
        wrapper.sendNotification(ls -> {
            ls.setTrace(params);
            return ls;
        });
    }

    public void triggerChangeConfiguration() {
        LanguageServer languageServer = getLanguageServer();
        if (languageServer == null) {
            return;
        }
        rememberVSCodeSettings();
        Object settings = createSettings();
        if (settings == null || settings instanceof JsonNull) {
            // LSP DidChangeConfigurationParams requires a non-null settings, and a JSON null, as a configuration of all
            // projects of null or of comments only reads, would be sent as "settings": null
            settings = new JsonObject();
        }
        DidChangeConfigurationParams params = new DidChangeConfigurationParams(settings);
        // Through the wrapper's notifications: they wait for the end of initialization, before which the
        // client must send the server no notification, and keep their order with the document notifications
        wrapper.sendNotification(ls -> {
            ls.getWorkspaceService().didChangeConfiguration(params);
            return ls;
        });
    }

    private void forgetVSCodeSettings() {
        var vsCodeSettings = getProject().getServiceIfCreated(VSCodeSettings.class);
        if (vsCodeSettings != null) {
            vsCodeSettings.forget(this);
        }
    }

    private void rememberVSCodeSettings() {
        var definition = getServerDefinition();
        var project = getProject();
        if (!(definition instanceof UserDefinedLanguageServerDefinition) || project.isDisposed()) {
            return;
        }
        try {
            VSCodeSettings.getInstance(project).beforeConfigurationSent(this);
            if (disposed) {
                // Meanwhile, or before
                forgetVSCodeSettings();
            }
        } catch (RuntimeException e) {
            if (e instanceof ControlFlowException) {
                throw e;
            }
            // createSettings(), which reads them again, reports the error
            LOGGER.debug("The settings of .vscode/settings.json for the language server '{}' can't be remembered",
                    definition.getId(), e);
        }
    }


    /**
     * Callback invoked when language server status changed.
     * <p>
     * Since language client doesn't exist during some status, this callback receives only:
     *
     * <ul>
     *     <li>{@link ServerStatus#stopping}</li>
     *     <li>{@link ServerStatus#started}</li>
     * </ul>
     *
     * <p>
     *     If you need to track all status, you can do that by implementing {@link LSPClientFeatures#handleServerStatusChanged(ServerStatus)}.
     * </p>
     *
     * <p>
     *     This method could be implemented to send 'workspace/didChangeConfiguration' (by calling triggerChangeConfiguration)
     *     when server is started.
     *     The implementation must be fast or execute asynchronously to avoid deteriorate startup of language server performance.
     * </p>
     *
     * @param serverStatus server status
     */
    public void handleServerStatusChanged(@NotNull ServerStatus serverStatus) {
        // Do nothing
    }

    /**
     * Disposes diagnostic and progress handling and removes settings listeners.
     */
    @Override
    public void dispose() {
        this.disposed = true;
        var provider = documentContentProvider;
        if (provider != null) {
            getClientFeatures().removeDocumentContentProvider(provider);
        }
        if (workspaceDiagnostics != null) {
            workspaceDiagnostics.dispose();
        }
        this.progressManager.dispose();
        synchronized (this) {
            if (configurations != null) {
                configurations.removeSettingsListener(languageServerStartedListener);
                configurations = null;
            }
        }
        var project = getProject();
        if (!project.isDisposed()) {
            forgetVSCodeSettings();
            var projectSettings = ProjectLanguageServerSettings.getInstance(project);
            if (projectSettings != null) {
                projectSettings.removeSettingsListener(languageServerStartedListener);
            }
        }
    }

    public boolean isDisposed() {
        return disposed || getProject().isDisposed();
    }

}
