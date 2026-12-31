/*******************************************************************************
 * Copyright (c) 2017, 2022 Rogue Wave Software Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Michał Niewrzał (Rogue Wave Software Inc.) - initial implementation
 *  Mickael Istria (Red Hat Inc.) - Support for delay and mock references
 *  Lucas Bullen (Red Hat Inc.) - Bug 508458 - Add support for codelens
 *  Pierre-Yves B. <pyvesdev@gmail.com> - Bug 525411 - [rename] input field should be filled with symbol to rename
 *  Rubén Porras Campo (Avaloq Evolution AG) - Add support for willSaveWaitUntil.
 *  Joao Dinis Ferreira (Avaloq Group AG) - Add support for position-dependent mock document highlights
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.mock;

import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.ResponseErrorException;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.jsonrpc.messages.ResponseError;
import org.eclipse.lsp4j.jsonrpc.messages.Either3;
import org.eclipse.lsp4j.services.LanguageClient;
import org.eclipse.lsp4j.services.TextDocumentService;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.net.URI;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * This class is a copy/paste from <a href="https://github.com/eclipse/lsp4e/blob/master/org.eclipse.lsp4e.tests.mock/src/org/eclipse/lsp4e/tests/mock/MockTextDocumentService.java">...</a>
 */
public class MockTextDocumentService implements TextDocumentService {

    private CompletionList mockCompletionList;
    private final List<CompletionParams> completionRequests = new CopyOnWriteArrayList<>();
    private CompletionItem mockCompletionItem;
    private Either<List<InlineCompletionItem>, InlineCompletionList> mockInlineCompletion;
    private Hover mockHover;
    private List<? extends Location> mockDefinitionLocations;
    private List<? extends LocationLink> mockTypeDefinitions;
    private List<? extends Location> mockImplementations;
    private final List<ImplementationParams> implementationRequests = new CopyOnWriteArrayList<>();
    private List<? extends TextEdit> mockFormattingTextEdits;
    // Counted by the threads which read the messages, and read by the tests while they wait for a request
    public final AtomicInteger onTypeFormattingRequests = new AtomicInteger();
    // Completes when the replies to textDocument/onTypeFormatting may be sent
    private volatile CompletableFuture<Void> onTypeFormattingGate = CompletableFuture.completedFuture(null);
    private SignatureHelp mockSignatureHelp;
    private List<CodeLens> mockCodeLenses;
    private List<DocumentLink> mockDocumentLinks;
    private Function<DocumentLink, CompletableFuture<DocumentLink>> documentLinkResolveProcessor;
    private final List<DocumentLink> documentLinkResolveRequests = new CopyOnWriteArrayList<>();
    private List<InlayHint> mockInlayHints;
    private Function<InlayHint, CompletableFuture<InlayHint>> inlayHintResolveProcessor;
    private final List<InlayHint> inlayHintResolveRequests = new CopyOnWriteArrayList<>();
    private Map<Position, List<? extends DocumentHighlight>> mockDocumentHighlights;
    private LinkedEditingRanges mockLinkedEditingRanges;
    private final List<LinkedEditingRangeParams> linkedEditingRangeRequests = new CopyOnWriteArrayList<>();
    private List<SelectionRange> mockSelectionRanges;

    private record DidOpenExpectation(CompletableFuture<DidOpenTextDocumentParams> future,
                                      Predicate<DidOpenTextDocumentParams> filter) {}

    // Set by the test thread and read by the thread that reads the messages, so the future and its filter
    // are published together
    private final AtomicReference<DidOpenExpectation> didOpenExpectation = new AtomicReference<>();

    /**
     * A didOpen or didClose this server read, with the full URI of its document.
     */
    public record OpenCloseNotification(boolean open, URI uri) {}

    private final List<OpenCloseNotification> openCloseNotifications = new CopyOnWriteArrayList<>();
    // Set by the test thread, taken by the thread of the language server
    private final AtomicReference<CompletableFuture<DidSaveTextDocumentParams>> didSaveCallback =
            new AtomicReference<>();
    private final AtomicReference<CompletableFuture<DidCloseTextDocumentParams>> didCloseCallback = new AtomicReference<>();
    private List<TextEdit> mockWillSaveWaitUntilTextEdits;
    private volatile CompletableFuture<Void> willSaveWaitUntilGate = CompletableFuture.completedFuture(null);
    private ConcurrentLinkedQueue<DidChangeTextDocumentParams> didChangeEvents = new ConcurrentLinkedQueue<>();

    private Function<?, ? extends CompletableFuture<?>> _futureFactory;
    // Each start of the language server connects its client here, and several can start at the same time
    private final List<LanguageClient> remoteProxies = new CopyOnWriteArrayList<>();
    private Location[] mockReferences = new Location[0];
    private final List<ReferenceParams> referenceRequests = new CopyOnWriteArrayList<>();
    private List<Diagnostic> publishDiagnostics;
    private DocumentDiagnosticReport pullDiagnostics;
    private List<Either<Command, CodeAction>> mockCodeActions;
    private CodeAction mockResolvedCodeAction;
    private final List<DocumentDiagnosticParams> diagnosticRequests = new CopyOnWriteArrayList<>();
    private List<ColorInformation> mockDocumentColors;
    private Function<PrepareRenameParams, Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> prepareRenameProcessor;
    private Function<RenameParams, WorkspaceEdit> renameProcessor;
    private List<DocumentSymbol> documentSymbols;
    private SemanticTokens mockSemanticTokens;

    /**
     * A textDocument/semanticTokens request this server read: its method, "full" or "range", its number, from 1 for the
     * first request, and its range, which a full request has not.
     */
    public record SemanticTokensRequest(String method, int number, Range range, String previousResultId) {

        public SemanticTokensRequest(String method, int number, Range range) {
            this(method, number, range, null);
        }
    }

    // The textDocument/semanticTokens requests this server read, in order
    private final List<SemanticTokensRequest> semanticTokensRequests = new CopyOnWriteArrayList<>();
    // Answers the textDocument/semanticTokens requests, instead of the mock semantic tokens, when set
    private volatile Function<SemanticTokensRequest, CompletableFuture<SemanticTokens>> semanticTokensProcessor;

    private volatile Function<SemanticTokensRequest, CompletableFuture<Either<SemanticTokens, SemanticTokensDelta>>> semanticTokensDeltaProcessor;
    private List<FoldingRange> foldingRanges;
    private List<InlineValue> mockInlineValues;
    private final List<InlineValueParams> inlineValueRequests = new CopyOnWriteArrayList<>();
    // Counted by the threads which read the messages, and read by the tests while they wait for a request
    public final AtomicInteger codeActionRequests = new AtomicInteger();
    public volatile CodeActionParams lastCodeActionParams;
    // Counted by the threads which read the messages, as codeActionRequests
    public final AtomicInteger resolveCodeActionRequests = new AtomicInteger();
    // The code actions of the codeAction/resolve requests, in the order received
    public final List<CodeAction> codeActionsToResolve = new CopyOnWriteArrayList<>();
    // Completes when the replies to textDocument/codeAction may be sent
    private volatile CompletableFuture<Void> codeActionGate = CompletableFuture.completedFuture(null);
    // The errors which the next textDocument/codeAction requests are answered with, one for each, in order
    private final Queue<ResponseError> codeActionErrors = new ConcurrentLinkedQueue<>();
    private Function<CompletionItem, CompletableFuture<CompletionItem>> resolveCompletionItemProcessor;
    private volatile Function<CodeAction, CompletableFuture<CodeAction>> resolveCodeActionProcessor;

    public <U> MockTextDocumentService(Function<U, CompletableFuture<U>> futureFactory) {
        this._futureFactory = futureFactory;
        // Some default values for mocks, can be overridden
        CompletionItem item = new CompletionItem();
        item.setLabel("Mock completion item");
        mockCompletionList = new CompletionList(false, Collections.singletonList(item));
        mockCompletionItem = null;
        mockHover = new Hover(Collections.singletonList(Either.forLeft("Mock hover")), null);
        this.documentSymbols = Collections.emptyList();
    }

    @SuppressWarnings("unchecked")
    private <U> CompletableFuture<U> futureFactory(U value) {
        return ((Function<U, CompletableFuture<U>>) this._futureFactory).apply(value);
    }

    @Override
    public CompletableFuture<Either<List<CompletionItem>, CompletionList>> completion(CompletionParams position) {
        completionRequests.add(position);
        return futureFactory(Either.forRight(mockCompletionList));
    }

    @Override
    public CompletableFuture<Either<List<InlineCompletionItem>, InlineCompletionList>> inlineCompletion(InlineCompletionParams params) {
        return futureFactory(mockInlineCompletion);
    }

    @Override
    public CompletableFuture<CompletionItem> resolveCompletionItem(CompletionItem unresolved) {
        if (resolveCompletionItemProcessor != null) {
            return resolveCompletionItemProcessor.apply(unresolved);
        }
        return CompletableFuture.completedFuture(mockCompletionItem);
    }

    @Override
    public CompletableFuture<Hover> hover(HoverParams position) {
        MockLanguageServer.INSTANCE.record("hover");
        return CompletableFuture.completedFuture(mockHover);
    }

    @Override
    public CompletableFuture<SignatureHelp> signatureHelp(SignatureHelpParams position) {
        return CompletableFuture.completedFuture(mockSignatureHelp);
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> definition(
            DefinitionParams position) {
        return CompletableFuture.completedFuture(Either.forLeft(mockDefinitionLocations));
    }

    @Override
    public CompletableFuture<List<? extends Location>> references(ReferenceParams params) {
        referenceRequests.add(params);
        return futureFactory(Arrays.asList(this.mockReferences));
    }

    @Override
    public CompletableFuture<List<? extends DocumentHighlight>> documentHighlight(DocumentHighlightParams params) {
        return CompletableFuture.completedFuture((mockDocumentHighlights != null) //
                ? mockDocumentHighlights.getOrDefault(params.getPosition(), Collections.emptyList())
                : null);
    }

    @Override
    public CompletableFuture<LinkedEditingRanges> linkedEditingRange(LinkedEditingRangeParams params) {
        linkedEditingRangeRequests.add(params);
        return CompletableFuture.completedFuture(mockLinkedEditingRanges);
    }

    /**
     * @return the textDocument/linkedEditingRange requests received since the last reset, in order
     */
    public List<LinkedEditingRangeParams> getLinkedEditingRangeRequests() {
        return linkedEditingRangeRequests;
    }

    @Override
    public CompletableFuture<List<Either<SymbolInformation, DocumentSymbol>>> documentSymbol(
            DocumentSymbolParams params) {
        return CompletableFuture.completedFuture(documentSymbols.stream()
                .map(symbol -> {
                    Either<SymbolInformation, DocumentSymbol> res = Either.forRight(symbol);
                    return res;
                }).toList());
    }

    @Override
    public CompletableFuture<List<DocumentLink>> documentLink(DocumentLinkParams params) {
        return CompletableFuture.completedFuture(mockDocumentLinks);
    }

    @Override
    public CompletableFuture<DocumentLink> documentLinkResolve(DocumentLink params) {
        documentLinkResolveRequests.add(params);
        if (documentLinkResolveProcessor != null) {
            return documentLinkResolveProcessor.apply(params);
        }
        return CompletableFuture.completedFuture(params);
    }

    @Override
    public CompletableFuture<List<InlayHint>> inlayHint(InlayHintParams params) {
        return CompletableFuture.completedFuture(mockInlayHints);
    }

    @Override
    public CompletableFuture<InlayHint> resolveInlayHint(InlayHint unresolved) {
        inlayHintResolveRequests.add(unresolved);
        if (inlayHintResolveProcessor != null) {
            return inlayHintResolveProcessor.apply(unresolved);
        }
        return CompletableFuture.completedFuture(unresolved);
    }

    @Override
    public CompletableFuture<List<Either<Command, CodeAction>>> codeAction(CodeActionParams params) {
        codeActionRequests.incrementAndGet();
        lastCodeActionParams = params;
        var error = codeActionErrors.poll();
        if (error != null) {
            // Held as the replies with code actions are, by holdCodeActions()
            return codeActionGate.thenCompose(ignored -> CompletableFuture.failedFuture(new ResponseErrorException(error)));
        }
        // Filter code actions by using params.getContext().getOnly()
        var only = (params.getContext() != null && params.getContext().getOnly() != null && !params.getContext().getOnly().isEmpty()) ?
                params.getContext().getOnly() : null;
        var filteredCodeActions = mockCodeActions;
        if (only != null) {
            filteredCodeActions = mockCodeActions
                    .stream()
                    .filter(ca -> {
                        if (ca.isLeft()) {
                            return true;
                        }
                        var codeAction = ca.getRight();
                        for (var kind : only) {
                            if (Objects.equals(kind, codeAction.getKind())) {
                                return true;
                            }
                        }
                        return false;
                    })
                    .toList();
        }
        var codeActions = filteredCodeActions;
        return codeActionGate.thenCompose(ignored -> futureFactory(codeActions));
    }

    /**
     * Holds the replies to textDocument/codeAction requests until the returned future is completed, which the caller
     * must do.
     *
     * @return the future that releases the held and later textDocument/codeAction replies when completed.
     */
    public CompletableFuture<Void> holdCodeActions() {
        CompletableFuture<Void> gate = new CompletableFuture<>();
        codeActionGate = gate;
        return gate;
    }

    /**
     * Answers the next textDocument/codeAction requests with the given errors, one for each, in the given order, and
     * the requests after them with the code actions.
     */
    public void answerCodeActionsWith(ResponseError... errors) {
        codeActionErrors.addAll(List.of(errors));
    }

    @Override
    public CompletableFuture<List<? extends CodeLens>> codeLens(CodeLensParams params) {
        if (mockCodeLenses != null) {
            return CompletableFuture.completedFuture(mockCodeLenses);
        }
        File file = new File(URI.create(params.getTextDocument().getUri()));
        if (file.exists() && file.length() > 100) {
            return CompletableFuture.completedFuture(Collections.singletonList(new CodeLens(
                    new Range(new Position(1, 0), new Position(1, 1)), new Command("Hi, I'm a CodeLens", "mock.command"), null)));
        }
        return CompletableFuture.completedFuture(Collections.emptyList());
    }

    @Override
    public CompletableFuture<CodeLens> resolveCodeLens(CodeLens unresolved) {
        return CompletableFuture.completedFuture(null);
    }

    @Override
    public CompletableFuture<List<? extends TextEdit>> formatting(DocumentFormattingParams params) {
        return CompletableFuture.completedFuture(mockFormattingTextEdits);
    }

    @Override
    public CompletableFuture<List<? extends TextEdit>> rangeFormatting(DocumentRangeFormattingParams params) {
        return CompletableFuture.completedFuture(mockFormattingTextEdits);
    }

    @Override
    public CompletableFuture<List<? extends TextEdit>> onTypeFormatting(DocumentOnTypeFormattingParams params) {
        onTypeFormattingRequests.incrementAndGet();
        List<? extends TextEdit> textEdits = mockFormattingTextEdits;
        return onTypeFormattingGate.thenApply(ignored -> textEdits);
    }

    /**
     * Holds the replies to textDocument/onTypeFormatting requests until the returned future is completed, which the
     * caller must do.
     *
     * @return the future that releases the held and later textDocument/onTypeFormatting replies when completed.
     */
    public CompletableFuture<Void> holdOnTypeFormatting() {
        CompletableFuture<Void> gate = new CompletableFuture<>();
        onTypeFormattingGate = gate;
        return gate;
    }

    @Override
    public CompletableFuture<WorkspaceEdit> rename(RenameParams params) {
        return CompletableFuture.supplyAsync(() -> renameProcessor.apply(params));
    }

    @Override
    public CompletableFuture<Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> prepareRename(
            PrepareRenameParams params) {
        return CompletableFuture.supplyAsync(() -> this.prepareRenameProcessor.apply(params));
    }

    @Override
    public void didOpen(DidOpenTextDocumentParams params) {
        String opened = params.getTextDocument().getUri();
        MockLanguageServer.INSTANCE.record("didOpen:" + opened.substring(opened.lastIndexOf('/') + 1));
        // Read before the notification is recorded: a test that sees it recorded and then sets a callback must not have
        // that callback completed by this notification. The callback is still completed after the record.
        var expectation = didOpenExpectation.get();
        openCloseNotifications.add(new OpenCloseNotification(true, URI.create(opened)));
        if (expectation != null && expectation.filter().test(params)
                && didOpenExpectation.compareAndSet(expectation, null)) {
            expectation.future().complete(params);
        }
        String uri = params.getTextDocument().getUri();
        if (this.publishDiagnostics != null && !this.publishDiagnostics.isEmpty()) {
            publishDiagnostics(new PublishDiagnosticsParams(uri, this.publishDiagnostics));
        }
    }

    public void publishDiagnostics(@NotNull PublishDiagnosticsParams params) {
        // we're not sure which remote proxy to use, but we know we should only use one
        // per didOpen
        // for proper LS interaction; so a strategy is to use the first one and rotate
        // the others
        // for further executions
        synchronized (this.remoteProxies) {
            // and we synchronize to avoid concurrent read/write on the list
            this.remoteProxies.get(0).publishDiagnostics(params);
            Collections.rotate(this.remoteProxies, 1);
        }
    }

    @Override
    public void didChange(DidChangeTextDocumentParams params) {
        this.didChangeEvents.add(params);
        MockLanguageServer.INSTANCE.record("didChange");
    }

    @Override
    public void didClose(DidCloseTextDocumentParams params) {
        // Read before the notification is recorded, as in didOpen
        var callback = didCloseCallback.get();
        openCloseNotifications.add(new OpenCloseNotification(false, URI.create(params.getTextDocument().getUri())));
        // A callback that the test set meanwhile is kept for the next didClose
        if (callback != null && didCloseCallback.compareAndSet(callback, null)) {
            callback.complete(params);
        }
    }

    @Override
    public void didSave(DidSaveTextDocumentParams params) {
        MockLanguageServer.INSTANCE.record("didSave");
        // Taken before it completes: a callback that the test sets then is kept for the next didSave
        var callback = didSaveCallback.getAndSet(null);
        if (callback != null) {
            callback.complete(params);
        }
    }

    @Override
    public void willSave(WillSaveTextDocumentParams params) {
        MockLanguageServer.INSTANCE.record("willSave:" + params.getReason());
    }

    @Override
    public CompletableFuture<List<TextEdit>> willSaveWaitUntil(WillSaveTextDocumentParams params) {
        MockLanguageServer.INSTANCE.record("willSaveWaitUntil");
        List<TextEdit> edits = mockWillSaveWaitUntilTextEdits != null ? mockWillSaveWaitUntilTextEdits : List.of();
        return willSaveWaitUntilGate.thenApply(ignored -> edits);
    }

    /**
     * Holds the replies to willSaveWaitUntil requests until the returned future is completed, which the caller must do.
     *
     * @return the future that releases the held and later willSaveWaitUntil replies when completed.
     */
    public CompletableFuture<Void> holdWillSaveWaitUntil() {
        CompletableFuture<Void> gate = new CompletableFuture<>();
        willSaveWaitUntilGate = gate;
        return gate;
    }

    @Override
    public CompletableFuture<List<ColorInformation>> documentColor(DocumentColorParams params) {
        return CompletableFuture.completedFuture(this.mockDocumentColors);
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> typeDefinition(
            TypeDefinitionParams position) {
        return CompletableFuture.completedFuture(Either.forRight(this.mockTypeDefinitions));
    }

    @Override
    public CompletableFuture<Either<List<? extends Location>, List<? extends LocationLink>>> implementation(
            ImplementationParams params) {
        implementationRequests.add(params);
        return CompletableFuture.completedFuture(Either.forLeft(this.mockImplementations));
    }

    @Override
    public CompletableFuture<CodeAction> resolveCodeAction(CodeAction unresolved) {
        resolveCodeActionRequests.incrementAndGet();
        codeActionsToResolve.add(unresolved);
        var processor = resolveCodeActionProcessor;
        return processor != null ? processor.apply(unresolved)
                : CompletableFuture.completedFuture(mockResolvedCodeAction);
    }

    public void setMockCompletionList(CompletionList completionList) {
        this.mockCompletionList = completionList;
    }

    /**
     * @return the textDocument/completion requests received since the last reset, in order
     */
    public List<CompletionParams> getCompletionRequests() {
        return completionRequests;
    }

    public void setMockInlineCompletion(Either<List<InlineCompletionItem>, InlineCompletionList> inlineCompletion) {
        this.mockInlineCompletion = inlineCompletion;
    }

    public void setMockCompletionItem(CompletionItem mockCompletionItem) {
        this.mockCompletionItem = mockCompletionItem;
    }

    public void setDidOpenCallback(CompletableFuture<DidOpenTextDocumentParams> didOpenExpectation) {
        setDidOpenCallback(didOpenExpectation, params -> true);
    }

    /**
     * Completes the given future with the next didOpen that the filter accepts. A didOpen it rejects leaves the
     * future pending.
     */
    public void setDidOpenCallback(CompletableFuture<DidOpenTextDocumentParams> didOpenExpectation,
                                   Predicate<DidOpenTextDocumentParams> filter) {
        this.didOpenExpectation.set(new DidOpenExpectation(didOpenExpectation, filter));
    }

    /**
     * @return the didOpen and didClose notifications this server read, in the order it read them, which is the
     * order they were sent in. Each is recorded before the callback it completes.
     */
    public List<OpenCloseNotification> getOpenCloseNotifications() {
        return openCloseNotifications;
    }

    public List<DidChangeTextDocumentParams> getDidChangeEvents() {
        return new ArrayList<>(this.didChangeEvents);
    }

    public void setDidSaveCallback(CompletableFuture<DidSaveTextDocumentParams> didSaveExpectation) {
        this.didSaveCallback.set(didSaveExpectation);
    }

    public void setDidCloseCallback(CompletableFuture<DidCloseTextDocumentParams> didCloseExpectation) {
        this.didCloseCallback.set(didCloseExpectation);
    }

    public void setMockHover(Hover hover) {
        this.mockHover = hover;
    }

    public void setMockCodeLenses(List<CodeLens> codeLenses) {
        this.mockCodeLenses = codeLenses;
    }

    public void setMockDefinitionLocations(List<? extends Location> definitionLocations) {
        this.mockDefinitionLocations = definitionLocations;
    }

    public void setMockReferences(Location... locations) {
        this.mockReferences = locations;
    }

    /**
     * @return the textDocument/references requests received since the last reset, in order
     */
    public List<ReferenceParams> getReferenceRequests() {
        return referenceRequests;
    }

    public void setMockFormattingTextEdits(List<? extends TextEdit> formattingTextEdits) {
        this.mockFormattingTextEdits = formattingTextEdits;
    }

    public void setMockDocumentLinks(List<DocumentLink> documentLinks) {
        this.mockDocumentLinks = documentLinks;
    }

    public void setDocumentLinkResolveProcessor(Function<DocumentLink, CompletableFuture<DocumentLink>> documentLinkResolveProcessor) {
        this.documentLinkResolveProcessor = documentLinkResolveProcessor;
    }

    /**
     * @return the documentLink/resolve requests received since the last reset, in order
     */
    public List<DocumentLink> getDocumentLinkResolveRequests() {
        return documentLinkResolveRequests;
    }

    public void setMockInlayHints(List<InlayHint> inlayHints) {
        this.mockInlayHints = inlayHints;
    }

    public void setInlayHintResolveProcessor(Function<InlayHint, CompletableFuture<InlayHint>> inlayHintResolveProcessor) {
        this.inlayHintResolveProcessor = inlayHintResolveProcessor;
    }

    /**
     * @return the inlayHint/resolve requests received since the last reset, in order
     */
    public List<InlayHint> getInlayHintResolveRequests() {
        return inlayHintResolveRequests;
    }

    public void reset() {
        this.mockCompletionList = new CompletionList();
        this.completionRequests.clear();
        this.mockCompletionItem = null;
        this.mockDefinitionLocations = Collections.emptyList();
        this.mockTypeDefinitions = Collections.emptyList();
        this.mockImplementations = Collections.emptyList();
        this.implementationRequests.clear();
        this.mockHover = null;
        this.mockCodeLenses = null;
        this.mockReferences = null;
        this.referenceRequests.clear();
        synchronized (this.remoteProxies) {
            this.remoteProxies.clear();
        }
        this.mockCodeActions = new ArrayList<>();
        this.mockResolvedCodeAction = new CodeAction();
        this.diagnosticRequests.clear();
        this.mockInlineValues = null;
        this.inlineValueRequests.clear();
        this.mockLinkedEditingRanges = null;
        this.linkedEditingRangeRequests.clear();
        this.renameProcessor = null;
        this.prepareRenameProcessor = null;
        this.documentSymbols = Collections.emptyList();
        this.foldingRanges = new ArrayList<>();
        this.codeActionRequests.set(0);
        this.resolveCodeActionRequests.set(0);
        this.codeActionsToResolve.clear();
        this.resolveCodeActionProcessor = null;
        this.lastCodeActionParams = null;
        this.codeActionGate = CompletableFuture.completedFuture(null);
        this.codeActionErrors.clear();
        this.semanticTokensRequests.clear();
        this.semanticTokensProcessor = null;
        this.semanticTokensDeltaProcessor = null;
        this.onTypeFormattingRequests.set(0);
        this.onTypeFormattingGate = CompletableFuture.completedFuture(null);
        this.resolveCompletionItemProcessor = null;
        this.documentLinkResolveProcessor = null;
        this.documentLinkResolveRequests.clear();
        this.mockInlayHints = null;
        this.inlayHintResolveProcessor = null;
        this.inlayHintResolveRequests.clear();
    }

    /** Answers the next codeAction/resolve requests with the given function, or null for the mock code action. */
    public void setResolveCodeActionProcessor(@Nullable Function<CodeAction, CompletableFuture<CodeAction>> processor) {
        this.resolveCodeActionProcessor = processor;
    }

    public void setResolveCompletionItemProcessor(Function<CompletionItem, CompletableFuture<CompletionItem>> resolveCompletionItemProcessor) {
        this.resolveCompletionItemProcessor = resolveCompletionItemProcessor;
    }

    public void setPublishDiagnostics(List<Diagnostic> publishDiagnostics) {
        this.publishDiagnostics = publishDiagnostics;
    }

    /**
     * @return the textDocument/diagnostic requests received since the last reset, in order
     */
    public List<DocumentDiagnosticParams> getDiagnosticRequests() {
        return diagnosticRequests;
    }

    public void setPullDiagnostics(DocumentDiagnosticReport pullDiagnostics) {
        this.pullDiagnostics = pullDiagnostics;
    }

    public void addRemoteProxy(LanguageClient remoteProxy) {
        this.remoteProxies.add(remoteProxy);
    }

    public void setCodeActions(List<Either<Command, CodeAction>> codeActions) {
        this.mockCodeActions = codeActions;
    }

    public void setResolvedCodeAction(CodeAction resolvedCodeAction) {
        this.mockResolvedCodeAction = resolvedCodeAction;
    }

    public void setSignatureHelp(SignatureHelp signatureHelp) {
        this.mockSignatureHelp = signatureHelp;
    }

    public void setDocumentHighlights(Map<Position, List<? extends DocumentHighlight>> documentHighlights) {
        this.mockDocumentHighlights = documentHighlights;
    }

    public void setLinkedEditingRanges(LinkedEditingRanges linkedEditingRanges) {
        this.mockLinkedEditingRanges = linkedEditingRanges;
    }

    public void setDocumentColors(List<ColorInformation> colors) {
        this.mockDocumentColors = colors;
    }

    public void setPrepareRenameProcessor(Function<PrepareRenameParams, Either3<Range, PrepareRenameResult, PrepareRenameDefaultBehavior>> prepareRenameProcessor) {
        this.prepareRenameProcessor = prepareRenameProcessor;
    }

    public void setRenameProcessor(Function<RenameParams, WorkspaceEdit> renameProcessor) {
        this.renameProcessor = renameProcessor;
    }

    public void setMockTypeDefinitions(List<? extends LocationLink> mockTypeDefinitions) {
        this.mockTypeDefinitions = mockTypeDefinitions;
    }

    public void setMockImplementations(List<? extends Location> mockImplementations) {
        this.mockImplementations = mockImplementations;
    }

    /**
     * @return the textDocument/implementation requests received since the last reset, in order
     */
    public List<ImplementationParams> getImplementationRequests() {
        return implementationRequests;
    }

    public void setDocumentSymbols(List<DocumentSymbol> symbols) {
        this.documentSymbols = symbols;
    }

    public void setWillSaveWaitUntilCallback(List<TextEdit> textEdits) {
        this.mockWillSaveWaitUntilTextEdits = textEdits;
    }

    public void setMockSelectionRanges(List<SelectionRange> mockSelectionRanges) {
        this.mockSelectionRanges = mockSelectionRanges;
    }

    @Override
    public CompletableFuture<List<SelectionRange>> selectionRange(SelectionRangeParams params) {
        // Find the mock selection ranges that apply to the specified position. This allows us to have a single mock
        // response that covers multiple positions that might be queried during a given test.
        List<SelectionRange> applicableMockSelectionRanges = mockSelectionRanges
                .stream()
                .filter(selectionRange -> {
                    Position startPosition = selectionRange.getRange().getStart();
                    Position endPosition = selectionRange.getRange().getEnd();
                    for (Position currentPosition : params.getPositions()) {
                        if (((startPosition.getLine() < currentPosition.getLine()) ||
                                ((startPosition.getLine() == currentPosition.getLine()) &&
                                        (startPosition.getCharacter() <= currentPosition.getCharacter()))) &&
                                ((endPosition.getLine() > currentPosition.getLine()) ||
                                        ((endPosition.getLine() == currentPosition.getLine()) &&
                                                (endPosition.getCharacter() >= currentPosition.getCharacter())))) {
                            return true;
                        }
                    }
                    return false;
                })
                .toList();
        return CompletableFuture.completedFuture(applicableMockSelectionRanges);
    }

    public void setSemanticTokens(final SemanticTokens semanticTokens) {
        this.mockSemanticTokens = semanticTokens;
    }

    /**
     * Answers the textDocument/semanticTokens requests with the given processor, instead of the mock semantic tokens, so
     * that a test can delay, fail, cancel or change the answer of each request.
     *
     * @param semanticTokensProcessor the processor, which gets the request and gives its answer.
     */
    public void setSemanticTokensProcessor(Function<SemanticTokensRequest, CompletableFuture<SemanticTokens>> semanticTokensProcessor) {
        this.semanticTokensProcessor = semanticTokensProcessor;
    }

    /**
     * Answers the textDocument/semanticTokens/full/delta requests with the given processor. Without it, they are
     * answered with full semantic tokens, as the full requests are.
     *
     * @param semanticTokensDeltaProcessor the processor, which gets the request and gives its answer.
     */
    public void setSemanticTokensDeltaProcessor(Function<SemanticTokensRequest, CompletableFuture<Either<SemanticTokens, SemanticTokensDelta>>> semanticTokensDeltaProcessor) {
        this.semanticTokensDeltaProcessor = semanticTokensDeltaProcessor;
    }

    /**
     * @return the textDocument/semanticTokens requests this server read, in order
     */
    public List<SemanticTokensRequest> getSemanticTokensRequests() {
        return semanticTokensRequests;
    }

    @Override
    public CompletableFuture<SemanticTokens> semanticTokensFull(SemanticTokensParams params) {
        return answerSemanticTokens("full", null);
    }

    @Override
    public CompletableFuture<SemanticTokens> semanticTokensRange(SemanticTokensRangeParams params) {
        return answerSemanticTokens("range", params.getRange());
    }

    @Override
    public synchronized CompletableFuture<Either<SemanticTokens, SemanticTokensDelta>> semanticTokensFullDelta(SemanticTokensDeltaParams params) {
        var request = new SemanticTokensRequest("delta", semanticTokensRequests.size() + 1, null, params.getPreviousResultId());
        semanticTokensRequests.add(request);
        var deltaProcessor = this.semanticTokensDeltaProcessor;
        if (deltaProcessor != null) {
            return deltaProcessor.apply(request);
        }
        return answerSemanticTokens(request).thenApply(Either::forLeft);
    }

    private synchronized CompletableFuture<SemanticTokens> answerSemanticTokens(String method, Range range) {
        var request = new SemanticTokensRequest(method, semanticTokensRequests.size() + 1, range);
        semanticTokensRequests.add(request);
        return answerSemanticTokens(request);
    }

    private CompletableFuture<SemanticTokens> answerSemanticTokens(SemanticTokensRequest request) {
        var processor = this.semanticTokensProcessor;
        return processor != null ? processor.apply(request) : CompletableFuture.completedFuture(this.mockSemanticTokens);
    }

    @Override
    public CompletableFuture<DocumentDiagnosticReport> diagnostic(DocumentDiagnosticParams params) {
        diagnosticRequests.add(params);
        return CompletableFuture.completedFuture(this.pullDiagnostics);
    }

    private static final Range DUMMY_RANGE = new Range(new Position(0, 0), new Position(0, 0));

    @Override
    public CompletableFuture<List<CallHierarchyItem>> prepareCallHierarchy(CallHierarchyPrepareParams params) {
        return CompletableFuture.completedFuture(List.of(new CallHierarchyItem("a", SymbolKind.Function, params.getTextDocument().getUri(), DUMMY_RANGE, DUMMY_RANGE)));
    }

    @Override
    public CompletableFuture<List<TypeHierarchyItem>> prepareTypeHierarchy(TypeHierarchyPrepareParams params) {
        return CompletableFuture.completedFuture(List.of(new TypeHierarchyItem("a", SymbolKind.Class, params.getTextDocument().getUri(), DUMMY_RANGE, DUMMY_RANGE, null)));
    }

    @Override
    public CompletableFuture<List<TypeHierarchyItem>> typeHierarchySubtypes(TypeHierarchySubtypesParams params) {
        return CompletableFuture.completedFuture(List.of(
                new TypeHierarchyItem(params.getItem().getName() + "a", SymbolKind.Class, params.getItem().getUri() + "/a", DUMMY_RANGE, DUMMY_RANGE, null),
                new TypeHierarchyItem(params.getItem().getName() + "b", SymbolKind.Class, params.getItem().getUri() + "/b", DUMMY_RANGE, DUMMY_RANGE, null)
        ));
    }

    @Override
    public CompletableFuture<List<TypeHierarchyItem>> typeHierarchySupertypes(TypeHierarchySupertypesParams params) {
        return CompletableFuture.completedFuture(List.of(
                new TypeHierarchyItem("X" + params.getItem().getName(), SymbolKind.Class, params.getItem().getUri() + "/X", DUMMY_RANGE, DUMMY_RANGE, null),
                new TypeHierarchyItem("Y" + params.getItem().getName(), SymbolKind.Class, params.getItem().getUri() + "/Y", DUMMY_RANGE, DUMMY_RANGE, null)
        ));
    }

    public void setFoldingRanges(List<FoldingRange> foldingRanges) {
        this.foldingRanges = foldingRanges;
    }

    @Override
    public CompletableFuture<List<FoldingRange>> foldingRange(FoldingRangeRequestParams params) {
        return CompletableFuture.completedFuture(this.foldingRanges);
    }

    public void setMockInlineValues(List<InlineValue> inlineValues) {
        this.mockInlineValues = inlineValues;
    }

    public List<InlineValueParams> getInlineValueRequests() {
        return inlineValueRequests;
    }

    @Override
    public CompletableFuture<List<InlineValue>> inlineValue(InlineValueParams params) {
        inlineValueRequests.add(params);
        return CompletableFuture.completedFuture(this.mockInlineValues);
    }

}
