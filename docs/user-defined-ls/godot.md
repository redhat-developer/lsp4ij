# Godot Language Server

To enable [GDScript](https://docs.godotengine.org/en/stable/tutorials/scripting/gdscript/index.html) language support in
your IDE, you can use the language server of the [Godot](https://godotengine.org/) editor. The editor starts it with the
project, so there is nothing to install besides Godot.

## Connect to the language server

1. Open your project in the Godot editor, and leave it running.
2. Open a `*.gd` file of the project in your IDE, and click `Install Godot Language Server` in the banner of its editor.
   Or open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog), and select
   `Godot Language Server` as the template.
3. Click `OK`. LSP4IJ connects to the language server at `127.0.0.1`, port 6005.

![GDScript file with an error and the completion of Godot](../images/user-defined-ls/godot/editor.png)

The language server has completion, diagnostics, hover, signature help, go to declaration, find usages, rename, the
highlighting of the usages of a name, and the structure of a file. It has no syntax highlighting: for it, add a TextMate
bundle for GDScript in `Settings | Editor | TextMate Bundles`.

## While the Godot editor doesn't run

A notification says `Nothing listens on 127.0.0.1:6005`. Start the Godot editor with the project: LSP4IJ connects to it
at your next edit of a `*.gd` file, as it does after you close and start the Godot editor.

## One project at a time

The language server knows the project which the Godot editor has open. Connected from another project, it says
`The GDScript Language Server might not work correctly with other projects than the one opened in Godot.` Open the folder
which has the `project.godot` file in your IDE.

A second Godot editor can't use the same ports. Start it with other ones, as
`godot --editor --lsp-port 6105 --dap-port 6106`, and set the `Port` of the language server to it, in the `Server` tab. To have both, create a language server for
each project, with [Store in](../UserDefinedLanguageServer.md#new-language-server-dialog) `This project`. The port is
also in the settings of the Godot editor, under `Network | Language Server`.

## Debug

See the [Godot debug adapter](../dap/user-defined-dap/godot.md).
