# Ada Language Server

To enable [Ada](https://ada-lang.io/) language support in your IDE, you can integrate the [Ada Language Server](https://github.com/AdaCore/ada_language_server) by following these steps:

![Ada LS demo](../images/user-defined-ls/ada-language-server/demo_ls.gif)

---

## Step 1: Install the Language Server

1. Open an `.adb` file in your project.
2. Click on **Install Ada Language Server**:

   ![Open file](../images/user-defined-ls/ada-language-server/open_file.png)

3. This will open the [New Language Server Dialog](../UserDefinedLanguageServer.md#new-language-server-dialog) with `Ada Language Server` pre-selected:

   ![New Language Server Dialog](../images/user-defined-ls/ada-language-server/new_language_server_dialog.png)

4. Click **OK**. This will create the `Ada Language Server` definition and start the installation:

   ![Installing Language Server](../images/user-defined-ls/ada-language-server/language_server_installing.png)

5. Once the installation completes, the server should start automatically and provide Ada language support (autocomplete, diagnostics, etc.).

The installer downloads the `als-*-<os>-<arch>.tar.gz` asset of the latest
[Ada Language Server release](https://github.com/AdaCore/ada_language_server/releases), extracts it into
`$USER_HOME$/.lsp4ij/lsp/ada_language_server`, and sets the command to the `ada_language_server` executable in it,
as `"$USER_HOME$/.lsp4ij/lsp/ada_language_server/integration/vscode/ada/x64/linux/ada_language_server"` on Linux x64.
Until then, the command is the one of the template, `ada_language_server` (`ada_language_server.exe` on Windows), the
Ada Language Server on the `PATH`, which also starts if the installation fails.

To install the server yourself, extract that asset into a folder of your choice, set the command in the `Server` tab
to its `integration/vscode/ada/<arch>/<os>/ada_language_server` executable (`ada_language_server.exe` on Windows), or
keep the command of the template if `ada_language_server` is on the `PATH`, and empty the `Installer` tab before you
click **OK**, so that LSP4IJ doesn't install the server.

### Troubleshooting Installation

If the installation fails, you can customize the installation settings in the **Installer** tab,  
then click on the **Run Installation** hyperlink to reinstall the server:

   ![Installer tab](../images/user-defined-ls/ada-language-server/installer_tab.png)

See [Installer descriptor](../Installer.md) for more information.

---

## Step 2: Install TextMate Bundle

Since IntelliJ does not provide native Ada TextMate support, and the language server does not handle syntax highlighting, you need to set up a TextMate bundle manually.

* Clone the Ada language tools repository:

  ```bash
  git clone https://github.com/AdaCore/ada_language_server.git
  ```

* Open TextMate Bundles settings

![TextMate Bundles Settings](../images/user-defined-ls/textmate_bundles_settings.png)

* Click the `+` button and select the folder [ada_language_server/integration/vscode/ada](https://github.com/AdaCore/ada_language_server/tree/master/integration/vscode/ada) folder.
  This folder contains the package.json and the TextMate grammar.

Once done, IntelliJ will apply syntax highlighting, bracket matching, and other basic editor features for .adb files.

