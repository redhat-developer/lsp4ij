/*******************************************************************************
 * Copyright (c) 2022-3 Cocotec Ltd and others.
 * This program and the accompanying materials are made
 * available under the terms of the Eclipse Public License 2.0
 * which is available at https://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *  Ahmed Hussain (Cocotec Ltd) - initial implementation
 *  Red Hat Inc. - rename SupportedFeatures to ClientCapabilitiesFactory
 *******************************************************************************/
package com.redhat.devtools.lsp4ij.internal.capabilities;

import com.redhat.devtools.lsp4ij.internal.notebook.NotebookSupport;
import org.eclipse.lsp4j.*;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

/**
 * Factory of LSP client capabilities.
 */
public class ClientCapabilitiesFactory {

    public static ClientCapabilities create(Object experimental) {
        ClientCapabilities clientCapabilities = new ClientCapabilities(
                getWorkspaceClientCapabilities(),
                getTextDocumentClientCapabilities(),
                getWindowClientCapabilities(),
                experimental);
        clientCapabilities.setGeneral(getGeneralClientCapabilities());
        if (NotebookSupport.getCellsProvider() != null) {
            // Notebook synchronization (LSP 3.17), only with the Notebook Files plugin
            clientCapabilities.setNotebookDocument(new NotebookDocumentClientCapabilities(
                    new NotebookDocumentSyncClientCapabilities(Boolean.FALSE)));
        }
        return clientCapabilities;
    }

    private static GeneralClientCapabilities getGeneralClientCapabilities() {
        GeneralClientCapabilities generalCapabilities = new GeneralClientCapabilities();
        StaleRequestCapabilities staleRequestCapabilities = new StaleRequestCapabilities();
        staleRequestCapabilities.setCancel(true);
        generalCapabilities.setStaleRequestSupport(staleRequestCapabilities);
        generalCapabilities.setPositionEncodings(List.of(PositionEncodingKind.UTF16));
        return generalCapabilities;
    }

    private static @NotNull WorkspaceClientCapabilities getWorkspaceClientCapabilities() {
        final var workspaceClientCapabilities = new WorkspaceClientCapabilities();

        // Apply edit support
        // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_applyEdit
        workspaceClientCapabilities.setApplyEdit(Boolean.TRUE);

        // Support for 'workspace/configuration'
        workspaceClientCapabilities.setConfiguration(Boolean.TRUE);

        // Support for 'workspace/textDocumentContent' (LSP 3.18): documents the server provides under its own URI
        // schemes, which it can also register dynamically
        workspaceClientCapabilities.setTextDocumentContent(new TextDocumentContentCapabilities(Boolean.TRUE));

        // Support for 'workspace/symbol', and 'workspaceSymbol/resolve' for a symbol whose location has no range
        var symbolCapabilities = new SymbolCapabilities();
        symbolCapabilities.setResolveSupport(new WorkspaceSymbolResolveSupportCapabilities(List.of("location.range")));
        // A deprecated workspace symbol is struck out in Go to Symbol, see LSPWorkspaceSymbolFeature#isDeprecated
        symbolCapabilities.setTagSupport(new SymbolTagSupportCapabilities(List.of(SymbolTag.Deprecated)));
        workspaceClientCapabilities.setSymbol(symbolCapabilities);

        // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#executeCommandClientCapabilities
        workspaceClientCapabilities.setExecuteCommand(new ExecuteCommandCapabilities(Boolean.TRUE));
        // TODO
        // workspaceClientCapabilities.setSymbol(new SymbolCapabilities(Boolean.TRUE));
        workspaceClientCapabilities.setWorkspaceFolders(Boolean.TRUE);

        // Workspace edit support
        // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspaceEditClientCapabilities
        WorkspaceEditCapabilities editCapabilities = new WorkspaceEditCapabilities();
        editCapabilities.setDocumentChanges(Boolean.TRUE);
        // A SnippetTextEdit (LSP 3.18) in a text document edit: see SnippetTextEdits
        editCapabilities.setSnippetEditSupport(Boolean.TRUE);
        editCapabilities.setResourceOperations(List.of(
                ResourceOperationKind.Create,
                ResourceOperationKind.Delete,
                ResourceOperationKind.Rename));
        // editCapabilities.setFailureHandling(FailureHandlingKind.Undo);
        // Change annotations (LSP 3.16): the changes whose annotation needs confirmation are applied once the user
        // confirms the changes of their label, see ChangeAnnotations
        editCapabilities.setChangeAnnotationSupport(new WorkspaceEditChangeAnnotationSupportCapabilities(Boolean.TRUE));
        workspaceClientCapabilities.setWorkspaceEdit(editCapabilities);

        // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#didChangeWatchedFilesClientCapabilities
        var didChangeWatchedFilesCapabilities = new DidChangeWatchedFilesCapabilities(Boolean.TRUE);
        // A watcher with a RelativePattern, see FileSystemWatcherManager
        didChangeWatchedFilesCapabilities.setRelativePatternSupport(Boolean.TRUE);
        workspaceClientCapabilities.setDidChangeWatchedFiles(didChangeWatchedFilesCapabilities);

        // File operations support
        FileOperationsWorkspaceCapabilities fileOperationsWorkspaceCapabilities = new FileOperationsWorkspaceCapabilities();
        fileOperationsWorkspaceCapabilities.setDynamicRegistration(Boolean.TRUE);
        fileOperationsWorkspaceCapabilities.setWillCreate(Boolean.TRUE); // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willCreateFiles
        fileOperationsWorkspaceCapabilities.setDidCreate(Boolean.TRUE); // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didCreateFiles
        fileOperationsWorkspaceCapabilities.setWillDelete(Boolean.TRUE); // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willDeleteFiles
        fileOperationsWorkspaceCapabilities.setDidDelete(Boolean.TRUE); // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didDeleteFiles
        fileOperationsWorkspaceCapabilities.setWillRename(Boolean.TRUE); // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willRenameFiles
        fileOperationsWorkspaceCapabilities.setDidRename(Boolean.TRUE); // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didRenameFiles
        workspaceClientCapabilities.setFileOperations(fileOperationsWorkspaceCapabilities);

        // DidChangeConfiguration support
        // See https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#didChangeConfigurationClientCapabilities
        workspaceClientCapabilities.setDidChangeConfiguration(new DidChangeConfigurationCapabilities(Boolean.TRUE));

        // Refresh support for CodeLens
        workspaceClientCapabilities.setCodeLens(new CodeLensWorkspaceCapabilities(Boolean.TRUE));

        // Refresh support for InlayHint
        workspaceClientCapabilities.setInlayHint(new InlayHintWorkspaceCapabilities(Boolean.TRUE));

        // Refresh support for InlineValue, for the inline values of a DAP debug session
        workspaceClientCapabilities.setInlineValue(new InlineValueWorkspaceCapabilities(Boolean.TRUE));

        // Refresh support for FoldingRange (LSP 3.18)
        workspaceClientCapabilities.setFoldingRange(new FoldingRangeWorkspaceCapabilities(Boolean.TRUE));

        // Refresh support for SemanticTokens
        workspaceClientCapabilities.setSemanticTokens(new SemanticTokensWorkspaceCapabilities(Boolean.TRUE));

        // Refresh support for Diagnostic
        workspaceClientCapabilities.setDiagnostics(new DiagnosticWorkspaceCapabilities(Boolean.TRUE));

        return workspaceClientCapabilities;
    }


    private static @NotNull TextDocumentClientCapabilities getTextDocumentClientCapabilities() {
        final var textDocumentClientCapabilities = new TextDocumentClientCapabilities();

        // A document filter of a dynamic registration with a RelativePattern (LSP 3.18), see ExtendedDocumentSelector
        final var filtersCapabilities = new FiltersCapabilities();
        filtersCapabilities.setRelativePatternSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setFilters(filtersCapabilities);

        // Support for 'textDocument/publishDiagnostics'
        final var publishDiagnosticsCapabilities = new PublishDiagnosticsCapabilities();
        publishDiagnosticsCapabilities.setDataSupport(Boolean.TRUE);
        publishDiagnosticsCapabilities.setCodeDescriptionSupport(Boolean.TRUE);
        publishDiagnosticsCapabilities.setRelatedInformation(Boolean.TRUE);
        DiagnosticsTagSupport tagSupport = new DiagnosticsTagSupport(List.of(DiagnosticTag.Unnecessary, DiagnosticTag.Deprecated));
        publishDiagnosticsCapabilities.setTagSupport(tagSupport);
        // A report for an older version of a document than the one LSP4IJ has is dropped, see OpenedDocument
        publishDiagnosticsCapabilities.setVersionSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setPublishDiagnostics(publishDiagnosticsCapabilities);

        // Support for 'textDocument/diagnostic'
        final var diagnosticCapabilities = new DiagnosticCapabilities();
        diagnosticCapabilities.setDynamicRegistration(Boolean.TRUE);
        diagnosticCapabilities.setRelatedDocumentSupport(Boolean.TRUE);
        diagnosticCapabilities.setMarkupMessageSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setDiagnostic(diagnosticCapabilities);

        // Code Action support
        final var codeAction = new CodeActionCapabilities(new CodeActionLiteralSupportCapabilities(
                new CodeActionKindCapabilities(List.of(
                        CodeActionKind.QuickFix,
                        CodeActionKind.Refactor,
                        CodeActionKind.RefactorExtract,
                        CodeActionKind.RefactorInline,
                        CodeActionKind.RefactorRewrite,
                        CodeActionKind.RefactorMove,
                        CodeActionKind.Source,
                        CodeActionKind.SourceOrganizeImports))),
                Boolean.TRUE);
        codeAction.setDataSupport(Boolean.TRUE);
        codeAction.setIsPreferredSupport(Boolean.TRUE);
        codeAction.setDisabledSupport(Boolean.TRUE);
        codeAction.setResolveSupport(new CodeActionResolveSupportCapabilities(List.of("edit")));
        codeAction.setHonorsChangeAnnotations(Boolean.TRUE);
        // The documentation of a kind of code actions (LSP 3.18) is a "Learn more" entry, see LSPCodeActionFeature
        codeAction.setDocumentationSupport(Boolean.TRUE);
        // The text of a code action that an LLM generated (LSP 3.18) is marked, see LSPCodeActionFeature#getText
        codeAction.setTagSupport(new CodeActionTagSupportCapabilities(List.of(CodeActionTag.LLMGenerated)));
        textDocumentClientCapabilities.setCodeAction(codeAction);

        // Code Lens support
        var codeLensCapabilities = new CodeLensCapabilities(Boolean.TRUE);
        // A code lens without a command is resolved with codeLens/resolve (LSP 3.18), see LSPCodeLensSupport
        codeLensCapabilities.setResolveSupport(new CodeLensResolveSupportCapabilities(List.of("command")));
        textDocumentClientCapabilities.setCodeLens(codeLensCapabilities);

        // Inlay Hint support
        textDocumentClientCapabilities.setInlayHint(new InlayHintCapabilities(Boolean.TRUE));

        // Inline Value support, for the inline values of a DAP debug session
        textDocumentClientCapabilities.setInlineValue(new InlineValueCapabilities(Boolean.TRUE));

        // Color support
        textDocumentClientCapabilities.setColorProvider(new ColorProviderCapabilities(Boolean.TRUE));

        // Completion support
        final var completionItemCapabilities = new CompletionItemCapabilities(Boolean.TRUE);
        completionItemCapabilities
                .setDocumentationFormat(List.of(MarkupKind.MARKDOWN, MarkupKind.PLAINTEXT));
        completionItemCapabilities.setInsertTextModeSupport(new CompletionItemInsertTextModeSupportCapabilities(List.of(InsertTextMode.AsIs, InsertTextMode.AdjustIndentation)));
        completionItemCapabilities.setResolveSupport(new CompletionItemResolveSupportCapabilities(
                List.of(
                        "documentation",
                        "detail",
                        "additionalTextEdits")));
        completionItemCapabilities.setDeprecatedSupport(Boolean.TRUE);
        completionItemCapabilities.setLabelDetailsSupport(Boolean.TRUE);
        completionItemCapabilities.setPreselectSupport(Boolean.TRUE);
        completionItemCapabilities.setInsertReplaceSupport(Boolean.TRUE);
        // The commit characters of an item accept it, see LSPCompletionCharFilter
        completionItemCapabilities.setCommitCharactersSupport(Boolean.TRUE);
        // A deprecated item is struck out, see LSPCompletionFeature
        completionItemCapabilities.setTagSupport(new CompletionItemTagSupportCapabilities(List.of(CompletionItemTag.Deprecated)));
        CompletionCapabilities completionCapabilities = new CompletionCapabilities(completionItemCapabilities);
        completionCapabilities.setInsertTextMode(InsertTextMode.AdjustIndentation);
        // Each kind has an icon, see IconMapper
        completionCapabilities.setCompletionItemKind(new CompletionItemKindCapabilities(Arrays.asList(CompletionItemKind.values())));
        // A CompletionContext is sent with each request, see LSPCompletionSupport
        completionCapabilities.setContextSupport(Boolean.TRUE);
        // The defaults of a completion list that LSPCompletionContributor applies to its items
        var completionListCapabilities = new CompletionListCapabilities(
                List.of("editRange", "insertTextFormat", "insertTextMode", "data", "commitCharacters"));
        // The applyKind of a completion list (LSP 3.18), which merges the data and the commit characters of its items
        // with its defaults, see LSPCompletionContributor
        completionListCapabilities.setApplyKindSupport(Boolean.TRUE);
        completionCapabilities.setCompletionList(completionListCapabilities);
        completionCapabilities.setDynamicRegistration(Boolean.TRUE);
        textDocumentClientCapabilities.setCompletion(completionCapabilities);

        // Inline Completion support (LSP 3.18.0)
        InlineCompletionCapabilities inlineCompletionCapabilities = new InlineCompletionCapabilities();
        inlineCompletionCapabilities.setDynamicRegistration(Boolean.TRUE);
        textDocumentClientCapabilities.setInlineCompletion(inlineCompletionCapabilities);

        // Signature help support
        SignatureHelpCapabilities signatureHelpCapabilities = new SignatureHelpCapabilities(Boolean.TRUE);
        var signatureInformationCapabilities = new LSPSignatureInformationCapabilities();
        ParameterInformationCapabilities parameterInformationCapabilities = new ParameterInformationCapabilities();
        parameterInformationCapabilities.setLabelOffsetSupport(Boolean.TRUE);
        signatureInformationCapabilities.setParameterInformation(parameterInformationCapabilities);
        signatureInformationCapabilities.setActiveParameterSupport(Boolean.TRUE);
        // An activeParameter which is null highlights no parameter (LSP 3.18), see NoActiveParameterTypeAdapterFactory
        signatureInformationCapabilities.setNoActiveParameterSupport(Boolean.TRUE);
        // The documentation of the current signature and parameter shows under the signature, see LSPParameterInfoHandler
        signatureInformationCapabilities.setDocumentationFormat(List.of(MarkupKind.MARKDOWN, MarkupKind.PLAINTEXT));
        signatureHelpCapabilities.setSignatureInformation(signatureInformationCapabilities);
        // A SignatureHelpContext is sent with each request, see LSPParameterInfoHandler
        signatureHelpCapabilities.setContextSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setSignatureHelp(signatureHelpCapabilities);

        // Declaration support
        final var declarationCapabilities = new DeclarationCapabilities(Boolean.TRUE);
        declarationCapabilities.setLinkSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setDeclaration(declarationCapabilities);

        // Definition support
        final var definitionCapabilities = new DefinitionCapabilities(Boolean.TRUE);
        definitionCapabilities.setLinkSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setDefinition(definitionCapabilities);

        // Type Definition support
        final var typeDefinitionCapabilities = new TypeDefinitionCapabilities(Boolean.TRUE);
        typeDefinitionCapabilities.setLinkSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setTypeDefinition(typeDefinitionCapabilities);

        // DocumentHighlight support
        textDocumentClientCapabilities.setDocumentHighlight(new DocumentHighlightCapabilities(Boolean.TRUE));

        // LinkedEditingRange support
        textDocumentClientCapabilities.setLinkedEditingRange(new LinkedEditingRangeCapabilities(Boolean.TRUE));

        // DocumentLink support
        textDocumentClientCapabilities.setDocumentLink(new DocumentLinkCapabilities(Boolean.TRUE));

        // textDocument/documentSymbol
        final var documentSymbol = new DocumentSymbolCapabilities(Boolean.TRUE);
        documentSymbol.setHierarchicalDocumentSymbolSupport(true);
        documentSymbol.setSymbolKind(new SymbolKindCapabilities(Arrays.asList(SymbolKind.Array,
                SymbolKind.Boolean, SymbolKind.Class, SymbolKind.Constant, SymbolKind.Constructor,
                SymbolKind.Enum, SymbolKind.EnumMember, SymbolKind.Event, SymbolKind.Field, SymbolKind.File,
                SymbolKind.Function, SymbolKind.Interface, SymbolKind.Key, SymbolKind.Method, SymbolKind.Module,
                SymbolKind.Namespace, SymbolKind.Null, SymbolKind.Number, SymbolKind.Object,
                SymbolKind.Operator, SymbolKind.Package, SymbolKind.Property, SymbolKind.String,
                SymbolKind.Struct, SymbolKind.TypeParameter, SymbolKind.Variable)));
        // A deprecated document symbol is struck out in the Structure view, see LSPDocumentSymbolFeature#isDeprecated
        documentSymbol.setTagSupport(new SymbolTagSupportCapabilities(List.of(SymbolTag.Deprecated)));
        textDocumentClientCapabilities.setDocumentSymbol(documentSymbol);

        // FoldingRange support
        var foldingRangeCapabilities = new FoldingRangeCapabilities();
        foldingRangeCapabilities.setDynamicRegistration(Boolean.TRUE);
        // The collapsedText of a folding range is its placeholder, see LSPFoldingRangeBuilder
        var foldingRangeSupportCapabilities = new FoldingRangeSupportCapabilities();
        foldingRangeSupportCapabilities.setCollapsedText(Boolean.TRUE);
        foldingRangeCapabilities.setFoldingRange(foldingRangeSupportCapabilities);
        textDocumentClientCapabilities.setFoldingRange(foldingRangeCapabilities);

        // Hover support
        final var hoverCapabilities = new HoverCapabilities(Boolean.TRUE);
        hoverCapabilities.setContentFormat(List.of(MarkupKind.MARKDOWN, MarkupKind.PLAINTEXT));
        textDocumentClientCapabilities.setHover(hoverCapabilities);

        // References support
        textDocumentClientCapabilities.setReferences(new ReferencesCapabilities(Boolean.TRUE));

        // Implementation support
        var implementationCapabilities = new ImplementationCapabilities(Boolean.TRUE);
        implementationCapabilities.setLinkSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setImplementation(implementationCapabilities);

        // textDocument/formatting
        textDocumentClientCapabilities.setFormatting(new FormattingCapabilities(Boolean.TRUE));

        // textDocument/rangeFormatting and textDocument/rangesFormatting
        var rangeFormattingCapabilities = new RangeFormattingCapabilities(Boolean.TRUE);
        rangeFormattingCapabilities.setRangesSupport(Boolean.TRUE);
        textDocumentClientCapabilities.setRangeFormatting(rangeFormattingCapabilities);

        // textDocument/onTypeFormatting, from the server capabilities only: no dynamic registration is handled
        textDocumentClientCapabilities.setOnTypeFormatting(new OnTypeFormattingCapabilities());

        // textDocument/rename support
        final var renameCapabilities = new RenameCapabilities(Boolean.TRUE);
        renameCapabilities.setPrepareSupport(true);
        // A prepareRename answered with { "defaultBehavior": true } renames the identifier at the caret, see
        // LSPPrepareRenameSupport
        renameCapabilities.setPrepareSupportDefaultBehavior(PrepareSupportDefaultBehavior.Identifier);
        renameCapabilities.setHonorsChangeAnnotations(Boolean.TRUE);
        textDocumentClientCapabilities.setRename(renameCapabilities);

        // textDocument/semanticTokens
        var semanticTokensCapabilities = new SemanticTokensCapabilities(Boolean.TRUE);
        semanticTokensCapabilities.setTokenTypes(List.of(
                SemanticTokenTypes.Namespace,
                SemanticTokenTypes.Type,
                SemanticTokenTypes.Class,
                SemanticTokenTypes.Enum,
                SemanticTokenTypes.Interface,
                SemanticTokenTypes.Struct,
                SemanticTokenTypes.TypeParameter,
                SemanticTokenTypes.Parameter,
                SemanticTokenTypes.Variable,
                SemanticTokenTypes.Property,
                SemanticTokenTypes.EnumMember,
                SemanticTokenTypes.Event,
                SemanticTokenTypes.Function,
                SemanticTokenTypes.Method,
                SemanticTokenTypes.Macro,
                SemanticTokenTypes.Keyword,
                SemanticTokenTypes.Modifier,
                SemanticTokenTypes.Comment,
                SemanticTokenTypes.String,
                SemanticTokenTypes.Number,
                SemanticTokenTypes.Regexp,
                SemanticTokenTypes.Operator,
                SemanticTokenTypes.Decorator,
                "label"
        ));
        // The standard token modifiers: the colors use declaration, definition, readonly, static and defaultLibrary,
        // and deprecated strikes the token through
        semanticTokensCapabilities.setTokenModifiers(List.of(
                SemanticTokenModifiers.Declaration,
                SemanticTokenModifiers.Definition,
                SemanticTokenModifiers.Readonly,
                SemanticTokenModifiers.Static,
                SemanticTokenModifiers.Deprecated,
                SemanticTokenModifiers.Abstract,
                SemanticTokenModifiers.Async,
                SemanticTokenModifiers.Modification,
                SemanticTokenModifiers.Documentation,
                SemanticTokenModifiers.DefaultLibrary
        ));
        semanticTokensCapabilities.setMultilineTokenSupport(Boolean.TRUE);
        semanticTokensCapabilities.setServerCancelSupport(Boolean.TRUE);
        // textDocument/semanticTokens/full, textDocument/semanticTokens/full/delta once a language server has answered
        // with a result id, and textDocument/semanticTokens/range, for the whole file, to a language server which has
        // semantic tokens for a range only
        var semanticTokensClientCapabilitiesRequests = new SemanticTokensClientCapabilitiesRequests(
                new SemanticTokensClientCapabilitiesRequestsFull(Boolean.TRUE), Boolean.TRUE);
        semanticTokensCapabilities.setFormats(List.of(TokenFormat.Relative));
        semanticTokensCapabilities.setRequests(semanticTokensClientCapabilitiesRequests);
        textDocumentClientCapabilities.setSemanticTokens(semanticTokensCapabilities);

        // Synchronization support
        textDocumentClientCapabilities
                .setSynchronization(new SynchronizationCapabilities(Boolean.TRUE, Boolean.TRUE, Boolean.TRUE));

        // Call Hierarchy support
        textDocumentClientCapabilities.setCallHierarchy(new CallHierarchyCapabilities(Boolean.TRUE));

        // Type Hierarchy support
        textDocumentClientCapabilities.setTypeHierarchy(new TypeHierarchyCapabilities(Boolean.TRUE));

        // textDocument/selectionRange, which a server can also register dynamically
        textDocumentClientCapabilities.setSelectionRange(new SelectionRangeCapabilities(Boolean.TRUE));

        // Moniker
        textDocumentClientCapabilities.setMoniker(new MonikerCapabilities(Boolean.TRUE));
        return textDocumentClientCapabilities;
    }

    private static WindowClientCapabilities getWindowClientCapabilities() {
        final var windowClientCapabilities = new WindowClientCapabilities();
        /**
         * LSP4IJ supports server initiated progress using the
         * `window/workDoneProgress/create` request.
         */
        windowClientCapabilities.setWorkDoneProgress(true);

        // Support for window/showDocument
        windowClientCapabilities.setShowDocument(new ShowDocumentCapabilities(true));

        // Support for window/showMessage and window/showMessageRequest both
        var showMessageRequestCapabilities = new WindowShowMessageRequestCapabilities();
        showMessageRequestCapabilities.setMessageActionItem(new WindowShowMessageRequestActionItemCapabilities(Boolean.FALSE));
        windowClientCapabilities.setShowMessage(showMessageRequestCapabilities);
        return windowClientCapabilities;

    }

}
