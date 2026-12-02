You can use the [Roslyn Language Server](https://github.com/dotnet/roslyn/tree/main/src/LanguageServer/roslyn-language-server),
the C# language server of [Roslyn](https://github.com/dotnet/roslyn) which powers the C# extension of VS Code, to edit
C# files (`*.cs`).

1. [Install the .NET SDK](https://dotnet.microsoft.com/download) 10 or later, and make sure that `dotnet` is on your
   PATH: the installer installs the server with `dotnet tool install`, the server runs on .NET 10 or later, and it
   loads the projects with the MSBuild of the SDK.

2. **Select C# Language Server (Roslyn) as the template**. The command is
   `"$USER_HOME$/.lsp4ij/lsp/roslyn-language-server/roslyn-language-server" --stdio --autoLoadProjects --telemetryLevel off`,
   with `roslyn-language-server.exe` on Windows, where the installer of the template puts the server.

3. **Click OK**. The first time the server starts, the installer of the template checks that the .NET SDK 10 or later
   is installed, and installs the
   [roslyn-language-server](https://www.nuget.org/packages/roslyn-language-server) .NET tool, whose versions are all
   prereleases, with `dotnet tool install roslyn-language-server --tool-path "$USER_HOME$/.lsp4ij/lsp/roslyn-language-server" --prerelease`,
   which downloads the build of the server for your OS and CPU, about 280 MB once installed. Without the .NET SDK 10 or
   later, it says so and installs nothing.

With `--autoLoadProjects`, the server finds and loads the projects of the folders of the IntelliJ project itself: the
solution that a `.vscode/settings.json` names with `dotnet.defaultSolution`, or else the one `.sln` or `.slnx` file at
the root of a single folder, or else every `.csproj` file, up to 500. `--telemetryLevel off` keeps the server from sending
telemetry to Microsoft, which it does by default.

To update the server, run `dotnet tool update roslyn-language-server --tool-path "$USER_HOME$/.lsp4ij/lsp/roslyn-language-server" --prerelease`.
