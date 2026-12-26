# Astro Language Server

To enable [Astro](https://astro.build/) language support in your IDE, you can integrate the [Astro Language Server](https://www.npmjs.com/package/@astrojs/language-server) by following these steps:

![Astro LS demo](../images/user-defined-ls/astro-ls/demo_ls.gif)

---

## Step 1: Install the Language Server

1. Open an `.astro` file in your project.
2. Click on **Install Astro Language Server**:

   ![Open file](../images/user-defined-ls/astro-ls/open_file.png)

3. This will open the [New Language Server Dialog](../UserDefinedLanguageServer.md#new-language-server-dialog) with `Astro Language Server` pre-selected:

   ![New Language Server Dialog](../images/user-defined-ls/astro-ls/new_language_server_dialog.png)

4. Click **OK**. This will create the `Astro Language Server` definition and start the installation:

   ![Installing Language Server](../images/user-defined-ls/astro-ls/language_server_installing.png)

5. Once the installation completes, the server should start automatically and provide Astro language support (autocomplete, diagnostics, etc.).

The installer installs `@astrojs/language-server`, `prettier-plugin-astro` and `typescript@6` into
`$USER_HOME$/.lsp4ij/lsp/astro-ls` with `npm init -y` and `npm install`, and sets the command to
`"$USER_HOME$/.lsp4ij/lsp/astro-ls/node_modules/.bin/astro-ls" --stdio` (`astro-ls.cmd` on Windows).
You need [Node.js](https://nodejs.org/en/download), with `npm`, on your PATH.

The server loads TypeScript from the `typescript.tsdk` of its initialization options, and needs TypeScript 6: TypeScript
7 no longer has the `typescript.js` which it loads. If the template first installed the server between July and October
2026, it installed TypeScript 7, and the server fails to start with "Can't find typescript.js or tsserverlibrary.js". To
fix it, take the [update of its template](../UserGuide.md#template-updates), and then click `Reinstall`, or run
`npm install typescript@6 --force` in `$USER_HOME$/.lsp4ij/lsp/astro-ls`.

To install the server yourself, run `npm install -g @astrojs/language-server prettier-plugin-astro typescript@6`, keep
the command of the template, `astro-ls --stdio` (`astro-ls.cmd --stdio` on Windows), and empty the `Installer` tab
before you click **OK**, so that LSP4IJ doesn't install the server. Then set `typescript.tsdk` in the
`Initialization Options` to `typescript/lib` in the directory that `npm root -g` prints, such as
`/usr/local/lib/node_modules/typescript/lib`. The template sets it to
`$USER_HOME$/.lsp4ij/lsp/astro-ls/node_modules/typescript/lib`, which only the installer creates.

### Troubleshooting Installation

If the installation fails, you can customize the installation settings in the **Installer** tab,  
then click on the **Run Installation** hyperlink to reinstall the server:

![Installer tab](../images/user-defined-ls/astro-ls/installer_tab.png)

See [Installer descriptor](../Installer.md) for more information.

---

## Step 2: Install TextMate Bundle

Since IntelliJ does not provide native Astro TextMate support, and the language server does not handle syntax highlighting, you need to set up a TextMate bundle manually.

* Clone the Astro language tools repository:

  ```bash
  git clone https://github.com/withastro/language-tools.git
  ```

* Remove this [snippets section](https://github.com/withastro/language-tools/blob/main/packages/vscode/package.json#L45-L49) from the package.json
  Otherwise, IntelliJ will fail to import the TextMate bundle.

* Open TextMate Bundles settings

![TextMate Bundles Settings](../images/user-defined-ls/textmate_bundles_settings.png)

* Click the `+` button and select the folder [language-tools/packages/vscode](https://github.com/withastro/language-tools/tree/main/packages/vscode) folder.
  This folder contains the modified package.json and the TextMate grammar.

Once done, IntelliJ will apply syntax highlighting, bracket matching, and other basic editor features for .astro files.
