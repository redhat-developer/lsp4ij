# Biome

To enable [Biome](https://biomejs.dev/) support in your IDE, you can integrate the language server of its command line.
It lints and formats JavaScript, TypeScript, JSON, CSS, HTML and more, and offers quick fixes.

## Install the language server

You need [Node.js](https://nodejs.org/en/download) 14.21.3 or later, with `npm`, on your PATH.

1. Open the [New Language Server dialog](../UserDefinedLanguageServer.md#new-language-server-dialog).
2. Select `Biome` as the template.
3. Click `OK`, and open a file of a project with a `biome.json`.

![TypeScript file with the quick fixes of Biome](../images/user-defined-ls/biome/editor.png)

The banner of an editor doesn't suggest this template, since LSP4IJ can't tell whether a project uses Biome.

At the first start, the [installer](../Installer.md) installs the `@biomejs/biome` npm package into
`$USER_HOME$/.lsp4ij/lsp/biome`, and sets the command to its `biome lsp-proxy` (`biome.cmd` on Windows). It installs
nothing when `biome` on your PATH works.

## Projects without Biome

The template sets `biome.requireConfiguration`, so that Biome does nothing in a project without a configuration file, such
as `biome.json`. Without this setting, it lints and formats every project with its default rules. To create the file, run
`npx @biomejs/biome init` in the project, which also works when `biome` isn't on your PATH.

## Use the version of the project

The rules and the formatting change from one version of Biome to the next, and a project usually installs its own. To use
that one, set the command in the `Server` tab to:

```
"$PROJECT_DIR$/node_modules/.bin/biome" lsp-proxy
```

On Windows, write `biome.cmd` instead of `biome`. Every project whose files you open then needs its own Biome.

## Files

| Files                                          | Language id                     |
|------------------------------------------------|---------------------------------|
| `*.js`, `*.mjs`, `*.cjs`, `*.jsx`              | `javascript`, `javascriptreact` |
| `*.ts`, `*.mts`, `*.cts`, `*.tsx`              | `typescript`, `typescriptreact` |
| `*.json`, `*.jsonc`                            | `json`, `jsonc`                 |
| `*.css`, `*.scss`                              | `css`, `scss`                   |
| `*.html`, `*.vue`, `*.svelte`, `*.astro`       | `html`, `vue`, `svelte`, `astro` |
| `*.graphql`, `*.gql`, `*.grit`                 | `graphql`, `grit`               |
| `*.md`, `*.yaml`, `*.yml`                      | `markdown`, `yaml`              |

Which of them Biome lints and formats depends on its version and on the `biome.json`. To keep Biome away from some files,
remove their mapping in the `Mappings` tab.

## Configure the language server

The rules and the formatting are set in the [biome.json](https://biomejs.dev/reference/configuration/) of the project. The
`Configuration` tab holds the settings of the language server, with completion and validation, such as
`biome.configurationPath` for a configuration file in another place.
