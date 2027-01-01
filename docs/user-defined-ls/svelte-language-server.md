# Svelte Language Server

https://svelte.dev/

## Install the language server

1. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server Protocol (LSP). For more information, refer to the [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

2. **Select `Svelte Language Server` as the template** from the available options.
   This will populate the command field with a default command, `svelteserver --stdio` (`svelteserver.cmd --stdio` on
   Windows). When a `.svelte` file is opened the first time, the installer installs the `svelte-language-server` npm
   package into `$USER_HOME$/.lsp4ij/lsp/svelte-language-server` with `npm init -y` and `npm install`, and sets
   the command to
   `"$USER_HOME$/.lsp4ij/lsp/svelte-language-server/node_modules/.bin/svelteserver" --stdio` (`svelteserver.cmd` on
   Windows). Then Svelte support should be available. You need [Node.js](https://nodejs.org/en/download), with `npm`,
   on your PATH.

   To install the server yourself, run `npm install -g svelte-language-server`, keep the command of the template, and
   remove the `check` and the `run` in the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the
   server.

   ![Svelte LS template](../images/user-defined-ls/svelte-language-server/select_template.png)

## Syntax highlighting

IntelliJ has no TextMate grammar for Svelte, and LSP4IJ installs one automatically: at the first start of the server,
the [installer](../Installer.md#task-textmatebundle) downloads the grammars of
[the Svelte extension of VS Code](https://open-vsx.org/extension/svelte/svelte-vscode) into
`$USER_HOME$/.lsp4ij/textmate/svelte`. The open files get their colors without a restart of the IDE.

It installs no grammars in these cases:

* Your IDE has colors for Svelte already, as of a plugin or of your own bundle in
  `Settings | Editor | TextMate Bundles`.
* The `Installer` tab of the server has no `start`, as it is empty. Copy the `start` of a new server from the template
  into it, without its `check` and `run` if you installed the server yourself.
* You created the server before LSP4IJ 0.31.3. Take the [update of its template](../UserGuide.md#template-updates).
