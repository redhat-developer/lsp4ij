# EmmyLua Debug Adapter (Lua)

To debug [Lua](https://www.lua.org/) programs, you can use [emmylua_dap](https://github.com/EmmyLuaLs/emmylua_dap), the
debug adapter of EmmyLua, which speaks DAP over its standard input and output. It debugs Lua 5.1 to 5.4 and LuaJIT
through [emmy_core](https://github.com/EmmyLua/EmmyLuaDebugger), a library which the program loads, and which the debug
adapter connects to.

## Prepare the Lua program

1. Download the archive of your OS from the latest
   [EmmyLuaDebugger release](https://github.com/EmmyLua/EmmyLuaDebugger/releases), and extract `emmy_core` from it:
   `emmy_core.dll` on Windows, `emmy_core.so` on Linux and `emmy_core.dylib` on macOS.

2. Load it at the start of the program, and listen for the debug adapter, here with `emmy_core.dylib` in the folder
   `/path/to/emmy`:

   ```lua
   package.cpath = package.cpath .. ";/path/to/emmy/?.dylib"
   local dbg = require("emmy_core")
   dbg.tcpListen("localhost", 9966)
   dbg.waitIDE()
   ```

   `waitIDE()` waits until the debug adapter connects, so that the breakpoints are set before the program goes on.

## Configure DAP server

1. Create a DAP Run/Debug configuration, and next to `Debug adapter`, click on `New…`, which creates a debug adapter
   in `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol` (or create it there, with `+`, and
   choose it in `Debug adapter`).

2. Select the `EmmyLua Debug Adapter (Lua)` template, and click on `OK`: the run configuration uses the new debug
   adapter. The template fills its settings:

   * the command, `"$USER_HOME$/.lsp4ij/dap/emmylua-dap/emmylua_dap"` (`emmylua_dap.exe` on Windows), where the
     installer puts the debug adapter;
   * the file mappings, for `*.lua`;
   * the launch configuration `Debug a Lua program that loads emmy_core`, which connects to the `host` and `port` of
     `tcpListen` in the program, and finds the files of the program in its `sourcePaths`, the working directory of
     the run configuration.

3. Start the Lua program, which waits for the debug adapter, and then debug the run configuration.

The first time the DAP server starts, the installer downloads the archive of your OS and CPU from the latest
[emmylua_dap release](https://github.com/EmmyLuaLs/emmylua_dap/releases), extracts it into
`$USER_HOME$/.lsp4ij/dap/emmylua-dap`, and sets the command to `"$USER_HOME$/.lsp4ij/dap/emmylua-dap/emmylua_dap"`.
When the GitHub API gives no release, as when its rate limit is reached, it downloads emmylua_dap 0.5.0, see
[GitHub API rate limit](../../Installer.md#github-api-rate-limit).

To install emmylua_dap yourself, extract the archive of a release into a folder of your choice, set the command of the
debug adapter to the `emmylua_dap` in it, and empty its `Installer` tab, so that LSP4IJ doesn't install the DAP server.
