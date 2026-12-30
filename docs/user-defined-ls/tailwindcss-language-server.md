# Tailwind CSS Language Server

To enable [Tailwind CSS](https://tailwindcss.com/) support in your IDE, you can integrate the
[Tailwind CSS Language Server](https://github.com/tailwindlabs/tailwindcss-intellisense/tree/main/packages/tailwindcss-language-server),
the one of Tailwind CSS IntelliSense for Visual Studio Code. It completes the classes of Tailwind CSS, shows the CSS of
a class on hover and its color next to it, and warns of classes which conflict.

## Install the language server

You need [Node.js](https://nodejs.org/en/download) 18 or later, with `npm`, on your PATH.

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `Tailwind CSS Language Server` as the template.
3. Click `OK`, and open a file of your project, such as an HTML file.

![HTML file with the completion of the classes of Tailwind CSS](../images/user-defined-ls/tailwindcss-language-server/editor.png)

The banner of an editor doesn't suggest this template, since LSP4IJ can't tell whether a project uses Tailwind CSS.

At the first start, the [installer](../Installer.md) installs the `@tailwindcss/language-server` npm package into
`$USER_HOME$/.lsp4ij/lsp/tailwindcss-language-server`, and sets the command to its `tailwindcss-language-server`
(`tailwindcss-language-server.cmd` on Windows).

To install the server yourself, run `npm install -g @tailwindcss/language-server`, keep the command of the template,
`tailwindcss-language-server --stdio`, and empty the `Installer` tab before you click `OK`.

## Set up the project

The language server works once it finds Tailwind CSS in the project:

- **Tailwind CSS 4:** a CSS file with `@import "tailwindcss";`.
- **Tailwind CSS 3:** a `tailwind.config.js`, or one with another extension, such as `.ts`.

It uses the version which the project installed in `node_modules`, and otherwise the one it brings along. The `Errors` tab
of the LSP console then says `Loading fallback stylesheet for: tailwindcss`, which is no error. In a project without
Tailwind CSS it does nothing.

## Files

| Files                                                         | Language id                                   |
|---------------------------------------------------------------|-----------------------------------------------|
| `*.html`, `*.htm`                                             | `html`                                        |
| `*.css`, `*.less`, `*.scss`, `*.sass`, `*.pcss`, `*.postcss`  | `css`, `less`, `scss`, `sass`, `postcss`      |
| `*.js`, `*.mjs`, `*.cjs`, `*.jsx`                             | `javascript`, `javascriptreact`               |
| `*.ts`, `*.mts`, `*.cts`, `*.tsx`                             | `typescript`, `typescriptreact`               |
| `*.vue`, `*.svelte`, `*.astro`, `*.mdx`                       | `vue`, `svelte`, `astro`, `mdx`               |
| `*.blade.php`, `*.php`, `*.twig`                              | `blade`, `php`, `twig`                        |
| `*.erb`, `*.haml`, `*.slim`                                   | `erb`, `haml`, `slim`                         |
| `*.hbs`, `*.handlebars`, `*.mustache`, `*.ejs`, `*.njk`       | `handlebars`, `mustache`, `ejs`, `nunjucks`   |
| `*.liquid`, `*.heex`, `*.cshtml`, `*.razor`                   | `liquid`, `phoenix-heex`, `razor`             |

For other files, add a mapping in the `Mappings` tab, with one of the language ids above.

It runs next to the other language servers of a file, such as the TypeScript or the Vue.js Language Server.

## Configure the language server

The `Configuration` tab holds its
[settings](https://github.com/tailwindlabs/tailwindcss-intellisense#extension-settings), with completion and validation.
The template sets none of them, so that the language server uses its defaults. For instance, to complete the classes in
the calls of `clsx` and `cva` too, and not to warn of conflicting classes:

```json
{
  "tailwindCSS.classFunctions": ["clsx", "cva"],
  "tailwindCSS.lint.cssConflict": "ignore"
}
```

When a project has several CSS or config files, `experimental.configFile` says which files each of them applies to. Write
all the settings as nested objects then, as LSP4IJ otherwise splits the file names at their dots:

```json
{
  "tailwindCSS": {
    "experimental": {
      "configFile": {
        "packages/admin/app.css": "packages/admin/**",
        "packages/shop/app.css": "packages/shop/**"
      }
    }
  }
}
```
