You can use [Vue Language Server](https://github.com/vuejs/language-tools/tree/master/packages/language-server) by following these instructions:
 * [Install Node.js](https://nodejs.org/en/download), with `npm`.
 * Select the `Vue.js Language Server` template and click **OK**. The first time the server starts, the installer of the
   template installs version 2 of [@vue/language-server](https://www.npmjs.com/package/@vue/language-server) and
   [TypeScript](https://www.npmjs.com/package/typescript) 6 into `$USER_HOME$/.lsp4ij/lsp/vue-js-language-server` with
   `npm init -y` and `npm install @vue/language-server@2 typescript@6 --force`, and sets the command to
   `"$USER_HOME$/.lsp4ij/lsp/vue-js-language-server/node_modules/.bin/vue-language-server" --stdio`
   (`vue-language-server.cmd` on Windows).

LSP4IJ needs these versions:
 * **@vue/language-server 2:** version 3 no longer works alone. It leaves the hover and the errors of a `.vue` file to a
   TypeScript server, which you have to set up for it: see [Use version 3](#use-version-3).
 * **TypeScript 6:** the server loads its `typescript.js`, which TypeScript 7, the default version of
   `npm install typescript` since July 2026, no longer has.

A server created from the template before LSP4IJ 0.31.2 keeps its own installer, which installs the latest versions. To
fix it, take the [update of its template](../UserGuide.md#template-updates), and then click `Reinstall`, or run
`npm install @vue/language-server@2 typescript@6 --force` in `$USER_HOME$/.lsp4ij/lsp/vue-js-language-server`, and
restart the server. If its `typescript.tsdk` names the folder `vue-js-language-server-ls`, as LSP4IJ 0.30.1 and earlier
set it, create the server again from the template instead, and delete the old one, so that they don't both run.

The template also fills:
 * Mappings > File name patterns: `*.vue` with the language id `vue`.
 * Initialization Options, with the TypeScript that the installer installs:
``` JSON
{
    "typescript": {
        "tsdk": "$USER_HOME$/.lsp4ij/lsp/vue-js-language-server/node_modules/typescript/lib"
    },
    "vue": {
        "hybridMode": false
    }
}
```

To install the server yourself, run `npm install -g @vue/language-server@2 typescript@6`, keep the command of the template,
`vue-language-server --stdio` (`vue-language-server.cmd --stdio` on Windows), set `typescript.tsdk` to the `lib` folder
of that TypeScript, as `C:/Users/${user.name}/AppData/Roaming/npm/node_modules/typescript/lib` on Windows, and remove
the `check` and the `run` in the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

## Use version 3

Version 3 of `@vue/language-server` needs the
[TypeScript Language Server](./typescript-language-server.md) next to it. It asks the TypeScript server for what it needs
to know about a `.vue` file, with the notification `tsserver/request`, which LSP4IJ passes on. The TypeScript server gives
the errors, and the hover and the completion of the script. The Vue server gives the rest, such as the completion of tags
and props.

1. In the `Installer` tab of the `Vue.js Language Server`, replace `@vue/language-server@2` by `@vue/language-server@3`,
   for your operating system, and click `Reinstall`.
2. Create the `TypeScript Language Server` from its template, if you don't have it.
3. In its `Mappings` > `File name patterns`, add `*.vue` with the language id `vue`.
4. In its `Initialization Options`, add the plugin for Vue, which the Vue server installed:

``` JSON
{
  "plugins": [
    {
      "name": "@vue/typescript-plugin",
      "location": "$USER_HOME$/.lsp4ij/lsp/vue-js-language-server/node_modules/@vue/language-server",
      "languages": ["vue"]
    }
  ]
}
```

5. Restart the `TypeScript Language Server`. If it started before the Vue server was installed, it doesn't have the
   plugin, and reads the whole `.vue` file as TypeScript, with an error on nearly every line.

Without the TypeScript server, a `.vue` file has no hover and no errors.

## Syntax highlighting

IntelliJ has no TextMate grammar for Vue, and LSP4IJ installs one automatically: at the first start of the server, the
[installer](../Installer.md#task-textmatebundle) downloads the grammars of
[the Vue extension of VS Code](https://open-vsx.org/extension/Vue/volar) into `$USER_HOME$/.lsp4ij/textmate/vue`. The
open files get their colors without a restart of the IDE.

It installs no grammars in these cases:

* Your IDE has colors for Vue already, as of a plugin or of your own bundle in `Settings | Editor | TextMate Bundles`.
* The `Installer` tab of the server has no `start`, as it is empty. Copy the `start` of a new server from the template
  into it, without its `check` and `run` if you installed the server yourself.
* You created the server before LSP4IJ 0.31.3. Take the [update of its template](../UserGuide.md#template-updates).
