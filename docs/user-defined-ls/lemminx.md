# XML Language Server (LemMinX)

You can use the [LemMinX XML language server](https://github.com/eclipse/lemminx) to test the support of XML files by
LSP4IJ.

The `XML Language Server` template is listed in `Choose template...` only in a development IDE, which runs with
`idea.plugin.in.sandbox.mode`, as `runIde` does.

## Install the language server

1. **Install Java**, and make sure that `java` is on your PATH: the command of the template starts LemMinX with it.

2. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

3. **Select XML Language Server as the template** from the available options. This will populate the command field
   with:

   ```
   java -classpath "$USER_HOME$/.lsp4ij/lsp/lemminx/org.eclipse.lemminx-uber.jar" org.eclipse.lemminx.XMLServerLauncher
   ```

   and the mappings, which map XML and DTD files, and `*.xsd`, `*.xsl`, `*.xslt`, `*.rng` and `*.rnc` files.

4. **Click OK** to apply the changes. You should now have the language server in the
   [LSP console](../UserGuide.md#lsp-console).

At the first start of the language server, as when you open an XML file, the installer of the template downloads the
LemMinX 0.31.2 uber jar from the [Eclipse download site](https://download.eclipse.org/justj/?file=lemminx/releases)
into `$USER_HOME$/.lsp4ij/lsp/lemminx/org.eclipse.lemminx-uber.jar`, where the command starts it.

## Transport

LemMinX talks LSP over its standard input and output, with the command above, or over a socket: set `Transport` to
`Socket` with `Start the language server, LSP4IJ connects to it`, and LSP4IJ changes the launcher class to
`XMLServerSocketLauncher` and adds the `--port` argument to the command:

```
java -classpath "$USER_HOME$/.lsp4ij/lsp/lemminx/org.eclipse.lemminx-uber.jar" org.eclipse.lemminx.XMLServerSocketLauncher --port ${port}
```

LemMinX then listens on that port, and LSP4IJ connects to it. See
[Transport](../UserDefinedLanguageServer.md#transport).
