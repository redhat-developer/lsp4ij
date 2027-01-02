# LSP support

The current implementation of `LSP4IJ` does not yet fully adhere to the [LSP (Language Server Protocol) specification](https://microsoft.github.io/language-server-protocol/). 
This section provides an overview of the supported LSP features for IntelliJ:

## Base support

Current state of [Base protocol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#baseProtocol) support:

* ✅ [$/cancelRequest](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#cancelRequest).
* ✅ [$/progress](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#progress) (see [implementation details](#progress-support))
* ✅ [$/setTrace](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#setTrace) and
[$/logTrace](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#logTrace): the
trace of a language server follows its Trace setting, as VS Code's `trace.server` setting does, or the level which the
user chose for one run in the LSP console (since LSP4IJ 0.31.3). The
`initialize` request sends it as `trace` (unless the connection provider asks for more than `off` with `getTrace`), and
`$/setTrace` sends it again when it changes. The `$/logTrace` of the language server shows in the `Server Log` tab of
its LSP console, as `[Trace - HH:mm:ss] message`, with its `verbose` details on the lines below.

The `initialize` request sends the language of the IDE, which its language pack sets, as `locale`, such as `en` or
`zh-CN` (since LSP4IJ 0.31.3). A language server such as basedpyright or the Lua Language Server gives its messages in
that language, if it has them.

A language server can register a language feature dynamically with
[client/registerCapability](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#client_registerCapability),
for the documents of its `documentSelector`, those that one of its document filters selects. A document filter selects a
document by its language, its URI scheme and a pattern: the document must match each of them that the filter sets. When
the language server mapping gives no language id, the language of a filter doesn't exclude a document, as before
LSP4IJ 0.7.0. A glob pattern matches the whole path of the file. A `RelativePattern` (LSP 3.18) matches the path of a file
under its `baseUri`, a workspace folder or a URI, relative to that base, and no file outside it.

## Text Document Synchronization

Current state of [Text Document Synchronization](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_synchronization) support:

 * ✅ [textDocument/didOpen](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_didOpen).
 * ✅ [textDocument/didChange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_didChange).
 * ✅ [textDocument/didClose](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_didClose).
 * ✅ [textDocument/didSave](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_didSave).
 * ✅ [textDocument/willSave](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_willSave) (see [implementation details](#will-save))
 * ✅ [textDocument/willSaveWaitUntil](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_willSaveWaitUntil) (see [implementation details](#will-save))

A file is opened on its language servers (`textDocument/didOpen`) when a feature first asks them about it, as when its
editor tab is selected, and closed (`textDocument/didClose`) when its last tab closes. A file that only an editor outside a
tab shows, as the diff viewer, the preview of **Find in Files** or of the usages, or a popup such as **Quick Definition**,
is closed once the last of these editors closes, unless a tab shows it.

A request about a file that no editor shows opens it for the time of the request only: **Find Usages** from the Project
view, **Go to Implementation** of an element outside an editor, and the document links of **Inspect Code**. The requests
of a call or type hierarchy about an item that a language server gave, as its incoming calls or its subtypes, open no
file: they are sent to the language servers which run for the file of the item, as a language server can answer a
request about a file that isn't open.
 
## Notebook Document Synchronization

Jupyter notebooks (`.ipynb`) are synchronized as [notebook documents](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#notebookDocument_synchronization) with IntelliJ's notebook editor (Jupyter plugin, which IntelliJ IDEA Community, and IntelliJ IDEA from 2026.2 on, don't bundle: install it from the Marketplace):

 * ✅ `notebookDocument/didOpen`, `didChange`, `didSave` and `didClose`.
 * ✅ `textDocument/publishDiagnostics` for the cells.
 * ❌ Other language features in cells, and pull diagnostics for cells.

See [Notebooks](./UserGuide.md#notebooks) in the user guide for a step-by-step example.

A language server gets a notebook when its mappings match the `.ipynb` file (for instance with the file name pattern `*.ipynb`) and its `notebookDocumentSync` selects the notebook (a selector which names only cell languages selects the notebooks with a cell of one of them: one without such a cell is a text document, also once a change removes the last one, until a change adds one). It then doesn't get the file as a text document, and gets no `textDocument/*` request about it: completion, hover and the other features that it offered on the text of the `.ipynb` are not available. If the IDE can't read the cells of a notebook, the file is synchronized as a text document, as in other IDEs; an open notebook whose cells can't be read anymore is closed at its next change and opened as a text document.

LSP4IJ shows the diagnostics that a server publishes for the cells, and pulls none for them. A server which stops publishing when the client supports pull diagnostics then shows none: with basedpyright, set `{"disablePullDiagnostics": true}` in the initialization options of the server.
 
## Language Features

Current state of [Language Features]( https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#languageFeatures) support:

 * ✅ [textDocument/definition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_definition) (see [implementation details](#go-to-definition))
 * ✅ [textDocument/documentHighlight](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentHighlight) (see [implementation details](#document-highlight))
 * ✅ [textDocument/publishDiagnostics](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_publishDiagnostics) (see [implementation details](#publish-diagnostics))
 * ✅ [textDocument/diagnostic](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_pullDiagnostics) (see [implementation details](#pull-diagnostics))
 * ✅ [workspace/diagnostic/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#diagnostic_refresh) 
 * ✅ [textDocument/documentLink](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentLink) (see [implementation details](#document-link))
 * ✅ [documentLink/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#documentLink_resolve) (see [implementation details](#document-link)).
 * ✅ [textDocument/hover](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_hover) (see [implementation details](#hover))
 * ✅ [textDocument/codeLens](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_codeLens) (see [implementation details](#codeLens))
 * ✅ [codeLens/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeLens_resolve)
 * ✅ [workspace/codeLens/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeLens_refresh)
 * ✅ [textDocument/inlayHint](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_inlayHint) (see [implementation details](#inlay-hint))
 * ✅ [inlayHint/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#inlayHint_resolve) (only for an inlay hint without a label, and for the command of a clicked label part)
 * ✅ [workspace/inlayHint/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_inlayHint_refresh) 
 * ✅ [textDocument/completion](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_completion) (see [implementation details](#completion-proposals))
 * ✅ [completionItem/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#completionItem_resolve) (see [implementation details](#completion-item-resolve))
 * ✅ [textDocument/inlineCompletion](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_inlineCompletion) (see [implementation details](#inline-completion))
 * ✅ [textDocument/signatureHelp](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_signatureHelp) (see [implementation details](#signature-help))
 * ✅ [textDocument/codeAction](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_codeAction) (see [implementation details](#code-action))
 * ✅ [codeAction/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#codeAction_resolve)
 * ✅ [textDocument/documentColor](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentColor) (see [implementation details](#document-color))
 * ✅ [textDocument/colorPresentation](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_colorPresentation) (see [implementation details](#document-color))
 * ✅ [textDocument/declaration](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_declaration) (see [implementation details](#declaration))
 * ✅ [textDocument/typeDefinition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_typeDefinition) (see [implementation details](#type-definition))
 * ✅ [textDocument/implementation](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_implementation) (see [implementation details](#implementation))
 * ✅ [textDocument/references](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_references) (see [implementation details](#references))
 * ✅ [textDocument/prepareCallHierarchy](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_prepareCallHierarchy) (see [implementation details](#call-hierarchy))
 * ✅ [callHierarchy/incomingCalls](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#callHierarchy_incomingCalls).
 * ✅ [callHierarchy/outgoingCalls](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#callHierarchy_outgoingCalls).
 * ✅ [textDocument/prepareTypeHierarchy](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_prepareTypeHierarchy) (see [implementation details](#type-hierarchy))
 * ✅ [typeHierarchy/subtypes](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#typeHierarchy_subtypes). 
 * ✅ [typeHierarchy/supertypes](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#typeHierarchy_supertypes).
 * ✅ [textDocument/foldingRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_foldingRange)  (see [implementation details](#folding-range))
 * ✅ [workspace/foldingRange/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_foldingRange_refresh) (LSP 3.18).
 * ✅ [textDocument/selectionRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_selectionRange)  (see [implementation details](#selection-range))
 * ✅ [textDocument/documentSymbol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentSymbol) (see [implementation details](#document-symbol))
 * ✅ [textDocument/semanticTokens](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_semanticTokens) (see [implementation details](#semantic-tokens))
 * ✅ [workspace/semanticTokens/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#semanticTokens_refreshRequest).
 * ✅ [textDocument/inlineValue](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_inlineValue) (see [implementation details](#inline-value)).
 * ✅ [workspace/inlineValue/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_inlineValue_refresh).
 * ✅ [textDocument/moniker](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_moniker) (see [implementation details](#moniker)).
 * ✅ [textDocument/formatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_formatting) (see [implementation details](#formatting))
 * ✅ [textDocument/rangeFormatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_rangeFormatting) (see [implementation details](#formatting)).
 * ✅ [textDocument/rangesFormatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_rangeFormatting) (LSP 3.18, see [implementation details](#formatting)).
 * ✅ [textDocument/onTypeFormatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_onTypeFormatting) (see [implementation details](#on-type-formatting)).
 * ✅ [textDocument/prepareRename](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_prepareRename).
 * ✅ [textDocument/rename](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_rename) (see [implementation details](#rename)).
 * ✅ [textDocument/linkedEditingRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_linkedEditingRange) (see [implementation details](#linked-editing-range)).

## Workspace Features

Current state of [Workspace Features]( https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspaceFeatures) support:

 * ✅ [workspace/didChangeWatchedFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didChangeWatchedFiles) (see [implementation details](#did-change-watched-files)).
 * ✅ [workspace/executeCommand](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_executeCommand): the traces of the LSP console name the command of the request and of its response, as `Sending request 'workspace/executeCommand [gopls.reset_go_mod_diagnostics] - (62)'`.
 * ✅ [workspace/applyEdit](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_applyEdit). The snippet edits of a workspace edit (`SnippetTextEdit`, LSP 3.18), as a code action can give, are applied with the text of their snippet, with the default value of each placeholder. The first snippet edit in the document of the selected editor then starts as a live template, so that you go through its placeholders. See [Change annotations](#change-annotations) for the changes that a workspace edit asks you to confirm.
 * ✅ [workspace/symbol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_symbol) (see [implementation details](#workspace-symbol))
 * ✅ [workspace/symbolResolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_symbolResolve) (see [implementation details](#workspace-symbol)).
 * ✅ [workspace/configuration](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_configuration) (see [implementation details](./DeveloperGuide.md#workspace-configuration))
 * ✅ [workspace/workspaceFolders](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_workspaceFolders) (see [implementation details](./DeveloperGuide.md#workspace-folders))
 * ✅ [workspace/didChangeWorkspaceFolders](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didChangeWorkspaceFolders) (see [implementation details](./DeveloperGuide.md#workspace-folders))
 * ✅ [workspace/willCreateFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willCreateFiles).
 * ✅ [workspace/didCreateFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didCreateFiles).
 * ✅ [workspace/willRenameFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willRenameFiles).
 * ✅ [workspace/didRenameFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didRenameFiles).
 * ✅ [workspace/willDeleteFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_willDeleteFiles).
 * ✅ [workspace/didDeleteFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didDeleteFiles).
 * ✅ [workspace/textDocumentContent](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_textDocumentContent) (LSP 3.18, see [implementation details](#text-document-content))
 * ✅ [workspace/textDocumentContent/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_textDocumentContentRefresh) (LSP 3.18, see [implementation details](#text-document-content))
 * ✅ [workspace/diagnostic](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_diagnostic) (see [implementation details](#workspace-diagnostics))

 
## Window Features

Current state of [Window Features]( https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#windowFeatures) support

 * ✅ [window/showMessage](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_showMessage). (see [implementation details](#show-message))
 * ✅ [window/showMessageRequest](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_showMessageRequest) (see [implementation details](#show-message-request))
 * ✅ [window/logMessage](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_logMessage) (see [implementation details](./UserGuide.md#lsp-console))
 * ✅ [window/showDocument](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_showDocument).
 * ✅ [telemetry/event](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#telemetry_event): a plugin which declares its language server receives the events (see [Telemetry events](./DeveloperGuide.md#telemetry-events)). LSP4IJ itself sends nothing anywhere, and drops the events of a user-defined language server.

## Implementation details

### Progress support

[$/progress](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#progress) is implemented with `Background Tasks`.

Here a sample with [Eclipse JDT Language Server](https://github.com/eclipse-jdtls/eclipse.jdt.ls):

![$/progress](./images/lsp-support/progress.png)

### Will Save

When a document is saved, [textDocument/willSave](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_willSave)
and [textDocument/willSaveWaitUntil](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_willSaveWaitUntil)
are sent before it is written, to each language server that has the document open and asks for them
(`willSave` and `willSaveWaitUntil` in its `TextDocumentSyncOptions`):

 * The changes not yet sent to the server are sent first, so that it has the text that is saved.
 * The reason of `willSave` is always `Manual`, since IntelliJ does not say why a document is saved.
 * The save waits for the edits of `willSaveWaitUntil` for at most 1.5 seconds. The documents saved together, as by
   `Save All` or on switching to another application, share that time: a document that finds it used up still gets
   `willSave`, but not `willSaveWaitUntil`.
 * The edits that arrive in time are applied to the document, in a command of their own so that `Undo` reverts them
   alone, and are saved with it. The server receives their `didChange` before the `didSave`.
 * The edits that arrive later are dropped, as LSP allows. After three such timeouts, `willSaveWaitUntil` is no longer
   sent for that document.

### Go to Definition

[textDocument/definition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_definition) is implemented via the  
`gotoDeclarationHandler` extension point. As this extension point supports `any` language, it works out-of-the-box.

It is also called via [Find Usages](./UserGuide.md#find-usages) to show definitions.

### References

The [textDocument/references](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_references) is consumed with:

* the `Navigate / LSP Reference(s)` global menu.
* or with the `Go To/ LSP Reference(s)` editor menu.

While the IDE indexes, the action only asks a user-defined language server which runs already, and the one of a plugin
which turns it on with `isEnabledWhileIndexing` of the [feature](./LSPApi.md#lsp-references-feature), as for the [hover](#hover).
Several locations show in a list then, as the IDE doesn't show its popup of usages.

The action has no shortcut by default, since `Ctrl+Alt+H` is the shortcut of [Call Hierarchy](#call-hierarchy). One can be
assigned to it in `Settings / Keymap`, and [Find Usages](./UserGuide.md#find-usages) (`Alt+F7`) shows the references too.

![textDocument/references menu](./images/lsp-support/textDocument_references_menu.png)

This menu action either opens the reference in a popup or navigates to the reference if there are several references:

![textDocument/references popup](./images/lsp-support/textDocument_references_popup.png)

[textDocument/references](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_references) is used also via [Find Usages](./UserGuide.md#find-usages) to show references.

#### External References

LSP4IJ supports integration of externally-added references to language server-derived symbols when appropriate. External
references are those that are added client-side by either the same plugin or by other installed plugins, e.g., in a
polyglot environment where symbols in one language can be referenced in other languages.

When enabled, this ensures that external references are included in **Find Usages** results and during symbol rename
operations. This feature is _disabled by default_ but can be enabled for a custom language server implementation by
overriding `LSPReferencesFeature#processExternalReferences(PsiFile)` to return `true`, or for a user-defined language
server definition, by setting `references.processExternalReferences` to `true` in client configuration, e.g.:

```json
{
  "references": {
    "processExternalReferences": true
  }
}
```

This feature should **only** be enabled if you are **explicitly** aware of plugins that might be contributing 
client-side external references to a language server's symbols. Note that enabling this feature will result in a
textual search, albeit indexed, of the search scope for the symbol name for which references have been requested.
This can result in longer overall references search times in larger projects and/or where the language server is
supplementary to first-class IDE language support.  

### Implementation

The [textDocument/implementation](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_implementation) is consumed with:

* the `Navigate / LSP Implementation(s)` global menu.
* or with the `Go To/ LSP Implementation(s)` editor menu.

While the IDE indexes, the action only asks a user-defined language server which runs already, and the one of a plugin
which turns it on with `isEnabledWhileIndexing` of the [feature](./LSPApi.md#lsp-implementation-feature), as for the [hover](#hover).
Several locations show in a list then, as the IDE doesn't show its popup of usages.

![textDocument/implementation menu](./images/lsp-support/textDocument_implementation_menu.png)

This menu action either opens the implementation in a popup or navigates to the implementation if there are several implementations:

![textDocument/implementation popup](./images/lsp-support/textDocument_implementation_popup.png)

[textDocument/implementation](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_implementation) is also used via [Find Usages](./UserGuide.md#find-usages) to show implementations.

The IDE's own `Navigate / Implementation(s)` (`Ctrl+Alt+B`, `Cmd+Alt+B` on macOS) uses it too, for the word at the cursor,
which [LSPTargetElementEvaluator](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/highlight/LSPTargetElementEvaluator.java)
gives. The IDE looks up the `targetElementEvaluator` extension point by the language of the PSI element at the cursor
only: it works for `TEXT` and `textmate` files. If you use another language, with its own PSI, you will have to declare
`targetElementEvaluator` with your language:

```xml
<targetElementEvaluator
        language="YourLanguage"
        implementationClass="com.redhat.devtools.lsp4ij.features.highlight.LSPTargetElementEvaluator" />
```

### Type definition

The [textDocument/typeDefinition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_typeDefinition) is consumed with:

 * the `Navigate / LSP Type Definition(s)` global menu.
 * or with the `Go To/ LSP Type Definition(s)` editor menu.

While the IDE indexes, the action only asks a user-defined language server which runs already, and the one of a plugin
which turns it on with `isEnabledWhileIndexing` of the [feature](./LSPApi.md#lsp-typedefinition-feature), as for the [hover](#hover).
Several locations show in a list then, as the IDE doesn't show its popup of usages.

This menu action either opens the type definition in a popup or navigates to the type definition if there are several type definitions:

[textDocument/typeDefinition](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_typeDefinition) is also used via [Find Usages](./UserGuide.md#find-usages) to show Type definitions.

The IDE's own `Navigate / Type Declaration` (`Ctrl+Shift+B`, `Cmd+Shift+B` on macOS) uses it too, for the word at the
cursor. If you use another language than `TEXT` and `textmate`, with its own PSI, you will have to declare
`targetElementEvaluator` with your language, as for [Implementation](#implementation).

### Declaration

The [textDocument/declaration](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_declaration) is consumed with:

 * the `Navigate / LSP Declaration(s)` global menu.
 * or with the `Go To/ LSP Declaration(s)` editor menu.

While the IDE indexes, the action only asks a user-defined language server which runs already, and the one of a plugin
which turns it on with `isEnabledWhileIndexing` of the [feature](./LSPApi.md#lsp-declaration-feature), as for the [hover](#hover).
Several locations show in a list then, as the IDE doesn't show its popup of usages.

This menu action either opens the declaration in a popup or navigates to the declaration if there are several declarations:

[textDocument/declaration](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_declaration) is also used via [Find Usages](./UserGuide.md#find-usages) to show declarations.

### Document Highlight

[textDocument/documentHighlight](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentHighlight) is implemented via the 
`highlightUsagesHandlerFactory` extension point. As this extension point supports `any` language, it works out-of-the-box.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls), highlighting item variables:

![textDocument/documentHighlight](./images/lsp-support/textDocument_documentHighlight.png)

### Document Link

[textDocument/documentLink](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentLink) is implemented via:

* an `externalAnnotator` extension point, to display a `documentLink` with an hyperlink renderer.
* a `gotoDeclarationHandler` extension point, to open the file of the `documentLink`.`

A language server which supports [documentLink/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#documentLink_resolve) (`resolveProvider`) can leave the target of a
document link to it: Ctrl+Click on a document link without a target resolves the link, then opens its target.

As those extension points support `any` language, `textDocument/documentLink` works out-of-the-box.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls), displaying an `include` template with an hyperlink renderer (Ctrl+Click opens the document link):

![textDocument/documentLink](./images/lsp-support/textDocument_documentLink.png)

### Hover

[textDocument/hover](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_hover) is implemented with the `platform.backend.documentation.targetProvider` 
extension point, to support any language, making `textDocument/hover` work out-of-the-box for all languages.

In a file whose language has documentation of its own, Quick Documentation waits 500 ms at most for the reply of the
language server, and shows a later reply the next time at the same place. In a plain text or TextMate file, a file of a
custom file type, and a file whose languages register no documentation provider, the popup opens at once and shows the
reply when it comes.

While the IDE indexes, a user-defined language server which runs already is asked too. The one of a plugin isn't, and
shows its documentation on a hover after the IDE has indexed, unless the plugin says that it can answer before, with
`isEnabledWhileIndexing` of the [LSP hover feature](./LSPApi.md#lsp-hover-feature). No language server is asked during
the indexing for a file which a plugin needs the indexes to match with its language server, as Quarkus Tools does for
Java, YAML, properties and some other files.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls) showing documentation while hovering over an `include` section:

![textDocument/hover](./images/lsp-support/textDocument_hover.png)

#### Syntax Coloration

LSP4IJ supports `Syntax Coloration` on hover and completion documentation. Here is an example with [Rust Analyzer](https://rust-analyzer.github.io/): 

![textDocument/hover Syntax Coloration](./images/lsp-support/textDocument_hover_syntax_coloration.png)

`Syntax Coloration` is supported in:

 * MarkDown [Fenced Code Block](https://spec.commonmark.org/0.31.2/#fenced-code-blocks).

  ~~~
     ```ts
     const s = "";
     const c = s.charAt(0);
     ```
  ~~~
   
 It will apply the `TypeScript TextMate` highlighting, inferred from the `ts` file extension, and will be rendered like:

![textDocument/hover Syntax Coloration Code Block](./images/lsp-support/textDocument_hover_syntax_coloration_codeBlock.png)

 * MarkDown [Indented Blockquote](https://www.markdownguide.org/basic-syntax/#blockquotes) (`>` following with `5 spaces`).

  ```
  >     const s = '';
  >     const c = s.charAt(0);
  ```

will use the Syntax coloration which triggers the hover / completion.

![textDocument/hover Syntax Coloration Blockquote](./images/lsp-support/textDocument_hover_syntax_coloration_codeBlock.png)

##### Syntax coloration discovery

The rules to retrieve the proper syntax coloration are:

 * if the code block defines the file extension, LSP4IJ tries to apply a matching TextMate grammar or custom syntax coloration by filename, mimetype.
 * if the code block defines a language Id (e.g. `typescript`) and the syntax coloration must be retrieved from TextMate, it will use the 
[fileNamePatterns extension point](./DeveloperGuide.md#file-name-pattern-mapping) or [file name patterns of a user-defined language server](./UserDefinedLanguageServer.md#mappings-tab)
to find the file extension (e.g. `ts`) associated with the languageId (e.g. `typescript`) 
  ~~~
     ```typescript
     const s = "";
     const c = s.charAt(0);
     ```
  ~~~
 * if the code block doesn't define the language, or indented blockquotes are used, it will fall back to the syntax coloration from the file in which the hover / completion documentation request was triggered.

If those strategies are insufficient for your needs, please [create an issue](https://github.com/redhat-developer/lsp4ij/issues) to request an extension point 
for mapping the language and the file extension.

### CodeLens

[textDocument/codeLens](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_codeLens) is implemented with the `codeInsight.codeVisionProvider` extension point.
LSP4IJ registers [LSPCodeLensProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/codeLens/LSPCodeLensProvider.java)
once, for the files of all language servers, so it works out-of-the-box.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls), which shows REST services URL with codeLens:

![textDocument/codeLens](./images/lsp-support/textDocument_codeLens.png)

### Inlay Hint

[textDocument/inlayHint](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_inlayHint) is implemented with the `codeInsight.declarativeInlayProviderFactory` extension point.
LSP4IJ registers [LSPInlayHintsProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/inlayhint/LSPInlayHintsProvider.java) for all languages associated with a language server with
[LSPDeclarativeInlayHintProvidersFactory](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/inlayhint/LSPDeclarativeInlayHintProvidersFactory.java), so it works out-of-the-box.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls) showing the parameter's Java type as inlay hint:

![textDocument/inlayHint](./images/lsp-support/textDocument_inlayHint.png)

Hovering over an inlay hint shows its tooltip, or, when the hint has none, the tooltips of its label parts. A Markdown tooltip is rendered, and a plain text one is shown as it is.

An inlay hint whose language server asks for padding with `paddingLeft` or `paddingRight` has a space before or after its label.

A double-click on an inlay hint which the language server gives with `textEdits` inserts it, as the type of a variable, in one step for Undo (since LSP4IJ 0.31.3). The tooltip of such a hint says `Double-click to insert`. Its context menu has `Insert Inlay Hint`, also when another hint is at the same offset, where a double-click inserts none, as which one is meant is unknown. gopls, rust-analyzer and basedpyright give such hints.

### Inline Value

[textDocument/inlineValue](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_inlineValue) is implemented with
[LSPDebugVariablePositionProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/dap/client/variables/providers/LSPDebugVariablePositionProvider.java),
which places the values that a [DAP](./dap/DAPSupport.md) debug session shows inline in the editor, while the program is stopped
(see [user guide](./dap/UserGuide.md#inline-value)).

When the program stops, the language servers of the stopped file which support it (`inlineValueProvider`) are asked for the
inline values from the start of the file to the end of the stopped line, with the DAP stack frame id and the stopped location
as `context`. Each variable lookup (`InlineValueVariableLookup`) gives its variable a position: since IntelliJ shows one value
per variable, the value is shown at the last line, before or on the stopped line, where the language server names the variable.
The `InlineValueText` and `InlineValueEvaluatableExpression` inline values are ignored.

The language servers are waited for 2 seconds at most; a variable which they don't name is placed with the syntax
highlighting of the editor, as without a language server. A `workspace/inlineValue/refresh` asks the language servers again
for the inline values of the current stack frame of each stopped debug session.

A stopped file that no editor shows, as when its editor was closed while the program was stopped, is opened on the language
servers for the time of the request (`textDocument/didOpen`, then `textDocument/didClose`), as formatting does.

### Document Color

[textDocument/documentColor](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentColor) is implemented with the `codeInsight.inlayProviderFactory` extension point.
LSP4IJ registers [LSPColorProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/color/LSPColorProvider.java) for all languages associated with a language server with
[LSPInlayHintProvidersFactory](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/LSPInlayHintProvidersFactory.java), so it works out-of-the-box.

Here is an example with the [CSS language server](https://github.com/microsoft/vscode-css-languageservice) showing the color's declaration with a colored square:

![textDocument/documentColor](./images/lsp-support/textDocument_documentColor.png)

[textDocument/colorPresentation](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_colorPresentation) is implemented with 
the `ColorChooserService`:

![textDocument/colorPresentation](./images/lsp-support/textDocument_colorPresentation.gif)

### Completion Proposals

[textDocument/completion](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_completion) is implemented with 
[LSPCompletionContributor](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/completion/LSPCompletionContributor.java) class
declared with the
`completion.contributor` extension point. As this extension point supports `any` language, it works out-of-the-box.
When a language server returns an incomplete list (`isIncomplete: true`), or no items for a trigger character, typing further asks the language servers again instead of filtering the items they gave.
While the IDE indexes, only a user-defined language server which runs already is asked, and the one of a plugin which
turns it on with `isEnabledWhileIndexing` of the [LSP completion feature](./LSPApi.md#lsp-completion-feature), as for
the [hover](#hover).
When the token at the caret spans whitespace, such as a comment that a language plugin keeps as one token, or when the
token doesn't match the item, such as the annotation `---@diag` for the item `diagnostic`, a completion item without a
`textEdit` is matched against, and replaces, the word before the caret instead of the whole token: after
`foo.ba`, the item `foo.bar` replaces `foo.ba`, the item `bar` replaces `ba`, and after `---@diag`, the item
`diagnostic` replaces `diag`.
The items are matched as IntelliJ matches them, by their prefix or their camel humps. A language server which filters
its items fuzzily, as VS Code does, can have them matched fuzzily too, by setting `completion.useFuzzyMatching` to
`true` in its client configuration, or with `useFuzzyMatching` of its completion feature
(see [LSP Completion Feature](./LSPApi.md#lsp-completion-feature)): an item which contains the typed characters in
their order, the first one at the start of a word, as `toString` for `tsg`, is then shown after the other items.
When a language server preselects a completion item (`preselect: true`), that item is the one selected when the list
shows, as the specification asks. The order of the items doesn't change. An exact match of the typed text is selected
before it, and once the typed text filters it out, the first item is selected, as when no item is preselected. A
client feature can turn it off
(see [LSP Completion Feature](./LSPApi.md#lsp-completion-feature)).

A language server can give commit characters, which accept the selected item: those of the item (`commitCharacters`),
which `itemDefaults.commitCharacters` gives to the items of a list that have none, or else the `allCommitCharacters` of
the server. They add to the characters on which IntelliJ accepts an item, such as `.` or `(`, and never remove any. The
character which accepts an item, of the server or of IntelliJ, is typed after it. A character accepts an item only
when the list is focused, as when it is opened with the completion shortcut. An item inserted as a snippet which starts
a template, or moves the caret to a tab stop, doesn't type the character. A `(` which isn't a commit character of the
server isn't typed after an item whose text already has one, as `foo()`. A client feature can change the commit
characters (see [LSP Completion Feature](./LSPApi.md#lsp-completion-feature)).

The client declares `insertReplaceSupport`, so a language server can answer an item with an `InsertReplaceEdit`, which
has two ranges: `insert` stops at the caret and `replace` covers the whole word. With the caret in `foo|Bar`, the item
`fooBaz` gives `fooBazBar` when it is accepted with Enter, which inserts it, and `fooBaz` when it is accepted with Tab,
which replaces the word. An item with a plain `TextEdit` is applied as the language server gave it, with either key.

The defaults of a completion list (`itemDefaults`) apply to each item which doesn't have the value: its edit range, its
insert text format and mode, its `data` and its commit characters. The `data` and the commit characters of an item
replace the defaults, unless the `applyKind` of the list (LSP 3.18) asks to merge them: the commit characters are then
the union of both, and the fields of the item's `data` object replace those of the default `data` object, without
merging their nested fields. The `completionItem/resolve` of an item sends its merged `data`.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls) showing method completion:

![textDocument/completion](./images/lsp-support/textDocument_completion.png)

#### Completion item resolve

The [completionItem/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#completionItem_resolve) request is implemented to resolve:

 * the `documentation` property of a completionItem.

Here a sample with [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) completion item which resolves and shows `documentation` when the completion item is selected:

![completionItem/resolve/documentation](./images/lsp-support/completionItem_resolve_documentation.png)
 
 * the `detail` property of a completionItem.

Here a sample with [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) completion item which resolves and shows `detail` when the completion item is selected: 

![completionItem/resolve/detail](./images/lsp-support/completionItem_resolve_detail.png)

 * the `additionalTextEdits` property of a completionItem.

### Inline Completion

[textDocument/inlineCompletion](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#textDocument_inlineCompletion) is implemented with
[LSPInlineCompletionProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/kotlin/com/redhat/devtools/lsp4ij/features/inlineCompletion/LSPInlineCompletionProvider.kt) class
which integrates with IntelliJ's inline completion API to provide AI-assisted code completion via Language Server Protocol.

The provider uses debounced requests (300ms delay) to avoid excessive server calls during rapid typing, with immediate response for manual triggers.

The `context` of a request says how it was triggered:

 * `triggerKind` is `Invoked` when inline completion is called explicitly, and `Automatic` while typing.
 * While the completion popup shows a selected item, `selectedCompletionInfo` gives the range and the text that the
   item would insert, and the language servers are asked again when the selection changes. As LSP specifies, only the
   inline completions which replace the same range and start with that text are shown. A snippet item is not
   described, since inserting it can change its text.

An item is shown as new text at the caret, so:

 * As LSP specifies, it is shown only if the text which its `range` replaces, up to the caret, starts its `filterText`, or
   else its `insertText`: `console.log()` isn't suggested for `conole.`. If only the indentation differs, as spaces for a
   tab, the indentation of the document stays.
 * The text of its `range` after the caret stays where it is, and the new text is shown around it, as `a, b` before the `)`
   for `foo(a, b)` in place of `foo()`. An item without that text isn't shown, as it would remove it.

Once it is accepted:

 * A snippet (`insertText` with the kind `snippet`), which is shown with its placeholders, starts as a live template: Tab
   goes to its next tab stop.
 * The `command` of the item runs, as for a completion item: with `workspace/executeCommand` if the language server has the
   command, or else as an IntelliJ action. It doesn't run for an item which was accepted word by word, or typed, to its end.

Here is an example with the [Perl Language Server](./user-defined-ls/perl-lsp.md) showing inline completion:

![textDocument/inlineCompletion](./images/lsp-support/textDocument_inlineCompletion.gif)

### Signature Help

[textDocument/signatureHelp](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_signatureHelp) is implemented with
the `codeInsight.parameterInfo` extension point. By default, LSP4IJ registers the `codeInsight.parameterInfo` with 
[LSPParameterInfoHandler](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/signatureHelp/LSPParameterInfoHandler.java) class for `TEXT` and `textmate` languages:

```xml
<!-- LSP textDocument/signatureHelp -->
<codeInsight.parameterInfo
        id="LSPParameterInfoHandlerForTEXT"
        language="TEXT"
        implementationClass="com.redhat.devtools.lsp4ij.features.signatureHelp.LSPParameterInfoHandler"/>

<codeInsight.parameterInfo
        id="LSPParameterInfoHandlerForTextMate"
        language="textmate"
        implementationClass="com.redhat.devtools.lsp4ij.features.signatureHelp.LSPParameterInfoHandler"/>
```

If you use another language, you will have to declare `codeInsight.parameterInfo` with your language.
If `codeInsight.parameterInfo` for the language is already defined by another plugin or the IDE,
you can use `order="first"` to gain priority:

```xml
<codeInsight.parameterInfo
        id="YourID"
        language="YourLanguage"
        order="first"
        implementationClass="com.redhat.devtools.lsp4ij.features.signatureHelp.LSPParameterInfoHandler"/>
```

While the IDE indexes, only a user-defined language server which runs already is asked, and the one of a plugin which
turns it on with `isEnabledWhileIndexing` of the [LSP signatureHelp feature](./LSPApi.md#lsp-signatureHelp-feature), as
for the [hover](#hover).

While the popup is shown, a change of the text or of the caret asks the language servers again, as a retrigger
(`isRetrigger`, with the last reply as `activeSignatureHelp`), and the popup shows the signatures as the last reply
describes them:

 * The highlighted parameter of a signature is its own `activeParameter` (LSP4IJ declares `activeParameterSupport`),
   or else the `activeParameter` of the signature help, or else the first parameter. A value outside the signature's
   parameters highlights the first one too. An `activeParameter` which is `null`, in the signature or else in the
   signature help, highlights no parameter, as when the argument at the caret matches none (LSP 3.18, LSP4IJ declares
   `noActiveParameterSupport`); a row of a single parameter, as beside the completion, then shows all of them.
 * A signature without `parameters` shows its label, with no parameter highlighted.
 * Under the current signature, the popup shows the first paragraph of the current parameter's `documentation`, then
   the first paragraph of the signature's, in Markdown or plain text (LSP4IJ declares both in `documentationFormat`).
   The other signatures show no documentation.
 * A reply with other signatures replaces those of the popup, and a reply without signatures closes it.

Here is an example with the [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) showing signature help:

![textDocument/signatureHelp](./images/lsp-support/textDocument_signatureHelp.gif)

### Folding range

[textDocument/foldingRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_foldingRange) is implemented with
the `lang.foldingBuilder` extension point. By default, LSP4IJ registers the `lang.foldingBuilder` with
[LSPFoldingRangeBuilder](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/foldingRange/LSPFoldingRangeBuilder.java) class for `TEXT` and `textmate` languages:

```xml
<!-- LSP textDocument/folding -->
<lang.foldingBuilder id="LSPFoldingBuilderForText"
                     language="TEXT"
                     implementationClass="com.redhat.devtools.lsp4ij.features.foldingRange.LSPFoldingRangeBuilder"
                     order="first"/>

<lang.foldingBuilder id="LSPFoldingBuilderForTextMate"
                     language="textmate"
                     implementationClass="com.redhat.devtools.lsp4ij.features.foldingRange.LSPFoldingRangeBuilder"
                     order="first"/>
```

If you use another language, you will have to declare `lang.foldingBuilder` with your language.

Here is an example with the [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) showing folding:

![textDocument/foldingRange](./images/lsp-support/textDocument_foldingRange.gif)

#### Automatic code folding

LSP4IJ's folding range support also includes the ability to designate certain folding ranges as _collapsed by default_
based on a combination of the IDE's **Code Folding** settings:

![Code Folding settings](./images/lsp-support/codeFoldingSettings.png)

and how the folding ranges are categorized by the language server via the `kind` attribute. By default, the following
folding ranges are folded by default:

* Those with `kind=imports` when **Imports** are configured to be folded by default in the IDE.
* Those with `kind=comment` found on the first line of a file when **File header** is configured to be folded by default in the IDE. 

Here is an example of collapse by default behavior with the [Java Language Server](https://github.com/eclipse-jdtls/eclipse.jdt.ls)
showing automatic folding of both the file header comment and imports when the file is opened:

![textDocument/foldingRange_collapseByDefault](./images/lsp-support/textDocument_foldingRange_collapseByDefault.gif)

### Selection range

[textDocument/selectionRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_selectionRange) is implemented with
the `extendWordSelectionHandler` extension point and used via the IDE's **Extend Selection** (**Ctrl+W** on Windows/Linux; **Opt+Up** on Mac) and **Shrink Selection** (**Ctrl+Shift+W** on Windows/Linux; **Opt+Down** on Mac) actions.

Here is an example with the [TypeScript Language Server](https://github.com/typescript-language-server/typescript-language-server) showing **Extend/Shrink Selection** using `textDocument/selectionRange`:

![textDocument/selectionRange](./images/lsp-support/textDocument_selectionRange.gif)

### Code block provider

LSP4IJ registers the an implementation of the `codeBlockProvider` extension point with
[LSPCodeBlockProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/codeBlockProvider/LSPCodeBlockProvider.java) for `TEXT` and `textmate` languages to provide block brace matching and easy navigation to
the beginning/end of the containing block. For maximum flexibility in the absence of a true AST in the LSP client, code
blocks are derived from `textDocument/selectionRange` first and, failing that, from `textDocument/foldingRange`.

As with other language-specific EP implementations, if you use another language, you will have to declare
`codeBlockProvider` with your language.

Below is an example with the [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) showing code
block functionality. The IDE's Presentation Assistant shows the default keyboard shortcuts for each supported operating
system to trigger these actions.

![codeBlockProvider](./images/lsp-support/codeBlockProvider.gif)

### Publish Diagnostics

[textDocument/publishDiagnostics](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_publishDiagnostics) is implemented with an `externalAnnotator` extension point. As this extension point supports `any` language, it works out-of-the-box.

Here is an example with the [Qute language server](https://github.com/redhat-developer/quarkus-ls/tree/master/qute.ls) reporting errors:

![textDocument/publishDiagnostics](./images/lsp-support/textDocument_publishDiagnostics.png)

The message of a diagnostic can be Markdown: LSP4IJ announces `textDocument.diagnostic.markupMessageSupport`, which
guards the messages of published and [pulled](#pull-diagnostics) diagnostics alike. The tooltip renders the Markdown,
and the places which show plain text, like the Project Errors of the Problems window, show it without the markup.

### Pull Diagnostics

[textDocument/diagnostic](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_pullDiagnostics) 
is consumed after a [textDocument/didOpen](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_didOpen) and [textDocument/didChange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_didChange)
with debounce and refresh the LSP diagnostics  `externalAnnotator`.

 * Each request sends the result ID of the last report as `previousResultId`, so that the language server can answer
   with an `unchanged` report when the diagnostics it gave are still accurate. An `unchanged` report keeps them.
 * The `relatedDocuments` of a report of either kind update the diagnostics of those documents, for a language where
   code in one file can produce diagnostics in a file it depends on. A related document with an `unchanged` report
   keeps its diagnostics.

### Workspace Diagnostics

Workspace diagnostics start automatically when a server advertises
`diagnosticProvider.workspaceDiagnostics`, including dynamic registrations.
LSP4IJ consumes full, unchanged and streamed partial reports, retains result IDs,
and reissues completed requests with a short delay. Outdated requests rejected
with `ContentModified` are retried after the same delay. A diagnostic refresh cancels
and restarts the workspace pull; stopping the server cancels outstanding work.
Unregistering a provider clears its diagnostics from open and closed files while
retaining other providers, including an active document pull provider with the same
identifier. Replacing a document cache restarts only providers with affected cached
results or pending matches. Other workspace requests continue, filtering reports
for the replaced cache until their next pull. Asynchronous document matching does not block refresh,
unregistration or shutdown; late matches cannot publish after cancellation. A failed matcher
rejects only that file report, allowing remaining reports and pulls to continue.
Workspace reports honor server file mappings and synchronous/asynchronous
DocumentMatchers before updating diagnostics; filtering never starts a server
or connects a document. Unchanged reports reuse successful matching for retained
results until that file's content or path, server definitions or mappings change, or a
diagnostic refresh is requested. Full reports always run matching. A change
during asynchronous matching allows one recheck before publication. A file
that keeps changing is left for the next pull, allowing other queued reports
to proceed without publishing stale matches. Match entries are discarded
together with their result IDs.
Workspace reports update closed-file diagnostics. For open files handled by the
same document diagnostic provider, a fresh workspace report triggers a document
pull so current editor diagnostics take precedence over slower workspace results.

### Code Action

Here is an example featuring the [Clojure LSP](./user-defined-ls/clojure-lsp.md), which offers code actions:

 * Quickfix code action (at the top): This type of code action is facilitated by registering a `quick fix within the IntelliJ annotation`.
 * Other code actions such as refactoring (at the bottom): These kinds of code actions are handled using `Intentions`.

![textDocument/codeAction](./images/lsp-support/textDocument_codeAction.png)

For the last type of code action, you can enable/disable them using the `Intentions / Language Server` preference setting.

![Language Server Intentions](./images/lsp-support/textDocument_codeAction_intentions.png)

`LSP Refactorings…` shows the refactorings alone, in a popup by their kind, as `Extract` and `Inline`: in the `Refactor` menu, in the one of the editor's context menu, and in `Refactor This`. LSP4IJ asks the language servers once you choose it, for the kinds of refactorings which they list, or for `refactor` if they list none, with the trigger kind `Invoked`, for the selection or the caret, and with the diagnostics there, so that the menu doesn't wait for them. The entry is hidden in a file without a language server, and in one whose language servers list other kinds of code actions only. A disabled refactoring is marked as not available here, and choosing it shows the reason.

LSP4IJ declares the `isPreferredSupport` and `disabledSupport` client capabilities of code actions:

 * A code action which the language server marks as preferred (`isPreferred`) has a high priority, so that IntelliJ lists it before the other quick fixes of the same diagnostic, or before the other intentions of the language server.
 * A disabled code action (`disabled`) stays in the list. Choosing it shows the reason given by the language server, and neither its edit nor its command is applied.

LSP4IJ also declares the kinds of code actions that it names, `refactor.move` among them. Code action kinds are hierarchical: the intention action family name of a sub-kind, such as `refactor.move.newFile`, is the name of its nearest parent kind that LSP4IJ knows.

LSP4IJ declares the `documentationSupport` client capability (LSP 3.18): a language server can give documentation for kinds of code actions (`CodeActionOptions.documentation`), in its capabilities or in a code action registration, each with a command that shows it. LSP4IJ shows it as a "Learn more" entry after the quick fixes or the intentions of the language server, as VS Code does:

 * The entry shows the documentation of the first code action whose kind is documented, or a sub-kind of a documented kind. Of the documented kinds that contain it, the most specific is shown: for `refactor.extract.function`, the documentation of `refactor.extract` rather than that of `refactor`.
 * At most one entry is shown for the code actions of a language server, as LSP says.
 * Its text is the title of the command, or "Learn more about" its kind when the command has no title. Choosing it executes the command.

LSP4IJ declares the `tagSupport` client capability with the `LLMGenerated` tag (LSP 3.18): the text of a code action that the language server tags as generated by an LLM ends with "(AI-generated)", in the quick fixes and in the intentions. It is applied as any other code action, and its family name, which the intention settings and statistics use, stays that of its kind.

An intention's `textDocument/codeAction` request that the language server doesn't answer, as it cancels it itself (`ServerCancelled`, `RequestCancelled`) or finds its content modified (`ContentModified`), gives none of its code actions, and the next check of the intentions sends it again, as the one after the highlighting restarts when the language server publishes new diagnostics. It asks only that language server again, and keeps the answers of the others. An answer, with or without code actions, or with another error, is kept until the caret or the text changes.

The `textDocument/codeAction` requests that Show Context Actions (Alt+Enter) makes while it runs, for the intentions and the quick fixes at the caret, have the trigger kind `Invoked`. They are sent also when LSP4IJ has the answer to an automatic request for the same range, once each time you ask, since a language server can answer an automatic request with less, as before its first build of a project. The checks made after the action, as the highlighting restarts, keep that answer while the caret and the text stay as they are. The requests made as the caret moves, as the highlighting shows the quick fixes of a diagnostic, or for the tooltip of a diagnostic, have `Automatic`. A language server that doesn't answer the request that you ask for, answers it with an error, or fails it, keeps the code actions that it gave before at the same caret and for the same text, and so does a check that gives way to a write action before the answer comes. A click on the light bulb shows the code actions found as the caret moved, as the light bulb of VS Code does, and sends no request.

### Rename

[textDocument/rename](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_rename) is implemented with [LSPRenameHandler](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/rename/LSPRenameHandler.java) class 
declared with the `renameHandler` extension point.

Here is an example with the [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) showing rename of function name:

![textDocument/rename](./images/lsp-support/textDocument_rename.gif)

### Change annotations

A workspace edit can annotate its changes ([ChangeAnnotation](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#changeAnnotation), LSP 3.16), and ask you to confirm some of them before they are applied (`needsConfirmation`), as [rust-analyzer](https://rust-analyzer.github.io/) does for a change outside the workspace, such as in the sources of a dependency. LSP4IJ announces `changeAnnotationSupport` (with `groupsOnLabel`), and `honorsChangeAnnotations` for rename and code actions:

* When a rename, a code action or `workspace/applyEdit` has changes to confirm, a dialog shows them by label, each label checked, with the number of its changes and their files, and the annotation's description as tooltip.
* **Apply** applies the checked labels and the changes that don't need confirmation; the changes of an unchecked label are left out.
* **Cancel** applies nothing: the rename doesn't happen, the code action's command isn't executed, and `workspace/applyEdit` answers `applied: false`. A `workspace/applyEdit` whose labels you uncheck still answers `applied: true`, as VS Code does.
* The edit of `workspace/willCreateFiles`, `willRenameFiles` and `willDeleteFiles` is applied while IntelliJ changes the files, when no dialog can open: its changes to confirm are left out, and a warning is logged.

### Linked Editing Range

[textDocument/linkedEditingRange](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_linkedEditingRange) is implemented with
[LSPLinkedEditingRangeSynchronizer](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/linkedEditingRange/LSPLinkedEditingRangeSynchronizer.java),
which edits linked ranges together while typing, as IntelliJ edits the start and the end tag of an HTML element.

When the caret stops in an editor, the language servers of the file which support it (`linkedEditingRangeProvider`) are asked for
the ranges linked at the caret, such as the declaration and the uses of a local variable. A text typed in the range with the
caret is then copied into the other ranges by the same command, so that one undo reverts them all. The edited range must match
the `wordPattern` of the ranges, or, when the language server gives none, VS Code's default word definition, which excludes
whitespace and punctuation. A text which doesn't match, a change outside the range, a second caret and a caret which leaves the
range stop the linked editing until the caret stops again.

Linked editing is off by default, as in VS Code (`editor.linkedEditing`). A user can turn it on for every language
server which supports it in `Settings | Editor | General | Smart Keys`, under `Language Servers`, beside XML's
`Simultaneous <tag></tag> editing`. A client can turn it off for its language server with
[LSPLinkedEditingRangeFeature](./LSPApi.md#lsp-linkededitingrange-feature).

### Moniker

[textDocument/moniker](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_moniker) gives the text of `Copy LSP Qualified Name` (see the [user guide](./UserGuide.md#copy-lsp-qualified-name)), which LSP4IJ asks for in a background task once you choose it:

 * If the language server supports `textDocument/definition`, LSP4IJ asks for the moniker of the definition of the symbol at the caret, as a language server can give the word alone for a call, or even for a keyword. A file which no editor shows is opened in the language server for the time of the request. Without a definition there is no name. If the language server doesn't support definitions, LSP4IJ asks at the caret. It also asks there if the definition has no moniker, but then takes only one which is unique in a wider scope than the project, as the word alone is none.
 * Of several monikers, the one which is unique in the widest scope is copied: `global`, `scheme`, `group`, then `project`. A moniker which is unique in its `document` only is ignored.
 * Of several language servers, the first one which gives a name is taken.

A plugin turns it off, or changes the text, with the [LSP moniker feature](./LSPApi.md#lsp-moniker-feature).

### Formatting

[textDocument/formatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_formatting) / [textDocument/rangeFormatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_rangeFormatting) are implemented with 
[LSPFormattingOnlyService](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/formatting/LSPFormattingOnlyService.java) /
[LSPFormattingAndRangeBothService](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/formatting/LSPFormattingAndRangeBothService.java) with the `formattingService` extension point.

When IntelliJ formats several ranges of a file at once, as **Reformat Code** does with **Only VCS changed text**, a language server
which supports `textDocument/rangesFormatting` (LSP 3.18) formats them all with one request. Any other language server formats them
one after the other with `textDocument/rangeFormatting`, and two ranges whose edits overlap are formatted again as one range.

A file without an open editor, as when **Reformat Code** runs on a directory, is opened on the language servers which
can format it for the time of the request (`textDocument/didOpen`, then `textDocument/didClose`), and formatted as an
open one. A reply which comes after the document changed, or after the request was cancelled, is ignored.

Pasted text is formatted with `textDocument/rangeFormatting` when **Reformat on paste** in
**Settings | Editor | General | Smart Keys** is **Reformat block** (since LSP4IJ 0.31.3 also in a file whose language has
no formatter in the IDE, as a TextMate file, in which IntelliJ only indents the text otherwise).

### On-Type Formatting

#### Server-side on-type formatting

[textDocument/onTypeFormatting](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_onTypeFormatting) is implemented with 
[LSPServerSideOnTypeFormattingTypedHandler](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/formatting/LSPServerSideOnTypeFormattingTypedHandler.java) (`typedHandler`extension point) and
[LSPServerSideOnTypeFormattingEnterHandler](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/formatting/LSPServerSideOnTypeFormattingEnterHandler.java) (`enterHandlerDelegate` extension point).

Here is an example with the [Java Language Server](https://github.com/eclipse-jdtls/eclipse.jdt.ls) showing automatic formatting of a code block when the close brace for a surrounding conditional statement is typed:

![textDocument/onTypeFormatting](./images/lsp-support/textDocument_onTypeFormatting.gif)

If desired &mdash; for example, for those who want to control when formatting is performed &mdash; server-side/LSP-based
on-type formatting can be disabled via client configuration as follows:

```json
{
  "format": {
    "onTypeFormatting": {
      "serverSide": {
        "enabled": false
      }
    }
  }
}
```

#### Client-side on-type formatting

Not all language servers support server-side on-type formatting, and those that do may be limited in the characters
that trigger the feature. To provide an improved editor experience for users of such language servers, LSP4IJ also
includes support for _client-side on-type formatting_. Client-side on-type formatting can be enabled via client
configuration with the following settings:

* `format.onTypeFormatting.clientSide.formatOnCloseBrace` - When set to `true`, formatting is automatically applied when a close brace character is typed. Defaults to `false`.
* `format.onTypeFormatting.clientSide.formatOnCloseBraceCharacters` - Specifies the exact characters that should treated as a close brace character for purposes of client-side on-type formatting. Defaults to the close brace characters for the language, typically `}`, `]`, and `)`.
* `format.onTypeFormatting.clientSide.formatOnCloseBraceScope` - Specifies the scope that should be formatted when a close brace is typed. Valid values are `CODE_BLOCK` and `FILE`. Defaults to `CODE_BLOCK`.
* `format.onTypeFormatting.clientSide.formatOnStatementTerminator` - When set to `true`, formatting is automatically applied when a statement terminator character is typed. Defaults to `false`.
* `format.onTypeFormatting.clientSide.formatOnStatementTerminatorCharacters` - Specifies the exact characters that should treated as a statement terminator character for purposes of client-side on-type formatting. Defaults to the statement terminator characters of the language, `statementTerminatorCharacters` in the client configuration, which are empty by default: one of them must be set if `formatOnStatementTerminator` is enabled.
* `format.onTypeFormatting.clientSide.formatOnStatementTerminatorScope` - Specifies the scope that should be formatted when a statement terminator is typed. Valid values are `STATEMENT`, `CODE_BLOCK` and `FILE`. Defaults to `STATEMENT`. The other values are most useful for language servers that do not support range formatting or yield incorrect results for range formatting.
* `format.onTypeFormatting.clientSide.formatOnCompletionTrigger` - When set to `true`, formatting is automatically applied when a completion trigger character is typed. Defaults to `false`.
* `format.onTypeFormatting.clientSide.formatOnCompletionTriggerCharacters` - Specifies the exact characters that should treated as a completion trigger character for purposes of client-side on-type formatting. Defaults to the completion trigger characters specified by the language server.
* Note that there is no configurable scope for completion trigger-based formatting. Exactly the type completion trigger character is formatted. As above, support for this may vary by language server.

Note that `FILE` scope is most useful for language servers that do not support range formatting properly or at all, but
of course it results in reformatting of the entire file when a corresponding trigger character is typed. Usage of `FILE`
scope is therefore left to the discretion of the end user.

For example, the [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) does not support server-side on-type formatting at all, but
client-side on-type formatting can provide solid incremental formatting of JavaScript and TypeScript source files.
The TypeScript language server configuration template therefore includes the following default client-side on-type
formatting configuration:

```json
{
  "statementTerminatorCharacters": ";",
  "format": {
    "onTypeFormatting": {
      "clientSide": {
        "formatOnCloseBrace": true,
        "formatOnStatementTerminator": true,
        "formatOnCompletionTrigger": true
      }
    }
  }
}
```

Here is an example of client-side on-type formatting with that configuration showing automatic indentation of a
statement continuation when the completion trigger character `.` is typed and automatic formatting of an entire code
block when the closing brace character `}` is typed for a surrounding conditional statement:

![Client-side on-type formatting](./images/lsp-support/clientSideOnTypeFormatting.gif)

#### Server-side / client-side on-Type formatting relationship

If server-side on-type formatting is supported by the language server and enabled _and_ client-side on-type formatting
is enabled for specific trigger characters, _only client-side on-type formatting will be applied_ when those specific
trigger characters are typed.

### Show Message

[window/showMessage](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_showMessage) supports Markdown messages and their links.
Since LSP4IJ 0.31.1, each link of a message is an action under the notification, labelled with the text of the link,
which stays in the message: a web page opens in the browser, a mail address in the mail application, and a local file
in the application of the system. A link of another kind, as a `command:` URI, stays text.

Here is an example with [Rust Analyzer](https://rust-analyzer.github.io/) reporting an error:

```json
{
  "type": 1,
  "message": "Failed to discover workspace.\nConsider adding the `Cargo.toml` of the workspace to the [`linkedProjects`](https://rust-analyzer.github.io/manual.html#rust-analyzer.linkedProjects) setting.\n\nFailed to load workspaces."
}
```
is rendered as a `Balloon` notification, whose `linkedProjects` action opens the page of the setting:

![window/showMessage](./images/lsp-support/window_showMessage.png)

You can change the notification behavior of `LSP/window/showMessage` by using the standard UI `Notifications` preferences :

![window/showMessage Notification](./images/lsp-support/window_showMessage_Notification.png)

Language server start errors use the separate `LSP4IJ language server start errors` notification group, which is a sticky balloon by default and can be configured independently in `Settings | Appearance & Behavior | Notifications`. This group includes failed starts, servers that aren't installed, failures of checks before a start, and servers that stop unexpectedly (shown as “Cannot start server”). Because the group is separate, notification settings for `LSP/window/showMessage`—such as “No popup”—don't apply to these notifications; request errors reported through `LSP/window/showMessage` remain in that group.

The error reporting of a language server, which its `Debug` tab sets and which `Disable error reporting` and `Report error in log` of an error notification change, applies to its start errors as to its request errors: `None` shows no notification, and `In log` writes the error in the log instead. The notifications of a server that isn't installed, and of a check before a start that fails, say what fixes the start, so they are always shown, without these two actions.

### Show Message Request

[window/showMessageRequest](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_showMessageRequest) is supported.

Here is an example with [Scala Language Server (MetaLS)](./user-defined-ls/metals.md) reporting a message request:

```json
{
  "actions": [
    {
      "title": "Create .scalafmt.conf"
    },
    {
      "title": "Run anyway"
    },
    {
      "title": "Not now"
    }
  ],
  "type": 1,
  "message": "No .scalafmt.conf file detected. How would you like to proceed:"
}
```
is rendered as a `Sticky balloon` notification:

![window/showMessageRequest](./images/lsp-support/window_showMessageRequest.png)

You can change the notification behavior of `LSP/window/showMessageRequest` by using the standard UI `Notifications` preferences :

![window/showMessageRequest Notification](./images/lsp-support/window_showMessageRequest_Notification.png)

### Semantic Tokens

Before you start reading this section, please read the [User Guide](UserGuide.md#semantic-tokens-support) to configure support for semantic tokens.

The semantic tokens support:

 * uses the [textDocument/semanticTokens/full](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#semanticTokens_fullRequest) LSP request,
and [textDocument/semanticTokens/range](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#semanticTokens_rangeRequest),
for the range of the whole file, with a language server that has semantic tokens for a range only.
 * uses the [textDocument/semanticTokens/full/delta](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#semanticTokens_deltaRequest)
LSP request with a language server that has it (`full: { delta: true }`), once it has answered with a `resultId`: it
sends that `resultId` as `previousResultId`, and applies the edits of the answer to the tokens of that answer. As in
VS Code, the `start` of each edit is an index in those tokens, and the edits apply in the order of their starts. Edits
that don't fit those tokens are a bug of the language server: LSP4IJ logs a warning, and asks for the full tokens
instead. An answer without a `resultId`, an error, and a restart of the language server make the next request a full
one. The client capabilities declare `requests.full.delta`.
 * asks, at the first highlighting of a file that is not visible whole, for the semantic tokens of the visible range,
when those of the whole file haven't come after 100 ms, as VS Code does, from language servers that have both
`textDocument/semanticTokens/full` and `textDocument/semanticTokens/range`. If they come first, the file shows them, and
its highlighting restarts once the semantic tokens of the whole file come, which replace them. The visible range is the
priority range of IntelliJ's highlighting. Later highlightings show the colors shown last while they wait, and don't ask
for the visible range.
 * declares the standard token types (and `label`), the ten standard token modifiers, `multilineTokenSupport`,
`serverCancelSupport` and the `relative` format in the client capabilities.
 * sends a request that the language server cancels itself (`ServerCancelled`), or answers with `ContentModified`, again,
after 100, 200 and 400 ms: at most three times.
 * keeps the colors that a file shows when a request fails, is cancelled, or isn't answered yet: an error of the language
server, or a cancellation, doesn't remove them. The next highlighting pass asks again for a cancelled request, or one
that failed without an answer of the language server, whose failure is logged; a request that the language server
answered with an error is kept until the file changes, or the language server sends `workspace/semanticTokens/refresh`,
so that its error isn't reported again at each restart of the highlighting. If the file has changed since the colors were computed, a token keeps its color
only if its text hasn't changed and doesn't touch a change: typing next to an identifier changes the identifier.
 * applies a [workspace/semanticTokens/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#semanticTokens_refreshRequest)
by restarting, within 300 ms, the highlighting of the files of the language server open in an editor, which the
refreshes of other features don't postpone.
 * shows, for a file with several language servers that have semantic tokens, the tokens of the first one, in the order
of the mappings of their definitions, which answers with semantic tokens (as VS Code shows those of one provider): an
answer with no tokens, null or an empty list, lets the next one's be used. When a language server before it gives no
answer, or answers with an error, the file keeps the colors it shows, as VS Code does, instead of taking those of a later
language server. The tokens of several language servers are not merged.
 * strikes through a token with the modifier `deprecated`, on top of its color.
 * highlights all the tokens of overlapping ones, which a language server may send although LSP4IJ doesn't declare
`overlappingTokenSupport`: in a file with its own PSI as in one without.
 * decodes an answer once, for all the highlighting passes that show it, and finds the tokens of a PSI element, or of an
offset in a file without its own PSI, by a binary search: nothing is kept per character of the file.
 * highlights a file with several PSI roots, as a template language's file has, once, and an injected fragment shows no
semantic tokens of its own: the semantic tokens are those of the whole document.
 * waits for the answer of the language server in the highlighting pass, which a write action interrupts, as for other
features: the pass runs again once the write action is done (see [#2017](https://github.com/redhat-developer/lsp4ij/issues/2017)).
 * uses the [IntelliJ Semantic Highlighting support](https://plugins.jetbrains.com/docs/intellij/syntax-highlighting-and-error-highlighting.html#semantic-highlighting) 
by implementing [HighlightVisitor](https://github.com/JetBrains/intellij-community/blob/master/platform/analysis-impl/src/com/intellij/codeInsight/daemon/impl/HighlightVisitor.java)
with the [LSPSemanticTokensHighlightVisitor](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/semanticTokens/LSPSemanticTokensHighlightVisitor.java) class.
 * Use [SemanticTokensColorsProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/semanticTokens/SemanticTokensColorsProvider.java) API to get TextAttributesKey from tokenType, tokenModifiers.
 * By default, LSP4IJ, uses the [DefaultSemanticTokensColorsProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/semanticTokens/DefaultSemanticTokensColorsProvider.java)
but you can use your own provider with the [semanticTokensColorsProvider extension point](./DeveloperGuide.md#semantic-tokens-colors-provider). 
 
#### DefaultSemanticTokensColorsProvider

The following table lists the currently predefined mappings:

 * the `Semantic token types` column shows the standard LSP Semantic token types. 
 * the `Semantic modifiers types` column shows the standard LSP Semantic modifier types. 
 * the `SemanticTokensHighlightingColors` column defines the `TextAttributesKey` constants declared in the LSP4IJ `SemanticTokensHighlightingColors` class.
 * the `DefaultLanguageHighlighterColors` column defines the standard `TextAttributesKey` used by IntelliJ that `SemanticTokensHighlightingColors` inherits.

| Semantic token types | Semantic modifier types | SemanticTokensHighlightingColors | (inherited from) DefaultLanguageHighlighterColors |
|----------------------|-------------------------|----------------------------------|---------------------------------------------------|
| namespace            | definition              | NAMESPACE_DECLARATION            | CLASS_NAME                                        |
| namespace            | declaration             | NAMESPACE_DECLARATION            | CLASS_NAME                                        |
| namespace            |                         | NAMESPACE                        | CLASS_REFERENCE                                   |
| class                | definition              | CLASS_DECLARATION                | CLASS_NAME                                        |
| class                | declaration             | CLASS_DECLARATION                | CLASS_NAME                                        |
| class                |                         | CLASS                            | CLASS_REFERENCE                                   |
| enum                 |                         | ENUM                             | CLASS_NAME                                        |
| interface            |                         | INTERFACE                        | INTERFACE_NAME                                    |
| struct               |                         | STRUCT                           | CLASS_NAME                                        |
| typeParameter        |                         | TYPE_PARAMETER                   | PARAMETER                                         |
| type                 |                         | TYPE                             | CLASS_NAME                                        |
| parameter            |                         | PARAMETER                        | PARAMETER                                         |
| variable             | static + readonly       | STATIC_READONLY_VARIABLE         | CONSTANT                                          |
| variable             | static                  | STATIC_VARIABLE                  | STATIC_FIELD                                      |
| variable             | readonly                | READONLY_VARIABLE                | LOCAL_VARIABLE                                    |
| variable             |                         | VARIABLE                         | LOCAL_VARIABLE                                    |
| property             | static + readonly       | STATIC_READONLY_PROPERTY         | CONSTANT                                          |
| property             | static                  | STATIC_PROPERTY                  | STATIC_FIELD                                      |
| property             | readonly                | READONLY_PROPERTY                | INSTANCE_FIELD                                    |
| property             |                         | PROPERTY                         | INSTANCE_FIELD                                    |
| enumMember           |                         | ENUM_MEMBER                      | STATIC_FIELD                                      |
| decorator            |                         | DECORATOR                        | METADATA                                          |
| event                |                         | EVENT                            | PREDEFINED_SYMBOL                                 |
| function             | defaultLibrary          | DEFAULT_LIBRARY_FUNCTION         | STATIC_METHOD                                     |
| function             | definition              | FUNCTION_DECLARATION             | FUNCTION_DECLARATION                              |
| function             | declaration             | FUNCTION_DECLARATION             | FUNCTION_DECLARATION                              |
| function             |                         | FUNCTION                         | FUNCTION_CALL                                     |
| method               | defaultLibrary          | DEFAULT_LIBRARY_FUNCTION         | STATIC_METHOD                                     |
| method               | definition              | METHOD_DECLARATION               | FUNCTION_DECLARATION                              |
| method               | declaration             | METHOD_DECLARATION               | FUNCTION_DECLARATION                              |
| method               | static                  | STATIC_METHOD                    | STATIC_METHOD                                     |
| method               |                         | METHOD                           | FUNCTION_CALL                                     |
| macro                |                         | MACRO                            | KEYWORD                                           |
| label                |                         | LABEL                            | LABEL                                             |
| comment              |                         | COMMENT                          | LINE_COMMENT                                      |
| string               |                         | STRING                           | STRING                                            |
| keyword              |                         | KEYWORD                          | KEYWORD                                           |
| number               |                         | NUMBER                           | NUMBER                                            |
| regexp               |                         | REGEXP                           | VALID_STRING_ESCAPE                               |
| modifier             |                         | MODIFIER                         | KEYWORD                                           |
| operator             |                         | OPERATOR                         | OPERATION_SIGN                                    |

Of the token modifiers, `declaration`, `definition`, `static`, `readonly` and `defaultLibrary` change the color as the table
shows, and `deprecated` strikes the token through; the others don't change it. `defaultLibrary`, a symbol of the default
library, decides the color whatever the other modifiers: `DEFAULT_LIBRARY_FUNCTION` for a function or a method, and
`DEFAULT_LIBRARY_SYMBOL`, which inherits `PREDEFINED_SYMBOL`, as IntelliJ colors built-in names, for a namespace, class,
enum, interface, struct, type, variable or property, such as `console` and `Math` in TypeScript, or `int` in Go.

A custom token type is colored as the standard type that it specializes, with the colors that the table gives for its
modifiers, when LSP4IJ knows it: the custom types below. Those of rust-analyzer and jdtls, and their standard types, come
from the VS Code extensions of these language servers (`contributes.semanticTokenTypes`, whose super types VS Code's
themes fall back to); `member` and `identifier` are what typescript-language-server and SourceKit-LSP send. The semantic
tokens file view provider classifies them as their standard types too.

| Custom token type                                | Language server | Colored as                                                                                            |
|--------------------------------------------------|-----------------|-------------------------------------------------------------------------------------------------------|
| `builtinType`, `typeAlias`, `union`              | rust-analyzer   | type                                                                                                  |
| `const`, `static`                                | rust-analyzer   | variable                                                                                              |
| `procMacro`                                      | rust-analyzer   | macro                                                                                                 |
| `toolModule`                                     | rust-analyzer   | decorator                                                                                             |
| `boolean`, `selfKeyword`, `selfTypeKeyword`      | rust-analyzer   | keyword                                                                                               |
| `character`                                      | rust-analyzer   | string                                                                                                |
| `arithmetic`, `bitwise`, `comparison`, `logical` | rust-analyzer   | operator                                                                                              |
| `record`                                         | jdtls           | class                                                                                                 |
| `recordComponent`                                | jdtls           | parameter                                                                                             |
| `annotationMember`                               | jdtls           | method                                                                                                |
| `annotation`                                     | jdtls           | decorator: vscode-java declares the super type `type`, but colors annotations as decorators, as IntelliJ does |
| `member`                                         | TypeScript      | method                                                                                                |
| `identifier`                                     | SourceKit       | variable                                                                                              |

`label` has a color of its own. Other custom types, such as the attributes, the punctuation and the format specifiers of
rust-analyzer, aren't colored.

If you need other mapping:

 * if you think it is a generic mapping, please create a contribution to define a new `SemanticTokensHighlightingColors` constants
 * if the mapping is specific to your language, use the [semanticTokensColorsProvider extension point](./DeveloperGuide.md#semantic-tokens-colors-provider) to define your own provider and mapping.

### Document Symbol

#### Structure View

The IDE's `lang.psiStructureViewFactory` extension point is implemented using [textDocument/documentSymbol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentSymbol). By default, LSP4IJ registers the `lang.psiStructureViewFactory` with
[LSPDocumentSymbolStructureViewFactory](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/documentSymbol/LSPDocumentSymbolStructureViewFactory.java) class for `TEXT` and `textmate` languages:

```xml
<!-- LSP textDocument/documentSymbol -->
<lang.psiStructureViewFactory
        id="LSPDocumentSymbolStructureViewFactoryForText"
        language="TEXT"
        implementationClass="com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolStructureViewFactory"/>
<lang.psiStructureViewFactory
        id="LSPDocumentSymbolStructureViewFactoryForTextMate"
        language="textmate"
        implementationClass="com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolStructureViewFactory"/>
```

If you use another language, you will have to declare `lang.psiStructureViewFactory` with your language.
If `lang.psiStructureViewFactory` for the language is already defined by another plugin or the IDE,
you can use `order="first"` to gain priority:

```xml
<lang.psiStructureViewFactory
        id="YourID"
        language="YourLanguage"
        order="first"
        implementationClass="com.redhat.devtools.lsp4ij.features.documentSymbol.LSPDocumentSymbolStructureViewFactory"/>
```

Here is an example with [TypeScript Language Server](./user-defined-ls/typescript-language-server.md) 
which opens the standard `File Structure` with `Ctrl+F12` / `Cmd+F12` 
(also available with the `Navigate / File Structure` menu) to display TypeScript functions as symbols and navigate them easily:

You can also open the `Structure` view using the `View / Tool Windows / Structure` menu:

![textDocument/documentSymbol](./images/lsp-support/textDocument_documentSymbol.gif)

A deprecated symbol, with the tag `Deprecated` or the older `deprecated: true`, is struck out in the `Structure` view,
as a deprecated Java member is. The client declares the tag with `textDocument.documentSymbol.tagSupport`.

#### Breadcrumbs and Sticky Lines

The IDE's `breadcrumbsInfoProvider` extension point is also implemented using [textDocument/documentSymbol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_documentSymbol). LSP4IJ registers the extension point for all file types and languages but filters at runtime for those associated with configured language server definitions.

The feature is _enabled by default_ but can be disabled by overriding the respective feature flag either in code by overriding `LSPBreadcrumbsFeature#isEnabled()` (custom language server definitions) or client configuration (user-defined language server definitions).

Here is an example of breadcrumbs and sticky lines in TypeScript:

![textDocument/documentSymbol breadcrumbs](./images/lsp-support/textDocument_documentSymbol_breadcrumbs.gif)

### Call Hierarchy

[textDocument/prepareCallHierarchy](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_prepareCallHierarchy) is implemented with
the `callHierarchyProvider` extension point. By default, LSP4IJ registers the `callHierarchyProvider` with
[LSPCallHierarchyProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/callHierarchy/LSPCallHierarchyProvider.java) class for `TEXT` and `textmate` languages:

```xml
<!-- LSP textDocument/callHierarchy request support -->
<callHierarchyProvider
        language="TEXT"
        implementationClass="com.redhat.devtools.lsp4ij.features.callHierarchy.LSPCallHierarchyProvider" />
<callHierarchyProvider
        language="textmate"
        implementationClass="com.redhat.devtools.lsp4ij.features.callHierarchy.LSPCallHierarchyProvider" />
```

If you use another language, you will have to declare `callHierarchyProvider` with your language:

```xml
<callHierarchyProvider
        language="YourLanguage"
        implementationClass="com.redhat.devtools.lsp4ij.features.callHierarchy.LSPCallHierarchyProvider" />
```

After setting the cursor position in a file, you can view the Call Hierarchy using the `Navigate / Call Hierarchy` menu (or `Ctrl+Alt+H`).  
Below is an example of a call hierarchy using the [Go Language Server](./user-defined-ls/gopls.md):

![textDocument/callHierarchy](./images/lsp-support/textDocument_callHierarchy.png)

### Type Hierarchy

[textDocument/prepareTypeHierarchy](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_prepareTypeHierarchy) is implemented with
the `typeHierarchyProvider` extension point. By default, LSP4IJ registers the `typeHierarchyProvider` with
[LSPTypeHierarchyProvider](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/typeHierarchy/LSPTypeHierarchyProvider.java) class for `TEXT` and `textmate` languages:

```xml
<!-- LSP textDocument/typeHierarchy request support -->
<typeHierarchyProvider
        language="TEXT"
        implementationClass="com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPTypeHierarchyProvider" />
<typeHierarchyProvider
        language="textmate"
        implementationClass="com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPTypeHierarchyProvider" />
```

If you use another language, you will have to declare `typeHierarchyProvider` with your language:

```xml
<typeHierarchyProvider
        language="YourLanguage"
        implementationClass="com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPTypeHierarchyProvider" />
```

After setting the cursor position in a file, you can view the Type Hierarchy using the `Navigate / Type Hierarchy` menu (or `Ctrl+H`).

#### Go to Super

[typeHierarchy/supertypes](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#typeHierarchy_supertypes)
also implements `Navigate / Super Method` (`Ctrl+U`, `Cmd+U` on macOS) with the `codeInsight.gotoSuper` extension point:
it goes from the type at the cursor to its supertypes, which the language server gives for the items of
`textDocument/prepareTypeHierarchy` at the cursor. A single supertype is opened at once, and several are shown in a
popup. LSP4IJ registers it with
[LSPGoToSuperHandler](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/typeHierarchy/LSPGoToSuperHandler.java)
for `TEXT` and `textmate` languages. If you use another language, you will have to declare it with your language:

```xml
<codeInsight.gotoSuper
        language="YourLanguage"
        implementationClass="com.redhat.devtools.lsp4ij.features.typeHierarchy.LSPGoToSuperHandler" />
```

The type hierarchy of LSP has types only: a language server gives no supertypes for a method, so Go to Super doesn't go
to the method that a method overrides.

### Did Change Watched Files

[workspace/didChangeWatchedFiles](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didChangeWatchedFiles)
reports the changes to the files which match the file system watchers that a language server registers with
`client/registerCapability`, as the IntelliJ VFS reports them.

IntelliJ watches the files of the project. When a watcher names a directory outside the project, with the base of a
`RelativePattern` or the fixed start of an absolute glob pattern such as `/opt/sdk/lib/**/*.jar`, LSP4IJ watches that
directory too, so that the changes which other processes make there are reported:

 * IntelliJ's native file watcher watches the directory, with its subdirectories when the pattern descends into them,
   and the directory is loaded into the VFS.
 * The directory is refreshed every 2 seconds, and all of it is listed every 30 seconds, for the changes that the native
   file watcher misses.
 * A directory which doesn't exist yet is watched from its nearest existing parent until it is created.
 * A directory which is a symbolic link is not watched, and the symbolic links under a watched directory are not followed.

A watcher whose pattern names no directory, such as `**/*.java`, or names a directory in the project, needs nothing more.
The watchers of a language server are dropped when it stops, and a restarted language server registers its own.

### Workspace Symbol

[workspace/symbol](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_symbol) is implemented with the `gotoSymbolContributor` and `gotoClassContributor` extension points as appropriate for the symbol type(s). 

Here is an example with the [MicroProfile language server](https://github.com/eclipse/lsp4mp/tree/master/microprofile.ls) collecting JAX-RS endpoints:

![workspace/symbol](./images/lsp-support/workspace_symbol.gif)

A deprecated symbol, with the tag `Deprecated` or, for a `SymbolInformation`, the older `deprecated: true`, is struck
out in `Go to Symbol`, `Go to Class` and `Search Everywhere`. The client declares the tag with
`workspace.symbol.tagSupport`.

The `containerName` of a symbol, such as the class of a method, shows before the path of the symbol's file, as
`put  HashMap (src/HashMap.java)`, so that symbols of one name can be told apart. A qualified query, as
`HashMap.put`, is matched against the container of a symbol, as the language server writes it: `Point.distance` and
`Outline:Point.distance` both find `distance` in `Outline:Point`. For a symbol without a container, as before, `Go to
Symbol` matches the query against the path of the symbol's file, and `Go to Class` against its name only.

The client configuration of a user-defined language server turns its workspace symbols off, as when another plugin
already lists the symbols of the language, for example the Scala plugin next to Metals. `Go to Symbol`, `Go to Class`
and `Search Everywhere` then don't ask the language server, whose other features stay on (since LSP4IJ 0.31.2):

```json
{
  "workspaceSymbol": {
    "enabled": false
  }
}
```

A plugin turns them off by overriding `isEnabled` of its `LSPWorkspaceSymbolFeature`.

A language server which supports [workspaceSymbol/resolve](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_symbolResolve) (`resolveProvider`) can return a symbol whose location has a URI but no range, since the client declares that it resolves `location.range`. The range is then resolved when the symbol is opened.

### Text Document Content

[workspace/textDocumentContent](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_textDocumentContent)
lets a language server provide documents that are not files on disk, such as library sources, decompiled classes or
generated code, under the URI schemes it lists in its `workspace.textDocumentContent` capability, or registers
dynamically with `client/registerCapability`.

 * When a navigation result points to a URI with one of those schemes, its text is fetched with
   `workspace/textDocumentContent` before IntelliJ navigates there, and it opens in a read-only editor. The results
   that can point there are locations, such as a definition or a reference, workspace symbols, call and type hierarchy
   items, and document links. `file` URIs are never fetched.
 * [window/showDocument](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#window_showDocument)
   opens such a URI the same way.
 * The document keeps the server's URI. It is opened on the server with `textDocument/didOpen` under that URI, so the
   language features work in its editor.
 * On [workspace/textDocumentContent/refresh](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.18/specification/#workspace_textDocumentContentRefresh),
   the text is fetched again and the open editor shows it, without the document becoming modified.
 * The documents are closed when the language server stops, or when it unregisters their scheme. A request for their
   text times out after 10 seconds.
