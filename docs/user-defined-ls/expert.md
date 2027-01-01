# Expert

To enable [Elixir](https://elixir-lang.org/) language support in your IDE, you can integrate
[Expert](https://github.com/expert-lsp/expert), the official language server for Elixir. Its authors call it alpha.

## Install the language server

You need [Elixir](https://elixir-lang.org/install.html) 1.15.3 or later, with Erlang/OTP 25 or later, on your PATH:
Expert builds and runs your project with it.

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `Expert` as the template.
3. Click `OK`, and open an Elixir file.

Or open an Elixir file and click `Install Expert` in the banner of its editor.

![Completion and an error of Expert](../images/user-defined-ls/expert/editor.png)

At the first start, the [installer](../Installer.md) downloads the latest
[Expert release](https://github.com/expert-lsp/expert/releases) for your OS and architecture, about 50 MB, into
`$USER_HOME$/.lsp4ij/lsp/expert`:

| OS      | Architecture  | File                       |
|---------|---------------|----------------------------|
| Linux   | x64           | `expert_linux_amd64`       |
| Linux   | ARM64         | `expert_linux_arm64`       |
| macOS   | Intel         | `expert_darwin_amd64`      |
| macOS   | Apple silicon | `expert_darwin_arm64`      |
| Windows | x64, ARM64    | `expert_windows_amd64.exe` |

On ARM64, Windows runs the x64 release. If the GitHub API gives no release, the installer looks for the latest one
without the API, and downloads version 0.2.7 if that fails too. It downloads nothing when `expert` on your PATH works.

## Configure the language server

The `Configuration` tab holds its
[settings](https://github.com/expert-lsp/expert/blob/main/pages/configuration.md), with completion and validation. The
template sets none of them, so that Expert uses its defaults. For instance, to get no errors while you type, and to use
another Elixir than the one on your PATH:

```json
{
  "compileOnType": false,
  "elixirExecutablePath": "/home/me/elixir-1.19/bin/elixir"
}
```

An Elixir on your PATH is needed with `elixirExecutablePath` too: LSP4IJ checks that one before it starts Expert.

## Files

| Files             | Language id    |
|-------------------|----------------|
| `*.ex`, `*.exs`   | `elixir`       |
| `*.eex`, `*.leex` | `eex`          |
| `*.heex`          | `phoenix-heex` |

Expert writes its log and what it compiles into the `.expert` folder of the project.

## Syntax highlighting

Expert has none, and IntelliJ has no TextMate grammar for Elixir. At the first start of Expert, the installer therefore
[installs the grammars](../Installer.md#task-textmatebundle) of
[vscode-expert](https://github.com/expert-lsp/vscode-expert) into `$USER_HOME$/.lsp4ij/textmate/elixir`, unless your IDE
has colors for Elixir, as of a plugin or of your own bundle in `Settings | Editor | TextMate Bundles`.

## Debugging

Expert has no debug adapter.
