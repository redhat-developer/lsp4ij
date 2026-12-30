# Tinymist

To enable [Typst](https://typst.app/) language support in your IDE, you can integrate
[Tinymist](https://github.com/Myriad-Dreamin/tinymist), a language server which has the Typst compiler built in. It needs
no Typst installation.

## Install the language server

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `Tinymist` as the template. It maps `*.typ` files to the language id `typst`, and `*.typc` files to
   `typst-code`.
3. Click `OK`, and open a Typst file.

At the first start, the [installer](../Installer.md) downloads the archive of the latest
[Tinymist release](https://github.com/Myriad-Dreamin/tinymist/releases) for your OS and architecture, and extracts
`tinymist` (`tinymist.exe` on Windows) into `$USER_HOME$/.lsp4ij/lsp/tinymist`:

| OS      | Architecture  | Archive                                     |
|---------|---------------|---------------------------------------------|
| Linux   | x64           | `tinymist-x86_64-unknown-linux-gnu.tar.gz`  |
| Linux   | ARM64         | `tinymist-aarch64-unknown-linux-gnu.tar.gz` |
| macOS   | Intel         | `tinymist-x86_64-apple-darwin.tar.gz`       |
| macOS   | Apple silicon | `tinymist-aarch64-apple-darwin.tar.gz`      |
| Windows | x64           | `tinymist-x86_64-pc-windows-msvc.zip`       |
| Windows | ARM64         | `tinymist-aarch64-pc-windows-msvc.zip`      |

If the GitHub API gives no release, it downloads version 0.15.14.

To use a `tinymist` of your own, as one which a package manager installed, set the command to its path followed by `lsp`,
and empty the `Installer` tab before you click `OK`.

## Configure the language server

The `Configuration` tab holds its
[settings](https://myriad-dreamin.github.io/tinymist/config/neovim.html), with completion and validation. The template
sets none of them, so that Tinymist uses its defaults. For instance, to write a PDF next to each Typst file when it is
saved, and to break long lines when the file is formatted:

```json
{
  "tinymist.exportPdf": "onSave",
  "tinymist.formatterProseWrap": "fill",
  "tinymist.formatterPrintWidth": 100
}
```
