## LSP Client Features

> [!NOTE]
> **API status**: the client features API, `LSPClientFeatures`, `EditorBehaviorFeature`, and the `LSP*Feature` classes
> with their base classes, is stable since LSP4IJ 0.31.1: it is no longer `@ApiStatus.Experimental`, and LSP4IJ keeps
> it compatible. Its part that is still experimental is marked `@ApiStatus.Experimental` itself:
> - `LSPClientFeatures#handleTelemetryEvent`, which is new in 0.31.1.
> - `LSPMonikerFeature`, with `LSPClientFeatures#getMonikerFeature` and `#setMonikerFeature`, which is new in 0.31.3.
>
> `LSPInlineCompletionFeature`, with `LSPClientFeatures#getInlineCompletionFeature` and `#setInlineCompletionFeature`,
> and `LSPCodeActionFeature#getDocumentation` are stable since LSP4IJ 0.31.2, as LSP 3.18, which they are for, is final.
>
> `LSPWorkspaceFolderFeature` has the API status of the workspace folder strategies, given in
> [Workspace folder strategies](./WorkspaceFolders.md).

The [LSPClientFeatures](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/client/features/LSPClientFeatures.java) API allows you to customize the behavior of LSP features, including:

- [LSP callHierarchy feature](#lsp-callhierarchy-feature)
- [LSP codeAction feature](#lsp-codeAction-feature)
- [LSP codeLens feature](#lsp-codeLens-feature)
- [LSP color feature](#lsp-color-feature)
- [LSP completion feature](#lsp-completion-feature)
- [LSP inlineCompletion feature](#lsp-inlineCompletion-feature)
- [LSP configuration feature](#lsp-configuration-feature)
- [LSP declaration feature](#lsp-declaration-feature)
- [LSP definition feature](#lsp-definition-feature)
- [LSP diagnostic feature](#lsp-diagnostic-feature)
- [LSP documentHighlight feature](#lsp-documentHighlight-feature)
- [LSP documentLink feature](#lsp-documentLink-feature)
- [LSP documentSymbol feature](#lsp-documentSymbol-feature)
- [LSP foldingRange feature](#lsp-foldingRange-feature)
- [LSP formatting feature](#lsp-formatting-feature)
- [LSP onTypeFormatting feature](#lsp-ontypeformatting-feature)
- [LSP selection feature](#lsp-selection-feature)
- [LSP hover feature](#lsp-hover-feature)
- [LSP implementation feature](#lsp-implementation-feature)
- [LSP inlayHint feature](#lsp-inlayHint-feature)
- [LSP inlineValue feature](#lsp-inlineValue-feature)
- [LSP linkedEditingRange feature](#lsp-linkededitingrange-feature)
- [LSP moniker feature](#lsp-moniker-feature)
- [LSP progress feature](#lsp-progress-feature) 
- [LSP references feature](#lsp-references-feature)
- [LSP rename feature](#lsp-rename-feature)
- [LSP semanticTokens feature](#lsp-semanticTokens-feature)
- [LSP signatureHelp feature](#lsp-signatureHelp-feature)
- [LSP typeDefinition feature](#lsp-typeDefinition-feature)
- [LSP typeHierarchy feature](#lsp-typehierarchy-feature)
- [LSP usage feature](#lsp-usage-feature)
- [LSP workspace symbol feature](#lsp-workspace-symbol-feature)
- [LSP workspace folder feature](#lsp-workspace-folder-feature)
- [LSP breadcrumbs feature](#lsp-breadcrumbs-feature)
- [LSP editor behavior feature](#lsp-editor-behavior-feature)
- [JSON-RPC communication feature](#json-rpc-communication-feature)
- [Custom launcher builder](#custom-launcher-builder)
- [Language server installer](#language-server-installer)

You can extend these default features by:

- Creating custom classes that extend the `LSP*Feature` classes (e.g., creating a class `MyLSPFormattingFeature` that extends the [LSPFormattingFeature](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/client/features/LSPFormattingFeature.java) to customize formatting support) and overriding specific methods to modify behavior.
- Registering your custom classes using `LanguageServerFactory#createClientFeatures()`.

```java
package my.language.server;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.jetbrains.annotations.NotNull;

public class MyLanguageServerFactory implements LanguageServerFactory {

    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        return new LSPClientFeatures()
                .setCompletionFeature(new MyLSPCompletionFeature()) // customize LSP completion feature
                .setDiagnosticFeature(new MyLSPDiagnosticFeature()) // customize LSP diagnostic feature
                .setFormattingFeature(new MyLSPFormattingFeature()); // customize LSP formatting feature         
    }
}
```

| API                                                          | Description                                                                                                                                                                                                                                                                                                                                                                                    | Default Behaviour |
|--------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------|
| boolean isEnabled(VirtualFile)                               | Returns `true` if the language server is enabled for the given file and `false` otherwise. An override should return `super.isEnabled(file)` for the files it enables, so that a language server with an installer stays disabled until it is installed.                                                                                                                                       | `true`, or, with an installer, `false` until the language server is installed |
| void initializeParams(InitializeParams)                      | This method is invoked just before [LanguageServer#initialize(InitializeParams)](https://github.com/eclipse-lsp4j/lsp4j/blob/651eb49e1f4cd90439808885ddaad0862b330908/org.eclipse.lsp4j/src/main/java/org/eclipse/lsp4j/services/LanguageServer.java#L50) <br/>to enable customization of the language server's initialization parameters (e.g., {@link InitializeParams#getWorkDoneToken()}). |                   |
| void handleServerStatusChanged(ServerStatus)                 | Callback invoked when language server status changed.                                                                                                                                                                                                                                                                                                                                          |                   |
| void handleTelemetryEvent(JsonElement)                       | Receives a `telemetry/event` notification of the language server, one at a time, in their order, and off the thread which reads its messages. Does nothing by default. See [Telemetry events](./DeveloperGuide.md#telemetry-events).                                                                                                                                                           |                   |
| URI getFileUri(VirtualFile file)                             | Returns the file Uri from the given virtual file and null otherwise (to use default `FileUriSupport.DEFAULT.getFileUri`).                                                                                                                                                                                                                                                                      | `null`            |
| VirtualFile findFileByUri(String fileUri)                    | Returns the virtual file found by the given file Uri and null otherwise (to use default `FileUriSupport.DEFAULT.findFileByUri`).                                                                                                                                                                                                                                                               | `null`            |
| boolean isCaseSensitive(PsiFile file)                        | Returns `true` if the language grammar for the given file is case-sensitive and `false` otherwise.                                                                                                                                                                                                                                                                                             | `false`           | 
| String getLineCommentPrefix(PsiFile file)                    | Returns the language grammar line comment prefix for the file.                                                                                                                                                                                                                                                                                                                                 |                   | 
| String getBlockCommentPrefix(PsiFile file)                   | Returns the language grammar block comment prefix for the file.                                                                                                                                                                                                                                                                                                                                |                   | 
| String getBlockCommentSuffix(PsiFile file)                   | Returns the language grammar block comment suffix for the file.                                                                                                                                                                                                                                                                                                                                |                   | 
| String getStatementTerminatorCharacters(PsiFile file)        | Returns the language grammar statement terminator characters for the file.                                                                                                                                                                                                                                                                                                                     |                   | 
| boolean keepServerAlive()                                    | Returns `true` if the server is kept alive even if all files associated with the language server are closed and `false` otherwise.                                                                                                                                                                                                                                                             | `false`           |
| boolean canStartServerWhileIndexing()                        | Returns `true` if the language server starts as soon as a file which it serves is selected, also while the IDE indexes, as when a project opens, and `false` if it starts only once the IDE has indexed. Return `true` for a language server which needs nothing that only the indexes know, such as the classes of the project. A user-defined language server returns its `startWhileIndexing`. Since 0.31.3.  | `false`           |
| boolean canStopServerByUser()                                | Returns `true` if the user can stop or disable the language server from the context menu of the LSP console, and restart it from the status bar while it starts or runs, and `false` otherwise.                                                                                                                                                                                                | `true`            |
| Project getProject()                                         | Returns the project.                                                                                                                                                                                                                                                                                                                                                                           |                   |
| LanguageServerDefinition getServerDefinition()               | Returns the language server definition.                                                                                                                                                                                                                                                                                                                                                        |                   |
| boolean isServerDefinition(@NotNull String languageServerId) | Returns `true` if the given language server id matches the server definition and `false` otherwise.                                                                                                                                                                                                                                                                                            |                   |
| ServerStatus getServerStatus()                               | Returns the server status.                                                                                                                                                                                                                                                                                                                                                                     |                   |
| LanguageServer getLanguageServer()                           | Returns the LSP4J language server.                                                                                                                                                                                                                                                                                                                                                             |                   |

```java
package my.language.server;

import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;

public class MyLSPClientFeatures extends LSPClientFeatures {

    @Override
    public boolean keepServerAlive() {
        // Kept alive the server even if all files associated with the language server are closed
        return true;
    }
}
```

```java
package my.language.server;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.jetbrains.annotations.NotNull;

public class MyLanguageServerFactory implements LanguageServerFactory {

    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        return new MyLSPClientFeatures() // customize LSP general features
                .setCompletionFeature(new MyLSPCompletionFeature()) // customize LSP completion feature
                .setDiagnosticFeature(new MyLSPDiagnosticFeature()) // customize LSP diagnostic feature
                .setFormattingFeature(new MyLSPFormattingFeature()); // customize LSP formatting feature         
    }
}
```

## LSP Base Feature

| API                                                          | Description                                                                                     | Default Behaviour |
|--------------------------------------------------------------|-------------------------------------------------------------------------------------------------|-------------------|
| Project getProject()                                         | Returns the project.                                                                            |                   |
| LanguageServerDefinition getServerDefinition()               | Returns the language server definition.                                                         |                   |
| boolean isServerDefinition(@NotNull String languageServerId) | Returns true if the given language server id matches the server definition and false otherwise. |                   |
| ServerStatus getServerStatus()                               | Returns the server status.                                                                      |                   |
| LanguageServer getLanguageServer()                           | Returns the LSP4J language server.                                                              |                   |

### Disable a given LSP Feature

All `LSP*Feature` classes extend [AbstractLSPDocumentFeature](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/client/features/AbstractLSPDocumentFeature.java), which declares the `isEnabled` method that returns `true` by default:

```java
public boolean isEnabled(@NotNull PsiFile file) {
    return true;
}
```

By overriding this method, you can return `false` to disable a given LSP feature for your language server. This method is called before starting the language server.

### Supported LSP Feature

All `LSP*Feature` classes extend [AbstractLSPDocumentFeature](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/client/features/AbstractLSPDocumentFeature.java), which declares the `isSupported` method that uses the server capabilities:

```java
public boolean isSupported(@NotNull PsiFile file) {

}
```

This method is called after starting the language server to collect the LSP server capabilities.

### Project Access

If you need the `Project` instance in your LSP feature to retrieve the settings of the current project, you can use the `getProject()` getter method.

```java
public class MyLSPCodeLensFeature extends LSPCodeLensFeature {

    @Override
    public boolean isEnabled(@NotNull PsiFile file) {
        return MySettings.getInstance(super.getProject()).isCodeLensEnabled();
    }

}
```

### Server Status

If you need to check the server status, you can use the `getServerStatus()` getter method.

```java
public class MyLSPCodeLensFeature extends LSPCodeLensFeature {

    @Override
    public boolean isEnabled(@NotNull PsiFile file) {
        // Here, code lens will be disabled if the language server is not started
        // (the LSP CodeLens will not force the start of the language server)
        var serverStatus = super.getServerStatus();
        return serverStatus == ServerStatus.starting || serverStatus == ServerStatus.started;
    }

}
```

## LSP CallHierarchy Feature

| API                                                 | Description                                                                                                                                                                                                                        | Default Behaviour             |
|-----------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| boolean isEnabled(PsiFile file)                     | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                        |
| boolean isSupported(PsiFile file)                   | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability   |
| String getText(CallHierarchyItem callHierarchyItem) | Returns the text of the given LSP call hierarchy item in the `Call Hierarchy` view and `null` to ignore the item.                                                                                                                  | `callHierarchyItem.getName()` |

## LSP CodeAction Feature

| API                                         | Description                                                                                                                                                                                                                        | Default Behaviour           |
|---------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)             | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file)           | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |
| boolean isQuickFixesEnabled(PsiFile file)   | Returns `true` if the code actions are shown as quick fixes of the diagnostics and `false` otherwise.                                                                                                                              | `isEnabled(file)`           |
| boolean isIntentionActionsEnabled(PsiFile file) | Returns `true` if the code actions are shown as intention actions and `false` otherwise.                                                                                                                                           | `isEnabled(file)`           |
| List<String> getIntentionCodeActionKinds(PsiFile file) | Returns the kinds of code actions that the request for the intention actions at the caret asks for (`CodeActionContext.only`), so that the language server doesn't compute again the quick fixes, which LSP4IJ asks for with the diagnostics. An empty list sends no request, and `null` asks for every kind. | the kinds that the server lists in its capabilities and code action registrations, other than `quickfix`; `null` when one of them doesn't list its kinds, or lists the empty kind, or when the server has neither |
| String getText(CodeAction codeAction)       | Returns the IntelliJ intention action text from the given LSP code action and `null` to ignore the code action.                                                                                                                    | `codeAction.getTitle()`, followed by "(AI-generated)" for a code action tagged `LLMGenerated` (LSP 3.18) |
| String getFamilyName(CodeAction codeAction) | Returns the IntelliJ intention action family name from the given LSP code action.                                                                                                                                                  | Label of its `CodeActionKind`, or of the nearest parent kind that has one |
| String getText(Command command)             | Returns the IntelliJ intention action text from the given LSP command and `null` to ignore the command.                                                                                                                            | `command.getTitle()`        |
| String getFamilyName(Command command)       | Returns the IntelliJ intention action family name from the given LSP command.                                                                                                                                                      | "LSP Command"               |
| Command getDocumentation(List<Either<Command, CodeAction>> codeActions) | Returns the command of the documentation that the language server gives for the kind of the given code actions (`CodeActionOptions.documentation`, LSP 3.18), which LSP4IJ shows after them as a "Learn more" entry that executes the command, or `null` to show none. The title of the command is the text of the entry. | the documentation of the first code action whose kind is documented, of the most specific documented kind that contains it; its command's title, or "Learn more about" the kind when it has none |

## LSP CodeLens Feature

| API                                                                                                             | Description                                                                                                                                                                                                                        | Default Behaviour                  |
|-----------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------|
| boolean isEnabled(PsiFile file)                                                                                 | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                             |
| boolean isSupported(PsiFile file)                                                                               | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability        |
| CodeVisionEntry createCodeVisionEntry(CodeLens codeLens, String providerId, LSPCodeLensContext codeLensContext) | Creates an IntelliJ `CodeVisionEntry` from the given LSP `CodeLens` and `null` otherwise (to ignore the LSP `CodeLens`).                                                                                                           |                                    |
| String getText(CodeLens codeLens)                                                                               | Returns the code vision entry text from the LSP `CodeLens` and `null` otherwise (to ignore the LSP `CodeLens`).                                                                                                                    | `codeLens.getCommand().getTitle()` |
| String getTooltip(CodeLens codeLens)                                                                            | Returns the code vision entry tooltip from the LSP `CodeLens`. When `null` is returned, the code vision entry uses its text as tooltip.                                                                                            | `codeLens.getCommand().getTooltip()`, or `getText(codeLens)` if there is no command or its tooltip is blank |
| boolean isClickable(CodeLens codeLens)                                                                          | Returns `true` if the code vision entry of the given LSP `CodeLens` is clickable and `false` otherwise.                                                                                                                            | `true` if the command has an id or the `CodeLens` has `data` |
| CodeVisionAnchorKind getAnchor(PsiFile file)                                                                    | Returns where the code lenses show: `CodeVisionAnchorKind.Right`, at the end of their line, or above their line otherwise, as by default (`CodeVisionAnchorKind.Top`). A position chosen for the code lenses of LSP in the Code Vision settings comes first. |

Here is an example of code that avoids creating an IntelliJ `CodeVisionEntry` when the title of the LSP `CodeLens` command is `Run`:

```java
package my.language.server;

import com.redhat.devtools.lsp4ij.client.features.LSPCodeLensFeature;
import org.eclipse.lsp4j.CodeLens;
import org.eclipse.lsp4j.Command;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class MyLSPCodeLensFeature extends LSPCodeLensFeature {

    @Override
    @Nullable
    public String getText(@NotNull CodeLens codeLens) {
        Command command = codeLens.getCommand();
        if (command != null && "Run".equals(command.getTitle())) {
            return null;
        }
        return super.getText(codeLens);
    }

}
```

## LSP Color Feature

| API                                                                                  | Description                                                                                                                                                                                                                        | Default Behaviour           |
|--------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)                                                      | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file)                                                    | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP Completion Feature

| API                                                                                   | Description                                                                                                                                                                                                                        | Default Behaviour                                                                     |
|---------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------|
| boolean isEnabled(PsiFile file)                                                       | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                                                                                |
| boolean isEnabledWhileIndexing(PsiFile file) | Returns `true` if the language server is also asked for its completion items while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| boolean isSupported(PsiFile file)                                                     | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability                                                           |
| LookupElement createLookupElement(CompletionItem item, LSPCompletionContext context)  | Create a completion lookup element from the given LSP completion item and context and null otherwise.                                                                                                                              |                                                                                       |
| void renderLookupElement(LookupElementPresentation presentation, CompletionItem item) | Update the given IntelliJ lookup element presentation with the given LSP completion item.                                                                                                                                          |                                                                                       |
| String getItemText(CompletionItem item)                                               | Returns the IntelliJ lookup item text from the given LSP completion item  and null otherwise.                                                                                                                                      | `item.getLabel()`                                                                     |
| String getTypeText(CompletionItem item)                                               | Returns the IntelliJ lookup type text from the given LSP completion item and null otherwise.                                                                                                                                       | `item.getDetail()`                                                                    |
| Icon getIcon(CompletionItem item)                                                     | Returns the IntelliJ lookup icon from the given LSP completion item and null otherwise.                                                                                                                                            | default icon from `item.getKind()`                                                    |
| boolean isStrikeout(CompletionItem item)                                              | Returns true if the IntelliJ lookup is strike out and false otherwise.                                                                                                                                                             | use `item.getDeprecated()` or `item.getTags().contains(CompletionItemTag.Deprecated)` |
| String getTailText(CompletionItem item)                                               | Returns the IntelliJ lookup tail text from the given LSP completion item and null otherwise.                                                                                                                                       | `item.getLabelDetails().getDetail()`                                                  |
| boolean isItemTextBold(CompletionItem item)                                           | Returns the IntelliJ lookup item text bold from the given LSP completion item and null otherwise.                                                                                                                                  | `item.getKind() == CompletionItemKind.Keyword`                                        |
| boolean shouldResolveOnApply(CompletionItem item, PsiFile file)                       | Returns `true` if the given LSP completion item is resolved with `completionItem/resolve`, when the language server supports it, before it is applied, its insert text and additional text edits included, and `false` to insert it as the completion gave it, as for a language server which resolves only documentation.                                                      | `true`                                                                                |
| boolean useContextAwareSorting(PsiFile file)                                          | Returns `true` if client-side context-aware completion sorting should be used for the specified file and `false` otherwise.                                                                                                        | `false`                                                                               |
| boolean useFuzzyMatching(PsiFile file)                                                | Returns `true` if the completion items are also matched fuzzily, as VS Code matches them: an item which contains the typed characters in their order, the first one at the start of a word, as `toString` for `tsg`, is shown after the items that IntelliJ matches by their prefix or their camel humps. | `false`                                                                               |
| boolean useTemplateForInvocationOnlySnippet(PsiFile file)                             | Returns `true` if an editor template should be used for invocation-only snippets and `false` otherwise.                                                                                                                            | `true`                                                                                |
| boolean isPreselect(CompletionItem item)                                              | Returns `true` if the lookup must select the given LSP completion item when the language server preselects it (`CompletionItem.preselect`) and `false` otherwise. <br/>The order of the items is kept.                            | `Boolean.TRUE.equals(item.getPreselect())`                                            |
| boolean isCommitCharacter(CompletionItem item, char character, PsiFile file)         | Returns `true` if typing the given character accepts the given LSP completion item, selected in a focused lookup. <br/>IntelliJ's own commit characters accept it in any case. The character is typed after the item, with the exceptions of [LSP Support](./LSPSupport.md#completion-proposals). | the item's `commitCharacters`, or else the server's `allCommitCharacters`                     |

## LSP InlineCompletion Feature

| API                           | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)  | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

The inline completion feature integrates with IntelliJ's inline completion API to provide AI-assisted code completion suggestions that appear as you type.

`LSPInlineCompletionFeature`, with `LSPClientFeatures#getInlineCompletionFeature` and `#setInlineCompletionFeature`, is
stable since LSP4IJ 0.31.2: it is no longer `@ApiStatus.Experimental`.

## LSP Configuration Feature

`LSPConfigurationFeature` sets what LSP4IJ does when the configuration of the language server, in its `Configuration`
tab, changes. A change of its `Initialization Options` or `Experimental` restarts the language server in any case.

| API                                                                           | Description                                                                                                                                                                                                                                  | Default Behaviour               |
|-------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------|
| OnConfigurationChanged getOnConfigurationChanged()                            | Returns what LSP4IJ does when the configuration changes.                                                                                                                                                                                     | `CALL_DID_CHANGE_CONFIGURATION` |
| void setOnConfigurationChanged(OnConfigurationChanged onConfigurationChanged) | Sets what LSP4IJ does when the configuration changes: `RESTART_LANGUAGE_SERVER` restarts the language server, `CALL_DID_CHANGE_CONFIGURATION` sends it the configuration with `workspace/didChangeConfiguration`, and `IGNORE` does nothing. |                                 |

Here is an example of code that restarts the language server when its configuration changes:

```java
package my.language.server;

import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import com.redhat.devtools.lsp4ij.client.features.LSPConfigurationFeature;
import org.jetbrains.annotations.NotNull;

public class MyLanguageServerFactory implements LanguageServerFactory {

    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        LSPClientFeatures clientFeatures = new LSPClientFeatures();
        clientFeatures.getConfigurationFeature()
                .setOnConfigurationChanged(LSPConfigurationFeature.OnConfigurationChanged.RESTART_LANGUAGE_SERVER);
        return clientFeatures;
    }
}
```

## LSP Declaration Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isGoToActionEnabled(PsiFile file) | Returns `true` if the `LSP Declaration(s)` action of the `Go To` menu is enabled for the given file and `false` otherwise. Return `false` in `isEnabled(PsiFile)` and `true` here to turn off what IntelliJ asks by itself, for `Find Usages`, and to keep the action, which the user chooses. `Ctrl+Click` on a reference is turned off with `isEnabled(PsiFile)` of the [LSP definition feature](#lsp-definition-feature) (since 0.31.3). | as `isEnabled(PsiFile)` |
| boolean isEnabledWhileIndexing(PsiFile file) | Returns `true` if the `LSP Declaration(s)` action of the `Go To` menu also asks the language server while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP Definition Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP Diagnostic Feature

| API                                                                                                                   | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)                                                                                       | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file)                                                                                     | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |
| void createAnnotation(Diagnostic diagnostic, Document document, List<IntentionAction> fixes, AnnotationHolder holder) | Create an IntelliJ annotation in the given holder by using given LSP diagnostic and fixes.                                                                                                                                         |                             |
| HighlightSeverity getHighlightSeverity(Diagnostic diagnostic)                                                         | Returns the IntelliJ `HighlightSeverity` from the given diagnostic and `null` otherwise.                                                                                                                                         |                             |
| ProblemHighlightType getProblemHighlightType(Diagnostic diagnostic)                                                   | Returns the IntelliJ `ProblemHighlightType` from the given diagnostic and `null` otherwise.                                                                                                                                      |                             |
| ProblemHighlightType getProblemHighlightType(List<DiagnosticTag> tags)                                                | Returns the `ProblemHighlightType` from the given tags and `null` otherwise.                                                                                                                                                     |                             |
| String getMessage(Diagnostic diagnostic)                                                                              | Returns the message of the given diagnostic as plain text. A Markdown message is converted to plain text.                                                                                                                          |                             |
| String getTooltip(Diagnostic diagnostic)                                                                              | Returns the annotation tooltip from the given LSP diagnostic. A Markdown message is converted to HTML, without calling `getMessage`.                                                                                               |                             |
| boolean isInspectionApplicableFor(PsiFile file, LocalInspectionTool inspection)                                       | Returns `true` if the local inspection tool is application for the given file and `false` otherwise.                                                                                                                               |                             |
| boolean isInspectionApplicableFor(Diagnostic diagnostic, LocalInspectionTool inspection)                              | Returns `true` if the local inspection tool is application for the given diagnostic and `false` otherwise.                                                                                                                         |                             |
| boolean isDiagnosticSupported(PsiFile file)                                                                           | Returns `true` if the file associated with a language server can support pull diagnostic and `false` otherwise.                                                                                                                    |                             |
| String getDiagnosticIdentifier()                                                                                      | Returns the diagnostic identifier to use to cache "pull" diagnostics.                                                                                                                                                              |                             |
| boolean canReportProblem(VirtualFile file)                                                                            | Returns `true` if the errors of the given file are reported in the Project View and in the Problems window's Project Errors, and false otherwise.                                                                                  | `true`                      |

Here is an example of code that avoids creating an IntelliJ annotation when the LSP diagnostic code is equal to `ignore`:

```java
package my.language.server;

import com.intellij.lang.annotation.HighlightSeverity;
import com.redhat.devtools.lsp4ij.client.features.LSPDiagnosticFeature;
import org.eclipse.lsp4j.Diagnostic;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class MyLSPDiagnosticFeature extends LSPDiagnosticFeature {

    @Override
    public @Nullable HighlightSeverity getHighlightSeverity(@NotNull Diagnostic diagnostic) {
        if (diagnostic.getCode() != null &&
                diagnostic.getCode().isLeft() &&
                "ignore".equals(diagnostic.getCode().getLeft())) {
            // return a null HighlightSeverity when LSP diagnostic code is equals
            // to 'ignore' to avoid creating an IntelliJ annotation
            return null;
        }
        return super.getHighlightSeverity(diagnostic);
    }

}
```

### Customize Inspections

LSP4IJ supports [Inspect Code...](UserGuide.md#inspections) which show all diagnostics
in the `Language Servers` local inspection tool node.

You can show diagnostics from your language server node in a custom local inspection tool. Here a sample which shows JavaScript and TypeScript
files form a custom `JS/TS files` node:

![Customize Inspect Code...](./images/LSPInspectCodeCustom.png)

Create 2 local inspection tool classes like this:

```java
package my.language.server.inspections;

import com.redhat.devtools.lsp4ij.inspections.LSPLocalInspectionToolBase;

public class JavaScriptLocalInspectionTool extends LSPLocalInspectionToolBase {

  public static final String ID = "JavaScriptLocalInspectionTool";
  
}
```
and 

```java
package my.language.server.inspections;

import com.redhat.devtools.lsp4ij.inspections.LSPLocalInspectionToolBase;

public class TypeScriptLocalInspectionTool extends LSPLocalInspectionToolBase {

  public static final String ID = "TypeScriptLocalInspectionTool";
  
}
```

and declare them like this:

```xml
<localInspection id="TypeScriptLocalInspectionTool"
                 language=""
                 enabledByDefault="true"
                 groupName="JS/TS files"
                 displayName="TypeScript"
                 implementationClass="my.language.server.inspections.TypeScriptLocalInspectionTool"/>
<localInspection id="JavaScriptLocalInspectionTool"
                 language=""
                 enabledByDefault="true"
                 groupName="JS/TS files"
                 displayName="JavaScript"
                 implementationClass="my.language.server.inspections.JavaScriptLocalInspectionTool"/>
```

Create a diagnostic feature like this:

```java
package my.language.server;

import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPDiagnosticFeature;
import my.language.server.inspections.JavaScriptLocalInspectionTool;
import my.language.server.inspections.TypeScriptLocalInspectionTool;
import org.jetbrains.annotations.NotNull;

public class MyLSPDiagnosticFeature extends LSPDiagnosticFeature {

    @Override
    public boolean isInspectionApplicableFor(@NotNull PsiFile file,
                                             @NotNull LocalInspectionTool inspection) {
        if (file.getName().endsWith(".ts")) {
            return TypeScriptLocalInspectionTool.ID.equals(inspection.getID());
        }
        if (file.getName().endsWith(".js")) {
            return JavaScriptLocalInspectionTool.ID.equals(inspection.getID());
        }
        return super.isInspectionApplicableFor(file, inspection);
    }
}
```


### Observing diagnostic cache updates

Override `LSPDiagnosticFeature.diagnosticsUpdated(VirtualFile, List<Diagnostic>)`
to maintain a Problems view or another diagnostic consumer. It receives the
current merged cache after a report is processed, including closed-file updates
and empty lists that clear diagnostics. Notifications may repeat unchanged data;
the supplied diagnostics are read-only and must not be mutated. The callback is
synchronous under the document cache lock: copy any needed presentation data,
return promptly, and schedule UI work separately. Use client lifecycle callbacks
to discard retained results when the server stops or is disposed.

## LSP DocumentHighlight Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP DocumentLink Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP DocumentSymbol Feature

| API                                                                                     | Description                                                                                                                                                                                                                                                                                 | Default Behaviour                                                                                            |
|-----------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------|
| boolean isEnabled(PsiFile file)                                                         | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                                                                                      | `true`                                                                                                       |
| boolean isSupported(PsiFile file)                                                       | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities.                                                          | Check the server capability                                                                                  |
| StructureViewTreeElement getStructureViewTreeElement(DocumentSymbolData documentSymbol) | Returns the element of the `Structure` view of the given document symbol and `null` to ignore the document symbol.                                                                                                                                                                          |                                                                                                              |
| String getPresentableText(DocumentSymbol documentSymbol, PsiFile psiFile)               | Returns the text of the given document symbol.                                                                                                                                                                                                                                              | `documentSymbol.getName()`                                                                                   |
| boolean isDeprecated(DocumentSymbol documentSymbol, PsiFile psiFile)                    | Returns `true` if the given document symbol is deprecated, which the `Structure` view strikes out, and `false` otherwise.                                                                                                                                                                   | use `documentSymbol.getTags().contains(SymbolTag.Deprecated)` or `documentSymbol.getDeprecated()`            |
| Icon getIcon(DocumentSymbol documentSymbol, PsiFile psiFile, boolean unused)            | Returns the icon of the given document symbol.                                                                                                                                                                                                                                              | The icon of `documentSymbol.getKind()`                                                                       |
| String getLocationString(DocumentSymbol documentSymbol, PsiFile psiFile)                | Returns the location string of the given document symbol, which the `Structure` view shows after its text.                                                                                                                                                                                  | `documentSymbol.getDetail()`                                                                                 |
| int getTextOffset(DocumentSymbol documentSymbol, PsiFile psiFile)                       | Returns the offset of the given document symbol in the file.                                                                                                                                                                                                                                | The start of its selection range, or else of its range                                                       |
| void navigate(DocumentSymbol documentSymbol, PsiFile psiFile, boolean requestFocus)     | Opens the given document symbol in the editor.                                                                                                                                                                                                                                              | Opens the start of its selection range                                                                       |
| boolean canNavigate(DocumentSymbol documentSymbol, PsiFile psiFile)                     | Returns `true` if the given document symbol can be opened in the editor and `false` otherwise.                                                                                                                                                                                              | `true` if it has a selection range                                                                           |
| boolean matchesPsiElement(DocumentSymbolData documentSymbolData, PsiElement psiElement) | Returns `true` if the given document symbol is the given PSI element and `false` otherwise. <br/>**Deprecated** since 0.30.2, to be removed: the `Structure` view selects the document symbol that contains the caret, so it no longer needs to match a document symbol with a PSI element. Since 0.31.0, LSP4IJ no longer calls it, as `DocumentSymbolData.equals` compares document symbols only. | `true` if the text range of the PSI element is the selection range of the document symbol, or else its range |

Here is an example of code to customize the document symbol used in `Structure`:

```java
package com.redhat.devtools.lsp4ij.client;

import com.intellij.ide.structureView.StructureViewTreeElement;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPDocumentSymbolFeature;
import com.redhat.devtools.lsp4ij.features.documentSymbol.DocumentSymbolData;
import org.eclipse.lsp4j.DocumentSymbol;
import org.eclipse.lsp4j.SymbolKind;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.*;

public class MyLSPDocumentSymbolFeature extends LSPDocumentSymbolFeature {

    @Override
    public @Nullable StructureViewTreeElement getStructureViewTreeElement(DocumentSymbolData documentSymbol) {
        if ("ignore".equals(documentSymbol.getDocumentSymbol().getName())) {
            // Ignore document symbol with "ignore" name.
            return null;
        }
        return super.getStructureViewTreeElement(documentSymbol);
    }

    @Override
    public @Nullable Icon getIcon(@NotNull DocumentSymbol documentSymbol, @NotNull PsiFile psiFile, boolean unused) {
        if (documentSymbol.getKind() == SymbolKind.Class) {
            // Returns custom icon for 'Class' symbol kind
            return ...;
        }
        return super.getIcon(documentSymbol, psiFile, unused);
    }

    @Override
    public @Nullable String getPresentableText(@NotNull DocumentSymbol documentSymbol, @NotNull PsiFile psiFile) {
        if (documentSymbol.getKind() == SymbolKind.Class) {
            // Returns custom presentable text for 'Class' symbol kind
            return ...;
        }
        return super.getPresentableText(documentSymbol, psiFile);
    }

    @Override
    public @Nullable String getLocationString(@NotNull DocumentSymbol documentSymbol, @NotNull PsiFile psiFile) {
        if (documentSymbol.getKind() == SymbolKind.Class) {
            // Returns custom location string for 'Class' symbol kind
            return ...;
        }
        return super.getLocationString(documentSymbol, psiFile);
    }
}
```

## LSP FoldingRange Feature

| API                                                                   | Description                                                                                                                                                                                                                        | Default Behaviour                                                                                                                                                                                   |
|-----------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| boolean isEnabled(PsiFile file)                                       | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                                                                                                                                                                                              |
| boolean isSupported(PsiFile file)                                     | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability                                                                                                                                                                         |
| boolean isCollapsedByDefault(PsiFile file, FoldingRange foldingRange) | Returns `true` if the folding range in the given file should be collapsed by default and `false` otherwise.                                                                                                                        | `true` for file header comments and imports when the respective values for `kind` are specified by the language server and those regions are configured as collapsed by default in the IDE settings |

## LSP Formatting Feature

| API                                                                 | Description                                                                                                                                                                                                                        | Default Behaviour                                                     |
|---------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------|
| boolean isEnabled(PsiFile file)                                     | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                                                                |
| boolean isSupported(PsiFile file)                                   | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability                                           |
| boolean isRangeFormattingSupported(PsiFile file)                    | Returns `true` if the range formatting is supported for the given file and `false` otherwise.                                                                                                                                      | Check the server capability                                           |
| FormattingOptions getFormattingOptions(PsiFile file, Editor editor) | Returns the formatting options for the given file and editor.                                                                                                                                                                      | Return a formatting options with tabSize and insertSpaces initialized |
| Integer getTabSize(PsiFile file, Editor editor)                     | Returns the tab size to use for the given file and editor.                                                                                                                                                                         | Return the default tab size of the IDE                                |
| Boolean getInsertSpaces(PsiFile file, Editor editor)                | Returns the insert spaces to use for the given file and editor.                                                                                                                                                                    | Return the default insert spaces of the IDE                           |
| boolean isExistingFormatterOverrideable(PsiFile file)               | Returns `true` if existing formatters are overrideable and `false` otherwise.                                                                                                                                                      | `false`                                                               |
| boolean isOnTypeFormattingEnabled(PsiFile file)                     | Whether or not server-side on-type formatting is enabled if `textDocument/onTypeFormatting` is supported by the server.                                                                                                            | `true`                                                                |
| boolean isFormatOnCloseBrace(PsiFile file)                          | Whether or not to format the file when close braces are typed.                                                                                                                                                                     | `false`                                                               |
| String getFormatOnCloseBraceCharacters(PsiFile file)                | The specific close brace characters that should trigger on-type formatting in the file.                                                                                                                                            | The language's standard close brace characters.                       |
| FormattingScope getFormatOnCloseBraceScope(PsiFile file)            | The scope that should be formatted when a close brace is typed. Allowed values are `CODE_BLOCK` and `FILE`.                                                                                                                        | `CODE_BLOCK`                                                          |
| boolean isFormatOnStatementTerminator(PsiFile file)                 | Whether or not to format the file when statement terminators are typed.                                                                                                                                                            | `false`                                                               |
| String getFormatOnStatementTerminatorCharacters(PsiFile file)       | The specific statement terminator characters that should trigger on-type formatting in the file.                                                                                                                                   | None.                                                                 |
| FormattingScope getFormatOnStatementTerminatorScope(PsiFile file)   | The scope that should be formatted when a statement terminator is typed. Allowed values are `STATEMENT`, `CODE_BLOCK` and `FILE`.                                                                                                  | `STATEMENT`                                                           |
| boolean isFormatOnCompletionTrigger(PsiFile file)                   | Whether or not to format the file when completion triggers are typed.                                                                                                                                                              | `false`                                                               |
| String getFormatOnCompletionTriggerCharacters(PsiFile file)         | The specific completion trigger characters that should trigger on-type formatting in the file.                                                                                                                                     | The language's standard completion trigger characters.                |

Here is an example of code that allows executing the LSP formatter even if there is a specific formatter registered by an IntelliJ plugin:

```java
package my.language.server;

import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPFormattingFeature;
import org.jetbrains.annotations.NotNull;

public class MyLSPFormattingFeature extends LSPFormattingFeature {

    @Override
    public boolean isExistingFormatterOverrideable(@NotNull PsiFile file) {
        // By default, isExistingFormatterOverrideable returns false if it has a custom formatter with psi
        // returns true even if there is a custom formatter
        return true;
    }
}
```

## LSP OnTypeFormatting Feature

Server-side on-type formatting, with [`textDocument/onTypeFormatting`](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_onTypeFormatting), is enabled with `LSPFormattingFeature#isOnTypeFormattingEnabled`, see [LSP Formatting Feature](#lsp-formatting-feature).

| API                                                                        | Description                                                                                                                                                                                                                        | Default Behaviour                                                                                                                                                                                                                              |
|----------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| boolean isEnabled(PsiFile file)                                            | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true` when the language server is started, `LSPFormattingFeature#isOnTypeFormattingEnabled(file)` is `true`, and the language of the file has no IntelliJ formatter or `LSPFormattingFeature#isExistingFormatterOverrideable(file)` is `true` |
| boolean isSupported(PsiFile file)                                          | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability                                                                                                                                                                                                                    |
| boolean isOnTypeFormattingTriggerCharacter(PsiFile file, String charTyped) | Returns `true` if the typed character triggers on-type formatting in the given file and `false` otherwise.                                                                                                                         | The trigger characters of the server capability                                                                                                                                                                                                |

## LSP Selection Feature

Integrates the LSP [`textDocument/selectionRange`](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#textDocument_selectionRange) feature.

| API                                                   | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)                       | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file)                     | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP Hover Feature

| API                                                    | Description                                                                                                                                                                                                                        | Default Behaviour           |
|--------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)                        | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file)                      | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |
| boolean isEnabledWhileIndexing(PsiFile file)           | Returns `true` if the language server is also asked for its hover while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| String getContent(MarkupContent content, PsiFile file) | Returns the HTML content from the given LSP Markup content and null otherwise.                                                                                                                                                     |                             |

## LSP Implementation Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isGoToActionEnabled(PsiFile file) | Returns `true` if the `LSP Implementation(s)` action of the `Go To` menu is enabled for the given file and `false` otherwise. Return `false` in `isEnabled(PsiFile)` and `true` here to turn off what IntelliJ asks by itself, for `Find Usages` and IntelliJ's own `Implementation(s)`, and to keep the action, which the user chooses. `Ctrl+Click` on a reference is turned off with `isEnabled(PsiFile)` of the [LSP definition feature](#lsp-definition-feature) (since 0.31.3). | as `isEnabled(PsiFile)` |
| boolean isEnabledWhileIndexing(PsiFile file) | Returns `true` if the `LSP Implementation(s)` action of the `Go To` menu also asks the language server while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP InlayHint Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |
| int getMaximumLength(PsiFile file) | Returns the maximum length of the inlay hints of a line, all together, as VS Code's `editor.inlayHints.maximumLength`: the label part which goes over it is cut with an ellipsis, and the next inlay hints of the line aren't shown. 0 for no limit; IntelliJ still cuts each label part longer than 30 characters. | `0` |

## LSP InlineValue Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

The inline value feature gives the positions of the values which a DAP debug session shows inline in the editor.

## LSP LinkedEditingRange Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

The linked editing range feature edits the ranges which the language server links at the caret together while typing,
once linked editing is turned on in `Settings | Editor | General | Smart Keys`. It is off by default.

## LSP Moniker Feature

The text of `Copy LSP Qualified Name` (since 0.31.3, see [Moniker](./LSPSupport.md#moniker)).

| API                               | Description | Default Behaviour           |
|-----------------------------------|-------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise. `Copy LSP Qualified Name` is hidden in a file for which no language server enables it. | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |
| String getText(Moniker moniker)   | Returns the text to copy for the given moniker, or `null` to ignore it. | the identifier of the moniker |

## LSP Progress Feature

| API                                                                                       | Description                                                                         | Default Behaviour                                          |
|-------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------|------------------------------------------------------------|
| String getProgressTaskTitle(String title)                                                 | Returns the progress task title.                                                    | The name of the language server, then `: ` and the title   |
| void onProgressBegin(WorkDoneProgressBegin begin, ProgressIndicator progressIndicator)    | Called when the language server begins a progress, with its `begin` notification.   | Shows its message and percentage in the progress indicator |
| void onProgressReport(WorkDoneProgressReport report, ProgressIndicator progressIndicator) | Called when the language server reports a progress, with its `report` notification. | Shows its message and percentage in the progress indicator |
| void onProgressEnd(WorkDoneProgressEnd end)                                               | Called when the language server ends a progress, with its `end` notification.       | Does nothing                                               |
| void updateMessage(String message, ProgressIndicator indicator)                           | Update the given progress indicator text with the given message                     |                                                            |

## LSP References Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isGoToActionEnabled(PsiFile file) | Returns `true` if the `LSP Reference(s)` action of the `Go To` menu is enabled for the given file and `false` otherwise. Return `false` in `isEnabled(PsiFile)` and `true` here to turn off what IntelliJ asks by itself, for `Find Usages`, also when `Ctrl+Click` on a declaration shows its usages, and to keep the action, which the user chooses. `Ctrl+Click` on a reference is turned off with `isEnabled(PsiFile)` of the [LSP definition feature](#lsp-definition-feature) (since 0.31.3). | as `isEnabled(PsiFile)` |
| boolean isEnabledWhileIndexing(PsiFile file) | Returns `true` if the `LSP Reference(s)` action of the `Go To` menu also asks the language server while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |
| boolean processExternalReferences(PsiFile file) | Returns `true` if Find Usages and Rename also search the references which plugins add to the symbols of the language server in the given file, and `false` otherwise (see [External References](./LSPSupport.md#external-references)). | `false`                     |

## LSP Rename Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP SemanticTokens Feature

| API                                                                                                          | Description                                                                                                                                                                                                                        | Default Behaviour                           |
|--------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------|
| boolean isEnabled(PsiFile file)                                                                              | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                                      |
| boolean isSupported(PsiFile file)                                                                            | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability                 |
| TextAttributesKey getTextAttributesKey(@NotNull String tokenType, List<String> tokenModifiers, PsiFile file) | Returns the TextAttributesKey to use for colorization for the given token type and given token modifiers and null otherwise.                                                                                                       |                                             |
| List<LSPSemanticTokenType> getCustomSemanticTokenTypes()                                                    | Returns the custom token types that the language server sends besides the standard ones, each with the super type whose colors and behavior it gets (see [Custom token types and modifiers](#custom-token-types-and-modifiers)). | none                                        |
| List<LSPSemanticTokenModifier> getCustomSemanticTokenModifiers()                                            | Returns the custom token modifiers that the language server sends besides the standard ones, each with the super modifier that a token with it is taken to have too.                                                            | none                                        |
| Boolean getAugmentsSyntaxTokens()                                                                           | Returns whether the semantic tokens color the files on top of their own syntax highlighting, which the client capability `augmentsSyntaxTokens` tells the language server: by default `true` when each file association of the language server is to a language with its own syntax highlighting, and `null` (unset) otherwise. |
| boolean shouldVisitPsiElement(PsiFile file)                                                                  | Returns `true` if elements should be visited via HighlightVisitor and `false` otherwise.                                                                                                                                           | `false` if PsiFile is a TextMate, PlainText |
| boolean isEligibleForSemanticHighlighting(PsiElement element)                                                | Returns `true` if if the element should be highlighted `false` otherwise.                                                                                                                                                          | `true` if element is an LeafElement.        |

```java
package my.language.server;

import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.psi.PsiFile;
import com.redhat.devtools.lsp4ij.client.features.LSPSemanticTokensFeature;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;

public class MyLSPSemanticTokensFeature extends LSPSemanticTokensFeature {

    @Override
    public @Nullable TextAttributesKey getTextAttributesKey(@NotNull String tokenType,
                                                            @NotNull List<String> tokenModifiers,
                                                            @NotNull PsiFile file) {
        if ("myClass".equals(tokenType)) {
            TextAttributesKey myClass = ...
            return myClass;
        }
        if ("ignore".equals(tokenType)) {
            return null;
        }
        return super.getTextAttributesKey(tokenType, tokenModifiers, file);
    }
}
```

### Custom token types and modifiers

A language server may send custom token types and modifiers besides the standard ones, as RobotCode's `keywordCall`
and `keywordName`. As VS Code's `contributes.semanticTokenTypes`, a custom type
([LSPSemanticTokenType](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/semanticTokens/LSPSemanticTokenType.java))
has a super type, a standard type or another custom type, whose colors it gets and as which it behaves: an identifier,
which Ctrl+hover underlines and Ctrl+click navigates from, a type, a keyword, or none of them, as a comment or an
operator. Each of these can be said explicitly instead, with the `with` methods, as can a text attributes key whose
colors the type then gets. A custom modifier
([LSPSemanticTokenModifier](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/semanticTokens/LSPSemanticTokenModifier.java))
has a super modifier, which a token with it is taken to have too.

```java
public class MyLSPSemanticTokensFeature extends LSPSemanticTokensFeature {

    private static final List<LSPSemanticTokenType> CUSTOM_TYPES = List.of(
            // Colored and navigated as a function
            new LSPSemanticTokenType("keywordCall", SemanticTokenTypes.Function),
            // As a function, but always a declaration
            new LSPSemanticTokenType("keywordName", SemanticTokenTypes.Function).withDeclaration(true),
            // A keyword, with the colors of the keywords of the language
            new LSPSemanticTokenType("controlFlow", null).withKeyword(true).withTextAttributesKey("DEFAULT_KEYWORD"));

    @Override
    public @NotNull List<LSPSemanticTokenType> getCustomSemanticTokenTypes() {
        return CUSTOM_TYPES;
    }

    @Override
    public @NotNull List<LSPSemanticTokenModifier> getCustomSemanticTokenModifiers() {
        return List.of(new LSPSemanticTokenModifier("constant", SemanticTokenModifiers.Readonly));
    }
}
```

A custom type that the language server declares replaces LSP4IJ's built-in custom type of the same name, as `record`,
which LSP4IJ colors as jdtls's records. One with a text attributes key gets its colors. Otherwise `getTextAttributesKey`
of the colors provider of the language server is asked for the type itself, with its raw name, and the colors of its
super type are the fallback when it gives none: as in VS Code, where a theme's rule for the custom type comes before
its super type. A plugin's colors provider can so give `keywordCall` colors of its own, while the type still behaves
as a function. A type which replaces a built-in one gets the colors of its super type, as the colors provider would
give it those of the built-in one.

### Semantic Tokens File View Providers

LSP4IJ can help incorporate a file's semantic tokens information so that it's readily available and can be used to
implement specific behavior based on whether an element is a declaration or reference, string or numeric literal,
comment, etc., based on the reported semantic tokens. This is implemented via a custom `FileViewProviderFactory` and
`FileViewProvider`. LSP4IJ includes default implementations of these for TextMate files and plain text files associated
with abstract files types which otherwise lack PSI element structure, and it provides a simple way for other file types
to gain access to the same features. A file type without a language that a plugin maps to a language server gets the
default implementation too, unless the plugin registers a `FileViewProviderFactory` for it.

#### LSPSemanticTokensFileViewProviderFactory

Most files use a `SingleRootFileViewProvider`, and those that do can use `LSPSemanticTokensFileViewProviderFactory`.
If specialized behavior is needed, `LSPSemanticTokensFileViewProviderFactory` can be subclassed and implemented to
return more complex `LSPSemanticTokensFileViewProvider` implementations as described below.

If the custom LSP integration's files are based on a specific language ID, the factory should be registered in 
`plugin.xml` using `lang.fileViewProviderFactory` (using the simple factory):

```xml
<lang.fileViewProviderFactory
        language="myLanguageId"
        implementationClass="com.redhat.devtools.lsp4ij.features.semanticTokens.viewProvider.LSPSemanticTokensFileViewProviderFactory"/>
```

If its files are not based on specific language ID, it should be registered using `fileType.fileViewProviderFactory`
(using a custom factory):

```xml
<fileType.fileViewProviderFactory
        filetype="myFileTypeName"
        implementationClass="com.myProduct.semanticTokens.viewProvider.MyCustomSemanticTokensFileViewProviderFactory"/>
```

#### LSPSemanticTokensFileViewProvider

Files that require something more complex than `SingleRootFileViewProvider` should subclass the required file view
provider implementation, implement the `LSPSemanticTokensFileViewProvider` interface, create a
`LSPSemanticTokensFileViewProviderHelper` member variable in the constructor(s), and delegate the
`LSPSemanticTokensFileViewProvider` interface to the helper, e.g.:

```java
public class MyCustomSemanticTokensFileViewProvider extends ComplexFileViewProvider implements LSPSemanticTokensFileViewProvider {

    private final LSPSemanticTokensFileViewProviderHelper helper;

    public MyCustomSemanticTokensFileViewProvider(@NotNull PsiManager manager,
                                                  @NotNull VirtualFile virtualFile,
                                                  boolean eventSystemEnabled,
                                                  @NotNull Language language) {
        super(manager, virtualFile, eventSystemEnabled, language);
        this.helper = new LSPSemanticTokensFileViewProviderHelper(this);
    }

    public MyCustomSemanticTokensFileViewProvider(@NotNull PsiManager manager,
                                                  @NotNull VirtualFile virtualFile,
                                                  boolean eventSystemEnabled) {
        super(manager, virtualFile, eventSystemEnabled);
        this.helper = new LSPSemanticTokensFileViewProviderHelper(this);
    }

    @Override
    public boolean isEnabled() {
        return helper.isEnabled();
    }

    @Override
    public boolean isKeyword(int offset) {
        return helper.isKeyword(offset);
    }

    // Delegate the rest of the required interface...
}
```

#### Declaration Elements

If the JetBrains IDE can determine that an element is a _declaration_, it provides certain standard features, e.g.,
the **Navigate | Declaration or Usages** action automatically shows usages of the declaration. It is therefore important
that custom LSP integrations help the IDE determine which elements are declarations. The IDE uses the interface
`PsiNameIdentifierOwner` and its method `getNameIdentifier()` to determine this. As a result, custom LSP integrations
with PSI element hierarchies should ensure that the PSI element type that is used for declarations -- even if it's also
used for non-declarations -- implement that interface and return a non-`null` PSI element from `getNameIdentifier()` for
declaration elements.

Custom LSP integrations that use a semantic tokens-based file view provider as described above can determine whether or
not a given semantic token-backed element is a declaration or definition as follows:

```java
LSPSemanticTokensFileViewProvider fileViewProvider = LSPSemanticTokensFileViewProvider.getInstance(element);
boolean isDeclaration = (fileViewProvider != null) && fileViewProvider.isDeclaration(element.getTextOffset());
```

When an element is determined to be for a declaration, `getNameIdentifier()` should return either that entire element, e.g.:

```java
public class MyPsiElement extends PsiElementBase implements PsiNameIdentifierOwner {
    // Existing implementation...

    @Override
    @Nullable
    public PsiElement getNameIdentifier() {
        LSPSemanticTokensFileViewProvider fileViewProvider = LSPSemanticTokensFileViewProvider.getInstance(this);
        return (fileViewProvider != null) && fileViewProvider.isDeclaration(getTextOffset()) ? this : null;
    }
}
```

or, if appropriate, the the child/descendant element that represents the declaration's name identifier.

## LSP SignatureHelp Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isEnabledWhileIndexing(PsiFile file) | Returns `true` if the language server is also asked for its signature help while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP TypeDefinition Feature

| API                               | Description                                                                                                                                                                                                                        | Default Behaviour           |
|-----------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------|
| boolean isEnabled(PsiFile file)   | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                      |
| boolean isGoToActionEnabled(PsiFile file) | Returns `true` if the `LSP Type Definition(s)` action of the `Go To` menu is enabled for the given file and `false` otherwise. Return `false` in `isEnabled(PsiFile)` and `true` here to turn off what IntelliJ asks by itself, for `Find Usages` and IntelliJ's own `Type Declaration`, and to keep the action, which the user chooses. `Ctrl+Click` on a reference is turned off with `isEnabled(PsiFile)` of the [LSP definition feature](#lsp-definition-feature) (since 0.31.3). | as `isEnabled(PsiFile)` |
| boolean isEnabledWhileIndexing(PsiFile file) | Returns `true` if the `LSP Type Definition(s)` action of the `Go To` menu also asks the language server while the IDE indexes, when it runs already, and `false` otherwise. Return `true` for a language server which answers by itself, and not for one which asks the IDE, as for the classes of the project (since 0.31.3, experimental). | `false`, and `true` for a user-defined language server |
| boolean isSupported(PsiFile file) | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability |

## LSP TypeHierarchy Feature

| API                                                 | Description                                                                                                                                                                                                                        | Default Behaviour             |
|-----------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------|
| boolean isEnabled(PsiFile file)                     | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                             | `true`                        |
| boolean isSupported(PsiFile file)                   | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities. | Check the server capability   |
| String getText(TypeHierarchyItem typeHierarchyItem) | Returns the text of the given LSP type hierarchy item in the `Type Hierarchy` view and `null` to ignore the item.                                                                                                                  | `typeHierarchyItem.getName()` |

## LSP Usage Feature

The LSP Usage Feature determines whether the "Find Usages" functionality is available for a given file or element. This feature aggregates support from multiple LSP capabilities (declaration, type definition, definition, references, and implementation).

| API                                                    | Description                                                                                                                                                                                                                                                                                                                                                                    | Default Behaviour                                                                                                                                                                            |
|--------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| boolean isEnabled(PsiFile file)                        | Returns `true` if the LSP feature is enabled for the given file and `false` otherwise.                                                                                                                                                                                                                                                                                         | `true`                                                                                                                                                                                       |
| boolean isSupported(PsiFile file)                      | Returns `true` if the LSP feature is supported for the given file and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the file and user with the LSP server capabilities.                                                                                                                                             | Delegates to `isUsageSupported(PsiFile)`                                                                                                                                                     |
| boolean isUsageSupported(PsiFile file)                 | Returns `true` if the file supports usage searching based on the language server's capabilities for declaration, type definition, definition, references, or implementation features.                                                                                                                                                                                          | Checks if at least one of the following features is supported: declaration, type definition, definition, references, or implementation                                                       |
| boolean isUsageSupported(PsiElement element)           | Returns `true` if the given PSI element supports usage searching and `false` otherwise. <br/>For semantic token elements, this delegates to `isUsageSupported(LSPSemanticTokenPsiElement)`. Non-semantic token elements are considered supported by default.                                                                                                                  | `true` for non-semantic token elements; delegates to semantic token check otherwise                                                                                                         |
| boolean isUsageSupported(LSPSemanticTokenPsiElement element) | Returns `true` if the given semantic token element supports usage searching and `false` otherwise. <br/>Excludes certain semantic token types that do not represent referenceable symbols (comments, keywords, modifiers, operators).                                                                                                                                         | `false` for comments, keywords, modifiers, and operators; `true` for all other semantic token types                                                                                          |
| ReadWriteAccessDetector.Access getReadWriteAccess(LSPUsagePsiElement reference) | Returns whether a result of `textDocument/references` reads or writes the searched symbol, or `null` when that is not known. <br/>The LSP does not report it, so an integration that can tell - from its own parser, for example - overrides this method. A reference with a known access has the usage type "Value read" or "Value write", shows a read or write access icon, and can be hidden with the read and write access filters of Find Usages and Show Usages. Rider does not group language server usages by usage type, so there the icon and the filters are what changes. Called in a read action, and only for references. | `null`: references have the usage type "References" and no access |

When Find Usages searches an element of a language plugin, it lists the usages of the plugin's own search and those of
the language server. A reference of the language server is shown once, in the group of the plugin's usage, when the
plugin has a `PsiReference` of its own at exactly the range of the language server's reference
(`PsiFile#findReferenceAt` and `PsiReference#getAbsoluteRange()`). With another range, or no reference of the plugin
there, the language server's reference is listed under "References".

## LSP Workspace Symbol Feature

| API                                            | Description                                                                                                                                                                              | Default Behaviour                                                                 |
|------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------|
| boolean isEnabled()                            | Returns `true` if the LSP feature is enabled and `false` otherwise.                                                                                                                      | `true` when server is starting/started                                            |
| boolean isSupported()                          | Returns `true` if the LSP feature is supported and `false` otherwise. <br/>This supported state is called after starting the language server, which matches the LSP server capabilities. | Check the server capability                                                       |
| boolean isDeprecated(SymbolInformation symbol) | Returns `true` if the given symbol is deprecated, which `Go to Symbol` and `Search Everywhere` strike out, and `false` otherwise.                                                        | use `symbol.getTags().contains(SymbolTag.Deprecated)` or `symbol.getDeprecated()` |
| boolean isDeprecated(WorkspaceSymbol symbol)   | Returns `true` if the given symbol is deprecated, which `Go to Symbol` and `Search Everywhere` strike out, and `false` otherwise.                                                        | use `symbol.getTags().contains(SymbolTag.Deprecated)`                             |
| boolean supportsGotoClass()                    | Returns `true` if the LSP feature is efficient enough to support the IDE's Go To Class action which may be invoked frequently and `false` otherwise.                                     | `false`                                                                           |

## LSP Workspace Folder Feature

The `LSPWorkspaceFolderFeature` manages how workspace folders are discovered and sent to the language server via [workspace/workspaceFolders](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_workspaceFolders) and [workspace/didChangeWorkspaceFolders](https://microsoft.github.io/language-server-protocol/specifications/lsp/3.17/specification/#workspace_didChangeWorkspaceFolders).

See [Workspace Folders](./DeveloperGuide.md#workspace-folders) for complete documentation.

| API                                                               | Description                                                                                                       | Default Behaviour                                              |
|-------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------|----------------------------------------------------------------|
| WorkspaceFolderStrategy getStrategy()                             | Returns the workspace folder strategy.                                                                            | `ProjectWorkspaceFolderStrategy`                               |
| WorkspaceFolderStrategy createStrategy()                          | Creates the default workspace folder strategy. Override this method to provide a different default strategy.      | Returns a `ProjectWorkspaceFolderStrategy`                     |

LSP4IJ calls the other public methods of `LSPWorkspaceFolderFeature`, `getInitialWorkspaceFolders`,
`computeWorkspaceFolderToNotify`, `markFolderAsNotified` and `reset`, itself, to track the workspace folders that it
has sent: they are `@ApiStatus.Internal`. A plugin chooses the workspace folders with the strategy that
`createStrategy()` gives.

### Customizing Workspace Folder Strategy

To customize workspace folder discovery, extend `LSPWorkspaceFolderFeature` and override `createStrategy()`:

```java
package my.language.server;

import com.redhat.devtools.lsp4ij.client.features.LSPWorkspaceFolderFeature;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.MarkersWorkspaceFolderStrategy;
import com.redhat.devtools.lsp4ij.features.workspaceFolder.WorkspaceFolderStrategy;
import org.jetbrains.annotations.NotNull;

public class MyWorkspaceFolderFeature extends LSPWorkspaceFolderFeature {
    
    @Override
    protected @NotNull WorkspaceFolderStrategy createStrategy() {
        // Use marker-based discovery for Python projects
        return new MarkersWorkspaceFolderStrategy("pyproject.toml", "setup.py");
    }
}
```

Then register it in your `LSPClientFeatures`:

```java
package my.language.server;

import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.jetbrains.annotations.NotNull;

public class MyLanguageServerFactory implements LanguageServerFactory {
    
    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        LSPClientFeatures clientFeatures = new LSPClientFeatures();
        clientFeatures.setWorkspaceFolderFeature(new MyWorkspaceFolderFeature());
        return clientFeatures;
    }
}
```

### Available Workspace Folder Strategies

LSP4IJ provides several built-in strategies:

- **[ProjectWorkspaceFolderStrategy](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/workspaceFolder/ProjectWorkspaceFolderStrategy.java)** (default): Uses IntelliJ project base directories
- **[SourceRootsWorkspaceFolderStrategy](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/workspaceFolder/SourceRootsWorkspaceFolderStrategy.java)**: Uses module source roots
- **[MarkersWorkspaceFolderStrategy](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/workspaceFolder/MarkersWorkspaceFolderStrategy.java)**: Discovers workspace folders by walking up the directory tree looking for marker files (e.g., `pyproject.toml`, `package.json`)
- **[ConfigurableWorkspaceFolderStrategy](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/features/workspaceFolder/ConfigurableWorkspaceFolderStrategy.java)**: Configurable strategy using JSON configuration

All strategies support both eager loading (all folders sent during initialization) and lazy loading (folders sent progressively as files are opened).

For more details, see the [Workspace Folders documentation](./DeveloperGuide.md#workspace-folders).

## LSP Breadcrumbs Feature

Unlike most features above, `LSPBreadcrumbsFeature` does **not** correspond directly to an LSP feature, but it does build upon `LSPDocumentSymbolFeature` to add breadcrumbs and sticky lines behavior to the IDE. It is _enabled by default_ for all language server definitions except for the HTML and XML language server definition templates. Those implementing custom language server integrations can opt out of these features if desired by overriding the respective methods listed below.

| API                                                             | Description                                                                                                  | Default Behaviour |
|-----------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------|-------------------|
| boolean isEnabled(PsiFile file)                                 | Returns `true` if the the document symbols-based breadcrumbs info provider is enabled and `false` otherwise. | `true` if `isExistingBreadcrumbsProviderOverrideable(file)` is `true` or no other plugin provides breadcrumbs for the languages of the file |
| boolean isExistingBreadcrumbsProviderOverrideable(PsiFile file) | Returns `true` if existing breadcrumbs provider are overrideable and `false` otherwise.                      | `false`           |

## LSP Editor Behavior Feature

Unlike most features above, `EditorBehaviorFeature`, set with `LSPClientFeatures#setEditorBehaviorFeature`, does **not** correspond to an LSP feature. Instead it represents IDE editor behavior features, enhancements, and fixes that, alongside the language server-provided features, help provide an optimal editor experience for LSP4IJ-integrated file types. Note that these features are _disabled by default_ for `LanguageServerDefinition` and _enabled by default_ for `UserDefinedLanguageServerDefinition`. Those implementing custom language server integrations can opt into these features if desired by overriding the respective methods listed below.

| API                                                            | Description                                                                                                                       | Default Behaviour                                                                                    |
|----------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------|
| boolean isEnableStringLiteralImprovements(PsiFile file)        | Returns `true` if editor improvements for string literals are enabled and `false` otherwise.                                      | `true` for user-defined language server definitions; otherwise `false`                               |
| boolean isEnableStatementTerminatorImprovements(PsiFile file)  | Returns `true` if editor improvements for statement terminators are enabled and `false` otherwise.                                | `true` for user-defined language server definitions; otherwise `false`                               |
| boolean isEnableEnterBetweenBracesFix(PsiFile file)            | Returns `true` if the fix for [IJPL-159454](https://youtrack.jetbrains.com/issue/IJPL-159454) is enabled and `false` otherwise.   | `true` for user-defined language server definitions; otherwise `false`                               |
| boolean isEnableTextMateNestedBracesImprovements(PsiFile file) | Returns `true` if editor improvements for nested braces/brackets/parentheses in TextMate files are enabled and `false` otherwise. | `true` for user-defined language server definitions; otherwise `false`                               |
| boolean isEnableSemanticTokensFileViewProvider(PsiFile file)   | Returns `true` if the semantic tokens-based file view provider is enabled and `false` otherwise.                                  | `true`, but a file view provider must be registered for non-user-defined language server definitions |

## JSON-RPC communication feature

You can customize JSON-RPC communication behavior by overriding the `isUseIntAsJsonRpcId()` method:

| Method signature              | Description                                                                                      | Default value |
|-------------------------------|--------------------------------------------------------------------------------------------------|---------------|
| boolean isUseIntAsJsonRpcId() | Returns `true` if JSON-RPC id should be sent as integer instead of string and `false` otherwise. | `false`       |

This feature is useful when working with language servers that require integer IDs for JSON-RPC messages instead of the default string IDs used by LSP4J.

## Custom Launcher Builder

You can customize how the JSON-RPC launcher is built by overriding the `createLauncherBuilder()` method in your `LSPClientFeatures` subclass. This gives you full control over the lsp4j `Launcher.Builder`, including the ability to replace the default `MessageProducer` that reads LSP messages from the server's output stream.

| Method signature                                                        | Description                                                                                                          | Default Behaviour                                                       |
|-------------------------------------------------------------------------|----------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------|
| `<S extends LanguageServer> Launcher.Builder<S> createLauncherBuilder()` | Returns the `Launcher.Builder` used to create the JSON-RPC launcher for communicating with the language server. | Returns a `DefaultLauncherBuilder` that reads messages from the standard input stream. |

The [DefaultLauncherBuilder](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/server/DefaultLauncherBuilder.java) provides a protected `createMessageProducer()` method that you can override to inject a custom `MessageProducer`:

| Method signature                                                                                                                                        | Description                                                                                     | Default Behaviour                                        |
|---------------------------------------------------------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------|----------------------------------------------------------|
| `MessageProducer createMessageProducer(InputStream input, MessageJsonHandler jsonHandler, MessageIssueHandler issueHandler)` | Creates the `MessageProducer` that feeds JSON-RPC messages into the lsp4j processing pipeline. | Returns an `ExtendedStreamMessageProducer` that reads from the input stream. |

### Use case: Non-standard message transport

This API is useful when your language server does not communicate via standard `stdin`/`stdout` streams with Content-Length framing. For example, the Dart Analysis Server uses a legacy JSON protocol and requires a proxy layer that translates between the legacy protocol and LSP. Instead of piping responses through a stream, the proxy can feed parsed messages directly into lsp4j via a custom `MessageProducer` backed by a queue.

Here is how the Dart plugin uses this API:

**Step 1:** Create a custom `MessageProducer` that accepts messages via a queue instead of reading from a stream:

```java
public class DartMessageProducer implements MessageProducer {

    private final LinkedBlockingQueue<String> queue = new LinkedBlockingQueue<>();
    private final MessageJsonHandler jsonHandler;

    public DartMessageProducer(MessageJsonHandler jsonHandler) {
        this.jsonHandler = jsonHandler;
    }

    /** Called by the proxy layer to enqueue a JSON-RPC message. */
    public void enqueue(String json) {
        queue.add(json);
    }

    @Override
    public void listen(MessageConsumer callback) {
        try {
            while (true) {
                String json = queue.take();
                Message message = jsonHandler.parseMessage(new StringReader(json));
                callback.consume(message);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
```

**Step 2:** Create a custom `DefaultLauncherBuilder` subclass that overrides `createMessageProducer()`:

```java
class DartLauncherBuilder<S extends LanguageServer> extends DefaultLauncherBuilder<S> {

    DartLauncherBuilder(@NotNull LSPClientFeatures clientFeatures) {
        super(clientFeatures);
    }

    @Override
    protected @NotNull MessageProducer createMessageProducer(@NotNull InputStream input,
                                                              @NotNull MessageJsonHandler jsonHandler,
                                                              @NotNull MessageIssueHandler issueHandler) {
        DartMessageProducer producer = new DartMessageProducer(jsonHandler);
        // Register the producer so the proxy layer can enqueue responses into it.
        Project project = getClientFeatures().getProject();
        DartMessageProducerRegistry.register(project, producer);
        return producer;
    }
}
```

**Step 3:** Override `createLauncherBuilder()` in your `LSPClientFeatures` subclass:

```java
public class DartLSPClientFeatures extends LSPClientFeatures {

    public DartLSPClientFeatures() {
        super.setCompletionFeature(new DartLSPCompletionFeature());
        super.setDiagnosticFeature(new DartLSPDiagnosticFeature());
    }

    @Override
    public <S extends LanguageServer> @NotNull Launcher.Builder<S> createLauncherBuilder() {
        return new DartLauncherBuilder<>(this);
    }
}
```

## Language server installer

If you need to verify whether your language server is correctly installed, and install it if necessary, 
you can extend the [LanguageServerInstallerBase](https://github.com/redhat-developer/lsp4ij/blob/main/src/main/java/com/redhat/devtools/lsp4ij/installation/LanguageServerInstallerBase.java) like this:

```java
package my.language.server;

import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.redhat.devtools.lsp4ij.installation.LanguageServerInstallerBase;
import org.jetbrains.annotations.NotNull;

/**
 * A custom implementation of the {@link LanguageServerInstallerBase} class for installing a language server.
 * <p>
 * This class provides the logic to check if the language server is installed and performs the actual installation process
 * in steps, updating the progress indicator accordingly.
 */
public class MyLanguageServerInstaller extends LanguageServerInstallerBase {

    /**
     * Checks if the language server is installed.
     * <p>
     * This implementation returns {@code true} to indicate the server is installed, but you should modify it to check
     * the actual installation state of your language server.
     * 
     * @return true if the server is installed, false otherwise.
     */
    @Override
    protected boolean checkServerInstalled(@NotNull ProgressIndicator indicator) {
        // check here if your language server is correctly installed
        progress("Checking if the language server is installed...", indicator);
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();
        return true;
    }

    /**
     * Installs the language server in steps, updating the progress indicator during the process.
     * <p>
     * This implementation provides two installation steps. You can modify this method to match the actual installation
     * steps for your language server.
     * 
     * @param indicator the {@link ProgressIndicator} to update the installation progress.
     * @throws Exception if an error occurs during the installation process.
     */
    @Override
    protected void install(@NotNull ProgressIndicator indicator) throws Exception {
        // process installation of step 1: downloading server components
        progress("Downloading server components...", 0.25, indicator);
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();

        // process installation of step 2: configuring server
        progress("Configuring server...", 0.5, indicator);
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();
        
        // process installation of step 3: finalizing installation
        progress("Finalizing installation...", 0.75, indicator);
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();
        
        // process installation of step 4: installation complete
        progress("Installation complete!", 1.0, indicator);
        // Check if user has canceled the server installer task
        ProgressManager.checkCanceled();
    }
}
```

 * If the installation is global (e.g., the language server will be stored in the HOME directory and shared across all projects), 
you need to register it like this:

```java
package my.language.server;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.installation.ServerInstaller;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

public class MyLanguageServerFactory implements LanguageServerFactory {

    @Override
    @Nullable public ServerInstaller createServerInstaller() {
        return new MyLanguageServerInstaller(); // customize language server installer         
    }
}
```


* If the installation is per project, you need to register it like this:

```java
package my.language.server;

import com.intellij.openapi.project.Project;
import com.redhat.devtools.lsp4ij.LanguageServerFactory;
import com.redhat.devtools.lsp4ij.client.features.LSPClientFeatures;
import org.jetbrains.annotations.NotNull;

public class MyLanguageServerFactory implements LanguageServerFactory {

    @Override
    public @NotNull LSPClientFeatures createClientFeatures() {
        LSPClientFeatures clientFeatures = new LSPClientFeatures();
        clientFeatures.setServerInstaller(new MyLanguageServerInstaller()); // customize language server installer
        return clientFeatures;
    }
}
```
