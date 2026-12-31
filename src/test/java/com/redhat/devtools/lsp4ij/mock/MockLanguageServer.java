/*******************************************************************************
 * Copyright (c) 2016, 2022 Rogue Wave Software Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Michał Niewrzał (Rogue Wave Software Inc.) - initial implementation
 *  Mickael Istria (Red Hat Inc.) - added support for delays
 *  Lucas Bullen (Red Hat Inc.) - Bug 508458 - Add support for codelens.
 *  Kris De Volder (Pivotal Inc.) - Provide test code access to Client proxy.
 *  Rubén Porras Campo (Avaloq Evolution AG) - Add support for willSaveWaitUntil.
 *  Joao Dinis Ferreira (Avaloq Group AG) - Add support for position-dependent mock document highlights
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.mock;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.Launcher;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import org.eclipse.lsp4j.jsonrpc.services.JsonNotification;
import org.eclipse.lsp4j.jsonrpc.services.JsonRequest;
import org.eclipse.lsp4j.launch.LSPLauncher;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.LanguageServer;
import org.eclipse.lsp4j.services.NotebookDocumentService;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * This class is a copy/paste from <a href="https://github.com/eclipse/lsp4e/blob/master/org.eclipse.lsp4e.tests.mock/src/org/eclipse/lsp4e/tests/mock/MockLanguageServer.java">...</a>
 */
public final class MockLanguageServer implements LanguageServer {

	public static MockLanguageServer INSTANCE = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);

	/**
	 * This command will be reported on initialization to be supported for execution
	 * by the server
	 */
	public static String SUPPORTED_COMMAND_ID = "mock.command";

	private volatile MockTextDocumentService textDocumentService = new MockTextDocumentService(
			this::buildMaybeDelayedFuture);
	private MockWorkspaceService workspaceService = new MockWorkspaceService(this::buildMaybeDelayedFuture);
	private final InitializeResult initializeResult = new InitializeResult();
	private volatile long delay = 0;
	private volatile CompletableFuture<Void> initializeGate = CompletableFuture.completedFuture(null);
	private volatile InitializeParams initializeParams;
	private volatile boolean started;

	// Each start of the language server connects its client here, and several can start at the same time
	private final List<LanguageClient> remoteProxies = new CopyOnWriteArrayList<>();

	private final List<CompletableFuture<?>> inFlight = new CopyOnWriteArrayList<>();

	private final List<String> notifications = new CopyOnWriteArrayList<>();

	private final LinkedBlockingQueue<JsonArray> tsserverResponses = new LinkedBlockingQueue<>();

	private volatile CompletableFuture<List<Location>> angularComponents = CompletableFuture.completedFuture(List.of());
	private final List<JsonObject> angularComponentRequests = new CopyOnWriteArrayList<>();

	// The parameters of the notebookDocument/* notifications received
	private final List<Object> notebookNotifications = new CopyOnWriteArrayList<>();

	public List<Object> getNotebookNotifications() {
		return notebookNotifications;
	}

	public void publishDiagnostics(PublishDiagnosticsParams params) {
		remoteProxies.forEach(client -> client.publishDiagnostics(params));
	}

	public static void reset() {
		INSTANCE = new MockLanguageServer(MockLanguageServer::defaultServerCapabilities);
	}

	public static void reset(final Supplier<ServerCapabilities> serverConfigurer) {
		INSTANCE = new MockLanguageServer(serverConfigurer);
	}

	public MockLanguageServer(final Supplier<ServerCapabilities> serverConfigurer) {
		resetInitializeResult(serverConfigurer);
	}

	/**
	 * Starts the language server on stdin/stdout
	 *
	 * @throws ExecutionException
	 * @throws InterruptedException
	 */
	public static void main(String[] args) throws InterruptedException, ExecutionException {
		Launcher<LanguageClient> l = LSPLauncher.createServerLauncher(MockLanguageServer.INSTANCE, System.in, System.out);
		Future<?> f = l.startListening();
		MockLanguageServer.INSTANCE.addRemoteProxy(l.getRemoteProxy());
		f.get();
	}

	public void waitBeforeTearDown() {
		inFlight.forEach(future -> {
			try {
				future.join();
			} catch (CancellationException | CompletionException e) {
				System.err.println("Error waiting for in flight requests prior to teardown: " + e.getMessage());
			}
		});
	}

	public void addRemoteProxy(LanguageClient remoteProxy) {
		this.textDocumentService.addRemoteProxy(remoteProxy);
		this.remoteProxies.add(remoteProxy);
		this.started = true;
	}

	private void resetInitializeResult(final Supplier<ServerCapabilities> serverConfigurer) {
		initializeResult.setCapabilities(serverConfigurer.get());
	}

	private volatile CompletableFuture<Void> shutdownGate;

	public <U> CompletableFuture<U> buildMaybeDelayedFuture(U value) {
		if (delay > 0) {
			CompletableFuture<U> future = CompletableFuture.runAsync(() -> {
				try {
					Thread.sleep(delay);
				} catch (InterruptedException e) {
					throw new RuntimeException(e);
				}
			}).thenApply(v -> value);
			inFlight.add(future);
			return future;
		}
		return CompletableFuture.completedFuture(value);
	}

	public static ServerCapabilities defaultServerCapabilities() {
		ServerCapabilities capabilities = new ServerCapabilities();
		capabilities.setTextDocumentSync(TextDocumentSyncKind.Full);
		CompletionOptions completionProvider = new CompletionOptions(false, null);
		capabilities.setCompletionProvider(completionProvider);
		capabilities.setHoverProvider(true);
		capabilities.setDefinitionProvider(true);
		capabilities.setTypeDefinitionProvider(Boolean.TRUE);
		capabilities.setReferencesProvider(true);
		capabilities.setDocumentFormattingProvider(true);
		capabilities.setSelectionRangeProvider(true);
		var codeActionOptions = new CodeActionOptions();
		codeActionOptions.setResolveProvider(Boolean.TRUE);
		capabilities.setCodeActionProvider(codeActionOptions);
		capabilities.setCodeLensProvider(new CodeLensOptions(true));
		capabilities.setDocumentLinkProvider(new DocumentLinkOptions());
		capabilities.setSignatureHelpProvider(new SignatureHelpOptions());
		capabilities.setDocumentHighlightProvider(Boolean.TRUE);
		capabilities.setExecuteCommandProvider(new ExecuteCommandOptions(Collections.singletonList(SUPPORTED_COMMAND_ID)));
		capabilities.setColorProvider(Boolean.TRUE);
		capabilities.setDocumentSymbolProvider(Boolean.TRUE);
		capabilities.setLinkedEditingRangeProvider(new LinkedEditingRangeRegistrationOptions());
		capabilities.setTypeHierarchyProvider(new TypeHierarchyRegistrationOptions());
		capabilities.setFoldingRangeProvider(new FoldingRangeProviderOptions());
		capabilities.setDiagnosticProvider(new DiagnosticRegistrationOptions());
		capabilities.setInlineCompletionProvider(true);
		return capabilities;
	}

	@Override
	public CompletableFuture<InitializeResult> initialize(InitializeParams params) {
		initializeParams = params;
		notifications.add("initialize");
		return initializeGate.thenCompose(ignored -> buildMaybeDelayedFuture(initializeResult));
	}

	@Override
	public void initialized(InitializedParams params) {
		notifications.add("initialized");
	}

	/**
	 * Receives the answer to a {@code tsserver/request} which a test sent as the language server of Vue: the id of the
	 * request and the answer.
	 */
	/**
	 * Sets the components which the server answers to the request of the Angular Language Server.
	 */
	public void setAngularComponents(CompletableFuture<List<Location>> angularComponents) {
		this.angularComponents = angularComponents;
	}

	/**
	 * Returns the parameters of the requests for the components of a template received.
	 */
	public List<JsonObject> getAngularComponentRequests() {
		return angularComponentRequests;
	}

	@JsonRequest("angular/getComponentsWithTemplateFile")
	public CompletableFuture<List<Location>> angularGetComponentsWithTemplateFile(JsonObject params) {
		angularComponentRequests.add(params);
		return angularComponents;
	}

	@JsonNotification("tsserver/response")
	public void tsserverResponse(JsonElement params) {
		tsserverResponses.add(params.getAsJsonArray());
	}

	/**
	 * @return the answers to the {@code tsserver/request} notifications of this server which no test took yet, in order
	 */
	public LinkedBlockingQueue<JsonArray> getTsserverResponses() {
		return tsserverResponses;
	}

	@Override
	public void setTrace(SetTraceParams params) {
		notifications.add("$/setTrace " + params.getValue());
	}

	/**
	 * @return the params of the last initialize request this server received, and null before the first
	 */
	public InitializeParams getInitializeParams() {
		return initializeParams;
	}

	/**
	 * @return the initialize request, the initialized notification, the workspace configuration and folder
	 * notifications, the opened and changed documents and the hover requests this server received, in order
	 */
	public List<String> getNotifications() {
		return notifications;
	}

	void record(String notification) {
		notifications.add(notification);
	}

	/**
	 * Holds the replies to initialize requests until the returned future is completed, which the caller must do.
	 *
	 * @return the future that releases the held and later initialize replies when completed.
	 */
	public CompletableFuture<Void> holdInitialize() {
		CompletableFuture<Void> gate = new CompletableFuture<>();
		initializeGate = gate;
		return gate;
	}

	@Override
	public MockTextDocumentService getTextDocumentService() {
		return textDocumentService;
	}

	public void setTextDocumentService(MockTextDocumentService custom) {
		textDocumentService = custom;
	}

	@Override
	public MockWorkspaceService getWorkspaceService() {
		return workspaceService;
	}

	public void setWorkspaceService(MockWorkspaceService custom) {
		workspaceService = custom;
	}

	public void setCompletionList(CompletionList completionList) {
		this.textDocumentService.setMockCompletionList(completionList);
	}

	public void setCompletionItem(CompletionItem completionItem) {
		this.textDocumentService.setMockCompletionItem(completionItem);
	}

	public void setInlineCompletion(Either<List<InlineCompletionItem>, InlineCompletionList> inlineCompletion) {
		this.textDocumentService.setMockInlineCompletion(inlineCompletion);
	}

	public void setSemanticTokens(SemanticTokens semanticTokens) {
		this.textDocumentService.setSemanticTokens(semanticTokens);
	}

	public void setHover(Hover hover) {
		this.textDocumentService.setMockHover(hover);
	}

	public void setCodeLens(List<CodeLens> codeLens) {
		this.textDocumentService.setMockCodeLenses(codeLens);
	}

	public void setDefinition(List<? extends Location> definitionLocations){
		this.textDocumentService.setMockDefinitionLocations(definitionLocations);
	}

	public void setDidOpenCallback(CompletableFuture<DidOpenTextDocumentParams> didOpenExpectation) {
		this.textDocumentService.setDidOpenCallback(didOpenExpectation);
	}

	public List<DidChangeTextDocumentParams> getDidChangeEvents() {
		return this.textDocumentService.getDidChangeEvents();
	}

	public void setDidSaveCallback(CompletableFuture<DidSaveTextDocumentParams> didSaveExpectation) {
		this.textDocumentService.setDidSaveCallback(didSaveExpectation);
	}

	public void setDidCloseCallback(CompletableFuture<DidCloseTextDocumentParams> didCloseExpectation) {
		this.textDocumentService.setDidCloseCallback(didCloseExpectation);
	}

	public void setFormattingTextEdits(List<? extends TextEdit> formattingTextEdits) {
		this.textDocumentService.setMockFormattingTextEdits(formattingTextEdits);
	}

	public void setSelectionRanges(List<SelectionRange> selectionRanges) {
		this.textDocumentService.setMockSelectionRanges(selectionRanges);
	}

	public void setDocumentHighlights(Map<Position, List<? extends DocumentHighlight>> documentHighlights) {
		this.textDocumentService.setDocumentHighlights(documentHighlights);
	}

	public void setLinkedEditingRanges(LinkedEditingRanges linkedEditingRanges) {
		this.textDocumentService.setLinkedEditingRanges(linkedEditingRanges);
	}

	public void setCompletionTriggerChars(Set<String> chars) {
		if (chars != null) {
			initializeResult.getCapabilities().getCompletionProvider().setTriggerCharacters(new ArrayList<>(chars));
		}
	}

	public void setContextInformationTriggerChars(Set<String> chars) {
		if (chars != null) {
			initializeResult.getCapabilities().getSignatureHelpProvider().setTriggerCharacters(new ArrayList<>(chars));
		}
	}

	public void setWillSaveWaitUntil(List<TextEdit> edits) {
		TextDocumentSyncOptions textDocumentSyncOptions = new TextDocumentSyncOptions();
		textDocumentSyncOptions.setWillSaveWaitUntil(true);
		textDocumentSyncOptions.setSave(true);
		textDocumentSyncOptions.setChange(TextDocumentSyncKind.Full);
		initializeResult.getCapabilities().setTextDocumentSync(textDocumentSyncOptions);

		this.textDocumentService.setWillSaveWaitUntilCallback(edits);
	}

	public void setPrepareRenameProcessor(Function<PrepareRenameParams, Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> prepareRenameProcessor) {
		this.textDocumentService.setPrepareRenameProcessor(prepareRenameProcessor);
	}

	public void setRenameProcessor(Function<RenameParams, WorkspaceEdit> renameProcessor) {
		this.textDocumentService.setRenameProcessor(renameProcessor);
	}

	public InitializeResult getInitializeResult() {
		return initializeResult;
	}

	@Override
	public CompletableFuture<Object> shutdown() {
		this.started = false;
		var gate = shutdownGate;
		if (gate != null) {
			return gate.thenApply(unused -> Collections.emptySet());
		}
		return buildMaybeDelayedFuture(Collections.emptySet());
	}

	/**
	 * Answers shutdown only once the given gate completes, so that a test decides how long a shutdown takes.
	 *
	 * @param gate the gate.
	 */
	public void holdShutdown(CompletableFuture<Void> gate) {
		this.shutdownGate = gate;
	}

	@Override
	public void exit() {
	}

	public void setTimeToProceedQueries(long l) {
		this.delay = l;
	}

	public void setPublishDiagnostics(List<Diagnostic> diagnostics) {
		this.textDocumentService.setPublishDiagnostics(diagnostics);
	}

	public void setPullDiagnostics(DocumentDiagnosticReport pullDiagnostics) {
		this.textDocumentService.setPullDiagnostics(pullDiagnostics);
	}

	public void setCodeActions(List<Either<Command, CodeAction>> codeActions) {
		this.textDocumentService.setCodeActions(codeActions);
	}

	public void setResolvedCodeAction(CodeAction codeAction) {
		this.textDocumentService.setResolvedCodeAction(codeAction);
	}

	/**
	 * Holds the replies to textDocument/codeAction requests until the returned future is completed, which the caller
	 * must do.
	 *
	 * @return the future that releases the held and later textDocument/codeAction replies when completed.
	 */
	public CompletableFuture<Void> holdCodeActions() {
		return this.textDocumentService.holdCodeActions();
	}

	public void setSignatureHelp(SignatureHelp signatureHelp) {
		this.textDocumentService.setSignatureHelp(signatureHelp);
	}

	public void setDocumentLinks(List<DocumentLink> documentLinks) {
		this.textDocumentService.setMockDocumentLinks(documentLinks);
	}

	public void setTypeDefinitions(List<LocationLink> locations) {
		this.textDocumentService.setMockTypeDefinitions(locations);
	}

	public boolean isRunning() {
		return this.started;
	}

	public List<LanguageClient> getRemoteProxies() {
		return remoteProxies;
	}

	public void setDocumentSymbols(DocumentSymbol documentSymbol) {
		this.textDocumentService.setDocumentSymbols(Collections.singletonList(documentSymbol));
	}

	public void setDocumentSymbols(DocumentSymbol... documentSymbols) {
		this.textDocumentService.setDocumentSymbols(Arrays.asList(documentSymbols));
	}

	@Override
	public NotebookDocumentService getNotebookDocumentService() {
		return new NotebookDocumentService() {
			@Override
			public void didSave(DidSaveNotebookDocumentParams params) {
				notebookNotifications.add(params);
			}

			@Override
			public void didOpen(DidOpenNotebookDocumentParams params) {
				notebookNotifications.add(params);
			}

			@Override
			public void didClose(DidCloseNotebookDocumentParams params) {
				notebookNotifications.add(params);
			}

			@Override
			public void didChange(DidChangeNotebookDocumentParams params) {
				notebookNotifications.add(params);
			}
		};
	}

	public void setFoldingRanges(List<FoldingRange> foldingRanges) {
		this.textDocumentService.setFoldingRanges(foldingRanges);
	}

    public void setWillRename(WorkspaceEdit willRename) {
        this.workspaceService.setWillRename(willRename);
    }

	@Override
	public String toString() {
		return "MockLanguageServer [started=" + started + ", delay=" + delay + ", remoteProxies=" + remoteProxies.size()
				+ ", inFlight=" + inFlight.size() + "]";
	}

}
