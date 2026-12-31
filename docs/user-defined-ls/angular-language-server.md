# Angular Language Server

To enable [Angular](https://angular.dev/) support in your IDE, you can integrate the
[Angular Language Server](https://github.com/angular/angular/tree/main/vscode-ng-language-service), the one of the
Angular extension for Visual Studio Code. In the templates of your components, in HTML files and inside TypeScript
files, it gives the errors, completion, hover, navigation, rename and quick fixes.

## Install the language server

You need [Node.js](https://nodejs.org/en/download) with `npm` on your PATH: 22 from 22.22.3 on, 24 from 24.15 on, or 26
and later. The server doesn't support 23, 25, and older versions of 22 and 24.

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `Angular Language Server` as the template.
3. Click `OK`, and open an HTML or TypeScript file of your Angular project.

![HTML template of a component with an error and the completion of the Angular Language Server](../images/user-defined-ls/angular-language-server/editor.png)

The banner of an editor doesn't suggest this template, since LSP4IJ can't tell whether a project uses Angular.

At the first start, the [installer](../Installer.md) installs the `@angular/language-server` npm package into
`$USER_HOME$/.lsp4ij/lsp/angular-language-server`, and sets the command to its `ngserver` (`ngserver.cmd` on Windows).

## Set up the project

Install the packages of the project first, as with `npm install`: the language server needs its `@angular/core`. In a
project without Angular it does nothing.

The latest version of the language server supports projects with older versions of Angular too, as the extension for
Visual Studio Code does.

With `"strictTemplates": false` in the `tsconfig.json`, the server doesn't rename.

It covers the templates only. For the TypeScript code of the components, add the
[TypeScript Language Server](./typescript-language-server.md) next to it, unless your IDE supports TypeScript itself.

## Files

| Files    | Language id  |
|----------|--------------|
| `*.html` | `html`       |
| `*.ts`   | `typescript` |

## Go to the component of a template

`Go to component` above an HTML template opens the component which uses it. When several components use it, the text is
`Used as templateUrl in 2 components`, and a popup shows them.

## Configure the language server

The options of the command, in the `Server` tab:

| Option                                               | What it does                                                                          |
|------------------------------------------------------|---------------------------------------------------------------------------------------|
| `--ngProbeLocations`, `--tsProbeLocations`           | Where the server finds its `@angular/language-service` and its TypeScript. Required.  |
| `--includeCompletionsWithSnippetText`                | Completes with placeholders. The template sets it.                                    |
| `--includeAutomaticOptionalChainCompletions`         | Completes the members of a value which may be undefined with `?.`. The template sets it. |
| `--forceStrictTemplates`                             | Checks with `strictTemplates`, whatever the `tsconfig.json` says.                     |
| `--suppressAngularDiagnosticCodes 8001,8002`         | Doesn't report the errors with these codes.                                           |

The `Configuration` tab holds its settings, with completion and validation, for the inlay hints and the document symbols.
For instance, to show the types of the variables of `@for` and `@let`:

```json
{
  "angular.inlayHints.variableTypes.forLoopVariableTypes": true,
  "angular.inlayHints.variableTypes.letDeclarationTypes": true
}
```
