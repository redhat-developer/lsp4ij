# Swift lldb

To debug `Swift` files, you can use the [lldb-dap](https://github.com/llvm/llvm-project/blob/main/lldb/tools/lldb-dap/README.md) DAP server.

Let’s debug the following `Sources/main.swift` file:

```swift
// The Swift Programming Language
// https://docs.swift.org/swift-book

var user = "word";
print("Hello, " + user + "!")
```

![Set Breakpoint](../images/swift-lldb/set_breakpoint.png)

## Configure DAP server

1. Install the [lldb-dap](https://github.com/llvm/llvm-project/blob/main/lldb/tools/lldb-dap/README.md) DAP server:
   - on macOS, with [Xcode](https://developer.apple.com/xcode/) 16 or later, or its Command Line Tools
     (`xcode-select --install`);
   - elsewhere, with a Swift 6 toolchain: see the [Getting Started Guide on Swift.org](https://www.swift.org/getting-started/)
     for how to install Swift on your system.

2. Check that `lldb-dap` runs (close and reopen your IDE after the installation, so that it sees the new `PATH`). If you
   open a terminal and run the following command, you should see how to start it:

   - on macOS, where Xcode doesn't put `lldb-dap` in the `PATH`, with `xcrun`, which finds it, as the command of the
     template, `xcrun lldb-dap`, does:

     ```
     xcrun lldb-dap --help
     ```

   - elsewhere, where it is in the `PATH`:

     ```
     lldb-dap --help
     ```

   The installer of the template checks it too, with `Check Installation` in the `Installer` tab of the debug adapter,
   and says what to install when it can't start it. On macOS, it gives a debug adapter which has the command `lldb-dap`
   of an earlier template the command `xcrun lldb-dap`.

3. Create a DAP Run/Debug configuration:

   ![DAP Configuration Type](../images/DAP_config_type.png)

4. Next to `Debug adapter`, click on `New…`, which creates a debug adapter in
   `Settings | Build, Execution, Deployment | Debugger | Debug Adapter Protocol`. You can also create it there, with
   `+`, and then choose it in `Debug adapter`.

   ![Create a new debug adapter](../images/DAP_run_configuration_new.png)

5. It opens a new dialog to create DAP server: click `Choose template...` and select the `Swift lldb-dap` template:

   ![Select Template](../images/swift-lldb/select_template.png)

6. After clicking on `OK` button, the run configuration uses the new debug adapter:

   ![Select New server](../images/swift-lldb/select_new_server.png)

The template fills the settings of the debug adapter, which `Edit…` opens, in its `Server` tab:

![Server tab](../images/swift-lldb/server_tab.png)

* the server `name`
* the `command` which starts the DAP server which should look like this:

```
lldb-dap
```

This command will start the DAP server with `stdio` mode. You could start the server in `socket` mode
with the following command:

```
lldb-dap -p ${port}
```

7. Enable DAP server traces

If you wish to show DAP request/response traces when you will debug, in the
[`DAP Trace` tab](../UserGuide.md#dap-server-traces):

![Show DAP traces](../images/DAP_trace_tab.png)

you need to add `Trace` with `Modify options` in the run configuration, and select `verbose`.

![Set verbose traces](../images/swift-lldb/set_traces.png)

## Configure file mappings

To allows settings breakpoints to Swift files, the debug adapter needs mappings, in its `Mappings` tab in the settings.
As you have created it from the `Swift lldb-dap` template, the template has filled the file mappings like this:

![File mappings](../images/swift-lldb/file_mappings_tab.png)

## Configure the executable file to run/debug

To debug swift files, you will need to build an executable. You can do that with 

```
swift build
```

This command should generate an executable according your swift project settings:

![File mappings](../images/swift-lldb/swift_executable.png)

1. Fill in the run configuration:

- the `Working directory`, or leave it empty: the debug adapter then runs in the directory of the file
- the path to the executable file in `File`.

![DAP run configuration](../images/swift-lldb/run_configuration.png)

2. Select `Launch` as `Debug Mode`.
3. The run configuration uses the `Launch Swift executable` configuration of the debug adapter, whose DAP parameters it
   shows read only, with `${file}` and `${workspaceFolder}` filled in. They are:

```json
{
  "type": "swift-lldb",
  "name": "Launch Swift executable",
  "request": "launch",
  "program": "${file}",
  "cwd": "${workspaceFolder}"
}
```

When the run configuration starts:

- `${workspaceFolder}` will be replaced with the working directory you specified, or the project's directory without one.
- `${file}` will be replaced with the full path to your executable.

## Set Breakpoint

After applying the run configuration, you should set a breakpoint to files which matches file mappings.
Set a breakpoint in the `Sources/main.swift` file:

![Set Breakpoint](../images/swift-lldb/set_breakpoint.png)

## Debugging

You can start the run configuration in either Run or Debug mode. Once started, with `Trace` on, you should see the DAP
messages in the `DAP Trace` tab.

You will also see `Threads` and `Variables`:

![Debugging / Threads](../images/swift-lldb/debug_threads_tab.png)

## Language Support

If you need language support for Swift (completion, validation, etc) you can [configure the SourceKit-LSP Language Server](../../user-defined-ls/sourcekit-lsp.md)
