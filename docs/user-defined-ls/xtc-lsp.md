# Ecstasy Language Server

To edit [Ecstasy](https://xtclang.org/) (`.x`) files in your IDE, you can integrate the Ecstasy Language Server of the
[XDK](https://github.com/xtclang/xvm) by following these steps.

The [Ecstasy Language Support](https://plugins.jetbrains.com/plugin/31202-ecstasy-language-support) plugin starts the
same language server, and adds what a language server doesn't, as run configurations for Ecstasy modules. Use the
template in an IDE without that plugin: with both, two language servers would answer for each `.x` file.

![Ecstasy Language Server in IntelliJ IDEA](../images/user-defined-ls/xtc-lsp/demo_ls.png)

The language server colors the code, shows the names of parameters as inlay hints, and runs a module or counts the
references of a method with code lenses. The LSP console shows it while it runs.

## Install the language server

1. [Install Java](https://adoptium.net/) 25 or later, and make sure that `java` is on your PATH: the command starts the
   server with `java -jar`. Close and reopen your IDE if you changed the PATH.

2. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

3. **Select Ecstasy Language Server as the template** from the available options. This will populate the command field
   with
   `java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar "$USER_HOME$/.lsp4ij/lsp/xtc-lsp/lsp-server-all.jar"`,
   where the installer puts the server, and the mappings, which map `*.x` files to the `xtc` language id.

   ![Ecstasy Language Server template](../images/user-defined-ls/xtc-lsp/select_template.png)

4. **Click OK** to apply the changes, and you should see the language server in the
   [LSP console](../UserGuide.md#lsp-console).

The first time the server starts, the installer of the template checks that the jar is there, and if it isn't, it
downloads `lsp-server-all.jar` of the latest [XDK release](https://github.com/xtclang/xvm/releases), the language
server with all that it needs, into `$USER_HOME$/.lsp4ij/lsp/xtc-lsp`, where the command of the template starts it:

```
java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar "$USER_HOME$/.lsp4ij/lsp/xtc-lsp/lsp-server-all.jar"
```

The download comes from <https://github.com/xtclang/xvm/releases/latest/download/lsp-server-all.jar>, which is always
the jar of the latest release. To get a newer release later, use `Reinstall` in the context menu of the language server on
the settings page (see [Installer](../Installer.md)).

Before each start, the installer checks that `java` runs where the server starts. A Java older than 25 runs, but can't
run the server, which then stops: the [LSP console](../UserGuide.md#lsp-console) shows its error.

To install the server yourself, download `lsp-server-<version>-all.jar` from an
[XDK release](https://github.com/xtclang/xvm/releases), or the build of the XDK's master from its
[language server snapshot release](https://github.com/xtclang/xvm/releases/tag/lsp-server-snapshots), set its path in
the command, as
`java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar "/path/to/lsp-server-<version>-all.jar"`, and
empty the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

## In the editor

The language server answers for hover and Quick Documentation:

![Hover over an Ecstasy type](../images/user-defined-ls/xtc-lsp/hover.png)

and completes code:

![Completion of an Ecstasy method](../images/user-defined-ls/xtc-lsp/completion.png)

It also goes to definitions and implementations, finds references, formats code, shows signature help, the outline in
the Structure view and the breadcrumbs, and folds code.

## Syntax coloring

The language server colors the code itself, with semantic tokens. For colors before the server has started, add the
TextMate grammar of the Ecstasy extension of VS Code:

* Download an `xtc-language-*.vsix` from the [XDK releases](https://github.com/xtclang/xvm/releases), which is a zip
  file, and extract it.
* Open the `Editor | TextMate Bundles` settings, click the `+` button, and select its `extension` folder, which has the
  `package.json` and the TextMate grammar of the extension.
