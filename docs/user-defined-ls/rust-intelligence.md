# Rust Intelligence

The template starts [Rust Intelligence](https://github.com/alex09x/rust-intelligence) for `*.rs` files. It uses the Rust language ID (`rust`).

1. [Install Rust Intelligence](https://github.com/alex09x/rust-intelligence#install) and make sure the IDE can find `ridx` and `ridx-driver` on its `PATH`.
2. Run `ridx index .` from the root of your Rust project.
3. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog) and select **Rust Intelligence**.
4. Check that the command is `ridx lsp` (`ridx.exe lsp` on Windows). If needed, replace the executable name with its full path.
5. Click **OK**.

The template uses the binaries you installed. You can still select [Rust Language Server](./rust-analyzer.md) for rust-analyzer.
