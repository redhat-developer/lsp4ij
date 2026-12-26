# TypeScript Language Server

You can use the [TypeScript language server](https://github.com/typescript-language-server/typescript-language-server) to benefit from `TypeScript`, `React` and `JavaScript` support:

![TypeScript demo](../images/user-defined-ls/typescript-language-server/demo_ls.gif)

## Install the language server

* [Install Node.js](https://nodejs.org/en/download), with `npm`.
* Create the TypeScript Language Server with the [language server template](../UserDefinedLanguageServer.md#using-template):

![TypeScript server dialog](../images/user-defined-ls/typescript-language-server/select_template.png)

The first time the server starts, the installer of the template installs, with
`npm init -y` and `npm install typescript-language-server@latest typescript@6 --force`, into
`$USER_HOME$/.lsp4ij/lsp/typescript-language-server`:

* [TypeScript language server](https://github.com/typescript-language-server/typescript-language-server). This project
  delegates the LSP operations (completion, diagnostics, etc) to the **tsserver** from [TypeScript](https://github.com/microsoft/TypeScript)
  which doesn't support LSP.
* [TypeScript](https://github.com/microsoft/TypeScript) 6, which hosts the **tsserver**. TypeScript 7, the default
  version of `npm install typescript` since July 2026, has no **tsserver**, so typescript-language-server can't use it
  ([typescript-language-server#1110](https://github.com/typescript-language-server/typescript-language-server/issues/1110)).

A server created from the template before its installer named `typescript@6` keeps its own installer, which installs
TypeScript 7 now, so the server fails to start with "Could not find a valid TypeScript installation". To fix it, run
`npm install typescript@6 --force` in `$USER_HOME$/.lsp4ij/lsp/typescript-language-server`, or create the server again
from the template.

It then sets the command to
`"$USER_HOME$/.lsp4ij/lsp/typescript-language-server/node_modules/.bin/typescript-language-server" --stdio`
(`typescript-language-server.cmd` on Windows).

The server talks LSP over its standard input and output only (`--stdio`), so the template lists only `stdio` in its
transports.

To install the server yourself, [read the "Installing" section](https://github.com/typescript-language-server/typescript-language-server?tab=readme-ov-file#installing),
basically, open a terminal and execute **npm install -g typescript-language-server typescript@6**. As the command adds
**typescript-language-server** to your OS PATH, close and reopen your IDE to update this PATH. Keep the command of the
template, `typescript-language-server --stdio` (`typescript-language-server.cmd --stdio` on Windows), and empty
the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

## Debugging

If you need to Run/Debug JavaScript/TypeScript program, you can [configure the VSCode JS Debug DAP server](../dap/user-defined-dap/vscode-js-debug.md).

![Debugging / Threads](../dap/images/vscode-js-debug/debug_threads_tab.png)
