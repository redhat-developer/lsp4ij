# WGSL Analyzer

To enable [WGSL](https://www.w3.org/TR/WGSL/) language support in your IDE, you can integrate the [wgsl-analyzer](https://github.com/wgsl-analyzer/wgsl-analyzer) by following these steps:

![WGSL Analyzer demo](../images/user-defined-ls/wgsl-analyzer/demo_ls.gif)

---

## Step 1: Install the Language Server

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
executable, or keep the command of the template if `wgsl-analyzer` is on the `PATH`, and empty the `Installer` tab
before you click **OK**, so that LSP4IJ doesn't install the server.

### Troubleshooting Installation

If the installation fails, you can customize the installation settings in the **Installer** tab,  
then click on the **Run Installation** hyperlink to reinstall the server:

![Installer tab](../images/user-defined-ls/wgsl-analyzer/installer_tab.png)

See [Installer descriptor](../Installer.md) for more information.

---

## Step 2: Install TextMate Bundle

Since IntelliJ does not provide native WGSL TextMate support, and the language server does not handle syntax highlighting, you need to set up a TextMate bundle manually.

* Clone the wgsl-analyzer repository:

  ```bash
  git clone https://github.com/wgsl-analyzer/wgsl-analyzer.git
  ```

* Open TextMate Bundles settings

![TextMate Bundles Settings](../images/user-defined-ls/textmate_bundles_settings.png)

* Click the `+` button and select the folder [wgsl-analyzer/editors/code](https://github.com/wgsl-analyzer/wgsl-analyzer/tree/main/editors/code) folder.
  This folder contains the package.json and the TextMate grammar.

Once done, IntelliJ will apply syntax highlighting, bracket matching, and other basic editor features for .wgsl files.
