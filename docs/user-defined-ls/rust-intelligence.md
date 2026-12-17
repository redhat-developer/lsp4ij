# Rust Intelligence

[Rust Intelligence](https://github.com/alex09x/rust-intelligence) uses the Rust compiler to index a project.
The template maps `*.rs` files to the language ID `rust`.

## Install the server

1. Install [rustup](https://rustup.rs/) and make it available to the IDE. For Rust Intelligence 0.3.29, run
   `rustup toolchain install 1.100.0 --profile minimal --component rust-src`.
   For other releases, check the `rust-version` file in the archive. You can keep your project's own toolchain.
2. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog),
   select **Rust Intelligence** and click **OK**.
3. Open a Rust file in a Cargo project. On first start, LSP4IJ checks for both `ridx` and `ridx-driver`.
   If either is missing, the [installer](../Installer.md) downloads the release for your platform.
   The server builds its index in the background.

The installer supports macOS on Apple silicon and Intel, GNU/Linux on x86-64 and ARM64, and Windows on x86-64.
On Windows the only available archive is x64. There is no native Windows ARM64 build.
It uses the latest stable [GitHub release](https://github.com/alex09x/rust-intelligence/releases),
with 0.3.29 as the fallback. It keeps both executables in `$USER_HOME$/.lsp4ij/lsp/rust-intelligence`.
The command runs `ridx lsp` (`ridx.exe lsp` on Windows) from that directory.

To use your own installation, clear the **Installer** tab before clicking **OK**.
Set the command to the full path of `ridx` in double quotes followed by ` lsp` and keep the matching driver beside it.
The [rust-analyzer template](./rust-analyzer.md) remains available separately.

## Configure the server

The **Client** tab sets Rust comment syntax, case sensitivity and completion behavior.
In **Initialization Options**, the defaults are:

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

Set `buildScripts` to `false` to disable build scripts during indexing.
With snippet support, `fill_arguments` gives each argument a tab stop.
Use `add_parentheses` for parentheses only or `none` for the name alone.

Restart the language server after changing these options. Rust Intelligence 0.3.29 reads them at initialization
and ignores `workspace/didChangeConfiguration`.
