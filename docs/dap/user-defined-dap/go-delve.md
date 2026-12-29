# Go - Delve

To debug `Go` files, you can use the [Delve](https://github.com/go-delve/delve) DAP server.

Let’s debug the following `test.go` file:

```go
package main

import "fmt"

func main() {
    var user = "world";
    fmt.Println("hello", user);
}
```

![Set Breakpoint](../images/go-delve/set_breakpoint.png)
 
## Configure DAP server

1. [Install Go](https://go.dev/doc/install). The installer of the template installs Delve when the DAP server starts
   and `dlv` can't be run, with `go install github.com/go-delve/delve/cmd/dlv@latest`, once you choose **Install** when
   LSP4IJ asks, as `go install` changes your Go environment (see
   [Installers which install outside LSP4IJ](../../Installer.md#installers-which-install-outside-lsp4ij)).
   `go install` puts `dlv` in the `bin` folder of your Go path (`go env GOPATH`, `$HOME/go` by default), which must be
   on the PATH of your IDE.
   You can also [install Delve](https://github.com/go-delve/delve/tree/master/Documentation/installation#installation)
   yourself.

2. Once Delve is installed, by you or by the installer at the first debug run, you should have the `dlv` command
   available (close and reopen your IDE to make sure that it finds the `dlv` command).

If you open a terminal and run the following command once Delve is installed:

```
dlv dap
```

You should see in the terminal traces like this:

```
DAP server listening at: 127.0.0.1:60732
```

3. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

4. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

5. It opens a new dialog to create DAP server: click `Choose template...` and select the `Go - Delve` template:

   ![Select Template](../images/go-delve/select_template.png)

6. After clicking on `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/go-delve/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens, in its `Server` tab:

![Server tab](../images/go-delve/server_tab.png)

 * the server `name`
 * the `command` which starts the DAP server which should look like this:

```
dlv dap
```

 * the `Connect to the server by waiting` option is set to `Log pattern before proceeding` with:

```
DAP server listening at: ${address}:${port}
```

This means the DAP (Debug Adapter Protocol) client will connect to the DAP server when this trace appears in the console:

```
dlv dap
DAP server listening at: 127.0.0.1:60732
```

Here `${port}` will be extracted and client will connect to the `60732` port.

7. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, in the
[`DAP Trace` tab](../UserGuide.md#dap-server-traces):

![Show DAP traces](../images/DAP_trace_tab.png)

you need to add `Trace` with `Modify options` in the run configuration, and select `verbose`.

![Set verbose traces](../images/go-delve/set_traces.png)

## Configure file mappings

To allows settings breakpoints to Go files, the debug adapter needs mappings, in its `Mappings` tab in the settings.
As you have created it from the `Go - Delve` template, the template has filled the file mappings like this:

![File mappings](../images/go-delve/file_mappings_tab.png)

## Configure the Go file to run/debug

1. Fill in the run configuration:

- the `Working directory`, or leave it empty: the debug adapter then runs in the directory of the file
- the path to the `test.go` file in `File`.

![DAP run configuration](../images/go-delve/run_configuration.png)

2. Select `Launch` as `Debug Mode`.
3. The run configuration uses the `Launch Go file` configuration of the debug adapter, whose DAP parameters it shows read
   only, with `${file}` and `${workspaceFolder}` filled in. They are:

```json
{
   "type": "go",
   "name": "Launch Go file",
   "request": "launch",
   "program": "${file}",
   "cwd": "${workspaceFolder}"
}
```

When the run configuration starts:

- `${workspaceFolder}` will be replaced with the working directory you specified, or the project's directory without one.
- `${file}` will be replaced with the full path to `test.go`.

## Set Breakpoint

After applying the run configuration, you should set a breakpoint to files which matches file mappings.
Set a breakpoint in the `test.go` file:

![Set Breakpoint](../images/go-delve/set_breakpoint.png)

## Debugging

You can start the run configuration in either Run or Debug mode. Once started, with `Trace` on, you should see the DAP
messages in the `DAP Trace` tab:

![Debugging / DAP Trace](../images/DAP_trace_tab.png)

You will also see `Threads` and `Variables`:

![Debugging / Threads](../images/go-delve/debug_threads_tab.png)

## Language Support

If you need language support for Go (completion, validation, etc) you can [configure the Go Language Server](../../user-defined-ls/gopls.md)

![Go demo](../../images/user-defined-ls/gopls/demo_ls.gif)
