# Godot debug adapter

To debug [GDScript](https://docs.godotengine.org/en/stable/tutorials/scripting/gdscript/index.html), you can use the debug
adapter of the [Godot](https://godotengine.org/) editor. The editor starts it with the project, so there is nothing to
install besides Godot. The template needs LSP4IJ 0.31.3 or later.

![A scene which stopped at a breakpoint](../images/godot/debug.png)

## Configure the debug adapter

1. Open your project in the Godot editor, and leave it running.
2. In `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`, click `+`, then `Choose template...`,
   and select `godot`.
3. Click `OK`. The debug adapter has no command, as it runs already: LSP4IJ connects to it at `127.0.0.1`, port 6006,
   the `Address` and the `Port` of its `Configuration` tab.

## Debug a scene

Set a breakpoint in a `*.gd` file, and choose `Debug` in the context menu of its editor. The Godot editor starts the main
scene of the project, which stops at the breakpoint. `Stop` ends the scene, and the Godot editor goes on running.

`Debug configuration:` of the run configuration says what to debug:

| Debug configuration                       | What it does                                                                       |
|-------------------------------------------|------------------------------------------------------------------------------------|
| Run the main scene                        | starts the main scene of the project                                               |
| Run the current scene of the Godot editor | starts the scene which is open in the Godot editor                                 |
| Attach to the scene which runs            | debugs the scene which you started in the Godot editor. `Stop` leaves it running   |

To start another scene, set `scene` in `DAP parameters (JSON)` to its path, as `"res://levels/level_1.tscn"`:

```json
{
  "type": "godot",
  "name": "Run level 1",
  "request": "launch",
  "project": "${workspaceFolder}",
  "scene": "res://levels/level_1.tscn"
}
```

`"request": "launch"` has the debug adapter start the scene, although the debug mode is `Attach`, as LSP4IJ connects to a
debug adapter which runs already (see [Attach](../UserGuide.md#attach)).

## If it doesn't start

The `Console` tab of the debug session shows one of these errors:

- `Cannot connect to the debug adapter at 127.0.0.1:6006`: start the Godot editor with the project.
- `The editor and client are working on different paths`: the Godot editor has another project open than the one of
  `project`. If the `project.godot` file is in a folder of your project, set `project` to that folder, as
  `"${workspaceFolder}/game"`.
- `Can't attach to a running session since there isn't one`: start the scene in the Godot editor first, or choose
  `Run the main scene`.

The port is in the settings of the Godot editor, under `Network | Debug Adapter`, and `godot --editor --dap-port 6106`
starts an editor with another one.

## Language support

See the [Godot Language Server](../../user-defined-ls/godot.md).
