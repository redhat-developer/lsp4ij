# Smart Data Lake Language Server

To edit the HOCON configuration files of [Smart Data Lake Builder](https://smartdatalake.ch/) in your IDE, you can
integrate the [Smart Data Lake Language Server](https://github.com/smart-data-lake/sdl-lsp) (`sdl-lsp`) by following
these steps.

## Install the language server

1. [Install Java](https://adoptium.net/), and make sure that `java` is on your PATH: the command starts the server
   with `java -jar`. Close and reopen your IDE if you changed the PATH.

2. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

3. **Select Smart Data Lake Language Server as the template** from the available options. This will populate the
   command field with `java -jar "$USER_HOME$/.lsp4ij/lsp/sdl-lsp/sdl-lsp.jar"`, where the installer puts sdl-lsp, and
   the mappings, which map `*.conf` files to the `hocon` language id.

4. **Click OK** to apply the changes, and you should see the language server in the
   [LSP console](../UserGuide.md#lsp-console).

The first time the server starts, the installer of the template runs the command, and as long as the jar isn't there,
it downloads the `sdl-lsp.jar` asset of the latest
[sdl-lsp release](https://github.com/smart-data-lake/sdl-lsp/releases) into `$USER_HOME$/.lsp4ij/lsp/sdl-lsp`, as
the installers of the other templates do, where the command of the template starts it:

```
java -jar "$USER_HOME$/.lsp4ij/lsp/sdl-lsp/sdl-lsp.jar"
```

Every project uses that jar. LSP4IJ before 0.30.3 downloaded it into the `.sdlb` folder of the project: a server created
then keeps its command, which takes the jar from the `.sdlb` folder of the project in which the language server starts.

To install `sdl-lsp` yourself, download a `sdl-lsp*.jar` from the
[sdl-lsp releases](https://github.com/smart-data-lake/sdl-lsp/releases), set its path in the command, as
`java -jar "/path/to/sdl-lsp.jar"`, and empty the `Installer` tab before you click **OK**, so that LSP4IJ doesn't
install the server.
