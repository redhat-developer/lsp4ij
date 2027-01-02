# R Language Server

To enable [R](https://www.r-project.org/) language support in your IDE, you can integrate
[languageserver](https://github.com/REditorSupport/languageserver), the language server for R, which is an R package.

## Install the language server

You need [R](https://cran.r-project.org/) 4.0 or later, with its `Rscript` on your PATH. The installer of R for Windows
doesn't add it: add the `bin` folder of R, such as `C:\Program Files\R\R-4.5.2\bin`.

On Linux, R builds the packages from their sources. On Ubuntu and Debian, install what that needs first:

```bash
sudo apt install r-base-dev libxml2-dev libuv1-dev
```

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `R Language Server` as the template.
3. Click `OK`, and open an R file.

Or open an R file and click `Install R Language Server` in the banner of its editor.

![Hover and warnings of the R Language Server](../images/user-defined-ls/r-languageserver/editor.png)

At the first start, the [installer](../Installer.md) installs these packages from [CRAN](https://cran.r-project.org/)
into a folder of your R version, such as `$USER_HOME$/.lsp4ij/lsp/r-languageserver/4.5`, and leaves your own R libraries
as they are:

| Package          | For                         |
|------------------|-----------------------------|
| `languageserver` | the language server         |
| `lintr`          | the warnings about the code |
| `styler`         | the formatting              |

This takes a few minutes on Linux. The installer installs nothing when R already finds `languageserver` in your own
libraries. Install `lintr` and `styler` there too then.

After an upgrade of R to another minor version, such as from 4.5 to 4.6, or for a project which uses another one, click
`Reinstall` in the context menu of the language server on the settings page: a package works with the version of R which installed it.

## Configure the language server

The `Configuration` tab holds its
[settings](https://reditorsupport.github.io/languageserver/reference/languageserver-settings.html), with completion and
validation. For instance, for no warnings of lintr and at most 50 completions:

```json
{
  "r.lsp.diagnostics": false,
  "r.lsp.max_completions": 50
}
```

A [`.lintr`](https://lintr.r-lib.org/articles/lintr.html) file in the project chooses the rules of lintr.

lintr wants an indentation of 2 spaces, and the formatting takes that of your IDE, which is 4 by default. Set it for R in
an `.editorconfig` file of the project:

```ini
[*.{R,r}]
indent_size = 2
```

## Files

| Files                       | Language id |
|-----------------------------|-------------|
| `*.R`, `*.r`, `.Rprofile`   | `r`         |
| `*.Rmd`, `*.rmd`            | `rmd`       |
