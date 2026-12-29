# PHP Language Server (php-lsp)

To enable [PHP](https://www.php.net/) language support in your IDE, you can integrate
[php-lsp](https://github.com/jorgsowa/php-lsp), a PHP language server written in Rust. It needs no PHP installation.

![php-lsp reports the call of a method which the class Customer doesn't have](../images/user-defined-ls/php-lsp/editor.png)

It gives diagnostics, completion, hover, navigation, references, rename, code actions, inlay hints, code lenses, and the
call and type hierarchies, in the whole project.

## Install the language server

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `PHP Language Server (php-lsp)` as the template. It maps `*.php` files to the language id `php`.
3. Click `OK`, and open a PHP file.

The banner of a PHP file has a link, `Install PHP Language Server (php-lsp)`, which opens the dialog with the template.

At the first start, the [installer](../Installer.md) downloads the archive of the latest
[php-lsp release](https://github.com/jorgsowa/php-lsp/releases) for your OS and architecture, and extracts `php-lsp`
(`php-lsp.exe` on Windows) into `$USER_HOME$/.lsp4ij/lsp/php-lsp`:

| OS      | Architecture  | Archive                                    |
|---------|---------------|--------------------------------------------|
| Linux   | x64           | `php-lsp-x86_64-unknown-linux-gnu.tar.gz`  |
| Linux   | ARM64         | `php-lsp-aarch64-unknown-linux-gnu.tar.gz` |
| macOS   | Intel         | `php-lsp-x86_64-apple-darwin.tar.gz`       |
| macOS   | Apple silicon | `php-lsp-aarch64-apple-darwin.tar.gz`      |
| Windows | x64           | `php-lsp-x86_64-pc-windows-msvc.zip`       |

If the GitHub API gives no release, it downloads version 0.34.0.

To use a `php-lsp` of your own, as one which `cargo install php-lsp` installed, set the command to its path, and empty the
`Installer` tab before you click `OK`.

## Configure the language server

The `Configuration` tab holds its [settings](https://jorgsowa.github.io/php-lsp/configuration/), with completion and
validation. The template sets none of them, so that php-lsp uses its defaults. The diagnostics settings take effect
without a restart. Those which say what php-lsp indexes, such as `php-lsp.excludePaths`, need one. For instance:

```json
{
  "php-lsp.phpVersion": "8.4",
  "php-lsp.excludePaths": ["cache/*", "storage/*"],
  "php-lsp.diagnostics.unusedSymbols": true
}
```

 * Without `php-lsp.phpVersion`, php-lsp takes the version from `composer.json`, then from the `php` on your PATH.
 * `php-lsp.externalTools.phpstan.enabled` and `php-lsp.externalTools.phpcs.enabled` add the findings of your own
   PHPStan and PHP_CodeSniffer, which php-lsp runs when a file is saved.

 * To turn a feature of php-lsp off, set it in the `Initialization Options` of the `Configuration` tab, without the
   `php-lsp.` prefix, as php-lsp reads it only when it starts:

   ```json
   {
     "features": {"codeLens": false}
   }
   ```

A project can have its own settings in a `.php-lsp.json` in its root, see the documentation of php-lsp. If you set a
`php-lsp.diagnostics` setting in the IDE, it replaces all the `diagnostics` of that file, not only the one that you set.
