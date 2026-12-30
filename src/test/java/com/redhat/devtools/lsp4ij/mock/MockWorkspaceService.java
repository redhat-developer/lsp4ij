/*******************************************************************************
 * Copyright (c) 2016 Rogue Wave Software Inc. and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Michał Niewrzał (Rogue Wave Software Inc.) - initial implementation
 *  Max Bureck (Fraunhofer FOKUS) - Added ability to check for executed command
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.mock;

import org.eclipse.lsp4j.*;
import org.eclipse.lsp4j.jsonrpc.messages.Either;
import org.eclipse.lsp4j.services.WorkspaceService;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * This class is a copy/paste from <a href="https://github.com/eclipse/lsp4e/blob/master/org.eclipse.lsp4e.tests.mock/src/org/eclipse/lsp4e/tests/mock/MockWorkspaceService.java">...</a>
 */
public class MockWorkspaceService implements WorkspaceService {

	private Function<?, ?> _futureFactory;
	private CompletableFuture<ExecuteCommandParams> executedCommand = new CompletableFuture<>();
	// Added on the thread of LSP4J which reads the notification, while a test reads them on the EDT
	private final List<DidChangeWorkspaceFoldersParams> workspaceFoldersEvents = new CopyOnWriteArrayList<>();
	private final List<FileEvent> watchedFileEvents = new CopyOnWriteArrayList<>();
	private volatile Consumer<List<FileEvent>> watchedFilesHandler = events -> {
	};
	private final List<DidChangeConfigurationParams> configurationChanges = new CopyOnWriteArrayList<>();
    private WorkspaceEdit willRename;
    private WorkspaceEdit willCreate;
    private WorkspaceEdit willDelete;
    private long willCreateDelayMs;
    private long willDeleteDelayMs;
    private long willRenameDelayMs;
    private volatile CompletableFuture<RenameFilesParams> didRenameCallback;
    private volatile CompletableFuture<RenameFilesParams> willRenameCallback;
    private final List<RenameFilesParams> willRenameRequests = new CopyOnWriteArrayList<>();
    private final List<CreateFilesParams> willCreateRequests = new CopyOnWriteArrayList<>();
    private final List<CreateFilesParams> didCreateNotifications = new CopyOnWriteArrayList<>();
    private final List<RenameFilesParams> didRenameNotifications = new CopyOnWriteArrayList<>();
    private final List<DeleteFilesParams> didDeleteNotifications = new CopyOnWriteArrayList<>();
    private final Map<String, String> documentContents = new ConcurrentHashMap<>();
    private Function<WorkspaceDiagnosticParams, CompletableFuture<WorkspaceDiagnosticReport>> diagnosticHandler;
    private Function<WorkspaceSymbol, CompletableFuture<WorkspaceSymbol>> workspaceSymbolResolveProcessor;
    private final List<WorkspaceSymbol> workspaceSymbolResolveRequests = new CopyOnWriteArrayList<>();
    private volatile Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>> workspaceSymbols;
    private final List<String> workspaceSymbolQueries = new CopyOnWriteArrayList<>();

    /**
     * Sets the answer of this server to workspace/symbol, for any query.
     *
     * @param symbols the symbols of the answer.
     */
    public void setWorkspaceSymbols(Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>> symbols) {
        this.workspaceSymbols = symbols;
    }

    /**
     * @return the queries of the workspace/symbol requests this server received, in order
     */
    public List<String> getWorkspaceSymbolQueries() {
        return workspaceSymbolQueries;
    }

    public void setWorkspaceSymbolResolveProcessor(Function<WorkspaceSymbol, CompletableFuture<WorkspaceSymbol>> processor) {
        this.workspaceSymbolResolveProcessor = processor;
    }

    /**
     * @return the workspaceSymbol/resolve requests this server received, in order
     */
    public List<WorkspaceSymbol> getWorkspaceSymbolResolveRequests() {
        return workspaceSymbolResolveRequests;
    }

    @Override
    public CompletableFuture<WorkspaceSymbol> resolveWorkspaceSymbol(WorkspaceSymbol workspaceSymbol) {
        workspaceSymbolResolveRequests.add(workspaceSymbol);
        var processor = workspaceSymbolResolveProcessor;
        return processor != null ? processor.apply(workspaceSymbol) : CompletableFuture.completedFuture(workspaceSymbol);
    }

    public void setDiagnosticHandler(Function<WorkspaceDiagnosticParams, CompletableFuture<WorkspaceDiagnosticReport>> handler) {
        this.diagnosticHandler = handler;
    }

    @Override
    public CompletableFuture<WorkspaceDiagnosticReport> diagnostic(WorkspaceDiagnosticParams params) {
        return diagnosticHandler.apply(params);
    }


	public <U> MockWorkspaceService(Function<U, CompletableFuture<U>> futureFactory) {
		this._futureFactory = futureFactory;
	}

    public void setDidRenameCallback(CompletableFuture<RenameFilesParams> callback) {
        didRenameCallback = callback;
    }

    public void setWillRenameCallback(CompletableFuture<RenameFilesParams> callback) {
        willRenameCallback = callback;
    }

    /**
     * @return the workspace/willRenameFiles requests this server received, in order
     */
    public List<RenameFilesParams> getWillRenameRequests() {
        return willRenameRequests;
    }

    /**
     * @return the workspace/willCreateFiles requests this server received, in order
     */
    public List<CreateFilesParams> getWillCreateRequests() {
        return willCreateRequests;
    }

    /**
     * @return the workspace/didCreateFiles notifications this server received, in order
     */
    public List<CreateFilesParams> getDidCreateNotifications() {
        return didCreateNotifications;
    }

    /**
     * @return the workspace/didRenameFiles notifications this server received, in order
     */
    public List<RenameFilesParams> getDidRenameNotifications() {
        return didRenameNotifications;
    }

    /**
     * @return the workspace/didDeleteFiles notifications this server received, in order
     */
    public List<DeleteFilesParams> getDidDeleteNotifications() {
        return didDeleteNotifications;
    }

    @Override
    public void didCreateFiles(CreateFilesParams params) {
        didCreateNotifications.add(params);
    }

    @Override
    public void didDeleteFiles(DeleteFilesParams params) {
        didDeleteNotifications.add(params);
    }

    @Override
    public void didRenameFiles(RenameFilesParams params) {
        didRenameNotifications.add(params);
        var callback = didRenameCallback;
        if (callback != null) {
            didRenameCallback = null;
            callback.complete(params);
        }
    }

    public void setWillRename(WorkspaceEdit willRename) {
        this.willRename = willRename;
    }

    private volatile org.eclipse.lsp4j.jsonrpc.messages.ResponseError willRenameError;

    /**
     * Answers the workspace/willRenameFiles requests with the given error, as a server which refuses a rename.
     */
    public void setWillRenameError(org.eclipse.lsp4j.jsonrpc.messages.ResponseError error) {
        this.willRenameError = error;
    }

    public void setWillCreate(WorkspaceEdit willCreate) {
        this.willCreate = willCreate;
    }

    public void setWillDelete(WorkspaceEdit willDelete) {
        this.willDelete = willDelete;
    }

    public void setWillCreateDelayMs(long delayMs) {
        this.willCreateDelayMs = delayMs;
    }

    public void setWillDeleteDelayMs(long delayMs) {
        this.willDeleteDelayMs = delayMs;
    }

    public void setWillRenameDelayMs(long delayMs) {
        this.willRenameDelayMs = delayMs;
    }

    @Override
    public CompletableFuture<WorkspaceEdit> willCreateFiles(CreateFilesParams params) {
        willCreateRequests.add(params);
        return delayedResult(willCreate, willCreateDelayMs);
    }

    @Override
    public CompletableFuture<WorkspaceEdit> willDeleteFiles(DeleteFilesParams params) {
        return delayedResult(willDelete, willDeleteDelayMs);
    }

    @Override
    public CompletableFuture<WorkspaceEdit> willRenameFiles(RenameFilesParams params) {
        willRenameRequests.add(params);
        var callback = willRenameCallback;
        if (callback != null) {
            willRenameCallback = null;
            callback.complete(params);
        }
        var error = willRenameError;
        if (error != null) {
            return CompletableFuture.failedFuture(new org.eclipse.lsp4j.jsonrpc.ResponseErrorException(error));
        }
        return delayedResult(willRename, willRenameDelayMs);
    }

    public void setDocumentContent(String uri, String text) {
        documentContents.put(uri, text);
    }

    @Override
    public CompletableFuture<TextDocumentContentResult> textDocumentContent(TextDocumentContentParams params) {
        MockLanguageServer.INSTANCE.record("textDocumentContent");
        var text = documentContents.get(params.getUri());
        return text != null ? CompletableFuture.completedFuture(new TextDocumentContentResult(text))
                : CompletableFuture.failedFuture(new IllegalArgumentException("No content for " + params.getUri()));
    }

    private static CompletableFuture<WorkspaceEdit> delayedResult(WorkspaceEdit result, long delayMs) {
        if (delayMs <= 0) {
            return CompletableFuture.supplyAsync(() -> result);
        }
        CompletableFuture<WorkspaceEdit> future = new CompletableFuture<>();
        CompletableFuture.delayedExecutor(delayMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .execute(() -> future.complete(result));
        return future;
    }

    /**
	 * Use this method to get a future that will wait specified delay before returning
	 * value
	 * @param value the value that will be returned by the future
	 * @return a future that completes to value, after delay from {@link MockLanguageServer#delay}
	 */
	@SuppressWarnings("unchecked")
	private <U> CompletableFuture<U> futureFactory(U value) {
		return ((Function<U, CompletableFuture<U>>)this._futureFactory).apply(value);
	}

	@Override
	public CompletableFuture<Either<List<? extends SymbolInformation>, List<? extends WorkspaceSymbol>>> symbol(
			WorkspaceSymbolParams params) {
		workspaceSymbolQueries.add(params.getQuery());
		var symbols = workspaceSymbols;
		// No-op unless the test sets the symbols
		return symbols != null ? CompletableFuture.completedFuture(symbols) : null;
	}

	@Override
	public void didChangeConfiguration(DidChangeConfigurationParams params) {
		configurationChanges.add(params);
		MockLanguageServer.INSTANCE.record("didChangeConfiguration");
	}

	/**
	 * @return the params of the workspace/didChangeConfiguration notifications this server received, in order
	 */
	public List<DidChangeConfigurationParams> getConfigurationChanges() {
		return configurationChanges;
	}

	/**
	 * Sets what this server does with the file events of a workspace/didChangeWatchedFiles notification as it receives
	 * them, on its own thread, as reading the files.
	 */
	public void setWatchedFilesHandler(Consumer<List<FileEvent>> watchedFilesHandler) {
		this.watchedFilesHandler = watchedFilesHandler;
	}

	@Override
	public void didChangeWatchedFiles(DidChangeWatchedFilesParams params) {
		watchedFilesHandler.accept(params.getChanges());
		watchedFileEvents.addAll(params.getChanges());
		MockLanguageServer.INSTANCE.record("didChangeWatchedFiles");
	}

	/**
	 * @return the file events of the workspace/didChangeWatchedFiles notifications this server received, in order
	 */
	public List<FileEvent> getWatchedFileEvents() {
		return watchedFileEvents;
	}

	@Override
	public void didChangeWorkspaceFolders(DidChangeWorkspaceFoldersParams params) {
		workspaceFoldersEvents.add(params);
		MockLanguageServer.INSTANCE.record("didChangeWorkspaceFolders");
	}

	public List<DidChangeWorkspaceFoldersParams> getWorkspaceFoldersEvents() {
		return this.workspaceFoldersEvents;
	}

	@Override
	public CompletableFuture<Object> executeCommand(ExecuteCommandParams params) {
		executedCommand.complete(params);
		return futureFactory(null);
	}

	public CompletableFuture<ExecuteCommandParams> getExecutedCommand() {
		return executedCommand;
	}
}
