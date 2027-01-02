# Ruby LSP

## Install the language server

1. **Open the New Language Server Dialog**. This can usually be found under the IDE settings related to Language Server Protocol (LSP). For more information, refer to the [New Language Server Dialog documentation](../UserDefinedLanguageServer.md#new-language-server-dialog).

2. **Select `Ruby LSP` as the template** from the available options.
   This will populate the command field with a default command, `ruby-lsp`. When a Ruby file
   is opened the first time, and `ruby-lsp` isn't installed, LSP4IJ asks whether to install the server, as
   `gem install ruby-lsp` installs it into your Ruby: with **Install**, the installer runs `gem install ruby-lsp`, and
   Ruby support should be available. **Not now** leaves it for later, with **Install if Needed** in the context
   menu of the server on the settings page (see
   [Installers which install outside LSP4IJ](../Installer.md#installers-which-install-outside-lsp4ij)).
   You need [Ruby](https://www.ruby-lang.org/en/documentation/installation/), with `gem`, on your PATH. `gem install`
   puts `ruby-lsp` in the executable folder of your gems (see `gem environment`), which must be on the PATH of your
   IDE. Otherwise, set the command in the `Server` tab to the full path of `ruby-lsp`.

   When your Ruby comes from [mise](https://mise.jdx.dev/) or [asdf](https://asdf-vm.com/), and the project sets no
   version of it, the question also has an action such as **Set Ruby 4.0.9 for This Project**. Choose it before
   **Install**: `gem` could otherwise install `ruby-lsp` for the Ruby of the system.

   To install the server yourself, run `gem install ruby-lsp` in a terminal.

   ![Ruby LSP template](../images/user-defined-ls/ruby-lsp/select_template.png)
