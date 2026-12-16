# Rust Intelligence

The template starts [Rust Intelligence](https://github.com/alex09x/rust-intelligence) for `*.rs` files. It uses the Rust language ID (`rust`).

1. Install [rustup](https://rustup.rs/). Rust Intelligence 0.3.29 needs the toolchain that it names, which you install with `rustup toolchain install 1.100.0 --profile minimal --component rust-src`. A later version follows the `rust-version` that its release includes.
2. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog) and select **Rust Intelligence**.
3. Click **OK**. LSP4IJ creates the server and starts the installation.
4. Run `ridx index .` from the root of your Rust project.

The [installer](../Installer.md) downloads the archive of the latest stable [release](https://github.com/alex09x/rust-intelligence/releases) for your OS and architecture, and falls back to v0.3.29 when GitHub can't be reached. It extracts `ridx` and `ridx-driver` together, without the root folder of the archive, into `$USER_HOME$/.lsp4ij/lsp/rust-intelligence`, and sets the command to `"$USER_HOME$/.lsp4ij/lsp/rust-intelligence/ridx" lsp` (`ridx.exe` on Windows). It doesn't use a shell and installs nothing globally. The check looks for both files, so a missing `ridx-driver` triggers the installation too. If the files are there, the check sets the command only while the server still has the command of the template, and keeps a command that you changed.

The supported platforms are macOS (Apple silicon and Intel), Linux (`x86_64` and `aarch64`, GNU) and Windows (`x86_64`). On another platform, or to install the server yourself, put `ridx` and `ridx-driver` in the same folder, set the command in the `Server` tab to `"path/to/ridx" lsp` (`ridx.exe lsp` on Windows) and empty the `Installer` tab before you click **OK**.

The `Client` tab has the settings for Rust, such as the comment syntax (`//` and `/* */`), the case sensitivity, the statement terminator (`;`) and the behavior of snippets in completion. The `Initialization Options` accept the options that Rust Intelligence 0.3.29 supports:

```json
{
  "buildScripts": true,
  "completion": {
    "callable": {
      "snippets": "fill_arguments"
    }
  }
}
```

* `buildScripts`: a boolean, `true` by default, to run build scripts.
* `completion.callable.snippets`: a string. `fill_arguments` (the default) inserts the call with its arguments, `add_parentheses` inserts only the parentheses and `none` inserts the name alone.

The server ignores `workspace/didChangeConfiguration`, so the template has no `settings.json` and no schema. Restart the server after you change the options.

You can still select [Rust Language Server](./rust-analyzer.md) for rust-analyzer.
