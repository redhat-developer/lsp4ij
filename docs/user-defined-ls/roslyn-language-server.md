# C# Language Server (Roslyn)

To enable C# language support in your IDE, you can integrate the
[Roslyn Language Server](https://github.com/dotnet/roslyn/tree/main/src/LanguageServer/roslyn-language-server), the
language server of [Roslyn](https://github.com/dotnet/roslyn), the .NET compiler platform, which powers the C#
extension of VS Code, by following these steps. It serves C# files (`*.cs`). It's the template that LSP4IJ suggests for
C# files; [C# Language Server (OmniSharp)](./omnisharp-roslyn.md) is the other one.

## Install the language server

1. [Install the .NET SDK](https://dotnet.microsoft.com/download) 10 or later, and make sure that `dotnet` is on your
   PATH: the installer of the template installs the server with `dotnet tool install`, the server runs on .NET 10 or
   later, and it loads the projects with the MSBuild of the SDK. Close and reopen your IDE if you changed the PATH.

2. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server
   Protocol (LSP). For more information, refer to the
   [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

3. **Select C# Language Server (Roslyn) as the template** from the available options. This will populate the command
   field with:

   ```
   "$USER_HOME$/.lsp4ij/lsp/roslyn-language-server/roslyn-language-server" --stdio --autoLoadProjects --telemetryLevel off
   ```

   with `roslyn-language-server.exe` on Windows, in the folder where the installer of the template puts the server,
   and the mappings, which map `*.cs` files to the `csharp` language id. IntelliJ IDEA has no C# file type, so the
   template maps a file name pattern. The installer replaces the command with the one of the launcher that it finds,
   as `roslyn-language-server.cmd` on Windows, see below.

4. **Click OK** to apply the changes. You should now have C# language support enabled in your IDE, with the Roslyn
   Language Server integrated, and you should see the language server in the
   [LSP console](../UserGuide.md#lsp-console).

The first time the server starts, the installer of the template:

1. checks that the .NET SDK 10 or later is installed: `dotnet --list-sdks` must print an SDK whose major version has
   two digits or more, as `10.0.100 [/usr/local/share/dotnet/sdk]`, which its
   [`outputMatches`](../Installer.md#output-of-the-command), `(?m)^[1-9]\d+\.\d+\.\d+\s`, says. An SDK has the .NET
   runtime of its version, so this also checks the runtime that the server runs on. Without it, a notification,
   ".NET SDK 10 or later not found", says that the server needs it, and the installer installs nothing; once you
   installed it, restart your IDE, or click **Install if Needed** in the context menu of the language server on the
   settings page;
2. installs the [roslyn-language-server](https://www.nuget.org/packages/roslyn-language-server) .NET tool, which
   Microsoft publishes on NuGet, and whose versions are all prereleases:

   ```
   dotnet tool install roslyn-language-server --tool-path "$USER_HOME$/.lsp4ij/lsp/roslyn-language-server" --prerelease
   ```

   The package selects the build of the server for your OS and CPU, as `roslyn-language-server.osx-arm64`, which the
   install downloads: about 280 MB once installed. `roslyn-language-server` is the launcher of the tool, which starts
   the server;
3. gives the language server the command of that launcher, with the arguments of the template. On Windows, the launcher
   that `dotnet tool install` creates depends on how the tool runs: `roslyn-language-server.cmd`, a batch file, for a
   tool which brings its own executable, as each build of this one does, and `roslyn-language-server.exe` for a tool
   which runs on `dotnet`. The installer looks for the `.cmd` file, then for the `.exe` file, and takes the one that it
   finds.

When the server is already installed, as by a language server created from the template before, the check of the
installer finds the launcher in the same way, and gives a language server which still has the command of the template
the command of that launcher.

A language server created from the template by LSP4IJ 0.31.0 on Windows doesn't start: its installer expects
`roslyn-language-server.exe`, which the install doesn't create, and gives it that command. LSP4IJ tells you of the
update of the template (see [Template updates](../UserGuide.md#template-updates)): click **Apply**, then
**Install if Needed** in the context menu of the language server on the settings page, whose check gives the language
server the command of `roslyn-language-server.cmd`.

To update the server, run:

```
dotnet tool update roslyn-language-server --tool-path "$USER_HOME$/.lsp4ij/lsp/roslyn-language-server" --prerelease
```

### Install the server yourself

Install the tool with `dotnet tool install --global roslyn-language-server --prerelease`, set
`roslyn-language-server --stdio --autoLoadProjects --telemetryLevel off` as the command, and empty the `Installer` tab
before you click **OK**, so that LSP4IJ doesn't install the server.

## The command

* `--stdio`: the server talks LSP over its standard input and output, as LSP4IJ starts it.
* `--autoLoadProjects`: the server finds and loads the projects of the workspace folders that LSP4IJ gives it, the
  folders of the IntelliJ project. It loads the first of:
  1. the solution that a `.vscode/settings.json` of a folder names with `dotnet.defaultSolution`;
  2. the one `.sln` or `.slnx` file at the root of the folder, when the project has one folder;
  3. every `.csproj` file of the folders, up to 500: `--autoLoadProjects 100` loads up to 100.

  Without it, the server loads no project, as it waits for the client to open a solution with a message of the C#
  extension of VS Code, which LSP4IJ doesn't send.
* `--telemetryLevel off`: the server sends no telemetry to Microsoft. Without it, it sends all of it.

The server has [more options](https://github.com/dotnet/roslyn/tree/main/src/LanguageServer/roslyn-language-server#command-line-options),
as `--logLevel` for its log.

## The project

When the server loads a project, it restores it, as `dotnet restore` does, which downloads its NuGet packages, and it
reports the loading and the restore as progress. It then gives the diagnostics of the open files, from the compiler and
from the analyzers of the .NET SDK.

## Options

The server asks for its options with `workspace/configuration`, by sections such as
`csharp|inlay_hints.dotnet_enable_inlay_hints_for_parameters`. The template gives it none: it uses its defaults.
