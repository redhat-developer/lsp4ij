You can use [Vue Language Server](https://github.com/vuejs/language-tools/tree/master/packages/language-server) by following these instructions:
 * [Install Node.js](https://nodejs.org/en/download), with `npm`.
 * Select the `Vue.js Language Server` template and click **OK**. The first time the server starts, the installer of the
   template installs version 2 of [@vue/language-server](https://www.npmjs.com/package/@vue/language-server) and
   [TypeScript](https://www.npmjs.com/package/typescript) 6 into `$USER_HOME$/.lsp4ij/lsp/vue-js-language-server` with
   `npm init -y` and `npm install @vue/language-server@2 typescript@6 --force`, and sets the command to
   `"$USER_HOME$/.lsp4ij/lsp/vue-js-language-server/node_modules/.bin/vue-language-server" --stdio`
   (`vue-language-server.cmd` on Windows).

LSP4IJ needs these versions:
 * **@vue/language-server 2:** version 3 no longer works alone. It asks the editor to pass its requests on to a TypeScript
   server, with the notification `tsserver/request`, which LSP4IJ doesn't answer, so a `.vue` file has no hover and no
   errors ([#2872](https://github.com/redhat-developer/lsp4ij/issues/2872)).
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
of that TypeScript, as `C:/Users/${user.name}/AppData/Roaming/npm/node_modules/typescript/lib` on Windows, and empty
the `Installer` tab before you click **OK**, so that LSP4IJ doesn't install the server.

You can use [Vue highlight](https://github.com/vuejs/vue-syntax-highlight) in the TextMate by following these instructions: 
 * Download and unzip in a folder
 * File -> Settings -> Editor -> TextMate Bundles
 * And press "+" `Select Path` to folder with highlight
