# Tinymist

To enable [Typst](https://typst.app/) language support in your IDE, you can integrate
[Tinymist](https://github.com/Myriad-Dreamin/tinymist), a language server which has the Typst compiler built in. It
needs no Typst installation.

## Install the language server

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `Tinymist` as the template. It maps `*.typ` files to the language id `typst`, and `*.typc` files to
   `typst-code`.
3. Click `OK`, and open a Typst file.

Or open a Typst file and click `Install Tinymist` in the banner of its editor.

![Typst file with an error and the completion of Tinymist](../images/user-defined-ls/tinymist/editor.png)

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

If the GitHub API gives no release, it looks for the latest one without the API, and downloads version 0.15.14 if that
gives none either.

To use a `tinymist` of your own, as one which a package manager installed, set the command to its path followed by
`lsp`, and remove the `check` and the `run` in the `Installer` tab before you click `OK`.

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

The `Export PDF` code lens at the top of a Typst file fails with `output path is relative`: Tinymist 0.15.14 gives its
own command a file URI, where the command expects a path
([tinymist#2831](https://github.com/Myriad-Dreamin/tinymist/issues/2831)). Its VS Code extension has other code lenses instead. Use
`"tinymist.exportPdf": "onSave"` to export the PDF.

## Highlighting

IntelliJ has no TextMate grammar for Typst, and LSP4IJ installs one automatically: at the first start of Tinymist, the
[installer](../Installer.md#task-textmatebundle) downloads the grammars of
[the Tinymist extension of VS Code](https://open-vsx.org/extension/myriad-dreamin/tinymist) into
`$USER_HOME$/.lsp4ij/textmate/typst`. The open files get their colors without a restart of the IDE.

It installs no grammars in these cases:

* Your IDE has colors for Typst already, as of a plugin or of your own bundle in
  `Settings | Editor | TextMate Bundles`.
* The `Installer` tab of the server has no `start`, as it is empty. Copy the `start` of a new server from the template
  into it, without its `check` and `run` if you installed the server yourself.
* You created the server before LSP4IJ 0.31.3. Take the [update of its template](../UserGuide.md#template-updates).
