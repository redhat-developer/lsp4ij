# netcoredbg (.NET)

To debug [.NET](https://dotnet.microsoft.com/) programs written in C#, F# or Visual Basic, you can use
[netcoredbg](https://github.com/Samsung/netcoredbg), the open source debugger of Samsung for .NET, which speaks DAP:
`netcoredbg --interpreter=vscode` talks DAP over its standard input and output, and with `--server=<port>`, it listens
on that port instead.

## Configure DAP server

1. Install the [.NET SDK](https://dotnet.microsoft.com/download), and build the program to debug with `dotnet build`,
   in the `Debug` configuration, its default.

2. Create a DAP Run/Debug configuration, and next to `Debug adapter`, click on `New…`, which creates a debug adapter
   in `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol` (or create it there, with `+`, and
   choose it in `Debug adapter`).

3. Select the `netcoredbg (.NET)` template, and click on `OK`: the run configuration uses the new debug adapter. The
   template fills its settings:

   * the command, `"$USER_HOME$/.lsp4ij/dap/netcoredbg/netcoredbg" --interpreter=vscode` (`netcoredbg.exe` on
     Windows), where the installer puts netcoredbg;
   * the file mappings, for `*.cs`, `*.fs`, `*.fsi`, `*.fsx` and `*.vb`;
   * the launch configuration `Launch .NET program`, which runs the `File` of the run configuration: set it to the
     `.dll` of the program, as `bin/Debug/net10.0/MyApp.dll`. netcoredbg starts it with the `dotnet` on your PATH.
   * the attach configuration `Attach to a .NET process`, see [Attach to a running process](#attach-to-a-running-process).

The first time the DAP server starts, the installer downloads the archive of your OS and CPU from the latest
[netcoredbg release](https://github.com/Samsung/netcoredbg/releases), extracts it into
`$USER_HOME$/.lsp4ij/dap/netcoredbg`, and sets the command to
`"$USER_HOME$/.lsp4ij/dap/netcoredbg/netcoredbg" --interpreter=vscode`. When the GitHub API gives no release, as
when its rate limit is reached, it downloads netcoredbg 3.2.0, see
[GitHub API rate limit](../../Installer.md#github-api-rate-limit). On a Mac with an Intel CPU, it downloads
netcoredbg 3.1.3, since 3.2.0 has no build for it.

To install netcoredbg yourself, extract the archive of a release into a folder of your choice, set the command of the
debug adapter to the `netcoredbg` in it followed by `--interpreter=vscode`, and empty its `Installer` tab, so that LSP4IJ
doesn't install the DAP server.

## Attach to a running process

The template's `Attach to a .NET process` configuration starts netcoredbg, as a launch does, and sends it the `attach`
request: the template checks `Start the debug adapter, and send it the attach request` in the `Attach` debug mode, which
a run configuration takes when you choose the debug adapter (see [Attach](../UserGuide.md#attach)). In the run
configuration, select `Attach` as `Debug Mode`, then click `Edit DAP parameters`, and set the `processId` to the id of
the process, which `ps` gives.
Stopping the session detaches netcoredbg, and the process keeps running.

To connect to a netcoredbg that you started yourself instead, as `netcoredbg --interpreter=vscode --server=4711`,
uncheck `Start the debug adapter, and send it the attach request` in the run configuration: its empty `Port` takes the
one of the debug adapter, `$port`, the `port` of the configuration, 4711.

## Language Support

If you need language support for C# (completion, validation, etc.), you can
[configure the Roslyn Language Server](../../user-defined-ls/roslyn-language-server.md).
