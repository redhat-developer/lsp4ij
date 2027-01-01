# WGSL Analyzer

To enable [WGSL](https://www.w3.org/TR/WGSL/) language support in your IDE, you can integrate the [wgsl-analyzer](https://github.com/wgsl-analyzer/wgsl-analyzer) by following these steps:

![WGSL Analyzer demo](../images/user-defined-ls/wgsl-analyzer/demo_ls.gif)

---

## Install the Language Server

1. Open an `.wgsl` file in your project.
2. Click on **Install WGSL Analyzer**:

   ![Open file](../images/user-defined-ls/wgsl-analyzer/open_file.png)

3. This will open the [New Language Server Dialog](../UserDefinedLanguageServer.md#new-language-server-dialog) with `WGSL Analyzer` pre-selected:

   ![New Language Server Dialog](../images/user-defined-ls/wgsl-analyzer/new_language_server_dialog.png)

4. Click **OK**. This will create the `WGSL Analyzer` definition and start the installation:

   ![Installing Language Server](../images/user-defined-ls/wgsl-analyzer/language_server_installing.png)

5. Once the installation completes, the server should start automatically and provide [WGSL](https://www.w3.org/TR/WGSL/) language support (autocomplete, diagnostics, etc.).

The installer downloads the asset of the latest [wgsl-analyzer release](https://github.com/wgsl-analyzer/wgsl-analyzer/releases)
for your OS and architecture into `$USER_HOME$/.lsp4ij/lsp/wgsl-analyzer`, and sets the command to the executable,
as `"$USER_HOME$/.lsp4ij/lsp/wgsl-analyzer/wgsl-analyzer-x86_64-unknown-linux-gnu"` on Linux x64 or
`"$USER_HOME$/.lsp4ij/lsp/wgsl-analyzer/wgsl-analyzer.exe"` on Windows. Until then, the command is the one of the
template, `wgsl-analyzer` (`wgsl-analyzer.exe` on Windows), the wgsl-analyzer on the `PATH`, which also starts if the
installation fails.

To install the server yourself, download and extract that asset, set the command in the `Server` tab to the
executable, or keep the command of the template if `wgsl-analyzer` is on the `PATH`, and remove the `check` and the
`run` in the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

### Troubleshooting Installation

If the installation fails, you can customize the installation settings in the **Installer** tab,  
then click on the **Run Installation** hyperlink to reinstall the server:

![Installer tab](../images/user-defined-ls/wgsl-analyzer/installer_tab.png)

See [Installer descriptor](../Installer.md) for more information.

---

## Syntax highlighting

IntelliJ has no TextMate grammar for WGSL and WESL, and LSP4IJ installs one automatically: at the first start of the
server, the [installer](../Installer.md#task-textmatebundle) downloads the grammars of
[the wgsl-analyzer extension of VS Code](https://open-vsx.org/extension/wgsl-analyzer/wgsl-analyzer) into
`$USER_HOME$/.lsp4ij/textmate/wgsl`. The open files get their colors without a restart of the IDE.

It installs no grammars in these cases:

* Your IDE has colors for WGSL or WESL already, as of a plugin or of your own bundle in
  `Settings | Editor | TextMate Bundles`. If it has them for only one of the two, add a bundle for the other one
  there.
* The `Installer` tab of the server has no `start`, as it is empty. Copy the `start` of a new server from the template
  into it, without its `check` and `run` if you installed the server yourself.
* You created the server before LSP4IJ 0.31.3. Take the [update of its template](../UserGuide.md#template-updates).
