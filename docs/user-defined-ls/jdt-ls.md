# JDT Language Server

You can use [Eclipse JDT LS](https://github.com/eclipse-jdtls/eclipse.jdt.ls), the Java language server of Eclipse,
to test the support of Java files by LSP4IJ.

The `JDT Language Server` template is listed in `Choose template...` only in a development IDE, which runs with
`idea.plugin.in.sandbox.mode`, as `runIde` does.

## Install the language server

1. **Install Java 25 or later**: Eclipse JDT LS needs Java 25 or later to run, so make sure that `JAVA_HOME` is set to
   such a JDK before you start your IDE. The `jdtls` launcher of the command is a Python script, which needs Python 3.9
   or later.

2. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

3. **Select JDT Language Server as the template** from the available options. This will populate the command field
   with:

   ```
   "$USER_HOME$/.lsp4ij/lsp/jdt-ls/bin/jdtls" -configuration "$USER_HOME$/.cache/jdtls" -data "$USER_HOME$/.lsp4ij/lsp/jdt-ls/data/$ProjectLocationHash$"
   ```

   with `bin/jdtls.bat` on Windows, and the mappings, which map Java files to the `java` language id.

4. **Click OK** to apply the changes. You should now have the language server in the
   [LSP console](../UserGuide.md#lsp-console).

The first time the server starts, the installer of the template downloads
[jdt-language-server-latest.tar.gz](https://www.eclipse.org/downloads/download.php?file=/jdtls/snapshots/jdt-language-server-latest.tar.gz)
and extracts it into `$USER_HOME$/.lsp4ij/lsp/jdt-ls`, where the command starts Eclipse JDT LS.

If you extracted `jdt-language-server-latest.tar.gz` somewhere else, change that directory in the command, and empty
the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

## The data directory

Eclipse JDT LS stores the information of each workspace in its data directory, the `-data` of the command:
`$USER_HOME$/.lsp4ij/lsp/jdt-ls/data/$ProjectLocationHash$`, a folder of its own for each project, outside the project,
see [`$ProjectLocationHash$`](../UserDefinedLanguageServer.md#macro-syntax). LSP4IJ before 0.30.3 used
`$PROJECT_DIR$/jdtls-data`: a server created then keeps it.
