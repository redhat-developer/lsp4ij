# Julia DAP server

To debug [Julia](https://julialang.org/) files, you can use the [Julia](https://github.com/julia-vscode/DebugAdapter.jl) DAP server.

Let’s debug the following `test.jl` file:

```julia
function main()
    user = "world"
    println("hello ", user)
end

main()
```

![Set Breakpoint](../images/julia/set_breakpoint.png)

## Configure DAP server

1. [install Julia](https://julialang.org/downloads/). After that open a terminal and type `julia`:
   ![Julia command](../images/julia/julia_command.png)

2. switch to Julia’s REPL by typing `]` to install the DAP server with the command `add DebugAdapter`
   ![Install Julia DAP server](../images/julia/julia_dap_install.png)

3. here we create a Julia DAP server started with socket. Create a `server.jl` in your project like this:

```julia
using Pkg
Pkg.instantiate()

using Sockets
using DebugAdapter
using Logging

function start_debugger()
    try
        server_port = parse(Int, ARGS[1])
        server = Sockets.listen(server_port)
        println("Listening on port $server_port")

        conn = Sockets.accept(server)
        println("Client connected")

        debugsession = DebugAdapter.DebugSession(conn)
        run(debugsession)

        close(conn)
    catch e
        println("Error: ", e)
    end
end
start_debugger()
```

4. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

5. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

6. It opens a new dialog to create DAP server: click `Choose template...` and select the `Julia` template:

   ![Select Template](../images/julia/select_template.png)

7. After clicking on `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/julia/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens, in its `Server` tab:

![Server tab](../images/julia/server_tab.png)

* the server `name`
* the `command` which starts the DAP server which should look like this:

```
julia $PROJECT_DIR$/server.jl ${port}
```

The `${port}` argument will be replaced with a free port when the run configuration starts.

The julia `$PROJECT_DIR$` which is an Intellij macro will be replaced with your project dir.

* the `Connect to the server by waiting` option is set to `Log pattern before proceeding` with:

 ```
 Listening on port ${port}
```

This means the DAP (Debug Adapter Protocol) client will connect to the DAP server when this trace appears in the console:

```
julia path/to/your/project/server.jl 52714
Listening on port 52714
```

8. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, in the
[`DAP Trace` tab](../UserGuide.md#dap-server-traces):

![Show DAP traces](../images/DAP_trace_tab.png)

you need to add `Trace` with `Modify options` in the run configuration, and select `verbose`.

![Set verbose traces](../images/julia/set_traces.png)

## Configure file mappings

To allows settings breakpoints to Julia files, the debug adapter needs mappings, in its `Mappings` tab in the settings.
As you have created it from the `Julia` template, the template has filled the file mappings like this:

![File mappings](../images/julia/file_mappings.png)

## Configure the Julia file to run/debug

1. Fill in the run configuration:

- the `Working directory`, or leave it empty: the debug adapter then runs in the directory of the file
- the path to the `test.jl` file in `File`.

![DAP run configuration](../images/julia/run_configuration.png)

2. Select `Launch` as `Debug Mode`.
3. The run configuration uses the `Launch Julia file` configuration of the debug adapter, whose DAP parameters it shows
   read only, with `${file}` and `${workspaceFolder}` filled in. They are:

```json
{
   "type": "julia",
   "name": "Launch Julia file",
   "request": "launch",
   "program": "${file}",
   "projectDir": "${workspaceFolder}",
   "exitAfterTaskReturns": false,
   "debugAutoInterpretAllModules": false,
   "stopOnEntry": false
}
```

When the run configuration starts:

- `${workspaceFolder}` will be replaced with the working directory you specified, or the project's directory without one.
- `${file}` will be replaced with the full path to `test.jl`.

## Set Breakpoint

After applying the run configuration, you should set a breakpoint to files which matches file mappings.
Set a breakpoint in the `test.jl` file:

![Set Breakpoint](../images/julia/set_breakpoint.png)

## Debugging

You can start the run configuration in either Run or Debug mode. Once started, with `Trace` on, you should see the DAP
messages in the `DAP Trace` tab:

![Debugging / DAP Trace](../images/DAP_trace_tab.png)

You will also see `Threads` and `Variables`:

![Debugging / Threads](../images/julia/debug_threads_tab.png)

## Language Support

If you need language support for Julia (completion, validation, etc) you can [configure the Julia Language Server](../../user-defined-ls/julia.md)

![Julia demo](../../images/user-defined-ls/julia/demo_ls.gif)
