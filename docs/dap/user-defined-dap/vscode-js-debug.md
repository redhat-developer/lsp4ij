# VSCode JS Debug

To debug JavaScript or TypeScript files, you can use the [VSCode JS Debug](https://github.com/microsoft/vscode-js-debug) DAP server.

Let’s debug the following `test.js` file:

```js
const s = "foo";
console.log(s);
```

![Set Breakpoint](../images/vscode-js-debug/set_breakpoint.png)

## Configure DAP server

1. [Install Node.js](https://nodejs.org/en/download), which runs the DAP server. With a version manager such as
   [mise](https://mise.jdx.dev/) or [asdf](https://asdf-vm.com/), whose `node` takes its version from the directory,
   set a Node.js version for the directory of the project, or a global one. The DAP server runs in the working
   directory of the run configuration, or else in the directory of its `File`, or else, without a `File`, in the
   directory of the project. A version set for the directory of the
   project applies there only when that directory is inside the project and sets no other one: for a working
   directory outside the project, set a version for it, or a global one.

2. The installer of the template installs the DAP server the first time the DAP server starts: it downloads the
   `js-debug-dap-v*.tar.gz` asset of the latest [VSCode JS Debug release](https://github.com/microsoft/vscode-js-debug/releases)
   and extracts it into `$USER_HOME$/.lsp4ij/dap/vscode-js-debug`, so the DAP server is at
   `$USER_HOME$/.lsp4ij/dap/vscode-js-debug/js-debug/src/dapDebugServer.js`.

   Before each debug session, the installer checks that the `node` of the command of the DAP server runs where the DAP
   server starts: `node --version` runs in the working directory of the run configuration, or else in the directory of
   its `File`, or else in the directory of the project (see
   [Before each start](../../Installer.md#before-each-start)). If it doesn't, the debug session doesn't start, and a
   balloon says which command failed in which directory. When that `node` is a shim of mise or asdf, and the debug
   session starts in the project, the balloon offers to set the newest Node.js version that the version manager has
   installed for the project, with `mise use` or `asdf set`, and then runs the configuration again.

   If `node` runs there but the DAP server still fails as it starts, the session says that the DAP server exited
   before it answered, with its exit code and the end of its error output.

   A debug adapter keeps its own copy of the installer of its template. One created from the template before LSP4IJ
   0.30.3 has no `start`: its debug sessions start without checking `node`, and fail as the DAP server exits. To get the
   check, create the debug adapter again from the template (`Choose template...` in the `New Debug Adapter Server`
   dialog, see step 5), or copy the `Installer` tab that the template gives there into the `Installer` tab of your debug
   adapter, in the settings.

   To install it yourself, download that asset, extract the archive into any folder (e.g., `/home/path/to/dap`), and
   empty the `Installer` tab of the debug adapter, so that LSP4IJ doesn't install the DAP server. The extracted folder
   should contain the DAP server at `/js-debug/src/dapDebugServer.js`.

3. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

4. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

5. It opens a new dialog to create DAP server: click `Choose template...` and select the `VSCode JS Debug` template:

   ![Select Template](../images/vscode-js-debug/select_template.png)

6. After clicking on `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/vscode-js-debug/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens, in its `Server` tab:

![Server tab](../images/vscode-js-debug/server_tab.png)

 * the server `name`
 * the `command` which starts the DAP server which should look like this:

```
node "$USER_HOME$/.lsp4ij/dap/vscode-js-debug/js-debug/src/dapDebugServer.js" ${port} 127.0.0.1
```

which starts the DAP server where its installer puts it.

If you installed the DAP server yourself, replace `$USER_HOME$/.lsp4ij/dap/vscode-js-debug`, in the command of the debug adapter, with the directory (e.g., `/home/path/to/dap`) where you extracted the DAP server. Keep the path of the script in double quotes, so that a directory with a space, as `/home/Jane Doe/dap`, stays one argument. For example:

```
node "/home/path/to/dap/js-debug/src/dapDebugServer.js" ${port} 127.0.0.1
```

The `${port}` argument will be replaced with a free port when the run configuration starts.

 * the `Connect to the server by waiting` option is set to `Log pattern before proceeding` with:

 ```
 Debug server listening at
```

This means the DAP (Debug Adapter Protocol) client will connect to the DAP server when this trace appears in the console:

```
node /home/path/to/dap/js-debug-dap-v1.96.0/js-debug/src/dapDebugServer.js 56425 127.0.0.1
Debug server listening at 127.0.0.1:56425
```

7. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, in the
[`DAP Trace` tab](../UserGuide.md#dap-server-traces):

![Show DAP traces](../images/DAP_trace_tab.png)

you need to add `Trace` with `Modify options` in the run configuration, and select `verbose`.

![Set verbose traces](../images/vscode-js-debug/set_traces.png)

## Configure file mappings

To allows settings breakpoints to JavaScript, TypeScript, etc files, the debug adapter needs mappings, in its
`Mappings` tab in the settings. As you have created it from the `VSCode JS Debug` template, the template has filled the
file mappings like this:

![File mappings](../images/vscode-js-debug/file_mappings_tab.png)

## Configure the JavaScript file to run/debug

1. Fill in the run configuration:

- the `Working directory`, or leave it empty: the debug adapter then runs in the directory of the file
- the path to the `test.js` file in `File`.

![DAP run configuration](../images/vscode-js-debug/run_configuration.png)

2. Select `Launch` as `Debug Mode`.
3. The run configuration uses the `Launch JavaScript file` configuration of the debug adapter, whose DAP parameters it
   shows read only, with `${file}` and `${workspaceFolder}` filled in. They are:

```json
{
   "type": "pwa-node",
   "name": "Launch JavaScript file",
   "request": "launch",
   "program": "${file}",
   "cwd": "${workspaceFolder}"
}
```

When the run configuration starts:

- `${workspaceFolder}` will be replaced with the working directory you specified, or the project's directory without one.
- `${file}` will be replaced with the full path to `test.js`.

### Set Breakpoint

After applying the run configuration, you should set a breakpoint to files which matches file mappings.
Set a breakpoint in the `test.js` file:

![Set Breakpoint](../images/vscode-js-debug/set_breakpoint.png)

### Debugging

You can start the run configuration in either Run or Debug mode. Once started, with `Trace` on, you should see the DAP
messages in the `DAP Trace` tab:

![Debugging / DAP Trace](../images/DAP_trace_tab.png)

You will also see `Threads` and `Variables`:

![Debugging / Threads](../images/vscode-js-debug/debug_threads_tab.png)

## Configure the TypeScript file to run/debug

Let’s debugging the following `test.ts` file:

```ts
class Greeter {
  greeting: string;

  constructor(message: string) {
    this.greeting = message;
  }

  greet() {
    return "Hello, " + this.greeting;
  }
}

let greeter = new Greeter("world");
console.log(greeter.greet())
```

![Set Breakpoint](../images/vscode-js-debug/set_breakpoint_ts.png)

### Compile TypeScript

Create a `tsconfig.json` file like this:

```json
{
   "compilerOptions": {
      "target": "ES6",
      "module": "CommonJS",
      "outDir": "out",
      "sourceMap": true
   }
}
```

Execute `tsc` command to generate source maps in the `out` folder:

 * `test.js`
 * `test.js.map`

### Configure the TypeScript file to run/debug

In the run configuration, select the `Launch TypeScript file` configuration in `Debug configuration:`, and the path to
the `test.ts` file in `File`:

![Select TypeScript Launch](../images/vscode-js-debug/run_configuration_ts.png)

The run configuration then shows the DAP parameters of that configuration, which are:

```json
{
   "type": "pwa-node",
   "name": "Launch TypeScript file",
   "request": "launch",
   "program": "${file}",
   "cwd": "${workspaceFolder}",
   "outFiles": [
      "${workspaceFolder}/**/*.(m|c|)js",
      "!**/node_modules/**"
   ],
   "sourceMaps": true,
   "__workspaceFolder": "${workspaceFolder}"
}
```

### Debugging

TypeScript debugging should be available:

![Debugging TypeScript](../images/vscode-js-debug/debug_ts.png)

## Debug a web application in Chrome

The template also sets breakpoints in Svelte (`*.svelte`), Vue (`*.vue`) and Astro (`*.astro`) files, whose client code
runs in the browser, and has the launch configuration `Launch Chrome`:

```json
{
  "type": "pwa-chrome",
  "name": "Launch Chrome",
  "request": "launch",
  "url": "http://localhost:5173",
  "webRoot": "${workspaceFolder}"
}
```

1. Start the development server of the application, as `npm run dev`. `http://localhost:5173` is the address of the
   development server of Vite, which Svelte and Vue projects use; set the `url` to the address of yours, as
   `http://localhost:4321` for Astro.

2. In the run configuration, select the `Launch Chrome` configuration, and debug it. To change its `url`, click
   `Edit DAP parameters`, which gives the run configuration its own copy of the DAP parameters to edit (see
   [DAP parameters](../UserGuide.md#dap-parameters)). VSCode JS Debug starts Chrome with
   a profile of its own, opens the `url`, and finds the files of the `webRoot` that the scripts of the page come from
   with their source maps, so that the breakpoints of the `.svelte`, `.vue`, `.astro`, `.ts` and `.js` files bind.

To debug with another Chromium browser, as Microsoft Edge, set its program as the `runtimeExecutable`, or use the type
`pwa-msedge`. See the
[options of VSCode JS Debug](https://github.com/microsoft/vscode-js-debug/blob/main/OPTIONS.md#pwa-chrome-launch) for the
others.

## Language Support

If you need language support for TypeScript/JavaScript (completion, validation, etc.), you can [configure the TypeScript Language Server](../../user-defined-ls/typescript-language-server.md).

![TypeScript demo](../../images/user-defined-ls/typescript-language-server/demo_ls.gif)
