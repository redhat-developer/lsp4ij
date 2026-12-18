# Ecstasy Language Server

To edit [Ecstasy](https://xtclang.org/) (`.x`) files in your IDE, you can integrate the Ecstasy Language Server of the
[XDK](https://github.com/xtclang/xvm) by following these steps.

The Ecstasy Language Support plugin of the JetBrains Marketplace starts the same language server, and adds what a
language server doesn't, as run configurations for Ecstasy modules. Use the template in an IDE which doesn't have that
plugin: with both, two language servers would answer for each `.x` file.

## Install the language server

1. [Install Java](https://adoptium.net/) 25 or later, and make sure that `java` is on your PATH: the command starts the
   server with `java -jar`. Close and reopen your IDE if you changed the PATH.

2. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

3. **Select Ecstasy Language Server as the template** from the available options. This will populate the command field
   with
   `java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar "$USER_HOME$/.lsp4ij/lsp/xtc-lsp/extension/server/lsp-server.jar"`,
   where the installer puts the server, and the mappings, which map `*.x` files to the `xtc` language id.

4. **Click OK** to apply the changes, and you should see the language server in the
   [LSP console](../UserGuide.md#lsp-console).

The first time the server starts, the installer of the template checks that the jar is there, and if it isn't, it
downloads the `xtc-language-*.vsix` asset of the latest [XDK release](https://github.com/xtclang/xvm/releases), the
Ecstasy extension of VS Code, which has the language server in it, and extracts it into
`$USER_HOME$/.lsp4ij/lsp/xtc-lsp`, where the command of the template starts it:

```
java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar "$USER_HOME$/.lsp4ij/lsp/xtc-lsp/extension/server/lsp-server.jar"
```

Before each start, the installer checks that `java` runs where the server starts. A Java older than 25 runs, but can't
run the server, which then stops: the [LSP console](../UserGuide.md#lsp-console) shows its error.

To install the server yourself, download an `xtc-language-*.vsix` from the
[XDK releases](https://github.com/xtclang/xvm/releases), which is a zip file, extract its
`extension/server/lsp-server.jar`, set its path in the command, as
`java --enable-native-access=ALL-UNNAMED -Djava.awt.headless=true -jar "/path/to/lsp-server.jar"`, and empty the
`Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

## Syntax coloring

The language server colors the code itself, with semantic tokens. For colors before the server has started, add the
TextMate grammar which the installer extracted with it:

* Open the `Editor | TextMate Bundles` settings, click the `+` button, and select the folder
  `$USER_HOME$/.lsp4ij/lsp/xtc-lsp/extension`, with your home folder in place of `$USER_HOME$`. This folder has the
  `package.json` and the TextMate grammar of the extension.
